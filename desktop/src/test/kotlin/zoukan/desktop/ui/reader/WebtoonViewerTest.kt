package zoukan.desktop.ui.reader

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.core.model.screenModelScope
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.online.HttpSource
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.floats.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.model.Manga
import zoukan.desktop.app.DesktopPreferences
import zoukan.desktop.app.ReadingModes
import zoukan.desktop.compat.localized
import zoukan.desktop.download.DownloadManager
import zoukan.desktop.testkit.TestPreferenceStore
import zoukan.desktop.ui.e2eEffectContext
import zoukan.i18n.desktop.DMR
import zoukan.i18n.desktop.next_chapter_button
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import javax.imageio.ImageIO

/** Tests for [AutoWebtoon], [WebtoonViewer] end-of-chapter transitions, and placeholder sizing. */
class WebtoonViewerTest {

    @Nested
    inner class AutoDetection {

        @Test
        fun `tags and source names pick webtoon as SY does`() {
            AutoWebtoon.isWebtoon(listOf("Action", "Long Strip"), "MangaDex") shouldBe true
            AutoWebtoon.isWebtoon(listOf("Manhwa"), null) shouldBe true
            AutoWebtoon.isWebtoon(listOf("Manga", "Long Strip"), null) shouldBe false
            AutoWebtoon.isWebtoon(emptyList(), "Webtoons.com") shouldBe true
            AutoWebtoon.isWebtoon(emptyList(), "xkcd") shouldBe false
            AutoWebtoon.isWebtoon(listOf("Romance"), "MangaDex") shouldBe false
        }
    }

