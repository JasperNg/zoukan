@file:Suppress("PropertyName")

package eu.kanade.tachiyomi.source.model

import kotlinx.serialization.json.JsonObject
import mihon.core.common.extensions.EMPTY

class SMangaImpl : SManga {

    override lateinit var url: String

    // SY -->
    override var title: String = ""
    // SY <--

    override var thumbnail_url: String? = null

    override var artist: String? = null

    override var author: String? = null

    override var status: Int = 0

    override var description: String? = null

    @Deprecated("Provide SManga.genres instead")
    override var genre: String?
        get() = genres.joinToString().ifEmpty { null }
        set(value) {
            genres = value.orEmpty().split(", ").map { it.trim() }.filterNot { it.isBlank() }.distinct()
        }

    override var genres: List<String> = emptyList()

    override var update_strategy: UpdateStrategy = UpdateStrategy.ALWAYS_UPDATE

    override var initialized: Boolean = false

    override var memo: JsonObject = JsonObject.EMPTY

    override var banner: String? = null

    override var contentRating: SManga.ContentRating? = null

    override var trackers: Map<SManga.Tracker, String> = emptyMap()

    override var readingMode: SManga.ReadingMode? = null

    // SY -->
    override val originalTitle: String
        get() = title
    override val originalAuthor: String?
        get() = author
    override val originalArtist: String?
        get() = artist
    override val originalThumbnailUrl: String?
        get() = thumbnail_url
    override val originalDescription: String?
        get() = description
    override val originalGenre: String?
        get() = genre
    override val originalStatus: Int
        get() = status
    // SY <--
}
