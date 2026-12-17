package com.ambient.tv.ui.home

import com.ambient.tv.ui.common.downIntoBrowseContent
import com.ambient.tv.ui.theme.animatedFocusBorder
import com.ambient.tv.ui.theme.screenGutter
import com.ambient.tv.ui.common.requestHeaders
import com.ambient.tv.ui.common.lineHeightDp
import coil3.request.crossfade
import com.ambient.tv.tvheadend.domain.TvhChannel
import com.ambient.tv.livetv.liveTvArtKey
import androidx.activity.compose.BackHandler
import com.ambient.tv.ui.mobile.LocalHandheldUi
import com.ambient.tv.ui.mobile.deviceDp

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.runtime.CompositionLocalProvider
import com.ambient.tv.ui.common.glideToItem
import com.ambient.tv.ui.common.ExplicitRowScrollSpec
import com.ambient.tv.ui.common.TvBringIntoViewSpec
import com.ambient.tv.ui.common.RowColumnFocus
import com.ambient.tv.ui.common.CyclicRowFocusKey
import com.ambient.tv.ui.common.logicalRowFocusKey
import com.ambient.tv.ui.common.rowColumnFocusNavigation
import com.ambient.tv.ui.common.rowColumnFocusWrapRight
import com.ambient.tv.ui.common.rowColumnFocusTarget
import com.ambient.tv.ui.common.browseFocusTarget
import com.ambient.tv.ui.common.claimBrowseStartupFocusOnInput
import com.ambient.tv.ui.common.collectAsCurrentState
import androidx.compose.ui.platform.LocalContext
import com.ambient.tv.ui.common.displayTitle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.ambient.tv.ui.performance.LocalPerformanceProfile

import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.border
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ViewList
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Tune
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import com.ambient.tv.ui.common.TvLazyColumn as LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import com.ambient.tv.ui.common.rememberBrowseListState as rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue

import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.ambient.tv.R
import com.ambient.tv.data.local.HomeRowDefinition
import com.ambient.tv.data.local.HomeHeroStyle
import com.ambient.tv.domain.model.MediaItem
import com.ambient.tv.ui.common.SoftViewChange
import com.ambient.tv.ui.common.ArtworkImage
import com.ambient.tv.ui.common.AppDialog
import com.ambient.tv.ui.common.acceleratedDpadNavigation
import com.ambient.tv.ui.common.activateOnTvKey
import com.ambient.tv.ui.common.ContentRatingBadge
import com.ambient.tv.ui.common.RatingScoreBadge
import com.ambient.tv.ui.common.ContentRow
import com.ambient.tv.ui.common.MarqueeTitle
import com.ambient.tv.ui.common.SkeletonRow
import com.ambient.tv.ui.common.MediaTileStyle
import com.ambient.tv.ui.common.StreamPropertyRow
import com.ambient.tv.ui.common.bringFocusedContextIntoView
import com.ambient.tv.ui.common.rememberRowCenteringState
import com.ambient.tv.ui.common.StatePanel
import com.ambient.tv.ui.common.ScreensaverArtworkRegistry
import com.ambient.tv.ui.common.TvActionButton
import com.ambient.tv.ui.common.formatDuration
import com.ambient.tv.ui.common.sanitizeUiErrorMessage
import com.ambient.tv.ui.common.rememberArtworkSampledAccent
import com.ambient.tv.ui.navigation.ReportSidebarContentReady
import com.ambient.tv.util.runBestEffort
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.collect

@Composable
fun HomeScreen(
    focusStateKey: String = "home",
    onOpenSettings: () -> Unit,
    /** Opens the system picker (initial setup) to add a first system. */
    onAddSystem: () -> Unit = onOpenSettings,
    onItemClick: (String) -> Unit,
    /** Uses SmartTube's existing details/play/ask setting and its source row queue. */
    onYouTubeVideoClick: (String, Long?) -> Unit = { videoId, _ -> onItemClick(HOME_YOUTUBE_ITEM_PREFIX + videoId) },
    /** TMDB's direct-play Home cards carry their exact source-row queue. */
    onTrailerVideoClick: (String, Long?) -> Unit = { videoId, _ -> onItemClick(HOME_TRAILER_ITEM_PREFIX + videoId) },
    /** A Telegram post of a Home row with the player queue token of that row (null: no queue). */
    onTelegramPostClick: (String, Long?) -> Unit = { key, _ -> onItemClick(key) },
    /** An X card of a Home row with the row's cards and where the row continues (page key, cursor). */
    onXClipClick: (String, List<MediaItem>, String, String?) -> Unit = { key, _, _, _ -> onItemClick(key) },
    /** Radio Home rows keep their own queue, instead of playing with a singleton station. */
    onRadioHomeStationClick: (HomeRadioPlaybackSelection) -> Unit = { selection ->
        onItemClick(com.ambient.tv.data.radio.RADIO_HOME_ITEM_PREFIX + selection.stationId)
    },
    onWatchLiveChannel: (TvhChannel) -> Unit = {},
    onOpenHomeContent: (HomeRowDefinition) -> Unit = {},
    /** System overview: the app home screen. Unused on the app home itself. */
    onOpenAppHome: () -> Unit = {},
    /** Root Back: focus sidebar like Files/Section. */
    onBack: (() -> Unit)? = null,
    plexOnly: Boolean = false,
    jellyfinOnly: Boolean = false,
    embyOnly: Boolean = false,
    myMediaOnly: Boolean = false,
    viewModel: HomeViewModel = hiltViewModel(),
    /** Contextual navigation for Library, Wake-on-LAN and the affected media provider. */
    onOpenRelevantSettings: (String) -> Unit = { onOpenSettings() },
    /** Game details remain reachable when the primary selection starts playback. */
    onGameInfo: ((String) -> Unit)? = null,
    onStartupReady: (() -> Unit)? = null,
) {
    val browseSession = com.ambient.tv.ui.common.BrowseStartupFocusSessions.generation
    val viewModelSession = remember(viewModel) { browseSession }
    val storedState = viewModel.uiState.collectAsCurrentState()
    val pendingYouTubeReturn = viewModel.pendingYouTubePlaybackReturn.collectAsCurrentState()
    val pendingTelegramReturn = viewModel.pendingTelegramPlaybackReturn.collectAsCurrentState()
    val pendingReturn = viewModel.pendingPlaybackReturn(focusStateKey, pendingYouTubeReturn, pendingTelegramReturn)
    val providerReturn = com.ambient.tv.ui.common.rememberPlaybackReturnOnEntry(pendingReturn) { it.key }
    val navigationReturn = com.ambient.tv.ui.common.rememberNavigationPlaybackReturn()
    val mediaReturn = remember(navigationReturn) {
        homeNavigationPlaybackReturn(storedState, navigationReturn, viewModel.navigationPlaybackRowId)
    }
    // The regular player that just closed outranks an older mini-player queue event.
    // A launcher restart replaces the root entry after composition. Its old ViewModel/return
    // can survive for that first frame, but must not override the new session's first tile.
    val entryReturn = if (viewModelSession != browseSession) null
        else if (navigationReturn != null) mediaReturn else providerReturn
    val preparedReturn = viewModel.preparePlaybackReturn(storedState, focusStateKey, entryReturn)
    val uiState = preparedReturn ?: storedState
    // Build the returned hero and row viewport together; entry commits this same snapshot.
    val heroContent: kotlinx.coroutines.flow.StateFlow<HomeHeroContent?> = if (preparedReturn != null) {
        remember(preparedReturn.playbackReturnToken, preparedReturn.hero) { MutableStateFlow(preparedReturn.hero) }
    } else viewModel.heroContent
    val wakeState by viewModel.startupWakeState.collectAsState()
    // Even with cached rows already visible, an app-scoped cold-start wake can still run.
    val canCancelStartupWake = wakeState.waking
    val refreshing by viewModel.refreshing.collectAsState()
    val homeHeroStyleKey = viewModel.homeHeroStyleKey
    val homeHeroIntensityPercent = viewModel.homeHeroIntensityPercent
    val homeHeroSpreadKey = viewModel.homeHeroSpreadKey
    // A retained row/card is a return address, not a cold-start landing. Until actual user
    // input, show the current first card even if cached Home state still had an old focus.
    val startupFocus = com.ambient.tv.ui.common.rememberBrowseStartupFocusGate(
        "home:$focusStateKey", explicitReturn = entryReturn != null,
    )
    val focusSnapshot = if (startupFocus.followsFirst(entryReturn != null))
        HomeFocusSnapshot(null, null)
    else preparedReturn?.let { HomeFocusSnapshot(it.focusedRatingKey, it.focusedRowId) }
        ?: viewModel.focusSnapshot()
    val activeDestination = com.ambient.tv.ui.common.isActiveNavigationDestination()
    var acceptedReturnKey by remember(focusStateKey, browseSession) { mutableStateOf<String?>(null) }
    androidx.compose.runtime.SideEffect {
        if (!activeDestination) acceptedReturnKey = null
        else if (entryReturn != null) acceptedReturnKey = entryReturn.key
    }
    val returnKey = if (activeDestination) entryReturn?.key ?: acceptedReturnKey else null
    val openItem: (String) -> Unit = remember(viewModel, onItemClick) {
        { key -> viewModel.captureFocusForReturn(); onItemClick(key) }
    }
    val openGameInfo: ((String) -> Unit)? = remember(viewModel, onGameInfo) {
        onGameInfo?.let { info -> { key -> viewModel.captureFocusForReturn(); info(key) } }
    }
    val watchLiveChannel: (String, TvhChannel) -> Unit = remember(viewModel, onWatchLiveChannel) {
        { rowId, channel -> viewModel.captureRowPlayback(rowId); onWatchLiveChannel(channel) }
    }
    val openHomeContent: (HomeRowDefinition) -> Unit = remember(viewModel, onOpenHomeContent) {
        { row -> viewModel.captureFocusForReturn(); onOpenHomeContent(row) }
    }
    val openSettings: () -> Unit = remember(viewModel, onOpenSettings) {
        { viewModel.captureFocusForReturn(); onOpenSettings() }
    }
    val openRelevantSettings: (String) -> Unit = remember(viewModel, onOpenRelevantSettings) {
        { category -> viewModel.captureFocusForReturn(); onOpenRelevantSettings(category) }
    }
    val refreshGeneration by viewModel.refreshGeneration.collectAsState()
    // Keep entrance work separate from the pinned hero overlap. The list is drawn once into
    // a display list; only the narrow top overlap uses an offscreen alpha mask.
    val entranceProgressProvider: () -> Float = remember { { 1f } }
    val parkInitialFocus = when (val state = uiState) {
        HomeUiState.LoadingLibrary, is HomeUiState.Waking -> true
        is HomeUiState.Loaded -> state.initialFocusTarget == HomeInitialFocusTarget.RESOLVING ||
            (state.loading && state.rowKeys.isEmpty())
        else -> false
    }
    if (onStartupReady != null && activeDestination && !parkInitialFocus) {
        androidx.compose.runtime.SideEffect(onStartupReady)
    }
    com.ambient.tv.ui.common.BrowseFocusContentIdentity((uiState as? HomeUiState.Loaded)?.playbackReturnRevision ?: 0,
        restoreInitialTarget = true)
    com.ambient.tv.ui.common.BrowseFocusInitialTarget(focusSnapshot.ratingKey, focusSnapshot.rowId)
    val playbackReturnController = com.ambient.tv.ui.common.rememberBrowsePlaybackReturn(
        returnKey,
        focusSnapshot.ratingKey?.let { com.ambient.tv.ui.common.BrowseFocusKey(focusSnapshot.rowId, it, content = true) },
        enabled = !parkInitialFocus,
    )
    // Only the handheld cancel button belongs to this content subtree. TV uses the global
    // wake action, which the shell can focus without treating Home's loading rows as ready.
    ReportSidebarContentReady(!parkInitialFocus || (LocalHandheldUi.current && canCancelStartupWake))
    val systemOverview = plexOnly || jellyfinOnly || embyOnly || myMediaOnly
    val overviewProvider = when {
        plexOnly -> "plex"
        jellyfinOnly -> "jellyfin"
        embyOnly -> "emby"
        myMediaOnly -> "mymedia"
        else -> null
    }
    // View mode, Home row order and hidden system rows may change while this screen survives.
    // Do not freeze their loading formats in remember(viewModel, provider).
    val loadingRowStyles = viewModel.loadingRowStyles(overviewProvider)
    val loadingRowsMonogram = viewModel.loadingRowsMonogram(overviewProvider)
    var showOverviewOptions by remember { mutableStateOf(false) }
    val overviewViewMode by viewModel.overviewViewMode.collectAsState()
    val overviewOptionsFocus = remember { FocusRequester() }
    var restoreOverviewOptionsFocus by remember { mutableStateOf(false) }
    // The Back button returns only after the outgoing right drawer finishes its slide.
    // Requesting focus synchronously inside onClose still targets the covered header.
    LaunchedEffect(showOverviewOptions, restoreOverviewOptionsFocus) {
        if (!showOverviewOptions && restoreOverviewOptionsFocus) {
            repeat(8) {
                androidx.compose.runtime.withFrameNanos { }
                if (runCatching { overviewOptionsFocus.requestFocus() }.getOrDefault(false)) {
                    restoreOverviewOptionsFocus = false
                    return@LaunchedEffect
                }
            }
            restoreOverviewOptionsFocus = false
        }
    }
    if (onBack != null) {
        BackHandler(enabled = !showOverviewOptions) {
            viewModel.captureFocusForReturn()
            onBack()
        }
    }
    com.ambient.tv.ui.common.RefreshOnEnterAndReconnect(
        viewModel.reconnectSources(plexOnly, jellyfinOnly, embyOnly, myMediaOnly),
        // A server that wakes up reloads its own rows; the rest of Home stays as it is.
        onReconnect = viewModel::reconnected,
    ) {
        viewModel.enter(
            plexOnly = plexOnly,
            jellyfinOnly = jellyfinOnly,
            embyOnly = embyOnly,
            myMediaOnly = myMediaOnly,
            focusStateKey = focusStateKey,
            playbackReturn = entryReturn,
        )
    }
    val entryRefreshGeneration = remember { refreshGeneration }
    LaunchedEffect(refreshGeneration) {
        if (refreshGeneration != entryRefreshGeneration) viewModel.refresh()
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner, viewModel.autoRefreshIntervalSeconds) {
        val seconds = viewModel.autoRefreshIntervalSeconds
        if (seconds > 0) lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                delay(seconds * 1_000L)
                viewModel.refresh()
            }
        }
    }
    LaunchedEffect(uiState) {
        val loaded = uiState as? HomeUiState.Loaded ?: return@LaunchedEffect
        ScreensaverArtworkRegistry.offerAll(
            loaded.rows.asSequence().flatMap { it.items.asSequence() }.take(20).map { it.landscapeArtUrl }.asIterable(),
        )
        ScreensaverArtworkRegistry.offerAll((loaded.liveTvItems + loaded.recentTvItems).map { it.event?.imageUrl ?: it.channel.iconUrl })
    }
    val sharedBackgroundArtwork = com.ambient.tv.ui.common.LocalHomeBackgroundArtwork.current
    LaunchedEffect(heroContent, sharedBackgroundArtwork) {
        heroContent.collect { hero ->
            sharedBackgroundArtwork?.value = hero
            ScreensaverArtworkRegistry.offer(hero?.artworkUrl, hero?.thumbnailUrl)
        }
    }

    LaunchedEffect(viewModel, lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            // Only sources whose server is reachable are re-read; recovery of an offline server
            // reloads Home through the reconnect path. Retries become rarer while Home stays open.
            var attempt = 0
            while (true) {
                delay(com.ambient.tv.ui.common.offlineRetryDelayMs(attempt))
                if (viewModel.retryOffline()) attempt++
            }
        }
    }

    // The overview's focus backdrop runs behind its header too, like the library pages: no dark
    // strip above the rows, the header actions sit on the artwork beside the title.
    val overviewRowsScrolling = remember { MutableStateFlow(false) }
    // Home and the system overviews keep a server's saved shelves while it is offline or waking
    // and mark them (row title, hero badge). The shared connection status stays independent.
    val offlineMarkers = rememberOfflineMarkers(
        (uiState as? HomeUiState.Loaded)?.savedLiveSources?.keys.orEmpty())
    Box(Modifier.fillMaxSize().claimBrowseStartupFocusOnInput(startupFocus)) {
        androidx.compose.runtime.CompositionLocalProvider(com.ambient.tv.ui.common.LocalOfflineMarkers provides offlineMarkers) {
    // TV: one backdrop for loading and loaded Home alike, so the start scene shown while rows
    // load does not fade out and back in when the first rows replace the placeholders.
    if (!LocalHandheldUi.current) HomeFocusBackdrop(heroContent, overviewRowsScrolling)
    Column(Modifier.fillMaxSize()) {
        if (!systemOverview) com.ambient.tv.update.UpdateHomeCard()
        val handheldHeader = LocalHandheldUi.current
        // Phones have no tall hero corner: reserve a real row so the configured clock
        // stays visible without covering the first cards or update notice.
        val networkIconVisible = com.ambient.tv.notifications.rememberNetworkIconVisible()
        if (!systemOverview && handheldHeader && (networkIconVisible || com.ambient.tv.ui.common.LocalClockSettings.current.onHome || com.ambient.tv.ui.weather.LocalWeatherPresentation.current.hasHeader)) {
            Box(Modifier.fillMaxWidth().padding(horizontal = screenGutter(), vertical = 8.dp)) {
                Row(Modifier.align(Alignment.TopEnd), verticalAlignment = Alignment.CenterVertically) {
                    val clockShown = com.ambient.tv.ui.common.LocalClockSettings.current.onHome ||
                        com.ambient.tv.ui.weather.LocalWeatherPresentation.current.hasHeader
                    com.ambient.tv.notifications.NetworkStatusIcon(clockShown = clockShown)
                    com.ambient.tv.ui.common.HeaderClock(showClock = com.ambient.tv.ui.common.LocalClockSettings.current.onHome)
                    com.ambient.tv.notifications.NetworkStatusIcon(slot = com.ambient.tv.data.local.ClockSettings.NETWORK_ICON_AFTER, clockShown = clockShown)
                }
            }
        }
        val overviewHeader: @Composable (Modifier) -> Unit = { headerModifier ->
            SystemOverviewHeader(
                system = when {
                    jellyfinOnly -> com.ambient.tv.ui.common.MediaSystem.JELLYFIN
                    embyOnly -> com.ambient.tv.ui.common.MediaSystem.EMBY
                    myMediaOnly -> com.ambient.tv.ui.common.MediaSystem.MY_MEDIA
                    else -> com.ambient.tv.ui.common.MediaSystem.PLEX
                },
                onOpenHome = {
                    viewModel.captureFocusForReturn()
                    onOpenAppHome()
                },
                onOpenOptions = { restoreOverviewOptionsFocus = true; showOverviewOptions = true },
                onRefresh = viewModel::reload,
                refreshing = refreshing,
                optionsModifier = Modifier.focusRequester(overviewOptionsFocus),
                modifier = headerModifier,
            )
        }
        // Handheld has no tall hero to float on: the header keeps its own line above the content.
        if (systemOverview && handheldHeader) overviewHeader(Modifier)
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
        // TV: the actions and clock stay put while loading and loaded, floating on the hero's
        // title line: the hero starts at the screen top like the app home's.
        if (systemOverview && !handheldHeader) overviewHeader(Modifier.align(Alignment.TopCenter).zIndex(2f))
            when (val state = uiState) {
                HomeUiState.NotConfigured -> NotConfiguredDialog(onAddSystem)
                // Connection progress is presented by the global, non-focusable notification host.
                HomeUiState.LoadingLibrary, is HomeUiState.Waking -> LoadingRows(loadingRowStyles, loadingRowsMonogram) {
                    // The screen-wide backdrop above already shows the start scene on TV.
                    HomeStartAmbient(heroContent, homeHeroStyleKey, homeHeroIntensityPercent, homeHeroSpreadKey,
                        drawBackdrop = false)
                }
                is HomeUiState.Loaded -> SoftViewChange(
                    if (systemOverview) overviewViewMode else Unit,
                    Modifier.fillMaxSize(),
                ) {
                    androidx.compose.runtime.key(browseSession) {
                    LibraryContent(
                        state = state,
                        loadingRowStyles = loadingRowStyles,
                        loadingRowsMonogram = loadingRowsMonogram,
                        heroContent = heroContent,
                        homeHeroStyleKey = homeHeroStyleKey,
                        homeHeroIntensityPercent = homeHeroIntensityPercent,
                        homeHeroSpreadKey = homeHeroSpreadKey,
                        focusSnapshot = focusSnapshot,
                        startupFocus = startupFocus,
                        onItemClick = openItem,
                        onGameInfo = openGameInfo,
                        // Monogram and X cards carry their row: Monogram as a player queue token,
                        // X as the row's cards and continuation.
                        onTelegramRowItemClick = { rowId, key ->
                            viewModel.captureFocusForReturn()
                            val xRow = if (com.ambient.tv.x.XKeys.owns(key)) viewModel.xRowContext(rowId) else null
                            if (xRow != null) onXClipClick(key, xRow.first, xRow.second, xRow.third)
                            else if (com.ambient.tv.x.XKeys.owns(key)) onItemClick(key)
                            else onTelegramPostClick(key, viewModel.telegramPlaybackToken(rowId, key))
                        },
                        onYouTubeHomeVideoClick = { videoId, rowId ->
                            viewModel.captureFocusForReturn()
                            onYouTubeVideoClick(videoId, viewModel.youtubePlaybackToken(rowId, videoId))
                        },
                        onTrailerHomeVideoClick = { videoId, rowId ->
                            viewModel.captureFocusForReturn()
                            onTrailerVideoClick(videoId, viewModel.trailerPlaybackToken(rowId, videoId))
                        },
                        onRadioHomeStationClick = { stationId, rowId, visibleIds ->
                            viewModel.captureRowPlayback(rowId)
                            onRadioHomeStationClick(HomeRadioPlaybackSelection(
                                rowId = rowId,
                                stationId = stationId,
                                stationIds = visibleIds,
                                cachedStations = viewModel.radioHomePlaybackStations(rowId),
                            ))
                        },
                        onItemFocused = viewModel::onItemFocused,
                        onOpenRelevantSettings = openRelevantSettings,
                        onWatchLiveChannel = watchLiveChannel,
                        onLiveTvFocused = viewModel::onLiveTvFocused,
                        onShortcutFocused = viewModel::onShortcutFocused,
                        onInitialFocusLanded = viewModel::releaseInitialFocus,
                        onOpenHomeContent = openHomeContent,
                        tvheadendImageHeaders = viewModel.tvheadendImageHeaders,
                        liveTvTitleArt = viewModel.liveTvTitleArt,
                        onLiveTvArtworkNeeded = viewModel::requestHomeLiveTvTitleArt,
                        entranceProgress = entranceProgressProvider,
                        externalBackdropScrolling = if (!LocalHandheldUi.current) overviewRowsScrolling else null,
                        returnToken = returnKey,
                        returnFocus = playbackReturnController,
                    )
                    }
                }
                is HomeUiState.Offline -> Centered {
                    ServerOfflineContent(state.serverName, viewModel::retry, onOpenSettings)
                }
                is HomeUiState.Error -> Centered {
                    ConnectionErrorContent(state.message, viewModel::retry, onOpenSettings)
                }
                is HomeUiState.WakeTimedOut -> Centered {
                    WakeTimeoutContent(state.serverName, viewModel::retry) {
                        // An overview knows which machine timed out. The global Home does not:
                        // do not guess a host from a renamed server label.
                        if (overviewProvider != null) openRelevantSettings("wake:$overviewProvider")
                        else openSettings()
                    }
                }
            }

        }
    }
        // The global compact status owns wake cancellation on TV and handhelds.
        // The app home has no header row: the clock floats where the library pages put it.
        val homeClockVisible = com.ambient.tv.ui.common.LocalClockSettings.current.onHome ||
            com.ambient.tv.ui.weather.LocalWeatherPresentation.current.hasHeader
        if (!systemOverview && !LocalHandheldUi.current && (homeClockVisible || com.ambient.tv.notifications.rememberNetworkIconVisible())) {
            // The network icon sits left of clock and weather. Up from the first row lands on it
            // (Home has no header actions); the ring of rows still wraps with Down at the end.
            Row(
                Modifier.align(Alignment.TopEnd).padding(top = com.ambient.tv.ui.common.PageHeaderTopTv, end = screenGutter()).zIndex(2f),
                verticalAlignment = Alignment.Top,
            ) {
                com.ambient.tv.notifications.NetworkStatusIcon(upTargetForRows = true, clockShown = homeClockVisible)
                if (homeClockVisible) {
                    androidx.compose.foundation.layout.Spacer(Modifier.width(com.ambient.tv.ui.common.HeaderActionClockGapTv))
                    com.ambient.tv.ui.common.HeaderClock(
                        leadingPadding = 0.dp,
                        showClock = com.ambient.tv.ui.common.LocalClockSettings.current.onHome,
                    )
                    com.ambient.tv.notifications.NetworkStatusIcon(Modifier.padding(start = 8.dp), upTargetForRows = true,
                        slot = com.ambient.tv.data.local.ClockSettings.NETWORK_ICON_AFTER)
                }
            }
        }
        if (showOverviewOptions) {
            com.ambient.tv.ui.common.RightPanelOverlay(onOutsideTap = { showOverviewOptions = false }) {
            Box(Modifier.align(Alignment.TopEnd)) {
                com.ambient.tv.ui.common.ViewOptionsPanel(
                    showDensity = false,
                    hint = stringResource(R.string.library_view),
                    views = listOf(
                        com.ambient.tv.ui.common.ViewOption(HomeRowDefinition.DISPLAY_POSTER, stringResource(R.string.settings_home_display_poster), com.ambient.tv.ui.common.ViewPreview.POSTER),
                        com.ambient.tv.ui.common.ViewOption(HomeRowDefinition.DISPLAY_LANDSCAPE, stringResource(R.string.settings_home_display_landscape), com.ambient.tv.ui.common.ViewPreview.LANDSCAPE),
                    ),
                    selectedView = overviewViewMode,
                    onView = viewModel::setOverviewViewMode,
                    gridColumns = 6,
                    listRows = 6,
                    onGridColumns = { _ -> },
                    onListRows = { _ -> },
                    onClose = { showOverviewOptions = false },
                )
            }
            }
        }
        }
    }
}

