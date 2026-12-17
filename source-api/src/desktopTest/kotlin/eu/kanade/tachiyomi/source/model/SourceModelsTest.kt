package eu.kanade.tachiyomi.source.model

import android.net.Uri
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.online.HttpSource
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import rx.Observable
import kotlin.coroutines.Continuation

/**
 * The extension API's models as the app copies and merges them: a copy must keep every field the
 * source set (a lost field is lost data once saved), and the genre string is split the way the
 * Android app splits it.
 */
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class SourceModelsTest {

    private val memo = buildJsonObject { put("mihon.key", "value") }

    private fun fullManga() = SManga.create().apply {
        url = "/manga/1"
        title = "Title"
        artist = "Artist"
        author = "Author"
        description = "Description"
        genre = "Action, Drama"
        status = SManga.ONGOING
        thumbnail_url = "https://example.org/cover.jpg"
        update_strategy = UpdateStrategy.ONLY_FETCH_ONCE
        initialized = true
        memo = this@SourceModelsTest.memo
        banner = "https://example.org/banner.jpg"
        contentRating = SManga.ContentRating.Teen
        trackers = mapOf(
            SManga.Tracker.AniList to "12345",
            SManga.Tracker.MyAnimeList to "67890",
        )
        readingMode = SManga.ReadingMode.RightToLeft
    }

    private fun SManga.fields() = listOf(
        url,
        title,
        artist,
        author,
        description,
        genre,
        status,
        thumbnail_url,
        update_strategy,
        initialized,
        memo,
        banner,
        contentRating,
        trackers,
        readingMode,
    )

    @Test
    fun `a manga copy keeps every field and is independent of the original`() {
        val original = fullManga()
        val copy = original.copy()
        copy.fields() shouldBe original.fields()
        copy.title = "Changed"
        original.title shouldBe "Title"
    }

    @Test
    fun `the named copy changes only what it names and keeps the memo`() {
        val copy = fullManga().copy(title = "New", status = SManga.COMPLETED)
        copy.title shouldBe "New"
        copy.status shouldBe SManga.COMPLETED
        copy.author shouldBe "Author"
        copy.thumbnail_url shouldBe "https://example.org/cover.jpg"
        copy.memo shouldBe memo
        copy.initialized shouldBe true
        copy.banner shouldBe "https://example.org/banner.jpg"
        copy.contentRating shouldBe SManga.ContentRating.Teen
        copy.trackers shouldBe mapOf(
            SManga.Tracker.AniList to "12345",
            SManga.Tracker.MyAnimeList to "67890",
        )
        copy.readingMode shouldBe SManga.ReadingMode.RightToLeft

        val overridden = fullManga().copy(
            banner = "https://example.org/new-banner.jpg",
            contentRating = SManga.ContentRating.Mature,
            trackers = mapOf(SManga.Tracker.MangaUpdates to "999"),
            readingMode = SManga.ReadingMode.LongStrip,
        )
        overridden.title shouldBe "Title"
        overridden.banner shouldBe "https://example.org/new-banner.jpg"
        overridden.contentRating shouldBe SManga.ContentRating.Mature
        overridden.trackers shouldBe mapOf(SManga.Tracker.MangaUpdates to "999")
        overridden.readingMode shouldBe SManga.ReadingMode.LongStrip
    }

    @Test
    fun `genres are split on comma and space, trimmed, without blanks or repeats`() {
        fun genres(genre: String?) = SManga.create().apply {
            @Suppress("DEPRECATION")
            this.genre = genre
        }.genres
        genres("Action, Drama ,  Action, , Sci-Fi") shouldBe listOf("Action", "Drama", "Sci-Fi")
        genres("Action, Drama, Action") shouldBe listOf("Action", "Drama")
        genres("Comedy,Romance") shouldBe listOf("Comedy,Romance")
        genres(null) shouldBe emptyList()
        genres("  ") shouldBe emptyList()
    }

    @Test
    fun `a chapter copied from another takes all of its fields`() {
        val source = SChapter("Chapter 5", "/c/5", date_upload = 1234, chapter_number = 5f, scanlator = "Group").apply {
            memo = this@SourceModelsTest.memo
        }
        val target = SChapter.create().apply {
            url = "/old"
            name = "Old"
        }
        target.copyFrom(source)
        listOf(target.name, target.url, target.date_upload, target.chapter_number, target.scanlator, target.memo) shouldBe
            listOf("Chapter 5", "/c/5", 1234L, 5f, "Group", memo)
    }

    @Test
    fun `a new chapter has no number and no date until the source sets them`() {
        val chapter = SChapter("Name", "/c")
        chapter.chapter_number shouldBe -1f
        chapter.date_upload shouldBe 0L
        chapter.scanlator shouldBe null
        chapter.memo.isEmpty() shouldBe true
    }

    @Test
    fun `page progress is a percentage, and unknown when the size is unknown`() {
        val page = Page(index = 2, url = "/p/3")
        page.number shouldBe 3
        page.update(bytesRead = 50, contentLength = 200, done = false)
        page.progress shouldBe 25
        page.update(bytesRead = 200, contentLength = 200, done = true)
        page.progress shouldBe 100
        page.update(bytesRead = 10, contentLength = 0, done = false)
        page.progress shouldBe -1
        page.update(bytesRead = 10, contentLength = -1, done = false)
        page.progress shouldBe -1
        // Large files do not overflow
        page.update(bytesRead = 3_000_000_000L, contentLength = 6_000_000_000L, done = false)
        page.progress shouldBe 50
    }

    @Test
    fun `filter equality looks at name and state, and a filter list is never equal to another`() {
        class Box(state: Boolean) : Filter.CheckBox("Box", state)
        Box(true) shouldBe Box(true)
        (Box(true) == Box(false)) shouldBe false
        val list = FilterList(Box(true))
        // Deliberately never equal, so a screen always takes a new list as a change
        (list == list) shouldBe false
        FilterList().isEmpty() shouldBe true
    }

    private class FakeCatalogue(
        private val details: () -> SManga,
        private val chapters: () -> List<SChapter>,
    ) : CatalogueSource {
        override val id = 1L
        override val name = "Fake"
        override val lang = "en"
        override val supportsLatest = false

        @Deprecated("Use the suspend API instead")
        override fun fetchMangaDetails(manga: SManga): Observable<SManga> = Observable.fromCallable { details() }

        @Deprecated("Use the suspend API instead")
        override fun fetchChapterList(manga: SManga): Observable<List<SChapter>> = Observable.fromCallable { chapters() }
    }

    @Test
    fun `a manga update fetches only what is asked and keeps the rest as given`() = runBlocking<Unit> {
        val given = fullManga()
        val known = listOf(SChapter("Known", "/c/1"))
        val fetched = SManga("/manga/1", "Fetched")
        val source = FakeCatalogue({ fetched }, { listOf(SChapter("New", "/c/2")) })

        source.getMangaUpdate(given, known, fetchDetails = false, fetchChapters = true).let {
            it.manga() shouldBe given
            it.chapters().map { c -> c.name } shouldBe listOf("New")
        }
        source.getMangaUpdate(given, known, fetchDetails = true, fetchChapters = false).let {
            it.manga() shouldBe fetched
            it.chapters() shouldBe known
        }
    }

    @Test
    fun `a failed details fetch fails the update instead of returning stale details as new`() = runBlocking<Unit> {
        val source = FakeCatalogue({ error("details failed") }, { emptyList() })
        shouldThrow<IllegalStateException> {
            source.getMangaUpdate(fullManga(), emptyList(), fetchDetails = true, fetchChapters = true)
        }.message shouldBe "details failed"
    }

    @Test
    fun `tachiyomix 1_7 binary contract symbols and 1_6 compatibility methods exist`() {
        val thumbnailClass = Class.forName("eu.kanade.tachiyomi.source.model.SChapter\$Thumbnail")
        thumbnailClass.getConstructor(String::class.java, Double::class.javaPrimitiveType)
        thumbnailClass.getMethod("getUrl")
        thumbnailClass.getMethod("getAspectRatio")

        SChapter::class.java.getMethod("getThumbnail")
        SChapter::class.java.getMethod("setThumbnail", thumbnailClass)
        SChapter::class.java.getMethod("getScanlators")
        SChapter::class.java.getMethod("setScanlators", List::class.java)
        SChapter::class.java.getMethod("getHasMusic")
        SChapter::class.java.getMethod("setHasMusic", Boolean::class.javaPrimitiveType)

        Page::class.java.getMethod("getMusicKey")
        Page::class.java.getMethod("setMusicKey", String::class.java)
        Page::class.java.getConstructor(
            Int::class.javaPrimitiveType,
            String::class.java,
            String::class.java,
            Uri::class.java,
        )
        Page::class.java.getConstructor(
            String::class.java,
            String::class.java,
            String::class.java,
        )

        val contentRatingClass = Class.forName("eu.kanade.tachiyomi.source.model.SManga\$ContentRating")
        contentRatingClass.isEnum shouldBe true
        contentRatingClass.enumConstants.map { (it as Enum<*>).name } shouldBe listOf(
            "Everyone",
            "Teen",
            "Mature",
            "Adults",
        )

        val readingModeClass = Class.forName("eu.kanade.tachiyomi.source.model.SManga\$ReadingMode")
        readingModeClass.isEnum shouldBe true
        readingModeClass.enumConstants.map { (it as Enum<*>).name } shouldBe listOf(
            "RightToLeft",
            "LeftToRight",
            "LongStrip",
        )

        val trackerClass = Class.forName("eu.kanade.tachiyomi.source.model.SManga\$Tracker")
        trackerClass.isEnum shouldBe true
        trackerClass.enumConstants.map { (it as Enum<*>).name } shouldBe listOf(
            "AniList",
            "Bangumi",
            "Comick",
            "Hikka",
            "Kitsu",
            "MangaBaka",
            "MangaUpdates",
            "MyAnimeList",
            "Shikimori",
            "AnimePlanet",
            "NovelUpdates",
        )

        SManga::class.java.getMethod("getGenres")
        SManga::class.java.getMethod("setGenres", List::class.java)
        SManga::class.java.getMethod("getBanner")
        SManga::class.java.getMethod("setBanner", String::class.java)
        SManga::class.java.getMethod("getContentRating")
        SManga::class.java.getMethod("setContentRating", contentRatingClass)
        SManga::class.java.getMethod("getReadingMode")
        SManga::class.java.getMethod("setReadingMode", readingModeClass)
        SManga::class.java.getMethod("getTrackers")
        SManga::class.java.getMethod("setTrackers", Map::class.java)

        HttpSource::class.java.declaredMethods.single {
            it.name == "musicRequest" &&
                it.parameterTypes.toList() == listOf(Page::class.java, Continuation::class.java)
        }

        SMangaUpdate::class.java.getConstructor(
            Function1::class.java,
            Function1::class.java,
            Function1::class.java,
        )
        SMangaUpdate::class.java.getConstructor(SManga::class.java, List::class.java)
        SMangaUpdate::class.java.declaredMethods.single {
            it.name == "getManga" && it.parameterCount == 0 && it.returnType == SManga::class.java
        }
        SMangaUpdate::class.java.declaredMethods.single {
            it.name == "getChapters" && it.parameterCount == 0 && it.returnType == List::class.java
        }
    }

    @Test
    @Suppress("DEPRECATION")
    fun `scanlators and deprecated scanlator stay synchronized`() {
        val chapter = SChapter.create().apply {
            url = "/c/1"
            name = "Chapter 1"
        }
        chapter.scanlators shouldBe emptyList()
        chapter.scanlator shouldBe null

        chapter.scanlators = listOf("Group A", "Group B")
        chapter.scanlator shouldBe "Group A, Group B"

        chapter.scanlator = "  Solo  "
        chapter.scanlators shouldBe listOf("Solo")
        chapter.scanlator shouldBe "Solo"

        chapter.scanlator = "   "
        chapter.scanlators shouldBe emptyList()
        chapter.scanlator shouldBe null

        chapter.scanlator = null
        chapter.scanlators shouldBe emptyList()

        chapter.scanlators = listOf("", " Group A ", "  ")
        chapter.scanlator shouldBe "Group A"

        chapter.scanlators = listOf(" ", "")
        chapter.scanlator shouldBe null
    }

    @Test
    fun `chapter thumbnail and multi-entry scanlators survive copyFrom`() {
        val source = SChapter.create().apply {
            url = "/c/2"
            name = "Chapter 2"
            scanlators = listOf("Team One", "Team Two")
            thumbnail = SChapter.Thumbnail("https://example.org/thumb.jpg", 1.5)
        }
        source.thumbnail!!.aspectRatio shouldBe 1.5
        SChapter.Thumbnail("https://example.org/default.jpg").aspectRatio shouldBe 1.0

        val target = SChapter.create().apply {
            url = "/old"
            name = "Old"
        }
        target.copyFrom(source)
        target.scanlators shouldBe listOf("Team One", "Team Two")
        target.thumbnail!!.url shouldBe "https://example.org/thumb.jpg"
        target.thumbnail!!.aspectRatio shouldBe 1.5
    }

    @Test
    @Suppress("DEPRECATION")
    fun `genres preserve commas and sync with deprecated genre`() {
        val manga = SManga.create().apply {
            url = "/m/1"
            title = "Series"
            genres = listOf("Action, Adventure", "Sci-Fi")
        }
        manga.genres shouldBe listOf("Action, Adventure", "Sci-Fi")
        manga.genre shouldBe "Action, Adventure, Sci-Fi"

        val copied = manga.copy()
        copied.genres shouldBe listOf("Action, Adventure", "Sci-Fi")

        val namedCopy = manga.copy(title = "Renamed")
        namedCopy.genres shouldBe listOf("Action, Adventure", "Sci-Fi")

        manga.genres = emptyList()
        manga.genre shouldBe null
        manga.normalizedGenres() shouldBe null

        manga.genres = listOf("  ", " Action ", "Action", "Drama")
        manga.normalizedGenres() shouldBe listOf("Action", "Drama")

        manga.genres = listOf(" ", "")
        manga.normalizedGenres() shouldBe null
    }

    @Test
    fun `callback SMangaUpdate invokes callbacks lazily and legacy 2-arg constructor works via reflection`() = runBlocking<Unit> {
        var mangaCalls = 0
        var chaptersCalls = 0
        var relatedCalls = 0
        val remoteManga = SManga("/m/1", "Remote")
        val remoteChapters = listOf(SChapter("Ch 1", "/c/1"))
        val remoteRelated = listOf(SManga("/m/2", "Related"))

        val callbackUpdate = SMangaUpdate(
            manga = {
                mangaCalls++
                remoteManga
            },
            chapters = {
                chaptersCalls++
                remoteChapters
            },
            related = {
                relatedCalls++
                remoteRelated
            },
        )

        mangaCalls shouldBe 0
        chaptersCalls shouldBe 0
        relatedCalls shouldBe 0

        callbackUpdate.manga() shouldBe remoteManga
        mangaCalls shouldBe 1
        chaptersCalls shouldBe 0

        callbackUpdate.chapters() shouldBe remoteChapters
        chaptersCalls shouldBe 1

        callbackUpdate.related?.invoke() shouldBe remoteRelated
        relatedCalls shouldBe 1

        // Callback-built SMangaUpdate rejects legacy 1.6 getters
        val legacyGetManga = SMangaUpdate::class.java.declaredMethods.single {
            it.name == "getManga" && it.parameterCount == 0 && it.returnType == SManga::class.java
        }
        val legacyGetChapters = SMangaUpdate::class.java.declaredMethods.single {
            it.name == "getChapters" && it.parameterCount == 0 && it.returnType == List::class.java
        }
        shouldThrow<java.lang.reflect.InvocationTargetException> {
            legacyGetManga.invoke(callbackUpdate)
        }.cause!!.let { it::class shouldBe IllegalStateException::class }
        shouldThrow<java.lang.reflect.InvocationTargetException> {
            legacyGetChapters.invoke(callbackUpdate)
        }.cause!!.let { it::class shouldBe IllegalStateException::class }

        // Legacy 2-arg constructor works for both legacy getters and suspend callbacks
        val legacyCtor = SMangaUpdate::class.java.getConstructor(SManga::class.java, List::class.java)
        val legacyUpdate = legacyCtor.newInstance(remoteManga, remoteChapters)
        legacyGetManga.invoke(legacyUpdate) shouldBe remoteManga
        legacyGetChapters.invoke(legacyUpdate) shouldBe remoteChapters
        legacyUpdate.manga() shouldBe remoteManga
        legacyUpdate.chapters() shouldBe remoteChapters
        legacyUpdate.related shouldBe null
    }

    @Test
    fun `tachiyomix 1_7 model defaults are initialized safely`() {
        val page = Page(0)
        page.musicKey shouldBe null

        val chapter = SChapter.create()
        chapter.hasMusic shouldBe false

        val manga = SManga.create()
        manga.banner shouldBe null
        manga.contentRating shouldBe null
        manga.readingMode shouldBe null
        manga.trackers.isEmpty() shouldBe true
    }

    @Test
    fun `chapter hasMusic survives copyFrom`() {
        val withMusic = SChapter.create().apply {
            url = "/c/music"
            name = "Music Chapter"
            hasMusic = true
        }
        val silent = SChapter.create().apply {
            url = "/c/silent"
            name = "Silent Chapter"
            hasMusic = false
        }

        val target = SChapter.create().apply {
            url = "/c/old"
            name = "Old"
        }
        target.copyFrom(withMusic)
        target.hasMusic shouldBe true

        target.copyFrom(silent)
        target.hasMusic shouldBe false
    }

    @Test
    fun `page secondary constructor sets url, imageUrl, and musicKey with legacy defaults`() {
        val emptyPage = Page()
        emptyPage.index shouldBe 0
        emptyPage.number shouldBe 1
        emptyPage.url shouldBe ""
        emptyPage.imageUrl shouldBe null
        emptyPage.uri shouldBe null
        emptyPage.musicKey shouldBe null

        val page = Page(
            url = "/page/1",
            imageUrl = "https://example.org/1.jpg",
            musicKey = "bgm-track-1",
        )
        page.index shouldBe 0
        page.number shouldBe 1
        page.url shouldBe "/page/1"
        page.imageUrl shouldBe "https://example.org/1.jpg"
        page.uri shouldBe null
        page.musicKey shouldBe "bgm-track-1"

        val positional = Page("/page/2", "https://example.org/2.jpg", "bgm-track-2")
        positional.index shouldBe 0
        positional.url shouldBe "/page/2"
        positional.imageUrl shouldBe "https://example.org/2.jpg"
        positional.uri shouldBe null
        positional.musicKey shouldBe "bgm-track-2"
    }
}
