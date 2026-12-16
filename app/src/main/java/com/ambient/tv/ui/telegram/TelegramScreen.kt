package com.ambient.tv.ui.telegram

import com.ambient.tv.ui.common.claimBrowseStartupFocusOnInput

import com.ambient.tv.ui.theme.animatedFocusSurface
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.AudioFile

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Subscriptions
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.draw.clip
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import com.ambient.tv.R
import com.ambient.tv.data.telegram.TelegramMediaKind
import com.ambient.tv.data.telegram.TelegramChannel
import com.ambient.tv.data.telegram.MonogramLoginStep
import com.ambient.tv.data.telegram.telegramMediaIds
import com.ambient.tv.domain.model.MediaItem
import com.ambient.tv.ui.common.ArtworkImage
import com.ambient.tv.ui.common.BrowseFocusContentIdentity
import com.ambient.tv.ui.common.BrowseFocusInitialTarget
import com.ambient.tv.ui.common.BrowseFocusKey
import com.ambient.tv.ui.common.BrowseStatusKind
import com.ambient.tv.ui.common.BrowseStatusPanel
import com.ambient.tv.ui.common.ContentRow
import com.ambient.tv.ui.common.ContentRowData
import com.ambient.tv.ui.common.FilterBar
import com.ambient.tv.ui.common.FilterBarModel
import com.ambient.tv.ui.common.LocalFilterBarSetting
import com.ambient.tv.ui.common.MediaSystem
import com.ambient.tv.ui.common.MediaTile
import com.ambient.tv.ui.common.LocalMonogramRowCardWidth
import com.ambient.tv.ui.common.MONOGRAM_PAGE_END_PLACEHOLDERS
import com.ambient.tv.ui.common.MonogramCardPlaceholder
import com.ambient.tv.ui.common.MonogramListItemPlaceholder
import com.ambient.tv.ui.common.MonogramLoadingState
import com.ambient.tv.ui.common.monogramPageEndPlaceholderKey
import com.ambient.tv.ui.common.monogramRowCardWidth
import com.ambient.tv.ui.common.monogramRowVisibleColumns
import com.ambient.tv.ui.common.MonogramArtwork
import com.ambient.tv.ui.common.MarqueeTitle
import com.ambient.tv.ui.common.monogramCardMeta
import com.ambient.tv.ui.common.bringFocusedContextIntoView
import com.ambient.tv.ui.common.PageChipRow
import com.ambient.tv.ui.common.PageHeader
import com.ambient.tv.ui.common.PanelOption
import com.ambient.tv.ui.common.PanelOptionGroup
import com.ambient.tv.ui.common.RegisterBrowseFocusGrid
import com.ambient.tv.ui.common.RegisterBrowseFocusList
import com.ambient.tv.ui.common.RegisterBrowseFocusRows
import com.ambient.tv.ui.common.RightPanelOverlay
import com.ambient.tv.ui.common.SystemPageTitle
import com.ambient.tv.ui.common.TvActionButton
import com.ambient.tv.ui.common.BrowseFocusHoldEntry
import com.ambient.tv.ui.common.TvChip
import com.ambient.tv.ui.common.TvLazyVerticalGrid
import com.ambient.tv.ui.common.TvTextField
import com.ambient.tv.ui.common.ViewOption
import com.ambient.tv.ui.common.ViewOptionsChip
import com.ambient.tv.ui.common.ViewOptionsPanel
import com.ambient.tv.ui.common.ViewPreview
import com.ambient.tv.ui.common.activateOnTvKey
import com.ambient.tv.ui.common.browseFocusTarget
import com.ambient.tv.ui.common.collectAsCurrentState
import com.ambient.tv.ui.common.handheldSwipeTabs
import com.ambient.tv.ui.common.mediaFocusMotion
import com.ambient.tv.ui.common.noSurfaceScale
import com.ambient.tv.ui.common.pageContentUp
import com.ambient.tv.ui.common.pageHeaderTop
import com.ambient.tv.ui.common.rememberBrowseGridState
import com.ambient.tv.ui.common.rememberBrowseListState
import com.ambient.tv.ui.common.rememberBrowsePlaybackReturn
import com.ambient.tv.ui.common.rememberPlaybackReturnOnEntry
import com.ambient.tv.ui.common.rememberPlaybackReturnVisitToken
import com.ambient.tv.ui.common.rememberPageFocusChain
import com.ambient.tv.ui.common.rememberRowColumnFocus
import com.ambient.tv.ui.common.sortDirectionOptions
import com.ambient.tv.ui.common.skeletonReveal
import com.ambient.tv.ui.common.transparentSurfaceColors
import com.ambient.tv.ui.mobile.deviceDensityGridCells
import com.ambient.tv.ui.mobile.LocalHandheldUi
import com.ambient.tv.ui.mobile.deviceDp
import com.ambient.tv.ui.theme.screenGutter
import com.ambient.tv.util.runBestEffort
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException

private val sections = listOf(
    "recent" to R.string.telegram_recent,
    "channels" to R.string.telegram_channels,
    "videos" to R.string.telegram_videos,
    "youtube" to R.string.telegram_youtube,
    "audio" to R.string.telegram_audio,
)

