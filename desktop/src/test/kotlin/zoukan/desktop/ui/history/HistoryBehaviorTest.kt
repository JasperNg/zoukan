package zoukan.desktop.ui.history

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.runDesktopComposeUiTest
import cafe.adriel.voyager.core.model.screenModelScope
import cafe.adriel.voyager.core.screen.Screen
import cafe.adriel.voyager.core.screen.ScreenKey
import cafe.adriel.voyager.navigator.Navigator
import eu.kanade.domain.track.interactor.AddTracks
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.tachiyomi.source.model.UpdateStrategy
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.first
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
import tachiyomi.core.common.preference.TriState
import tachiyomi.data.AndroidDatabaseHandler
import tachiyomi.data.Database
import tachiyomi.data.category.CategoryRepositoryImpl
import tachiyomi.data.chapter.ChapterRepositoryImpl
import tachiyomi.data.history.HistoryRepositoryImpl
import tachiyomi.data.manga.MangaRepositoryImpl
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.chapter.interactor.GetChapter
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.interactor.GetMergedChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.history.interactor.GetHistory
import tachiyomi.domain.history.interactor.GetNextChapters
import tachiyomi.domain.history.interactor.RemoveHistory
import tachiyomi.domain.history.interactor.UpsertHistory
import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.history.service.HistoryPreferences
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetCustomMangaInfo
import tachiyomi.domain.manga.interactor.GetDuplicateLibraryManga
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_close
import tachiyomi.i18n.action_filter
import tachiyomi.i18n.action_remove
import tachiyomi.i18n.action_select_all
import tachiyomi.i18n.add_to_library
import tachiyomi.i18n.in_library
import tachiyomi.i18n.kmk.KMR
import tachiyomi.i18n.kmk.action_panorama_cover
import tachiyomi.i18n.pref_clear_history
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.addSingleton
import zoukan.desktop.compat.localized
import zoukan.desktop.db.DatabaseThread
import zoukan.desktop.db.DesktopDatabase
import zoukan.desktop.db.DesktopSqliteDriver
import zoukan.desktop.library.AddToLibrary
import zoukan.desktop.testing.FreshInjekt
import zoukan.desktop.testing.UserMessages
import zoukan.desktop.testkit.TestPreferenceStore
import zoukan.desktop.ui.common.Images
import zoukan.desktop.ui.e2eEffectContext
import zoukan.desktop.ui.reader.ReaderScreen
import zoukan.i18n.desktop.DMR
import zoukan.i18n.desktop.an_internal_error_occurred
import zoukan.i18n.desktop.clear
import zoukan.i18n.desktop.filter_filtered
import zoukan.i18n.desktop.no_history_matches_the_filters
import zoukan.i18n.desktop.not_in_library
import zoukan.i18n.desktop.nothing_matches
import zoukan.i18n.desktop.nothing_read_yet
import zoukan.i18n.desktop.remove_every_chapter_of_this_entry
import zoukan.i18n.desktop.remove_from_history
import zoukan.i18n.desktop.select
import zoukan.i18n.desktop.selected
import zoukan.i18n.desktop.unfinished_chapters
import java.io.File
import java.util.Date
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Isolated Compose UI test for [HistoryTab] and [HistoryScreenModel] against SQLite:
 * search narrowing and empty message, removing one chapter vs removing the whole entry,
 * tri-state filters (`nonLibrary`, `unfinishedChapter`, `unfinishedManga`, `usePanoramaCover`),
 * select all + remove, clear all history, and adding a non-library title from its row.
 */
@OptIn(ExperimentalTestApi::class)
class HistoryBehaviorTest {
    @JvmField
    @RegisterExtension
    val injekt = FreshInjekt()

    @TempDir
    lateinit var temp: File

    private val mainDispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val dbThread = DatabaseThread()
    private lateinit var driver: app.cash.sqldelight.db.SqlDriver
    private lateinit var handler: AndroidDatabaseHandler
    private lateinit var getHistory: GetHistory
    private lateinit var upsertHistory: UpsertHistory
    private lateinit var getManga: GetManga
    private lateinit var historyPrefs: HistoryPreferences

