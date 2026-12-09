package zoukan.desktop

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import zoukan.desktop.testing.FileSystemSandbox
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions

class DataFolderLocationTest {

    @TempDir
    lateinit var temp: File

    private fun assumePosix() = assumeTrue("posix" in temp.toPath().fileSystem.supportedFileAttributeViews())

    private fun permissions(dirOrFile: File): String =
        PosixFilePermissions.toString(Files.getPosixFilePermissions(dirOrFile.toPath()))

    @Test
    fun `portableFolder resolves sibling data folder per platform only when packaged`() {
        DataFolderLocation.portableFolder(Platform.WINDOWS, packaged = false, appPath = "C:\\Zoukan\\Zoukan.exe") shouldBe null
        DataFolderLocation.portableFolder(Platform.WINDOWS, packaged = true, appPath = null) shouldBe null
        DataFolderLocation.portableFolder(Platform.WINDOWS, packaged = true, appPath = "  ") shouldBe null

        val winExe = File(temp, "app/Zoukan.exe")
        DataFolderLocation.portableFolder(Platform.WINDOWS, packaged = true, appPath = winExe.path) shouldBe
            File(temp, "app/data").absoluteFile

        val macExe = File(temp, "Apps/Zoukan.app/Contents/MacOS/Zoukan")
        DataFolderLocation.portableFolder(Platform.MACOS, packaged = true, appPath = macExe.path) shouldBe
            File(temp, "Apps/Zoukan-data").absoluteFile

        val linuxBin = File(temp, "Zoukan/bin/Zoukan")
        DataFolderLocation.portableFolder(Platform.LINUX, packaged = true, appPath = linuxBin.path) shouldBe
            File(temp, "Zoukan/data").absoluteFile
    }

    @Test
    fun `resolution precedence is override then portable then configured then default`() {
        val home = File(temp, "home")
        val roaming = File(home, "AppData/Roaming")
        val localAppData = File(home, "AppData/Local")
        val env = mapOf("APPDATA" to roaming.path, "LOCALAPPDATA" to localAppData.path)
        val defaultRoot = File(roaming, "Zoukan")
        val appExe = File(temp, "ZoukanApp/Zoukan.exe")
        val portableDir = File(temp, "ZoukanApp/data")
        val configuredDir = File(temp, "configured").apply { mkdirs() }
        val overrideDir = File(temp, "override")

        // 1. Default when nothing exists
        val defaultDirs = ZoukanDirs.default(Platform.WINDOWS, null, env::get, home.path, packaged = true, appPath = appExe.path)
        defaultDirs.root shouldBe defaultRoot
        defaultDirs.source shouldBe DataFolderSource.DEFAULT
        defaultDirs.hasLocalRoot shouldBe true
        defaultDirs.portableRoot shouldBe portableDir

        // 2. Configured wins over default, and on Windows keeps caches inside root
        DataFolderLocation.writeConfigured(defaultRoot, configuredDir)
        val configuredDirs = ZoukanDirs.default(Platform.WINDOWS, null, env::get, home.path, packaged = true, appPath = appExe.path)
        configuredDirs.root shouldBe configuredDir.absoluteFile.normalize()
        configuredDirs.source shouldBe DataFolderSource.CONFIGURED
        configuredDirs.hasLocalRoot shouldBe false
        configuredDirs.defaultRoot shouldBe defaultRoot

        // 3. Portable is ignored when unpackaged, even if directory exists
        portableDir.mkdirs()
        val unpackaged = ZoukanDirs.default(Platform.WINDOWS, null, env::get, home.path, packaged = false, appPath = appExe.path)
        unpackaged.source shouldBe DataFolderSource.CONFIGURED
        unpackaged.portableRoot shouldBe null

        // 4. Portable wins over configured when packaged and portable folder exists
        val portableDirs = ZoukanDirs.default(Platform.WINDOWS, null, env::get, home.path, packaged = true, appPath = appExe.path)
        portableDirs.root shouldBe portableDir.absoluteFile.normalize()
        portableDirs.source shouldBe DataFolderSource.PORTABLE
        portableDirs.hasLocalRoot shouldBe false
        portableDirs.defaultRoot shouldBe defaultRoot

        // 5. -Dzoukan.dataDir and ZOUKAN_DATA_DIR override everything
        val envOverride = ZoukanDirs.default(
            Platform.WINDOWS,
            null,
            (env + ("ZOUKAN_DATA_DIR" to overrideDir.path))::get,
            home.path,
            packaged = true,
            appPath = appExe.path,
        )
        envOverride.root shouldBe overrideDir.absoluteFile
        envOverride.source shouldBe DataFolderSource.OVERRIDE
        envOverride.hasLocalRoot shouldBe false

        val propDir = File(temp, "prop")
        val propOverride = ZoukanDirs.default(
            Platform.WINDOWS,
            propDir.path,
            (env + ("ZOUKAN_DATA_DIR" to overrideDir.path))::get,
            home.path,
            packaged = true,
            appPath = appExe.path,
        )
        propOverride.root shouldBe propDir.absoluteFile
        propOverride.source shouldBe DataFolderSource.OVERRIDE
    }

