@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.ambient.tv.ui.youtube

import com.ambient.tv.ui.theme.AccentMotionScope
import com.ambient.tv.ui.theme.screenGutter
import com.ambient.tv.ui.theme.animatedFocusSurface
import com.ambient.tv.ui.common.browseCardSurface
import com.ambient.tv.ui.theme.LocalUiTokens
import com.ambient.tv.ui.mobile.DeviceActionRow
import com.ambient.tv.ui.mobile.LocalHandheldUi

import com.ambient.tv.ui.mobile.deviceVideoGridCells
import com.ambient.tv.ui.mobile.deviceDensityGridCells

import com.ambient.tv.ui.mobile.deviceDp
import com.ambient.tv.ui.mobile.deviceHeroHeight
import com.ambient.tv.ui.common.youtubeCinematicTileWidth

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.focusProperties
import com.ambient.tv.ui.common.pageContentUp
import com.ambient.tv.ui.common.browseFocusTarget
import com.ambient.tv.ui.common.RegisterBrowseFocusSections
import com.ambient.tv.ui.common.RegisterBrowseFocusRows
import com.ambient.tv.ui.common.BrowseFocusRow
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import com.ambient.tv.ui.common.TvLazyColumn as LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import com.ambient.tv.ui.common.TvLazyVerticalGrid as LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ChildCare
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Newspaper
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SmartDisplay
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.filled.Subscriptions
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.ambient.tv.ui.common.skeletonPulseAlpha
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.tv.material3.*
import com.ambient.tv.R
import com.ambient.tv.data.local.MediaSelectionPreferences
import com.ambient.tv.ui.common.*
import com.ambient.tv.ui.performance.LocalPerformanceProfile
import com.ambient.tv.ui.navigation.ReportSidebarContentReady
import com.ambient.tv.youtube.YouTubeItem
import com.ambient.tv.youtube.YouTubeRow
import com.ambient.tv.util.runBestEffort
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.MutableStateFlow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle

@Composable fun YouTubeScreen(
    onVideoClick:(String, Long?)->Unit,
    initialFeedKey:String?=null,
    /** Feed root: focus sidebar like Files instead of popping to Home. */
    onBack:(()->Unit)?=null,
    /** Chip selection updates the nav route so the sidebar stays in sync. */
    onSelectFeed:((YouTubeFeed)->Unit)?=null,
    viewModel:YouTubeViewModel=hiltViewModel(),
) {
    val storedState = viewModel.uiState.collectAsCurrentState()
    val pendingReturn = viewModel.pendingPlaybackReturn.collectAsCurrentState()
    val preview = viewModel.preparePlaybackReturn(storedState, pendingReturn, pendingReturn?.revision)
    val entryReturn = rememberPlaybackReturnOnEntry(pendingReturn.takeIf { preview != null }) { it.revision }
    val playbackVisitRevision = rememberPlaybackReturnVisitToken(entryReturn?.revision)
    val preparedReturn = preview.takeIf { entryReturn != null }
    // The player already knows the last item and any continuation pages. Use that immutable
    // visit before constructing a Lazy state; entry later commits exactly the same revision.
    val state = preparedReturn?.let {
        storedState.copy(rows = it.rows, loading = false, error = null, returnFocusRevision = it.revision)
    } ?: storedState
    val selectFeed = onSelectFeed ?: viewModel::selectFeed
    val filterFocusState = rememberFilterFocusState(initialFeedKey, state.feed, state.channel?.channelId)
    com.ambient.tv.ui.common.RefreshOnEnterAndReconnect(setOf("youtube")) {
        viewModel.enter(initialFeedKey, entryReturn?.revision)
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    // A menu/chip re-selection need not create a destination or resume its lifecycle.
    // Observe explicit requests only while this screen is actually on top.
    LaunchedEffect(viewModel, lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            YouTubeHomeSelection.requests.collect(viewModel::onHomeSelected)
        }
    }
    // Sidebar/chip category selections reach this screen while it is on top: the view model
    // switches the feed in place (header, focus tree and model survive; see YouTubeFeedSelection).
    if (state.channel == null) {
        com.ambient.tv.ui.common.InPlaceSectionHost(YouTubeFeedSelection, state.feed.key, viewModel::selectFeedKey)
    }
    // The paging callbacks and screen share one immutable order, including local watch-state filters.
    val visibleRows = viewModel.displayedContent(state).rows
    val populatedRows = remember(visibleRows) { visibleRows.filter { it.items.isNotEmpty() } }
    // Removing/filtering a row must not replace a sectioned layout with a different flat tree.
    // Once this visit has sections, keep their stable row identities through later snapshots.
    var retainedSections by rememberSaveable(state.feed, state.channel?.channelId, state.query) { mutableStateOf(false) }
    val browseSectioned = retainedSections || (state.query.isBlank() && state.feed == YouTubeFeed.HOME &&
        state.channel == null) || populatedRows.hasSubsections()
    SideEffect { if (browseSectioned) retainedSections = true }
    // A prepared return already has usable content. Its exact focus handoff has its own gate;
    // reporting it as loading would prevent the shell from ever entering the prepared target.
    ReportSidebarContentReady(!state.loading)
    BrowseFocusHoldEntry(state.loading)
    var showViewOptions by remember { mutableStateOf(false) }
    var viewOptionsOpened by remember { mutableStateOf(false) }
    var showSearch by remember { mutableStateOf(false) }
    var searchOpened by remember { mutableStateOf(false) }
    val viewOptionsFocusRequester=remember { FocusRequester() }
    val searchActionFocusRequester=remember { FocusRequester() }
    val searchFieldFocusRequester=remember { FocusRequester() }
    val searchCloseFocusRequester=remember { FocusRequester() }
    val contentItemFocusRequester=remember { FocusRequester() }
    val viewportContinuation = remember(viewModel) {
        { rowId: String?, index: Int, grid: Boolean -> viewModel.onViewportNearEnd(rowId, index, grid) }
    }
    val flatFocusRow = "youtube-cinematic".takeIf { !browseSectioned && state.viewMode == YouTubeViewMode.CINEMATIC }
    val focusRows = remember(populatedRows, browseSectioned, flatFocusRow) {
        if (browseSectioned) populatedRows.map { row -> row.id to row.items.map { it.videoId } }
        else listOf(flatFocusRow to populatedRows.flatMap { it.items }.map { it.videoId }.distinct())
    }
    val startupFocus = rememberBrowseStartupFocusGate(
        "youtube:${state.feed.key}:${state.channel?.channelId.orEmpty()}",
        explicitReturn = preparedReturn != null,
    )
    val followFirst = startupFocus.followsFirst(preparedReturn != null)
    val focusMemory = remember(state.feed, state.channel?.channelId, state.query, state.filter,
        state.sort, state.sortDescending, state.viewMode, state.returnFocusRevision) { ContentRefreshFocusMemory() }
    val contentFocusTarget = remember(focusMemory, focusRows, preparedReturn?.target, followFirst) {
        focusMemory.resolve(
            savedItemId = preparedReturn?.target?.itemId ?: if (followFirst) null else viewModel.focusedVideoId(state.feed),
            savedRowId = if (browseSectioned) preparedReturn?.target?.rowId ?: if (followFirst) null else viewModel.focusedRowId(state.feed)
                else flatFocusRow,
            rows = focusRows,
        )
    }
    com.ambient.tv.ui.common.BrowseFocusContentIdentity(listOf(state.feed, state.channel?.channelId,
        state.query, state.filter, state.sort, state.sortDescending, state.viewMode, state.returnFocusRevision),
        restoreInitialTarget = true)
    com.ambient.tv.ui.common.BrowseFocusInitialTarget(contentFocusTarget.itemId, contentFocusTarget.rowId)
    BrowseFocusRefreshRecovery(focusRows)
    // A cached feed is provisional until genuine navigation. When the network prepends new
    // videos or an entire row, focus their new first tile instead of the old cached tile.
    BrowseStartupFollowFirst(
        gate = startupFocus,
        target = focusRows.firstOrNull { it.second.isNotEmpty() }?.let { (row, items) ->
            BrowseFocusKey(row, items.first(), true)
        },
        explicitReturn = preparedReturn != null,
        enabled = !state.loading && !showViewOptions && filterFocusState.allowContentAutoFocus,
    )
    val playbackReturn = rememberBrowsePlaybackReturn(
        token = playbackVisitRevision,
        target = contentFocusTarget.itemId?.let { BrowseFocusKey(contentFocusTarget.rowId, it, true) },
        enabled = !state.loading && !showViewOptions && populatedRows.isNotEmpty(),
    )
    // The search row is also shown for a restored query; Back closes it before leaving the page.
    val searchVisible = showSearch || state.query.isNotBlank()
    BackHandler(enabled=searchVisible&&!showViewOptions) {
        viewModel.onQueryChanged("")
        showSearch=false
    }
    if (onBack != null) {
        BackHandler(enabled = !showViewOptions && !searchVisible) { viewOptionsOpened = false; onBack() }
    }
    var initialContentFocusPending by remember(initialFeedKey, state.returnFocusRevision) { mutableStateOf(true) }
    var handledSignInId by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(state.completedSignInId) {
        if (state.completedSignInId <= handledSignInId) return@LaunchedEffect
        handledSignInId = state.completedSignInId
        initialContentFocusPending = true
        if (initialFeedKey != null) {
            selectFeed(YouTubeFeed.HOME)
        }
    }
    val sharedInitialFocus = com.ambient.tv.ui.common.LocalBrowseFocusReturnState.current != null
    val destinationActive = isActiveNavigationDestination()
    LaunchedEffect(state.loading, visibleRows, state.feed, initialFeedKey, initialContentFocusPending,
        contentFocusTarget, filterFocusState.allowContentAutoFocus, showViewOptions, destinationActive,
        startupFocus.claimed) {
        if (!destinationActive || sharedInitialFocus || startupFocus.claimed) return@LaunchedEffect
        val requestedFeedIsReady = initialFeedKey == null || state.feed.key == initialFeedKey
        if (filterFocusState.allowContentAutoFocus && !showViewOptions && initialContentFocusPending && requestedFeedIsReady && !state.loading && visibleRows.any { it.items.isNotEmpty() }) {
            withFrameNanos { }
            repeat(12) {
                if (!initialContentFocusPending || startupFocus.claimed || !filterFocusState.allowContentAutoFocus) return@LaunchedEffect
                if (runCatching { contentItemFocusRequester.requestFocus() }.getOrDefault(false)) {
                    initialContentFocusPending = false
                    return@LaunchedEffect
                }
                withFrameNanos { }
            }
        }
    }
    LaunchedEffect(showViewOptions,viewOptionsOpened) {
        if(!showViewOptions&&viewOptionsOpened) {
            androidx.compose.runtime.withFrameNanos { }
            runBestEffort { viewOptionsFocusRequester.requestFocus() }
        }
    }
    LaunchedEffect(showSearch) {
        if(showSearch) {
            delay(80)
            runBestEffort { searchFieldFocusRequester.requestFocus() }
        } else if(searchOpened) {
            delay(120)
            runBestEffort { searchActionFocusRequester.requestFocus() }
        }
    }
    LaunchedEffect(state.rows) { ScreensaverArtworkRegistry.offerAll(state.rows.flatMap { it.items }.take(24).map { it.imageUrl }) }
    val focusChain = com.ambient.tv.ui.common.rememberPageFocusChain()
    val filterFocus = remember { FocusRequester() }
    val searchStageFocus = remember { FocusRequester() }
    val filterModel = youtubeFilterModel(state, viewModel)
    val filterBarShown = com.ambient.tv.ui.common.LocalFilterBarSetting.current.shown
    CompositionLocalProvider(LocalFilterFocusState provides filterFocusState) {
    Box(Modifier.fillMaxSize().cancelBrowseRefreshRecoveryOnInput()
        .claimBrowseStartupFocusOnInput(startupFocus)) { Column(Modifier.fillMaxSize().focusProperties { onEnter = { if (showViewOptions) cancelFocusChange() } }.focusGroup()) {
        Header(
            focusChain = focusChain,
            state,
            viewModel,
            onSelectFeed={ feed ->
                // A category-chip selection is navigation, not permission to grab content focus.
                initialContentFocusPending = false
                selectFeed(feed)
            },
            showSearch=searchVisible,
            viewOptionsModifier=Modifier.focusRequester(viewOptionsFocusRequester),
            searchActionModifier=Modifier.focusRequester(searchActionFocusRequester),
            searchFieldModifier=Modifier.focusRequester(searchFieldFocusRequester).onFocusChanged {
                if (it.hasFocus) filterFocusState.keepControls()
            }.onPreviewKeyEvent { event ->
                val target=when(event.key) {
                    Key.DirectionUp->focusChain.contentUp
                    Key.DirectionDown-> if (filterBarShown) filterFocus else contentItemFocusRequester
                    Key.DirectionRight->searchCloseFocusRequester
                    else->null
                }
                if(target==null) false else {
                    if(event.type==KeyEventType.KeyDown) runBestEffort { target.requestFocus() }
                    true
                }
            },
            searchCloseModifier=Modifier.focusRequester(searchCloseFocusRequester),
            searchStageFocus=searchStageFocus,
            onOpenSearch={
                filterFocusState.keepControls()
                searchOpened=true
                showSearch=true
            },
            onCloseSearch={
                viewModel.onQueryChanged("")
                showSearch=false
            },
            onOpenViewOptions={
                filterFocusState.keepControls()
                viewOptionsOpened=true
                showViewOptions=true
            },
            onReload={
                filterFocusState.keepControls()
                viewModel.reload()
            },
            filterModel = filterModel.takeIf { filterBarShown },
            filterFocus = filterFocus,
            filterUp = if (searchVisible) searchFieldFocusRequester else focusChain.contentUp,
        )
        // Up from the feed: active filters, then the search field, then the feed chips, then the header actions.
        Box(
            Modifier
                .fillMaxSize()
                .handheldSwipeTabs(
                    tabs = state.visibleFeeds,
                    selected = state.feed,
                    onSelect = selectFeed,
                    enabled = state.channel == null &&
                        !showViewOptions &&
                        !searchVisible &&
                        state.signInCode == null,
                )
                .pageContentUp(focusChain) {
                    when {
                        filterBarShown -> filterFocus
                        searchVisible -> searchFieldFocusRequester
                        else -> focusChain.contentUp
                    }
                }
                // Loaded rows ease in over their placeholders (same condition as the Loading branch).
                .skeletonReveal(loading = state.available &&
                    (state.loading || (state.refreshing && visibleRows.none { it.items.isNotEmpty() })))
                .focusGroup(),
        ) {
            when {
                !state.available -> Message(state.error?.takeIf(String::isNotBlank) ?: stringResource(R.string.youtube_engine_missing), error = true)
                state.loading || (state.refreshing && visibleRows.none { it.items.isNotEmpty() }) ->
                    Loading(state.viewMode, state.gridColumns, state.listRows,
                        sectioned = (state.query.isBlank() && state.feed == YouTubeFeed.HOME && state.channel == null) ||
                            populatedRows.hasSubsections())
                state.accountAttention != null && visibleRows.none { it.items.isNotEmpty() } ->
                    com.ambient.tv.ui.common.BrowseStatusPanel(
                        title = stringResource(if (state.accountAttention == YouTubeAccountAttention.LOGIN_REQUIRED)
                            R.string.youtube_auth_required_title else R.string.youtube_auth_check_title),
                        body = stringResource(if (state.accountAttention == YouTubeAccountAttention.LOGIN_REQUIRED)
                            R.string.youtube_auth_required_body else R.string.youtube_auth_check_body),
                        kind = com.ambient.tv.ui.common.BrowseStatusKind.ERROR,
                        actionLabel = stringResource(if (state.signedIn) R.string.youtube_auth_reconnect else R.string.action_sign_in),
                        onAction = if (state.signedIn) viewModel::reconnectAccount else viewModel::requestSignIn,
                        secondaryActionLabel = stringResource(R.string.action_reload),
                        onSecondaryAction = viewModel::reload,
                    )
                state.error != null -> Message(state.error.ifBlank { stringResource(R.string.error_generic) }, error = true)
                visibleRows.none { it.items.isNotEmpty() } -> if (filterModel.activeCount > 0) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        com.ambient.tv.ui.common.BrowseStatusPanel(
                            title = stringResource(R.string.youtube_no_filter_matches),
                            actionLabel = stringResource(R.string.library_filter_reset),
                            onAction = {
                                filterFocusState.keepControls()
                                if (!filterBarShown) {
                                    viewOptionsOpened = true
                                    showViewOptions = true
                                }
                                viewModel.selectFilter(YouTubeFilter.ALL)
                                filterFocusState.restoreFilter(if (filterBarShown) FilterFocusSurface.BAR else FilterFocusSurface.PANEL)
                            },
                        )
                    }
                } else Message(com.ambient.tv.ui.common.systemString(com.ambient.tv.ui.common.MediaSystem.YOUTUBE, R.string.youtube_empty))
                else -> SoftViewChange(state.viewMode, Modifier.fillMaxSize().then(playbackReturn.modifier)) {
                    // A retained destination can still hold the old saved Lazy state. A new
                    // playback return or feed change gets new states with their correct initial indices.
                    key(state.feed, state.returnFocusRevision) {
                    CompositionLocalProvider(LocalYouTubeViewportContinuation provides viewportContinuation) {
                    Content(
                        rows = visibleRows,
                        // A feed is sectioned from its FIRST partial emission, not only once
                        // a second row happens to arrive and replaces the whole grid.
                        keepSections = browseSectioned,
                        mode = state.viewMode,
                        gridColumns = state.gridColumns,
                        listRows = state.listRows,
                        click = { videoId -> onVideoClick(videoId, viewModel.playbackToken(videoId, sectioned = browseSectioned)) },
                        initialFocusRequester = contentItemFocusRequester,
                        focusTarget = contentFocusTarget,
                        onItemFocused = { rowId, videoId ->
                            val requestedReturnItem = videoId == contentFocusTarget.itemId &&
                                (!browseSectioned || rowId == contentFocusTarget.rowId)
                            if (!playbackReturn.pending || requestedReturnItem) {
                                initialContentFocusPending = false
                                filterFocusState.enterContent()
                                viewModel.onItemFocused(state.feed, rowId, videoId)
                            }
                        },
                        loadingRows = state.loadingRows,
                    )
                    }
                    }
                }
            }
        }
    }
        if (showViewOptions) com.ambient.tv.ui.common.RightPanelOverlay(onOutsideTap = { showViewOptions = false }) {
        Box(Modifier.align(Alignment.TopEnd)) {
            YouTubeViewOptionsPanel(
                state = state,
                filterModel = filterModel,
                onSelectView = viewModel::selectViewMode,
                onSetGridColumns = viewModel::setGridColumns,
                onSetListRows = viewModel::setListRows,
                onSetMediaSelection = viewModel::setMediaSelectionBehavior,
                onClose = { showViewOptions=false },
            )
        }
        }
    }
    }
    val signInCode = state.signInCode
    var dismissedSignInQr by remember { mutableStateOf<String?>(null) }
    if (signInCode != null && dismissedSignInQr != signInCode) {
        YouTubeSignInPrompt(signInCode, onDismiss = { dismissedSignInQr = signInCode })
    }
}

