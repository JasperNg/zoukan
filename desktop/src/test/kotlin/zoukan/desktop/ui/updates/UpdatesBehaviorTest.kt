package zoukan.desktop.ui.updates

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.runDesktopComposeUiTest
import cafe.adriel.voyager.core.model.screenModelScope
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.tachiyomi.source.model.UpdateStrategy
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import org.junit.jupiter.api.io.TempDir
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.data.AndroidDatabaseHandler
import tachiyomi.data.Database
import tachiyomi.data.chapter.ChapterRepositoryImpl
import tachiyomi.data.manga.MangaRepositoryImpl
import tachiyomi.data.updates.UpdatesRepositoryImpl
import tachiyomi.domain.chapter.interactor.GetChapter
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.interactor.UpdateChapter
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetCustomMangaInfo
import tachiyomi.domain.manga.interactor.GetFavorites
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.updates.interactor.GetUpdates
import tachiyomi.domain.updates.model.UpdatesWithRelations
import tachiyomi.domain.updates.service.UpdatesPreferences
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_mark_as_read
import tachiyomi.i18n.action_mark_as_unread
import tachiyomi.i18n.action_select_all
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.addSingleton
import zoukan.desktop.app.DesktopPreferences
import zoukan.desktop.compat.localized
import zoukan.desktop.db.DatabaseThread
import zoukan.desktop.db.DesktopDatabase
import zoukan.desktop.db.DesktopSqliteDriver
import zoukan.desktop.download.DownloadManager
import zoukan.desktop.library.LibraryUpdater
import zoukan.desktop.testing.Await
import zoukan.desktop.testing.FreshInjekt
import zoukan.desktop.testing.UserMessages
import zoukan.desktop.testkit.TestPreferenceStore
import zoukan.desktop.ui.common.Images
import zoukan.desktop.ui.e2eEffectContext
import zoukan.i18n.desktop.DMR
import zoukan.i18n.desktop.bookmark
import zoukan.i18n.desktop.collapse
import zoukan.i18n.desktop.download_failed
import zoukan.i18n.desktop.expand
import zoukan.i18n.desktop.screen_action_failed_bookmark
import zoukan.i18n.desktop.screen_action_failed_delete_downloads
import zoukan.i18n.desktop.screen_action_failed_mark_read
import zoukan.i18n.desktop.select
import zoukan.i18n.desktop.selected
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Isolated Compose UI test for [UpdatesTab] and [UpdatesScreenModel]:
 * folded groups expand and collapse, a row's read/unread button toggles its chapter alone,
 * selecting a folded leader selects every chapter in the group, and Bookmark bookmarks all
 * selected chapters and clears the selection.
 */
@OptIn(ExperimentalTestApi::class)
class UpdatesBehaviorTest {
    @JvmField
    @RegisterExtension
    val injekt = FreshInjekt()

    @TempDir
    lateinit var temp: File

    private val mainDispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val dbThread = DatabaseThread()
    private lateinit var driver: app.cash.sqldelight.db.SqlDriver
    private lateinit var handler: AndroidDatabaseHandler
    private lateinit var getChapters: GetChaptersByMangaId

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        Images.init(File(temp, "covers"))
        val store = TestPreferenceStore()
        driver = DesktopSqliteDriver.withSchema(
            url = "jdbc:sqlite:${File(temp, "updates.db").absolutePath}",
            properties = DesktopDatabase.properties(ByteArray(32) { it.toByte() }),
            databaseThread = dbThread,
            schema = Database.Schema,
        )
        val dbDispatcher = dbThread.executor.asCoroutineDispatcher()
        handler = AndroidDatabaseHandler(DesktopDatabase.createDatabase(driver), driver, dbDispatcher, dbDispatcher)

        val mangaRepo = MangaRepositoryImpl(handler)
        val chapterRepo = ChapterRepositoryImpl(handler)
        getChapters = GetChaptersByMangaId(chapterRepo)

        val downloadManager = mockk<DownloadManager>(relaxed = true) {
            every { changes } returns MutableStateFlow(0)
            every { queue } returns MutableStateFlow(emptyList())
            every { downloadedIds(any(), any()) } returns emptySet()
        }
        val libraryUpdater = mockk<LibraryUpdater>(relaxed = true) {
            every { progress } returns MutableStateFlow(null)
        }

