package zoukan.desktop.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runDesktopComposeUiTest
import cafe.adriel.voyager.core.model.screenModelScope
import cafe.adriel.voyager.core.screen.Screen
import cafe.adriel.voyager.navigator.Navigator
import eu.kanade.domain.source.service.SourcePreferences
import io.kotest.assertions.withClue
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import org.junit.jupiter.api.io.TempDir
import tachiyomi.core.common.preference.DesktopPreferenceStore
import tachiyomi.data.DatabaseHandler
import tachiyomi.data.GetSourceIdsWithNonLibraryManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_cancel
import tachiyomi.i18n.action_create
import tachiyomi.i18n.action_delete
import tachiyomi.i18n.action_ok
import tachiyomi.i18n.action_reset
import tachiyomi.i18n.action_save
import tachiyomi.i18n.cache_delete_error
import tachiyomi.i18n.library_list
import tachiyomi.i18n.pref_restore_backup
import tachiyomi.i18n.pref_storage_location
import tachiyomi.i18n.title
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.addSingleton
import xyz.nulldev.androidcompat.io.sharedprefs.ForTestsOnly
import xyz.nulldev.androidcompat.io.sharedprefs.JavaSharedPreferences
import zoukan.desktop.DataFolderLocation
import zoukan.desktop.DataFolderSource
import zoukan.desktop.ZoukanDirs
import zoukan.desktop.app.FileRequest
import zoukan.desktop.app.SystemEffects
import zoukan.desktop.backup.BackupValidator
import zoukan.desktop.backup.SafetySnapshot
import zoukan.desktop.compat.localized
import zoukan.desktop.download.DownloadManager.CleanupItem
import zoukan.desktop.download.DownloadManager.CleanupPlan
import zoukan.desktop.download.DownloadManager.CleanupReason
import zoukan.desktop.storage.ZoukanStorage
import zoukan.desktop.testing.Await
import zoukan.desktop.testing.FreshInjekt
import zoukan.desktop.testing.UserMessages
import zoukan.desktop.testkit.TestPreferenceStore
import zoukan.desktop.ui.browse.deleteSourceCategory
import zoukan.desktop.ui.browse.renameSourceCategory
import zoukan.desktop.ui.settings.ServerAddress.Verdict
import zoukan.i18n.desktop.DMR
import zoukan.i18n.desktop.cleanup_preview_permanent
import zoukan.i18n.desktop.cleanup_preview_read
import zoukan.i18n.desktop.cleanup_preview_trash
import zoukan.i18n.desktop.cleanup_preview_unfinished
import zoukan.i18n.desktop.clear_cover_cache
import zoukan.i18n.desktop.could_not_leave_storage_folder_out_of_time_machine
import zoukan.i18n.desktop.data_folder
import zoukan.i18n.desktop.data_folder_change_warning
import zoukan.i18n.desktop.data_folder_has_database
import zoukan.i18n.desktop.data_folder_is_synced
import zoukan.i18n.desktop.data_folder_override_note
import zoukan.i18n.desktop.data_folder_pending
import zoukan.i18n.desktop.data_folder_pending_portable
import zoukan.i18n.desktop.data_folder_portable_active
import zoukan.i18n.desktop.data_folder_portable_note
import zoukan.i18n.desktop.data_folder_secret_store_note
import zoukan.i18n.desktop.hide_value
import zoukan.i18n.desktop.open_the_data_folder
import zoukan.i18n.desktop.plain_http_refused
import zoukan.i18n.desktop.replace
import zoukan.i18n.desktop.replace_server_library
import zoukan.i18n.desktop.replace_server_library_warning
import zoukan.i18n.desktop.reset_sync_time_warning
import zoukan.i18n.desktop.reset_the_last_sync_time
import zoukan.i18n.desktop.show_value
import zoukan.i18n.desktop.storage_change_warning
import zoukan.i18n.desktop.storage_folder_has_downloads
import zoukan.i18n.desktop.storage_folder_may_be_synced
import zoukan.i18n.desktop.use_app_folder
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalTestApi::class, ForTestsOnly::class)
class StorageLocationTest {

    @TempDir
    lateinit var temp: File

    @AfterEach
    fun waitForWriters() {
        JavaSharedPreferences.awaitPendingSaves()
    }

    @Test
    fun `a path that is not a writable folder is refused`() {
        val file = File(temp, "file.txt").apply { writeText("x") }
        StorageLocation.check(file) shouldBe StorageLocation.Verdict.NotWritable
        StorageLocation.check(File(file, "sub")) shouldBe StorageLocation.Verdict.NotWritable
    }

    @Test
    fun `a read-only folder is refused`() {
        assumeFalse(System.getProperty("os.name").startsWith("Windows"))
        val folder = File(temp, "readonly").apply { mkdirs() }
        folder.setWritable(false)
        try {
            StorageLocation.check(folder) shouldBe StorageLocation.Verdict.NotWritable
        } finally {
            folder.setWritable(true)
        }
    }

    @Test
    fun `a folder that already holds downloads is flagged`() {
        File(temp, "other/downloads/Src/Title/ch.cbz").apply { parentFile.mkdirs() }.writeText("x")
        StorageLocation.check(File(temp, "other")) shouldBe StorageLocation.Verdict.Ok(hasDownloads = true)
        StorageLocation.check(File(temp, "empty").apply { mkdirs() }) shouldBe StorageLocation.Verdict.Ok(hasDownloads = false)
    }

    @Test
    fun `checking a folder leaves nothing behind`() {
        val folder = File(temp, "fresh").apply { mkdirs() }
        StorageLocation.check(folder)
        folder.listFiles().orEmpty().size shouldBe 0
    }

