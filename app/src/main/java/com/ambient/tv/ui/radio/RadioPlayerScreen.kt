package com.ambient.tv.ui.radio

import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.ambient.tv.R
import com.ambient.tv.data.radio.RadioStation
import com.ambient.tv.data.radio.localizedLanguageNames
import com.ambient.tv.ui.common.AudioPlaybackVisualizer
import com.ambient.tv.ui.common.CrossfadeBackdropImage
import com.ambient.tv.ui.common.LocalPlayerPanelNavigation
import com.ambient.tv.ui.common.MediaSystem
import com.ambient.tv.ui.common.MetaBadge
import com.ambient.tv.ui.common.PlayerControlBar
import com.ambient.tv.ui.common.PlayerExitButton
import com.ambient.tv.ui.common.PlayerIconButton
import com.ambient.tv.ui.common.PlayerSleepTimerButton
import com.ambient.tv.ui.common.UnifiedPlayerPanel
import com.ambient.tv.ui.common.projectm.ProjectMAvailability
import com.ambient.tv.ui.common.projectm.ProjectMVisualizer
import com.ambient.tv.ui.common.projectm.rememberProjectMBrowser
import com.ambient.tv.ui.common.rememberPlayerPanelNavigation
import com.ambient.tv.ui.common.systemName
import com.ambient.tv.ui.player.BackgroundPlaybackSession
import com.ambient.tv.ui.player.OsdContent
import com.ambient.tv.ui.player.OsdKeyState
import com.ambient.tv.ui.player.OsdKeyTarget
import com.ambient.tv.ui.player.OsdSeekSteps
import com.ambient.tv.ui.player.PersistentPlayerChrome
import com.ambient.tv.ui.player.PersistentPlayerOverlays
import com.ambient.tv.ui.player.PlayerOsdSpec
import com.ambient.tv.ui.player.PlayerOverlayVisibility
import com.ambient.tv.ui.player.PlayerPanelModel
import com.ambient.tv.ui.player.PlayerTechBadgeRow
import com.ambient.tv.ui.player.PublishPlayerOsd
import com.ambient.tv.ui.player.PublishPlayerPanel
import com.ambient.tv.ui.player.ReferencePlayerBottomContent
import com.ambient.tv.ui.player.ReferencePlayerClock
import com.ambient.tv.ui.player.ReferencePlayerHeader
import com.ambient.tv.ui.player.ReferencePlayerOverlayBackground
import com.ambient.tv.ui.player.TvPlayerSeekBar
import com.ambient.tv.ui.player.PlayerTimelineSlot
import com.ambient.tv.ui.player.PlayerOsdProgressTrack
import com.ambient.tv.ui.player.rememberPlayerTimelineDuration
import com.ambient.tv.ui.player.RequestPlayerOverlayFocus
import com.ambient.tv.ui.player.handlePlayerOsdKey
import com.ambient.tv.ui.player.rememberPlayerControlsVisible
import com.ambient.tv.ui.player.rememberPlayerEngineFocus
import com.ambient.tv.ui.player.rememberPlayerPlayFocus
import com.ambient.tv.ui.player.rememberPlayerSeekFocus
import com.ambient.tv.ui.mobile.deviceDp
import com.ambient.tv.util.runBestEffort

@Composable
fun RadioPlayerScreen(
    onBack: () -> Unit,
    viewModel: RadioPlayerViewModel = hiltViewModel(),
) {
    PersistentPlayerChrome(viewModel) {
        RadioPlayerContent(onBack, viewModel)
    }
}

