package zoukan.desktop.ui.updates

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Circle
import androidx.compose.material.icons.outlined.BookmarkAdd
import androidx.compose.material.icons.outlined.BookmarkRemove
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Deselect
import androidx.compose.material.icons.outlined.DoneAll
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FlipToBack
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.RemoveDone
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material3.Badge
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.core.model.StateScreenModel
import cafe.adriel.voyager.core.model.screenModelScope
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tachiyomi.core.common.preference.TriState
import tachiyomi.domain.chapter.interactor.GetChapter
import tachiyomi.domain.chapter.interactor.UpdateChapter
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetFavorites
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.updates.interactor.GetUpdates
import tachiyomi.domain.updates.model.UpdatesWithRelations
import tachiyomi.domain.updates.service.UpdatesPreferences
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_download
import tachiyomi.i18n.action_mark_as_read
import tachiyomi.i18n.action_mark_as_unread
import tachiyomi.i18n.action_update_library
import tachiyomi.i18n.action_view_upcoming
import tachiyomi.i18n.confirm_delete_chapters
import tachiyomi.i18n.label_read_chapters
import tachiyomi.i18n.label_recent_updates
import tachiyomi.i18n.unread
import tachiyomi.i18n.updates_last_update_info
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import zoukan.desktop.app.Toasts
import zoukan.desktop.compat.localized
import zoukan.desktop.download.Download
import zoukan.desktop.download.DownloadManager
import zoukan.desktop.library.LibraryUpdater
import zoukan.desktop.local.LocalSource
import zoukan.desktop.ui.common.ConfirmDestructiveDialog
import zoukan.desktop.ui.common.ContextMenu
import zoukan.desktop.ui.common.ContextMenuDivider
import zoukan.desktop.ui.common.ContextMenuItem
import zoukan.desktop.ui.common.ContextMenuState
import zoukan.desktop.ui.common.Corners
import zoukan.desktop.ui.common.Cover
import zoukan.desktop.ui.common.CoverImage
import zoukan.desktop.ui.common.Dates
import zoukan.desktop.ui.common.EmptyScreen
import zoukan.desktop.ui.common.LazyColumn
import zoukan.desktop.ui.common.ListSelection
import zoukan.desktop.ui.common.LoadingScreen
import zoukan.desktop.ui.common.ScreenHeader
import zoukan.desktop.ui.common.SelectionBar
import zoukan.desktop.ui.common.Tooltip
import zoukan.desktop.ui.common.TooltipIconButton
import zoukan.desktop.ui.common.collectAsState
import zoukan.desktop.ui.common.coverOutline
import zoukan.desktop.ui.common.launchReporting
import zoukan.desktop.ui.common.pushUnique
import zoukan.desktop.ui.common.rememberContextMenuState
import zoukan.desktop.ui.downloads.DownloadIndicator
import zoukan.desktop.ui.downloads.DownloadsButton
import zoukan.desktop.ui.library.ClickKind
import zoukan.desktop.ui.library.LibraryUpdateProgress
import zoukan.desktop.ui.library.rememberLibraryUpdateRunning
import zoukan.desktop.ui.library.selectableClick
import zoukan.desktop.ui.manga.MangaScreen
import zoukan.desktop.ui.reader.ReaderScreen
import zoukan.desktop.ui.upcoming.UpcomingScreen
import zoukan.i18n.desktop.DMR
import zoukan.i18n.desktop.a_library_update_is_already_running
import zoukan.i18n.desktop.bookmark
import zoukan.i18n.desktop.cancel_download
import zoukan.i18n.desktop.chapter_subtitle_page
import zoukan.i18n.desktop.collapse
import zoukan.i18n.desktop.delete_downloads
import zoukan.i18n.desktop.deselect
import zoukan.i18n.desktop.download_failed
import zoukan.i18n.desktop.expand
import zoukan.i18n.desktop.new_chapters_in_your_library_from
import zoukan.i18n.desktop.no_recent_updates_press_refresh_to
import zoukan.i18n.desktop.no_updates_match_the_filters
import zoukan.i18n.desktop.open_entry
import zoukan.i18n.desktop.remove_bookmark
import zoukan.i18n.desktop.screen_action_failed_bookmark
import zoukan.i18n.desktop.screen_action_failed_delete_downloads
import zoukan.i18n.desktop.screen_action_failed_mark_read
import zoukan.i18n.desktop.select
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

