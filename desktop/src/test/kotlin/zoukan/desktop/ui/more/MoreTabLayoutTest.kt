package zoukan.desktop.ui.more

import androidx.compose.runtime.Composable
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.runDesktopComposeUiTest
import cafe.adriel.voyager.core.screen.Screen
import cafe.adriel.voyager.navigator.Navigator
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.ui.UiPreferences
import exh.source.ExhPreferences
import io.kotest.matchers.floats.shouldBeLessThanOrEqual
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.addSingleton
import zoukan.desktop.app.DesktopPreferences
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
    fun `MoreTab constrains list width to SettingsPageMaxWidth on wide windows`() = runDesktopComposeUiTest(width = 1400, height = 800) {
        setContent { Navigator(Blank) { MoreTab() } }
        waitForIdle()

        val listBounds = onNode(hasScrollAction()).fetchSemanticsNode().boundsInRoot
        val maxPx = with(density) { Spacing.SettingsPageMaxWidth.toPx() }
        listBounds.width shouldBeLessThanOrEqual maxPx + 1f
    }
}
