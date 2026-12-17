package com.ambient.tv.ui.spotify

import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged

import com.ambient.tv.ui.player.PlayerPanelVisibility
import com.ambient.tv.ui.player.PlayerOverlayVisibility
import com.ambient.tv.ui.common.rememberPlayerPanelNavigation
import com.ambient.tv.ui.common.LocalPlayerPanelNavigation
import com.ambient.tv.ui.mobile.deviceDp

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.filled.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import com.ambient.tv.ui.performance.LocalPerformanceProfile
import com.ambient.tv.ui.performance.PerformanceOsd
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.foundation.focusable
import androidx.activity.compose.BackHandler
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.ambient.tv.R
import com.ambient.tv.ui.common.ArtworkImage
import com.ambient.tv.ui.common.MetaBadge
import com.ambient.tv.ui.player.PlayerTechBadgeRow
import com.ambient.tv.ui.common.ScreensaverArtworkRegistry
import com.ambient.tv.ui.common.AudioPlaybackVisualizer
import com.ambient.tv.ui.common.projectm.LocalProjectMBrowser
import com.ambient.tv.ui.common.projectm.ProjectMVisualizer
import com.ambient.tv.ui.common.projectm.ProjectMAvailability
import com.ambient.tv.ui.common.projectm.rememberProjectMBrowser
import com.ambient.tv.ui.common.TvActionButton
import com.ambient.tv.ui.common.PlayerExitButton
import com.ambient.tv.ui.common.PlayerIconButton
import com.ambient.tv.ui.common.PlayerPanelEntry
import com.ambient.tv.ui.common.PlayerControlBar
import com.ambient.tv.ui.common.UnifiedBackendPlayerPanel
import com.ambient.tv.ui.common.UnifiedPlayerPanel
import com.ambient.tv.ui.player.TvPlayerSeekBar
import com.ambient.tv.ui.player.PlayerTimelineSlot
import com.ambient.tv.ui.player.rememberPlayerTimelineDuration
import com.ambient.tv.ui.player.SleepTimerConfig
import com.ambient.tv.ui.player.ReferencePlayerBottomContent
import com.ambient.tv.ui.player.ReferencePlayerClock
import com.ambient.tv.ui.player.ReferencePlayerHeader
import com.ambient.tv.ui.player.ReferencePlayerOverlayBackground
import com.ambient.tv.ui.player.RequestPlayerOverlayFocus
import com.ambient.tv.ui.player.handlePlayerOsdKey
import com.ambient.tv.ui.player.OsdKeyState
import com.ambient.tv.ui.player.OsdContent
import com.ambient.tv.ui.player.OsdSeekSteps
import com.ambient.tv.ui.player.OsdKeyTarget
import com.ambient.tv.util.runBestEffort

@Composable
fun SpotifyPlayerScreen(onBack: (String?) -> Unit, viewModel: SpotifyPlayerViewModel = hiltViewModel()) {
    // Stop can clear the engine snapshot before navigation. Keep the last actual track so
    // returning after Stop, Next or Previous has the same precise destination as Back.
    val trackId by remember(viewModel) {
        viewModel.state.map { it.current?.id }.distinctUntilChanged()
    }.collectAsState(initial = viewModel.state.value.current?.id)
    var lastTrackId by remember { mutableStateOf(trackId) }
    SideEffect { if (trackId != null) lastTrackId = trackId }
    com.ambient.tv.ui.player.PersistentPlayerChrome(viewModel, observeMediaPerformanceIdentity = false) {
        val chrome = com.ambient.tv.ui.player.LocalPlayerChromeState.current
        SideEffect { chrome?.panels?.performanceSession?.observeItem(trackId) }
        SpotifyPlayerContent({ onBack(lastTrackId) }, viewModel)
    }
}

