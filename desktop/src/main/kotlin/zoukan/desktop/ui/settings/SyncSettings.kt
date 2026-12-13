package zoukan.desktop.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.sync.SyncManager
import kotlinx.coroutines.launch
import tachiyomi.core.common.preference.Preference
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_cancel
import tachiyomi.i18n.action_ok
import tachiyomi.i18n.action_reset
import tachiyomi.i18n.action_save
import tachiyomi.i18n.app_settings
import tachiyomi.i18n.categories
import tachiyomi.i18n.chapters
import tachiyomi.i18n.history
import tachiyomi.i18n.kmk.KMR
import tachiyomi.i18n.kmk.web_dav
import tachiyomi.i18n.manga
import tachiyomi.i18n.off
import tachiyomi.i18n.password
import tachiyomi.i18n.source_settings
import tachiyomi.i18n.sy.SYMR
import tachiyomi.i18n.sy.pref_sync_api_key
import tachiyomi.i18n.sy.pref_sync_host
import tachiyomi.i18n.sy.pref_sync_now
import tachiyomi.i18n.sy.syncyomi
import tachiyomi.i18n.sy.update_1hour
import tachiyomi.i18n.sy.update_30min
import tachiyomi.i18n.track
import tachiyomi.i18n.update_12hour
import tachiyomi.i18n.update_3hour
import tachiyomi.i18n.update_48hour
import tachiyomi.i18n.update_6hour
import tachiyomi.i18n.username
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import zoukan.desktop.app.AppScope
import zoukan.desktop.compat.localized
import zoukan.desktop.ui.common.ConfirmDestructiveDialog
import zoukan.desktop.ui.common.collectAsState
import zoukan.desktop.ui.common.verticalScrollWithBar
import zoukan.i18n.desktop.DMR
import zoukan.i18n.desktop.automatic_sync
import zoukan.i18n.desktop.custom_details
import zoukan.i18n.desktop.data_sync
import zoukan.i18n.desktop.every_day
import zoukan.i18n.desktop.every_week
import zoukan.i18n.desktop.extension_repos
import zoukan.i18n.desktop.folder
import zoukan.i18n.desktop.last_synced
import zoukan.i18n.desktop.manually
import zoukan.i18n.desktop.never_synced
import zoukan.i18n.desktop.not_a_web_address
import zoukan.i18n.desktop.not_set
import zoukan.i18n.desktop.on_start_when_the_window_comes
import zoukan.i18n.desktop.plain_http_refused
import zoukan.i18n.desktop.plain_http_warning
import zoukan.i18n.desktop.private_settings_logins_keys
import zoukan.i18n.desktop.read_entries_outside_the_library
import zoukan.i18n.desktop.replace
import zoukan.i18n.desktop.replace_server_library
import zoukan.i18n.desktop.replace_server_library_summary
import zoukan.i18n.desktop.replace_server_library_warning
import zoukan.i18n.desktop.reset_sync_time_warning
import zoukan.i18n.desktop.reset_the_last_sync_time
import zoukan.i18n.desktop.saved_searches_and_feeds
import zoukan.i18n.desktop.server_url
import zoukan.i18n.desktop.sync_service
import zoukan.i18n.desktop.syncing
import zoukan.i18n.desktop.the_next_sync_uploads_this_library
import zoukan.i18n.desktop.what_to_sync
import zoukan.i18n.desktop.when_a_chapter_is_read
import zoukan.i18n.desktop.when_a_chapter_opens
import zoukan.i18n.desktop.when_the_window_comes_back
import zoukan.i18n.desktop.when_to_sync
import zoukan.i18n.desktop.when_zoukan_starts
import java.text.DateFormat
import java.util.Date

/** Settings > Data sync: SyncYomi or WebDAV, as on Android. Google Drive needs the app's OAuth secrets. */
fun LazyListScope.syncSettings() {
    settingsGroup(localized(DMR.strings.data_sync))
    item(key = "sync") { SyncSettingsSection() }
}