    @Test
    fun `changing the folder leaves the old downloads untouched`() {
        val dataDir = File(temp, "data")
        val storage = ZoukanStorage(
            ZoukanDirs(dataDir),
            DesktopPreferenceStore(JavaSharedPreferences("storage_location_test_${System.nanoTime()}")),
        )
        File(storage.downloads, "Src/Title/one.cbz").apply { parentFile.mkdirs() }.writeBytes(byteArrayOf(1, 2, 3))
        File(storage.downloads, "Src/Title/two.cbz").writeBytes(byteArrayOf(4, 5, 6, 7))
        File(storage.autoBackups, "backup.tachibk").apply { parentFile.mkdirs() }.writeBytes(byteArrayOf(8, 9))
        val before = hashes(dataDir)
        before.size shouldBe 3

        val newDir = File(temp, "new")
        var invalidated = false
        StorageLocation.apply(storage, newDir.path) { invalidated = true }

        invalidated shouldBe true
        storage.root shouldBe newDir
        hashes(dataDir) shouldBe before
        File(newDir, ZoukanStorage.DOWNLOADS).exists() shouldBe false
    }

    @Test
    fun `choosing a new folder says the downloads stay in the old one`() = runDesktopComposeUiTest {
        var confirmed = 0
        var dismissed = 0
        val old = File(temp, "old")
        setContent {
            StorageChangeDialog(old, File(temp, "new"), hasDownloads = true, onOpenOld = {}, onConfirm = { confirmed++ }, onDismiss = { dismissed++ })
        }
        onNodeWithText(localized(DMR.strings.storage_change_warning, old.path)).assertExists()
        onNodeWithText(localized(DMR.strings.storage_folder_has_downloads)).assertExists()

        onNodeWithText(localized(MR.strings.action_cancel)).performClick()
        waitForIdle()
        dismissed shouldBe 1
        confirmed shouldBe 0

        onNodeWithText(localized(MR.strings.action_ok)).performClick()
        waitForIdle()
        confirmed shouldBe 1
    }

    @Test
    fun `iCloud Drive and other synced folders are flagged`() {
        val home = File("/Users/someone")
        StorageLocation.cloudSync(File(home, "Library/Mobile Documents/com~apple~CloudDocs/Zoukan"), home) shouldBe StorageLocation.CloudSync.SYNCED
        StorageLocation.cloudSync(File(home, "Library/Mobile Documents"), home) shouldBe StorageLocation.CloudSync.SYNCED
        StorageLocation.cloudSync(File(home, "Library/CloudStorage/Dropbox/Zoukan"), home) shouldBe StorageLocation.CloudSync.SYNCED
        // Case does not matter on macOS, nor a path that is not normalized
        StorageLocation.cloudSync(File(home, "library/mobile documents/x"), home) shouldBe StorageLocation.CloudSync.SYNCED
        StorageLocation.cloudSync(File(home, "Downloads/../Library/Mobile Documents/x"), home) shouldBe StorageLocation.CloudSync.SYNCED
    }

    @Test
    fun `Desktop and Documents may be synced`() {
        val home = File("/Users/someone")
        StorageLocation.cloudSync(File(home, "Documents/Zoukan"), home) shouldBe StorageLocation.CloudSync.MAYBE_SYNCED
        StorageLocation.cloudSync(File(home, "Desktop"), home) shouldBe StorageLocation.CloudSync.MAYBE_SYNCED
    }

    @Test
    fun `a privacy setting that could not be applied shows its error line only while it failed`() = runDesktopComposeUiTest {
        val message = localized(DMR.strings.could_not_leave_storage_folder_out_of_time_machine)
        var failed by mutableStateOf(false)
        setContent { StoragePrivacyFailure(failed, message) }
        onNodeWithText(message).assertDoesNotExist()
        failed = true
        waitForIdle()
        onNodeWithText(message).assertExists()
        failed = false
        waitForIdle()
        onNodeWithText(message).assertDoesNotExist()
    }

    @Test
    fun `older sync apps' folders in the home folder are flagged`() {
        val home = File("/Users/someone")
        listOf(
            "Dropbox",
            "Dropbox/Zoukan",
            "Dropbox (Personal)/Zoukan",
            "Dropbox (Team Name)",
            "OneDrive",
            "OneDrive/Manga/Zoukan",
            "OneDrive - Contoso Ltd/Zoukan",
            "Google Drive",
            "Google Drive/My Drive/Zoukan",
            // Case is ignored, as on macOS file systems
            "dropbox/zoukan",
            "ONEDRIVE - School/x",
            "google drive/my drive",
            "Manga/../Dropbox/Zoukan",
        ).forEach { sub ->
            withClue(sub) { StorageLocation.cloudSync(File(home, sub), home) shouldBe StorageLocation.CloudSync.SYNCED }
        }
    }

    @Test
    fun `only whole folder names directly in the home folder count as older sync folders`() {
        val home = File("/Users/someone")
        listOf(
            "Dropbox2/Zoukan",
            "My Dropbox",
            "OneDriveBackup",
            "OneDrive-Old",
            "OneDrive -",
            "Google Drive Old",
            "GoogleDrive",
            "Manga/Dropbox",
            "Manga/OneDrive - Contoso",
            "Manga/Google Drive/My Drive",
            "",
        ).forEach { sub ->
            withClue(sub) { StorageLocation.cloudSync(File(home, sub), home) shouldBe null }
        }
        // Outside the home folder
        StorageLocation.cloudSync(File("/Volumes/Drive/Dropbox"), home) shouldBe null
        StorageLocation.cloudSync(File("/Users/other/OneDrive"), home) shouldBe null
        StorageLocation.cloudSync(File("/Users/someone2/Google Drive"), home) shouldBe null
    }

    @Test
    fun `other folders are not flagged`() {
        val home = File("/Users/someone")
        StorageLocation.cloudSync(File(home, "Library/Application Support/Zoukan"), home) shouldBe null
        StorageLocation.cloudSync(File(home, "Documents2/Zoukan"), home) shouldBe null
        StorageLocation.cloudSync(File(home, "Manga"), home) shouldBe null
        StorageLocation.cloudSync(File("/Volumes/Drive/Documents"), home) shouldBe null
        StorageLocation.cloudSync(File("/Users/other/Documents"), home) shouldBe null
    }

