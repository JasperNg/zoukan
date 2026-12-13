package zoukan.desktop.ui.browse

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.runDesktopComposeUiTest
import cafe.adriel.voyager.core.model.screenModelScope
import cafe.adriel.voyager.navigator.CurrentScreen
import cafe.adriel.voyager.navigator.Navigator
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.source.service.SourcePreferences.GlobalSearchSourceFilter
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import org.junit.jupiter.api.io.TempDir
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.addSingleton
import zoukan.desktop.app.DesktopPreferences
import zoukan.desktop.app.Toasts
import zoukan.desktop.compat.localized
import zoukan.desktop.testing.Await
import zoukan.desktop.testing.FreshInjekt
import zoukan.desktop.testkit.TestPreferenceStore
import zoukan.desktop.ui.common.Images
import zoukan.desktop.ui.e2eEffectContext
import zoukan.desktop.ui.manga.SearchPurpose
import zoukan.i18n.desktop.DMR
import zoukan.i18n.desktop.open_the_site_sign_in_cloudflare
import zoukan.i18n.desktop.opening
import zoukan.i18n.desktop.search
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalTestApi::class)
class GlobalSearchScreenTest {
    @JvmField
    @RegisterExtension
    val injekt = FreshInjekt()

    @TempDir
    lateinit var temp: File