@Composable
internal fun SystemOverviewHeader(
    system: com.ambient.tv.ui.common.MediaSystem,
    onOpenHome: () -> Unit,
    onOpenOptions: () -> Unit,
    onRefresh: () -> Unit,
    refreshing: Boolean,
    optionsModifier: Modifier = Modifier,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth()
        // The header floats over the hero: geometric Down search may find only another
        // header button. SidebarContentEntry restores the *last focused control* (which
        // is now a header action), so do not use it here; enter a real content tile.
        .then(Modifier.downIntoBrowseContent())
        .padding(start = screenGutter(), end = screenGutter(), top = com.ambient.tv.ui.common.pageHeaderTop(24.dp), bottom = 10.dp)) {
        com.ambient.tv.ui.common.PageHeader(actions = { OverviewActions(onOpenHome, onRefresh, refreshing, onOpenOptions, optionsModifier) }) {
            // The hero's title shares this line on TV; handheld has no such hero.
            if (LocalHandheldUi.current) com.ambient.tv.ui.common.SystemPageTitle(system)
        }
    }
}

@Composable
private fun RowScope.OverviewActions(
    onOpenHome: () -> Unit,
    onRefresh: () -> Unit,
    refreshing: Boolean,
    onOpenOptions: () -> Unit,
    optionsModifier: Modifier,
) {
    com.ambient.tv.ui.common.TvChip(stringResource(R.string.nav_home), icon = Icons.Filled.Home, iconOnly = true, onClick = onOpenHome)
    com.ambient.tv.ui.common.TvChip(stringResource(R.string.action_reload), icon = Icons.Filled.Refresh, iconOnly = true, loading = refreshing, onClick = onRefresh)
    com.ambient.tv.ui.common.TvChip(stringResource(R.string.action_view), modifier = optionsModifier, icon = Icons.Filled.Tune, iconOnly = true, onClick = onOpenOptions)
}

/** Focus previews have their own state/draw layer, so their crossfade never invalidates rows. */
@Composable
internal fun HomeFocusBackdrop(heroContent: StateFlow<HomeHeroContent?>, rowsScrolling: StateFlow<Boolean> = RowsNeverScrolling) {
    if (com.ambient.tv.ui.player.LocalVisibleBackgroundVideo.current || !com.ambient.tv.ui.common.LocalFocusArtworkBackdrop.current) return
    var displayed by remember(heroContent) { mutableStateOf(heroContent.value) }
    LaunchedEffect(heroContent) {
        heroContent.collectLatest { hero ->
            // Do not decode every intermediate backdrop while a direction is held, and never
            // start the full-screen decode and fade while the rows glide to a new row.
            delay(250)
            awaitRowScrollSettled(rowsScrolling)
            displayed = hero
        }
    }
    val hero = displayed
    val background = MaterialTheme.colorScheme.background
    Box(Modifier.fillMaxSize().graphicsLayer()) {
        com.ambient.tv.ui.common.CrossfadeBackdropImage(
            model = hero?.artworkUrl?.takeUnless { hero.artworkIsLogo },
            contentDescription = null,
            headers = hero?.imageHeaders.orEmpty(),
            modifier = Modifier.fillMaxSize(),
            // Under the 78-94 % scrim half resolution looks the same with a quarter of the pixels.
            decodeSize = HomeBackdropDecodeSize,
        )
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(
            0f to background.copy(alpha = 0.78f),
            0.55f to background.copy(alpha = 0.82f),
            1f to background.copy(alpha = 0.94f),
        )))
    }
}

@Composable
private fun Centered(content: @Composable () -> Unit) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { content() }
}

@Composable
private fun NotConfiguredDialog(onAddSystem: () -> Unit) {
    AppDialog(
        onDismiss = onAddSystem,
        title = stringResource(R.string.home_not_configured),
        hint = stringResource(R.string.home_not_configured_body),
        footer = {
            TvActionButton(
                text = stringResource(R.string.settings_add_system),
                onClick = onAddSystem,
            )
        },
    )
}

/**
 * What a TV Home shows before its first rows are ready: the backdrop it opened on last time and
 * the hero light, both the very same layers the loaded Home draws, so the first rows simply
 * appear on an already living scene instead of replacing a grey placeholder page.
 */
@Composable
private fun HomeStartAmbient(
    heroContent: StateFlow<HomeHeroContent?>,
    heroStyleKey: String,
    intensityPercent: Int,
    spreadKey: String,
    drawBackdrop: Boolean,
) {
    if (drawBackdrop) HomeFocusBackdrop(heroContent)
    HomeHeroAmbient(heroContent, heroStyleKey, intensityPercent, spreadKey, Modifier.fillMaxSize())
}

@Composable
private fun LoadingRows(
    rowStyles: List<MediaTileStyle>,
    monogramRows: List<Boolean> = emptyList(),
    ambient: @Composable () -> Unit = {},
) {
    val styles = rowStyles.ifEmpty { listOf(MediaTileStyle.POSTER) }
    // Monogram rows render SmartTube-style MonogramMediaCards, not MediaTiles: use their placeholder.
    fun monogram(index: Int) = monogramRows.getOrElse(index) { false }
    if (LocalHandheldUi.current) {
        // On phones Home has no hero: placeholders start at the same top position as real rows.
        LazyColumn(
            allowUpExit = true,
            modifier = Modifier.fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 24.dp),
        ) {
            itemsIndexed(styles.take(3)) { index, style ->
                if (monogram(index)) com.ambient.tv.ui.common.MonogramSkeletonRow(Modifier.padding(top = 8.dp), itemCount = 7)
                else SkeletonRow(title = "", modifier = Modifier.padding(top = 8.dp), style = style, itemCount = 7)
            }
        }
        return
    }

    // TV: the actual Home shows just the active, enlarged row parked at the screen bottom.
    // Using the same composition locals and bottom anchor avoids both a size pop and a jump
    // when the first cached/provider row replaces its placeholder. The hero area carries the
    // ambient scene (last backdrop, hero light) instead of grey text placeholders.
    val heroHeight = homeHeroHeight()
    val viewport = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
    val rowScale = com.ambient.tv.ui.common.heroRowTileScale(viewport - homeRowParkOffset(heroHeight))
    Box(Modifier.fillMaxSize()) {
        ambient()
        CompositionLocalProvider(
            com.ambient.tv.ui.common.LocalHeroRowTiles provides true,
            com.ambient.tv.ui.common.LocalHeroRowTileScale provides rowScale,
        ) {
            if (monogram(0)) com.ambient.tv.ui.common.MonogramSkeletonRow(
                modifier = Modifier.align(Alignment.BottomStart).padding(bottom = HeroRowBottomMargin, top = 8.dp),
                itemCount = 7,
            ) else SkeletonRow(
                title = "",
                modifier = Modifier.align(Alignment.BottomStart).padding(bottom = HeroRowBottomMargin, top = 8.dp),
                style = styles.first(),
                itemCount = 7,
            )
        }
    }
}