    @Test
    fun `the change dialog warns about a synced folder`() = runDesktopComposeUiTest {
        setContent {
            StorageChangeDialog(
                File(temp, "old"),
                File(temp, "new"),
                hasDownloads = false,
                cloudSync = StorageLocation.CloudSync.MAYBE_SYNCED,
                onOpenOld = {},
                onConfirm = {},
                onDismiss = {},
            )
        }
        onNodeWithText(localized(DMR.strings.storage_folder_may_be_synced)).assertExists()
    }

    private fun hashes(root: File): Map<String, String> = root.walkTopDown().filter { it.isFile }.associate {
        it.relativeTo(root).path to MessageDigest.getInstance("SHA-256").digest(it.readBytes()).joinToString("") { b -> "%02x".format(b) }
    }
}

class DataSettingsTest {

    private fun manga(title: String, author: String?, artist: String?) =
        Manga.create().copy(ogTitle = title, ogAuthor = author, ogArtist = artist)

    @Test
    fun `library list is the Android exporter's CSV`() {
        val favorites = listOf(
            manga("Plain", "Ann", "Bo"),
            manga("Comma, title", "Quote \"A\"", null),
            manga("Two\nlines", "", "Cy"),
        )
        LibraryCsv.generate(favorites, LibraryCsv.Options(title = true, author = true, artist = true)) shouldBe
            "Plain,Ann,Bo\r\n\"Comma, title\",\"Quote \"\"A\"\"\",\r\n\"Two\nlines\",,Cy"
        LibraryCsv.generate(favorites.take(1), LibraryCsv.Options(title = true, author = false, artist = true)) shouldBe "Plain,Bo"
    }

    @Test
    fun `sizes read as Android's formatter`() {
        formatSize(999) shouldBe "999 B"
        formatSize(1_500) shouldBe "%.2f kB".format(1.5)
        formatSize(250_000_000) shouldBe "250 MB"
    }

    @Test
    fun `renaming and deleting a source category updates its sources`() {
        val preferences = SourcePreferences(DesktopPreferenceStore(JavaSharedPreferences("source_categories_test_${System.nanoTime()}")))
        preferences.sourcesTabCategories().set(setOf("A", "B"))
        preferences.sourcesTabSourcesInCategories().set(setOf("1|A", "2|A", "2|B"))

        renameSourceCategory(preferences, "A", "C")
        preferences.sourcesTabCategories().get() shouldBe setOf("B", "C")
        preferences.sourcesTabSourcesInCategories().get() shouldBe setOf("1|C", "2|C", "2|B")

        deleteSourceCategory(preferences, "C")
        preferences.sourcesTabCategories().get() shouldBe setOf("B")
        preferences.sourcesTabSourcesInCategories().get() shouldBe setOf("2|B")
    }
}

@OptIn(ExperimentalTestApi::class)
class BackupButtonsTest {
    @TempDir
    lateinit var temp: File

    @JvmField
    @RegisterExtension
    val injekt = FreshInjekt()

    private val picks = AtomicInteger()

    private val effects = object : SystemEffects by SystemEffects.Native {
        override fun pickFile(request: FileRequest): File? {
            picks.incrementAndGet()
            return null
        }
    }

    @AfterEach
    fun restore() {
        SystemEffects.current = SystemEffects.Native
    }

    private object Blank : Screen {
        @Composable
        override fun Content() = Unit
    }

    @Test
    fun `two clicks on Restore before the button is disabled open one picker`() = runDesktopComposeUiTest {
        val releaseLookup = CountDownLatch(1)
        val lookupCalls = AtomicInteger()
        Injekt.addSingleton(ZoukanDirs(temp))
        Injekt.addSingleton(
            mockk<ZoukanStorage> {
                every { isAvailable } answers {
                    lookupCalls.incrementAndGet()
                    releaseLookup.await(5, TimeUnit.SECONDS)
                    false
                }
            },
        )
        SystemEffects.current = effects
        setContent { Navigator(Blank) { BackupButtons() } }

        val click = onNodeWithText(localized(MR.strings.pref_restore_backup)).fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        // In one frame, as a fast double click lands before the recomposition that disables the button
        try {
            runOnUiThread {
                click()
                click()
            }
        } finally {
            releaseLookup.countDown()
        }
        Await.until("the picker to be asked for") { picks.get() > 0 }
        waitForIdle()

        lookupCalls.get() shouldBe 1
        picks.get() shouldBe 1
    }

    @Test
    fun `two clicks on Create backup before picking finishes open one picker`() = runDesktopComposeUiTest {
        val dirs = ZoukanDirs(temp)
        Injekt.addSingleton(dirs)
        SystemEffects.current = effects
        setContent { Navigator(CreateBackupScreen) }

        val click = onNodeWithText(localized(MR.strings.action_create))
            .fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        runOnUiThread {
            click()
            click()
        }
        Await.until("the save picker to be asked for") { picks.get() > 0 }
        waitForIdle()

        dirs.backups.isDirectory shouldBe true
        picks.get() shouldBe 1
    }

    @Test
    fun `cancelling scope while modal backup picker returns a file skips post-pick action`() = runBlocking {
        val pickedFile = File(temp, "backup.tachibk").apply { writeBytes(byteArrayOf(1)) }
        Injekt.addSingleton(ZoukanDirs(temp))
        Injekt.addSingleton(mockk<ZoukanStorage> { every { isAvailable } returns false })

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        var picking = false
        var handled: File? = null
        SystemEffects.current = object : SystemEffects by SystemEffects.Native {
            override fun pickFile(request: FileRequest): File? {
                picks.incrementAndGet()
                scope.cancel()
                return pickedFile
            }
        }

        scope.launchPickedFile(
            onPicking = { picking = it },
            pick = { pickBackupFile(null) },
            onPicked = { handled = it },
        )
        scope.coroutineContext[Job]?.children?.toList()?.joinAll()

        picks.get() shouldBe 1
        handled shouldBe null
        picking shouldBe false
    }