@Composable
private fun RadioPlayerContent(
    onBack: () -> Unit,
    viewModel: RadioPlayerViewModel,
) {
    val transport = BackgroundPlaybackSession.snapshot.collectAsState()
    // Audio session/seekability can change during decoder setup. Observe those projections
    // along with the transport snapshot, without making its advancing position a root read.
    val session by rememberRadioPlayerChrome(transport)
    val metadata = session.metadata
    val queueState by viewModel.queueState.collectAsState()
    // Queue replacement/pagination is observable independently of transport ticks.
    val station = remember(queueState) { queueState.stations.firstOrNull { it.id == queueState.currentId } }
    val switchingStation = viewModel.switchingStation
    // Artwork and OSD labels always come from the requested station, never the outgoing stream.
    val pendingStation = viewModel.pendingStation.takeIf { switchingStation }
    val coverPresentation = radioCoverPresentation(metadata, pendingStation)
    val osdStation = radioOsdStationPresentation(
        metadata = metadata,
        selectedStation = station,
        pendingStation = pendingStation,
        switching = switchingStation,
        loadingLabel = stringResource(R.string.player_loading),
    )
    val panelNavigation = rememberPlayerPanelNavigation()
    var panel by panelNavigation
    var controlsVisible by rememberPlayerControlsVisible()
    val osd = com.ambient.tv.ui.player.rememberPlayerOsdController()
    val rootFocusRequester = rememberPlayerEngineFocus()
    val playFocusRequester = rememberPlayerPlayFocus()
    val audioSession = session.audioSession
    val radioSeekable = session.seekable
    val projectMBrowser = rememberProjectMBrowser(viewModel.projectmPresetCategoryKey)
    val shadertoyBrowser = com.ambient.tv.ui.common.shadertoy.rememberShadertoyBrowserFor(viewModel.visualizerMode)

    // The stream's ICY title may update many times per station. Only a new station id
    // reveals fresh channel information, after the new playback metadata is installed.
    var lastRadioStationId by remember(viewModel) { mutableStateOf<String?>(null) }
    val stationId = metadata?.takeIf { it.source == "radio" }?.mediaId
    LaunchedEffect(stationId) {
        if (com.ambient.tv.ui.player.channelIdentityChanged(lastRadioStationId, stationId) &&
            panel == UnifiedPlayerPanel.NONE) {
            osd.showChannelInfo()
        }
        if (stationId != null) lastRadioStationId = stationId
    }

    LaunchedEffect(metadata?.source) {
        if (metadata != null && metadata.source != "radio") onBack()
    }

    BackHandler(enabled = panel == UnifiedPlayerPanel.NONE) {
        if (controlsVisible) {
            runBestEffort { rootFocusRequester.requestFocus() }
            controlsVisible = false
        } else {
            onBack()
        }
    }

    com.ambient.tv.ui.player.PlayerControlsAutoHide(
        controlsVisible,
        session.playing,
        panel != UnifiedPlayerPanel.NONE,
        changingItem = switchingStation,
    ) { visible ->
        if (!visible) runBestEffort { rootFocusRequester.requestFocus() }
        controlsVisible = visible
    }

    RequestPlayerOverlayFocus(
        requester = playFocusRequester,
        enabled = controlsVisible && panel == UnifiedPlayerPanel.NONE,
        playbackStarted = session.playing,
        panelNavigation = panelNavigation,
    )

    CompositionLocalProvider(LocalPlayerPanelNavigation provides panelNavigation) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black)
                .focusRequester(rootFocusRequester)
                .onPreviewKeyEvent { event ->
                    handlePlayerOsdKey(
                        event.key,
                        event.type == KeyEventType.KeyDown,
                        OsdKeyState(
                            content = OsdContent.LIVE,
                            osdVisible = controlsVisible && !osd.closing,
                            panelOpen = panel != UnifiedPlayerPanel.NONE,
                            seekFeedbackVisible = osd.seekFeedback,
                            zapOsd = osd.shownByZap.value,
                            canSeekForward = false,
                            closing = osd.closing,
                        ),
                        OsdSeekSteps(0L),
                        object : OsdKeyTarget {
                            override fun isPlaying() = session.playing
                            override fun togglePlayback() = BackgroundPlaybackSession.userToggle()
                            override fun play() = BackgroundPlaybackSession.userPlay()
                            override fun pause() = BackgroundPlaybackSession.userPause()
                            override fun stop() {
                                BackgroundPlaybackSession.stop()
                                onBack()
                            }
                            override fun seek(deltaMs: Long, revealOsd: Boolean) = Unit
                            override fun showOsd() { osd.reveal() }
                            override fun hideSeekFeedback() { osd.reveal() }
                            override fun restart() = Unit
                            override fun next() {
                                if (panel == UnifiedPlayerPanel.NONE) osd.showChannelInfo()
                                viewModel.next()
                            }
                            override fun previousTrack() {
                                if (panel == UnifiedPlayerPanel.NONE) osd.showChannelInfo()
                                viewModel.previous()
                            }
                            override fun zap(delta: Int) {
                                if (panel == UnifiedPlayerPanel.NONE) osd.showChannelInfo()
                                if (delta > 0) viewModel.next() else viewModel.previous()
                            }
                        },
                    )
                }
                .focusable(),
        ) {
            val analyzer = session.analyzer
            when {
                coverPresentation == null -> Unit
                // Visualizers stay composed across every station change; a replacement
                // decoder does not need to replace the entire player UI with a logo.
                shadertoyBrowser != null -> com.ambient.tv.ui.common.shadertoy.ShadertoyVisualizer(
                    analyzer = analyzer,
                    showControls = false,
                    browser = shadertoyBrowser,
                    modifier = Modifier.fillMaxSize(),
                )
                viewModel.visualizerMode == "projectm" && ProjectMAvailability.isAvailable -> ProjectMVisualizer(
                    analyzer = analyzer,
                    intervalSeconds = viewModel.projectmPresetIntervalSeconds,
                    transitionSeconds = viewModel.projectmTransitionSeconds,
                    qualityKey = viewModel.projectmQualityKey,
                    categoryKey = viewModel.projectmPresetCategoryKey,
                    showControls = false,
                    browser = projectMBrowser,
                    modifier = Modifier.fillMaxSize(),
                )
                viewModel.visualizerMode != "off" && viewModel.visualizerMode != "cover" -> AudioPlaybackVisualizer(
                    modifier = Modifier.fillMaxSize(),
                    analyzer = analyzer,
                )
                else -> {
                    // Reuse the shared image-aware crossfade: it holds the previous
                    // cover until the next one is decoded, then fades directly to it.
                    // No Radio Browser splash, spinner, or intermediate system logo.
                    Crossfade(
                        targetState = coverPresentation.hasArtwork,
                        animationSpec = tween(200),
                        label = "radio-cover-availability",
                    ) { hasArtwork ->
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            if (hasArtwork) {
                                val shape = RoundedCornerShape(8.dp)
                                Box(
                                    Modifier.size(280.dp)
                                        .clip(shape)
                                        .background(Color.Black.copy(alpha = 0.72f))
                                        .border(1.dp, Color.White.copy(alpha = 0.18f), shape),
                                ) {
                                    CrossfadeBackdropImage(
                                        model = coverPresentation.artworkUrl
                                            ?: coverPresentation.fallbackUrls.firstOrNull(),
                                        contentDescription = coverPresentation.stationName,
                                        modifier = Modifier.fillMaxSize(),
                                        contentScale = ContentScale.Crop,
                                        headers = coverPresentation.headers,
                                        durationMillis = 200,
                                        retainPreviousOnError = false,
                                    )
                                }
                            } else if (viewModel.visualizerMode == "cover") {
                                // Stations without artwork use the existing spectrum,
                                // not an unrelated provider image.
                                AudioPlaybackVisualizer(
                                    modifier = Modifier.fillMaxSize(),
                                    analyzer = analyzer,
                                )
                            }
                        }
                    }
                }
            }

            if (com.ambient.tv.ui.mobile.LocalHandheldUi.current) {
                com.ambient.tv.ui.common.PlayerTouchLayer(
                    onToggleControls = {
                        if (panel == UnifiedPlayerPanel.NONE) {
                            if (!controlsVisible || osd.closing) osd.reveal() else osd.close()
                        }
                    },
                    onTogglePlayback = BackgroundPlaybackSession::userToggle,
                )
            }

            val radioOsdModel = osdStation?.let { target ->
                val position = remember(transport, session.generation, metadata?.source, metadata?.mediaId, target.switching) {
                    val generation = session.generation
                    val source = metadata?.source
                    val mediaId = metadata?.mediaId
                    val switching = target.switching
                    derivedStateOf(structuralEqualityPolicy()) {
                        radioTimelinePosition(transport.value, generation, source, mediaId, switching)
                    }
                }
                RadioOsdModel(
                        station = target.station,
                        stationId = target.stationId,
                        stationName = target.stationName,
                        nowPlaying = target.nowPlaying,
                        artworkUrl = target.artworkUrl,
                        artworkFallbackUrls = target.artworkFallbackUrls,
                        artworkHeaders = target.artworkHeaders,
                        playing = session.playing,
                        paused = com.ambient.tv.ui.player.shouldShowPlayerPaused(session.wantsToPlay,
                            active = metadata?.source == "radio", changingItem = target.switching,
                            ended = session.ended),
                        position = position,
                        durationMs = if (target.switching) 0L else session.durationMs,
                        seekable = !target.switching && radioSeekable,
                        favorite = if (target.switching) target.station?.let { viewModel.isFavorite(it.id) } == true else viewModel.favorite,
                        favoriteEnabled = !target.switching,
                        hasPrevious = viewModel.hasPrevious(),
                        hasNext = viewModel.hasNext(),
                        showAudio = audioSession != null,
                        onToggle = BackgroundPlaybackSession::userToggle,
                        onSeekBy = { deltaMs ->
                            // A duration without a seekable Media3 window is not permission to seek.
                            if (BackgroundPlaybackSession.canSeekCurrentRadioStream()) {
                                val current = BackgroundPlaybackSession.snapshot.value.status
                                BackgroundPlaybackSession.seekTo(
                                    radioSeekTarget(current.positionMs, current.durationMs, deltaMs),
                                )
                            }
                        },
                        onPrevious = {
                            if (panel == UnifiedPlayerPanel.NONE) osd.showChannelInfo()
                            viewModel.previous()
                        },
                        onNext = {
                            if (panel == UnifiedPlayerPanel.NONE) osd.showChannelInfo()
                            viewModel.next()
                        },
                        onFavorite = { if (!viewModel.switchingStation) viewModel.toggleFavorite() },
                        onStop = {
                            BackgroundPlaybackSession.stop()
                            onBack()
                        },
                        onBack = onBack,
                        onOpenAudio = { panel = UnifiedPlayerPanel.AUDIO },
                        onOpenVisualizer = { panel = UnifiedPlayerPanel.VISUALIZER },
                        onOpenSleep = { panel = UnifiedPlayerPanel.SLEEP },
                        onOpenSettings = { panel = UnifiedPlayerPanel.SETTINGS },
                )
            }
            if (radioOsdModel != null) {
                PublishPlayerOsd(radioOsdModel, visible = controlsVisible)

                val infoLines = buildList {
                    add(stringResource(R.string.player_nerd_backend) to "Media3")
                    osdStation.station?.let { current ->
                        current.codec?.takeIf { it.isNotBlank() }?.let {
                            add(stringResource(R.string.player_audio) to it)
                        }
                        current.bitrateKbps?.let {
                            add(stringResource(R.string.player_nerd_audio_bitrate) to "$it kbps")
                        }
                        radioStationSubtitle(
                            current,
                            LocalContext.current.resources.configuration.locales[0],
                        ).takeIf { it.isNotBlank() }?.let {
                            add(stringResource(R.string.player_playback_info) to it)
                        }
                    }
                }
                PublishPlayerPanel(
                    PlayerPanelModel(
                        scrimAlpha = 0.32f,
                        projectMBrowser = projectMBrowser,
                        shadertoyBrowser = shadertoyBrowser,
                        audioSession = audioSession,
                        hasVideo = false,
                        isLive = true,
                        scalingKey = "fit",
                        aspectKey = "auto",
                        zoomFactor = 1f,
                        speed = 1f,
                        onScalingChanged = null,
                        onAspectChanged = null,
                        onZoomChanged = null,
                        onSpeedChanged = null,
                        audioOptions = emptyList(),
                        selectedAudio = "",
                        onAudioSelected = {},
                        subtitleOptions = emptyList(),
                        selectedSubtitle = "",
                        onSubtitleSelected = {},
                        sleepTimer = BackgroundPlaybackSession.sleepTimer,
                        onSleepChanged = BackgroundPlaybackSession::setSleepTimer,
                        infoLines = infoLines,
                        showRenderer = false,
                        showVideo = false,
                        showAudio = audioSession != null,
                        showSubtitles = false,
                        showVisualizer = true,
                    ),
                )
            }

            // Never unmount the OSD during tuning: keep focus, stow state and the current
            // visibility animation. The same-frame model prevents an old station identity
            // from creating a blank OSD frame before PublishPlayerOsd's SideEffect runs.
            val locale = LocalContext.current.resources.configuration.locales[0]
            com.ambient.tv.ui.player.PublishPlayerDetail(remember(osdStation, locale) {
                osdStation?.takeIf(::radioOsdHasDetail)?.let { shown ->
                    val current = shown.station
                    com.ambient.tv.ui.player.playerDetailForRadio(
                        stationName = shown.stationName,
                        nowPlaying = shown.nowPlaying,
                        artworkUrl = shown.artworkUrl,
                        artworkFallbackUrls = shown.artworkFallbackUrls,
                        artworkHeaders = shown.artworkHeaders,
                        stationInfo = current?.let { radioStationSubtitle(it, locale) },
                        tags = current?.tags.orEmpty(),
                        codec = current?.codec,
                        bitrateKbps = current?.bitrateKbps,
                        stationId = shown.stationId,
                    )
                }
            })
            PersistentPlayerOverlays(
                hideSourceInfo = osdStation == null,
                expectedSourceIdentity = osdStation?.stationId,
                immediateOsdModel = radioOsdModel,
            )
        }
    }
}

