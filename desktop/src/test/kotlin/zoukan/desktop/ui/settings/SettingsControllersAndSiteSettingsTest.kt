package zoukan.desktop.ui.settings

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runDesktopComposeUiTest
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.core.security.SecurityPreferences
import eu.kanade.tachiyomi.network.NetworkPreferences
import eu.kanade.tachiyomi.network.PREF_DOH_CLOUDFLARE
import eu.kanade.tachiyomi.network.PREF_DOH_QUAD9
import exh.favorites.FavoritesSyncStatus
import exh.log.EHLogLevel
import exh.source.ExhPreferences
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.domain.manga.model.Manga
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_cancel
import tachiyomi.i18n.sy.SYMR
import tachiyomi.i18n.sy.mangadex_push_favorites_to_mangadex
import tachiyomi.i18n.sy.mangadex_sync_follows_to_library
import zoukan.desktop.DataFolderLocation
import zoukan.desktop.DataFolderSource
import zoukan.desktop.ZoukanDirs
import zoukan.desktop.browser.blocking.ContentBlockerPreferences
import zoukan.desktop.compat.localized
import zoukan.desktop.security.AppLock
import zoukan.desktop.security.Incognito
import zoukan.desktop.storage.ZoukanStorage
import zoukan.desktop.testing.fakes.FailingSecretStore
import zoukan.desktop.testkit.TestPreferenceStore
import zoukan.extension.DesktopExtensionManager
import zoukan.i18n.desktop.DMR
import zoukan.i18n.desktop.follow_library_on_mangadex_warning
import zoukan.i18n.desktop.follow_on_mangadex
import zoukan.i18n.desktop.igneous_optional
import zoukan.i18n.desktop.refreshing_covers
import zoukan.i18n.desktop.the_passwords_differ
import zoukan.i18n.desktop.to
import zoukan.i18n.desktop.use_at_least_4_characters
import java.io.File

class SettingsControllersTest {

    @TempDir
    lateinit var temp: File

    private fun testIncognito(store: TestPreferenceStore): Incognito {
        val extManager = mockk<DesktopExtensionManager>(relaxed = true) {
            every { installedExtensionsFlow } returns MutableStateFlow(emptyMap())
        }
        return Incognito(store, SourcePreferences(store), extManager, ExhPreferences(store))
    }