    @Test
    fun `disposing BackupButtons while picker lookup runs does not push RestoreBackupScreen`() = runDesktopComposeUiTest {
        val releaseLookup = CountDownLatch(1)
        val lookupStarted = CountDownLatch(1)
        val pickedFile = File(temp, "restore.tachibk").apply { writeBytes(byteArrayOf(1)) }
        Injekt.addSingleton(ZoukanDirs(temp))
        Injekt.addSingleton(
            mockk<ZoukanStorage> {
                every { isAvailable } answers {
                    lookupStarted.countDown()
                    releaseLookup.await(5, TimeUnit.SECONDS)
                    false
                }
            },
        )
        SystemEffects.current = object : SystemEffects by SystemEffects.Native {
            override fun pickFile(request: FileRequest): File? {
                picks.incrementAndGet()
                return pickedFile
            }
        }
        var mounted by mutableStateOf(true)
        lateinit var navigator: Navigator
        setContent {
            Navigator(Blank) { nav ->
                navigator = nav
                if (mounted) BackupButtons()
            }
        }

        try {
            onNodeWithText(localized(MR.strings.pref_restore_backup)).performClick()
            lookupStarted.await(5, TimeUnit.SECONDS) shouldBe true
            mounted = false
            waitForIdle()
        } finally {
            releaseLookup.countDown()
        }
        waitForIdle()

        navigator.lastItem shouldBe Blank
        picks.get() shouldBe 0
    }

    @Test
    fun `RestoreBackupView shows a progress spinner while validating and enables restore once valid`() = runDesktopComposeUiTest {
        val gate = CompletableDeferred<BackupValidator.Results>()
        val backupFile = File(temp, "sample.tachibk").apply { writeBytes(byteArrayOf(1)) }
        val model = RestoreBackupScreenModel(backupFile) {
            gate.await()
        }
        setContent { Navigator(Blank) { RestoreBackupView(file = backupFile, model = model, onClose = {}) } }

        onNodeWithTag("restore-backup-validating").assertExists()
        onNodeWithTag("restore-backup-action").assertIsNotEnabled()

        gate.complete(BackupValidator.Results(missingSources = emptyList(), missingTrackers = emptyList()))
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag("restore-backup-validating").fetchSemanticsNodes().isEmpty()
        }

        onNodeWithTag("restore-backup-action").assertIsEnabled()
        onNodeWithText(backupFile.name, substring = true).assertExists()
    }
}

@OptIn(ExperimentalTestApi::class)
class DataSettingsActionsTest {
    @TempDir
    lateinit var temp: File

    @JvmField
    @RegisterExtension
    val injekt = FreshInjekt()

    @AfterEach
    fun cleanup() {
        SystemEffects.current = SystemEffects.Native
        dataActionBusy.value = false
    }

    @Test
    fun `export library disables Save without Title, appends csv extension, and shares busy guard`() = runDesktopComposeUiTest {
        val dirs = ZoukanDirs(temp)
        val rawPick = File(temp, "exported-library")
        val expectedCsv = File(temp, "exported-library.csv")
        val exportGate = CountDownLatch(1)
        val coverCalls = AtomicInteger()

        SystemEffects.current = object : SystemEffects by SystemEffects.Native {
            override fun pickFile(request: FileRequest): File? = rawPick
        }
        val controller = DataSettingsController(
            dirs = dirs,
            clearCoverCacheAction = { coverCalls.incrementAndGet() },
            getFavoritesAction = {
                exportGate.await(5, TimeUnit.SECONDS)
                listOf(Manga.create().copy(ogTitle = "Title A", ogAuthor = "Author A", ogArtist = "Artist A"))
            },
            ioDispatcher = Dispatchers.IO,
        )

        setContent {
            androidx.compose.foundation.layout.Column {
                ClearCoverCachePreference(dirs = dirs, controller = controller)
                ExportLibraryPreference(dirs = dirs, controller = controller)
            }
        }

        onNodeWithText(localized(MR.strings.library_list)).performClick()
        waitForIdle()
        onNodeWithText(localized(MR.strings.action_save)).assertIsEnabled()

        // Disabling Title disables Save
        onNodeWithText(localized(MR.strings.title)).performClick()
        waitForIdle()
        onNodeWithText(localized(MR.strings.action_save)).assertIsNotEnabled()

        // Re-enabling Title allows Save and launches CSV export on AppScope
        onNodeWithText(localized(MR.strings.title)).performClick()
        waitForIdle()
        onNodeWithText(localized(MR.strings.action_save)).assertIsEnabled()
        onNodeWithText(localized(MR.strings.action_save)).performClick()

        Await.until("dataActionBusy becomes true") { dataActionBusy.value }
        waitForIdle()
        // Shared busy guard blocks ClearCoverCachePreference while export is running
        onNodeWithText(localized(DMR.strings.clear_cover_cache)).assertIsNotEnabled()
        coverCalls.get() shouldBe 0

        exportGate.countDown()
        Await.until("csv exported with .csv extension") { expectedCsv.isFile }
        expectedCsv.readText() shouldBe "Title A,Author A,Artist A"
        Await.until("dataActionBusy clears") { !dataActionBusy.value }
    }

    @Test
    fun `clearCoverCache failure shows an error toast and releases busy guard`() = runDesktopComposeUiTest {
        UserMessages().use { messages ->
            val dirs = ZoukanDirs(temp)
            val controller = DataSettingsController(
                dirs = dirs,
                clearCoverCacheAction = { throw IllegalStateException("disk busy") },
                ioDispatcher = Dispatchers.IO,
            )
            setContent { ClearCoverCachePreference(dirs = dirs, controller = controller) }

            onNodeWithText(localized(DMR.strings.clear_cover_cache)).performClick()
            messages.awaitToast { localized(MR.strings.cache_delete_error) in it }
            Await.until("dataActionBusy clears after failure") { !dataActionBusy.value }
        }
    }

