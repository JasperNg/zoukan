package zoukan.desktop.ui.browse

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.DoneAll
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.core.model.StateScreenModel
import cafe.adriel.voyager.core.model.rememberScreenModel
import cafe.adriel.voyager.core.model.screenModelScope
import cafe.adriel.voyager.core.screen.Screen
import cafe.adriel.voyager.core.screen.ScreenKey
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.source.service.SourcePreferences.GlobalSearchSourceFilter
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.online.HttpSource
import exh.source.MERGED_SOURCE_ID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import logcat.LogPriority
import mihon.domain.manga.model.toDomainManga
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_retry
import tachiyomi.i18n.has_results
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import xyz.nulldev.androidcompat.util.rethrowIfFatal
import xyz.nulldev.androidcompat.util.rethrowIfVmFailure
import zoukan.desktop.app.AppScope
import zoukan.desktop.app.DesktopPreferences
import zoukan.desktop.app.Toasts
import zoukan.desktop.browser.BrowserWindow
import zoukan.desktop.browser.JcefRuntime
import zoukan.desktop.compat.localized
import zoukan.desktop.local.LocalSource
import zoukan.desktop.ui.common.LazyColumn
import zoukan.desktop.ui.common.ScreenHeader
import zoukan.desktop.ui.common.TooltipIconButton
import zoukan.desktop.ui.common.collectAsState
import zoukan.desktop.ui.manga.MangaScreen
import zoukan.desktop.ui.manga.PickDialog
import zoukan.desktop.ui.manga.SearchAgainField
import zoukan.desktop.ui.manga.SearchPurpose
import zoukan.desktop.ui.migration.MigrationPicks
import zoukan.i18n.desktop.DMR
import zoukan.i18n.desktop.all_sources
import zoukan.i18n.desktop.merge_with
import zoukan.i18n.desktop.migrate_to
import zoukan.i18n.desktop.no_results
import zoukan.i18n.desktop.of_sources
import zoukan.i18n.desktop.open_the_site_sign_in_cloudflare
import zoukan.i18n.desktop.opening
import zoukan.i18n.desktop.pick_an_entry_in_one_of
import zoukan.i18n.desktop.pinned_only
import zoukan.i18n.desktop.search
import zoukan.i18n.desktop.sign_in_or_pass_the_sites
import zoukan.i18n.desktop.source_blocked_open_the_site
import zoukan.i18n.desktop.source_no_connection
import zoukan.i18n.desktop.source_timed_out
import zoukan.i18n.desktop.the_built_in_browser_could_not
import zoukan.i18n.desktop.this_source_has_no_website
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeoutException

/**
 * Runs a source's request with the browse screens' time limit, failing with an ordinary
 * [TimeoutException] past it. withTimeout's own TimeoutCancellationException is a
 * CancellationException, which the callers rethrow, so a slow source stayed loading forever
 * instead of showing as failed. Cancelling the caller (leaving the screen) still cancels.
 */
internal suspend fun <T> withSourceTimeout(millis: Long = 60_000, block: suspend CoroutineScope.() -> T): T =
    try {
        withTimeout(millis, block)
    } catch (e: TimeoutCancellationException) {
        throw TimeoutException(e.message)
    }

/**
 * A browse screen's error text for a source that failed: a timeout, a site that blocks the request
 * (HTTP 403 or 503, as a Cloudflare check answers) and a connection that fails get a translated
 * message; other errors keep their own text.
 */
internal fun sourceErrorMessage(e: Throwable): String = when (e) {
    is TimeoutException, is SocketTimeoutException -> localized(DMR.strings.source_timed_out)
    is HttpException ->
        if (e.code == 403 || e.code == 503) localized(DMR.strings.source_blocked_open_the_site) else e.message.orEmpty()
    is UnknownHostException, is ConnectException -> localized(DMR.strings.source_no_connection)
    else -> e.message ?: e::class.simpleName.orEmpty()
}

