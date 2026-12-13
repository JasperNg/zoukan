package zoukan.desktop.library

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import xyz.nulldev.androidcompat.util.isVmFailure
import xyz.nulldev.androidcompat.util.rethrowIfVmFailure
import zoukan.desktop.backup.AutoBackup
import zoukan.desktop.backup.RestoreGate
import zoukan.desktop.compat.localized
import zoukan.desktop.track.TrackChapters
import zoukan.desktop.tray.Notifications
import zoukan.i18n.desktop.DMR
import zoukan.i18n.desktop.background_work_stopped
import zoukan.i18n.desktop.background_work_stopped_text
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Background work while the app runs, in place of Android's WorkManager: the scheduled library
 * update and the automatic backup. Each is checked every minute against when it last ran, so work
 * missed while the app was closed runs soon after the next launch. Closing the window to the tray
 * keeps it running.
 */
class BackgroundJobs(
    private val libraryPreferences: LibraryPreferences,
    private val libraryUpdater: LibraryUpdater,
    private val autoBackup: AutoBackup,
    private val sourceManager: SourceManager,
    /** Tells the user that background work stopped until a restart (the VM ran out of memory). */
    private val onStopped: () -> Unit = ::tellBackgroundWorkStopped,
    private val syncManager: () -> eu.kanade.tachiyomi.data.sync.SyncManager = { Injekt.get() },
    private val ehGalleryUpdater: () -> zoukan.desktop.exh.EhGalleryUpdater = { Injekt.get() },
    private val trackChapters: () -> TrackChapters = { Injekt.get() },
) {
    /** The loop; guarded by `this`, as start and stop may come from different threads. */
    private var job: Job? = null

    @Volatile
    private var ehJob: Job? = null

    private val stoppedNotified = AtomicBoolean(false)

    @Synchronized
    fun start(scope: CoroutineScope) {
        if (job?.isActive == true) return
        job = scope.launch {
            // Let the extensions load first, so sources are there when the update starts
            sourceManager.isInitialized.first { it }
            delay(START_DELAY)
            while (isActive) {
                try {
                    tick(this)
                } catch (e: CancellationException) {
                    // Stopped: not a failure
                    throw e
                } catch (e: Throwable) {
                    // The VM's own failures (out of memory) end the loop and reach the scope's crash
                    // report; anything else, an outdated extension's LinkageError or runaway
                    // recursion included, waits for the next check. The loop is not restarted: what
                    // ran out of memory once would likely do it again, half-done. The user is told
                    // once that automatic backups, sync and updates stopped until a restart
                    if (e.isVmFailure()) {
                        notifyStoppedOnce(e)
                    }
                    e.rethrowIfVmFailure()
                    logcat(LogPriority.ERROR, e) { "Background work failed" }
                }
                delay(CHECK_EVERY)
            }
        }
    }

    private fun notifyStoppedOnce(e: Throwable) {
        if (stoppedNotified.compareAndSet(false, true)) {
            try {
                onStopped()
            } catch (notTold: Exception) {
                e.addSuppressed(notTold)
            }
        }
    }

    val isRunning: Boolean
        @Synchronized get() = job?.isActive == true

    @Synchronized
    fun stop() {
        job?.cancel()
        job = null
        ehJob?.cancel()
        ehJob = null
    }

    internal suspend fun tick(scope: CoroutineScope, now: Long = System.currentTimeMillis()) {
        // A restore is rewriting the library: none of this may run until it is done, and the next
        // check retries
        if (RestoreGate.isRestoring) {
            logcat { "A backup restore is running; the background work waits" }
            return
        }
        if (libraryUpdateDue(now) && !libraryUpdater.isRunning && restrictionsMet()) {
            logcat { "Starting the scheduled library update" }
            libraryUpdater.start(manual = false)
        }
        if (autoBackup.isDue(now)) autoBackup.run()
        // Data sync on its interval, in place of SyncDataJob: after scheduled library updates and
        // automatic backups so a slow sync server never delays them.
        val sync = syncManager()
        if (sync.isDue(now)) sync.syncData()
        // E-Hentai gallery updates, in place of EHentaiUpdateWorker: launched under a SupervisorJob
        // so long gallery rounds do not block the 1-minute loop and fatal VM errors still notify.
        if (ehJob?.isActive != true) {
            ehJob = scope.launch(SupervisorJob(scope.coroutineContext[Job])) {
                try {
                    zoukan.desktop.app.runCatchingCancellable { ehGalleryUpdater().runIfDue() }
                        .onFailure {
                            if (it is CancellationException) throw it
                            logcat(LogPriority.WARN, it) { "Updating E-Hentai galleries failed" }
                        }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    if (e.isVmFailure()) {
                        stop()
                        notifyStoppedOnce(e)
                    }
                    e.rethrowIfVmFailure()
                }
            }
        }
        // Tracker updates that failed (offline, site down), in place of DelayedTrackingUpdateJob
        if (now - lastTrackingRetry >= TRACKING_RETRY_EVERY) {
            lastTrackingRetry = now
            zoukan.desktop.app.runCatchingCancellable { trackChapters().retryDelayed() }
                .onFailure {
                    if (it is CancellationException) throw it
                    logcat(LogPriority.WARN, it) { "Retrying tracker updates failed" }
                }
        }
    }

    private var lastTrackingRetry = 0L

    fun libraryUpdateDue(now: Long = System.currentTimeMillis()): Boolean {
        val hours = libraryPreferences.autoUpdateInterval().get()
        if (hours <= 0) return false
        return now - libraryPreferences.lastUpdatedTimestamp().get() >= hours * 60L * 60 * 1000
    }

    /**
     * The library update's device restrictions (Settings > Library) that a desktop can check:
     * "Charging" waits for mains power. Wi-Fi and unmetered network are Android's, which a
     * desktop cannot tell; they are kept in the setting, for Android, and not checked here.
     */
    private fun restrictionsMet(): Boolean {
        val restrictions = libraryPreferences.autoUpdateDeviceRestrictions().get()
        return LibraryPreferences.DEVICE_CHARGING !in restrictions || PowerStatus.onMainsPower()
    }

    companion object {
        /** The tray notification that background work stopped; never throws past what it could not post. */
        private fun tellBackgroundWorkStopped() {
            Notifications.post(
                localized(DMR.strings.background_work_stopped),
                localized(DMR.strings.background_work_stopped_text),
                Notifications.Kind.ERROR,
            )
        }

        private const val START_DELAY = 20_000L
        private const val CHECK_EVERY = 60_000L
        private const val TRACKING_RETRY_EVERY = 15 * 60_000L
    }
}