    @Test
    fun `readConfigured validates pointer file safely`() {
        val defaultRoot = File(temp, "default").apply { mkdirs() }
        val notes = mutableListOf<String>()
        val pointer = DataFolderLocation.pointerFile(defaultRoot)

        // Missing -> null, no notes
        DataFolderLocation.readConfigured(defaultRoot, notes::add) shouldBe null
        notes.shouldBeEmpty()

        // Blank -> null, no notes
        pointer.writeText("   \n")
        DataFolderLocation.readConfigured(defaultRoot, notes::add) shouldBe null
        notes.shouldBeEmpty()

        // Valid absolute path with UTF-8 BOM and whitespace
        val target = File(temp, "custom/sub/..").apply { File(temp, "custom").mkdirs() }
        pointer.writeText("\uFEFF  ${target.absolutePath}  \n")
        DataFolderLocation.readConfigured(defaultRoot, notes::add) shouldBe File(temp, "custom").absoluteFile.normalize()
        notes.shouldBeEmpty()

        // Same as default -> null
        pointer.writeText(defaultRoot.absolutePath)
        DataFolderLocation.readConfigured(defaultRoot, notes::add) shouldBe null
        notes.shouldBeEmpty()

        // Relative path -> ignored with note
        pointer.writeText("relative/path")
        DataFolderLocation.readConfigured(defaultRoot, notes::add) shouldBe null
        notes shouldHaveSize 1
        notes.clear()

        // Multiline -> ignored with note
        pointer.writeText("${File(temp, "a").absolutePath}\n${File(temp, "b").absolutePath}")
        DataFolderLocation.readConfigured(defaultRoot, notes::add) shouldBe null
        notes shouldHaveSize 1
        notes.clear()

        // NUL byte -> ignored with note
        pointer.writeText("${File(temp, "a").absolutePath}\u0000")
        DataFolderLocation.readConfigured(defaultRoot, notes::add) shouldBe null
        notes shouldHaveSize 1
        notes.clear()

        // Oversized (> 4096 bytes) -> ignored with note
        pointer.writeText(File(temp, "x".repeat(4200)).absolutePath)
        DataFolderLocation.readConfigured(defaultRoot, notes::add) shouldBe null
        notes shouldHaveSize 1
        notes.clear()
    }

    @Test
    fun `readConfigured and writeConfigured refuse symbolic links`() {
        assumePosix()
        val defaultRoot = File(temp, "default").apply { mkdirs() }
        val elsewhere = File(temp, "elsewhere.txt").apply { writeText(File(temp, "target").absolutePath) }
        val pointer = DataFolderLocation.pointerFile(defaultRoot)
        Files.createSymbolicLink(pointer.toPath(), elsewhere.toPath())

        val notes = mutableListOf<String>()
        DataFolderLocation.readConfigured(defaultRoot, notes::add) shouldBe null
        notes shouldHaveSize 1
        notes.single() shouldContain "symbolic link"

        runCatching { DataFolderLocation.writeConfigured(defaultRoot, File(temp, "new")) }.isFailure shouldBe true
        Files.isSymbolicLink(pointer.toPath()) shouldBe true
    }