    @Test
    fun `StorageLocationPreference guards against concurrent folder checks while busy`() = runDesktopComposeUiTest {
        val dirs = ZoukanDirs(temp)
        val store = TestPreferenceStore()
        val storage = ZoukanStorage(dirs, store)
        val pickedDir = File(temp, "picked-storage").apply { mkdirs() }
        val gate = CountDownLatch(1)
        val checks = AtomicInteger()
        val picks = AtomicInteger()

        SystemEffects.current = object : SystemEffects by SystemEffects.Native {
            override fun pickFolder(window: java.awt.Window?, title: String, start: File): File? {
                picks.incrementAndGet()
                return pickedDir
            }
        }
        val controller = DataSettingsController(
            dirs = dirs,
            checkStorageAction = { dir ->
                checks.incrementAndGet()
                gate.await(5, TimeUnit.SECONDS)
                StorageLocation.check(dir)
            },
            ioDispatcher = Dispatchers.IO,
        )

        setContent { StorageLocationPreference(dirs = dirs, controller = controller, storage = storage) }
        waitForIdle()

        val click = onNodeWithText(localized(MR.strings.pref_storage_location))
            .fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        try {
            runOnUiThread {
                click()
                click()
            }
            Await.until("storage check started") { checks.get() >= 1 }
            waitForIdle()
            onNodeWithText(localized(MR.strings.pref_storage_location)).assertIsNotEnabled()
        } finally {
            gate.countDown()
        }
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithText(localized(DMR.strings.storage_change_warning, storage.root.path)).fetchSemanticsNodes().isNotEmpty()
        }
        picks.get() shouldBe 1
        checks.get() shouldBe 1
    }
}

/** Where the restore picker opens: the app's backups folder, or the storage folder's automatic backups. */
class BackupPickerFolderTest {

    @TempDir
    lateinit var temp: File

    private val manual get() = File(temp, "data/backups")
    private val automatic get() = File(temp, "storage/autobackup")

    private fun backup(dir: File, name: String) = File(dir.apply { mkdirs() }, name).writeBytes(byteArrayOf(1))

    @Test
    fun `an Android storage folder's automatic backups are offered when the app has made none`() {
        backup(automatic, "app.komikku_2026-01-02_03-04.tachibk")
        backupPickerFolder(manual, automatic) shouldBe automatic
    }

    @Test
    fun `the app's own backups folder is kept when it holds backups`() {
        backup(manual, "zoukan_2026-01-02_03-04.tachibk")
        backup(automatic, "app.komikku_2026-01-02_03-04.tachibk")
        backupPickerFolder(manual, automatic) shouldBe manual
    }

    @Test
    fun `the app's backups folder stays the start when there are no automatic backups`() {
        backupPickerFolder(manual, automatic) shouldBe manual
        // Other files, or a folder named like a backup, are no backups
        backup(automatic, "notes.txt")
        File(automatic, "old.tachibk").mkdirs()
        backupPickerFolder(manual, automatic) shouldBe manual
        // A missing storage folder (a disconnected drive)
        backupPickerFolder(manual, null) shouldBe manual
    }

    @Test
    fun `old proto backups count as backups`() {
        backup(automatic, "tachiyomi_2020-01-02_03-04.proto.gz")
        backupPickerFolder(manual, automatic) shouldBe automatic
    }

    @Test
    fun `the start folder is looked up off the calling thread`() = runBlocking {
        // Real time: the lookup runs on the IO threads, well within the bound
        backup(automatic, "app.komikku_2026-01-02_03-04.tachibk")
        val caller = Thread.currentThread()
        var lookedUpOn: Thread? = null
        val start = backupPickerStart(manual, automatic = {
            lookedUpOn = Thread.currentThread()
            automatic
        })
        start shouldBe automatic
        (lookedUpOn !== caller) shouldBe true
    }

    @Test
    fun `a storage folder that does not answer falls back to the app's backups folder`() = runTest {
        // A sleeping external drive or network share: the check blocks until the test ends
        val asleep = CountDownLatch(1)
        try {
            val start = backupPickerStart(manual, automatic = {
                asleep.await(30, TimeUnit.SECONDS)
                automatic
            }, io = Dispatchers.IO)
            start shouldBe manual
        } finally {
            asleep.countDown()
        }
    }

    @Test
    fun `a check that fails falls back to the app's backups folder`() = runTest {
        val start = backupPickerStart(
            manual,
            automatic = { throw SecurityException("access denied") },
            io = StandardTestDispatcher(testScheduler),
        )
        start shouldBe manual
    }
}

/** Clear database saves a safety backup before it deletes, and deletes nothing when the user cancels after one fails. */
class ClearDatabaseSnapshotTest {
    // The model's scope runs on Main; a thread of its own stands in for the UI thread
    private val main = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val models = mutableListOf<ClearDatabaseScreenModel>()

    @TempDir
    lateinit var dir: File

    init {
        Dispatchers.setMain(main)
    }

    @AfterEach
    fun tearDown() {
        try {
            models.forEach { it.onDispose() }
            runBlocking {
                withTimeout(5_000) {
                    models.forEach { model ->
                        val job = model.screenModelScope.coroutineContext[Job]!!
                        job.cancelChildren()
                        job.children.toList().joinAll()
                    }
                }
            }
            models.clear()
        } finally {
            Dispatchers.resetMain()
            main.close()
        }
    }

    private val deleted = CountDownLatch(1)

    private fun handler(): DatabaseHandler = mockk {
        every { subscribeToList<GetSourceIdsWithNonLibraryManga>(any()) } returns flowOf(listOf(GetSourceIdsWithNonLibraryManga(1L, 3L)))
        coEvery { await<Any>(any(), any()) } answers {
            deleted.countDown()
            Unit
        }
    }

    private fun model(handler: DatabaseHandler, fail: Boolean, prompt: (String) -> Boolean) =
        ClearDatabaseScreenModel(
            handler = handler,
            sourceManager = mockk(relaxed = true),
            snapshot = SafetySnapshot(folder = { dir }, write = { file ->
                if (fail) throw IOException("disk full")
                file.writeText("before")
            }),
            snapshotPrompt = { prompt(it) },
        ).also { models += it }

