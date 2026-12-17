package zoukan.desktop.update

import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Label
import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import suwayomi.tachidesk.manga.impl.util.BytecodeEditor
import zoukan.desktop.app.SingleInstance
import zoukan.desktop.app.Version
import zoukan.desktop.launcher.LauncherCrypto
import zoukan.desktop.launcher.LauncherMain
import zoukan.desktop.launcher.LauncherManifest
import zoukan.desktop.launcher.LauncherPaths
import zoukan.desktop.launcher.LauncherVersion
import zoukan.desktop.testing.Await
import zoukan.desktop.testing.FileSystemSandbox
import zoukan.desktop.testing.TestHome
import zoukan.extension.ExtensionClassLoader
import zoukan.extension.JarContents
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URLClassLoader
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import java.util.jar.Attributes
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import java.util.jar.Manifest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class LauncherBootstrapTest {
    @TempDir
    lateinit var temp: File

    private val key = TestReleaseKey()
    private val javaExe = File(System.getProperty("java.home"), "bin/java").absolutePath

    private enum class AppMode { NORMAL, THROW_SYNC, EXIT_CRASH, CHECK_WAIT_PID, DELEGATE_PROBE }

    private data class ProcessResult(val exitCode: Int, val output: String)

    private fun runProcess(
        command: List<String>,
        env: Map<String, String> = emptyMap(),
        timeoutSeconds: Long = 30L,
    ): ProcessResult {
        val process = ProcessBuilder(TestHome.javaCommand(command, dataDir = false))
            .redirectErrorStream(true)
            .apply { environment().putAll(env) }
            .start()
        val output = process.inputStream.bufferedReader().readText()
        val finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS)
        if (!finished) {
            process.destroyForcibly()
            error("Child process timed out after ${timeoutSeconds}s; output:\n$output")
        }
        return ProcessResult(process.exitValue(), output)
    }

    private fun buildLauncherJar(
        dest: File,
        bundledVersion: String = "1.0.0",
        hostVersion: Int = 1,
        platform: String = PLATFORM_ID,
        mainClass: String = LauncherMain.EXPECTED_MAIN_CLASS,
        embedProperties: Boolean = true,
        embedKey: Boolean = true,
    ): File {
        dest.parentFile?.mkdirs()
        val launcherRoot = Path.of(LauncherMain::class.java.protectionDomain.codeSource.location.toURI())
        val manifest = Manifest().apply {
            mainAttributes[Attributes.Name.MANIFEST_VERSION] = "1.0"
            mainAttributes[Attributes.Name.MAIN_CLASS] = LauncherMain::class.java.name
        }
        JarOutputStream(dest.outputStream().buffered(), manifest).use { jos ->
            if (Files.isDirectory(launcherRoot)) {
                Files.walk(launcherRoot).use { stream ->
                    stream.filter { Files.isRegularFile(it) }.forEach { file ->
                        val rel = launcherRoot.relativize(file).toString().replace(File.separatorChar, '/')
                        if (rel.startsWith("zoukan/desktop/launcher/") && rel.endsWith(".class")) {
                            jos.putNextEntry(ZipEntry(rel))
                            jos.write(Files.readAllBytes(file))
                            jos.closeEntry()
                        }
                    }
                }
            } else {
                java.util.jar.JarFile(launcherRoot.toFile()).use { jf ->
                    jf.entries().asIterator().forEach { entry ->
                        if (!entry.isDirectory && entry.name.startsWith("zoukan/desktop/launcher/") && entry.name.endsWith(".class")) {
                            jos.putNextEntry(ZipEntry(entry.name))
                            jf.getInputStream(entry).use { it.copyTo(jos) }
                            jos.closeEntry()
                        }
                    }
                }
            }
            if (embedProperties) {
                jos.putNextEntry(ZipEntry("zoukan-launcher.properties"))
                jos.write(
                    "bundledVersion=$bundledVersion\nhostVersion=$hostVersion\nplatform=$platform\nmainClass=$mainClass\n"
                        .toByteArray(Charsets.UTF_8),
                )
                jos.closeEntry()
            }
            if (embedKey) {
                jos.putNextEntry(ZipEntry("zoukan-release-key.pem"))
                jos.write(key.publicKeyPem.toByteArray(Charsets.UTF_8))
                jos.closeEntry()
            }
        }
        return dest
    }

    private fun buildAppJar(
        dest: File,
        tag: String,
        mode: AppMode = AppMode.NORMAL,
        extraEntries: Map<String, ByteArray> = emptyMap(),
    ): File {
        dest.parentFile?.mkdirs()
        val mainBytes = emitMainKtClass(tag, mode)
        ZipOutputStream(dest.outputStream().buffered()).use { zos ->
            zos.putNextEntry(ZipEntry("zoukan/desktop/MainKt.class").apply { time = 0L })
            zos.write(mainBytes)
            zos.closeEntry()
            for ((name, bytes) in extraEntries) {
                zos.putNextEntry(ZipEntry(name).apply { time = 0L })
                zos.write(bytes)
                zos.closeEntry()
            }
        }
        return dest
    }

    private fun writeSignedVersion(
        hotDir: File,
        version: String,
        jars: List<Pair<String, File>>,
        platform: String = PLATFORM_ID,
        minHostVersion: Int = 1,
        mainClass: String = LauncherMain.EXPECTED_MAIN_CLASS,
        copyJarsToCache: Boolean = true,
    ): String {
        val manifestName = "Zoukan-$version-$platform-manifest.json"
        val entries = jars.map { (name, file) ->
            val sha = LauncherCrypto.sha256Hex(file.toPath())
            if (copyJarsToCache) {
                val cached = File(hotDir, "jars/$sha.jar").apply { parentFile.mkdirs() }
                if (!cached.exists()) file.copyTo(cached)
            }
            LauncherManifest.JarEntry(name, sha, file.length(), "app")
        }
        val manifest = LauncherManifest.Manifest(
            1,
            version,
            platform,
            minHostVersion,
            mainClass,
            "Zoukan-$version-$platform-app.zip",
            null,
            entries,
        )
        val manifestBytes = LauncherManifest.toJson(manifest).toByteArray(Charsets.UTF_8)
        val vDir = File(hotDir, "versions/$version").apply { mkdirs() }
        File(vDir, manifestName).writeBytes(manifestBytes)
        File(vDir, "$manifestName.sig").writeBytes(key.sign(manifestName, manifestBytes))
        return manifestName
    }

    private fun readState(hotDir: File): LauncherManifest.State =
        LauncherManifest.loadState(File(hotDir, "state.json").toPath())

    private fun writeState(hotDir: File, state: LauncherManifest.State) {
        LauncherManifest.writeStateAtomic(File(hotDir, "state.json").toPath(), state)
    }

    private fun launchChild(
        launcherJar: File,
        hotDir: File,
        bundledDir: File,
        jvmProps: Map<String, String> = emptyMap(),
        appArgs: List<String> = emptyList(),
    ): ProcessResult {
        val cmd = buildList {
            add(javaExe)
            add("-Dzoukan.hotUpdateDir=${hotDir.absolutePath}")
            add("-Dzoukan.bundledDir=${bundledDir.absolutePath}")
            for ((k, v) in jvmProps) {
                add("-D$k=$v")
            }
            add("-cp")
            add(launcherJar.absolutePath)
            add(LauncherMain::class.java.name)
            addAll(appArgs)
        }
        return runProcess(cmd)
    }

    // -----------------------------------------------------------------------------------------
    // 1. Bundled fallback when state.json is absent, corrupt, or symlink
    // -----------------------------------------------------------------------------------------

    @Test
    fun `boots bundled when state json is absent, corrupt, or a symlink`() {
        FileSystemSandbox.create(temp).use { sandbox ->
            val appDir = File(sandbox.dataFolder, "app-layout")
            val launcherJar = buildLauncherJar(File(appDir, "app/zoukan-launcher.jar"), bundledVersion = "1.0.0")
            val bundled = File(appDir, "bundled").apply { mkdirs() }
            buildAppJar(File(bundled, "app.jar"), tag = "BUNDLED:1.0.0")

            // A: state.json absent (also exercises parent/bundled relative lookup when bundledDir omitted)
            val hotA = File(sandbox.dataFolder, "hot-absent").apply { mkdirs() }
            val resAbsent = runProcess(
                listOf(javaExe, "-Dzoukan.hotUpdateDir=${hotA.absolutePath}", "-cp", launcherJar.absolutePath, LauncherMain::class.java.name),
            )
            resAbsent.exitCode shouldBe 0
            resAbsent.output shouldContain "BOOT:BUNDLED:1.0.0|active=1.0.0|trial=null|bundled=1.0.0|host=1|cl=java.net.URLClassLoader|platformParent=true|"

            // B: state.json corrupt
            val hotB = File(sandbox.dataFolder, "hot-corrupt").apply { mkdirs() }
            File(hotB, "state.json").writeText("{corrupt-json")
            val resCorrupt = launchChild(launcherJar, hotB, bundled)
            resCorrupt.exitCode shouldBe 0
            resCorrupt.output shouldContain "BOOT:BUNDLED:1.0.0|"

            // C: state.json as symlink to outside file
            if (sandbox.symlinksSupported) {
                val hotC = File(sandbox.dataFolder, "hot-symlink").apply { mkdirs() }
                val outside = File(sandbox.userFolder, "fake-state.json").apply {
                    writeText(LauncherManifest.toJson(LauncherManifest.State("9.9.9", "x.json", null, null, null, null, null, null, 0, listOf())))
                }
                sandbox.link(File(hotC, "state.json"), outside)!!
                sandbox.record()
                val resLink = launchChild(launcherJar, hotC, bundled)
                resLink.exitCode shouldBe 0
                resLink.output shouldContain "BOOT:BUNDLED:1.0.0|"
                sandbox.assertNothingOutsideAppChanged()
            }
        }
    }

    // -----------------------------------------------------------------------------------------
    // 2. Pending -> trial promotion, URLClassLoader isolation, and confirmBootSuccess
    // -----------------------------------------------------------------------------------------

    @Test
    fun `promotes pending to trial, loads new JAR in URLClassLoader with platform parent, and confirmBootSuccess promotes to active`() {
        val launcherJar = buildLauncherJar(File(temp, "launcher.jar"), bundledVersion = "1.0.0")
        val bundled = File(temp, "bundled").apply { mkdirs() }
        val hotDir = File(temp, "hot").apply { mkdirs() }

        buildAppJar(File(bundled, "app.jar"), tag = "BUNDLED:1.0.0")
        val hotAppJar = buildAppJar(File(temp, "work/hot-1.1.0.jar"), tag = "HOT:1.1.0")
        val manifestName = writeSignedVersion(hotDir, "1.1.0", listOf("app.jar" to hotAppJar))
        writeState(hotDir, LauncherManifest.State(null, null, null, null, "1.1.0", manifestName, null, null, 0, listOf()))

        val res = launchChild(launcherJar, hotDir, bundled, appArgs = listOf("hello", "world"))
        res.exitCode shouldBe 0
        res.output shouldContain "BOOT:HOT:1.1.0|active=1.1.0|trial=1.1.0|bundled=1.0.0|host=1|"
        res.output shouldContain "cl=java.net.URLClassLoader|platformParent=true|args=hello,world"

        val postLaunchState = readState(hotDir)
        postLaunchState.pendingVersion.shouldBeNull()
        postLaunchState.trialVersion shouldBe "1.1.0"
        postLaunchState.trialFailures shouldBe 1

        // Confirm boot success -> promotes trialVersion -> activeVersion and resets trialFailures
        val store = HotUpdateStore(
            dir = hotDir,
            bundledDir = bundled,
            platformId = PLATFORM_ID,
            hostVersion = 1,
            releaseSignature = key.verifier,
        )
        store.confirmBootSuccess(trialVersionProp = "1.1.0", bootedVersion = Version.parse("1.1.0")!!)
        val confirmed = readState(hotDir)
        confirmed.activeVersion shouldBe "1.1.0"
        confirmed.activeManifestName shouldBe manifestName
        confirmed.trialVersion.shouldBeNull()
        confirmed.trialFailures shouldBe 0

        // Subsequent launch boots 1.1.0 as active (not trial)
        val res2 = launchChild(launcherJar, hotDir, bundled)
        res2.exitCode shouldBe 0
        res2.output shouldContain "BOOT:HOT:1.1.0|active=1.1.0|trial=null|"
    }

    // -----------------------------------------------------------------------------------------
    // 3. ExtensionClassLoader delegates to host URLClassLoader
    // -----------------------------------------------------------------------------------------

    @Test
    fun `ExtensionClassLoader resolves host-only classes from launcher URLClassLoader`() {
        val launcherJar = buildLauncherJar(File(temp, "launcher.jar"), bundledVersion = "1.0.0")
        val bundled = File(temp, "bundled").apply { mkdirs() }
        val hotDir = File(temp, "hot").apply { mkdirs() }

        // Put a dummy bundled app.jar and copy required runtime JARs for ExtensionClassLoader into bundled/
        val depJars = listOf(
            packageCodeSourceJar(ExtensionClassLoader::class.java, File(bundled, "extension-jvm.jar")),
            packageCodeSourceJar(BytecodeEditor::class.java, File(bundled, "android-compat.jar")),
            packageCodeSourceJar(Unit::class.java, File(bundled, "kotlin-stdlib.jar")),
            packageCodeSourceJar(io.github.oshai.kotlinlogging.KotlinLogging::class.java, File(bundled, "kotlin-logging.jar")),
            packageCodeSourceJar(org.slf4j.LoggerFactory::class.java, File(bundled, "slf4j-api.jar")),
            packageCodeSourceJar(org.objectweb.asm.ClassVisitor::class.java, File(bundled, "asm.jar")),
            packageCodeSourceJar(org.objectweb.asm.commons.ClassRemapper::class.java, File(bundled, "asm-commons.jar")),
        )
        buildAppJar(File(bundled, "app.jar"), tag = "BUNDLED:1.0.0")

        // Hot-updated app.jar contains MainKt -> HostExtensionProbe, HostOnlyMarker, and /ext-child.class
        val probeBytes = HostExtensionProbe::class.java.classLoader
            .getResourceAsStream("zoukan/desktop/update/HostExtensionProbe.class")!!
            .use { it.readBytes() }
        val hotAppJar = buildAppJar(
            File(temp, "work/hot-probe.jar"),
            tag = "PROBE",
            mode = AppMode.DELEGATE_PROBE,
            extraEntries = mapOf(
                "zoukan/desktop/update/HostExtensionProbe.class" to probeBytes,
                "zoukan/desktop/HostOnlyMarker.class" to emitHostOnlyMarkerClass(),
                "ext-child.class" to emitExtChildProbeClass(),
            ),
        )
        val manifestJars = listOf("app.jar" to hotAppJar) + depJars.map { it.name to it }
        val manifestName = writeSignedVersion(hotDir, "1.1.0", manifestJars)
        writeState(hotDir, LauncherManifest.State("1.1.0", manifestName, null, null, null, null, null, null, 0, listOf()))

        val res = launchChild(launcherJar, hotDir, bundled)
        res.exitCode shouldBe 0
        res.output shouldContain "EXT_CLASSLOADER_OK:host-ok-from-url-classloader"
    }

    // -----------------------------------------------------------------------------------------
    // 4. Crash rollback (synchronous throw + repeated exit(1) crashes)
    // -----------------------------------------------------------------------------------------

    @Test
    fun `synchronous throw on trialVersion immediately rolls back to previousVersion or bundled in the same startup`() {
        val launcherJar = buildLauncherJar(File(temp, "launcher.jar"), bundledVersion = "1.0.0")
        val bundled = File(temp, "bundled").apply { mkdirs() }
        buildAppJar(File(bundled, "app.jar"), tag = "BUNDLED:1.0.0")

        // Case A: previousVersion (1.1.0) exists -> rolls back to 1.1.0 in the same startup
        val hotA = File(temp, "hot-prev").apply { mkdirs() }
        val prevJar = buildAppJar(File(temp, "work/prev.jar"), tag = "PREV:1.1.0")
        val badJar = buildAppJar(File(temp, "work/bad-sync.jar"), tag = "BAD:1.2.0", mode = AppMode.THROW_SYNC)
        val prevManifest = writeSignedVersion(hotA, "1.1.0", listOf("app.jar" to prevJar))
        val badManifest = writeSignedVersion(hotA, "1.2.0", listOf("app.jar" to badJar))
        writeState(hotA, LauncherManifest.State("1.1.0", prevManifest, null, null, "1.2.0", badManifest, null, null, 0, listOf()))

        val resA = launchChild(launcherJar, hotA, bundled)
        resA.exitCode shouldBe 0
        resA.output shouldContain "BOOT_THROW:BAD:1.2.0"
        resA.output shouldContain "BOOT:PREV:1.1.0|active=1.1.0|trial=null|"
        readState(hotA).let {
            it.activeVersion shouldBe "1.1.0"
            it.trialVersion.shouldBeNull()
            it.failedVersions shouldContain "1.2.0"
        }

        // Case B: no previousVersion -> rolls back to bundled in the same startup
        val hotB = File(temp, "hot-bundled").apply { mkdirs() }
        val badManifestB = writeSignedVersion(hotB, "1.2.0", listOf("app.jar" to badJar))
        writeState(hotB, LauncherManifest.State(null, null, null, null, "1.2.0", badManifestB, null, null, 0, listOf()))

        val resB = launchChild(launcherJar, hotB, bundled)
        resB.exitCode shouldBe 0
        resB.output shouldContain "BOOT_THROW:BAD:1.2.0"
        resB.output shouldContain "BOOT:BUNDLED:1.0.0|active=1.0.0|trial=null|"
        readState(hotB).let {
            it.activeVersion.shouldBeNull()
            it.trialVersion.shouldBeNull()
            it.failedVersions shouldContain "1.2.0"
        }
    }

    @Test
    fun `process crashes on trialVersion roll back automatically after MAX_TRIAL_FAILURES crashes`() {
        val launcherJar = buildLauncherJar(File(temp, "launcher.jar"), bundledVersion = "1.0.0")
        val bundled = File(temp, "bundled").apply { mkdirs() }
        buildAppJar(File(bundled, "app.jar"), tag = "BUNDLED:1.0.0")

        // With previousVersion 1.1.0
        val hotA = File(temp, "hot-crash-prev").apply { mkdirs() }
        val prevJar = buildAppJar(File(temp, "work/prev2.jar"), tag = "PREV:1.1.0")
        val crashJar = buildAppJar(File(temp, "work/crash.jar"), tag = "CRASH:1.2.0", mode = AppMode.EXIT_CRASH)
        val prevManifest = writeSignedVersion(hotA, "1.1.0", listOf("app.jar" to prevJar))
        val crashManifest = writeSignedVersion(hotA, "1.2.0", listOf("app.jar" to crashJar))
        writeState(hotA, LauncherManifest.State("1.1.0", prevManifest, null, null, "1.2.0", crashManifest, null, null, 0, listOf()))

        // Crash 1 & Crash 2 (MAX_TRIAL_FAILURES = 2)
        repeat(LauncherMain.MAX_TRIAL_FAILURES) { attempt ->
            val crashRes = launchChild(launcherJar, hotA, bundled)
            crashRes.exitCode shouldBe 1
            crashRes.output shouldContain "BOOT_CRASH:CRASH:1.2.0"
            readState(hotA).trialFailures shouldBe (attempt + 1)
        }

        // Launch 3 automatically rolls back to 1.1.0 without invoking CRASH:1.2.0
        val recoveredA = launchChild(launcherJar, hotA, bundled)
        recoveredA.exitCode shouldBe 0
        recoveredA.output shouldContain "BOOT:PREV:1.1.0|active=1.1.0|trial=null|"
        (recoveredA.output.contains("BOOT_CRASH:CRASH:1.2.0")) shouldBe false
        readState(hotA).let {
            it.activeVersion shouldBe "1.1.0"
            it.trialVersion.shouldBeNull()
            it.trialFailures shouldBe 0
            it.failedVersions shouldContain "1.2.0"
        }

        // Without previousVersion -> rolls back to bundled
        val hotB = File(temp, "hot-crash-bundled").apply { mkdirs() }
        val crashManifestB = writeSignedVersion(hotB, "1.2.0", listOf("app.jar" to crashJar))
        writeState(hotB, LauncherManifest.State(null, null, null, null, "1.2.0", crashManifestB, null, null, 0, listOf()))

        repeat(LauncherMain.MAX_TRIAL_FAILURES) {
            launchChild(launcherJar, hotB, bundled).exitCode shouldBe 1
        }
        val recoveredB = launchChild(launcherJar, hotB, bundled)
        recoveredB.exitCode shouldBe 0
        recoveredB.output shouldContain "BOOT:BUNDLED:1.0.0|"
        (recoveredB.output.contains("BOOT_CRASH:CRASH:1.2.0")) shouldBe false
        readState(hotB).failedVersions shouldContain "1.2.0"
    }

    // -----------------------------------------------------------------------------------------
    // 5. Launch-time tamper defense & symlink/reparse-point refusal
    // -----------------------------------------------------------------------------------------

    @Test
    fun `tampered jar, manifest, or sig on disk causes LauncherMain to reject candidate and fall back cleanly`() {
        val launcherJar = buildLauncherJar(File(temp, "launcher.jar"), bundledVersion = "1.0.0")
        val bundled = File(temp, "bundled").apply { mkdirs() }
        buildAppJar(File(bundled, "app.jar"), tag = "BUNDLED:1.0.0")

        val prevJar = buildAppJar(File(temp, "work/prev-ok.jar"), tag = "PREV:1.1.0")
        val activeJar = buildAppJar(File(temp, "work/active-tamper.jar"), tag = "HOT:1.2.0")

        fun seedCase(name: String, corrupt: (File, String, String) -> Unit): ProcessResult {
            val hotDir = File(temp, "tamper-$name").apply { mkdirs() }
            val prevManifest = writeSignedVersion(hotDir, "1.1.0", listOf("app.jar" to prevJar))
            val activeManifest = writeSignedVersion(hotDir, "1.2.0", listOf("app.jar" to activeJar))
            writeState(
                hotDir,
                LauncherManifest.State("1.2.0", activeManifest, "1.1.0", prevManifest, null, null, null, null, 0, listOf()),
            )
            val activeSha = LauncherCrypto.sha256Hex(activeJar.toPath())
            corrupt(hotDir, activeManifest, activeSha)
            return launchChild(launcherJar, hotDir, bundled)
        }

        // Flip 1 byte in cached jars/<sha>.jar
        seedCase("jar") { hotDir, _, sha ->
            val f = File(hotDir, "jars/$sha.jar")
            f.writeBytes(f.readBytes().also { it[it.size / 2] = (it[it.size / 2].toInt() xor 0x01).toByte() })
        }.let {
            it.exitCode shouldBe 0
            it.output shouldContain "BOOT:PREV:1.1.0|"
            (it.output.contains("HOT:1.2.0")) shouldBe false
        }

        // Flip 1 byte in versions/<v>/<manifest>
        seedCase("manifest") { hotDir, activeManifest, _ ->
            val f = File(hotDir, "versions/1.2.0/$activeManifest")
            f.writeBytes(f.readBytes().also { it[2] = (it[2].toInt() xor 0x01).toByte() })
        }.let {
            it.exitCode shouldBe 0
            it.output shouldContain "BOOT:PREV:1.1.0|"
        }

        // Flip 1 byte in versions/<v>/<manifest>.sig
        seedCase("sig") { hotDir, activeManifest, _ ->
            val f = File(hotDir, "versions/1.2.0/$activeManifest.sig")
            f.writeBytes(f.readBytes().also { it[0] = (it[0].toInt() xor 0x01).toByte() })
        }.let {
            it.exitCode shouldBe 0
            it.output shouldContain "BOOT:PREV:1.1.0|"
        }
    }

    @Test
    fun `symlink or Windows junction in versions or jars is refused at launch time`() {
        FileSystemSandbox.create(temp).use { sandbox ->
            val launcherJar = buildLauncherJar(File(sandbox.dataFolder, "launcher.jar"), bundledVersion = "1.0.0")
            val bundled = File(sandbox.dataFolder, "bundled").apply { mkdirs() }
            buildAppJar(File(bundled, "app.jar"), tag = "BUNDLED:1.0.0")
            val hotAppJar = buildAppJar(File(sandbox.dataFolder, "work/hot-1.1.0.jar"), tag = "HOT:1.1.0")
            val sha = LauncherCrypto.sha256Hex(hotAppJar.toPath())

            if (sandbox.symlinksSupported) {
                val hotSym = File(sandbox.dataFolder, "hot-sym").apply { mkdirs() }
                val outsideJar = File(sandbox.userFolder, "outside.jar").apply { writeBytes(hotAppJar.readBytes()) }
                val manifestName = writeSignedVersion(hotSym, "1.1.0", listOf("app.jar" to hotAppJar), copyJarsToCache = false)
                File(hotSym, "jars").mkdirs()
                sandbox.link(File(hotSym, "jars/$sha.jar"), outsideJar)!!
                writeState(hotSym, LauncherManifest.State("1.1.0", manifestName, null, null, null, null, null, null, 0, listOf()))

                sandbox.record()
                val res = launchChild(launcherJar, hotSym, bundled)
                res.exitCode shouldBe 0
                res.output shouldContain "BOOT:BUNDLED:1.0.0|"
                sandbox.assertNothingOutsideAppChanged()

                // Symlink manifest
                val hotSymManifest = File(sandbox.dataFolder, "hot-sym-man").apply { mkdirs() }
                val outsideManifest = File(sandbox.userFolder, "outside-manifest.json")
                val m2 = writeSignedVersion(hotSymManifest, "1.1.0", listOf("app.jar" to hotAppJar))
                val realManifest = File(hotSymManifest, "versions/1.1.0/$m2")
                outsideManifest.writeBytes(realManifest.readBytes())
                realManifest.delete()
                sandbox.link(realManifest, outsideManifest)!!
                writeState(hotSymManifest, LauncherManifest.State("1.1.0", m2, null, null, null, null, null, null, 0, listOf()))
                sandbox.record()
                val resMan = launchChild(launcherJar, hotSymManifest, bundled)
                resMan.exitCode shouldBe 0
                resMan.output shouldContain "BOOT:BUNDLED:1.0.0|"
                sandbox.assertNothingOutsideAppChanged()
            }

            if (IS_WINDOWS) {
                val hotJunc = File(sandbox.dataFolder, "hot-junc").apply { mkdirs() }
                val m = writeSignedVersion(hotJunc, "1.1.0", listOf("app.jar" to hotAppJar), copyJarsToCache = false)
                val outsideJars = File(sandbox.userFolder, "outside-jars").apply { mkdirs() }
                File(outsideJars, "$sha.jar").writeBytes(hotAppJar.readBytes())
                val jarsLink = File(hotJunc, "jars")
                assumeTrue(createJunction(jarsLink, outsideJars), "mklink /J failed")
                writeState(hotJunc, LauncherManifest.State("1.1.0", m, null, null, null, null, null, null, 0, listOf()))

                sandbox.record()
                val resJunc = launchChild(launcherJar, hotJunc, bundled)
                resJunc.exitCode shouldBe 0
                resJunc.output shouldContain "BOOT:BUNDLED:1.0.0|"
                sandbox.assertNothingOutsideAppChanged()
            }
        }
    }

    // -----------------------------------------------------------------------------------------
    // 6. Bundled upgrade wins
    // -----------------------------------------------------------------------------------------

    @Test
    fun `bundled upgrade wins when bundledVersion is equal to or newer than active, pending, or trial versions`() {
        val launcherJar = buildLauncherJar(File(temp, "launcher.jar"), bundledVersion = "2.0.0")
        val bundled = File(temp, "bundled").apply { mkdirs() }
        buildAppJar(File(bundled, "app.jar"), tag = "BUNDLED:2.0.0")

        val oldJar = buildAppJar(File(temp, "work/old.jar"), tag = "HOT:OLD")

        for (candidateVersion in listOf("1.9.0", "2.0.0")) {
            val hotDir = File(temp, "hot-upgrade-$candidateVersion").apply { mkdirs() }
            val m = writeSignedVersion(hotDir, candidateVersion, listOf("app.jar" to oldJar))
            writeState(hotDir, LauncherManifest.State(candidateVersion, m, null, null, candidateVersion, m, null, null, 0, listOf()))

            val res = launchChild(launcherJar, hotDir, bundled)
            res.exitCode shouldBe 0
            res.output shouldContain "BOOT:BUNDLED:2.0.0|active=2.0.0|trial=null|bundled=2.0.0|"
            (res.output.contains("HOT:OLD")) shouldBe false
        }
    }

    // -----------------------------------------------------------------------------------------
    // 7. LauncherPaths precedence
    // -----------------------------------------------------------------------------------------

    @Test
    fun `LauncherPaths precedence covers hotUpdateDir, dataDir, ZOUKAN_DATA_DIR, portable, data-folder txt, and platform defaults`() {
        val home = File(temp, "home")
        val roaming = File(home, "AppData/Roaming")
        val localAppData = File(home, "AppData/Local")
        val env = mapOf("APPDATA" to roaming.path, "LOCALAPPDATA" to localAppData.path)
        val defaultRoot = LauncherPaths.platformDefaultRoot("Windows 11", env::get, home.path).toFile()
        val winExe = File(temp, "WinApp/Zoukan.exe")
        val portableWin = File(temp, "WinApp/data")
        val configuredDir = File(temp, "configured-data").apply { mkdirs() }

        // 1. Platform default (Windows, macOS, Linux)
        LauncherPaths.resolveHotUpdatesDir("Windows 11", null, null, env::get, home.path, true, winExe.path) shouldBe
            File(localAppData, "Zoukan-local/app-updates").toPath().toAbsolutePath().normalize()
        LauncherPaths.resolveHotUpdatesDir("Mac OS X", null, null, { null }, home.path, false, null) shouldBe
            File(home, "Library/Application Support/Zoukan/app-updates").toPath().toAbsolutePath().normalize()
        val xdg = File(temp, "xdg")
        LauncherPaths.resolveHotUpdatesDir("Linux", null, null, mapOf("XDG_DATA_HOME" to xdg.path)::get, home.path, false, null) shouldBe
            File(xdg, "zoukan/app-updates").toPath().toAbsolutePath().normalize()

        // 2. data-folder.txt (with BOM + spaces)
        defaultRoot.mkdirs()
        val pointer = File(defaultRoot, LauncherPaths.POINTER_FILE_NAME)
        pointer.writeText("\uFEFF  ${configuredDir.absolutePath}  ", Charsets.UTF_8)
        LauncherPaths.resolveHotUpdatesDir("Windows 11", null, null, env::get, home.path, false, winExe.path) shouldBe
            File(configuredDir, "app-updates").toPath().toAbsolutePath().normalize()

        // Reject invalid data-folder.txt values -> falls back to platform default
        for (badContent in listOf(
            "relative/path",
            "${configuredDir.absolutePath}\n${configuredDir.absolutePath}",
            "${configuredDir.absolutePath}\u0000",
            File(temp, "x".repeat(4200)).absolutePath,
            defaultRoot.absolutePath,
            "   ",
        )) {
            pointer.writeText(badContent, Charsets.UTF_8)
            LauncherPaths.resolveHotUpdatesDir("Windows 11", null, null, env::get, home.path, false, winExe.path) shouldBe
                File(localAppData, "Zoukan-local/app-updates").toPath().toAbsolutePath().normalize()
        }

        // Symlinked data-folder.txt refused
        FileSystemSandbox.create(temp).use { sandbox ->
            if (sandbox.symlinksSupported) {
                val linkHome = File(sandbox.dataFolder, "link-home")
                val linkRoaming = File(linkHome, "AppData/Roaming")
                val linkLocal = File(linkHome, "AppData/Local")
                val linkEnv = mapOf("APPDATA" to linkRoaming.path, "LOCALAPPDATA" to linkLocal.path)
                val linkDefaultRoot = File(linkRoaming, "Zoukan").apply { mkdirs() }
                val outside = File(sandbox.userFolder, "ptr.txt").apply { writeText(configuredDir.absolutePath) }
                sandbox.link(File(linkDefaultRoot, LauncherPaths.POINTER_FILE_NAME), outside)!!
                sandbox.record()
                LauncherPaths.resolveHotUpdatesDir("Windows 11", null, null, linkEnv::get, linkHome.path, false, null) shouldBe
                    File(linkLocal, "Zoukan-local/app-updates").toPath().toAbsolutePath().normalize()
                sandbox.assertNothingOutsideAppChanged()
            }
        }

        // Restore valid pointer, then verify portable wins when packaged=true and portable dir exists
        pointer.writeText(configuredDir.absolutePath, Charsets.UTF_8)
        portableWin.mkdirs()
        LauncherPaths.resolveHotUpdatesDir("Windows 11", null, null, env::get, home.path, false, winExe.path) shouldBe
            File(configuredDir, "app-updates").toPath().toAbsolutePath().normalize()
        LauncherPaths.resolveHotUpdatesDir("Windows 11", null, null, env::get, home.path, true, winExe.path) shouldBe
            File(portableWin, "app-updates").toPath().toAbsolutePath().normalize()

        // macOS and Linux portable folders
        val macExe = File(temp, "Apps/Zoukan.app/Contents/MacOS/Zoukan")
        val macPortable = File(temp, "Apps/Zoukan-data").apply { mkdirs() }
        LauncherPaths.resolveHotUpdatesDir("Mac OS X", null, null, { null }, home.path, true, macExe.path) shouldBe
            File(macPortable, "app-updates").toPath().toAbsolutePath().normalize()
        val linuxExe = File(temp, "Opt/Zoukan/bin/Zoukan")
        val linuxPortable = File(temp, "Opt/Zoukan/data").apply { mkdirs() }
        LauncherPaths.resolveHotUpdatesDir("Linux", null, null, { null }, home.path, true, linuxExe.path) shouldBe
            File(linuxPortable, "app-updates").toPath().toAbsolutePath().normalize()

        // 3. ZOUKAN_DATA_DIR & -Dzoukan.dataDir win over portable
        val envData = File(temp, "env-data")
        val propData = File(temp, "prop-data")
        val directHot = File(temp, "direct-hot")
        LauncherPaths.resolveHotUpdatesDir(
            "Windows 11",
            null,
            null,
            (env + ("ZOUKAN_DATA_DIR" to envData.path))::get,
            home.path,
            true,
            winExe.path,
        ) shouldBe File(envData, "app-updates").toPath().toAbsolutePath().normalize()

        LauncherPaths.resolveHotUpdatesDir(
            "Windows 11",
            null,
            propData.path,
            (env + ("ZOUKAN_DATA_DIR" to envData.path))::get,
            home.path,
            true,
            winExe.path,
        ) shouldBe File(propData, "app-updates").toPath().toAbsolutePath().normalize()

        // 4. -Dzoukan.hotUpdateDir wins over everything
        LauncherPaths.resolveHotUpdatesDir(
            "Windows 11",
            directHot.path,
            propData.path,
            (env + ("ZOUKAN_DATA_DIR" to envData.path))::get,
            home.path,
            true,
            winExe.path,
        ) shouldBe directHot.toPath().toAbsolutePath().normalize()

        // LauncherVersion sanity
        LauncherVersion.parse("1.2.3") shouldBe LauncherVersion.parse("v1.2.3")
        LauncherVersion.parse("1.2.3")!!.compareTo(LauncherVersion.parse("v1.2.3.0")!!) shouldBe 0
        (LauncherVersion.parse("1.10.0")!! > LauncherVersion.parse("1.9.9")!!) shouldBe true
        LauncherVersion.parse("1.9999999999999999999").shouldBeNull()
    }

    // -----------------------------------------------------------------------------------------
    // 8. --wait-pid <pid>
    // -----------------------------------------------------------------------------------------

    @Test
    fun `wait-pid waits for target PID to exit and strips wait-pid arguments before forwarding remaining args`() {
        // Unit parsing checks
        LauncherMain.parseWaitPid(arrayOf("--wait-pid", "1234", "arg1", "arg2")).let {
            it.waitPid() shouldBe 1234L
            it.remainingArgs().toList() shouldBe listOf("arg1", "arg2")
        }
        LauncherMain.parseWaitPid(arrayOf("--wait-pid=5678", "x")).let {
            it.waitPid() shouldBe 5678L
            it.remainingArgs().toList() shouldBe listOf("x")
        }

        // Real child JVM wait-pid test
        val blockerJar = buildWaitBlockerJar(File(temp, "wait-blocker.jar"))
        val blockerAliveFile = File(temp, "blocker-alive.txt")
        val blockerCmd = TestHome.javaCommand(
            listOf(javaExe, "-cp", blockerJar.absolutePath, "zoukan.desktop.WaitBlocker", blockerAliveFile.absolutePath),
            dataDir = false,
        )
        val blocker = ProcessBuilder(blockerCmd).redirectErrorStream(false).start()
        try {
            val readyLine = blocker.inputStream.bufferedReader().readLine()
            if (readyLine != "BLOCKER_READY") {
                val err = blocker.errorStream.bufferedReader().readText()
                error("WaitBlocker failed to start (stdout=$readyLine, stderr=$err)")
            }
            blockerAliveFile.isFile shouldBe true

            val launcherJar = buildLauncherJar(File(temp, "launcher.jar"), bundledVersion = "1.0.0")
            val bundled = File(temp, "bundled").apply { mkdirs() }
            val hotDir = File(temp, "hot-wait").apply { mkdirs() }
            buildAppJar(File(bundled, "app.jar"), tag = "WAIT", mode = AppMode.CHECK_WAIT_PID)

            val waiterCmd = TestHome.javaCommand(
                listOf(
                    javaExe,
                    "-Dzoukan.hotUpdateDir=${hotDir.absolutePath}",
                    "-Dzoukan.bundledDir=${bundled.absolutePath}",
                    "-Dzoukan.test.blockerFile=${blockerAliveFile.absolutePath}",
                    "-cp",
                    launcherJar.absolutePath,
                    LauncherMain::class.java.name,
                    "--wait-pid",
                    blocker.pid().toString(),
                    "arg1",
                    "arg2",
                ),
                dataDir = false,
            )
            val waiter = ProcessBuilder(waiterCmd).redirectErrorStream(true).start()
            val waiterOut = StringBuilder()
            val readerThread = kotlin.concurrent.thread {
                waiterOut.append(waiter.inputStream.bufferedReader().readText())
            }

            // Confirm LauncherMain has NOT invoked main() while blocker is still alive
            Await.within(400L) { !waiter.isAlive || waiterOut.contains("BOOT_WAIT:") } shouldBe false
            waiter.isAlive shouldBe true

            // Allow blocker to delete blockerAliveFile and exit
            blocker.outputStream.close()
            blocker.waitFor(10, TimeUnit.SECONDS) shouldBe true
            blocker.exitValue() shouldBe 0

            waiter.waitFor(20, TimeUnit.SECONDS) shouldBe true
            readerThread.join(5_000)
            waiter.exitValue() shouldBe 0
            waiterOut.toString() shouldContain "BOOT_WAIT:WAIT|blockerExists=false|args=arg1,arg2"
        } finally {
            blocker.destroyForcibly()
        }
    }

    // -----------------------------------------------------------------------------------------
    // 9. Audit regression tests: CLI / second-instance non-mutation & obsolete entry cleanup
    // -----------------------------------------------------------------------------------------

    @Test
    fun `CLI subcommands and second-instance launches do not promote pendingVersion or burn trialFailures`() {
        val bundledDir = File(temp, "cli-bundled").apply { mkdirs() }
        val dataDir = File(temp, "cli-data").apply { mkdirs() }
        val hotDir = File(dataDir, "app-updates")
        val launcherJar = buildLauncherJar(File(temp, "cli-launcher.jar"), bundledVersion = "1.0.0")

        buildAppJar(File(bundledDir, "app.jar"), tag = "BUNDLED_1_0_0")
        val staged200 = buildAppJar(File(temp, "staged-2.0.0.jar"), tag = "HOT_2_0_0")
        val manifest200 = writeSignedVersion(hotDir, "2.0.0", listOf("app.jar" to staged200))
        writeState(
            hotDir,
            LauncherManifest.State(
                null,
                null,
                null,
                null,
                "2.0.0",
                manifest200,
                null,
                null,
                0,
                emptyList(),
            ),
        )

        // 1. Non-UI CLI command ("version") must NOT promote pendingVersion -> trialVersion
        val cliRes = runProcess(
            listOf(
                javaExe,
                "-Dzoukan.dataDir=${dataDir.absolutePath}",
                "-Dzoukan.bundledDir=${bundledDir.absolutePath}",
                "-cp",
                launcherJar.absolutePath,
                LauncherMain::class.java.name,
                "version",
            ),
        )
        cliRes.exitCode shouldBe 0
        cliRes.output shouldContain "BOOT:BUNDLED_1_0_0|"
        readState(hotDir).let {
            it.pendingVersion shouldBe "2.0.0"
            it.trialVersion.shouldBeNull()
            it.trialFailures shouldBe 0
        }

        // 2. Second UI launch while zoukan.lock is held must ALSO leave pendingVersion intact
        val acquired = SingleInstance.acquire(dataDir) {}
        try {
            val secondRes = runProcess(
                listOf(
                    javaExe,
                    "-Dzoukan.dataDir=${dataDir.absolutePath}",
                    "-Dzoukan.bundledDir=${bundledDir.absolutePath}",
                    "-cp",
                    launcherJar.absolutePath,
                    LauncherMain::class.java.name,
                ),
            )
            secondRes.exitCode shouldBe 0
            secondRes.output shouldContain "BOOT:BUNDLED_1_0_0|"
            readState(hotDir).let {
                it.pendingVersion shouldBe "2.0.0"
                it.trialVersion.shouldBeNull()
                it.trialFailures shouldBe 0
            }
        } finally {
            (acquired as SingleInstance.Result.Acquired).instance.close()
        }

        // 3. Real UI launch after lock release DOES promote pendingVersion -> trialVersion
        val realRes = runProcess(
            listOf(
                javaExe,
                "-Dzoukan.dataDir=${dataDir.absolutePath}",
                "-Dzoukan.bundledDir=${bundledDir.absolutePath}",
                "-cp",
                launcherJar.absolutePath,
                LauncherMain::class.java.name,
            ),
        )
        realRes.exitCode shouldBe 0
        realRes.output shouldContain "BOOT:HOT_2_0_0|"
        readState(hotDir).let {
            it.pendingVersion.shouldBeNull()
            it.trialVersion shouldBe "2.0.0"
            it.trialFailures shouldBe 1
        }
    }

    @Test
    fun `MSI or DMG upgrade clears obsolete active, previous, and failedVersions from state json`() {
        val bundledDir = File(temp, "upgrade-bundled").apply { mkdirs() }
        val hotDir = File(temp, "upgrade-hot")
        val launcherJar = buildLauncherJar(File(temp, "upgrade-launcher.jar"), bundledVersion = "3.0.0")

        buildAppJar(File(bundledDir, "app.jar"), tag = "BUNDLED_3_0_0")
        val jar200 = buildAppJar(File(temp, "old-2.0.0.jar"), tag = "HOT_2_0_0")
        val jar150 = buildAppJar(File(temp, "old-1.5.0.jar"), tag = "HOT_1_5_0")
        val m200 = writeSignedVersion(hotDir, "2.0.0", listOf("app.jar" to jar200))
        val m150 = writeSignedVersion(hotDir, "1.5.0", listOf("app.jar" to jar150))
        writeState(
            hotDir,
            LauncherManifest.State(
                "2.0.0",
                m200,
                "1.5.0",
                m150,
                null,
                null,
                null,
                null,
                0,
                listOf("2.5.0", "3.0.0", "3.1.0"),
            ),
        )

        val res = launchChild(launcherJar, hotDir, bundledDir)
        res.exitCode shouldBe 0
        res.output shouldContain "BOOT:BUNDLED_3_0_0|"
        readState(hotDir).let {
            it.activeVersion.shouldBeNull()
            it.activeManifestName.shouldBeNull()
            it.previousVersion.shouldBeNull()
            it.previousManifestName.shouldBeNull()
            it.failedVersions() shouldBe listOf("3.1.0")
        }
    }

    // -----------------------------------------------------------------------------------------
    // ASM bytecode & JAR helpers
    // -----------------------------------------------------------------------------------------

    private fun packageCodeSourceJar(anchor: Class<*>, dest: File): File {
        val loc = anchor.protectionDomain.codeSource.location
        val src = Path.of(loc.toURI())
        if (Files.isRegularFile(src)) {
            Files.copy(src, dest.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            return dest
        }
        ZipOutputStream(dest.outputStream().buffered()).use { zos ->
            Files.walk(src).use { stream ->
                stream.filter { Files.isRegularFile(it) }.forEach { file ->
                    val rel = src.relativize(file).toString().replace(File.separatorChar, '/')
                    zos.putNextEntry(ZipEntry(rel).apply { time = 0L })
                    zos.write(Files.readAllBytes(file))
                    zos.closeEntry()
                }
            }
        }
        return dest
    }

    private fun emitMainKtClass(tag: String, mode: AppMode): ByteArray {
        val cw = ClassWriter(ClassWriter.COMPUTE_FRAMES or ClassWriter.COMPUTE_MAXS)
        cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC or Opcodes.ACC_FINAL, "zoukan/desktop/MainKt", null, "java/lang/Object", null)
        val mv = cw.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "main", "([Ljava/lang/String;)V", null, null)
        mv.visitCode()
        when (mode) {
            AppMode.DELEGATE_PROBE -> {
                mv.visitVarInsn(Opcodes.ALOAD, 0)
                mv.visitMethodInsn(Opcodes.INVOKESTATIC, "zoukan/desktop/update/HostExtensionProbe", "main", "([Ljava/lang/String;)V", false)
                mv.visitInsn(Opcodes.RETURN)
            }
            AppMode.THROW_SYNC -> {
                mv.visitFieldInsn(Opcodes.GETSTATIC, "java/lang/System", "out", "Ljava/io/PrintStream;")
                mv.visitLdcInsn("BOOT_THROW:$tag")
                mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/io/PrintStream", "println", "(Ljava/lang/String;)V", false)
                mv.visitFieldInsn(Opcodes.GETSTATIC, "java/lang/System", "out", "Ljava/io/PrintStream;")
                mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/io/PrintStream", "flush", "()V", false)
                mv.visitTypeInsn(Opcodes.NEW, "java/lang/RuntimeException")
                mv.visitInsn(Opcodes.DUP)
                mv.visitLdcInsn("sync-crash-$tag")
                mv.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/RuntimeException", "<init>", "(Ljava/lang/String;)V", false)
                mv.visitInsn(Opcodes.ATHROW)
            }
            AppMode.EXIT_CRASH -> {
                mv.visitFieldInsn(Opcodes.GETSTATIC, "java/lang/System", "out", "Ljava/io/PrintStream;")
                mv.visitLdcInsn("BOOT_CRASH:$tag")
                mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/io/PrintStream", "println", "(Ljava/lang/String;)V", false)
                mv.visitFieldInsn(Opcodes.GETSTATIC, "java/lang/System", "out", "Ljava/io/PrintStream;")
                mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/io/PrintStream", "flush", "()V", false)
                mv.visitInsn(Opcodes.ICONST_1)
                mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/System", "exit", "(I)V", false)
                mv.visitInsn(Opcodes.RETURN)
            }
            AppMode.CHECK_WAIT_PID -> {
                // StringBuilder sb = new StringBuilder("BOOT_WAIT:<tag>|blockerExists=")
                mv.visitTypeInsn(Opcodes.NEW, "java/lang/StringBuilder")
                mv.visitInsn(Opcodes.DUP)
                mv.visitLdcInsn("BOOT_WAIT:$tag|blockerExists=")
                mv.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/StringBuilder", "<init>", "(Ljava/lang/String;)V", false)
                mv.visitLdcInsn("zoukan.test.blockerFile")
                mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/System", "getProperty", "(Ljava/lang/String;)Ljava/lang/String;", false)
                mv.visitInsn(Opcodes.ICONST_0)
                mv.visitTypeInsn(Opcodes.ANEWARRAY, "java/lang/String")
                mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/nio/file/Path", "of", "(Ljava/lang/String;[Ljava/lang/String;)Ljava/nio/file/Path;", true)
                mv.visitInsn(Opcodes.ICONST_0)
                mv.visitTypeInsn(Opcodes.ANEWARRAY, "java/nio/file/LinkOption")
                mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/nio/file/Files", "exists", "(Ljava/nio/file/Path;[Ljava/nio/file/LinkOption;)Z", false)
                mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/StringBuilder", "append", "(Z)Ljava/lang/StringBuilder;", false)
                mv.visitLdcInsn("|args=")
                mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/StringBuilder", "append", "(Ljava/lang/String;)Ljava/lang/StringBuilder;", false)
                mv.visitLdcInsn(",")
                mv.visitVarInsn(Opcodes.ALOAD, 0)
                mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/String", "join", "(Ljava/lang/CharSequence;[Ljava/lang/CharSequence;)Ljava/lang/String;", false)
                mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/StringBuilder", "append", "(Ljava/lang/String;)Ljava/lang/StringBuilder;", false)
                mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/StringBuilder", "toString", "()Ljava/lang/String;", false)
                mv.visitFieldInsn(Opcodes.GETSTATIC, "java/lang/System", "out", "Ljava/io/PrintStream;")
                mv.visitInsn(Opcodes.SWAP)
                mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/io/PrintStream", "println", "(Ljava/lang/String;)V", false)
                mv.visitInsn(Opcodes.RETURN)
            }
            AppMode.NORMAL -> {
                fun appendProp(sbLabel: String, propKey: String) {
                    mv.visitLdcInsn(sbLabel)
                    mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/StringBuilder", "append", "(Ljava/lang/String;)Ljava/lang/StringBuilder;", false)
                    mv.visitLdcInsn(propKey)
                    mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/System", "getProperty", "(Ljava/lang/String;)Ljava/lang/String;", false)
                    mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/StringBuilder", "append", "(Ljava/lang/String;)Ljava/lang/StringBuilder;", false)
                }
                mv.visitTypeInsn(Opcodes.NEW, "java/lang/StringBuilder")
                mv.visitInsn(Opcodes.DUP)
                mv.visitLdcInsn("BOOT:$tag")
                mv.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/StringBuilder", "<init>", "(Ljava/lang/String;)V", false)
                appendProp("|active=", LauncherMain.PROP_ACTIVE_VERSION)
                appendProp("|trial=", LauncherMain.PROP_TRIAL_VERSION)
                appendProp("|bundled=", LauncherMain.PROP_BUNDLED_VERSION)
                appendProp("|host=", LauncherMain.PROP_HOST_VERSION)

                mv.visitLdcInsn("|cl=")
                mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/StringBuilder", "append", "(Ljava/lang/String;)Ljava/lang/StringBuilder;", false)
                mv.visitLdcInsn(Type.getObjectType("zoukan/desktop/MainKt"))
                mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/Class", "getClassLoader", "()Ljava/lang/ClassLoader;", false)
                mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/Object", "getClass", "()Ljava/lang/Class;", false)
                mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/Class", "getName", "()Ljava/lang/String;", false)
                mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/StringBuilder", "append", "(Ljava/lang/String;)Ljava/lang/StringBuilder;", false)

                mv.visitLdcInsn("|platformParent=")
                mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/StringBuilder", "append", "(Ljava/lang/String;)Ljava/lang/StringBuilder;", false)
                mv.visitLdcInsn(Type.getObjectType("zoukan/desktop/MainKt"))
                mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/Class", "getClassLoader", "()Ljava/lang/ClassLoader;", false)
                mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/ClassLoader", "getParent", "()Ljava/lang/ClassLoader;", false)
                mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/ClassLoader", "getPlatformClassLoader", "()Ljava/lang/ClassLoader;", false)
                val sameLabel = Label()
                val afterLabel = Label()
                mv.visitJumpInsn(Opcodes.IF_ACMPEQ, sameLabel)
                mv.visitInsn(Opcodes.ICONST_0)
                mv.visitJumpInsn(Opcodes.GOTO, afterLabel)
                mv.visitLabel(sameLabel)
                mv.visitInsn(Opcodes.ICONST_1)
                mv.visitLabel(afterLabel)
                mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/StringBuilder", "append", "(Z)Ljava/lang/StringBuilder;", false)

                mv.visitLdcInsn("|args=")
                mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/StringBuilder", "append", "(Ljava/lang/String;)Ljava/lang/StringBuilder;", false)
                mv.visitLdcInsn(",")
                mv.visitVarInsn(Opcodes.ALOAD, 0)
                mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/String", "join", "(Ljava/lang/CharSequence;[Ljava/lang/CharSequence;)Ljava/lang/String;", false)
                mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/StringBuilder", "append", "(Ljava/lang/String;)Ljava/lang/StringBuilder;", false)
                mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/StringBuilder", "toString", "()Ljava/lang/String;", false)

                mv.visitFieldInsn(Opcodes.GETSTATIC, "java/lang/System", "out", "Ljava/io/PrintStream;")
                mv.visitInsn(Opcodes.SWAP)
                mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/io/PrintStream", "println", "(Ljava/lang/String;)V", false)
                mv.visitInsn(Opcodes.RETURN)
            }
        }
        mv.visitMaxs(0, 0)
        mv.visitEnd()
        cw.visitEnd()
        return cw.toByteArray()
    }

    private fun emitHostOnlyMarkerClass(): ByteArray {
        val cw = ClassWriter(ClassWriter.COMPUTE_FRAMES or ClassWriter.COMPUTE_MAXS)
        cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, "zoukan/desktop/HostOnlyMarker", null, "java/lang/Object", null)
        val mv = cw.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "ping", "()Ljava/lang/String;", null, null)
        mv.visitCode()
        mv.visitLdcInsn("host-ok-from-url-classloader")
        mv.visitInsn(Opcodes.ARETURN)
        mv.visitMaxs(0, 0)
        mv.visitEnd()
        cw.visitEnd()
        return cw.toByteArray()
    }

    private fun emitExtChildProbeClass(): ByteArray {
        val cw = ClassWriter(ClassWriter.COMPUTE_FRAMES or ClassWriter.COMPUTE_MAXS)
        cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, "ext/ChildProbe", null, "java/lang/Object", null)
        val mv = cw.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "callHost", "()Ljava/lang/String;", null, null)
        mv.visitCode()
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, "zoukan/desktop/HostOnlyMarker", "ping", "()Ljava/lang/String;", false)
        mv.visitInsn(Opcodes.ARETURN)
        mv.visitMaxs(0, 0)
        mv.visitEnd()
        cw.visitEnd()
        return cw.toByteArray()
    }

    private fun buildWaitBlockerJar(dest: File): File {
        val cw = ClassWriter(ClassWriter.COMPUTE_FRAMES or ClassWriter.COMPUTE_MAXS)
        cw.visit(Opcodes.V21, Opcodes.ACC_PUBLIC, "zoukan/desktop/WaitBlocker", null, "java/lang/Object", null)
        val mv = cw.visitMethod(Opcodes.ACC_PUBLIC or Opcodes.ACC_STATIC, "main", "([Ljava/lang/String;)V", null, arrayOf("java/lang/Exception"))
        mv.visitCode()
        // Path p = Path.of(args[0]);
        mv.visitVarInsn(Opcodes.ALOAD, 0)
        mv.visitInsn(Opcodes.ICONST_0)
        mv.visitInsn(Opcodes.AALOAD)
        mv.visitInsn(Opcodes.ICONST_0)
        mv.visitTypeInsn(Opcodes.ANEWARRAY, "java/lang/String")
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/nio/file/Path", "of", "(Ljava/lang/String;[Ljava/lang/String;)Ljava/nio/file/Path;", true)
        mv.visitVarInsn(Opcodes.ASTORE, 1)
        // Files.writeString(p, "alive");
        mv.visitVarInsn(Opcodes.ALOAD, 1)
        mv.visitLdcInsn("alive")
        mv.visitInsn(Opcodes.ICONST_0)
        mv.visitTypeInsn(Opcodes.ANEWARRAY, "java/nio/file/OpenOption")
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/nio/file/Files", "writeString", "(Ljava/nio/file/Path;Ljava/lang/CharSequence;[Ljava/nio/file/OpenOption;)Ljava/nio/file/Path;", false)
        mv.visitInsn(Opcodes.POP)
        // System.out.println("BLOCKER_READY"); System.out.flush();
        mv.visitFieldInsn(Opcodes.GETSTATIC, "java/lang/System", "out", "Ljava/io/PrintStream;")
        mv.visitLdcInsn("BLOCKER_READY")
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/io/PrintStream", "println", "(Ljava/lang/String;)V", false)
        mv.visitFieldInsn(Opcodes.GETSTATIC, "java/lang/System", "out", "Ljava/io/PrintStream;")
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/io/PrintStream", "flush", "()V", false)
        // System.in.read();
        mv.visitFieldInsn(Opcodes.GETSTATIC, "java/lang/System", "in", "Ljava/io/InputStream;")
        mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/io/InputStream", "read", "()I", false)
        mv.visitInsn(Opcodes.POP)
        // Files.deleteIfExists(p);
        mv.visitVarInsn(Opcodes.ALOAD, 1)
        mv.visitMethodInsn(Opcodes.INVOKESTATIC, "java/nio/file/Files", "deleteIfExists", "(Ljava/nio/file/Path;)Z", false)
        mv.visitInsn(Opcodes.POP)
        mv.visitInsn(Opcodes.RETURN)
        mv.visitMaxs(0, 0)
        mv.visitEnd()
        cw.visitEnd()

        ZipOutputStream(dest.outputStream().buffered()).use { zos ->
            zos.putNextEntry(ZipEntry("zoukan/desktop/WaitBlocker.class"))
            zos.write(cw.toByteArray())
            zos.closeEntry()
        }
        return dest
    }

    private fun createJunction(link: File, target: File): Boolean {
        link.parentFile?.mkdirs()
        val code = ProcessBuilder("cmd", "/c", "mklink", "/J", link.absolutePath, target.absolutePath)
            .redirectErrorStream(true)
            .start()
            .waitFor()
        return code == 0 && Files.exists(link.toPath(), LinkOption.NOFOLLOW_LINKS)
    }

    private companion object {
        const val PLATFORM_ID = "windows-x64"
        val IS_WINDOWS = System.getProperty("os.name").orEmpty().lowercase().startsWith("win")
    }
}

internal object HostExtensionProbe {
    @JvmStatic
    fun main(args: Array<String>) {
        val sys = ClassLoader.getSystemClassLoader()
        val hostMissingOnSys = try {
            sys.loadClass("zoukan.desktop.HostOnlyMarker")
            false
        } catch (_: ClassNotFoundException) {
            true
        }
        val extClassLoaderMissingOnSys = try {
            sys.loadClass(ExtensionClassLoader::class.java.name)
            false
        } catch (_: ClassNotFoundException) {
            true
        }
        check(hostMissingOnSys) { "HostOnlyMarker unexpectedly visible on system classloader" }
        check(extClassLoaderMissingOnSys) { "ExtensionClassLoader unexpectedly visible on system classloader" }

        val hostLoader = ExtensionClassLoader::class.java.classLoader
        check(hostLoader is URLClassLoader && hostLoader !== sys) {
            "Expected ExtensionClassLoader to live in URLClassLoader, got $hostLoader"
        }

        val extBytes = HostExtensionProbe::class.java.getResourceAsStream("/ext-child.class")!!.use { it.readBytes() }
        val extLoader = ExtensionClassLoader(JarContents(mapOf("ext/ChildProbe.class" to extBytes)), "test.ext")
        val resolvedHost = extLoader.loadClass("zoukan.desktop.HostOnlyMarker")
        check(resolvedHost.classLoader === hostLoader) {
            "Expected HostOnlyMarker classloader $hostLoader, got ${resolvedHost.classLoader}"
        }
        val childClass = extLoader.loadClass("ext.ChildProbe")
        val result = childClass.getMethod("callHost").invoke(null) as String
        extLoader.close()
        println("EXT_CLASSLOADER_OK:$result")
        System.out.flush()
    }
}