@Composable
fun TelegramScreen(
    sectionKey: String,
    onSelectSection: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenChannel: (Long) -> Unit,
    /** chat, message and the player queue token of the page as shown (null: no queue). */
    onOpenPost: (Long, Int, Long?) -> Unit,
    viewModel: TelegramViewModel = hiltViewModel(),
) {
    // Sidebar section selections reach this screen while it is on top and switch the section in
    // place (see InPlaceSectionSelection); a new route still resets it to the route's section.
    val liveSectionKey = androidx.compose.runtime.saveable.rememberSaveable(sectionKey) { mutableStateOf(sectionKey) }
    com.ambient.tv.ui.common.InPlaceSectionHost(com.ambient.tv.ui.common.TelegramSectionSelection, liveSectionKey.value) {
        liveSectionKey.value = it
    }
    @Suppress("NAME_SHADOWING") val sectionKey = liveSectionKey.value
    val storedState = viewModel.state.collectAsCurrentState()
    val pendingReturn = viewModel.pendingPlaybackReturn.collectAsCurrentState()
    val preview = viewModel.preparePlaybackReturn(sectionKey, pendingReturn)
    val entryReturn = rememberPlaybackReturnOnEntry(pendingReturn.takeIf { preview != null }) { it.revision }
    val returnVisit = rememberPlaybackReturnVisitToken(entryReturn?.revision)
    // The originating visit and every page loaded by the player are available before any
    // lazy state is created. The matching revision is committed by open(), never during render.
    val state = if (entryReturn != null) checkNotNull(preview) else storedState
    val returnedKey = state.playbackReturnKey.takeIf { returnVisit != null && state.section == sectionKey }
    val login by viewModel.login.collectAsState()
    val activeChannelId = remember(sectionKey) {
        sectionKey.takeIf { it.startsWith("channel:") }?.substringAfter(':')?.toLongOrNull()
    }
    var activeChannel by remember(sectionKey) { mutableStateOf<TelegramChannel?>(null) }
    var joiningChannel by remember(sectionKey) { mutableStateOf(false) }
    var channelError by remember(sectionKey) { mutableStateOf<String?>(null) }
    val leaveFailed = stringResource(R.string.monogram_leave_failed)
    val joinFailed = stringResource(R.string.monogram_join_failed)
    val membershipFailed = stringResource(R.string.monogram_membership_failed)
    val channelScope = rememberCoroutineScope()
    LaunchedEffect(activeChannelId) {
        activeChannel = activeChannelId?.let { viewModel.channel(it) }
    }
    val chain = rememberPageFocusChain()
    val focus = rememberRowColumnFocus()
    val shownTabs = sections.filter { it.first in viewModel.visibleSections ||
        (it.first == sectionKey && (it.first != "youtube" || viewModel.smartTubeUsable)) }
        .ifEmpty { sections.take(1) }
    val canonical = sectionKey.takeIf { key -> shownTabs.any { it.first == key } }
        ?: shownTabs.first().first
    val startupFocus = com.ambient.tv.ui.common.rememberBrowseStartupFocusGate(
        "monogram:$sectionKey", explicitReturn = returnVisit != null,
    )
    val followFirst = startupFocus.followsFirst(returnVisit != null)
    val focusMemory = rememberMonogramFocusMemory(sectionKey, returnedKey, state.playbackReturnRevision)
    var viewportFocusKey by remember(sectionKey, state.playbackReturnRevision) { mutableStateOf(focusMemory.key) }
    var layoutKey by rememberSaveable(sectionKey) { mutableStateOf(viewModel.viewMode(sectionKey).name) }
    val layout = MonogramBrowseLayout.valueOf(layoutKey)
    var gridColumns by remember(sectionKey, layoutKey) { mutableIntStateOf(viewModel.gridColumns(sectionKey, layout)) }
    var mediaSelection by remember { mutableStateOf(viewModel.mediaSelectionBehavior) }
    var listRows by remember(sectionKey, layoutKey) { mutableIntStateOf(viewModel.listRows(sectionKey, layout)) }
    var sortKey by rememberSaveable(sectionKey) { mutableStateOf(MonogramBrowseSort.DATE.name) }
    val sort = MonogramBrowseSort.valueOf(sortKey)
    var descending by rememberSaveable(sectionKey) { mutableStateOf(true) }
    var channelFilter by rememberSaveable(sectionKey) { mutableStateOf("all") }
    var searchVisible by rememberSaveable(sectionKey) { mutableStateOf(false) }
    var query by rememberSaveable(sectionKey) { mutableStateOf("") }
    var showViewOptions by remember { mutableStateOf(false) }
    var restorePanelFocus by remember { mutableStateOf(false) }
    val viewOptionsFocus = remember { FocusRequester() }
    val currentRows = remember(state.rows, query, channelFilter, sort, descending) {
        visibleMonogramRows(state.rows, query, channelFilter.takeUnless { it == "all" }, sort, descending)
    }
    val flat = remember(currentRows, sort, descending) { flatMonogramItems(currentRows, sort, descending) }
    val focusIndex = remember(currentRows, flat) { MonogramBrowseFocusIndex(currentRows, flat) }
    val initialKey = (if (followFirst) null else focusMemory.key?.takeIf(focusIndex::contains))
        ?: if (layout == MonogramBrowseLayout.ROWS)
            currentRows.firstOrNull { it.items.isNotEmpty() }?.items?.firstOrNull()?.ratingKey
        else flat.firstOrNull()?.ratingKey
    val initialRow = focusIndex.rowForItem(initialKey)
    val initialRowIndex = currentRows.indexOfFirst { it.id == initialRow }.coerceAtLeast(0)
    val initialFlatIndex = focusIndex.flatKeys.indexOf(initialKey).coerceAtLeast(0)
    val rowList = key(sectionKey, state.playbackReturnRevision) {
        rememberBrowseListState(initialFirstVisibleItemIndex = initialRowIndex)
    }
    val flatList = key(sectionKey, state.playbackReturnRevision) {
        rememberBrowseListState(initialFirstVisibleItemIndex = initialFlatIndex)
    }
    val grid = key(sectionKey, state.playbackReturnRevision) {
        rememberBrowseGridState(initialFirstVisibleItemIndex = initialFlatIndex)
    }
    val availableChannels = remember(state.rows) {
        state.rows.map { it.id to it.title }.distinctBy { it.first }
    }
    val sortOptions = listOf(
        PanelOption("DATE", stringResource(R.string.library_sort_recent)),
        PanelOption("TITLE", stringResource(R.string.library_sort_title)),
        PanelOption("DURATION", stringResource(R.string.library_sort_duration)),
    )
    val sortOrders = if (sort == MonogramBrowseSort.TITLE) sortDirectionOptions(
        stringResource(R.string.library_sort_az), stringResource(R.string.library_sort_za),
    ) else sortDirectionOptions(
        stringResource(R.string.library_sort_oldest), stringResource(R.string.library_sort_newest),
    )
    val channelFilters = if (availableChannels.size > 1) listOf(PanelOptionGroup(
        id = "channel",
        title = stringResource(R.string.telegram_channels),
        options = listOf(PanelOption("all", stringResource(R.string.library_filter_all))) +
            availableChannels.map { (id, name) -> PanelOption(id, name) },
        selectedKey = channelFilter,
    )) else emptyList()
    val filtersVisible = LocalFilterBarSetting.current.shown
    val filterModel = FilterBarModel(
        groups = channelFilters,
        onSelect = { _, key -> channelFilter = key },
        sorts = sortOptions,
        selectedSort = sortKey,
        onSort = { sortKey = it },
        sortOrders = sortOrders,
        selectedSortOrder = if (descending) "DESCENDING" else "ASCENDING",
        onSortOrder = { descending = it == "DESCENDING" },
        onReset = if (channelFilter != "all" || query.isNotBlank()) ({
            channelFilter = "all"
            query = ""
        }) else null,
    )
    LaunchedEffect(sectionKey, entryReturn?.revision) {
        viewModel.open(sectionKey, playbackReturnRevision = entryReturn?.revision)
    }
    // Like SmartTube: a page left in an error (offline, server refused) reloads by itself once
    // the network is back. A healthy page keeps its rows; open() returns early for it.
    com.ambient.tv.ui.common.RefreshOnEnterAndReconnect(setOf("telegram")) {
        val current = viewModel.state.value
        if (current.section != sectionKey) return@RefreshOnEnterAndReconnect
        // A failed first page reloads; a failed later page only retries that page, keeping the
        // pages already shown and the scroll position.
        if (current.error != null) viewModel.open(sectionKey, refresh = true)
        else if (current.pageError != null) viewModel.loadMore()
    }
    LaunchedEffect(showViewOptions, restorePanelFocus) {
        if (!showViewOptions && restorePanelFocus) {
            androidx.compose.runtime.withFrameNanos { }
            runBestEffort { viewOptionsFocus.requestFocus() }
            restorePanelFocus = false
        }
    }
    BackHandler(enabled = searchVisible && !showViewOptions) {
        if (query.isNotBlank()) query = "" else searchVisible = false
    }
    BrowseFocusContentIdentity(listOf(sectionKey, layoutKey, sortKey, descending, channelFilter, query,
        state.playbackReturnRevision), restoreInitialTarget = true)
    BrowseFocusHoldEntry(state.loading && state.rows.isEmpty())
    BrowseFocusInitialTarget(
        initialKey,
        initialRow.takeIf { layout == MonogramBrowseLayout.ROWS },
    )
    com.ambient.tv.ui.common.BrowseStartupFollowFirst(
        gate = startupFocus,
        target = if (layout == MonogramBrowseLayout.ROWS)
            currentRows.firstOrNull { it.items.isNotEmpty() }?.let { row ->
                com.ambient.tv.ui.common.BrowseFocusKey(row.id, row.items.first().ratingKey, true)
            }
        else flat.firstOrNull()?.ratingKey?.let {
            com.ambient.tv.ui.common.BrowseFocusKey(null, it, true)
        },
        explicitReturn = returnVisit != null,
        enabled = state.available && currentRows.isNotEmpty() && !showViewOptions,
    )
    val returnTarget = returnedKey?.takeIf(focusIndex::contains) ?: initialKey
    val playbackReturn = rememberBrowsePlaybackReturn(
        token = returnVisit,
        target = returnTarget?.let { BrowseFocusKey(
            focusIndex.rowForItem(it).takeIf { layout == MonogramBrowseLayout.ROWS }, it, true,
        ) },
        enabled = state.available && !state.loading && !showViewOptions && !LocalHandheldUi.current,
    )
    when (layout) {
        MonogramBrowseLayout.ROWS -> RegisterBrowseFocusRows(rowList, focusIndex.rowKeys)
        MonogramBrowseLayout.GRID -> RegisterBrowseFocusGrid(grid, focusIndex.flatKeys)
        MonogramBrowseLayout.LIST, MonogramBrowseLayout.INFO_LIST, MonogramBrowseLayout.FILES ->
            RegisterBrowseFocusList(flatList, focusIndex.flatKeys)
    }
    fun loadMoreVisible() {
        val committed = viewModel.state.value
        if (committed.section == sectionKey && committed.playbackReturnRevision == state.playbackReturnRevision)
            viewModel.loadMore()
    }
    fun rememberFocused(key: String) {
        if (!playbackReturn.pending || key == returnTarget) {
            focusMemory.key = key
            viewportFocusKey = key
        }
    }
    LaunchedEffect(layout, grid, flatList, flat.size) {
        if (layout == MonogramBrowseLayout.ROWS) return@LaunchedEffect
        snapshotFlow {
            if (layout == MonogramBrowseLayout.GRID)
                grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            else flatList.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
        }.distinctUntilChanged().collect { last ->
            if (last >= 0 && last >= flat.size - 10) loadMoreVisible()
        }
    }
    // Observe indices, not pixel offsets: scrolling within the same tile does not restart
    // downloads. A short quiet period avoids competing with D-pad/touch navigation.
    val rowPrefetchColumns = monogramRowVisibleColumns(gridColumns)
    val decodeContext = androidx.compose.ui.platform.LocalContext.current
    val decodeHint = remember(sectionKey, layout, gridColumns, listRows, decodeContext) {
        com.ambient.tv.ui.common.MonogramDecodeHint(decodeContext)
    }
    val viewportNetwork = com.ambient.tv.ui.common.rememberArtworkNetworkAccess(
        com.ambient.tv.data.telegram.MONOGRAM_THUMB_SCHEME + "://viewport")
    LaunchedEffect(sectionKey, state.section, state.available, layout, currentRows, flat,
        rowList, flatList, grid, showViewOptions, rowPrefetchColumns, decodeHint,
        viewportNetwork.blocked, viewportNetwork.recovery) {
        if (!state.available || state.section != sectionKey || showViewOptions || viewportNetwork.blocked)
            return@LaunchedEffect
        coroutineScope {
        val active = LinkedHashMap<Triple<Long, Int, Int>, kotlinx.coroutines.Job>()
        @OptIn(kotlinx.coroutines.FlowPreview::class)
        val windows = snapshotFlow {
            val refs = if (layout == MonogramBrowseLayout.ROWS) {
                val visibleRows = rowList.layoutInfo.visibleItemsInfo.map { it.index }
                    .sortedByDescending { index ->
                        currentRows.getOrNull(index)?.items?.any { it.ratingKey == viewportFocusKey } == true
                    }
                val windows = visibleRows.mapNotNull { index ->
                    currentRows.getOrNull(index)?.let { row ->
                        val focusedIndex = row.items.indexOfFirst { it.ratingKey == viewportFocusKey }
                        val first = focusedIndex.coerceAtLeast(0)
                        row.copy(items = monogramViewportItems(row.items, first,
                            (first + rowPrefetchColumns - 1).coerceAtMost(row.items.lastIndex),
                            ahead = 2, behind = 1))
                    }
                }
                monogramPrefetchTargets(windows, limit = 16)
            } else {
                val visible = if (layout == MonogramBrowseLayout.GRID)
                    grid.layoutInfo.visibleItemsInfo.map { it.index }
                else flatList.layoutInfo.visibleItemsInfo.map { it.index }
                val valid = visible.filter { it in flat.indices }
                val window = if (valid.isEmpty()) emptyList() else monogramViewportItems(
                    flat, valid.min(), valid.max(), ahead = 8, behind = 2)
                monogramPrefetchTargets(listOf(ContentRowData(
                    id = "monogram.viewport", title = "", style = com.ambient.tv.ui.common.MediaTileStyle.LANDSCAPE,
                    items = window)), limit = 24)
            }
            // Card previews wait for the first measured card (one frame); channel avatars
            // (messageId 0) always use the 320 class and need no measurement.
            val target = decodeHint.target
            (if (target == null) refs.filter { it.messageId == 0 } else refs) to (target ?: 320)
        }.distinctUntilChanged().debounce(100)
        windows.collect { (refs, target) ->
            val desired = refs.associateBy { Triple(it.chatId, it.messageId, if (it.messageId == 0) 320 else target) }
            val obsolete = active.keys.filter { it !in desired }
            obsolete.forEach { active.remove(it)?.cancel() }
            // Retain overlapping in-flight work and completed entries until they leave
            // the window. The repository's shared semaphore limits actual transfers.
            val decodeCandidates = desired.keys.toList().takeLast(4).toSet()
            desired.forEach { (key, ref) ->
                if (key !in active) active[key] = launch {
                    viewModel.prefetchViewport(sectionKey, listOf(ref), key.third)
                    // Warm only a few nearby non-avatar images, using the last measured card.
                    // The single decode slot is non-queuing and cache-only.
                    if (ref.messageId != 0 && key in decodeCandidates)
                        decodeHint.warm(ref)
                }
            }
        }
        }
    }
    com.ambient.tv.ui.navigation.ReportSidebarContentReady(
        state.section == sectionKey && (!state.loading || state.rows.isNotEmpty()),
    )
    fun choose(item: MediaItem, origin: List<MediaItem>, rowId: String? = null) {
        // The photo viewer steps through this page's photos in the order shown.
        if (item.type == "photo") TelegramPhotoGallery.offer(origin.mapNotNull { viewModel.selected(it.ratingKey) })
        if (item.ratingKey.startsWith(TELEGRAM_CHANNEL_ITEM_PREFIX)) {
            item.ratingKey.removePrefix(TELEGRAM_CHANNEL_ITEM_PREFIX)
                .toLongOrNull()?.let(onOpenChannel)
            return
        }
        // A short click opens the post detail, where its full caption, linked YouTube
        // videos and (when allowed) the local media player are separate actions.
        val token = if (telegramQueuePlayable(item, viewModel.selected(item.ratingKey))) {
            viewModel.playbackToken(item.ratingKey, origin, TelegramQueueView(
                query = query, channelRowId = channelFilter.takeUnless { it == "all" },
                sort = sort, descending = descending, rowId = rowId,
            ))
        } else null
        com.ambient.tv.data.telegram.telegramPostIds(item.ratingKey)?.let { (chat, message) ->
            onOpenPost(chat, message, token)
        }
    }
    val activeSortCount = (if (channelFilter != "all") 1 else 0) +
        (if (query.isNotBlank()) 1 else 0)
    val closeOptions = {
        showViewOptions = false
        restorePanelFocus = true
    }

    CompositionLocalProvider(com.ambient.tv.ui.common.LocalMonogramDecodeHint provides decodeHint) {
    Box(Modifier.fillMaxSize().claimBrowseStartupFocusOnInput(startupFocus)) {
        Column(
            Modifier.fillMaxSize().handheldSwipeTabs(
                tabs = shownTabs.map { it.first }, selected = canonical,
                onSelect = onSelectSection, enabled = !sectionKey.startsWith("channel:") &&
                    !showViewOptions && !searchVisible,
            ),
        ) {
            PageHeader(
                Modifier.fillMaxWidth().padding(
                    start = screenGutter(), end = screenGutter(), top = pageHeaderTop(12.dp)),
                focusChain = chain,
                actions = {
                    TvChip(
                        text = stringResource(R.string.action_search),
                        icon = Icons.Filled.Search, selected = searchVisible, iconOnly = true,
                        onClick = { searchVisible = !searchVisible },
                    )
                    TvChip(
                        text = stringResource(R.string.action_reload),
                        selected = false, icon = Icons.Filled.Refresh, iconOnly = true,
                        loading = state.loading || state.loadingMore,
                        onClick = { viewModel.open(sectionKey, refresh = true) },
                    )
                    ViewOptionsChip(activeSortCount, onClick = { showViewOptions = true },
                        modifier = Modifier.focusRequester(viewOptionsFocus))
                    if (activeChannel?.subscribed != null) {
                        TvChip(
                            text = stringResource(
                                if (activeChannel?.subscribed == true) R.string.monogram_leave_channel
                                else R.string.monogram_join_channel),
                            selected = activeChannel?.subscribed == true,
                            icon = Icons.Filled.Subscriptions,
                            iconOnly = true,
                            loading = joiningChannel,
                            onClick = {
                                val id = activeChannelId
                                if (id != null && !joiningChannel) {
                                    joiningChannel = true
                                    channelError = null
                                    channelScope.launch {
                                        try {
                                            val wasJoined = activeChannel?.subscribed == true
                                            val accepted = if (wasJoined) viewModel.leaveChannel(id)
                                                else viewModel.joinChannel(id)
                                            if (accepted) {
                                                activeChannel = activeChannel?.copy(subscribed = !wasJoined)
                                                if (wasJoined) onSelectSection("channels")
                                            } else channelError = if (wasJoined) leaveFailed else joinFailed
                                        } catch (cancelled: CancellationException) {
                                            throw cancelled
                                        } catch (error: Exception) {
                                            channelError = error.message ?: membershipFailed
                                        } finally { joiningChannel = false }
                                    }
                                }
                            },
                        )
                    }
                },
                title = {
                    if (activeChannelId == null) {
                        SystemPageTitle(MediaSystem.TELEGRAM)
                    } else {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            val label = activeChannel?.title ?: state.rows.firstOrNull()?.title ?: "Monogram"
                            activeChannel?.avatarUrl?.let { url ->
                                ArtworkImage(url, label, Modifier.size(48.dp).clip(CircleShape))
                            } ?: Icon(
                                Icons.Filled.AccountCircle, label,
                                Modifier.size(48.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Column {
                                Text(label, style = MaterialTheme.typography.headlineMedium,
                                    maxLines = 1)
                                if (activeChannel?.subscribed == true) {
                                    Text(stringResource(R.string.monogram_joined_channel),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary)
                                }
                                channelError?.let {
                                    // Compact line under the channel title: the status colour, not a full status row.
                                    Text(it, style = MaterialTheme.typography.labelSmall,
                                        color = com.ambient.tv.ui.common.AppStatusColors.error)
                                }
                            }
                        }
                    }
                },
            )
            // Phone: the header's round icon buttons sit right above the chips, so give them air; TV keeps its layout.
            PageChipRow(chain, Modifier.padding(top = deviceDp(0.dp, 12.dp)),
                contentPadding = PaddingValues(horizontal = screenGutter()),
                selectedIndex = shownTabs.indexOfFirst { it.first == canonical }.coerceAtLeast(0)) {
                items(shownTabs, key = { it.first }) { (key, label) ->
                    TvChip(
                        text = stringResource(label),
                        selected = key == canonical && !sectionKey.startsWith("channel:"),
                        modifier = if (key == canonical) Modifier.focusRequester(chain.selectedChip) else Modifier,
                        onClick = { onSelectSection(key) },
                    )
                }
            }
            if (searchVisible) {
                TvTextField(
                    value = query, onValueChange = { query = it },
                    label = stringResource(R.string.monogram_search_loaded),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = screenGutter(), vertical = 8.dp),
                )
            }
            if (filtersVisible && state.available) {
                FilterBar(filterModel, focusChain = chain,
                    modifier = Modifier.padding(horizontal = screenGutter(), vertical = 6.dp))
            }
            Box(Modifier.weight(1f).then(playbackReturn.modifier)
                .skeletonReveal(loading = state.loading && state.rows.isEmpty())) {
                key(sectionKey, state.playbackReturnRevision) {
                    when {
                        !state.available -> BrowseStatusPanel(
                            title = stringResource(
                                if (login.step == MonogramLoginStep.UNAVAILABLE) R.string.telegram_error
                                else R.string.monogram_login_signed_out,
                            ),
                            body = stringResource(
                                when {
                                    login.step == MonogramLoginStep.UNAVAILABLE ->
                                        R.string.settings_telegram_native_missing
                                    !viewModel.apiCredentialsReady -> R.string.monogram_api_required
                                    else -> R.string.monogram_login_signed_out
                                },
                            ),
                            kind = BrowseStatusKind.INFO,
                            actionLabel = stringResource(
                                if (login.step == MonogramLoginStep.UNAVAILABLE || !viewModel.apiCredentialsReady)
                                    R.string.nav_settings else R.string.action_sign_in,
                            ),
                            onAction = onOpenSettings,
                            modifier = Modifier.fillMaxSize(),
                        )
                        // Placeholders follow the selected view, density and list rows, so the first
                        // page replaces them in place (same as YouTube and the library screens).
                        state.loading && state.rows.isEmpty() -> MonogramLoadingState(
                            layout = layout.placeholderLayout(),
                            gridColumns = gridColumns, listRows = listRows,
                            modifier = Modifier.fillMaxSize(),
                        )
                        state.error != null && state.rows.isEmpty() -> BrowseStatusPanel(
                            title = stringResource(R.string.telegram_error),
                            body = state.error, kind = BrowseStatusKind.ERROR,
                            actionLabel = stringResource(R.string.tvh_refresh),
                            onAction = { viewModel.open(sectionKey, refresh = true) },
                            modifier = Modifier.fillMaxSize(),
                        )
                        currentRows.isEmpty() -> BrowseStatusPanel(
                            title = stringResource(R.string.telegram_no_results),
                            kind = BrowseStatusKind.EMPTY,
                            actionLabel = if (state.nextCursor != null) stringResource(R.string.action_reload) else null,
                            onAction = if (state.nextCursor != null) viewModel::loadMore else null,
                            modifier = Modifier.fillMaxSize(),
                        )
                        layout == MonogramBrowseLayout.ROWS ->
                            androidx.compose.foundation.lazy.LazyColumn(
                                state = rowList, modifier = Modifier.fillMaxSize().pageContentUp(chain),
                                verticalArrangement = Arrangement.spacedBy(16.dp),
                            ) {
                                items(currentRows, key = { it.id }) { row ->
                                    // SmartTube computes row-card widths from the viewport and the same
                                    // density setting, rather than using a fixed TV poster width on phones.
                                    BoxWithConstraints(Modifier.fillMaxWidth()) {
                                        // Shared with MonogramLoadingState so placeholders have the same width.
                                        val cardWidth = monogramRowCardWidth(maxWidth, monogramRowVisibleColumns(gridColumns))
                                        CompositionLocalProvider(LocalMonogramRowCardWidth provides cardWidth) {
                                            ContentRow(
                                                row = row, columnFocus = focus,
                                                restoreRatingKey = focusMemory.key?.takeIf { key ->
                                                    focusIndex.indexInRow(row.id, key) >= 0
                                                },
                                                onItemFocused = { focused ->
                                                    rememberFocused(focused.ratingKey)
                                                    val index = focusIndex.indexInRow(row.id, focused.ratingKey)
                                                    if (index >= 0 && index >= row.items.size - 8) loadMoreVisible()
                                                },
                                                onViewportNearEnd = { loadMoreVisible() },
                                                onItemClick = { choose(it, row.items, row.id) },
                                            )
                                        }
                                    }
                                }
                                if (state.pageError != null) item(key = MONOGRAM_PAGE_ERROR_KEY) {
                                    MonogramPageRetry(viewModel::loadMore)
                                }
                            }
                        layout == MonogramBrowseLayout.GRID ->
                            // Audio: square cards in the Radio Browser's denser grid.
                            androidx.compose.runtime.CompositionLocalProvider(
                                com.ambient.tv.ui.common.LocalMonogramSquareCards provides (sectionKey == "audio")) {
                            TvLazyVerticalGrid(
                                columns = if (sectionKey == "audio") deviceDensityGridCells(gridColumns, 160.dp, 8)
                                    else deviceDensityGridCells(
                                    com.ambient.tv.ui.common.landscapeGridColumns(gridColumns), 260.dp, 4),

                                state = grid,
                                modifier = Modifier.fillMaxSize().pageContentUp(chain).focusGroup(),
                                contentPadding = PaddingValues(screenGutter(), 10.dp, screenGutter(), 36.dp),
                                horizontalArrangement = Arrangement.spacedBy(16.dp),
                                verticalArrangement = Arrangement.spacedBy(16.dp),
                            ) {
                                gridItemsIndexed(flat, key = { _, item -> item.ratingKey }) { index, item ->
                                    MediaTile(
                                        item = item,
                                        style = com.ambient.tv.ui.common.MediaTileStyle.LANDSCAPE,
                                        fillCell = true,
                                        modifier = Modifier.browseFocusTarget(item.ratingKey),
                                        onFocused = {
                                            rememberFocused(item.ratingKey)
                                            if (index >= flat.size - 10)
                                                loadMoreVisible()
                                        },
                                        onClick = { choose(item, flat) },
                                    )
                                }
                                if (state.loadingMore) {
                                    items(MONOGRAM_PAGE_END_PLACEHOLDERS, key = ::monogramPageEndPlaceholderKey) {
                                        MonogramCardPlaceholder(fillCell = true)
                                    }
                                }
                                if (state.pageError != null) item(key = MONOGRAM_PAGE_ERROR_KEY,
                                    span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
                                    MonogramPageRetry(viewModel::loadMore)
                                }
                            }
                            }
                        else ->
                            androidx.compose.foundation.lazy.LazyColumn(
                                state = flatList, modifier = Modifier.fillMaxSize().pageContentUp(chain).focusGroup(),
                                contentPadding = PaddingValues(screenGutter(), 10.dp, screenGutter(), 36.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                itemsIndexed(flat, key = { _, item -> item.ratingKey }) { index, item ->
                                    if (layout == MonogramBrowseLayout.FILES) MonogramFileRow(item, state.media[item.ratingKey],
                                        onClick = { choose(item, flat) },
                                        onFocused = {
                                            rememberFocused(item.ratingKey)
                                            if (index >= flat.size - 10)
                                                loadMoreVisible()
                                        })
                                    else MonogramListItem(item, listRows,
                                        detailed = layout == MonogramBrowseLayout.INFO_LIST,
                                        onClick = { choose(item, flat) },
                                        onFocused = {
                                            rememberFocused(item.ratingKey)
                                            if (index >= flat.size - 10)
                                                loadMoreVisible()
                                        })
                                }
                                if (state.loadingMore) {
                                    items(MONOGRAM_PAGE_END_PLACEHOLDERS, key = ::monogramPageEndPlaceholderKey) {
                                        MonogramListItemPlaceholder(listRows,
                                            detailed = layout == MonogramBrowseLayout.INFO_LIST)
                                    }
                                }
                                if (state.pageError != null) item(key = MONOGRAM_PAGE_ERROR_KEY) {
                                    MonogramPageRetry(viewModel::loadMore)
                                }
                            }
                    }
                }
            }
            // Next pages show card-shaped placeholders and a failed page its retry button as the
            // last item inside the grid/list; anything below the list would shrink the viewport
            // and shift it.
        }
        if (showViewOptions) {
            RightPanelOverlay(onOutsideTap = closeOptions) {
                Box(Modifier.align(Alignment.TopEnd)) {
                    ViewOptionsPanel(
                        views = listOf(
                            ViewOption("ROWS", stringResource(R.string.library_view_rows), ViewPreview.ROWS),
                            ViewOption("GRID", stringResource(R.string.library_view_grid), ViewPreview.LANDSCAPE),
                            ViewOption("LIST", stringResource(R.string.library_view_list), ViewPreview.LIST),
                            ViewOption("INFO_LIST", stringResource(R.string.library_view_info_list), ViewPreview.INFO_LIST),
                            ViewOption("FILES", stringResource(R.string.monogram_view_files), ViewPreview.LIST),
                        ),
                        selectedView = layout.name,
                        onView = {
                            layoutKey = it
                            viewModel.changeViewMode(sectionKey, MonogramBrowseLayout.valueOf(it))
                        },
                        gridColumns = gridColumns, listRows = listRows,
                        onGridColumns = {
                            gridColumns = it
                            viewModel.setGridColumns(sectionKey, layout, it)
                        },
                        onListRows = {
                            listRows = it
                            viewModel.setListRows(sectionKey, layout, it)
                        },
                        sorts = sortOptions, selectedSort = sortKey,
                        onSort = { sortKey = it },
                        sortOrders = sortOrders,
                        selectedSortOrder = if (descending) "DESCENDING" else "ASCENDING",
                        onSortOrder = { descending = it == "DESCENDING" },
                        filterGroups = channelFilters,
                        onFilterGroup = { _, key -> channelFilter = key },
                        filtersActive = activeSortCount > 0,
                        onResetFilters = {
                            channelFilter = "all"
                            query = ""
                        },
                        onClose = closeOptions,
                        extraContent = {
                            com.ambient.tv.ui.common.RightPanelDivider()
                            com.ambient.tv.ui.common.RightPanelSectionTitle(
                                stringResource(R.string.telegram_media_selection_title),
                                stringResource(R.string.telegram_media_selection_hint),
                            )
                            listOf(
                                com.ambient.tv.data.local.MediaSelectionPreferences.DETAILS,
                                com.ambient.tv.data.local.MediaSelectionPreferences.PLAY,
                                com.ambient.tv.data.local.MediaSelectionPreferences.ASK,
                            ).forEach { behavior ->
                                com.ambient.tv.ui.common.RightPanelChoice(
                                    text = stringResource(when (behavior) {
                                        com.ambient.tv.data.local.MediaSelectionPreferences.DETAILS -> R.string.settings_media_selection_details
                                        com.ambient.tv.data.local.MediaSelectionPreferences.ASK -> R.string.settings_media_selection_ask
                                        else -> R.string.settings_media_selection_play
                                    }),
                                    selected = mediaSelection == behavior,
                                    onClick = {
                                        viewModel.mediaSelectionBehavior = behavior
                                        mediaSelection = viewModel.mediaSelectionBehavior
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        },
                    )
                }
            }
        }
    }
    }
}

/** Same SmartTube-like focused surface, marquee labels and avatar treatment as Monogram cards. */
/**
 * One post as a Files (NFS/SMB) browser row: the track name or file name as title, channel and
 * date below (the post text where the title is the file), duration and size on the right.
 */
@Composable
private fun MonogramFileRow(
    item: MediaItem,
    media: com.ambient.tv.data.telegram.TelegramMedia?,
    onClick: () -> Unit,
    onFocused: () -> Unit,
) {
    val photo = item.type == "photo"
    val context = androidx.compose.ui.platform.LocalContext.current
    val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
    // Audio: the track label ("Title — Artist") or file name names the file, like Files' tags.
    val fileTitle = media?.fileName?.takeIf { !photo && it.isNotBlank() }
    val caption = item.title.lineSequence().firstOrNull { it.isNotBlank() }?.trim()
    val detail = remember(item, media, locale) {
        listOfNotNull(
            caption.takeIf { fileTitle != null && it != fileTitle },
            item.parentTitle?.takeIf(String::isNotBlank),
            item.addedAt?.takeIf { it > 0L }?.let { com.ambient.tv.ui.common.relativePublishedLabel(it) },
        ).joinToString(" · ")
    }
    val meta = remember(item, media) {
        listOfNotNull(
            item.durationMs?.takeIf { it > 0L }?.let { com.ambient.tv.ui.common.formatDuration(it) },
            media?.fileSize?.takeIf { it > 0L }?.let { android.text.format.Formatter.formatShortFileSize(context, it) },
        ).joinToString(" · ")
    }
    com.ambient.tv.ui.files.FilesBrowserRow(
        title = fileTitle ?: caption ?: item.title,
        icon = if (photo) androidx.compose.material.icons.Icons.Filled.Image
            else androidx.compose.material.icons.Icons.Filled.AudioFile,
        onOpen = onClick,
        focusModifier = Modifier.browseFocusTarget(item.ratingKey)
            .onFocusChanged { if (it.isFocused) onFocused() },
        detail = detail,
        meta = meta,
        leading = if (photo && item.thumbUrl != null) ({
            com.ambient.tv.ui.common.ArtworkImage(item.thumbUrl, item.title,
                Modifier.size(width = 64.dp, height = 40.dp)
                    .clip(RoundedCornerShape(6.dp)), androidx.compose.ui.layout.ContentScale.Crop)
        }) else null,
        trailing = {},
    )
}

@Composable
private fun MonogramListItem(
    item: MediaItem,
    rowsPerScreen: Int,
    detailed: Boolean,
    onClick: () -> Unit,
    onFocused: () -> Unit,
) {
    var focused by remember(item.ratingKey) { mutableStateOf(false) }
    val shape = RoundedCornerShape(10.dp)
    val rowScale = (7f / rowsPerScreen.coerceIn(4, 10)).coerceIn(.72f, 1.35f)
    val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
    val info = remember(item, locale) {
        monogramCardMeta(
            item,
            dateLabel = { com.ambient.tv.ui.common.relativePublishedLabel(it) },
            durationLabel = { com.ambient.tv.ui.common.formatDuration(it) },
        )
    }
    Surface(
        onClick = onClick,
        colors = transparentSurfaceColors(),
        scale = noSurfaceScale(),
        shape = ClickableSurfaceDefaults.shape(shape),
        modifier = Modifier.fillMaxWidth().browseFocusTarget(item.ratingKey)
            .activateOnTvKey(onClick = onClick)
            .mediaFocusMotion(focused, focusedScale = 1.012f)
            .bringFocusedContextIntoView()
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocused()
            },
    ) {
        Row(
            Modifier.fillMaxWidth()
                .animatedFocusSurface(
                focused = focused, shape = shape,
                focusedBackground = MaterialTheme.colorScheme.primary.copy(alpha = .12f),
                unfocusedBackground = Color.Transparent,
                focusedBorder = MaterialTheme.colorScheme.primary,
                unfocusedBorder = Color.White.copy(alpha = .06f),
                borderWidth = 2.dp,
            )
                .padding(10.dp * rowScale),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp * rowScale),
        ) {
            MonogramArtwork(
                item = item,
                style = com.ambient.tv.ui.common.MediaTileStyle.LANDSCAPE,
                modifier = Modifier.width(deviceDp(if (detailed) 190.dp else 128.dp, 104.dp) * rowScale)
                    .aspectRatio(16f / 9f).clip(RoundedCornerShape(7.dp)),
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                MarqueeTitle(item.title, focused = focused,
                    style = MaterialTheme.typography.titleMedium)
                MarqueeTitle(
                    info.ifBlank {
                        if (item.ratingKey.startsWith(TELEGRAM_CHANNEL_ITEM_PREFIX))
                            "Monogram" else ""
                    },
                    focused = focused,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (detailed) item.summary?.takeIf(String::isNotBlank)?.let { caption ->
                    MarqueeTitle(
                        caption,
                        focused = focused,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

private const val MONOGRAM_PAGE_ERROR_KEY = "monogram-page-error"

/** Retry for a failed next page, placed after the last item instead of below the list. */
@Composable
private fun MonogramPageRetry(onRetry: () -> Unit) {
    Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
        TvActionButton(text = stringResource(R.string.action_reload), onClick = onRetry)
    }
}