    @Test
    fun `writeConfigured writes atomically with owner-only permissions and deletes on null or default`() {
        assumePosix()
        val defaultRoot = File(temp, "default")
        val target = File(temp, "custom")

        DataFolderLocation.writeConfigured(defaultRoot, target)

        val pointer = DataFolderLocation.pointerFile(defaultRoot)
        pointer.isFile shouldBe true
        permissions(pointer) shouldBe "rw-------"
        DataFolderLocation.readConfigured(defaultRoot) shouldBe target.absoluteFile.normalize()
        File(defaultRoot, "${DataFolderLocation.POINTER_FILE}.tmp").exists() shouldBe false

        DataFolderLocation.writeConfigured(defaultRoot, defaultRoot)
        pointer.exists() shouldBe false

        DataFolderLocation.writeConfigured(defaultRoot, target)
        pointer.isFile shouldBe true
        DataFolderLocation.writeConfigured(defaultRoot, null)
        pointer.exists() shouldBe false
    }

    @Test
    fun `check verifies writability, database presence, nesting, and does not create non-existent folders`() {
        val current = File(temp, "current").apply { mkdirs() }
        val insideExisting = File(current, "sub").apply { mkdirs() }
        val insideMissing = File(current, "a/b")

        DataFolderLocation.check(current, current) shouldBe DataFolderLocation.Verdict.Ok(hasDatabase = false)
        DataFolderLocation.check(insideExisting, current) shouldBe DataFolderLocation.Verdict.InsideCurrent
        DataFolderLocation.check(insideMissing, current) shouldBe DataFolderLocation.Verdict.InsideCurrent

        val file = File(temp, "not-a-dir").apply { writeText("x") }
        DataFolderLocation.check(file, current) shouldBe DataFolderLocation.Verdict.NotWritable
        DataFolderLocation.check(File(file, "child"), current) shouldBe DataFolderLocation.Verdict.NotWritable

        // Non-existent portable folder must NOT be created by check()
        val uncreatedPortable = File(temp, "app/data").apply { parentFile.mkdirs() }
        DataFolderLocation.check(uncreatedPortable, current) shouldBe DataFolderLocation.Verdict.Ok(hasDatabase = false)
        uncreatedPortable.exists() shouldBe false

        val existingWithDb = File(temp, "existing").apply { mkdirs() }
        File(existingWithDb, "zoukan.db").writeText("db")
        DataFolderLocation.check(existingWithDb, current) shouldBe DataFolderLocation.Verdict.Ok(hasDatabase = true)

        if (!System.getProperty("os.name").startsWith("Windows")) {
            assumeFalse(Platform.current == Platform.WINDOWS)
            val readonly = File(temp, "readonly").apply { mkdirs() }
            readonly.setWritable(false)
            try {
                DataFolderLocation.check(readonly, current) shouldBe DataFolderLocation.Verdict.NotWritable
            } finally {
                readonly.setWritable(true)
            }
        }
    }