    @Test
    fun `SecuritySettingsController manages lock setup, verification, removal, and secret store failures`() = runBlocking {
        val store = TestPreferenceStore()
        val prefs = SecurityPreferences(store)
        val secrets = FailingSecretStore()
        val lock = AppLock(prefs, secrets)
        val controller = SecuritySettingsController(prefs, lock, testIncognito(store), Dispatchers.Unconfined)

        // Enabling lock without a stored password prompts setup
        controller.toggleLock(true) shouldBe SecuritySettingsController.ToggleLockResult.NeedsPasswordSetup
        prefs.useAuthenticator().get() shouldBe false

        // Validation catches short or mismatched passwords before touching secret store
        controller.savePassword(false, "", "123", "123") shouldBe
            SecuritySettingsController.PasswordActionResult.ValidationError(localized(DMR.strings.use_at_least_4_characters))
        controller.savePassword(false, "", "1234", "5678") shouldBe
            SecuritySettingsController.PasswordActionResult.ValidationError(localized(DMR.strings.the_passwords_differ))

        // Setting a valid password enables lock
        controller.savePassword(false, "", "secret1", "secret1") shouldBe
            SecuritySettingsController.PasswordActionResult.Saved
        prefs.useAuthenticator().get() shouldBe true
        lock.hasPassword() shouldBe true

        // Turning lock off and back on reuses stored password
        controller.toggleLock(false) shouldBe SecuritySettingsController.ToggleLockResult.Disabled
        prefs.useAuthenticator().get() shouldBe false
        controller.toggleLock(true) shouldBe SecuritySettingsController.ToggleLockResult.Enabled
        prefs.useAuthenticator().get() shouldBe true

        // Wrong current password rejects password change and removal
        controller.savePassword(true, "wrong", "secret2", "secret2") shouldBe
            SecuritySettingsController.PasswordActionResult.WrongCurrentPassword
        controller.removePassword("wrong") shouldBe
            SecuritySettingsController.PasswordActionResult.WrongCurrentPassword
        lock.hasPassword() shouldBe true

        // Correct current password updates, then removes lock
        controller.savePassword(true, "secret1", "secret2", "secret2") shouldBe
            SecuritySettingsController.PasswordActionResult.Saved
        lock.verify("secret2") shouldBe true
        controller.removePassword("secret2") shouldBe
            SecuritySettingsController.PasswordActionResult.Removed
        lock.hasPassword() shouldBe false
        prefs.useAuthenticator().get() shouldBe false

        // Secret store failure reports an error instead of throwing
        secrets.failOn(FailingSecretStore.Operation.READ, FailingSecretStore.Failure.LOCKED)
        controller.toggleLock(true).shouldBeInstanceOf<SecuritySettingsController.ToggleLockResult.SecretStoreFailed>()
        controller.hasPassword().isFailure shouldBe true
        secrets.heal()

        // Days, time ranges, and per-extension incognito persist cleanly
        controller.saveDays(AppLock.LOCK_MONDAY or AppLock.LOCK_FRIDAY)
        prefs.authenticatorDays().get() shouldBe (AppLock.LOCK_MONDAY or AppLock.LOCK_FRIDAY)

        controller.addTimeRange("23:00", "22:00").shouldBeInstanceOf<SecuritySettingsController.TimeRangeResult.Invalid>()
        controller.addTimeRange("bad", "23:59").shouldBeInstanceOf<SecuritySettingsController.TimeRangeResult.Invalid>()
        controller.addTimeRange("08:30", "17:45") shouldBe
            SecuritySettingsController.TimeRangeResult.Added("${8 * 60 + 30},${17 * 60 + 45}")
        controller.saveTimeRanges(listOf("510,1065"))
        prefs.authenticatorTimeRanges().get() shouldBe setOf("510,1065")
        SecuritySettingsController.timeRangesSummary(prefs.authenticatorTimeRanges().get()) shouldBe
            localized(DMR.strings.to, "08:30", "17:45")

        controller.setExtensionIncognito("eu.kanade.test", true)
        SourcePreferences(store).incognitoExtensions().get() shouldBe setOf("eu.kanade.test")
        controller.setExtensionIncognito("eu.kanade.test", false)
        SourcePreferences(store).incognitoExtensions().get() shouldBe emptySet()
    }

    @Test
    fun `EhSettingsController handles sign-in, sync guards, config upload, and Android format preferences`() = runBlocking {
        val store = TestPreferenceStore()
        val prefs = ExhPreferences(store)
        var loggedOut = 0
        var syncRuns = 0
        var resetCalls = 0
        var shouldFail = false
        var cookieAccepted = true

        val controller = EhSettingsController(
            preferences = prefs,
            loginAction = { !shouldFail },
            cookieLoginAction = { _, _, _ ->
                if (shouldFail) throw IllegalStateException("network")
                cookieAccepted
            },
            logoutAction = { loggedOut++ },
            configureSiteAction = { if (shouldFail) throw IllegalStateException("upload failed") },
            runGalleryUpdateAction = { if (shouldFail) throw IllegalStateException("update failed") },
            runFavoritesSyncAction = { syncRuns++ },
            resetFavoritesSyncAction = {
                if (shouldFail) throw IllegalStateException("db error")
                resetCalls++
            },
            ioDispatcher = Dispatchers.Unconfined,
        )

        controller.signIn().getOrNull() shouldBe true
        controller.signInWithCookies("1", "2", "") shouldBe EhSettingsController.CookieLoginResult.Success
        cookieAccepted = false
        controller.signInWithCookies("1", "2", "") shouldBe EhSettingsController.CookieLoginResult.Rejected

        shouldFail = true
        controller.signInWithCookies("1", "2", "").shouldBeInstanceOf<EhSettingsController.CookieLoginResult.Failed>()
        controller.applySiteSettings().isFailure shouldBe true
        controller.updateGalleriesNow().isFailure shouldBe true
        controller.resetFavoritesSyncState().isFailure shouldBe true

        shouldFail = false
        controller.applySiteSettings().isSuccess shouldBe true
        controller.updateGalleriesNow().isSuccess shouldBe true
        controller.resetFavoritesSyncState().isSuccess shouldBe true
        resetCalls shouldBe 1

        controller.logout()
        loggedOut shouldBe 1

        controller.startFavoritesSync(FavoritesSyncStatus.Processing.DownloadingFavorites) shouldBe false
        controller.startFavoritesSync(FavoritesSyncStatus.Idle) shouldBe true
        controller.startFavoritesSync(FavoritesSyncStatus.SyncError.UnknownSyncError("boom")) shouldBe true
        syncRuns shouldBe 2

        val rows = controller.loadLanguages().map { it.toMutableList() }
        rows[1][1] = true
        controller.saveLanguages(rows)
        controller.loadLanguages()[1][1] shouldBe true

        val shown = controller.loadShownCategories().toMutableList()
        shown[0] = false
        controller.saveShownCategories(shown)
        controller.loadShownCategories()[0] shouldBe false
    }

