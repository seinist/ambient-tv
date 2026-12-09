package com.ambient.tv.ui.tvheadend

import com.ambient.tv.ui.common.collectAsCurrentState
import com.ambient.tv.ui.common.dialogFooterStart

import com.ambient.tv.livetv.LiveTvArt
import com.ambient.tv.livetv.asGuideThumbnail
import com.ambient.tv.livetv.liveTvChannelRowArt
import com.ambient.tv.livetv.liveTvProgrammeArt
import com.ambient.tv.livetv.liveTvRecordingArt
import com.ambient.tv.livetv.liveTvSeriesArt

import com.ambient.tv.notifications.OperationFeedback
import com.ambient.tv.ui.common.OperationFeedbackScope
import com.ambient.tv.ui.common.OperationFeedbackContent
import com.ambient.tv.ui.common.FeedbackLayout

import androidx.activity.compose.BackHandler
import com.ambient.tv.ui.mobile.LocalHandheldUi
import com.ambient.tv.ui.mobile.DeviceActionRow
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.filled.Info
import com.ambient.tv.ui.mobile.deviceDp

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import com.ambient.tv.ui.common.TvLazyColumn as LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.ConnectedTv
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Tv
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import com.ambient.tv.ui.common.browseFocusTarget
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import com.ambient.tv.R
import com.ambient.tv.tvheadend.domain.TvhAutoRec
import com.ambient.tv.tvheadend.domain.TvhChannel
import com.ambient.tv.tvheadend.domain.TvhDvrEntry
import com.ambient.tv.tvheadend.domain.TvhEpgEvent
import com.ambient.tv.ui.common.AppDialog
import com.ambient.tv.ui.common.ArtworkImage
import com.ambient.tv.ui.common.activateOnTvKey
import com.ambient.tv.ui.common.MarqueeTitle
import com.ambient.tv.ui.common.MetaBadge
import com.ambient.tv.ui.common.PageHeader
import com.ambient.tv.ui.common.pageContentUp
import com.ambient.tv.ui.common.PageBackground
import com.ambient.tv.ui.common.StatePanel
import com.ambient.tv.ui.common.TvActionButton
import com.ambient.tv.ui.common.rememberPendingAction
import com.ambient.tv.ui.common.TvChip
import androidx.compose.foundation.lazy.rememberLazyListState
import com.ambient.tv.ui.common.overlayLazyScrollbar
import com.ambient.tv.ui.common.noSurfaceScale
import com.ambient.tv.ui.common.noSurfaceBorder
import com.ambient.tv.ui.common.transparentSurfaceColors
import com.ambient.tv.ui.common.mediaFocusMotion
import com.ambient.tv.ui.common.handheldSwipeTabs
import com.ambient.tv.ui.navigation.ReportSidebarContentReady
import com.ambient.tv.ui.theme.LocalUiTokens
import com.ambient.tv.ui.theme.animatedFocusBorder
import com.ambient.tv.ui.theme.animatedFocusSurface
import com.ambient.tv.util.localizedDatePattern
import com.ambient.tv.util.runBestEffort
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

private val LocalTvhPlaybackSource = compositionLocalOf { "" }

/** A delete or cancel waiting for its confirmation. */
private sealed interface PendingDelete {
    data class Recording(val entry: TvhDvrEntry) : PendingDelete
    data class Timer(val entry: TvhDvrEntry) : PendingDelete
    data class Series(val entry: TvhAutoRec) : PendingDelete
}

@Composable
private fun livePlaybackIndicator(kind: String, id: String): com.ambient.tv.companion.PlaybackIndicator? {
    val scope = com.ambient.tv.companion.LocalPlaybackBrowseSources.current.live[LocalTvhPlaybackSource.current] ?: return null
    return com.ambient.tv.companion.playbackIndicator(com.ambient.tv.companion.CompanionMedia("live:$kind", id, scope))
}

internal data class TvhFocusTarget(val contentId: String?, val rowId: String? = null)

