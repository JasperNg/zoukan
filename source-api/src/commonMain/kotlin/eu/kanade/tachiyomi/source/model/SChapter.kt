@file:Suppress("PropertyName")

package eu.kanade.tachiyomi.source.model

import kotlinx.serialization.json.JsonObject
import java.io.Serializable

interface SChapter : Serializable {

    var url: String

    var name: String

    /**
     * Thumbnail image of the chapter.
     *
     * `null` if the source has none for it.
     *
     * @see Thumbnail
     * @since tachiyomix 1.7
     */
    var thumbnail: Thumbnail?

    var chapter_number: Float

    @Deprecated("Provide SChapter.scanlators instead")
    var scanlator: String?

    /**
     * Scanlators of the chapter.
     *
     * @since tachiyomix 1.7
     */
    var scanlators: List<String>

    var date_upload: Long

    /**
     * Whether the chapter has background music.
     *
     * @see Page.musicKey
     * @since tachiyomix 1.7
     */
    var hasMusic: Boolean

    /**
     * Extra metadata associated with the chapter.
     *
     * The JSON object is not visible to users and intended for internal or source-specific
     * purposes. Apps may define their own namespaced keys (e.g., `"mihon.*"`) for sources to populate.
     *
     * This allows apps to attach and ask for custom information without affecting the visible
     * chapter data.
     *
     * @since tachiyomix 1.6
     */
    var memo: JsonObject

    fun copyFrom(other: SChapter) {
        name = other.name
        url = other.url
        date_upload = other.date_upload
        chapter_number = other.chapter_number
        scanlators = other.scanlators
        memo = other.memo
        thumbnail = other.thumbnail
        hasMusic = other.hasMusic
    }

    /**
     * Thumbnail image of a chapter.
     *
     * @property url Absolute URL of the image.
     * @property aspectRatio Width divided by height of the image. The app clamps it between `0.5` and `2.0`.
     * @since tachiyomix 1.7
     */
    class Thumbnail(
        val url: String,
        val aspectRatio: Double = 1.0,
    ) : Serializable

    companion object {
        fun create(): SChapter {
            return SChapterImpl()
        }

        // SY -->
        @Suppress("DEPRECATION")
        operator fun invoke(
            name: String,
            url: String,
            date_upload: Long = 0,
            chapter_number: Float = -1F,
            scanlator: String? = null,
        ): SChapter {
            return create().apply {
                this.name = name
                this.url = url
                this.date_upload = date_upload
                this.chapter_number = chapter_number
                this.scanlator = scanlator
            }
        }
        // SY <--
    }
}
