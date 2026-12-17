package zoukan.desktop.ui.more

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.automirrored.outlined.Label
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.GetApp
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.NewReleases
import androidx.compose.material.icons.outlined.QueryStats
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.core.model.rememberScreenModel
import cafe.adriel.voyager.core.screen.Screen
import cafe.adriel.voyager.core.screen.ScreenKey
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.domain.ui.UiPreferences
import tachiyomi.core.common.Constants
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_settings
import tachiyomi.i18n.categories
import tachiyomi.i18n.downloaded_only_summary
import tachiyomi.i18n.history
import tachiyomi.i18n.kmk.KMR
import tachiyomi.i18n.kmk.option_label_library_update_errors
import tachiyomi.i18n.label_data_storage
import tachiyomi.i18n.label_download_queue
import tachiyomi.i18n.label_downloaded_only
import tachiyomi.i18n.label_help
import tachiyomi.i18n.label_recent_updates
import tachiyomi.i18n.label_stats
import tachiyomi.i18n.pref_category_about
import tachiyomi.i18n.pref_incognito_mode
import tachiyomi.i18n.pref_incognito_mode_summary
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import zoukan.desktop.app.DesktopPreferences
import zoukan.desktop.app.ExternalLinks
import zoukan.desktop.app.Toasts
import zoukan.desktop.compat.localized
import zoukan.desktop.download.DownloadManager
import zoukan.desktop.security.Incognito
import zoukan.desktop.tray.AppIcon
import zoukan.desktop.ui.category.CategoryScreen
import zoukan.desktop.ui.common.LazyColumn
import zoukan.desktop.ui.common.RowSwitch
import zoukan.desktop.ui.common.Spacing
import zoukan.desktop.ui.common.checkRow
import zoukan.desktop.ui.common.collectAsState
import zoukan.desktop.ui.downloads.DownloadsScreen
import zoukan.desktop.ui.history.HistoryScreenModel
import zoukan.desktop.ui.history.HistoryTab
import zoukan.desktop.ui.library.UpdateErrorsScreen
import zoukan.desktop.ui.settings.SettingsCategory
import zoukan.desktop.ui.settings.SettingsScreenModel
import zoukan.desktop.ui.settings.SettingsTab
import zoukan.desktop.ui.settings.launchRestartForUpdate
import zoukan.desktop.ui.settings.openSettingsCategory
import zoukan.desktop.ui.stats.StatsScreen
import zoukan.desktop.ui.updates.UpdatesScreenModel
import zoukan.desktop.ui.updates.UpdatesTab
import zoukan.desktop.update.UpdateStates
import zoukan.desktop.update.Updates
import zoukan.i18n.desktop.DMR
import zoukan.i18n.desktop.could_not_open_the_page
import zoukan.i18n.desktop.dismiss
import zoukan.i18n.desktop.paused_remaining
import zoukan.i18n.desktop.remaining
import zoukan.i18n.desktop.restart_to_update
import zoukan.i18n.desktop.update_ready_banner

/**
 * Android's More tab (MoreScreen): the app-wide switches, then the screens that have no tab of their
 * own, then Settings, About and Help.
 */