    @Test
    fun `DataSettingsController handles caches, storage checks, backup guards, and CSV export`() = runBlocking {
        val dataDir = File(temp, "data").apply { mkdirs() }
        val dirs = ZoukanDirs(dataDir)
        val store = TestPreferenceStore()
        val storage = ZoukanStorage(dirs, store)
        var coverCacheCleared = 0
        var coverCacheFail = false
        var chapterCacheFail = false
        var exportFail = false

        val controller = DataSettingsController(
            dirs = dirs,
            clearCoverCacheAction = {
                if (coverCacheFail) throw IllegalStateException("cover io error")
                coverCacheCleared++
            },
            chapterCacheSizeAction = { 4096L },
            clearChapterCacheAction = {
                if (chapterCacheFail) throw IllegalStateException("io error")
                3
            },
            getFavoritesAction = {
                if (exportFail) throw IllegalStateException("db error")
                listOf(Manga.create().copy(ogTitle = "Manga A", ogAuthor = "Author A", ogArtist = "Artist A"))
            },
            ioDispatcher = Dispatchers.Unconfined,
        )

        controller.clearCoverCache().isSuccess shouldBe true
        coverCacheCleared shouldBe 1
        coverCacheFail = true
        controller.clearCoverCache().isFailure shouldBe true

        controller.readChapterCacheSize() shouldBe 4096L
        controller.clearChapterCache().getOrNull() shouldBe 3
        chapterCacheFail = true
        controller.clearChapterCache().isFailure shouldBe true

        controller.hasDefaultStorageDownloads() shouldBe false
        File(dataDir, "${ZoukanStorage.DOWNLOADS}/Src/Title").mkdirs()
        controller.hasDefaultStorageDownloads() shouldBe true

        val newRoot = File(temp, "new-storage").apply { mkdirs() }
        controller.checkStorageFolder(newRoot) shouldBe StorageLocation.Verdict.Ok(hasDownloads = false)
        var invalidated = false
        controller.applyStorageFolder(storage, newRoot.path) { invalidated = true }
        invalidated shouldBe true
        storage.root shouldBe newRoot

        val csvTarget = File(temp, "library.csv")
        controller.exportLibraryCsv(csvTarget, LibraryCsv.Options(title = true, author = true, artist = false)).isSuccess shouldBe true
        csvTarget.readText() shouldBe "Manga A,Author A"

        exportFail = true
        controller.exportLibraryCsv(csvTarget, LibraryCsv.Options(title = true, author = true, artist = true)).isFailure shouldBe true

        controller.canStartBackupOrRestore(null) shouldBe true
        controller.canStartBackupOrRestore("Backing up...") shouldBe false
    }