    private class HostScreen(private val model: HistoryScreenModel) : Screen {
        @Composable
        override fun Content() = HistoryTab(model)
    }

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        Images.init(File(temp, "covers"))
        val store = TestPreferenceStore()
        historyPrefs = HistoryPreferences(store)
        val libraryPrefs = LibraryPreferences(store)

        driver = DesktopSqliteDriver.withSchema(
            url = "jdbc:sqlite:${File(temp, "history.db").absolutePath}",
            properties = DesktopDatabase.properties(ByteArray(32) { it.toByte() }),
            databaseThread = dbThread,
            schema = Database.Schema,
        )
        val dbDispatcher = dbThread.executor.asCoroutineDispatcher()
        handler = AndroidDatabaseHandler(DesktopDatabase.createDatabase(driver), driver, dbDispatcher, dbDispatcher)

        val mangaRepo = MangaRepositoryImpl(handler)
        val chapterRepo = ChapterRepositoryImpl(handler)
        val historyRepo = HistoryRepositoryImpl(handler)
        val categoryRepo = CategoryRepositoryImpl(handler)
        val sourceManager = mockk<SourceManager>(relaxed = true) { every { get(any<Long>()) } returns null }

        getHistory = GetHistory(historyRepo)
        upsertHistory = UpsertHistory(historyRepo)
        getManga = GetManga(mangaRepo)
        val getCategories = GetCategories(categoryRepo)
        val setCategories = SetMangaCategories(mangaRepo)

