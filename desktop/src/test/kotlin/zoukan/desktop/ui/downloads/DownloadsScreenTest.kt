package zoukan.desktop.ui.downloads

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runDesktopComposeUiTest
import cafe.adriel.voyager.navigator.Navigator
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import org.junit.jupiter.api.io.TempDir
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_retry
import tachiyomi.i18n.label_more
import tachiyomi.i18n.sy.SYMR
import tachiyomi.i18n.sy.eh_retry_all
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.addSingleton
import zoukan.desktop.ZoukanDirs
import zoukan.desktop.app.DesktopPreferences
import zoukan.desktop.compat.localized
import zoukan.desktop.download.Download
import zoukan.desktop.download.DownloadManager
import zoukan.desktop.storage.ZoukanStorage
import zoukan.desktop.testing.FreshInjekt
import zoukan.desktop.testkit.TestPreferenceStore
import zoukan.desktop.ui.e2eEffectContext
import java.io.File
import java.util.concurrent.Executors

@OptIn(ExperimentalTestApi::class)
class DownloadsScreenTest {
    @JvmField
    @RegisterExtension
    val injekt = FreshInjekt()

    @TempDir
    lateinit var temp: File

    private val mainDispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        val store = TestPreferenceStore()
        Injekt.addSingleton<PreferenceStore>(store)
        Injekt.addSingleton(DesktopPreferences(store))
        val dirs = ZoukanDirs(temp)
        Injekt.addSingleton(dirs)
        Injekt.addSingleton(ZoukanStorage(dirs, store))
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
        mainDispatcher.close()
    }

    private fun manga(id: Long, title: String) = mockk<Manga>(relaxed = true) {
        every { this@mockk.id } returns id
        every { this@mockk.title } returns title
        every { ogTitle } returns title
    }

    private fun chapter(id: Long, mangaId: Long, name: String) =
        Chapter.create().copy(id = id, mangaId = mangaId, url = "/c$id", name = name)

    @Test
    fun `shows per-row, menu, and header Retry controls when a download fails even while running`() {
        val active = Download(manga(1, "Alpha"), chapter(1, 1, "Chapter 1")).apply {
            state.value = Download.State.DOWNLOADING
        }
        val second = Download(manga(2, "Bravo"), chapter(2, 2, "Chapter 2")).apply {
            state.value = Download.State.QUEUED
        }
        val queueFlow = MutableStateFlow(listOf(active, second))
        val runningFlow = MutableStateFlow(true)
        val manager = mockk<DownloadManager>(relaxed = true) {
            every { queue } returns queueFlow
            every { running } returns runningFlow
        }
        Injekt.addSingleton(manager)

        runDesktopComposeUiTest(effectContext = e2eEffectContext()) {
            setContent { Navigator(DownloadsScreen) }
            waitForIdle()

            onAllNodesWithContentDescription(localized(MR.strings.action_retry)).fetchSemanticsNodes().shouldBeEmpty()
            onAllNodesWithContentDescription(localized(SYMR.strings.eh_retry_all)).fetchSemanticsNodes().shouldBeEmpty()

            // Transition a queued item to ERROR without changing the queue list itself
            second.error = "HTTP 500"
            second.state.value = Download.State.ERROR

            waitUntil(timeoutMillis = 10_000) {
                onAllNodesWithContentDescription(localized(SYMR.strings.eh_retry_all)).fetchSemanticsNodes().isNotEmpty() &&
                    onAllNodesWithContentDescription(localized(MR.strings.action_retry)).fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithText("HTTP 500").assertExists()

            // Header "Retry all" works while running == true
            onNodeWithContentDescription(localized(SYMR.strings.eh_retry_all)).performClick()
            verify(exactly = 1) { manager.retryAllFailed() }

            // Per-row Retry icon button
            onNodeWithContentDescription(localized(MR.strings.action_retry)).performClick()
            verify(exactly = 1) { manager.retry(second) }

            // Per-row overflow menu Retry item
            onAllNodesWithContentDescription(localized(MR.strings.label_more)).onLast().performClick()
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithText(localized(MR.strings.action_retry)).fetchSemanticsNodes().isNotEmpty()
            }
            onNodeWithText(localized(MR.strings.action_retry)).performClick()
            verify(exactly = 2) { manager.retry(second) }

            // Clearing the error hides both Retry controls
            second.error = null
            second.state.value = Download.State.QUEUED
            waitUntil(timeoutMillis = 10_000) {
                onAllNodesWithContentDescription(localized(SYMR.strings.eh_retry_all)).fetchSemanticsNodes().isEmpty() &&
                    onAllNodesWithContentDescription(localized(MR.strings.action_retry)).fetchSemanticsNodes().isEmpty()
            }

            // Removing an ERROR item from the queue list also hides Retry all immediately
            second.error = "HTTP 500"
            second.state.value = Download.State.ERROR
            waitUntil(timeoutMillis = 10_000) {
                onAllNodesWithContentDescription(localized(SYMR.strings.eh_retry_all)).fetchSemanticsNodes().isNotEmpty()
            }
            queueFlow.value = listOf(active)
            waitUntil(timeoutMillis = 10_000) {
                onAllNodesWithContentDescription(localized(SYMR.strings.eh_retry_all)).fetchSemanticsNodes().isEmpty()
            }
        }
    }

    @Test
    fun `shows Retry all when a download transitions to ERROR between composition and effect start`() {
        val download = Download(manga(1, "Alpha"), chapter(1, 1, "Chapter 1")).apply {
            state.value = Download.State.QUEUED
        }
        val queueFlow = MutableStateFlow(listOf(download))
        val manager = mockk<DownloadManager>(relaxed = true) {
            every { queue } returns queueFlow
            every { running } returns MutableStateFlow(false)
        }
        Injekt.addSingleton(manager)

        val scheduler = TestCoroutineScheduler()
        runDesktopComposeUiTest(effectContext = StandardTestDispatcher(scheduler)) {
            mainClock.autoAdvance = false
            setContent { Navigator(DownloadsScreen) }
            // Initial composition read QUEUED; transition to ERROR before queued effects run
            download.error = "HTTP 500"
            download.state.value = Download.State.ERROR

            mainClock.autoAdvance = true
            scheduler.runCurrent()
            waitUntil(timeoutMillis = 10_000) {
                onAllNodesWithContentDescription(localized(SYMR.strings.eh_retry_all)).fetchSemanticsNodes().isNotEmpty()
            }
        }
    }

    @Test
    fun `queueHasErrorsFlow reflects pre-collection transitions to and from ERROR`() = runBlocking<Unit> {
        val first = Download(manga(1, "Alpha"), chapter(1, 1, "Chapter 1")).apply {
            state.value = Download.State.QUEUED
        }
        val second = Download(manga(2, "Bravo"), chapter(2, 2, "Chapter 2")).apply {
            state.value = Download.State.DOWNLOADING
        }
        val flow = queueHasErrorsFlow(listOf(first, second))

        // Transition occurs before collection begins
        second.state.value = Download.State.ERROR
        flow.first() shouldBe true

        val observed = mutableListOf<Boolean>()
        val firstCollected = CompletableDeferred<Unit>()
        val secondCollected = CompletableDeferred<Unit>()
        val collector = launch(Dispatchers.Default) {
            flow.collect { value ->
                observed += value
                if (observed.size == 1) firstCollected.complete(Unit)
                if (observed.size == 2) secondCollected.complete(Unit)
            }
        }
        try {
            withTimeout(5_000) { firstCollected.await() }
            second.state.value = Download.State.QUEUED
            withTimeout(5_000) { secondCollected.await() }
            observed shouldBe listOf(true, false)
        } finally {
            collector.cancel()
        }
    }
}
