package zoukan.desktop.ui.history

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Checklist
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.FlipToBack
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.core.model.StateScreenModel
import cafe.adriel.voyager.core.model.screenModelScope
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tachiyomi.core.common.preference.TriState
import tachiyomi.domain.chapter.interactor.GetChapter
import tachiyomi.domain.history.interactor.GetHistory
import tachiyomi.domain.history.interactor.GetNextChapters
import tachiyomi.domain.history.interactor.RemoveHistory
import tachiyomi.domain.history.model.HistoryWithRelations
import tachiyomi.domain.history.service.HistoryPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_cancel
import tachiyomi.i18n.action_close
import tachiyomi.i18n.action_filter
import tachiyomi.i18n.action_remove
import tachiyomi.i18n.add_to_library
import tachiyomi.i18n.display_mode_chapter
import tachiyomi.i18n.history
import tachiyomi.i18n.in_library
import tachiyomi.i18n.kmk.KMR
import tachiyomi.i18n.kmk.action_panorama_cover
import tachiyomi.i18n.pref_clear_history
import tachiyomi.i18n.unknown
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import zoukan.desktop.app.Toasts
import zoukan.desktop.compat.localized
import zoukan.desktop.ui.OnShortcut
import zoukan.desktop.ui.Shortcuts
import zoukan.desktop.ui.browse.QuickLibraryToggleDialogs
import zoukan.desktop.ui.browse.rememberQuickLibraryToggle
import zoukan.desktop.ui.browse.sectionHeader
import zoukan.desktop.ui.common.Corners
import zoukan.desktop.ui.common.Cover
import zoukan.desktop.ui.common.CoverImage
import zoukan.desktop.ui.common.EmptyScreen
import zoukan.desktop.ui.common.LazyColumn
import zoukan.desktop.ui.common.ListSelection
import zoukan.desktop.ui.common.LoadingScreen
import zoukan.desktop.ui.common.RATIO_SWITCH_TO_PANORAMA
import zoukan.desktop.ui.common.RowCheckbox
import zoukan.desktop.ui.common.RowSwitch
import zoukan.desktop.ui.common.ScreenHeader
import zoukan.desktop.ui.common.SearchField
import zoukan.desktop.ui.common.SelectionBar
import zoukan.desktop.ui.common.TooltipIconButton
import zoukan.desktop.ui.common.checkRow
import zoukan.desktop.ui.common.collectAsState
import zoukan.desktop.ui.common.coverOutline
import zoukan.desktop.ui.common.launchReporting
import zoukan.desktop.ui.common.pushUnique
import zoukan.desktop.ui.library.ClickKind
import zoukan.desktop.ui.library.TriStateRow
import zoukan.desktop.ui.library.selectableClick
import zoukan.desktop.ui.manga.MangaScreen
import zoukan.desktop.ui.reader.ReaderScreen
import zoukan.i18n.desktop.DMR
import zoukan.i18n.desktop.an_internal_error_occurred
import zoukan.i18n.desktop.chapter
import zoukan.i18n.desktop.chapter_subtitle_page
import zoukan.i18n.desktop.clear
import zoukan.i18n.desktop.clear_history
import zoukan.i18n.desktop.filter_filtered
import zoukan.i18n.desktop.finished_chapters
import zoukan.i18n.desktop.finished_entries
import zoukan.i18n.desktop.history_cleared
import zoukan.i18n.desktop.no_history_matches_the_filters
import zoukan.i18n.desktop.no_unread_chapters_left
import zoukan.i18n.desktop.not_in_library
import zoukan.i18n.desktop.nothing_matches
import zoukan.i18n.desktop.nothing_read_yet
import zoukan.i18n.desktop.remove_every_chapter_of_these_entries
import zoukan.i18n.desktop.remove_every_chapter_of_this_entry
import zoukan.i18n.desktop.remove_from_history
import zoukan.i18n.desktop.remove_from_history_2
import zoukan.i18n.desktop.search_history
import zoukan.i18n.desktop.select
import zoukan.i18n.desktop.this_removes_all_reading_history_read
import zoukan.i18n.desktop.this_removes_the_read_date_of
import zoukan.i18n.desktop.this_removes_the_read_date_of_2
import zoukan.i18n.desktop.unfinished_chapters
import zoukan.i18n.desktop.unfinished_entries
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Komikku's History filters, from its HistoryPreferences, so they carry over in backups. */
data class HistoryFilters(
    val unfinishedManga: TriState = TriState.DISABLED,
    val unfinishedChapter: TriState = TriState.DISABLED,
    val nonLibrary: TriState = TriState.DISABLED,
) {
    /** As Komikku's hasActiveFilters */
    val active: Boolean
        get() = listOf(unfinishedManga, unfinishedChapter, nonLibrary).any { it != TriState.DISABLED }
}

