package zoukan.desktop.ui.onboarding

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.RocketLaunch
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.navigator.Navigator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tachiyomi.domain.manga.interactor.GetFavorites
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_close
import tachiyomi.i18n.action_webview_back
import tachiyomi.i18n.getting_started_guide
import tachiyomi.i18n.nav_zone_next
import tachiyomi.i18n.onboarding_action_finish
import tachiyomi.i18n.onboarding_heading
import tachiyomi.i18n.pref_restore_backup
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import zoukan.desktop.app.DesktopPreferences
import zoukan.desktop.app.ExternalLinks
import zoukan.desktop.app.Toasts
import zoukan.desktop.compat.localized
import zoukan.desktop.storage.ZoukanStorage
import zoukan.desktop.ui.HomeScreen
import zoukan.desktop.ui.LocalHomeController
import zoukan.desktop.ui.LocalWindow
import zoukan.desktop.ui.common.InfoScreen
import zoukan.desktop.ui.common.collectAsState
import zoukan.desktop.ui.settings.StorageLocationPreference
import zoukan.desktop.ui.settings.ThemeSection
import zoukan.desktop.ui.settings.pickBackupFile
import zoukan.desktop.ui.whatsnew.UpdatedDialog
import zoukan.desktop.ui.whatsnew.WhatsNew
import zoukan.desktop.ui.whatsnew.WhatsNewScreen
import zoukan.i18n.desktop.DMR
import zoukan.i18n.desktop.coming_from_komikku_mihon_tachiyomisy_or
import zoukan.i18n.desktop.could_not_open_the_page
import zoukan.i18n.desktop.lets_set_some_things_up_first
import zoukan.i18n.desktop.new_to_zoukan_we_recommend_checking
import zoukan.i18n.desktop.select_a_folder_where_zoukan_will
import zoukan.i18n.desktop.storage_folder_not_writable
import java.io.File

/** Komikku's getting started guide, which Android's onboarding links to; it covers Zoukan too. */
const val GETTING_STARTED_URL = "https://komikku-app.github.io/docs/guides/getting-started"

/**
 * What the app shows once at launch, as Android's MainActivity: the first-run setup until it has
 * been finished, else "Updated to …" on the first launch after an update, then (once) that DNS
 * over HTTPS is now on.
 */
@Composable
fun FirstRun(preferences: DesktopPreferences, navigator: () -> Navigator?) {
    val onboardingDone by preferences.shownOnboardingFlow().collectAsState()
    // Read once: whether this launch follows an update, and whether to set up a new install
    var updatedDialog by remember { mutableStateOf(false) }
    var checked by remember { mutableStateOf(false) }
    // The setup's state as the check below left it: the preference's flow can reach
    // [onboardingDone] a frame after [checked], which would show the setup for that frame
    var doneAtCheck by remember { mutableStateOf(false) }
    var dohNotice by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val updated = WhatsNew.updatedFrom(preferences) != null
        if (!preferences.shownOnboardingFlow().get()) {
            // Someone who used Zoukan before the setup existed already has a library: no setup for them
            val hasLibrary = withContext(Dispatchers.IO) {
                zoukan.desktop.app.runCatchingCancellable { Injekt.get<GetFavorites>().await().isNotEmpty() }.getOrDefault(false)
            }
            if (hasLibrary) preferences.shownOnboardingFlow().set(true)
        }
        doneAtCheck = preferences.shownOnboardingFlow().get()
        updatedDialog = updated && doneAtCheck
        dohNotice = zoukan.desktop.app.runCatchingCancellable {
            zoukan.desktop.ui.whatsnew.DohNotice.check(Injekt.get(), Injekt.get(), updated, doneAtCheck)
        }.getOrDefault(false)
        checked = true
    }
    val home = LocalHomeController.current
    if (!checked) return
    if (!onboardingDone && !doneAtCheck) {
        OnboardingScreen(
            onComplete = { preferences.shownOnboardingFlow().set(true) },
            onOpenSettings = { navigator()?.let { nav -> home?.openSettings(nav) ?: HomeScreen.openSettings(nav) } },
            onOpenScreen = { navigator()?.push(it) },
        )
    } else if (updatedDialog) {
        UpdatedDialog(
            onDismiss = { updatedDialog = false },
            onOpenWhatsNew = {
                updatedDialog = false
                navigator()?.push(WhatsNewScreen())
            },
        )
    } else if (dohNotice) {
        zoukan.desktop.ui.whatsnew.DohNoticeDialog(
            onDismiss = { dohNotice = false },
            onOpenSettings = {
                dohNotice = false
                zoukan.desktop.ui.settings.openSettingsCategory(zoukan.desktop.ui.settings.SettingsCategory.Advanced)
                navigator()?.let { nav -> home?.openSettings(nav) ?: HomeScreen.openSettings(nav) }
            },
        )
    }
}

/**
 * Android's onboarding: the theme, the storage location and the guides, one step at a time.
 * Android's permissions step has nothing to ask for on a desktop. It covers the window, so the app
 * behind it cannot be used until it is finished; Settings > Advanced opens it again.
 */
