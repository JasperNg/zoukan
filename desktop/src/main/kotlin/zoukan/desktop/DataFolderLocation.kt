package zoukan.desktop

import xyz.nulldev.androidcompat.util.NoFollowDelete
import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption

/** Where [ZoukanDirs.root] came from at start-up. */
enum class DataFolderSource {
    /** The platform's default data folder. */
    DEFAULT,

    /** A custom folder saved in [DataFolderLocation.POINTER_FILE] inside the platform's default folder. */
    CONFIGURED,

    /** A portable folder beside the packaged app (`data` or `Zoukan-data`). */
    PORTABLE,

    /** `-Dzoukan.dataDir=<path>` or `ZOUKAN_DATA_DIR`. */
    OVERRIDE,
}

/**
 * Resolves, validates, and switches Zoukan's data folder location (custom pointer file and
 * portable folder next to the packaged app).
 */
internal object DataFolderLocation {
    const val POINTER_FILE = "data-folder.txt"
    const val PORTABLE_DIR_NAME = "data"
    const val MACOS_PORTABLE_DIR_NAME = "Zoukan-data"
    private const val MAX_POINTER_BYTES = 4096L

    sealed interface Verdict {
        /** Can be used; [hasDatabase] when it already holds `zoukan.db`. */
        data class Ok(val hasDatabase: Boolean) : Verdict

        /** Not a folder Zoukan can write to. */
        data object NotWritable : Verdict

        /** The chosen folder is inside the current data folder. */
        data object InsideCurrent : Verdict
    }

    data class NextTarget(val root: File, val source: DataFolderSource)

    fun currentAppPath(): String? =
        System.getProperty("jpackage.app-path")?.takeIf { it.isNotBlank() }
            ?: ProcessHandle.current().info().command().orElse(null)

    fun platformDefaultRoot(platform: Platform, env: (String) -> String?, home: String): File = when (platform) {
        Platform.WINDOWS -> File(env("APPDATA") ?: "$home\\AppData\\Roaming", "Zoukan")
        Platform.MACOS -> File(home, "Library/Application Support/Zoukan")
        Platform.LINUX -> File(env("XDG_DATA_HOME") ?: "$home/.local/share", "zoukan")
    }

    /**
     * The portable data folder next to the packaged app, or `null` when not running a packaged
     * build or when the app path cannot be determined.
     *
     * On macOS, `Zoukan-data` sits next to `Zoukan.app` (never inside `.app/Contents`, which would
     * break code signing).
     */
    fun portableFolder(platform: Platform, packaged: Boolean, appPath: String?): File? {
        if (!packaged || appPath.isNullOrBlank()) return null
        val exe = File(appPath).absoluteFile
        return when (platform) {
            Platform.WINDOWS -> exe.parentFile?.let { File(it, PORTABLE_DIR_NAME) }
            Platform.MACOS -> generateSequence(exe) { it.parentFile }
                .firstOrNull { it.name.endsWith(".app") }
                ?.parentFile
                ?.let { File(it, MACOS_PORTABLE_DIR_NAME) }
            Platform.LINUX ->
                exe.parentFile
                    ?.let { p -> if (p.name == "bin") p.parentFile else p }
                    ?.let { File(it, PORTABLE_DIR_NAME) }
        }
    }

    fun pointerFile(defaultRoot: File): File = File(defaultRoot, POINTER_FILE)