@Composable
private fun SpotifyPlayerContent(onBack: () -> Unit, viewModel: SpotifyPlayerViewModel) {
    val handheld = com.ambient.tv.ui.mobile.LocalHandheldUi.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val playback = viewModel.state.collectAsState()
    // Transport position ticks belong to the seekbar, not to the full visualizer/OSD tree.
    val state by rememberSpotifyPlayerChrome(playback)
    val operationFeedback by viewModel.operationFeedback.collectAsState()
    val track = state.current
    val timelineDurationMs = rememberPlayerTimelineDuration(
        sourceIdentity = track?.uri ?: "spotify:waiting",
        durationMs = state.durationMs,
        fallbackDurationMs = track?.durationMs ?: 0L,
    )
    val paused = com.ambient.tv.ui.player.shouldShowPlayerPaused(state.playing,
        active = state.connected && track != null)
    val art = track?.album?.images?.firstOrNull()?.url
    var configuredVisualizer by remember { mutableStateOf(viewModel.visualizerMode) }
    val appContext = androidx.compose.ui.platform.LocalContext.current
    val shadertoySupported = remember { com.ambient.tv.ui.common.shadertoy.ShadertoyAvailability.isSupported(appContext) }
    val audioReactive = configuredVisualizer == "spectrum" || configuredVisualizer == "projectm" ||
        configuredVisualizer == com.ambient.tv.ui.common.shadertoy.SHADERTOY_MODE
    var pcmTapAvailable by remember(configuredVisualizer) { mutableStateOf(true) }
    LaunchedEffect(art) { art?.let { ScreensaverArtworkRegistry.offer(it) } }
    DisposableEffect(configuredVisualizer, audioReactive, lifecycleOwner) {
        fun updatePcm(enabled: Boolean) {
            if (audioReactive) pcmTapAvailable = if (enabled) viewModel.setAudioReactiveVisualsEnabled(true) else {
                viewModel.setAudioReactiveVisualsEnabled(false)
                pcmTapAvailable
            }
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> updatePcm(true)
                Lifecycle.Event.ON_PAUSE, Lifecycle.Event.ON_STOP -> updatePcm(false)
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) updatePcm(true)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            if (audioReactive) viewModel.setAudioReactiveVisualsEnabled(false)
        }
    }
    val visualizerMode = when {
        configuredVisualizer == "projectm" && !ProjectMAvailability.isAvailable -> "cover"
        configuredVisualizer == com.ambient.tv.ui.common.shadertoy.SHADERTOY_MODE && !shadertoySupported -> "cover"
        audioReactive && !pcmTapAvailable -> "cover"
        else -> configuredVisualizer
    }
    var controlsVisible by com.ambient.tv.ui.player.rememberPlayerControlsVisible()
    val osd = com.ambient.tv.ui.player.rememberPlayerOsdController()
    val panelNavigation = rememberPlayerPanelNavigation()
    var panel by panelNavigation
    com.ambient.tv.ui.common.OperationFeedbackScope(
        viewModel.feedback, "spotify:player", controlsVisible && panel == UnifiedPlayerPanel.NONE,
    )
    val seekFocusRequester = com.ambient.tv.ui.player.rememberPlayerSeekFocus()
    val primaryFocusRequester = com.ambient.tv.ui.player.rememberPlayerPlayFocus()
    val rootFocusRequester = com.ambient.tv.ui.player.rememberPlayerEngineFocus()
    BackHandler(enabled = panel == UnifiedPlayerPanel.NONE) {
        when {
            handheld -> onBack()
            controlsVisible -> {
                runBestEffort { rootFocusRequester.requestFocus() }
                controlsVisible = false
            }
            else -> onBack()
        }
    }
    com.ambient.tv.ui.player.PlayerControlsAutoHide(
        controlsVisible, state.playing, panel != UnifiedPlayerPanel.NONE,
    ) { visible ->
        if (!visible) runBestEffort { rootFocusRequester.requestFocus() }
        controlsVisible = visible
    }
    RequestPlayerOverlayFocus(
        requester = primaryFocusRequester,
        enabled = controlsVisible && panel == UnifiedPlayerPanel.NONE,
        playbackStarted = state.playing,
        panelNavigation = panelNavigation,
    )
    fun seekBy(deltaMs: Long) {
        osd.interact()
        viewModel.seek(deltaMs)
    }
    fun seekInMode(deltaMs: Long) {
        seekBy(deltaMs)
        osd.showSeekFeedback()
    }
    val projectm by viewModel.projectmSettingsChanges.collectAsState(initial = viewModel.projectmSettings())
    val projectMBrowser = rememberProjectMBrowser(projectm.categoryKey)
    val shadertoyBrowser = com.ambient.tv.ui.common.shadertoy.rememberShadertoyBrowserFor(visualizerMode)
    CompositionLocalProvider(
        LocalProjectMBrowser provides projectMBrowser,
        com.ambient.tv.ui.common.shadertoy.LocalShadertoyBrowser provides shadertoyBrowser,
        LocalPlayerPanelNavigation provides panelNavigation,
    ) {
    Box(Modifier.fillMaxSize().background(Color.Black).focusRequester(rootFocusRequester).onPreviewKeyEvent { event ->
        // Shared remote handling (PlayerOsdKeys) for music: −10 s / +30 s jumps, tracks for next/previous.
        handlePlayerOsdKey(
            event.key, event.type == KeyEventType.KeyDown,
            OsdKeyState(OsdContent.MUSIC, controlsVisible && !osd.seekFeedback && !osd.closing, panel != UnifiedPlayerPanel.NONE, osd.seekFeedback, closing = osd.closing, seekBarFocused = osd.seekBarFocused),
            com.ambient.tv.ui.player.progressiveOsdSeekSteps(viewModel.seekJumpMs, playback.value.positionMs, timelineDurationMs, osd,
                backMs = 10_000L, forwardMs = 30_000L),
            object : OsdKeyTarget {
                override fun isPlaying() = state.playing
                override fun togglePlayback() { viewModel.toggle() }
                override fun play() { viewModel.play() }
                override fun pause() { viewModel.pause() }
                // Without a picture there is nothing left to show: Stop also leaves the player.
                override fun stop() { viewModel.stop(); onBack() }
                override fun seek(deltaMs: Long, revealOsd: Boolean) {
                    if (revealOsd) { seekBy(deltaMs); osd.reveal() } else seekInMode(deltaMs)
                }
                override fun showOsd() { osd.reveal() }
                override fun hideSeekFeedback() { osd.reveal() }
                override fun restart() = Unit
                override fun next() { viewModel.next() }
                override fun previousTrack() { viewModel.previous() }
                override fun zap(delta: Int) = Unit
            },
        )
    }.focusable()) {
        when (visualizerMode) {
            "spectrum" -> AudioPlaybackVisualizer(Modifier.fillMaxSize(), analyzer = viewModel.analyzer)
            "projectm" -> ProjectMVisualizer(
                analyzer = viewModel.analyzer,
                intervalSeconds = projectm.intervalSeconds,
                transitionSeconds = projectm.transitionSeconds,
                qualityKey = projectm.qualityKey,
                categoryKey = projectm.categoryKey,
                showControls = false,
                browser = projectMBrowser,
                modifier = Modifier.fillMaxSize(),
            )
            com.ambient.tv.ui.common.shadertoy.SHADERTOY_MODE -> shadertoyBrowser?.let { browser ->
                com.ambient.tv.ui.common.shadertoy.ShadertoyVisualizer(
                    analyzer = viewModel.analyzer,
                    showControls = false,
                    browser = browser,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            "cover" -> if (art != null) {
                val coverMod = if (LocalPerformanceProfile.current.allowBlur) {
                    Modifier.fillMaxSize().blur(42.dp).alpha(0.30f)
                } else {
                    Modifier.fillMaxSize().alpha(0.30f)
                }
                ArtworkImage(art, track.name.orEmpty(), coverMod, contentScale = ContentScale.Crop, placeholder = false)
            }
        }
        if (visualizerMode == "spectrum" || visualizerMode == "projectm" || visualizerMode == com.ambient.tv.ui.common.shadertoy.SHADERTOY_MODE) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.28f)))
        }
        if (com.ambient.tv.ui.mobile.LocalHandheldUi.current) {
            com.ambient.tv.ui.common.PlayerTouchLayer(
                onToggleControls = {
                    if (panel == UnifiedPlayerPanel.NONE) {
                        if (!controlsVisible || osd.closing) osd.reveal() else osd.close()
                    }
                },
                onTogglePlayback = viewModel::toggle,
                onSeekBack = { seekBy(-viewModel.seekJumpMs) },
                onSeekForward = { seekBy(viewModel.seekJumpMs) },
            )
        }
        PerformanceOsd(mediaPlayback = false, draw = track != null && panel != UnifiedPlayerPanel.DETAILS,
            externalContent = { level ->
                if (level >= 1) {
                    com.ambient.tv.ui.performance.PerformanceLine(
                        stringResource(R.string.settings_spotify_audio_quality),
                        stringResource(R.string.unit_kbps, com.ambient.tv.ui.player.videoImagePreferences(androidx.compose.ui.platform.LocalContext.current).spotifyBitrateKbps))
                }
            })
        PlayerOverlayVisibility(visible = controlsVisible) {
            ReferencePlayerOverlayBackground()
            ReferencePlayerClock(
                liveLabel = null,
                modifier = Modifier.align(Alignment.TopEnd).padding(top = 34.dp, end = deviceDp(48.dp, 16.dp)),
            )
            ReferencePlayerBottomContent(onTogglePlayback = viewModel::toggle) {
                ReferencePlayerHeader(
                    title = track?.name ?: stringResource(R.string.spotify_connect_default_title),
                    artworkUrl = art,
                    contextLine = listOfNotNull(
                        com.ambient.tv.ui.common.systemName(com.ambient.tv.ui.common.MediaSystem.SPOTIFY),
                        (if (state.connected) state.deviceName else stringResource(R.string.spotify_connect_wait)).takeIf { it.isNotBlank() },
                    ).joinToString("  •  "),
                    subtitle = track?.artists?.joinToString(", ") { it.name },
                    artworkAspectRatio = 1f,
                    artworkContentScale = ContentScale.Crop,
                )
                PlayerTimelineSlot {
                    TvPlayerSeekBar(
                        playback.value.positionMs,
                        timelineDurationMs,
                        onSeekBy = ::seekBy,
                        onInteraction = osd::interact,
                        onTogglePlayback = viewModel::toggle,
                        onPlay = viewModel::play,
                        paused = paused,
                        modifier = Modifier.focusRequester(seekFocusRequester),
                    )
                }
                PlayerTechBadgeRow {
                    MetaBadge(com.ambient.tv.ui.common.systemName(com.ambient.tv.ui.common.MediaSystem.SPOTIFY), emphasized = true)
                    MetaBadge("NATIVE")
                    if (state.connected && track != null) {
                        val quality = com.ambient.tv.ui.player.videoImagePreferences(androidx.compose.ui.platform.LocalContext.current).spotifyBitrateKbps
                        com.ambient.tv.ui.player.formatNerdBitrate(quality.toLong() * 1000L)?.let { MetaBadge("≈$it") }
                    }
                    if (state.connected) MetaBadge(state.deviceName)
                }
                PlayerControlBar(
                    player = com.ambient.tv.ui.player.OsdPlayer.SPOTIFY,
                    leftContent = {
                        PlayerIconButton(Icons.Default.SkipPrevious, stringResource(R.string.spotify_previous), viewModel::previous, enabled = state.canSkipPrevious, osd = com.ambient.tv.ui.player.OsdButton.NEXT)
                        PlayerIconButton(
                            if (state.playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                            stringResource(if (state.playing) R.string.spotify_pause else R.string.player_play),
                            viewModel::toggle,
                            modifier = Modifier.focusRequester(primaryFocusRequester),
                            primary = true,
                        )
                        PlayerIconButton(Icons.Default.Stop, stringResource(R.string.player_stop), { viewModel.stop(); onBack() }, osd = com.ambient.tv.ui.player.OsdButton.STOP)
                        PlayerIconButton(Icons.Default.SkipNext, stringResource(R.string.spotify_next), viewModel::next, enabled = state.canSkipNext, osd = com.ambient.tv.ui.player.OsdButton.NEXT)
                    },
                    rightContent = {
                        PlayerExitButton(onBack)
                        com.ambient.tv.ui.common.PlayerSleepTimerButton({ panel = UnifiedPlayerPanel.SLEEP }, selected = panel == UnifiedPlayerPanel.SLEEP)
                        PlayerIconButton(Icons.Default.Shuffle, stringResource(R.string.spotify_shuffle), viewModel::shuffle,
                            selected = state.shuffle, osd = com.ambient.tv.ui.player.OsdButton.SHUFFLE)
                        PlayerIconButton(Icons.Default.Repeat, stringResource(R.string.spotify_repeat, state.repeatMode), viewModel::repeat,
                            selected = state.repeatMode != 0, osd = com.ambient.tv.ui.player.OsdButton.REPEAT)
                        PlayerIconButton(Icons.AutoMirrored.Filled.VolumeDown, stringResource(R.string.spotify_volume_down), { viewModel.volume(-5) }, osd = com.ambient.tv.ui.player.OsdButton.VOLUME)
                        PlayerIconButton(Icons.AutoMirrored.Filled.VolumeUp, stringResource(R.string.spotify_volume_up), { viewModel.volume(5) }, osd = com.ambient.tv.ui.player.OsdButton.VOLUME)
                        PlayerIconButton(Icons.Default.GraphicEq, stringResource(R.string.player_visualizer), { panel = UnifiedPlayerPanel.VISUALIZER }, selected = panel.isVisualizer, osd = com.ambient.tv.ui.player.OsdButton.VISUALIZER)
                        PlayerIconButton(Icons.Default.Settings, stringResource(R.string.player_playback_settings), { panel = UnifiedPlayerPanel.SETTINGS }, selected = panel != UnifiedPlayerPanel.NONE && !panel.isVisualizer)
                    },
                )
                val commandError = operationFeedback ?: state.error?.let {
                    com.ambient.tv.notifications.OperationFeedback("spotify:engine", "spotify:player",
                        R.string.feedback_playback_command_failed)
                }
                commandError?.let { com.ambient.tv.ui.common.OperationFeedbackContent(it) }
            }
        }
        PlayerPanelVisibility(panel) { displayedPanel ->
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.32f)))
            UnifiedBackendPlayerPanel(
                panel = displayedPanel,
                onPanelChange = { panel = it },
                hasVideo = false,
                isLive = false,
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
                sleepTimer = com.ambient.tv.ui.player.SleepSession.config,
                onSleepChanged = com.ambient.tv.ui.player.SleepSession::set,
                infoLines = buildList {
                    add(stringResource(R.string.player_nerd_backend) to "Spotify Native")
                    track?.artists?.joinToString(", ") { it.name }?.takeIf { it.isNotBlank() }?.let { add(stringResource(R.string.player_audio) to it) }
                    (if (state.connected) state.deviceName else stringResource(R.string.spotify_connect_wait)).takeIf { it.isNotBlank() }?.let { add(stringResource(R.string.player_playback_info) to it) }
                },
                showRenderer = false,
                showVideo = false,
                showAudio = false,
                showSubtitles = false,
                showVisualizer = true,
                settingsExtras = {
                    Text(stringResource(R.string.audio_spotify_native_hint), style = MaterialTheme.typography.bodySmall)
                    PlayerPanelEntry(Icons.Default.GraphicEq, stringResource(R.string.spotify_visual, configuredVisualizer), configuredVisualizer, onClick = {
                        configuredVisualizer = when (configuredVisualizer) {
                            "cover" -> "spectrum"
                            "spectrum" -> "projectm"
                            "projectm" -> if (shadertoySupported) com.ambient.tv.ui.common.shadertoy.SHADERTOY_MODE else "off"
                            com.ambient.tv.ui.common.shadertoy.SHADERTOY_MODE -> "off"
                            else -> "cover"
                        }
                        viewModel.setVisualizerMode(configuredVisualizer)
                    })
                    PlayerPanelEntry(Icons.Default.Shuffle, stringResource(R.string.spotify_shuffle), if (state.shuffle) stringResource(R.string.player_on) else stringResource(R.string.player_off), onClick = viewModel::shuffle)
                    PlayerPanelEntry(Icons.Default.Repeat, stringResource(R.string.spotify_repeat, state.repeatMode), state.repeatMode.toString(), onClick = viewModel::repeat)
                    PlayerPanelEntry(Icons.AutoMirrored.Filled.VolumeUp, stringResource(R.string.spotify_volume_up), "${state.volume}%", onClick = { viewModel.volume(5) })
                },
                modifier = Modifier.align(Alignment.CenterEnd),
            )
        }
    }
    }
}
private fun formatMs(ms: Long): String = com.ambient.tv.ui.common.formatPlaybackClock(ms)