private val INTERVALS = listOf(
    0 to localized(DMR.strings.manually),
    30 to localized(SYMR.strings.update_30min),
    60 to localized(SYMR.strings.update_1hour),
    180 to localized(MR.strings.update_3hour),
    360 to localized(MR.strings.update_6hour),
    720 to localized(MR.strings.update_12hour),
    1440 to localized(DMR.strings.every_day),
    2880 to localized(MR.strings.update_48hour),
    10080 to localized(DMR.strings.every_week),
)

@Composable
private fun SyncSettingsSection() {
    val preferences = remember { Injekt.get<SyncPreferences>() }
    val manager = remember { Injekt.get<SyncManager>() }
    val service by preferences.syncService().collectAsState()
    val running by manager.running.collectAsState()
    val last by preferences.lastSyncTimestamp().collectAsState()
    var edit by remember { mutableStateOf<Pair<String, Preference<String>>?>(null) }
    var secret by remember { mutableStateOf(false) }
    var address by remember { mutableStateOf(false) }
    var whatDialog by remember { mutableStateOf(false) }
    var triggersDialog by remember { mutableStateOf(false) }

    Column {
        ChoicePreference(
            localized(DMR.strings.sync_service),
            preferences.syncService(),
            listOf(
                SyncManager.SyncService.NONE.value to localized(MR.strings.off),
                SyncManager.SyncService.SYNCYOMI.value to localized(SYMR.strings.syncyomi),
                SyncManager.SyncService.WEB_DAV.value to localized(KMR.strings.web_dav),
            ),
        )
        val syncService = SyncManager.SyncService.fromInt(service)
        when (syncService) {
            SyncManager.SyncService.SYNCYOMI -> {
                TextRow(localized(SYMR.strings.pref_sync_host), preferences.clientHost()) {
                    edit = it
                    secret = false
                    address = true
                }
                TextRow(localized(SYMR.strings.pref_sync_api_key), preferences.clientAPIKey(), hidden = true) {
                    edit = it
                    secret = true
                    address = false
                }
            }
            SyncManager.SyncService.WEB_DAV -> {
                TextRow(localized(DMR.strings.server_url), preferences.webDavUrl()) {
                    edit = it
                    secret = false
                    address = true
                }
                TextRow(localized(MR.strings.username), preferences.webDavUsername()) {
                    edit = it
                    secret = false
                    address = false
                }
                TextRow(localized(MR.strings.password), preferences.webDavPassword(), hidden = true) {
                    edit = it
                    secret = true
                    address = false
                }
                TextRow(localized(DMR.strings.folder), preferences.webDavFolder()) {
                    edit = it
                    secret = false
                    address = false
                }
            }
            else -> Unit
        }
        if (service != SyncManager.SyncService.NONE.value) {
            ChoicePreference(localized(DMR.strings.automatic_sync), preferences.syncInterval(), INTERVALS)
            SettingRow(localized(DMR.strings.what_to_sync), onClick = { whatDialog = true })
            SettingRow(localized(DMR.strings.when_to_sync), localized(DMR.strings.on_start_when_the_window_comes), onClick = { triggersDialog = true })
            SettingRow(
                if (running) localized(DMR.strings.syncing) else localized(SYMR.strings.pref_sync_now),
                if (last == 0L) localized(DMR.strings.never_synced) else localized(DMR.strings.last_synced, DateFormat.getDateTimeInstance().format(Date(last))),
                onClick = { if (!running) AppScope.launch { manager.syncData() } },
            )
            ResetSyncTimeRow { preferences.lastSyncTimestamp().set(0L) }
            ReplaceServerLibraryRow(enabled = !running) { AppScope.launch { manager.replaceServerLibrary() } }
        }
    }

    edit?.let { (title, preference) ->
        TextDialog(title, preference, secret, checkAddress = address, refusePlainHttp = true) { edit = null }
    }
    if (whatDialog) WhatDialog(preferences) { whatDialog = false }
    if (triggersDialog) TriggersDialog(preferences) { triggersDialog = false }
}

