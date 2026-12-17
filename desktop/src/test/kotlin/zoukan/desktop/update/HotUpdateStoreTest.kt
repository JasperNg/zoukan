package zoukan.desktop.update

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import zoukan.desktop.Platform
import zoukan.desktop.app.AppVersion
import zoukan.desktop.app.Version
import zoukan.desktop.e2e.FixtureFailure
import zoukan.desktop.e2e.FixtureReleases
import zoukan.desktop.e2e.FixtureServer
import zoukan.desktop.secrets.SecretStore
import zoukan.desktop.testing.Await
import zoukan.desktop.testing.FileSystemSandbox
import zoukan.desktop.testing.fakes.FileFaults
import zoukan.desktop.testing.fakes.MemorySecretStore
import java.awt.AWTError
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.URI
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class HotUpdateStoreTest {
    @TempDir
    lateinit var temp: File

    private val server = FixtureServer()
    private val releases = FixtureReleases(server, REPO)
    private val key = TestReleaseKey()

    @AfterEach
    fun tearDown() {
        Updates.stopForTests()
        Updates.checkerForTests = null
        Updates.releaseSignatureForTests = null
        Updates.hotUpdateSupportedForTests = null
        Updates.hotUpdatesDirForTests = null
        Updates.bundledDirForTests = null
        releases.close()
        server.close()
    }

    private fun storeDir(): File = File(temp, "hot-updates")
    private fun bundledDir(): File = File(temp, "bundled")

    private fun makeStore(
        dir: File = storeDir(),
        bundled: File? = bundledDir(),
        platformId: String = PLATFORM_ID,
        hostVersion: Int = 1,
        releaseSignature: ReleaseSignature = key.verifier,
    ) = HotUpdateStore(
        dir = dir,
        bundledDir = bundled,
        platformId = platformId,
        hostVersion = hostVersion,
        releaseSignature = releaseSignature,
    )

    private fun checker(
        current: Version = V100,
        platform: Platform = Platform.WINDOWS,
        readTimeoutSeconds: Long = 2L,
        secrets: SecretStore = MemorySecretStore(),
    ) = UpdateChecker(
        client = releases.client(OkHttpClient.Builder().readTimeout(readTimeoutSeconds, TimeUnit.SECONDS).build()),
        secrets = secrets,
        repo = REPO,
        current = current,
        platform = platform,
    )

    private data class JarSpec(
        val name: String,
        val bytes: ByteArray,
        val archive: String,
        val sha256: String = TestReleaseKey.sha256(bytes),
        val size: Long = bytes.size.toLong(),
    )

    private data class BuiltHotUpdate(
        val manifestBytes: ByteArray,
        val manifestSig: ByteArray,
        val appZipBytes: ByteArray,
        val appZipSig: ByteArray,
        val depsZipBytes: ByteArray?,
        val depsZipSig: ByteArray?,
        val release: UpdateChecker.Release,
        val manifestPath: String,
        val appPath: String,
        val depsPath: String?,
    )

    private fun zipOf(entries: List<Pair<String, ByteArray>>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            for ((name, bytes) in entries) {
                zos.putNextEntry(ZipEntry(name).apply { time = 0L })
                zos.write(bytes)
                zos.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun buildHotUpdate(
        version: String = "2.0.0",
        platform: String = PLATFORM_ID,
        manifestPlatformOverride: String = platform,
        minHostVersion: Int = 1,
        mainClass: String = HotUpdateManifest.EXPECTED_MAIN_CLASS,
        formatVersion: Int = HotUpdateManifest.SUPPORTED_FORMAT_VERSION,
        appJars: List<JarSpec> = listOf(JarSpec("app.jar", "app-bytes-$version".toByteArray(), HotUpdateManifest.ARCHIVE_APP)),
        depsJars: List<JarSpec> = listOf(
            JarSpec("dep1.jar", "dep1-bytes".toByteArray(), HotUpdateManifest.ARCHIVE_DEPS),
            JarSpec("dep2.jar", "dep2-bytes".toByteArray(), HotUpdateManifest.ARCHIVE_DEPS),
        ),
        appZipOverride: ByteArray? = null,
        depsZipOverride: ByteArray? = null,
        manifestBytesOverride: ByteArray? = null,
        manifestSigOverride: ByteArray? = null,
        appSigOverride: ByteArray? = null,
        depsSigOverride: ByteArray? = null,
        includeManifestSig: Boolean = true,
        includeAppSig: Boolean = true,
        includeDepsSig: Boolean = true,
        manifestAssetSha256Override: String? = null,
        manifestAssetSizeOverride: Long? = null,
        installerBytes: ByteArray? = null,
        includeInstallerSig: Boolean = true,
        checkerPlatform: Platform = Platform.WINDOWS,
        current: Version = V100,
    ): BuiltHotUpdate {
        val manifestName = "Zoukan-$version-$platform-manifest.json"
        val appArchiveName = "Zoukan-$version-$platform-app.zip"
        val depsArchiveName = if (depsJars.isNotEmpty()) "Zoukan-$version-$platform-deps.zip" else null

        val manifestModel = HotUpdateManifest(
            formatVersion = formatVersion,
            version = version,
            platform = manifestPlatformOverride,
            minHostVersion = minHostVersion,
            mainClass = mainClass,
            appArchive = appArchiveName,
            depsArchive = depsArchiveName,
            jars = (appJars + depsJars).map { JarEntry(it.name, it.sha256, it.size, it.archive) },
        )
        val manifestBytes = manifestBytesOverride
            ?: hotUpdateJson.encodeToString(HotUpdateManifest.serializer(), manifestModel).toByteArray(Charsets.UTF_8)
        val manifestSig = manifestSigOverride ?: key.sign(manifestName, manifestBytes)

        val appZipBytes = appZipOverride ?: zipOf(appJars.map { it.name to it.bytes })
        val appZipSig = appSigOverride ?: key.sign(appArchiveName, appZipBytes)

        val depsZipBytes = depsZipOverride ?: if (depsJars.isNotEmpty()) zipOf(depsJars.map { it.name to it.bytes }) else null
        val depsZipSig = if (depsZipBytes != null) depsSigOverride ?: key.sign(depsArchiveName!!, depsZipBytes) else null

        val assets = mutableListOf<FixtureReleases.Asset>()
        assets += FixtureReleases.Asset(
            manifestName,
            manifestBytes,
            sha256 = manifestAssetSha256Override ?: TestReleaseKey.sha256(manifestBytes),
        )
        if (includeManifestSig) {
            assets += FixtureReleases.Asset("$manifestName.sig", manifestSig, sha256 = null)
        }
        assets += FixtureReleases.Asset(appArchiveName, appZipBytes)
        if (includeAppSig) {
            assets += FixtureReleases.Asset("$appArchiveName.sig", appZipSig, sha256 = null)
        }
        if (depsArchiveName != null && depsZipBytes != null) {
            assets += FixtureReleases.Asset(depsArchiveName, depsZipBytes)
            if (includeDepsSig && depsZipSig != null) {
                assets += FixtureReleases.Asset("$depsArchiveName.sig", depsZipSig, sha256 = null)
            }
        }
        if (installerBytes != null) {
            val msiName = "Zoukan-$version-windows-x64.msi"
            assets += FixtureReleases.Asset(msiName, installerBytes)
            if (includeInstallerSig) {
                assets += FixtureReleases.Asset("$msiName.sig", key.sign(msiName, installerBytes), sha256 = null)
            }
        }

        releases.publish(
            releases.release(
                AppVersion.TAG_PREFIX + version,
                "Zoukan $version",
                "Notes",
                assets = assets,
            ),
        )
        val parsed = runBlocking { checker(current = current, platform = checkerPlatform).check() }
            .shouldBeInstanceOf<UpdateChecker.Result.Available>()
            .release
        val finalRelease = if (manifestAssetSizeOverride != null) {
            val hu = parsed.hotUpdate!!
            parsed.copy(hotUpdate = hu.copy(manifest = hu.manifest.copy(size = manifestAssetSizeOverride)))
        } else {
            parsed
        }
        val hu = finalRelease.hotUpdate!!
        return BuiltHotUpdate(
            manifestBytes = manifestBytes,
            manifestSig = manifestSig,
            appZipBytes = appZipBytes,
            appZipSig = appZipSig,
            depsZipBytes = depsZipBytes,
            depsZipSig = depsZipSig,
            release = finalRelease,
            manifestPath = URI(hu.manifest.apiUrl).path,
            appPath = URI(hu.appArchive.apiUrl).path,
            depsPath = hu.depsArchive?.let { URI(it.apiUrl).path },
        )
    }

    private fun seedVersionInStore(
        store: HotUpdateStore,
        version: String,
        jars: List<JarSpec>,
        platform: String = PLATFORM_ID,
        minHostVersion: Int = 1,
    ): String {
        val manifestName = "Zoukan-$version-$platform-manifest.json"
        val manifest = HotUpdateManifest(
            version = version,
            platform = platform,
            minHostVersion = minHostVersion,
            appArchive = "Zoukan-$version-$platform-app.zip",
            depsArchive = "Zoukan-$version-$platform-deps.zip",
            jars = jars.map { JarEntry(it.name, it.sha256, it.size, it.archive) },
        )
        val manifestBytes = hotUpdateJson.encodeToString(HotUpdateManifest.serializer(), manifest).toByteArray(Charsets.UTF_8)
        val versionDir = File(store.dir, "${HotUpdateStore.VERSIONS_DIR}/$version").apply { mkdirs() }
        File(versionDir, manifestName).writeBytes(manifestBytes)
        File(versionDir, "$manifestName.sig").writeBytes(key.sign(manifestName, manifestBytes))
        File(store.dir, HotUpdateStore.JARS_DIR).mkdirs()
        for (jar in jars) {
            File(store.dir, "${HotUpdateStore.JARS_DIR}/${jar.sha256}.jar").writeBytes(jar.bytes)
        }
        return manifestName
    }

    private fun writeState(dir: File, state: HotUpdateState) {
        dir.mkdirs()
        File(dir, HotUpdateStore.STATE_FILE).writeText(
            hotUpdateJson.encodeToString(HotUpdateState.serializer(), state),
            Charsets.UTF_8,
        )
    }

    // -----------------------------------------------------------------------------------------
    // 1. Delta JAR reuse
    // -----------------------------------------------------------------------------------------

    @Test
    fun `delta reuse skips deps zip when all deps match in bundled dir`(): Unit = runBlocking {
        val bundled = bundledDir().apply { mkdirs() }
        val dep1 = JarSpec("dep1.jar", "dep1-v1".toByteArray(), HotUpdateManifest.ARCHIVE_DEPS)
        val dep2 = JarSpec("dep2.jar", "dep2-v1".toByteArray(), HotUpdateManifest.ARCHIVE_DEPS)
        val app = JarSpec("app.jar", "app-v2".toByteArray(), HotUpdateManifest.ARCHIVE_APP)
        File(bundled, dep1.name).writeBytes(dep1.bytes)
        File(bundled, dep2.name).writeBytes(dep2.bytes)

        val built = buildHotUpdate(appJars = listOf(app), depsJars = listOf(dep1, dep2))
        val store = makeStore(bundled = bundled)
        server.requests.clear()

        val staged = store.stage(checker(), built.release)
        staged shouldBe V200

        server.requests shouldContain built.manifestPath
        server.requests shouldContain built.appPath
        (built.depsPath!! in server.requests) shouldBe false
        ("${built.depsPath}.sig" in server.requests) shouldBe false
        File(store.dir, "${HotUpdateStore.JARS_DIR}/${app.sha256}.jar").readBytes() shouldBe app.bytes
        File(store.dir, "${HotUpdateStore.JARS_DIR}/${dep1.sha256}.jar").exists() shouldBe false
        store.readPendingVersion() shouldBe V200
        store.verifyPendingForRestart(V200)
    }

    @Test
    fun `delta reuse skips deps zip when deps match in jars cache and skips both when all jars cached`(): Unit = runBlocking {
        val dep1 = JarSpec("dep1.jar", "dep1-cached".toByteArray(), HotUpdateManifest.ARCHIVE_DEPS)
        val app = JarSpec("app.jar", "app-v2".toByteArray(), HotUpdateManifest.ARCHIVE_APP)
        val dir = storeDir()
        File(dir, HotUpdateStore.JARS_DIR).mkdirs()
        File(dir, "${HotUpdateStore.JARS_DIR}/${dep1.sha256}.jar").writeBytes(dep1.bytes)

        val built = buildHotUpdate(appJars = listOf(app), depsJars = listOf(dep1))
        val store = makeStore(dir = dir, bundled = null)
        server.requests.clear()

        store.stage(checker(), built.release) shouldBe V200
        (built.appPath in server.requests) shouldBe true
        (built.depsPath!! in server.requests) shouldBe false

        // Now app.jar is also in jars/: staging another release with identical JARs requests neither zip
        val app2 = JarSpec("app.jar", app.bytes, HotUpdateManifest.ARCHIVE_APP)
        val built2 = buildHotUpdate(version = "2.1.0", appJars = listOf(app2), depsJars = listOf(dep1))
        server.requests.clear()
        val progressEvents = mutableListOf<Pair<Long, Long>>()
        store.stage(checker(), built2.release) { read, total -> progressEvents += read to total }
        (built2.appPath in server.requests) shouldBe false
        (built2.depsPath!! in server.requests) shouldBe false
        progressEvents shouldContain (0L to 0L)
    }

    @Test
    fun `downloads and verifies deps zip when a deps jar is missing or corrupted in bundled or jars`(): Unit = runBlocking {
        val dep1 = JarSpec("dep1.jar", "dep1-good-bytes".toByteArray(), HotUpdateManifest.ARCHIVE_DEPS)
        val app = JarSpec("app.jar", "app-v2".toByteArray(), HotUpdateManifest.ARCHIVE_APP)

        // Case A: dep1 in bundled/ has different hash (same length, 1 byte modified)
        val bundled = File(temp, "bundled-corrupt").apply { mkdirs() }
        File(bundled, dep1.name).writeBytes(dep1.bytes.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() })
        val dirA = File(temp, "store-a")
        val builtA = buildHotUpdate(appJars = listOf(app), depsJars = listOf(dep1))
        server.requests.clear()
        makeStore(dir = dirA, bundled = bundled).stage(checker(), builtA.release) shouldBe V200
        (builtA.depsPath!! in server.requests) shouldBe true
        File(dirA, "${HotUpdateStore.JARS_DIR}/${dep1.sha256}.jar").readBytes() shouldBe dep1.bytes

        // Case B: dep1 missing everywhere
        val dirB = File(temp, "store-b")
        val builtB = buildHotUpdate(appJars = listOf(app), depsJars = listOf(dep1))
        server.requests.clear()
        makeStore(dir = dirB, bundled = null).stage(checker(), builtB.release) shouldBe V200
        (builtB.depsPath!! in server.requests) shouldBe true
        File(dirB, "${HotUpdateStore.JARS_DIR}/${dep1.sha256}.jar").readBytes() shouldBe dep1.bytes

        // Case C: cached jar on disk under dep1.sha256.jar is corrupted -> deps.zip downloads and replaces it
        val dirC = File(temp, "store-c")
        File(dirC, HotUpdateStore.JARS_DIR).mkdirs()
        File(dirC, "${HotUpdateStore.JARS_DIR}/${dep1.sha256}.jar").writeBytes("corrupted-jar".toByteArray())
        val builtC = buildHotUpdate(appJars = listOf(app), depsJars = listOf(dep1))
        server.requests.clear()
        makeStore(dir = dirC, bundled = null).stage(checker(), builtC.release) shouldBe V200
        (builtC.depsPath!! in server.requests) shouldBe true
        File(dirC, "${HotUpdateStore.JARS_DIR}/${dep1.sha256}.jar").readBytes() shouldBe dep1.bytes
    }

    // -----------------------------------------------------------------------------------------
    // 2. Security & Tamper resistance
    // -----------------------------------------------------------------------------------------

    @Test
    fun `missing or invalid Ed25519 signature on manifest, app zip, or deps zip is rejected without altering active state`(): Unit = runBlocking {
        val otherKey = TestReleaseKey()
        val store = makeStore(bundled = null)
        val activeJar = JarSpec("app.jar", "active-1.5.0".toByteArray(), HotUpdateManifest.ARCHIVE_APP)
        val activeManifest = seedVersionInStore(store, "1.5.0", listOf(activeJar))
        val initialState = HotUpdateState(activeVersion = "1.5.0", activeManifestName = activeManifest)
        writeState(store.dir, initialState)

        val app = JarSpec("app.jar", "app-2.0.0".toByteArray(), HotUpdateManifest.ARCHIVE_APP)
        val dep = JarSpec("dep1.jar", "dep-2.0.0".toByteArray(), HotUpdateManifest.ARCHIVE_DEPS)
        val manifestName = "Zoukan-2.0.0-$PLATFORM_ID-manifest.json"
        val appName = "Zoukan-2.0.0-$PLATFORM_ID-app.zip"
        val depsName = "Zoukan-2.0.0-$PLATFORM_ID-deps.zip"
        val validManifest = hotUpdateJson.encodeToString(
            HotUpdateManifest.serializer(),
            HotUpdateManifest(
                version = "2.0.0",
                platform = PLATFORM_ID,
                appArchive = appName,
                depsArchive = depsName,
                jars = listOf(
                    JarEntry(app.name, app.sha256, app.size, app.archive),
                    JarEntry(dep.name, dep.sha256, dep.size, dep.archive),
                ),
            ),
        ).toByteArray(Charsets.UTF_8)
        val validAppZip = zipOf(listOf(app.name to app.bytes))
        val validDepsZip = zipOf(listOf(dep.name to dep.bytes))

        val cases = listOf(
            buildHotUpdate(appJars = listOf(app), depsJars = listOf(dep), includeManifestSig = false),
            buildHotUpdate(appJars = listOf(app), depsJars = listOf(dep), manifestSigOverride = otherKey.sign(manifestName, validManifest)),
            buildHotUpdate(appJars = listOf(app), depsJars = listOf(dep), includeAppSig = false),
            buildHotUpdate(appJars = listOf(app), depsJars = listOf(dep), appSigOverride = key.sign(appName, validAppZip).also { it[0] = (it[0].toInt() xor 1).toByte() }),
            buildHotUpdate(appJars = listOf(app), depsJars = listOf(dep), includeDepsSig = false),
            buildHotUpdate(appJars = listOf(app), depsJars = listOf(dep), depsSigOverride = otherKey.sign(depsName, validDepsZip)),
        )

        for (built in cases) {
            shouldThrow<IOException> { store.stage(checker(), built.release) }
            File(store.dir, HotUpdateStore.STAGING_DIR).exists() shouldBe false
            store.readStateOrNull() shouldBe initialState
            File(store.dir, "${HotUpdateStore.JARS_DIR}/${activeJar.sha256}.jar").readBytes() shouldBe activeJar.bytes
        }
    }

    @Test
    fun `tampered manifest or app zip whose GitHub sha256 matches tampered bytes is rejected by Ed25519 signature`(): Unit = runBlocking {
        val store = makeStore(bundled = null)
        val initialState = HotUpdateState(activeVersion = "1.5.0", activeManifestName = seedVersionInStore(store, "1.5.0", emptyList()))
        writeState(store.dir, initialState)

        val app = JarSpec("app.jar", "app-2.0.0".toByteArray(), HotUpdateManifest.ARCHIVE_APP)
        val orig = buildHotUpdate(appJars = listOf(app), depsJars = emptyList())

        // Tampered manifest with matching sha256, signed over original bytes
        val tamperedManifest = orig.manifestBytes.copyOf().also { it[it.lastIndex - 2] = ' '.code.toByte() }
        val builtTamperedManifest = buildHotUpdate(
            appJars = listOf(app),
            depsJars = emptyList(),
            manifestBytesOverride = tamperedManifest,
            manifestSigOverride = orig.manifestSig,
        )
        shouldThrow<IOException> { store.stage(checker(), builtTamperedManifest.release) }.message shouldContain "signature"
        store.readStateOrNull() shouldBe initialState

        // Tampered app.zip with matching sha256, signed over original zip
        val tamperedAppZip = orig.appZipBytes.copyOf().also { it[it.size / 2] = (it[it.size / 2].toInt() xor 1).toByte() }
        val builtTamperedZip = buildHotUpdate(
            appJars = listOf(app),
            depsJars = emptyList(),
            appZipOverride = tamperedAppZip,
            appSigOverride = orig.appZipSig,
        )
        shouldThrow<IOException> { store.stage(checker(), builtTamperedZip.release) }.message shouldContain "signature"
        store.readStateOrNull() shouldBe initialState
    }

    @Test
    fun `tampered or missing jar inside signed app zip is rejected`(): Unit = runBlocking {
        val store = makeStore(bundled = null)
        val app = JarSpec("app.jar", "good-app-bytes".toByteArray(), HotUpdateManifest.ARCHIVE_APP)

        // Same size, 1 byte changed -> SHA-256 mismatch
        val flippedBytes = app.bytes.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
        val builtBadSha = buildHotUpdate(
            appJars = listOf(app),
            depsJars = emptyList(),
            appZipOverride = zipOf(listOf(app.name to flippedBytes)),
        )
        shouldThrow<IOException> { store.stage(checker(), builtBadSha.release) }.message shouldContain "SHA-256"
        File(store.dir, "${HotUpdateStore.JARS_DIR}/${app.sha256}.jar").exists() shouldBe false

        // Wrong size -> size mismatch
        val builtBadSize = buildHotUpdate(
            appJars = listOf(app),
            depsJars = emptyList(),
            appZipOverride = zipOf(listOf(app.name to "short".toByteArray())),
        )
        shouldThrow<IOException> { store.stage(checker(), builtBadSize.release) }.message shouldContain "size"

        // Missing required entry in zip
        val other = JarSpec("other.jar", "other".toByteArray(), HotUpdateManifest.ARCHIVE_APP)
        val builtMissing = buildHotUpdate(
            appJars = listOf(app),
            depsJars = emptyList(),
            appZipOverride = zipOf(listOf(other.name to other.bytes)),
        )
        shouldThrow<IOException> { store.stage(checker(), builtMissing.release) }
    }

    @Test
    fun `zip slip, extra entries, duplicate entries, oversized manifest, and zip bombs are rejected`(): Unit = runBlocking {
        val store = makeStore(bundled = null)
        val app = JarSpec("app.jar", "good-app".toByteArray(), HotUpdateManifest.ARCHIVE_APP)

        // Zip-slip and nested paths
        for (unsafeEntry in listOf("../evil.jar", "sub/app.jar", "sub\\app.jar")) {
            val builtUnsafe = buildHotUpdate(
                appJars = listOf(app),
                depsJars = emptyList(),
                appZipOverride = zipOf(listOf(unsafeEntry to app.bytes)),
            )
            shouldThrow<IOException> { store.stage(checker(), builtUnsafe.release) }.message shouldContain "Unsafe ZIP entry"
        }

        // Unexpected extra entry
        val builtExtra = buildHotUpdate(
            appJars = listOf(app),
            depsJars = emptyList(),
            appZipOverride = zipOf(listOf(app.name to app.bytes, "extra.jar" to "extra".toByteArray())),
        )
        shouldThrow<IOException> { store.stage(checker(), builtExtra.release) }.message shouldContain "Unexpected ZIP entry"

        // Duplicate entry: craft two distinct 5-char entries ("a.jar", "b.jar") then rewrite "b.jar" -> "a.jar" in local headers
        val dupA = JarSpec("a.jar", "payload-one".toByteArray(), HotUpdateManifest.ARCHIVE_APP)
        val rawZip = zipOf(listOf("a.jar" to dupA.bytes, "b.jar" to "payload-two".toByteArray()))
        val craftedDupZip = replaceBytesAscii(rawZip, "b.jar", "a.jar")
        val builtDup = buildHotUpdate(
            appJars = listOf(dupA),
            depsJars = emptyList(),
            appZipOverride = craftedDupZip,
        )
        shouldThrow<IOException> { store.stage(checker(), builtDup.release) }.message shouldContain "Duplicate ZIP entry"

        // Oversized manifest (> 4 MB) both by reported asset size and by actual body exceeding cap
        val hugeManifest = ("{" + " ".repeat(HotUpdateStore.MAX_MANIFEST_BYTES.toInt() + 100) + "}").toByteArray()
        val builtHugeReported = buildHotUpdate(
            appJars = listOf(app),
            depsJars = emptyList(),
            manifestBytesOverride = hugeManifest,
        )
        shouldThrow<IOException> { store.stage(checker(), builtHugeReported.release) }.message shouldContain "exceeds"

        val builtHugeLiedSize = buildHotUpdate(
            appJars = listOf(app),
            depsJars = emptyList(),
            manifestBytesOverride = hugeManifest,
            manifestAssetSizeOverride = 256L,
        )
        shouldThrow<IOException> { store.stage(checker(), builtHugeLiedSize.release) }.message shouldContain "too large"

        // Zip-bomb: single entry > MAX_JAR_ENTRY_BYTES (128 MB)
        val overEntryBytes = HotUpdateStore.MAX_JAR_ENTRY_BYTES + 1024L
        val bombZipOut = ByteArrayOutputStream()
        val zeroBlock = ByteArray(1024 * 1024)
        val entryDigest = java.security.MessageDigest.getInstance("SHA-256")
        ZipOutputStream(bombZipOut).use { zos ->
            zos.putNextEntry(ZipEntry("app.jar").apply { time = 0L })
            var remaining = overEntryBytes
            while (remaining > 0) {
                val chunk = minOf(remaining, zeroBlock.size.toLong()).toInt()
                zos.write(zeroBlock, 0, chunk)
                entryDigest.update(zeroBlock, 0, chunk)
                remaining -= chunk
            }
            zos.closeEntry()
        }
        val bombSha = entryDigest.digest().joinToString("") { "%02x".format(it) }
        val builtBombEntry = buildHotUpdate(
            appJars = listOf(JarSpec("app.jar", ByteArray(0), HotUpdateManifest.ARCHIVE_APP, sha256 = bombSha, size = overEntryBytes)),
            depsJars = emptyList(),
            appZipOverride = bombZipOut.toByteArray(),
        )
        shouldThrow<IOException> { store.stage(checker(), builtBombEntry.release) }.message shouldContain "maximum allowed size"

        // Zip-bomb: 5 entries x 110 MB (each < 128 MB, total 550 MB > MAX_TOTAL_UNCOMPRESSED_BYTES 512 MB)
        val chunk110Mb = 110L * 1024L * 1024L
        val multiBombOut = ByteArrayOutputStream()
        val multiSpecs = mutableListOf<JarSpec>()
        ZipOutputStream(multiBombOut).use { zos ->
            for (idx in 1..5) {
                val name = "part$idx.jar"
                val d = java.security.MessageDigest.getInstance("SHA-256")
                zos.putNextEntry(ZipEntry(name).apply { time = 0L })
                var remaining = chunk110Mb
                while (remaining > 0) {
                    val chunk = minOf(remaining, zeroBlock.size.toLong()).toInt()
                    zos.write(zeroBlock, 0, chunk)
                    d.update(zeroBlock, 0, chunk)
                    remaining -= chunk
                }
                zos.closeEntry()
                multiSpecs += JarSpec(name, ByteArray(0), HotUpdateManifest.ARCHIVE_APP, sha256 = d.digest().joinToString("") { "%02x".format(it) }, size = chunk110Mb)
            }
        }
        val builtBombTotal = buildHotUpdate(
            appJars = multiSpecs,
            depsJars = emptyList(),
            appZipOverride = multiBombOut.toByteArray(),
        )
        shouldThrow<IOException> { store.stage(checker(), builtBombTotal.release) }.message shouldContain "maximum uncompressed size"
    }

    @Test
    fun `invalid manifest fields, downgrade, and failedVersions are rejected cleanly`(): Unit = runBlocking {
        val store = makeStore(bundled = null)
        val app = JarSpec("app.jar", "app".toByteArray(), HotUpdateManifest.ARCHIVE_APP)

        val invalidCases = listOf(
            buildHotUpdate(appJars = listOf(app), depsJars = emptyList(), manifestBytesOverride = "{bad json".toByteArray()),
            buildHotUpdate(appJars = listOf(app), depsJars = emptyList(), formatVersion = 2),
            buildHotUpdate(appJars = listOf(app), depsJars = emptyList(), manifestPlatformOverride = "macos-arm64"),
            buildHotUpdate(appJars = listOf(app), depsJars = emptyList(), mainClass = "com.evil.EvilMain"),
        )
        for (built in invalidCases) {
            shouldThrow<IOException> { store.stage(checker(), built.release) }
            File(store.dir, HotUpdateStore.STAGING_DIR).exists() shouldBe false
        }

        // Downgrade / equal version
        val eqBuilt = buildHotUpdate(version = "2.0.0", appJars = listOf(app), depsJars = emptyList())
        shouldThrow<IOException> {
            store.stage(checker(), eqBuilt.release, currentVersion = V200)
        }.message shouldContain "not newer"
        shouldThrow<IOException> {
            store.stage(checker(), eqBuilt.release, currentVersion = Version.parse("2.1.0")!!)
        }.message shouldContain "not newer"

        // Version in failedVersions
        writeState(store.dir, HotUpdateState(failedVersions = listOf("2.0.0")))
        shouldThrow<IOException> {
            store.stage(checker(), eqBuilt.release, currentVersion = V100)
        }.message shouldContain "previously failed"
    }

    @Test
    fun `minHostVersion above hostVersion throws HostUpgradeRequiredException and UpdateStates falls back cleanly`(): Unit = runBlocking {
        val app = JarSpec("app.jar", "app".toByteArray(), HotUpdateManifest.ARCHIVE_APP)
        val installer = ByteArray(4096) { (it % 251).toByte() }
        val builtWithInstaller = buildHotUpdate(
            minHostVersion = 2,
            appJars = listOf(app),
            depsJars = emptyList(),
            installerBytes = installer,
        )
        val store = makeStore(bundled = null, hostVersion = 1)

        shouldThrow<HostUpgradeRequiredException> {
            store.stage(checker(), builtWithInstaller.release)
        }

        val updatesDir = File(temp, "installer-updates")
        val c = checker()
        val states = UpdateStates(
            check = { c.check() },
            download = { asset, progress -> Updates.downloadVerified(c, asset, updatesDir, key.verifier, InstallerSignature(packaged = false), progress) },
            canHotUpdate = { it.hotUpdate != null },
            stageHotUpdate = { release, progress -> store.stage(c, release, progress = progress) },
        )
        states.check(manual = true).shouldBeInstanceOf<UpdateChecker.Result.Available>()
        val downloaded = states.download(builtWithInstaller.release).shouldNotBeNull()
        downloaded.readBytes() shouldBe installer
        states.state.value.shouldBeInstanceOf<UpdateStates.State.Downloaded>().file shouldBe downloaded

        // When release.asset == null, HostUpgradeRequiredException transitions cleanly to Failed
        val builtNoInstaller = buildHotUpdate(
            minHostVersion = 2,
            appJars = listOf(app),
            depsJars = emptyList(),
            installerBytes = null,
        )
        val statesNoAsset = UpdateStates(
            check = { c.check() },
            download = { _, _ -> error("no asset") },
            canHotUpdate = { it.hotUpdate != null },
            stageHotUpdate = { release, progress -> store.stage(c, release, progress = progress) },
        )
        statesNoAsset.check(manual = true)
        statesNoAsset.download(builtNoInstaller.release).shouldBeNull()
        statesNoAsset.state.value.shouldBeInstanceOf<UpdateStates.State.Failed>().release shouldBe builtNoInstaller.release
    }

    @Test
    fun `symlink attacks in hotUpdatesDir and bundledDir are refused and leave outside files untouched`(): Unit = runBlocking {
        FileSystemSandbox.create(temp).use { sandbox ->
            assumeTrue(sandbox.symlinksSupported, "symbolic links need privilege on this system")
            val hotDir = File(sandbox.dataFolder, "app-updates").apply { mkdirs() }
            val outsideFile = File(sandbox.userFolder, "victim.txt").apply { writeText("untouched") }
            val outsideDir = File(sandbox.userFolder, "outside-dir").apply { mkdirs() }
            File(outsideDir, "secret.txt").writeText("secret")
            val notesFile = File(sandbox.userFolder, "notes.txt").apply { writeText("notes") }

            val app = JarSpec("app.jar", "app-2.0.0".toByteArray(), HotUpdateManifest.ARCHIVE_APP)
            val dep = JarSpec("dep1.jar", "dep-1.0.0".toByteArray(), HotUpdateManifest.ARCHIVE_DEPS)
            val built = buildHotUpdate(appJars = listOf(app), depsJars = listOf(dep))

            // 1. state.json replaced with symlink
            val stateLink = sandbox.link(File(hotDir, HotUpdateStore.STATE_FILE), outsideFile)!!
            sandbox.record()
            val store = makeStore(dir = hotDir, bundled = null)
            shouldThrow<IOException> { store.readStateOrNull() }
            shouldThrow<IOException> { store.stage(checker(), built.release) }
            shouldThrow<IOException> { store.verifyPendingForRestart(V200) }
            shouldThrow<IOException> { store.confirmBootSuccess("2.0.0", V200) }
            sandbox.assertNothingOutsideAppChanged()
            Files.deleteIfExists(stateLink.toPath())

            // 2. jars/ replaced with symlink
            val jarsLink = sandbox.link(File(hotDir, HotUpdateStore.JARS_DIR), outsideDir)!!
            sandbox.record()
            shouldThrow<IOException> { store.stage(checker(), built.release) }
            shouldThrow<IOException> { store.verifyPendingForRestart(V200) }
            sandbox.assertNothingOutsideAppChanged()
            Files.deleteIfExists(jarsLink.toPath())

            // 3. versions/ replaced with symlink
            val versionsLink = sandbox.link(File(hotDir, HotUpdateStore.VERSIONS_DIR), outsideDir)!!
            sandbox.record()
            shouldThrow<IOException> { store.stage(checker(), built.release) }
            sandbox.assertNothingOutsideAppChanged()
            Files.deleteIfExists(versionsLink.toPath())

            // 4. jars/<sha>.jar replaced with symlink
            File(hotDir, HotUpdateStore.JARS_DIR).mkdirs()
            val jarLink = sandbox.link(File(hotDir, "${HotUpdateStore.JARS_DIR}/${app.sha256}.jar"), outsideFile)!!
            sandbox.record()
            shouldThrow<IOException> { store.stage(checker(), built.release) }
            sandbox.assertNothingOutsideAppChanged()
            Files.deleteIfExists(jarLink.toPath())

            // 5. bundled/ entry replaced with symlink -> ignored (does not trust outside file; downloads deps.zip instead)
            val bundled = File(sandbox.dataFolder, "bundled").apply { mkdirs() }
            sandbox.link(File(bundled, dep.name), notesFile)!!
            val bundledStore = makeStore(dir = hotDir, bundled = bundled)
            server.requests.clear()
            sandbox.record()
            bundledStore.stage(checker(), built.release) shouldBe V200
            (built.depsPath!! in server.requests) shouldBe true
            sandbox.assertNothingOutsideAppChanged()

            // 6. confirmBootSuccess pruning removes symlink in versions/ and jars/ without deleting targets
            sandbox.link(File(hotDir, "${HotUpdateStore.VERSIONS_DIR}/1.0.0"), outsideDir)!!
            sandbox.link(File(hotDir, "${HotUpdateStore.JARS_DIR}/deadbeef.jar"), outsideFile)!!
            sandbox.record()
            bundledStore.confirmBootSuccess(trialVersionProp = null, bootedVersion = V100)
            Files.exists(File(hotDir, "${HotUpdateStore.VERSIONS_DIR}/1.0.0").toPath(), LinkOption.NOFOLLOW_LINKS) shouldBe false
            Files.exists(File(hotDir, "${HotUpdateStore.JARS_DIR}/deadbeef.jar").toPath(), LinkOption.NOFOLLOW_LINKS) shouldBe false
            sandbox.assertNothingOutsideAppChanged()
        }
    }

    @Test
    fun `Windows junctions in hotUpdatesDir and bundledDir are refused and never alter outside targets`(): Unit = runBlocking {
        assumeTrue(IS_WINDOWS, "junctions are Windows only")
        FileSystemSandbox.create(temp).use { sandbox ->
            val hotDir = File(sandbox.dataFolder, "app-updates").apply { mkdirs() }
            val outsideDir = File(sandbox.userFolder, "outside-junction").apply { mkdirs() }
            File(outsideDir, "important.txt").writeText("keep-me")
            val app = JarSpec("app.jar", "app-2.0.0".toByteArray(), HotUpdateManifest.ARCHIVE_APP)
            val dep = JarSpec("dep1.jar", "dep-1.0.0".toByteArray(), HotUpdateManifest.ARCHIVE_DEPS)
            val built = buildHotUpdate(appJars = listOf(app), depsJars = listOf(dep))
            val store = makeStore(dir = hotDir, bundled = null)

            // 1. jars/ as junction -> refused
            val jarsDir = File(hotDir, HotUpdateStore.JARS_DIR)
            assumeTrue(createJunction(jarsDir, outsideDir), "mklink /J failed")
            sandbox.record()
            shouldThrow<IOException> { store.stage(checker(), built.release) }
            sandbox.assertNothingOutsideAppChanged()
            Files.deleteIfExists(jarsDir.toPath())

            // 2. versions/ as junction -> refused
            val versionsDir = File(hotDir, HotUpdateStore.VERSIONS_DIR)
            assumeTrue(createJunction(versionsDir, outsideDir), "mklink /J failed")
            sandbox.record()
            shouldThrow<IOException> { store.stage(checker(), built.release) }
            sandbox.assertNothingOutsideAppChanged()
            Files.deleteIfExists(versionsDir.toPath())

            // 3. bundled/ as junction -> ignored (does not trust outside dir)
            val bundledJunction = File(sandbox.dataFolder, "bundled-junc")
            assumeTrue(createJunction(bundledJunction, outsideDir), "mklink /J failed")
            sandbox.record()
            makeStore(dir = hotDir, bundled = bundledJunction).stage(checker(), built.release) shouldBe V200
            sandbox.assertNothingOutsideAppChanged()

            // 4. confirmBootSuccess removes unreferenced versions/old junction without touching outsideDir
            val oldVersionJunction = File(hotDir, "${HotUpdateStore.VERSIONS_DIR}/1.0.0")
            assumeTrue(createJunction(oldVersionJunction, outsideDir), "mklink /J failed")
            sandbox.record()
            store.confirmBootSuccess(trialVersionProp = null, bootedVersion = V100)
            Files.exists(oldVersionJunction.toPath(), LinkOption.NOFOLLOW_LINKS) shouldBe false
            File(outsideDir, "important.txt").readText() shouldBe "keep-me"
            sandbox.assertNothingOutsideAppChanged()
        }
    }

    // -----------------------------------------------------------------------------------------
    // 3. Fault injection
    // -----------------------------------------------------------------------------------------

    @ParameterizedTest(name = "{0}")
    @MethodSource("networkFaults")
    fun `network faults on manifest, app zip, and deps zip clean up staging, preserve active state, and recover on retry`(
        name: String,
        target: FaultTarget,
        failure: FixtureFailure,
    ): Unit = runBlocking {
        val store = makeStore(bundled = null)
        val activeJar = JarSpec("app.jar", "active-1.5.0".toByteArray(), HotUpdateManifest.ARCHIVE_APP)
        val activeManifest = seedVersionInStore(store, "1.5.0", listOf(activeJar))
        val initialState = HotUpdateState(activeVersion = "1.5.0", activeManifestName = activeManifest)
        writeState(store.dir, initialState)

        // Larger payloads so Truncate/Stall cut cleanly mid-body
        val app = JarSpec("app.jar", ByteArray(64_000) { (it % 241).toByte() }, HotUpdateManifest.ARCHIVE_APP)
        val dep = JarSpec("dep1.jar", ByteArray(64_000) { ((it + 17) % 239).toByte() }, HotUpdateManifest.ARCHIVE_DEPS)
        val built = buildHotUpdate(appJars = listOf(app), depsJars = listOf(dep))

        val failPath = when (target) {
            FaultTarget.MANIFEST -> built.manifestPath
            FaultTarget.APP -> built.appPath
            FaultTarget.DEPS -> built.depsPath!!
        }
        server.fail(failPath, failure)

        shouldThrow<IOException> {
            store.stage(checker(readTimeoutSeconds = 1L), built.release)
        }
        File(store.dir, HotUpdateStore.STAGING_DIR).exists() shouldBe false
        store.readStateOrNull() shouldBe initialState
        File(store.dir, "${HotUpdateStore.JARS_DIR}/${activeJar.sha256}.jar").readBytes() shouldBe activeJar.bytes

        server.clearFailures()
        store.stage(checker(readTimeoutSeconds = 5L), built.release) shouldBe V200
        store.readPendingVersion() shouldBe V200
        store.verifyPendingForRestart(V200)
    }

    @Test
    fun `FileFaults fileInTheWay on store dirs and manifest or jar targets fails cleanly and succeeds after removal`(): Unit = runBlocking {
        val app = JarSpec("app.jar", "app-2.0.0".toByteArray(), HotUpdateManifest.ARCHIVE_APP)
        val dep = JarSpec("dep1.jar", "dep1-2.0.0".toByteArray(), HotUpdateManifest.ARCHIVE_DEPS)
        val built = buildHotUpdate(appJars = listOf(app), depsJars = listOf(dep))

        for (relativeBlocker in listOf(
            "",
            HotUpdateStore.JARS_DIR,
            HotUpdateStore.VERSIONS_DIR,
            "${HotUpdateStore.VERSIONS_DIR}/2.0.0",
        )) {
            val dir = File(temp, "blocker-${relativeBlocker.replace('/', '_').ifEmpty { "root" }}")
            val target = if (relativeBlocker.isEmpty()) dir else File(dir, relativeBlocker)
            val blocker = FileFaults.fileInTheWay(target)
            val store = makeStore(dir = dir, bundled = null)

            shouldThrow<IOException> { store.stage(checker(), built.release) }
            if (relativeBlocker.isNotEmpty()) {
                File(dir, HotUpdateStore.STAGING_DIR).exists() shouldBe false
            }
            blocker.readText() shouldBe "A file where a folder is needed"

            blocker.delete() shouldBe true
            store.stage(checker(), built.release) shouldBe V200
        }

        // Also test a file in the way at versions/2.0.0/<manifestName> (when versions/2.0.0 exists) and a directory blocking jars/<sha>.jar
        val dirMan = File(temp, "blocker-manifest-file")
        val storeMan = makeStore(dir = dirMan, bundled = null)
        val activeJar = JarSpec("app.jar", "active-1.5.0".toByteArray(), HotUpdateManifest.ARCHIVE_APP)
        val activeManifest = seedVersionInStore(storeMan, "1.5.0", listOf(activeJar))
        val initialState = HotUpdateState(activeVersion = "1.5.0", activeManifestName = activeManifest)
        writeState(dirMan, initialState)
        val blockingAppJarDir = File(dirMan, "${HotUpdateStore.JARS_DIR}/${app.sha256}.jar").apply { mkdirs() }
        shouldThrow<IOException> { storeMan.stage(checker(), built.release) }
        File(dirMan, HotUpdateStore.STAGING_DIR).exists() shouldBe false
        storeMan.readStateOrNull() shouldBe initialState
        blockingAppJarDir.deleteRecursively()

        val blockingDepsJarDir = File(dirMan, "${HotUpdateStore.JARS_DIR}/${dep.sha256}.jar").apply { mkdirs() }
        shouldThrow<IOException> { storeMan.stage(checker(), built.release) }
        File(dirMan, HotUpdateStore.STAGING_DIR).exists() shouldBe false
        storeMan.readStateOrNull() shouldBe initialState
        blockingDepsJarDir.deleteRecursively()

        storeMan.stage(checker(), built.release) shouldBe V200
    }

    // -----------------------------------------------------------------------------------------
    // 4. Cancellation & concurrency
    // -----------------------------------------------------------------------------------------

    @Test
    fun `CancellationException mid-download cleans up staging and restores UpdateStates`(): Unit = runBlocking {
        val store = makeStore(bundled = null)
        val app = JarSpec("app.jar", ByteArray(16_384) { it.toByte() }, HotUpdateManifest.ARCHIVE_APP)
        val built = buildHotUpdate(appJars = listOf(app), depsJars = emptyList())
        server.fail(built.appPath, FixtureFailure.Slow(delayMillis = 300L))

        val c = checker(readTimeoutSeconds = 30L)
        val states = UpdateStates(
            check = { c.check() },
            download = { _, _ -> error("unexpected installer download") },
            canHotUpdate = { it.hotUpdate != null },
            stageHotUpdate = { release, progress -> store.stage(c, release, progress = progress) },
        )
        val avail = states.check(manual = true).shouldBeInstanceOf<UpdateChecker.Result.Available>()
        val job = launch(kotlinx.coroutines.Dispatchers.Default) { states.download(avail.release) }

        Await.untilSuspending("app.zip request arrives and state is Downloading") {
            built.appPath in server.requests && states.state.value is UpdateStates.State.Downloading
        }

        job.cancelAndJoin()
        server.clearFailures()

        File(store.dir, HotUpdateStore.STAGING_DIR).exists() shouldBe false
        store.readPendingVersion().shouldBeNull()
        states.state.value shouldBe UpdateStates.State.Result(avail)
    }

    @Test
    fun `concurrent Updates restartForHotUpdate calls are guarded and reset installing flag`(): Unit = runBlocking {
        val hotDir = File(temp, "concurrent-hot-updates")
        val runtimePlatform = UpdateChecker.hotUpdatePlatformId(Platform.current) ?: Platform.id
        val store = makeStore(dir = hotDir, bundled = null, platformId = runtimePlatform)
        val app = JarSpec("app.jar", "app-2.0.0".toByteArray(), HotUpdateManifest.ARCHIVE_APP)
        val manifestName = seedVersionInStore(store, "2.0.0", listOf(app), platform = runtimePlatform)
        writeState(hotDir, HotUpdateState(pendingVersion = "2.0.0", pendingManifestName = manifestName))

        Updates.hotUpdatesDirForTests = hotDir
        Updates.bundledDirForTests = null
        Updates.releaseSignatureForTests = key.verifier

        val inLaunch = CountDownLatch(1)
        val release = CountDownLatch(1)
        val prepareCalls = AtomicInteger(0)
        val launchCalls = AtomicInteger(0)
        val quitCalls = AtomicInteger(0)

        try {
            val first = kotlin.concurrent.thread {
                Updates.restartForHotUpdate(
                    version = V200,
                    prepareExit = { prepareCalls.incrementAndGet() },
                    quit = { quitCalls.incrementAndGet() },
                    launch = {
                        launchCalls.incrementAndGet()
                        inLaunch.countDown()
                        release.await(10, TimeUnit.SECONDS)
                    },
                    commandProvider = { listOf("zoukan", "--wait-pid", "123") },
                )
            }
            inLaunch.await(10, TimeUnit.SECONDS) shouldBe true
            Updates.installing.value shouldBe true

            Updates.restartForHotUpdate(
                version = V200,
                prepareExit = { prepareCalls.incrementAndGet() },
                quit = { quitCalls.incrementAndGet() },
                launch = { launchCalls.incrementAndGet() },
                commandProvider = { listOf("zoukan", "--wait-pid", "123") },
            )
            prepareCalls.get() shouldBe 1
            launchCalls.get() shouldBe 1
            quitCalls.get() shouldBe 0

            release.countDown()
            first.join(10_000)
            Updates.installing.value shouldBe false
            prepareCalls.get() shouldBe 1
            launchCalls.get() shouldBe 1
            quitCalls.get() shouldBe 1

            // Rejected restart also resets installing to false
            shouldThrow<IOException> {
                Updates.restartForHotUpdate(
                    version = Version.parse("9.9.9")!!,
                    prepareExit = {},
                    quit = {},
                    commandProvider = { listOf("zoukan") },
                )
            }
            Updates.installing.value shouldBe false
        } finally {
            release.countDown()
        }
    }

    // -----------------------------------------------------------------------------------------
    // 5. verifyPendingForRestart, confirmBootSuccess, and GC pruning
    // -----------------------------------------------------------------------------------------

    @Test
    fun `verifyPendingForRestart rejects tampered or missing jar or sig and clears pendingVersion`() {
        val store = makeStore(bundled = null)
        val activeJar = JarSpec("app.jar", "active-1.5.0".toByteArray(), HotUpdateManifest.ARCHIVE_APP)
        val activeManifest = seedVersionInStore(store, "1.5.0", listOf(activeJar))

        fun seedPending(jar: JarSpec): String {
            val pendingManifest = seedVersionInStore(store, "2.0.0", listOf(jar))
            writeState(
                store.dir,
                HotUpdateState(
                    activeVersion = "1.5.0",
                    activeManifestName = activeManifest,
                    pendingVersion = "2.0.0",
                    pendingManifestName = pendingManifest,
                ),
            )
            return pendingManifest
        }

        // Tampered JAR
        val pendingJar = JarSpec("app.jar", "pending-2.0.0".toByteArray(), HotUpdateManifest.ARCHIVE_APP)
        val pendingManifest = seedPending(pendingJar)
        File(store.dir, "${HotUpdateStore.JARS_DIR}/${pendingJar.sha256}.jar").writeBytes("tampered-2.0.0".toByteArray())
        shouldThrow<IOException> { store.verifyPendingForRestart(V200) }
        store.readStateOrNull()!!.let {
            it.pendingVersion shouldBe null
            it.pendingManifestName shouldBe null
            it.activeVersion shouldBe "1.5.0"
        }

        // Missing JAR
        seedPending(pendingJar)
        File(store.dir, "${HotUpdateStore.JARS_DIR}/${pendingJar.sha256}.jar").delete() shouldBe true
        shouldThrow<IOException> { store.verifyPendingForRestart(V200) }
        store.readStateOrNull()!!.pendingVersion shouldBe null

        // Missing .sig
        seedPending(pendingJar)
        File(store.dir, "${HotUpdateStore.VERSIONS_DIR}/2.0.0/$pendingManifest.sig").delete() shouldBe true
        shouldThrow<IOException> { store.verifyPendingForRestart(V200) }
        store.readStateOrNull()!!.pendingVersion shouldBe null

        // Invalid .sig
        seedPending(pendingJar)
        File(store.dir, "${HotUpdateStore.VERSIONS_DIR}/2.0.0/$pendingManifest.sig").writeBytes(ByteArray(64))
        shouldThrow<IOException> { store.verifyPendingForRestart(V200) }
        store.readStateOrNull()!!.pendingVersion shouldBe null
    }

    @Test
    fun `confirmBootSuccess promotes trialVersion, clears trialFailures, preserves referenced jars, and prunes unused`() {
        val store = makeStore(bundled = null)
        // Absent state.json is a clean no-op
        store.confirmBootSuccess("2.0.0", V200)
        store.dir.exists() shouldBe false

        val jarPrev = JarSpec("app.jar", "prev-1.4.0".toByteArray(), HotUpdateManifest.ARCHIVE_APP)
        val jarTrial = JarSpec("app.jar", "trial-2.0.0".toByteArray(), HotUpdateManifest.ARCHIVE_APP)
        val jarPending = JarSpec("app.jar", "pending-2.1.0".toByteArray(), HotUpdateManifest.ARCHIVE_APP)
        val jarOld = JarSpec("app.jar", "old-1.0.0".toByteArray(), HotUpdateManifest.ARCHIVE_APP)
        val jarUnused = JarSpec("unused.jar", "unused".toByteArray(), HotUpdateManifest.ARCHIVE_DEPS)

        val prevManifest = seedVersionInStore(store, "1.4.0", listOf(jarPrev))
        val trialManifest = seedVersionInStore(store, "2.0.0", listOf(jarTrial))
        val pendingManifest = seedVersionInStore(store, "2.1.0", listOf(jarPending))
        seedVersionInStore(store, "1.0.0", listOf(jarOld))
        File(store.dir, "${HotUpdateStore.JARS_DIR}/${jarUnused.sha256}.jar").writeBytes(jarUnused.bytes)

        writeState(
            store.dir,
            HotUpdateState(
                activeVersion = "1.4.0",
                activeManifestName = prevManifest,
                previousVersion = "1.4.0",
                previousManifestName = prevManifest,
                pendingVersion = "2.1.0",
                pendingManifestName = pendingManifest,
                trialVersion = "2.0.0",
                trialManifestName = trialManifest,
                trialFailures = 2,
            ),
        )

        // Mismatched trialVersion does NOT promote trialVersion, preserves active/previous/pending/trial, prunes 1.0.0 and unused
        store.confirmBootSuccess(trialVersionProp = null, bootedVersion = Version.parse("1.4.0")!!)
        store.readStateOrNull()!!.let {
            it.trialVersion shouldBe "2.0.0"
            it.trialFailures shouldBe 2
            it.activeVersion shouldBe "1.4.0"
        }
        File(store.dir, "${HotUpdateStore.JARS_DIR}/${jarTrial.sha256}.jar").exists() shouldBe true
        File(store.dir, "${HotUpdateStore.JARS_DIR}/${jarPending.sha256}.jar").exists() shouldBe true
        File(store.dir, "${HotUpdateStore.JARS_DIR}/${jarPrev.sha256}.jar").exists() shouldBe true
        File(store.dir, "${HotUpdateStore.VERSIONS_DIR}/1.0.0").exists() shouldBe false
        File(store.dir, "${HotUpdateStore.JARS_DIR}/${jarOld.sha256}.jar").exists() shouldBe false
        File(store.dir, "${HotUpdateStore.JARS_DIR}/${jarUnused.sha256}.jar").exists() shouldBe false

        // Matching trialVersion promotes to activeVersion and resets trialFailures
        store.confirmBootSuccess(trialVersionProp = "2.0.0", bootedVersion = V200)
        store.readStateOrNull()!!.let {
            it.activeVersion shouldBe "2.0.0"
            it.activeManifestName shouldBe trialManifest
            it.trialVersion shouldBe null
            it.trialManifestName shouldBe null
            it.trialFailures shouldBe 0
            it.previousVersion shouldBe "1.4.0"
            it.pendingVersion shouldBe "2.1.0"
        }
        File(store.dir, "${HotUpdateStore.JARS_DIR}/${jarTrial.sha256}.jar").exists() shouldBe true
        File(store.dir, "${HotUpdateStore.JARS_DIR}/${jarPrev.sha256}.jar").exists() shouldBe true
        File(store.dir, "${HotUpdateStore.JARS_DIR}/${jarPending.sha256}.jar").exists() shouldBe true
    }

    // -----------------------------------------------------------------------------------------
    // 6. AppRestarter tests
    // -----------------------------------------------------------------------------------------

    @Test
    fun `relaunchCommand constructs platform-specific wait-pid commands`() {
        val winExe = File("C:\\Users\\test\\AppData\\Local\\Zoukan\\Zoukan.exe")
        AppRestarter.relaunchCommand(Platform.WINDOWS, winExe, pid = 4242L) shouldBe
            listOf(winExe.path, "--wait-pid", "4242")

        val linuxExe = File("/opt/zoukan/bin/Zoukan")
        AppRestarter.relaunchCommand(Platform.LINUX, linuxExe, pid = 777L) shouldBe
            listOf(linuxExe.invariantSeparatorsPath, "--wait-pid", "777")

        val macBundleExe = File("/Applications/Zoukan.app/Contents/MacOS/Zoukan")
        val macCmd = AppRestarter.relaunchCommand(Platform.MACOS, macBundleExe, pid = 888L)
        macCmd[0] shouldBe "/usr/bin/open"
        macCmd[1] shouldBe "-n"
        macCmd[2].endsWith("/Zoukan.app") shouldBe true
        macCmd.drop(3) shouldBe listOf("--args", "--wait-pid", "888")

        val macStandaloneExe = File("/tmp/Zoukan")
        AppRestarter.relaunchCommand(Platform.MACOS, macStandaloneExe, pid = 999L) shouldBe
            listOf(macStandaloneExe.invariantSeparatorsPath, "--wait-pid", "999")

        shouldThrow<IOException> {
            AppRestarter.relaunchCommand(Platform.WINDOWS, ownExecutable = null, pid = 1L)
        }
    }

    @Test
    fun `restartForHotUpdate verifies before prepareExit, quits on non-fatal errors, and propagates Cancellation and OOM`() {
        val store = makeStore(bundled = null)
        val app = JarSpec("app.jar", "app-2.0.0".toByteArray(), HotUpdateManifest.ARCHIVE_APP)
        val manifestName = seedVersionInStore(store, "2.0.0", listOf(app))
        val validState = HotUpdateState(pendingVersion = "2.0.0", pendingManifestName = manifestName)

        // 1. Tampered pending JAR fails BEFORE prepareExit, launch, or quit
        writeState(store.dir, validState)
        File(store.dir, "${HotUpdateStore.JARS_DIR}/${app.sha256}.jar").writeBytes("tampered".toByteArray())
        val rejectedEvents = mutableListOf<String>()
        var rejectedReason: String? = null
        shouldThrow<IOException> {
            AppRestarter.restartForHotUpdate(
                version = V200,
                hotUpdateStore = store,
                prepareExit = { rejectedEvents += "prepareExit" },
                launch = { rejectedEvents += "launch" },
                quit = { rejectedEvents += "quit" },
                onRejected = { rejectedReason = it },
                commandProvider = { listOf("zoukan", "--wait-pid", "1") },
            )
        }
        rejectedEvents.shouldBeEmpty()
        rejectedReason.shouldNotBeNull()

        // Restore valid JAR
        File(store.dir, "${HotUpdateStore.JARS_DIR}/${app.sha256}.jar").writeBytes(app.bytes)

        // 2. Non-fatal IOException from launch after prepareExit still calls quit()
        writeState(store.dir, validState)
        val ioEvents = mutableListOf<String>()
        shouldThrow<IOException> {
            AppRestarter.restartForHotUpdate(
                version = V200,
                hotUpdateStore = store,
                prepareExit = { ioEvents += "prepareExit" },
                launch = { throw IOException("spawn failed") },
                quit = { ioEvents += "quit" },
                commandProvider = { listOf("zoukan", "--wait-pid", "1") },
            )
        }
        ioEvents shouldBe listOf("prepareExit", "quit")

        // 3. Non-fatal Error (AWTError) from launch still calls quit()
        writeState(store.dir, validState)
        val awtEvents = mutableListOf<String>()
        shouldThrow<AWTError> {
            AppRestarter.restartForHotUpdate(
                version = V200,
                hotUpdateStore = store,
                prepareExit = { awtEvents += "prepareExit" },
                launch = { throw AWTError("awt") },
                quit = { awtEvents += "quit" },
                commandProvider = { listOf("zoukan", "--wait-pid", "1") },
            )
        }
        awtEvents shouldBe listOf("prepareExit", "quit")

        // 4. CancellationException propagates without calling quit()
        writeState(store.dir, validState)
        val cancelEvents = mutableListOf<String>()
        shouldThrow<CancellationException> {
            AppRestarter.restartForHotUpdate(
                version = V200,
                hotUpdateStore = store,
                prepareExit = { cancelEvents += "prepareExit" },
                launch = { throw CancellationException("cancelled") },
                quit = { cancelEvents += "quit" },
                commandProvider = { listOf("zoukan", "--wait-pid", "1") },
            )
        }
        cancelEvents shouldBe listOf("prepareExit")

        // 5. Fatal OutOfMemoryError propagates without calling quit()
        writeState(store.dir, validState)
        val oomEvents = mutableListOf<String>()
        shouldThrow<OutOfMemoryError> {
            AppRestarter.restartForHotUpdate(
                version = V200,
                hotUpdateStore = store,
                prepareExit = { oomEvents += "prepareExit" },
                launch = { throw OutOfMemoryError("oom") },
                quit = { oomEvents += "quit" },
                commandProvider = { listOf("zoukan", "--wait-pid", "1") },
            )
        }
        oomEvents shouldBe listOf("prepareExit")

        // 6. Happy path executes prepareExit -> launch -> quit
        writeState(store.dir, validState)
        val okEvents = mutableListOf<String>()
        AppRestarter.restartForHotUpdate(
            version = V200,
            hotUpdateStore = store,
            prepareExit = { okEvents += "prepareExit" },
            launch = { okEvents += "launch:${it.joinToString(" ")}" },
            quit = { okEvents += "quit" },
            commandProvider = { listOf("zoukan", "--wait-pid", "42") },
        )
        okEvents shouldBe listOf("prepareExit", "launch:zoukan --wait-pid 42", "quit")
    }

    // -----------------------------------------------------------------------------------------
    // 7. Audit regression tests: corrupt state recovery, cross-instance lock, single token read
    // -----------------------------------------------------------------------------------------

    @Test
    fun `corrupt or oversized regular state json recovers cleanly while symlinked state json still fails closed`() = runBlocking {
        val store = makeStore(bundled = null)
        store.dir.mkdirs()
        val stateFile = File(store.dir, HotUpdateStore.STATE_FILE)

        // Corrupt JSON recovers in readStateOrNull, confirmBootSuccess, and stage
        stateFile.writeText("{not valid json")
        store.readStateOrNull() shouldBe HotUpdateState()
        store.confirmBootSuccess("2.0.0", V200)

        val app = JarSpec("app.jar", "app-2.0.0".toByteArray(), HotUpdateManifest.ARCHIVE_APP)
        val built200 = buildHotUpdate(version = "2.0.0", appJars = listOf(app), depsJars = emptyList())
        val checker = UpdateChecker(releases.client(OkHttpClient()), MemorySecretStore(), repo = REPO, current = V100, platform = Platform.WINDOWS)
        store.stage(checker, built200.release, currentVersion = V100) shouldBe V200
        store.readPendingVersion() shouldBe V200

        // Oversized regular state.json (> 1 MB) recovers cleanly too
        stateFile.writeBytes(ByteArray(1024 * 1024 + 64) { ' '.code.toByte() })
        store.readStateOrNull() shouldBe HotUpdateState()
        val app210 = JarSpec("app.jar", "app-2.1.0".toByteArray(), HotUpdateManifest.ARCHIVE_APP)
        val built210 = buildHotUpdate(version = "2.1.0", appJars = listOf(app210), depsJars = emptyList())
        store.stage(checker, built210.release, currentVersion = V100) shouldBe Version.parse("2.1.0")!!
        store.readPendingVersion() shouldBe Version.parse("2.1.0")!!

        // Symlinked state.json must STILL fail closed
        FileSystemSandbox.create(File(temp, "sandbox-corrupt")).use { sandbox ->
            val symlinkStore = makeStore(dir = File(sandbox.dataFolder, "hot-updates"), bundled = null)
            symlinkStore.dir.mkdirs()
            val outside = File(sandbox.userFolder, "secret.json").apply { writeText("{}") }
            assumeTrue(sandbox.link(File(symlinkStore.dir, HotUpdateStore.STATE_FILE), outside) != null)
            sandbox.record()

            shouldThrow<IOException> { symlinkStore.readStateOrNull() }
            shouldThrow<IOException> { symlinkStore.stage(checker, built210.release, currentVersion = V100) }
            sandbox.assertNothingOutsideAppChanged()
        }
    }

    @Test
    fun `concurrent confirmBootSuccess across a second HotUpdateStore instance preserves staged JARs and pendingVersion`() = runBlocking {
        val storeA = makeStore(bundled = null)
        val storeB = makeStore(bundled = null)
        val v150Jar = JarSpec("app.jar", "trial-1.5.0".toByteArray(), HotUpdateManifest.ARCHIVE_APP)
        val v150Manifest = seedVersionInStore(storeA, "1.5.0", listOf(v150Jar))
        writeState(
            storeA.dir,
            HotUpdateState(
                trialVersion = "1.5.0",
                trialManifestName = v150Manifest,
                trialFailures = 1,
            ),
        )

        val v200Jar = JarSpec("app.jar", "pending-2.0.0".toByteArray(), HotUpdateManifest.ARCHIVE_APP)
        val built200 = buildHotUpdate(version = "2.0.0", appJars = listOf(v200Jar), depsJars = emptyList())
        val checker = UpdateChecker(releases.client(OkHttpClient()), MemorySecretStore(), repo = REPO, current = V100, platform = Platform.WINDOWS)

        val stageJob = launch { storeA.stage(checker, built200.release, currentVersion = V100) }
        val confirmJob = launch { storeB.confirmBootSuccess("1.5.0", Version.parse("1.5.0")!!) }
        stageJob.join()
        confirmJob.join()

        // Both activeVersion (from confirmBootSuccess) and pendingVersion + its JAR (from stage) must survive
        val finalState = storeA.readStateOrNull()!!
        finalState.activeVersion shouldBe "1.5.0"
        finalState.trialVersion shouldBe null
        finalState.pendingVersion shouldBe "2.0.0"
        File(storeA.dir, "${HotUpdateStore.JARS_DIR}/${v200Jar.sha256}.jar").isFile shouldBe true
        storeA.verifyPendingForRestart(V200)
    }

    @Test
    fun `stage reads the secret store token at most once across manifest, archives, and signatures`() = runBlocking {
        val reads = AtomicInteger(0)
        val countingSecrets = object : SecretStore {
            override val name = "counting"
            override fun get(key: String): String? {
                reads.incrementAndGet()
                return "secret-token"
            }
            override fun set(key: String, value: String) = Unit
            override fun delete(key: String) = Unit
        }
        val app = JarSpec("app.jar", "app-2.0.0".toByteArray(), HotUpdateManifest.ARCHIVE_APP)
        val dep = JarSpec("dep.jar", "dep-2.0.0".toByteArray(), HotUpdateManifest.ARCHIVE_DEPS)
        val built200 = buildHotUpdate(version = "2.0.0", appJars = listOf(app), depsJars = listOf(dep))
        val checker = UpdateChecker(releases.client(OkHttpClient()), countingSecrets, repo = REPO, current = V100, platform = Platform.WINDOWS)
        val store = makeStore(bundled = null)

        store.stage(checker, built200.release, currentVersion = V100) shouldBe V200
        reads.get() shouldBe 1
    }

    private fun replaceBytesAscii(source: ByteArray, find: String, replace: String): ByteArray {
        val f = find.toByteArray(Charsets.US_ASCII)
        val r = replace.toByteArray(Charsets.US_ASCII)
        require(f.size == r.size)
        val out = source.copyOf()
        var i = 0
        while (i <= out.size - f.size) {
            if ((0 until f.size).all { out[i + it] == f[it] }) {
                r.copyInto(out, destinationOffset = i)
                i += f.size
            } else {
                i++
            }
        }
        return out
    }

    private fun createJunction(link: File, target: File): Boolean {
        link.parentFile?.mkdirs()
        val code = ProcessBuilder("cmd", "/c", "mklink", "/J", link.absolutePath, target.absolutePath)
            .redirectErrorStream(true)
            .start()
            .waitFor()
        return code == 0 && Files.exists(link.toPath(), LinkOption.NOFOLLOW_LINKS)
    }

    enum class FaultTarget { MANIFEST, APP, DEPS }

    private companion object {
        const val REPO = "zoukan-test/zoukan"
        const val PLATFORM_ID = "windows-x64"
        val V100: Version = Version.parse("1.0.0")!!
        val V200: Version = Version.parse("2.0.0")!!
        val IS_WINDOWS = System.getProperty("os.name").orEmpty().lowercase().startsWith("win")

        @JvmStatic
        fun networkFaults(): List<Array<Any>> = buildList {
            for (target in FaultTarget.entries) {
                val keep = if (target == FaultTarget.MANIFEST) 20 else 8_192
                add(arrayOf("$target: HTTP 500", target, FixtureFailure.Status(500)))
                add(arrayOf("$target: HTTP 503", target, FixtureFailure.Status(503)))
                add(arrayOf("$target: truncated", target, FixtureFailure.Truncate(keepBytes = keep)))
                add(arrayOf("$target: corrupt", target, FixtureFailure.Corrupt(fromByte = 5)))
                add(arrayOf("$target: drop", target, FixtureFailure.Drop))
                add(arrayOf("$target: stall", target, FixtureFailure.Stall(afterBytes = keep)))
            }
        }
    }
}