@Composable
fun MoreTab() {
    val navigator = LocalNavigator.currentOrThrow
    val preferences = remember { Injekt.get<DesktopPreferences>() }
    val incognito = remember { Injekt.get<Incognito>() }
    val ui = remember { Injekt.get<UiPreferences>() }
    val downloads = remember { Injekt.get<DownloadManager>() }
    val downloadedOnly by preferences.downloadedOnly().collectAsState()
    val incognitoMode by incognito.mode().collectAsState()
    val showUpdates by ui.showNavUpdates().collectAsState()
    val showHistory by ui.showNavHistory().collectAsState()
    val queue by downloads.queue.collectAsState()
    val running by downloads.running.collectAsState()

    LazyColumn(Modifier.fillMaxSize()) {
        item { LogoHeader() }
        item {
            MoreSwitch(
                icon = Icons.Outlined.CloudOff,
                title = localized(MR.strings.label_downloaded_only),
                subtitle = localized(MR.strings.downloaded_only_summary),
                checked = downloadedOnly,
                onCheckedChange = { preferences.downloadedOnly().set(it) },
            )
        }
        item {
            MoreSwitch(
                icon = Icons.Outlined.VisibilityOff,
                title = localized(MR.strings.pref_incognito_mode),
                subtitle = localized(MR.strings.pref_incognito_mode_summary),
                checked = incognitoMode,
                onCheckedChange = { incognito.mode().set(it) },
            )
        }
        item { HorizontalDivider(Modifier.centeredPageWidth()) }
        // Updates and History, when they are hidden from the rail, as SY's More tab
        if (!showUpdates) {
            item { MoreRow(Icons.Outlined.NewReleases, localized(MR.strings.label_recent_updates)) { navigator.push(UpdatesScreen) } }
        }
        if (!showHistory) {
            item { MoreRow(Icons.Outlined.History, localized(MR.strings.history)) { navigator.push(HistoryScreen) } }
        }
        item {
            val subtitle = when {
                queue.isEmpty() -> null
                running -> localized(DMR.strings.remaining, queue.size)
                else -> localized(DMR.strings.paused_remaining, queue.size)
            }
            MoreRow(Icons.Outlined.GetApp, localized(MR.strings.label_download_queue), subtitle) { navigator.push(DownloadsScreen) }
        }
        item { MoreRow(Icons.AutoMirrored.Outlined.Label, localized(MR.strings.categories)) { navigator.push(CategoryScreen) } }
        item { MoreRow(Icons.Outlined.QueryStats, localized(MR.strings.label_stats)) { navigator.push(StatsScreen) } }
        item { MoreRow(Icons.Outlined.ErrorOutline, localized(KMR.strings.option_label_library_update_errors)) { navigator.push(UpdateErrorsScreen) } }
        item {
            MoreRow(Icons.Outlined.Storage, localized(MR.strings.label_data_storage)) {
                openSettingsCategory(SettingsCategory.Data)
                navigator.push(SettingsScreen)
            }
        }
        item { HorizontalDivider(Modifier.centeredPageWidth()) }
        item { MoreRow(Icons.Outlined.Settings, localized(MR.strings.action_settings)) { navigator.push(SettingsScreen) } }
        item {
            MoreRow(Icons.Outlined.Info, localized(MR.strings.pref_category_about)) {
                openSettingsCategory(SettingsCategory.About)
                navigator.push(SettingsScreen)
            }
        }
        item {
            MoreRow(Icons.AutoMirrored.Outlined.HelpOutline, localized(MR.strings.label_help)) {
                runCatching { ExternalLinks.browse(Constants.URL_HELP) }.onFailure { Toasts.error(localized(DMR.strings.could_not_open_the_page), it) }
            }
        }
    }
}

/** Settings as a screen of its own, opened from More or with Ctrl/Cmd + comma. */
object SettingsScreen : Screen {
    private fun readResolve(): Any = SettingsScreen

    override val key: ScreenKey = "settings"

    @Composable
    override fun Content() {
        val model = rememberScreenModel { SettingsScreenModel() }
        SettingsTab(model)
    }
}

/** Updates opened from More, when the rail hides it. */
private object UpdatesScreen : Screen {
    private fun readResolve(): Any = UpdatesScreen

    override val key: ScreenKey = "more-updates"

    @Composable
    override fun Content() {
        val model = rememberScreenModel { UpdatesScreenModel() }
        UpdatesTab(model)
    }
}

/** History opened from More, when the rail hides it. */
private object HistoryScreen : Screen {
    private fun readResolve(): Any = HistoryScreen

    override val key: ScreenKey = "more-history"

    @Composable
    override fun Content() {
        val model = rememberScreenModel { HistoryScreenModel() }
        HistoryTab(model)
    }
}

private fun Modifier.centeredPageWidth(): Modifier =
    fillMaxWidth().wrapContentWidth(Alignment.CenterHorizontally).widthIn(max = Spacing.SettingsPageMaxWidth)