@Composable
private fun TextRow(title: String, preference: Preference<String>, hidden: Boolean = false, onClick: (Pair<String, Preference<String>>) -> Unit) {
    val value by preference.collectAsState()
    SettingRow(
        title,
        when {
            value.isEmpty() -> localized(DMR.strings.not_set)
            hidden -> "••••••••"
            else -> value
        },
        onClick = { onClick(title to preference) },
    )
}

/**
 * "Reset the last sync time": the next sync uploads this library over the server's copy, so it
 * asks first.
 */
@Composable
internal fun ResetSyncTimeRow(onReset: () -> Unit) {
    var confirming by remember { mutableStateOf(false) }
    SettingRow(
        localized(DMR.strings.reset_the_last_sync_time),
        localized(DMR.strings.the_next_sync_uploads_this_library),
        onClick = { confirming = true },
    )
    if (confirming) {
        ConfirmDestructiveDialog(
            title = localized(DMR.strings.reset_the_last_sync_time),
            text = localized(DMR.strings.reset_sync_time_warning),
            confirmLabel = localized(MR.strings.action_reset),
            onConfirm = onReset,
            onDismiss = { confirming = false },
        )
    }
}

/**
 * "Replace the server's library with this computer's": the way out of a library on the server that
 * cannot be read. What only the server holds (from devices that no longer sync) is lost; other
 * devices merge their own library into it again at their next sync. So it asks first and says so;
 * [onReplace] runs only on confirmation, and not while a sync runs ([enabled]).
 */
@Composable
internal fun ReplaceServerLibraryRow(enabled: Boolean, onReplace: () -> Unit) {
    var confirming by remember { mutableStateOf(false) }
    SettingRow(
        localized(DMR.strings.replace_server_library),
        localized(DMR.strings.replace_server_library_summary),
        enabled = enabled,
        onClick = { confirming = true },
    )
    if (confirming) {
        ConfirmDestructiveDialog(
            title = localized(DMR.strings.replace_server_library),
            text = localized(DMR.strings.replace_server_library_warning),
            confirmLabel = localized(DMR.strings.replace),
            onConfirm = onReplace,
            onDismiss = { confirming = false },
        )
    }
}

/**
 * Edits one text setting. With [checkAddress] the text must be an http(s) address; an unencrypted
 * http address to a public host is refused when [refusePlainHttp], else warned about.
 */
@Composable
internal fun TextDialog(
    title: String,
    preference: Preference<String>,
    secret: Boolean,
    checkAddress: Boolean = false,
    refusePlainHttp: Boolean = false,
    onDismiss: () -> Unit,
) {
    var text by remember { mutableStateOf(preference.get()) }
    val verdict = if (checkAddress) ServerAddress.check(text) else ServerAddress.Verdict.Ok
    val refused = verdict == ServerAddress.Verdict.Invalid || (refusePlainHttp && verdict == ServerAddress.Verdict.PlainHttp)
    val focus = remember { FocusRequester() }

    fun submitSave() {
        if (!refused) {
            preference.set(text.trim())
            onDismiss()
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
            Column {
                val fieldModifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focus)
                if (secret) {
                    DialogSecretField(
                        value = text,
                        onValueChange = { text = it },
                        modifier = fieldModifier,
                        isError = refused,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { submitSave() }),
                        onEnter = { if (!refused) submitSave() },
                    )
                } else {
                    OutlinedTextField(
                        text,
                        { text = it },
                        modifier = fieldModifier.onEnterAction(!refused, ::submitSave),
                        singleLine = true,
                        isError = refused,
                        keyboardOptions = KeyboardOptions(
                            keyboardType = if (checkAddress) KeyboardType.Uri else KeyboardType.Text,
                            imeAction = ImeAction.Done,
                        ),
                        keyboardActions = KeyboardActions(onDone = { submitSave() }),
                    )
                }
                AddressNote(verdict, refusePlainHttp)
            }
        },
        confirmButton = {
            TextButton(enabled = !refused, onClick = ::submitSave) { Text(localized(MR.strings.action_save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(localized(MR.strings.action_cancel)) } },
    )
}