fun historyFilters(preferences: HistoryPreferences): Flow<HistoryFilters> = combine(
    preferences.filterUnfinishedManga().changes(),
    preferences.filterUnfinishedChapter().changes(),
    preferences.filterNonLibraryManga().changes(),
) { manga, chapter, nonLibrary -> HistoryFilters(manga, chapter, nonLibrary) }

/** What a tri-state filter asks the history query for: only, only not, or anything. */
internal fun TriState.toBooleanOrNull(): Boolean? = when (this) {
    TriState.DISABLED -> null
    TriState.ENABLED_IS -> true
    TriState.ENABLED_NOT -> false
}

/**
 * Selection over the history list by chapter id, as Komikku's HistoryScreenModel: Shift + click
 * selects the rows between the last selected one and the clicked one.
 */
internal object HistorySelection {
    fun toggle(selected: Set<Long>, id: Long): Set<Long> = ListSelection(selected).toggle(id).ids

    fun range(ids: List<Long>, selected: Set<Long>, id: Long): Set<Long> = ListSelection(selected).selectRange(ids, id).ids

    fun invert(ids: List<Long>, selected: Set<Long>): Set<Long> = ListSelection(selected).invert(ids).ids
}

class HistoryScreenModel(
    getHistory: GetHistory = Injekt.get(),
    private val removeHistory: RemoveHistory = Injekt.get(),
    private val getNextChapters: GetNextChapters = Injekt.get(),
    private val getChapter: GetChapter = Injekt.get(),
    val preferences: HistoryPreferences = Injekt.get(),
) : StateScreenModel<HistoryScreenModel.State>(State()) {

    data class State(
        val loading: Boolean = true,
        val query: String = "",
        val items: List<HistoryWithRelations> = emptyList(),
        val filters: HistoryFilters = HistoryFilters(),
        /** Chapter names by chapter id, as the chapter list shows them */
        val chapterNames: Map<Long, String> = emptyMap(),
        // ZOUKAN -->
        /** Chapter ids picked for removal, as Komikku's History selection */
        val selection: ListSelection<Long> = ListSelection(),
        // ZOUKAN <--
        /** The rows by the day they were read (null: unknown), in list order (computed on Dispatchers.Default). */
        val groups: List<Pair<java.time.LocalDate?, List<HistoryWithRelations>>> = groupHistoryByDate(items),
    ) {
        val selected: Set<Long> get() = selection.ids
        val selecting: Boolean get() = selection.selecting
        val selectedItems: List<HistoryWithRelations> get() = items.filter { it.chapterId in selection }
    }

    private val query = MutableStateFlow("")
    private var namesJob: Job? = null

    init {
        screenModelScope.launch {
            val filters = historyFilters(preferences).distinctUntilChanged()

            @OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
            combine(query.debounce(200), filters) { q, f -> q to f }
                .distinctUntilChanged()
                .flatMapLatest { (q, f) ->
                    getHistory.subscribe(
                        q,
                        unfinishedManga = f.unfinishedManga.toBooleanOrNull(),
                        unfinishedChapter = f.unfinishedChapter.toBooleanOrNull(),
                        nonLibraryEntries = f.nonLibrary.toBooleanOrNull(),
                    ).map { items -> items to f }
                }
                .collect { (items, f) ->
                    val (ids, groups) = withContext(Dispatchers.Default) {
                        items.mapTo(HashSet()) { it.chapterId } to groupHistoryByDate(items)
                    }
                    mutableState.update {
                        it.copy(
                            loading = false,
                            items = items,
                            filters = f,
                            // Rows that left the list leave the selection too
                            selection = it.selection.retain(ids),
                            groups = groups,
                        )
                    }
                    // Off the collecting coroutine, so the next search is not held up by these lookups
                    namesJob?.cancel()
                    namesJob = screenModelScope.launch(Dispatchers.IO) { loadChapterNames(items) }
                }
        }
    }

    // History rows only carry the chapter number; sources name chapters like "Group 2 Chapter 1"
    private suspend fun loadChapterNames(items: List<HistoryWithRelations>) {
        val known = state.value.chapterNames
        val missing = items.map { it.chapterId }.distinct().filterNot { it in known }
        if (missing.isEmpty()) return
        val names = missing.mapNotNull { id -> getChapter.await(id)?.let { id to it.name } }.toMap()
        mutableState.update { it.copy(chapterNames = it.chapterNames + names) }
    }

    fun search(text: String) {
        query.value = text
        mutableState.update { it.copy(query = text) }
    }

    /**
     * Removes [items] from the history, as Komikku's remove dialog: these chapters only, or with
     * [wholeEntry] every chapter of their entries.
     */
    fun remove(items: List<HistoryWithRelations>, wholeEntry: Boolean) {
        screenModelScope.launch {
            if (wholeEntry) {
                removeHistory.awaitManga(items.map { it.mangaId }.distinct())
            } else {
                removeHistory.await(items.map { it.id })
            }
        }
        clearSelection()
    }

    fun clearAll() {
        screenModelScope.launch {
            removeHistory.awaitAll()
            Toasts.show(localized(DMR.strings.history_cleared))
        }
        clearSelection()
    }

    /** The chapter to open: this one if unfinished, else the next unread one. */
    suspend fun chapterToOpen(item: HistoryWithRelations): Long? {
        if (!item.read) return item.chapterId
        return getNextChapters.await(item.mangaId, item.chapterId, onlyUnread = true).firstOrNull()?.id
    }

    // ZOUKAN -->
    fun startSelection() = mutableState.update { it.copy(selection = it.selection.start()) }

    fun toggleSelection(item: HistoryWithRelations) = mutableState.update {
        it.copy(selection = it.selection.toggle(item.chapterId))
    }

    fun selectRange(item: HistoryWithRelations) = mutableState.update { s ->
        s.copy(selection = s.selection.selectRange(s.items.map { it.chapterId }, item.chapterId))
    }

    fun selectAll() = mutableState.update { s ->
        s.copy(selection = s.selection.selectAll(s.items.map { it.chapterId }))
    }

    fun invertSelection() = mutableState.update { s ->
        s.copy(selection = s.selection.invert(s.items.map { it.chapterId }))
    }

    fun clearSelection() = mutableState.update { it.copy(selection = it.selection.clear()) }
    // ZOUKAN <--
}

