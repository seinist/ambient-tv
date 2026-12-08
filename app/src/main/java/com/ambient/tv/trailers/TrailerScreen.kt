package com.ambient.tv.trailers

import com.ambient.tv.ui.common.claimBrowseStartupFocusOnInput

import com.ambient.tv.ui.common.leftKeyAction
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import com.ambient.tv.ui.common.rememberBrowseListState as rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import com.ambient.tv.ui.common.rememberBrowseGridState as rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import com.ambient.tv.ui.common.BrowseFocusContentIdentity
import com.ambient.tv.ui.common.BrowseFocusInitialTarget
import com.ambient.tv.ui.common.RegisterBrowseFocusGrid
import com.ambient.tv.ui.common.RegisterBrowseFocusList
import com.ambient.tv.ui.common.browseFocusTarget
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import com.ambient.tv.R
import com.ambient.tv.domain.model.MediaItem
import com.ambient.tv.domain.repository.MediaRepository
import com.ambient.tv.ui.common.*
import com.ambient.tv.ui.mobile.deviceGridCells
import com.ambient.tv.ui.mobile.deviceDensityGridCells
import com.ambient.tv.ui.mobile.deviceVideoGridCells
import com.ambient.tv.ui.navigation.ReportSidebarContentReady
import com.ambient.tv.util.runBestEffort
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.delay
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

@EntryPoint
@InstallIn(SingletonComponent::class)
interface TrailerDependencies {
    fun trailers(): TmdbTrailerRepository
    fun media(): MediaRepository
    fun preferences(): com.ambient.tv.data.local.AppPreferences
    fun playbackContext(): com.ambient.tv.ui.youtube.YouTubeBrowsePlaybackContext
}

/** Resolves the title once before exposing a trailer action on a server detail page. */
@Composable
fun rememberTrailerAvailable(item: MediaItem, enabled: Boolean): Boolean {
    val context = androidx.compose.ui.platform.LocalContext.current
    val dependencies = remember(context) {
        EntryPointAccessors.fromApplication(context.applicationContext, TrailerDependencies::class.java)
    }
    val repository = dependencies.trailers()
    val preferences = dependencies.preferences()
    val credentialVersion by repository.configuration.collectAsState()
    val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
    val language = when (preferences.trailerLanguage) {
        "de" -> "de-DE"
        "en" -> "en-US"
        else -> locale.toLanguageTag()
    }
    var available by remember(item, credentialVersion, language, enabled) { mutableStateOf(false) }
    var refreshVersion by remember { mutableIntStateOf(0) }
    com.ambient.tv.ui.common.RefreshOnReconnect(setOf("trailers", com.ambient.tv.data.browse.mediaProvider(item.ratingKey))) {
        if (enabled) refreshVersion++
    }
    LaunchedEffect(item, credentialVersion, language, enabled, refreshVersion) {
        if (!enabled || item.type !in setOf("movie", "show")) return@LaunchedEffect
        // Trailers stored on the media server need no TMDb key and are checked first.
        val server = dependencies.media().getServerTrailers(item.ratingKey)
        if (server.getOrNull()?.isNotEmpty() == true) available = true
        else if (repository.configured) repository.forItem(item, language).onSuccess { available = it.isNotEmpty() }
        else if (server.isSuccess) available = false
    }
    return available
}

internal data class TrailerFeedUi(
    val loadKey: String = "",
    val entries: List<TrailerEntry> = emptyList(),
    val page: Int = 0,
    val totalPages: Int = 1,
    val loadingInitial: Boolean = true,
    val loadingMore: Boolean = false,
    val refreshing: Boolean = false,
    val error: Throwable? = null,
    val nextError: Throwable? = null,
    val refreshError: Throwable? = null,
    val partialFailure: Boolean = false,
) { val hasNextPage: Boolean get() = page < totalPages }

@Composable
fun TrailerScreen(
    onBack: () -> Unit,
    onPlay: (String, Long?) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenTitle: (String, Int) -> Unit,
    initialFeedKey: String? = null,
    onSelectFeed: ((TrailerFeed) -> Unit)? = null,
    ratingKey: String? = null,
    tmdbType: String? = null,
    tmdbId: Int? = null,
    onPlayServerTrailer: (String) -> Unit = {},
) {
    if (ratingKey != null || tmdbType != null && tmdbId != null) {
        TrailerTitleScreen(onBack, onPlay, onOpenSettings, ratingKey, tmdbType, tmdbId, onPlayServerTrailer)
    } else {
        TrailerCatalogScreen(onBack, onOpenSettings, onOpenTitle, initialFeedKey, onSelectFeed)
    }
}

@Composable
private fun TrailerCatalogScreen(
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenTitle: (String, Int) -> Unit,
    initialFeedKey: String?,
    onSelectFeed: ((TrailerFeed) -> Unit)?,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val dependencies = remember(context) { EntryPointAccessors.fromApplication(context.applicationContext, TrailerDependencies::class.java) }
    TrailerCatalogContent(onBack, onOpenSettings, onOpenTitle, initialFeedKey, onSelectFeed,
        dependencies.trailers(), dependencies.preferences())
}