    @Test
    fun `DataSettingsController reads and updates data folder state across default, configured, portable, and locked modes`() = runBlocking {
        val defaultRoot = File(temp, "df-default").apply { mkdirs() }
        val portableDir = File(temp, "df-app/data").apply { parentFile.mkdirs() }
        val customDir = File(temp, "df-custom")

        val defaultDirs = ZoukanDirs(
            root = defaultRoot,
            localRoot = defaultRoot,
            hidesFromSpotlight = false,
            isDefaultRoot = true,
            source = DataFolderSource.DEFAULT,
            defaultRoot = defaultRoot,
            portableRoot = portableDir,
        )
        val controller = DataSettingsController(defaultDirs, ioDispatcher = Dispatchers.Unconfined)

        val initial = controller.readDataFolderState()
        initial.source shouldBe DataFolderSource.DEFAULT
        initial.nextSource shouldBe DataFolderSource.DEFAULT
        initial.canChange shouldBe true
        initial.canUsePortable shouldBe true
        initial.canReset shouldBe false
        initial.hasPendingChange shouldBe false
        initial.pickerStart shouldBe defaultRoot

        // Picking current nextRoot is Unchanged; picking inside current is InsideCurrent; file is NotWritable
        controller.prepareDataFolderChange(defaultRoot, defaultRoot, initial) shouldBe DataFolderCheckResult.Unchanged
        controller.prepareDataFolderChange(File(defaultRoot, "nested"), File(defaultRoot, "nested"), initial) shouldBe
            DataFolderCheckResult.InsideCurrent
        val blockingFile = File(temp, "not-a-dir").apply { writeText("x") }
        controller.prepareDataFolderChange(blockingFile, blockingFile, initial) shouldBe DataFolderCheckResult.NotWritable
        controller.prepareDataFolderChange(portableDir, portableDir, initial) shouldBe DataFolderCheckResult.Confirm(
            target = portableDir,
            newRoot = portableDir,
            hasDatabase = false,
            isPortable = true,
        )

        // Switch to custom folder (non-existent yet -> pickerStart falls back to currentRoot)
        val configured = controller.applyDataFolder(customDir).getOrThrow()
        configured.nextSource shouldBe DataFolderSource.CONFIGURED
        configured.nextRoot shouldBe customDir.absoluteFile.normalize()
        configured.hasPendingChange shouldBe true
        configured.canReset shouldBe true
        configured.canUsePortable shouldBe true
        configured.pickerStart shouldBe defaultRoot
        controller.prepareDataFolderChange(null, defaultRoot, configured) shouldBe DataFolderCheckResult.RevertPending

        // Switch to portable mode
        val portable = controller.applyDataFolder(portableDir).getOrThrow()
        portable.nextSource shouldBe DataFolderSource.PORTABLE
        portable.nextRoot shouldBe portableDir.absoluteFile.normalize()
        portable.canUsePortable shouldBe false
        portable.canReset shouldBe true
        portable.pickerStart shouldBe portableDir
        controller.prepareDataFolderChange(null, defaultRoot, portable) shouldBe DataFolderCheckResult.RevertPending

        // Reset back to default
        val reset = controller.applyDataFolder(null).getOrThrow()
        reset.nextSource shouldBe DataFolderSource.DEFAULT
        reset.hasPendingChange shouldBe false
        reset.canReset shouldBe false
        reset.canUsePortable shouldBe true

        // OVERRIDE and PORTABLE active dirs cannot be changed in-app
        val overrideDirs = ZoukanDirs(
            root = customDir,
            localRoot = customDir,
            hidesFromSpotlight = false,
            source = DataFolderSource.OVERRIDE,
            defaultRoot = defaultRoot,
            portableRoot = portableDir,
        )
        val overrideState = DataSettingsController(overrideDirs, ioDispatcher = Dispatchers.Unconfined).readDataFolderState()
        overrideState.canChange shouldBe false
        overrideState.canReset shouldBe false
        overrideState.canUsePortable shouldBe false

        val portableActiveDirs = ZoukanDirs(
            root = portableDir,
            localRoot = portableDir,
            hidesFromSpotlight = false,
            source = DataFolderSource.PORTABLE,
            defaultRoot = defaultRoot,
            portableRoot = portableDir,
        )
        val portableActiveState = DataSettingsController(portableActiveDirs, ioDispatcher = Dispatchers.Unconfined).readDataFolderState()
        portableActiveState.canChange shouldBe false
        portableActiveState.canReset shouldBe false
        portableActiveState.canUsePortable shouldBe false

        // Write failure propagates as Result.failure
        val failingController = DataSettingsController(
            defaultDirs,
            ioDispatcher = Dispatchers.Unconfined,
            applyDataFolderAction = { _, _, _, _ -> throw IllegalStateException("disk full") },
        )
        failingController.applyDataFolder(customDir).isFailure shouldBe true
    }

