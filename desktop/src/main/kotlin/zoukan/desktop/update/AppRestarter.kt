package zoukan.desktop.update

import kotlinx.coroutines.CancellationException
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import xyz.nulldev.androidcompat.util.rethrowIfFatal
import zoukan.desktop.Platform
import zoukan.desktop.app.Version
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Relaunches the packaged Zoukan executable with `--wait-pid <pid>` so the launcher waits for
 * this process to exit and release locks before promoting and booting the pending hot update.
 */
object AppRestarter {
    internal fun currentExecutable(): File? =
        System.getProperty("jpackage.app-path")
            ?.takeIf { it.isNotBlank() }
            ?.let(::File)
            ?: ProcessHandle.current().info().command().map(::File).orElse(null)

    internal fun relaunchCommand(
        platform: Platform = Platform.current,
        ownExecutable: File? = currentExecutable(),
        pid: Long = ProcessHandle.current().pid(),
        env: (String) -> String? = System::getenv,
    ): List<String> {
        val executable = ownExecutable
            ?: throw IOException("Could not determine the running Zoukan executable to restart")
        return when (platform) {
            Platform.WINDOWS -> listOf(executable.path, "--wait-pid", pid.toString())
            Platform.MACOS -> {
                val appBundle = generateSequence(executable) { it.parentFile }
                    .firstOrNull { it.name.endsWith(".app") }
                if (appBundle != null) {
                    buildList {
                        add("/usr/bin/open")
                        add("-n")
                        add(appBundle.invariantSeparatorsPath)
                        env("ZOUKAN_DATA_DIR")?.takeIf { it.isNotBlank() }?.let { dataDir ->
                            add("--env")
                            add("ZOUKAN_DATA_DIR=$dataDir")
                        }
                        add("--args")
                        add("--wait-pid")
                        add(pid.toString())
                    }
                } else {
                    listOf(executable.invariantSeparatorsPath, "--wait-pid", pid.toString())
                }
            }
            Platform.LINUX -> listOf(executable.invariantSeparatorsPath, "--wait-pid", pid.toString())
        }
    }

    private fun startRelaunchProcess(cmd: List<String>) {
        val process = ProcessBuilder(cmd).start()
        if (cmd.firstOrNull() == "/usr/bin/open" && process.waitFor(5, TimeUnit.SECONDS)) {
            val code = process.exitValue()
            if (code != 0) {
                throw IOException("/usr/bin/open exited with code $code")
            }
        }
    }

    /**
     * Verifies the pending hot update for [version] BEFORE running [prepareExit]. If verification
     * fails, notifies [onRejected] and throws [IOException] without running [prepareExit] or [quit].
     * Once [prepareExit] starts, any non-fatal error still runs [quit] before rethrowing.
     */
    fun restartForHotUpdate(
        version: Version,
        hotUpdateStore: HotUpdateStore,
        prepareExit: () -> Unit = {},
        launch: (List<String>) -> Unit = ::startRelaunchProcess,
        quit: () -> Unit,
        onRejected: (String) -> Unit = {},
        commandProvider: () -> List<String> = { relaunchCommand() },
    ) {
        val command = try {
            hotUpdateStore.verifyPendingForRestart(version)
            commandProvider()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            e.rethrowIfFatal()
            val reason = e.message ?: "Pending update could not be verified"
            onRejected(reason)
            throw (e as? IOException ?: IOException(reason, e))
        }

        try {
            prepareExit()
            launch(command)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            e.rethrowIfFatal()
            try {
                runCatching { logcat(LogPriority.ERROR, e) { "Could not relaunch Zoukan after shutdown; exiting" } }
            } finally {
                quit()
            }
            throw e
        }
        quit()
    }
}