class GlobalSearchScreenModel(
    val query: String,
    // ZOUKAN -->
    /** A source to leave out: the one an entry migrates away from */
    excludeSource: Long? = null,
    /** Only the enabled sources (languages, not disabled), as Android's global search */
    enabledOnly: Boolean = false,
    // ZOUKAN <--
    sourceManager: SourceManager = Injekt.get(),
    preferences: DesktopPreferences = Injekt.get(),
    private val networkToLocalManga: NetworkToLocalManga = Injekt.get(),
    // ZOUKAN -->
    private val sourcePreferences: SourcePreferences = Injekt.get(),
    private val appScope: CoroutineScope = AppScope,
    private val isBrowserStarted: () -> Boolean = { JcefRuntime.startedInThisProcess },
    private val openSiteWindow: (url: String, message: String) -> Boolean = { url, message ->
        val window = BrowserWindow(url, message = message)
        if (!window.open()) {
            false
        } else {
            window.await(Long.MAX_VALUE)
            true
        }
    },
    // ZOUKAN <--
) : StateScreenModel<Map<Long, GlobalSearchScreenModel.Result>>(emptyMap()) {

    sealed interface Result {
        data object Loading : Result
        data class Success(val manga: List<Manga>) : Result
        data class Error(val message: String) : Result
    }

    // ZOUKAN -->
    private val pinned = preferences.pinnedSources().get()

    /** Every source the search can use; [sources] is the part the pinned filter keeps */
    val allSources: List<CatalogueSource> = run {
        val languages = preferences.enabledLanguages().get()
        val disabled = sourcePreferences.disabledSources().get()
        sourceManager.getAll().filterIsInstance<CatalogueSource>()
            .filter { it.id != MERGED_SOURCE_ID && it.id != excludeSource }
            .filter { !enabledOnly || ((it.lang in languages || it is LocalSource) && it.id.toString() !in disabled) }
            .sortedWith(compareBy({ it.id.toString() !in pinned }, { it.name.lowercase() }))
    }

    /** KMK's "Pinned only" chip shows only when there are pinned sources to search */
    val hasPinned: Boolean = allSources.any { it.id.toString() in pinned }

    val sourceFilter = sourcePreferences.globalSearchPinnedState()
    val onlyWithResults = sourcePreferences.globalSearchFilterState()

    /** The sources the search uses with the [filter] chip as it is */
    fun sources(filter: GlobalSearchSourceFilter): List<CatalogueSource> =
        if (filter == GlobalSearchSourceFilter.PinnedOnly && hasPinned) {
            allSources.filter { it.id.toString() in pinned }
        } else {
            allSources
        }

    val sources: List<CatalogueSource> get() = sources(sourceFilter.get())

    private val permits = Semaphore(5)
    private val searchJobs = ConcurrentHashMap<Long, Job>()
    private val openingWebsites = ConcurrentHashMap<Long, Job>()

    @Volatile
    private var disposed = false

    override fun onDispose() {
        disposed = true
        super.onDispose()
    }

    init {
        search()
    }

    fun setSourceFilter(filter: GlobalSearchSourceFilter) {
        sourceFilter.set(filter)
        if (filter == GlobalSearchSourceFilter.PinnedOnly && hasPinned) {
            val pinnedIds = allSources.filter { it.id.toString() in pinned }.mapTo(HashSet()) { it.id }
            val cancelled = HashSet<Long>()
            searchJobs.keys.toList().forEach { id ->
                if (id !in pinnedIds) {
                    searchJobs.remove(id)?.let { job ->
                        job.cancel()
                        cancelled += id
                    }
                }
            }
            if (cancelled.isNotEmpty()) {
                mutableState.update { current ->
                    current.filterNot { (id, result) -> id in cancelled && result == Result.Loading }
                }
            }
        }
        search()
    }

    fun toggleOnlyWithResults() = onlyWithResults.set(!onlyWithResults.get())

    /** Searches one source again, after it failed; the other rows stay as they are */
    fun retry(sourceId: Long) {
        val source = allSources.firstOrNull { it.id == sourceId } ?: return
        mutableState.update { it + (sourceId to Result.Loading) }
        searchSource(source)
    }

    /**
     * Opens [source]'s website in the built-in browser to pass a Cloudflare check or sign in, then
     * retries that source's search when the window closes.
     */
    fun openWebsite(source: HttpSource) {
        val url = source.baseUrl.takeIf { it.isNotBlank() }
            ?: return Toasts.show(localized(DMR.strings.this_source_has_no_website))
        if (openingWebsites.containsKey(source.id)) return
        lateinit var browserJob: Job
        browserJob = appScope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            val opened = try {
                openSiteWindow(url, localized(DMR.strings.sign_in_or_pass_the_sites))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                e.rethrowIfFatal()
                logcat(LogPriority.ERROR, e) { "Could not open the built-in browser" }
                false
            }
            if (!opened) {
                Toasts.show(localized(DMR.strings.the_built_in_browser_could_not))
                return@launch
            }
            if (!disposed && screenModelScope.isActive) {
                withContext(Dispatchers.Main) {
                    if (!disposed && screenModelScope.isActive) retry(source.id)
                }
            }
        }
        if (openingWebsites.putIfAbsent(source.id, browserJob) != null) {
            browserJob.cancel()
            return
        }
        browserJob.invokeOnCompletion { openingWebsites.remove(source.id, browserJob) }
        if (!isBrowserStarted()) Toasts.show(localized(DMR.strings.opening))
        browserJob.start()
    }

    /** Searches the sources the filter adds; results already in stay, as on Android */
    private fun search() {
        val missing = sources.filter { it.id !in state.value }
        mutableState.update { it + missing.associate { source -> source.id to Result.Loading } }
        missing.forEach(::searchSource)
        // ZOUKAN <--
    }

    // ZOUKAN -->
    /** Searches one source and puts its result in its row */
    private fun searchSource(source: CatalogueSource) {
        searchJobs.remove(source.id)?.cancel()
        lateinit var job: Job
        job = screenModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                val result = permits.withPermit {
                    try {
                        val page = withContext(Dispatchers.IO) {
                            withSourceTimeout { source.getSearchManga(1, query, source.getFilterList()) }
                        }
                        val manga = withContext(Dispatchers.IO) {
                            networkToLocalManga(page.mangas.map { it.toDomainManga(source.id) })
                        }
                        // A source can list the same title twice on a page; the row is keyed by id
                        Result.Success(manga.distinctBy { it.id })
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        // The row shows the error before a fatal error goes on, not loading for good
                        val error = Result.Error(sourceErrorMessage(e))
                        if (searchJobs[source.id] === job) {
                            mutableState.update { it + (source.id to error) }
                        }
                        e.rethrowIfVmFailure()
                        error
                    }
                }
                if (searchJobs[source.id] === job) {
                    mutableState.update { it + (source.id to result) }
                }
            } finally {
                searchJobs.remove(source.id, job)
            }
        }
        searchJobs[source.id] = job
        job.start()
    }
    // ZOUKAN <--
}