@Composable
fun HistoryTab(model: HistoryScreenModel) {
    val state by model.state.collectAsState()
    val navigator = LocalNavigator.currentOrThrow
    val scope = rememberCoroutineScope()
    var openJob by remember { mutableStateOf<Job?>(null) }
    val libraryToggle = rememberQuickLibraryToggle()
    val panorama by model.preferences.usePanoramaCover().let { p -> p.collectAsState() }
    var confirmClear by remember { mutableStateOf(false) }
    var remove by remember { mutableStateOf<List<HistoryWithRelations>?>(null) }
    val timeFormat = remember { DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT) }

    // Ctrl/Cmd + A selects every row shown; Escape ends the selection before it means "back"
    OnShortcut { action ->
        when (action) {
            Shortcuts.Action.SelectAll -> {
                model.selectAll()
                true
            }
            Shortcuts.Action.Back -> state.selecting.also { if (it) model.clearSelection() }
            else -> false
        }
    }

    Column(Modifier.fillMaxSize()) {
        if (state.selecting) {
            SelectionHeader(
                state = state,
                model = model,
                onRemove = { remove = state.selectedItems },
            )
        } else {
            ScreenHeader(localized(MR.strings.history), showBack = false) {
                SearchField(state.query, model::search, localized(DMR.strings.search_history), Modifier.width(280.dp).padding(end = 8.dp))
                HistoryFilterButton(model.preferences, state.filters)
                // Komikku's toolbar selects rows; removing them all clears the history
                TooltipIconButton(Icons.Outlined.Checklist, localized(DMR.strings.select), onClick = model::startSelection, enabled = state.items.isNotEmpty())
                TooltipIconButton(Icons.Outlined.DeleteSweep, localized(MR.strings.pref_clear_history), onClick = { confirmClear = true }, enabled = state.items.isNotEmpty())
            }
        }
        when {
            state.loading -> LoadingScreen()
            state.items.isEmpty() && state.query.isNotBlank() -> EmptyScreen(localized(DMR.strings.nothing_matches, state.query))
            state.items.isEmpty() && state.filters.active -> EmptyScreen(localized(DMR.strings.no_history_matches_the_filters))
            state.items.isEmpty() -> EmptyScreen(localized(DMR.strings.nothing_read_yet))
            else -> LazyColumn(Modifier.fillMaxSize()) {
                state.groups.forEach { (_, items) ->
                    sectionHeader(items.first().readAt?.time?.let(zoukan.desktop.ui.common.Dates::relative) ?: localized(MR.strings.unknown))
                    items(items, key = { it.id }) { item ->
                        val chapter = state.chapterNames[item.chapterId]?.takeIf { it.isNotBlank() }
                            ?: if (item.chapterNumber > -1) localized(MR.strings.display_mode_chapter, formatNumber(item.chapterNumber)) else localized(DMR.strings.chapter)
                        val time = item.readAt?.toInstant()?.atZone(java.time.ZoneId.systemDefault())?.let(timeFormat::format)
                        HistoryRow(
                            item = item,
                            subtitle = listOfNotNull(chapter, time).joinToString(" · ").let {
                                if (!item.read && item.lastPageRead > 0) localized(DMR.strings.chapter_subtitle_page, it, item.lastPageRead + 1) else it
                            },
                            selected = item.chapterId in state.selected,
                            panorama = panorama,
                            onClick = { kind ->
                                when {
                                    kind == ClickKind.Range -> model.selectRange(item)
                                    kind == ClickKind.Toggle || state.selecting -> model.toggleSelection(item)
                                    else -> if (openJob?.isActive != true) {
                                        openJob = scope.launchReporting({ localized(DMR.strings.an_internal_error_occurred) }) {
                                            val chapterId = model.chapterToOpen(item)
                                            if (chapterId != null) {
                                                navigator.pushUnique(ReaderScreen(item.mangaId, chapterId))
                                            } else {
                                                Toasts.show(localized(DMR.strings.no_unread_chapters_left))
                                            }
                                        }
                                    }
                                }
                            },
                            onOpenManga = { navigator.pushUnique(MangaScreen(item.mangaId)) },
                            onAddToLibrary = { libraryToggle.toggle(Manga.create().copy(id = item.mangaId)) },
                            onRemove = { remove = listOf(item) },
                        )
                    }
                }
            }
        }
    }

    QuickLibraryToggleDialogs(libraryToggle)
    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text(localized(DMR.strings.clear_history)) },
            text = { Text(localized(DMR.strings.this_removes_all_reading_history_read)) },
            confirmButton = {
                TextButton(onClick = {
                    model.clearAll()
                    confirmClear = false
                }) { Text(localized(DMR.strings.clear)) }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text(localized(MR.strings.action_cancel)) } },
        )
    }
    remove?.let { items ->
        RemoveDialog(
            items = items,
            onRemove = { wholeEntry ->
                model.remove(items, wholeEntry)
                remove = null
            },
            onDismiss = { remove = null },
        )
    }
}