private fun youtubeRowId(index: Int, row: YouTubeRow): String = row.id

@Composable private fun Header(
    focusChain:com.ambient.tv.ui.common.PageFocusChain,
    state:YouTubeUiState,
    vm:YouTubeViewModel,
    onSelectFeed:(YouTubeFeed)->Unit,
    showSearch:Boolean,
    viewOptionsModifier:Modifier,
    searchActionModifier:Modifier,
    searchFieldModifier:Modifier,
    searchCloseModifier:Modifier,
    searchStageFocus:FocusRequester,
    onOpenSearch:()->Unit,
    onCloseSearch:()->Unit,
    onOpenViewOptions:()->Unit,
    onReload:()->Unit,
    filterModel: com.ambient.tv.ui.common.FilterBarModel?,
    filterFocus: FocusRequester,
    filterUp: FocusRequester,
) = Column(Modifier.fillMaxWidth().padding(screenGutter(), com.ambient.tv.ui.common.pageHeaderTop(24.dp), screenGutter(), 10.dp), verticalArrangement=Arrangement.spacedBy(10.dp)) {
    val channel = state.channel
    PageHeader(focusChain=focusChain, actions={
        if (channel == null) YouTubeAccountButton(state, vm::requestSignIn, vm::signOut)
        else if (state.signedIn) channel.subscribed?.let { subscribed ->
            TvChip(stringResource(if (subscribed) R.string.youtube_subscribed else R.string.youtube_subscribe), subscribed,
                icon=Icons.Filled.Subscriptions, iconOnly=true, onClick=vm::toggleSubscription)
        }
        TvChip(stringResource(R.string.action_search),modifier=searchActionModifier,icon=Icons.Filled.Search,iconOnly=true,onClick=onOpenSearch)
        TvChip(stringResource(R.string.action_reload), icon=Icons.Filled.Refresh, iconOnly=true,
            loading=state.loading || state.refreshing, enabled=state.available && !state.authBusy, onClick=onReload)
        ViewOptionsChip(if (filterModel == null && youtubeVideoFiltersAvailable(state.rows) && state.filter != YouTubeFilter.ALL) 1 else 0, onOpenViewOptions, viewOptionsModifier)
    }) {
        if (channel == null) com.ambient.tv.ui.common.SystemPageTitle(com.ambient.tv.ui.common.MediaSystem.YOUTUBE)
        else YouTubeChannelTitle(channel)
    }
    state.refreshError?.let { Text(it.ifBlank { stringResource(R.string.error_generic) }, color=MaterialTheme.colorScheme.error, maxLines=2, overflow=TextOverflow.Ellipsis) }
    if (state.accountAttention != null && state.rows.any { it.items.isNotEmpty() }) {
        DeviceActionRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(if (state.accountAttention == YouTubeAccountAttention.LOGIN_REQUIRED)
                    R.string.youtube_auth_required_title else R.string.youtube_auth_check_title),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
            TvActionButton(
                text = stringResource(if (state.signedIn) R.string.youtube_auth_reconnect else R.string.action_sign_in),
                onClick = if (state.signedIn) vm::reconnectAccount else vm::requestSignIn,
            )
            TvActionButton(stringResource(R.string.action_reload), onClick = vm::reload)
        }
    }
    if (channel == null) com.ambient.tv.ui.common.PageChipRow(
        focusChain,
        selectedIndex = state.visibleFeeds.indexOf(state.feed),
    ) { items(state.visibleFeeds, key={it.key}) { feed ->
        val selected = state.feed==feed && state.query.isBlank()
        TvChip(feedLabel(feed), selected, modifier=if (state.feed==feed) Modifier.focusRequester(focusChain.selectedChip) else Modifier, icon=feedIcon(feed)) { onSelectFeed(feed) }
    } }
    if (showSearch) {
        DeviceActionRow(Modifier.fillMaxWidth().pageFocusStage(focusChain, PageFocusLevel.SEARCH_LOWER, searchStageFocus),horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=Alignment.CenterVertically) {
            TvTextField(state.query,vm::onQueryChanged,
                if (channel != null) stringResource(R.string.youtube_channel_search)
                else com.ambient.tv.ui.common.systemString(com.ambient.tv.ui.common.MediaSystem.YOUTUBE, R.string.youtube_search),
                searchFieldModifier.weight(1f))
            PlayerIconButton(Icons.Filled.Close,stringResource(R.string.action_close),onCloseSearch,modifier=searchCloseModifier)
        }
    }
    state.signInCode?.let { code -> DeviceActionRow(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha=.5f), RoundedCornerShape(10.dp)).padding(16.dp), horizontalArrangement=Arrangement.spacedBy(12.dp)) { Text(stringResource(R.string.youtube_activate)); Text(code, color=MaterialTheme.colorScheme.primary); TvActionButton(stringResource(R.string.youtube_refresh), onClick=onReload, loading=state.loading || state.refreshing); if (com.ambient.tv.ui.mobile.LocalHandheldUi.current) YouTubeSignInBrowserActions(code) } }
    if (filterModel != null) com.ambient.tv.ui.common.FilterBar(filterModel, focusRequester = filterFocus, up = filterUp, focusChain = focusChain)
}