    private val mainDispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private lateinit var store: TestPreferenceStore
    private lateinit var desktopPrefs: DesktopPreferences
    private lateinit var sourcePrefs: SourcePreferences
    private val models = mutableListOf<GlobalSearchScreenModel>()
    private val appScopes = mutableListOf<CoroutineScope>()

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        Images.init(File(temp, "covers"))
        store = TestPreferenceStore()
        desktopPrefs = DesktopPreferences(store)
        sourcePrefs = SourcePreferences(store)
        Injekt.addSingleton(desktopPrefs)
        Injekt.addSingleton(sourcePrefs)
        Injekt.addSingleton(UiPreferences(store))
    }

    @AfterEach
    fun tearDown() {
        models.forEach { model ->
            model.onDispose()
            runBlocking {
                withTimeout(5_000) {
                    val job = model.screenModelScope.coroutineContext[Job]!!
                    job.children.forEach { it.cancel() }
                    job.children.toList().joinAll()
                }
            }
        }
        models.clear()
        appScopes.forEach { it.cancel() }
        appScopes.clear()
        Dispatchers.resetMain()
        mainDispatcher.close()
    }

    private fun catalogueSource(
        id: Long,
        name: String,
        onSearch: suspend (String) -> MangasPage,
    ): CatalogueSource = object : CatalogueSource {
        override val id = id
        override val name = name
        override val lang = "en"
        override val supportsLatest = false
        override fun getFilterList() = FilterList()
        override suspend fun getPopularManga(page: Int) = MangasPage(emptyList(), false)
        override suspend fun getLatestUpdates(page: Int) = MangasPage(emptyList(), false)
        override suspend fun getSearchManga(page: Int, query: String, filters: FilterList) = onSearch(query)
        override suspend fun getMangaUpdate(manga: SManga, chapters: List<SChapter>, fetchDetails: Boolean, fetchChapters: Boolean) =
            SMangaUpdate(manga, chapters)
        override suspend fun getPageList(chapter: SChapter) = emptyList<eu.kanade.tachiyomi.source.model.Page>()
    }

    private fun httpSource(
        id: Long,
        name: String,
        baseUrl: String = "https://example.invalid",
        onSearch: suspend (String) -> MangasPage,
    ): HttpSource = mockk(relaxed = true) {
        every { this@mockk.id } returns id
        every { this@mockk.name } returns name
        every { lang } returns "en"
        every { this@mockk.baseUrl } returns baseUrl
        every { getFilterList() } returns FilterList()
        coEvery { getSearchManga(any(), any(), any()) } coAnswers { onSearch(secondArg()) }
    }

    private fun sManga(url: String, title: String) = SManga.create().apply {
        this.url = url
        this.title = title
    }

    private fun networkToLocal(): NetworkToLocalManga = mockk {
        coEvery { this@mockk.invoke(any<List<Manga>>(), any<Boolean>()) } answers {
            firstArg<List<Manga>>().mapIndexed { i, m -> m.copy(id = m.source * 1000 + i + 1) }
        }
    }

    @Test
    fun `Browse GlobalSearchScreen renders SearchAgainField and navigates in place on new query`() {
        val queries = CopyOnWriteArrayList<String>()
        val source = catalogueSource(1L, "Test") { q ->
            queries += q
            MangasPage(emptyList(), false)
        }
        Injekt.addSingleton(mockk<SourceManager>(relaxed = true) { every { getAll() } returns listOf(source) })
        Injekt.addSingleton(networkToLocal())

        runDesktopComposeUiTest(width = 1280, height = 800, effectContext = e2eEffectContext()) {
            var navigator: Navigator? = null
            setContent {
                Navigator(GlobalSearchScreen("Alpha", SearchPurpose.Browse)) {
                    navigator = it
                    CurrentScreen()
                }
            }
            waitUntil(timeoutMillis = 5_000) { "Alpha" in queries }
            onNodeWithText(localized(DMR.strings.search, "Alpha")).assertExists()

            onNode(hasSetTextAction()).performTextReplacement("Beta")
            onNode(hasSetTextAction()).performKeyInput {
                keyDown(Key.Enter)
                keyUp(Key.Enter)
            }
            waitUntil(timeoutMillis = 5_000) { "Beta" in queries }
            val current = navigator!!.lastItem.shouldBeInstanceOf<GlobalSearchScreen>()
            current.query shouldBe "Beta"
            current.purpose shouldBe SearchPurpose.Browse
            navigator!!.size shouldBe 1
        }
    }

    @Test
    fun `Open site button appears beside Retry on Result Error only for HttpSource across purposes`() {
        val blockedHttp = httpSource(10L, "Blocked HTTP") { throw HttpException(403) }
        val nonHttp = catalogueSource(11L, "Plain Source") { throw HttpException(503) }
        Injekt.addSingleton(mockk<SourceManager>(relaxed = true) { every { getAll() } returns listOf(blockedHttp, nonHttp) })
        Injekt.addSingleton(networkToLocal())

        listOf(
            SearchPurpose.Browse,
            SearchPurpose.Merge(55L),
            SearchPurpose.Migrate(55L, 99L),
        ).forEach { purpose ->
            runDesktopComposeUiTest(width = 1280, height = 800, effectContext = e2eEffectContext()) {
                setContent { Navigator(GlobalSearchScreen("Alpha", purpose)) }
                val openSiteDesc = localized(DMR.strings.open_the_site_sign_in_cloudflare)
                waitUntil(timeoutMillis = 5_000) {
                    onAllNodesWithContentDescription(openSiteDesc).fetchSemanticsNodes().size == 1
                }
                onNodeWithContentDescription(openSiteDesc).assertExists()
            }
        }
    }

    @Test
    fun `retry cancels prior in-flight search job and prevents stale results from overwriting`() {
        val firstEntered = CompletableDeferred<Unit>()
        val firstGate = CompletableDeferred<Unit>()
        val calls = AtomicInteger(0)
        val source = catalogueSource(20L, "Flaky") {
            if (calls.incrementAndGet() == 1) {
                firstEntered.complete(Unit)
                firstGate.await()
                MangasPage(listOf(sManga("/stale", "Stale")), false)
            } else {
                MangasPage(listOf(sManga("/fresh", "Fresh")), false)
            }
        }
        val sourceManager = mockk<SourceManager>(relaxed = true) { every { getAll() } returns listOf(source) }
        val model = GlobalSearchScreenModel(
            query = "Alpha",
            sourceManager = sourceManager,
            preferences = desktopPrefs,
            networkToLocalManga = networkToLocal(),
            sourcePreferences = sourcePrefs,
        )
        models += model

        runBlocking { withTimeout(5_000) { firstEntered.await() } }
        model.retry(source.id)
        Await.until("fresh retry result arrived") {
            (model.state.value[source.id] as? GlobalSearchScreenModel.Result.Success)
                ?.manga?.map { it.ogTitle } == listOf("Fresh")
        }
        firstGate.complete(Unit)
        runBlocking { delay(50) }
        (model.state.value[source.id] as GlobalSearchScreenModel.Result.Success).manga.map { it.ogTitle } shouldBe listOf("Fresh")
    }

    @Test
    fun `switching to PinnedOnly cancels non-pinned Loading jobs and resets their entries so switching back to All searches them`() {
        desktopPrefs.pinnedSources().set(setOf("30"))
        sourcePrefs.globalSearchPinnedState().set(GlobalSearchSourceFilter.All)

        val unpinnedCalls = AtomicInteger(0)
        val unpinnedCancelled = CompletableDeferred<Unit>()
        val pinnedSource = catalogueSource(30L, "Pinned") {
            MangasPage(listOf(sManga("/p", "PinnedTitle")), false)
        }
        val doneUnpinned = catalogueSource(31L, "Done Unpinned") {
            MangasPage(listOf(sManga("/d", "DoneTitle")), false)
        }
        val slowUnpinned = catalogueSource(32L, "Slow Unpinned") {
            val attempt = unpinnedCalls.incrementAndGet()
            if (attempt == 1) {
                try {
                    delay(10_000)
                    MangasPage(emptyList(), false)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    unpinnedCancelled.complete(Unit)
                    throw e
                }
            } else {
                MangasPage(listOf(sManga("/s", "RecoveredTitle")), false)
            }
        }
        val sourceManager = mockk<SourceManager>(relaxed = true) {
            every { getAll() } returns listOf(pinnedSource, doneUnpinned, slowUnpinned)
        }
        val model = GlobalSearchScreenModel(
            query = "Alpha",
            sourceManager = sourceManager,
            preferences = desktopPrefs,
            networkToLocalManga = networkToLocal(),
            sourcePreferences = sourcePrefs,
        )
        models += model

        Await.until("pinned and fast unpinned finish while slow unpinned is loading") {
            model.state.value[30L] is GlobalSearchScreenModel.Result.Success &&
                model.state.value[31L] is GlobalSearchScreenModel.Result.Success &&
                model.state.value[32L] == GlobalSearchScreenModel.Result.Loading &&
                unpinnedCalls.get() == 1
        }

        model.setSourceFilter(GlobalSearchSourceFilter.PinnedOnly)
        runBlocking { withTimeout(5_000) { unpinnedCancelled.await() } }
        Await.until("canceled Loading entry is removed while completed unpinned result stays") {
            32L !in model.state.value && model.state.value[31L] is GlobalSearchScreenModel.Result.Success
        }

        model.setSourceFilter(GlobalSearchSourceFilter.All)
        Await.until("slow unpinned re-searched on switch back to All") {
            (model.state.value[32L] as? GlobalSearchScreenModel.Result.Success)
                ?.manga?.map { it.ogTitle } == listOf("RecoveredTitle")
        }
    }

    @Test
    fun `openWebsite guards concurrency, shows opening toast on cold start, and retries source after close`() {
        val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        appScopes += appScope
        val attempts = AtomicInteger(0)
        val blocked = httpSource(40L, "Blocked") {
            if (attempts.incrementAndGet() == 1) {
                throw HttpException(403)
            }
            MangasPage(listOf(sManga("/ok", "Unblocked")), false)
        }
        val browserOpened = CountDownLatch(1)
        val browserRelease = CountDownLatch(1)
        val windowCalls = AtomicInteger(0)
        val toasts = CopyOnWriteArrayList<String>()
        val collector = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        collector.launch { Toasts.flow.collect { toasts += it } }

        try {
            val model = GlobalSearchScreenModel(
                query = "Alpha",
                sourceManager = mockk(relaxed = true) { every { getAll() } returns listOf(blocked) },
                preferences = desktopPrefs,
                networkToLocalManga = networkToLocal(),
                sourcePreferences = sourcePrefs,
                appScope = appScope,
                isBrowserStarted = { false },
                openSiteWindow = { _, _ ->
                    windowCalls.incrementAndGet()
                    browserOpened.countDown()
                    browserRelease.await(5, TimeUnit.SECONDS)
                    true
                },
            )
            models += model
            Await.until("initial search errored") { model.state.value[40L] is GlobalSearchScreenModel.Result.Error }

            model.openWebsite(blocked)
            model.openWebsite(blocked)
            browserOpened.await(5, TimeUnit.SECONDS) shouldBe true
            windowCalls.get() shouldBe 1
            Await.until("opening toast emitted") { localized(DMR.strings.opening) in toasts }

            browserRelease.countDown()
            Await.until("source retried and recovered after browser closed") {
                (model.state.value[40L] as? GlobalSearchScreenModel.Result.Success)
                    ?.manga?.map { it.ogTitle } == listOf("Unblocked")
            }
        } finally {
            collector.cancel()
        }
    }

    @Test
    fun `openWebsite holds per-source guard until retry dispatch completes`() {
        val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        appScopes += appScope
        val attempts = AtomicInteger(0)
        val blocked = httpSource(41L, "BlockedRetry") {
            if (attempts.incrementAndGet() == 1) {
                throw HttpException(403)
            }
            MangasPage(listOf(sManga("/ok", "Recovered")), false)
        }
        val windowCalls = AtomicInteger(0)
        val firstClosed = CountDownLatch(1)
        val model = GlobalSearchScreenModel(
            query = "Alpha",
            sourceManager = mockk(relaxed = true) { every { getAll() } returns listOf(blocked) },
            preferences = desktopPrefs,
            networkToLocalManga = networkToLocal(),
            sourcePreferences = sourcePrefs,
            appScope = appScope,
            isBrowserStarted = { true },
            openSiteWindow = { _, _ ->
                if (windowCalls.incrementAndGet() == 1) {
                    firstClosed.countDown()
                }
                true
            },
        )
        models += model
        Await.until("initial search errored") { model.state.value[41L] is GlobalSearchScreenModel.Result.Error }

        val mainBlocked = CountDownLatch(1)
        val releaseMain = CountDownLatch(1)
        val blockerScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        blockerScope.launch {
            mainBlocked.countDown()
            releaseMain.await(5, TimeUnit.SECONDS)
        }
        try {
            mainBlocked.await(5, TimeUnit.SECONDS) shouldBe true
            model.openWebsite(blocked)
            firstClosed.await(5, TimeUnit.SECONDS) shouldBe true

            model.openWebsite(blocked)
            runBlocking { delay(50) }
            windowCalls.get() shouldBe 1

            releaseMain.countDown()
            Await.until("source retried after first job completed") {
                (model.state.value[41L] as? GlobalSearchScreenModel.Result.Success)
                    ?.manga?.map { it.ogTitle } == listOf("Recovered")
            }

            model.openWebsite(blocked)
            Await.until("second openWebsite allowed after completion") { windowCalls.get() == 2 }
        } finally {
            releaseMain.countDown()
            blockerScope.cancel()
        }
    }
}