    @Test
    fun `AdvancedSettingsController validates network prefs, clears data, refreshes covers, and saves crash logs`() = runBlocking {
        val dataDir = File(temp, "adv-data").apply { mkdirs() }
        val dirs = ZoukanDirs(dataDir)
        val store = TestPreferenceStore()
        val networkPrefs = NetworkPreferences(store)
        val blockerPrefs = ContentBlockerPreferences(store)
        val exhPrefs = ExhPreferences(store)

        var reindexed = 0
        var appCookiesCleared = 0
        var browserCookiesCleared = 0
        var browserProfileCleared = 0
        var blockListsRefreshed = 0
        var trustRevoked = 0
        var onboardingReopened = 0
        var resetViewerResult = true
        var failWebView = false
        val progressFlow = MutableStateFlow<String?>(null)
        val mangaOk = Manga.create().copy(id = 1L, ogTitle = "Good")
        val mangaBad = Manga.create().copy(id = 2L, ogTitle = "Bad")
        val forgotten = mutableListOf<Long>()
        var memoryCleared = 0

        val controller = AdvancedSettingsController(
            networkPreferences = networkPrefs,
            contentBlockerPreferences = blockerPrefs,
            exhPreferences = exhPrefs,
            dirs = dirs,
            invalidateDownloadCacheAction = { reindexed++ },
            clearAppCookiesAction = { appCookiesCleared++ },
            clearBrowserCookiesAction = { browserCookiesCleared++ },
            clearBrowserProfileAction = {
                if (failWebView) throw IllegalStateException("locked")
                browserProfileCleared++
            },
            refreshBlockListsAction = { blockListsRefreshed++ },
            resetViewerFlagsAction = { resetViewerResult },
            revokeExtensionTrustAction = { trustRevoked++ },
            reopenOnboardingAction = { onboardingReopened++ },
            getFavoritesAction = { listOf(mangaOk, mangaBad) },
            refreshMangaAction = { manga ->
                if (manga.id == 2L) throw IllegalStateException("network")
                manga
            },
            forgetCoverAction = { forgotten += it.id },
            clearMemoryCoversAction = { memoryCleared++ },
            refreshingCovers = progressFlow,
            ioDispatcher = Dispatchers.Unconfined,
        )

        controller.reopenOnboarding()
        onboardingReopened shouldBe 1

        controller.reindexDownloads()
        reindexed shouldBe 1

        controller.clearCookies()
        appCookiesCleared shouldBe 1
        browserCookiesCleared shouldBe 1

        controller.clearWebViewData().isSuccess shouldBe true
        browserCookiesCleared shouldBe 2
        browserProfileCleared shouldBe 1
        failWebView = true
        controller.clearWebViewData().isFailure shouldBe true

        // DoH changes only report restart when value actually changes
        networkPrefs.dohProvider().set(PREF_DOH_QUAD9)
        controller.setDohProvider(PREF_DOH_QUAD9) shouldBe false
        controller.setDohProvider(PREF_DOH_CLOUDFLARE) shouldBe true
        networkPrefs.dohProvider().get() shouldBe PREF_DOH_CLOUDFLARE

        // User-Agent validates header characters, tracks changes, and resets cleanly
        controller.setUserAgent("Bad\u0007Agent") shouldBe AdvancedSettingsController.UserAgentResult.Invalid
        controller.setUserAgent("ZoukanTest/2.0") shouldBe AdvancedSettingsController.UserAgentResult.UpdatedRestartRequired
        controller.setUserAgent("ZoukanTest/2.0") shouldBe AdvancedSettingsController.UserAgentResult.Unchanged
        controller.resetUserAgent() shouldBe true
        controller.resetUserAgent() shouldBe false

        // Block lists filter non-https entries and refresh only on change
        controller.updateBlockLists("https://example.org/a.txt\nhttp://insecure.example/b.txt\nhttps://example.org/a.txt") shouldBe true
        blockerPrefs.listUrls().get() shouldBe "https://example.org/a.txt"
        blockListsRefreshed shouldBe 1
        controller.updateBlockLists("https://example.org/a.txt") shouldBe false
        blockListsRefreshed shouldBe 1

        controller.resetViewerFlags() shouldBe true
        resetViewerResult = false
        controller.resetViewerFlags() shouldBe false

        controller.revokeExtensionTrust()
        trustRevoked shouldBe 1

        controller.setLogLevel(EHLogLevel.MINIMAL.ordinal) shouldBe false
        controller.setLogLevel(EHLogLevel.EXTRA.ordinal) shouldBe true
        exhPrefs.logLevel(false).get() shouldBe EHLogLevel.EXTRA.ordinal

        val crashFile = File(temp, "crash_logs.txt")
        controller.saveCrashLogs(crashFile).isSuccess shouldBe true
        crashFile.exists() shouldBe true

        // Cover refresh counts partial failures, clears memory cache, and resets progress
        controller.refreshLibraryCovers() shouldBe 1
        forgotten shouldBe listOf(1L, 1L, 2L)
        memoryCleared shouldBe 1
        controller.refreshingCoversState.value shouldBe null

        // Concurrent guard when already refreshing
        progressFlow.value = localized(DMR.strings.refreshing_covers)
        controller.refreshLibraryCovers() shouldBe null
    }
}

