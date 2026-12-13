package zoukan.desktop.app

import java.io.File
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.security.SecureRandom
import java.util.HexFormat
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One Zoukan window per data folder. With "keep running in the tray", opening Zoukan again (its
 * icon, the Start menu, the Dock) is how people bring the window back, and a second app on the
 * same folder would run a second download queue, library update and database writer.
 *
 * The first instance holds an exclusive lock on `<data>/zoukan.lock` and listens on a loopback
 * port written to `<data>/zoukan.port` with a random token. A later one finds the lock held, sends
 * "show <token>" to that port so the running window comes to the front, and exits.
 */
class SingleInstance private constructor(
    private val channel: FileChannel,
    private val lock: FileLock,
    private val server: ServerSocket?,
    private val portFile: File?,
    private val commandFile: File? = null,
) : AutoCloseable {
    private val closed = AtomicBoolean(false)
    private val shutdownHook: AutoCloseable

    init {
        held += this
        // Fallback if the process exits without AppShutdown releasing the lock after flushes
        shutdownHook = ZoukanLifecycle.registerFinalShutdownHook("zoukan-single-instance") { close() }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        shutdownHook.close()
        held.remove(this)
        runCatching { server?.close() }
        runCatching { portFile?.delete() }
        runCatching { commandFile?.delete() }
        runCatching { lock.release() }
        runCatching { channel.close() }
    }

    sealed interface Result {
        /** This is the only instance; keep it open while the app runs. */
        class Acquired(val instance: SingleInstance) : Result

        /** Another instance runs; [shown] tells whether it was asked to show its window. */
        data class AlreadyRunning(val shown: Boolean) : Result

        /** A Zoukan command (for example `library update`) holds the folder; there is no window to show. */
        data class CommandRunning(val command: String) : Result
    }

    companion object {
        private const val LOCK = "zoukan.lock"
        private const val PORT = "zoukan.port"
        private const val COMMAND = "zoukan.command"

        /**
         * Instances that hold their lock. The lock lives as long as its channel, and a channel
         * nothing refers to is closed by the garbage collector, which would free the folder for
         * a second Zoukan minutes into the run; this keeps them reachable until [close].
         */
        private val held: MutableSet<SingleInstance> = ConcurrentHashMap.newKeySet()

        /** Closes every held instance; for tests, which must free the folder to delete it. */
        internal fun closeAll() {
            held.toList().forEach { it.close() }
        }

        /** Takes the lock for [root], or asks the instance holding it to [onShow] its window. */
        fun acquire(root: File, onShow: () -> Unit): Result {
            val (channel, lock) = takeLock(root) ?: run {
                val command = runCatching { File(root, COMMAND).readText().trim() }.getOrDefault("")
                return if (command.isNotEmpty()) {
                    Result.CommandRunning(command)
                } else {
                    Result.AlreadyRunning(shown = signal(File(root, PORT)))
                }
            }
            // A command that was killed leaves its marker; the OS freed its lock
            runCatching { File(root, COMMAND).delete() }
            val token = HexFormat.of().formatHex(ByteArray(16).also { SecureRandom().nextBytes(it) })
            val server = ServerSocket()
            server.bind(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 4)
            val portFile = File(root, PORT)
            portFile.writeText("${server.localPort} $token")
            Thread({ listen(server, token, onShow) }, "zoukan-single-instance").apply { isDaemon = true }.start()
            return Result.Acquired(SingleInstance(channel, lock, server, portFile))
        }

        /**
         * Takes the lock for [root] for a CLI command that needs the folder to itself (it starts
         * Chromium or writes the cookie store), or returns null when Zoukan already holds it —
         * without showing its window, which a command has no use for. The command closes the
         * returned instance when it ends, freeing the folder again.
         */
        fun acquireForCommand(root: File, command: String): SingleInstance? {
            val (channel, lock) = takeLock(root) ?: return null
            // No port file and no listener: there is no window of ours to bring up. A marker
            // names the command, so Zoukan finding this lock later can say what holds the folder
            val commandFile = File(root, COMMAND)
            commandFile.writeText(command.ifBlank { "command" })
            return SingleInstance(channel, lock, server = null, portFile = null, commandFile = commandFile)
        }

        /** Opens the folder's lock file and takes its lock; null (channel closed) when it is held. */
        private fun takeLock(root: File): Pair<FileChannel, FileLock>? {
            root.mkdirs()
            val channel = RandomAccessFile(File(root, LOCK), "rw").channel
            // tryLock throws only when this JVM holds the lock; another process holding it
            // (a running Zoukan, a CLI command) makes it return null
            val lock: FileLock? = try {
                channel.tryLock()
            } catch (_: OverlappingFileLockException) {
                null
            }
            if (lock == null) {
                channel.close()
                return null
            }
            return channel to lock
        }

        private fun listen(server: ServerSocket, token: String, onShow: () -> Unit) {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: continue
                socket.use {
                    it.soTimeout = 2000
                    val line = runCatching { it.getInputStream().bufferedReader().readLine() }.getOrNull()
                    if (line == "show $token") {
                        runCatching { onShow() }
                        runCatching { it.getOutputStream().write("ok\n".toByteArray()) }
                    }
                }
            }
        }

        private fun signal(portFile: File): Boolean = runCatching {
            val (port, token) = portFile.readText().trim().split(' ', limit = 2)
            Socket().use { socket ->
                socket.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), port.toInt()), 2000)
                socket.soTimeout = 3000
                socket.getOutputStream().write("show $token\n".toByteArray())
                socket.getOutputStream().flush()
                socket.getInputStream().bufferedReader().readLine() == "ok"
            }
        }.getOrDefault(false)
    }
}
