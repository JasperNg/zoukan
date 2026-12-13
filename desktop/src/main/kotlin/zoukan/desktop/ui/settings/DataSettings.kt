package zoukan.desktop.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.backup.service.BackupPreferences
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_cancel
import tachiyomi.i18n.action_ok
import tachiyomi.i18n.action_reset
import tachiyomi.i18n.action_save
import tachiyomi.i18n.artist
import tachiyomi.i18n.author
import tachiyomi.i18n.available_disk_space_info
import tachiyomi.i18n.cache_delete_error
import tachiyomi.i18n.export
import tachiyomi.i18n.file_select_backup
import tachiyomi.i18n.label_backup
import tachiyomi.i18n.label_data_storage
import tachiyomi.i18n.library_exported
import tachiyomi.i18n.library_list
import tachiyomi.i18n.lock_never
import tachiyomi.i18n.migration_dialog_what_to_include
import tachiyomi.i18n.off
import tachiyomi.i18n.pref_auto_clear_chapter_cache
import tachiyomi.i18n.pref_backup_interval
import tachiyomi.i18n.pref_clear_chapter_cache
import tachiyomi.i18n.pref_create_backup
import tachiyomi.i18n.pref_restore_backup
import tachiyomi.i18n.pref_storage_location
import tachiyomi.i18n.pref_storage_location_info
import tachiyomi.i18n.pref_storage_usage
import tachiyomi.i18n.requires_app_restart
import tachiyomi.i18n.sy.SYMR
import tachiyomi.i18n.sy.update_1hour
import tachiyomi.i18n.title
import tachiyomi.i18n.update_12hour
import tachiyomi.i18n.update_24hour
import tachiyomi.i18n.update_3hour
import tachiyomi.i18n.update_48hour
import tachiyomi.i18n.update_6hour
import tachiyomi.i18n.update_weekly
import tachiyomi.i18n.used_cache
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import zoukan.desktop.DataFolderLocation
import zoukan.desktop.DataFolderSource
import zoukan.desktop.Platform
import zoukan.desktop.ZoukanDirs
import zoukan.desktop.app.AppScope
import zoukan.desktop.app.FileRequest
import zoukan.desktop.app.SystemEffects
import zoukan.desktop.app.Toasts
import zoukan.desktop.backup.AutoBackup
import zoukan.desktop.compat.localized
import zoukan.desktop.compat.localizedPlural
import zoukan.desktop.download.DownloadManager
import zoukan.desktop.storage.StorageFolderPrivacy
import zoukan.desktop.storage.ZoukanStorage
import zoukan.desktop.ui.LocalWindow
import zoukan.desktop.ui.common.RowCheckbox
import zoukan.desktop.ui.common.Spacing
import zoukan.desktop.ui.common.checkRow
import zoukan.desktop.ui.common.collectAsState
import zoukan.i18n.desktop.DMR
import zoukan.i18n.desktop.backs_up_the_library_categories_history
import zoukan.i18n.desktop.backup_info
import zoukan.i18n.desktop.cache_cleared_files_deleted
import zoukan.i18n.desktop.choose_the_data_folder
import zoukan.i18n.desktop.clear_cover_cache
import zoukan.i18n.desktop.could_not_change_data_folder
import zoukan.i18n.desktop.could_not_export_the_library
import zoukan.i18n.desktop.could_not_leave_storage_folder_out_of_time_machine
import zoukan.i18n.desktop.cover_cache_cleared
import zoukan.i18n.desktop.covers_download_again_when_shown
import zoukan.i18n.desktop.data_folder
import zoukan.i18n.desktop.data_folder_change_warning
import zoukan.i18n.desktop.data_folder_has_database
import zoukan.i18n.desktop.data_folder_info
import zoukan.i18n.desktop.data_folder_inside_current
import zoukan.i18n.desktop.data_folder_is_synced
import zoukan.i18n.desktop.data_folder_may_be_synced
import zoukan.i18n.desktop.data_folder_override_note
import zoukan.i18n.desktop.data_folder_pending
import zoukan.i18n.desktop.data_folder_pending_portable
import zoukan.i18n.desktop.data_folder_portable_active
import zoukan.i18n.desktop.data_folder_portable_note
import zoukan.i18n.desktop.data_folder_secret_store_note
import zoukan.i18n.desktop.export_library
import zoukan.i18n.desktop.install_missing_extensions
import zoukan.i18n.desktop.install_missing_extensions_summary
import zoukan.i18n.desktop.leave_storage_folder_out_of_time_machine
import zoukan.i18n.desktop.leave_storage_folder_out_of_time_machine_summary
import zoukan.i18n.desktop.open_the_automatic_backup_folder
import zoukan.i18n.desktop.open_the_backup_folder
import zoukan.i18n.desktop.open_the_data_folder
import zoukan.i18n.desktop.open_the_downloads_folder
import zoukan.i18n.desktop.open_the_local_source_folder
import zoukan.i18n.desktop.open_the_old_folder
import zoukan.i18n.desktop.put_a_folder_per_entry_here
import zoukan.i18n.desktop.storage_change_warning
import zoukan.i18n.desktop.storage_folder_has_downloads
import zoukan.i18n.desktop.storage_folder_is_synced
import zoukan.i18n.desktop.storage_folder_may_be_synced
import zoukan.i18n.desktop.storage_folder_not_writable
import zoukan.i18n.desktop.storage_folder_unavailable
import zoukan.i18n.desktop.the_newest_are_kept_they_are
import zoukan.i18n.desktop.use_app_folder
import java.io.File