/** Station streams are usually unbounded; only actual seekable windows get interactive controls. */
internal enum class RadioTimelineMode { LIVE, PROGRESS, SEEK }

internal fun radioTimelineMode(durationMs: Long, seekable: Boolean): RadioTimelineMode = when {
    durationMs <= 0L -> RadioTimelineMode.LIVE
    seekable -> RadioTimelineMode.SEEK
    else -> RadioTimelineMode.PROGRESS
}

internal fun radioTimelineFraction(positionMs: Long, durationMs: Long): Float =
    if (durationMs > 0L) (positionMs.coerceIn(0L, durationMs).toDouble() / durationMs.toDouble()).toFloat()
    else 0f

/** Unbounded live streams have no seek position. A full accent line denotes LIVE, not 100% played. */
internal fun radioTimelineAccentFill(positionMs: Long, durationMs: Long): Float =
    if (durationMs > 0L) radioTimelineFraction(positionMs, durationMs) else 1f

/** Saturate before addition to avoid overflow from large seek deltas. */
internal fun radioSeekTarget(positionMs: Long, durationMs: Long, deltaMs: Long): Long {
    if (durationMs <= 0L) return 0L
    val position = positionMs.coerceIn(0L, durationMs)
    return if (deltaMs >= 0L) position + deltaMs.coerceAtMost(durationMs - position)
    else position + deltaMs.coerceAtLeast(-position)
}

