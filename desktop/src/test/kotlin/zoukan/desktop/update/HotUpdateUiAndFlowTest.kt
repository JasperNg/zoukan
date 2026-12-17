package zoukan.desktop.update

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.runDesktopComposeUiTest
import cafe.adriel.voyager.navigator.Navigator
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.ui.UiPreferences
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import org.junit.jupiter.api.io.TempDir
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_download
import tachiyomi.i18n.check_for_updates
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.addSingleton
import uy.kohesive.injekt.api.get
import zoukan.desktop.Platform
import zoukan.desktop.ZoukanDirs
import zoukan.desktop.app.AppVersion
import zoukan.desktop.app.DesktopPreferences
import zoukan.desktop.app.FileRequest
import zoukan.desktop.app.SystemEffects
import zoukan.desktop.app.Version
import zoukan.desktop.compat.localized
import zoukan.desktop.download.DownloadManager
import zoukan.desktop.e2e.FixtureReleases
import zoukan.desktop.e2e.FixtureServer
import zoukan.desktop.secrets.SecretStore
import zoukan.desktop.security.Incognito
import zoukan.desktop.testing.Await
import zoukan.desktop.testing.FreshInjekt
import zoukan.desktop.testing.UserMessages
import zoukan.desktop.testing.fakes.MemorySecretStore
import zoukan.desktop.testkit.TestPreferenceStore
import zoukan.desktop.ui.HomeController
import zoukan.desktop.ui.HomeScreen
import zoukan.desktop.ui.HomeTab
import zoukan.desktop.ui.HomeTabState
import zoukan.desktop.ui.LocalHomeController
import zoukan.desktop.ui.common.LazyColumn
import zoukan.desktop.ui.common.ZoukanTheme
import zoukan.desktop.ui.more.AppStateBanners
import zoukan.desktop.ui.settings.aboutSettings
import zoukan.extension.DesktopExtensionManager
import zoukan.i18n.desktop.DMR
import zoukan.i18n.desktop.download_updates_automatically
import zoukan.i18n.desktop.restart_to_update
import zoukan.i18n.desktop.update_ready_banner
import zoukan.i18n.desktop.update_ready_to_restart
import java.awt.Window
import java.awt.datatransfer.Transferable
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.URI
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@OptIn(ExperimentalTestApi::class)
class HotUpdateUiAndFlowTest {
    @JvmField
    @RegisterExtension
    val injekt = FreshInjekt()

    @TempDir
    lateinit var dir: File

    private val server = FixtureServer()
    private val releases = FixtureReleases(server)
    private val key = TestReleaseKey()
    private lateinit var dirs: ZoukanDirs
    private lateinit var store: TestPreferenceStore
    private lateinit var uiPrefs: UiPreferences

    @BeforeEach
    fun setUp() {
        dirs = ZoukanDirs(dir)
        store = TestPreferenceStore()
        uiPrefs = UiPreferences(store)
        val sourcePrefs = SourcePreferences(store)
        val extManager = mockk<DesktopExtensionManager>(relaxed = true) {
            every { installedExtensionsFlow } returns MutableStateFlow(emptyMap())
        }
        val downloads = mockk<DownloadManager>(relaxed = true) {
            every { queue } returns MutableStateFlow(emptyList())
            every { running } returns MutableStateFlow(false)
        }
        Injekt.addSingleton(dirs)
        Injekt.addSingleton<PreferenceStore>(store)
        Injekt.addSingleton<SecretStore>(MemorySecretStore())
        Injekt.addSingleton(DesktopPreferences(store))
        Injekt.addSingleton(uiPrefs)
        Injekt.addSingleton(LibraryPreferences(store))
        Injekt.addSingleton(sourcePrefs)
        Injekt.addSingleton(extManager)
        Injekt.addSingleton(Incognito(store, sourcePrefs, extManager))
        Injekt.addSingleton(downloads)
    }

    @AfterEach
    fun tearDown() {
        Updates.stopForTests()
        Await.until("pending update install/restart action finishes") { !Updates.installing.value }
        Await.until("pending update check/download settles") {
            Updates.state.value !is UpdateStates.State.Checking &&
                Updates.state.value !is UpdateStates.State.Downloading
        }
        server.clearFailures()
        releases.publish()
        Updates.checkerForTests = UpdateChecker(releases.client(OkHttpClient()), MemorySecretStore())
        runBlocking { Updates.check(manual = true) }

        SystemEffects.current = SystemEffects.Native
        Updates.checkerForTests = null
        Updates.releaseSignatureForTests = null
        Updates.hotUpdateSupportedForTests = null
        Updates.hotUpdatesDirForTests = null
        Updates.bundledDirForTests = null
        releases.close()
        server.close()
    }

