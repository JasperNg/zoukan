package zoukan.desktop.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runDesktopComposeUiTest
import cafe.adriel.voyager.core.screen.Screen
import cafe.adriel.voyager.navigator.Navigator
import eu.kanade.tachiyomi.core.security.SecurityPreferences
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import org.junit.jupiter.api.io.TempDir
import tachiyomi.core.common.preference.DesktopPreferenceStore
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_cancel
import tachiyomi.i18n.action_close
import tachiyomi.i18n.action_remove
import tachiyomi.i18n.action_save
import tachiyomi.i18n.licenses
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.addSingleton
import xyz.nulldev.androidcompat.io.sharedprefs.ForTestsOnly
import xyz.nulldev.androidcompat.io.sharedprefs.JavaSharedPreferences
import zoukan.desktop.app.DesktopPreferences
import zoukan.desktop.compat.localized
import zoukan.desktop.download.CbzPassword
import zoukan.desktop.secrets.FileSecretStore
import zoukan.desktop.secrets.SecretStore
import zoukan.desktop.testing.FreshInjekt
import zoukan.desktop.testing.UserMessages
import zoukan.desktop.testing.fakes.FailingSecretStore
import zoukan.desktop.testing.fakes.MemorySecretStore
import zoukan.desktop.ui.common.LazyColumn
import zoukan.desktop.ui.e2eEffectContext
import zoukan.i18n.desktop.DMR
import zoukan.i18n.desktop.download_password_change_warning
import zoukan.i18n.desktop.hide_value
import zoukan.i18n.desktop.license_apache_2
import zoukan.i18n.desktop.license_mpl_2
import zoukan.i18n.desktop.licenses_notice
import zoukan.i18n.desktop.password_protect_downloads
import zoukan.i18n.desktop.passwords_do_not_match
import zoukan.i18n.desktop.set_the_download_password
import zoukan.i18n.desktop.show_value
import zoukan.i18n.desktop.source_code
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalTestApi::class, ForTestsOnly::class)
class DownloadPasswordDialogTest {

    @TempDir
    lateinit var temp: File

    private lateinit var security: SecurityPreferences
    private lateinit var password: CbzPassword
    private lateinit var store: RefusingStore

    /** The OS secret store, which can refuse a write (a denied Keychain prompt, a locked keyring). */
    private class RefusingStore(private val inner: SecretStore) : SecretStore by inner {
        var refuse = false
        var refuseReads = false

        /** Fail as the native store does when its library cannot load, instead of refusing. */
        var unloadable = false
        val reads = AtomicInteger()
        val attempts = AtomicInteger()
        val callThreads = ConcurrentLinkedQueue<Thread>()
        var gate: CountDownLatch? = null

        private fun fail() {
            attempts.incrementAndGet()
            callThreads.add(Thread.currentThread())
            gate?.await(5, TimeUnit.SECONDS)
            if (unloadable) throw UnsatisfiedLinkError("no Security framework")
            check(!refuse) { "denied" }
        }

        override fun get(key: String): String? {
            reads.incrementAndGet()
            callThreads.add(Thread.currentThread())
            gate?.await(5, TimeUnit.SECONDS)
            if (refuseReads) {
                if (unloadable) throw UnsatisfiedLinkError("no Security framework")
                check(!refuse) { "denied" }
            }
            return inner.get(key)
        }

        override fun set(key: String, value: String) {
            fail()
            inner.set(key, value)
        }

        override fun delete(key: String) {
            fail()
            inner.delete(key)
        }
    }

    @BeforeEach
    fun setUp() {
        security = SecurityPreferences(DesktopPreferenceStore(JavaSharedPreferences("download_password_test_${System.nanoTime()}")))
        store = RefusingStore(FileSecretStore(File(temp, "secrets")))
        password = CbzPassword(store, security)
        password.set("old-pass")
        security.passwordProtectDownloads().set(true)
    }

    @AfterEach
    fun waitForWriters() {
        JavaSharedPreferences.awaitPendingSaves()
    }

    private var dismissed = false
    private var changed: Boolean? = null

