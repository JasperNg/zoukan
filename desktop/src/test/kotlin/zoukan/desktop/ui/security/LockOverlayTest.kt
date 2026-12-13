package zoukan.desktop.ui.security

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runDesktopComposeUiTest
import eu.kanade.tachiyomi.core.security.SecurityPreferences
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import tachiyomi.core.common.preference.DesktopPreferenceStore
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.addSingleton
import xyz.nulldev.androidcompat.io.sharedprefs.ForTestsOnly
import xyz.nulldev.androidcompat.io.sharedprefs.JavaSharedPreferences
import zoukan.desktop.compat.localized
import zoukan.desktop.secrets.SecretStore
import zoukan.desktop.security.AppLock
import zoukan.desktop.testing.Await
import zoukan.desktop.testing.FreshInjekt
import zoukan.desktop.testing.fakes.MemorySecretStore
import zoukan.i18n.desktop.DMR
import zoukan.i18n.desktop.hide_value
import zoukan.i18n.desktop.show_value
import zoukan.i18n.desktop.unlock
import zoukan.i18n.desktop.wrong_password
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@OptIn(ExperimentalTestApi::class, ForTestsOnly::class)
class LockOverlayTest {
    @JvmField
    @RegisterExtension
    val injekt = FreshInjekt()

    private class BlockingReadSecretStore(private val inner: SecretStore) : SecretStore by inner {
        var gate: CountDownLatch? = null
        var reads = 0

        override fun get(key: String): String? {
            reads++
            gate?.await(5, TimeUnit.SECONDS)
            return inner.get(key)
        }
    }

    private lateinit var store: BlockingReadSecretStore
    private lateinit var appLock: AppLock

    @BeforeEach
    fun setUp() {
        val prefs = SecurityPreferences(DesktopPreferenceStore(JavaSharedPreferences("lock_overlay_test_${System.nanoTime()}")))
        store = BlockingReadSecretStore(MemorySecretStore())
        appLock = AppLock(prefs, store)
        appLock.setPassword("secret-pass")
        prefs.useAuthenticator().set(true)
        appLock.onStart()
        Injekt.addSingleton(appLock)
    }

    @AfterEach
    fun waitForWriters() {
        JavaSharedPreferences.awaitPendingSaves()
    }

    @Test
    fun `password field toggles visibility, disables while checking, and regains focus after wrong password`() = runDesktopComposeUiTest {
        setContent { LockOverlay() }
        waitForIdle()

        val field = onNodeWithTag("lock-password")
        field.assertIsFocused()
        field.assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))

        // Visibility toggle reveals and re-masks the password
        onNodeWithContentDescription(localized(DMR.strings.show_value)).performClick()
        waitForIdle()
        onNodeWithContentDescription(localized(DMR.strings.hide_value)).assertExists()
        onNodeWithContentDescription(localized(DMR.strings.hide_value)).performClick()
        waitForIdle()
        onNodeWithContentDescription(localized(DMR.strings.show_value)).assertExists()
        field.assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))

        // While checking runs off-thread, the password field is disabled
        val gate = CountDownLatch(1)
        store.gate = gate
        store.reads = 0
        field.performTextInput("wrong-pass")
        onNodeWithText(localized(DMR.strings.unlock)).performClick()
        Await.until("unlock check started") { store.reads > 0 }
        waitForIdle()
        field.assertIsNotEnabled()

        gate.countDown()
        waitUntil(timeoutMillis = 5_000) {
            runCatching { field.assertIsEnabled() }.isSuccess
        }

        // Wrong password restores focus to the password field for immediate re-entry
        onNodeWithText(localized(DMR.strings.wrong_password)).assertExists()
        field.assertIsFocused()

        // Pressing Enter submits the correct password and unlocks
        field.performTextInput("secret-pass")
        field.performKeyInput { pressKey(Key.Enter) }
        waitUntil(timeoutMillis = 5_000) { !appLock.locked.value }
        appLock.locked.value shouldBe false
    }
}