        Injekt.addSingleton<PreferenceStore>(store)
        Injekt.addSingleton(UiPreferences(store))
        Injekt.addSingleton(DesktopPreferences(store))
        Injekt.addSingleton(LibraryPreferences(store))
        Injekt.addSingleton(UpdatesPreferences(store))
        Injekt.addSingleton(downloadManager)
        Injekt.addSingleton(libraryUpdater)
        Injekt.addSingleton(GetUpdates(UpdatesRepositoryImpl(handler)))
        Injekt.addSingleton(UpdateChapter(chapterRepo))
        Injekt.addSingleton(GetFavorites(mangaRepo))
        Injekt.addSingleton(GetManga(mangaRepo))
        Injekt.addSingleton(mockk<GetCustomMangaInfo> { every { this@mockk.get(any()) } returns null })
        Injekt.addSingleton(GetChapter(chapterRepo))
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
        mainDispatcher.close()
        driver.close()
        dbThread.executor.shutdownNow()
        dbThread.executor.awaitTermination(5, TimeUnit.SECONDS)
    }

    private fun seedUpdates(): List<Long> = runBlocking {
        val now = System.currentTimeMillis()
        val alphaId = handler.awaitOneExecutable(true) {
            mangasQueries.insert(
                source = 1L, url = "/alpha", artist = null, author = null, description = null, genre = null,
                title = "Alpha", status = 0L, thumbnailUrl = null, favorite = true, lastUpdate = 0L, nextUpdate = 0L,
                calculateInterval = 0L, initialized = true, viewerFlags = 0L, chapterFlags = 0L, coverLastModified = 0L,
                dateAdded = 0L, updateStrategy = UpdateStrategy.ALWAYS_UPDATE, version = 0L, notes = "", memo = JsonObject(emptyMap()),
            )
            mangasQueries.selectLastInsertedRowId()
        }
        val bravoId = handler.awaitOneExecutable(true) {
            mangasQueries.insert(
                source = 1L, url = "/bravo", artist = null, author = null, description = null, genre = null,
                title = "Bravo", status = 0L, thumbnailUrl = null, favorite = true, lastUpdate = 0L, nextUpdate = 0L,
                calculateInterval = 0L, initialized = true, viewerFlags = 0L, chapterFlags = 0L, coverLastModified = 0L,
                dateAdded = 0L, updateStrategy = UpdateStrategy.ALWAYS_UPDATE, version = 0L, notes = "", memo = JsonObject(emptyMap()),
            )
            mangasQueries.selectLastInsertedRowId()
        }
        handler.await(inTransaction = true) {
            // Alpha has 3 chapters on the same day, Bravo has 2
            listOf(
                Triple(alphaId, "/a/1", 1.0),
                Triple(alphaId, "/a/2", 2.0),
                Triple(alphaId, "/a/3", 3.0),
                Triple(bravoId, "/b/1", 1.0),
                Triple(bravoId, "/b/2", 2.0),
            ).forEachIndexed { idx, (mid, url, num) ->
                chaptersQueries.insert(
                    mangaId = mid,
                    url = url,
                    name = "Chapter ${num.toInt()}",
                    scanlator = null,
                    read = false,
                    bookmark = false,
                    lastPageRead = 0L,
                    chapterNumber = num,
                    sourceOrder = idx.toLong(),
                    dateFetch = now - idx * 1_000L,
                    dateUpload = now - idx * 1_000L,
                    version = 0L,
                    memo = JsonObject(emptyMap()),
                )
            }
        }
        listOf(alphaId, bravoId)
    }

    @Test
    fun `folded groups expand, toggle read, select as group, and bookmark all`() {
        val mangaIds = seedUpdates()
        val model = UpdatesScreenModel()
        try {
            runDesktopComposeUiTest(effectContext = e2eEffectContext()) {
                setContent { cafe.adriel.voyager.navigator.Navigator(BlankScreen(model)) }
                waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("updates-leader").fetchSemanticsNodes().size == 2 }
                onAllNodesWithTag("updates-item").fetchSemanticsNodes().size shouldBe 0
                fun listRowCount() =
                    onNode(hasScrollToIndexAction()).fetchSemanticsNode().config[SemanticsProperties.CollectionInfo].rowCount
                // 1 LastUpdatedLine + 1 DateHeading + 2 Leaders (no 0px hidden slots for collapsed items)
                listRowCount() shouldBe 4

                // Expand first group -> reveals Alpha's 2 extra chapters
                onAllNodes(hasContentDescription(localized(DMR.strings.expand))).onFirst().performClick()
                waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("updates-item").fetchSemanticsNodes().size == 2 }
                listRowCount() shouldBe 6

                // Row Mark as read marks only that chapter, then Mark as unread reverts it
                onAllNodes(hasContentDescription(localized(MR.strings.action_mark_as_read))).onFirst().performClick()
                waitUntil(timeoutMillis = 10_000) {
                    runBlocking { mangaIds.flatMap { getChapters.await(it) } }.count { it.read } == 1 &&
                        onAllNodes(hasContentDescription(localized(MR.strings.action_mark_as_unread))).fetchSemanticsNodes().isNotEmpty()
                }
                onAllNodes(hasContentDescription(localized(MR.strings.action_mark_as_unread))).onFirst().performClick()
                waitUntil(timeoutMillis = 10_000) {
                    runBlocking { mangaIds.flatMap { getChapters.await(it) } }.none { it.read }
                }

                // Collapse hides Alpha's extra chapters again
                onAllNodes(hasContentDescription(localized(DMR.strings.collapse))).onFirst().performClick()
                waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("updates-item").fetchSemanticsNodes().isEmpty() }
                listRowCount() shouldBe 4

                // Right-click folded Alpha leader -> Select selects all 3 chapters of Alpha
                onAllNodesWithTag("updates-leader").onFirst().performMouseInput { rightClick() }
                onNodeWithText(localized(DMR.strings.select)).performClick()
                waitUntil(timeoutMillis = 10_000) { onAllNodesWithText(localized(DMR.strings.selected, 3)).fetchSemanticsNodes().isNotEmpty() }

                // Select all selects all 5 chapters; Bookmark bookmarks them all and ends selection
                onNodeWithContentDescription(localized(MR.strings.action_select_all)).performClick()
                waitUntil(timeoutMillis = 10_000) { onAllNodesWithText(localized(DMR.strings.selected, 5)).fetchSemanticsNodes().isNotEmpty() }
                onNodeWithContentDescription(localized(DMR.strings.bookmark)).performClick()
                waitUntil(timeoutMillis = 10_000) {
                    runBlocking { mangaIds.flatMap { getChapters.await(it) } }.all { it.bookmark } &&
                        !model.state.value.selecting
                }
                waitForIdle()
                model.state.value.selecting shouldBe false
            }
        } finally {
            model.onDispose()
            runBlocking {
                withTimeout(5_000) {
                    val job = model.screenModelScope.coroutineContext[Job]!!
                    job.cancelChildren()
                    job.children.toList().joinAll()
                }
            }
        }
    }

    @Test
    fun `setRead and setBookmark batch via awaitAll on IO, report failures without clearing selection, and clear on completion`() {
        val now = System.currentTimeMillis()
        fun updateRow(mangaId: Long, chapterId: Long) = mockk<UpdatesWithRelations>(relaxed = true) {
            every { this@mockk.mangaId } returns mangaId
            every { this@mockk.chapterId } returns chapterId
            every { this@mockk.sourceId } returns 1L
            every { this@mockk.dateFetch } returns now
            every { this@mockk.read } returns false
        }
        val rows = listOf(updateRow(10L, 101L), updateRow(10L, 102L))
        val gate = CompletableDeferred<Unit>()
        val failUpdate = AtomicBoolean(false)
        val updateThreads = CopyOnWriteArrayList<String>()
        val updateChapter = mockk<UpdateChapter> {
            coEvery { awaitAll(any()) } coAnswers {
                updateThreads += Thread.currentThread().name
                gate.await()
                if (failUpdate.get()) error("db locked")
            }
        }
        val failDownloads = AtomicBoolean(false)
        val downloadManager = mockk<DownloadManager>(relaxed = true) {
            every { changes } returns MutableStateFlow(0)
            every { queue } returns MutableStateFlow(emptyList())
            every { downloadedIds(any(), any()) } returns emptySet()
            coEvery { enqueueAll(any()) } coAnswers {
                updateThreads += Thread.currentThread().name
                if (failDownloads.get()) error("disk full")
            }
            coEvery { delete(any(), any()) } coAnswers {
                updateThreads += Thread.currentThread().name
                if (failDownloads.get()) error("drive unplugged")
            }
        }
        val getUpdates = mockk<GetUpdates> {
            every { subscribe(any(), any(), any(), any(), any()) } returns MutableStateFlow(rows)
        }
        val getManga = mockk<GetManga> {
            coEvery { await(any()) } returns Manga.create().copy(id = 10L, source = 1L, ogTitle = "Alpha")
        }
        val getChapter = mockk<GetChapter> {
            coEvery { await(any()) } answers { Chapter.create().copy(id = firstArg(), mangaId = 10L) }
        }
        val model = UpdatesScreenModel(
            getUpdates = getUpdates,
            updateChapter = updateChapter,
            getFavorites = mockk(relaxed = true),
            getManga = getManga,
            getChapter = getChapter,
            downloadManager = downloadManager,
        )

        try {
            UserMessages().use { messages ->
                Await.until("updates loaded", 5_000, { model.state.value }) {
                    !model.state.value.loading && model.state.value.items.size == 2
                }
                model.selectAll()
                model.state.value.selected shouldBe setOf(101L, 102L)

                // setRead waits for awaitAll to finish before clearing selection
                model.setRead(rows, true)
                Await.until("awaitAll started", 5_000) { updateThreads.isNotEmpty() }
                model.state.value.selected shouldBe setOf(101L, 102L)

                gate.complete(Unit)
                Await.until("selection cleared after setRead", 5_000) { model.state.value.selected.isEmpty() }
                coVerify(exactly = 1) {
                    updateChapter.awaitAll(
                        listOf(
                            ChapterUpdate(id = 101L, read = true, lastPageRead = null),
                            ChapterUpdate(id = 102L, read = true, lastPageRead = null),
                        ),
                    )
                }
                coVerify(exactly = 0) { updateChapter.await(any()) }
                updateThreads.all { "DefaultDispatcher-worker" in it } shouldBe true

                // Failure in setBookmark reports via launchReporting and keeps selection
                failUpdate.set(true)
                model.selectAll()
                model.setBookmark(rows, true)
                messages.awaitToast { it.startsWith(localized(DMR.strings.screen_action_failed_bookmark)) }
                model.state.value.selected shouldBe setOf(101L, 102L)

                // Failure in setRead reports via launchReporting and keeps selection
                model.setRead(rows, false)
                messages.awaitToast { it.startsWith(localized(DMR.strings.screen_action_failed_mark_read)) }
                model.state.value.selected shouldBe setOf(101L, 102L)

                // Failure in download and deleteDownloads reports via launchReporting and keeps selection
                failDownloads.set(true)
                model.download(rows)
                messages.awaitToast { it.startsWith(localized(DMR.strings.download_failed)) }
                model.state.value.selected shouldBe setOf(101L, 102L)

                model.deleteDownloads(rows)
                messages.awaitToast { it.startsWith(localized(DMR.strings.screen_action_failed_delete_downloads)) }
                model.state.value.selected shouldBe setOf(101L, 102L)

                // Successful download and setBookmark clear selection upon completion
                failUpdate.set(false)
                failDownloads.set(false)
                model.setBookmark(rows, true)
                Await.until("selection cleared after setBookmark", 5_000) { model.state.value.selected.isEmpty() }

                model.selectAll()
                model.download(rows)
                Await.until("selection cleared after download", 5_000) { model.state.value.selected.isEmpty() }

                model.selectAll()
                model.deleteDownloads(rows)
                Await.until("selection cleared after deleteDownloads", 5_000) { model.state.value.selected.isEmpty() }
            }
        } finally {
            model.onDispose()
            runBlocking {
                withTimeout(5_000) {
                    val job = model.screenModelScope.coroutineContext[Job]!!
                    job.cancelChildren()
                    job.children.toList().joinAll()
                }
            }
        }
    }

    private class BlankScreen(private val model: UpdatesScreenModel) : cafe.adriel.voyager.core.screen.Screen {
        @androidx.compose.runtime.Composable
        override fun Content() = UpdatesTab(model)
    }
}
