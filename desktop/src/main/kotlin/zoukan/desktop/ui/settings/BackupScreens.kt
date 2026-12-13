package zoukan.desktop.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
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
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.core.model.ScreenModel
import cafe.adriel.voyager.core.model.StateScreenModel
import cafe.adriel.voyager.core.model.rememberScreenModel
import cafe.adriel.voyager.core.model.screenModelScope
import cafe.adriel.voyager.core.screen.Screen
import cafe.adriel.voyager.core.screen.ScreenKey
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import dev.icerock.moko.resources.StringResource
import eu.kanade.tachiyomi.data.backup.create.BackupOptions
import eu.kanade.tachiyomi.data.backup.restore.RestoreOptions
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_close
import tachiyomi.i18n.action_create
import tachiyomi.i18n.action_restore
import tachiyomi.i18n.backup_in_progress
import tachiyomi.i18n.backup_restore_content_full
import tachiyomi.i18n.backup_restore_missing_sources
import tachiyomi.i18n.backup_restore_missing_trackers
import tachiyomi.i18n.invalid_backup_file
import tachiyomi.i18n.invalid_backup_file_error
import tachiyomi.i18n.label_library
import tachiyomi.i18n.label_settings
import tachiyomi.i18n.pref_create_backup
import tachiyomi.i18n.pref_restore_backup
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import zoukan.desktop.ZoukanDirs
import zoukan.desktop.ZoukanRuntime
import zoukan.desktop.app.FileRequest
import zoukan.desktop.app.SystemEffects
import zoukan.desktop.app.Toasts
import zoukan.desktop.backup.BackupValidator
import zoukan.desktop.backup.DesktopBackups
import zoukan.desktop.backup.RestoreOutcome
import zoukan.desktop.compat.localized
import zoukan.desktop.ui.LocalWindow
import zoukan.desktop.ui.common.LazyColumn
import zoukan.desktop.ui.common.ReserveSnackbarSpace
import zoukan.desktop.ui.common.RowCheckbox
import zoukan.desktop.ui.common.ScreenHeader
import zoukan.desktop.ui.common.checkRow
import zoukan.i18n.desktop.DMR
import zoukan.i18n.desktop.backup_file_and_date
import zoukan.i18n.desktop.install_missing_extensions
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * Android's CreateBackupScreen: what goes in the backup (library entries and what belongs to them,
 * categories, saved searches and feeds, app, extension store, source and private settings), then
 * where to save it.
 */
object CreateBackupScreen : Screen {
    private fun readResolve(): Any = CreateBackupScreen

    override val key: ScreenKey = "create-backup"

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val window = LocalWindow.current?.window
        val model = rememberScreenModel { CreateBackupScreenModel() }
        val state by model.state.collectAsState()
        val scope = rememberCoroutineScope()
        var picking by remember { mutableStateOf(false) }

        Column(Modifier.fillMaxSize()) {
            ScreenHeader(localized(MR.strings.pref_create_backup))
            ColumnWithAction(
                actionLabel = localized(MR.strings.action_create),
                actionEnabled = state.options.canCreate() && !picking,
                actionTag = "create-backup-action",
                onClickAction = {
                    if (picking) return@ColumnWithAction
                    if (backupStatusFlow.value == null) {
                        picking = true
                        scope.launch {
                            try {
                                // Android's CreateDocument picker, with the backup's file name filled in
                                val file = chooseBackupFile(window)
                                if (file != null) {
                                    model.createBackup(file)
                                    navigator.pop()
                                }
                            } finally {
                                picking = false
                            }
                        }
                    } else {
                        Toasts.show(localized(MR.strings.backup_in_progress))
                    }
                },
            ) {
                item {
                    SectionCard(MR.strings.label_library) {
                        Options(BackupOptions.libraryOptions, state, model)
                    }
                }

                item {
                    SectionCard(MR.strings.label_settings) {
                        Options(BackupOptions.settingsOptions, state, model)
                    }
                }
            }
        }
    }

    @Composable
    private fun Options(
        options: ImmutableList<BackupOptions.Entry>,
        state: CreateBackupScreenModel.State,
        model: CreateBackupScreenModel,
    ) {
        options.forEach { option ->
            LabeledCheckbox(
                label = localized(option.label),
                checked = option.getter(state.options),
                onCheckedChange = {
                    model.toggle(option.setter, it)
                },
                enabled = option.enabled(state.options),
            )
        }
    }
}