@Composable
fun TvheadendScreen(
    initialTab: TvheadendTab = TvheadendTab.LIVE,
    onOpenSettings: () -> Unit,
    onBack: (() -> Unit)? = null,
    /** Tab chips update the nav route so the sidebar stays in sync. */
    onSelectTab: ((TvheadendTab) -> Unit)? = null,
    onWatchChannel: (String) -> Unit,
    onPlayRecording: (String) -> Unit,
    viewModel: TvheadendViewModel = hiltViewModel(),
    /** The live source can be TVHeadend, IPTV, Plex, Jellyfin or Emby. */
    onOpenSourceSettings: (String) -> Unit = { onOpenSettings() },
) {
    val state = viewModel.uiState.collectAsCurrentState()
    val navigationReturn = com.ambient.tv.ui.common.rememberNavigationPlaybackReturn()
    // Guide cards observe artwork by title below; avoid invalidating the entire programme grid
    // on each TMDb response. Event/recording dialogs continue using full resolution art.
    val titleArt = if (state.tab == TvheadendTab.GUIDE &&
        state.selectedEvent == null && state.selectedRecording == null
    ) emptyMap() else viewModel.titleArt.collectAsState().value
    val selectTab = onSelectTab ?: viewModel::selectTab
    val swipeTabs = remember(state.capabilities, state.dashboard?.channels, state.tab) {
        buildList {
            add(TvheadendTab.LIVE)
            if (state.capabilities.guide) add(TvheadendTab.GUIDE)
            if (state.capabilities.recordings) add(TvheadendTab.RECORDINGS)
            if (state.capabilities.timers) add(TvheadendTab.TIMERS)
            if (state.source.system == "tvheadend" &&
                (state.tab == TvheadendTab.HBBTV ||
                    state.dashboard?.channels.orEmpty().any { com.ambient.tv.livetv.liveTvHbbtvMenuApps(it).isNotEmpty() }))
                add(TvheadendTab.HBBTV)
        }
    }
    var pendingDelete by remember { mutableStateOf<PendingDelete?>(null) }
    val events = state.dashboard?.events.orEmpty()
    val channels = state.dashboard?.channels.orEmpty()
    val recordingArt: (TvhDvrEntry) -> LiveTvArt? = { liveTvRecordingArt(it, events, channels, titleArt) }
    val seriesArt: (TvhAutoRec) -> LiveTvArt? = { liveTvSeriesArt(it, events, channels, titleArt) }
    val canEditTimers = state.capabilities.editTimers && !state.connectionRequired
    val channelBrowser = state.tab == TvheadendTab.LIVE || state.tab == TvheadendTab.GUIDE
    val channelControls = rememberLiveTvBrowseControls(viewModel.browseState, "channels")
    val guideControls = rememberLiveTvBrowseControls(viewModel.browseState, "guide")
    val browseControls = if (state.tab == TvheadendTab.LIVE) channelControls else guideControls
    val channelListing = rememberLiveTvChannelListing(
        channels, events, state.guideOptions, sourceId = state.source.id, enabled = channelBrowser, browseState = viewModel.browseState,
    )
    val tags = channelListing.tags
    val hasHbbtvCategory = channelListing.hasHbbtvCategory
    val filterModel = guideFilterModel(state.guideOptions, tags, hasHbbtvCategory, viewModel::setGuideOptions)
    // Crossfade keeps the previous tab mounted briefly. Each tab owns its requesters so
    // an outgoing channel row cannot register the incoming page's Up target or filter field.
    val pageFocusChains = remember(viewModel.browseState) {
        TvheadendTab.entries.associateWith { com.ambient.tv.ui.common.PageFocusChain() }
    }
    val pageFocusChain = pageFocusChains.getValue(state.tab)
    val showBrowseOptions = channelBrowser && state.configured && browseControls.showOptions
    LaunchedEffect(state.tab) {
        if (state.tab != TvheadendTab.LIVE) channelControls.leavePage()
        if (state.tab != TvheadendTab.GUIDE) guideControls.leavePage()
    }
    com.ambient.tv.ui.common.RetryOfflineBrowse(setOf(state.source.id), viewModel::retryOffline)
    com.ambient.tv.ui.common.LiveTvRefreshOnEntry(setOf(state.source.id), viewModel::refreshOnEntry, viewModel::refreshVisibleIfIdle)
    ReportSidebarContentReady(
        !state.awaitingInitialContent() &&
            (!channelBrowser || !channelListing.building || channelListing.visibleChannels.isNotEmpty()),
    )
    if (onBack != null) {
        BackHandler(enabled = !showBrowseOptions && state.selectedEvent == null && state.selectedRecording == null && state.editing == null && pendingDelete == null) { onBack() }
    }
    val tokens = LocalUiTokens.current
    val tabFocusRequesters = remember {
        TvheadendTab.entries.associateWith { FocusRequester() }
    }
    val firstContentFocusRequester = remember { FocusRequester() }
    // Next/previous channel in the player follows the filtered, sorted list shown here.
    val watchChannel: (String) -> Unit = { channelUuid ->
        if (state.tab == TvheadendTab.LIVE || state.tab == TvheadendTab.GUIDE) {
            // Reuse the exact filtered/sorted snapshot shown on screen, not a second EPG pass.
            com.ambient.tv.livetv.LiveTvZapOrder.offer(state.source.id, channelListing.visibleChannelIds)
        } else com.ambient.tv.livetv.LiveTvZapOrder.clear()
        onWatchChannel(channelUuid)
    }
    val pendingReturns = com.ambient.tv.livetv.LiveTvReturnFocus.pending.collectAsCurrentState()
    val entryReturn = com.ambient.tv.ui.common.rememberPlaybackReturnOnEntry(pendingReturns[state.source.id]) { it.revision }
    val playbackVisitRevision = com.ambient.tv.ui.common.rememberPlaybackReturnVisitToken(entryReturn?.revision)
    val returnedTarget = entryReturn?.let {
        returnFocusSelections(it.channelUuid, state.dashboard, state.guideOptions, channelListing.now)?.get(state.tab)
    }
    // Only admit a recording present when this navigation entry becomes active. A later
    // dashboard fetch or tab change must not turn an old event into a new focus command.
    val recordingPlaybackReturn = remember(navigationReturn) {
        if (state.tab == TvheadendTab.RECORDINGS) {
            (state.dashboard?.recordings.orEmpty() + state.dashboard?.failedRecordings.orEmpty()).firstOrNull {
                navigationReturn?.itemId == "live-recording:${state.source.id}:${it.uuid}"
            }?.uuid
        } else null
    }
    val returnedRecording = recordingPlaybackReturn.takeIf { state.tab == TvheadendTab.RECORDINGS }
    val returnRevision = entryReturn?.revision ?: viewModel.playbackReturnRevision
    val layoutReturnKey: Any = navigationReturn?.revision?.takeIf { recordingPlaybackReturn != null }
        ?.let { "recording:$it" } ?: returnRevision
    val contentFocusTarget = remember(state.tab, state.dashboard, state.guideOptions, returnedTarget, layoutReturnKey, channelListing) {
        liveTvFocusTarget(state.tab, state.dashboard, state.guideOptions,
            returnedRecording ?: returnedTarget?.contentId ?: viewModel.focusedContentId(state.tab),
            returnedTarget?.rowId ?: viewModel.focusedRowId(state.tab),
            channelListing.now, listing = channelListing.takeIf { channelBrowser })
    }
    LaunchedEffect(entryReturn) {
        entryReturn?.let { viewModel.commitReturnFocus(it.revision, channelListing.now) }
    }
    var initialContentFocusPending by remember(initialTab, layoutReturnKey) { mutableStateOf(true) }
    com.ambient.tv.ui.common.BrowseFocusContentIdentity(listOf(state.source.id, state.tab, state.guideOptions, layoutReturnKey))
    com.ambient.tv.ui.common.BrowseFocusInitialTarget(contentFocusTarget.contentId,
        contentFocusTarget.rowId.takeIf { state.tab == TvheadendTab.GUIDE })
    val playbackReturn = com.ambient.tv.ui.common.rememberBrowsePlaybackReturn(
        token = if (recordingPlaybackReturn != null) layoutReturnKey else playbackVisitRevision,
        target = contentFocusTarget.contentId?.let {
            com.ambient.tv.ui.common.BrowseFocusKey(contentFocusTarget.rowId.takeIf { state.tab == TvheadendTab.GUIDE }, it, true)
        },
        enabled = !state.awaitingInitialContent() && !channelListing.building && !showBrowseOptions &&
            state.selectedEvent == null && state.selectedRecording == null && state.editing == null,
    )
    LaunchedEffect(initialTab) {
        viewModel.prepareTab(initialTab)
    }
    val sharedInitialFocus = com.ambient.tv.ui.common.LocalBrowseFocusReturnState.current != null
    LaunchedEffect(state.loading, state.tab, state.dashboard, initialContentFocusPending, contentFocusTarget) {
        if (sharedInitialFocus) return@LaunchedEffect
        val dashboard = state.dashboard ?: return@LaunchedEffect
        val hasContent = when (state.tab) {
            TvheadendTab.LIVE -> dashboard.channels.isNotEmpty()
            TvheadendTab.GUIDE -> dashboard.channels.isNotEmpty()
            TvheadendTab.RECORDINGS -> dashboard.recordings.isNotEmpty() || dashboard.failedRecordings.isNotEmpty()
            TvheadendTab.TIMERS -> dashboard.upcoming.isNotEmpty() || dashboard.autoRecs.isNotEmpty()
            TvheadendTab.HBBTV -> tvheadendHbbtvEntries(dashboard.channels).isNotEmpty()
        }
        if (!initialContentFocusPending || state.loading || state.tab != initialTab || !hasContent) return@LaunchedEffect
        // Live TV and the Guide scroll to their target first and focus it themselves.
        if (state.tab == TvheadendTab.LIVE || state.tab == TvheadendTab.GUIDE) return@LaunchedEffect
        delay(140)
        repeat(4) {
            if (runCatching { firstContentFocusRequester.requestFocus() }.getOrDefault(false)) {
                initialContentFocusPending = false
                return@LaunchedEffect
            }
            delay(32)
        }
    }

    CompositionLocalProvider(
        LocalTvhPlaybackSource provides state.source.id,
        com.ambient.tv.ui.common.LocalFilterFocusState provides browseControls.filterFocusState,
    ) {
    Box(Modifier.fillMaxSize()) {
        PageBackground(Modifier.fillMaxSize())
        Column(
            modifier = Modifier
                .fillMaxSize()
                .handheldSwipeTabs(
                    tabs = swipeTabs,
                    selected = state.tab,
                    onSelect = selectTab,
                    enabled = state.configured &&
                        !showBrowseOptions &&
                        state.selectedEvent == null &&
                        state.selectedRecording == null &&
                        state.editing == null &&
                        pendingDelete == null,
                )
                .focusProperties { onEnter = { if (showBrowseOptions) cancelFocusChange() } }
                .focusGroup()
                .padding(start = tokens.screenPadding, end = tokens.screenPadding, bottom = tokens.screenPadding, top = com.ambient.tv.ui.common.pageHeaderTop(tokens.screenPadding)),
            verticalArrangement = Arrangement.spacedBy(tokens.itemGap * 1.5f),
        ) {
        // Saved programme data: "TVHeadend · Offline" beside the header actions, Reload reconnects.
        val liveOfflineStatus = com.ambient.tv.ui.home.offlineSourcesStatus(
            if (state.showSavedSourceStatus() && state.dashboard != null) listOf(state.source.system) else emptyList(),
        )
        androidx.compose.runtime.CompositionLocalProvider(com.ambient.tv.ui.common.LocalPageOfflineStatus provides liveOfflineStatus) {
            TvheadendHeader(
                state = state,
                tabFocusRequesters = tabFocusRequesters,
                onTab = selectTab,
                onRefresh = { if (state.connectionRequired) viewModel.retryConnection() else viewModel.refresh() },
                focusChain = pageFocusChain,
                browseControls = browseControls.takeIf { channelBrowser && state.configured },
                activeFilterCount = filterModel.activeCount,
                visibleChannelCount = channelListing.visibleChannels.size.takeIf { channelBrowser && !channelListing.building },
            )
        }

        OperationFeedbackScope(viewModel.feedback, "dashboard", state.selectedEvent == null && state.selectedRecording == null)
        OperationFeedbackScope(viewModel.feedback, "timers", state.tab == TvheadendTab.TIMERS && state.selectedEvent == null && state.selectedRecording == null)
        // Stored channels stay visible; "home network only" is said above them (not just "offline").
        if (state.dashboard != null && state.error != null && state.tabHasContent() && (!state.connectionRequired || state.homeOnly)) {
            OperationFeedbackContent(state.error, Modifier.fillMaxWidth(),
                actionLabel = stringResource(R.string.home_retry), onAction = viewModel::refresh)
        }
        if (state.tab == TvheadendTab.TIMERS) state.actionFeedback?.takeIf { it.scope == "timers" }?.let {
            OperationFeedbackContent(it, Modifier.fillMaxWidth())
        }
        // Keep every state centered inside the remaining space beneath the Live TV header.
        Box(Modifier.weight(1f).fillMaxWidth()) {
        when {
            !state.configured -> com.ambient.tv.ui.common.BrowseStatusPanel(
                title = com.ambient.tv.ui.common.systemString(com.ambient.tv.ui.common.MediaSystem.entries.firstOrNull { it.name.equals(state.source.system, true) } ?: com.ambient.tv.ui.common.MediaSystem.TVHEADEND, R.string.tvh_not_configured),
                actionLabel = stringResource(R.string.tvh_open_settings),
                onAction = { onOpenSourceSettings(state.source.system) },
                kind = com.ambient.tv.ui.common.BrowseStatusKind.INFO,
                modifier = Modifier.fillMaxSize(),
            )
            state.awaitingInitialContent() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                androidx.compose.material3.CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
            }
            state.emptyContentUnconfirmed() -> com.ambient.tv.ui.common.OfflineBrowsePanel(
                systems = listOf(state.source.system),
                title = stringResource(if (state.dashboard == null) R.string.offline_browse_no_cache_title else R.string.offline_browse_section_unavailable),
                body = stringResource(if (state.dashboard == null) R.string.offline_browse_no_cache_body else R.string.offline_browse_section_unavailable_body),
                actionLabel = stringResource(R.string.home_retry), onAction = viewModel::retryConnection,
                modifier = Modifier.fillMaxSize(),
            )
            state.emptyContentHasError() -> OperationFeedbackContent(
                feedback = state.error!!,
                layout = FeedbackLayout.PAGE,
                actionLabel = stringResource(R.string.tvh_refresh),
                onAction = viewModel::refresh,
                requestActionFocus = true,
                centered = true,
                modifier = Modifier.align(Alignment.Center).widthIn(max = 680.dp),
            )
            else -> androidx.compose.runtime.key(layoutReturnKey) {
            Crossfade(state.tab, modifier = Modifier.fillMaxSize().then(playbackReturn.modifier), animationSpec = tween(tokens.animationNormalMs), label = "tvhTab") { tab ->
                val dashboard = state.dashboard
                when (tab) {
                    TvheadendTab.LIVE -> LiveTvChannelBrowser(
                        preparedPlaybackReturn = playbackVisitRevision != null,
                        browseState = viewModel.browseState,
                        options = state.guideOptions,
                        onOptions = viewModel::setGuideOptions,
                        controls = channelControls,
                        pageFocusChain = pageFocusChains.getValue(tab),
                        listing = channelListing,
                        channelList = true,
                        canWatch = true, // Every activation enters the shared fresh-service playback gate.
                        savedView = state.connectionRequired,
                        refreshing = state.refreshing,
                        programmeLoading = state.programmeLoading(),
                        programmeUnavailable = state.programmeUnavailable(),
                        channels = dashboard?.channels.orEmpty(),
                        events = dashboard?.events.orEmpty(),
                        upcoming = dashboard?.upcoming.orEmpty(),
                        imageHeaders = viewModel.imageHeaders,
                        titleArt = titleArt,
                        onArtworkNeeded = { title, scope -> viewModel.requestTitleArt(listOf(title), scope) },
                        onWatch = watchChannel,
                        onEvent = viewModel::selectEvent,
                        firstContentFocusRequester = firstContentFocusRequester,
                        focusTarget = contentFocusTarget,
                        onFocused = { id, rowId -> viewModel.onContentFocused(tab, id, rowId) },
                        restoreFocus = initialContentFocusPending && tab == initialTab && state.tab == tab,
                        onFocusRestored = { initialContentFocusPending = false },
                    )
                    TvheadendTab.GUIDE -> Guide(
                        preparedPlaybackReturn = playbackVisitRevision != null,
                        options = state.guideOptions,
                        onOptions = viewModel::setGuideOptions,
                        controls = guideControls,
                        pageFocusChain = pageFocusChains.getValue(tab),
                        listing = channelListing,
                        onWatch = watchChannel,
                        canWatch = true,
                        savedView = state.connectionRequired,
                        // Channel cards may arrive before EPG; do not label each row "no programme"
                        // until this entry's dashboard request has actually settled.
                        refreshing = state.refreshing || !state.initialDashboardSettled,
                        programmeLoading = state.programmeLoading(),
                        programmeUnavailable = state.programmeUnavailable(),
                        browseState = viewModel.browseState,
                        channels = dashboard?.channels.orEmpty(),
                        events = dashboard?.events.orEmpty(),
                        imageHeaders = viewModel.imageHeaders,
                        titleArt = titleArt,
                        artworkUpdates = viewModel.titleArt,
                        onArtworkNeeded = { title, scope -> viewModel.requestTitleArt(listOf(title), scope) },
                        onEvent = viewModel::selectEvent,
                        firstContentFocusRequester = firstContentFocusRequester,
                        focusTarget = contentFocusTarget,
                        onFocused = { id, rowId -> viewModel.onContentFocused(tab, id, rowId) },
                        restoreFocus = initialContentFocusPending && tab == initialTab && state.tab == tab,
                        onFocusRestored = { initialContentFocusPending = false },
                    )
                    TvheadendTab.RECORDINGS -> RecordingList(
                        recordings = dashboard?.recordings.orEmpty(),
                        failedRecordings = dashboard?.failedRecordings.orEmpty(),
                        imageHeaders = viewModel.imageHeaders,
                        art = recordingArt,
                        onArtworkNeeded = { title, scope -> viewModel.requestTitleArt(listOf(title), scope) },
                        canDelete = state.capabilities.deleteRecordings && !state.connectionRequired,
                        busy = state.actionInProgress,
                        onDelete = { pendingDelete = PendingDelete.Recording(it) },
                        onPlay = { onPlayRecording(it.uuid) },
                        onSelect = viewModel::selectRecording,
                        firstContentFocusRequester = firstContentFocusRequester,
                        focusTarget = contentFocusTarget,
                        focusChain = pageFocusChain,
                        onFocused = { id -> viewModel.onContentFocused(tab, id) },
                    )
                    TvheadendTab.HBBTV -> TvheadendHbbtvBrowse(
                        channels = dashboard?.channels.orEmpty(),
                        firstFocus = firstContentFocusRequester,
                        selectedKey = contentFocusTarget.contentId,
                        focusChain = pageFocusChain,
                        onFocused = { id -> viewModel.onContentFocused(tab, id) },
                        onWatchChannel = watchChannel,
                    )
                    TvheadendTab.TIMERS -> TimerList(
                        timers = dashboard?.upcoming.orEmpty(),
                        autoRecs = dashboard?.autoRecs.orEmpty(),
                        canManage = state.capabilities.manageTimers && !state.connectionRequired,
                        canEdit = canEditTimers,
                        busy = state.actionInProgress,
                        imageHeaders = viewModel.imageHeaders,
                        art = recordingArt,
                        seriesArt = seriesArt,
                        onArtworkNeeded = { title, scope -> viewModel.requestTitleArt(listOf(title), scope) },
                        onSelect = viewModel::selectRecording,
                        onEdit = { viewModel.edit(LiveTvEditTarget.Timer(it)) },
                        onEditSeries = { viewModel.edit(LiveTvEditTarget.Series(it)) },
                        onCancel = { pendingDelete = PendingDelete.Timer(it) },
                        onDeleteSeries = { pendingDelete = PendingDelete.Series(it) },
                        firstContentFocusRequester = firstContentFocusRequester,
                        focusTarget = contentFocusTarget,
                        focusChain = pageFocusChain,
                        onFocused = { id -> viewModel.onContentFocused(tab, id) },
                    )
                }
            }
            }
        }
        }
        }
        if (showBrowseOptions) LiveTvBrowseOptionsPanel(browseControls, filterModel)
    }

    val reminders by viewModel.reminders.collectAsState()
    state.selectedEvent?.let { event ->
        OperationFeedbackScope(viewModel.feedback, "event:${event.eventId}")
        val channel = state.dashboard?.channels?.firstOrNull { it.uuid == event.channelUuid }
        // A running programme recorded "from now" has its own timer without the EPG link.
        val timer = state.dashboard?.upcoming?.let { findProgrammeRecording(event, it) }
        val art = liveTvProgrammeArt(event, channels, titleArt)
        LaunchedEffect(event.eventId, event.title) { viewModel.requestTitleArt(listOf(event.title)) }
        EventDialog(
            event = event,
            timer = timer,
            art = art,
            imageHeaders = viewModel.imageHeaders,
            canRecord = state.capabilities.manageTimers && !state.connectionRequired && !state.programmeUnavailable(),
            canRecordSeries = state.capabilities.seriesTimers && !state.connectionRequired && !state.programmeUnavailable(),
            canWatch = !state.connectionRequired && channel != null && event.isLive(System.currentTimeMillis() / 1000L),
            connectionRequired = state.connectionRequired, retrying = state.waking || state.refreshing,
            onRetry = viewModel::retryConnection,
            busy = state.actionInProgress,
            message = state.actionFeedback?.takeIf { it.scope == "event:${event.eventId}" },
            onDismiss = { viewModel.selectEvent(null) },
            // Closed before the player opens, or it flashes up on return until selectTab clears it.
            onWatch = { channel?.let { viewModel.selectEvent(null); watchChannel(it.uuid) } },
            onRecord = { viewModel.schedule(event, false) },
            onRecordSeries = { viewModel.schedule(event, true) },
            onCancel = { timer?.let { pendingDelete = PendingDelete.Timer(it) } },
            reminded = reminders.any { it.sourceId == state.source.id && it.eventId == event.eventId },
            canRemind = event.startEpochSeconds > System.currentTimeMillis() / 1000L,
            onToggleReminder = { viewModel.toggleReminder(event) },
            canWait = !state.connectionRequired && channel != null,
        )
    }

    state.selectedRecording?.let { entry ->
        OperationFeedbackScope(viewModel.feedback, "recording:${entry.uuid}")
        // A recording that is still running already has a URL but is not finished yet.
        val status = entry.scheduleStatus?.lowercase()
        // Failed entries are finished too: they are deleted, never cancelled like a timer.
        val failed = state.dashboard?.failedRecordings?.any { it.uuid == entry.uuid } == true
        val completed = !failed && (status == "completed" || (!entry.url.isNullOrBlank() && !entry.isActivelyRecording() && status != "scheduled"))
        val finished = completed || failed
        val upcoming = state.dashboard?.upcoming?.any { it.uuid == entry.uuid } == true
        RecordingDialog(
            entry = entry,
            completed = completed,
            finished = finished,
            art = recordingArt(entry),
            imageHeaders = viewModel.imageHeaders,
            canPlay = completed && !state.connectionRequired,
            canManage = !state.connectionRequired && entry.canDelete && if (finished) state.capabilities.deleteRecordings else state.capabilities.manageTimers,
            connectionRequired = state.connectionRequired, retrying = state.waking || state.refreshing,
            onRetry = viewModel::retryConnection,
            canEdit = canEditTimers && upcoming && !finished,
            onEdit = { viewModel.edit(LiveTvEditTarget.Timer(entry)) },
            busy = state.actionInProgress,
            message = state.actionFeedback?.takeIf { it.scope == "recording:${entry.uuid}" },
            onDismiss = { viewModel.selectRecording(null) },
            onPlay = { viewModel.selectRecording(null); onPlayRecording(entry.uuid) },
            onCancel = { pendingDelete = PendingDelete.Timer(entry) },
            onDelete = { pendingDelete = PendingDelete.Recording(entry) },
        )
    }

    OperationFeedbackScope(viewModel.feedback, "edit", state.editing != null)
    when (val editing = state.editing) {
        is LiveTvEditTarget.Timer -> LiveTvTimerEditDialog(
            title = editing.entry.title, series = false,
            paddingBefore = editing.entry.paddingBeforeMinutes, paddingAfter = editing.entry.paddingAfterMinutes,
            priority = editing.entry.priority, enabled = null,
            zeroIsServerDefault = state.source.system == "tvheadend",
            busy = state.actionInProgress, message = state.actionFeedback?.takeIf { it.scope == "edit" },
            connectionRequired = state.connectionRequired, retrying = state.waking || state.refreshing,
            onRetry = viewModel::retryConnection,
            onSave = { edit -> if (edit.isEmpty) viewModel.edit(null) else viewModel.updateTimer(editing.entry, edit) },
            onDismiss = { viewModel.edit(null) },
        )
        is LiveTvEditTarget.Series -> LiveTvTimerEditDialog(
            title = editing.entry.name, series = true,
            paddingBefore = editing.entry.paddingBeforeMinutes, paddingAfter = editing.entry.paddingAfterMinutes,
            priority = editing.entry.priority, enabled = editing.entry.enabled.takeIf { editing.entry.canDisable },
            zeroIsServerDefault = state.source.system == "tvheadend",
            busy = state.actionInProgress, message = state.actionFeedback?.takeIf { it.scope == "edit" },
            connectionRequired = state.connectionRequired, retrying = state.waking || state.refreshing,
            onRetry = viewModel::retryConnection,
            onSave = { edit -> if (edit.isEmpty) viewModel.edit(null) else viewModel.updateSeriesTimer(editing.entry, edit) },
            onDismiss = { viewModel.edit(null) },
        )
        null -> Unit
    }

    pendingDelete?.let { pending ->
        val (title, question, confirm) = when (pending) {
            is PendingDelete.Recording -> Triple(pending.entry.title, R.string.tvh_confirm_delete_recording, R.string.tvh_delete_recording)
            is PendingDelete.Timer -> Triple(pending.entry.title, R.string.tvh_confirm_cancel_timer,
                if (pending.entry.isActivelyRecording()) R.string.player_record_stop else R.string.tvh_cancel_recording)
            is PendingDelete.Series -> Triple(pending.entry.name, R.string.tvh_confirm_delete_series_timer, R.string.tvh_delete_series_timer)
        }
        LiveTvConfirmDialog(
            title = title, question = stringResource(question), confirmLabel = stringResource(confirm),
            busy = state.actionInProgress,
            connectionRequired = state.connectionRequired, retrying = state.waking || state.refreshing,
            onRetry = viewModel::retryConnection,
            onConfirm = {
                pendingDelete = null
                when (pending) {
                    is PendingDelete.Recording -> viewModel.delete(pending.entry)
                    is PendingDelete.Timer -> viewModel.cancel(pending.entry)
                    is PendingDelete.Series -> viewModel.deleteAutoRec(pending.entry)
                }
            },
            onDismiss = { pendingDelete = null },
        )
    }
    } // Playback source also covers the detail dialogs.
}