@OptIn(ExperimentalTestApi::class)
class EhCookieFieldsTest {
    @Test
    fun `the pass hash cookie field is masked`() = runDesktopComposeUiTest {
        setContent {
            EhCookieFields("123", {}, "abcdef123", {}, "", {})
        }

        // A masked field is marked as a password; its semantics text is the typed value, so the
        // mark is what the test can check
        onNode(hasSetTextAction() and hasText("ipb_pass_hash"))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))
    }

    @Test
    fun `cookie fields advance focus on Enter and submit on last field`() = runDesktopComposeUiTest {
        var submitted = 0
        setContent {
            EhCookieFields("123", {}, "abcdef123", {}, "", {}, onSubmit = { submitted++ })
        }
        waitForIdle()

        onNode(hasSetTextAction() and hasText("ipb_member_id")).assertIsFocused()
        onNode(hasSetTextAction() and hasText("ipb_member_id")).performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        onNode(hasSetTextAction() and hasText("ipb_pass_hash")).assertIsFocused()

        onNode(hasSetTextAction() and hasText("ipb_pass_hash")).performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        onNode(hasSetTextAction() and hasText(localized(DMR.strings.igneous_optional))).assertIsFocused()

        onNode(hasSetTextAction() and hasText(localized(DMR.strings.igneous_optional))).performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        submitted shouldBe 1
    }
}

/**
 * The E-Hentai language and front-page category settings keep Android's format (backups carry
 * them between the apps), and a short or broken value no longer breaks the dialogs.
 */
class EhSettingsFormatTest {
    private val defaults = ExhPreferences(InMemoryPreferenceStore())

    @Test
    fun `Android's defaults read as all off and write back unchanged`() {
        val languages = defaults.exhSettingsLanguages().get()
        EhSettingsFormat.parseLanguages(languages).flatten().any { it } shouldBe false
        EhSettingsFormat.formatLanguages(EhSettingsFormat.parseLanguages(languages)) shouldBe languages

        val categories = defaults.exhEnabledCategories().get()
        EhSettingsFormat.parseShownCategories(categories) shouldBe List(10) { true }
        EhSettingsFormat.formatShownCategories(EhSettingsFormat.parseShownCategories(categories)) shouldBe categories
    }