internal data class RadioOsdModel(
    val station: RadioStation?,
    val stationId: String,
    val stationName: String,
    val nowPlaying: String?,
    val artworkUrl: String?,
    val artworkFallbackUrls: List<String>,
    val artworkHeaders: Map<String, String>,
    val playing: Boolean,
    val paused: Boolean = false,
    val position: State<Long>,
    val durationMs: Long,
    val seekable: Boolean,
    val favorite: Boolean,
    val favoriteEnabled: Boolean = true,
    val hasPrevious: Boolean,
    val hasNext: Boolean,
    val showAudio: Boolean,
    val onToggle: () -> Unit,
    val onSeekBy: (Long) -> Unit,
    val onPrevious: () -> Unit,
    val onNext: () -> Unit,
    val onFavorite: () -> Unit,
    val onStop: () -> Unit,
    val onBack: () -> Unit,
    val onOpenAudio: () -> Unit,
    val onOpenVisualizer: () -> Unit,
    val onOpenSleep: () -> Unit,
    val onOpenSettings: () -> Unit,
) : PlayerOsdSpec {
    override val sourceIdentity: String get() = stationId

    @Composable
    override fun Content(visible: Boolean, panel: UnifiedPlayerPanel) {
        val playFocusRequester = rememberPlayerPlayFocus()
        val seekFocusRequester = rememberPlayerSeekFocus()
        val osd = com.ambient.tv.ui.player.rememberPlayerOsdController()
        val header = radioHeaderPresentation(stationName, nowPlaying, systemName(MediaSystem.RADIO))
        val timelineDurationMs = rememberPlayerTimelineDuration(
            sourceIdentity = "radio:$stationId",
            durationMs = durationMs,
            retainDuration = false,
        )
        val hasSeekbar = radioTimelineMode(timelineDurationMs, seekable) == RadioTimelineMode.SEEK
        PlayerOverlayVisibility(visible = visible) {
            ReferencePlayerOverlayBackground()
            ReferencePlayerClock(
                liveLabel = "LIVE",
                modifier = Modifier
                    .align(androidx.compose.ui.Alignment.TopEnd)
                    .padding(top = 34.dp, end = 48.dp),
            )
            ReferencePlayerBottomContent(onTogglePlayback = onToggle) {
                // Replace only the header artwork/composition on station identity changes.
                // The OSD host, focus and button animations remain the same instance.
                key(stationId) {
                    ReferencePlayerHeader(
                        // Radio matches TVHeadend: station and live status are context,
                        // the current track is the headline and the artist is its subtitle.
                        modifier = Modifier.heightIn(min = deviceDp(104.dp, 56.dp)),
                        title = header.title,
                        contextLine = header.contextLine + "  •  " + stringResource(R.string.tvh_live).uppercase(),
                        subtitle = header.subtitle,
                        artworkUrl = artworkUrl,
                        artworkFallbackUrls = artworkFallbackUrls,
                        artworkHeaders = artworkHeaders,
                        artworkAspectRatio = 1f,
                        showPaused = paused && !hasSeekbar,
                    )
                }
                // Match Live-TV radio: the timeline is always present under the header.
                // No EPG/duration for an ordinary internet radio stream means a passive
                // live indicator, not a fake zero-length, interactive seek control.
                PlayerTimelineSlot {
                    if (hasSeekbar) {
                        TvPlayerSeekBar(
                            positionMs = position.value.coerceIn(0L, timelineDurationMs),
                            durationMs = timelineDurationMs,
                            paused = paused,
                            onSeekBy = onSeekBy,
                            onInteraction = osd::interact,
                            onTogglePlayback = onToggle,
                            onPlay = { if (!playing) BackgroundPlaybackSession.userPlay() },
                            showEndTime = false,
                            modifier = Modifier.focusRequester(seekFocusRequester),
                        )
                    } else {
                        PlayerOsdProgressTrack(
                            progress = if (timelineDurationMs > 0L) radioTimelineAccentFill(position.value, timelineDurationMs) else 1f,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                PlayerTechBadgeRow {
                    MetaBadge(systemName(MediaSystem.RADIO), emphasized = true)
                    MetaBadge("LIVE", emphasized = true)
                    station?.codec?.takeIf { it.isNotBlank() }?.let { MetaBadge(it) }
                                         com.ambient.tv.ui.player.PlaybackRateBadge(hasVideo = false,
                         audioFallbackBits = station?.bitrateKbps?.toLong()?.times(1000L))
                    station?.countryCode?.takeIf { it.isNotBlank() }?.let { MetaBadge(it) }
                    station?.localizedLanguageNames(
                        LocalContext.current.resources.configuration.locales[0],
                    )?.firstOrNull()?.let { MetaBadge(it) }
                }
                PlayerControlBar(
                    player = com.ambient.tv.ui.player.OsdPlayer.RADIO,
                    leftContent = {
                        PlayerIconButton(
                            Icons.Filled.SkipPrevious,
                            stringResource(R.string.companion_previous),
                            onPrevious,
                            enabled = hasPrevious,
                            osd = com.ambient.tv.ui.player.OsdButton.NEXT,
                        )
                        PlayerIconButton(
                            if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            stringResource(if (playing) R.string.player_pause else R.string.player_play),
                            onToggle,
                            modifier = Modifier.focusRequester(playFocusRequester),
                            primary = true,
                        )
                        PlayerIconButton(
                            Icons.Filled.Stop,
                            stringResource(R.string.player_stop),
                            onStop,
                            osd = com.ambient.tv.ui.player.OsdButton.STOP,
                        )
                        PlayerIconButton(
                            Icons.Filled.SkipNext,
                            stringResource(R.string.companion_next),
                            onNext,
                            enabled = hasNext,
                            osd = com.ambient.tv.ui.player.OsdButton.NEXT,
                        )
                    },
                    rightContent = {
                        PlayerExitButton(onBack)
                        PlayerIconButton(
                            if (favorite) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                            stringResource(if (favorite) R.string.radio_remove_favorite else R.string.radio_add_favorite),
                            onFavorite,
                            selected = favorite,
                            enabled = favoriteEnabled,
                            osd = com.ambient.tv.ui.player.OsdButton.FAVORITE,
                        )
                        if (showAudio) {
                            PlayerIconButton(
                                Icons.AutoMirrored.Filled.VolumeUp,
                                stringResource(R.string.player_audio),
                                onOpenAudio,
                                selected = panel.isAudio,
                                osd = com.ambient.tv.ui.player.OsdButton.AUDIO,
                            )
                        }
                        PlayerIconButton(
                            Icons.Filled.GraphicEq,
                            stringResource(R.string.player_visualizer),
                            onOpenVisualizer,
                            selected = panel.isVisualizer,
                            osd = com.ambient.tv.ui.player.OsdButton.VISUALIZER,
                        )
                        PlayerSleepTimerButton(onOpenSleep, selected = panel == UnifiedPlayerPanel.SLEEP)
                        com.ambient.tv.ui.player.PlayerDetailsButton()
                        PlayerIconButton(
                            Icons.Filled.Settings,
                            stringResource(R.string.player_playback_settings),
                            onOpenSettings,
                            selected = panel != UnifiedPlayerPanel.NONE,
                        )
                    },
                )
            }
        }
    }
}

/** The live transport clock is consumed by the visible timeline only. Runtime audio objects
 * stay in this projection so a decoder swap or seekability update still refreshes the chrome. */
internal data class RadioPlayerChromeState(
    val metadata: com.ambient.tv.ui.player.PlaybackMetadata?,
    val generation: Long,
    val playing: Boolean,
    val wantsToPlay: Boolean,
    val ended: Boolean,
    val durationMs: Long,
    val audioSession: com.ambient.tv.ui.player.AudioSession?,
    val analyzer: com.ambient.tv.ui.player.backend.AudioSpectrumAnalyzer?,
    val seekable: Boolean,
)

internal fun radioPlayerChromeState(
    snapshot: BackgroundPlaybackSession.Snapshot,
    audioSession: com.ambient.tv.ui.player.AudioSession?,
    analyzer: com.ambient.tv.ui.player.backend.AudioSpectrumAnalyzer?,
    seekable: Boolean,
): RadioPlayerChromeState = RadioPlayerChromeState(
    metadata = snapshot.metadata,
    generation = snapshot.generation,
    playing = snapshot.playing,
    wantsToPlay = snapshot.wantsToPlay,
    ended = snapshot.status.ended,
    durationMs = snapshot.status.durationMs,
    audioSession = audioSession,
    analyzer = analyzer,
    seekable = seekable,
)

/** A retained OSD must not read the position of a newly acquired stream. */
internal fun radioTimelinePosition(
    snapshot: BackgroundPlaybackSession.Snapshot,
    generation: Long,
    source: String?,
    mediaId: String?,
    switching: Boolean,
): Long = if (!switching && snapshot.generation == generation &&
    snapshot.metadata?.source == source && snapshot.metadata?.mediaId == mediaId
) snapshot.status.positionMs else 0L

@Composable
internal fun rememberRadioPlayerChrome(
    transport: State<BackgroundPlaybackSession.Snapshot>,
): State<RadioPlayerChromeState> = remember(transport) {
    derivedStateOf(structuralEqualityPolicy()) {
        radioPlayerChromeState(
            transport.value,
            BackgroundPlaybackSession.currentAudioSession(),
            BackgroundPlaybackSession.currentAudioSpectrum(),
            BackgroundPlaybackSession.canSeekCurrentRadioStream(),
        )
    }
}