@Composable
@OptIn(ExperimentalFoundationApi::class)
internal fun LibraryContent(
    state: HomeUiState.Loaded,
    loadingRowStyles: List<MediaTileStyle>,
    loadingRowsMonogram: List<Boolean> = emptyList(),
    heroContent: StateFlow<HomeHeroContent?>,
    homeHeroStyleKey: String,
    homeHeroIntensityPercent: Int,
    homeHeroSpreadKey: String,
    focusSnapshot: HomeFocusSnapshot,
    onItemClick: (String) -> Unit,
    onTelegramRowItemClick: (String, String) -> Unit = { _, key -> onItemClick(key) },
    onItemFocused: (String, MediaItem) -> Unit,
    onOpenRelevantSettings: (String) -> Unit,
    onWatchLiveChannel: (String, TvhChannel) -> Unit,
    onLiveTvFocused: (String, HomeLiveTvItem) -> Unit,
    onShortcutFocused: (HomeRowDefinition) -> Unit,
    onOpenHomeContent: (HomeRowDefinition) -> Unit,
    tvheadendImageHeaders: Map<String, String>,
    /** A row took focus on its own (e.g. the Live TV guide tile): the start focus has landed. */
    onInitialFocusLanded: () -> Unit = {},
    /** Only visible TVHeadend cards collect their matching title. No Home-wide artwork refresh. */
    liveTvTitleArt: StateFlow<Map<String, String>> = NoLiveTvTitleArt,
    onLiveTvArtworkNeeded: (String, kotlinx.coroutines.CoroutineScope) -> Unit = { _, _ -> },
    entranceProgress: () -> Float,
    /** Set when the caller draws the focus backdrop behind its own header; rows report scrolling to it. */
    externalBackdropScrolling: MutableStateFlow<Boolean>? = null,
    /** System overview: its page actions on the hero's title line instead of a header row. */
    heroTitleActions: (@Composable RowScope.() -> Unit)? = null,
    onYouTubeHomeVideoClick: (String, String) -> Unit = { videoId, _ ->
        onItemClick(HOME_YOUTUBE_ITEM_PREFIX + videoId)
    },
    onTrailerHomeVideoClick: (String, String) -> Unit = { videoId, _ ->
        onItemClick(HOME_TRAILER_ITEM_PREFIX + videoId)
    },
    onRadioHomeStationClick: (String, String, List<String>) -> Unit = { stationId, _, _ ->
        onItemClick(com.ambient.tv.data.radio.RADIO_HOME_ITEM_PREFIX + stationId)
    },
    returnToken: Any? = state.playbackReturnRevision.takeIf { it > 0 },
    returnFocus: com.ambient.tv.ui.common.BrowsePlaybackReturn? = null,
    startupFocus: com.ambient.tv.ui.common.BrowseStartupFocusGate? = null,
    onGameInfo: ((String) -> Unit)? = null,
) {
    // A pending focus target or connection must not keep an available cached shelf uncomposed.
    if (state.loading && state.rowKeys.isEmpty()) {
        LoadingRows(loadingRowStyles, loadingRowsMonogram) {
            HomeStartAmbient(heroContent, homeHeroStyleKey, homeHeroIntensityPercent, homeHeroSpreadKey,
                drawBackdrop = externalBackdropScrolling == null)
        }
        return
    }
    if (state.rowKeys.isEmpty()) {
        // The only home rows belonged to a server the user continued past: offer to reconnect
        // instead of claiming there are no libraries while other systems still work.
        val unreachableVm: UnreachableServerViewModel = hiltViewModel()
        val gate by unreachableVm.state.collectAsState()
        // Every failed service with its cause (rejected sign-in, missing VPN key, offline) and
        // the action that helps; the single-system page remains for an offline server without
        // a status row.
        val problemRows = rememberConnectionProblemRows()
        if (problemRows.isNotEmpty()) {
            ConnectionProblemsPage(problemRows, onOpenRelevantSettings)
            return
        }
        gate.offline.firstOrNull()?.let { system ->
            OfflineSystemPage(system, gate, { unreachableVm.retrySystem(system) }, { onOpenRelevantSettings("wake:$system") })
            return
        }
        Centered {
            com.ambient.tv.ui.common.BrowseStatusPanel(
                title = stringResource(R.string.home_library_empty),
                body = stringResource(R.string.home_library_empty_body),
                actionLabel = stringResource(R.string.nav_settings),
                onAction = { onOpenRelevantSettings("library") },
            )
        }
        return
    }

    val followFirstItem = startupFocus?.followsFirst(returnToken != null) == true

    if (LocalHandheldUi.current) {
        // Touch has no row-focus previews; the hero was redundant and consumed the first
        // viewport. Keep the regular row cards and their own labels/actions at the top.
        androidx.compose.runtime.key(state.playbackReturnRevision) {
        val listState = rememberLazyListState(initialFirstVisibleItemIndex = state.rowKeys.indexOf(focusSnapshot.rowId).coerceAtLeast(0))
        com.ambient.tv.ui.common.BrowseStartupViewport(listState, state.rowKeys, followFirstItem)
        com.ambient.tv.ui.common.ArtworkAheadRows(listState, rowModels = { index ->
            state.rowKeys.getOrNull(index)?.let { key -> state.rows.firstOrNull { it.id == key } }
                ?.let { homeRowEntryArtwork(it, startIndex = 0, handheld = true) }
        }) {
        LazyColumn(
            allowUpExit = true,
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 24.dp),
        ) {
            items(state.rowKeys, key = { it }) { rowKey ->
                when {
                    rowKey.startsWith(HOME_OFFLINE_ROW_PREFIX) -> HomeOfflineRow(
                        system = rowKey.removePrefix(HOME_OFFLINE_ROW_PREFIX),
                        columnFocus = null, rowKey = rowKey, onFocused = {},
                    )
                    rowKey in state.tvRows -> {
                        val recent = rowKey.startsWith("recent-tv")
                        HomeLiveTvRow(
                            items = state.tvRows[rowKey]?.items.orEmpty(),
                            title = state.tvRows[rowKey]?.title.orEmpty(),
                            imageHeaders = tvheadendImageHeaders,
                            liveTvTitleArt = liveTvTitleArt, onArtworkNeeded = onLiveTvArtworkNeeded,
                            onWatch = { onWatchLiveChannel(rowKey, it) },
                            requestInitialFocus = false,
                            onItemFocused = { onLiveTvFocused(rowKey, it) },
                            rowKey = rowKey,
                            restoreChannelKey = focusSnapshot.ratingKey.takeIf { rowKey == focusSnapshot.rowId && returnToken != null },
                            followFirstItem = followFirstItem,
                            onOpenChannels = if (recent) {
                                { onOpenHomeContent(homeTvShortcut(rowKey, "live")) }
                            } else null,
                        )
                    }
                    rowKey.startsWith("shortcut:") -> state.shortcuts.firstOrNull { "shortcut:${it.id}" == rowKey }?.let {
                        HomeShortcutRow(it, onOpenHomeContent, onShortcutFocused, requestInitialFocus = false)
                    }
                    else -> state.rows.firstOrNull { it.id == rowKey }?.let { row ->
                        ContentRow(row = row.withHomeYouTubeProgress().withOfflineTitle(), onItemClick = { item ->
                            val trailerId = homeTrailerVideoId(item.ratingKey)
                            val videoId = homeYouTubeVideoId(item.ratingKey)
                            if (trailerId != null) onTrailerHomeVideoClick(trailerId, row.id)
                            else if (videoId != null) onYouTubeHomeVideoClick(videoId, row.id)
                            else {
                                val radioId = homeRadioStationId(item.ratingKey)
                                if (radioId != null) {
                                    onRadioHomeStationClick(radioId, row.id,
                                        row.items.mapNotNull { homeRadioStationId(it.ratingKey) })
                                } else {
                                    if (item.ratingKey.startsWith(com.ambient.tv.data.telegram.TELEGRAM_MEDIA_PREFIX) ||
                                        com.ambient.tv.x.XKeys.owns(item.ratingKey))
                                        onTelegramRowItemClick(row.id, item.ratingKey)
                                    else onItemClick(item.ratingKey)
                                }
                            }
                        }, onItemFocused = { onItemFocused(row.id, it) },
                            onItemInfo = onGameInfo?.takeIf { row.id.startsWith("games.") || row.id.startsWith("romm.") }
                                ?.let { info -> { item -> info(item.ratingKey) } },
                            restoreRatingKey = focusSnapshot.ratingKey.takeIf { row.id == focusSnapshot.rowId },
                            followFirstItem = followFirstItem)
                    }
                }
            }
        }
        }
        }
        return
    }

    val performance = LocalPerformanceProfile.current
    // The focus light follows the parked Home row on television only.
    val focusTravel = remember { Animatable(0.24f) }
    val parkedTravel = 0.52f
    LaunchedEffect(focusSnapshot.rowId) {
        val row = focusSnapshot.rowId
        val target = if (row == null) 0.24f else parkedTravel
        if (row != null && focusTravel.value > 0.40f) focusTravel.animateTo(0.32f, tween(220))
        focusTravel.animateTo(target, tween(860, easing = FastOutSlowInEasing))
    }
    val travel = { focusTravel.value }

    // Rows always move behind the pinned hero. Full mode uses a true alpha mask; reduced mode
    // gets the same visual handoff from the hero's cheap opaque-to-transparent overlay.
    val maskRows = performance.allowRowFadeSaveLayer
    androidx.compose.runtime.key(state.playbackReturnRevision) {
    val returnTarget = focusSnapshot.ratingKey?.let {
        com.ambient.tv.ui.common.BrowseFocusKey(focusSnapshot.rowId, it, content = true)
    }
    com.ambient.tv.ui.common.BrowseFocusContentIdentity(state.playbackReturnRevision, restoreInitialTarget = true)
    com.ambient.tv.ui.common.BrowseFocusInitialTarget(focusSnapshot.ratingKey, focusSnapshot.rowId)
    val playbackReturn = returnFocus ?: com.ambient.tv.ui.common.rememberBrowsePlaybackReturn(returnToken, returnTarget)
    androidx.compose.foundation.layout.BoxWithConstraints(modifier = Modifier.fillMaxSize().then(playbackReturn.modifier)) {
        // Snapshot of rowListState.isScrollInProgress for the hero/backdrop collectors, which
        // must not read composition state (BrowseWorkBudget.scrolling is not observable).
        val rowsScrolling = externalBackdropScrolling ?: remember { MutableStateFlow(false) }
        if (externalBackdropScrolling == null) HomeFocusBackdrop(heroContent, rowsScrolling)
        HomeHeroAmbient(
            heroContent, homeHeroStyleKey, homeHeroIntensityPercent, homeHeroSpreadKey, Modifier.fillMaxSize(), rowsScrolling,
            focusTravel = travel,
        )
        // Only restore focus/scroll once per screen entry (e.g. returning from Detail),
        // captured from the key present when this composable first entered composition.
        // Rebinding this to the live state.focusedRatingKey instead would re-fire on every
        // ordinary focus move, and - whenever the same item also appears in another row
        // (e.g. "Recently Added" and "Continue Watching" both listing it) - would yank both
        // scroll position and D-pad focus into that other row mid-browse.
        val initialFocusKey = remember(state.playbackReturnRevision) {
            focusSnapshot.ratingKey?.takeIf { key ->
                homeFocusRowId(state.rows, state.tvRows, HomeFocusSnapshot(key, focusSnapshot.rowId)) != null
            }
        }
        val initialFocusRowId = remember(state.playbackReturnRevision) {
            homeFocusRowId(state.rows, state.tvRows, focusSnapshot)
        }
        var rowsHaveFocus by remember { mutableStateOf(false) }
        // Counts the moments the rows lose focus; a lost focus may need to be given back.
        val rowsFocusLost = remember { MutableStateFlow(0) }
        val refreshRecovery = remember(state.focusRecovery) { state.focusRecovery.takeIf { rowsHaveFocus } }

        // A fresh entry uses the first target from the completed initial load.
        var restoreArmed by remember(state.playbackReturnRevision) {
            mutableStateOf(initialFocusKey != null && state.initialFocusTarget == HomeInitialFocusTarget.NONE)
        }
        val restoreRowIndex = remember(state.rows, initialFocusRowId, initialFocusKey) {
            state.rows.indexOfFirst { row ->
                row.id == initialFocusRowId && initialFocusKey != null && row.items.any { initialFocusKey in it.allRatingKeys }
            }.takeIf { it >= 0 }
                ?: state.rows.indexOfFirst { row -> initialFocusKey != null && row.items.any { initialFocusKey in it.allRatingKeys } }
        }
        val restoreListIndex = state.rowKeys.indexOf(initialFocusRowId).coerceAtLeast(0)
        // Physical neighbours on each end let the first row follow the last by one ordinary
        // D-pad glide. Rebase to the identical middle-lap row once the transition has settled.
        val cyclicRows = remember(state.rowKeys) { cyclicHomeRows(state.rowKeys) }
        // Begin on the real first lap: its contentPadding parks the initial row below the hero.
        // The second and third laps have ordinary row geometry for seamless edge movement.
        val middleStart = 0
        val cyclicIndices = remember(cyclicRows) { cyclicRows.withIndex().associate { it.value to it.index } }
        val middleFirstKey = cyclicRows.getOrNull(middleStart)
        val middleLastKey = cyclicRows.getOrNull(middleStart + state.rowKeys.lastIndex)
        val heroHeight = homeHeroHeight()
        // Same line the first row already occupies. Later rows, including a short live row at
        // the bottom, must be able to reach it or the hero mask cuts them in half.
        val rowPark = homeRowParkOffset(heroHeight)
        val listViewport = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
        val density = LocalDensity.current
        val firstRowHeightKey = "home:${state.rowKeys.firstOrNull()}:${listViewport.value}"
        var firstRowHeight by remember(firstRowHeightKey) { mutableStateOf(HeroRowHeights[firstRowHeightKey]) }
        val bottomInsetPx = with(density) { HeroRowBottomMargin.roundToPx() }
        val focusedItemStillExists = focusSnapshot.ratingKey == null ||
            homeFocusRowId(state.rows, state.tvRows, focusSnapshot) != null
        // While the selection from before Detail is still waiting to be restored, a transient
        // row list without it must not pull focus to the first tile instead.
        val missingFocusFallback = if (!focusedItemStillExists && !restoreArmed) {
            state.rows.firstNotNullOfOrNull { row -> row.items.firstOrNull()?.let { row.id to it.ratingKey } }
        } else {
            null
        }
        val rowListState = com.ambient.tv.ui.common.rememberBrowseRowColumnState(
            initialFirstVisibleItemIndex = middleStart + if (restoreArmed) restoreListIndex else 0,
        )
        com.ambient.tv.ui.common.BrowseStartupViewport(rowListState, state.rowKeys, followFirstItem, firstIndex = middleStart)
        // Focus/progress/hero updates must not reconstruct every row's key list.
        val browseFocusRows = remember(state.rowKeys, state.rows, state.tvRows) {
            // Preserve first-match semantics even if a provider supplies duplicate row IDs.
            val mediaRowsById = HashMap<String, com.ambient.tv.ui.common.ContentRowData>(state.rows.size)
            state.rows.forEach { row -> mediaRowsById.putIfAbsent(row.id, row) }
            state.rowKeys.map { rowKey ->
                rowKey to when {
                    rowKey.startsWith(HOME_OFFLINE_ROW_PREFIX) -> listOf(rowKey.removePrefix(HOME_OFFLINE_ROW_PREFIX))
                    rowKey in state.tvRows -> listOf(if (rowKey.startsWith("recent-tv")) ChannelsTileKey else GuideTileKey) +
                        state.tvRows[rowKey]?.items.orEmpty().map { "${it.channel.sourceId}:${it.channel.uuid}" }
                    rowKey.startsWith("shortcut:") -> listOf(rowKey.removePrefix("shortcut:"))
                    else -> mediaRowsById[rowKey]?.items.orEmpty().map { it.ratingKey }
                }
            }
        }
        com.ambient.tv.ui.common.RegisterBrowseFocusRows(rowListState, browseFocusRows, firstIndex = middleStart)
        val initialRow = state.rows.getOrNull(restoreRowIndex)
        // Seed the first actual tile before the sidebar's first focus handoff, not after it.
        // Cached startup state may still contain yesterday's focused key in Loaded.
        val firstStartupKey = startupFocus?.takeIf { it.followsFirst(returnToken != null) }
            ?.let { homeFirstBrowseFocusKey(state) }
        val initialItemKey = (firstStartupKey?.item as? String)
            ?: initialRow?.items?.firstOrNull { initialFocusKey != null && initialFocusKey in it.allRatingKeys }?.ratingKey
            ?: initialFocusKey.takeIf { initialFocusRowId in state.tvRows }
        val resolvedInitialRow = (firstStartupKey?.row as? String) ?: initialFocusRowId
        com.ambient.tv.ui.common.BrowseFocusContentIdentity(state.playbackReturnRevision, restoreInitialTarget = true)
        com.ambient.tv.ui.common.BrowseFocusInitialTarget(
            initialItemKey,
            resolvedInitialRow,
        )
        startupFocus?.let { gate ->
            com.ambient.tv.ui.common.BrowseStartupFollowFirst(
                gate = gate,
                target = homeFirstBrowseFocusKey(state),
                explicitReturn = returnToken != null,
                enabled = true,
            )
        }
        val browseFocus = com.ambient.tv.ui.common.LocalBrowseFocusReturnState.current
        LaunchedEffect(rowListState) {
            snapshotFlow { rowListState.isScrollInProgress }.collect { rowsScrolling.value = it }
        }
        LaunchedEffect(refreshRecovery) {
            val index = state.rowKeys.indexOf(refreshRecovery?.rowId)
            if (index >= 0 && rowListState.layoutInfo.visibleItemsInfo.none { it.index == middleStart + index })
                rowListState.scrollToItem(middleStart + index)
        }
        // Every row type is parked directly below the pinned hero, where the first row rests;
        // a plain bring-into-view would count the hero-covered top as visible and park the
        // row's heading behind the banner.
        val rowCentering = rememberRowCenteringState(rowListState)
        val rowCenteringGate = remember(rowListState) { com.ambient.tv.ui.common.RowFocusCenteringGate() }
        val columnFocus = com.ambient.tv.ui.common.rememberRowColumnFocus()
        if (followFirstItem) state.rowKeys.forEach(columnFocus::forget)
        // Survives a live row leaving the lazy list, so the first entry of this visit
        // still starts on card 0 after the row is scrolled away and back.
        val liveRowEntry = remember { LiveRowEntry() }
        val glideWrap = !com.ambient.tv.ui.performance.LocalPerformanceProfile.current.reducedEffects
        val centeredRowKey = remember { MutableStateFlow<CyclicRowFocusKey?>(null) }
        var returningRow by remember { mutableStateOf(returnToken != null) }
        // Keep active-row visual state out of the parent composition. Each row's tiny layer
        // modifier observes this state independently, so a vertical focus change cannot rebuild
        // the whole Home row column.
        val activeRowKey = remember(state.playbackReturnRevision) {
            mutableStateOf(cyclicRows.getOrNull(middleStart + if (restoreArmed) restoreListIndex else 0))
        }
        // Covers the few frames between scroll completion and the target tile taking focus.
        // Read only from draw/layer lambdas below.
        val pendingVisualRow = remember { mutableStateOf<CyclicRowFocusKey?>(null) }
        // Keep identities, not indices: Live TV and other background rows can be inserted or
        // removed while a lazy column is settling. An old index may then identify a different row.
        val focusedRowKey = remember { mutableStateOf<CyclicRowFocusKey?>(null) }
        val heroClipPx = with(density) { (heroHeight.toPx() * .96f).toInt() }
        val visualRowKeys = remember(cyclicRows) { cyclicRows.mapTo(hashSetOf(), ::homePhysicalRowKey) }
        val visibleHeroRow = remember(rowListState, cyclicIndices, visualRowKeys, heroClipPx) {
            derivedStateOf {
                val preferred = listOfNotNull(pendingVisualRow.value, focusedRowKey.value, activeRowKey.value)
                    .firstOrNull { it in cyclicIndices }?.let(::homePhysicalRowKey)
                val layout = rowListState.layoutInfo
                // Lazy item offsets are relative to the content origin, not to the screen.
                // Keep the outgoing row visible until the incoming row actually reaches the
                // unmasked viewport. This matters when a live shelf has a different height.
                homeVisibleHeroRow(
                    preferred,
                    layout.visibleItemsInfo.mapNotNull { item ->
                        val key = item.key as? String ?: return@mapNotNull null
                        if (key !in visualRowKeys) null else HomeHeroRowBounds(key, item.offset, item.size)
                    },
                    layout.viewportStartOffset + heroClipPx,
                    layout.viewportEndOffset,
                )
            }
        }
        LaunchedEffect(rowListState) {
            // A vertical move that never lands (target row not focusable in time) must not
            // keep its destination as the only visible row forever.
            snapshotFlow { pendingVisualRow.value }.collectLatest { pending ->
                if (pending == null) return@collectLatest
                delay(250)
                snapshotFlow { rowListState.isScrollInProgress }.first { !it }
                delay(600)
                if (pendingVisualRow.value == pending) pendingVisualRow.value = null
            }
        }
        LaunchedEffect(restoreArmed, state.rowKeys) {
            if (restoreArmed && initialFocusRowId in state.rowKeys) {
                rowListState.scrollToItem(middleStart + restoreListIndex)
            }
        }
        LaunchedEffect(state.initialFocusTarget, state.rowKeys.firstOrNull()) {
            if (state.initialFocusTarget != HomeInitialFocusTarget.NONE &&
                rowListState.firstVisibleItemIndex != middleStart) {
                rowListState.scrollToItem(middleStart)
            }
        }
        LaunchedEffect(centeredRowKey, state.rowKeys, rowListState) {
            // Row-entry events do not invalidate the whole Home composition.
            centeredRowKey.collectLatest { candidate ->
                val key = candidate ?: return@collectLatest
                // Ignore an old row grabbing focus during a rapid D-pad retarget; its
                // centering request must not cancel the glide to the new destination.
                val pending = pendingVisualRow.value
                if (pending != null && pending != key) return@collectLatest
                val index = cyclicIndices[key] ?: return@collectLatest
                val alreadyCentered = rowCenteringGate.consume(key)
                activeRowKey.value = key
                if (pending == key) {
                    pendingVisualRow.value = null
                    // Focus arrives while the D-pad glide is still running; it centers the row.
                    // A D-pad move ends a playback return like a settled one would below.
                    if (rowListState.isScrollInProgress) {
                        if (key.logical == initialFocusRowId || !playbackReturn.pending) returningRow = false
                        return@collectLatest
                    }
                }
                // The return viewport is already placed at its initial row before drawing.
                // Do not start a centering glide as that same row receives its first focus.
                if (returningRow && key.logical == initialFocusRowId) {
                    returningRow = false
                    return@collectLatest
                }
                // A retained live row may never send a new entry event. Once its return has
                // finished, an ordinary Up/Down must still center whichever row takes focus.
                if (playbackReturn.pending) return@collectLatest
                returningRow = false
                if (!alreadyCentered) {
                    rowCentering.centerItem(index, bottomInset = bottomInsetPx)
                }
            }
        }
        // Keep the physical list bounded even after many laps. Rebase only after a D-pad
        // glide settles; the matching rows in later laps have identical measured geometry.
        // Scroll and hand focus to the same logical tile without drawing a backwards journey.
        val cyclicDestinationActive = com.ambient.tv.ui.common.isActiveNavigationDestination()
        // Fresh data can replace the focused tile (cached "recently added" -> new list) or its
        // row. Compose then drops focus entirely and the D-pad does nothing until Back opens the
        // menu. Give focus back to that row's entry tile, or to the row on screen, at once. A move
        // to the menu keeps the last tile composed and is left alone.
        val currentCyclicRows by androidx.compose.runtime.rememberUpdatedState(cyclicRows)
        LaunchedEffect(columnFocus, cyclicDestinationActive) {
            if (!cyclicDestinationActive) return@LaunchedEffect
            rowsFocusLost.collect { lost ->
                if (lost == 0) return@collect
                withFrameNanos { }
                val removedRow = columnFocus.consumeRemovedFocus() ?: return@collect
                repeat(12) {
                    withFrameNanos { }
                    if (rowsHaveFocus) return@collect
                    val rows = currentCyclicRows
                    val candidates = listOfNotNull(
                        (removedRow as? CyclicRowFocusKey)?.takeIf { it in rows },
                        focusedRowKey.value, activeRowKey.value,
                        rows.getOrNull(rowListState.firstVisibleItemIndex),
                    ).distinct()
                    if (candidates.any { columnFocus.focusEntry(it) }) return@collect
                }
            }
        }
        LaunchedEffect(rowListState, columnFocus, cyclicRows, cyclicDestinationActive) {
            if (!cyclicDestinationActive) return@LaunchedEffect
            snapshotFlow {
                Triple(focusedRowKey.value, rowListState.isScrollInProgress, pendingVisualRow.value)
            }.collect { (focused, scrolling, pending) ->
                val source = focused ?: return@collect
                if (scrolling || pending != null || source.lap < HOME_CYCLIC_REBASE_LAP + 2) return@collect
                delay(64L)
                if (focusedRowKey.value != source || rowListState.isScrollInProgress ||
                    pendingVisualRow.value != null) return@collect
                val first = rowListState.firstVisibleItemIndex
                val targetFirst = cyclicHomeRebaseViewportIndex(first, state.rowKeys.size, source.lap)
                    ?: return@collect
                val targetRow = CyclicRowFocusKey(source.logical, HOME_CYCLIC_REBASE_LAP)
                if (targetRow !in cyclicIndices) return@collect
                rowCenteringGate.markCentered(targetRow)
                rowListState.scrollToItem(targetFirst, rowListState.firstVisibleItemScrollOffset)
                activeRowKey.value = targetRow
                // Focus target is created lazily after the snap. The original physical tile
                // may have left composition, so keep the request bounded to a few frames.
                repeat(12) {
                    withFrameNanos { }
                    if (columnFocus.focusEntry(targetRow)) return@collect
                }
            }
        }
        // The row the next vertical move brings in loads its visible cards ahead.
        com.ambient.tv.ui.common.ArtworkAheadRows(rowListState, rowModels = { index ->
            val physicalKey = cyclicRows.getOrNull(index) ?: return@ArtworkAheadRows null
            val row = state.rows.firstOrNull { it.id == physicalKey.logical } ?: return@ArtworkAheadRows null
            val remembered = columnFocus.rememberedItem(physicalKey)
            val start = (row.items.indexOfFirst { it.ratingKey == remembered } - 1).coerceAtLeast(0)
            homeRowEntryArtwork(row, start, handheld = false)
        }) {
        CompositionLocalProvider(
            LocalBringIntoViewSpec provides ExplicitRowScrollSpec,
            com.ambient.tv.ui.common.LocalHeroRowTiles provides true,
            com.ambient.tv.ui.common.LocalHeroRowTileScale provides com.ambient.tv.ui.common.heroRowTileScale(listViewport - rowPark),
        ) {
            LazyColumn(
                allowUpExit = true,
                state = rowListState,
                modifier = Modifier.onFocusChanged {
                    if (rowsHaveFocus && !it.hasFocus) rowsFocusLost.value++
                    rowsHaveFocus = it.hasFocus
                }.then(Modifier
                    .fillMaxSize()
                    .rowColumnFocusWrapRight(columnFocus)
                    .rowColumnFocusNavigation(
                        columnFocus,
                        scrollToTop = {
                            rowCenteringGate.beginMove()
                            if (state.rowKeys.size < 2) {
                                pendingVisualRow.value = middleFirstKey
                                rowListState.glideToItem(glideWrap, middleStart)
                            } else {
                                // Only reached after the last physical lap. Instantly move
                                // the identical viewport back to a safe lap, then animate the
                                // next row normally. Never show a scroll back to the top.
                                val currentFirst = rowListState.firstVisibleItemIndex
                                val rebased = cyclicHomeRebaseViewportIndex(
                                    currentFirst, state.rowKeys.size, cyclicRows.last().lap,
                                )
                                val offset = rowListState.firstVisibleItemScrollOffset
                                if (rebased != null) rowListState.scrollToItem(rebased, offset)
                                val target = CyclicRowFocusKey(
                                    state.rowKeys.first(), HOME_CYCLIC_REBASE_LAP + 1,
                                )
                                pendingVisualRow.value = target
                                val index = cyclicIndices[target] ?: return@rowColumnFocusNavigation
                                rowCentering.centerItem(index, bottomInset = bottomInsetPx)
                                rowCenteringGate.markCentered(target)
                            }
                        },
                        scrollToBottom = {
                            rowCenteringGate.beginMove()
                            pendingVisualRow.value = middleLastKey
                            rowListState.glideToItem(glideWrap, middleStart + state.rowKeys.lastIndex)
                        },
                        scrollToRow = { rowKey ->
                            rowCenteringGate.beginMove()
                            pendingVisualRow.value = rowKey as? CyclicRowFocusKey
                            val index = cyclicIndices[rowKey] ?: -1
                            if (index >= 0) {
                                rowCentering.centerItem(index, bottomInset = bottomInsetPx)
                                rowCenteringGate.markCentered(rowKey)
                            }
                        },
                        focusBeforeScroll = true,
                        upExitAt = { key ->
                            (key as? CyclicRowFocusKey)?.logical == state.rowKeys.firstOrNull()
                        },
                        wrapDownTarget = {
                            if (state.rowKeys.size < 2) middleFirstKey
                            else CyclicRowFocusKey(state.rowKeys.first(), HOME_CYCLIC_REBASE_LAP + 1)
                        },
                    ) { cyclicRows }
                    .clipToBounds()
                    .acceleratedDpadNavigation()
                    .fadeRowsBehindHomeHero(maskRows, heroHeight) {
                        rowListState.isScrollInProgress || pendingVisualRow.value != null
                    }
                    .graphicsLayer {
                        val progress = entrancePhase(entranceProgress(), 0.24f, 1f)
                        // Hidden for the one frame before the first row is measured (first open only;
                        // a list restored further down never composes row 0 and shows at once).
                        alpha = if (firstRowHeight == null && rowListState.firstVisibleItemIndex == middleStart) 0f else progress
                        translationY = (1f - progress) * 28.dp.toPx()
                    }),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(
                    top = heroRowsTopPadding(listViewport, firstRowHeight, rowPark),
                    bottom = HeroRowBottomMargin,
                ),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                itemsIndexed(cyclicRows, key = { _, key -> homePhysicalRowKey(key) }, contentType = { _, key ->
                    when {
                        key.logical in state.tvRows -> "live-tv-row"
                        key.logical.startsWith("shortcut:") || key.logical.startsWith(HOME_OFFLINE_ROW_PREFIX) -> "shortcut-row"
                        else -> "media-row"
                    }
                }) { rowIndex, physicalKey ->
                    val rowKey = physicalKey.logical
                    val visualKey = homePhysicalRowKey(physicalKey)
                    Box(Modifier.onFocusChanged {
                        if (it.hasFocus) {
                            focusedRowKey.value = physicalKey
                            // Also what stays visible once focus moves on to the sidebar.
                            if (pendingVisualRow.value == null) activeRowKey.value = physicalKey
                        } else if (focusedRowKey.value == physicalKey) focusedRowKey.value = null
                    }.graphicsLayer {
                        // Only the draw layer observes scroll geometry; no row recomposition.
                        alpha = if (visibleHeroRow.value == visualKey) 1f else 0f
                    }.then(
                        if (rowIndex == middleStart) Modifier.onSizeChanged {
                            val height = with(density) { it.height.toDp() }
                            firstRowHeight = height
                            HeroRowHeights[firstRowHeightKey] = height
                        } else Modifier,
                    )) {
                    when {
                        rowKey.startsWith(HOME_OFFLINE_ROW_PREFIX) -> HomeOfflineRow(
                            system = rowKey.removePrefix(HOME_OFFLINE_ROW_PREFIX),
                            columnFocus = columnFocus,
                            rowKey = physicalKey,
                            onFocused = { restoreArmed = false; centeredRowKey.value = physicalKey },
                        )
                        rowKey in state.tvRows -> {
                            val recent = rowKey.startsWith("recent-tv")
                            HomeLiveTvRow(
                                items = state.tvRows[rowKey]?.items.orEmpty(),
                                title = state.tvRows[rowKey]?.title.orEmpty(),
                                imageHeaders = tvheadendImageHeaders,
                                liveTvTitleArt = liveTvTitleArt, onArtworkNeeded = onLiveTvArtworkNeeded,
                                onWatch = { onWatchLiveChannel(rowKey, it) },
                                requestInitialFocus = rowIndex == middleStart && state.initialFocusTarget ==
                                    if (recent) HomeInitialFocusTarget.RECENT_TV else HomeInitialFocusTarget.LIVE_TV,
                                onRowFocused = {
                                    restoreArmed = false
                                    centeredRowKey.value = physicalKey
                                    // The guide/channels tile reports no item: still, the start
                                    // focus has landed and later rows must not pull it away.
                                    onInitialFocusLanded()
                                },
                                onItemFocused = { onLiveTvFocused(rowKey, it) },
                                bringContextIntoView = false,
                                columnFocus = columnFocus,
                                rowKey = physicalKey,
                                restoreChannelKey = initialFocusKey.takeIf { rowIndex < state.rowKeys.size && rowKey == initialFocusRowId && returnToken != null },
                                followFirstItem = followFirstItem && rowIndex < state.rowKeys.size,
                                onOpenChannels = if (recent) {
                                    { onOpenHomeContent(homeTvShortcut(rowKey, "live")) }
                                } else null,
                                onOpenGuide = if (recent) null else {
                                    { onOpenHomeContent(homeTvShortcut(rowKey, "guide")) }
                                },
                                entry = liveRowEntry,
                            )
                        }
                        else -> if (rowKey.startsWith("shortcut:")) {
                            state.shortcuts.firstOrNull { "shortcut:${it.id}" == rowKey }?.let { shortcut ->
                                HomeShortcutRow(shortcut, onOpenHomeContent, { row ->
                                    restoreArmed = false
                                    centeredRowKey.value = physicalKey
                                    onShortcutFocused(row)
                                },
                                    requestInitialFocus = rowIndex == middleStart && state.initialFocusTarget == HomeInitialFocusTarget.SHORTCUT,
                                    columnFocus = columnFocus, rowKey = physicalKey)
                            }
                        } else {
                            val index = state.rows.indexOfFirst { it.id == rowKey }
                            state.rows.getOrNull(index)?.let { row ->
                                ContentRow(
                                    row = row.withHomeYouTubeProgress().withOfflineTitle(),
                                    onItemInfo = onGameInfo?.takeIf { row.id.startsWith("games.") || row.id.startsWith("romm.") }
                                        ?.let { info -> { item -> info(item.ratingKey) } },
                                    onItemClick = { item ->
                                        val trailerId = homeTrailerVideoId(item.ratingKey)
                                        val videoId = homeYouTubeVideoId(item.ratingKey)
                                        if (trailerId != null) onTrailerHomeVideoClick(trailerId, row.id)
                                        else if (videoId != null) onYouTubeHomeVideoClick(videoId, row.id)
                                        else {
                                            val radioId = homeRadioStationId(item.ratingKey)
                                            if (radioId != null) {
                                                onRadioHomeStationClick(radioId, row.id,
                                                    row.items.mapNotNull { homeRadioStationId(it.ratingKey) })
                                            } else {
                                                if (item.ratingKey.startsWith(com.ambient.tv.data.telegram.TELEGRAM_MEDIA_PREFIX) ||
                                                    com.ambient.tv.x.XKeys.owns(item.ratingKey))
                                                    onTelegramRowItemClick(row.id, item.ratingKey)
                                                else onItemClick(item.ratingKey)
                                            }
                                        }
                                    },
                                    onItemFocused = { item ->
                                        // A transient old tile can take focus before the return owner
                                        // finishes laying out the newly played item.
                                        if (state.playbackReturnRevision == 0 ||
                                            (row.id == initialFocusRowId && initialFocusKey != null && initialFocusKey in item.allRatingKeys)) restoreArmed = false
                                        onItemFocused(row.id, item)
                                    },
                                    onRowFocused = { centeredRowKey.value = physicalKey },
                                    columnFocus = columnFocus,
                                    columnRowKey = physicalKey,
                                    restoreRatingKey = when {
                                        rowIndex >= state.rowKeys.size -> null
                                        refreshRecovery?.rowId == row.id -> refreshRecovery.ratingKey
                                        state.initialFocusTarget == HomeInitialFocusTarget.CONTENT ->
                                        focusSnapshot.ratingKey.takeIf { row.id == focusSnapshot.rowId }
                                        restoreArmed && index == restoreRowIndex -> initialFocusKey
                                        missingFocusFallback?.first == row.id -> missingFocusFallback.second
                                        else -> null
                                    },
                                    followFirstItem = followFirstItem && rowIndex < state.rowKeys.size,
                                )
                            }
                        }
                    }
                    }
                }
            }
        }
        }

        HomeHero(
            heroContent = heroContent,
            heroStyleKey = homeHeroStyleKey,
            intensityPercent = homeHeroIntensityPercent,
            spreadKey = homeHeroSpreadKey,
            entranceProgress = entranceProgress,
            drawAmbient = false,
            rowsScrolling = rowsScrolling,
            height = heroHeight,
            titleActions = heroTitleActions,
            atScreenTop = true,
            // The overview's floating actions and clock, or the app home's clock.
            clockCorner = externalBackdropScrolling != null || com.ambient.tv.ui.common.LocalClockSettings.current.onHome || com.ambient.tv.ui.weather.LocalWeatherPresentation.current.hasHeader,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .zIndex(1f),
        )
    }
    }
}