/** The toolbar while rows are selected, as Komikku's: the count, select all, invert and remove. */
@Composable
private fun SelectionHeader(state: HistoryScreenModel.State, model: HistoryScreenModel, onRemove: () -> Unit) {
    SelectionBar(
        count = state.selected.size,
        onClear = model::clearSelection,
        onSelectAll = model::selectAll,
        onInvert = model::invertSelection,
        modifier = Modifier.testTag("history-selection"),
    ) {
        TooltipIconButton(Icons.Outlined.DeleteSweep, localized(DMR.strings.remove_from_history), onClick = onRemove, enabled = state.selected.isNotEmpty())
    }
}

/**
 * Komikku's history row: the cover (a panorama one for a wide cover when that setting is on),
 * the title, a dot while the entry has unread chapters, the chapter and when it was read, and
 * the add to library and remove buttons. Read chapters are dimmed.
 */
@Composable
private fun HistoryRow(
    item: HistoryWithRelations,
    subtitle: String,
    selected: Boolean,
    panorama: Boolean,
    onClick: (ClickKind) -> Unit,
    onOpenManga: () -> Unit,
    onAddToLibrary: () -> Unit,
    onRemove: () -> Unit,
) {
    // Height over width of the loaded cover; Komikku shows a cover this wide as a panorama
    var ratio by remember(item.mangaId) { mutableFloatStateOf(1.5f) }
    val wide = panorama && ratio <= RATIO_SWITCH_TO_PANORAMA
    Row(
        Modifier.fillMaxWidth()
            .testTag("history-item")
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
            .selectableClick(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val shape = Corners.Medium
        CoverImage(
            Cover.of(item.coverData),
            Modifier.size(if (wide) 107.dp else 44.dp, 60.dp).clip(shape).coverOutline(shape).clickable(onClick = onOpenManga).semantics { contentDescription = item.title },
            onLoaded = { w, h -> if (w > 0) ratio = h.toFloat() / w },
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f).alpha(if (item.read) 0.5f else 1f)) {
            Text(
                item.title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (item.unreadCount > 0) {
                    Box(Modifier.size(6.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary))
                }
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (!item.coverData.isMangaFavorite) {
            TooltipIconButton(Icons.Outlined.FavoriteBorder, localized(MR.strings.add_to_library), onClick = onAddToLibrary)
        }
        TooltipIconButton(Icons.Outlined.Delete, localized(DMR.strings.remove_from_history), onClick = onRemove)
    }
}

/** Komikku's remove dialog: the read date of these chapters, or every chapter of their entries. */
@Composable
internal fun RemoveDialog(items: List<HistoryWithRelations>, onRemove: (wholeEntry: Boolean) -> Unit, onDismiss: () -> Unit) {
    var wholeEntry by remember { mutableStateOf(false) }
    val one = items.size == 1
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (one) localized(DMR.strings.remove_from_history) else localized(DMR.strings.remove_from_history_2, items.size)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (one) Text(items.first().title, style = MaterialTheme.typography.titleSmall)
                Text(
                    if (one) localized(DMR.strings.this_removes_the_read_date_of) else localized(DMR.strings.this_removes_the_read_date_of_2),
                )
                Row(
                    Modifier.fillMaxWidth().checkRow(wholeEntry) { wholeEntry = it },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RowCheckbox(checked = wholeEntry, onCheckedChange = null)
                    Text(if (one) localized(DMR.strings.remove_every_chapter_of_this_entry) else localized(DMR.strings.remove_every_chapter_of_these_entries))
                }
            }
        },
        confirmButton = { TextButton(onClick = { onRemove(wholeEntry) }) { Text(localized(MR.strings.action_remove)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(localized(MR.strings.action_cancel)) } },
    )
}

