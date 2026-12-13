package zoukan.desktop.ui.more

import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.runDesktopComposeUiTest
import cafe.adriel.voyager.core.screen.Screen
import cafe.adriel.voyager.navigator.Navigator
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.ui.UiPreferences
import exh.source.ExhPreferences
import io.kotest.matchers.floats.shouldBeGreaterThan
import io.kotest.matchers.floats.shouldBeLessThan
import io.kotest.matchers.floats.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import tachiyomi.i18n.MR
import tachiyomi.i18n.label_downloaded_only
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.addSingleton
import zoukan.desktop.app.DesktopPreferences
import zoukan.desktop.compat.localized
import zoukan.desktop.download.DownloadManager
import zoukan.desktop.security.Incognito
import zoukan.desktop.testing.FreshInjekt
import zoukan.desktop.testkit.TestPreferenceStore
import zoukan.desktop.ui.common.Spacing
import zoukan.extension.DesktopExtensionManager

@OptIn(ExperimentalTestApi::class)
class MoreTabLayoutTest {
    @JvmField
    @RegisterExtension
    val injekt = FreshInjekt()

    private object Blank : Screen {
        @Composable
        override fun Content() = Unit
    }

    @BeforeEach
    fun setUp() {
        val store = TestPreferenceStore()
        val extManager = mockk<DesktopExtensionManager>(relaxed = true) {
            every { installedExtensionsFlow } returns MutableStateFlow(emptyMap())
        }
        Injekt.addSingleton(DesktopPreferences(store))
        Injekt.addSingleton(UiPreferences(store))
        Injekt.addSingleton(Incognito(store, SourcePreferences(store), extManager, ExhPreferences(store)))
        Injekt.addSingleton(
            mockk<DownloadManager>(relaxed = true) {
                every { queue } returns MutableStateFlow(emptyList())
                every { running } returns MutableStateFlow(false)
            },
        )
    }

    @Test
    fun `MoreTab constrains row width to SettingsPageMaxWidth while allowing margin scrolling on wide windows`() = runDesktopComposeUiTest(width = 1400, height = 400) {
        setContent { Navigator(Blank) { MoreTab() } }
        waitForIdle()

        val listBounds = onNode(hasScrollAction()).fetchSemanticsNode().boundsInRoot
        val maxPx = with(density) { Spacing.SettingsPageMaxWidth.toPx() }
        listBounds.width shouldBeGreaterThan maxPx

        val rowTitle = localized(MR.strings.label_downloaded_only)
        val rowBounds = onNodeWithText(rowTitle).fetchSemanticsNode().boundsInRoot
        rowBounds.width shouldBeLessThanOrEqual maxPx + 1f
        rowBounds.left shouldBeGreaterThan 10f

        // Scrolling with the pointer in the left margin outside the centered rows still scrolls the list
        val beforeTop = rowBounds.top
        onRoot().performMouseInput {
            moveTo(Offset(10f, listBounds.center.y))
            repeat(5) { scroll(10f) }
        }
        waitForIdle()

        val afterNodes = onAllNodesWithText(rowTitle).fetchSemanticsNodes()
        if (afterNodes.isEmpty()) {
            afterNodes.isEmpty() shouldBe true
        } else {
            afterNodes.first().boundsInRoot.top shouldBeLessThan beforeTop
        }
    }
}