    private fun selectAll(model: ClearDatabaseScreenModel) = runBlocking {
        withTimeout(5_000) { model.state.first { !it.items.isNullOrEmpty() } }
        model.selectAll()
    }

    @Test
    fun `a safety backup is saved before the entries are deleted`() {
        val handler = handler()
        val model = model(handler, fail = false, prompt = { error("must not ask") })
        selectAll(model)

        model.delete(keepReadManga = true)

        deleted.await(5, TimeUnit.SECONDS) shouldBe true
        dir.listFiles()!!.single().name shouldStartWith "safety_clear-database_"
    }

    @Test
    fun `nothing is deleted when the backup fails and the user cancels`() {
        val handler = handler()
        val asked = CountDownLatch(1)
        val model = model(handler, fail = true, prompt = {
            asked.countDown()
            false
        })
        selectAll(model)

        model.delete(keepReadManga = true)

        asked.await(5, TimeUnit.SECONDS) shouldBe true
        deleted.await(500, TimeUnit.MILLISECONDS) shouldBe false
        coVerify(exactly = 0) { handler.await<Any>(any(), any()) }
    }

    @Test
    fun `the user may clear without a backup when it fails`() {
        val handler = handler()
        val model = model(handler, fail = true, prompt = { true })
        selectAll(model)

        model.delete(keepReadManga = true)

        deleted.await(5, TimeUnit.SECONDS) shouldBe true
    }
}

/** The clean-up preview: what goes, with orphaned folders unticked until the user ticks them. */
@OptIn(ExperimentalTestApi::class)
class CleanupPreviewDialogTest {

    private val orphan = File("/downloads/A (EN)/Nobody")
    private val plan = CleanupPlan(
        listOf(
            CleanupItem(File("/downloads/A (EN)/Entry/Chapter 1_tmp"), CleanupReason.UNFINISHED, setOf(1), 2_000),
            CleanupItem(File("/downloads/A (EN)/Entry/Chapter 2.cbz"), CleanupReason.READ, setOf(1), 3_000),
            CleanupItem(orphan, CleanupReason.ORPHAN_FOLDER, emptySet(), 5_000),
        ),
    )

    @Test
    fun `shows the counts and deletes no orphaned folder unless it is ticked`() = runDesktopComposeUiTest {
        val confirmed = mutableListOf<Set<File>>()
        setContent { CleanupPreviewDialog(plan, canTrash = true, onDismiss = {}) { confirmed += it } }

        onNodeWithText(localized(DMR.strings.cleanup_preview_unfinished, 1, formatSize(2_000))).assertExists()
        onNodeWithText(localized(DMR.strings.cleanup_preview_read, 1, formatSize(3_000))).assertExists()
        onNodeWithText(localized(DMR.strings.cleanup_preview_trash)).assertExists()
        onNodeWithText(localized(MR.strings.action_delete)).performClick()
        confirmed shouldBe listOf(emptySet())

        onNodeWithText("A (EN)/Nobody (${formatSize(5_000)})").performClick()
        onNodeWithText(localized(MR.strings.action_delete)).performClick()
        confirmed.last() shouldBe setOf(orphan)
    }

    @Test
    fun `says when deleted files cannot be recovered, and deletes nothing when only orphans are listed`() = runDesktopComposeUiTest {
        val onlyOrphan = CleanupPlan(plan.orphans)
        setContent { CleanupPreviewDialog(onlyOrphan, canTrash = false, onDismiss = {}) {} }

        onNodeWithText(localized(DMR.strings.cleanup_preview_permanent)).assertExists()
        onNodeWithText(localized(MR.strings.action_delete)).assertIsNotEnabled()
    }
}

@OptIn(ExperimentalTestApi::class, ForTestsOnly::class)
class SyncSettingsValidationTest {

    @AfterEach
    fun waitForWriters() {
        JavaSharedPreferences.awaitPendingSaves()
    }

    @Test
    fun `an address that is not http or https is refused`() {
        listOf("ftp://example.com/dav", "example.com", "https://", "http://exa mple.com").forEach {
            ServerAddress.check(it) shouldBe Verdict.Invalid
        }
    }

    @Test
    fun `plain http to a public host is warned`() {
        ServerAddress.check("http://example.com/webdav") shouldBe Verdict.PlainHttp
        ServerAddress.check("http://203.0.113.5:8080") shouldBe Verdict.PlainHttp
    }

    @Test
    fun `plain http to this computer or the local network is fine`() {
        listOf(
            "http://localhost:8282",
            "http://127.0.0.1",
            "http://[::1]:8080",
            "http://192.168.1.10/dav",
            "http://10.0.0.2",
            "http://172.20.1.1",
            "http://nas.local/dav",
            "https://example.com/dav",
        ).forEach { ServerAddress.check(it) shouldBe Verdict.Ok }
    }

    @Test
    fun `plain http over a private network such as Tailscale is fine`() {
        listOf(
            "http://100.101.102.103:8282",
            "http://100.64.0.1",
            "http://sync.internal/dav",
            "http://nas.home.arpa",
        ).forEach { ServerAddress.check(it) shouldBe Verdict.Ok }
        // Just outside 100.64.0.0/10
        ServerAddress.check("http://100.128.0.1") shouldBe Verdict.PlainHttp
    }

    @Test
    fun `an empty address clears the setting`() {
        ServerAddress.check("") shouldBe Verdict.Ok
        ServerAddress.check("   ") shouldBe Verdict.Ok
    }

    @Test
    fun `resetting the last sync time asks first`() = runDesktopComposeUiTest {
        var resets = 0
        setContent { ResetSyncTimeRow { resets++ } }

        onNodeWithText(localized(DMR.strings.reset_the_last_sync_time)).performClick()
        waitForIdle()
        onNodeWithText(localized(DMR.strings.reset_sync_time_warning)).assertExists()
        resets shouldBe 0

        onNodeWithText(localized(MR.strings.action_reset)).performClick()
        waitForIdle()
        resets shouldBe 1
    }

