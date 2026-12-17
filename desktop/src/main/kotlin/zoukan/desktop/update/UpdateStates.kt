package zoukan.desktop.update

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import xyz.nulldev.androidcompat.util.isVmFailure
import xyz.nulldev.androidcompat.util.rethrowIfFatal
import xyz.nulldev.androidcompat.util.rethrowIfVmFailure
import zoukan.desktop.app.Version
import java.io.File

/**
 * The update check's states and the only ways between them. Every transition is a compare-and-set,
 * so a double click, or a click during the daily check, cannot start a second check or download.
 *
 * - Idle, Result, Failed → Checking → Result or Failed. The automatic check never leaves
 *   Downloaded, ReadyToRestart, or Downloading, so a ready update keeps its action button; a
 *   manual check from Downloaded or ReadyToRestart finding the same version goes back to it.
 * - Result(Available) with an installer or hot update, or Failed after a download of it →
 *   Downloading → Downloaded, ReadyToRestart, or Failed (with the release, to try again).
 * - Downloaded or ReadyToRestart → Failed (with the release) when verification right before
 *   installing or restarting rejects the update, so it can be downloaded again.
 * - A cancelled check or download goes back to the state it started from.
 */
class UpdateStates(
    private val check: suspend () -> UpdateChecker.Result,
    private val download: suspend (UpdateChecker.Asset, (Long, Long) -> Unit) -> File,
    private val canHotUpdate: (UpdateChecker.Release) -> Boolean = { false },
    private val stageHotUpdate: (suspend (UpdateChecker.Release, (Long, Long) -> Unit) -> Version)? = null,
) {
    sealed interface State {
        data object Idle : State

        data object Checking : State

        data class Result(val result: UpdateChecker.Result) : State

        data class Downloading(val release: UpdateChecker.Release, val read: Long, val total: Long) : State

        data class Downloaded(val release: UpdateChecker.Release, val file: File) : State

        data class ReadyToRestart(val release: UpdateChecker.Release, val version: Version) : State

        /** [release] is set when a download failed, so it can be tried again. */
        data class Failed(val message: String, val release: UpdateChecker.Release? = null) : State
    }

    private val mutableState = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = mutableState.asStateFlow()

    /** Moves from a state [allowed] accepts to [next], atomically; null when it is not allowed. */
    private fun enter(next: State, allowed: (State) -> Boolean): State? {
        while (true) {
            val current = mutableState.value
            if (!allowed(current)) return null
            if (mutableState.compareAndSet(current, next)) return current
        }
    }

    /**
     * Checks for an update. Returns the result, or null when the check did not run (another
     * check or a download is going on, or an automatic check while an update is ready).
     */
    suspend fun check(manual: Boolean): UpdateChecker.Result? {
        val previous = enter(State.Checking) {
            when (it) {
                State.Idle, is State.Result, is State.Failed -> true
                is State.Downloaded, is State.ReadyToRestart -> manual
                State.Checking, is State.Downloading -> false
            }
        } ?: return null
        val result = try {
            check()
        } catch (e: CancellationException) {
            mutableState.compareAndSet(State.Checking, previous)
            throw e
        } catch (e: Throwable) {
            // Also errors (a LinkageError from the native secret store), so the state never stays at
            // Checking; a fatal error puts the state back first, as a cancel does, and goes on up
            // (only what rethrowIfVmFailure rethrows: a stack overflow is a failed check that shows)
            if (e.isVmFailure()) mutableState.compareAndSet(State.Checking, previous)
            e.rethrowIfVmFailure()
            UpdateChecker.Result.Failed(e.message ?: e::class.simpleName.orEmpty())
        }
        val next = when {
            previous is State.Downloaded &&
                result is UpdateChecker.Result.Available &&
                result.release.version == previous.release.version &&
                previous.file.isFile -> previous
            previous is State.ReadyToRestart &&
                result is UpdateChecker.Result.Available &&
                result.release.version == previous.version -> previous
            else -> State.Result(result)
        }
        mutableState.compareAndSet(State.Checking, next)
        return result
    }

    /**
     * Downloads [release]'s hot update or installer. Returns the installer file, or null when a
     * hot update was staged (state becomes [State.ReadyToRestart]), when it did not run, or when it failed.
     */
    suspend fun download(release: UpdateChecker.Release): File? {
        val useHotUpdate = canHotUpdate(release) && stageHotUpdate != null
        val asset = release.asset
        if (!useHotUpdate && asset == null) return null
        val initialTotal = if (useHotUpdate) {
            release.hotUpdate?.let { it.appArchive.size + (it.depsArchive?.size ?: 0L) } ?: 0L
        } else {
            asset!!.size
        }
        val previous = enter(State.Downloading(release, 0, initialTotal)) {
            val available = ((it as? State.Result)?.result as? UpdateChecker.Result.Available)?.release
            available == release || (it is State.Failed && it.release == release)
        } ?: return null
        val reportProgress: (Long, Long) -> Unit = { read, total ->
            // Only while this download is the state; never over a later one
            val current = mutableState.value
            if (current is State.Downloading && current.release == release) {
                mutableState.compareAndSet(current, State.Downloading(release, read, total))
            }
        }
        return try {
            if (useHotUpdate) {
                try {
                    val version = stageHotUpdate!!.invoke(release, reportProgress)
                    mutableState.value = State.ReadyToRestart(release, version)
                    null
                } catch (e: HostUpgradeRequiredException) {
                    val fallbackAsset = asset ?: throw e
                    val file = download(fallbackAsset, reportProgress)
                    mutableState.value = State.Downloaded(release, file)
                    file
                }
            } else {
                val file = download(asset!!, reportProgress)
                mutableState.value = State.Downloaded(release, file)
                file
            }
        } catch (e: CancellationException) {
            mutableState.value = previous
            throw e
        } catch (e: Throwable) {
            mutableState.value = State.Failed("Download failed: ${e.message ?: e::class.simpleName}", release)
            // After the state, so a fatal error does not leave it at Downloading
            e.rethrowIfFatal()
            null
        }
    }

    /**
     * Marks a staged hot update as [State.ReadyToRestart] when no check or download is active.
     */
    fun markReadyToRestart(release: UpdateChecker.Release, version: Version): Boolean {
        while (true) {
            val current = mutableState.value
            if (current is State.Checking || current is State.Downloading) return false
            if (current is State.ReadyToRestart && current.version == version) return true
            if (mutableState.compareAndSet(current, State.ReadyToRestart(release, version))) return true
        }
    }

    /**
     * The downloaded [file] was rejected right before installing. Moves from the Downloaded state
     * holding that file to Failed with its release, to download it again. False when the state
     * is no longer that download.
     */
    fun installRejected(file: File, message: String): Boolean {
        val current = mutableState.value
        if (current !is State.Downloaded || current.file != file) return false
        return mutableState.compareAndSet(current, State.Failed(message, current.release))
    }

    /**
     * The staged hot update for [version] failed verification right before restarting. Moves from
     * [State.ReadyToRestart] holding [version] to [State.Failed] with its release so it can be
     * downloaded again. False when the state is no longer that staged update.
     */
    fun restartRejected(version: Version, message: String): Boolean {
        while (true) {
            val current = mutableState.value
            if (current !is State.ReadyToRestart || current.version != version) return false
            if (mutableState.compareAndSet(current, State.Failed(message, current.release))) return true
        }
    }
}
