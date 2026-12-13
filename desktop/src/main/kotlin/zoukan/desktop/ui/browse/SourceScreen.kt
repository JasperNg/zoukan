package zoukan.desktop.ui.browse

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.triStateToggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.CheckBoxOutlineBlank
import androidx.compose.material.icons.filled.DisabledByDefault
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Bookmark
import androidx.compose.material.icons.outlined.DynamicFeed
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.core.model.rememberScreenModel
import cafe.adriel.voyager.core.screen.Screen
import cafe.adriel.voyager.core.screen.ScreenKey
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.tachiyomi.source.ConfigurableSource
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.online.HttpSource
import exh.source.isEhBasedSource
import exh.source.isMdBasedSource
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_cancel
import tachiyomi.i18n.action_delete
import tachiyomi.i18n.action_filter
import tachiyomi.i18n.action_reset
import tachiyomi.i18n.action_retry
import tachiyomi.i18n.action_save
import tachiyomi.i18n.latest
import tachiyomi.i18n.name
import tachiyomi.i18n.popular
import tachiyomi.i18n.source_settings
import tachiyomi.i18n.sy.SYMR
import tachiyomi.i18n.sy.mangadex_follows
import tachiyomi.i18n.sy.random
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import zoukan.desktop.compat.localized
import zoukan.desktop.ui.common.DropdownMenu
import zoukan.desktop.ui.common.EmptyScreen
import zoukan.desktop.ui.common.LazyColumn
import zoukan.desktop.ui.common.RowCheckbox
import zoukan.desktop.ui.common.ScreenHeader
import zoukan.desktop.ui.common.SearchField
import zoukan.desktop.ui.common.TooltipIconButton
import zoukan.desktop.ui.common.checkRow
import zoukan.desktop.ui.common.collectAsState
import zoukan.desktop.ui.common.onRightClick
import zoukan.desktop.ui.manga.MangaScreen
import zoukan.desktop.ui.settings.SourceSettingsScreen
import zoukan.i18n.desktop.DMR
import zoukan.i18n.desktop.delete_the_saved_search
import zoukan.i18n.desktop.filtered
import zoukan.i18n.desktop.filters
import zoukan.i18n.desktop.load_more
import zoukan.i18n.desktop.nothing_found
import zoukan.i18n.desktop.open_the_site_sign_in_cloudflare
import zoukan.i18n.desktop.save_this_search
import zoukan.i18n.desktop.search_2
import zoukan.i18n.desktop.source_not_installed_2
import zoukan.i18n.desktop.this_sources_extension_is_not_installed
import zoukan.i18n.desktop.this_sources_feed

