package zoukan.desktop.ui.browse

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.runDesktopComposeUiTest
import cafe.adriel.voyager.core.model.screenModelScope
import cafe.adriel.voyager.navigator.Navigator
import eu.kanade.domain.source.interactor.GetExhSavedSearch
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import exh.source.ExhPreferences
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import org.junit.jupiter.api.io.TempDir
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetFavorites
import tachiyomi.domain.manga.interactor.GetFlatMetadataById
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.interactor.DeleteSavedSearchById
import tachiyomi.domain.source.interactor.InsertSavedSearch
import tachiyomi.domain.source.model.EXHSavedSearch
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_filter
import tachiyomi.i18n.action_reset
import tachiyomi.i18n.popular
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.addSingleton
import xyz.nulldev.ts.api.http.serializer.FilterSerializer
import zoukan.desktop.app.DesktopPreferences
import zoukan.desktop.compat.localized
import zoukan.desktop.testing.FreshInjekt
import zoukan.desktop.testkit.TestPreferenceStore
import zoukan.desktop.ui.common.Images
import zoukan.desktop.ui.e2eEffectContext
import zoukan.i18n.desktop.DMR
import zoukan.i18n.desktop.filters
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

@OptIn(ExperimentalTestApi::class)
class SourceScreenFilterAndSyncTest {
    @JvmField
    @RegisterExtension
    val injekt = FreshInjekt()

    @TempDir
    lateinit var temp: File