    private fun ComposeUiTest.showDialog(hasPassword: Boolean? = true) = setContent {
        DownloadPasswordDialog(
            password,
            security.passwordProtectDownloads(),
            hasPassword = hasPassword,
            onPasswordChanged = { changed = it },
            onDismiss = { dismissed = true },
        )
    }

    /** The button with [label] of the dialog opened last: the confirmation, when one is open. */
    private fun ComposeUiTest.lastButton(label: String): SemanticsNodeInteraction = onAllNodesWithText(label).onLast()

    private fun ComposeUiTest.warningShown() =
        onNodeWithText(localized(DMR.strings.download_password_change_warning)).assertExists()

    @Test
    fun `removing the download password asks first and keeps it on cancel`() = runDesktopComposeUiTest {
        showDialog()
        onNodeWithText(localized(MR.strings.action_remove)).performClick()
        waitForIdle()

        password.get()?.concatToString() shouldBe "old-pass"
        security.passwordProtectDownloads().get() shouldBe true

        warningShown()
        lastButton(localized(MR.strings.action_cancel)).performClick()
        waitForIdle()
        password.get()?.concatToString() shouldBe "old-pass"
        security.passwordProtectDownloads().get() shouldBe true
    }

    @Test
    fun `removing the download password after confirming deletes it`() = runDesktopComposeUiTest(effectContext = e2eEffectContext()) {
        showDialog()
        onNodeWithText(localized(MR.strings.action_remove)).performClick()
        waitForIdle()
        lastButton(localized(MR.strings.action_remove)).performClick()
        waitUntil(timeoutMillis = 5_000) { !password.isSet() }
        waitForIdle()

        password.isSet() shouldBe false
        security.passwordProtectDownloads().get() shouldBe false
    }

    @Test
    fun `a new download password must be typed twice`() = runDesktopComposeUiTest(effectContext = e2eEffectContext()) {
        showDialog()
        onNodeWithTag("download-password").performTextInput("new-pass")
        onNodeWithText(localized(MR.strings.action_save)).assertIsNotEnabled()

        onNodeWithTag("download-password-repeat").performTextInput("new-pas")
        onNodeWithText(localized(MR.strings.action_save)).assertIsNotEnabled()
        onNodeWithText(localized(DMR.strings.passwords_do_not_match)).assertExists()

        onNodeWithTag("download-password-repeat").performTextInput("s")
        onNodeWithText(localized(MR.strings.action_save)).assertIsEnabled()

        // Changing a password that is set asks first; nothing is stored until it is confirmed
        onNodeWithText(localized(MR.strings.action_save)).performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithText(localized(DMR.strings.download_password_change_warning)).fetchSemanticsNodes().isNotEmpty()
        }
        warningShown()
        password.get()?.concatToString() shouldBe "old-pass"