    @Test
    fun `a language filter is written as Android's original-translated-rewrite lines`() {
        val rows = EhSettingsFormat.parseLanguages(defaults.exhSettingsLanguages().get()).map { it.toMutableList() }
        // English translated, Chinese rewrite
        rows[1][1] = true
        rows[2][2] = true
        val lines = EhSettingsFormat.formatLanguages(rows).split("\n")
        lines.size shouldBe 17
        lines[1] shouldBe "false*true*false"
        lines[2] shouldBe "false*false*true"
        lines.filterIndexed { i, _ -> i != 1 && i != 2 }.all { it == "false*false*false" } shouldBe true
    }

    @Test
    fun `Japanese has no original filter, as on Android`() {
        val rows = EhSettingsFormat.parseLanguages("true*true*false")
        rows[0] shouldBe listOf(false, true, false)
        EhSettingsFormat.formatLanguages(listOf(listOf(true, false, true))).lines().first() shouldBe "false*false*true"
    }

    @Test
    fun `a short or broken languages value reads as off and is written back whole`() {
        val rows = EhSettingsFormat.parseLanguages("false*true\nnonsense")
        rows.size shouldBe 17
        rows.all { it.size == 3 } shouldBe true
        rows[0] shouldBe listOf(false, true, false)
        rows[1] shouldBe listOf(false, false, false)
        EhSettingsFormat.formatLanguages(rows).lines().size shouldBe 17
        EhSettingsFormat.parseLanguages("").size shouldBe 17
    }

    @Test
    fun `front page categories store whether each is hidden`() {
        val shown = MutableList(10) { true }
        // Doujinshi and Misc hidden
        shown[0] = false
        shown[9] = false
        EhSettingsFormat.formatShownCategories(shown) shouldBe "true,false,false,false,false,false,false,false,false,true"
        EhSettingsFormat.parseShownCategories("true,false") shouldBe listOf(false) + List(9) { true }
        EhSettingsFormat.formatShownCategories(EhSettingsFormat.parseShownCategories("true,false")).split(",").size shouldBe 10
    }
}

@OptIn(ExperimentalTestApi::class)
class MangaDexSettingsTest {
    private val rowTitle get() = localized(SYMR.strings.mangadex_push_favorites_to_mangadex)

    @Test
    fun `following the library on MangaDex asks first`() = runDesktopComposeUiTest {
        var followed = 0
        setContent { FollowLibraryRow(enabled = true, count = { 3 }) { followed++ } }

        onNodeWithText(rowTitle).performClick()
        waitForIdle()

        followed shouldBe 0
        onNodeWithText(localized(DMR.strings.follow_library_on_mangadex_warning, 3), substring = true).assertExists()

        onNodeWithText(localized(DMR.strings.follow_on_mangadex)).performClick()
        waitForIdle()
        followed shouldBe 1
    }

    @Test
    fun `cancelling the MangaDex follow changes nothing`() = runDesktopComposeUiTest {
        var followed = 0
        setContent { FollowLibraryRow(enabled = true, count = { 3 }) { followed++ } }

        onNodeWithText(rowTitle).performClick()
        waitForIdle()
        onNodeWithText(localized(MR.strings.action_cancel)).performClick()
        waitForIdle()

        followed shouldBe 0
        onNodeWithText(localized(DMR.strings.follow_on_mangadex)).assertDoesNotExist()
    }

    @Test
    fun `cancelling the sync follows dialog confirms nothing`() = runDesktopComposeUiTest {
        var confirmed: Set<String>? = null
        setContent { SyncFollowsDialog(onDismiss = {}, onConfirm = { confirmed = it }) }

        onNodeWithText(localized(SYMR.strings.mangadex_sync_follows_to_library)).assertExists()
        onNodeWithText(localized(MR.strings.action_cancel)).performClick()
        waitForIdle()
        confirmed shouldBe null
    }
}