/**
 * Home has media, TV, shortcuts and offline rows. Every first-card target must agree with
 * RegisterBrowseFocusRows, including the leading guide/channels card of a live row. Using
 * the displayed rowKeys (rather than provider response order) also handles a newly inserted
 * row above the cached first row.
 */
internal fun homeFirstBrowseFocusKey(state: HomeUiState.Loaded): com.ambient.tv.ui.common.BrowseFocusKey? {
    for (rowKey in state.rowKeys) {
        val itemKey: String? = when {
            rowKey.startsWith(HOME_OFFLINE_ROW_PREFIX) -> rowKey.removePrefix(HOME_OFFLINE_ROW_PREFIX)
            rowKey in state.tvRows -> if (rowKey.startsWith("recent-tv")) ChannelsTileKey else GuideTileKey
            rowKey.startsWith("shortcut:") -> rowKey.removePrefix("shortcut:")
            else -> state.rows.firstOrNull { it.id == rowKey }?.items?.firstOrNull()?.ratingKey
        }
        if (itemKey != null) return com.ambient.tv.ui.common.BrowseFocusKey(rowKey, itemKey, true)
    }
    return null
}

/** Configured-source fallback only when this Home has no saved content at all. */
@Composable
private fun HomeOfflineRow(system: String, columnFocus: RowColumnFocus?, rowKey: Any, onFocused: () -> Unit) {
    val vm: UnreachableServerViewModel = hiltViewModel()
    val gate by vm.state.collectAsState()
    val media = com.ambient.tv.ui.common.MediaSystem.fromKey(system)
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Row(Modifier.padding(start = screenGutter(), bottom = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            media?.let { com.ambient.tv.ui.common.SystemLogo(it, size = 20.dp) }
            Text(stringResource(R.string.offline_library_title, media?.let { com.ambient.tv.ui.common.systemName(it) } ?: system),
                style = MaterialTheme.typography.titleLarge)
        }
        Row(Modifier.padding(horizontal = screenGutter())) {
            TvActionButton(
                text = offlineActionLabel(gate),
                onClick = { vm.retrySystem(system) },
                loading = gate.retrying,
                modifier = Modifier.rowColumnFocusTarget(columnFocus, rowKey, system, soundsOnFocus = true)
                    .browseFocusTarget(system, rowKey = logicalRowFocusKey(rowKey))
                    .onFocusChanged { if (it.isFocused) onFocused() },
            )
        }
    }
}