    /**
     * In [WebtoonViewer] with "Always show chapter transition" disabled, scrolling with the mouse
     * wheel to the end of back-to-back chapters shows the "Next chapter" button, and clicking it
     * advances to the next chapter.
     */
    @OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
    @Nested
    inner class EndOfChapter {

        private val main = Executors.newSingleThreadExecutor { Thread(it, "test-main") }.asCoroutineDispatcher()
        private val app = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val models = mutableListOf<ReaderScreenModel>()

        @BeforeEach
        fun setUp() {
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
                        app.coroutineContext[Job]!!.cancelAndJoin()
                    }
                }
                models.clear()
            } finally {
                Dispatchers.resetMain()
                main.close()
            }
        }

        private fun tallPngBytes(): ByteArray = ByteArrayOutputStream().also {
            ImageIO.write(BufferedImage(100, 150, BufferedImage.TYPE_INT_RGB), "png", it)
        }.toByteArray()

        @Test
        fun `scrolling WebtoonViewer to end shows Next chapter button and advances cleanly`() =
            runDesktopComposeUiTest(width = 800, height = 600, effectContext = e2eEffectContext()) {
                val store = TestPreferenceStore()
                val prefs = DesktopPreferences(store).apply {
                    alwaysShowChapterTransition().set(false)
                    defaultReadingMode().set(ReadingModes.WEBTOON)
                    showNavigationOverlayNewUser().set(false)
                }
                val manga = Manga.create().copy(id = 1, source = 4242, initialized = true)
                val chapter1 = Chapter.create().copy(id = 10, mangaId = 1, name = "Chapter 1", url = "/c/1", chapterNumber = 1.0, sourceOrder = 1)
                val chapter2 = Chapter.create().copy(id = 20, mangaId = 1, name = "Chapter 2", url = "/c/2", chapterNumber = 2.0, sourceOrder = 0)
                val pageBytes = tallPngBytes()
                val source = mockk<HttpSource>(relaxed = true) {
                    coEvery { getPageList(match { it.url == "/c/1" }) } returns List(3) { Page(it, imageUrl = "https://example.invalid/c1-$it.png") }
                    coEvery { getPageList(match { it.url == "/c/2" }) } returns listOf(Page(0, imageUrl = "https://example.invalid/c2-0.png"))
                    coEvery { getImage(any()) } answers {
                        val page = firstArg<Page>()
                        Response.Builder()
                            .request(Request.Builder().url(page.imageUrl!!).build())
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(pageBytes.toResponseBody("image/png".toMediaType()))
                            .build()
                    }
                }
                val model = ReaderScreenModel(
                    mangaId = manga.id,
                    initialChapterId = chapter1.id,
                    getManga = mockk { coEvery { await(manga.id) } returns manga },
                    getChapters = mockk { coEvery { await(manga.id) } returns listOf(chapter1, chapter2) },
                    sourceManager = mockk { every { get(any<Long>()) } returns source },
                    updateChapter = mockk(relaxed = true),
                    upsertHistory = mockk(relaxed = true),
                    mangaRepository = mockk(relaxed = true),
                    downloadManager = mockk<DownloadManager>(relaxed = true) {
                        every { findChapter(any(), any()) } returns null
                        every { isDownloaded(any(), any()) } returns false
                    },
                    cbzPassword = mockk(relaxed = true),
                    downloadPreferences = DownloadPreferences(store),
                    libraryPreferences = LibraryPreferences(store),
                    preferences = prefs,
                    incognitoPolicy = lazyOf(mockk { every { isOn(any()) } returns true }),
                    syncManager = lazyOf(mockk(relaxed = true)),
                    trackChapters = lazyOf(mockk(relaxed = true)),
                    appScope = app,
                ).also { models += it }

                runBlocking { withTimeout(5_000) { model.state.first { it.chapter?.id == chapter1.id && it.pages.size == 3 } } }
                model.state.value.pages.forEach { rp ->
                    rp.setState(ReaderPage.State.Ready(PageImage(100, 150, listOf(BufferedImage(100, 150, BufferedImage.TYPE_INT_RGB).toComposeImageBitmap()))))
                }

                val actions = ReaderActions()
                setContent {
                    val state by model.state.collectAsState()
                    val content = ViewerContent(
                        pages = state.pages,
                        chapter = state.chapter,
                        previousChapter = state.previousChapter,
                        nextChapter = state.nextChapter,
                        readingMode = state.readingMode,
                        startPage = state.startPage,
                        widePages = state.widePages,
                        shiftDoublePages = state.shiftDoublePages,
                        generation = state.generation,
                    )
                    WebtoonViewer(
                        model = model,
                        content = content,
                        actions = actions,
                        sidePadding = 0,
                        background = Color.Black,
                        foreground = Color.White,
                    )
                }

                val nextLabel = localized(DMR.strings.next_chapter_button)
                repeat(6) {
                    if (onAllNodes(hasText(nextLabel)).fetchSemanticsNodes().isNotEmpty()) return@repeat
                    onRoot().performMouseInput { repeat(40) { scroll(1200f) } }
                    waitForIdle()
                }
                waitUntil(timeoutMillis = 5_000) { onAllNodes(hasText(nextLabel)).fetchSemanticsNodes().isNotEmpty() }

                onAllNodesWithText(nextLabel).onFirst().performClick()
                waitUntil(timeoutMillis = 5_000) { model.state.value.chapter?.id == chapter2.id }
                model.state.value.chapter?.id shouldBe chapter2.id
            }
    }

    @OptIn(ExperimentalTestApi::class)
    @Nested
    inner class PlaceholderHeight {

        private fun androidx.compose.ui.test.ComposeUiTest.placeholderHeight(page: ReaderPage): Float {
            setContent {
                Box(Modifier.width(400.dp)) { WebtoonPagePlaceholder(page, number = 1, color = Color.White) }
            }
            val bounds = onNodeWithTag("page-placeholder").getUnclippedBoundsInRoot()
            return (bounds.bottom - bounds.top).value
        }

        @Test
        fun `a released page keeps its decoded height as its placeholder`() = runDesktopComposeUiTest(width = 400, height = 800) {
            val page = ReaderPage(0, Page(0, imageUrl = "x"))
            // Decoded at 800 x 4000, then released the way the model does
            page.rememberSize(800, 4000)
            page.setState(ReaderPage.State.Ready(PageImage(800, 4000, emptyList())))
            page.setState(ReaderPage.State.Queued)
            // 400 dp wide at 1:5
            placeholderHeight(page) shouldBe (2000f plusOrMinus 1f)
        }

        @Test
        fun `a page never decoded uses the default shape`() = runDesktopComposeUiTest(width = 400, height = 800) {
            placeholderHeight(ReaderPage(0, Page(0, imageUrl = "x"))) shouldBe (400f / 0.7f plusOrMinus 1f)
        }
    }

    @Nested
    inner class HorizontalScrollMath {

        @Test
        fun `centerRatio defaults to center when content fits and tracks off-center scroll`() {
            WebtoonHorizontalScroll.centerRatio(scrollValue = 0, maxScroll = 0, viewportWidth = 800) shouldBe 0.5f
            WebtoonHorizontalScroll.centerRatio(scrollValue = 400, maxScroll = 800, viewportWidth = 800) shouldBe 0.5f
            WebtoonHorizontalScroll.centerRatio(scrollValue = 600, maxScroll = 800, viewportWidth = 800) shouldBe 0.625f
            WebtoonHorizontalScroll.centerRatio(scrollValue = 0, maxScroll = 0, viewportWidth = 0) shouldBe 0.5f
        }

        @Test
        fun `targetScroll preserves horizontal center across zoom changes`() {
            // Zooming in from fit (1x) centers the strip
            WebtoonHorizontalScroll.targetScroll(centerRatio = 0.5f, newMaxScroll = 800, viewportWidth = 800) shouldBe 400
            // Zooming further from an off-center position preserves the viewport center
            val ratio = WebtoonHorizontalScroll.centerRatio(scrollValue = 600, maxScroll = 800, viewportWidth = 800)
            val zoomedIn = WebtoonHorizontalScroll.targetScroll(ratio, newMaxScroll = 1600, viewportWidth = 800)
            zoomedIn shouldBe 1100
            // Zooming back restores the previous scroll offset
            val backRatio = WebtoonHorizontalScroll.centerRatio(zoomedIn, maxScroll = 1600, viewportWidth = 800)
            WebtoonHorizontalScroll.targetScroll(backRatio, newMaxScroll = 800, viewportWidth = 800) shouldBe 600
            // Zooming out until content fits resets scroll to 0
            WebtoonHorizontalScroll.targetScroll(centerRatio = 0.75f, newMaxScroll = 0, viewportWidth = 800) shouldBe 0
        }
    }

    @OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
    @Nested
    inner class HorizontalZoomAndPan {

        private val main = Executors.newSingleThreadExecutor { Thread(it, "test-main") }.asCoroutineDispatcher()
        private val app = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val models = mutableListOf<ReaderScreenModel>()

        @BeforeEach
        fun setUp() {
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
                        app.coroutineContext[Job]!!.cancelAndJoin()
                    }
                }
                models.clear()
            } finally {
                Dispatchers.resetMain()
                main.close()
            }
        }

        private fun squarePngBytes(): ByteArray = ByteArrayOutputStream().also {
            ImageIO.write(BufferedImage(400, 400, BufferedImage.TYPE_INT_RGB), "png", it)
        }.toByteArray()

        @Test
        fun `zooming preserves horizontal center, mouse drag pans horizontally, and resize does not reset scroll`() {
            val effectDispatcher = StandardTestDispatcher()
            runDesktopComposeUiTest(width = 600, height = 600, effectContext = effectDispatcher) {
                val store = TestPreferenceStore()
                val prefs = DesktopPreferences(store).apply {
                    alwaysShowChapterTransition().set(false)
                    defaultReadingMode().set(ReadingModes.WEBTOON)
                    showNavigationOverlayNewUser().set(false)
                }
                val manga = Manga.create().copy(id = 1, source = 4242, initialized = true)
                val chapter = Chapter.create().copy(id = 10, mangaId = 1, name = "Chapter 1", url = "/c/1")
                val pageBytes = squarePngBytes()
                val source = mockk<HttpSource>(relaxed = true) {
                    coEvery { getPageList(any()) } returns listOf(Page(0, imageUrl = "https://example.invalid/0.png"))
                    coEvery { getImage(any()) } answers {
                        val page = firstArg<Page>()
                        Response.Builder()
                            .request(Request.Builder().url(page.imageUrl!!).build())
                            .protocol(Protocol.HTTP_1_1)
                            .code(200)
                            .message("OK")
                            .body(pageBytes.toResponseBody("image/png".toMediaType()))
                            .build()
                    }
                }
                val model = ReaderScreenModel(
                    mangaId = manga.id,
                    initialChapterId = chapter.id,
                    getManga = mockk { coEvery { await(manga.id) } returns manga },
                    getChapters = mockk { coEvery { await(manga.id) } returns listOf(chapter) },
                    sourceManager = mockk { every { get(any<Long>()) } returns source },
                    updateChapter = mockk(relaxed = true),
                    upsertHistory = mockk(relaxed = true),
                    mangaRepository = mockk(relaxed = true),
                    downloadManager = mockk<DownloadManager>(relaxed = true) {
                        every { findChapter(any(), any()) } returns null
                        every { isDownloaded(any(), any()) } returns false
                    },
                    cbzPassword = mockk(relaxed = true),
                    downloadPreferences = DownloadPreferences(store),
                    libraryPreferences = LibraryPreferences(store),
                    preferences = prefs,
                    incognitoPolicy = lazyOf(mockk { every { isOn(any()) } returns true }),
                    syncManager = lazyOf(mockk(relaxed = true)),
                    trackChapters = lazyOf(mockk(relaxed = true)),
                    appScope = app,
                ).also { models += it }

                runBlocking {
                    withTimeout(5_000) {
                        model.state.first { it.chapter?.id == chapter.id && it.pages.size == 1 }
                        model.state.value.pages[0].state.first { it is ReaderPage.State.Ready }
                    }
                }

                val actions = ReaderActions()
                var viewportWidthDp by mutableStateOf(400.dp)
                setContent {
                    val state by model.state.collectAsState()
                    val content = ViewerContent(
                        pages = state.pages,
                        chapter = state.chapter,
                        previousChapter = state.previousChapter,
                        nextChapter = state.nextChapter,
                        readingMode = state.readingMode,
                        startPage = state.startPage,
                        widePages = state.widePages,
                        shiftDoublePages = state.shiftDoublePages,
                        generation = state.generation,
                    )
                    Box(Modifier.width(viewportWidthDp).fillMaxHeight()) {
                        WebtoonViewer(
                            model = model,
                            content = content,
                            actions = actions,
                            sidePadding = 0,
                            background = Color.Black,
                            foreground = Color.White,
                        )
                    }
                }

                waitUntil(timeoutMillis = 5_000) { onAllNodesWithTag("page-image").fetchSemanticsNodes().isNotEmpty() }
                waitForIdle()

                // Zoom in above 1x: strip should be horizontally centered around 200.dp
                runOnUiThread { repeat(4) { actions.zoomIn() } }
                waitForIdle()
                val zoomedBounds = onAllNodesWithTag("page-image").onFirst().getUnclippedBoundsInRoot()
                val zoomedCenter = (zoomedBounds.left.value + zoomedBounds.right.value) / 2f
                zoomedCenter shouldBe (200f plusOrMinus 2f)

                // Horizontal mouse drag pans the zoomed strip without blocking taps
                onRoot().performMouseInput {
                    moveTo(Offset(200f, 300f))
                    press()
                    moveBy(Offset(30f, 0f))
                    moveBy(Offset(150f, 0f))
                    release()
                }
                waitForIdle()
                val pannedBounds = onAllNodesWithTag("page-image").onFirst().getUnclippedBoundsInRoot()
                pannedBounds.left.value shouldBeGreaterThan (zoomedBounds.left.value + 50f)

                // Zooming further preserves the panned horizontal center ratio
                val pannedWidth = pannedBounds.right.value - pannedBounds.left.value
                val ratioBeforeZoom = (200f - pannedBounds.left.value) / pannedWidth
                runOnUiThread { actions.zoomIn() }
                waitForIdle()
                val zoomedAgainBounds = onAllNodesWithTag("page-image").onFirst().getUnclippedBoundsInRoot()
                val zoomedAgainWidth = zoomedAgainBounds.right.value - zoomedAgainBounds.left.value
                val ratioAfterZoom = (200f - zoomedAgainBounds.left.value) / zoomedAgainWidth
                ratioAfterZoom shouldBe (ratioBeforeZoom plusOrMinus 0.02f)

                // Resizing the viewport keeps the current horizontal scroll instead of resetting
                val leftBeforeResize = zoomedAgainBounds.left.value
                runOnUiThread { viewportWidthDp = 500.dp }
                waitForIdle()
                val resizedBounds = onAllNodesWithTag("page-image").onFirst().getUnclippedBoundsInRoot()
                resizedBounds.left.value shouldBe (leftBeforeResize plusOrMinus 2f)

                // Taps still work while horizontal drag panning is active
                onRoot().performMouseInput { click(Offset(250f, 300f)) }
                waitForIdle()
                effectDispatcher.scheduler.runCurrent()
                effectDispatcher.scheduler.advanceTimeBy(500)
                effectDispatcher.scheduler.runCurrent()
                waitForIdle()
                waitUntil(timeoutMillis = 5_000) { model.overlay.value is ReaderOverlay.Menu }
                model.overlay.value.shouldBeInstanceOf<ReaderOverlay.Menu>()

                // Simultaneous zoom and viewport resize must settle cleanly without hanging
                runOnUiThread {
                    actions.zoomIn()
                    viewportWidthDp = 400.dp
                }
                waitForIdle()
            }
        }
    }
}
