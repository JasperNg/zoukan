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
import zoukan.desktop.download.DownloadManager
import zoukan.desktop.library.BackgroundJobs
import zoukan.desktop.library.LibraryUpdater

/**
 * One ordered shutdown step, run before the process exits: stops the background work, then waits
 * for the writes already started (the reader's progress and history, queued saves, the database's
 * queue). Waiting is bounded: after [run]'s timeout it logs what was left and returns, so quitting
 * never hangs. Downloads are paused, not cancelled; they resume from their temporary files at the
 * next start.
 */
object AppShutdown {
    /**
     * [run] with the app's own services, on the calling thread (main, once the windows have
     * closed). A failure is logged and the exit goes on.
     */
    fun runForApp(appScope: CoroutineScope) {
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
        }
    }

    /**
     * @param databaseIdle returns once every database write queued before the call has run
     * @param timeoutMs the longest the whole step may take, split between stopping work and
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
        var stage = "stopping background work"
        val workTimeoutMs = (timeoutMs * 3 / 5).coerceAtLeast(1L)
        val dbTimeoutMs = (timeoutMs - workTimeoutMs).coerceAtLeast(1L)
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
            }
        } finally {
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