data class SourceScreen(
    val sourceId: Long,
    val latest: Boolean = false,
    val query: String? = null,
    // ZOUKAN -->
    val genre: String? = null,
    val savedSearch: Long? = null,
    /** The MangaDex follows, as Android's MangaDexFollowsScreen */
    val follows: Boolean = false,
    /** Incremented when an entry search replaces an open [SourceScreen] so Voyager creates a fresh screen model. */
    val searchVersion: Int = 0,
    // ZOUKAN <--
) : Screen {
    // Ends with / because Voyager disposes every screen model whose key starts with a
    // disposed screen's key: without it, leaving manga-1 cancelled manga-12's work
    override val key: ScreenKey = "source-$sourceId-$latest-$query-$genre-$savedSearch-$follows-$searchVersion/"

    @Composable
    override fun Content() {
        val model = rememberScreenModel {
            SourceScreenModel(
                sourceId = sourceId,
                latest = latest,
                initialQuery = query,
                initialGenre = genre,
                savedSearchId = savedSearch,
                follows = follows,
            )
        }
        val state by model.state.collectAsState()
        val navigator = LocalNavigator.currentOrThrow
        // ZOUKAN -->
        val libraryToggle = rememberQuickLibraryToggle()
        QuickLibraryToggleDialogs(libraryToggle)
        // ZOUKAN <--
        val source = model.source
        var searchText by rememberSaveable { mutableStateOf(query.orEmpty()) }
        LaunchedEffect(state.listing) {
            searchText = (state.listing as? SourceScreenModel.Listing.Search)?.query.orEmpty()
        }
        var showFilters by rememberSaveable { mutableStateOf(false) }
        // ZOUKAN -->
        val bulk = remember { BulkFavorite() }
        val displayModePreference = remember { Injekt.get<eu.kanade.domain.source.service.SourcePreferences>().sourceDisplayMode() }
        val displayMode by displayModePreference.collectAsState()
        val ehentaiPreference = remember { Injekt.get<exh.source.ExhPreferences>().enhancedEHentaiView() }
        val ehentaiBrowseDisplayMode by ehentaiPreference.collectAsState()
        // ZOUKAN <--

        Column(Modifier.fillMaxSize()) {
            // ZOUKAN -->
            // The follows have only the display mode and selection, as BrowseSourceSimpleToolbar
            if (follows) {
                ScreenHeader(localized(SYMR.strings.mangadex_follows), subtitle = source?.name) {
                    if (source != null) {
                        BrowseDisplayModeButton(displayMode) { displayModePreference.set(it) }
                        BulkSelectButton(bulk)
                    }
                }
            } else {
                // ZOUKAN <--
                ScreenHeader(source?.name ?: localized(DMR.strings.source_not_installed_2), subtitle = source?.let { languageName(it.lang) }) {
                    SearchField(
                        searchText,
                        { searchText = it },
                        localized(DMR.strings.search_2, source?.name.orEmpty()),
                        Modifier.width(300.dp),
                        onSearch = { model.search(searchText) },
                    )
                    if (source != null && model.hasFilters) {
                        TooltipIconButton(Icons.Outlined.FilterList, localized(DMR.strings.filters), onClick = { showFilters = !showFilters })
                    }
                    // ZOUKAN -->
                    // E-Hentai's detailed list has no other display modes, as on Android
                    if (source != null && !(source.isEhBasedSource() && ehentaiBrowseDisplayMode)) {
                        BrowseDisplayModeButton(displayMode) { displayModePreference.set(it) }
                    }
                    if (source != null) BulkSelectButton(bulk)
                    // ZOUKAN <--
                    if (source != null) {
                        TooltipIconButton(Icons.Outlined.DynamicFeed, localized(DMR.strings.this_sources_feed), onClick = { navigator.push(SourceFeedScreen(source.id)) })
                    }
                    if (source is HttpSource) {
                        TooltipIconButton(Icons.Outlined.Public, localized(DMR.strings.open_the_site_sign_in_cloudflare), onClick = { model.openWebsite() })
                    }
                    if (source is ConfigurableSource) {
                        TooltipIconButton(Icons.Outlined.Settings, localized(MR.strings.source_settings), onClick = { navigator.push(SourceSettingsScreen(source.id)) })
                    }
                }
                Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = state.listing == SourceScreenModel.Listing.Popular,
                        onClick = { model.setListing(SourceScreenModel.Listing.Popular) },
                        label = { Text(localized(MR.strings.popular)) },
                    )
                    if (source?.supportsLatest == true) {
                        FilterChip(
                            selected = state.listing == SourceScreenModel.Listing.Latest,
                            onClick = { model.setListing(SourceScreenModel.Listing.Latest) },
                            label = { Text(localized(MR.strings.latest)) },
                        )
                    }
                    (state.listing as? SourceScreenModel.Listing.Search)?.takeIf { state.savedSearch == null }?.let {
                        FilterChip(selected = true, onClick = {}, label = { Text(if (it.query.isBlank()) localized(DMR.strings.filtered) else "\"${it.query}\"") })
                    }
                    // ZOUKAN -->
                    // Saved searches; right-click one to delete it
                    state.savedSearches.forEach { saved ->
                        var confirm by remember { mutableStateOf(false) }
                        FilterChip(
                            selected = state.savedSearch == saved.id,
                            onClick = { model.applySavedSearch(saved) },
                            label = { Text(saved.name) },
                            leadingIcon = { Icon(Icons.Outlined.Bookmark, null, Modifier.size(16.dp)) },
                            modifier = Modifier.onRightClick { confirm = true },
                        )
                        if (confirm) {
                            AlertDialog(
                                onDismissRequest = { confirm = false },
                                title = { Text(localized(DMR.strings.delete_the_saved_search, saved.name)) },
                                confirmButton = {
                                    TextButton(onClick = {
                                        confirm = false
                                        model.deleteSavedSearch(saved.id)
                                    }) { Text(localized(MR.strings.action_delete)) }
                                },
                                dismissButton = { TextButton(onClick = { confirm = false }) { Text(localized(MR.strings.action_cancel)) } },
                            )
                        }
                    }
                    // ZOUKAN <--
                }
                // ZOUKAN -->
            }
            BulkFavoriteBar(bulk, state.items)
            // ZOUKAN <--
            Row(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    if (source == null) {
                        EmptyScreen(localized(DMR.strings.this_sources_extension_is_not_installed))
                    } else if (state.items.isEmpty() && !state.loading && state.error == null && !state.hasNextPage) {
                        EmptyScreen(localized(DMR.strings.nothing_found))
                    } else if (state.items.isEmpty() && state.error != null) {
                        EmptyScreen(state.error!!, actionLabel = localized(MR.strings.action_retry), onAction = model::retry)
                    } else {
                        // ZOUKAN -->
                        val sourcePreferences = remember { Injekt.get<eu.kanade.domain.source.service.SourcePreferences>() }
                        val hideInLibrary by sourcePreferences.hideInLibraryItems().collectAsState()
                        val shown = if (hideInLibrary) state.items.filterNot { it.id in state.favorites } else state.items
                        // The display mode (compact, comfortable or panorama grid, or list), as Android's BrowseSourceContent
                        BrowseSourceContent(
                            source = source,
                            items = shown,
                            metadata = state.metadata,
                            favorites = state.favorites,
                            displayMode = displayMode,
                            ehentaiBrowseDisplayMode = ehentaiBrowseDisplayMode,
                            listingKey = state.listing,
                            isSelected = bulk::isSelected,
                            onMangaClick = { manga -> if (bulk.active) bulk.toggle(manga) else navigator.push(MangaScreen(manga.id)) },
                            // While selecting, right-click selects; otherwise it adds or removes (Android's long press)
                            onMangaSecondaryClick = { manga -> if (bulk.active) bulk.toggle(manga) else libraryToggle.toggle(manga) },
                            onNearEnd = model::loadNextPage,
                            // A page that "hide entries in library" filters out entirely still asks for the next one
                            loadedCount = state.items.size,
                        ) {
                            // ZOUKAN <--
                            Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                                when {
                                    state.loading -> CircularProgressIndicator()
                                    state.error != null -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        Text(state.error!!, color = MaterialTheme.colorScheme.error)
                                        TextButton(onClick = model::retry) { Text(localized(MR.strings.action_retry)) }
                                    }
                                    state.hasNextPage -> TextButton(onClick = model::loadNextPage) { Text(localized(DMR.strings.load_more)) }
                                }
                            }
                        }
                    }
                }
                if (showFilters && source != null) {
                    VerticalDivider()
                    FilterPanel(
                        model,
                        state.filterVersion,
                        onApplyFilters = { model.applyFilters(searchText) },
                        // ZOUKAN -->
                        // MangaDex's Random and Follows, as Android's MangaDexFilterHeader
                        openMangaDexRandom = if (source.isMdBasedSource()) {
                            { model.mangaDexRandom { navigator.replace(SourceScreen(sourceId, query = "id:$it")) } }
                        } else {
                            null
                        },
                        openMangaDexFollows = if (source.isMdBasedSource()) {
                            { navigator.push(SourceScreen(sourceId, follows = true)) }
                        } else {
                            null
                        },
                        // ZOUKAN <--
                    )
                }
            }
        }
    }
}