@Composable private fun youtubeFilterModel(state: YouTubeUiState, vm: YouTubeViewModel): com.ambient.tv.ui.common.FilterBarModel {
    val videoFiltersAvailable = youtubeVideoFiltersAvailable(state.rows)
    val effectiveSort = youtubeEffectiveSort(state.rows, state.sort)
    return com.ambient.tv.ui.common.FilterBarModel(
        groups = if (videoFiltersAvailable) listOf(com.ambient.tv.ui.common.PanelOptionGroup("filter", stringResource(R.string.library_filter),
            YouTubeFilter.entries.map { com.ambient.tv.ui.common.PanelOption(it.name, filterLabel(it)) }, state.filter.name)) else emptyList(),
        onSelect = { _, key -> vm.selectFilter(YouTubeFilter.valueOf(key)) },
        sorts = youtubeAvailableSorts(state.rows).map { com.ambient.tv.ui.common.PanelOption(it.name, sortLabel(it)) },
        selectedSort = effectiveSort.name, onSort = { vm.selectSort(YouTubeSort.valueOf(it)) },
        sortOrders = youtubeSortOrders(effectiveSort),
        selectedSortOrder = if (state.sortDescending) "DESCENDING" else "ASCENDING",
        onSortOrder = { vm.selectSortDescending(it == "DESCENDING") },
        onReset = if (videoFiltersAvailable) ({ vm.selectFilter(YouTubeFilter.ALL) }) else null,
    )
}