@Composable
internal fun TrailerCatalogContent(
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenTitle: (String, Int) -> Unit,
    initialFeedKey: String?,
    onSelectFeed: ((TrailerFeed) -> Unit)?,
    repository: TmdbTrailerRepository,
    preferences: com.ambient.tv.data.local.AppPreferences,
) {
    val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
    val credentialVersion by repository.configuration.collectAsState()
    val configured = repository.configured
    val enabled = preferences.trailersEnabled
    val language = when (preferences.trailerLanguage) { "de" -> "de-DE"; "en" -> "en-US"; else -> locale.toLanguageTag() }
    val region = locale.country.ifBlank { "US" }
    val initialFeed = initialFeedKey?.let { key -> TrailerFeed.entries.firstOrNull { it.name == key } } ?: TrailerFeed.CINEMA
    var selectedFeedName by rememberSaveable(initialFeed.name) { mutableStateOf(initialFeed.name) }
    val feed = TrailerFeed.valueOf(selectedFeedName)
    val stateKey = "trailers:${feed.name}"
    val filterFocusState = rememberFilterFocusState(stateKey)
    var viewMode by remember(selectedFeedName) { mutableStateOf(preferences.sectionViewMode(stateKey)
        ?.let { runCatching { TrailerViewMode.valueOf(it) }.getOrNull() } ?: TrailerViewMode.POSTER) }
    var gridColumns by remember(stateKey, viewMode) { mutableIntStateOf(preferences.layoutGridColumns(stateKey, viewMode.name)) }
    var listRows by remember(stateKey, viewMode) { mutableIntStateOf(preferences.layoutListRows(stateKey, viewMode.name)) }
    var sort by remember(selectedFeedName) { mutableStateOf(preferences.sectionSort(stateKey)
        ?.let { runCatching { TrailerSort.valueOf(it) }.getOrNull() } ?: TrailerSort.DEFAULT) }
    var sortDescending by remember(selectedFeedName) {
        mutableStateOf(when (preferences.sectionSortOrder(stateKey)) {
            "DESCENDING" -> true
            "ASCENDING" -> false
            else -> sort == TrailerSort.DATE
        })
    }
    var filter by remember(selectedFeedName) { mutableStateOf(preferences.sectionFilter(stateKey)
        ?.let { runCatching { TrailerFilter.valueOf(it) }.getOrNull() } ?: TrailerFilter.ALL) }
    var focusedKey by remember(selectedFeedName) { mutableStateOf(preferences.sectionFocus(stateKey)) }
    val startupFocus = com.ambient.tv.ui.common.rememberBrowseStartupFocusGate(stateKey)
    val displayedFocusKey = if (startupFocus.followsFirst()) null else focusedKey
    var showViewOptions by rememberSaveable { mutableStateOf(false) }
    var optionsOpened by remember { mutableStateOf(false) }
    val optionsFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    val filterFocus = remember { FocusRequester() }
    LaunchedEffect(showViewOptions, optionsOpened) {
        if (!showViewOptions && optionsOpened) {
            androidx.compose.runtime.withFrameNanos { }
            runBestEffort { optionsFocus.requestFocus() }
            optionsOpened = false
        }
    }
    val snapshot: TrailerCatalogSnapshotViewModel = viewModel(key = "trailer-catalog:${initialFeed.name}")
    val states = snapshot.feeds
    val loads = snapshot.loads
    val scope = rememberCoroutineScope()
    val loadKey = "$credentialVersion:$language:$region:$enabled"
    val currentLoadKey by rememberUpdatedState(loadKey)
    var entryRefresh by remember { mutableIntStateOf(0) }
    var loadedPages by rememberSaveable(loadKey) { mutableStateOf(IntArray(TrailerFeed.entries.size)) }

    suspend fun loadPage(target: TrailerFeed, page: Int, replace: Boolean, keepContent: Boolean = false, refreshCaches: Boolean = false) {
        if (!replace && (loads.containsKey(target) || states[target]?.loadKey != loadKey)) return
        val token = snapshot.beginLoad(target, replace, currentCoroutineContext()[Job])
        val before = states[target] ?: TrailerFeedUi()
        val refreshThrough = maxOf(page, before.page.takeIf { before.loadKey == loadKey } ?: 0, loadedPages[target.ordinal])
        states[target] = if (replace) before.copy(loadKey = loadKey,
            entries = if (keepContent) before.entries else emptyList(), page = if (keepContent) before.page else 0,
            loadingInitial = !keepContent || before.page == 0, loadingMore = false,
            refreshing = keepContent && before.page > 0,
            error = null, nextError = null, refreshError = null, partialFailure = false)
        else before.copy(loadingMore = true, nextError = null)
        try {
            com.ambient.tv.util.suspendResult {
                if (refreshCaches) repository.refreshCaches()
                var result = repository.feedPage(target, page, language, region).getOrThrow()
                if (replace && refreshThrough > page) {
                    // Keep the focused page visible until its complete loaded extent is fresh.
                    val entries = result.entries.toMutableList()
                    var partialFailure = result.partialFailure
                    while (result.page < minOf(refreshThrough, result.totalPages)) {
                        if (loads[target] !== token || currentLoadKey != loadKey) return@suspendResult result
                        result = repository.feedPage(target, result.page + 1, language, region).getOrThrow()
                        entries += result.entries
                        partialFailure = partialFailure || result.partialFailure
                    }
                    result.copy(entries = entries.distinctBy { it.key }, partialFailure = partialFailure)
                } else result
            }.fold(
                onSuccess = { result ->
                    if (loads[target] !== token || currentLoadKey != loadKey) return@fold
                    val current = states[target] ?: TrailerFeedUi()
                    val entries = if (replace) result.entries else (current.entries + result.entries).distinctBy { it.key }
                    states[target] = current.copy(loadKey = loadKey, entries = entries, page = result.page,
                        totalPages = result.totalPages, loadingInitial = false, loadingMore = false, refreshing = false,
                        error = null, nextError = null, refreshError = null, partialFailure = current.partialFailure || result.partialFailure)
                    loadedPages = loadedPages.copyOf().also { it[target.ordinal] = result.page }
                },
                onFailure = { failure ->
                    if (loads[target] !== token || currentLoadKey != loadKey) return@fold
                    val current = states[target] ?: TrailerFeedUi()
                    states[target] = if (replace) current.copy(loadKey = loadKey, loadingInitial = false, refreshing = false,
                        error = failure.takeIf { current.entries.isEmpty() }, refreshError = failure.takeIf { current.entries.isNotEmpty() })
                    else current.copy(loadingMore = false, nextError = failure)
                },
            )
        } finally {
            if (snapshot.finishLoad(target, token)) {
                val current = states[target]
                // Switching tabs cancels the initial effect. Do not leave a cached spinner forever.
                if (current?.loadingInitial == true || currentLoadKey != loadKey) states.remove(target)
                else if (current != null) states[target] = current.copy(loadingMore = false, refreshing = false)
            }
        }
    }

    com.ambient.tv.ui.common.RefreshOnEnterAndReconnect(setOf("trailers")) {
        // Old requests cannot republish pages from before this entry; other feeds reload when opened.
        snapshot.cancelLoads()
        states.keys.filter { it != feed }.forEach { states.remove(it) }
        entryRefresh++
    }
    LaunchedEffect(feed, loadKey, configured, enabled, entryRefresh) {
        if (entryRefresh > 0 && configured && enabled) {
            loadPage(feed, 1, replace = true, keepContent = states[feed]?.loadKey == loadKey)
        }
    }
    val state = states[feed]?.takeIf { it.loadKey == loadKey }
        ?: TrailerFeedUi(loadKey = loadKey, loadingInitial = configured && enabled)
    val visibleEntries = remember(state.entries, sort, sortDescending, filter) {
        applyTrailerViewOptions(state.entries, sort, filter, sortDescending)
    }
    BrowseFocusContentIdentity(listOf(stateKey, viewMode, sort, sortDescending, filter))
    BrowseFocusInitialTarget(visibleEntries.firstOrNull()?.toMediaItem()?.ratingKey)
    com.ambient.tv.ui.common.BrowseStartupFollowFirst(
        gate = startupFocus,
        target = visibleEntries.firstOrNull()?.toMediaItem()?.ratingKey?.let {
            com.ambient.tv.ui.common.BrowseFocusKey(null, it, true)
        },
        enabled = !state.loadingInitial && !showViewOptions && filterFocusState.allowContentAutoFocus,
    )
    ReportSidebarContentReady(!state.loadingInitial)
    BackHandler(enabled = showViewOptions) { showViewOptions = false }
    BackHandler(enabled = !showViewOptions) { optionsOpened = false; onBack() }
    val filterModel = FilterBarModel(
        groups = listOf(PanelOptionGroup("filter", stringResource(R.string.library_filter),
            TrailerFilter.entries.map { PanelOption(it.name, trailerFilterLabel(it)) }, filter.name)),
        onSelect = { _, key -> TrailerFilter.valueOf(key).let { value -> filter = value; preferences.setSectionFilter(stateKey, value.name) } },
        sorts = TrailerSort.entries.map { PanelOption(it.name, stringResource(when (it) {
            TrailerSort.DEFAULT -> R.string.trailers_sort_default
            TrailerSort.TITLE -> R.string.library_sort_title
            TrailerSort.DATE -> R.string.trailers_sort_date
        })) }, selectedSort = sort.name,
        onSort = { TrailerSort.valueOf(it).let { value ->
            val descending = value == TrailerSort.DATE
            sort = value
            sortDescending = descending
            preferences.setSectionSort(stateKey, value.name)
            preferences.setSectionSortOrder(stateKey, if (descending) "DESCENDING" else "ASCENDING")
        } },
        sortOrders = trailerSortOrders(sort),
        selectedSortOrder = if (sortDescending) "DESCENDING" else "ASCENDING",
        onSortOrder = { key ->
            sortDescending = key == "DESCENDING"
            preferences.setSectionSortOrder(stateKey, key)
        },
        onReset = { filter = TrailerFilter.ALL; preferences.setSectionFilter(stateKey, TrailerFilter.ALL.name) },
    )
    val filterBarShown = configured && enabled && LocalFilterBarSetting.current.shown

    CompositionLocalProvider(LocalFilterFocusState provides filterFocusState) {
    Box(Modifier.fillMaxSize().claimBrowseStartupFocusOnInput(startupFocus)) {
        Column(Modifier.fillMaxSize().padding(start = 32.dp, end = 32.dp, top = com.ambient.tv.ui.common.pageHeaderTop(28.dp))) {
            PageHeader(actions = {
                TvChip(stringResource(R.string.trailers_back), modifier = Modifier.leftKeyAction(onBack), icon = Icons.AutoMirrored.Filled.ArrowBack, iconOnly = true, onClick = onBack)
                if (configured && enabled) TvChip(
                    text = stringResource(R.string.action_reload),
                    icon = Icons.Filled.Refresh,
                    iconOnly = true,
                    loading = state.loadingInitial || loads[feed]?.replace == true,
                    enabled = !state.loadingMore,
                    onClick = {
                        if (!loads.containsKey(feed)) {
                            filterFocusState.keepControls()
                            // Enter synchronously: another OK must see the token before this suspends.
                            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                                loadPage(feed, 1, replace = true, keepContent = states[feed]?.loadKey == loadKey, refreshCaches = true)
                            }
                        }
                    },
                )
                if (configured && enabled) ViewOptionsChip(
                    activeCount = if (filterBarShown) 0 else filterModel.activeCount,
                    onClick = { filterFocusState.keepControls(); optionsOpened = true; showViewOptions = true },
                    modifier = Modifier.focusRequester(optionsFocus),
                )
            }) { SystemPageTitle(MediaSystem.TRAILERS) }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(vertical = 12.dp)) {
                items(TrailerFeed.entries, key = { it.name }) { option ->
                    TvChip(stringResource(option.label), selected = option == feed, onClick = {
                        if (onSelectFeed == null) selectedFeedName = option.name else onSelectFeed(option)
                    })
                }
            }
            if (filterBarShown) FilterBar(filterModel, Modifier.padding(bottom = 8.dp), focusRequester = filterFocus)
            if (state.refreshError != null) Text(
                stringResource(R.string.trailers_failed),
                modifier = Modifier.padding(bottom = 8.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
            Box(
                Modifier.fillMaxWidth().weight(1f).then(if (!filterBarShown) Modifier else Modifier.focusProperties {
                    onExit = {
                        if (requestedFocusDirection == FocusDirection.Up) {
                            cancelFocusChange()
                            runBestEffort { filterFocus.requestFocus() }
                        }
                    }
                }),
            ) {
                SoftViewChange(viewMode, Modifier.fillMaxSize()) { when {
                    !configured || !enabled -> TrailerSetupRequired(onOpenSettings)
                    state.loadingInitial -> LazyColumn(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        val skeletonCount = if (viewMode == TrailerViewMode.POSTER) gridColumns else landscapeGridColumns(gridColumns)
                        items(3) { SkeletonRow("", style = if (viewMode == TrailerViewMode.POSTER) MediaTileStyle.POSTER else MediaTileStyle.LANDSCAPE, itemCount = skeletonCount) }
                    }
                    state.error != null -> TrailerErrorPanel(state.error, { scope.launch { loadPage(feed, 1, true) } })
                    visibleEntries.isEmpty() -> Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (filter == TrailerFilter.ALL) {
                            StatePanel(stringResource(R.string.trailers_empty))
                        } else {
                            StatePanel(
                                title = stringResource(R.string.trailers_empty_filtered),
                                actionLabel = stringResource(R.string.library_filter_reset),
                                onAction = {
                                    filterFocusState.keepControls()
                                    if (!filterBarShown) { optionsOpened = true; showViewOptions = true }
                                    filter = TrailerFilter.ALL
                                    preferences.setSectionFilter(stateKey, TrailerFilter.ALL.name)
                                    filterFocusState.restoreFilter(if (filterBarShown) FilterFocusSurface.BAR else FilterFocusSurface.PANEL)
                                },
                            )
                        }
                        // A filter may hide this page but match later ones. Do not strand the user
                        // or automatically crawl hundreds of empty pages in the background.
                        if (state.hasNextPage && !state.loadingMore && !state.refreshing && state.nextError == null) {
                            TvActionButton(stringResource(R.string.files_more), onClick = {
                                scope.launch { loadPage(feed, state.page + 1, false) }
                            })
                        }
                        if (state.loadingMore || state.nextError != null) {
                            TrailerPagingFooter(state, { scope.launch { loadPage(feed, state.page + 1, false) } })
                        }
                    }
                    viewMode == TrailerViewMode.LIST -> TrailerList(visibleEntries, listRows, displayedFocusKey,
                        { entry -> filterFocusState.enterContent(); focusedKey = entry.key; preferences.setSectionFocus(stateKey, entry.key) },
                        onOpenTitle, state, { scope.launch { loadPage(feed, state.page + 1, false) } })
                    else -> TrailerGrid(visibleEntries, viewMode, gridColumns, displayedFocusKey,
                        { entry -> filterFocusState.enterContent(); focusedKey = entry.key; preferences.setSectionFocus(stateKey, entry.key) },
                        onOpenTitle, state, { scope.launch { loadPage(feed, state.page + 1, false) } })
                }
                }
            }
        }
        if (showViewOptions) ViewOptionsPanel(
            views = TrailerViewMode.entries.map { mode -> ViewOption(mode.name, stringResource(when (mode) {
                TrailerViewMode.LANDSCAPE -> R.string.trailers_view_landscape
                TrailerViewMode.POSTER -> R.string.trailers_view_poster
                TrailerViewMode.LIST -> R.string.trailers_view_list
            }), when (mode) { TrailerViewMode.LANDSCAPE -> ViewPreview.LANDSCAPE; TrailerViewMode.POSTER -> ViewPreview.POSTER; TrailerViewMode.LIST -> ViewPreview.INFO_LIST }) },
            selectedView = viewMode.name,
            onView = { TrailerViewMode.valueOf(it).let { mode -> viewMode = mode; preferences.setSectionViewMode(stateKey, mode.name) } },
            gridColumns = gridColumns, listRows = listRows,
            onGridColumns = { value -> preferences.setLayoutGridColumns(stateKey, viewMode.name, value); gridColumns = preferences.layoutGridColumns(stateKey, viewMode.name) },
            onListRows = { value -> preferences.setLayoutListRows(stateKey, viewMode.name, value); listRows = preferences.layoutListRows(stateKey, viewMode.name) },
            onClose = { showViewOptions = false }, modifier = Modifier.align(Alignment.CenterEnd),
            sorts = filterModel.sorts, selectedSort = filterModel.selectedSort, onSort = filterModel.onSort,
            sortOrders = filterModel.sortOrders, selectedSortOrder = filterModel.selectedSortOrder, onSortOrder = filterModel.onSortOrder,
            filterGroups = filterModel.groups, onFilterGroup = filterModel.onSelect,
            filtersActive = filterModel.activeCount > 0, onResetFilters = filterModel.onReset,
        )
    }
    }
}