        Injekt.addSingleton<PreferenceStore>(store)
        Injekt.addSingleton(UiPreferences(store))
        Injekt.addSingleton(historyPrefs)
        Injekt.addSingleton(libraryPrefs)
        Injekt.addSingleton(getHistory)
        Injekt.addSingleton(RemoveHistory(historyRepo))
        Injekt.addSingleton(
            GetNextChapters(
                getChaptersByMangaId = GetChaptersByMangaId(chapterRepo),
                getMergedChaptersByMangaId = mockk<GetMergedChaptersByMangaId>(relaxed = true),
                getManga = getManga,
                historyRepository = historyRepo,
                getChapter = GetChapter(chapterRepo),
            ),
        )
        Injekt.addSingleton(GetChapter(chapterRepo))
        Injekt.addSingleton(getManga)
        Injekt.addSingleton(mockk<GetCustomMangaInfo> { every { this@mockk.get(any()) } returns null })
        Injekt.addSingleton<MangaRepository>(mangaRepo)
        Injekt.addSingleton(getCategories)
        Injekt.addSingleton(
            AddToLibrary(
                getCategories = getCategories,
                setMangaCategories = setCategories,
                mangaRepository = mangaRepo,
                getDuplicateLibraryManga = GetDuplicateLibraryManga(mangaRepo),
                libraryPreferences = libraryPrefs,
                addTracks = mockk<AddTracks>(relaxed = true),
                refreshManga = mockk(relaxed = true),
                sourceManager = sourceManager,
            ),
        )
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
        mainDispatcher.close()
        driver.close()
        dbThread.executor.shutdownNow()
        dbThread.executor.awaitTermination(5, TimeUnit.SECONDS)
    }

    private fun seedData(): Triple<Long, Long, List<Long>> = runBlocking {
        val now = System.currentTimeMillis()
        suspend fun insertManga(title: String, favorite: Boolean): Long = handler.awaitOneExecutable(true) {
            mangasQueries.insert(
                source = 1L, url = "/$title", artist = null, author = null, description = null, genre = null,
                title = title, status = 0L, thumbnailUrl = null, favorite = favorite, lastUpdate = 0L, nextUpdate = 0L,
                calculateInterval = 0L, initialized = true, viewerFlags = 0L, chapterFlags = 0L, coverLastModified = 0L,
                dateAdded = 0L, updateStrategy = UpdateStrategy.ALWAYS_UPDATE, version = 0L, notes = "", memo = JsonObject(emptyMap()),
            )
            mangasQueries.selectLastInsertedRowId()
        }
        suspend fun insertChapter(mangaId: Long, url: String, name: String, num: Double, read: Boolean): Long =
            handler.awaitOneExecutable(true) {
                chaptersQueries.insert(
                    mangaId = mangaId, url = url, name = name, scanlator = null, read = read, bookmark = false,
                    lastPageRead = 0L, chapterNumber = num, sourceOrder = num.toLong(), dateFetch = now,
                    dateUpload = now, version = 0L, memo = JsonObject(emptyMap()),
                )
                chaptersQueries.selectLastInsertedRowId()
            }

        val formatsId = insertManga("Formats Title", favorite = true)
        val secondId = insertManga("Second Title", favorite = true)
        val f1 = insertChapter(formatsId, "/f/1", "Chapter 1", 1.0, read = true)
        val f2 = insertChapter(formatsId, "/f/2", "Chapter 2", 2.0, read = false)
        val s1 = insertChapter(secondId, "/s/1", "Chapter 1", 1.0, read = false)
        // Formats read most recently (chapter 2, and chapter 1 earlier); Second read 1h ago
        upsertHistory.await(HistoryUpdate(f1, Date(now - 30_000L), 60_000L))
        upsertHistory.await(HistoryUpdate(f2, Date(now), 60_000L))
        upsertHistory.await(HistoryUpdate(s1, Date(now - 3_600_000L), 60_000L))
        Triple(formatsId, secondId, listOf(f1, f2, s1))
    }

    private fun rows() = runBlocking { getHistory.subscribe("", null, null, null).first() }

    @Test
    fun `search, remove chapter vs series, tri-state filters, select-all, clear, and add to library`() {
        val (formatsId, secondId, chapters) = seedData()
        val (f1, f2, s1) = chapters
        val model = HistoryScreenModel()
        val removeDesc = localized(DMR.strings.remove_from_history)
        val removeText = localized(MR.strings.action_remove)

        try {
            runDesktopComposeUiTest(effectContext = e2eEffectContext()) {
                setContent { Navigator(HostScreen(model)) }
                waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("history-item").fetchSemanticsNodes().size == 2 }

                // 1. Search narrows list and shows empty message
                onAllNodes(hasSetTextAction()).onFirst().performTextReplacement("Second")
                waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("history-item").fetchSemanticsNodes().size == 1 }
                onNodeWithText("Second Title").assertExists()
                onNodeWithText("Formats Title").assertDoesNotExist()

                onAllNodes(hasSetTextAction()).onFirst().performTextReplacement("zzz-nothing")
                waitUntil(timeoutMillis = 10_000) {
                    onAllNodesWithText(localized(DMR.strings.nothing_matches, "zzz-nothing")).fetchSemanticsNodes().isNotEmpty()
                }
                onAllNodesWithTag("history-item").fetchSemanticsNodes() shouldHaveSize 0
                onAllNodes(hasSetTextAction()).onFirst().performTextReplacement("")
                waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("history-item").fetchSemanticsNodes().size == 2 }

                // 2. Remove single chapter (f2) leaves Formats Title with f1
                onAllNodes(hasContentDescription(removeDesc)).onFirst().performClick()
                onNodeWithText(removeText).performClick()
                waitUntil(timeoutMillis = 10_000) { rows().firstOrNull { it.mangaId == formatsId }?.chapterId == f1 }
                onAllNodesWithTag("history-item").fetchSemanticsNodes() shouldHaveSize 2

                // 3. Remove whole entry removes Formats Title completely
                onAllNodes(hasContentDescription(removeDesc)).onFirst().performClick()
                onNodeWithText(localized(DMR.strings.remove_every_chapter_of_this_entry)).performClick()
                onNodeWithText(removeText).performClick()
                waitUntil(timeoutMillis = 10_000) { rows().none { it.mangaId == formatsId } }
                onAllNodesWithTag("history-item").fetchSemanticsNodes() shouldHaveSize 1

                // 4. Filters dialog: non-library leaves none, inverted keeps Second, unfinished chapters + panorama
                runBlocking { upsertHistory.await(HistoryUpdate(f1, Date(), 60_000L)) }
                waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("history-item").fetchSemanticsNodes().size == 2 }
                onNodeWithContentDescription(localized(MR.strings.action_filter)).performClick()
                onNodeWithText(localized(DMR.strings.not_in_library)).performClick()
                onNodeWithText(localized(MR.strings.action_close)).performClick()
                waitUntil(timeoutMillis = 10_000) {
                    onAllNodesWithText(localized(DMR.strings.no_history_matches_the_filters)).fetchSemanticsNodes().isNotEmpty()
                }
                onNodeWithContentDescription(localized(DMR.strings.filter_filtered)).performClick()
                onNodeWithText(localized(DMR.strings.not_in_library)).performClick()
                onNodeWithText(localized(MR.strings.action_close)).performClick()
                waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("history-item").fetchSemanticsNodes().size == 2 }

                onNodeWithContentDescription(localized(DMR.strings.filter_filtered)).performClick()
                onNodeWithText(localized(MR.strings.in_library)).performClick()
                onNodeWithText(localized(DMR.strings.unfinished_chapters)).performClick()
                val beforePanorama = historyPrefs.usePanoramaCover().get()
                onNodeWithText(localized(KMR.strings.action_panorama_cover)).performClick()
                historyPrefs.usePanoramaCover().get() shouldBe !beforePanorama
                historyPrefs.filterUnfinishedChapter().get() shouldBe TriState.ENABLED_IS
                onNodeWithText(localized(MR.strings.action_close)).performClick()
                waitUntil(timeoutMillis = 10_000) {
                    onAllNodesWithTag("history-item").fetchSemanticsNodes().size == 1 &&
                        onAllNodesWithText("Second Title").fetchSemanticsNodes().isNotEmpty()
                }
                // Reset filters for selection test
                historyPrefs.filterUnfinishedChapter().set(TriState.DISABLED)
                waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("history-item").fetchSemanticsNodes().size == 2 }

                // 5. Select all and remove
                onNodeWithContentDescription(localized(DMR.strings.select)).performClick()
                onNodeWithContentDescription(localized(MR.strings.action_select_all)).performClick()
                waitUntil(timeoutMillis = 10_000) { onAllNodesWithText(localized(DMR.strings.selected, 2)).fetchSemanticsNodes().isNotEmpty() }
                onAllNodes(hasContentDescription(removeDesc)).onFirst().performClick()
                onNodeWithText(removeText).performClick()
                waitUntil(timeoutMillis = 10_000) {
                    rows().isEmpty() &&
                        onAllNodesWithText(localized(DMR.strings.nothing_read_yet)).fetchSemanticsNodes().isNotEmpty()
                }

                // 6. Clear all history
                runBlocking { upsertHistory.await(HistoryUpdate(s1, Date(), 60_000L)) }
                waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("history-item").fetchSemanticsNodes().size == 1 }
                onNodeWithContentDescription(localized(MR.strings.pref_clear_history)).performClick()
                onNodeWithText(localized(DMR.strings.clear)).performClick()
                waitUntil(timeoutMillis = 10_000) { rows().isEmpty() }

                // 7. Non-library entry: Add to library button adds it
                runBlocking {
                    MangaRepositoryImpl(handler).update(MangaUpdate(id = secondId, favorite = false))
                    upsertHistory.await(HistoryUpdate(s1, Date(), 60_000L))
                }
                waitUntil(timeoutMillis = 10_000) {
                    onAllNodes(hasContentDescription(localized(MR.strings.add_to_library))).fetchSemanticsNodes().isNotEmpty()
                }
                onNodeWithContentDescription(localized(MR.strings.add_to_library)).performClick()
                waitUntil(timeoutMillis = 10_000) { runBlocking { getManga.await(secondId) }?.favorite == true }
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
    fun `async history navigation is single-flight and cancels when HistoryTab leaves composition`() {
        val now = System.currentTimeMillis()
        val mangaId = runBlocking {
            val mid = handler.awaitOneExecutable(true) {
                mangasQueries.insert(
                    source = 1L, url = "/singleflight", artist = null, author = null, description = null, genre = null,
                    title = "Single Flight Entry", status = 0L, thumbnailUrl = null, favorite = true, lastUpdate = 0L, nextUpdate = 0L,
                    calculateInterval = 0L, initialized = true, viewerFlags = 0L, chapterFlags = 0L, coverLastModified = 0L,
                    dateAdded = 0L, updateStrategy = UpdateStrategy.ALWAYS_UPDATE, version = 0L, notes = "", memo = JsonObject(emptyMap()),
                )
                mangasQueries.selectLastInsertedRowId()
            }
            val chId = handler.awaitOneExecutable(true) {
                chaptersQueries.insert(
                    mangaId = mid, url = "/sf/1", name = "Chapter 1", scanlator = null, read = true, bookmark = false,
                    lastPageRead = 0L, chapterNumber = 1.0, sourceOrder = 1L, dateFetch = now,
                    dateUpload = now, version = 0L, memo = JsonObject(emptyMap()),
                )
                chaptersQueries.selectLastInsertedRowId()
            }
            upsertHistory.await(HistoryUpdate(chId, Date(now), 60_000L))
            mid
        }

        val awaitCalls = AtomicInteger(0)
        val gate = java.util.concurrent.atomic.AtomicReference(CompletableDeferred<List<Chapter>>())
        val nextChapters = mockk<GetNextChapters> {
            coEvery { await(any<Long>(), any<Long>(), any<Boolean>()) } coAnswers {
                awaitCalls.incrementAndGet()
                gate.get().await()
            }
        }
        val model = HistoryScreenModel(getNextChapters = nextChapters)
        var showHistory by mutableStateOf(true)
        var navigator: Navigator? = null

        try {
            runDesktopComposeUiTest(effectContext = e2eEffectContext()) {
                setContent {
                    Navigator(
                        object : Screen {
                            override val key: ScreenKey = "history-host"

                            @Composable
                            override fun Content() {
                                if (showHistory) HistoryTab(model) else Text("Other Tab")
                            }
                        },
                    ) { nav ->
                        navigator = nav
                        val current = nav.lastItem
                        if (current is ReaderScreen) Text("Reader ${current.mangaId}:${current.chapterId}") else current.Content()
                    }
                }
                waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("Single Flight Entry").fetchSemanticsNodes().isNotEmpty() }

                // Rapid double click while chapterToOpen is suspended: single-flight runs once and pushes once
                onNodeWithText("Single Flight Entry").performClick()
                onNodeWithText("Single Flight Entry").performClick()
                waitUntil(timeoutMillis = 5_000) { awaitCalls.get() == 1 }
                waitForIdle()
                awaitCalls.get() shouldBe 1

                gate.get().complete(listOf(Chapter.create().copy(id = 999L, mangaId = mangaId)))
                waitUntil(timeoutMillis = 5_000) { navigator!!.size == 2 }
                (navigator!!.lastItem as ReaderScreen) shouldBe ReaderScreen(mangaId, 999L)

                // Pop back, click again, then leave HistoryTab before chapterToOpen finishes
                runOnUiThread { navigator!!.pop() }
                waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Single Flight Entry").fetchSemanticsNodes().isNotEmpty() }

                gate.set(CompletableDeferred())
                onNodeWithText("Single Flight Entry").performClick()
                waitUntil(timeoutMillis = 5_000) { awaitCalls.get() == 2 }

                runOnUiThread { showHistory = false }
                waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Other Tab").fetchSemanticsNodes().isNotEmpty() }
                gate.get().complete(listOf(Chapter.create().copy(id = 1000L, mangaId = mangaId)))
                waitForIdle()

                navigator!!.size shouldBe 1

                // A failure in chapterToOpen reports via launchReporting without cancelling scope for future opens
                runOnUiThread { showHistory = true }
                waitUntil(timeoutMillis = 5_000) { onAllNodesWithText("Single Flight Entry").fetchSemanticsNodes().isNotEmpty() }
                UserMessages().use { messages ->
                    val failingGate = CompletableDeferred<List<Chapter>>()
                    failingGate.completeExceptionally(IllegalStateException("db failure"))
                    gate.set(failingGate)
                    onNodeWithText("Single Flight Entry").performClick()
                    waitUntil(timeoutMillis = 5_000) {
                        messages.toasts.any { it.startsWith(localized(DMR.strings.an_internal_error_occurred)) }
                    }
                }
                navigator!!.size shouldBe 1

                gate.set(CompletableDeferred(listOf(Chapter.create().copy(id = 1001L, mangaId = mangaId))))
                onNodeWithText("Single Flight Entry").performClick()
                waitUntil(timeoutMillis = 5_000) { navigator!!.size == 2 }
                (navigator!!.lastItem as ReaderScreen) shouldBe ReaderScreen(mangaId, 1001L)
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
}