    /**
     * Reads the configured custom data folder from [POINTER_FILE] in [defaultRoot], or returns
     * `null` when absent, blank, equal to [defaultRoot], or invalid. Never throws.
     */
    fun readConfigured(defaultRoot: File, note: (String) -> Unit = {}): File? {
        val pointer = pointerFile(defaultRoot)
        val path = pointer.toPath()
        return try {
            if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return null
            when (NoFollowDelete.linkState(path)) {
                NoFollowDelete.LinkState.LINK -> {
                    note("${pointer.path} is a symbolic link, ignoring it")
                    return null
                }
                NoFollowDelete.LinkState.UNKNOWN -> {
                    note("Could not check ${pointer.path}, ignoring it")
                    return null
                }
                NoFollowDelete.LinkState.NOT_A_LINK -> {}
            }
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                note("${pointer.path} is not a regular file, ignoring it")
                return null
            }
            if (Files.size(path) > MAX_POINTER_BYTES) {
                note("${pointer.path} is larger than $MAX_POINTER_BYTES bytes, ignoring it")
                return null
            }
            val raw = Files.readString(path, Charsets.UTF_8)
                .removePrefix("\uFEFF")
                .trim()
            if (raw.isEmpty()) return null
            if (raw.any { it == '\u0000' || it == '\r' || it == '\n' }) {
                note("${pointer.path} contains invalid characters, ignoring it")
                return null
            }
            val candidate = File(raw)
            if (!candidate.isAbsolute) {
                note("${pointer.path} does not hold an absolute path, ignoring it")
                return null
            }
            val normalized = candidate.absoluteFile.normalize()
            if (samePath(normalized, defaultRoot)) return null
            normalized
        } catch (e: Exception) {
            note("Could not read ${pointer.path}, ignoring it: $e")
            null
        }
    }

    /**
     * Writes [target] to [POINTER_FILE] in [defaultRoot], or deletes it when [target] is `null`
     * or equals [defaultRoot]. Uses an atomic move from a `0600` temp file and refuses symlinks.
     */
    fun writeConfigured(defaultRoot: File, target: File?) {
        val pointerFile = pointerFile(defaultRoot)
        val pointer = pointerFile.toPath()
        if (target == null || samePath(target, defaultRoot)) {
            if (Files.exists(pointer, LinkOption.NOFOLLOW_LINKS) && NoFollowDelete.isLink(pointer)) {
                throw IOException("${pointerFile.path} is a symbolic link")
            }
            Files.deleteIfExists(pointer)
            return
        }
        val defaultRootPath = defaultRoot.toPath()
        if (Files.exists(defaultRootPath, LinkOption.NOFOLLOW_LINKS) && NoFollowDelete.isLink(defaultRootPath)) {
            throw IOException("${defaultRoot.path} is a symbolic link")
        }
        val createdRoot = !defaultRoot.exists() && defaultRoot.mkdirs()
        if (!defaultRoot.isDirectory) {
            throw IOException("Could not create ${defaultRoot.path}")
        }
        if (createdRoot) {
            DataFolderPrivacy.restrictToOwner(defaultRoot) {}
        }
        if (Files.exists(pointer, LinkOption.NOFOLLOW_LINKS) && NoFollowDelete.isLink(pointer)) {
            throw IOException("${pointerFile.path} is a symbolic link")
        }
        val tmp = File(defaultRoot, "$POINTER_FILE.tmp").toPath()
        try {
            val content = target.absoluteFile.normalize().path + "\n"
            Files.writeString(tmp, content, Charsets.UTF_8)
            DataFolderPrivacy.restrictFileToOwner(tmp.toFile()) {}
            try {
                Files.move(tmp, pointer, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(tmp, pointer, StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (e: Exception) {
            runCatching { Files.deleteIfExists(tmp) }
            throw e
        }
    }

    /**
     * Enables portable mode by ensuring [portableDir] exists and clearing any stale pointer file in
     * [defaultRoot].
     */
    fun enablePortable(portableDir: File, defaultRoot: File) {
        if (portableDir.exists() && !portableDir.isDirectory) {
            throw IOException("${portableDir.path} is not a folder")
        }
        val created = !portableDir.exists() && portableDir.mkdirs()
        if (!portableDir.isDirectory) {
            throw IOException("Could not create ${portableDir.path}")
        }
        if (created) {
            DataFolderPrivacy.restrictToOwner(portableDir) {}
        }
        writeConfigured(defaultRoot, null)
    }

    /**
     * Checks whether [folder] can be used as the data folder without creating it (creating a
     * non-existent portable folder before confirmation would silently enable portable mode).
     */
    fun check(folder: File, currentRoot: File): Verdict {
        if (isInside(folder, currentRoot)) return Verdict.InsideCurrent
        if (folder.exists() && !folder.isDirectory) return Verdict.NotWritable
        val probeDir = if (folder.isDirectory) {
            folder
        } else {
            generateSequence(folder.parentFile) { it.parentFile }
                .firstOrNull { it.exists() }
                ?.takeIf { it.isDirectory }
                ?: return Verdict.NotWritable
        }
        val writable = try {
            File.createTempFile(".zoukan-write-check", null, probeDir).delete()
        } catch (_: IOException) {
            false
        } catch (_: SecurityException) {
            false
        }
        if (!writable) return Verdict.NotWritable
        return Verdict.Ok(hasDatabase = File(folder, "zoukan.db").isFile)
    }

    /**
     * Applies [target] for the next start (`null` resets to [defaultRoot]). Cleans up an empty
     * pending [portableDir] when switching away from a portable target that was never booted into.
     */
    fun apply(target: File?, defaultRoot: File, portableDir: File?, currentRoot: File) {
        fun removeEmptyPendingPortable() {
            if (
                portableDir != null &&
                !samePath(portableDir, currentRoot) &&
                portableDir.isDirectory &&
                !NoFollowDelete.isLink(portableDir.toPath())
            ) {
                portableDir.delete()
            }
        }

        fun ensureNoShadowingPortableDir() {
            if (
                portableDir != null &&
                !samePath(portableDir, currentRoot) &&
                Files.exists(portableDir.toPath(), LinkOption.NOFOLLOW_LINKS)
            ) {
                throw IOException("Remove or move ${portableDir.path} first")
            }
        }

        if (target != null && portableDir != null && samePath(target, portableDir)) {
            enablePortable(portableDir, defaultRoot)
        } else if (target == null || samePath(target, defaultRoot)) {
            removeEmptyPendingPortable()
            ensureNoShadowingPortableDir()
            writeConfigured(defaultRoot, null)
        } else {
            if (target.exists() && !target.isDirectory) {
                throw IOException("${target.path} is not a folder")
            }
            val created = !target.exists() && target.mkdirs()
            if (!target.isDirectory) {
                throw IOException("Could not create ${target.path}")
            }
            if (created) {
                DataFolderPrivacy.restrictToOwner(target) {}
            }
            removeEmptyPendingPortable()
            ensureNoShadowingPortableDir()
            writeConfigured(defaultRoot, target)
        }
    }

    fun nextStartTarget(dirs: ZoukanDirs): NextTarget {
        if (dirs.source == DataFolderSource.OVERRIDE) {
            return NextTarget(dirs.root, DataFolderSource.OVERRIDE)
        }
        if (dirs.portableRoot != null && Files.isDirectory(dirs.portableRoot.toPath())) {
            return NextTarget(dirs.portableRoot.absoluteFile.normalize(), DataFolderSource.PORTABLE)
        }
        val configured = readConfigured(dirs.defaultRoot)
        if (configured != null) {
            return NextTarget(configured, DataFolderSource.CONFIGURED)
        }
        return NextTarget(dirs.defaultRoot.absoluteFile.normalize(), DataFolderSource.DEFAULT)
    }

    fun samePath(a: File, b: File, caseInsensitive: Boolean = Platform.current == Platform.WINDOWS): Boolean {
        val ca = canonicalOrNormalized(a).path
        val cb = canonicalOrNormalized(b).path
        return ca.equals(cb, ignoreCase = caseInsensitive)
    }

    fun isInside(candidate: File, parent: File): Boolean {
        val candPath = canonicalOrNormalized(candidate).toPath()
        val parentPath = canonicalOrNormalized(parent).toPath()
        return candPath != parentPath && candPath.startsWith(parentPath)
    }

    private fun canonicalOrNormalized(file: File): File {
        val abs = file.absoluteFile.normalize()
        if (abs.exists()) {
            return runCatching { abs.canonicalFile }.getOrElse { abs }
        }
        // Resolve the deepest existing ancestor so symlinks like /var -> /private/var match
        // even when the leaf directory has not been created yet.
        val parts = ArrayDeque<String>()
        var cur: File? = abs
        while (cur != null && !cur.exists()) {
            val name = cur.name
            if (name.isNotEmpty()) parts.addFirst(name)
            cur = cur.parentFile
        }
        val existing = cur ?: return abs
        val base: File = runCatching { existing.canonicalFile }.getOrElse { existing }
        return parts.fold(base) { acc, part -> File(acc, part) }
    }
}