// ZOUKAN -->
/** The entry fields the download folder's name is built from. */
internal fun downloadManga(item: UpdatesWithRelations): Manga =
    Manga.create().copy(id = item.mangaId, source = item.sourceId, ogTitle = item.ogMangaTitle)

/** The chapter fields the download folder's name is built from. */
internal fun downloadChapter(item: UpdatesWithRelations): Chapter =
    Chapter.create().copy(id = item.chapterId, mangaId = item.mangaId, name = item.chapterName, scanlator = item.scanlator, url = item.chapterUrl)
// ZOUKAN <--

class UpdatesScreenModel(
    getUpdates: GetUpdates = Injekt.get(),
    private val updateChapter: UpdateChapter = Injekt.get(),
    private val getFavorites: GetFavorites = Injekt.get(),
    private val getManga: GetManga = Injekt.get(),
    private val getChapter: GetChapter = Injekt.get(),
    private val downloadManager: DownloadManager = Injekt.get(),
    val preferences: UpdatesPreferences = Injekt.get(),
) : StateScreenModel<UpdatesScreenModel.State>(State()) {

    data class State(
        val loading: Boolean = true,
        val items: List<UpdatesWithRelations> = emptyList(),
        val filters: UpdatesFilters = UpdatesFilters(),
        // ZOUKAN -->
        /** Chapter ids picked for a bulk action, as Android's Updates selection */
        val selected: Set<Long> = emptySet(),
        /** Chapters downloaded to disk */
        val downloaded: Set<Long> = emptySet(),
        /** Chapters in the download queue, by chapter id */
        val queued: Map<Long, Download> = emptyMap(),
        // ZOUKAN <--
        // KMK -->
        /** The [groupByDateAndManga] keys of the groups the user expanded. */
        val expandedState: Set<String> = emptySet(),
        /** Precomputed grouped/sorted list items (computed on Dispatchers.Default). */
        @get:JvmName("updatesUiModel")
        val uiModel: List<UpdatesUiModel> = buildUpdatesUiModel(items),
        /** The chapters in the order the list shows them, an entry's chapters together under their leader. */
        val displayOrder: List<UpdatesWithRelations> = uiModel.mapNotNull { (it as? UpdatesUiModel.Item)?.item },
        // KMK <--
    ) {
        val selecting: Boolean get() = selected.isNotEmpty()
        val selectedItems: List<UpdatesWithRelations> get() = items.filter { it.chapterId in selected }

        // KMK -->
        /**
         * KMK's UpdatesScreenModel.State.getUiModel: a header for each day, then that day's chapters
         * grouped by entry. The first chapter of each entry leads its group; the others show only
         * while the group is expanded.
         */
        fun getUiModel(): List<UpdatesUiModel> = uiModel

        /**
         * Shift-click: this state with every chapter between the last selected one and [item]
         * selected; unchanged when [item] is no longer listed.
         */
        fun withRangeTo(item: UpdatesWithRelations): State =
            copy(selected = ListSelection(selected).selectRange(displayOrder.map { it.chapterId }, item.chapterId).ids)

        /** The chapters a row stands for: a folded group's leader stands for the entry's chapters of that day. */
        fun groupOf(item: UpdatesWithRelations): List<UpdatesWithRelations> {
            val key = item.groupByDateAndManga()
            if (key in expandedState) return listOf(item)
            val group = items.filter { it.groupByDateAndManga() == key }
            return if (group.firstOrNull()?.chapterId == item.chapterId) group else listOf(item)
        }
        // KMK <--
    }

    init {
        screenModelScope.launch {
            // As Android's UpdatesScreenModel: unread, started, bookmarked and excluded scanlators
            // filter in the query, downloaded on the result
            val filters = updatesFilters(preferences).distinctUntilChanged()

            @OptIn(ExperimentalCoroutinesApi::class)
            val updates = filters
                .map { it.copy(downloaded = TriState.DISABLED) }
                .distinctUntilChanged()
                .flatMapLatest { f ->
                    getUpdates.subscribe(
                        Instant.now().minus(90, ChronoUnit.DAYS),
                        unread = f.unread.toBooleanOrNull(),
                        started = f.started.toBooleanOrNull(),
                        bookmarked = f.bookmarked.toBooleanOrNull(),
                        hideExcludedScanlators = f.hideExcludedScanlators,
                    )
                }
            // ZOUKAN -->
            // More > Downloaded only shows only downloaded chapters, as Android's Updates
            val downloadedOnly = Injekt.get<zoukan.desktop.app.DesktopPreferences>().downloadedOnly().changes()
            // ZOUKAN <--
            combine(updates, filters, downloadedOnly, downloadManager.changes) { items, f, only, _ ->
                items to if (only) f.copy(downloaded = TriState.ENABLED_IS) else f
            }
                .collectLatest { (fetched, f) ->
                    val (items, uiModel, displayOrder) = withContext(Dispatchers.Default) {
                        // KMK -->
                        // Each entry's chapters of a day: the unread ones oldest first, then the read ones newest first
                        val all = sortUpdatesByDayAndRead(fetched)
                        // KMK <--
                        val filtered = if (f.downloaded == TriState.DISABLED) {
                            all
                        } else {
                            withContext(Dispatchers.IO) {
                                all.filter { item ->
                                    val downloaded = runCatching { isDownloaded(downloadManager, item) }.getOrDefault(false)
                                    if (f.downloaded == TriState.ENABLED_IS) downloaded else !downloaded
                                }
                            }
                        }
                        val built = buildUpdatesUiModel(filtered)
                        val order = built.mapNotNull { (it as? UpdatesUiModel.Item)?.item }
                        Triple(filtered, built, order)
                    }
                    val ids = items.mapTo(HashSet()) { it.chapterId }
                    mutableState.update {
                        it.copy(
                            loading = false,
                            items = items,
                            filters = f,
                            // Chapters that left the list leave the selection too
                            selected = ListSelection(it.selected).retain(ids).ids,
                            uiModel = uiModel,
                            displayOrder = displayOrder,
                        )
                    }
                    val downloaded = withContext(Dispatchers.IO) { downloadedIds(items) }
                    mutableState.update { it.copy(downloaded = downloaded) }
                }
        }
        screenModelScope.launch {
            downloadManager.queue
                .map { q -> q.associateBy { it.chapter.id } }
                .distinctUntilChanged()
                .collect { queued -> mutableState.update { it.copy(queued = queued) } }
        }
    }

    // ZOUKAN -->
    /**
     * The downloaded chapters of [items]. The download folder names come from the row itself (source,
     * the entry's own title, chapter name, scanlator and url), so this reads one folder per entry and
     * no database rows.
     */
    private fun downloadedIds(items: List<UpdatesWithRelations>): Set<Long> =
        items.filter { it.sourceId != LocalSource.ID }.groupBy { it.mangaId }.flatMapTo(HashSet()) { (_, list) ->
            runCatching { downloadManager.downloadedIds(downloadManga(list.first()), list.map(::downloadChapter)) }.getOrDefault(emptySet())
        }

    private fun isDownloaded(downloads: DownloadManager, item: UpdatesWithRelations): Boolean {
        if (item.sourceId == LocalSource.ID) return true
        return downloads.isDownloaded(downloadManga(item), downloadChapter(item))
    }
    // ZOUKAN <--

    fun setRead(item: UpdatesWithRelations, read: Boolean) = setRead(listOf(item), read)

    // ZOUKAN -->
    fun setRead(items: List<UpdatesWithRelations>, read: Boolean) {
        screenModelScope.launchReporting(
            failedMessage = { localized(DMR.strings.screen_action_failed_mark_read) },
            context = Dispatchers.IO,
        ) {
            val updates = items.map { item ->
                ChapterUpdate(id = item.chapterId, read = read, lastPageRead = if (read) null else 0L)
            }
            updateChapter.awaitAll(updates)
            if (read) {
                val newlyRead = items.filter { !it.read }.mapNotNull { getChapter.await(it.chapterId) }
                if (newlyRead.isNotEmpty()) downloadManager.afterMarkedRead(newlyRead)
            }
            done(items)
        }
    }

    fun setBookmark(items: List<UpdatesWithRelations>, bookmark: Boolean) {
        screenModelScope.launchReporting(
            failedMessage = { localized(DMR.strings.screen_action_failed_bookmark) },
            context = Dispatchers.IO,
        ) {
            updateChapter.awaitAll(items.map { ChapterUpdate(id = it.chapterId, bookmark = bookmark) })
            done(items)
        }
    }

    /** Chapters of [items] with their entry, grouped by entry; local chapters are left out. */
    private suspend fun byEntry(items: List<UpdatesWithRelations>): List<Pair<Manga, List<Chapter>>> =
        items.filter { it.sourceId != LocalSource.ID }.groupBy { it.mangaId }.mapNotNull { (mangaId, list) ->
            val manga = getManga.await(mangaId) ?: return@mapNotNull null
            manga to list.mapNotNull { getChapter.await(it.chapterId) }
        }

    fun download(items: List<UpdatesWithRelations>) {
        screenModelScope.launchReporting(
            failedMessage = { localized(DMR.strings.download_failed) },
            context = Dispatchers.IO,
        ) {
            downloadManager.enqueueAll(byEntry(items))
            done(items)
        }
    }

    fun deleteDownloads(items: List<UpdatesWithRelations>) {
        // A failure (the storage drive unplugged) is shown and keeps the selection, as the other actions here do
        screenModelScope.launchReporting(
            failedMessage = { localized(DMR.strings.screen_action_failed_delete_downloads) },
            context = Dispatchers.IO,
        ) {
            byEntry(items).forEach { (manga, chapters) -> downloadManager.delete(manga, chapters) }
            done(items)
        }
    }

    fun cancelDownload(item: UpdatesWithRelations) = downloadManager.cancel(setOf(item.chapterId))

    /**
     * Ends an action on [items]: an action on the selection clears it, and one on a chapter outside
     * the selection (its row's buttons or context menu) leaves the selection as it was.
     */
    private fun done(items: List<UpdatesWithRelations>) {
        val actionIds = items.mapTo(HashSet()) { it.chapterId }
        mutableState.update { state ->
            if (actionIds == state.selected) state.copy(selected = ListSelection(state.selected).clear().ids) else state
        }
    }

    /**
     * Selects [item] or clears it. As KMK's group selection, a folded group's leader takes the entry's
     * other chapters of that day with it.
     */
    fun toggleSelection(item: UpdatesWithRelations) = mutableState.update { state ->
        val ids = state.groupOf(item).map { it.chapterId }
        state.copy(selected = ListSelection(state.selected).toggleGroup(ids, item.chapterId).ids)
    }

    // KMK -->
    fun toggleExpandedState(key: String) = mutableState.update {
        it.copy(expandedState = if (key in it.expandedState) it.expandedState - key else it.expandedState + key)
    }
    // KMK <--

    /**
     * Shift-click: selects every chapter between the last selected one and [item], as Android's
     * long-press range selection.
     */
    fun selectRange(item: UpdatesWithRelations) = mutableState.update { it.withRangeTo(item) }

    fun selectAll() = mutableState.update { s ->
        s.copy(selected = ListSelection(s.selected).selectAll(s.items.map { it.chapterId }).ids)
    }

    fun invertSelection() = mutableState.update { s ->
        s.copy(selected = ListSelection(s.selected).invert(s.items.map { it.chapterId }).ids)
    }

    fun clearSelection() = mutableState.update { it.copy(selected = ListSelection(it.selected).clear().ids) }
    // ZOUKAN <--

    fun refresh() {
        if (!Injekt.get<LibraryUpdater>().start()) Toasts.show(localized(DMR.strings.a_library_update_is_already_running))
    }
}