    @Test
    fun `apply switches between custom, portable, and default and cleans up empty pending portable folder`() {
        val defaultRoot = File(temp, "default").apply { mkdirs() }
        val portableDir = File(temp, "app/data").apply { parentFile.mkdirs() }
        val customDir = File(temp, "custom")

        // Switch to custom
        DataFolderLocation.apply(customDir, defaultRoot, portableDir, defaultRoot)
        customDir.isDirectory shouldBe true
        DataFolderLocation.readConfigured(defaultRoot) shouldBe customDir.absoluteFile.normalize()

        // Switch to portable -> creates portableDir and clears pointer file
        DataFolderLocation.apply(portableDir, defaultRoot, portableDir, defaultRoot)
        portableDir.isDirectory shouldBe true
        DataFolderLocation.pointerFile(defaultRoot).exists() shouldBe false

        // Reset before restart -> removes empty pending portableDir
        DataFolderLocation.apply(null, defaultRoot, portableDir, defaultRoot)
        portableDir.exists() shouldBe false
        DataFolderLocation.pointerFile(defaultRoot).exists() shouldBe false

        // If portableDir holds files, resetting refuses to shadow it and leaves those files untouched
        portableDir.mkdirs()
        File(portableDir, "keep.txt").writeText("keep")
        runCatching { DataFolderLocation.apply(null, defaultRoot, portableDir, defaultRoot) }
            .exceptionOrNull()
            ?.let { it is IOException } shouldBe true
        File(portableDir, "keep.txt").readText() shouldBe "keep"
    }

    @Test
    fun `DataFolderPrivacy preserves permissions on existing chosen or portable folder and restricts newly created ones`() {
        assumePosix()
        val home = File(temp, "home")
        val appExe = File(temp, "app/Zoukan.exe").apply { parentFile.mkdirs() }
        val portableDir = File(temp, "app/data").apply { mkdirs() }
        Files.setPosixFilePermissions(portableDir.toPath(), PosixFilePermissions.fromString("rwxr-x---"))

        val dirs = ZoukanDirs.default(
            Platform.LINUX,
            null,
            mapOf("XDG_DATA_HOME" to File(home, ".local/share").path)::get,
            home.path,
            packaged = true,
            appPath = appExe.path,
        )
        dirs.source shouldBe DataFolderSource.PORTABLE
        DataFolderPrivacy.protect(dirs.create()) {}
        permissions(portableDir) shouldBe "rwxr-x---"

        // Newly created configured folder gets 0700
        val defaultRoot = File(home, ".local/share/zoukan")
        val freshConfigured = File(temp, "fresh-configured")
        DataFolderLocation.writeConfigured(defaultRoot, freshConfigured)
        val configuredDirs = ZoukanDirs.default(
            Platform.LINUX,
            null,
            mapOf("XDG_DATA_HOME" to File(home, ".local/share").path)::get,
            home.path,
            packaged = false,
        )
        configuredDirs.source shouldBe DataFolderSource.CONFIGURED
        DataFolderPrivacy.protect(configuredDirs.create()) {}
        permissions(freshConfigured) shouldBe "rwx------"
    }

    @Test
    fun `writeConfigured, enablePortable, and apply change nothing outside the app's folders`() {
        FileSystemSandbox.create(temp).use { sandbox ->
            val customTarget = File(sandbox.home, "app-data/CustomData")
            val portableTarget = File(sandbox.home, "app-data/PortableApp/data").apply { parentFile.mkdirs() }
            val symlinkPortable = File(sandbox.home, "app-data/LinkedPortable/data")
            sandbox.addAppFolder(customTarget)
            sandbox.addAppFolder(portableTarget)
            sandbox.addAppFolder(symlinkPortable.parentFile)
            val linked = sandbox.link(symlinkPortable, sandbox.userFolder) != null
            sandbox.record()

            DataFolderLocation.writeConfigured(sandbox.dataFolder, customTarget)
            DataFolderLocation.enablePortable(portableTarget, sandbox.dataFolder)
            DataFolderLocation.apply(null, sandbox.dataFolder, portableTarget, sandbox.dataFolder)
            DataFolderLocation.apply(customTarget, sandbox.dataFolder, portableTarget, sandbox.dataFolder)
            DataFolderLocation.apply(null, sandbox.dataFolder, portableTarget, sandbox.dataFolder)

            // A symlinked portable folder must fail without touching its target
            if (linked) {
                runCatching { DataFolderLocation.apply(null, sandbox.dataFolder, symlinkPortable, sandbox.dataFolder) }.isFailure shouldBe true
            }

            sandbox.assertNothingOutsideAppChanged()
        }
    }
}