@Composable
internal fun FilterPanel(
    model: SourceScreenModel,
    version: Int,
    onApplyFilters: () -> Unit = { model.applyFilters() },
    // ZOUKAN -->
    openMangaDexRandom: (() -> Unit)? = null,
    openMangaDexFollows: (() -> Unit)? = null,
    // ZOUKAN <--
) {
    Column(Modifier.width(340.dp).fillMaxHeight()) {
        Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = model::resetFilters) { Text(localized(MR.strings.action_reset)) }
            // ZOUKAN -->
            var saving by remember { mutableStateOf(false) }
            TextButton(onClick = { saving = true }) { Text(localized(MR.strings.action_save)) }
            if (saving) {
                var name by remember { mutableStateOf("") }
                AlertDialog(
                    onDismissRequest = { saving = false },
                    title = { Text(localized(DMR.strings.save_this_search)) },
                    text = { OutlinedTextField(name, { name = it }, singleLine = true, label = { Text(localized(MR.strings.name)) }) },
                    confirmButton = {
                        TextButton(enabled = name.isNotBlank(), onClick = {
                            saving = false
                            model.saveSearch(name)
                        }) { Text(localized(MR.strings.action_save)) }
                    },
                    dismissButton = { TextButton(onClick = { saving = false }) { Text(localized(MR.strings.action_cancel)) } },
                )
            }
            // ZOUKAN <--
            Spacer(Modifier.weight(1f))
            Button(onClick = onApplyFilters) { Text(localized(MR.strings.action_filter)) }
        }
        HorizontalDivider()
        // SY: "Expand all search filters by default" opens the sort and group filters
        val startExpanded = remember { Injekt.get<UiPreferences>().expandFilters().get() }
        // FilterList.equals always returns false, so key by instance identity instead of FilterList.equals
        val expandedStates = remember(IdentityKey(model.filters)) { mutableStateMapOf<Any, Boolean>() }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 8.dp)) {
            // ZOUKAN -->
            if (openMangaDexRandom != null && openMangaDexFollows != null) {
                item(key = "mangadex-header") {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton(onClick = openMangaDexRandom) { Text(localized(SYMR.strings.random)) }
                        TextButton(onClick = openMangaDexFollows) { Text(localized(SYMR.strings.mangadex_follows)) }
                    }
                }
            }
            // ZOUKAN <--
            itemsIndexed(model.filters.toList(), key = { i, _ -> i }) { i, filter ->
                FilterItem(
                    filter = filter,
                    version = version,
                    onChange = model::filtersChanged,
                    startExpanded = startExpanded,
                    itemKey = i,
                    expandedStates = expandedStates,
                    onApply = onApplyFilters,
                )
            }
        }
    }
}