/**
 * Settings > Data and storage, as the Android app's SettingsDataScreen: the storage location,
 * backup and restore, storage usage and the chapter cache, and the library list export. Sync is
 * in its own group (SyncSettings), as on Android it follows these.
 */
fun LazyListScope.dataSettings() {
    settingsGroup(localized(MR.strings.label_data_storage))
    item(key = "data-storage-location") { StorageLocationPreference() }
    item(key = "data-storage-unavailable") { StorageUnavailableBanner() }
    item(key = "data-storage-cloud-sync") { StorageCloudSyncWarning() }
    item(key = "data-storage-info") { InfoText(localized(MR.strings.pref_storage_location_info)) }
    item(key = "data-open-downloads") {
        val storage = remember { Injekt.get<ZoukanStorage>() }
        SettingRow(localized(DMR.strings.open_the_downloads_folder), onClick = { openFolder(storage.downloads) })
    }
    item(key = "data-open-local") {
        val storage = remember { Injekt.get<ZoukanStorage>() }
        SettingRow(
            localized(DMR.strings.open_the_local_source_folder),
            localized(DMR.strings.put_a_folder_per_entry_here),
            onClick = { openFolder(storage.local) },
        )
    }
    if (Platform.current == Platform.MACOS) {
        item(key = "data-storage-time-machine") {
            val storage = remember { Injekt.get<ZoukanStorage>() }
            SwitchPreference(
                localized(DMR.strings.leave_storage_folder_out_of_time_machine),
                storage.excludeFromTimeMachine,
                localized(DMR.strings.leave_storage_folder_out_of_time_machine_summary),
            )
        }
        item(key = "data-storage-time-machine-failed") {
            val storage = remember { Injekt.get<ZoukanStorage>() }
            val privacy = remember { Injekt.get<StorageFolderPrivacy>() }
            val on by storage.excludeFromTimeMachine.collectAsState()
            val applied by privacy.timeMachineApplied.collectAsState()
            StoragePrivacyFailure(on && !applied, localized(DMR.strings.could_not_leave_storage_folder_out_of_time_machine))
        }
    }

    settingsGroup(localized(MR.strings.label_backup))
    item(key = "data-backup-buttons") { BackupButtons() }
    item(key = "data-install-missing-extensions") {
        val navigator = LocalNavigator.currentOrThrow
        SettingRow(
            localized(DMR.strings.install_missing_extensions),
            localized(DMR.strings.install_missing_extensions_summary),
            onClick = { navigator.push(MissingExtensionsScreen) },
        )
    }
    item(key = "data-backup-interval") {
        val preferences = remember { Injekt.get<BackupPreferences>() }
        ChoicePreference(
            localized(MR.strings.pref_backup_interval),
            preferences.backupInterval(),
            listOf(
                0 to localized(MR.strings.off),
                1 to localized(SYMR.strings.update_1hour),
                3 to localized(MR.strings.update_3hour),
                6 to localized(MR.strings.update_6hour),
                12 to localized(MR.strings.update_12hour),
                24 to localized(MR.strings.update_24hour),
                48 to localized(MR.strings.update_48hour),
                168 to localized(MR.strings.update_weekly),
            ),
        )
    }
    item(key = "data-backup-info") {
        val preferences = remember { Injekt.get<BackupPreferences>() }
        val last by preferences.lastAutoBackupTimestamp().collectAsState()
        InfoText(
            localized(
                DMR.strings.backup_info,
                if (last > 0) zoukan.desktop.ui.manga.formatDateTime(last) else localized(MR.strings.lock_never),
            ),
        )
    }
    item(key = "data-backup-folder") {
        val dirs = remember { Injekt.get<ZoukanDirs>() }
        SettingRow(localized(DMR.strings.open_the_backup_folder), onClick = { openFolder(dirs.backups) })
    }
    item(key = "data-auto-backup-folder") {
        val storage = remember { Injekt.get<ZoukanStorage>() }
        SettingRow(
            localized(DMR.strings.open_the_automatic_backup_folder),
            localized(DMR.strings.the_newest_are_kept_they_are, AutoBackup.MAX_AUTO_BACKUPS),
            onClick = { openFolder(storage.autoBackups) },
        )
    }

    settingsGroup(localized(MR.strings.pref_storage_usage))
    item(key = "data-storage-usage") { StorageUsage() }
    item(key = "data-chapter-cache") { ChapterCachePreference() }
    item(key = "data-auto-clear-cache") {
        val preferences = remember { Injekt.get<LibraryPreferences>() }
        SwitchPreference(localized(MR.strings.pref_auto_clear_chapter_cache), preferences.autoClearChapterCache())
    }
    item(key = "data-cover-cache") { ClearCoverCachePreference() }
    item(key = "data-folder") { DataFolderPreference() }
    item(key = "data-open-folder") {
        val dirs = remember { Injekt.get<ZoukanDirs>() }
        SettingRow(localized(DMR.strings.open_the_data_folder), onClick = { openFolder(dirs.root) })
    }
    item(key = "data-folder-info") { InfoText(localized(DMR.strings.data_folder_info)) }

    settingsGroup(localized(MR.strings.export))
    item(key = "data-export") { ExportLibraryPreference() }
}

