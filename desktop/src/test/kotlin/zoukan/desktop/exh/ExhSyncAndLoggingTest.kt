package zoukan.desktop.exh

import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.all.MangaDex
import exh.log.maybeInjectEHLogger
import exh.md.utils.MdUtil
import exh.metadata.metadata.MangaDexSearchMetadata
import exh.metadata.metadata.RaisedSearchMetadata
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.runBlocking
import mihon.domain.source.interactor.UpdateMangaFromRemote
import mihon.domain.source.models.RemoteMangaUpdate
import okhttp3.OkHttpClient
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.Preference
import tachiyomi.domain.manga.interactor.GetCustomMangaInfo
import tachiyomi.domain.manga.interactor.GetFavorites
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.InsertFlatMetadata
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.domain.track.interactor.InsertTrack
import uy.kohesive.injekt.api.addSingleton
import zoukan.desktop.backup.RestoreGate

class MangaDexSyncTest {

    private val getManga = mockk<GetManga>()
    private val networkToLocalManga = mockk<NetworkToLocalManga>()
    private val updateManga = mockk<UpdateManga>()
    private val updateMangaFromRemote = mockk<UpdateMangaFromRemote>()
    private val insertFlatMetadata = mockk<InsertFlatMetadata>()
    private val mangaDex = mockk<MangaDex>()

    @AfterEach
    fun tearDown() {
        unmockkObject(MdUtil.Companion)
    }

    private fun sync(): MangaDexSync {
        val statuses = mockk<Preference<Set<String>>> {
            every { get() } returns setOf("1")
        }
        val sourcePreferences = mockk<SourcePreferences> {
            every { mangadexSyncToLibraryIndexes() } returns statuses
        }
        mockkObject(MdUtil.Companion)
        every { MdUtil.getEnabledMangaDex(any(), any()) } returns mangaDex
        val follows = listOf(1, 2).map { n ->
            SManga.create().apply {
                url = "/title/$n"
                title = "Follow $n"
            } to MangaDexSearchMetadata().apply { followStatus = 1 }
        }
        every { mangaDex.id } returns 7L
        coEvery { mangaDex.fetchAllFollows() } returns follows
        // Entries the library already has but has not favorited: the sync favorites them. (A new
        // entry needs Injekt for Manga.create, which a unit test does not set up.)
        val local = mockk<Manga>(relaxed = true) {
            every { id } returns 5L
            every { favorite } returns false
        }
        coEvery { getManga.await(any<String>(), any()) } returns local
        coEvery { updateManga.awaitUpdateFavorite(any(), any()) } returns true
        coEvery { networkToLocalManga(any<Manga>()) } returns local
        coEvery { updateMangaFromRemote.invoke(manga = any(), manualFetch = any()) } returns
            Result.success(RemoteMangaUpdate(local, emptyList()))
        coEvery { insertFlatMetadata.await(any<RaisedSearchMetadata>()) } returns Unit
        return MangaDexSync(
            sourcePreferences = sourcePreferences,
            sourceManager = mockk<SourceManager>(),
            trackerManager = mockk<TrackerManager>(),
            getManga = getManga,
            getFavorites = mockk<GetFavorites>(),
            networkToLocalManga = networkToLocalManga,
            updateManga = updateManga,
            updateMangaFromRemote = updateMangaFromRemote,
            insertFlatMetadata = insertFlatMetadata,
            getTracks = mockk<GetTracks>(),
            insertTrack = mockk<InsertTrack>(),
        )
    }

    @Test
    fun `a follow whose refresh fails is reported and not counted as added`() = runBlocking<Unit> {
        val sync = sync()
        val first = mockk<Manga>(relaxed = true) {
            every { id } returns 5L
            every { favorite } returns true
        }
        val second = mockk<Manga>(relaxed = true) {
            every { id } returns 6L
            every { favorite } returns true
        }
        coEvery { getManga.await("/title/1", any()) } returns first
        coEvery { getManga.await("/title/2", any()) } returns second
        // The follows are refreshed in order: the first fails, the second works
        coEvery {
            updateMangaFromRemote.invoke(any<Manga>(), any(), any(), any(), any(), any())
        } returnsMany listOf(
            Result.failure(java.io.IOException("offline")),
            Result.success(RemoteMangaUpdate(second, emptyList())),
        )

        sync.syncFollows() shouldBe MangaDexSync.FollowSyncResult(added = 1, failed = listOf("Follow 1"))
    }