class CreateBackupScreenModel : StateScreenModel<CreateBackupScreenModel.State>(State()) {

    fun toggle(setter: (BackupOptions, Boolean) -> BackupOptions, enabled: Boolean) {
        mutableState.update {
            it.copy(
                options = setter(it.options, enabled),
            )
        }
    }

    fun createBackup(file: File) {
        createBackup(file, state.value.options)
    }

    @Immutable
    data class State(
        val options: BackupOptions = BackupOptions(),
    )
}

/**
 * Android's RestoreBackupScreen for the backup at [path]: what to restore, and the sources and
 * trackers the backup uses that are not installed or signed in.
 */
data class RestoreBackupScreen(private val path: String) : Screen {

    // Closed, so no key starts with another (see ScreenKeysTest)
    override val key: ScreenKey = "restore-backup($path)"

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val file = remember(path) { File(path) }
        val model = rememberScreenModel { RestoreBackupScreenModel(file) }
        RestoreBackupView(file = file, model = model, onClose = { navigator.pop() })
    }
}

@Composable
internal fun RestoreBackupView(
    file: File,
    model: RestoreBackupScreenModel,
    onClose: () -> Unit,
) {
    // Read only: the file's name and modification time
    val modified by produceState<String?>(null, file) {
        val timestamp = withContext(Dispatchers.IO) { file.lastModified() }
        value = if (timestamp > 0L) {
            DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM)
                .withZone(ZoneId.systemDefault())
                .format(Instant.ofEpochMilli(timestamp))
        } else {
            ""
        }
    }
    val state by model.state.collectAsState()
    val restoreStatus by backupStatusFlow.collectAsState()
    val missing by MissingExtensionsInstall.state.collectAsState()

    Column(Modifier.fillMaxSize()) {
        ScreenHeader(localized(MR.strings.pref_restore_backup))
        // ZOUKAN: the screen stays open after the restore starts, to show its results and offer
        // "Install missing extensions" (desktop only); its action then closes it
        ColumnWithAction(
            actionLabel = localized(if (state.restoreStarted) MR.strings.action_close else MR.strings.action_restore),
            actionEnabled = state.restoreStarted || (state.canRestore && state.options.canRestore()),
            actionTag = "restore-backup-action",
            onClickAction = {
                if (state.restoreStarted) onClose() else model.startRestore()
            },
        ) {
            // Which backup this is, so a wrong pick shows before Restore is pressed
            item {
                SectionCard {
                    Text(
                        text = if (modified.isNullOrEmpty()) file.name else localized(DMR.strings.backup_file_and_date, file.name, modified),
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
            }
            if (state.validating) {
                item {
                    Box(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 32.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(modifier = Modifier.testTag("restore-backup-validating"))
                    }
                }
            }
            if (state.restoreStarted) {
                item {
                    SectionCard {
                        RestoreResults(
                            restoreStatus = restoreStatus,
                            outcome = state.outcome,
                            missing = missing.forRestore(model),
                            onInstall = { MissingExtensionsInstall.install(model) },
                        )
                    }
                }
            }
            if (state.canRestore && !state.restoreStarted) {
                item {
                    SectionCard {
                        RestoreOptions.options.forEach { option ->
                            LabeledCheckbox(
                                label = localized(option.label),
                                checked = option.getter(state.options),
                                onCheckedChange = {
                                    model.toggle(option.setter, it)
                                },
                            )
                        }
                    }
                }
            }

            if (state.error != null) {
                restoreErrorMessageItem(state.error)
            }
        }
    }
}

private fun LazyListScope.restoreErrorMessageItem(
    error: Any?,
) {
    item {
        SectionCard {
            Column(
                modifier = Modifier.padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val msg = buildAnnotatedString {
                    when (error) {
                        is MissingRestoreComponents -> {
                            appendLine(localized(MR.strings.backup_restore_content_full))
                            if (error.sources.isNotEmpty()) {
                                appendLine()
                                withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                                    appendLine(localized(MR.strings.backup_restore_missing_sources))
                                }
                                error.sources.joinTo(
                                    this,
                                    separator = "\n- ",
                                    prefix = "- ",
                                )
                            }
                            if (error.trackers.isNotEmpty()) {
                                appendLine()
                                withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                                    appendLine(localized(MR.strings.backup_restore_missing_trackers))
                                }
                                error.trackers.joinTo(
                                    this,
                                    separator = "\n- ",
                                    prefix = "- ",
                                )
                            }
                        }

                        is InvalidRestore -> {
                            withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                                appendLine(localized(MR.strings.invalid_backup_file))
                            }
                            appendLine(error.file.toString())

                            appendLine()

                            withStyle(SpanStyle(fontWeight = FontWeight.Bold)) {
                                appendLine(localized(MR.strings.invalid_backup_file_error))
                            }
                            appendLine(error.message)
                        }

                        else -> {
                            appendLine(error.toString())
                        }
                    }
                }

                SelectionContainer {
                    Text(text = msg, modifier = Modifier.testTag("restore-backup-message"))
                }
            }
        }
    }
}