data class GlobalSearchScreen(
    val query: String,
    // ZOUKAN -->
    /** What picking a result does: open it, merge it into an entry, or migrate an entry to it */
    val purpose: SearchPurpose = SearchPurpose.Browse,
    // ZOUKAN <--
) : Screen {
    // Ends with / because Voyager disposes every screen model whose key starts with a
    // disposed screen's key: without it, leaving manga-1 cancelled manga-12's work
    override val key: ScreenKey = "global-search-$query-$purpose/"

    @Composable
    override fun Content() {
        // ZOUKAN -->
        val model = rememberScreenModel {
            GlobalSearchScreenModel(query, excludeSource = purpose.excludedSource(), enabledOnly = purpose == SearchPurpose.Browse)
        }
        // ZOUKAN <--
        val results by model.state.collectAsState()
        val navigator = LocalNavigator.currentOrThrow
        // ZOUKAN -->
        var picked by remember { mutableStateOf<Manga?>(null) }
        picked?.let { manga -> PickDialog(purpose, manga, onDismiss = { picked = null }) }
        val sourceFilter by model.sourceFilter.collectAsState()
        val onlyWithResults by model.onlyWithResults.collectAsState()
        val bulk = remember { BulkFavorite() }
        val panoramaCover by remember { Injekt.get<UiPreferences>().usePanoramaCoverFlow() }.collectAsState()
        val coverRatios = remember { CoverRatioCache() }
        // ZOUKAN -->
        // A result's right click adds or removes it (Android's long press) outside selecting
        val libraryToggle = rememberQuickLibraryToggle()
        QuickLibraryToggleDialogs(libraryToggle)
        // ZOUKAN <--
        val sources = remember(sourceFilter) { model.sources(sourceFilter) }
        // ZOUKAN <--
        // Sources with results first, then the ones still searching, then empty and failed ones
        val ordered = remember(sources, results, onlyWithResults) {
            sources.sortedBy {
                when (val r = results[it.id]) {
                    is GlobalSearchScreenModel.Result.Success -> if (r.manga.isNotEmpty()) 0 else 2
                    GlobalSearchScreenModel.Result.Loading, null -> 1
                    is GlobalSearchScreenModel.Result.Error -> 3
                }
            }
                // ZOUKAN -->
                .filter { !onlyWithResults || (results[it.id] as? GlobalSearchScreenModel.Result.Success)?.manga?.isNotEmpty() == true }
        }
        val done = remember(sources, results) {
            sources.count { results[it.id] != null && results[it.id] != GlobalSearchScreenModel.Result.Loading }
        }
        // ZOUKAN <--
        Column(Modifier.fillMaxSize()) {
            // ZOUKAN -->
            ScreenHeader(
                when (purpose) {
                    SearchPurpose.Browse -> localized(DMR.strings.search, query)
                    is SearchPurpose.Merge -> localized(DMR.strings.merge_with, query)
                    is SearchPurpose.Migrate, is SearchPurpose.MigrateInList -> localized(DMR.strings.migrate_to, query)
                },
                subtitle = when (purpose) {
                    SearchPurpose.Browse -> localized(DMR.strings.of_sources, done, sources.size)
                    else -> localized(DMR.strings.pick_an_entry_in_one_of, sources.size)
                },
            ) {
                SearchAgainField(query) { navigator.replace(GlobalSearchScreen(it, purpose)) }
                if (purpose == SearchPurpose.Browse) {
                    BulkSelectButton(bulk)
                }
            }
            // KMK's filter chips: pinned sources only or all, and only sources with results
            Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (model.hasPinned) {
                    FilterChip(
                        selected = sourceFilter == GlobalSearchSourceFilter.PinnedOnly,
                        onClick = { model.setSourceFilter(GlobalSearchSourceFilter.PinnedOnly) },
                        label = { Text(localized(DMR.strings.pinned_only)) },
                        leadingIcon = { Icon(Icons.Outlined.PushPin, null, Modifier.size(16.dp)) },
                        modifier = Modifier.testTag("global-search-pinned"),
                    )
                    FilterChip(
                        selected = sourceFilter == GlobalSearchSourceFilter.All,
                        onClick = { model.setSourceFilter(GlobalSearchSourceFilter.All) },
                        label = { Text(localized(DMR.strings.all_sources)) },
                        leadingIcon = { Icon(Icons.Outlined.DoneAll, null, Modifier.size(16.dp)) },
                        modifier = Modifier.testTag("global-search-all"),
                    )
                }
                FilterChip(
                    selected = onlyWithResults,
                    onClick = model::toggleOnlyWithResults,
                    label = { Text(localized(MR.strings.has_results)) },
                    leadingIcon = { Icon(Icons.Outlined.FilterList, null, Modifier.size(16.dp)) },
                    modifier = Modifier.testTag("global-search-has-results"),
                )
            }
            if (purpose == SearchPurpose.Browse) {
                val bulkItems = remember(bulk.active, ordered, results) {
                    if (bulk.active) {
                        ordered.flatMap { (results[it.id] as? GlobalSearchScreenModel.Result.Success)?.manga.orEmpty() }
                    } else {
                        emptyList()
                    }
                }
                BulkFavoriteBar(bulk, bulkItems)
            }
            // ZOUKAN <--
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
                items(ordered, key = { it.id }) { source ->
                    Column(Modifier.fillMaxWidth()) {
                        Row(
                            Modifier.fillMaxWidth()
                                .clickable(enabled = purpose == SearchPurpose.Browse) { navigator.push(SourceScreen(source.id, query = query)) }
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(source.name, style = MaterialTheme.typography.titleMedium)
                                Text(languageName(source.lang), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Icon(Icons.AutoMirrored.Outlined.ArrowForward, null)
                        }
                        when (val result = results[source.id]) {
                            is GlobalSearchScreenModel.Result.Success -> if (result.manga.isEmpty()) {
                                Text(localized(DMR.strings.no_results), modifier = Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            } else {
                                LazyRow(
                                    contentPadding = PaddingValues(horizontal = 16.dp),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    items(result.manga, key = { it.id }) { manga ->
                                        // Android's GlobalSearchCardRow item, with KMK's panorama covers
                                        BrowseRowItem(
                                            manga = manga,
                                            panoramaCover = panoramaCover,
                                            onClick = {
                                                // ZOUKAN -->
                                                when {
                                                    purpose == SearchPurpose.Browse && bulk.active -> bulk.toggle(manga)
                                                    purpose == SearchPurpose.Browse -> navigator.push(MangaScreen(manga.id))
                                                    purpose is SearchPurpose.MigrateInList -> {
                                                        MigrationPicks.pick(purpose.mangaId, manga.id)
                                                        navigator.pop()
                                                    }
                                                    else -> picked = manga
                                                }
                                                // ZOUKAN <--
                                            },
                                            // ZOUKAN -->
                                            // While selecting, right-click selects; in a browse search it adds or
                                            // removes (Android's long press), in a migration search it opens the entry
                                            // (Android's MigrateSearchScreen long press)
                                            onSecondaryClick = when {
                                                bulk.active -> ({ bulk.toggle(manga) })
                                                purpose == SearchPurpose.Browse -> ({ libraryToggle.toggle(manga) })
                                                else -> ({ navigator.push(MangaScreen(manga.id)) })
                                            },
                                            modifier = Modifier.bulkSelected(bulk.isSelected(manga)),
                                            coverRatios = coverRatios,
                                            // ZOUKAN <--
                                        )
                                    }
                                }
                            }
                            // ZOUKAN -->
                            is GlobalSearchScreenModel.Result.Error -> Row(
                                Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    result.message,
                                    modifier = Modifier.weight(1f),
                                    color = MaterialTheme.colorScheme.error,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                if (source is HttpSource) {
                                    TooltipIconButton(
                                        Icons.Outlined.Public,
                                        localized(DMR.strings.open_the_site_sign_in_cloudflare),
                                        onClick = { model.openWebsite(source) },
                                    )
                                }
                                TextButton(onClick = { model.retry(source.id) }) { Text(localized(MR.strings.action_retry)) }
                            }
                            // ZOUKAN <--
                            else -> Box(Modifier.fillMaxWidth().height(80.dp), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(Modifier.size(28.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

// ZOUKAN -->
/** The source a pick search leaves out: the one an entry migrates away from. */
private fun SearchPurpose.excludedSource(): Long? = when (this) {
    is SearchPurpose.Migrate -> sourceId
    is SearchPurpose.MigrateInList -> sourceId
    else -> null
}
// ZOUKAN <--