private class IdentityKey(val value: Any?) {
    override fun equals(other: Any?): Boolean = other is IdentityKey && value === other.value
    override fun hashCode(): Int = System.identityHashCode(value)
}

private fun Modifier.submitOnEnter(onApply: () -> Unit): Modifier = onPreviewKeyEvent { event ->
    if (event.type == KeyEventType.KeyDown && (event.key == Key.Enter || event.key == Key.NumPadEnter)) {
        onApply()
        true
    } else {
        false
    }
}

// [version] changes whenever a filter's state does: Filter.state is not Compose state, so the
// parameter is what makes the items redraw
@Composable
private fun FilterItem(
    filter: Filter<*>,
    version: Int,
    onChange: () -> Unit,
    startExpanded: Boolean,
    itemKey: Any,
    expandedStates: MutableMap<Any, Boolean>,
    onApply: () -> Unit,
) {
    when (filter) {
        is Filter.Header -> Text(
            filter.name,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        is Filter.Separator -> HorizontalDivider(Modifier.padding(vertical = 4.dp))
        is Filter.CheckBox -> Row(
            Modifier.fillMaxWidth().checkRow(filter.state, onChange = {
                filter.state = it
                onChange()
            })
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RowCheckbox(checked = filter.state, onCheckedChange = null)
            Spacer(Modifier.width(8.dp))
            Text(filter.name)
        }
        is Filter.TriState -> Row(
            Modifier.fillMaxWidth().triStateToggleable(
                state = when (filter.state) {
                    Filter.TriState.STATE_INCLUDE -> ToggleableState.On
                    Filter.TriState.STATE_EXCLUDE -> ToggleableState.Indeterminate
                    else -> ToggleableState.Off
                },
                role = Role.Checkbox,
            ) {
                filter.state = when (filter.state) {
                    Filter.TriState.STATE_IGNORE -> Filter.TriState.STATE_INCLUDE
                    Filter.TriState.STATE_INCLUDE -> Filter.TriState.STATE_EXCLUDE
                    else -> Filter.TriState.STATE_IGNORE
                }
                onChange()
            }.padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val (icon, tint) = when (filter.state) {
                Filter.TriState.STATE_INCLUDE -> Icons.Default.CheckBox to MaterialTheme.colorScheme.primary
                Filter.TriState.STATE_EXCLUDE -> Icons.Default.DisabledByDefault to MaterialTheme.colorScheme.error
                else -> Icons.Default.CheckBoxOutlineBlank to MaterialTheme.colorScheme.onSurfaceVariant
            }
            Icon(icon, null, tint = tint)
            Spacer(Modifier.width(12.dp))
            Text(filter.name)
        }
        is Filter.Text -> OutlinedTextField(
            value = filter.state,
            onValueChange = {
                filter.state = it
                onChange()
            },
            label = { Text(filter.name) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).submitOnEnter(onApply),
        )
        is Filter.Select<*> -> {
            var open by remember { mutableStateOf(false) }
            Box(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        "${filter.name}: ${filter.values.getOrNull(filter.state)?.toString().orEmpty()}",
                        modifier = Modifier.weight(1f),
                    )
                    Icon(Icons.Outlined.ExpandMore, null)
                }
                DropdownMenu(open, onDismissRequest = { open = false }) {
                    filter.values.forEachIndexed { i, value ->
                        DropdownMenuItem(text = { Text(value.toString()) }, onClick = {
                            filter.state = i
                            open = false
                            onChange()
                        })
                    }
                }
            }
        }
        is Filter.Sort -> {
            val expanded = expandedStates[itemKey] ?: startExpanded
            GroupHeader(filter.name, expanded) { expandedStates[itemKey] = !expanded }
            if (expanded) {
                filter.values.forEachIndexed { i, value ->
                    val selection = filter.state
                    Row(
                        Modifier.fillMaxWidth().clickable {
                            filter.state = Filter.Sort.Selection(i, if (selection?.index == i) !selection.ascending else false)
                            onChange()
                        }.padding(start = 32.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.width(32.dp)) {
                            if (selection?.index == i) {
                                Icon(
                                    if (selection.ascending) Icons.Outlined.ArrowUpward else Icons.Outlined.ArrowDownward,
                                    null,
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                        Text(value)
                    }
                }
            }
        }
        is Filter.Group<*> -> {
            val expanded = expandedStates[itemKey] ?: startExpanded
            GroupHeader(filter.name, expanded) { expandedStates[itemKey] = !expanded }
            if (expanded) {
                Column(Modifier.padding(start = 16.dp)) {
                    filter.state.filterIsInstance<Filter<*>>().forEachIndexed { childIndex, child ->
                        FilterItem(
                            filter = child,
                            version = version,
                            onChange = onChange,
                            startExpanded = startExpanded,
                            itemKey = "$itemKey-$childIndex",
                            expandedStates = expandedStates,
                            onApply = onApply,
                        )
                    }
                }
            }
        }
        is Filter.AutoComplete -> OutlinedTextField(
            value = filter.state.joinToString(", "),
            onValueChange = { text ->
                filter.state = text.split(',').map(String::trim).filter(String::isNotEmpty)
                onChange()
            },
            label = { Text(filter.name) },
            placeholder = { Text(filter.hint) },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).submitOnEnter(onApply),
        )
    }
}

@Composable
private fun GroupHeader(name: String, expanded: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null)
    }
}
