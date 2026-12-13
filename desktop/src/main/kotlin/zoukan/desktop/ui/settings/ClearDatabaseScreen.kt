package zoukan.desktop.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.FlipToBack
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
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
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.core.model.StateScreenModel
import cafe.adriel.voyager.core.model.rememberScreenModel
import cafe.adriel.voyager.core.model.screenModelScope
import cafe.adriel.voyager.core.screen.Screen
import cafe.adriel.voyager.core.screen.ScreenKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.data.DatabaseHandler
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_cancel
import tachiyomi.i18n.action_delete
import tachiyomi.i18n.action_ok
import tachiyomi.i18n.action_select_all
import tachiyomi.i18n.action_select_inverse
import tachiyomi.i18n.are_you_sure
import tachiyomi.i18n.clear_database_completed
import tachiyomi.i18n.clear_database_history_warning
import tachiyomi.i18n.clear_db_exclude_read
import tachiyomi.i18n.database_clean
import tachiyomi.i18n.pref_clear_database
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import xyz.nulldev.androidcompat.util.rethrowIfFatal
import zoukan.desktop.app.Toasts
import zoukan.desktop.backup.SafetySnapshot
import zoukan.desktop.backup.SnapshotFailedPrompt
import zoukan.desktop.backup.SnapshotReason
import zoukan.desktop.compat.localized
import zoukan.desktop.ui.common.EmptyScreen
import zoukan.desktop.ui.common.LazyColumn
import zoukan.desktop.ui.common.LoadingScreen
import zoukan.desktop.ui.common.ScreenHeader
import zoukan.desktop.ui.common.Spacing
import zoukan.desktop.ui.common.TooltipIconButton
import zoukan.desktop.ui.common.snapshotFailedPrompt
import zoukan.i18n.desktop.DMR
import zoukan.i18n.desktop.could_not_clear_the_database
import zoukan.i18n.desktop.non_library_entries_in_database
import zoukan.i18n.desktop.youre_about_to_remove_entries_from

/**
 * Android's Advanced > Clear database: each source with entries outside the library, and deleting
 * them for the chosen sources, optionally keeping the ones with read chapters. Merged entries'
 * references are kept, as the Android query does.
 */
object ClearDatabaseScreen : Screen {
    private fun readResolve(): Any = ClearDatabaseScreen

    override val key: ScreenKey = "clear-database"

    @Composable
    override fun Content() {
        val model = rememberScreenModel { ClearDatabaseScreenModel() }
        val state by model.state.collectAsState()
        val items = state.items

        Column(Modifier.fillMaxSize()) {
            ScreenHeader(localized(MR.strings.pref_clear_database)) {
                if (!items.isNullOrEmpty()) {
                    TooltipIconButton(Icons.Outlined.SelectAll, localized(MR.strings.action_select_all), onClick = model::selectAll)
                    TooltipIconButton(Icons.Outlined.FlipToBack, localized(MR.strings.action_select_inverse), onClick = model::invertSelection)
                    TooltipIconButton(Icons.Outlined.Delete, localized(MR.strings.action_delete), enabled = state.selection.isNotEmpty(), onClick = { model.confirm(true) })
                }
            }
            when {
                items == null -> LoadingScreen()
                items.isEmpty() -> EmptyScreen(localized(MR.strings.database_clean))
                else -> LazyColumn(Modifier.fillMaxSize()) {
                    items(items, key = { it.id }) { item ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .wrapContentWidth(Alignment.CenterHorizontally)
                                .widthIn(max = Spacing.SettingsPageMaxWidth)
                                .fillMaxWidth()
                                .clickable { model.toggle(item.id) }
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(item.name, style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    localized(DMR.strings.non_library_entries_in_database, item.count),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Checkbox(checked = item.id in state.selection, onCheckedChange = { model.toggle(item.id) })
                        }
                    }
                }
            }
        }

        if (state.confirming) {
            var keepRead by remember { mutableStateOf(true) }
            AlertDialog(
                onDismissRequest = { model.confirm(false) },
                title = { Text(localized(MR.strings.are_you_sure)) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(localized(DMR.strings.youre_about_to_remove_entries_from))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(localized(MR.strings.clear_db_exclude_read), modifier = Modifier.weight(1f))
                            Switch(checked = keepRead, onCheckedChange = { keepRead = it })
                        }
                        if (!keepRead) {
                            Text(
                                localized(MR.strings.clear_database_history_warning),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        model.confirm(false)
                        model.delete(keepRead)
                    }) { Text(localized(MR.strings.action_ok)) }
                },
                dismissButton = { TextButton(onClick = { model.confirm(false) }) { Text(localized(MR.strings.action_cancel)) } },
            )
        }
    }
}

class ClearDatabaseScreenModel(
    private val handler: DatabaseHandler = Injekt.get(),
    private val sourceManager: SourceManager = Injekt.get(),
    private val snapshot: SafetySnapshot = SafetySnapshot.forApp(),
    private val snapshotPrompt: SnapshotFailedPrompt = SnapshotFailedPrompt { snapshotFailedPrompt.continueWithout(it) },
) : StateScreenModel<ClearDatabaseScreenModel.State>(State()) {

    data class Item(val id: Long, val name: String, val count: Long)

    data class State(
        val items: List<Item>? = null,
        val selection: Set<Long> = emptySet(),
        val confirming: Boolean = false,
    )

    init {
        screenModelScope.launch {
            handler.subscribeToList { mangasQueries.getSourceIdsWithNonLibraryManga() }.collect { rows ->
                val items = rows.map { row ->
                    // As Android's SourceRepository: an uninstalled source shows its id
                    val name = sourceManager.getOrStub(row.source).name.ifBlank { row.source.toString() }
                    Item(row.source, name, row.manga_count)
                }.sortedBy { it.name.lowercase() }
                mutableState.update { state ->
                    state.copy(items = items, selection = state.selection.filterTo(HashSet()) { id -> items.any { it.id == id } })
                }
            }
        }
    }

    fun toggle(id: Long) = mutableState.update { it.copy(selection = if (id in it.selection) it.selection - id else it.selection + id) }

    fun selectAll() = mutableState.update { state -> state.copy(selection = state.items.orEmpty().mapTo(HashSet()) { it.id }) }

    fun invertSelection() = mutableState.update { state ->
        state.copy(selection = state.items.orEmpty().map { it.id }.filterNotTo(HashSet()) { it in state.selection })
    }

    fun confirm(show: Boolean) = mutableState.update { it.copy(confirming = show) }

    private var deleting: Job? = null

    /**
     * Clears the selected sources' entries, after a safety backup (or the user's go-ahead without
     * one); a failure is shown as an error instead of closing the app.
     */
    fun delete(keepReadManga: Boolean) {
        val selection = state.value.selection.toList()
        if (selection.isEmpty() || deleting?.isActive == true) return
        deleting = screenModelScope.launch {
            try {
                if (!snapshot.guard(SnapshotReason.CLEAR_DATABASE, snapshotPrompt)) return@launch
                withContext(Dispatchers.IO + NonCancellable) {
                    handler.await(inTransaction = true) {
                        mangasQueries.deleteNonLibraryManga(selection, if (keepReadManga) 1L else 0L)
                        historyQueries.removeResettedHistory()
                    }
                }
                mutableState.update { it.copy(selection = emptySet()) }
                Toasts.show(localized(MR.strings.clear_database_completed))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                e.rethrowIfFatal()
                logcat(LogPriority.ERROR, e) { "Clearing the database failed" }
                Toasts.error(localized(DMR.strings.could_not_clear_the_database), e)
            }
        }
    }
}
