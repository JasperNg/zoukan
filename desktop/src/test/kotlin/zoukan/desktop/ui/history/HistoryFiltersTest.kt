package zoukan.desktop.ui.history

import cafe.adriel.voyager.core.model.screenModelScope
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.core.common.preference.TriState
import tachiyomi.domain.history.interactor.GetHistory
import tachiyomi.domain.history.model.HistoryWithRelations
import tachiyomi.domain.history.service.HistoryPreferences
import zoukan.desktop.testing.Await
import zoukan.desktop.testkit.TestPreferenceStore
import java.time.LocalDate
import java.time.ZoneId
import java.util.Collections
import java.util.Date
import java.util.concurrent.Executors

class HistoryFiltersTest {
    @Test
    fun `filters read Komikku's history preferences`() = runBlocking {
        val preferences = HistoryPreferences(InMemoryPreferenceStore())
        historyFilters(preferences).first().active shouldBe false

        preferences.filterUnfinishedChapter().set(TriState.ENABLED_IS)
        preferences.filterNonLibraryManga().set(TriState.ENABLED_NOT)
        val filters = historyFilters(preferences).first()
        filters.active shouldBe true
        filters.unfinishedManga.toBooleanOrNull() shouldBe null
        filters.unfinishedChapter.toBooleanOrNull() shouldBe true
        filters.nonLibrary.toBooleanOrNull() shouldBe false
    }

    @Test
    fun `selection toggles, selects ranges and inverts`() {
        val ids = listOf(10L, 11L, 12L, 13L, 14L)
        var selected = HistorySelection.toggle(emptySet(), 11L)
        selected shouldBe setOf(11L)
        // Shift + click below the last selected row takes the rows in between
        selected = HistorySelection.range(ids, selected, 13L)
        selected shouldBe setOf(11L, 12L, 13L)
        // and above it, from the last selected row up
        HistorySelection.range(ids, setOf(13L), 10L) shouldBe setOf(10L, 11L, 12L, 13L)
        // with nothing selected, it takes the clicked row alone
        HistorySelection.range(ids, emptySet(), 12L) shouldBe setOf(12L)
        HistorySelection.invert(ids, selected) shouldBe setOf(10L, 14L)
        HistorySelection.toggle(selected, 12L) shouldBe setOf(11L, 13L)
    }

    private fun row(id: Long, readAt: Long): HistoryWithRelations = mockk {
        every { this@mockk.id } returns id
        every { chapterId } returns id
        every { this@mockk.readAt } returns Date(readAt)
    }

    @Test
    fun `the grouped history is built once per state`() {
        val noon = LocalDate.of(2026, 3, 15).atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val dayBefore = noon - 24 * 60 * 60 * 1000L
        val rows = (0L until 2000L).map { row(it, if (it < 1000) noon + it else dayBefore + it) }
        val state = HistoryScreenModel.State(loading = false, items = rows)

        (state.groups === state.groups) shouldBe true
        state.groups.map { it.first } shouldBe listOf(LocalDate.of(2026, 3, 15), LocalDate.of(2026, 3, 14))
        state.groups.map { it.second.size } shouldBe listOf(1000, 1000)

        val copied = state.copy(query = "filter")
        (copied.groups === state.groups) shouldBe true
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `HistoryScreenModel precomputes groups on Dispatchers Default off the UI thread`() {
        val main = Executors.newSingleThreadExecutor { Thread(it, "history-ui-main") }.asCoroutineDispatcher()
        Dispatchers.setMain(main)
        val groupThreads = Collections.synchronizedSet(mutableSetOf<String>())
        val day = LocalDate.of(2026, 3, 15).atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val item = mockk<HistoryWithRelations> {
            every { id } returns 1L
            every { chapterId } returns 10L
            every { readAt } answers {
                groupThreads += Thread.currentThread().name
                Date(day)
            }
        }
        val getHistory = mockk<GetHistory> {
            every { subscribe(any(), isNull<Boolean>(), isNull<Boolean>(), isNull<Boolean>()) } returns flowOf(listOf(item))
        }
        val model = HistoryScreenModel(
            getHistory = getHistory,
            removeHistory = mockk(relaxed = true),
            getNextChapters = mockk(relaxed = true),
            getChapter = mockk { coEvery { await(any()) } returns null },
            preferences = HistoryPreferences(TestPreferenceStore()),
        )
        try {
            Await.until("history groups loaded", 5_000, { model.state.value }) {
                !model.state.value.loading && model.state.value.groups.size == 1
            }
            val groupsBefore = model.state.value.groups
            model.toggleSelection(item)
            (model.state.value.groups === groupsBefore) shouldBe true
            groupThreads.any { it != "history-ui-main" } shouldBe true
            groupThreads.all { it != "history-ui-main" } shouldBe true
            day shouldNotBe 0L
        } finally {
            model.onDispose()
            runBlocking {
                withTimeout(5_000) {
                    val job = model.screenModelScope.coroutineContext[Job]!!
                    job.cancelChildren()
                    job.children.toList().joinAll()
                }
            }
            Dispatchers.resetMain()
            main.close()
        }
    }
}