/** The History toolbar's filter button, as Komikku's, with a dot while a filter is on. */
@Composable
private fun HistoryFilterButton(preferences: HistoryPreferences, filters: HistoryFilters) {
    var open by remember { mutableStateOf(false) }
    BadgedBox(badge = { if (filters.active) Badge() }) {
        TooltipIconButton(
            Icons.Outlined.FilterList,
            if (filters.active) localized(DMR.strings.filter_filtered) else localized(MR.strings.action_filter),
            onClick = { open = true },
        )
    }
    if (open) HistoryFilterDialog(preferences, onDismiss = { open = false })
}

@Composable
private fun HistoryFilterDialog(preferences: HistoryPreferences, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(localized(MR.strings.action_filter)) },
        confirmButton = { TextButton(onClick = onDismiss) { Text(localized(MR.strings.action_close)) } },
        text = {
            Column(Modifier.width(320.dp)) {
                TriStateRow(localized(DMR.strings.unfinished_entries), preferences.filterUnfinishedManga(), notLabel = localized(DMR.strings.finished_entries))
                TriStateRow(localized(DMR.strings.unfinished_chapters), preferences.filterUnfinishedChapter(), notLabel = localized(DMR.strings.finished_chapters))
                TriStateRow(localized(DMR.strings.not_in_library), preferences.filterNonLibraryManga(), notLabel = localized(MR.strings.in_library))
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                val panorama = preferences.usePanoramaCover()
                val on by panorama.collectAsState()
                Row(
                    Modifier.fillMaxWidth().checkRow(on, role = Role.Switch) { panorama.set(it) }.padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(localized(KMR.strings.action_panorama_cover), modifier = Modifier.weight(1f))
                    RowSwitch(checked = on, onCheckedChange = null)
                }
            }
        },
    )
}

private fun groupHistoryByDate(items: List<HistoryWithRelations>): List<Pair<java.time.LocalDate?, List<HistoryWithRelations>>> =
    items.groupBy { it.readAt?.time?.let(zoukan.desktop.ui.common.Dates::toLocalDate) }.toList()

private fun formatNumber(number: Double): String =
    if (number == number.toLong().toDouble()) number.toLong().toString() else number.toString()