@Composable
private fun HomeShortcutRow(
    row: HomeRowDefinition,
    onOpen: (HomeRowDefinition) -> Unit,
    onFocused: (HomeRowDefinition) -> Unit,
    requestInitialFocus: Boolean = false,
    columnFocus: RowColumnFocus? = null,
    rowKey: Any = "",
) {
    val firstFocus = remember { FocusRequester() }
    val sharedInitialFocus = com.ambient.tv.ui.common.LocalBrowseFocusReturnState.current != null
    LaunchedEffect(requestInitialFocus, sharedInitialFocus) {
        if (sharedInitialFocus) return@LaunchedEffect
        if (requestInitialFocus) {
            withFrameNanos { }
            runBestEffort { firstFocus.requestFocus() }
        }
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Row(Modifier.padding(start = screenGutter(), bottom = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            com.ambient.tv.ui.common.MediaSystem.fromKey(row.system)?.let { com.ambient.tv.ui.common.SystemLogo(it, size = 20.dp, tint = MaterialTheme.colorScheme.primary) }
            Text(row.displayTitle(LocalContext.current), style = MaterialTheme.typography.titleLarge)
        }
        Row(Modifier.padding(horizontal = screenGutter()), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            TvActionButton(
                text = when (row.displayMode) {
                    HomeRowDefinition.DISPLAY_POSTER -> "${row.displayTitle(LocalContext.current)}  •  ${stringResource(R.string.settings_home_display_poster)}"
                    HomeRowDefinition.DISPLAY_LIST -> "${row.displayTitle(LocalContext.current)}  •  ${stringResource(R.string.settings_home_display_list)}"
                    else -> row.displayTitle(LocalContext.current)
                },
                onClick = { onOpen(row) },
                modifier = Modifier.rowColumnFocusTarget(columnFocus, rowKey, row.id, soundsOnFocus = true)
                    .browseFocusTarget(row.id, rowKey = logicalRowFocusKey(rowKey))
                    .focusRequester(firstFocus).onFocusChanged { if (it.isFocused) onFocused(row) },
            )
        }
    }
}

/** The default is deliberately inert for preview/tests without a HomeViewModel. */
private val NoLiveTvTitleArt: StateFlow<Map<String, String>> = MutableStateFlow(emptyMap())

/** Row title gets "· Offline" when every item's source is unreachable; the row keeps its height. */
@Composable
private fun com.ambient.tv.ui.common.ContentRowData.withOfflineTitle(): com.ambient.tv.ui.common.ContentRowData {
    val markers = com.ambient.tv.ui.common.LocalOfflineMarkers.current
    val offline = remember(this, markers) { items.isNotEmpty() && items.all { markers.media(it.ratingKey) } }
    return if (offline) copy(title = com.ambient.tv.ui.common.offlineTitle(title)) else this
}

@Composable
@OptIn(ExperimentalFoundationApi::class)
internal fun HomeLiveTvRow(
    items: List<HomeLiveTvItem>,
    title: String,
    imageHeaders: Map<String, String>,
    liveTvTitleArt: StateFlow<Map<String, String>> = NoLiveTvTitleArt,
    onArtworkNeeded: (String, kotlinx.coroutines.CoroutineScope) -> Unit = { _, _ -> },
    onWatch: (TvhChannel) -> Unit,
    requestInitialFocus: Boolean,
    onItemFocused: (HomeLiveTvItem) -> Unit,
    onRowFocused: () -> Unit = {},
    // False where the parent list centers the row itself; a second relocation would fight it.
    bringContextIntoView: Boolean = true,
    columnFocus: RowColumnFocus? = null,
    rowKey: Any = "",
    /** First tile of a recently-watched row: opens the channel list. */
    onOpenChannels: (() -> Unit)? = null,
    /** First tile of the on-now row: opens the programme guide. Ignored when [onOpenChannels] is set. */
    onOpenGuide: (() -> Unit)? = null,
    /** TV only. Keeps the first entry of this Home visit on card 0. */
    entry: LiveRowEntry? = null,
    /** Explicit playback return, resolved before the horizontal Lazy state is constructed. */
    restoreChannelKey: String? = null,
    followFirstItem: Boolean = false,
) {
    val tv = !LocalHandheldUi.current
    val firstItemFocusRequester = remember { FocusRequester() }
    val leadingKey = when {
        onOpenChannels != null -> ChannelsTileKey
        onOpenGuide != null -> GuideTileKey
        else -> null
    }
    val channelKeys = remember(items) { items.map { "${it.channel.sourceId}:${it.channel.uuid}" } }
    val restoredChannel = restoreChannelKey?.takeIf { it in channelKeys }
    if (restoredChannel != null) entry?.choose(rowKey)
    // A saved landing on the last card is not a choice the user made. Drop it before the
    // row reads its start index, until they move left or right in the row.
    if (entry != null && columnFocus != null) entry.resetUnlessChosen(rowKey, columnFocus)
    val remembered = restoredChannel ?: columnFocus?.rememberedItem(rowKey) as? String
    val entryIndex = when {
        entry == null || entry.chosen(rowKey) -> homeLiveRowEntryIndex(remembered, leadingKey, channelKeys)
        else -> 0
    }
    // While set, a positive bring-into-view is dropped. That distance flung the row to its
    // last card. Cleared on Left/Right, before focus moves, so the next card can scroll in.
    val pinStart = remember(rowKey) { mutableStateOf(entry != null && !entry.chosen(rowKey)) }
    val horizontalScrollSpec = if (!tv) LocalBringIntoViewSpec.current else remember(pinStart) {
        object : BringIntoViewSpec {
            @Suppress("OVERRIDE_DEPRECATION")
            override val scrollAnimationSpec = TvBringIntoViewSpec.scrollAnimationSpec

            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float =
                homeLiveRowFocusScroll(
                    if (pinStart.value) 0 else -1,
                    TvBringIntoViewSpec.calculateScrollDistance(offset, size, containerSize),
                )
        }
    }
    val rowState = com.ambient.tv.ui.common.rememberBrowseRowState(
        initialFirstVisibleItemIndex = (entryIndex - 1).coerceAtLeast(0),
    )
    com.ambient.tv.ui.common.BrowseStartupViewport(rowState,
        remember(channelKeys, leadingKey) { listOfNotNull(leadingKey) + channelKeys }, followFirstItem)
    com.ambient.tv.ui.common.RegisterRowColumnFocus(columnFocus, rowKey, rowState,
        remember(channelKeys, leadingKey) { listOfNotNull(leadingKey) + channelKeys })
    // One clock per row moves every tile's progress bar each minute.
    val nowSeconds by androidx.compose.runtime.produceState(System.currentTimeMillis() / 1000L) {
        while (true) {
            delay(60_000L - System.currentTimeMillis() % 60_000L)
            value = System.currentTimeMillis() / 1000L
        }
    }
    var anchorPlaced by remember(rowKey) { mutableStateOf(false) }
    var rowHasFocus by remember(rowKey) { mutableStateOf(false) }
    LaunchedEffect(rowKey, channelKeys) {
        if (entry == null) return@LaunchedEffect
        snapshotFlow { Triple(rowHasFocus, anchorPlaced, rowState.firstVisibleItemIndex) }
            .collect { (focused, placed, first) ->
                if (!pinStart.value) return@collect
                if (first != 0) rowState.scrollToItem(0)
                // Focus that landed on a later card would scroll itself back to the end.
                if (!focused || !placed) return@collect
                withFrameNanos { }
                if (!pinStart.value || !rowHasFocus) return@collect
                runBestEffort { firstItemFocusRequester.requestFocus() }
            }
    }
    val sharedInitialFocus = com.ambient.tv.ui.common.LocalBrowseFocusReturnState.current != null
    LaunchedEffect(requestInitialFocus, anchorPlaced, channelKeys, sharedInitialFocus) {
        if (sharedInitialFocus) return@LaunchedEffect
        if (entry == null || !requestInitialFocus || !anchorPlaced || !pinStart.value) return@LaunchedEffect
        if (items.isEmpty() && leadingKey == null) return@LaunchedEffect
        if (rowState.firstVisibleItemIndex != 0) rowState.scrollToItem(0)
        withFrameNanos { }
        if (!pinStart.value) return@LaunchedEffect
        runBestEffort { firstItemFocusRequester.requestFocus() }
    }
    val anchorModifier = Modifier
        .focusRequester(firstItemFocusRequester)
        .onPlaced { anchorPlaced = true }
    Column(
        Modifier
            .fillMaxWidth()
            // Same rhythm as ContentRow: 8 dp below the cards plus 8 dp above the next heading.
            .padding(vertical = 8.dp)
            .then(if (bringContextIntoView) Modifier.bringFocusedContextIntoView() else Modifier),
        // Matches ContentRow's heading-to-artwork gap: the header's 10 dp plus MediaTile's 8 dp gutter.
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        Row(Modifier.padding(horizontal = screenGutter()), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            com.ambient.tv.ui.common.SystemLogo(com.ambient.tv.ui.common.MediaSystem.fromKey(items.firstOrNull()?.channel?.sourceId?.substringBefore(':').orEmpty()) ?: com.ambient.tv.ui.common.MediaSystem.TVHEADEND, size = 20.dp, tint = MaterialTheme.colorScheme.primary)
            // Saved channels of an unreachable source: marked in the heading, never by an extra row.
            val markers = com.ambient.tv.ui.common.LocalOfflineMarkers.current
            val offline = remember(items, markers) {
                items.isNotEmpty() && items.all {
                    markers.system(it.channel.sourceId) || markers.system(it.channel.sourceId.substringBefore(':'))
                }
            }
            Text(if (offline) com.ambient.tv.ui.common.offlineTitle(title) else title, style = MaterialTheme.typography.titleLarge)
        }
        CompositionLocalProvider(LocalBringIntoViewSpec provides horizontalScrollSpec) {
            LazyRow(
                state = rowState,
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = screenGutter()),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = if (!tv) Modifier else Modifier
                    .onFocusChanged {
                        rowHasFocus = it.hasFocus
                        // The guide/channels shortcut is a real row entry, too. Waiting for
                        // a channel's focus callback leaves this whole row faded out on Home.
                        if (it.hasFocus) onRowFocused()
                    }
                    .onPreviewKeyEvent { event ->
                        if (event.type == KeyEventType.KeyDown &&
                            (event.key == Key.DirectionLeft || event.key == Key.DirectionRight)
                        ) {
                            entry?.choose(rowKey)
                            pinStart.value = false
                        }
                        false
                    }
                    .focusProperties {
                        onExit = { if (requestedFocusDirection == androidx.compose.ui.focus.FocusDirection.Right) cancelFocusChange() }
                        // Default search into this row picks a visible card at the far end.
                        onEnter = {
                            if (restoredChannel == null && entry?.chosen(rowKey) != true &&
                                runCatching { firstItemFocusRequester.requestFocus() }.getOrDefault(false)
                            ) cancelFocusChange()
                        }
                    },
            ) {
                if (onOpenChannels != null) {
                    item(key = ChannelsTileKey) {
                        LiveShortcutTile(
                            label = stringResource(R.string.home_live_channels),
                            icon = Icons.Filled.LiveTv,
                            onClick = onOpenChannels,
                            modifier = Modifier
                                .rowColumnFocusTarget(columnFocus, rowKey, ChannelsTileKey)
                                .browseFocusTarget(ChannelsTileKey, rowKey = logicalRowFocusKey(rowKey))
                                .then(anchorModifier),
                        )
                    }
                } else if (onOpenGuide != null) {
                    item(key = GuideTileKey) {
                        LiveShortcutTile(
                            label = stringResource(R.string.tvh_guide),
                            icon = Icons.AutoMirrored.Filled.ViewList,
                            onClick = onOpenGuide,
                            modifier = Modifier
                                .rowColumnFocusTarget(columnFocus, rowKey, GuideTileKey)
                                .browseFocusTarget(GuideTileKey, rowKey = logicalRowFocusKey(rowKey))
                                .then(anchorModifier),
                        )
                    }
                }
                itemsIndexed(items, key = { _, item -> "${item.channel.sourceId}:${item.channel.uuid}" }) { index, item ->
                    val lazyIndex = index + if (leadingKey != null) 1 else 0
                    LiveChannelTile(
                        item = item,
                        liveTvTitleArt = liveTvTitleArt,
                        onArtworkNeeded = onArtworkNeeded,
                        nowSeconds = { nowSeconds },
                        onClick = { onWatch(item.channel) },
                        onFocused = { onItemFocused(item.copy(event = item.event?.takeIf { it.isLive(nowSeconds) })) },
                        modifier = Modifier
                            .rowColumnFocusTarget(columnFocus, rowKey, "${item.channel.sourceId}:${item.channel.uuid}")
                            .browseFocusTarget("${item.channel.sourceId}:${item.channel.uuid}", rowKey = logicalRowFocusKey(rowKey))
                            .then(if (lazyIndex == 0) anchorModifier else Modifier),
                    )
                }
            }
        }
    }
}