/**
 * "Install missing extensions" from Settings > Data and storage (desktop only), so it is not only
 * on the restore screen: finds the library's sources with no installed extension and offers to
 * install the extensions that bring them.
 */
object MissingExtensionsScreen : Screen {
    private fun readResolve(): Any = MissingExtensionsScreen

    override val key: ScreenKey = "missing-extensions"

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val model = rememberScreenModel { MissingExtensionsScreenModel() }
        val missing by MissingExtensionsInstall.state.collectAsState()

        Column(Modifier.fillMaxSize()) {
            ScreenHeader(localized(DMR.strings.install_missing_extensions))
            ColumnWithAction(
                actionLabel = localized(MR.strings.action_close),
                actionEnabled = true,
                actionTag = "missing-extensions-close",
                onClickAction = { navigator.pop() },
            ) {
                item {
                    SectionCard {
                        MissingExtensionsResults(
                            missing = missing.forSettings(model),
                            onInstall = { MissingExtensionsInstall.install(model) },
                        )
                    }
                }
            }
        }
    }
}

/** The token that tags [MissingExtensionsInstall]'s results as this screen's. */
class MissingExtensionsScreenModel : ScreenModel {
    init {
        MissingExtensionsInstall.dismiss()
        MissingExtensionsInstall.find(this)
    }
}

class RestoreBackupScreenModel(
    private val file: File,
    private val validateBackup: suspend (File) -> BackupValidator.Results = { target ->
        withContext(Dispatchers.IO) {
            val backup = DesktopBackups(ZoukanRuntime.dirs.android).read(target)
            BackupValidator().validate(backup)
        }
    },
) : StateScreenModel<RestoreBackupScreenModel.State>(State()) {

    init {
        screenModelScope.launch { validate(file) }
        // A finished run's results belong to the restore that started it
        MissingExtensionsInstall.dismiss()
    }

    fun toggle(setter: (RestoreOptions, Boolean) -> RestoreOptions, enabled: Boolean) {
        mutableState.update {
            it.copy(
                options = setter(it.options, enabled),
            )
        }
    }

    fun startRestore() {
        if (state.value.restoreStarted) return
        val running = restoreBackup(file, state.value.options)
        if (running == null) {
            Toasts.show(localized(MR.strings.backup_in_progress))
            return
        }
        mutableState.update { it.copy(restoreStarted = true, outcome = null) }
        // restoreBackup shows its status and toasts until it ends; then, when it restored,
        // look for the missing extensions. This model is the token that tags them as this restore's.
        screenModelScope.launch {
            when (val outcome = running.await()) {
                RestoreOutcome.OK -> {
                    mutableState.update { it.copy(outcome = outcome) }
                    MissingExtensionsInstall.find(this@RestoreBackupScreenModel)
                }
                RestoreOutcome.FAILED -> mutableState.update { it.copy(outcome = outcome) }
                // The user stopped it before it changed anything: back to the options
                RestoreOutcome.CANCELLED -> mutableState.update { it.copy(restoreStarted = false, outcome = null) }
            }
        }
    }

    private suspend fun validate(file: File) {
        val results = try {
            validateBackup(file)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            setError(
                error = InvalidRestore(file, e.message.toString()),
                canRestore = false,
            )
            return
        }

        if (results.missingSources.isNotEmpty() || results.missingTrackers.isNotEmpty()) {
            setError(
                error = MissingRestoreComponents(file, results.missingSources, results.missingTrackers),
                canRestore = true,
            )
            return
        }

        setError(error = null, canRestore = true)
    }

    private fun setError(error: Any?, canRestore: Boolean) {
        mutableState.update {
            it.copy(
                validating = false,
                error = error,
                canRestore = canRestore,
            )
        }
    }

    @Immutable
    data class State(
        val validating: Boolean = true,
        val error: Any? = null,
        val canRestore: Boolean = false,
        val options: RestoreOptions = RestoreOptions(),
        val restoreStarted: Boolean = false,
        /** How the started restore ended; null while it runs. */
        val outcome: RestoreOutcome? = null,
    )
}