@Composable
internal fun TvheadendHeader(
    state: TvheadendUiState,
    tabFocusRequesters: Map<TvheadendTab, FocusRequester>,
    onTab: (TvheadendTab) -> Unit,
    onRefresh: () -> Unit,
    focusChain: com.ambient.tv.ui.common.PageFocusChain,
    browseControls: LiveTvBrowseControls? = null,
    activeFilterCount: Int = 0,
    visibleChannelCount: Int? = null,
) {
    @Composable fun Tab(tab: TvheadendTab, label: Int, icon: androidx.compose.ui.graphics.vector.ImageVector) {
        val requester = tabFocusRequesters.getValue(tab)
        TvChip(stringResource(label), selected = state.tab == tab, modifier = Modifier.focusRequester(requester).then(if (state.tab == tab) Modifier.focusRequester(focusChain.selectedChip) else Modifier), icon = icon, onClick = { onTab(tab) })
    }
    // The tabs sit in a chip row under the title like every other provider page; Reload stays a header action.
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
    PageHeader(focusChain = focusChain, actions = {
        TvChip(stringResource(R.string.action_reload), icon = Icons.Filled.Refresh,
            loading = state.loading || state.refreshing || state.waking, enabled = !state.actionInProgress, iconOnly = true,
            onClick = { browseControls?.filterFocusState?.keepControls(); onRefresh() })
        if (browseControls != null) com.ambient.tv.ui.common.ViewOptionsChip(
            activeCount = if (com.ambient.tv.ui.common.LocalFilterBarSetting.current.shown) 0 else activeFilterCount,
            onClick = browseControls::openOptions,
            modifier = Modifier.focusRequester(browseControls.optionsFocus),
        )
    }) {
        val tabTitle = stringResource(
            when (state.tab) {
                TvheadendTab.LIVE -> R.string.tvh_live
                TvheadendTab.GUIDE -> R.string.tvh_guide
                TvheadendTab.RECORDINGS -> R.string.tvh_recordings
                TvheadendTab.TIMERS -> R.string.tvh_timers
                TvheadendTab.HBBTV -> R.string.guide_hbbtv
            },
        )
        // IPTV playlists have no provider mark: a plain title instead of borrowing TVHeadend's.
        if (state.source.system == "iptv") Text("${state.source.name} · $tabTitle", style = MaterialTheme.typography.headlineMedium, maxLines = 1)
        else com.ambient.tv.ui.common.SystemPageTitle(com.ambient.tv.ui.common.MediaSystem.entries.firstOrNull { it.name.equals(state.source.system, true) } ?: com.ambient.tv.ui.common.MediaSystem.TVHEADEND, title = tabTitle)
        state.dashboard?.let {
            Text(
                if (visibleChannelCount != null && visibleChannelCount != it.channels.size)
                    "${it.serverInfo.name} · ${stringResource(R.string.guide_count_filtered, visibleChannelCount, it.channels.size)}"
                else stringResource(R.string.tvh_server_status, it.serverInfo.name, visibleChannelCount ?: it.channels.size),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    val visibleTabs = buildList {
        add(TvheadendTab.LIVE)
        if (state.capabilities.guide) add(TvheadendTab.GUIDE)
        if (state.capabilities.recordings) add(TvheadendTab.RECORDINGS)
        if (state.capabilities.timers) add(TvheadendTab.TIMERS)
        if (state.source.system == "tvheadend" && (state.tab == TvheadendTab.HBBTV ||
            state.dashboard?.channels.orEmpty().any { com.ambient.tv.livetv.liveTvHbbtvMenuApps(it).isNotEmpty() }))
            add(TvheadendTab.HBBTV)
    }
    com.ambient.tv.ui.common.PageChipRow(
        focusChain,
        selectedIndex = visibleTabs.indexOf(state.tab),
    ) {
        item(key = "live") { Tab(TvheadendTab.LIVE, R.string.tvh_live, Icons.Filled.Tv) }
        if (state.capabilities.guide) item(key = "guide") { Tab(TvheadendTab.GUIDE, R.string.tvh_guide, Icons.Filled.Schedule) }
        if (state.capabilities.recordings) item(key = "recordings") { Tab(TvheadendTab.RECORDINGS, R.string.tvh_recordings, Icons.Filled.FiberManualRecord) }
        if (state.capabilities.timers) item(key = "timers") { Tab(TvheadendTab.TIMERS, R.string.tvh_timers, Icons.Filled.Timer) }
        if (TvheadendTab.HBBTV in visibleTabs) item(key = "hbbtv") {
            Tab(TvheadendTab.HBBTV, R.string.guide_hbbtv, Icons.Filled.ConnectedTv)
        }
    }
    }
}


@Composable
internal fun ChannelRow(
    channel: TvhChannel,
    current: TvhEpgEvent?,
    next: TvhEpgEvent?,
    recording: Boolean,
    imageHeaders: Map<String, String>,
    onWatch: (TvhChannel) -> Unit,
    onEvent: (TvhEpgEvent) -> Unit,
    onFocused: () -> Unit,
    art: LiveTvArt? = null,
    modifier: Modifier = Modifier,
    savedView: Boolean = false,
    programmeLoading: Boolean = false,
    programmeUnavailable: Boolean = savedView,
) {
    if (LocalHandheldUi.current) {
        androidx.compose.material3.ListItem(
            content = { Text(channel.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            supportingContent = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    com.ambient.tv.companion.PlaybackBadge(livePlaybackIndicator("channel", channel.uuid))
                    if (current != null) Text(current.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    else if (programmeLoading || programmeUnavailable) Text(stringResource(
                        if (programmeLoading) R.string.player_loading else R.string.offline_browse_programme_unavailable),
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (recording) Text(stringResource(R.string.tvh_recording), color = MaterialTheme.colorScheme.primary)
                    next?.let { Text("${formatTime(it.startEpochSeconds)} · ${it.title}", maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
            },
            leadingContent = {
                // Reserve one 16:9 image slot for backdrops, channel logos and missing artwork.
                // The image can change after the async TMDB lookup without shifting the text.
                LiveTvArtBox(
                    liveTvChannelRowArt(art, channel.iconUrl), channel.name, imageHeaders,
                    Modifier.size(80.dp, 45.dp), logoPadding = 4.dp,
                )
            },
            trailingContent = { if (current != null) androidx.compose.material3.IconButton(onClick = { onEvent(current) }) { androidx.compose.material3.Icon(Icons.Default.Info, stringResource(R.string.tvh_info)) } },
            modifier = modifier.clickable { onWatch(channel) },
        )
        return
    }

    var focused by remember { mutableStateOf(false) }
    var rowHasFocus by remember { mutableStateOf(false) }
    val rowShape = RoundedCornerShape(10.dp)
    // Timer/recording actions are siblings of their clickable row. Do the same here:
    // D-pad Right cannot enter an Info button nested inside a focusable Surface.
    Row(
        modifier = Modifier.fillMaxWidth()
            .mediaFocusMotion(rowHasFocus, focusedScale = 1.012f)
            .onFocusChanged { rowHasFocus = it.hasFocus }
            .background(if (rowHasFocus) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surface.copy(alpha = 0.78f), rowShape)
            .animatedFocusBorder(
                focused = rowHasFocus, shape = rowShape,
                focusedColor = MaterialTheme.colorScheme.primary,
                unfocusedColor = Color.White.copy(alpha = 0.08f),
            )
            .padding(end = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
    Surface(
        onClick = { onWatch(channel) },
        colors = transparentSurfaceColors(),
        scale = noSurfaceScale(),
        shape = androidx.tv.material3.ClickableSurfaceDefaults.shape(shape = rowShape),
        modifier = modifier.weight(1f).browseFocusTarget(channel.uuid).activateOnTvKey { onWatch(channel) }.onFocusChanged {
            focused = it.isFocused
            if (it.isFocused) onFocused()
        },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                Modifier.size(84.dp, 48.dp).clip(RoundedCornerShape(8.dp)).background(Color.Black.copy(alpha = 0.35f)),
                contentAlignment = Alignment.Center,
            ) {
                if (art != null) LiveTvArtBox(
                    art, channel.name, imageHeaders, Modifier.fillMaxSize(),
                    staggerUncached = true,
                    prioritizeUncached = rowHasFocus,
                )
                else if (channel.iconUrl != null) ArtworkImage(
                    model = channel.iconUrl,
                    title = channel.name,
                    modifier = Modifier.fillMaxSize().padding(4.dp),
                    contentScale = ContentScale.Fit,
                    headers = imageHeaders,
                    fallbackText = channel.numberLabel.orEmpty().ifBlank { channel.name.take(3) },
                    staggerUncached = true,
                    prioritizeUncached = rowHasFocus,
                )
                else Text(channel.numberLabel.orEmpty(), style = MaterialTheme.typography.titleMedium)
            }
            Column(Modifier.width(190.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                com.ambient.tv.companion.PlaybackBadge(livePlaybackIndicator("channel", channel.uuid))
                MarqueeTitle(channel.name, focused = focused, style = MaterialTheme.typography.bodyMedium)
                channel.numberLabel?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (!savedView && current != null) MetaBadge(stringResource(R.string.tvh_now), emphasized = true)
                    if (recording) MetaBadge(stringResource(R.string.tvh_recording), emphasized = true)
                    MarqueeTitle(current?.title ?: when {
                        programmeLoading -> stringResource(R.string.player_loading)
                        programmeUnavailable -> stringResource(R.string.offline_browse_programme_unavailable)
                        else -> "–"
                    }, focused = focused, style = MaterialTheme.typography.titleSmall)
                }
                current?.takeUnless { savedView }?.let { event ->
                    // Advances while the list stays open, not only when the row recomposes.
                    val nowSeconds by androidx.compose.runtime.produceState(System.currentTimeMillis() / 1000L, event.startEpochSeconds) {
                        while (true) { delay(30_000); value = System.currentTimeMillis() / 1000L }
                    }
                    val progress = ((nowSeconds - event.startEpochSeconds).toFloat() / event.durationSeconds.coerceAtLeast(1L)).coerceIn(0f, 1f)
                    androidx.compose.material3.LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth(), color = com.ambient.tv.ui.theme.LocalPlaybackAccent.current.indicator)
                }
                if (next != null) Text("${stringResource(R.string.tvh_next)} ${formatTime(next.startEpochSeconds)} · ${next.title}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
    if (current != null) TvActionButton(text = stringResource(R.string.tvh_info), onClick = { onEvent(current) })
    }
}

@Composable
internal fun GuideEventCard(
    event: TvhEpgEvent,
    now: Long,
    onEvent: (TvhEpgEvent) -> Unit,
    onFocused: () -> Unit,
    art: LiveTvArt? = null,
    imageHeaders: Map<String, String> = emptyMap(),
    onArtworkNeeded: (kotlinx.coroutines.CoroutineScope) -> Unit = {},
    modifier: Modifier = Modifier,
    artworkUpdates: kotlinx.coroutines.flow.StateFlow<Map<String, String>>? = null,
    gapBeforeSeconds: Long = 0L,
    visibleSeconds: Long = event.durationSeconds,
    savedView: Boolean = false,
    programmeLoading: Boolean = false,
    programmeUnavailable: Boolean = savedView,
) {
    // LazyRow only composes nearby events; never prefetch the full multi-day EPG.
    LaunchedEffect(event.eventId, event.title) { onArtworkNeeded(this) }
    // Observe only the visible event's title. Changes for other titles do not recompose it.
    val tmdbUrl = if (artworkUpdates != null) {
        val titleKey = remember(event.title) { com.ambient.tv.livetv.liveTvArtKey(event.title) }
        val changes = remember(artworkUpdates, titleKey) {
            artworkUpdates.map { it[titleKey] }.distinctUntilChanged()
        }
        val url by changes.collectAsState(initial = artworkUpdates.value[titleKey])
        url
    } else null
    val previewArt = (tmdbUrl?.let { LiveTvArt(it, external = true) } ?: art)?.asGuideThumbnail()
    var focused by remember { mutableStateOf(false) }
    val width = guideTimelineWidthDp(visibleSeconds).coerceAtLeast(24f).dp
    val gapWidth = guideTimelineWidthDp(gapBeforeSeconds).dp
    val live = !savedView && event.isLive(now)
    val tokens = LocalUiTokens.current
    val cardShape = RoundedCornerShape(tokens.cardRadius)
    Row(verticalAlignment = Alignment.CenterVertically) {
    if (gapBeforeSeconds > 0L) {
        Box(
            Modifier.width(gapWidth).padding(horizontal = 2.dp).height(GuideRowHeight).clip(cardShape)
                .background(MaterialTheme.colorScheme.surface.copy(alpha = .44f)),
            contentAlignment = Alignment.Center,
        ) {
            if (gapWidth >= 115.dp) Text(stringResource(when {
                programmeLoading -> R.string.player_loading
                programmeUnavailable -> R.string.offline_browse_programme_unavailable
                else -> R.string.guide_no_programme
            }),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    Surface(
        onClick = { onEvent(event) },
        colors = transparentSurfaceColors(),
        scale = noSurfaceScale(),
        border = noSurfaceBorder(),
        shape = androidx.tv.material3.ClickableSurfaceDefaults.shape(shape = cardShape),
        // The seam is inside the timed slot: LazyRow spacing would shift later programmes.
        modifier = modifier.width(width).padding(horizontal = 2.dp)
            .browseFocusTarget("event:${event.eventId}", rowKey = event.channelUuid)
            .activateOnTvKey { onEvent(event) }.onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocused()
            },
    ) {
        // Fixed height and outline geometry keep focus stable while the colours fade.
        Box(Modifier.fillMaxWidth().height(GuideRowHeight).clip(cardShape)
            .animatedFocusSurface(focused, cardShape,
                focusedBackground = MaterialTheme.colorScheme.primary.copy(alpha = .22f),
                unfocusedBackground = if (live) com.ambient.tv.ui.theme.LocalPlaybackAccent.current.indicator.copy(alpha = .10f)
                    else MaterialTheme.colorScheme.surface.copy(alpha = .78f),
                focusedBorder = MaterialTheme.colorScheme.primary,
                unfocusedBorder = Color.White.copy(alpha = .08f),
                borderWidth = tokens.focusBorder)) {
            if (previewArt != null) LiveTvArtBox(
                previewArt, event.title, imageHeaders, Modifier.fillMaxSize(),
                artworkPlaceholder = false,
                cornerRadius = tokens.cardRadius,
                staggerUncached = true,
                prioritizeUncached = focused,
            )
            if (previewArt != null) {
                Box(Modifier.matchParentSize().background(Brush.verticalGradient(
                    listOf(Color.Black.copy(alpha = .50f), Color.Black.copy(alpha = .82f)))))
            }
            Column(Modifier.fillMaxSize().padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (live) MetaBadge(stringResource(R.string.tvh_live), emphasized = true)
                    Text("${formatTime(event.startEpochSeconds)}–${formatTime(event.stopEpochSeconds)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (previewArt != null) Color.White.copy(alpha = .85f) else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(event.title, style = MaterialTheme.typography.titleSmall, maxLines = 2,
                    color = if (previewArt != null) Color.White else MaterialTheme.colorScheme.onSurface,
                    overflow = TextOverflow.Ellipsis)
            }
        }
    }
    }
}

@Composable
private fun RecordingList(
    recordings: List<TvhDvrEntry>,
    failedRecordings: List<TvhDvrEntry>,
    imageHeaders: Map<String, String>,
    art: (TvhDvrEntry) -> LiveTvArt?,
    onArtworkNeeded: (String, kotlinx.coroutines.CoroutineScope) -> Unit,
    canDelete: Boolean,
    busy: Boolean,
    onDelete: (TvhDvrEntry) -> Unit,
    onPlay: (TvhDvrEntry) -> Unit,
    onSelect: (TvhDvrEntry) -> Unit,
    firstContentFocusRequester: FocusRequester,
    focusTarget: TvhFocusTarget,
    focusChain: com.ambient.tv.ui.common.PageFocusChain,
    onFocused: (String) -> Unit,
) {
    val rows = remember(recordings, failedRecordings) {
        (recordings.map { it to false } + failedRecordings.map { it to true }).sortedByDescending { it.first.startEpochSeconds }
    }
    if (rows.isEmpty()) {
        com.ambient.tv.ui.common.BrowseStatusPanel(title = stringResource(R.string.tvh_no_recordings))
        return
    }
    val rowIds = remember(rows) { rows.map { it.first.uuid } }
    val initialIndex = remember(rowIds, focusTarget.contentId) {
        rowIds.indexOf(focusTarget.contentId).coerceAtLeast(0)
    }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = initialIndex)
    com.ambient.tv.ui.common.RegisterBrowseFocusList(listState, rowIds)
    Box(Modifier.fillMaxSize().pageContentUp(focusChain).focusGroup()) {
    LazyColumn(Modifier.fillMaxSize().overlayLazyScrollbar(listState), allowUpExit = true, state = listState, verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 36.dp)) {
        items(rows, key = { it.first.uuid }) { (entry, failed) ->
            LaunchedEffect(entry.uuid, entry.title) { onArtworkNeeded(entry.title, this) }
            DvrRow(
                entry, completed = !failed, failed = failed, art = art(entry), imageHeaders = imageHeaders,
                onPrimary = { if (!failed) onPlay(entry) else onSelect(entry) },
                onInfo = { onSelect(entry) },
                onDelete = if (canDelete && entry.canDelete) ({ onDelete(entry) }) else null,
                busy = busy,
                onFocused = { onFocused(entry.uuid) },
                modifier = if (entry.uuid == focusTarget.contentId) Modifier.focusRequester(firstContentFocusRequester) else Modifier,
            )
        }
    }
    }
}

@Composable
private fun TimerList(
    timers: List<TvhDvrEntry>,
    autoRecs: List<TvhAutoRec>,
    canManage: Boolean,
    canEdit: Boolean,
    busy: Boolean,
    imageHeaders: Map<String, String>,
    art: (TvhDvrEntry) -> LiveTvArt?,
    seriesArt: (TvhAutoRec) -> LiveTvArt?,
    onArtworkNeeded: (String, kotlinx.coroutines.CoroutineScope) -> Unit,
    onSelect: (TvhDvrEntry) -> Unit,
    onEdit: (TvhDvrEntry) -> Unit,
    onEditSeries: (TvhAutoRec) -> Unit,
    onCancel: (TvhDvrEntry) -> Unit,
    onDeleteSeries: (TvhAutoRec) -> Unit,
    firstContentFocusRequester: FocusRequester,
    focusTarget: TvhFocusTarget,
    focusChain: com.ambient.tv.ui.common.PageFocusChain,
    onFocused: (String) -> Unit,
) {
    if (timers.isEmpty() && autoRecs.isEmpty()) {
        com.ambient.tv.ui.common.BrowseStatusPanel(title = stringResource(R.string.tvh_no_timers))
        return
    }
    val targetIndex = remember(timers, autoRecs, focusTarget.contentId) {
        timers.indexOfFirst { it.uuid == focusTarget.contentId }.takeIf { it >= 0 }
            ?: autoRecs.indexOfFirst { "autorec:${it.uuid}" == focusTarget.contentId }
                .takeIf { it >= 0 }?.let { timers.size + 1 + it }
            ?: 0
    }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = targetIndex)
    val focusSlots = remember(timers, autoRecs) {
        buildList {
            timers.forEachIndexed { index, entry -> add(com.ambient.tv.ui.common.BrowseFocusSlot(
                com.ambient.tv.ui.common.BrowseFocusKey(null, entry.uuid, true), index)) }
            autoRecs.forEachIndexed { index, entry -> add(com.ambient.tv.ui.common.BrowseFocusSlot(
                com.ambient.tv.ui.common.BrowseFocusKey(null, "autorec:${entry.uuid}", true), timers.size + 1 + index)) }
        }
    }
    com.ambient.tv.ui.common.RegisterBrowseFocusSlots(listState, focusSlots)
    Box(Modifier.fillMaxSize().pageContentUp(focusChain).focusGroup()) {
    LazyColumn(Modifier.fillMaxSize().overlayLazyScrollbar(listState), allowUpExit = true, state = listState, verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 36.dp)) {
        if (timers.isNotEmpty()) {
            items(timers, key = { it.uuid }) { entry ->
                LaunchedEffect(entry.uuid, entry.title) { onArtworkNeeded(entry.title, this) }
                DvrRow(
                    entry, completed = false, failed = false, art = art(entry), imageHeaders = imageHeaders,
                    onPrimary = { onSelect(entry) }, onInfo = { onSelect(entry) },
                    onEdit = if (canEdit && entry.canDelete) ({ onEdit(entry) }) else null,
                    onDelete = if (canManage && entry.canDelete) ({ onCancel(entry) }) else null,
                    busy = busy,
                    onFocused = { onFocused(entry.uuid) },
                    modifier = if (entry.uuid == focusTarget.contentId) Modifier.focusRequester(firstContentFocusRequester) else Modifier,
                )
            }
        }
        if (autoRecs.isNotEmpty()) {
            item {
                Text(
                    stringResource(R.string.tvh_series_timers),
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(top = 18.dp, bottom = 4.dp),
                )
            }
            items(autoRecs, key = { "autorec:${it.uuid}" }) { entry ->
                LaunchedEffect(entry.uuid, entry.title, entry.name) {
                    onArtworkNeeded(entry.title?.takeIf(String::isNotBlank) ?: entry.name, this)
                }
                val id = "autorec:${entry.uuid}"
                SeriesTimerRow(
                    entry, busy, canManage, onDeleteSeries,
                    art = seriesArt(entry), imageHeaders = imageHeaders,
                    onEdit = if (canEdit) ({ onEditSeries(entry) }) else null,
                    onFocused = { onFocused(id) },
                    initialFocusModifier = if (id == focusTarget.contentId) Modifier.focusRequester(firstContentFocusRequester) else Modifier,
                )
            }
        }
    }
    }
}

@Composable
private fun SeriesTimerRow(
    entry: TvhAutoRec,
    busy: Boolean,
    canManage: Boolean,
    onDelete: (TvhAutoRec) -> Unit,
    onFocused: () -> Unit,
    art: LiveTvArt?,
    imageHeaders: Map<String, String>,
    onEdit: (() -> Unit)?,
    initialFocusModifier: Modifier = Modifier,
) {
    // The row itself must not be a no-op focus target: keyboard/DPAD users should land
    // directly on its first action (Edit, else Delete) rather than on a dead Surface first.
    Row(
        Modifier.fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.78f), RoundedCornerShape(10.dp))
            .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(10.dp))
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        LiveTvArtBox(art, entry.name, imageHeaders, Modifier.size(96.dp, 54.dp))
        MetaBadge(stringResource(if (entry.enabled) R.string.tvh_series_timers else R.string.tvh_series_disabled), emphasized = entry.enabled)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(entry.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val secondary = listOfNotNull(entry.channelName?.takeIf { it.isNotBlank() }, entry.title?.takeIf { it.isNotBlank() && it != entry.name }).joinToString(" · ")
            if (secondary.isNotBlank()) Text(secondary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (onEdit != null) TvActionButton(
            text = stringResource(R.string.tvh_edit),
            onClick = onEdit,
            enabled = !busy,
            modifier = initialFocusModifier.browseFocusTarget("autorec:${entry.uuid}").onFocusChanged { if (it.isFocused) onFocused() },
        )
        if (canManage) TvActionButton(
            text = stringResource(R.string.tvh_delete),
            onClick = { onDelete(entry) },
            enabled = !busy,
            modifier = (if (onEdit == null) initialFocusModifier.browseFocusTarget("autorec:${entry.uuid}") else Modifier).onFocusChanged { if (it.isFocused) onFocused() },
        )
    }
}

@Composable
private fun DvrRow(
    entry: TvhDvrEntry,
    completed: Boolean,
    failed: Boolean,
    art: LiveTvArt?,
    imageHeaders: Map<String, String>,
    onPrimary: () -> Unit,
    onInfo: () -> Unit,
    onFocused: () -> Unit,
    modifier: Modifier = Modifier,
    onEdit: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
    busy: Boolean = false,
) {
    var focused by remember { mutableStateOf(false) }
    var rowHasFocus by remember { mutableStateOf(false) }
    val rowShape = RoundedCornerShape(10.dp)
    // The actions are siblings of the clickable part, not inside it: D-pad Right searches beside
    // the focused surface, so buttons drawn inside its bounds could never be reached.
    Row(
        Modifier.fillMaxWidth()
            .mediaFocusMotion(rowHasFocus, focusedScale = 1.012f)
            .onFocusChanged { rowHasFocus = it.hasFocus }
            .background(if (rowHasFocus) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f) else MaterialTheme.colorScheme.surface.copy(alpha = 0.78f), rowShape)
            .animatedFocusBorder(
                focused = rowHasFocus, shape = rowShape,
                focusedColor = MaterialTheme.colorScheme.primary,
                unfocusedColor = Color.White.copy(alpha = 0.08f),
            )
            .padding(end = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Surface(onClick = onPrimary, colors = transparentSurfaceColors(), scale = noSurfaceScale(), shape = androidx.tv.material3.ClickableSurfaceDefaults.shape(shape = rowShape),
            modifier = modifier.weight(1f).browseFocusTarget(entry.uuid).activateOnTvKey(onClick = onPrimary).onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocused()
            }) {
            Row(
                Modifier.fillMaxWidth().padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                LiveTvArtBox(
                    art, entry.title, imageHeaders, Modifier.size(126.dp, 71.dp),
                    staggerUncached = true,
                    prioritizeUncached = rowHasFocus,
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        MetaBadge(
                            when {
                                com.ambient.tv.tvheadend.data.recordingWasAborted(entry.status) -> stringResource(R.string.tvh_aborted)
                                failed -> stringResource(R.string.tvh_failed)
                                completed -> stringResource(R.string.tvh_completed)
                                entry.isActivelyRecording() -> stringResource(R.string.tvh_recording_active)
                                else -> stringResource(R.string.tvh_scheduled)
                            },
                            emphasized = !completed || failed,
                        )
                        MarqueeTitle(entry.title, focused = focused, style = MaterialTheme.typography.titleMedium)
                    }
                    if (completed) com.ambient.tv.companion.PlaybackBadge(livePlaybackIndicator("recording", entry.uuid))
                    Text("${formatDateTime(entry.startEpochSeconds)} · ${entry.channelName}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    entry.description?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
            }
        }
        TvActionButton(text = stringResource(R.string.tvh_info), onClick = onInfo)
        if (onEdit != null) TvActionButton(text = stringResource(R.string.tvh_edit), onClick = onEdit, enabled = !busy)
        if (onDelete != null) TvActionButton(text = stringResource(R.string.tvh_delete), onClick = onDelete, enabled = !busy)
    }
}

/** Row art: programme images cropped, channel logos fitted on the dark plate. */
@Composable
internal fun LiveTvArtBox(
    art: LiveTvArt?, title: String, imageHeaders: Map<String, String>, modifier: Modifier,
    logoPadding: Dp = 10.dp,
    artworkPlaceholder: Boolean = true,
    cornerRadius: Dp = 9.dp,
    staggerUncached: Boolean = false,
    prioritizeUncached: Boolean = false,
) {
    Box(modifier.clip(RoundedCornerShape(cornerRadius)).background(Color.Black.copy(alpha = 0.36f)), contentAlignment = Alignment.Center) {
        if (art != null) ArtworkImage(
            model = art.url, title = title,
            modifier = if (art.logo) Modifier.fillMaxSize().padding(logoPadding) else Modifier.fillMaxSize(),
            contentScale = if (art.logo) ContentScale.Fit else ContentScale.Crop,
            headers = art.headers(imageHeaders),
            placeholder = artworkPlaceholder,
            staggerUncached = staggerUncached,
            prioritizeUncached = prioritizeUncached,
        )
    }
}

@Composable
private fun EventDialog(
    event: TvhEpgEvent,
    timer: TvhDvrEntry?,
    art: LiveTvArt?,
    imageHeaders: Map<String, String>,
    canWatch: Boolean,
    canRecord: Boolean,
    canRecordSeries: Boolean,
    busy: Boolean,
    message: OperationFeedback?,
    onDismiss: () -> Unit,
    onWatch: () -> Unit,
    onRecord: () -> Unit,
    onRecordSeries: () -> Unit,
    onCancel: () -> Unit,
    reminded: Boolean = false,
    canRemind: Boolean = false,
    onToggleReminder: () -> Unit = {},
    canWait: Boolean = false,
    connectionRequired: Boolean = false,
    retrying: Boolean = false,
    onRetry: () -> Unit = {},
) {
    var now by remember(event.eventId) { mutableLongStateOf(System.currentTimeMillis()) }
    var waiting by remember(event.eventId) { mutableStateOf(false) }
    var resumed by remember { mutableStateOf(false) }
    val latestWatch by rememberUpdatedState(onWatch)
    androidx.lifecycle.compose.LifecycleResumeEffect(event.eventId) {
        resumed = true
        onPauseOrDispose { resumed = false }
    }
    LaunchedEffect(event.eventId, event.startEpochSeconds, resumed) {
        if (!resumed) return@LaunchedEffect
        while (System.currentTimeMillis() / 1000 < event.startEpochSeconds) {
            now = System.currentTimeMillis()
            delay(1000)
        }
        now = System.currentTimeMillis()
    }
    LaunchedEffect(waiting, resumed, canWait, event.startEpochSeconds, event.stopEpochSeconds) {
        if (!waiting || !resumed || !canWait) return@LaunchedEffect
        delay((event.startEpochSeconds * 1000 - System.currentTimeMillis()).coerceAtLeast(0L))
        if (event.isLive(System.currentTimeMillis() / 1000)) latestWatch()
        waiting = false
    }
    val future = event.startEpochSeconds * 1000 > now
    val watchAvailable = canWatch || (canWait && event.isLive(now / 1000))
    val playing = livePlaybackIndicator("channel", event.channelUuid)
    val openCurrent = com.ambient.tv.companion.LocalOpenActivePlayback.current
    val initialFocus = remember(event.eventId) { FocusRequester() }
    var pending by rememberPendingAction(busy)
    LaunchedEffect(event.eventId) { delay(60); runBestEffort { initialFocus.requestFocus() } }
    AppDialog(
        onDismiss = onDismiss,
        title = event.title,
        hint = "${formatDateTime(event.startEpochSeconds)} – ${formatTime(event.stopEpochSeconds)}",
        captureInitialFocus = false,
        widthFraction = if (LocalHandheldUi.current) null else 0.56f,
        minWidth = deviceDp(620.dp, 0.dp),
        maxWidth = 860.dp,
        header = {
            Row(horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically) {
                if (!connectionRequired && event.isLive(System.currentTimeMillis() / 1000L)) MetaBadge(stringResource(R.string.tvh_live), emphasized = true)
                if (!connectionRequired && timer != null) MetaBadge(stringResource(R.string.tvh_recording), emphasized = true)
                Text(event.channelName, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        footer = {
            // One main action for the moment; the rarer ones sit behind "More" once there are
            // several, so the footer no longer shows up to seven buttons side by side.
            val handheld = LocalHandheldUi.current
            val canStartRecording = timer == null && canRecord
            val canStopRecording = timer != null && canRecord && timer.canDelete
            val recordActionFocusable = !busy && (canStartRecording || canStopRecording)
            val record: @Composable (Modifier) -> Unit = { modifier ->
                TvActionButton(text = stringResource(R.string.tvh_record), onClick = { pending = R.string.tvh_record; onRecord() },
                    enabled = !busy, loading = busy && pending == R.string.tvh_record, modifier = modifier)
            }
            val stopRecording: @Composable (Modifier) -> Unit = { modifier ->
                TvActionButton(text = stringResource(if (timer?.isActivelyRecording() == true) R.string.player_record_stop else R.string.tvh_cancel_recording),
                    onClick = onCancel, loading = busy, modifier = modifier)
            }
            val secondary = buildList<@Composable () -> Unit> {
                if (watchAvailable && canStartRecording) add { record(Modifier) }
                if (watchAvailable && canStopRecording) add { stopRecording(Modifier) }
                if (canStartRecording && canRecordSeries && !event.seriesLink.isNullOrBlank()) add {
                    TvActionButton(text = stringResource(R.string.tvh_record_series), onClick = { pending = R.string.tvh_record_series; onRecordSeries() },
                        enabled = !busy, loading = busy && pending == R.string.tvh_record_series)
                }
                if (canRemind || reminded) add {
                    TvActionButton(text = stringResource(if (reminded) R.string.reminder_remove else R.string.reminder_add),
                        onClick = onToggleReminder, selected = reminded)
                }
                if ((canWait && future) || waiting) add {
                    TvActionButton(text = stringResource(if (waiting) R.string.youtube_live_stop_waiting else R.string.youtube_live_wait),
                        onClick = { waiting = !waiting }, selected = waiting)
                }
            }
            // An active reminder or wait stays visible instead of hiding behind "More".
            var more by remember(event.eventId) { mutableStateOf(reminded || waiting) }
            if (connectionRequired) TvActionButton(text = stringResource(R.string.home_retry), onClick = onRetry,
                loading = retrying, enabled = !retrying, modifier = Modifier.focusRequester(initialFocus))
            if (watchAvailable) {
                TvActionButton(text = stringResource(if (playing != null) R.string.playback_open else R.string.tvh_watch),
                    onClick = { if (playing != null) openCurrent(playing) else onWatch() }, prominent = true,
                    modifier = Modifier.focusRequester(initialFocus))
            } else {
                val focus = if (!busy) Modifier.focusRequester(initialFocus) else Modifier
                if (canStartRecording) record(focus) else if (canStopRecording) stopRecording(focus)
            }
            if (secondary.size <= 1) secondary.forEach { it() } else {
                TvActionButton(text = stringResource(R.string.detail_more_actions), onClick = { more = !more }, selected = more)
                if (more) secondary.forEach { it() }
            }
            // The remote's Back key closes the dialog. Keep a button where there is no key
            // (handheld) or nothing else could take the focus.
            val nothingElseFocusable = !connectionRequired && !watchAvailable && !recordActionFocusable
            if (handheld || nothingElseFocusable) TvActionButton(text = stringResource(R.string.back), onClick = onDismiss,modifier = (if (nothingElseFocusable) Modifier.focusRequester(initialFocus) else Modifier).dialogFooterStart())
        },
    ) {
        if (connectionRequired) Text(stringResource(R.string.offline_browse_saved_body), style = MaterialTheme.typography.bodyMedium)
        com.ambient.tv.companion.PlaybackStatusSection(playing)
        com.ambient.tv.youtube.youtubeLiveCountdown(event.startEpochSeconds * 1000, now)?.let {
            Text(stringResource(R.string.youtube_live_countdown, it), style = MaterialTheme.typography.titleSmall)
        }
        art?.let { LiveTvArtBox(it, event.title, imageHeaders, Modifier.fillMaxWidth().height(200.dp)) }
        event.subtitle?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.titleSmall) }
        (event.description ?: event.summary)?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        message?.let { OperationFeedbackContent(it, Modifier.fillMaxWidth()) }
    }
}

@Composable
private fun RecordingDialog(
    entry: TvhDvrEntry,
    completed: Boolean,
    finished: Boolean,
    art: LiveTvArt?,
    imageHeaders: Map<String, String>,
    canPlay: Boolean,
    canManage: Boolean,
    canEdit: Boolean,
    onEdit: () -> Unit,
    busy: Boolean,
    message: OperationFeedback?,
    onDismiss: () -> Unit,
    onPlay: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit,
    connectionRequired: Boolean = false,
    retrying: Boolean = false,
    onRetry: () -> Unit = {},
) {
    val playing = livePlaybackIndicator("recording", entry.uuid)
    val openCurrent = com.ambient.tv.companion.LocalOpenActivePlayback.current
    val initialFocus = remember(entry.uuid) { FocusRequester() }
    LaunchedEffect(entry.uuid) { delay(60); runBestEffort { initialFocus.requestFocus() } }
    AppDialog(
        onDismiss = onDismiss,
        title = entry.title,
        hint = formatDateTime(entry.startEpochSeconds),
        captureInitialFocus = false,
        widthFraction = if (LocalHandheldUi.current) null else 0.56f,
        minWidth = deviceDp(600.dp, 0.dp),
        maxWidth = 820.dp,
        header = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                MetaBadge(stringResource(when {
                    com.ambient.tv.tvheadend.data.recordingWasAborted(entry.status) -> R.string.tvh_aborted
                    entry.scheduleStatus.equals("completedError", ignoreCase = true) ||
                        entry.scheduleStatus.equals("missed", ignoreCase = true) ||
                        entry.scheduleStatus.equals("invalid", ignoreCase = true) -> R.string.tvh_failed
                    completed -> R.string.tvh_completed
                    entry.isActivelyRecording() -> R.string.tvh_recording_active
                    else -> R.string.tvh_scheduled
                }), emphasized = !completed)
                Text(entry.channelName, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        footer = {
            if (connectionRequired) TvActionButton(text = stringResource(R.string.home_retry), onClick = onRetry,
                loading = retrying, enabled = !retrying, modifier = Modifier.focusRequester(initialFocus))
            if (finished) {
                if (canPlay) TvActionButton(text = stringResource(if (playing != null) R.string.playback_open else R.string.tvh_watch), onClick = { if (playing != null) openCurrent(playing) else onPlay() }, prominent = true, modifier = Modifier.focusRequester(initialFocus))
                if (canManage) TvActionButton(text = stringResource(R.string.tvh_delete_recording), onClick = onDelete, loading = busy, modifier = if (!canPlay && !busy) Modifier.focusRequester(initialFocus) else Modifier)
            } else {
                if (canEdit) TvActionButton(text = stringResource(R.string.tvh_edit), onClick = onEdit, enabled = !busy, modifier = if (!busy) Modifier.focusRequester(initialFocus) else Modifier)
                if (canManage) TvActionButton(text = stringResource(if (entry.isActivelyRecording()) R.string.player_record_stop else R.string.tvh_cancel_recording), onClick = onCancel, loading = busy, modifier = if (!canEdit && !busy) Modifier.focusRequester(initialFocus) else Modifier)
            }
            val actionTakesFocus = (finished && canPlay) || (!busy && (canManage || (canEdit && !finished)))
            // The remote's Back key closes the dialog; keep a button on handhelds or when
            // nothing else can take the focus.
            val backTakesFocus = !connectionRequired && !actionTakesFocus
            if (LocalHandheldUi.current || backTakesFocus) TvActionButton(text = stringResource(R.string.back), onClick = onDismiss,modifier = (if (backTakesFocus) Modifier.focusRequester(initialFocus) else Modifier).dialogFooterStart())
        },
    ) {
        if (connectionRequired) Text(stringResource(R.string.offline_browse_saved_body), style = MaterialTheme.typography.bodyMedium)
        com.ambient.tv.companion.PlaybackStatusSection(playing)
        art?.let { LiveTvArtBox(it, entry.title, imageHeaders, Modifier.fillMaxWidth().height(200.dp)) }
        entry.description?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        message?.let { OperationFeedbackContent(it, Modifier.fillMaxWidth()) }
    }
}

private fun formatTime(epochSeconds: Long): String = DateTimeFormatter.ofPattern("HH:mm")
    .withZone(ZoneId.systemDefault()).format(Instant.ofEpochSecond(epochSeconds))

private fun formatDateTime(epochSeconds: Long): String {
    val locale = java.util.Locale.getDefault(java.util.Locale.Category.FORMAT)
    return DateTimeFormatter.ofPattern(localizedDatePattern(locale, "EEEddMMHHmm", "EEE dd.MM. HH:mm"), locale)
        .withZone(ZoneId.systemDefault()).format(Instant.ofEpochSecond(epochSeconds))
}
