package zoukan.desktop.ui.browse

import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import org.junit.jupiter.api.io.TempDir
import tachiyomi.domain.manga.model.Manga
import zoukan.desktop.testing.FreshInjekt
import zoukan.desktop.ui.common.Cover
import zoukan.desktop.ui.common.Images
import java.io.File

@OptIn(ExperimentalTestApi::class)
class BrowseRowPanoramaAndCacheTest {
    @JvmField
    @RegisterExtension
    val injekt = FreshInjekt()

    @TempDir
    lateinit var temp: File

    @Test
    fun `CoverRatioCache stores ratios, ignores invalid inputs, and bounds size`() {
        val cache = CoverRatioCache(maxEntries = 2)
        cache["missing"] shouldBe 1f
        cache[null] shouldBe 1f

        cache.put(null, 0.5f)
        cache.put("a", 0f)
        cache.put("a", Float.NaN)
        cache.put("a", Float.POSITIVE_INFINITY)
        cache["a"] shouldBe 1f

        cache.put("a", 0.5f)
        cache.put("b", 0.6f)
        cache["a"] shouldBe 0.5f
        cache["b"] shouldBe 0.6f

        // Adding a third key evicts the oldest entry ("a")
        cache.put("c", 1.5f)
        cache["a"] shouldBe 1f
        cache["b"] shouldBe 0.6f
        cache["c"] shouldBe 1.5f
    }

    @Test
    fun `BrowseRowItem uses hoisted panorama flag without Injekt and preserves cached wide width across scroll disposal`() {
        Images.init(File(temp, "covers"))
        val items = (1..15).map { idx ->
            Manga.create().copy(
                id = idx.toLong(),
                source = 1L,
                ogTitle = "Item $idx",
                ogThumbnailUrl = "https://example.invalid/$idx.jpg",
            )
        }
        val firstCover = Cover.of(items.first())!!
        val cache = CoverRatioCache()
        cache.put(firstCover, 0.5f)

        runDesktopComposeUiTest(width = 500, height = 320) {
            var expectedWide = 0f
            var expectedNarrow = 0f
            setContent {
                with(LocalDensity.current) {
                    expectedWide = 300.dp.toPx()
                    expectedNarrow = 140.dp.toPx()
                }
                LazyRow(Modifier.width(500.dp)) {
                    items(items, key = { it.id }) { manga ->
                        BrowseRowItem(
                            manga = manga,
                            panoramaCover = true,
                            onClick = {},
                            onSecondaryClick = null,
                            coverRatios = cache,
                        )
                    }
                }
            }
            waitForIdle()

            // First item uses cached panorama ratio (0.5 <= 0.75) -> 300dp wide
            val initialWidth = onNodeWithText("Item 1").fetchSemanticsNode().boundsInRoot.width
            initialWidth shouldBe expectedWide

            // Second item defaults to 1.0 -> 140dp wide
            val secondWidth = onNodeWithText("Item 2").fetchSemanticsNode().boundsInRoot.width
            secondWidth shouldBe expectedNarrow

            // Scroll Item 1 out of composition and back in: width remains 300dp without snapping
            val row = onNode(hasScrollToNodeAction())
            row.performScrollToNode(hasText("Item 15"))
            waitForIdle()
            row.performScrollToNode(hasText("Item 1"))
            waitForIdle()

            onNodeWithText("Item 1").fetchSemanticsNode().boundsInRoot.width shouldBe expectedWide
        }
    }
}