@Composable
fun OnboardingScreen(
    onComplete: () -> Unit,
    onOpenSettings: () -> Unit,
    onClose: (() -> Unit)? = null,
    onOpenScreen: (cafe.adriel.voyager.core.screen.Screen) -> Unit = {},
) {
    var step by rememberSaveable { mutableIntStateOf(0) }
    val steps = remember { OnboardingStep.entries }
    val last = step == steps.lastIndex
    // Whether the storage folder can be used, checked once per change of the path and off the UI thread
    val storage = remember { Injekt.get<ZoukanStorage>() }
    val storagePath by storage.folderPreference.collectAsState()
    val storageReady by produceState<Boolean?>(null, storagePath) {
        value = null
        value = withContext(Dispatchers.IO) { storageFolderReady(storage.root) }
    }
    val window = LocalWindow.current?.window
    val scope = rememberCoroutineScope()
    var pickingBackup by remember { mutableStateOf(false) }
    Surface(
        Modifier.fillMaxSize().testTag("onboarding")
            // Clicks do not reach the app behind (not a clickable: that is a control with no name for a screen reader)
            .pointerInput(Unit) { detectTapGestures { } },
        color = MaterialTheme.colorScheme.background,
    ) {
        InfoScreen(
            icon = Icons.Outlined.RocketLaunch,
            headingText = localized(MR.strings.onboarding_heading),
            subtitleText = localized(DMR.strings.lets_set_some_things_up_first),
            acceptText = if (last) localized(MR.strings.onboarding_action_finish) else localized(MR.strings.nav_zone_next),
            canAccept = if (steps[step] == OnboardingStep.Storage) storageReady == true else true,
            onAcceptClick = { if (last) onComplete() else step++ },
            secondaryButton = {
                when {
                    step > 0 -> TextButton(onClick = { step-- }) { Text(localized(MR.strings.action_webview_back)) }
                    onClose != null -> TextButton(onClick = onClose) { Text(localized(MR.strings.action_close)) }
                }
            },
        ) {
            Surface(
                Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small),
                color = MaterialTheme.colorScheme.surfaceVariant,
            ) {
                AnimatedContent(
                    targetState = step,
                    transitionSpec = {
                        val forward = targetState > initialState
                        (slideInHorizontally { if (forward) it / 4 else -it / 4 } + fadeIn()) togetherWith
                            (slideOutHorizontally { if (forward) -it / 4 else it / 4 } + fadeOut())
                    },
                    label = "onboardingStep",
                ) { shown ->
                    when (steps[shown]) {
                        OnboardingStep.Theme -> Column(Modifier.padding(vertical = 8.dp)) { ThemeSection() }
                        OnboardingStep.Storage -> StorageStep(storage.root, showNotWritable = storageReady == false)
                        OnboardingStep.Guides -> GuidesStep(
                            onRestoreBackup = {
                                // The picker's start folder is looked up off the UI thread first
                                if (!pickingBackup) {
                                    pickingBackup = true
                                    scope.launch {
                                        try {
                                            val file = pickBackupFile(window)
                                            if (file != null) {
                                                onComplete()
                                                // The restore's progress shows in Settings > Data and storage
                                                zoukan.desktop.ui.settings.openSettingsCategory(zoukan.desktop.ui.settings.SettingsCategory.Data)
                                                onOpenSettings()
                                                // Android's Restore backup screen: what to restore, and what the backup needs
                                                onOpenScreen(zoukan.desktop.ui.settings.RestoreBackupScreen(file.path))
                                            }
                                        } finally {
                                            pickingBackup = false
                                        }
                                    }
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

enum class OnboardingStep {
    Theme,
    Storage,
    Guides,
}

/**
 * Whether Zoukan can use [folder] for its storage: it is a writable folder, or it does not exist yet
 * and the nearest folder above it that does exist is writable. Creates nothing; the code that
 * writes to the folder creates it.
 */
internal fun storageFolderReady(folder: File): Boolean = runCatching {
    if (folder.exists()) {
        folder.isDirectory && folder.canWrite()
    } else {
        generateSequence(folder.parentFile) { it.parentFile }.firstOrNull { it.exists() }?.let { it.isDirectory && it.canWrite() } == true
    }
}.getOrDefault(false)

@Composable
private fun StorageStep(storageRoot: File, showNotWritable: Boolean) {
    Column(Modifier.padding(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            localized(DMR.strings.select_a_folder_where_zoukan_will),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(horizontal = 24.dp),
        )
        StorageLocationPreference()
        if (showNotWritable) {
            Text(
                localized(DMR.strings.storage_folder_not_writable, storageRoot.path),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = 24.dp),
            )
        }
    }
}

@Composable
private fun GuidesStep(onRestoreBackup: () -> Unit) {
    Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(localized(DMR.strings.new_to_zoukan_we_recommend_checking), style = MaterialTheme.typography.bodyMedium)
        Button(
            onClick = { runCatching { ExternalLinks.browse(GETTING_STARTED_URL) }.onFailure { Toasts.error(localized(DMR.strings.could_not_open_the_page), it) } },
            modifier = Modifier.fillMaxWidth(),
        ) { Text(localized(MR.strings.getting_started_guide)) }
        HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.onPrimaryContainer)
        Text(
            localized(DMR.strings.coming_from_komikku_mihon_tachiyomisy_or),
            style = MaterialTheme.typography.bodyMedium,
        )
        Button(onClick = onRestoreBackup, modifier = Modifier.fillMaxWidth()) { Text(localized(MR.strings.pref_restore_backup)) }
    }
}

/** Settings > Advanced > Onboarding guide: the setup again, over the app, as on Android. */
object Onboarding {
    val reopen = kotlinx.coroutines.flow.MutableStateFlow(false)
}

/** The setup reopened from Settings; it does not change whether the first run is finished. */
@Composable
fun ReopenedOnboarding(navigator: () -> Navigator?) {
    val open by Onboarding.reopen.collectAsState()
    val home = LocalHomeController.current
    if (open) {
        OnboardingScreen(
            onComplete = { Onboarding.reopen.value = false },
            onOpenSettings = { navigator()?.let { nav -> home?.openSettings(nav) ?: HomeScreen.openSettings(nav) } },
            onOpenScreen = { navigator()?.push(it) },
            onClose = { Onboarding.reopen.value = false },
        )
    }
}