    @Test
    fun `replacing the server's library asks first, says what is lost, and cancel sends nothing`() = runDesktopComposeUiTest {
        var replaces = 0
        setContent { ReplaceServerLibraryRow(enabled = true) { replaces++ } }

        onNodeWithText(localized(DMR.strings.replace_server_library)).performClick()
        waitForIdle()
        onNodeWithText(localized(DMR.strings.replace_server_library_warning)).assertExists()
        onNodeWithText(localized(MR.strings.action_cancel)).performClick()
        waitForIdle()
        onNodeWithText(localized(DMR.strings.replace_server_library_warning)).assertDoesNotExist()
        replaces shouldBe 0

        onNodeWithText(localized(DMR.strings.replace_server_library)).performClick()
        waitForIdle()
        onNodeWithText(localized(DMR.strings.replace)).performClick()
        waitForIdle()
        replaces shouldBe 1
    }

    @Test
    fun `the server's library cannot be replaced while a sync runs`() = runDesktopComposeUiTest {
        var replaces = 0
        setContent { ReplaceServerLibraryRow(enabled = false) { replaces++ } }

        onNodeWithText(localized(DMR.strings.replace_server_library)).performClick()
        waitForIdle()
        onNodeWithText(localized(DMR.strings.replace_server_library_warning)).assertDoesNotExist()
        replaces shouldBe 0
    }

    @Test
    fun `a sync address that is refused cannot be saved`() = runDesktopComposeUiTest {
        val store = DesktopPreferenceStore(JavaSharedPreferences("sync_address_test_${System.nanoTime()}"))
        val preference = store.getString("address", "")
        setContent { TextDialog("Server URL", preference, secret = false, checkAddress = true, refusePlainHttp = true) {} }

        onNode(hasSetTextAction()).performTextInput("http://example.com/dav")
        onNodeWithText(localized(DMR.strings.plain_http_refused)).assertExists()
        onNodeWithText(localized(MR.strings.action_save)).assertIsNotEnabled()

        onNode(hasSetTextAction()).performTextReplacement("https://example.com/dav")
        onNodeWithText(localized(MR.strings.action_save)).assertIsEnabled()
        onNodeWithText(localized(MR.strings.action_save)).performClick()
        waitForIdle()
        preference.get() shouldBe "https://example.com/dav"
    }

    @Test
    fun `secret TextDialog focuses input, toggles visibility, and saves on Enter`() = runDesktopComposeUiTest {
        val store = DesktopPreferenceStore(JavaSharedPreferences("sync_secret_test_${System.nanoTime()}"))
        val preference = store.getString("token", "")
        var dismissed = false
        setContent { TextDialog("API key", preference, secret = true) { dismissed = true } }
        waitForIdle()

        onNode(hasSetTextAction()).assertIsFocused()
        onNode(hasSetTextAction()).assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))
        onNodeWithContentDescription(localized(DMR.strings.show_value)).performClick()
        waitForIdle()
        onNodeWithContentDescription(localized(DMR.strings.hide_value)).assertExists()
        onNodeWithContentDescription(localized(DMR.strings.hide_value)).performClick()
        waitForIdle()
        onNodeWithContentDescription(localized(DMR.strings.show_value)).assertExists()
        onNode(hasSetTextAction()).assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))

        onNode(hasSetTextAction()).performTextInput("secret-token")
        onNode(hasSetTextAction()).performKeyInput { pressKey(Key.Enter) }
        waitForIdle()

        dismissed shouldBe true
        preference.get() shouldBe "secret-token"
    }
}

@OptIn(ExperimentalTestApi::class)
class DataFolderPreferenceTest {

    @TempDir
    lateinit var temp: File

    @AfterEach
    fun restoreEffects() {
        SystemEffects.current = SystemEffects.Native
    }

    @Test
    fun `choosing a custom data folder asks first, cancel writes nothing, and confirm saves pointer file`() = runDesktopComposeUiTest {
        val defaultRoot = File(temp, "default").apply { mkdirs() }
        val customDir = File(temp, "custom").apply { mkdirs() }
        val dirs = ZoukanDirs(
            root = defaultRoot,
            localRoot = defaultRoot,
            hidesFromSpotlight = false,
            isDefaultRoot = true,
            source = DataFolderSource.DEFAULT,
            defaultRoot = defaultRoot,
            portableRoot = null,
        )
        SystemEffects.current = object : SystemEffects by SystemEffects.Native {
            override fun pickFolder(window: java.awt.Window?, title: String, start: File): File? = customDir
        }
        val controller = DataSettingsController(dirs, ioDispatcher = Dispatchers.Unconfined)
        setContent { DataFolderPreference(dirs = dirs, controller = controller) }
        waitForIdle()

        onNodeWithText(localized(DMR.strings.data_folder)).performClick()
        waitForIdle()
        onNodeWithText(localized(DMR.strings.data_folder_change_warning, defaultRoot.path)).assertExists()

        // Cancel writes nothing
        onNodeWithText(localized(MR.strings.action_cancel)).performClick()
        waitForIdle()
        DataFolderLocation.pointerFile(defaultRoot).exists() shouldBe false

        // Confirm writes data-folder.txt and updates subtitle + Reset button
        onNodeWithText(localized(DMR.strings.data_folder)).performClick()
        waitForIdle()
        onNodeWithText(localized(MR.strings.action_ok)).performClick()
        waitForIdle()

        DataFolderLocation.readConfigured(defaultRoot) shouldBe customDir.absoluteFile.normalize()
        onNodeWithText(localized(DMR.strings.data_folder_pending, customDir.absoluteFile.normalize().path), substring = true)
            .assertExists()
        onNodeWithText(localized(MR.strings.action_reset)).assertExists()
    }