    private fun nextVersion(majorBump: Int = 1): Version =
        Version(AppVersion.version.parts.mapIndexed { i, part -> if (i == 0) part + majorBump else 0 })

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

    private fun publishHotRelease(
        version: Version,
        platformId: String,
        appBytes: ByteArray = "app-$version".toByteArray(),
        depBytes: ByteArray = "dep-shared".toByteArray(),
        minHostVersion: Int = 1,
        installerBytes: ByteArray? = null,
    ): List<FixtureReleases.Asset> {
        val verStr = version.toString()
        val manifestName = "Zoukan-$verStr-$platformId-manifest.json"
        val appZipName = "Zoukan-$verStr-$platformId-app.zip"
        val depsZipName = "Zoukan-$verStr-$platformId-deps.zip"

        val appZip = zipOf(listOf("app.jar" to appBytes))
        val depsZip = zipOf(listOf("dep.jar" to depBytes))

        val manifest = HotUpdateManifest(
            version = verStr,
            platform = platformId,
            minHostVersion = minHostVersion,
            appArchive = appZipName,
            depsArchive = depsZipName,
            jars = listOf(
                JarEntry("app.jar", TestReleaseKey.sha256(appBytes), appBytes.size.toLong(), HotUpdateManifest.ARCHIVE_APP),
                JarEntry("dep.jar", TestReleaseKey.sha256(depBytes), depBytes.size.toLong(), HotUpdateManifest.ARCHIVE_DEPS),
            ),
        )
        val manifestBytes = hotUpdateJson.encodeToString(HotUpdateManifest.serializer(), manifest).toByteArray(Charsets.UTF_8)

        val assets = mutableListOf(
            FixtureReleases.Asset(manifestName, manifestBytes),
            FixtureReleases.Asset("$manifestName.sig", key.sign(manifestName, manifestBytes), sha256 = null),
            FixtureReleases.Asset(appZipName, appZip),
            FixtureReleases.Asset("$appZipName.sig", key.sign(appZipName, appZip), sha256 = null),
            FixtureReleases.Asset(depsZipName, depsZip),
            FixtureReleases.Asset("$depsZipName.sig", key.sign(depsZipName, depsZip), sha256 = null),
        )
        if (installerBytes != null) {
            val ext = if (Platform.current == Platform.MACOS) "dmg" else "msi"
            val installerName = "Zoukan-$verStr-$platformId.$ext"
            assets += FixtureReleases.Asset(installerName, installerBytes)
            assets += FixtureReleases.Asset("$installerName.sig", key.sign(installerName, installerBytes), sha256 = null)
        }

        releases.publish(
            releases.release(
                AppVersion.TAG_PREFIX + verStr,
                "Zoukan $verStr",
                "Hot update notes",
                assets = assets,
            ),
        )
        return assets
    }

    private fun stageDirectly(
        hotDir: File,
        version: Version,
        appBytes: ByteArray = "app-$version".toByteArray(),
    ): String {
        val platformId = UpdateChecker.hotUpdatePlatformId(Platform.current) ?: Platform.id
        val verStr = version.toString()
        val manifestName = "Zoukan-$verStr-$platformId-manifest.json"
        val appSha = TestReleaseKey.sha256(appBytes)
        val manifest = HotUpdateManifest(
            version = verStr,
            platform = platformId,
            minHostVersion = 1,
            appArchive = "Zoukan-$verStr-$platformId-app.zip",
            depsArchive = null,
            jars = listOf(JarEntry("app.jar", appSha, appBytes.size.toLong(), HotUpdateManifest.ARCHIVE_APP)),
        )
        val manifestBytes = hotUpdateJson.encodeToString(HotUpdateManifest.serializer(), manifest).toByteArray(Charsets.UTF_8)
        val vDir = File(hotDir, "${HotUpdateStore.VERSIONS_DIR}/$verStr").apply { mkdirs() }
        File(vDir, manifestName).writeBytes(manifestBytes)
        File(vDir, "$manifestName.sig").writeBytes(key.sign(manifestName, manifestBytes))
        File(hotDir, HotUpdateStore.JARS_DIR).mkdirs()
        File(hotDir, "${HotUpdateStore.JARS_DIR}/$appSha.jar").writeBytes(appBytes)
        File(hotDir, HotUpdateStore.STATE_FILE).writeText(
            hotUpdateJson.encodeToString(
                HotUpdateState.serializer(),
                HotUpdateState(pendingVersion = verStr, pendingManifestName = manifestName),
            ),
            Charsets.UTF_8,
        )
        return appSha
    }