private const val GuideTileKey = "live-tv-guide"
private const val ChannelsTileKey = "live-tv-channels"

/**
 * First entry of a live row in this Home visit. Until the user moves left or right,
 * a restored landing on the last card is dropped so the row starts at card 0.
 */
internal class LiveRowEntry {
    private val chosen = HashSet<Any>()

    fun chosen(rowKey: Any): Boolean = logicalRowFocusKey(rowKey) in chosen

    fun choose(rowKey: Any) { chosen.add(logicalRowFocusKey(rowKey)) }

    fun resetUnlessChosen(rowKey: Any, focus: RowColumnFocus) {
        if (!chosen(rowKey)) focus.forget(rowKey)
    }
}

/** Lazy index of the card a live row should enter on. An unknown key starts at the first card. */
internal fun homeLiveRowEntryIndex(rememberedKey: String?, leadingKey: String?, channelKeys: List<String>): Int {
    if (rememberedKey == null) return 0
    if (leadingKey != null && rememberedKey == leadingKey) return 0
    val channel = channelKeys.indexOf(rememberedKey)
    if (channel < 0) return 0
    return channel + if (leadingKey != null) 1 else 0
}

/**
 * Card 0 is the start of the row. A positive distance while it is focused is the lazy row
 * scrolling that card to the far end before it has a real position.
 */
internal fun homeLiveRowFocusScroll(focusedIndex: Int, distance: Float): Float =
    if (focusedIndex == 0 && distance > 0f) 0f else distance

/** Home shortcut for one live-TV row. `recent-tv:plex` keeps the system; a bare key is TVHeadend. */
internal fun homeTvShortcut(rowKey: String, contentKey: String) = HomeRowDefinition(
    system = rowKey.substringAfter(':', HomeRowDefinition.SYSTEM_TVHEADEND),
    contentKey = contentKey,
)

/** Where the first Home row rests, and the padding that lets the last row reach that same line. */
internal fun homeRowParkOffset(heroHeight: Dp): Dp = heroHeight - HomeRowsLift + 12.dp

internal fun homeLastRowBottomPadding(viewport: Dp, parkOffset: Dp, minimum: Dp = 36.dp): Dp =
    (viewport - parkOffset).coerceAtLeast(minimum)

@Composable
private fun rememberLiveTileFocus(): Pair<androidx.compose.runtime.MutableState<Boolean>, androidx.compose.runtime.State<Float>> {
    val focused = remember { mutableStateOf(false) }
    val tokens = com.ambient.tv.ui.theme.LocalUiTokens.current
    val scale = androidx.compose.animation.core.animateFloatAsState(if (focused.value) tokens.focusScale else 1f, label = "liveTileScale")
    return focused to scale
}

@Composable
private fun liveTileWidth(): Dp = deviceDp(252.dp, 240.dp) * com.ambient.tv.ui.common.rememberUhdScale() *
    com.ambient.tv.ui.common.LocalHeroRowTileScale.current.landscape

/** Channel logo on the home surface wash, the running programme in one line, and airing progress. */
@Composable
private fun LiveChannelTile(
    item: HomeLiveTvItem,
    liveTvTitleArt: StateFlow<Map<String, String>>,
    onArtworkNeeded: (String, kotlinx.coroutines.CoroutineScope) -> Unit,
    nowSeconds: () -> Long,
    onClick: () -> Unit,
    onFocused: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val (focusState, scale) = rememberLiveTileFocus()
    val focused = focusState.value
    val tokens = com.ambient.tv.ui.theme.LocalUiTokens.current
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(tokens.cardRadius)
    val logo = item.channel.iconUrl
    val scheme = MaterialTheme.colorScheme
    val event = item.event?.takeIf { it.isLive(nowSeconds()) }
    val programmeArtwork = item.channel.sourceId.substringBefore(':') == HomeRowDefinition.SYSTEM_TVHEADEND
    val titleKey = event?.title?.takeIf { programmeArtwork }?.let(::liveTvArtKey)
    // Each composed LazyRow tile observes only its own programme: updates for another title
    // must not recompose the Home row or disturb D-pad focus/scroll position.
    val tmdbUrl = if (titleKey != null) {
        remember(liveTvTitleArt, titleKey) {
            liveTvTitleArt.map { artworks -> artworks[titleKey] }.distinctUntilChanged()
        }.collectAsState(initial = liveTvTitleArt.value[titleKey]).value
    } else null
    if (titleKey != null) {
        LaunchedEffect(titleKey, event.eventId) {
            onArtworkNeeded(event.title, this)
        }
    }
    val artwork = if (programmeArtwork) item.copy(event = event).bestArtwork(
        tmdbUrl?.let { url -> titleKey?.let { mapOf(it to url) } }.orEmpty()
    ) else null
    val backdrop = artwork?.takeUnless { it.logo }
    androidx.tv.material3.Surface(
        onClick = onClick,
        colors = com.ambient.tv.ui.common.transparentSurfaceColors(),
        scale = com.ambient.tv.ui.common.noSurfaceScale(),
        shape = androidx.tv.material3.ClickableSurfaceDefaults.shape(shape = shape),
        modifier = modifier
            .padding(vertical = 8.dp)
            .width(liveTileWidth())
            .aspectRatio(16f / 9f)
            .graphicsLayer { scaleX = scale.value; scaleY = scale.value }
            .activateOnTvKey(onClick = onClick)
            .onFocusChanged {
                focusState.value = it.isFocused
                if (it.isFocused) onFocused()
            },
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .clip(shape)
                .background(liveTileBrush())
                .animatedFocusBorder(focused, shape, scheme.primary.copy(alpha = 0.96f), unfocusedColor = scheme.primary.copy(alpha = 0.08f)),
        ) {
            if (backdrop != null) {
                ArtworkImage(
                    model = backdrop.url,
                    title = event?.title ?: item.channel.name,
                    contentScale = ContentScale.Crop,
                    headers = backdrop.headers(item.imageHeaders),
                    modifier = Modifier.matchParentSize(),
                    placeholder = false,
                    crossfadeOnLoad = true,
                    staggerUncached = true,
                    prioritizeUncached = focused,
                )
                Box(Modifier.matchParentSize().background(Brush.verticalGradient(
                    0f to Color.Black.copy(alpha = 0.18f),
                    0.55f to Color.Black.copy(alpha = 0.10f),
                    1f to Color.Black.copy(alpha = 0.72f),
                )))
            }
            if (logo != null) {
                if (backdrop != null) {
                    // Overlay the channel identity without covering the programme artwork.
                    Box(
                        Modifier.align(Alignment.TopStart).padding(8.dp)
                            .width(74.dp).height(40.dp)
                            .clip(androidx.compose.foundation.shape.RoundedCornerShape(6.dp))
                            .background(scheme.background.copy(alpha = 0.66f))
                            .padding(horizontal = 5.dp, vertical = 3.dp),
                    ) {
                        ArtworkImage(
                            model = logo, title = item.channel.name,
                            contentScale = ContentScale.Fit, headers = item.imageHeaders,
                            modifier = Modifier.fillMaxSize(),
                            staggerUncached = true, prioritizeUncached = focused,
                        )
                    }
                } else {
                    ArtworkImage(
                        model = logo, title = item.channel.name,
                        contentScale = ContentScale.Fit, headers = item.imageHeaders,
                        modifier = Modifier.align(Alignment.Center).fillMaxWidth(0.46f)
                            .fillMaxHeight(0.42f).padding(bottom = 10.dp),
                        staggerUncached = true, prioritizeUncached = focused,
                    )
                }
            } else if (backdrop != null) {
                Text(
                    item.channel.name,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    modifier = Modifier.align(Alignment.TopStart).padding(8.dp)
                        .background(scheme.background.copy(alpha = 0.66f),
                            androidx.compose.foundation.shape.RoundedCornerShape(6.dp))
                        .padding(horizontal = 8.dp, vertical = 5.dp),
                )
            } else {
                Text(item.channel.name, style = MaterialTheme.typography.titleMedium,
                    maxLines = 1, modifier = Modifier.align(Alignment.Center))
            }
            if (event != null) {
                LiveBadge(Modifier.align(Alignment.TopEnd).padding(7.dp))
                Text(
                    text = event.title,
                    style = MaterialTheme.typography.labelMedium,
                    color = scheme.onSurface,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .background(scheme.background.copy(alpha = if (backdrop != null) 0.60f else 0.72f))
                        .padding(start = 8.dp, end = 8.dp, top = 4.dp, bottom = 4.dp + com.ambient.tv.ui.common.PlaybackStatusBarHeight),
                )
                com.ambient.tv.ui.common.PlaybackStatusBar(
                    progress = ((nowSeconds() - event.startEpochSeconds).toFloat() / event.durationSeconds.coerceAtLeast(1L)).coerceIn(0f, 1f),
                    trackColor = scheme.onSurface.copy(alpha = 0.16f),
                    modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth(),
                )
            }
            val playbackSource = com.ambient.tv.companion.LocalPlaybackBrowseSources.current.live[item.channel.sourceId]
            if (playbackSource != null) {
                Box(Modifier.align(Alignment.TopStart).padding(start = 7.dp,
                    top = if (backdrop != null && logo != null) 54.dp else 7.dp)) {
                    com.ambient.tv.companion.PlaybackBadge(com.ambient.tv.companion.playbackIndicator(
                        com.ambient.tv.companion.CompanionMedia("live:channel", item.channel.uuid, playbackSource)))
                }
            }
        }
    }
}

/** Leading tile of a live row: same frame as the channel cards, icon and label only. */
@Composable
private fun LiveShortcutTile(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val (focusState, scale) = rememberLiveTileFocus()
    val tokens = com.ambient.tv.ui.theme.LocalUiTokens.current
    val scheme = MaterialTheme.colorScheme
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(tokens.cardRadius)
    androidx.tv.material3.Surface(
        onClick = onClick,
        colors = com.ambient.tv.ui.common.transparentSurfaceColors(),
        scale = com.ambient.tv.ui.common.noSurfaceScale(),
        shape = androidx.tv.material3.ClickableSurfaceDefaults.shape(shape = shape),
        modifier = modifier
            .padding(vertical = 8.dp)
            .width(liveTileWidth())
            .aspectRatio(16f / 9f)
            .graphicsLayer { scaleX = scale.value; scaleY = scale.value }
            .activateOnTvKey(onClick = onClick)
            .onFocusChanged { focusState.value = it.isFocused },
    ) {
        Row(
            Modifier
                .fillMaxSize()
                .clip(shape)
                .background(liveTileBrush())
                .animatedFocusBorder(focusState.value, shape, scheme.onSurface.copy(alpha = 0.90f), unfocusedColor = scheme.onSurface.copy(alpha = 0.08f)),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            androidx.tv.material3.Icon(
                icon,
                contentDescription = null,
                tint = scheme.primary,
                modifier = Modifier.size(28.dp),
            )
            Spacer(Modifier.width(10.dp))
            Text(label, style = MaterialTheme.typography.titleMedium, color = scheme.onSurface, maxLines = 1)
        }
    }
}