/** The line under an address field: why it is refused, or that it is not encrypted. */
@Composable
internal fun AddressNote(verdict: ServerAddress.Verdict, refusePlainHttp: Boolean) {
    val (text, refused) = when {
        verdict == ServerAddress.Verdict.Invalid -> localized(DMR.strings.not_a_web_address) to true
        verdict == ServerAddress.Verdict.PlainHttp && refusePlainHttp -> localized(DMR.strings.plain_http_refused) to true
        verdict == ServerAddress.Verdict.PlainHttp -> localized(DMR.strings.plain_http_warning) to false
        else -> return
    }
    Text(
        text,
        color = if (refused) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.padding(top = 4.dp),
    )
}

@Composable
private fun CheckRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, onCheckedChange = onChange)
        Text(label)
    }
}

@Composable
private fun WhatDialog(preferences: SyncPreferences, onDismiss: () -> Unit) {
    var s by remember { mutableStateOf(preferences.getSyncSettings()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(localized(DMR.strings.what_to_sync)) },
        text = {
            Column(Modifier.verticalScrollWithBar()) {
                CheckRow(localized(MR.strings.manga), s.libraryEntries) { s = s.copy(libraryEntries = it) }
                CheckRow(localized(MR.strings.categories), s.categories) { s = s.copy(categories = it) }
                CheckRow(localized(MR.strings.chapters), s.chapters) { s = s.copy(chapters = it) }
                CheckRow(localized(MR.strings.track), s.tracking) { s = s.copy(tracking = it) }
                CheckRow(localized(MR.strings.history), s.history) { s = s.copy(history = it) }
                CheckRow(localized(DMR.strings.custom_details), s.customInfo) { s = s.copy(customInfo = it) }
                CheckRow(localized(DMR.strings.read_entries_outside_the_library), s.readEntries) { s = s.copy(readEntries = it) }
                CheckRow(localized(DMR.strings.saved_searches_and_feeds), s.savedSearchesFeeds) { s = s.copy(savedSearchesFeeds = it) }
                CheckRow(localized(MR.strings.app_settings), s.appSettings) { s = s.copy(appSettings = it) }
                CheckRow(localized(DMR.strings.extension_repos), s.extensionStores) { s = s.copy(extensionStores = it) }
                CheckRow(localized(MR.strings.source_settings), s.sourceSettings) { s = s.copy(sourceSettings = it) }
                CheckRow(localized(DMR.strings.private_settings_logins_keys), s.privateSettings) { s = s.copy(privateSettings = it) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                preferences.setSyncSettings(s)
                onDismiss()
            }) { Text(localized(MR.strings.action_ok)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(localized(MR.strings.action_cancel)) } },
    )
}

@Composable
private fun TriggersDialog(preferences: SyncPreferences, onDismiss: () -> Unit) {
    var t by remember { mutableStateOf(preferences.getSyncTriggerOptions()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(localized(DMR.strings.when_to_sync)) },
        text = {
            Column {
                CheckRow(localized(DMR.strings.when_zoukan_starts), t.syncOnAppStart) { t = t.copy(syncOnAppStart = it) }
                CheckRow(localized(DMR.strings.when_the_window_comes_back), t.syncOnAppResume) { t = t.copy(syncOnAppResume = it) }
                CheckRow(localized(DMR.strings.when_a_chapter_opens), t.syncOnChapterOpen) { t = t.copy(syncOnChapterOpen = it) }
                CheckRow(localized(DMR.strings.when_a_chapter_is_read), t.syncOnChapterRead) { t = t.copy(syncOnChapterRead = it) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                preferences.setSyncTriggerOptions(t)
                onDismiss()
            }) { Text(localized(MR.strings.action_ok)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(localized(MR.strings.action_cancel)) } },
    )
}