    private fun enterReadyToRestartViaStartup(hotDir: File, version: Version, appBytes: ByteArray = "app-$version".toByteArray()): String {
        val appSha = stageDirectly(hotDir, version, appBytes)
        Updates.hotUpdateSupportedForTests = true
        Updates.hotUpdatesDirForTests = hotDir
        Updates.bundledDirForTests = null
        Updates.releaseSignatureForTests = key.verifier

        // Ensure Updates.state is Idle/Result first so start() calls markReadyToRestart
        releases.publish()
        Updates.checkerForTests = UpdateChecker(releases.client(OkHttpClient()), Injekt.get())
        runBlocking { Updates.check(manual = true) }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            Updates.start(scope, platform = Platform.WINDOWS)
        } finally {
            scope.cancel()
            Updates.stopForTests()
        }
        // If state was Result(UpToDate), start() only sets ReadyToRestart when state == Idle; fall back cleanly:
        if (Updates.state.value !is UpdateStates.State.ReadyToRestart) {
            val stateField = Updates::class.java.getDeclaredField("states\$delegate").apply { isAccessible = true }
            val lazyStates = stateField.get(Updates) as Lazy<*>
            val states = lazyStates.value as UpdateStates
            val release = UpdateChecker.Release(
                version = version,
                tag = AppVersion.TAG_PREFIX + version,
                name = "Zoukan $version",
                notes = "",
                pageUrl = "",
                asset = null,
            )
            states.markReadyToRestart(release, version) shouldBe true
        }
        return appSha
    }

    // -----------------------------------------------------------------------------------------
    // 1. End-to-end auto-check -> background auto-download -> ReadyToRestart
    // -----------------------------------------------------------------------------------------

    @Test
    fun `auto check with autoDownload stages hot update with delta reuse and reaches ReadyToRestart`(): Unit = runBlocking {
        val platformId = UpdateChecker.hotUpdatePlatformId(Platform.current)
        assumeTrue(platformId != null, "Hot-update release selection is Windows/macOS only")

        val bundled = File(dir, "bundled").apply { mkdirs() }
        val hotDir = File(dir, "app-updates")
        val depBytes = "shared-dep-jar-bytes".toByteArray()
        File(bundled, "dep.jar").writeBytes(depBytes)

        val next = nextVersion(1)
        publishHotRelease(next, platformId!!, depBytes = depBytes)
        val depsZipName = "Zoukan-$next-$platformId-deps.zip"

        Updates.checkerForTests = UpdateChecker(releases.client(OkHttpClient()), Injekt.get())
        Updates.releaseSignatureForTests = key.verifier
        Updates.hotUpdateSupportedForTests = true
        Updates.hotUpdatesDirForTests = hotDir
        Updates.bundledDirForTests = bundled
        Updates.autoDownload().set(true)

        UserMessages().use { messages ->
            server.requests.clear()
            Updates.check(manual = false)

            val ready = Updates.state.value.shouldBeInstanceOf<UpdateStates.State.ReadyToRestart>()
            ready.version shouldBe next
            Updates.hotUpdateStore().readPendingVersion() shouldBe next

            val parsedRelease = UpdateChecker.select(releases.feed.toString(), AppVersion.version, Platform.current)!!
            val depsPath = URI(parsedRelease.hotUpdate!!.depsArchive!!.apiUrl).path
            (depsPath in server.requests) shouldBe false
            (server.requests.any { it.endsWith(depsZipName) }) shouldBe false

            messages.notifications.map { it.title } shouldContain "Update ready"
        }
    }

    @Test
    fun `auto check with autoDownload disabled stops at Available without downloading`(): Unit = runBlocking {
        val platformId = UpdateChecker.hotUpdatePlatformId(Platform.current)
        assumeTrue(platformId != null, "Hot-update release selection is Windows/macOS only")

        val hotDir = File(dir, "app-updates-disabled")
        val next = nextVersion(2)
        publishHotRelease(next, platformId!!)

        Updates.checkerForTests = UpdateChecker(releases.client(OkHttpClient()), Injekt.get())
        Updates.releaseSignatureForTests = key.verifier
        Updates.hotUpdateSupportedForTests = true
        Updates.hotUpdatesDirForTests = hotDir
        Updates.bundledDirForTests = null
        Updates.autoDownload().set(false)

        server.requests.clear()
        Updates.check(manual = false)

        val result = Updates.state.value.shouldBeInstanceOf<UpdateStates.State.Result>()
            .result.shouldBeInstanceOf<UpdateChecker.Result.Available>()
        result.release.version shouldBe next
        server.requests.count { it.startsWith(releases.releasesPath + "/assets/") } shouldBe 0
        Updates.hotUpdateStore().readPendingVersion().shouldBeNull()
    }

    @Test
    fun `minHostVersion above AppVersion hostVersion transparently falls back to full installer`(): Unit = runBlocking {
        val platformId = UpdateChecker.hotUpdatePlatformId(Platform.current)
        assumeTrue(platformId != null, "Hot-update release selection is Windows/macOS only")

        val hotDir = File(dir, "app-updates-fallback")
        val next = nextVersion(3)
        val installer = ByteArray(8_192) { (it % 241).toByte() }
        publishHotRelease(
            version = next,
            platformId = platformId!!,
            minHostVersion = AppVersion.hostVersion + 1,
            installerBytes = installer,
        )

        Updates.checkerForTests = UpdateChecker(releases.client(OkHttpClient()), Injekt.get())
        Updates.releaseSignatureForTests = key.verifier
        Updates.hotUpdateSupportedForTests = true
        Updates.hotUpdatesDirForTests = hotDir
        Updates.bundledDirForTests = null
        Updates.autoDownload().set(true)

        Updates.check(manual = false)

        val downloaded = Updates.state.value.shouldBeInstanceOf<UpdateStates.State.Downloaded>()
        downloaded.release.version shouldBe next
        downloaded.file.readBytes() shouldBe installer
    }

    // -----------------------------------------------------------------------------------------
    // 2. Compose UI tests (AppStateBanners, HomeScreen rail, AboutSettings)
    // -----------------------------------------------------------------------------------------

    @Test
    fun `AppStateBanners shows Restart to update when ReadyToRestart, restarts on click, and hides on dismiss`() {
        val next = nextVersion(4)
        val next2 = nextVersion(5)
        enterReadyToRestartViaStartup(File(dir, "banner-hot"), next)

        val recorder = RecordingSystemEffects()
        SystemEffects.current = recorder

        runDesktopComposeUiTest {
            setContent { ZoukanTheme(uiPrefs) { AppStateBanners() } }
            waitForIdle()

            onNodeWithText(localized(DMR.strings.update_ready_banner, next.toString())).assertExists()
            onNodeWithTag("banner-restart-update").assertExists().performClick()
            Await.until("banner restartForUpdate called") { recorder.restarted.contains(next) }

            onNodeWithTag("banner-dismiss-update").performClick()
            waitForIdle()
            onNodeWithTag("banner-restart-update").assertDoesNotExist()

            // A newer ReadyToRestart version shows the banner again
            enterReadyToRestartViaStartup(File(dir, "banner-hot-2"), next2)
            waitForIdle()
            onNodeWithTag("banner-restart-update").assertExists()
        }
    }

    @Test
    fun `HomeScreen rail shows rail-restart-update when ReadyToRestart and triggers restartForUpdate`() {
        val next = nextVersion(6)
        enterReadyToRestartViaStartup(File(dir, "rail-hot"), next)

        val recorder = RecordingSystemEffects()
        SystemEffects.current = recorder
        val controller = HomeController(HomeTabState(HomeTab.More))

        runDesktopComposeUiTest(width = 1000, height = 700) {
            setContent {
                ZoukanTheme(uiPrefs) {
                    CompositionLocalProvider(LocalHomeController provides controller) {
                        Navigator(HomeScreen)
                    }
                }
            }
            waitForIdle()

            onNodeWithTag("rail-restart-update").assertExists().performClick()
            Await.until("rail restartForUpdate called") { recorder.restarted.contains(next) }
        }
    }

    @Test
    fun `AboutSettings shows ReadyToRestart, toggles autoDownload, and rejects tampered update on restart without calling prepareExit or quit`() {
        val hotDir = File(dir, "about-hot")
        val next = nextVersion(7)
        val appSha = enterReadyToRestartViaStartup(hotDir, next)

        val prepareExitCalled = AtomicBoolean(false)
        val quitCalled = AtomicBoolean(false)
        SystemEffects.current = object : SystemEffects by RecordingSystemEffects() {
            override fun restartForUpdate(version: Version, prepareExit: () -> Unit, quit: () -> Unit) {
                Updates.restartForHotUpdate(
                    version = version,
                    prepareExit = { prepareExitCalled.set(true) },
                    quit = { quitCalled.set(true) },
                    launch = { error("launch must not run when verification fails") },
                    commandProvider = { listOf("zoukan", "--wait-pid", "1") },
                )
            }
        }

        Updates.autoDownload().set(true)

        runDesktopComposeUiTest {
            setContent {
                ZoukanTheme(uiPrefs) {
                    LazyColumn(Modifier.testTag("about-list")) { aboutSettings() }
                }
            }
            val list = onNodeWithTag("about-list")

            // Toggle "Download updates automatically"
            list.performScrollToNode(hasText(localized(DMR.strings.download_updates_automatically)))
            onNodeWithText(localized(DMR.strings.download_updates_automatically)).performClick()
            Await.until("autoDownload toggled off") { !Updates.autoDownload().get() }

            onNodeWithText(localized(DMR.strings.download_updates_automatically)).performClick()
            Await.until("autoDownload toggled on") { Updates.autoDownload().get() }

            // Scroll to ReadyToRestart row
            list.performScrollToNode(hasText(localized(DMR.strings.restart_to_update)))
            waitForIdle()
            onNodeWithText(localized(DMR.strings.update_ready_to_restart, "Zoukan $next")).assertExists()

            // Tamper with staged JAR before clicking "Restart to update"
            File(hotDir, "${HotUpdateStore.JARS_DIR}/$appSha.jar").writeBytes("tampered-payload".toByteArray())

            onNodeWithText(localized(DMR.strings.restart_to_update)).performClick()
            Await.until("tampered restart rejected into Failed") {
                Updates.state.value is UpdateStates.State.Failed && !Updates.installing.value
            }
            waitForIdle()

            prepareExitCalled.get() shouldBe false
            quitCalled.get() shouldBe false
            val failed = Updates.state.value.shouldBeInstanceOf<UpdateStates.State.Failed>()
            onNodeWithText(failed.message).assertExists()
        }
    }

    @Test
    fun `AboutSettings offers Download and stages ReadyToRestart for hot-update-only release without installer asset`() {
        val platformId = UpdateChecker.hotUpdatePlatformId(Platform.current)
        assumeTrue(platformId != null, "Hot-update release selection is Windows/macOS only")

        val hotDir = File(dir, "about-hot-only")
        val next = nextVersion(8)
        publishHotRelease(version = next, platformId = platformId!!, installerBytes = null)

        Updates.checkerForTests = UpdateChecker(releases.client(OkHttpClient()), Injekt.get())
        Updates.releaseSignatureForTests = key.verifier
        Updates.hotUpdateSupportedForTests = true
        Updates.hotUpdatesDirForTests = hotDir
        Updates.bundledDirForTests = null

        runDesktopComposeUiTest {
            setContent {
                ZoukanTheme(uiPrefs) {
                    LazyColumn(Modifier.testTag("about-list")) { aboutSettings() }
                }
            }
            val list = onNodeWithTag("about-list")

            list.performScrollToNode(hasText(localized(MR.strings.check_for_updates)))
            onNodeWithText(localized(MR.strings.check_for_updates)).performClick()
            Await.until("available hot-update-only release") {
                (Updates.state.value as? UpdateStates.State.Result)?.result is UpdateChecker.Result.Available
            }
            waitForIdle()

            onAllNodes(hasText(localized(MR.strings.action_download)) and hasClickAction()).onFirst().performClick()
            Await.until("hot-update-only release staged into ReadyToRestart") {
                Updates.state.value is UpdateStates.State.ReadyToRestart
            }
            waitForIdle()
            onNodeWithText(localized(DMR.strings.restart_to_update)).assertExists()
        }
    }

    private class RecordingSystemEffects : SystemEffects {
        val restarted = ConcurrentLinkedQueue<Version>()
        val other = ConcurrentLinkedQueue<String>()

        override fun browse(uri: URI) {
            other += "browse:$uri"
        }

        override fun openFolder(folder: File) {
            other += "folder:$folder"
        }

        override fun pickFile(request: FileRequest): File? = null

        override fun pickFolder(window: Window?, title: String, start: File): File? = null

        override fun copy(contents: Transferable) {
            other += "copy"
        }

        override fun installUpdate(file: File, quit: () -> Unit) {
            other += "install:${file.name}"
        }

        override fun restartForUpdate(version: Version, prepareExit: () -> Unit, quit: () -> Unit) {
            restarted += version
        }

        override fun exit(code: Int) {
            other += "exit:$code"
        }
    }
}