    private val mainDispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private lateinit var store: TestPreferenceStore
    private lateinit var uiPrefs: UiPreferences

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        Images.init(File(temp, "covers"))
        store = TestPreferenceStore()
        uiPrefs = UiPreferences(store)
        Injekt.addSingleton(DesktopPreferences(store))
        Injekt.addSingleton(SourcePreferences(store))
        Injekt.addSingleton(uiPrefs)
        Injekt.addSingleton(ExhPreferences(store))
        Injekt.addSingleton(LibraryPreferences(store))
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
        mainDispatcher.close()
    }

    private fun disposeAndJoin(model: SourceScreenModel) {
        model.onDispose()
        runBlocking {
            withTimeout(5_000) {
                val job = model.screenModelScope.coroutineContext[Job]!!
                job.children.forEach { it.cancel() }
                job.children.toList().joinAll()
            }
        }
    }

    private class TextFilter(name: String) : Filter.Text(name)
    private class AutoFilter(name: String) : Filter.AutoComplete(name, "tag", emptyList(), state = emptyList())
    private class CheckFilter(name: String) : Filter.CheckBox(name, false)
    private class GroupFilter(name: String, state: List<Filter<*>>) : Filter.Group<Filter<*>>(name, state)
    private class SortFilter(name: String, values: Array<String>) : Filter.Sort(name, values, null)

    @Test
    fun `SourceScreen syncs searchText with listing changes and submits searchText on Filter`() {
        val searchedQueries = CopyOnWriteArrayList<String>()
        val source: CatalogueSource = object : CatalogueSource {
            override val id = 301L
            override val name = "Sync Source"
            override val lang = "en"
            override val supportsLatest = true
            override fun getFilterList() = FilterList(TextFilter("Author"))
            override suspend fun getPopularManga(page: Int) = MangasPage(emptyList(), false)
            override suspend fun getLatestUpdates(page: Int) = MangasPage(emptyList(), false)
            override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
                searchedQueries += query
                return MangasPage(emptyList(), false)
            }
            override suspend fun getMangaUpdate(manga: SManga, chapters: List<SChapter>, fetchDetails: Boolean, fetchChapters: Boolean) =
                SMangaUpdate(manga, chapters)
            override suspend fun getPageList(chapter: SChapter) = emptyList<eu.kanade.tachiyomi.source.model.Page>()
        }
        val saved = EXHSavedSearch(id = 9L, name = "SavedPick", query = "SavedQuery", filterList = null)
        val mangaRepo = mockk<MangaRepository>(relaxed = true) {
            coEvery { insertNetworkManga(any(), any()) } returns emptyList()
        }
        Injekt.addSingleton(mockk<SourceManager> { every { get(source.id) } returns source })
        Injekt.addSingleton(mockk<GetFavorites> { every { subscribe(source.id) } returns flowOf(emptyList()) })
        Injekt.addSingleton(mockk<GetExhSavedSearch> { every { subscribe(source.id, any()) } returns flowOf(listOf(saved)) })
        Injekt.addSingleton(FilterSerializer())
        Injekt.addSingleton(NetworkToLocalManga(mangaRepo))
        Injekt.addSingleton(mockk<InsertSavedSearch>(relaxed = true))
        Injekt.addSingleton(mockk<DeleteSavedSearchById>(relaxed = true))
        Injekt.addSingleton(GetFlatMetadataById(mockk(relaxed = true)))

        runDesktopComposeUiTest(width = 1280, height = 800, effectContext = e2eEffectContext()) {
            fun searchField() = onAllNodes(hasSetTextAction()).onFirst()
            fun searchFieldText(): String =
                searchField().fetchSemanticsNode().config[SemanticsProperties.EditableText].text

            setContent { Navigator(SourceScreen(source.id, query = "Initial")) }
            waitForIdle()

            searchFieldText() shouldBe "Initial"

            // Switching to Popular clears searchText
            onNodeWithText(localized(MR.strings.popular)).performClick()
            waitForIdle()
            searchFieldText() shouldBe ""

            // Applying a saved search updates searchText to its query
            onNodeWithText("SavedPick").performClick()
            waitForIdle()
            searchFieldText() shouldBe "SavedQuery"

            // Typing a query without pressing Enter, then clicking Filter submits the trimmed query
            searchField().performTextReplacement("  Untrimmed  ")
            onNodeWithContentDescription(localized(DMR.strings.filters)).performClick()
            waitForIdle()
            onNodeWithText(localized(MR.strings.action_filter)).performClick()
            waitUntil(timeoutMillis = 5_000) { searchedQueries.lastOrNull() == "Untrimmed" }
            waitForIdle()

            searchFieldText() shouldBe "Untrimmed"
        }
    }

    @Test
    fun `FilterPanel submits on Enter in Text and AutoComplete and preserves expansion across scroll and filter changes`() {
        val searched = CopyOnWriteArrayList<Pair<String, FilterList>>()
        val source: CatalogueSource = object : CatalogueSource {
            override val id = 302L
            override val name = "Filter Source"
            override val lang = "en"
            override val supportsLatest = false
            override fun getFilterList() = FilterList(
                buildList<Filter<*>> {
                    add(
                        GroupFilter(
                            "Top Group",
                            listOf(
                                CheckFilter("Inside Top"),
                                GroupFilter("Nested Group", listOf(CheckFilter("Inside Nested"))),
                            ),
                        ),
                    )
                    add(SortFilter("Sort By", arrayOf("Title", "Date")))
                    add(TextFilter("AuthorField"))
                    add(AutoFilter("TagsField"))
                    repeat(25) { idx -> add(CheckFilter("Spacer $idx")) }
                },
            )
            override suspend fun getPopularManga(page: Int) = MangasPage(emptyList(), false)
            override suspend fun getLatestUpdates(page: Int) = MangasPage(emptyList(), false)
            override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
                searched += query to filters
                return MangasPage(emptyList(), false)
            }
            override suspend fun getMangaUpdate(manga: SManga, chapters: List<SChapter>, fetchDetails: Boolean, fetchChapters: Boolean) =
                SMangaUpdate(manga, chapters)
            override suspend fun getPageList(chapter: SChapter) = emptyList<eu.kanade.tachiyomi.source.model.Page>()
        }
        uiPrefs.expandFilters().set(false)
        val mangaRepo = mockk<MangaRepository>(relaxed = true) {
            coEvery { insertNetworkManga(any(), any()) } returns emptyList()
        }
        val model = SourceScreenModel(
            sourceId = source.id,
            latest = false,
            initialQuery = null,
            sourceManager = mockk { every { get(source.id) } returns source },
            getFavorites = mockk { every { subscribe(source.id) } returns flowOf(emptyList()) },
            getExhSavedSearch = mockk { every { subscribe(source.id, any()) } returns flowOf(emptyList()) },
            filterSerializer = FilterSerializer(),
            preferences = DesktopPreferences(store),
            networkToLocalManga = NetworkToLocalManga(mangaRepo),
            insertSavedSearch = mockk(relaxed = true),
            deleteSavedSearchById = mockk(relaxed = true),
            getFlatMetadataById = GetFlatMetadataById(mockk(relaxed = true)),
        )
        try {
            runDesktopComposeUiTest(width = 500, height = 600, effectContext = e2eEffectContext()) {
                setContent {
                    val state by model.state.collectAsState()
                    FilterPanel(model, state.filterVersion, onApplyFilters = { model.applyFilters("  hero  ") })
                }
                waitForIdle()

                // Expand Top Group, Nested Group, and Sort By, then toggle checkbox inside Top Group
                onNodeWithText("Top Group").performClick()
                waitForIdle()
                onNodeWithText("Nested Group").performClick()
                onNodeWithText("Sort By").performClick()
                waitForIdle()
                onNodeWithText("Inside Top").assertExists().performClick()
                onNodeWithText("Inside Nested").assertExists()
                waitForIdle()
                onNodeWithText("Inside Top").assertExists()
                onNodeWithText("Inside Nested").assertExists()
                onNodeWithText("Title").assertExists()

                val list = onNode(hasScrollToNodeAction())

                // Enter in Filter.Text submits once with trimmed query
                list.performScrollToNode(hasText("AuthorField") and hasSetTextAction())
                onNode(hasText("AuthorField") and hasSetTextAction()).performTextInput("Ada")
                onNode(hasText("AuthorField") and hasSetTextAction()).performKeyInput {
                    keyDown(Key.Enter)
                    keyUp(Key.Enter)
                }
                waitUntil(timeoutMillis = 5_000) { searched.size == 1 }
                searched.single().first shouldBe "hero"

                // Enter in Filter.AutoComplete submits once without adding a newline
                list.performScrollToNode(hasText("TagsField") and hasSetTextAction())
                onNode(hasText("TagsField") and hasSetTextAction()).performTextInput("magic")
                onNode(hasText("TagsField") and hasSetTextAction()).performKeyInput {
                    keyDown(Key.Enter)
                    keyUp(Key.Enter)
                }
                waitUntil(timeoutMillis = 5_000) { searched.size == 2 }
                searched.last().first shouldBe "hero"

                // Scroll to the bottom so Top Group & Sort By leave composition, then scroll back up
                list.performScrollToNode(hasText("Spacer 24"))
                waitForIdle()
                list.performScrollToNode(hasText("Top Group"))
                waitForIdle()
                onNodeWithText("Inside Top").assertExists()
                onNodeWithText("Inside Nested").assertExists()
                onNodeWithText("Title").assertExists()

                // Resetting filters replaces model.filters and clears hoisted expansion states back to startExpanded (false)
                onNodeWithText(localized(MR.strings.action_reset)).performClick()
                waitForIdle()
                onAllNodesWithText("Inside Top").fetchSemanticsNodes().size shouldBe 0
            }
        } finally {
            disposeAndJoin(model)
        }
    }
}