        lastButton(localized(MR.strings.action_save)).performClick()
        waitUntil(timeoutMillis = 5_000) { password.get()?.concatToString() == "new-pass" }
        waitForIdle()
        password.get()?.concatToString() shouldBe "new-pass"
    }

    @Test
    fun `a secret store that refuses the new password keeps the old one and the dialog open`() = runDesktopComposeUiTest(effectContext = e2eEffectContext()) {
        UserMessages().use { messages ->
            showDialog()
            store.refuse = true
            onNodeWithTag("download-password").performTextInput("new-pass")
            onNodeWithTag("download-password-repeat").performTextInput("new-pass")
            onNodeWithText(localized(MR.strings.action_save)).performClick()
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithText(localized(DMR.strings.download_password_change_warning)).fetchSemanticsNodes().isNotEmpty()
            }
            // Must not throw out of the click: on the window, that would close the app
            lastButton(localized(MR.strings.action_save)).performClick()
            waitUntil(timeoutMillis = 5_000) {
                messages.toasts.isNotEmpty() &&
                    onNodeWithTag("download-password").fetchSemanticsNode().config.getOrNull(SemanticsProperties.Disabled) == null
            }

            store.refuse = false
            password.get()?.concatToString() shouldBe "old-pass"
            dismissed shouldBe false
            changed shouldBe null
        }
    }

    @Test
    fun `a secret store that refuses the removal keeps the password and the protection`() = runDesktopComposeUiTest(effectContext = e2eEffectContext()) {
        UserMessages().use { messages ->
            showDialog()
            store.refuse = true
            onNodeWithText(localized(MR.strings.action_remove)).performClick()
            waitForIdle()
            lastButton(localized(MR.strings.action_remove)).performClick()
            waitUntil(timeoutMillis = 5_000) {
                messages.toasts.isNotEmpty() &&
                    onNodeWithTag("download-password").fetchSemanticsNode().config.getOrNull(SemanticsProperties.Disabled) == null
            }

            store.refuse = false
            password.get()?.concatToString() shouldBe "old-pass"
            security.passwordProtectDownloads().get() shouldBe true
            dismissed shouldBe false
            changed shouldBe null
        }
    }

    @Test
    fun `a secret store whose native library cannot load keeps the password and the dialog`() = runDesktopComposeUiTest(effectContext = e2eEffectContext()) {
        UserMessages().use { messages ->
            showDialog()
            store.unloadable = true
            onNodeWithText(localized(MR.strings.action_remove)).performClick()
            waitForIdle()
            lastButton(localized(MR.strings.action_remove)).performClick()
            waitUntil(timeoutMillis = 5_000) {
                messages.toasts.isNotEmpty() &&
                    onNodeWithTag("download-password").fetchSemanticsNode().config.getOrNull(SemanticsProperties.Disabled) == null
            }

            store.unloadable = false
            password.get()?.concatToString() shouldBe "old-pass"
            dismissed shouldBe false
        }
    }

    @Test
    fun `secret store calls run off the UI thread and double-clicks while busy only run once`() = runDesktopComposeUiTest(effectContext = e2eEffectContext()) {
        showDialog()
        onNodeWithTag("download-password").performTextInput("old-pass")
        onNodeWithTag("download-password-repeat").performTextInput("old-pass")
        waitForIdle()

        var uiThread: Thread? = null
        val gate = CountDownLatch(1)
        store.gate = gate
        store.callThreads.clear()
        store.reads.set(0)
        store.attempts.set(0)

        val saveAction = onNodeWithText(localized(MR.strings.action_save))
            .fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        try {
            runOnUiThread {
                uiThread = Thread.currentThread()
                saveAction()
                saveAction()
            }
            // submitSave() reads the stored password on Dispatchers.IO before writing, so get() hits the gate first
            waitUntil(timeoutMillis = 5_000) { store.reads.get() >= 1 }
        } finally {
            gate.countDown()
        }
        waitUntil(timeoutMillis = 5_000) { dismissed }

        store.reads.get() shouldBe 1
        store.attempts.get() shouldBe 1
        store.callThreads.all { it !== uiThread } shouldBe true
    }

    @Test
    fun `password fields toggle visibility, advance focus on Enter, and submit from repeat field`() = runDesktopComposeUiTest {
        showDialog()
        waitForIdle()

        // First field starts focused and masked, and eye toggle reveals and re-masks it
        onNodeWithTag("download-password").assertIsFocused()
        onNodeWithTag("download-password").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Password))
        onAllNodesWithContentDescription(localized(DMR.strings.show_value))[0].performClick()
        waitForIdle()
        onNodeWithContentDescription(localized(DMR.strings.hide_value)).assertExists()
        onNodeWithContentDescription(localized(DMR.strings.hide_value)).performClick()
        waitForIdle()
        onAllNodesWithContentDescription(localized(DMR.strings.show_value)).fetchSemanticsNodes().size shouldBe 2

        // Pressing Enter while the visibility toggle is focused toggles visibility instead of advancing/submitting
        onAllNodesWithContentDescription(localized(DMR.strings.show_value))[0].performSemanticsAction(SemanticsActions.RequestFocus)
        waitForIdle()
        onAllNodesWithContentDescription(localized(DMR.strings.show_value))[0].assertIsFocused()
        onAllNodesWithContentDescription(localized(DMR.strings.show_value))[0].performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        onNodeWithContentDescription(localized(DMR.strings.hide_value)).assertExists()
        onNodeWithContentDescription(localized(DMR.strings.hide_value)).performClick()
        waitForIdle()
        onAllNodesWithContentDescription(localized(DMR.strings.show_value)).fetchSemanticsNodes().size shouldBe 2

        // Enter in first field advances focus to repeat field; Enter in repeat submits
        onNodeWithTag("download-password").performTextInput("old-pass")
        onNodeWithTag("download-password").performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        onNodeWithTag("download-password-repeat").assertIsFocused()

        onNodeWithTag("download-password-repeat").performTextInput("old-pass")
        onNodeWithTag("download-password-repeat").performKeyInput { pressKey(Key.Enter) }
        waitUntil(timeoutMillis = 5_000) { dismissed }
        dismissed shouldBe true
    }

    @Test
    fun `a secret store that refuses reading the current password keeps the dialog open and does not overwrite it`() = runDesktopComposeUiTest(effectContext = e2eEffectContext()) {
        UserMessages().use { messages ->
            showDialog(hasPassword = true)
            store.attempts.set(0)
            store.refuse = true
            store.refuseReads = true
            onNodeWithTag("download-password").performTextInput("new-pass")
            onNodeWithTag("download-password-repeat").performTextInput("new-pass")
            onNodeWithText(localized(MR.strings.action_save)).performClick()
            waitUntil(timeoutMillis = 5_000) {
                messages.toasts.isNotEmpty() &&
                    onNodeWithTag("download-password").fetchSemanticsNode().config.getOrNull(SemanticsProperties.Disabled) == null
            }

            store.refuse = false
            store.refuseReads = false
            password.get()?.concatToString() shouldBe "old-pass"
            dismissed shouldBe false
            changed shouldBe null
            store.attempts.get() shouldBe 0
        }
    }

    @Test
    fun `when hasPassword is unknown and a password exists, saving a different password asks first and read failure keeps it`() = runDesktopComposeUiTest(effectContext = e2eEffectContext()) {
        UserMessages().use { messages ->
            showDialog(hasPassword = null)
            store.attempts.set(0)
            store.unloadable = true
            store.refuseReads = true
            onNodeWithTag("download-password").performTextInput("new-pass")
            onNodeWithTag("download-password-repeat").performTextInput("new-pass")
            onNodeWithText(localized(MR.strings.action_save)).performClick()
            waitUntil(timeoutMillis = 5_000) {
                messages.toasts.isNotEmpty() &&
                    onNodeWithTag("download-password").fetchSemanticsNode().config.getOrNull(SemanticsProperties.Disabled) == null
            }
            store.attempts.get() shouldBe 0
            dismissed shouldBe false

            // Once reading succeeds, saving a different password asks before overwriting
            store.unloadable = false
            store.refuseReads = false
            onNodeWithText(localized(MR.strings.action_save)).performClick()
            waitUntil(timeoutMillis = 5_000) {
                onAllNodesWithText(localized(DMR.strings.download_password_change_warning)).fetchSemanticsNodes().isNotEmpty()
            }
            warningShown()
            password.get()?.concatToString() shouldBe "old-pass"
        }
    }
}

