package zoukan.desktop.ui.browse

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.runDesktopComposeUiTest
import cafe.adriel.voyager.core.model.ScreenModel
import cafe.adriel.voyager.core.model.screenModelScope
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.tachiyomi.extension.model.Extension
import exh.source.ExhPreferences
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import mihon.domain.extension.interactor.AddExtensionStore
import mihon.domain.extension.model.ExtensionStoresRefresh
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_add
import zoukan.desktop.app.DesktopPreferences
import zoukan.desktop.compat.localized
import zoukan.desktop.testing.Await
import zoukan.desktop.testing.FreshInjekt
import zoukan.desktop.testkit.TestPreferenceStore
import zoukan.desktop.ui.e2eEffectContext
import zoukan.extension.DesktopExtensionManager
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalTestApi::class)
class BrowseUpdateConcurrencyAndStoresTest {
    @JvmField
    @RegisterExtension
    val injekt = FreshInjekt()

    private val mainDispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private lateinit var store: TestPreferenceStore
    private lateinit var desktopPrefs: DesktopPreferences
    private lateinit var sourcePrefs: SourcePreferences
    private lateinit var uiPrefs: UiPreferences
    private lateinit var exhPrefs: ExhPreferences

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        store = TestPreferenceStore()
        desktopPrefs = DesktopPreferences(store)
        sourcePrefs = SourcePreferences(store)
        uiPrefs = UiPreferences(store)
        exhPrefs = ExhPreferences(store)
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
        mainDispatcher.close()
    }

    private fun disposeAndJoin(model: ScreenModel) {
        model.onDispose()
        runBlocking {
            withTimeout(5_000) {
                val job = model.screenModelScope.coroutineContext[Job]!!
                job.children.forEach { it.cancel() }
                job.children.toList().joinAll()
            }
        }
    }

    private fun installedExt(pkg: String, name: String): Extension.Installed = mockk {
        every { pkgName } returns pkg
        every { this@mockk.name } returns name
        every { hasUpdate } returns true
    }

    private fun createModel(
        extensionManager: DesktopExtensionManager = mockk(relaxed = true) {
            every { installedExtensionsFlow } returns MutableStateFlow(emptyMap())
            every { untrustedExtensionsFlow } returns MutableStateFlow(emptyMap())
            every { availableExtensionsFlow } returns MutableStateFlow(emptyMap())
            every { loadErrorsFlow } returns MutableStateFlow(emptyMap())
        },
        addStore: AddExtensionStore = mockk(relaxed = true),
    ): BrowseScreenModel {
        val sourceManager = mockk<SourceManager>(relaxed = true) {
            every { sources } returns MutableStateFlow(emptyList())
            every { isInitialized } returns MutableStateFlow(true)
        }
        return BrowseScreenModel(
            extensionManager = extensionManager,
            sourceManager = sourceManager,
            preferences = desktopPrefs,
            getStores = mockk { coEvery { subscribe() } returns flowOf(emptyList()) },
            addStore = addStore,
            removeStore = mockk(relaxed = true),
            sourcePreferences = sourcePrefs,
            uiPreferences = uiPrefs,
            exhPreferences = exhPrefs,
            updateStores = mockk { coEvery { this@mockk.invoke() } returns ExtensionStoresRefresh() },
        )
    }

    @Test
    fun `updateAll shows all pending extensions busy immediately and caps concurrency at 3`() {
        val pending = (1..7).map { i -> installedExt("pkg.$i", "Ext $i") }
        val active = AtomicInteger(0)
        val maxActive = AtomicInteger(0)
        val completed = AtomicInteger(0)
        val gate = CompletableDeferred<Unit>()
        val manager = mockk<DesktopExtensionManager>(relaxed = true) {
            every { installedExtensionsFlow } returns MutableStateFlow(pending.associateBy { it.pkgName })
            every { untrustedExtensionsFlow } returns MutableStateFlow(emptyMap())
            every { availableExtensionsFlow } returns MutableStateFlow(emptyMap())
            every { loadErrorsFlow } returns MutableStateFlow(emptyMap())
            coEvery { updateExtension(any()) } coAnswers {
                val now = active.incrementAndGet()
                maxActive.accumulateAndGet(now, Math::max)
                try {
                    gate.await()
                    completed.incrementAndGet()
                    null
                } finally {
                    active.decrementAndGet()
                }
            }
        }
        val model = createModel(extensionManager = manager)
        try {
            Await.until("installed extensions loaded") { model.state.value.installed.size == 7 }
            model.updateAll()

            // Every queued extension shows busy in state right away while at most 3 execute
            Await.until("all 7 busy and 3 permits acquired") {
                model.state.value.busy == pending.map { it.pkgName }.toSet() && active.get() == 3
            }
            maxActive.get() shouldBe 3

            gate.complete(Unit)
            Await.until("all 7 updates finish") { model.state.value.busy.isEmpty() && completed.get() == 7 }
            maxActive.get() shouldBe 3
        } finally {
            gate.complete(Unit)
            disposeAndJoin(model)
        }
    }

    @Test
    fun `StoresList submits on Enter and keeps URL on failure, clearing only on success`() {
        var nextResult: Result<Unit> = Result.failure(IOException("unreachable"))
        val calls = AtomicInteger(0)
        val addStore = mockk<AddExtensionStore> {
            coEvery { this@mockk.invoke(any()) } coAnswers {
                calls.incrementAndGet()
                nextResult
            }
        }
        val model = createModel(addStore = addStore)
        try {
            runDesktopComposeUiTest(width = 800, height = 600, effectContext = e2eEffectContext()) {
                fun urlFieldText(): String =
                    onNode(hasSetTextAction()).fetchSemanticsNode().config[SemanticsProperties.EditableText].text

                setContent {
                    val state by model.state.collectAsState()
                    StoresList(state, model)
                }
                waitForIdle()

                val badUrl = "https://bad.example/index.min.json"
                onNode(hasSetTextAction()).performTextInput(badUrl)
                onNode(hasSetTextAction()).performKeyInput {
                    keyDown(Key.Enter)
                    keyUp(Key.Enter)
                }
                waitUntil(timeoutMillis = 5_000) { calls.get() == 1 && !model.state.value.addingStore }
                waitForIdle()
                coVerify(exactly = 1) { addStore.invoke(badUrl) }
                // Failed add preserves the URL so the user can fix it
                urlFieldText() shouldBe badUrl
                model.state.value.storeUrl shouldBe badUrl

                // Retrying when the store succeeds clears the input
                nextResult = Result.success(Unit)
                onNodeWithText(localized(MR.strings.action_add)).performClick()
                waitUntil(timeoutMillis = 5_000) { calls.get() == 2 && model.state.value.storeUrl.isEmpty() && !model.state.value.addingStore }
                waitForIdle()
                coVerify(exactly = 2) { addStore.invoke(badUrl) }
                urlFieldText() shouldBe ""
            }
        } finally {
            disposeAndJoin(model)
        }
    }
}