/** Same wash as the home surfaces: accent only tints the top, then the card falls into the background. */
@Composable
private fun liveTileBrush(): Brush {
    val scheme = MaterialTheme.colorScheme
    return Brush.linearGradient(
        0f to scheme.primary.copy(alpha = 0.22f),
        0.45f to scheme.surfaceVariant,
        1f to scheme.background,
    )
}

@Composable
private fun LiveBadge(modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    Text(
        text = "LIVE",
        style = MaterialTheme.typography.labelSmall.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold),
        color = scheme.onPrimary,
        maxLines = 1,
        modifier = modifier
            .background(scheme.primary, androidx.compose.foundation.shape.RoundedCornerShape(4.dp))
            .padding(horizontal = 6.dp, vertical = 2.dp),
    )
}

@Composable
internal fun HomeHero(
    heroContent: StateFlow<HomeHeroContent?>,
    heroStyleKey: String,
    intensityPercent: Int,
    spreadKey: String,
    entranceProgress: () -> Float,
    modifier: Modifier = Modifier,
    drawAmbient: Boolean = true,
    rowsScrolling: StateFlow<Boolean> = RowsNeverScrolling,
    height: Dp? = null,
    focusTravel: () -> Float = { 0.42f },
    /** Page actions on the right of the title line (system overview), outside the metadata crossfade. */
    titleActions: (@Composable RowScope.() -> Unit)? = null,
    /** The hero starts at the screen top: its title line sits level with the header corner. */
    atScreenTop: Boolean = false,
    /** False where the page header already shows the system logo (a library page). */
    showSystemBadge: Boolean = true,
    /** Something floats in the top-right corner (clock, page actions): the logo stays clear of it. */
    clockCorner: Boolean = false,
) {
    // Collect focus in effects: transient targets must not recompose the complete hero while
    // the lazy rows are busy bringing new cards into view.
    var metadataItem by remember(heroContent) { mutableStateOf(heroContent.value) }
    var artworkItem by remember(heroContent) { mutableStateOf(heroContent.value) }
    LaunchedEffect(heroContent) {
        heroContent.collectLatest { item ->
            if (metadataItem != null) {
                delay(150)
                // New text layout and the crossfade land after the row glide, not inside it.
                awaitRowScrollSettled(rowsScrolling)
            }
            metadataItem = item
        }
    }
    LaunchedEffect(heroContent) {
        heroContent.collectLatest { item ->
            if (artworkItem != null) {
                delay(230)
                awaitRowScrollSettled(rowsScrolling)
            }
            artworkItem = item
        }
    }
    val displayedItem = metadataItem ?: return
    val heroArtwork = artworkItem ?: displayedItem
    val performance = LocalPerformanceProfile.current
    val artworkWidth = deviceDp(240.dp, 96.dp)
    val horizontalPadding = screenGutter()
    val artworkGap = deviceDp(32.dp, 16.dp)
    val heroHeight = height ?: homeHeroHeight()
    val showSummary = heroHeight > HomeHeroMinHeight
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(heroHeight),
    ) {
        if (drawAmbient) {
            HomeHeroAmbient(
                heroContent, heroStyleKey, intensityPercent, spreadKey, Modifier.matchParentSize(), rowsScrolling,
                focusTravel = focusTravel,
            )
        }
        HomeStaticImage(
            model = heroArtwork.titleLogoUrl,
            headers = heroArtwork.titleLogoHeaders ?: heroArtwork.imageHeaders,
            contentScale = ContentScale.Fit,
            modifier = Modifier.align(Alignment.CenterEnd)
                .padding(end = horizontalPadding, bottom = HomeHeroFadeTail)
                .width(artworkWidth).height(
                    if (clockCorner) {
                        // Still centred on the metadata, so only the height shrinks to stay under the clock.
                        val reserve = homeClockReserve(com.ambient.tv.ui.common.LocalClockSettings.current,
                            com.ambient.tv.ui.weather.LocalWeatherPresentation.current.hasHeader, tv = !LocalHandheldUi.current)
                        (heroHeight - HomeHeroFadeTail - reserve * 2).coerceIn(48.dp, deviceDp(160.dp, 120.dp))
                    } else deviceDp(160.dp, 120.dp),
                ),
        )
        Box(
            modifier = Modifier
                .align(if (atScreenTop && !LocalHandheldUi.current) Alignment.TopStart else Alignment.CenterStart)
                .padding(
                    top = if (atScreenTop && !LocalHandheldUi.current) com.ambient.tv.ui.common.PageHeaderTopTv else 0.dp,
                    start = horizontalPadding,
                    end = horizontalPadding + if (displayedItem.titleLogoUrl.isNullOrBlank() && heroArtwork.titleLogoUrl.isNullOrBlank()) 0.dp else artworkWidth + artworkGap,
                    bottom = HomeHeroFadeTail,
                )
                .fillMaxWidth()
                .graphicsLayer {
                    val progress = entrancePhase(entranceProgress(), 0.14f, 0.72f)
                    alpha = progress
                    translationX = (1f - progress) * -24.dp.toPx()
                },
        ) {
          Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            Crossfade(
                targetState = displayedItem,
                modifier = Modifier.weight(1f),
                animationSpec = tween(
                    durationMillis = if (performance.allowComplexHero) 320 else 0,
                    easing = FastOutSlowInEasing,
                ),
                label = "homeHeroMetadata",
            ) { heroItem ->
                val metadataShadow = if (performance.allowComplexHero) {
                    Shadow(
                        color = Color.Black.copy(alpha = 0.92f),
                        offset = Offset(0f, 2f),
                        blurRadius = 5f,
                    )
                } else {
                    Shadow(color = Color.Transparent, offset = Offset.Zero, blurRadius = 0f)
                }
                val mediaItem = heroItem.mediaItem
                val episode = mediaItem?.takeIf { it.type == "episode" }
                // Like Plex, an episode's own title gets the line under the series name in
                // place of the genres; its S/E marker leads the metadata row below.
                val episodeTitle = episode?.takeIf { !it.grandparentTitle.isNullOrBlank() }
                    ?.let { heroItem.title.takeIf { title -> title.isNotBlank() } }
                val emphasizedContext = episodeTitle ?: heroItem.subtitle
                val contextLabel = if (heroItem.subtitle != null) heroItem.subtitle else buildList {
                    addAll(heroItem.metadata)
                    if (episode != null) {
                        episodeTitle?.let(::add)
                    } else if (mediaItem?.type == "season") {
                        mediaItem.parentTitle?.takeIf { it.isNotBlank() }?.let(::add)
                    } else {
                        addAll(mediaItem?.genres.orEmpty().take(2))
                    }
                }.joinToString("  ·  ")
                val contextStyle = if (emphasizedContext != null) {
                    MaterialTheme.typography.titleMedium.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold, shadow = metadataShadow)
                } else {
                    MaterialTheme.typography.bodyMedium.copy(shadow = metadataShadow)
                }
                val nowEpochSeconds by androidx.compose.runtime.produceState(System.currentTimeMillis() / 1_000L, heroItem.key) {
                    while (true) { delay(30_000L); value = System.currentTimeMillis() / 1_000L }
                }
                val live = heroItem.live?.takeIf { nowEpochSeconds in it.startEpochSeconds until it.stopEpochSeconds }
                val metaBeforeRating = live?.timeLabel ?: mediaItem?.year?.toString().orEmpty()
                val durationLabel = formatDuration(
                    live?.let { (it.stopEpochSeconds - it.startEpochSeconds) * 1000L } ?: mediaItem?.durationMs,
                )
                val liveProgress = live?.let {
                    val now = System.currentTimeMillis() / 1000L
                    ((now - it.startEpochSeconds).toFloat() / (it.stopEpochSeconds - it.startEpochSeconds).coerceAtLeast(1L)).coerceIn(0f, 1f)
                }
                val heroScore = mediaItem?.rating ?: mediaItem?.audienceRating ?: mediaItem?.criticRating
                val heroScoreMax = when {
                    mediaItem?.rating != null -> 10.0
                    mediaItem?.audienceRating != null -> 10.0
                    mediaItem?.criticRating != null -> 100.0
                    else -> 10.0
                }
                val remainingLabel = (live?.let { (it.stopEpochSeconds - System.currentTimeMillis() / 1000L).coerceAtLeast(0L) * 1000L }
                    ?: mediaItem?.remainingMs?.takeIf { (mediaItem.progressFraction ?: 0f) in 0.01f..0.94f })
                    ?.let { remaining ->
                        formatDuration(remaining)?.let { stringResource(R.string.media_remaining, it) }
                    }
                val offlineMarkers = com.ambient.tv.ui.common.LocalOfflineMarkers.current
                // Saved title of an unreachable source: one badge in the existing metadata row.
                val heroOffline = remember(mediaItem?.ratingKey, offlineMarkers) {
                    mediaItem?.ratingKey?.let(offlineMarkers::media) == true
                }
                val summaryText = (heroItem.summary ?: mediaItem?.summary)?.takeIf { it.isNotBlank() }
                val density = LocalDensity.current
                com.ambient.tv.ui.common.HeroTextLayout(
                    modifier = Modifier.fillMaxWidth()
                        .then(if (showSummary) Modifier.fillMaxHeight() else Modifier)
                        .clipToBounds(),
                    titleMinHeight = MaterialTheme.typography.headlineMedium.lineHeightDp(density),
                    contextMinHeight = contextStyle.lineHeightDp(density).coerceAtLeast(22.dp),
                    summaryMinHeight = MaterialTheme.typography.bodyMedium.lineHeightDp(density) + 4.dp,
                    title = {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (showSystemBadge) com.ambient.tv.ui.common.MediaSystem.fromKey(heroItem.providerLabel)?.let {
                                com.ambient.tv.ui.common.SystemBadge(it, showName = false)
                            }
                            // Episodes lead with the series name; the episode title moves to the context line.
                            val heroSeriesTitle = heroItem.mediaItem
                                ?.takeIf { it.type == "episode" }
                                ?.grandparentTitle
                                ?.takeIf { it.isNotBlank() }
                            Text(
                                text = heroSeriesTitle ?: heroItem.title,
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.headlineMedium.copy(shadow = metadataShadow),
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            )
                        }
                    },
                    context = {
                        Text(
                            text = contextLabel,
                            style = contextStyle,
                            color = if (emphasizedContext != null) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 22.dp),
                        )
                    },
                    metadata = {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            // Keep the year and badges on one stable baseline.
                            Row(
                                modifier = Modifier.heightIn(min = 24.dp),
                                horizontalArrangement = Arrangement.spacedBy(9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (live != null) LiveBadge()
                                episode?.index?.let { number ->
                                    val marker = episode.parentIndex?.let { season -> "S$season · E$number" }
                                        ?: stringResource(R.string.media_episode_short_label, number)
                                    Text(marker, style = MaterialTheme.typography.bodyMedium.copy(shadow = metadataShadow), maxLines = 1)
                                }
                                if (metaBeforeRating.isNotBlank()) {
                                    Text(metaBeforeRating, style = MaterialTheme.typography.bodyMedium.copy(shadow = metadataShadow), maxLines = 1)
                                }
                                mediaItem?.contentRating?.takeIf { it.isNotBlank() }?.let { ContentRatingBadge(it) }
                                heroScore?.let { RatingScoreBadge(score = it, maxScore = heroScoreMax) }
                                if (mediaItem?.isWatched == true) com.ambient.tv.ui.common.WatchedBadge()
                                if (heroOffline) com.ambient.tv.ui.common.OfflineBadge()
                            }
                            // Runtime and playback progress get their own line, which leaves the badge
                            // row readable and gives continuing items a small visual progress cue.
                            Row(
                                modifier = Modifier.heightIn(min = 24.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                durationLabel?.let { duration ->
                                    Text(
                                        text = duration,
                                        style = MaterialTheme.typography.bodyMedium.copy(shadow = metadataShadow),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                    )
                                }
                                remainingLabel?.let { label ->
                                    val progress = liveProgress ?: mediaItem?.progressFraction ?: 0f
                                    com.ambient.tv.ui.common.PlaybackStatusBar(
                                        progress = progress,
                                        modifier = Modifier.width(112.dp),
                                        trackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.16f),
                                    )
                                    Text(
                                        text = label,
                                        modifier = Modifier.weight(1f),
                                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.bodyMedium.copy(shadow = metadataShadow),
                                        color = MaterialTheme.colorScheme.primary,
                                        maxLines = 1,
                                    )
                                }
                            }
                        }
                    },
                    // A fixed hero boundary keeps the rows below clear; only real overflow is shortened.
                    summary = if (showSummary && summaryText != null) { {
                        Text(
                            text = summaryText,
                            style = MaterialTheme.typography.bodyMedium.copy(shadow = metadataShadow),
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            // Plex-like measure: long lines across the whole TV are hard to read.
                            modifier = Modifier.widthIn(max = 600.dp).padding(top = 4.dp),
                        )
                    } } else null,
                )
            }
            if (titleActions != null) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, content = titleActions)
          }
        }
    }
}