private data class PendingDataFolderChange(
    val target: File?,
    val newRoot: File,
    val hasDatabase: Boolean,
    val isPortable: Boolean,
)

/** Configurable data folder location (custom folder or portable mode next to Zoukan). */
@Composable
internal fun DataFolderPreference(
    dirs: ZoukanDirs = remember { Injekt.get() },
    controller: DataSettingsController = remember(dirs) { DataSettingsController(dirs) },
) {
    val window = LocalWindow.current?.window
    val scope = rememberCoroutineScope()
    var state by remember(controller) { mutableStateOf<DataFolderState?>(null) }
    var busy by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<PendingDataFolderChange?>(null) }
    LaunchedEffect(controller) {
        state = controller.readDataFolderState()
    }

    fun applyChange(target: File?, toastRestart: Boolean) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                controller.applyDataFolder(target)
                    .onSuccess { updated ->
                        state = updated
                        if (toastRestart) Toasts.show(localized(MR.strings.requires_app_restart))
                    }
                    .onFailure { error ->
                        Toasts.error(localized(DMR.strings.could_not_change_data_folder), error)
                    }
            } finally {
                busy = false
            }
        }
    }

    fun beginCheck(target: File?, newRoot: File) {
        val snapshot = state ?: return
        if (busy) return
        busy = true
        scope.launch {
            try {
                when (val result = controller.prepareDataFolderChange(target, newRoot, snapshot)) {
                    DataFolderCheckResult.Unchanged -> Unit
                    DataFolderCheckResult.RevertPending -> {
                        controller.applyDataFolder(target)
                            .onSuccess { updated -> state = updated }
                            .onFailure { error ->
                                Toasts.error(localized(DMR.strings.could_not_change_data_folder), error)
                            }
                    }
                    is DataFolderCheckResult.Confirm -> {
                        pending = PendingDataFolderChange(
                            target = result.target,
                            newRoot = result.newRoot,
                            hasDatabase = result.hasDatabase,
                            isPortable = result.isPortable,
                        )
                    }
                    DataFolderCheckResult.NotWritable ->
                        Toasts.show(localized(DMR.strings.storage_folder_not_writable, newRoot.path))
                    DataFolderCheckResult.InsideCurrent ->
                        Toasts.show(localized(DMR.strings.data_folder_inside_current))
                }
            } finally {
                busy = false
            }
        }
    }

    val current = state
    val subtitle = remember(dirs, current) {
        val note = when {
            current == null -> null
            current.source == DataFolderSource.OVERRIDE -> localized(DMR.strings.data_folder_override_note)
            current.source == DataFolderSource.PORTABLE -> localized(DMR.strings.data_folder_portable_active)
            current.hasPendingChange && current.nextSource == DataFolderSource.PORTABLE ->
                localized(DMR.strings.data_folder_pending_portable, current.nextRoot.path)
            current.hasPendingChange ->
                localized(DMR.strings.data_folder_pending, current.nextRoot.path)
            else -> null
        }
        if (note != null) "${dirs.root.absolutePath}\n$note" else dirs.root.absolutePath
    }
    val canChange = current?.canChange == true

    SettingRow(
        title = localized(DMR.strings.data_folder),
        subtitle = subtitle,
        enabled = current?.canChange != false,
        onClick = if (canChange) {
            {
                val snapshot = state
                if (snapshot != null && !busy) {
                    chooseFolder(window, snapshot.pickerStart, localized(DMR.strings.choose_the_data_folder))?.let { picked ->
                        if (scope.isActive) beginCheck(target = picked, newRoot = picked)
                    }
                }
            }
        } else {
            null
        },
    ) {
        if (current != null && (current.canUsePortable || current.canReset)) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                val portableDir = current.portableDir
                if (current.canUsePortable && portableDir != null) {
                    TextButton(enabled = !busy, onClick = { beginCheck(target = portableDir, newRoot = portableDir) }) {
                        Text(localized(DMR.strings.use_app_folder))
                    }
                }
                if (current.canReset) {
                    TextButton(enabled = !busy, onClick = { beginCheck(target = null, newRoot = current.defaultRoot) }) {
                        Text(localized(MR.strings.action_reset))
                    }
                }
            }
        }
    }

    pending?.let { change ->
        DataFolderChangeDialog(
            currentRoot = dirs.root,
            newRoot = change.newRoot,
            hasDatabase = change.hasDatabase,
            isPortable = change.isPortable,
            cloudSync = remember(change.newRoot) { cloudSyncOf(change.newRoot) },
            onOpenCurrent = { openFolder(dirs.root) },
            onConfirm = { applyChange(change.target, toastRestart = true) },
            onDismiss = { pending = null },
        )
    }
}