@OptIn(ExperimentalTestApi::class, ForTestsOnly::class)
class DownloadSettingsPasswordStateTest {
    @JvmField
    @RegisterExtension
    val injekt = FreshInjekt()

    private object Blank : Screen {
        @Composable
        override fun Content() = Unit
    }

    @Test
    fun `SettingsTab keeps password-protect enabled to turn off and refuses silent overwrite when store read fails`() {
        val store = DesktopPreferenceStore(JavaSharedPreferences("downloads_settings_state_${System.nanoTime()}"))
        val failing = FailingSecretStore().apply {
            backing.set(CbzPassword.KEY, "old-pass")
            failOn(FailingSecretStore.Operation.READ, FailingSecretStore.Failure.DENIED)
        }
        val security = SecurityPreferences(store)
        security.passwordProtectDownloads().set(true)
        Injekt.addSingleton<PreferenceStore>(store)
        Injekt.addSingleton(DesktopPreferences(store))
        Injekt.addSingleton(DownloadPreferences(store))
        Injekt.addSingleton(security)
        Injekt.addSingleton<SecretStore>(failing)
        Injekt.addSingleton(CbzPassword(failing, security))
        Injekt.addSingleton(
            mockk<GetCategories>(relaxed = true) {
                every { subscribe() } returns MutableStateFlow(emptyList())
            },
        )
        val model = SettingsScreenModel(
            initialCategory = SettingsCategory.Downloads,
            isMangaDexInstalled = { false },
            trackersProvider = { emptyList() },
        )

        try {
            UserMessages().use { messages ->
                runDesktopComposeUiTest(effectContext = e2eEffectContext()) {
                    setContent {
                        Navigator(Blank) {
                            SettingsTab(model)
                        }
                    }
                    waitForIdle()

                    onAllNodes(hasScrollAction()).onLast().performScrollToKey("downloads-password-protect")
                    onNodeWithText(localized(DMR.strings.password_protect_downloads)).assertIsEnabled().performClick()
                    waitUntil(timeoutMillis = 5_000) { !security.passwordProtectDownloads().get() }
                    security.passwordProtectDownloads().get() shouldBe false

                    onAllNodes(hasScrollAction()).onLast().performScrollToKey("downloads-set-password")
                    onNodeWithText(localized(DMR.strings.set_the_download_password)).performClick()
                    waitForIdle()

                    onNodeWithTag("download-password").performTextInput("new-pass")
                    onNodeWithTag("download-password-repeat").performTextInput("new-pass")
                    onNodeWithText(localized(MR.strings.action_save)).performClick()
                    waitUntil(timeoutMillis = 5_000) {
                        messages.toasts.isNotEmpty() &&
                            onNodeWithTag("download-password").fetchSemanticsNode().config.getOrNull(SemanticsProperties.Disabled) == null
                    }

                    failing.backing.get(CbzPassword.KEY) shouldBe "old-pass"
                    failing.attemptedWrites shouldBe emptyList()
                }
            }
        } finally {
            JavaSharedPreferences.awaitPendingSaves()
        }
    }
}