    @Test
    fun `a pending restore stops the follow sync before it writes`() = runBlocking<Unit> {
        val sync = sync()
        RestoreGate.pending.incrementAndGet()
        try {
            runCatching { sync.syncFollows() }
        } finally {
            RestoreGate.pending.decrementAndGet()
        }

        // The sync did get as far as the follows, so the checks below are about the restore
        coVerify(exactly = 1) { mangaDex.fetchAllFollows() }
        coVerify(exactly = 0) { networkToLocalManga(any<Manga>()) }
        coVerify(exactly = 0) { updateManga.awaitUpdateFavorite(any(), any()) }
        coVerify(exactly = 0) { updateMangaFromRemote.invoke(manga = any(), manualFetch = any()) }
        coVerify(exactly = 0) { insertFlatMetadata.await(any<RaisedSearchMetadata>()) }
    }

    @Test
    fun `follow sync sets thumbnail on new entries and backfills blank covers on existing entries`() = runBlocking<Unit> {
        val previousInjekt = uy.kohesive.injekt.Injekt
        uy.kohesive.injekt.Injekt = uy.kohesive.injekt.api.InjektScope(
            uy.kohesive.injekt.registry.default.DefaultRegistrar(),
        ).apply {
            addSingleton(mockk<GetCustomMangaInfo> { every { this@mockk.get(any()) } returns null })
        }
        try {
            val sync = sync()
            val remoteNew = SManga.create().apply {
                url = "/title/1"
                title = "Follow 1"
                thumbnail_url = "https://uploads.mangadex.org/covers/new.jpg"
            }
            val remoteExisting = SManga.create().apply {
                url = "/title/2"
                title = "Follow 2"
                thumbnail_url = "https://uploads.mangadex.org/covers/existing.jpg"
            }
            val meta1 = MangaDexSearchMetadata().apply { followStatus = 1 }
            val meta2 = MangaDexSearchMetadata().apply { followStatus = 1 }
            every { mangaDex.id } returns 60L
            coEvery { mangaDex.fetchAllFollows() } returns listOf(remoteNew to meta1, remoteExisting to meta2)
            coEvery { getManga.await("/title/1", 60L) } returns null
            val created = Manga.create().copy(
                id = 10L,
                source = 60L,
                url = "/title/1",
                ogTitle = "Follow 1",
                ogThumbnailUrl = remoteNew.thumbnail_url,
                favorite = true,
            )
            coEvery { networkToLocalManga(any<Manga>()) } returns created
            val existingBlankCover = Manga.create().copy(
                id = 11L,
                source = 60L,
                url = "/title/2",
                ogTitle = "Follow 2",
                ogThumbnailUrl = "",
                favorite = true,
            )
            coEvery { getManga.await("/title/2", 60L) } returns existingBlankCover
            coEvery { updateManga.await(any()) } returns true
            coEvery {
                updateMangaFromRemote.invoke(any<Manga>(), any(), any(), any(), any(), any())
            } returns Result.success(RemoteMangaUpdate(created, emptyList()))
            coEvery { insertFlatMetadata.await(any<RaisedSearchMetadata>()) } returns Unit

            sync.syncFollows() shouldBe MangaDexSync.FollowSyncResult(added = 2, failed = emptyList())

            coVerify {
                networkToLocalManga(match<Manga> { it.url == "/title/1" && it.ogThumbnailUrl == remoteNew.thumbnail_url })
                updateMangaFromRemote.invoke(created, any(), any(), true, any(), any())
                updateManga.await(
                    match {
                        it.id == 11L &&
                            it.thumbnailUrl == remoteExisting.thumbnail_url &&
                            it.coverLastModified != null
                    },
                )
                updateMangaFromRemote.invoke(
                    existingBlankCover.copy(ogThumbnailUrl = remoteExisting.thumbnail_url),
                    any(),
                    any(),
                    true,
                    any(),
                    any(),
                )
            }
        } finally {
            uy.kohesive.injekt.Injekt = previousInjekt
        }
    }
}

class EhNetworkLoggingTest {
    @Test
    fun `the E-Hentai client adds no logging interceptor, so cookies and bodies never reach the log`() {
        val builder = OkHttpClient.Builder().maybeInjectEHLogger()
        builder.interceptors().shouldBeEmpty()
        builder.networkInterceptors().shouldBeEmpty()
    }
}
