@file:Suppress("PropertyName")

package eu.kanade.tachiyomi.source.model

import kotlinx.serialization.json.JsonObject
import java.io.Serializable

interface SManga : Serializable {

    var url: String

    var title: String

    var thumbnail_url: String?

    var artist: String?

    var author: String?

    var status: Int

    var description: String?

    @Deprecated("Provide SManga.genres instead")
    var genre: String?

    /**
     * Genres of the manga.
     *
     * @since tachiyomix 1.7
     */
    var genres: List<String>

    var update_strategy: UpdateStrategy

    var initialized: Boolean

    /**
     * Extra metadata associated with the manga.
     *
     * The JSON object is not visible to users and intended for internal or source-specific
     * purposes. Apps may define their own namespaced keys (e.g., `"mihon.*"`) for sources to populate.
     *
     * This allows apps to attach and ask for custom information without affecting the visible
     * manga data.
     *
     * @since tachiyomix 1.6
     */
    var memo: JsonObject

    /**
     * URL of the manga's banner image.
     *
     * Typically, a wide image shown in headers or detailed views.
     * May be `null` if the source does not provide one.
     *
     * @since tachiyomix 1.7
     */
    var banner: String?

    /**
     * Age-based content rating of the manga.
     *
     * `null` if unknown.
     *
     * @since tachiyomix 1.7
     */
    var contentRating: ContentRating?

    /**
     * Ids of the manga on trackers, keyed by tracker.
     *
     * Lets the app link the manga to its tracker entries directly, instead of asking the user to
     * search for them. Each value must be a unique identifier of the manga on the tracker, as used
     * primarily by its API, or otherwise on its site.
     *
     * Only include trackers the source knows the id for. Defaults to an empty map.
     *
     * @see Tracker
     * @since tachiyomix 1.7
     */
    var trackers: Map<Tracker, String>

    /**
     * Preferred reading mode provided by the source, or the majority from the source.
     *
     * Leave it `null` if the source provides entries of various modes and doesn't provide explicit data.
     *
     * @since tachiyomix 1.7
     */
    var readingMode: ReadingMode?

    // SY -->
    val originalTitle: String
    val originalAuthor: String?
    val originalArtist: String?
    val originalThumbnailUrl: String?
    val originalDescription: String?
    val originalGenre: String?
    val originalStatus: Int
    // SY <--

    @Suppress("DEPRECATION")
    fun copy() = create().also {
        it.url = url
        // SY -->
        it.title = originalTitle
        it.artist = originalArtist
        it.author = originalAuthor
        it.thumbnail_url = originalThumbnailUrl
        it.description = originalDescription
        if (originalGenre == genre) {
            it.genres = genres
        } else {
            @Suppress("DEPRECATION")
            it.genre = originalGenre
        }
        it.status = originalStatus
        // SY <--
        it.update_strategy = update_strategy
        it.initialized = initialized
        it.memo = memo
        it.banner = banner
        it.contentRating = contentRating
        it.trackers = trackers
        it.readingMode = readingMode
    }

    /**
     * Trackers a source can give the manga's id for in [SManga.trackers].
     *
     * Only trackers with a public, stable id per manga are listed, since the same id must work for
     * every user of the tracker.
     *
     * @since tachiyomix 1.7
     */
    enum class Tracker {
        AniList,
        Bangumi,
        Comick,
        Hikka,
        Kitsu,
        MangaBaka,
        MangaUpdates,
        MyAnimeList,
        Shikimori,
        AnimePlanet,
        NovelUpdates,
    }

    enum class ContentRating {
        /** Suitable for all ages. */
        Everyone,

        /** Suitable for teens. May contain violence, suggestive themes or strong language. */
        Teen,

        /** Suitable for mature readers. May contain intense violence, gore, sexual content or strong language. */
        Mature,

        /** Suitable for adults only. */
        Adults,
    }

    enum class ReadingMode {
        /** Pages read from right to left, as in most manga. */
        RightToLeft,

        /** Pages read from left to right, as in most comics. */
        LeftToRight,

        /** One continuous vertical strip, as in most webtoons. */
        LongStrip,
    }

    companion object {
        const val UNKNOWN = 0
        const val ONGOING = 1
        const val COMPLETED = 2
        const val LICENSED = 3
        const val PUBLISHING_FINISHED = 4
        const val CANCELLED = 5
        const val ON_HIATUS = 6

        fun create(): SManga {
            return SMangaImpl()
        }

        // SY -->
        @Suppress("DEPRECATION")
        operator fun invoke(
            url: String,
            title: String,
            artist: String? = null,
            author: String? = null,
            description: String? = null,
            genre: String? = null,
            status: Int = 0,
            thumbnail_url: String? = null,
            initialized: Boolean = false,
        ): SManga {
            return create().also {
                it.url = url
                it.title = title
                it.artist = artist
                it.author = author
                it.description = description
                it.genre = genre
                it.status = status
                it.thumbnail_url = thumbnail_url
                it.initialized = initialized
            }
        }
        // SY <--
    }
}

// SY -->
@Suppress("DEPRECATION")
fun SManga.copy(
    url: String = this.url,
    title: String = this.originalTitle,
    artist: String? = this.originalArtist,
    author: String? = this.originalAuthor,
    description: String? = this.originalDescription,
    genre: String? = this.originalGenre,
    status: Int = this.status,
    thumbnail_url: String? = this.originalThumbnailUrl,
    initialized: Boolean = this.initialized,
    // KMK -->
    memo: JsonObject = this.memo,
    // KMK <--
    banner: String? = this.banner,
    contentRating: SManga.ContentRating? = this.contentRating,
    trackers: Map<SManga.Tracker, String> = this.trackers,
    readingMode: SManga.ReadingMode? = this.readingMode,
) = SManga.create().also {
    it.url = url
    it.title = title
    it.artist = artist
    it.author = author
    it.description = description
    if (genre == this.genre && this.originalGenre == this.genre) {
        it.genres = this.genres
    } else {
        @Suppress("DEPRECATION")
        it.genre = genre
    }
    it.status = status
    it.thumbnail_url = thumbnail_url
    it.initialized = initialized
    // KMK -->
    it.memo = memo
    // KMK <--
    it.banner = banner
    it.contentRating = contentRating
    it.trackers = trackers
    it.readingMode = readingMode
}
// SY <--

fun SManga.normalizedGenres(): List<String>? =
    genres.map { it.trim() }.filterNot { it.isBlank() }.distinct().ifEmpty { null }