/** Bounded decode, no transition or placeholder; logos retain their transparent pixels. */
@Composable
private fun HomeStaticImage(
    model: String?,
    headers: Map<String, String>,
    contentScale: ContentScale,
    modifier: Modifier = Modifier,
) {
    var size by remember { mutableStateOf(IntSize.Zero) }
    val context = LocalContext.current
    Box(modifier.onSizeChanged { size = it }) {
        if (!model.isNullOrBlank() && size.width > 0 && size.height > 0) {
            val request = remember(model, headers, size, context) {
                ImageRequest.Builder(context).data(model).size(size.width, size.height)
                    .crossfade(false)
                    .requestHeaders(headers)
                    .build()
            }
            com.ambient.tv.ui.display.HdrArtworkImage(
                // Follows hero focus like the backdrop; must not evict the row cards.
                imageLoader = com.ambient.tv.backdropImageLoader(context),
                model = request,
                contentDescription = null,
                contentScale = contentScale,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/** Backdrop decode bound (half of a 1080p UI); see [HomeFocusBackdrop]. */
private val HomeBackdropDecodeSize = IntSize(960, 540)

/** Kept behind the rows so the light can extend below the pinned metadata. */
@Composable
internal fun HomeHeroAmbient(
    heroContent: StateFlow<HomeHeroContent?>,
    heroStyleKey: String,
    intensityPercent: Int,
    spreadKey: String,
    modifier: Modifier,
    rowsScrolling: StateFlow<Boolean> = RowsNeverScrolling,
    focusTravel: () -> Float = { 0.42f },
) {
    // The visible background video is the backdrop; animated light on top only competes with it.
    if (com.ambient.tv.ui.player.LocalVisibleBackgroundVideo.current) return
    var heroArtwork by remember(heroContent) { mutableStateOf(heroContent.value) }
    LaunchedEffect(heroContent) {
        heroContent.collectLatest {
            if (heroArtwork != null) {
                delay(230)
                awaitRowScrollSettled(rowsScrolling)
            }
            heroArtwork = it
        }
    }
    val performance = LocalPerformanceProfile.current
    val effectiveStyle = HomeHeroStyle.effective(
        key = heroStyleKey,
        performanceModeKey = performance.mode.key,
        reducedEffects = performance.reducedEffects,
    )
    val accent = MaterialTheme.colorScheme.primary
    val secondary = MaterialTheme.colorScheme.secondary
    val sampledArtworkAccent = rememberArtworkSampledAccent(
        model = heroArtwork?.artworkUrl?.takeIf { heroArtwork?.artworkIsLogo != true },
        enabled = HomeHeroStyle.samplesArtwork(effectiveStyle),
        fallback = accent,
        headers = heroArtwork?.imageHeaders.orEmpty(),
    )
    val ambientAccent = animateColorAsState(
        targetValue = sampledArtworkAccent,
        animationSpec = tween(1_200, easing = FastOutSlowInEasing),
        label = "homeHeroArtworkAccent",
    )
    val motionStrength = HomeHeroStyle.motionStrength(performance.mode.key, performance.reducedEffects)
    val motionPhase: () -> Float = if (HomeHeroStyle.isAnimated(effectiveStyle)) {
        val phase = rememberIdleAmbientPhase(HomeHeroStyle.ambientPeriodMs(effectiveStyle))
        ({ phase.value })
    } else {
        ({ 0.5f })
    }
    val reveal = remember { androidx.compose.animation.core.Animatable(1f) }
    LaunchedEffect(heroArtwork?.key, effectiveStyle) {
        if (effectiveStyle == HomeHeroStyle.PRISM) {
            reveal.snapTo(0f)
            reveal.animateTo(1f, tween(1_600, easing = FastOutSlowInEasing))
        }
    }
    if (HomeHeroStyle.isFancy(effectiveStyle)) {
        Box(modifier.graphicsLayer().fancyHeroAmbient(
            style = effectiveStyle,
            artworkAccent = { ambientAccent.value },
            secondary = secondary,
            phase = motionPhase,
            reveal = { reveal.value },
            motionStrength = motionStrength,
            intensityScale = HomeHeroStyle.intensityScale(intensityPercent),
            radiusScale = HomeHeroStyle.radiusScale(spreadKey),
            focusTravel = focusTravel,
        ))
        return
    }
    Box(modifier.graphicsLayer().homeHeroAmbient(
        accent = accent,
        secondary = secondary,
        artworkAccent = { ambientAccent.value },
        style = effectiveStyle,
        phase = motionPhase,
        motionStrength = motionStrength,
        intensityScale = HomeHeroStyle.intensityScale(intensityPercent),
        radiusScale = HomeHeroStyle.radiusScale(spreadKey),
        heroHeight = homeHeroHeight(),
    ))
}

/**
 * On TV the hero takes the upper part of the screen, so the first row rests in the lower half
 * like Plex's home and the freed space holds the summary. Handheld Home has no hero.
 */
@Composable
private fun homeHeroHeight(): Dp {
    if (LocalHandheldUi.current) return HomeHeroMinHeight
    val screenHeight = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
    return (screenHeight * 0.44f).coerceAtLeast(HomeHeroMinHeight)
}

private val HomeHeroMinHeight = 190.dp

// Rows sit this far up into the hero's fade tail, leaving room below the focused row's labels.
internal val HomeRowsLift = 30.dp

// Top of the screen the floating home clock covers, its padding included.
private fun homeClockReserve(clock: com.ambient.tv.data.local.ClockSettings, weatherVisible: Boolean, tv: Boolean): Dp {
    val twoLines = !clock.dateBeside && clock.date != com.ambient.tv.data.local.ClockSettings.DATE_OFF
    val clockHeight = when (clock.size) {
        com.ambient.tv.data.local.ClockSettings.SIZE_SMALL -> if (twoLines) 64.dp else 52.dp
        com.ambient.tv.data.local.ClockSettings.SIZE_LARGE -> if (twoLines) 88.dp else 70.dp
        else -> if (twoLines) 72.dp else 58.dp
    }
    if (!weatherVisible) return clockHeight
    return when (clock.resolvedWeatherLayout(tv = tv)) {
        com.ambient.tv.data.local.ClockSettings.WEATHER_LAYOUT_ABOVE,
        com.ambient.tv.data.local.ClockSettings.WEATHER_LAYOUT_BELOW -> clockHeight + 38.dp
        com.ambient.tv.data.local.ClockSettings.WEATHER_LAYOUT_INTEGRATED ->
            if (clock.dateBeside || clock.date == com.ambient.tv.data.local.ClockSettings.DATE_OFF) {
                clockHeight + 26.dp
            } else maxOf(clockHeight, 80.dp)
        else -> maxOf(clockHeight, 80.dp)
    }
}

// Keep the metadata/logo above the ambient surface's transparent lower edge.
private val HomeHeroFadeTail = 24.dp

private fun entrancePhase(progress: Float, start: Float, end: Float): Float =
    ((progress - start) / (end - start)).coerceIn(0f, 1f)

/**
 * Plex shows one row under the hero: the active row rests on the screen's bottom edge, and the
 * others fade out, as they would otherwise show in the gap above it or below it.
 */
@Composable
internal fun Modifier.onlyActiveHeroRow(index: Int, activeIndex: Int): Modifier =
    onlyActiveHeroRow(index, activeIndex = { activeIndex })

@Composable
internal fun Modifier.onlyActiveHeroRow(
    index: Int,
    activeIndex: () -> Int,
): Modifier {
    if (LocalHandheldUi.current) return this
    // Read the active row in the drawing layer, not by the lazy column's composition.
    // Never reveal sibling rows during a vertical glide: they can peek above/below the
    // parked row for several frames and then disappear when scrolling stops.
    return graphicsLayer {
        alpha = if (index == activeIndex()) 1f else 0f
    }
}

// Between the active row's bottom and the screen edge.
internal val HeroRowBottomMargin = 20.dp

/**
 * List top padding that rests the first row on the bottom edge. Until it is measured, the old
 * park line under the hero.
 */
/**
 * First-row heights measured per layout. A page that rebuilds its rows (entry from the sidebar,
 * returning from a title) rests them at once instead of jumping from the fallback line, which
 * flickered and kept the sidebar waiting for focus.
 */
internal object HeroRowHeights {
    private val heights = java.util.concurrent.ConcurrentHashMap<String, Float>()
    operator fun get(key: String): Dp? = heights[key]?.dp
    operator fun set(key: String, height: Dp) { if (heights.size > 64) heights.clear(); heights[key] = height.value }
}

internal fun heroRowsTopPadding(viewport: Dp, firstRowHeight: Dp?, fallback: Dp): Dp =
    firstRowHeight?.let { (viewport - HeroRowBottomMargin - it).coerceAtLeast(fallback) } ?: fallback

@Composable
internal fun Modifier.fadeRowsBehindHomeHero(
    allowSaveLayer: Boolean,
    heroHeight: Dp,
    scrolling: () -> Boolean = { false },
): Modifier {
    if (!allowSaveLayer) {
        // Reduced mode avoids the saveLayer with a hard cut where the mask would fade in. An
        // opaque veil over the hero instead also hid the backdrop behind it as a black band.
        return drawWithContent {
            clipRect(top = heroHeight.toPx() * 0.96f) { this@drawWithContent.drawContent() }
        }
    }
    val contentLayer = rememberGraphicsLayer()
    return drawWithCache {
        val fadeHeight = heroHeight.toPx().coerceAtMost(size.height)
        val fadeBounds = Rect(0f, 0f, size.width, fadeHeight)
        val layerPaint = Paint()
        val visibilityMask = Brush.verticalGradient(
            // The tall hero's summary reaches far down, so rows only fade in at its lower edge.
            0f to Color.Transparent,
            0.94f to Color.Transparent,
            0.98f to Color.Black.copy(alpha = 0.55f),
            1f to Color.Black,
            startY = 0f,
            endY = fadeHeight,
        )
        onDrawWithContent draw@{
            // During vertical motion, avoid the hero saveLayer entirely. Reading this state in
            // draw invalidates only drawing, not the nested rows' composition.
            if (scrolling()) {
                clipRect(top = fadeHeight * 0.96f) { this@draw.drawContent() }
                return@draw
            }
            // Record the child tree once. Replay its display list in the two clipped regions;
            // alpha=1/default Auto does not rasterize a second full-screen texture.
            contentLayer.record { this@draw.drawContent() }
            drawIntoCanvas { canvas ->
                canvas.save()
                canvas.clipRect(Rect(0f, fadeHeight, size.width, size.height))
                this@draw.drawLayer(contentLayer)
                canvas.restore()

                canvas.saveLayer(fadeBounds, layerPaint)
                canvas.clipRect(fadeBounds)
                this@draw.drawLayer(contentLayer)
                drawRect(
                    brush = visibilityMask,
                    size = Size(size.width, fadeHeight),
                    blendMode = BlendMode.DstIn,
                )
                canvas.restore()
            }
        }
    }
}

/** Translucent washes with draw-phase animation reads; no blur or offscreen layer. */
internal fun Modifier.homeHeroAmbient(
    accent: Color,
    secondary: Color,
    artworkAccent: () -> Color,
    style: String,
    phase: () -> Float,
    motionStrength: Float,
    intensityScale: Float,
    radiusScale: Float,
    heroHeight: Dp,
    boundedPaint: Boolean = true,
): Modifier = drawWithCache {
    val artworkAccent = artworkAccent()
    val intensity = intensityScale.coerceIn(0f, 100f / HomeHeroStyle.DEFAULT_INTENSITY)
    val spread = radiusScale.coerceIn(0.72f, 1.32f)
    val heroHeight = heroHeight.toPx().coerceAtLeast(1f)
    val glowRadius = heroHeight * when (style) {
        HomeHeroStyle.SWEEP -> 1.05f
        HomeHeroStyle.DEPTH, HomeHeroStyle.ARTWORK_COLOR -> 1.50f
        else -> 1.40f
    } * spread
    val glowOrigin = when (style) {
        HomeHeroStyle.ARTWORK_COLOR -> Offset(size.width * 0.80f, -heroHeight * 0.30f)
        HomeHeroStyle.SWEEP, HomeHeroStyle.DEPTH -> Offset.Zero
        else -> Offset(size.width * 0.80f, -heroHeight * 0.40f)
    }
    val glow = when (style) {
        HomeHeroStyle.SWEEP -> Brush.radialGradient(
            colors = listOf(
                accent.copy(alpha = 0.16f * motionStrength * intensity),
                accent.copy(alpha = 0.055f * motionStrength * intensity),
                accent.copy(alpha = 0f),
            ),
            center = Offset.Zero,
            radius = glowRadius,
        )
        HomeHeroStyle.ARTWORK_COLOR -> Brush.radialGradient(
            colors = listOf(
                artworkAccent.copy(alpha = 0.19f * intensity),
                artworkAccent.copy(alpha = 0.065f * intensity),
                artworkAccent.copy(alpha = 0f),
            ),
            center = Offset(size.width * 0.80f, -heroHeight * 0.30f),
            radius = glowRadius,
        )
        HomeHeroStyle.DEPTH -> Brush.radialGradient(
            colors = listOf(
                accent.copy(alpha = 0.28f * motionStrength * intensity),
                secondary.copy(alpha = 0.11f * motionStrength * intensity),
                accent.copy(alpha = 0f),
            ),
            center = Offset.Zero,
            radius = glowRadius,
        )
        else -> Brush.radialGradient(
            colors = listOf(accent.copy(alpha = 0.14f * intensity), accent.copy(alpha = 0.055f * intensity), accent.copy(alpha = 0f)),
            center = Offset(size.width * 0.80f, -heroHeight * 0.40f),
            radius = glowRadius,
        )
    }
    val depthCounterGlow = if (style == HomeHeroStyle.DEPTH) Brush.radialGradient(
        colors = listOf(
            secondary.copy(alpha = 0.16f * motionStrength * intensity),
            secondary.copy(alpha = 0.05f * motionStrength * intensity),
            secondary.copy(alpha = 0f),
        ),
        center = Offset.Zero,
        radius = heroHeight * 1.25f * spread,
    ) else null
    onDrawBehind {
        // Move cached shaders rather than allocating every gradient on every ambient frame.
        val currentPhase = phase()
        val glowCenter = when (style) {
            HomeHeroStyle.SWEEP -> Offset(size.width * (-0.15f + 1.30f * currentPhase), heroHeight * 0.30f)
            HomeHeroStyle.DEPTH -> Offset(size.width * (0.45f + 0.38f * currentPhase), heroHeight * (0.02f + 0.32f * currentPhase))
            else -> Offset.Zero
        }
        drawAmbientGlow(glow, glowOrigin, glowRadius, glowCenter, boundedPaint)
        depthCounterGlow?.let { brush ->
            val center = Offset(size.width * (1.08f - 0.52f * currentPhase), heroHeight * (0.80f - 0.42f * currentPhase))
            drawAmbientGlow(brush, Offset.Zero, heroHeight * 1.25f * spread, center, boundedPaint)
        }
    }
}

/** Transparent shader tails need no fill/blend work, especially on a physical 4K TV surface. */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawAmbientGlow(
    brush: Brush, origin: Offset, radius: Float, translation: Offset, bounded: Boolean,
) {
    val left = if (bounded) maxOf(-translation.x, origin.x - radius) else -translation.x
    val top = if (bounded) maxOf(-translation.y, origin.y - radius) else -translation.y
    val right = if (bounded) minOf(size.width - translation.x, origin.x + radius) else size.width - translation.x
    val bottom = if (bounded) minOf(size.height - translation.y, origin.y + radius) else size.height - translation.y
    if (right <= left || bottom <= top) return
    withTransform({ translate(translation.x, translation.y) }) {
        // Keep the brush's drawing size constant so moving bounds do not rebuild its shader.
        if (bounded) clipRect(left, top, right, bottom) {
            drawRect(brush, topLeft = -translation, size = size)
        } else drawRect(brush, topLeft = -translation, size = size)
    }
}

@Composable
private fun ServerOfflineContent(serverName: String, onRetry: () -> Unit, onOpenSettings: () -> Unit) {
    com.ambient.tv.ui.common.BrowseStatusPanel(
        title = stringResource(R.string.home_server_unreachable_title),
        kind = com.ambient.tv.ui.common.BrowseStatusKind.ERROR,
        body = stringResource(R.string.home_server_unreachable_body, serverName),
        actionLabel = stringResource(R.string.home_retry),
        onAction = onRetry,
        secondaryActionLabel = stringResource(R.string.home_check_settings),
        onSecondaryAction = onOpenSettings,

    )
}

@Composable
private fun WakeTimeoutContent(serverName: String, onRetry: () -> Unit, onOpenSettings: () -> Unit) {
    com.ambient.tv.ui.common.BrowseStatusPanel(
        title = stringResource(R.string.home_wake_timeout_title),
        kind = com.ambient.tv.ui.common.BrowseStatusKind.ERROR,
        body = stringResource(R.string.home_wake_timeout_body, serverName),
        actionLabel = stringResource(R.string.home_retry),
        onAction = onRetry,
        secondaryActionLabel = stringResource(R.string.home_check_settings),
        onSecondaryAction = onOpenSettings,

    )
}

@Composable
private fun ConnectionErrorContent(message: String, onRetry: () -> Unit, onOpenSettings: () -> Unit) {
    val sanitized = remember(message) { sanitizeUiErrorMessage(message) }
    val body = buildString {
        append(stringResource(R.string.home_connection_error_body))
        if (sanitized != null) {
            append('\n')
            append(stringResource(R.string.home_connection_error_details, sanitized))
        }
    }
    com.ambient.tv.ui.common.BrowseStatusPanel(
        title = stringResource(R.string.home_connection_problem),
        kind = com.ambient.tv.ui.common.BrowseStatusKind.ERROR,
        body = body,
        actionLabel = stringResource(R.string.home_retry),
        onAction = onRetry,
        secondaryActionLabel = stringResource(R.string.home_check_settings),
        onSecondaryAction = onOpenSettings,

    )
}

/**
 * The cards a Home media row shows when it scrolls in, from [startIndex] (ArtworkAheadRows).
 * Its size class is the row's style, as ContentRow reports it; one extra card covers a partly
 * visible one.
 */
internal fun homeRowEntryArtwork(
    row: com.ambient.tv.ui.common.ContentRowData,
    startIndex: Int,
    handheld: Boolean,
): com.ambient.tv.ui.common.AheadRowModels {
    val wide = row.style == MediaTileStyle.LANDSCAPE || row.style == MediaTileStyle.EPISODE ||
        row.style == MediaTileStyle.CONTINUE
    val count = when {
        handheld -> if (wide) 3 else 4
        else -> if (wide) 6 else 9
    }
    return com.ambient.tv.ui.common.AheadRowModels(row.style, row.items.drop(startIndex).take(count)
        .map { com.ambient.tv.ui.common.mediaTileAheadArtwork(it, row.style, handheld) })
}