    @Test
    fun `Use app folder enables portable mode after confirmation and Reset clears it while empty`() = runDesktopComposeUiTest {
        val defaultRoot = File(temp, "default").apply { mkdirs() }
        val portableDir = File(temp, "app/data").apply { parentFile.mkdirs() }
        val dirs = ZoukanDirs(
            root = defaultRoot,
            localRoot = defaultRoot,
            hidesFromSpotlight = false,
            isDefaultRoot = true,
            source = DataFolderSource.DEFAULT,
            defaultRoot = defaultRoot,
            portableRoot = portableDir,
        )
        val controller = DataSettingsController(dirs, ioDispatcher = Dispatchers.Unconfined)
        setContent { DataFolderPreference(dirs = dirs, controller = controller) }
        waitForIdle()

        onNodeWithText(localized(DMR.strings.use_app_folder)).performClick()
        waitForIdle()
        onNodeWithText(localized(DMR.strings.data_folder_portable_note)).assertExists()
        // Folder is not created until confirmed
        portableDir.exists() shouldBe false

        onNodeWithText(localized(MR.strings.action_ok)).performClick()
        waitForIdle()
        portableDir.isDirectory shouldBe true
        onNodeWithText(
            localized(DMR.strings.data_folder_pending_portable, portableDir.absoluteFile.normalize().path),
            substring = true,
        ).assertExists()

        // Resetting a pending change back to the currently running folder reverts immediately without a restart dialog
        onNodeWithText(localized(MR.strings.action_reset)).performClick()
        waitForIdle()
        onNodeWithText(localized(DMR.strings.data_folder_change_warning, defaultRoot.path)).assertDoesNotExist()
        portableDir.exists() shouldBe false
        onNodeWithText(localized(DMR.strings.use_app_folder)).assertExists()
    }

    @Test
    fun `Reset while running on a configured folder asks first and clears pointer file on confirm`() = runDesktopComposeUiTest {
        val defaultRoot = File(temp, "default").apply { mkdirs() }
        val configuredDir = File(temp, "configured").apply { mkdirs() }
        DataFolderLocation.writeConfigured(defaultRoot, configuredDir)
        val dirs = ZoukanDirs(
            root = configuredDir,
            localRoot = configuredDir,
            hidesFromSpotlight = false,
            source = DataFolderSource.CONFIGURED,
            defaultRoot = defaultRoot,
            portableRoot = null,
        )
        val controller = DataSettingsController(dirs, ioDispatcher = Dispatchers.Unconfined)
        setContent { DataFolderPreference(dirs = dirs, controller = controller) }
        waitForIdle()

        onNodeWithText(localized(MR.strings.action_reset)).performClick()
        waitForIdle()
        onNodeWithText(localized(DMR.strings.data_folder_change_warning, configuredDir.path)).assertExists()

        onNodeWithText(localized(MR.strings.action_ok)).performClick()
        waitForIdle()
        DataFolderLocation.readConfigured(defaultRoot) shouldBe null
        onNodeWithText(localized(DMR.strings.data_folder_pending, defaultRoot.absoluteFile.normalize().path), substring = true)
            .assertExists()
        onNodeWithText(localized(MR.strings.action_reset)).assertDoesNotExist()
    }

    @Test
    fun `override and active portable mode show their notes and hide change actions`() = runDesktopComposeUiTest {
        val defaultRoot = File(temp, "default").apply { mkdirs() }
        val portableDir = File(temp, "app/data").apply { mkdirs() }
        val overrideDirs = ZoukanDirs(
            root = File(temp, "override").apply { mkdirs() },
            localRoot = File(temp, "override"),
            hidesFromSpotlight = false,
            source = DataFolderSource.OVERRIDE,
            defaultRoot = defaultRoot,
            portableRoot = portableDir,
        )
        var activeDirs by mutableStateOf(overrideDirs)
        setContent {
            val controller = DataSettingsController(activeDirs, ioDispatcher = Dispatchers.Unconfined)
            DataFolderPreference(dirs = activeDirs, controller = controller)
        }
        waitForIdle()

        onNodeWithText(localized(DMR.strings.data_folder_override_note), substring = true).assertExists()
        onNodeWithText(localized(DMR.strings.use_app_folder)).assertDoesNotExist()
        onNodeWithText(localized(MR.strings.action_reset)).assertDoesNotExist()

        activeDirs = ZoukanDirs(
            root = portableDir,
            localRoot = portableDir,
            hidesFromSpotlight = false,
            source = DataFolderSource.PORTABLE,
            defaultRoot = defaultRoot,
            portableRoot = portableDir,
        )
        waitForIdle()

        onNodeWithText(localized(DMR.strings.data_folder_portable_active), substring = true).assertExists()
        onNodeWithText(localized(DMR.strings.use_app_folder)).assertDoesNotExist()
        onNodeWithText(localized(MR.strings.action_reset)).assertDoesNotExist()
    }

    @Test
    fun `DataFolderChangeDialog renders database, portable, secret store, cloud sync notes and actions`() = runDesktopComposeUiTest {
        val current = File(temp, "current")
        val target = File(temp, "target")
        var opened = 0
        var confirmed = 0
        var dismissed = 0

        setContent {
            DataFolderChangeDialog(
                currentRoot = current,
                newRoot = target,
                hasDatabase = true,
                isPortable = true,
                cloudSync = StorageLocation.CloudSync.SYNCED,
                onOpenCurrent = { opened++ },
                onConfirm = { confirmed++ },
                onDismiss = { dismissed++ },
            )
        }

        onNodeWithText(target.path).assertExists()
        onNodeWithText(localized(DMR.strings.data_folder_change_warning, current.path)).assertExists()
        onNodeWithText(localized(DMR.strings.data_folder_portable_note)).assertExists()
        onNodeWithText(localized(DMR.strings.data_folder_has_database)).assertExists()
        onNodeWithText(localized(DMR.strings.data_folder_secret_store_note)).assertExists()
        onNodeWithText(localized(DMR.strings.data_folder_is_synced)).assertExists()

        onNodeWithText(localized(DMR.strings.open_the_data_folder)).performClick()
        onNodeWithText(localized(MR.strings.action_ok)).performClick()
        waitForIdle()

        opened shouldBe 1
        confirmed shouldBe 1
        dismissed shouldBe 1
    }
}