@Composable
fun UpdatesTab(model: UpdatesScreenModel) {
    val state by model.state.collectAsState()
    // Only whether an update runs, so each progress tick doesn't recompose the whole list
    val updating by rememberLibraryUpdateRunning()
    val navigator = LocalNavigator.currentOrThrow
    // ZOUKAN -->
    // The chapters a delete-downloads question is for: from the selection bar or a right-click
    var confirmDelete by remember { mutableStateOf<List<UpdatesWithRelations>?>(null) }
    // ZOUKAN <--
    // Ctrl/Cmd + A selects every chapter shown; Escape clears the selection before it means "back"
    zoukan.desktop.ui.OnShortcut { action ->
        when (action) {
            zoukan.desktop.ui.Shortcuts.Action.SelectAll -> {
                model.selectAll()
                true
            }
            zoukan.desktop.ui.Shortcuts.Action.Back -> state.selecting.also { if (it) model.clearSelection() }
            else -> false
        }
    }
    Column(Modifier.fillMaxSize()) {
        if (state.selecting) {
            SelectionHeader(state, model, onDeleteDownloads = { confirmDelete = it })
        } else {
            ScreenHeader(localized(MR.strings.label_recent_updates), subtitle = localized(DMR.strings.new_chapters_in_your_library_from), showBack = false) {
                UpdatesFilterButton(model, state.filters)
                // Android's Updates toolbar opens Upcoming from its calendar button
                TooltipIconButton(Icons.Outlined.CalendarMonth, localized(MR.strings.action_view_upcoming), onClick = { navigator.pushUnique(UpcomingScreen) })
                DownloadsButton()
                TooltipIconButton(Icons.Outlined.Refresh, localized(MR.strings.action_update_library), onClick = model::refresh, enabled = !updating)
            }
        }
        LibraryUpdateProgress()
        when {
            state.loading -> LoadingScreen()
            state.items.isEmpty() && state.filters.active -> EmptyScreen(localized(DMR.strings.no_updates_match_the_filters))
            state.items.isEmpty() -> EmptyScreen(localized(DMR.strings.no_recent_updates_press_refresh_to))
            else -> {
                val visibleItems = remember(state.uiModel, state.expandedState) {
                    visibleUpdatesUiItems(state.uiModel, state.expandedState)
                }
                LazyColumn(Modifier.fillMaxSize()) {
                    // Android's "Library last updated" line above the updates
                    item(key = "updates-lastUpdated") { LastUpdatedLine() }
                    // KMK's updatesUiItems
                    items(
                        items = visibleItems,
                        contentType = {
                            when (it) {
                                is UpdatesUiModel.Header -> "header"
                                is UpdatesUiModel.Item -> "item"
                            }
                        },
                        key = { it.listKey() },
                    ) { uiItem ->
                        if (uiItem is UpdatesUiModel.Header) {
                            DateHeading(uiItem.date, uiItem.mangaCount, Modifier.padding(top = 4.dp))
                            return@items
                        }
                        val item = (uiItem as UpdatesUiModel.Item).item
                        // KMK -->
                        val isLeader = uiItem is UpdatesUiModel.Leader
                        val isExpanded = item.groupByDateAndManga() in state.expandedState
                        // KMK <--
                        UpdateRow(
                            item = item,
                            isLeader = isLeader,
                            isExpandable = uiItem.isExpandable,
                            expanded = isExpanded,
                            onToggleExpanded = { model.toggleExpandedState(item.groupByDateAndManga()) },
                            selected = item.chapterId in state.selected,
                            downloaded = item.chapterId in state.downloaded,
                            download = state.queued[item.chapterId],
                            onClick = { kind ->
                                when {
                                    kind == ClickKind.Range -> model.selectRange(item)
                                    kind == ClickKind.Toggle || state.selecting -> model.toggleSelection(item)
                                    else -> navigator.pushUnique(ReaderScreen(item.mangaId, item.chapterId))
                                }
                            },
                            onOpenManga = { navigator.pushUnique(MangaScreen(item.mangaId)) },
                            onRead = { model.setRead(item, !item.read) },
                            onDownload = { model.download(listOf(item)) },
                            onCancelDownload = { model.cancelDownload(item) },
                            onDeleteDownload = { model.deleteDownloads(listOf(item)) },
                        ) { menu ->
                            // A right click on a selected chapter acts on the whole selection; on
                            // any other chapter, on that chapter alone
                            val selected = item.chapterId in state.selected
                            UpdateContextMenu(
                                menu = menu,
                                state = state,
                                model = model,
                                item = item,
                                targets = if (selected) state.selectedItems else listOf(item),
                                selected = selected,
                                onOpen = { navigator.pushUnique(ReaderScreen(item.mangaId, item.chapterId)) },
                                onOpenManga = { navigator.pushUnique(MangaScreen(item.mangaId)) },
                                onDeleteDownloads = { confirmDelete = it },
                            )
                        }
                    }
                }
            }
        }
    }
    // ZOUKAN -->
    confirmDelete?.let { toDelete ->
        ConfirmDestructiveDialog(
            title = localized(DMR.strings.delete_downloads),
            text = localized(MR.strings.confirm_delete_chapters),
            confirmLabel = localized(DMR.strings.delete_downloads),
            onConfirm = { model.deleteDownloads(toDelete) },
            onDismiss = { confirmDelete = null },
        )
    }
    // ZOUKAN <--
}