/**
 * The About page exposes open source license notices (Apache-2.0 and MPL-2.0) and does not show
 * the removed private-repository GitHub token setting.
 */
@OptIn(ExperimentalTestApi::class, ForTestsOnly::class)
class AboutSettingsLicensesTest {
    @JvmField
    @RegisterExtension
    val injekt = FreshInjekt()

    @Test
    fun `bundled Apache 2 and MPL 2 license texts load from resources`() {
        loadBundledLicense(BundledLicense.APACHE_2) shouldContain "Apache License"
        loadBundledLicense(BundledLicense.MPL_2) shouldContain "Mozilla Public License"
    }

    @Test
    fun `about settings opens open source licenses dialog and hides github token`() {
        val preferences = DesktopPreferenceStore(JavaSharedPreferences("about_licenses_test_${System.nanoTime()}"))
        Injekt.addSingleton<PreferenceStore>(preferences)
        runDesktopComposeUiTest {
            setContent { LazyColumn(Modifier.testTag("about-list")) { aboutSettings() } }
            val list = onNodeWithTag("about-list")
            list.performScrollToNode(hasText(localized(MR.strings.licenses)))
            onNodeWithText("GitHub token", substring = true).assertDoesNotExist()

            onNodeWithText(localized(MR.strings.licenses)).performClick()
            waitForIdle()

            onNodeWithText(localized(DMR.strings.licenses_notice)).assertExists()
            onNodeWithText(localized(DMR.strings.license_apache_2)).assertExists()
            onNodeWithText(localized(DMR.strings.license_mpl_2)).performClick()
            waitForIdle()
            onNodeWithText(localized(DMR.strings.source_code)).assertExists()
            onNodeWithText(localized(MR.strings.action_close)).performClick()
            waitForIdle()
        }
    }
}