/** Channel page title: round avatar and channel name in place of the system title. */
@Composable
private fun YouTubeChannelTitle(channel: com.ambient.tv.youtube.YouTubeChannelInfo) = Row(
    horizontalArrangement = Arrangement.spacedBy(14.dp),
    verticalAlignment = Alignment.CenterVertically,
) {
    channel.avatarUrl?.let { ArtworkImage(it, channel.title.orEmpty(), Modifier.size(deviceDp(48.dp, 36.dp)).clip(CircleShape), ContentScale.Crop) }
    Text(
        channel.title ?: stringResource(R.string.youtube_channel_open),
        style = MaterialTheme.typography.headlineMedium,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/**
 * 16:9 artwork of a tile. Channel avatars are square: they stay whole, round and centered on the
 * tile. Label the provider's new-content hint explicitly so it cannot look like online presence.
 */
@Composable
private fun YouTubeItemArtwork(
    item: YouTubeItem,
    modifier: Modifier,
    staggerUncached: Boolean = true,
    prioritizeUncached: Boolean = false,
) {
    if (!item.isChannel) {
        // A DeArrow frame that cannot be generated falls back to YouTube's own thumbnail.
        val original = com.ambient.tv.youtube.youtubeThumbnailUrl(item.videoId)
        ArtworkImage(
            item.imageUrl, item.title, modifier, ContentScale.Crop,
            fallbackModels = if (item.imageUrl != original) listOf(original) else emptyList(),
            staggerUncached = staggerUncached,
            prioritizeUncached = prioritizeUncached,
        )
        return
    }
    Box(modifier.background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .4f)), contentAlignment = Alignment.Center) {
        ArtworkImage(
            item.imageUrl, item.title,
            Modifier.fillMaxHeight(.82f).aspectRatio(1f).clip(CircleShape),
            ContentScale.Crop,
            staggerUncached = staggerUncached,
            prioritizeUncached = prioritizeUncached,
        )
        if (item.hasNewContent) {
            MetaBadge(
                text = stringResource(R.string.youtube_channel_new_content),
                emphasized = true,
                modifier = Modifier.align(Alignment.TopEnd).padding(7.dp),
            )
        }
    }
}

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable private fun YouTubeViewOptionsPanel(
    state: YouTubeUiState,
    filterModel: com.ambient.tv.ui.common.FilterBarModel,
    onSelectView: (YouTubeViewMode) -> Unit,
    onSetGridColumns: (Int) -> Unit,
    onSetListRows: (Int) -> Unit,
    onSetMediaSelection: (String) -> Unit,
    onClose: () -> Unit,
) {
    com.ambient.tv.ui.common.ViewOptionsPanel(
        views = YouTubeViewMode.entries.map { com.ambient.tv.ui.common.ViewOption(it.name, modeLabel(it), com.ambient.tv.ui.common.ViewPreview.valueOf(it.name)) },
        selectedView = state.viewMode.name, onView = { onSelectView(YouTubeViewMode.valueOf(it)) },
        gridColumns = state.gridColumns, listRows = state.listRows,
        gridDensityProfile = com.ambient.tv.ui.common.GridDensityProfile.SMARTTUBE,
        onGridColumns = onSetGridColumns, onListRows = onSetListRows, onClose = onClose,
        showDensity = state.viewMode != YouTubeViewMode.CINEMATIC,
        sorts = filterModel.sorts, selectedSort = filterModel.selectedSort, onSort = filterModel.onSort,
        sortOrders = filterModel.sortOrders, selectedSortOrder = filterModel.selectedSortOrder, onSortOrder = filterModel.onSortOrder,
        filterGroups = filterModel.groups, onFilterGroup = filterModel.onSelect,
        filtersActive = filterModel.activeCount > 0, onResetFilters = filterModel.onReset,
        extraContent = {
            RightPanelDivider()
            RightPanelSectionTitle(
                stringResource(R.string.youtube_media_selection_title),
                stringResource(R.string.youtube_media_selection_hint),
            )
            listOf(
                MediaSelectionPreferences.PLAY,
                MediaSelectionPreferences.DETAILS,
                MediaSelectionPreferences.ASK,
            ).forEach { behavior ->
                RightPanelChoice(
                    text = stringResource(when (behavior) {
                        MediaSelectionPreferences.DETAILS -> R.string.settings_media_selection_details
                        MediaSelectionPreferences.ASK -> R.string.settings_media_selection_ask
                        else -> R.string.settings_media_selection_play
                    }),
                    selected = state.mediaSelectionBehaviorKey == behavior,
                    onClick = { onSetMediaSelection(behavior) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
    )
}

@Composable
private fun Content(
    rows: List<YouTubeRow>,
    keepSections: Boolean,
    mode: YouTubeViewMode,
    gridColumns: Int,
    listRows: Int,
    click: (String) -> Unit,
    initialFocusRequester: FocusRequester,
    focusTarget: ContentFocusTarget,
    onItemFocused: (String?, String) -> Unit,
    loadingRows: Set<String> = emptySet(),
) {
    val populatedRows = remember(rows) { rows.filter { it.items.isNotEmpty() } }
    if (keepSections || populatedRows.hasSubsections()) {
        SectionedYouTubeContent(populatedRows, mode, gridColumns, listRows, click, initialFocusRequester, focusTarget, onItemFocused, loadingRows)
        return
    }

    val videos = remember(populatedRows) { populatedRows.flatMap { it.items }.distinctBy { it.videoId } }
    val sourceKeys = remember(populatedRows) { youtubeFlatViewportItemKeys(populatedRows) }
    CompositionLocalProvider(LocalYouTubeFlatViewportKeys provides sourceKeys) {
    when (mode) {
        YouTubeViewMode.LANDSCAPE -> LandscapeGrid(videos, gridColumns, click, initialFocusRequester, focusTarget, onItemFocused)
        YouTubeViewMode.LIST -> ListMode(videos, listRows, click, false, initialFocusRequester, focusTarget, onItemFocused)
        YouTubeViewMode.INFO_LIST -> ListMode(videos, listRows, click, true, initialFocusRequester, focusTarget, onItemFocused)
        YouTubeViewMode.WALL -> {
            val targetIndex = remember(videos, focusTarget.itemId) {
                videos.indexOfFirst { it.videoId == focusTarget.itemId }.coerceAtLeast(0)
            }
            val itemKeys = remember(videos) { videos.map { it.videoId } }
            val gridState = com.ambient.tv.ui.common.rememberBrowseGridState(initialFirstVisibleItemIndex = targetIndex,
                itemKeys = itemKeys)
            KeepYouTubeLeadingInsertVisible(gridState, itemKeys)
            ObserveYouTubeGridViewport(null, gridState)
            val deArrow = rememberYouTubeDeArrow()
            com.ambient.tv.ui.common.ArtworkAheadScope(gridState, modelAt = { youtubeCardArtwork(videos.getOrNull(it), deArrow) }) {
            LazyVerticalGrid(
                deviceVideoGridCells((gridColumns + 2).coerceIn(6, 14)),
                Modifier.fillMaxSize(),
                state = gridState,
                contentPadding = PaddingValues(screenGutter(), 10.dp, screenGutter(), 36.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                gridItemsIndexed(videos, key = { _, it -> it.videoId }) { _, item ->
                    Card(
                        item, click, youtubeItemMotionModifier().fillMaxWidth(), false,
                        focusRequester = if (item.videoId == focusTarget.itemId) initialFocusRequester else null,
                        onFocused = { onItemFocused(null, item.videoId) },
                    )
                }
            }
            }
        }
        YouTubeViewMode.CINEMATIC -> Cinematic(videos, click, initialFocusRequester, focusTarget, onItemFocused)
    }
    }
}

/** The feed's section structure is independent of the chosen item presentation. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun SectionedYouTubeContent(
    rows: List<YouTubeRow>,
    mode: YouTubeViewMode,
    gridColumns: Int,
    listRows: Int,
    click: (String) -> Unit,
    initialFocusRequester: FocusRequester,
    focusTarget: ContentFocusTarget,
    onItemFocused: (String?, String) -> Unit,
    loadingRows: Set<String>,
) {
    when (mode) {
        YouTubeViewMode.LANDSCAPE -> {
            val rowKeys = remember(rows) { rows.mapIndexed { index, row -> youtubeRowId(index, row) } }
            val listState = com.ambient.tv.ui.common.rememberBrowseRowColumnState(
                initialFirstVisibleItemIndex = rowKeys.indexOf(focusTarget.rowId).coerceAtLeast(0),
            )
            KeepYouTubeLeadingInsertVisible(listState, rowKeys) { rowKeys.indexOf(it.row) }
            RegisterBrowseFocusRows(listState, remember(rows) {
                rows.map { row -> row.id to row.items.map { it.videoId } }
            })
            val rowFocus = rememberRowColumnFocus()
            val rowCentering = rememberRowCenteringState(listState)
            val centeringGate = remember(listState) { RowFocusCenteringGate() }
            // A row's focus can change independently of D-pad navigation (search/header,
            // playback return and offscreen focus). Do not compose the entire feed on entry.
            val focusedRowEvents = remember(listState) { MutableStateFlow<String?>(null) }
            val pendingDpadRow = remember(listState) { mutableStateOf<String?>(null) }
            val initialRowFocus = remember(listState) { mutableStateOf(true) }
            LaunchedEffect(listState, rowKeys) {
                focusedRowEvents.collectLatest { key ->
                    if (key == null) return@collectLatest
                    val pending = pendingDpadRow.value
                    if (pending != null && key != pending) return@collectLatest
                    val index = rowKeys.indexOf(key)
                    if (index < 0) return@collectLatest
                    val alreadyCentered = centeringGate.consume(key)
                    if (pending == key) {
                        pendingDpadRow.value = null
                        // Focus arrives while the D-pad glide is still running; it centers the row.
                        if (listState.isScrollInProgress) {
                            initialRowFocus.value = false
                            return@collectLatest
                        }
                    }
                    if (initialRowFocus.value) {
                        initialRowFocus.value = false
                        // The initial/returned viewport was parked before the first focus.
                        if (listState.layoutInfo.visibleItemsInfo.any { it.index == index }) return@collectLatest
                    }
                    if (!alreadyCentered) rowCentering.centerItem(index)
                }
            }
            val glideRows = !LocalPerformanceProfile.current.reducedEffects
            val verticalScrollSpec = if (LocalHandheldUi.current) LocalBringIntoViewSpec.current else ExplicitRowScrollSpec
            // The row below (or above) enters with its pictures: one extra card covers a partly visible one.
            val rowsDeArrow = rememberYouTubeDeArrow()
            val cardsPerRow = smartTubeVisibleLandscapeColumns(gridColumns) + 1
            com.ambient.tv.ui.common.ArtworkAheadRows(listState, rowModels = { index ->
                rows.getOrNull(index)?.items?.take(cardsPerRow)?.map { youtubeRowEntryArtwork(it, rowsDeArrow) }
                    ?.let { com.ambient.tv.ui.common.AheadRowModels(Unit, it) }
            }) {
            CompositionLocalProvider(LocalBringIntoViewSpec provides verticalScrollSpec) {
                LazyColumn(
                    allowUpExit = true,
                    modifier = Modifier.fillMaxSize().rowColumnFocusWrapRight(rowFocus).rowColumnFocusNavigation(
                        rowFocus,
                        scrollToTop = {
                            centeringGate.beginMove()
                            pendingDpadRow.value = rowKeys.firstOrNull()
                            listState.glideToItem(glideRows, 0)
                        },
                        scrollToBottom = {
                            centeringGate.beginMove()
                            pendingDpadRow.value = rowKeys.lastOrNull()
                            listState.glideToItem(glideRows, rows.lastIndex)
                        },
                        scrollToRow = { rowKey ->
                            val index = rowKeys.indexOf(rowKey)
                            if (index >= 0) {
                                centeringGate.beginMove()
                                pendingDpadRow.value = rowKey as? String
                                rowCentering.centerItem(index)
                                centeringGate.markCentered(rowKey)
                            }
                        },
                        focusBeforeScroll = true,
                    ) { rowKeys },
                    state = listState,
                    contentPadding = PaddingValues(bottom = 36.dp),
                ) {
                    itemsIndexed(rows, key = { _, row -> "youtube-section:${row.id}" },
                        contentType = { _, _ -> "youtube-section-row" }) { index, row ->
                        val rowId = youtubeRowId(index, row)
                        Box(youtubeItemMotionModifier()) {
                            RowMode(row, rowId, gridColumns, click, initialFocusRequester, focusTarget,
                                onItemFocused = { focusedRow, videoId ->
                                    if (focusedRow != null) focusedRowEvents.value = focusedRow
                                    onItemFocused(focusedRow, videoId)
                                },
                                loadingMore = rowId in loadingRows,
                                rowFocus = rowFocus)
                        }
                    }
                }
            }
            }
        }
        YouTubeViewMode.LIST -> SectionedYouTubeList(rows, listRows, click, detailed = false, initialFocusRequester, focusTarget, onItemFocused)
        YouTubeViewMode.INFO_LIST -> SectionedYouTubeList(rows, listRows, click, detailed = true, initialFocusRequester, focusTarget, onItemFocused)
        YouTubeViewMode.WALL -> SectionedYouTubeWall(rows, gridColumns, click, initialFocusRequester, focusTarget, onItemFocused)
        YouTubeViewMode.CINEMATIC -> SectionedYouTubeCinematic(rows, click, initialFocusRequester, focusTarget, onItemFocused, loadingRows)
    }
}

private fun List<YouTubeRow>.hasSubsections(): Boolean =
    hasMultipleNamedContentSections(map { it.title to it.items.size })

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun RowMode(
    row: YouTubeRow,
    rowId: String,
    gridColumns: Int,
    click: (String) -> Unit,
    initialFocusRequester: FocusRequester,
    focusTarget: ContentFocusTarget,
    onItemFocused: (String?, String) -> Unit,
    loadingMore: Boolean,
    rowFocus: RowColumnFocus,
) = BrowseFocusRow(rowId) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
    ContentSectionHeader(title = row.title)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val horizontalPadding = screenGutter()
        val spacing = 16.dp
        // Sectioned rows use the same effective density as the flat landscape grid.
        val visibleColumns = smartTubeVisibleLandscapeColumns(gridColumns)
        val cardWidth = ((maxWidth - horizontalPadding * 2 - spacing * (visibleColumns - 1)) /
            visibleColumns).coerceAtLeast(if (LocalHandheldUi.current) 104.dp else 160.dp)
        val rowState = rememberBrowseRowState(
            initialFirstVisibleItemIndex = remember(rowId, row.items, focusTarget) {
                if (rowId == focusTarget.rowId)
                    row.items.indexOfFirst { it.videoId == focusTarget.itemId }.coerceAtLeast(0) else 0
            },
        )
        val itemKeys = remember(row.items) { row.items.map { it.videoId } }
        KeepYouTubeLeadingInsertVisible(rowState, itemKeys)
        RegisterRowColumnFocus(rowFocus, rowId, rowState, itemKeys)
        ObserveYouTubeListViewport(rowId, rowState)
        CompositionLocalProvider(LocalBringIntoViewSpec provides TvBringIntoViewSpec) {
        val deArrow = rememberYouTubeDeArrow()
        val (aheadFocus, aheadActive) = com.ambient.tv.ui.common.rememberRowAheadActive(rowState)
        com.ambient.tv.ui.common.ArtworkAheadScope(rowState, aheadActive, modelAt = { youtubeCardArtwork(row.items.getOrNull(it), deArrow) }) {
        LazyRow(
            state = rowState,
            modifier = aheadFocus,
            contentPadding = PaddingValues(horizontal = horizontalPadding),
            horizontalArrangement = Arrangement.spacedBy(spacing),
        ) {
            itemsIndexed(row.items, key = { _, it -> it.videoId }) { _, item ->
                Card(
                    item, { tapped -> onItemFocused(rowId, tapped); click(tapped) },
                    youtubeItemMotionModifier().width(cardWidth).rowColumnFocusTarget(rowFocus, rowId, item.videoId), true,
                    focusRequester = if (rowId == focusTarget.rowId && item.videoId == focusTarget.itemId) initialFocusRequester else null,
                    onFocused = { onItemFocused(rowId, item.videoId) },
                )
            }
            if (loadingMore) rowEndPlaceholders(rowId, Modifier.width(cardWidth), showText = true)
        }
        }
        }
    }
    }
}

@Composable
private fun LandscapeGrid(
    items: List<YouTubeItem>,
    gridColumns: Int,
    click: (String) -> Unit,
    initialFocusRequester: FocusRequester,
    focusTarget: ContentFocusTarget,
    onItemFocused: (String?, String) -> Unit,
) {
    val itemKeys = remember(items) { items.map { it.videoId } }
    val gridState = com.ambient.tv.ui.common.rememberBrowseGridState(
        initialFirstVisibleItemIndex = remember(items, focusTarget.itemId) {
            items.indexOfFirst { it.videoId == focusTarget.itemId }.coerceAtLeast(0)
        },
        itemKeys = itemKeys,
    )
    KeepYouTubeLeadingInsertVisible(gridState, itemKeys)
    ObserveYouTubeGridViewport(null, gridState)
    val deArrow = rememberYouTubeDeArrow()
    com.ambient.tv.ui.common.ArtworkAheadScope(gridState, modelAt = { youtubeCardArtwork(items.getOrNull(it), deArrow) }) {
    LazyVerticalGrid(
    columns = deviceDensityGridCells(landscapeGridColumns(gridColumns), 260.dp, 4),
    modifier = Modifier.fillMaxSize(),
    state = gridState,
    contentPadding = PaddingValues(screenGutter(), 10.dp, screenGutter(), 36.dp),
    horizontalArrangement = Arrangement.spacedBy(16.dp),
    verticalArrangement = Arrangement.spacedBy(16.dp),
) {
    gridItemsIndexed(items, key = { _, it -> it.videoId }) { _, item ->
        Card(
            item, click, youtubeItemMotionModifier().fillMaxWidth(), true,
            focusRequester = if (item.videoId == focusTarget.itemId) initialFocusRequester else null,
            onFocused = { onItemFocused(null, item.videoId) },
        )
    }
    }
    }
}

@Composable
private fun ListMode(
    items: List<YouTubeItem>,
    listRows: Int,
    click: (String) -> Unit,
    detailed: Boolean,
    initialFocusRequester: FocusRequester,
    focusTarget: ContentFocusTarget,
    onItemFocused: (String?, String) -> Unit,
) {
    val rowScale = (7f / listRows.coerceIn(4, 10)).coerceIn(.72f, 1.35f)
    val itemKeys = remember(items) { items.map { it.videoId } }
    val listState = com.ambient.tv.ui.common.rememberBrowseListState(
        initialFirstVisibleItemIndex = remember(items, focusTarget.itemId) {
            items.indexOfFirst { it.videoId == focusTarget.itemId }.coerceAtLeast(0)
        },
        itemKeys = itemKeys,
    )
    KeepYouTubeLeadingInsertVisible(listState, itemKeys)
    ObserveYouTubeListViewport(null, listState)
    val deArrow = rememberYouTubeDeArrow()
    com.ambient.tv.ui.common.ArtworkAheadScope(listState, modelAt = { youtubeCardArtwork(items.getOrNull(it), deArrow) }) {
    LazyColumn(
        allowUpExit = true,
        modifier = Modifier.fillMaxSize(),
        state = listState,
        contentPadding = PaddingValues(screenGutter(), 10.dp, screenGutter(), 36.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp * rowScale),
    ) {
        itemsIndexed(items, key = { _, it -> it.videoId }) { _, item ->
            Box(youtubeItemMotionModifier()) {
            YouTubeListItem(
                item, rowScale, click, detailed,
                if (item.videoId == focusTarget.itemId) initialFocusRequester else null,
                onFocused = { onItemFocused(null, item.videoId) },
            )
            }
        }
    }
    }
}

@Composable
private fun SectionedYouTubeList(
    rows: List<YouTubeRow>,
    listRows: Int,
    click: (String) -> Unit,
    detailed: Boolean,
    initialFocusRequester: FocusRequester,
    focusTarget: ContentFocusTarget,
    onItemFocused: (String?, String) -> Unit,
) {
    val rowScale = (7f / listRows.coerceIn(4, 10)).coerceIn(.72f, 1.35f)
    val targetListIndex = remember(rows, focusTarget) { youtubeSectionFocusIndex(rows, focusTarget) }
    val listState = com.ambient.tv.ui.common.rememberBrowseListState(initialFirstVisibleItemIndex = targetListIndex)
    val motionKeys = remember(rows) { youtubeSectionMotionKeys(rows, "youtube-list") }
    KeepYouTubeLeadingInsertVisible(listState, motionKeys) { motionKeys.indexOf("youtube-list:${it.row}:${it.item}") }
    RegisterBrowseFocusSections(listState, remember(rows) { rows.map { row -> row.id to row.items.map { it.videoId } } })
    ObserveYouTubeListViewport(null, listState, remember(rows) { youtubeViewportItemKeys(rows, "youtube-list") })
    val deArrow = rememberYouTubeDeArrow()
    val lazyItems = remember(rows) { youtubeSectionedLazyItems(rows) }
    com.ambient.tv.ui.common.ArtworkAheadScope(listState, modelAt = { youtubeCardArtwork(lazyItems.getOrNull(it), deArrow) }) {
    LazyColumn(
        allowUpExit = true,
        modifier = Modifier.fillMaxSize(),
        state = listState,
        contentPadding = PaddingValues(screenGutter(), 10.dp, screenGutter(), 36.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp * rowScale),
    ) {
        rows.forEachIndexed { sectionIndex, row ->
            item(key = "youtube-list-header:${row.id}") {
                ContentSectionHeader(
                    title = row.title,
                    modifier = youtubeItemMotionModifier().padding(top = if (sectionIndex == 0) 0.dp else 12.dp),
                    startPadding = 0.dp,
                    bottomPadding = 2.dp,
                )
            }
            itemsIndexed(row.items, key = { itemIndex, item -> "youtube-list:${row.id}:${item.videoId}" }) { itemIndex, item ->
                val rowId = youtubeRowId(sectionIndex, row)
                Box(youtubeItemMotionModifier()) {
                BrowseFocusRow(rowId) {
                YouTubeListItem(
                    rawItem = item,
                    rowScale = rowScale,
                    click = { tapped -> onItemFocused(rowId, tapped); click(tapped) },
                    detailed = detailed,
                    focusRequester = if (rowId == focusTarget.rowId && item.videoId == focusTarget.itemId) initialFocusRequester else null,
                    onFocused = { onItemFocused(rowId, item.videoId) },
                )
                }
                }
            }
        }
    }
    }
}

@Composable
private fun YouTubeListItem(
    rawItem: YouTubeItem,
    rowScale: Float,
    click: (String) -> Unit,
    detailed: Boolean,
    focusRequester: FocusRequester?,
    onFocused: () -> Unit,
) {
    val item = rememberDeArrowItem(rawItem)
    LaunchedEffect(rawItem.videoId, rawItem.percentWatched) {
        if (!rawItem.isChannel && !rawItem.isLive && !rawItem.isUpcoming)
            com.ambient.tv.youtube.YouTubeLocalProgress.observeCached(rawItem.videoId, rawItem.percentWatched)
    }
    var focused by remember(item.videoId) { mutableStateOf(false) }
    YouTubeLocalPreparation(rawItem.videoId, focused && !rawItem.isChannel && !rawItem.isUpcoming, rawItem.isLive)
    val shape = com.ambient.tv.ui.common.BrowseCardShape
    Surface(
        onClick = { click(item.videoId) },
        colors = transparentSurfaceColors(),
        scale = noSurfaceScale(),
        shape = ClickableSurfaceDefaults.shape(shape),
        modifier = Modifier
            .fillMaxWidth()
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .browseFocusTarget(item.videoId)
            .mediaFocusMotion(focused, focusedScale = 1.012f)
            .activateOnTvKey { click(item.videoId) }
            .bringFocusedContextIntoView()
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocused()
            },
    ) {
        AccentMotionScope(active = focused) {
            Row(
                Modifier
                    .animatedFocusSurface(
                        focused = focused, shape = shape,
                        focusedBackground = MaterialTheme.colorScheme.primary.copy(alpha = .12f),
                        unfocusedBackground = Color.Transparent,
                        focusedBorder = MaterialTheme.colorScheme.primary,
                        unfocusedBorder = Color.White.copy(alpha = .04f),
                        borderWidth = LocalUiTokens.current.focusBorder,
                    )
                    .padding(10.dp * rowScale),
                horizontalArrangement = Arrangement.spacedBy(14.dp * rowScale),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.width(deviceDp(if (detailed) 190.dp else 128.dp, 104.dp) * rowScale)
                    .aspectRatio(16f / 9f).clip(RoundedCornerShape(7.dp))) {
                    YouTubeItemArtwork(
                        item,
                        Modifier.fillMaxSize(),
                        staggerUncached = true,
                        prioritizeUncached = focused,
                    )
                    YouTubeWatchProgress(item)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    com.ambient.tv.companion.PlaybackBadge(com.ambient.tv.companion.playbackIndicator(com.ambient.tv.companion.CompanionMedia("youtube", item.videoId)))
                    MarqueeTitle(item.title, focused = focused, style = MaterialTheme.typography.titleMedium)
                    listOfNotNull(metaChannel(item), metaDetails(item)).forEach { line ->
                        MarqueeTitle(
                            line,
                            focused = focused,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionedYouTubeWall(
    rows: List<YouTubeRow>,
    gridColumns: Int,
    click: (String) -> Unit,
    initialFocusRequester: FocusRequester,
    focusTarget: ContentFocusTarget,
    onItemFocused: (String?, String) -> Unit,
) {
    val targetGridIndex = remember(rows, focusTarget) { youtubeSectionFocusIndex(rows, focusTarget) }
    val gridState = com.ambient.tv.ui.common.rememberBrowseGridState(initialFirstVisibleItemIndex = targetGridIndex)
    val motionKeys = remember(rows) { youtubeSectionMotionKeys(rows, "youtube-wall") }
    KeepYouTubeLeadingInsertVisible(gridState, motionKeys) { motionKeys.indexOf("youtube-wall:${it.row}:${it.item}") }
    RegisterBrowseFocusSections(gridState, remember(rows) { rows.map { row -> row.id to row.items.map { it.videoId } } })
    ObserveYouTubeGridViewport(null, gridState, remember(rows) { youtubeViewportItemKeys(rows, "youtube-wall") })
    val deArrow = rememberYouTubeDeArrow()
    val lazyItems = remember(rows) { youtubeSectionedLazyItems(rows) }
    com.ambient.tv.ui.common.ArtworkAheadScope(gridState, modelAt = { youtubeCardArtwork(lazyItems.getOrNull(it), deArrow) }) {
    LazyVerticalGrid(
        columns = deviceVideoGridCells((gridColumns + 2).coerceIn(6, 14)),
        modifier = Modifier.fillMaxSize(),
        state = gridState,
        contentPadding = PaddingValues(screenGutter(), 10.dp, screenGutter(), 36.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        rows.forEachIndexed { sectionIndex, row ->
            item(
                key = "youtube-wall-header:${row.id}",
                span = { GridItemSpan(maxLineSpan) },
            ) {
                ContentSectionHeader(
                    title = row.title,
                    modifier = youtubeItemMotionModifier().padding(top = if (sectionIndex == 0) 0.dp else 14.dp),
                    startPadding = 0.dp,
                    bottomPadding = 4.dp,
                )
            }
            gridItemsIndexed(row.items, key = { itemIndex, item -> "youtube-wall:${row.id}:${item.videoId}" }) { itemIndex, item ->
                val rowId = youtubeRowId(sectionIndex, row)
                BrowseFocusRow(rowId) {
                Card(
                    item,
                    { tapped -> onItemFocused(rowId, tapped); click(tapped) },
                    youtubeItemMotionModifier().fillMaxWidth(),
                    false,
                    focusRequester = if (rowId == focusTarget.rowId && item.videoId == focusTarget.itemId) initialFocusRequester else null,
                    onFocused = { onItemFocused(rowId, item.videoId) },
                )
                }
            }
        }
    }
    }
}

@Composable
private fun Cinematic(
    items: List<YouTubeItem>,
    click: (String) -> Unit,
    initialFocusRequester: FocusRequester,
    focusTarget: ContentFocusTarget,
    onItemFocused: (String?, String) -> Unit,
) {
    if (items.isEmpty()) return
    val hero = rememberYouTubeCinematicHero(items, focusTarget.itemId)
    YouTubeBackdropAhead(items, hero)
    val rowFocus = rememberRowColumnFocus()
    val itemKeys = remember(items) { items.map { it.videoId } }
    val rowState = com.ambient.tv.ui.common.rememberBrowseListState(
        initialFirstVisibleItemIndex = remember(items, focusTarget.itemId) {
            items.indexOfFirst { it.videoId == focusTarget.itemId }.coerceAtLeast(0)
        },
        itemKeys = itemKeys,
    )
    RegisterRowColumnFocus(rowFocus, "youtube-cinematic", rowState, itemKeys)
    KeepYouTubeLeadingInsertVisible(rowState, itemKeys)
    ObserveYouTubeListViewport(null, rowState)
    BoxWithConstraints(Modifier.fillMaxSize().rowColumnFocusWrapRight(rowFocus)) {
        val tileWidth = youtubeCinematicTileWidth((maxHeight - 30.dp).coerceAtLeast(0.dp), landscapeCardWidth())
        if (!com.ambient.tv.ui.common.LocalHomeBackgroundVisible.current && com.ambient.tv.ui.common.LocalFocusArtworkBackdrop.current) {
            YouTubeCinematicBackdrop(hero)
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, MaterialTheme.colorScheme.background.copy(alpha = .96f)))))
        }
        Column(Modifier.fillMaxSize().padding(top = 30.dp), verticalArrangement = Arrangement.SpaceBetween) {
            YouTubeCinematicMetadata(hero, MaterialTheme.typography.displaySmall,
                Modifier.padding(horizontal = screenGutter()).fillMaxWidth(.62f))
            val deArrow = rememberYouTubeDeArrow()
            com.ambient.tv.ui.common.ArtworkAheadScope(rowState, modelAt = { youtubeCardArtwork(items.getOrNull(it), deArrow) }) {
            LazyRow(
                state = rowState,
                modifier = Modifier.containRowFocusExit(),
                contentPadding = PaddingValues(horizontal = screenGutter(), vertical = 18.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                itemsIndexed(items, key = { _, it -> it.videoId }) { _, item ->
                    Card(
                        item, click, youtubeItemMotionModifier().width(tileWidth)
                            .rowColumnFocusTarget(rowFocus, "youtube-cinematic", item.videoId), false,
                        focusRequester = if (item.videoId == focusTarget.itemId) initialFocusRequester else null,
                        onFocused = {
                            hero.value = item
                            onItemFocused(null, item.videoId)
                        },
                    )
                }
            }
            }
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun SectionedYouTubeCinematic(
    rows: List<YouTubeRow>,
    click: (String) -> Unit,
    initialFocusRequester: FocusRequester,
    focusTarget: ContentFocusTarget,
    onItemFocused: (String?, String) -> Unit,
    loadingRows: Set<String>,
) {
    val rowKeys = remember(rows) { rows.mapIndexed { index, row -> youtubeRowId(index, row) } }
    val listState = com.ambient.tv.ui.common.rememberBrowseListState(
        initialFirstVisibleItemIndex = rowKeys.indexOf(focusTarget.rowId).coerceAtLeast(0),
    )
    KeepYouTubeLeadingInsertVisible(listState, rowKeys) { rowKeys.indexOf(it.row) }
    RegisterBrowseFocusRows(listState, remember(rows) { rows.map { row -> row.id to row.items.map { it.videoId } } })
    val rowFocus = rememberRowColumnFocus()
    val handheld = LocalHandheldUi.current
    val reducedEffects = LocalPerformanceProfile.current.reducedEffects
    val centeringGate = remember(listState) { RowFocusCenteringGate() }
    val focusedRowEvents = remember(listState) { MutableStateFlow<String?>(null) }
    val pendingDpadRow = remember(listState) { mutableStateOf<String?>(null) }
    val initialRowFocus = remember(listState) { mutableStateOf(true) }
    LaunchedEffect(listState, rowKeys, handheld) {
        focusedRowEvents.collectLatest { key ->
            if (key == null || handheld) return@collectLatest
            val pending = pendingDpadRow.value
            if (pending != null && key != pending) return@collectLatest
            val index = rowKeys.indexOf(key)
            if (index < 0) return@collectLatest
            val alreadyCentered = centeringGate.consume(key)
            if (pending == key) {
                pendingDpadRow.value = null
                // Focus arrives while the D-pad glide is still running; it centers the row.
                if (listState.isScrollInProgress) {
                    initialRowFocus.value = false
                    return@collectLatest
                }
            }
            if (initialRowFocus.value) {
                initialRowFocus.value = false
                if (listState.layoutInfo.visibleItemsInfo.any { it.index == index }) return@collectLatest
            }
            if (!alreadyCentered) listState.animateTvScrollToItem(index)
        }
    }
    val verticalScrollSpec = if (handheld) LocalBringIntoViewSpec.current else ExplicitRowScrollSpec
    CompositionLocalProvider(LocalBringIntoViewSpec provides verticalScrollSpec) {
        LazyColumn(
            allowUpExit = true,
            modifier = Modifier.fillMaxSize().rowColumnFocusWrapRight(rowFocus).rowColumnFocusNavigation(
                rowFocus,
                scrollToTop = {
                    centeringGate.beginMove()
                    pendingDpadRow.value = rowKeys.firstOrNull()
                    listState.glideToItem(!reducedEffects, 0)
                },
                scrollToBottom = {
                    centeringGate.beginMove()
                    pendingDpadRow.value = rowKeys.lastOrNull()
                    listState.glideToItem(!reducedEffects, rows.lastIndex)
                },
                scrollToRow = { rowKey ->
                    val index = rowKeys.indexOf(rowKey)
                    if (index >= 0) {
                        centeringGate.beginMove()
                        pendingDpadRow.value = rowKey as? String
                        if (reducedEffects) listState.scrollToItem(index) else listState.animateTvScrollToItem(index)
                        centeringGate.markCentered(rowKey)
                    }
                },
                focusBeforeScroll = true,
            ) { rowKeys },
            state = listState,
            contentPadding = PaddingValues(bottom = 36.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            itemsIndexed(rows, key = { _, row -> "youtube-cinematic:${row.id}" },
                contentType = { _, _ -> "youtube-cinematic-row" }) { sectionIndex, row ->
                Box(youtubeItemMotionModifier().then(if (handheld) Modifier else Modifier.fillParentMaxHeight())) {
                    YouTubeCinematicSection(
                        row = row,
                        click = click,
                        rowId = youtubeRowId(sectionIndex, row),
                        initialFocusRequester = initialFocusRequester,
                        focusTarget = focusTarget,
                        onItemFocused = { focusedRow, videoId ->
                            if (focusedRow != null) focusedRowEvents.value = focusedRow
                            onItemFocused(focusedRow, videoId)
                        },
                        loadingMore = youtubeRowId(sectionIndex, row) in loadingRows,
                        rowFocus = rowFocus,
                    )
                }
            }
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun YouTubeCinematicSection(
    row: YouTubeRow,
    click: (String) -> Unit,
    rowId: String,
    initialFocusRequester: FocusRequester,
    focusTarget: ContentFocusTarget,
    onItemFocused: (String?, String) -> Unit,
    loadingMore: Boolean,
    rowFocus: RowColumnFocus,
) {
    if (row.items.isEmpty()) return
    val hero = rememberYouTubeCinematicHero(row.items, focusTarget.itemId.takeIf { focusTarget.rowId == rowId })
    YouTubeBackdropAhead(row.items, hero)
    val handheld = LocalHandheldUi.current
    BrowseFocusRow(rowId) {
    Column(Modifier.fillMaxWidth().then(if (handheld) Modifier else Modifier.fillMaxHeight())) {
        ContentSectionHeader(title = row.title)
        BoxWithConstraints(Modifier.fillMaxWidth().then(
            if (handheld) Modifier.height(deviceHeroHeight(500.dp, 390.dp)) else Modifier.weight(1f)
        )) {
            val tileWidth = youtubeCinematicTileWidth(maxHeight, landscapeCardWidth())
            val placeholderModifier = Modifier.width(tileWidth)
            if (com.ambient.tv.ui.common.LocalFocusArtworkBackdrop.current) YouTubeCinematicBackdrop(hero)
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, MaterialTheme.colorScheme.background.copy(alpha = .96f)))))
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.SpaceBetween) {
                YouTubeCinematicMetadata(hero, MaterialTheme.typography.headlineMedium,
                    Modifier.padding(horizontal = screenGutter(), vertical = 18.dp).fillMaxWidth(.72f))
                val rowState = rememberBrowseRowState(
                    initialFirstVisibleItemIndex = remember(rowId, row.items, focusTarget) {
                        if (rowId == focusTarget.rowId)
                            row.items.indexOfFirst { it.videoId == focusTarget.itemId }.coerceAtLeast(0) else 0
                    },
                )
                val itemKeys = remember(row.items) { row.items.map { it.videoId } }
                KeepYouTubeLeadingInsertVisible(rowState, itemKeys)
                RegisterRowColumnFocus(rowFocus, rowId, rowState, itemKeys)
                ObserveYouTubeListViewport(rowId, rowState)
                CompositionLocalProvider(LocalBringIntoViewSpec provides TvBringIntoViewSpec) {
                val deArrow = rememberYouTubeDeArrow()
                val (aheadFocus, aheadActive) = com.ambient.tv.ui.common.rememberRowAheadActive(rowState)
                com.ambient.tv.ui.common.ArtworkAheadScope(rowState, aheadActive, modelAt = { youtubeCardArtwork(row.items.getOrNull(it), deArrow) }) {
                LazyRow(
                    state = rowState,
                    modifier = aheadFocus,
                    contentPadding = PaddingValues(horizontal = screenGutter(), vertical = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    itemsIndexed(row.items, key = { _, it -> it.videoId }) { _, item ->
                        Card(
                            item,
                            { tapped -> onItemFocused(rowId, tapped); click(tapped) },
                            youtubeItemMotionModifier().width(tileWidth).rowColumnFocusTarget(rowFocus, rowId, item.videoId),
                            false,
                            focusRequester = if (rowId == focusTarget.rowId && item.videoId == focusTarget.itemId) initialFocusRequester else null,
                            onFocused = {
                                hero.value = item
                                onItemFocused(rowId, item.videoId)
                            },
                        )
                    }
                    if (loadingMore) rowEndPlaceholders(rowId, placeholderModifier, showText = false)
                }
                }
                }
            }
        }
    }
    }
}

/** Inserting a different card must not replace the selected cinematic artwork with item zero. */
@Composable
private fun rememberYouTubeCinematicHero(items: List<YouTubeItem>, initialId: String?): MutableState<YouTubeItem> {
    val hero = remember { mutableStateOf(items.firstOrNull { it.videoId == initialId } ?: items.first()) }
    SideEffect {
        hero.value = items.firstOrNull { it.videoId == hero.value.videoId }
            ?: items.firstOrNull { it.videoId == initialId } ?: items.first()
    }
    return hero
}

/** The next hero's backdrop ahead of the move (BackdropAheadEffect); reads the hero state here only. */
@Composable
private fun YouTubeBackdropAhead(items: List<YouTubeItem>, hero: State<YouTubeItem>) {
    val index by remember(items, hero) { derivedStateOf { items.indexOfFirst { it.videoId == hero.value.videoId } } }
    com.ambient.tv.ui.common.BackdropAheadEffect(index) { items.getOrNull(it)?.let { item -> item.backgroundUrl ?: item.imageUrl } }
}

/** Read live hero state only in the small consumers, keeping list setup out of focus changes. */
@Composable
private fun YouTubeCinematicBackdrop(hero: State<YouTubeItem>) {
    val item = hero.value
    CrossfadeBackdropImage(item.backgroundUrl ?: item.imageUrl, item.title,
        Modifier.fillMaxSize().alpha(.45f), ContentScale.Crop, focusCrop = true)
}

@Composable
private fun YouTubeCinematicMetadata(hero: State<YouTubeItem>, titleStyle: androidx.compose.ui.text.TextStyle,
    modifier: Modifier = Modifier) {
    val item = hero.value
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(rememberDeArrowItem(item).title, style = titleStyle, maxLines = 2)
        Text(meta(item), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private fun youtubeSectionFocusIndex(rows: List<YouTubeRow>, focusTarget: ContentFocusTarget): Int {
    val rowIndex = rows.indexOfFirst { it.id == focusTarget.rowId }.coerceAtLeast(0)
    val itemIndex = rows.getOrNull(rowIndex)?.items
        ?.indexOfFirst { it.videoId == focusTarget.itemId }?.coerceAtLeast(0) ?: 0
    return rows.take(rowIndex).sumOf { it.items.size + 1 } + 1 + itemIndex
}

/** Number of static-sized, unfocusable cards shown after a row while its next page loads. */
internal const val YOUTUBE_ROW_END_PLACEHOLDERS = 2

/** Stable keys that never collide with videoId keys, so appending replaces them in one step. */
internal fun youtubeRowEndPlaceholderKey(rowId: String, index: Int) = "youtube-row-more:$rowId:$index"

private fun androidx.compose.foundation.lazy.LazyListScope.rowEndPlaceholders(rowId: String, modifier: Modifier, showText: Boolean) {
    items(YOUTUBE_ROW_END_PLACEHOLDERS, key = { youtubeRowEndPlaceholderKey(rowId, it) }) {
        RowEndPlaceholder(modifier, showText)
    }
}

/** Card-shaped placeholder on the shared damped pulse (read at draw time); Sparsam stays static. */
@Composable
private fun RowEndPlaceholder(modifier: Modifier, showText: Boolean) {
    val pulse = if (com.ambient.tv.ui.performance.LocalPerformanceProfile.current.reducedEffects) null
        else com.ambient.tv.ui.common.rememberSharedPulse(com.ambient.tv.ui.common.SharedArtworkPulse)
    val fill = MaterialTheme.colorScheme.surfaceVariant
    Column(
        modifier
            .background(MaterialTheme.colorScheme.surface.copy(alpha = .58f), RoundedCornerShape(10.dp))
            .padding(if (showText) 8.dp else 3.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).skeletonPulseAlpha(pulse).background(fill, RoundedCornerShape(7.dp)))
        if (showText) {
            Box(Modifier.fillMaxWidth().height(44.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.fillMaxWidth(.8f).height(13.dp).skeletonPulseAlpha(pulse).background(fill, RoundedCornerShape(3.dp)))
            }
            Box(Modifier.fillMaxWidth(.5f).height(10.dp).align(Alignment.CenterHorizontally).skeletonPulseAlpha(pulse).background(fill, RoundedCornerShape(3.dp)))
        }
    }
}

/** Browse tile for other YouTube pages (the detail page's related videos). */
@Composable
internal fun YouTubeItemCard(item: YouTubeItem, onClick: (String) -> Unit, modifier: Modifier) = Card(item, onClick, modifier, true)

@Composable
private fun Card(
    rawItem: YouTubeItem,
    click: (String) -> Unit,
    modifier: Modifier,
    showText: Boolean,
    focusRequester: FocusRequester? = null,
    onFocused: () -> Unit = {},
) {
    val item = rememberDeArrowItem(rawItem)
    LaunchedEffect(rawItem.videoId, rawItem.percentWatched) {
        if (!rawItem.isChannel && !rawItem.isLive && !rawItem.isUpcoming)
            com.ambient.tv.youtube.YouTubeLocalProgress.observeCached(rawItem.videoId, rawItem.percentWatched)
    }
    var focused by remember(item.videoId) { mutableStateOf(false) }
    YouTubeLocalPreparation(rawItem.videoId, focused && !rawItem.isChannel && !rawItem.isUpcoming, rawItem.isLive)
    val shape = com.ambient.tv.ui.common.BrowseCardShape
    Surface(
        onClick = { click(item.videoId) },
        colors = transparentSurfaceColors(),
        scale = noSurfaceScale(),
        shape = ClickableSurfaceDefaults.shape(shape),
        modifier = modifier
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .browseFocusTarget(item.videoId)
            .mediaFocusMotion(focused)
            .activateOnTvKey { click(item.videoId) }
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocused()
            },
    ) {
        AccentMotionScope(active = focused) {
            Column(
                Modifier
                    .browseCardSurface(focused, shape)
                    .padding(if (showText) 8.dp else 3.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(com.ambient.tv.ui.common.BrowseCardArtworkShape)) {
                    YouTubeItemArtwork(
                        item,
                        Modifier.fillMaxSize(),
                        staggerUncached = true,
                        prioritizeUncached = focused,
                    )
                    com.ambient.tv.companion.PlaybackBadge(com.ambient.tv.companion.playbackIndicator(com.ambient.tv.companion.CompanionMedia("youtube", item.videoId)),
                        Modifier.align(Alignment.TopStart).padding(5.dp))
                    YouTubeWatchProgress(item)
                }
                if (showText) {
                    CenteredMarqueeTitle(
                        text = item.title,
                        focused = focused,
                        style = MaterialTheme.typography.titleSmall,
                    )
                    // Channel and duration/date on separate lines instead of one truncated line.
                    listOfNotNull(metaChannel(item), metaDetails(item)).forEach { line ->
                        CenteredMarqueeTitle(
                            text = line,
                            focused = focused,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

/** The same watch state drives rows, grids, filtering, and the player's saved start. */
@Composable
private fun BoxScope.YouTubeWatchProgress(item: YouTubeItem) {
    val watched = youtubeCardProgress(item)
    if (watched >= com.ambient.tv.youtube.YOUTUBE_FINISHED_PERCENT) {
        MetaBadge(
            text = "✓", emphasized = true,
            modifier = Modifier.align(Alignment.TopEnd).padding(7.dp),
        )
    } else if (watched > 0) {
        PlaybackStatusBar(
            progress = watched / 100f,
            modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth(),
        )
    }
}
/** Keeps the first loading frame in the exact selected presentation family. */
internal enum class YouTubeLoadingPresentation { ROWS, GRID, LIST, INFO_LIST, WALL, CINEMATIC }

internal fun youtubeLoadingPresentation(mode: YouTubeViewMode, sectioned: Boolean): YouTubeLoadingPresentation =
    when (mode) {
        YouTubeViewMode.LANDSCAPE -> if (sectioned) YouTubeLoadingPresentation.ROWS else YouTubeLoadingPresentation.GRID
        YouTubeViewMode.LIST -> YouTubeLoadingPresentation.LIST
        YouTubeViewMode.INFO_LIST -> YouTubeLoadingPresentation.INFO_LIST
        YouTubeViewMode.WALL -> YouTubeLoadingPresentation.WALL
        YouTubeViewMode.CINEMATIC -> YouTubeLoadingPresentation.CINEMATIC
    }

@Composable
private fun Loading(mode: YouTubeViewMode, gridColumns: Int, listRows: Int, sectioned: Boolean) {
    // One shared pulse clock, not one recomposition on each loading frame.
    val pulse = com.ambient.tv.ui.common.rememberSkeletonPulseOrNull()
    when (youtubeLoadingPresentation(mode, sectioned)) {
        YouTubeLoadingPresentation.ROWS -> YouTubeLoadingRows(gridColumns, pulse)
        YouTubeLoadingPresentation.GRID -> YouTubeLoadingGrid(gridColumns)
        YouTubeLoadingPresentation.LIST -> YouTubeLoadingList(listRows, false, sectioned, pulse)
        YouTubeLoadingPresentation.INFO_LIST -> YouTubeLoadingList(listRows, true, sectioned, pulse)
        YouTubeLoadingPresentation.WALL -> YouTubeLoadingWall(gridColumns, sectioned, pulse)
        YouTubeLoadingPresentation.CINEMATIC -> YouTubeLoadingCinematic(sectioned, pulse)
    }
}

@Composable
private fun YouTubeLoadingHeading(pulse: State<Float>?) {
    Box(Modifier.width(168.dp).height(18.dp)
        .skeletonPulseAlpha(pulse)
        .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(9.dp)))
}

@Composable
private fun YouTubeLoadingGrid(gridColumns: Int) {
    LazyVerticalGrid(
        columns = deviceDensityGridCells(landscapeGridColumns(gridColumns), 260.dp, 4),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(screenGutter(), 10.dp, screenGutter(), 36.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        userScrollEnabled = false,
    ) {
        items(24) { RowEndPlaceholder(Modifier.fillMaxWidth(), showText = true) }
    }
}

@Composable
private fun YouTubeLoadingList(listRows: Int, detailed: Boolean, sectioned: Boolean, pulse: State<Float>?) {
    val rowScale = (7f / listRows.coerceIn(4, 10)).coerceIn(.72f, 1.35f)
    val fill = MaterialTheme.colorScheme.surfaceVariant
    val shape = RoundedCornerShape(10.dp)
    LazyColumn(
        allowUpExit = true,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(screenGutter(), 10.dp, screenGutter(), 36.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp * rowScale),
        userScrollEnabled = false,
    ) {
        if (sectioned) item("loading-heading") { YouTubeLoadingHeading(pulse) }
        items(14) {
            Row(
                modifier = Modifier.fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = .58f), shape)
                    .border(1.dp, Color.White.copy(alpha = .06f), shape)
                    .padding(10.dp * rowScale),
                horizontalArrangement = Arrangement.spacedBy(14.dp * rowScale),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.width(deviceDp(if (detailed) 190.dp else 128.dp, 104.dp) * rowScale)
                    .aspectRatio(16f / 9f).clip(RoundedCornerShape(7.dp))
                    .skeletonPulseAlpha(pulse).background(fill, RoundedCornerShape(7.dp)))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Box(Modifier.fillMaxWidth(.8f).height(18.dp).skeletonPulseAlpha(pulse).background(fill, shape))
                    Box(Modifier.fillMaxWidth(.5f).height(12.dp).skeletonPulseAlpha(pulse).background(fill, shape))
                    if (detailed) {
                        Box(Modifier.fillMaxWidth(.65f).height(12.dp).skeletonPulseAlpha(pulse).background(fill, shape))
                    }
                }
            }
        }
    }
}

@Composable
private fun YouTubeLoadingWall(gridColumns: Int, sectioned: Boolean, pulse: State<Float>?) {
    LazyVerticalGrid(
        columns = deviceVideoGridCells((gridColumns + 2).coerceIn(6, 14)),
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(screenGutter(), 10.dp, screenGutter(), 36.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        userScrollEnabled = false,
    ) {
        if (sectioned) {
            item(span = { GridItemSpan(maxLineSpan) }) { YouTubeLoadingHeading(pulse) }
        }
        items(48) { RowEndPlaceholder(Modifier.fillMaxWidth(), showText = false) }
    }
}

@Composable
private fun YouTubeLoadingCinematic(sectioned: Boolean, pulse: State<Float>?) {
    if (sectioned) {
        LazyColumn(
            allowUpExit = true,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 36.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
            userScrollEnabled = false,
        ) {
            items(2) {
                Column {
                    Box(Modifier.padding(start = screenGutter(), bottom = 10.dp)) { YouTubeLoadingHeading(pulse) }
                    YouTubeCinematicLoadingSection(pulse, Modifier.fillMaxWidth().height(deviceHeroHeight(500.dp, 390.dp)), false)
                }
            }
        }
    } else {
        YouTubeCinematicLoadingSection(pulse, Modifier.fillMaxSize().padding(top = 30.dp), true)
    }
}

@Composable
private fun YouTubeCinematicLoadingSection(pulse: State<Float>?, modifier: Modifier, flat: Boolean) {
    val fill = MaterialTheme.colorScheme.surfaceVariant
    Column(
        modifier,
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(
            Modifier.padding(horizontal = screenGutter(), vertical = if (flat) 0.dp else 18.dp).fillMaxWidth(.62f),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(Modifier.fillMaxWidth(.85f).height(28.dp).skeletonPulseAlpha(pulse).background(fill, RoundedCornerShape(7.dp)))
            Box(Modifier.fillMaxWidth(.45f).height(14.dp).skeletonPulseAlpha(pulse).background(fill, RoundedCornerShape(7.dp)))
        }
        LazyRow(
            contentPadding = PaddingValues(horizontal = screenGutter(), vertical = if (flat) 18.dp else 14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            userScrollEnabled = false,
        ) {
            items(6) { RowEndPlaceholder(Modifier.width(landscapeCardWidth()), showText = false) }
        }
    }
}

@Composable
private fun YouTubeLoadingRows(gridColumns: Int, pulse: androidx.compose.runtime.State<Float>?) {
    val placeholderColor = MaterialTheme.colorScheme.surfaceVariant
    fun Modifier.placeholder(radius: androidx.compose.ui.unit.Dp) =
        skeletonPulseAlpha(pulse).background(placeholderColor, RoundedCornerShape(radius))
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val horizontalPadding = screenGutter()
        val spacing = 16.dp
        // Sectioned rows use the same effective density as the flat landscape grid.
        val visibleColumns = smartTubeVisibleLandscapeColumns(gridColumns)
        val cardWidth = ((maxWidth - horizontalPadding * 2 - spacing * (visibleColumns - 1)) /
            visibleColumns).coerceAtLeast(if (LocalHandheldUi.current) 104.dp else 160.dp)
        LazyColumn(
            allowUpExit = true,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(top = 8.dp, bottom = 36.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
            userScrollEnabled = false,
        ) {
            items(3) {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.padding(start = screenGutter()).width(168.dp).height(18.dp).placeholder(9.dp))
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = horizontalPadding),
                        horizontalArrangement = Arrangement.spacedBy(spacing),
                        userScrollEnabled = false,
                    ) {
                        items(visibleColumns) {
                            Column(
                                modifier = Modifier
                                    .width(cardWidth)
                                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.58f), RoundedCornerShape(10.dp))
                                    .padding(8.dp),
                                verticalArrangement = Arrangement.spacedBy(7.dp),
                            ) {
                                Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).placeholder(7.dp))
                                Column(Modifier.height(44.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Box(Modifier.fillMaxWidth(0.9f).height(13.dp).placeholder(3.dp))
                                    Box(Modifier.fillMaxWidth(0.65f).height(13.dp).placeholder(3.dp))
                                }
                                Box(Modifier.fillMaxWidth(0.5f).height(10.dp).placeholder(3.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}
/** Effective density shared by SmartTube section rows, flat grids, and their loading skeletons. */
@Composable
private fun smartTubeVisibleLandscapeColumns(gridColumns: Int): Int {
    val configuration = LocalConfiguration.current
    return visibleGridColumns(
        gridColumns, ViewPreview.LANDSCAPE, GridDensityProfile.SMARTTUBE,
        LocalHandheldUi.current, configuration.screenWidthDp, configuration.screenHeightDp,
    )
}

/** Cinematic strips keep a stable card width; regular horizontal rows use the density setting. */
@Composable private fun landscapeCardWidth()=deviceDp(300.dp, 260.dp)
@Composable
private fun Message(text: String, error: Boolean = false) =
    com.ambient.tv.ui.common.BrowseStatusPanel(
        title = text,
        kind = if (error) com.ambient.tv.ui.common.BrowseStatusKind.ERROR
            else com.ambient.tv.ui.common.BrowseStatusKind.EMPTY,
    )
@Composable
private fun meta(i: YouTubeItem) = listOfNotNull(metaChannel(i), metaDetails(i)).joinToString("  ·  ")

/** First meta line of a card: the channel. */
private fun metaChannel(i: YouTubeItem): String? = youtubeCardInfo(i).channel

/** Second meta line: duration or live state, then views and when it was published. */
@Composable
private fun metaDetails(i: YouTubeItem): String? = listOfNotNull(
    when {
        i.isUpcoming -> i.scheduledStartMs?.let { start ->
            stringResource(R.string.youtube_live_start_at,
                java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(start)))
        } ?: stringResource(R.string.youtube_live_planned)
        i.isLive -> stringResource(R.string.youtube_live_badge)
        else -> com.ambient.tv.ui.common.formatDuration(i.durationMs)
    },
    // A known start time already says when; SmartTube's own upcoming text would repeat it.
    *youtubeCardInfo(i).details.takeUnless { i.isUpcoming && i.scheduledStartMs != null }.orEmpty().toTypedArray(),
).joinToString("  ·  ").takeIf(String::isNotBlank)
@Composable private fun modeLabel(m:YouTubeViewMode)=stringResource(when(m){YouTubeViewMode.LANDSCAPE->R.string.library_view_landscape;YouTubeViewMode.LIST->R.string.library_view_list;YouTubeViewMode.INFO_LIST->R.string.library_view_info_list;YouTubeViewMode.WALL->R.string.library_view_wall;YouTubeViewMode.CINEMATIC->R.string.library_view_cinematic})
@Composable private fun sortLabel(sort:YouTubeSort)=com.ambient.tv.ui.common.systemString(com.ambient.tv.ui.common.MediaSystem.YOUTUBE,when(sort){YouTubeSort.DEFAULT->R.string.youtube_sort_default;YouTubeSort.TITLE->R.string.library_sort_title;YouTubeSort.DURATION->R.string.youtube_sort_duration})

@Composable private fun youtubeSortOrders(sort: YouTubeSort): List<com.ambient.tv.ui.common.PanelOption> = when (sort) {
    YouTubeSort.DEFAULT -> emptyList()
    YouTubeSort.TITLE -> com.ambient.tv.ui.common.sortDirectionOptions(stringResource(R.string.library_sort_az), stringResource(R.string.library_sort_za))
    YouTubeSort.DURATION -> com.ambient.tv.ui.common.sortDirectionOptions(stringResource(R.string.library_sort_shortest), stringResource(R.string.library_sort_longest))
}
@Composable private fun filterLabel(filter:YouTubeFilter)=stringResource(when(filter){YouTubeFilter.ALL->R.string.library_filter_all;YouTubeFilter.UNWATCHED->R.string.library_filter_unwatched;YouTubeFilter.IN_PROGRESS->R.string.library_filter_in_progress;YouTubeFilter.LIVE->R.string.youtube_filter_live;YouTubeFilter.SHORTS->R.string.youtube_filter_shorts})
@Composable private fun feedLabel(f:YouTubeFeed)=stringResource(when(f){YouTubeFeed.HOME->R.string.nav_youtube_home;YouTubeFeed.SUBSCRIPTIONS->R.string.nav_youtube_subscriptions;YouTubeFeed.CHANNELS->R.string.nav_youtube_channels;YouTubeFeed.HISTORY->R.string.nav_youtube_history;YouTubeFeed.PLAYLISTS->R.string.nav_youtube_playlists;YouTubeFeed.SHORTS->R.string.nav_youtube_shorts;YouTubeFeed.MUSIC->R.string.nav_youtube_music;YouTubeFeed.NEWS->R.string.nav_youtube_news;YouTubeFeed.GAMING->R.string.nav_youtube_gaming;YouTubeFeed.LIVE->R.string.nav_youtube_live;YouTubeFeed.KIDS->R.string.nav_youtube_kids})
private fun feedIcon(f:YouTubeFeed)=when(f){YouTubeFeed.HOME->Icons.Filled.Home;YouTubeFeed.SUBSCRIPTIONS->Icons.Filled.Subscriptions;YouTubeFeed.CHANNELS->Icons.Filled.AccountCircle;YouTubeFeed.HISTORY->Icons.Filled.History;YouTubeFeed.PLAYLISTS->Icons.AutoMirrored.Filled.PlaylistPlay;YouTubeFeed.SHORTS->Icons.Filled.SmartDisplay;YouTubeFeed.MUSIC->Icons.Filled.MusicNote;YouTubeFeed.NEWS->Icons.Filled.Newspaper;YouTubeFeed.GAMING->Icons.Filled.SportsEsports;YouTubeFeed.LIVE->Icons.Filled.LiveTv;YouTubeFeed.KIDS->Icons.Filled.ChildCare}

/**
 * DeArrow (SmartTube setting): the community title and, when one was chosen, the community
 * thumbnail frame. Original values until the lookup answers or when DeArrow has nothing.
 */
@Composable
internal fun rememberDeArrowItem(item: YouTubeItem): YouTubeItem {
    val context = androidx.compose.ui.platform.LocalContext.current
    val enabled = remember { com.ambient.tv.ui.player.videoImagePreferences(context).youtubeDeArrow }
    if (!enabled || item.isChannel) return item
    val branding by produceState(com.ambient.tv.youtube.DeArrow.cached(item.videoId), item.videoId) {
        value = com.ambient.tv.youtube.DeArrow.branding(item.videoId)
    }
    return deArrowItem(item, branding ?: return item)
}

private fun deArrowItem(item: YouTubeItem, branding: com.ambient.tv.youtube.DeArrowBranding): YouTubeItem =
    item.copy(
        title = branding.title ?: item.title,
        imageUrl = com.ambient.tv.youtube.DeArrow.thumbnailTime(item.videoId, branding, item.durationMs)
            ?.takeUnless { item.isLive || item.isUpcoming }
            ?.let { com.ambient.tv.youtube.DeArrow.thumbnailUrl(item.videoId, it) } ?: item.imageUrl,
    )

/**
 * The artwork a [Card] of [item] shows (ArtworkAheadScope). With DeArrow the lookup runs here as
 * well, so the card also has its community title in its first frame instead of switching it.
 */
private suspend fun youtubeCardArtwork(item: YouTubeItem?, deArrow: Boolean): String? {
    if (item == null) return null
    if (!deArrow || item.isChannel) return item.imageUrl
    val branding = com.ambient.tv.youtube.DeArrow.cached(item.videoId)
        ?: com.ambient.tv.youtube.DeArrow.branding(item.videoId) ?: return item.imageUrl
    return deArrowItem(item, branding).imageUrl
}

/**
 * The artwork a row card shows without a network lookup: DeArrow's cached branding only. A row
 * that is not entered yet must not start DeArrow requests for all its cards.
 */
private fun youtubeRowEntryArtwork(item: YouTubeItem, deArrow: Boolean): String? {
    if (!deArrow || item.isChannel) return item.imageUrl
    val branding = com.ambient.tv.youtube.DeArrow.cached(item.videoId) ?: return item.imageUrl
    return deArrowItem(item, branding).imageUrl
}

@Composable
private fun rememberYouTubeDeArrow(): Boolean {
    val context = androidx.compose.ui.platform.LocalContext.current
    return remember { com.ambient.tv.ui.player.videoImagePreferences(context).youtubeDeArrow }
}

/** Lazy items of a sectioned list/wall: one header (null) before each section's cards. */
private fun youtubeSectionedLazyItems(rows: List<YouTubeRow>): List<YouTubeItem?> =
    rows.flatMap { listOf<YouTubeItem?>(null) + it.items }