/**
 * Asked before changing the data folder for the next start: nothing in the current folder is moved,
 * so existing files stay where they are until the user copies them or restores a backup.
 */
@Composable
internal fun DataFolderChangeDialog(
    currentRoot: File,
    newRoot: File,
    hasDatabase: Boolean,
    isPortable: Boolean = false,
    cloudSync: StorageLocation.CloudSync? = null,
    onOpenCurrent: () -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(localized(DMR.strings.data_folder)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(newRoot.path, style = MaterialTheme.typography.bodySmall)
                Text(localized(DMR.strings.data_folder_change_warning, currentRoot.path))
                if (isPortable) Text(localized(DMR.strings.data_folder_portable_note))
                if (hasDatabase) Text(localized(DMR.strings.data_folder_has_database))
                Text(
                    localized(DMR.strings.data_folder_secret_store_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                cloudSync?.let { Text(dataCloudSyncMessage(it), color = MaterialTheme.colorScheme.error) }
                TextButton(onClick = onOpenCurrent) { Text(localized(DMR.strings.open_the_data_folder)) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onDismiss()
                onConfirm()
            }) { Text(localized(MR.strings.action_ok)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(localized(MR.strings.action_cancel)) } },
    )
}

private fun dataCloudSyncMessage(sync: StorageLocation.CloudSync): String = when (sync) {
    StorageLocation.CloudSync.SYNCED -> localized(DMR.strings.data_folder_is_synced)
    StorageLocation.CloudSync.MAYBE_SYNCED -> localized(DMR.strings.data_folder_may_be_synced)
}

/** Android's "Storage location": the folder for downloads, the local source and automatic backups. */
@Composable
internal fun StorageLocationPreference(
    dirs: ZoukanDirs = remember { Injekt.get() },
    controller: DataSettingsController = remember(dirs) { DataSettingsController(dirs) },
    storage: ZoukanStorage = remember { Injekt.get() },
) {
    val window = LocalWindow.current?.window
    val folder by storage.folderPreference.collectAsState()
    val scope = rememberCoroutineScope()
    // The folder asked for ("" for the data folder) and what is in it, waiting for the user's answer
    var pending by remember { mutableStateOf<Pair<String, StorageLocation.Verdict.Ok>?>(null) }
    var busy by remember { mutableStateOf(false) }
    SettingRow(
        localized(MR.strings.pref_storage_location),
        // Read again when the setting changes
        remember(folder) { storage.root.path },
        enabled = !busy,
        onClick = {
            if (busy) return@SettingRow
            busy = true
            val picked = try {
                chooseFolder(window, storage.root)
            } catch (t: Throwable) {
                busy = false
                throw t
            }
            if (!scope.isActive || picked == null) {
                busy = false
                return@SettingRow
            }
            scope.launch {
                try {
                    // The folder may be on a network drive
                    when (val verdict = controller.checkStorageFolder(picked)) {
                        is StorageLocation.Verdict.Ok -> pending = picked.path to verdict
                        StorageLocation.Verdict.NotWritable -> Toasts.show(localized(DMR.strings.storage_folder_not_writable, picked.path))
                    }
                } finally {
                    busy = false
                }
            }
        },
    ) {
        if (folder.isNotBlank()) {
            TextButton(enabled = !busy, onClick = {
                if (busy) return@TextButton
                busy = true
                scope.launch {
                    try {
                        val hasDownloads = controller.hasDefaultStorageDownloads()
                        pending = "" to StorageLocation.Verdict.Ok(hasDownloads)
                    } finally {
                        busy = false
                    }
                }
            }) { Text(localized(MR.strings.action_reset)) }
        }
    }
    pending?.let { (path, verdict) ->
        val newRoot = if (path.isBlank()) dirs.root else File(path)
        StorageChangeDialog(
            oldRoot = storage.root,
            newRoot = newRoot,
            hasDownloads = verdict.hasDownloads,
            cloudSync = remember(newRoot) { cloudSyncOf(newRoot) },
            onOpenOld = { openFolder(storage.root) },
            onConfirm = { controller.applyStorageFolder(storage, path) { Injekt.get<DownloadManager>().invalidateCache() } },
            onDismiss = { pending = null },
        )
    }
}

/**
 * Asked before the storage folder changes: nothing in the old folder is moved, so its downloads,
 * local entries and automatic backups stay there and show as not downloaded until the user moves
 * them or switches back. A button opens the old folder.
 */
@Composable
internal fun StorageChangeDialog(
    oldRoot: File,
    newRoot: File,
    hasDownloads: Boolean,
    cloudSync: StorageLocation.CloudSync? = null,
    onOpenOld: () -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(localized(MR.strings.pref_storage_location)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(newRoot.path, style = MaterialTheme.typography.bodySmall)
                Text(localized(DMR.strings.storage_change_warning, oldRoot.path))
                if (hasDownloads) Text(localized(DMR.strings.storage_folder_has_downloads))
                cloudSync?.let { Text(cloudSyncMessage(it), color = MaterialTheme.colorScheme.error) }
                TextButton(onClick = onOpenOld) { Text(localized(DMR.strings.open_the_old_folder)) }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                onDismiss()
                onConfirm()
            }) { Text(localized(MR.strings.action_ok)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(localized(MR.strings.action_cancel)) } },
    )
}