private data class MissingRestoreComponents(
    val file: File,
    val sources: List<String>,
    val trackers: List<String>,
)

private data class InvalidRestore(
    val file: File? = null,
    val message: String,
)

/** Asks where to save a backup, in the backup folder with the default name; null when cancelled. */
private suspend fun chooseBackupFile(window: java.awt.Window?, dirs: ZoukanDirs = Injekt.get()): File? {
    val directory = withContext(Dispatchers.IO) { dirs.backups.apply { mkdirs() } }
    val picked = SystemEffects.current.pickFile(
        FileRequest(
            window,
            localized(MR.strings.pref_create_backup),
            save = true,
            directory = directory,
            fileName = DesktopBackups.defaultFileName(),
        ),
    ) ?: return null
    val name = picked.name
    // The extension the Android app's restore picker looks for
    return if (name.endsWith(".tachibk") || name.endsWith(".proto.gz")) picked else File(picked.parentFile, "$name.tachibk")
}

/** presentation-core's LazyColumnWithAction: the list, and the screen's action button under it. */
@Composable
private fun ColumnWithAction(
    actionLabel: String,
    onClickAction: () -> Unit,
    actionEnabled: Boolean,
    actionTag: String,
    content: LazyListScope.() -> Unit,
) {
    // Kept to the width the settings pages use, centred in wide windows
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = zoukan.desktop.ui.common.Spacing.SettingsPageMaxWidth).fillMaxHeight().testTag("restore-backup-content")) {
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                content = content,
            )

            // The app's messages show above this block, not over the button
            val density = LocalDensity.current
            var actionHeight by remember { mutableStateOf(0.dp) }
            ReserveSnackbarSpace(actionHeight)
            Column(Modifier.fillMaxWidth().onSizeChanged { actionHeight = with(density) { it.height.toDp() } }) {
                HorizontalDivider()

                Button(
                    modifier = Modifier
                        .align(Alignment.End)
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                        .testTag(actionTag),
                    enabled = actionEnabled,
                    onClick = onClickAction,
                ) {
                    Text(text = actionLabel)
                }
            }
        }
    }
}

/** presentation-core's SectionCard. */
@Composable
private fun SectionCard(
    titleRes: StringResource? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (titleRes != null) {
        Text(
            modifier = Modifier.padding(horizontal = 32.dp),
            text = localized(titleRes),
            style = MaterialTheme.typography.titleSmall,
        )
    }

    ElevatedCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                horizontal = 16.dp,
                vertical = 8.dp,
            ),
        shape = MaterialTheme.shapes.extraLarge,
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            content()
        }
    }
}

/** presentation-core's LabeledCheckbox. */
@Composable
private fun LabeledCheckbox(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) {
    Row(
        modifier = Modifier
            .clip(MaterialTheme.shapes.small)
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .checkRow(checked, enabled) { onCheckedChange(it) }
            .testTag("backup-option:$label"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        RowCheckbox(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
        )

        Text(text = label)
    }
}