@Composable
private fun trailerSortOrders(sort: TrailerSort): List<PanelOption> = when (sort) {
    TrailerSort.DEFAULT -> emptyList()
    TrailerSort.TITLE -> sortDirectionOptions(stringResource(R.string.library_sort_az), stringResource(R.string.library_sort_za))
    TrailerSort.DATE -> sortDirectionOptions(stringResource(R.string.library_sort_oldest), stringResource(R.string.library_sort_newest))
}

@Composable
private fun trailerFilterLabel(filter: TrailerFilter) = stringResource(when (filter) {
    TrailerFilter.ALL -> R.string.library_filter_all
    TrailerFilter.OFFICIAL -> R.string.trailers_filter_official
    TrailerFilter.TRAILERS -> R.string.trailers_filter_trailers
    TrailerFilter.TEASERS -> R.string.trailers_filter_teasers
})

@Composable
private fun TrailerGrid(entries: List<TrailerEntry>, mode: TrailerViewMode, columns: Int, focusedKey: String?,
    onFocused: (TrailerEntry) -> Unit, onOpenTitle: (String, Int) -> Unit, state: TrailerFeedUi, onLoadMore: () -> Unit) {
    val selectedIndex = entries.indexOfFirst { it.key == focusedKey }.coerceAtLeast(0)
    val gridState = rememberLazyGridState(initialFirstVisibleItemIndex = (selectedIndex - 1).coerceAtLeast(0))
    RegisterBrowseFocusGrid(gridState, remember(entries) { entries.map { it.toMediaItem().ratingKey } })
    LaunchedEffect(gridState, state.page, state.hasNextPage, state.loadingMore, state.refreshing, state.nextError) {
        snapshotFlow {
            val layout = gridState.layoutInfo
            val lastVisible = layout.visibleItemsInfo.lastOrNull()?.index ?: -1
            state.hasNextPage && !state.loadingMore && !state.refreshing && state.nextError == null &&
                layout.totalItemsCount > 0 && lastVisible >= layout.totalItemsCount - maxOf(5, layout.visibleItemsInfo.size / 2)
        }.distinctUntilChanged().collect { nearEnd -> if (nearEnd) onLoadMore() }
    }
    val aheadHandheld = com.ambient.tv.ui.mobile.LocalHandheldUi.current
    val aheadStyle = if (mode == TrailerViewMode.POSTER) MediaTileStyle.POSTER else MediaTileStyle.LANDSCAPE
    com.ambient.tv.ui.common.ArtworkAheadScope(gridState, modelAt = { entries.getOrNull(it)?.let { entry -> com.ambient.tv.ui.common.mediaTileAheadArtwork(entry.toMediaItem(), aheadStyle, aheadHandheld) } }) {
    LazyVerticalGrid(columns = if (mode == TrailerViewMode.POSTER) deviceDensityGridCells(columns) else deviceDensityGridCells(landscapeGridColumns(columns), 260.dp, 4),
        state = gridState, contentPadding = PaddingValues(bottom = 40.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(entries, key = { it.key }) { entry ->
            MediaTile(item = entry.toMediaItem(), style = if (mode == TrailerViewMode.POSTER) MediaTileStyle.POSTER else MediaTileStyle.LANDSCAPE,
                onClick = { onOpenTitle(entry.mediaType, entry.title.id) }, onFocused = { onFocused(entry) },
                requestInitialFocus = entry.key == entries[selectedIndex].key, showDescription = mode == TrailerViewMode.POSTER, fillCell = true)
        }
        item(key = "trailer-paging", span = { GridItemSpan(maxLineSpan) }) { TrailerPagingFooter(state, onLoadMore) }
    }
    }
}

@Composable
private fun TrailerList(entries: List<TrailerEntry>, listRows: Int, focusedKey: String?, onFocused: (TrailerEntry) -> Unit,
    onOpenTitle: (String, Int) -> Unit, state: TrailerFeedUi, onLoadMore: () -> Unit) {
    val rowScale = (7f / listRows.coerceIn(4, 10)).coerceIn(0.72f, 1.75f)
    val index = entries.indexOfFirst { it.key == focusedKey }.coerceAtLeast(0)
    val listState = com.ambient.tv.ui.common.rememberBrowseListState(initialFirstVisibleItemIndex = (index - 1).coerceAtLeast(0))
    RegisterBrowseFocusList(listState, remember(entries) { entries.map { it.toMediaItem().ratingKey } })
    LaunchedEffect(listState, state.page, state.hasNextPage, state.loadingMore, state.refreshing, state.nextError) {
        snapshotFlow {
            val layout = listState.layoutInfo
            val lastVisible = layout.visibleItemsInfo.lastOrNull()?.index ?: -1
            state.hasNextPage && !state.loadingMore && !state.refreshing && state.nextError == null &&
                layout.totalItemsCount > 0 && lastVisible >= layout.totalItemsCount - maxOf(3, layout.visibleItemsInfo.size)
        }.distinctUntilChanged().collect { nearEnd -> if (nearEnd) onLoadMore() }
    }
    LazyColumn(state = listState, contentPadding = PaddingValues(bottom = 40.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        items(entries, key = { it.key }) { entry ->
            TrailerListItem(entry, rowScale, { onOpenTitle(entry.mediaType, entry.title.id) }, { onFocused(entry) },
                entry.key == entries[index].key)
        }
        item(key = "trailer-paging") { TrailerPagingFooter(state, onLoadMore) }
    }
}

@Composable
private fun TrailerListItem(entry: TrailerEntry, rowScale: Float, onClick: () -> Unit, onFocused: () -> Unit, initialFocus: Boolean) {
    var focused by remember(entry.key) { mutableStateOf(false) }
    val requester = remember { FocusRequester() }
    val filterFocusState = LocalFilterFocusState.current
    LaunchedEffect(initialFocus, filterFocusState) {
        if (initialFocus && filterFocusState?.allowContentAutoFocus != false) {
            delay(100)
            if (filterFocusState?.allowContentAutoFocus != false) runBestEffort { requester.requestFocus() }
        }
    }
    val shape = RoundedCornerShape(10.dp)
    Surface(onClick = onClick, colors = transparentSurfaceColors(), scale = noSurfaceScale(),
        modifier = Modifier.fillMaxWidth().focusRequester(requester)
            .browseFocusTarget(entry.toMediaItem().ratingKey)
            .onFocusChanged { focused = it.isFocused; if (it.isFocused) onFocused() }) {
        Row(Modifier.background(if (focused) MaterialTheme.colorScheme.primary.copy(alpha = .14f) else MaterialTheme.colorScheme.surface.copy(alpha = .72f), shape)
            .border(2.dp, if (focused) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = .08f), shape).padding(10.dp * rowScale),
            horizontalArrangement = Arrangement.spacedBy(16.dp * rowScale), verticalAlignment = Alignment.CenterVertically) {
            ArtworkImage(entry.title.imageUrl, entry.title.displayTitle, Modifier.width(220.dp * rowScale).aspectRatio(16f / 9f))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Text(entry.title.displayTitle, style = MaterialTheme.typography.titleMedium)
                entry.title.year?.let { year -> Text(year.toString(), color = MaterialTheme.colorScheme.onSurfaceVariant) }
                Text(entry.title.overview, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun TrailerPagingFooter(state: TrailerFeedUi, onLoadMore: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (state.partialFailure) com.ambient.tv.ui.common.StatusLine(stringResource(R.string.trailers_partial_failure), com.ambient.tv.ui.common.StatusTone.ERROR)
        when {
            state.loadingMore -> SkeletonRow("", style = MediaTileStyle.LANDSCAPE, itemCount = 4)
            state.nextError != null -> TrailerErrorPanel(state.nextError, onLoadMore, compact = true)
        }
    }
}

@Composable
private fun TrailerTitleScreen(onBack: () -> Unit, onPlay: (String, Long?) -> Unit, onOpenSettings: () -> Unit,
    ratingKey: String?, tmdbType: String?, tmdbId: Int?, onPlayServerTrailer: (String) -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val dependencies = remember(context) { EntryPointAccessors.fromApplication(context.applicationContext, TrailerDependencies::class.java) }
    val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
    val version by dependencies.trailers().configuration.collectAsState()
    val language = when (dependencies.preferences().trailerLanguage) { "de" -> "de-DE"; "en" -> "en-US"; else -> locale.toLanguageTag() }
    val requestKey = "$ratingKey:$tmdbType:$tmdbId:$language:$version"
    val snapshot: TrailerTitleSnapshotViewModel = viewModel(key = "trailer-title:$ratingKey:$tmdbType:$tmdbId")
    var title by snapshot.title
    var videos by snapshot.videos
    var loadedKey by snapshot.loadedKey
    var loading by remember(requestKey) { mutableStateOf(loadedKey != requestKey) }
    var error by remember { mutableStateOf<Throwable?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    var selectedKey by rememberSaveable(ratingKey, tmdbType, tmdbId) { mutableStateOf<String?>(null) }
    var requestedFocusKey by remember { mutableStateOf<String?>(null) }
    var focusRequest by remember { mutableIntStateOf(0) }
    var serverTrailers by snapshot.serverTrailers
    val playbackContext = dependencies.playbackContext()
    val playbackScope = "trailer-title:$ratingKey:$tmdbType:$tmdbId"
    val pendingReturn = playbackContext.pendingReturn.collectAsCurrentState()
    val pendingTitleReturn = prepareTrailerTitleReturn(playbackScope, requestKey,
        snapshot.playbackOrigin.value, pendingReturn,
        dependencies.trailers().configured && dependencies.preferences().trailersEnabled)
    val entryReturn = rememberPlaybackReturnOnEntry(pendingTitleReturn) { it.token }
    val navigationReturn = rememberNavigationPlaybackReturn()
    val returnedServerKey = remember(navigationReturn) {
        navigationReturn?.itemId?.takeIf { key -> serverTrailers.any { it.ratingKey == key } }
    }
    val serverReturnToken = returnedServerKey?.let { "media:${navigationReturn?.revision}" }
    val previewFocusKey = if (navigationReturn != null) returnedServerKey else entryReturn?.focusKey
    val previewToken = if (navigationReturn != null) serverReturnToken else entryReturn?.token
    val returnVisitToken = rememberPlaybackReturnVisitToken(previewToken)
    val shownTitle = entryReturn?.title ?: title
    val shownVideos = entryReturn?.videos ?: videos
    val shownLoading = loading && entryReturn == null && returnedServerKey == null
    val sources = setOfNotNull("trailers", ratingKey?.let { com.ambient.tv.data.browse.mediaProvider(it) })
    com.ambient.tv.ui.common.RefreshOnEnterAndReconnect(sources) {
        val returned = entryReturn.takeIf { navigationReturn == null }
        var committed = returned != null && playbackContext.commitReturn(playbackScope, returned.snapshot.revision) {
            title = returned.title
            videos = returned.videos
            loadedKey = requestKey
            loading = false
            error = null
            selectedKey = returned.focusKey
            requestedFocusKey = returned.focusKey
            snapshot.returnFocusToken.value = returned.token
            focusRequest++
        }
        if (returnedServerKey != null && snapshot.returnFocusToken.value != serverReturnToken) {
            selectedKey = returnedServerKey
            requestedFocusKey = returnedServerKey
            snapshot.returnFocusToken.value = serverReturnToken
            loading = false
            error = null
            loadedKey = requestKey
            focusRequest++
            committed = true
        }
        if (focusRequest == 0) {
            requestedFocusKey = selectedKey
            focusRequest++
        }
        // A prepared return already has the complete source list. It must not immediately
        // load another ordering behind the freshly restored viewport.
        if (!committed) retry++
    }
    BackHandler { onBack() }
    LaunchedEffect(ratingKey, retry) {
        if (retry == 0) return@LaunchedEffect
        val returnTokenAtLoad = snapshot.returnFocusToken.value
        if (ratingKey == null) serverTrailers = emptyList()
        else dependencies.media().getServerTrailers(ratingKey).onSuccess {
            if (snapshot.returnFocusToken.value == returnTokenAtLoad) serverTrailers = it
        }
    }
    LaunchedEffect(ratingKey, tmdbType, tmdbId, language, retry, version) {
        if (retry == 0) return@LaunchedEffect
        val returnTokenAtLoad = snapshot.returnFocusToken.value
        val keepContent = loadedKey == requestKey
        loading = !keepContent; error = null
        if (!keepContent) videos = emptyList()
        if (!dependencies.trailers().configured || !dependencies.preferences().trailersEnabled) { loading = false; return@LaunchedEffect }
        com.ambient.tv.util.suspendResult {
            if (tmdbType != null && tmdbId != null) {
                val result = dependencies.trailers().forTmdb(tmdbType, tmdbId, language).getOrThrow()
                result.first.displayTitle to result.second
            } else {
                val item = dependencies.media().getMetadataFast(requireNotNull(ratingKey)).getOrThrow()
                    ?: error("Missing media")
                item.title to dependencies.trailers().forItem(item, language).getOrThrow()
            }
        }.onSuccess { (freshTitle, freshVideos) ->
            if (snapshot.returnFocusToken.value == returnTokenAtLoad) {
                title = freshTitle; videos = freshVideos; loadedKey = requestKey
            }
        }.onFailure { if (!keepContent && snapshot.returnFocusToken.value == returnTokenAtLoad) error = it }
        if (snapshot.returnFocusToken.value == returnTokenAtLoad) loading = false
    }
    ReportSidebarContentReady(!shownLoading)
    TrailerTitleContent(
        title = shownTitle,
        videos = shownVideos,
        serverTrailers = serverTrailers,
        configured = dependencies.trailers().configured && dependencies.preferences().trailersEnabled,
        loading = shownLoading,
        error = error.takeIf { entryReturn == null },
        focusKey = previewFocusKey ?: requestedFocusKey ?: selectedKey,
        focusRequest = focusRequest,
        layoutToken = previewToken ?: snapshot.returnFocusToken.value ?: focusRequest,
        returnToken = returnVisitToken ?: focusRequest.takeIf { snapshot.returnFocusToken.value == null && it > 0 },
        onBack = onBack,
        onOpenSettings = onOpenSettings,
        onRetry = { retry++ },
        onPlay = { videoId ->
            selectedKey = "trailer-video:$videoId"
            val row = com.ambient.tv.youtube.YouTubeRow(
                id = playbackScope,
                title = shownTitle,
                items = shownVideos.map { video ->
                    com.ambient.tv.youtube.YouTubeItem(videoId = video.key,
                        title = video.name.ifBlank { video.type },
                        imageUrl = "https://i.ytimg.com/vi/${video.key}/hqdefault.jpg")
                },
            )
            val token = playbackContext.start(playbackScope, row, videoId, isTrailer = true)
            snapshot.playbackOrigin.value = token?.let {
                TrailerTitlePlaybackOrigin(it, requestKey, shownTitle, shownVideos.toList())
            }
            onPlay(videoId, token)
        },
        onPlayServerTrailer = { key ->
            selectedKey = key
            snapshot.playbackOrigin.value = null
            onPlayServerTrailer(key)
        },
        onFocused = { selectedKey = it },
    )
}

internal data class TrailerTitleFocusTarget(val key: String, val rowIndex: Int, val itemIndex: Int, val server: Boolean)

/** Stable IDs survive refresh/reordering; a vanished selection falls back to the first playable tile. */
internal fun trailerTitleFocusTarget(
    videos: List<TrailerVideo>,
    serverTrailers: List<MediaItem>,
    selectedKey: String?,
): TrailerTitleFocusTarget? {
    val serverIndex = serverTrailers.indexOfFirst { it.ratingKey == selectedKey }
    if (serverIndex >= 0) return TrailerTitleFocusTarget(serverTrailers[serverIndex].ratingKey, 1, serverIndex, true)
    val videoIndex = videos.indexOfFirst { "trailer-video:${it.key}" == selectedKey }
    val videoRow = if (serverTrailers.isEmpty()) 1 else 2
    if (videoIndex >= 0) return TrailerTitleFocusTarget("trailer-video:${videos[videoIndex].key}", videoRow, videoIndex, false)
    return serverTrailers.firstOrNull()?.let { TrailerTitleFocusTarget(it.ratingKey, 1, 0, true) }
        ?: videos.firstOrNull()?.let { TrailerTitleFocusTarget("trailer-video:${it.key}", videoRow, 0, false) }
}

@Composable
internal fun TrailerTitleContent(
    title: String,
    videos: List<TrailerVideo>,
    serverTrailers: List<MediaItem>,
    configured: Boolean,
    loading: Boolean,
    error: Throwable?,
    focusKey: String?,
    focusRequest: Int,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    onRetry: () -> Unit,
    onPlay: (String) -> Unit,
    onPlayServerTrailer: (String) -> Unit,
    onFocused: (String) -> Unit,
    layoutToken: Any? = focusRequest,
    returnToken: Any? = focusRequest.takeIf { it > 0 },
) {
    val content: @Composable () -> Unit = {
    val visibleVideos = if (configured && !loading && error == null) videos else emptyList()
    val target = remember(visibleVideos, serverTrailers, focusKey) {
        trailerTitleFocusTarget(visibleVideos, serverTrailers, focusKey)
    }
    val handheld = com.ambient.tv.ui.mobile.LocalHandheldUi.current
    // A loading skeleton must not permanently initialize the return viewports at zero.
    // Latch readiness once per return so a later refresh cannot recreate a consumed layout.
    var contentPrepared by remember(layoutToken) { mutableStateOf(false) }
    val prepareLayout = contentPrepared || (!loading && target != null)
    androidx.compose.runtime.SideEffect { if (prepareLayout) contentPrepared = true }
    key(layoutToken, prepareLayout) {
    val focus = remember { FocusRequester() }
    // New return identity creates both viewports at their final indices before first measure.
    val columnState = com.ambient.tv.ui.common.rememberBrowseListState(initialFirstVisibleItemIndex = target?.rowIndex ?: 0)
    val serverState = com.ambient.tv.ui.common.rememberBrowseRowState(initialFirstVisibleItemIndex = target?.takeIf { it.server }?.itemIndex ?: 0)
    val videoState = com.ambient.tv.ui.common.rememberBrowseRowState(initialFirstVisibleItemIndex = target?.takeUnless { it.server }?.itemIndex ?: 0)
    val serverKeys = serverTrailers.map { it.ratingKey }
    val videoKeys = visibleVideos.map { "trailer-video:${it.key}" }
    RegisterBrowseFocusRows(columnState, buildList {
        add("trailer-title-header" to emptyList())
        if (serverKeys.isNotEmpty()) add("server-trailers" to serverKeys)
        if (videoKeys.isNotEmpty()) add("tmdb-trailers" to videoKeys)
    })
    RegisterBrowseFocusList(serverState, serverKeys, rowKey = "server-trailers")
    RegisterBrowseFocusList(videoState, videoKeys, rowKey = "tmdb-trailers")
    val targetRow = target?.let { if (it.server) "server-trailers" else "tmdb-trailers" }
    BrowseFocusContentIdentity(layoutToken ?: "trailer-title", restoreInitialTarget = true)
    BrowseFocusInitialTarget(target?.key, targetRow)
    BrowseFocusHoldEntry(loading && target == null)
    val playbackReturn = rememberBrowsePlaybackReturn(returnToken,
        target?.let { BrowseFocusKey(targetRow, it.key, content = true) }, enabled = !loading && !handheld)
    LazyColumn(Modifier.fillMaxSize().then(playbackReturn.modifier), state = columnState, contentPadding = PaddingValues(start = 32.dp, end = 32.dp, bottom = 32.dp, top = com.ambient.tv.ui.common.pageHeaderTop(32.dp)), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        item(key = "trailer-title-header") { PageHeader(actions = {
            TvChip(stringResource(R.string.trailers_back), modifier = Modifier.leftKeyAction(onBack), icon = Icons.AutoMirrored.Filled.ArrowBack, iconOnly = true, onClick = onBack)
        }) {
            Text(title.ifBlank { stringResource(R.string.trailers_title) }, style = MaterialTheme.typography.headlineLarge)
        } }
        if (serverTrailers.isNotEmpty()) item(key = "server-trailers") {
            BrowseFocusRow("server-trailers") {
                ServerTrailerRow(serverTrailers, onPlayServerTrailer, focus, target?.key, serverState, onFocused)
            }
        }
        when {
            !configured ->
                if (serverTrailers.isEmpty()) item { TrailerSetupRequired(onOpenSettings) } else Unit
            loading -> items(3) { SkeletonRow("", style = MediaTileStyle.LANDSCAPE) }
            error != null -> item { TrailerErrorPanel(error, onRetry) }
            videos.isEmpty() -> if (serverTrailers.isEmpty()) item {
                StatePanel(stringResource(R.string.trailers_empty), stringResource(R.string.trailers_empty_title))
            } else Unit
            else -> item(key = "tmdb-trailers") {
                BrowseFocusRow("tmdb-trailers") {
                    TrailerVideoRow(videos, onPlay, focus, target?.key, videoState, onFocused)
                }
            }
        }
    }
    }
    }
    if (LocalBrowseFocusReturnState.current == null) BrowseFocusReturnScope { content() } else content()
}

/** Trailers stored with the title on the media server; played by the regular player. */
@Composable
private fun ServerTrailerRow(trailers: List<MediaItem>, onPlay: (String) -> Unit, focus: FocusRequester,
    focusKey: String?, state: LazyListState, onFocused: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(stringResource(R.string.trailers_from_server), style = MaterialTheme.typography.titleMedium)
        LazyRow(state = state, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(trailers, key = { it.ratingKey }) { trailer ->
                TvActionButton(
                    text = trailer.title.ifBlank { stringResource(R.string.trailers_title) },
                    onClick = { onPlay(trailer.ratingKey) },
                    modifier = (if (trailer.ratingKey == focusKey) Modifier.focusRequester(focus) else Modifier)
                        .browseFocusTarget(trailer.ratingKey)
                        .onFocusChanged { if (it.isFocused) onFocused(trailer.ratingKey) },
                )
            }
        }
    }
}

@Composable
private fun TrailerSetupRequired(onOpenSettings: () -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        StatePanel(stringResource(R.string.trailers_unconfigured), stringResource(R.string.trailers_setup_hint))
        TvActionButton(stringResource(R.string.trailers_settings), onOpenSettings)
    }
}

@Composable
private fun TrailerErrorPanel(error: Throwable?, onRetry: () -> Unit, compact: Boolean = false) {
    val retryAfter = (error as? TrailerRateLimited)?.retryAfterSeconds?.coerceAtLeast(1) ?: 0
    var remaining by remember(error) { mutableLongStateOf(retryAfter) }
    LaunchedEffect(error) {
        val deadline = SystemClock.elapsedRealtime() + retryAfter * 1_000
        while (remaining > 0) { delay(1_000); remaining = ((deadline - SystemClock.elapsedRealtime() + 999) / 1_000).coerceAtLeast(0) }
    }
    val message = stringResource(when (error) {
        is TrailerAuthenticationFailed -> R.string.trailers_key_invalid
        is TrailerRateLimited -> R.string.trailers_rate_limited
        is TrailerNotFound -> R.string.trailers_not_found
        is TrailerServiceUnavailable -> R.string.trailers_service_unavailable
        else -> R.string.trailers_failed
    })
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 14.dp)) {
        com.ambient.tv.ui.common.StatusLine(if (remaining > 0) "$message ${stringResource(R.string.trailers_retry_seconds, remaining)}" else message, com.ambient.tv.ui.common.StatusTone.ERROR)
        TvActionButton(stringResource(R.string.trailers_retry), onRetry, enabled = remaining == 0L)
    }
}

private fun TrailerEntry.toMediaItem() = MediaItem(
    ratingKey = "trailer-title:$mediaType:${title.id}", title = title.displayTitle, type = mediaType,
    index = null, thumbUrl = title.posterUrl ?: title.imageUrl, artUrl = title.imageUrl,
    year = title.year, summary = title.overview, tagline = null, durationMs = null, viewOffsetMs = null,
    parentTitle = null, parentRatingKey = null, grandparentTitle = null,
    grandparentRatingKey = null, contentRating = null, rating = null, studio = "TMDB",
    guid = "tmdb://${title.id}", guids = listOf("tmdb://${title.id}"),
)

fun TrailerSearchItem.toMediaItem() = MediaItem(
    ratingKey = "trailer-title:$mediaType:${title.id}", title = title.displayTitle, type = if (mediaType == "tv") "show" else mediaType,
    index = null, thumbUrl = title.posterUrl ?: title.imageUrl, artUrl = title.imageUrl,
    year = title.year, summary = title.overview, tagline = null, durationMs = null, viewOffsetMs = null,
    parentTitle = null, parentRatingKey = null, grandparentTitle = null, grandparentRatingKey = null,
    contentRating = null, rating = null, studio = "TMDB", guid = "tmdb://${title.id}", guids = listOf("tmdb://${title.id}"),
)

@Composable
private fun TrailerVideoRow(videos: List<TrailerVideo>, onPlay: (String) -> Unit, focus: FocusRequester,
    focusKey: String?, state: LazyListState, onFocused: (String) -> Unit) {
    val aheadHandheld = com.ambient.tv.ui.mobile.LocalHandheldUi.current
    com.ambient.tv.ui.common.ArtworkAheadScope(state, modelAt = { videos.getOrNull(it)?.let { video -> com.ambient.tv.ui.common.mediaTileAheadArtwork(video.toMediaItem(), MediaTileStyle.LANDSCAPE, aheadHandheld) } }) {
    LazyRow(state = state, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        items(videos, key = { it.key }) { video ->
            MediaTile(item = video.toMediaItem(), style = MediaTileStyle.LANDSCAPE, onClick = { onPlay(video.key) },
                modifier = if ("trailer-video:${video.key}" == focusKey) Modifier.focusRequester(focus) else Modifier,
                onFocused = { onFocused("trailer-video:${video.key}") },
                showDescription = false)
        }
    }
    }
}

private fun TrailerVideo.toMediaItem() = MediaItem(
    ratingKey = "trailer-video:$key", title = name.ifBlank { type }, type = "clip",
    index = null, thumbUrl = "https://i.ytimg.com/vi/$key/hqdefault.jpg", artUrl = "https://i.ytimg.com/vi/$key/hqdefault.jpg",
    year = null, summary = null, tagline = null, durationMs = null, viewOffsetMs = null,
    parentTitle = null, parentRatingKey = null, grandparentTitle = null, grandparentRatingKey = null,
    contentRating = null, rating = null, studio = null, guid = null, guids = emptyList(),
)