/** Only the fields consumed by player chrome. Queue contents and transport ticks are not UI
 * dependencies here; the derived next/previous capability remains authoritative. */
internal data class SpotifyPlayerChromeState(
    val current: com.ambient.tv.spotify.SpotifyTrack?,
    val durationMs: Long,
    val connected: Boolean,
    val playing: Boolean,
    val deviceName: String,
    val canSkipPrevious: Boolean,
    val canSkipNext: Boolean,
    val shuffle: Boolean,
    val repeatMode: Int,
    val volume: Int,
    val error: String?,
)

internal fun spotifyPlayerChromeState(state: com.ambient.tv.spotify.SpotifyPlaybackState): SpotifyPlayerChromeState =
    SpotifyPlayerChromeState(
        current = state.current,
        durationMs = state.durationMs,
        connected = state.connected,
        playing = state.playing,
        deviceName = state.deviceName,
        canSkipPrevious = state.canSkipPrevious,
        canSkipNext = state.canSkipNext,
        shuffle = state.shuffle,
        repeatMode = state.repeatMode,
        volume = state.volume,
        error = state.error,
    )

@Composable
internal fun rememberSpotifyPlayerChrome(
    playback: State<com.ambient.tv.spotify.SpotifyPlaybackState>,
): State<SpotifyPlayerChromeState> = remember(playback) {
    derivedStateOf(structuralEqualityPolicy()) { spotifyPlayerChromeState(playback.value) }
}
