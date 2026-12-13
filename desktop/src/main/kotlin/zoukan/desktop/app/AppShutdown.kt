package zoukan.desktop.app

import app.cash.sqldelight.db.SqlDriver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.data.DatabaseHandler
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import xyz.nulldev.androidcompat.io.sharedprefs.JavaSharedPreferences
import xyz.nulldev.androidcompat.webkit.KcefWebViewProvider
import zoukan.desktop.browser.BrowserWindow
import zoukan.desktop.browser.JcefRuntime
import zoukan.desktop.db.DesktopSqliteDriver
import zoukan.desktop.download.DownloadManager
import zoukan.desktop.library.BackgroundJobs
import zoukan.desktop.library.LibraryUpdater
import zoukan.desktop.network.PersistentCookieStore
import java.net.CookieHandler
import java.net.CookieManager
import java.util.concurrent.TimeUnit

/**
 * One ordered shutdown step, run before the process exits: stops the background work, then waits
 * for the writes already started (the reader's progress and history, queued saves, the database's
 * queue). Waiting is bounded: after [run]'s timeout it logs what was left and returns, so quitting
 * never hangs. Downloads are paused, not cancelled; they resume from their temporary files at the
 * next start.
 */
object AppShutdown {
    private const val MIN_DB_TIMEOUT_MS = 2_000L
    private const val CANCEL_AWAIT_MS = 500L

    private val runForAppLock = Any()

    /**
     * [run] with the app's own services, on the calling thread (main, once the windows have
     * closed), then flushes preferences/cookies/browsers and releases the single-instance lock.
     * A failure is logged and the exit goes on.
     */
    fun runForApp(
        appScope: CoroutineScope,
        flushAndRelease: () -> Unit = ::flushProcessStateAndReleaseLocks,
    ) {
        synchronized(runForAppLock) {
            try {
                runBlocking {
                    run(
                        Injekt.get(),
                        Injekt.get(),
                        Injekt.get(),
                        appScope,
                        databaseIdle = {
                            Injekt.get<DatabaseHandler>().await { }
                            // Closes the database thread's connection, which checkpoints the WAL into the file
                            Injekt.get<SqlDriver>().close()
                        },
                    )
                }
            } catch (e: Throwable) {
                logcat(LogPriority.WARN, e) { "The shutdown step failed; quitting anyway" }
            } finally {
                flushAndRelease()
            }
        }
    }

    internal fun flushProcessStateAndReleaseLocks(
        closeOpenDb: () -> Unit = { runCatching { DesktopSqliteDriver.closeOpenConnections() } },
        flushPrefs: () -> Unit = { runCatching { JavaSharedPreferences.flushPendingSaves() } },
        flushCookies: () -> Unit = {
            runCatching { ((CookieHandler.getDefault() as? CookieManager)?.cookieStore as? PersistentCookieStore)?.close() }
        },
        flushBrowsers: () -> Unit = {
            runCatching { BrowserWindow.disposeAllForQuit() }
            runCatching {
                if (javax.swing.SwingUtilities.isEventDispatchThread()) {
                    KcefWebViewProvider.disposePending()
                } else {
                    javax.swing.SwingUtilities.invokeAndWait { KcefWebViewProvider.disposePending() }
                }
            }
            runCatching { JcefRuntime.cleanProfileAtQuit() }
        },
        releaseLocks: () -> Unit = { runCatching { SingleInstance.closeAll() } },
    ) {
        closeOpenDb()
        flushPrefs()
        flushCookies()
        flushBrowsers()
        releaseLocks()
    }

    /**
     * @param databaseIdle returns once every database write queued before the call has run
     * @param timeoutMs the longest the whole step may take, shared between stopping work and
     *   flushing the database
     */
    suspend fun run(
        backgroundJobs: BackgroundJobs,
        libraryUpdater: LibraryUpdater,
        downloads: DownloadManager,
        appScope: CoroutineScope,
        databaseIdle: suspend () -> Unit,
        timeoutMs: Long = 5_000,
    ) {
        val startedAtNanos = System.nanoTime()
        var stage = "stopping background work"
        val workTimeoutMs = (timeoutMs * 3 / 5).coerceAtLeast(1L)
        try {
            val workFinished = withTimeoutOrNull(workTimeoutMs) {
                backgroundJobs.stop()
                libraryUpdater.cancel()
                downloads.pause()
                libraryUpdater.join()
                downloads.awaitBackgroundWork()

                stage = "waiting for the app's background work"
                while (true) {
                    val pending = appScope.coroutineContext.job.children.filter { it.isActive }.toList()
                    if (pending.isEmpty()) break
                    pending.forEach { it.join() }
                }
            }
            if (workFinished == null) {
                val pending = appScope.coroutineContext.job.children.filter { it.isActive }.toList()
                logcat(LogPriority.WARN) {
                    "Quitting did not wait any longer than ${workTimeoutMs}ms; stopped while $stage (${pending.size} background tasks still running)"
                }
                pending.forEach { it.cancel(CancellationException("AppShutdown timed out while $stage")) }
                if (pending.isNotEmpty()) {
                    withContext(NonCancellable) {
                        withTimeoutOrNull(minOf(CANCEL_AWAIT_MS, timeoutMs)) {
                            pending.forEach { it.join() }
                        }
                    }
                }
            }
        } finally {
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAtNanos)
            val dbTimeoutMs = maxOf(minOf(MIN_DB_TIMEOUT_MS, timeoutMs), timeoutMs - elapsedMs).coerceAtLeast(1L)
            // Always run database flush/checkpoint in its own bounded phase even when background work timed out
            withContext(NonCancellable) {
                val dbFinished = withTimeoutOrNull(dbTimeoutMs) {
                    databaseIdle()
                }
                if (dbFinished == null) {
                    logcat(LogPriority.WARN) { "Quitting did not wait any longer than ${dbTimeoutMs}ms; stopped while waiting for the database" }
                }
            }
        }
    }
}