/** The app icon and name at the top of More, as Android's LogoHeader. */
@Composable
private fun LogoHeader() {
    val icon = remember { AppIcon.painter() }
    Column(Modifier.centeredPageWidth().fillMaxWidth()) {
        Column(
            Modifier.fillMaxWidth().padding(vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Image(icon, contentDescription = null, modifier = Modifier.size(64.dp))
            Text("Zoukan", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Medium)
        }
        HorizontalDivider()
    }
}

@Composable
private fun MoreRow(icon: ImageVector, title: String, subtitle: String? = null, onClick: () -> Unit) {
    MoreItem(icon, title, subtitle, Modifier.clickable(onClick = onClick)) {}
}

@Composable
private fun MoreSwitch(icon: ImageVector, title: String, subtitle: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    MoreItem(icon, title, subtitle, Modifier.checkRow(checked, role = Role.Switch, onChange = onCheckedChange)) {
        RowSwitch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun MoreItem(
    icon: ImageVector,
    title: String,
    subtitle: String?,
    modifier: Modifier,
    trailing: @Composable () -> Unit,
) {
    Row(
        Modifier.centeredPageWidth().then(modifier).fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(24.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (subtitle != null) {
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        trailing()
    }
}

/**
 * The bars Android shows above every screen while downloaded-only or incognito mode is on
 * (AppStateBanners).
 */
@Composable
fun AppStateBanners(modifier: Modifier = Modifier) {
    val preferences = remember { Injekt.get<DesktopPreferences>() }
    val incognito = remember { Injekt.get<Incognito>() }
    val downloadedOnly by preferences.downloadedOnly().collectAsState()
    val incognitoMode by incognito.mode().collectAsState()
    val updateState by Updates.state.collectAsState()
    val updatesInstalling by Updates.installing.collectAsState()
    var dismissedVersion by remember { mutableStateOf<String?>(null) }
    var restartStarting by remember { mutableStateOf(false) }
    Column(modifier.fillMaxWidth()) {
        if (downloadedOnly) {
            Banner(localized(MR.strings.label_downloaded_only), MaterialTheme.colorScheme.tertiary, MaterialTheme.colorScheme.onTertiary)
        }
        if (incognitoMode) {
            Banner(localized(MR.strings.pref_incognito_mode), MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.onPrimary)
        }
        val ready = updateState as? UpdateStates.State.ReadyToRestart
        if (ready != null && dismissedVersion != ready.version.toString()) {
            UpdateReadyBanner(
                ready = ready,
                restarting = restartStarting || updatesInstalling,
                onRestart = {
                    launchRestartForUpdate(
                        ready.version,
                        isStarting = { restartStarting },
                        setStarting = { restartStarting = it },
                    )
                },
                onDismiss = { dismissedVersion = ready.version.toString() },
            )
        }
    }
}

@Composable
private fun UpdateReadyBanner(
    ready: UpdateStates.State.ReadyToRestart,
    restarting: Boolean,
    onRestart: () -> Unit,
    onDismiss: () -> Unit,
) {
    val versionLabel = ready.release.name.removePrefix("Zoukan ").trim().ifEmpty { ready.version.toString() }
    Surface(
        color = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                localized(DMR.strings.update_ready_banner, versionLabel),
                style = MaterialTheme.typography.labelLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = onRestart,
                enabled = !restarting,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onPrimaryContainer),
                modifier = Modifier.testTag("banner-restart-update"),
            ) {
                Text(localized(DMR.strings.restart_to_update))
            }
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.testTag("banner-dismiss-update"),
            ) {
                Icon(Icons.Outlined.Close, contentDescription = localized(DMR.strings.dismiss))
            }
        }
    }
}

@Composable
private fun Banner(text: String, color: Color, contentColor: Color) {
    Surface(color = color, contentColor = contentColor, modifier = Modifier.fillMaxWidth()) {
        Text(
            text,
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(vertical = 4.dp).fillMaxWidth(),
            textAlign = TextAlign.Center,
        )
    }
}