/** "Library last updated: 5 minutes ago", kept current each minute, as Android's updatesLastUpdatedItem. */
@Composable
private fun LastUpdatedLine() {
    val preferences = remember { Injekt.get<LibraryPreferences>() }
    val last by preferences.lastUpdatedTimestamp().collectAsState()
    val now by produceState(System.currentTimeMillis()) {
        while (true) {
            delay(60_000)
            value = System.currentTimeMillis()
        }
    }
    Text(
        localized(MR.strings.updates_last_update_info, zoukan.desktop.ui.common.Dates.timeAgo(last, now)),
        fontStyle = FontStyle.Italic,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

/** The toolbar while chapters are selected: the count and the bulk actions, as on Android. */
@Composable
private fun SelectionHeader(state: UpdatesScreenModel.State, model: UpdatesScreenModel, onDeleteDownloads: (List<UpdatesWithRelations>) -> Unit) {
    val selected = state.selectedItems
    SelectionBar(
        count = selected.size,
        onClear = model::clearSelection,
        onSelectAll = model::selectAll,
        onInvert = model::invertSelection,
    ) {
        if (selected.any { !it.read }) {
            TooltipIconButton(Icons.Outlined.DoneAll, localized(MR.strings.action_mark_as_read), onClick = { model.setRead(selected, true) })
        }
        if (selected.any { it.read || it.lastPageRead > 0 }) {
            TooltipIconButton(Icons.Outlined.RemoveDone, localized(MR.strings.action_mark_as_unread), onClick = { model.setRead(selected, false) })
        }
        if (selected.any { !it.bookmark }) {
            TooltipIconButton(Icons.Outlined.BookmarkAdd, localized(DMR.strings.bookmark), onClick = { model.setBookmark(selected, true) })
        }
        if (selected.any { it.bookmark }) {
            TooltipIconButton(Icons.Outlined.BookmarkRemove, localized(DMR.strings.remove_bookmark), onClick = { model.setBookmark(selected, false) })
        }
        val remote = selected.filter { it.sourceId != LocalSource.ID }
        if (remote.any { it.chapterId !in state.downloaded && it.chapterId !in state.queued }) {
            TooltipIconButton(Icons.Outlined.Download, localized(MR.strings.action_download), onClick = { model.download(remote) })
        }
        if (remote.any { it.chapterId in state.downloaded }) {
            TooltipIconButton(Icons.Outlined.Delete, localized(DMR.strings.delete_downloads), onClick = { onDeleteDownloads(remote) })
        }
    }
}

/** A chapter's right-click menu: the selection toolbar's actions, for [targets]. */
@Composable
private fun ColumnScope.UpdateContextMenu(
    menu: ContextMenuState,
    state: UpdatesScreenModel.State,
    model: UpdatesScreenModel,
    item: UpdatesWithRelations,
    targets: List<UpdatesWithRelations>,
    selected: Boolean,
    onOpen: () -> Unit,
    onOpenManga: () -> Unit,
    onDeleteDownloads: (List<UpdatesWithRelations>) -> Unit,
) {
    if (targets.size == 1) {
        ContextMenuItem(menu, localized(MR.strings.label_read_chapters), Icons.AutoMirrored.Outlined.MenuBook, onClick = onOpen)
        ContextMenuItem(menu, localized(DMR.strings.open_entry), Icons.AutoMirrored.Outlined.OpenInNew, onClick = onOpenManga)
    }
    if (selected) {
        ContextMenuItem(menu, localized(DMR.strings.deselect), Icons.Outlined.Deselect) { model.toggleSelection(item) }
    } else {
        ContextMenuItem(menu, localized(DMR.strings.select), Icons.Outlined.CheckCircle) { model.toggleSelection(item) }
    }
    ContextMenuDivider()
    if (targets.any { !it.read }) {
        ContextMenuItem(menu, localized(MR.strings.action_mark_as_read), Icons.Outlined.DoneAll) { model.setRead(targets, true) }
    }
    if (targets.any { it.read || it.lastPageRead > 0 }) {
        ContextMenuItem(menu, localized(MR.strings.action_mark_as_unread), Icons.Outlined.RemoveDone) { model.setRead(targets, false) }
    }
    if (targets.any { !it.bookmark }) {
        ContextMenuItem(menu, localized(DMR.strings.bookmark), Icons.Outlined.BookmarkAdd) { model.setBookmark(targets, true) }
    }
    if (targets.any { it.bookmark }) {
        ContextMenuItem(menu, localized(DMR.strings.remove_bookmark), Icons.Outlined.BookmarkRemove) { model.setBookmark(targets, false) }
    }
    val remote = targets.filter { it.sourceId != LocalSource.ID }
    if (remote.any { it.chapterId !in state.downloaded && it.chapterId !in state.queued }) {
        ContextMenuItem(menu, localized(MR.strings.action_download), Icons.Outlined.Download) { model.download(remote) }
    }
    if (remote.size == 1 && remote.single().chapterId in state.queued) {
        ContextMenuItem(menu, localized(DMR.strings.cancel_download), Icons.Outlined.Close) { model.cancelDownload(remote.single()) }
    }
    if (remote.any { it.chapterId in state.downloaded }) {
        ContextMenuItem(menu, localized(DMR.strings.delete_downloads), Icons.Outlined.Delete) { onDeleteDownloads(remote) }
    }
}

// KMK -->
/** KMK's UpdatesUiModel: a day's header, or a chapter row that leads or follows its entry's group. */
sealed interface UpdatesUiModel {
    data class Header(val date: LocalDate, val mangaCount: Int) : UpdatesUiModel
    open class Item(open val item: UpdatesWithRelations, open val isExpandable: Boolean = false) : UpdatesUiModel

    /** The first chapter of an entry on a day: it shows the cover, the title and the collapse button. */
    data class Leader(override val item: UpdatesWithRelations, override val isExpandable: Boolean) : Item(item)
}

/**
 * The row's LazyColumn key, also what getUiModel de-duplicates by: a header by its day, a chapter
 * by its entry and id. Not hashCode, which collides for headers of the same month whose counts
 * differ by 31 times the gap in days (dropping a header, or crashing the list on a duplicate key).
 */
fun UpdatesUiModel.listKey(): String = when (this) {
    is UpdatesUiModel.Header -> "updatesHeader-${date.toEpochDay()}"
    is UpdatesUiModel.Item -> "updates-${item.mangaId}-${item.chapterId}"
}

/** String to identify which manga's update on which day it is collapsing */
fun UpdatesWithRelations.groupByDateAndManga() = "${Dates.toLocalDate(dateFetch).toEpochDay()}-$mangaId"

internal fun sortUpdatesByDayAndRead(fetched: List<UpdatesWithRelations>): List<UpdatesWithRelations> = fetched
    .groupBy { Dates.toLocalDate(it.dateFetch) }
    .flatMap { (_, mangas) ->
        mangas.groupBy { it.mangaId }
            .values
            .flatMap { mangaChapters ->
                val (unread, read) = mangaChapters.partition { !it.read }
                unread.sortedBy { it.dateFetch } + read.sortedByDescending { it.dateFetch }
            }
    }

internal fun buildUpdatesUiModel(items: List<UpdatesWithRelations>): List<UpdatesUiModel> = items
    .groupBy { Dates.toLocalDate(it.dateFetch) }
    .flatMap { (date, mangas) ->
        val header = UpdatesUiModel.Header(date, mangas.size)
        val mangaItems = mangas
            .groupBy { it.mangaId }
            .values
            .flatMap { mangaChapters ->
                val isExpandable = mangaChapters.size > 1
                var lastMangaId = -1L
                mangaChapters.map { chapter ->
                    if (chapter.mangaId != lastMangaId) {
                        lastMangaId = chapter.mangaId
                        UpdatesUiModel.Leader(chapter, isExpandable)
                    } else {
                        UpdatesUiModel.Item(chapter, isExpandable)
                    }
                }
            }
        listOf(header) + mangaItems
    }
    .distinctBy { it.listKey() }

internal fun visibleUpdatesUiItems(uiModel: List<UpdatesUiModel>, expandedState: Set<String>): List<UpdatesUiModel> =
    uiModel.filter { uiItem ->
        when (uiItem) {
            is UpdatesUiModel.Header, is UpdatesUiModel.Leader -> true
            is UpdatesUiModel.Item -> uiItem.item.groupByDateAndManga() in expandedState
        }
    }

/** Android's DateHeading (mihon upcoming) as the Updates screen uses it: the day and its chapter count. */
@Composable
private fun DateHeading(date: LocalDate, mangaCount: Int, modifier: Modifier = Modifier) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = modifier.fillMaxWidth().testTag("updates-header")) {
        Text(
            text = Dates.relative(date.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()),
            modifier = Modifier.padding(8.dp).padding(start = 8.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontWeight = FontWeight.SemiBold,
            style = MaterialTheme.typography.bodyMedium,
        )
        Badge(containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary) {
            Text("$mangaCount")
        }
    }
}

/** KMK's CollapseButton: a caret that points down while the group is collapsed and up while it is open. */
@Composable
private fun CollapseButton(expanded: Boolean, onToggle: () -> Unit) {
    val rotation by animateFloatAsState(if (expanded) 180f else 0f)
    val label = localized(if (expanded) DMR.strings.collapse else DMR.strings.expand)
    Tooltip(label) {
        IconButton(onClick = onToggle) {
            Icon(
                Icons.Outlined.KeyboardArrowDown,
                contentDescription = label,
                modifier = Modifier.rotate(rotation),
                tint = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

private val UpdateItemWidth = 44.dp
// KMK <--

@Composable
private fun UpdateRow(
    item: UpdatesWithRelations,
    // KMK -->
    isLeader: Boolean,
    isExpandable: Boolean,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    // KMK <--
    selected: Boolean,
    downloaded: Boolean,
    download: Download?,
    onClick: (ClickKind) -> Unit,
    onOpenManga: () -> Unit,
    onRead: () -> Unit,
    onDownload: () -> Unit,
    onCancelDownload: () -> Unit,
    onDeleteDownload: () -> Unit,
    contextMenu: @Composable ColumnScope.(ContextMenuState) -> Unit,
) {
    val menu = rememberContextMenuState()
    Box {
        Row(
            Modifier.fillMaxWidth()
                .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
                .selectableClick(menu::open, onClick)
                // KMK: a group's other chapters sit tight under its leader
                .padding(horizontal = 16.dp, vertical = if (isLeader) 6.dp else 0.dp)
                .testTag(if (isLeader) "updates-leader" else "updates-item"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // KMK -->
            if (isLeader) {
                CoverImage(
                    Cover.of(item.coverData),
                    Modifier.size(UpdateItemWidth, 60.dp).clip(Corners.Medium).coverOutline(Corners.Medium).clickable(onClick = onOpenManga),
                )
            } else {
                Box(Modifier.width(UpdateItemWidth))
            }
            // KMK <--
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f).alpha(if (item.read) 0.5f else 1f)) {
                // KMK -->
                if (isLeader) {
                    // KMK <--
                    Text(item.mangaTitle, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (!item.read) {
                        Icon(
                            Icons.Filled.Circle,
                            contentDescription = localized(MR.strings.unread),
                            modifier = Modifier.height(8.dp).padding(end = 4.dp),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }
                    if (item.bookmark) {
                        Icon(Icons.Default.Bookmark, null, Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary)
                    }
                    Text(
                        if (!item.read && item.lastPageRead > 0) localized(DMR.strings.chapter_subtitle_page, item.chapterName, item.lastPageRead + 1) else item.chapterName,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            // KMK -->
            if (isLeader && isExpandable) {
                CollapseButton(expanded = expanded, onToggle = onToggleExpanded)
            }
            // KMK <--
            if (item.read) {
                TooltipIconButton(Icons.Outlined.RemoveDone, localized(MR.strings.action_mark_as_unread), onClick = onRead)
            } else {
                TooltipIconButton(Icons.Outlined.DoneAll, localized(MR.strings.action_mark_as_read), onClick = onRead)
            }
            // ZOUKAN -->
            // Android's Updates rows end with the chapter's download button
            if (item.sourceId != LocalSource.ID) {
                DownloadIndicator(
                    downloaded = downloaded,
                    download = download,
                    onDownload = onDownload,
                    onCancel = onCancelDownload,
                    onDelete = onDeleteDownload,
                )
            }
            // ZOUKAN <--
        }
        ContextMenu(menu) { contextMenu(menu) }
    }
}
