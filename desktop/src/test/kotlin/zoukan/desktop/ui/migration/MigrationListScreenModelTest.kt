package zoukan.desktop.ui.migration

import cafe.adriel.voyager.core.model.ScreenModel
import cafe.adriel.voyager.core.model.screenModelScope
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import io.kotest.matchers.collections.shouldContainExactly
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
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import mihon.domain.migration.models.MigrationFlag
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import org.junit.jupiter.api.io.TempDir
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.model.StubSource
import tachiyomi.domain.source.service.SourceManager
import zoukan.desktop.backup.SafetySnapshot
import zoukan.desktop.backup.SnapshotFailedPrompt
import zoukan.desktop.domain.RefreshManga
import zoukan.desktop.migration.MigrateManga
import zoukan.desktop.testing.Await
import zoukan.desktop.testing.FreshInjekt
import zoukan.desktop.testkit.TestPreferenceStore
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

class MigrationListScreenModelTest {
    @JvmField
    @RegisterExtension
    val injekt = FreshInjekt()

    @TempDir
    lateinit var temp: File

    private val mainDispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private lateinit var sourcePrefs: SourcePreferences

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        sourcePrefs = SourcePreferences(TestPreferenceStore())
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
        mainDispatcher.close()
    }

    private fun disposeAndJoin(model: ScreenModel) {
        model.onDispose()
        runBlocking {
            withTimeout(5_000) {
                val job = model.screenModelScope.coroutineContext[Job]!!
                job.cancelChildren()
                job.children.toList().joinAll()
            }
        }
    }

    private fun manga(id: Long, source: Long, title: String, url: String = "/$id") =
        Manga.create().copy(id = id, source = source, ogTitle = title, url = url, initialized = true, ogThumbnailUrl = "https://example.invalid/$id.jpg")

    private fun chapter(id: Long, mangaId: Long, number: Double = 1.0) =
        Chapter.create().copy(id = id, mangaId = mangaId, name = "Ch $number", url = "/c/$id", chapterNumber = number)

    private fun sManga(url: String, title: String) = SManga.create().apply {
        this.url = url
        this.title = title
    }

    private fun fastSource(id: Long, name: String, resultsByTitle: Map<String, SManga>): CatalogueSource =
        object : CatalogueSource {
            override val id = id
            override val name = name
            override val lang = "en"
            override val supportsLatest = false
            override fun getFilterList() = FilterList()
            override suspend fun getPopularManga(page: Int) = MangasPage(emptyList(), false)
            override suspend fun getLatestUpdates(page: Int) = MangasPage(emptyList(), false)
            override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
                val match = resultsByTitle[query]
                return MangasPage(listOfNotNull(match), false)
            }
            override suspend fun getMangaUpdate(manga: SManga, chapters: List<SChapter>, fetchDetails: Boolean, fetchChapters: Boolean) =
                SMangaUpdate(manga, chapters)
            override suspend fun getPageList(chapter: SChapter) = emptyList<eu.kanade.tachiyomi.source.model.Page>()
        }

    private fun createModel(
        mangaIds: List<Long>,
        sources: List<CatalogueSource>,
        localManga: Map<Long, Manga>,
        targetsByUrl: Map<Pair<Long, String>, Manga>,
        chaptersByMangaId: Map<Long, List<Chapter>>,
        migrateManga: MigrateManga,
        sourceTimeoutMillis: Long = 60_000L,
    ): MigrationListScreenModel {
        sourcePrefs.migrationSources().set(sources.map { it.id })
        val sourceMap = sources.associateBy { it.id }
        val sourceManager = mockk<SourceManager> {
            every { get(any<Long>()) } answers { sourceMap[firstArg()] }
            every { getOrStub(any()) } answers { sourceMap[firstArg()] ?: StubSource(firstArg(), "en", "Source ${firstArg<Long>()}") }
        }
        val getManga = mockk<GetManga> {
            coEvery { await(any()) } answers {
                val id = firstArg<Long>()
                localManga[id] ?: targetsByUrl.values.firstOrNull { it.id == id }
            }
        }
        val networkToLocal = mockk<NetworkToLocalManga> {
            coEvery { this@mockk.invoke(any<Manga>(), any()) } answers {
                val m = firstArg<Manga>()
                targetsByUrl[m.source to m.url] ?: m
            }
        }
        val getChapters = mockk<GetChaptersByMangaId> {
            coEvery { await(any()) } answers { chaptersByMangaId[firstArg()].orEmpty() }
        }
        val refreshManga = mockk<RefreshManga> {
            coEvery { this@mockk.invoke(any(), any(), any(), any(), any(), any()) } answers {
                RefreshManga.Result(firstArg(), emptyList())
            }
        }
        val snapshot = SafetySnapshot(
            folder = { File(temp, "safety") },
            write = { it.writeBytes(byteArrayOf(1)) },
        )
        return MigrationListScreenModel(
            mangaIds = mangaIds,
            extraSearchQuery = null,
            runManually = false,
            preferences = sourcePrefs,
            sourceManager = sourceManager,
            getManga = getManga,
            networkToLocalManga = networkToLocal,
            getChaptersByMangaId = getChapters,
            refreshManga = refreshManga,
            migrateManga = migrateManga,
            safetySnapshot = snapshot,
            snapshotPrompt = SnapshotFailedPrompt { false },
            sourceTimeoutMillis = sourceTimeoutMillis,
        )
    }

    @Test
    fun `migrateAll emits Effect Done before Effect Close when all items succeed`() {
        val m1 = manga(1L, 10L, "Alpha")
        val m2 = manga(2L, 10L, "Bravo")
        val t1 = manga(101L, 20L, "Alpha", "/t/1")
        val t2 = manga(102L, 20L, "Bravo", "/t/2")
        val target = fastSource(
            20L,
            "Target",
            mapOf(
                "Alpha" to sManga("/t/1", "Alpha"),
                "Bravo" to sManga("/t/2", "Bravo"),
            ),
        )
        val migrateManga = mockk<MigrateManga> {
            every { flags() } returns mockk { every { get() } returns MigrationFlag.entries.toSet() }
            coEvery { this@mockk.invoke(any(), any(), any(), any()) } returns Unit
        }
        val model = createModel(
            mangaIds = listOf(1L, 2L),
            sources = listOf(target),
            localManga = mapOf(1L to m1, 2L to m2),
            targetsByUrl = mapOf((20L to "/t/1") to t1, (20L to "/t/2") to t2),
            chaptersByMangaId = mapOf(
                1L to listOf(chapter(11L, 1L)),
                2L to listOf(chapter(12L, 2L)),
                101L to listOf(chapter(111L, 101L)),
                102L to listOf(chapter(112L, 102L)),
            ),
            migrateManga = migrateManga,
        )
        val collectorScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val effects = CopyOnWriteArrayList<MigrationListScreenModel.Effect>()
        collectorScope.launch { model.effects.collect { effects += it } }
        try {
            Await.until("search finishes") { model.state.value.migrationComplete }
            model.migrateAll(replace = true)

            Await.until("migration finishes with Done and Close") { effects.size >= 2 }
            effects shouldContainExactly listOf(
                MigrationListScreenModel.Effect.Done(copy = false, migrated = 2, failed = 0),
                MigrationListScreenModel.Effect.Close,
            )
            model.state.value.items shouldBe emptyList()
        } finally {
            collectorScope.cancel()
            disposeAndJoin(model)
        }
    }

    @Test
    fun `migrateAll retains failed rows and does not close the screen`() {
        val m1 = manga(1L, 10L, "Alpha")
        val m2 = manga(2L, 10L, "Bravo")
        val t1 = manga(101L, 20L, "Alpha", "/t/1")
        val t2 = manga(102L, 20L, "Bravo", "/t/2")
        val target = fastSource(
            20L,
            "Target",
            mapOf(
                "Alpha" to sManga("/t/1", "Alpha"),
                "Bravo" to sManga("/t/2", "Bravo"),
            ),
        )
        val migrateManga = mockk<MigrateManga> {
            every { flags() } returns mockk { every { get() } returns MigrationFlag.entries.toSet() }
            coEvery { this@mockk.invoke(match { it.id == 1L }, any(), any(), any()) } returns Unit
            coEvery { this@mockk.invoke(match { it.id == 2L }, any(), any(), any()) } throws IllegalStateException("disk full")
        }
        val model = createModel(
            mangaIds = listOf(1L, 2L),
            sources = listOf(target),
            localManga = mapOf(1L to m1, 2L to m2),
            targetsByUrl = mapOf((20L to "/t/1") to t1, (20L to "/t/2") to t2),
            chaptersByMangaId = mapOf(
                1L to listOf(chapter(11L, 1L)),
                2L to listOf(chapter(12L, 2L)),
                101L to listOf(chapter(111L, 101L)),
                102L to listOf(chapter(112L, 102L)),
            ),
            migrateManga = migrateManga,
        )
        val collectorScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val effects = CopyOnWriteArrayList<MigrationListScreenModel.Effect>()
        collectorScope.launch { model.effects.collect { effects += it } }
        try {
            Await.until("search finishes") { model.state.value.migrationComplete }
            model.migrateAll(replace = true)

            Await.until("migration summary emitted") { effects.isNotEmpty() && model.state.value.dialog == null }
            effects shouldContainExactly listOf(
                MigrationListScreenModel.Effect.Done(copy = false, migrated = 1, failed = 1),
            )
            model.state.value.items.map { it.manga.id } shouldBe listOf(2L)
        } finally {
            collectorScope.cancel()
            disposeAndJoin(model)
        }
    }

    @Test
    fun `migrateAll retains unmatched rows and does not close the screen`() {
        val m1 = manga(1L, 10L, "Alpha")
        val m2 = manga(2L, 10L, "Unmatched")
        val t1 = manga(101L, 20L, "Alpha", "/t/1")
        val target = fastSource(
            20L,
            "Target",
            mapOf("Alpha" to sManga("/t/1", "Alpha")),
        )
        val migrateManga = mockk<MigrateManga> {
            every { flags() } returns mockk { every { get() } returns MigrationFlag.entries.toSet() }
            coEvery { this@mockk.invoke(any(), any(), any(), any()) } returns Unit
        }
        val model = createModel(
            mangaIds = listOf(1L, 2L),
            sources = listOf(target),
            localManga = mapOf(1L to m1, 2L to m2),
            targetsByUrl = mapOf((20L to "/t/1") to t1),
            chaptersByMangaId = mapOf(
                1L to listOf(chapter(11L, 1L)),
                2L to listOf(chapter(12L, 2L)),
                101L to listOf(chapter(111L, 101L)),
            ),
            migrateManga = migrateManga,
        )
        val collectorScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val effects = CopyOnWriteArrayList<MigrationListScreenModel.Effect>()
        collectorScope.launch { model.effects.collect { effects += it } }
        try {
            Await.until("search finishes") { model.state.value.migrationComplete }
            model.migrateAll(replace = false)

            Await.until("copy summary emitted") { effects.isNotEmpty() && model.state.value.dialog == null }
            effects shouldContainExactly listOf(
                MigrationListScreenModel.Effect.Done(copy = true, migrated = 1, failed = 0),
            )
            model.state.value.items.map { it.manga.id } shouldBe listOf(2L)
        } finally {
            collectorScope.cancel()
            disposeAndJoin(model)
        }
    }

    @Test
    fun `cancelling migration partway emits Effect Done without Effect Close`() {
        val m1 = manga(1L, 10L, "Alpha")
        val m2 = manga(2L, 10L, "Bravo")
        val t1 = manga(101L, 20L, "Alpha", "/t/1")
        val t2 = manga(102L, 20L, "Bravo", "/t/2")
        val target = fastSource(
            20L,
            "Target",
            mapOf(
                "Alpha" to sManga("/t/1", "Alpha"),
                "Bravo" to sManga("/t/2", "Bravo"),
            ),
        )
        val secondStarted = CompletableDeferred<Unit>()
        val secondGate = CompletableDeferred<Unit>()
        val migrateManga = mockk<MigrateManga> {
            every { flags() } returns mockk { every { get() } returns MigrationFlag.entries.toSet() }
            coEvery { this@mockk.invoke(match { it.id == 1L }, any(), any(), any()) } returns Unit
            coEvery { this@mockk.invoke(match { it.id == 2L }, any(), any(), any()) } coAnswers {
                secondStarted.complete(Unit)
                secondGate.await()
            }
        }
        val model = createModel(
            mangaIds = listOf(1L, 2L),
            sources = listOf(target),
            localManga = mapOf(1L to m1, 2L to m2),
            targetsByUrl = mapOf((20L to "/t/1") to t1, (20L to "/t/2") to t2),
            chaptersByMangaId = mapOf(
                1L to listOf(chapter(11L, 1L)),
                2L to listOf(chapter(12L, 2L)),
                101L to listOf(chapter(111L, 101L)),
                102L to listOf(chapter(112L, 102L)),
            ),
            migrateManga = migrateManga,
        )
        val collectorScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val effects = CopyOnWriteArrayList<MigrationListScreenModel.Effect>()
        collectorScope.launch { model.effects.collect { effects += it } }
        try {
            Await.until("search finishes") { model.state.value.migrationComplete }
            model.migrateAll(replace = true)

            runBlocking { withTimeout(5_000) { secondStarted.await() } }
            model.cancelMigrate()

            Await.until("cancelled migration summary emitted") { effects.isNotEmpty() && model.state.value.dialog == null }
            effects shouldContainExactly listOf(
                MigrationListScreenModel.Effect.Done(copy = false, migrated = 1, failed = 0),
            )
            model.state.value.items.map { it.manga.id } shouldBe listOf(2L)
        } finally {
            secondGate.complete(Unit)
            collectorScope.cancel()
            disposeAndJoin(model)
        }
    }

    @Test
    fun `a hung source times out and does not stall priority or chapter-prioritized searches`() {
        val m1 = manga(1L, 10L, "Alpha")
        val t1 = manga(101L, 21L, "Alpha", "/t/1")
        val hung = object : CatalogueSource {
            override val id = 20L
            override val name = "Hung"
            override val lang = "en"
            override val supportsLatest = false
            override fun getFilterList() = FilterList()
            override suspend fun getPopularManga(page: Int) = MangasPage(emptyList(), false)
            override suspend fun getLatestUpdates(page: Int) = MangasPage(emptyList(), false)
            override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
                delay(10_000)
                return MangasPage(emptyList(), false)
            }
            override suspend fun getMangaUpdate(manga: SManga, chapters: List<SChapter>, fetchDetails: Boolean, fetchChapters: Boolean) =
                SMangaUpdate(manga, chapters)
            override suspend fun getPageList(chapter: SChapter) = emptyList<eu.kanade.tachiyomi.source.model.Page>()
        }
        val fast = fastSource(
            21L,
            "Fast",
            mapOf("Alpha" to sManga("/t/1", "Alpha")),
        )

        listOf(false, true).forEach { prioritizeByChapters ->
            sourcePrefs.migrationPrioritizeByChapters().set(prioritizeByChapters)
            val model = createModel(
                mangaIds = listOf(1L),
                sources = listOf(hung, fast),
                localManga = mapOf(1L to m1),
                targetsByUrl = mapOf((21L to "/t/1") to t1),
                chaptersByMangaId = mapOf(
                    1L to listOf(chapter(11L, 1L, 1.0)),
                    101L to listOf(chapter(111L, 101L, 5.0)),
                ),
                migrateManga = mockk(relaxed = true),
                sourceTimeoutMillis = 50L,
            )
            try {
                Await.until("hung source times out and fast source succeeds (prioritize=$prioritizeByChapters)", 5_000) {
                    model.state.value.items.singleOrNull()?.result is MigrationListScreenModel.SearchResult.Success
                }
                val success = model.state.value.items.single().result.shouldBeInstanceOf<MigrationListScreenModel.SearchResult.Success>()
                success.manga.id shouldBe 101L
            } finally {
                disposeAndJoin(model)
            }
        }
    }
}