/** Android's Create backup and Restore backup buttons, side by side. */
@Composable
internal fun BackupButtons() {
    val dirs = remember { Injekt.get<ZoukanDirs>() }
    val controller = remember(dirs) { DataSettingsController(dirs) }
    val window = LocalWindow.current?.window
    val status by backupStatusFlow.collectAsState()
    val navigator = LocalNavigator.currentOrThrow
    val scope = rememberCoroutineScope()
    // The restore picker is being opened: its start folder is looked up first
    var picking by remember { mutableStateOf(false) }
    val canStart = controller.canStartBackupOrRestore(status)
    Column(Modifier.fillMaxWidth().padding(horizontal = Spacing.SettingsRowInset, vertical = 8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = { navigator.push(CreateBackupScreen) }, enabled = canStart, modifier = Modifier.weight(1f)) {
                Text(localized(MR.strings.pref_create_backup))
            }
            OutlinedButton(
                onClick = {
                    // A second click can land before the recomposition that disables the button
                    if (!picking) {
                        scope.launchPickedFile(
                            onPicking = { picking = it },
                            pick = { pickBackupFile(window, dirs) },
                            onPicked = { navigator.push(RestoreBackupScreen(it.path)) },
                        )
                    }
                },
                enabled = canStart && !picking,
                modifier = Modifier.weight(1f),
            ) { Text(localized(MR.strings.pref_restore_backup)) }
        }
        Spacer(Modifier.height(4.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (status != null) {
                CircularProgressIndicator(Modifier.size(16.dp))
                Spacer(Modifier.width(8.dp))
            }
            Text(
                status ?: localized(DMR.strings.backs_up_the_library_categories_history, dirs.backups),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * Runs a modal file [pick] on this scope, guarding the post-pick [onPicked] action with [isActive]
 * so locking or disposing the screen while the native picker is open does not touch a stale
 * navigator or start work after leaving the screen.
 */
internal fun CoroutineScope.launchPickedFile(
    onPicking: (Boolean) -> Unit,
    pick: suspend () -> File?,
    onPicked: (File) -> Unit,
) {
    onPicking(true)
    launch {
        try {
            val file = pick()
            if (!isActive || file == null) return@launch
            onPicked(file)
        } finally {
            onPicking(false)
        }
    }
}

/**
 * Asks for a backup file to restore, as Android's restore picker; null when none was chosen. The
 * file then opens in [RestoreBackupScreen]. The first-run setup uses it too.
 */
internal suspend fun pickBackupFile(
    window: java.awt.Window?,
    dirs: ZoukanDirs = Injekt.get(),
    storage: ZoukanStorage = Injekt.get(),
): File? {
    // Off the UI thread: a sleeping external drive or network share would freeze the window
    val start = backupPickerStart(dirs.backups, automatic = { if (storage.isAvailable) storage.autoBackups else null })
    return SystemEffects.current.pickFile(
        FileRequest(window, localized(MR.strings.file_select_backup), save = false, directory = start) { name ->
            isBackupName(name)
        },
    )
}

private fun isBackupName(name: String) = name.endsWith(".tachibk") || name.endsWith(".proto.gz")

/**
 * [backupPickerFolder] on [io], waiting at most [timeoutMillis]: a storage folder that does not
 * answer by then (a sleeping drive, a network share) or fails gives the app's own backups folder
 * ([manual]). A lookup still blocked is left to finish on its own; its answer is dropped.
 */
internal suspend fun backupPickerStart(
    manual: File,
    automatic: () -> File?,
    timeoutMillis: Long = BACKUP_PICKER_LOOKUP_MILLIS,
    io: CoroutineDispatcher = Dispatchers.IO,
): File {
    // Not a child of the caller: waiting for a call blocked in the OS is what the bound is for
    val lookup = CoroutineScope(io).async { backupPickerFolder(manual, automatic()) }
    return try {
        withTimeoutOrNull(timeoutMillis) { lookup.await() } ?: manual.also { lookup.cancel() }
    } catch (e: CancellationException) {
        lookup.cancel()
        throw e
    } catch (e: Exception) {
        logcat.logcat("DataSettings", LogPriority.WARN) { "Could not look for backups in the storage folder: ${e.message}" }
        manual
    }
}

private const val BACKUP_PICKER_LOOKUP_MILLIS = 2_000L

/**
 * Where the restore picker opens: the app's own backups folder ([manual]), or the storage folder's
 * automatic backups ([automatic], null when the storage folder is missing) when only that one holds
 * backups, as a storage folder copied from the Android app does. Only reads the folders.
 */
internal fun backupPickerFolder(manual: File, automatic: File?): File {
    fun holdsBackups(dir: File) = dir.listFiles().orEmpty().any { it.isFile && isBackupName(it.name) }
    return if (automatic != null && !holdsBackups(manual) && holdsBackups(automatic)) automatic else manual
}

/**
 * Shown while the chosen storage folder is missing, for example on a drive that is not connected.
 * Downloads, automatic backups and the local source then save nothing until it is back or another
 * folder is chosen.
 */
@Composable
private fun StorageUnavailableBanner() {
    val storage = remember { Injekt.get<ZoukanStorage>() }
    val folder by storage.folderPreference.collectAsState()
    // Checked when the page opens and when the folder changes. No polling loop: an endless delay
    // loop keeps Compose UI tests from going idle
    val available by produceState(true, folder) { value = withContext(Dispatchers.IO) { storage.isAvailable } }
    if (!available) {
        Text(
            localized(DMR.strings.storage_folder_unavailable, storage.root.path),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.SettingsRowInset, vertical = 8.dp),
        )
    }
}

/**
 * Under a macOS privacy switch: shown while its setting is on but the last attempt to apply it
 * failed (see StorageFolderPrivacy), for example when the storage folder cannot be reached. Comes
 * from the attempt itself, not the log, so it shows in incognito too.
 */
@Composable
internal fun StoragePrivacyFailure(failed: Boolean, message: String) {
    if (!failed) return
    Text(
        message,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.SettingsRowInset, vertical = 8.dp),
    )
}

/** On macOS, how the storage folder at [root] may be synced to the cloud; null elsewhere or when it is not. */
private fun cloudSyncOf(root: File): StorageLocation.CloudSync? =
    if (Platform.current == Platform.MACOS) StorageLocation.cloudSync(root, File(System.getProperty("user.home"))) else null

private fun cloudSyncMessage(sync: StorageLocation.CloudSync): String = when (sync) {
    StorageLocation.CloudSync.SYNCED -> localized(DMR.strings.storage_folder_is_synced)
    StorageLocation.CloudSync.MAYBE_SYNCED -> localized(DMR.strings.storage_folder_may_be_synced)
}

/**
 * Shown on macOS while the storage folder is in iCloud Drive or another synced folder, or in
 * Desktop or Documents, which iCloud may sync. A warning only: the folder stays in use.
 */
@Composable
private fun StorageCloudSyncWarning() {
    val storage = remember { Injekt.get<ZoukanStorage>() }
    val folder by storage.folderPreference.collectAsState()
    val sync = remember(folder) { cloudSyncOf(storage.root) } ?: return
    Text(
        cloudSyncMessage(sync),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier.fillMaxWidth().padding(horizontal = Spacing.SettingsRowInset, vertical = 8.dp),
    )
}

/** Shared busy guard across long-running Data settings actions launched on [AppScope]. */
internal val dataActionBusy = MutableStateFlow(false)
private val chapterCacheVersion = MutableStateFlow(0)

private inline fun launchDataTask(name: String, crossinline block: suspend () -> Unit) {
    if (!dataActionBusy.compareAndSet(false, true)) return
    val job = AppScope.launch(CoroutineName(name)) {
        block()
    }
    job.invokeOnCompletion { dataActionBusy.value = false }
}

/** Incremented after cache clears so [StorageUsage] refreshes disk space on IO. */
internal val storageUsageVersion = MutableStateFlow(0)

/** Android's StorageInfo: the storage location's disk, used and free. */
@Composable
private fun StorageUsage() {
    val storage = remember { Injekt.get<ZoukanStorage>() }
    val folder by storage.folderPreference.collectAsState()
    // Never created here: a chosen folder that is missing is a disconnected drive (StorageUnavailableBanner)
    val root = remember(folder) { storage.root }
    val refresh by storageUsageVersion.collectAsState()
    val space by produceState(0L to 0L, root, refresh) {
        value = withContext(Dispatchers.IO) { root.totalSpace to root.usableSpace }
    }
    val (total, available) = space
    Column(Modifier.fillMaxWidth().padding(horizontal = Spacing.SettingsRowInset, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(root.absolutePath, style = MaterialTheme.typography.bodyMedium)
        LinearProgressIndicator(
            progress = { if (total > 0) 1 - available / total.toFloat() else 0f },
            modifier = Modifier.clip(MaterialTheme.shapes.small).fillMaxWidth().height(12.dp),
        )
        Text(
            localized(MR.strings.available_disk_space_info, formatSize(available), formatSize(total)),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
internal fun ClearCoverCachePreference(
    dirs: ZoukanDirs = remember { Injekt.get() },
    controller: DataSettingsController = remember(dirs) { DataSettingsController(dirs) },
) {
    val busy by dataActionBusy.collectAsState()
    SettingRow(
        localized(DMR.strings.clear_cover_cache),
        localized(DMR.strings.covers_download_again_when_shown),
        enabled = !busy,
        onClick = {
            launchDataTask("ClearCoverCache") {
                controller.clearCoverCache()
                    .onSuccess {
                        Toasts.show(localized(DMR.strings.cover_cache_cleared))
                        storageUsageVersion.update { it + 1 }
                    }
                    .onFailure { Toasts.error(localized(MR.strings.cache_delete_error), it) }
            }
        },
    )
}

/**
 * Android's "Clear chapter cache". The desktop reader keeps online pages in memory, so its chapter
 * cache on disk is the unpacked RAR, 7z and TAR chapters.
 */
@Composable
internal fun ChapterCachePreference(
    dirs: ZoukanDirs = remember { Injekt.get() },
    controller: DataSettingsController = remember(dirs) { DataSettingsController(dirs) },
) {
    val busy by dataActionBusy.collectAsState()
    val version by chapterCacheVersion.collectAsState()
    val size by produceState(0L, controller, version) { value = controller.readChapterCacheSize() }
    SettingRow(
        localized(MR.strings.pref_clear_chapter_cache),
        localized(MR.strings.used_cache, formatSize(size)),
        enabled = !busy,
        onClick = {
            launchDataTask("ClearChapterCache") {
                controller.clearChapterCache()
                    .onSuccess { deleted -> Toasts.show(localizedPlural(DMR.plurals.cache_cleared_files_deleted, deleted, deleted)) }
                    .onFailure { Toasts.error(localized(MR.strings.cache_delete_error), it) }
                chapterCacheVersion.update { it + 1 }
                storageUsageVersion.update { it + 1 }
            }
        },
    )
}

/** Android's Export > Library List: the library's titles, authors and artists as CSV. */
@Composable
internal fun ExportLibraryPreference(
    dirs: ZoukanDirs = remember { Injekt.get() },
    controller: DataSettingsController = remember(dirs) { DataSettingsController(dirs) },
) {
    val window = LocalWindow.current?.window
    val busy by dataActionBusy.collectAsState()
    var dialog by remember { mutableStateOf(false) }
    SettingRow(localized(MR.strings.library_list), enabled = !busy, onClick = { dialog = true })
    if (!dialog) return
    var title by remember { mutableStateOf(true) }
    var author by remember { mutableStateOf(true) }
    var artist by remember { mutableStateOf(true) }
    AlertDialog(
        onDismissRequest = { dialog = false },
        title = { Text(localized(MR.strings.migration_dialog_what_to_include)) },
        text = {
            Column {
                CheckRow(localized(MR.strings.title), title) { title = it }
                CheckRow(localized(MR.strings.author), author, enabled = title) { author = it }
                CheckRow(localized(MR.strings.artist), artist, enabled = title) { artist = it }
            }
        },
        confirmButton = {
            TextButton(enabled = title && !busy, onClick = {
                dialog = false
                val picked = SystemEffects.current.pickFile(
                    FileRequest(window, localized(DMR.strings.export_library), save = true, fileName = "komikku_library.csv"),
                ) ?: return@TextButton
                val target = if (picked.name.endsWith(".csv", ignoreCase = true)) {
                    picked
                } else {
                    File(picked.parentFile, "${picked.name}.csv")
                }
                val options = LibraryCsv.Options(title, title && author, title && artist)
                launchDataTask("ExportLibraryCsv") {
                    controller.exportLibraryCsv(target, options)
                        .onSuccess { Toasts.show(localized(MR.strings.library_exported)) }
                        .onFailure { Toasts.error(localized(DMR.strings.could_not_export_the_library), it) }
                }
            }) { Text(localized(MR.strings.action_save)) }
        },
        dismissButton = { TextButton(onClick = { dialog = false }) { Text(localized(MR.strings.action_cancel)) } },
    )
}

@Composable
private fun CheckRow(label: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().checkRow(checked, enabled, onChange = onChange).padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RowCheckbox(checked = checked, onCheckedChange = null, enabled = enabled)
        Spacer(Modifier.width(12.dp))
        Text(label, color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** The Android LibraryExporter's CSV: the chosen columns, quoted where needed, CRLF between rows. */
object LibraryCsv {
    data class Options(val title: Boolean, val author: Boolean, val artist: Boolean)

    private val escapeRequired = listOf("\r", "\n", "\"", ",")

    fun generate(favorites: List<Manga>, options: Options): String = favorites.joinToString("\r\n") { manga ->
        buildList {
            if (options.title) add(manga.title)
            if (options.author) add(manga.author)
            if (options.artist) add(manga.artist)
        }.joinToString(",") { column ->
            when {
                column.isNullOrBlank() -> ""
                escapeRequired.any { column.contains(it) } -> "\"${column.replace("\"", "\"\"")}\""
                else -> column
            }
        }
    }
}

/** Sizes as Android's Formatter.formatFileSize: 1000-based units, as Android 8 and later. */
fun formatSize(bytes: Long): String {
    if (bytes < 1000) return "$bytes B"
    val units = listOf("kB", "MB", "GB", "TB", "PB")
    var value = bytes / 1000.0
    var unit = 0
    while (value >= 1000 && unit < units.lastIndex) {
        value /= 1000
        unit++
    }
    return if (value >= 100) "%.0f %s".format(value, units[unit]) else "%.2f %s".format(value, units[unit])
}
