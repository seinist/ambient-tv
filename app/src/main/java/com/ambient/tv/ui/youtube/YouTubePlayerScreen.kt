@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ambient.tv.ui.youtube

import com.ambient.tv.ui.common.describesSetting
import com.ambient.tv.ui.player.findActivity
import com.ambient.tv.ui.player.PlayerOverlayVisibility
import com.ambient.tv.ui.player.PlayerPanelVisibility
import com.ambient.tv.ui.common.rememberPlayerPanelNavigation
import com.ambient.tv.ui.common.LocalPlayerPanelNavigation
import androidx.compose.runtime.CompositionLocalProvider
import com.ambient.tv.ui.mobile.deviceDp

import com.ambient.tv.ui.player.BackgroundPlaybackSession
import com.ambient.tv.ui.player.PlaybackMetadata
import com.ambient.tv.ui.player.PlaybackSessionContent
import com.ambient.tv.ui.player.PlaybackItemControls
import com.ambient.tv.ui.player.LocalPlaybackItemControls
import com.ambient.tv.ui.player.LocalPlaybackMetadata
import com.ambient.tv.ui.player.Media3PlaybackHandle
import com.ambient.tv.ui.player.Media3VideoTexture
import com.ambient.tv.ui.player.LocalPersistentPlaybackVideoHost
import com.ambient.tv.ui.player.HdrSupport
import com.ambient.tv.ui.player.NextUpCandidate
import com.ambient.tv.ui.player.NextUpConfig
import com.ambient.tv.ui.navigation.Destinations
import com.ambient.tv.ui.player.SleepTimerConfig
import com.ambient.tv.ui.player.rememberPlaybackSleepTimer
import com.ambient.tv.ui.player.PlaybackArtworkCard
import com.ambient.tv.ui.player.PlayerBufferingSpinner
import com.ambient.tv.ui.player.media3WaitingForPlaybackPicture
import com.ambient.tv.ui.player.waitingForPlaybackPicture
import com.ambient.tv.ui.player.ReferencePlayerBottomContent
import com.ambient.tv.ui.player.ReferencePlayerClock
import com.ambient.tv.ui.player.ReferencePlayerHeader
import com.ambient.tv.ui.player.ReferencePlayerOverlayBackground
import com.ambient.tv.ui.player.RequestPlayerOverlayFocus
import com.ambient.tv.ui.player.rememberMedia3NerdStats
import com.ambient.tv.ui.player.PlaybackPerformanceNotice
import com.ambient.tv.ui.player.PlaybackNerdStatsOverlay
import com.ambient.tv.ui.player.PlaybackFpsOverlay
import com.ambient.tv.ui.player.playbackOverlayFps
import com.ambient.tv.ui.player.rememberDisplayRefreshHz
import com.ambient.tv.ui.player.rememberMedia3PlaybackFps
import com.ambient.tv.ui.player.rememberMedia3NerdOverlayModel
import com.ambient.tv.ui.player.rememberMpvNerdOverlayModel
import com.ambient.tv.ui.player.rememberVlcNerdOverlayModel
import com.ambient.tv.ui.player.media3LoadHint
import com.ambient.tv.ui.player.mpvLoadHint
import com.ambient.tv.ui.player.vlcLoadHint
import com.ambient.tv.ui.player.formatNerdBitrate
import com.ambient.tv.ui.player.formatNerdDurationMs
import com.ambient.tv.ui.player.formatNerdByteRate
import com.ambient.tv.ui.player.formatNerdSeconds
import com.ambient.tv.ui.player.formatNerdFps
import com.ambient.tv.ui.player.formatNerdHz
import com.ambient.tv.ui.player.formatMpvScalerName
import com.ambient.tv.ui.player.formatMpvUpscalerForStats
import com.ambient.tv.ui.player.formatMpvScalerStat
import com.ambient.tv.ui.player.formatMpvDebandStat
import com.ambient.tv.ui.player.formatNerdBytes

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.Modifier
import androidx.compose.ui.zIndex
import com.ambient.tv.ui.player.PLAYER_SETTINGS_PANEL_Z_INDEX
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Subscriptions
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import com.ambient.tv.ui.player.seekToPlaybackPosition
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import com.ambient.tv.R
import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.ui.common.MetaBadge
import com.ambient.tv.ui.player.PlayerTechBadgeRow
import com.ambient.tv.ui.common.PlayerDropUpSelector
import com.ambient.tv.ui.common.PlayerTouchLayer
import com.ambient.tv.ui.common.PlayerPinchZoom
import com.ambient.tv.ui.common.pinchVideoAspectRatio
import com.ambient.tv.ui.player.VideoPresentation
import com.ambient.tv.ui.player.resizeKey
import com.ambient.tv.ui.player.aspectKey
import com.ambient.tv.ui.player.videoAspectRatio
import com.ambient.tv.ui.player.videoResizeMode
import com.ambient.tv.ui.common.TvActionButton
import com.ambient.tv.ui.common.PlayerExitButton
import com.ambient.tv.ui.common.PlayerIconButton
import com.ambient.tv.ui.common.PlayerSleepTimerButton
import com.ambient.tv.ui.common.PlayerControlBar
import com.ambient.tv.ui.common.UnifiedBackendPlayerPanel
import com.ambient.tv.ui.common.UnifiedPlayerPanel
import com.ambient.tv.ui.player.PlaybackSeekCoordinator
import com.ambient.tv.ui.player.TvPlayerSeekBar
import com.ambient.tv.ui.player.PlayerTimelineSlot
import com.ambient.tv.ui.player.rememberPlayerTimelineDuration
import com.ambient.tv.ui.player.backend.MpvBackendAvailability
import com.ambient.tv.ui.player.backend.MpvVideoSurface
import com.ambient.tv.ui.player.backend.PlaybackBackend
import com.ambient.tv.ui.player.backend.PlaybackBackendResolver
import com.ambient.tv.ui.player.backend.VlcVideoSurface
import com.ambient.tv.ui.player.backend.rememberMpvPlaybackController
import com.ambient.tv.ui.player.backend.rememberMpvPlaybackSnapshot
import com.ambient.tv.ui.player.backend.rememberVlcPlaybackController
import com.ambient.tv.ui.player.backend.rememberVlcPlaybackSnapshot
import com.ambient.tv.youtube.YouTubePlayback
import com.ambient.tv.youtube.qualityHeight
import com.ambient.tv.youtube.youtubeThumbnailUrl
import com.ambient.tv.youtube.youtubePanelThumbnailUrls
import com.ambient.tv.youtube.youtubeVlcPlaybackUri
import timber.log.Timber
import dagger.hilt.android.EntryPointAccessors
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import com.ambient.tv.util.withoutUrlQueries
import okhttp3.OkHttpClient
import com.ambient.tv.ui.player.handlePlayerOsdKey
import com.ambient.tv.ui.player.OsdKeyState
import com.ambient.tv.ui.player.OsdContent
import com.ambient.tv.ui.player.OsdSeekSteps
import com.ambient.tv.ui.player.progressiveOsdSeekSteps
import com.ambient.tv.ui.player.OsdKeyTarget

@Composable
fun YouTubePlayerScreen(
    onBack: () -> Unit,
    onPlayNext: ((String) -> Unit)? = null,
    /** Channel button of the OSD; null hides the channel actions. */
    onOpenChannel: ((com.ambient.tv.youtube.YouTubeChannelInfo) -> Unit)? = null,
    viewModel: YouTubePlayerViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsState()
    val programmeReminders by viewModel.programmeReminders.collectAsState()
    val advance = onPlayNext ?: viewModel::playNext
    com.ambient.tv.ui.player.RegisterPlayerItemNavigation(viewModel, advance)
    val isTrailer = viewModel.isTrailer
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_START) viewModel.setForeground(true)
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) viewModel.setForeground(false)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        viewModel.setForeground(lifecycleOwner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED))
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.setForeground(false)
        }
    }
    // Next/Previous replace the content inside this destination. Changing the route must
    // not dispose a stop callback while the outgoing decoder is handing over to the next.
    DisposableEffect(lifecycleOwner, viewModel, isTrailer) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_STOP) viewModel.stopTrailerOnExit()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer); viewModel.stopTrailerOnExit() }
    }
    val context = LocalContext.current
    val prefs = remember { EntryPointAccessors.fromApplication(context.applicationContext, YouTubePrefsEntryPoint::class.java).prefs() }
    val nextUpPreferences by remember(prefs) {
        prefs.changes().onStart { emit(Unit) }.map {
            Triple(prefs.smartTubeNextUp, prefs.youtubeAutoplayNextEnabled, prefs.youtubeNextUpStillWatching)
        }.distinctUntilChanged()
    }.collectAsState(initial = Triple(prefs.smartTubeNextUp, prefs.youtubeAutoplayNextEnabled, prefs.youtubeNextUpStillWatching))
    val successor = state.nextVideo
    YouTubeLocalPreparation(
        videoId = successor?.videoId,
        eligible = !isTrailer && !state.loading && state.playback?.isLive == false &&
            nextUpPreferences.first.enabled && nextUpPreferences.second &&
            successor != null && !successor.isChannel && !successor.isUpcoming,
        isLive = successor?.isLive == true,
    )
    val persistentVideoHost = LocalPersistentPlaybackVideoHost.current
    val channelOsd = state.channel?.takeIf { !isTrailer && onOpenChannel != null }?.let { channel ->
        YouTubeChannelOsd(
            channel = channel,
            onOpen = {
                // Like SmartTube: the video waits paused while the channel page is open.
                BackgroundPlaybackSession.pause()
                onOpenChannel?.invoke(channel)
            },
            onToggleSubscription = viewModel::toggleSubscription,
        )
    }
    CompositionLocalProvider(LocalYouTubeChannelOsd provides channelOsd) {
    com.ambient.tv.ui.player.PersistentPlayerChrome(viewModel, state.loading) {
    Box(Modifier.fillMaxSize().background(if (persistentVideoHost) Color.Transparent else MaterialTheme.colorScheme.background)) {
        val playback = state.playback
        if (playback == null) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                val error = state.error
                if (state.liveEvent != null) {
                    YouTubeLiveEventDialog(state, viewModel::toggleWaiting, viewModel::retry, onBack,
                        reminded = viewModel.isProgrammeReminded(programmeReminders),
                        onToggleReminder = if (isTrailer) null else ({
                            if (viewModel.toggleProgrammeReminder()) onBack()
                        }))
                } else if (error != null) {
                    LaunchedEffect(error) {
                        val snapshot = BackgroundPlaybackSession.snapshot.value
                        if (snapshot.replacingSource && viewModel.ownsCompanionMedia(snapshot.metadata?.companionMedia)) BackgroundPlaybackSession.failSourceReplacement(snapshot.generation, error)
                    }
                    Text(error)
                } else PlayerBufferingSpinner(visible = true)
            }
        } else {
            val requestDisplayMode = com.ambient.tv.ui.player.rememberDisplayModeRequest(
                activity = context.findActivity(),
                playbackKey = "youtube:${playback.videoId}",
                adjustmentKey = prefs.displayRefreshAdjustmentKey,
                preferredModeKey = prefs.preferredDisplayModeKey.also { com.ambient.tv.ui.player.PlaybackDisplayModeRevision.tick },
                whitelist = prefs.displayModeWhitelist,
                allowDoubleRate = prefs.allowDoubleRefreshRate,
                allowThreeTwoPulldown = prefs.allowThreeTwoPulldown,
                switchPauseMs = prefs.displaySwitchPauseMs,
            )
            val route = if (isTrailer) Destinations.trailerPlayer(playback.videoId) else Destinations.youtubePlayer(playback.videoId)
            val initialFormat = playback.adaptiveVideoUri?.let { url -> playback.adaptiveFormats.firstOrNull { it.url == url } }
            val profileMetadata = PlaybackMetadata(route, playback.title, source = "youtube", mediaId = playback.videoId,
                sourceWidth = initialFormat?.width, sourceHeight = initialFormat?.height,
                isLive = playback.isLive, isTrailer = isTrailer)
            fun preferredRenderer(metadata: PlaybackMetadata): String =
                com.ambient.tv.ui.player.preferredYouTubePlaybackRenderer(context, prefs.playbackBackendKey, metadata)
            val matchingSession = BackgroundPlaybackSession.snapshot.value.takeIf {
                it.metadata?.route == route &&
                    com.ambient.tv.ui.player.youtubePlaybackAccountEpoch(it.metadata) == playback.accountStateVersion
            }
            var rendererKey by remember(route, playback.accountStateVersion) { mutableStateOf(
                matchingSession?.backend
                    ?: playback.initialRendererPlan?.takeIf {
                        it.validFor(prefs.rendererPolicyVersion(), profileMetadata.sourceWidth)
                    }?.rendererKey
                    ?: preferredRenderer(profileMetadata)) }
            var runtimeDimensions by remember(route, playback.accountStateVersion) { mutableStateOf<Pair<Int, Int>?>(null) }
            var rendererPinned by remember(route, playback.accountStateVersion) { mutableStateOf(matchingSession != null) }
            var runtimeProfileResolved by remember(route, playback.accountStateVersion) { mutableStateOf(false) }
            var resumePosition by remember(playback.videoId, playback.accountStateVersion) { mutableLongStateOf(if (playback.isLive) 0L else playback.resumeMs) }
            // Even a reused session, a renderer handoff or a late metadata update must not
            // reapply an old absolute clock to a sliding YouTube live window.
            val effectiveResumePosition = if (playback.isLive) 0L else resumePosition
            // Watch-next may arrive late. Once this session has been handed off or its source
            // manually changed, old server progress must not overwrite its current position.
            var allowLateResume by remember(playback.videoId) { mutableStateOf(
                BackgroundPlaybackSession.snapshot.value.metadata?.route != route) }
            var liveStreamRefreshes by remember(playback.videoId) { mutableIntStateOf(0) }
            // A refused googlevideo URL needs a *new* SmartTube format response, not another
            // decoder attempting the identical signed URL. Exactly one full refresh per item.
            var deniedStreamRefreshes by remember(playback.videoId, playback.accountStateVersion) { mutableIntStateOf(0) }
            val refreshDeniedStream: (Int) -> Boolean = { status ->
                if (playback.isLive || status !in setOf(403, 410) || deniedStreamRefreshes >= 1) false
                else {
                    val position = com.ambient.tv.ui.player.rendererSwitchPositionMs(
                        BackgroundPlaybackSession.currentStatus()?.positionMs, resumePosition,
                        com.ambient.tv.ui.player.rendererZeroPositionReady(BackgroundPlaybackSession.activeHandle()))
                    if (viewModel.retryDeniedStream(playback)) {
                        deniedStreamRefreshes++
                        allowLateResume = false
                        resumePosition = position.coerceAtLeast(0L)
                        true
                    } else false
                }
            }
            val refreshLiveSource: () -> Boolean = {
                if (!playback.isLive || liveStreamRefreshes >= 2) false
                else {
                    liveStreamRefreshes++
                    viewModel.retry()
                    true
                }
            }
            // SmartTube's network engine and buffer size; the player panel changes them in place.
            var streamTuning by remember { mutableStateOf(com.ambient.tv.ui.player.Media3StreamTuning(prefs.youtubeNetworkEngine, prefs.youtubeBufferKey)) }
            val enginePlayback = playback.copy(
                resumeMs = if (playback.isLive) 0L else if (allowLateResume) playback.resumeMs else 0L,
                resumeResolved = playback.resumeResolved || !allowLateResume,
            )
            // Persistent desired profiles apply to the next item, not an already playing decoder.
            val sessionPresetKey = remember(playback.videoId) { prefs.youtubeVideoPreset }
            val sessionMaxHeight = remember(playback.videoId) { prefs.youtubeMaxVideoHeight }
            // VLC/MPV get one fixed stream pair; the panel's quality/language choice picks another.
            var videoChoice by remember(playback.videoId) { mutableStateOf(com.ambient.tv.youtube.YOUTUBE_STREAM_AUTO) }
            var audioChoice by remember(playback.videoId) { mutableStateOf(com.ambient.tv.youtube.YOUTUBE_STREAM_AUTO) }
            // Known HDR sources suspend VLC's CPU image filters for this session. Stored SDR
            // presets must not force a lower-quality stream or strip HDR before tone mapping.
            val hdrAllowed = PlaybackBackendResolver.resolve(rendererKey) in
                setOf(PlaybackBackend.MPV, PlaybackBackend.VLC)
            val preferredAudioLanguage = com.ambient.tv.youtube.youtubePreferredAudioLanguage(prefs.playbackAudioLanguage)
            val externalPlayback = remember(enginePlayback, videoChoice, audioChoice, hdrAllowed, preferredAudioLanguage) {
                if (hdrAllowed) youtubeWithStreamChoice(context, enginePlayback, videoChoice, audioChoice,
                    sessionPresetKey, sessionMaxHeight, preferredAudioLanguage) else enginePlayback
            }
            val streamPanel = if (hdrAllowed) {
                rememberYouTubeStreamPanel(externalPlayback, videoChoice, audioChoice, sessionPresetKey, sessionMaxHeight,
                    onVideo = { key ->
                        if (videoChoice != key) {
                            BackgroundPlaybackSession.cancelResumeRewind()
                            allowLateResume = false
                            resumePosition = if (playback.isLive) 0L else BackgroundPlaybackSession.currentStatus()?.positionMs ?: resumePosition
                            videoChoice = key
                        }
                    },
                    onAudio = { key ->
                        if (audioChoice != key) {
                            BackgroundPlaybackSession.cancelResumeRewind()
                            allowLateResume = false
                            resumePosition = if (playback.isLive) 0L else BackgroundPlaybackSession.currentStatus()?.positionMs ?: resumePosition
                            audioChoice = key
                        }
                    })
            } else null
            fun switchRenderer(key: String, positionMs: Long, global: Boolean) {
                val normalized = key.takeIf { it in setOf("auto", "media3", "vlc", "mpv") } ?: "auto"
                if (normalized == "mpv" && !MpvBackendAvailability.isAvailable) return
                val effective = PlaybackBackendResolver.resolve(normalized).key
                if (!com.ambient.tv.ui.player.currentPlayerRendererAvailability(profileMetadata).canSelect(effective)) return
                BackgroundPlaybackSession.cancelResumeRewind()
                val change = PlaybackBackendResolver.resolve(rendererKey) != PlaybackBackendResolver.resolve(effective)
                if (change) com.ambient.tv.ui.player.logPlaybackStartup("youtube", "renderer_switch", playback.startupStartedNs,
                    "from=${PlaybackBackendResolver.resolve(rendererKey).key} to=${PlaybackBackendResolver.resolve(effective).key}")
                if (change) allowLateResume = false
                if (change) resumePosition = com.ambient.tv.ui.player.rendererReopenPositionMs(playback.isLive,
                    com.ambient.tv.ui.player.rendererSwitchPositionMs(BackgroundPlaybackSession.currentStatus()?.positionMs, positionMs,
                        com.ambient.tv.ui.player.rendererZeroPositionReady(BackgroundPlaybackSession.activeHandle())))
                rendererPinned = true
                rendererKey = effective
                if (global && normalized != "auto") prefs.playbackBackendKey = normalized
            }
            // Handed to the renderer below: always this composition's switchRenderer (see rememberLatestCallback).
            val switchRendererLatestState = rememberUpdatedState(
                @DontMemoize { key: String, positionMs: Long, global: Boolean -> switchRenderer(key, positionMs, global) })
            val switchRendererLatest: (String, Long, Boolean) -> Unit = remember {
                { key, positionMs, global -> switchRendererLatestState.value(key, positionMs, global) }
            }
            val formatChanged: (Float, Int?, Int?) -> Unit = { fps, width, height ->
                requestDisplayMode(fps, width, height)
                if (width != null && height != null && width > 0 && height > 0) {
                    runtimeDimensions = width to height
                    if (!runtimeProfileResolved) {
                        runtimeProfileResolved = true
                        // A known initial width already applied its profile before acquiring the decoder.
                        // Only unknown/different resolution classes need a second profile lookup.
                        if (!rendererPinned && youtubeNeedsRuntimeRendererProfile(profileMetadata.sourceWidth, width, isTrailer)) {
                            val selected = preferredRenderer(profileMetadata.copy(sourceWidth = width, sourceHeight = height))
                            if (PlaybackBackendResolver.resolve(selected) != PlaybackBackendResolver.resolve(rendererKey)) {
                                switchRenderer(selected, BackgroundPlaybackSession.currentStatus()?.positionMs ?: resumePosition, false)
                            }
                        }
                    }
                }
            }
            val streamCompanionControls = if (PlaybackBackendResolver.resolve(rendererKey) != PlaybackBackend.MEDIA3) {
                streamPanel?.let { panel ->
                    com.ambient.tv.companion.CompanionPlaybackControls.SourceControls(
                        quality = panel.qualityOptions.takeUnless { playback.isLive }.orEmpty().map { (k, v) -> com.ambient.tv.companion.CompanionOption(k, v.take(120), k == panel.selectedQuality) },
                        chooseQuality = { key -> resumePosition = if (playback.isLive) 0L else BackgroundPlaybackSession.currentStatus()?.positionMs ?: resumePosition; panel.onQuality(key) },
                        audio = panel.audioOptions.map { (k, v) -> com.ambient.tv.companion.CompanionOption(k, v.take(120), k == panel.selectedAudio) },
                        chooseAudio = { key -> resumePosition = if (playback.isLive) 0L else BackgroundPlaybackSession.currentStatus()?.positionMs ?: resumePosition; panel.onAudio(key) },
                    )
                }
            } else null
            youtubeCompanionControls(state, isTrailer, streamCompanionControls, advance, viewModel::playPrevious)?.let { controls ->
                // Keep one route-owned lease: a transport-only lease would hide VLC/MPV's
                // quality/audio callbacks. Media3 retains its native track fallback (audio=null).
                com.ambient.tv.companion.CompanionSourceControls(route, controls)
            }
            // The shared session owns EOF, including successor loading and hand-off guards.
            val onCompleted: () -> Unit = {}

            // SponsorBlock responses may arrive after the first video frame. Update the
            // shared timeline without restarting or seeking the decoder.
            val playbackTimeline = remember(playback.timeline, playback.sponsorSegments, playback.durationMs) {
                // Hidden segments: the service still skips them, the timeline shows nothing.
                if (prefs.youtubeSponsorBlockEnabled && prefs.youtubeSponsorBlockShowSegments && !playback.isLive && !isTrailer)
                    com.ambient.tv.youtube.youtubeSponsorTimeline(
                        playback.timeline, playback.sponsorSegments, playback.durationMs,
                        prefs.youtubeSponsorBlockEffectiveModes,
                    )
                else playback.timeline
            }
            // Live streams have no final end time, so Next Up must stay off for them.
            // TMDB exposes only its own finite row as manual Next/Previous. Its automatic
            // Next Up stays disabled below, including when the global preference is on.
            val nextUp = state.nextVideo?.takeUnless { playback.isLive }?.let { next ->
                NextUpCandidate(
                    mediaId = next.videoId,
                    title = next.title,
                    subtitle = next.author ?: next.subtitle.orEmpty(),
                    artworkUrl = next.backgroundUrl ?: next.imageUrl ?: youtubeThumbnailUrl(next.videoId),
                    source = "youtube",
                    durationMs = next.durationMs.takeIf { it > 0 },
                )
            }
            val vlcSelected = PlaybackBackendResolver.resolve(rendererKey) == PlaybackBackend.VLC
            val sourceVideoUri = if (vlcSelected) com.ambient.tv.youtube.youtubeVlcVideoUri(externalPlayback)
                else externalPlayback.adaptiveVideoUri
            val sourceVideoFormat = externalPlayback.adaptiveFormats.firstOrNull { it.url == sourceVideoUri }
            val sourceVideoMimeType = when {
                vlcSelected -> com.ambient.tv.youtube.youtubeVlcVideoMimeType(externalPlayback)
                hdrAllowed -> sourceVideoFormat?.mimeType
                else -> null // Media3 reports its own tracks and output format.
            }
            // VLC/MPV: YouTube captions as local, centered WebVTT files. The shared subtitle policy loads
            // them into the player and applies the subtitle mode, language and fallback settings.
            // Media3 reads the same captions from the MPD and needs no copies.
            val captionsNeeded = PlaybackBackendResolver.resolve(rendererKey) != PlaybackBackend.MEDIA3 && playback.captions.isNotEmpty()
            var captionFiles by remember(playback.videoId, playback.accountStateVersion) { mutableStateOf(emptyMap<String, String>()) }
            var captionFilesDone by remember(playback.videoId, playback.accountStateVersion) { mutableStateOf(false) }
            LaunchedEffect(playback.videoId, playback.accountStateVersion, captionsNeeded) {
                if (!captionsNeeded || captionFilesDone) return@LaunchedEffect
                // Tracks appear as they finish (in load order), not only after the last download.
                com.ambient.tv.youtube.YouTubeCaptionFiles.prepare(context, playback.videoId, playback.captions, playback.headers) {
                    captionFiles = it
                }
                captionFilesDone = true
            }
            val captionTracks = remember(playback.captions, captionFiles) {
                com.ambient.tv.youtube.youtubeCaptionTracks(playback.captions, captionFiles)
            }
            PlaybackSessionContent(
                timeline = playbackTimeline,
                metadata = PlaybackMetadata(
                    route, playback.title, playback.author.orEmpty(),
                    "youtube", playback.videoId, durationMs = playback.durationMs,
                    companionMedia = com.ambient.tv.companion.CompanionMedia("youtube", playback.videoId, trailer = isTrailer),
                    artworkUrl = youtubePanelThumbnailUrls(playback.videoId).firstOrNull()
                        ?: playback.backgroundUrl ?: playback.imageUrl ?: youtubeThumbnailUrl(playback.videoId),
                    artworkFallbackUrls = (listOfNotNull(playback.backgroundUrl, playback.imageUrl) +
                        youtubePanelThumbnailUrls(playback.videoId).drop(1) + youtubeThumbnailUrl(playback.videoId))
                        .filter(String::isNotBlank).distinct(),
                    artworkAspectRatio = 16f / 9f,
                    // VLC/MPV report the track geometry only after the first frames; until then the
                    // surface filled the (20:9 phone) viewport and the picture looked squashed.
                    sourceWidth = runtimeDimensions?.first ?: sourceVideoFormat?.width,
                    sourceHeight = runtimeDimensions?.second ?: sourceVideoFormat?.height,
                    sourceAspectRatioHint = sourceVideoFormat
                        ?.let { com.ambient.tv.ui.player.sourceAspectRatioHint(it.width, it.height) },
                    handheldHdrStandard = when (com.ambient.tv.youtube.youtubeHdrKind(
                        sourceVideoMimeType)) {
                        "hdr10" -> com.ambient.tv.ui.player.HdrStandard.HDR10
                        "hlg" -> com.ambient.tv.ui.player.HdrStandard.HLG
                        else -> null
                    },
                    isLive = playback.isLive,
                    isTrailer = isTrailer,
                    sponsorSkipEnabled = prefs.youtubeSponsorBlockEnabled && !playback.isLive && !isTrailer,
                    subtitleTracks = captionTracks,
                    resumeState = playback.copy(resumeMs = effectiveResumePosition),
                    nextUp = nextUp,
                    successorsLoading = state.successorsLoading,
                    nextUpConfig = NextUpConfig(
                        enabled = nextUpPreferences.first.enabled && !isTrailer,
                        leadSeconds = nextUpPreferences.first.leadSeconds,
                        autoplay = nextUpPreferences.second && !isTrailer,
                        stillWatchingEvery = nextUpPreferences.third,
                        confirmationTimeoutSeconds = nextUpPreferences.first.confirmationTimeoutSeconds,
                        showOverlay = nextUpPreferences.first.overlayEnabled,
                        minimal = nextUpPreferences.first.minimalEnabled,
                    ),
                ),
                onStopped = onBack,
                onPlayNext = { candidate -> advance(candidate.mediaId) },
                onPlayPrevious = state.previousVideoId?.let { previousId -> { viewModel.playPrevious(previousId) } },
                onAutoplayChanged = { enabled -> prefs.youtubeAutoplayNextEnabled = enabled },
            ) {
            if (state.reloadingRejectedSource) {
                // The old relay/decoder is terminal. Do not reacquire its remembered key while
                // the fresh source resolves or its error is being displayed.
                BackHandler { BackgroundPlaybackSession.stop() }
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    PlayerBufferingSpinner(visible = state.loading)
                }
            } else when (PlaybackBackendResolver.resolve(rendererKey)) {
                PlaybackBackend.VLC -> {
                    // googlevideo through the loopback relay (OkHttp, like Media3); see ChunkedStreamRelay.
                    val vlcSource = remember(externalPlayback) {
                        com.ambient.tv.youtube.youtubeVlcSource(externalPlayback) { com.ambient.tv.youtube.YouTubeStreamRelay.url(it, playback.headers, playback.videoId, playback.startupStartedNs, playback.accountStateVersion, playbackScope = playback.sourceEpoch) }
                    }
                    if (vlcSource != null) {
                        YouTubeVlcPlayback(
                            externalPlayback.copy(uri = vlcSource.uri, mimeType = null, headers = if (vlcSource.relayed) emptyMap() else playback.headers),
                            vlcSource.audioUri, streamPanel,
                            effectiveResumePosition, rendererKey, prefs.bigSeekJumpSeconds, prefs, onBack, onCompleted, switchRendererLatest, formatChanged,
                            refreshLiveSource, state.liveRefreshGeneration, onStreamHttpError = refreshDeniedStream,
                        )
                    } else {
                        val fallback = if (MpvBackendAvailability.isAvailable) "mpv" else "media3"
                        LaunchedEffect(playback.videoId, fallback) {
                            Timber.w("YouTube VLC needs a muxed URL; using %s", fallback)
                            switchRenderer(fallback, resumePosition, false)
                        }
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            PlayerBufferingSpinner(visible = true)
                        }
                    }
                }
                PlaybackBackend.MPV -> {
                    val mpvSource = remember(externalPlayback) {
                        com.ambient.tv.youtube.youtubeMpvSource(externalPlayback) { com.ambient.tv.youtube.YouTubeStreamRelay.url(it, playback.headers, playback.videoId, playback.startupStartedNs, playback.accountStateVersion, playbackScope = playback.sourceEpoch) }
                    }
                    if (mpvSource != null) {
                        YouTubeMpvPlayback(
                            externalPlayback.copy(uri = mpvSource.uri, mimeType = null, headers = if (mpvSource.relayed) emptyMap() else playback.headers),
                            streamPanel, effectiveResumePosition, rendererKey, prefs.bigSeekJumpSeconds, prefs, onBack, onCompleted, switchRendererLatest, formatChanged,
                            refreshLiveSource, state.liveRefreshGeneration, onStreamHttpError = refreshDeniedStream,
                        )
                    } else {
                        LaunchedEffect(playback.videoId) { switchRenderer("media3", resumePosition, false) }
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { PlayerBufferingSpinner(visible = true) }
                    }
                }
                else -> {
                    // Native sessions only start their deferred MPD if Media3 actually needs it.
                    val media3Playback by rememberYouTubeMedia3Playback(enginePlayback)
                    val media3 = media3Playback
                    if (media3 == null) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { PlayerBufferingSpinner(visible = true) }
                    } else if (media3.uri.isBlank()) {
                        val message = stringResource(R.string.youtube_no_compatible_format)
                        val retryFocus = remember { androidx.compose.ui.focus.FocusRequester() }
                        LaunchedEffect(media3.videoId, media3.startupStartedNs) {
                            viewModel.onManifestUnavailable(media3, message)
                            retryFocus.requestFocus()
                        }
                        Column(Modifier.align(Alignment.Center).background(Color.Black.copy(alpha = 0.9f)).padding(24.dp)) {
                            Text(message)
                            com.ambient.tv.ui.common.TvActionButton(stringResource(R.string.home_retry), viewModel::retry,
                                modifier = Modifier.focusRequester(retryFocus))
                            com.ambient.tv.ui.common.TvActionButton(stringResource(R.string.back), onBack)
                        }
                    } else YouTubeMedia3Playback(
                    media3, effectiveResumePosition, rendererKey, prefs.bigSeekJumpSeconds, sessionPresetKey, sessionMaxHeight,
                    prefs.mediaAudioPassthroughEnabled,
                    streamTuning,
                    onBack, onCompleted, switchRendererLatest, formatChanged,
                    // Engine and buffer are fixed per player: reopen at the current position, saved as the default.
                    onStreamTuning = { tuning, positionMs ->
                        prefs.youtubeNetworkEngine = tuning.networkEngine
                        prefs.youtubeBufferKey = tuning.bufferKey
                        allowLateResume = false
                        resumePosition = if (playback.isLive) 0L else positionMs
                        streamTuning = tuning
                    },
                    streams = streamPanel,
                    // Media3 plays a single-language stream (muxed or HLS): VLC/MPV open the chosen language.
                    onStreamAudio = { key, positionMs ->
                        audioChoice = key
                        switchRenderer(if (MpvBackendAvailability.isAvailable) "mpv" else "vlc", positionMs, false)
                    },
                    refreshGeneration = state.liveRefreshGeneration,
                    onLiveSourceError = refreshLiveSource,
                    onStreamHttpError = refreshDeniedStream,
                )
                }
            }
            // Outside the engine branch: a renderer switch replaces the engine, not OSD and panel.
            val channelTitle = state.channel?.title
            val detailLocale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
            com.ambient.tv.ui.player.PublishPlayerDetail(androidx.compose.runtime.remember(playback, channelTitle, detailLocale) {
                com.ambient.tv.ui.player.playerDetailForYouTube(
                    title = playback.title,
                    author = playback.author,
                    channelTitle = channelTitle,
                    description = playback.description,
                    imageUrl = playback.imageUrl,
                    fallbackImageUrls = com.ambient.tv.youtube.youtubePanelThumbnailUrls(playback.videoId),
                    isLive = playback.isLive,
                    durationMs = playback.durationMs,
                    publishedDate = playback.publishedDate,
                    publishedAtMs = playback.publishedAtMs,
                    videoId = playback.videoId,
                    channelId = state.channel?.channelId,
                )
            })
            com.ambient.tv.ui.player.PersistentPlayerOverlays()
            }
        }
        if (playback != null) {
            PlayerBufferingSpinner(visible = state.loading, modifier = Modifier.align(Alignment.Center))
            state.error?.let { message ->
                Column(Modifier.align(Alignment.Center).background(Color.Black.copy(alpha = 0.9f)).padding(24.dp)) {
                    Text(message)
                    com.ambient.tv.ui.common.TvActionButton(stringResource(R.string.home_retry), viewModel::retry)
                    com.ambient.tv.ui.common.TvActionButton(stringResource(R.string.back), onBack)
                }
            }
        }
    }
    }
    }
}

/** Only explicit upstream HTTP denial triggers a full source refresh. Native decoder errors
 * without a HTTP code can still fall back to Media3 without an unnecessary network re-request. */
internal fun youtubeRejectedStreamHttpStatus(message: String?): Int? {
    val value = message ?: return null
    return when {
        Regex("(?<![0-9])403(?![0-9])").containsMatchIn(value) -> 403
        Regex("(?<![0-9])410(?![0-9])").containsMatchIn(value) -> 410
        else -> null
    }
}

/** Channel actions of the YouTube OSD; provided by the screen, read by every engine's controls. */
internal data class YouTubeChannelOsd(
    val channel: com.ambient.tv.youtube.YouTubeChannelInfo,
    val onOpen: () -> Unit,
    val onToggleSubscription: () -> Unit,
)

private val LocalYouTubeChannelOsd = androidx.compose.runtime.compositionLocalOf<YouTubeChannelOsd?> { null }

@dagger.hilt.EntryPoint
@dagger.hilt.InstallIn(dagger.hilt.components.SingletonComponent::class)
interface YouTubePrefsEntryPoint { fun prefs(): AppPreferences }

/** Quality and language choices for VLC/MPV, which play one fixed YouTube stream pair. */
private data class YouTubeStreamPanel(
    val qualityOptions: List<Pair<String, String>>,
    val selectedQuality: String,
    val onQuality: (String) -> Unit,
    val audioOptions: List<Pair<String, String>>,
    val selectedAudio: String,
    val onAudio: (String) -> Unit,
)

/** [playback] with the stream pair for the chosen quality/language; both automatic keeps the engine's pick. */
private fun youtubeWithStreamChoice(
    context: android.content.Context,
    playback: YouTubePlayback,
    videoKey: String,
    audioKey: String,
    presetKey: String,
    maxHeightPreference: Int,
    preferredAudioLanguage: String?,
): YouTubePlayback {
    val auto = com.ambient.tv.youtube.YOUTUBE_STREAM_AUTO
    if (playback.isLive || (videoKey == auto && audioKey == auto)) return playback
    val video = if (videoKey == auto) playback.adaptiveVideoUri else {
        val device = com.ambient.tv.youtube.YouTubeDeviceVideo
        val limit = device.displayLimit(context)
        val target = device.videoTarget(presetKey, maxHeightPreference, limit, device.decodeCheck())
        com.ambient.tv.youtube.youtubePickVideo(playback.adaptiveFormats, videoKey, target,
            device.decodeCheck(context, allowHdr = true), limit)?.url
    }
    val audio = playback.adaptiveAudioUri.takeIf { audioKey == auto }
        ?: com.ambient.tv.youtube.youtubePickAudio(playback.adaptiveFormats, audioKey, preferredAudioLanguage)?.url
    return if (video != null && audio != null) playback.copy(adaptiveVideoUri = video, adaptiveAudioUri = audio) else playback
}

@Composable
private fun rememberYouTubeStreamPanel(
    playback: YouTubePlayback,
    videoKey: String,
    audioKey: String,
    presetKey: String,
    maxHeightPreference: Int,
    onVideo: (String) -> Unit,
    onAudio: (String) -> Unit,
): YouTubeStreamPanel? {
    if (playback.isLive || playback.adaptiveFormats.isEmpty()) return null
    val context = LocalContext.current
    val displayLocale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
    val auto = com.ambient.tv.youtube.YOUTUBE_STREAM_AUTO
    val choices = remember(playback.adaptiveFormats, presetKey, maxHeightPreference) {
        val decode = com.ambient.tv.youtube.YouTubeDeviceVideo.decodeCheck(context, allowHdr = true)
        val limit = com.ambient.tv.youtube.YouTubeDeviceVideo.displayLimit(context)
        val target = com.ambient.tv.youtube.YouTubeDeviceVideo.videoTarget(presetKey, maxHeightPreference, limit, com.ambient.tv.youtube.YouTubeDeviceVideo.decodeCheck())
        Triple(
            com.ambient.tv.youtube.youtubePickVideo(playback.adaptiveFormats, auto, target, decode, limit),
            com.ambient.tv.youtube.youtubeVideoOptions(playback.adaptiveFormats, decode, limit),
            com.ambient.tv.youtube.youtubeAudioOptions(playback.adaptiveFormats),
        )
    }
    val (autoVideo, videoOptions, audioOptions) = choices
    val autoLabel = stringResource(R.string.player_quality_auto, autoVideo?.let {
        com.ambient.tv.youtube.YouTubeVideoOption("", it.qualityHeight(), it.fps, com.ambient.tv.youtube.youtubeVideoFamily(it.mimeType) ?: "",
            com.ambient.tv.youtube.youtubeHdrKind(it.mimeType), frameRate = it.frameRate).label
    } ?: "–")
    val kinds = rememberYouTubeAudioKindNames()
    val fallback = stringResource(R.string.player_default_track)
    val selectedAudio = com.ambient.tv.youtube.youtubeSelectedAudioKey(playback.adaptiveFormats, playback.adaptiveAudioUri)
        ?: audioKey
    // Language and kind, then the codec and bitrate it plays (the running stream for the current choice).
    val playingAudio = com.ambient.tv.youtube.youtubeAudioFormatOf(playback.adaptiveFormats, playback.adaptiveAudioUri)
    val audioLabels = audioOptions.map { option ->
        val name = com.ambient.tv.youtube.youtubeAudioLabel(option, displayLocale, kinds, fallback)
        val details = com.ambient.tv.youtube.youtubeAudioDetails(option, playingAudio.takeIf { option.key == selectedAudio })
        option.key to (if (details != null) "$name · $details" else name)
    }
    return YouTubeStreamPanel(
        qualityOptions = listOf(auto to autoLabel) + videoOptions.map { it.key to it.label },
        selectedQuality = videoKey,
        onQuality = onVideo,
        audioOptions = audioLabels,
        selectedAudio = selectedAudio,
        // The track that already plays: no stream switch (it would reload the same stream).
        onAudio = { key -> if (key != selectedAudio) onAudio(key) },
    )
}

@Composable
private fun rememberYouTubeAudioKindNames(): com.ambient.tv.youtube.YouTubeAudioKindNames {
    val original = stringResource(R.string.youtube_audio_original)
    val dubbed = stringResource(R.string.youtube_audio_dubbed)
    val autoDubbed = stringResource(R.string.youtube_audio_auto_dubbed)
    val descriptive = stringResource(R.string.youtube_audio_descriptive)
    return remember(original, dubbed, autoDubbed, descriptive) {
        com.ambient.tv.youtube.YouTubeAudioKindNames(original, dubbed, autoDubbed, descriptive)
    }
}

private data class YtTrackChoice(
    val key: String,
    val label: String,
    val language: String?,
    val forced: Boolean,
    val group: Tracks.Group,
    val index: Int,
)

private data class YouTubePanelConfig(
    val hasVideo: Boolean,
    val scalingKey: String,
    val aspectKey: String,
    val zoomFactor: Float,
    val speed: Float,
    val onScalingChanged: ((String) -> Unit)?,
    val onAspectChanged: ((String) -> Unit)?,
    val onZoomChanged: ((Float) -> Unit)?,
    val onSpeedChanged: ((Float) -> Unit)?,
    val audioOptions: List<Pair<String, String>>,
    val selectedAudio: String,
    val onAudioSelected: (String) -> Unit,
    val subtitleOptions: List<Pair<String, String>>,
    val selectedSubtitle: String,
    val onSubtitleSelected: (String) -> Unit,
    val sleepTimer: SleepTimerConfig,
    val onSleepChanged: (SleepTimerConfig) -> Unit,
    val infoLines: List<Pair<String, String>>,
    val audioSession: com.ambient.tv.ui.player.AudioSession? = null,
    val hasVideoExtras: Boolean = false,
    val videoExtras: @Composable ColumnScope.() -> Unit = {},
    val qualityOptions: List<Pair<String, String>> = emptyList(),
    val selectedQuality: String = "auto",
    val onQualitySelected: ((String) -> Unit)? = null,
)

@Composable
private fun YouTubeMedia3Playback(
    playback: YouTubePlayback,
    startPositionMs: Long,
    rendererKey: String,
    bigSeekSeconds: Int,
    presetKey: String,
    maxVideoHeight: Int,
    audioPassthroughEnabled: Boolean,
    streamTuning: com.ambient.tv.ui.player.Media3StreamTuning,
    onBack: () -> Unit,
    onCompleted: () -> Unit,
    onRenderer: (String, Long, Boolean) -> Unit,
    onVideoFormatChanged: (Float, Int?, Int?) -> Unit,
    streams: YouTubeStreamPanel? = null,
    onStreamAudio: ((String, Long) -> Unit)? = null,
    onStreamTuning: ((com.ambient.tv.ui.player.Media3StreamTuning, Long) -> Unit)? = null,
    refreshGeneration: Int = 0,
    onLiveSourceError: () -> Boolean = { false },
    onStreamHttpError: (Int) -> Boolean = { false },
) {
    val context = LocalContext.current
    val sponsorPrefs = remember(context) { com.ambient.tv.ui.player.videoImagePreferences(context) }
    var controls by com.ambient.tv.ui.player.rememberPlayerControlsVisible()
    val osd = com.ambient.tv.ui.player.rememberPlayerOsdController()
    val changingItem = com.ambient.tv.ui.player.LocalPlayerChangingItem.current
    val panelNavigation = rememberPlayerPanelNavigation(playback.videoId)
    val panelOpen = panelNavigation.panel != UnifiedPlayerPanel.NONE
    var playing by remember { mutableStateOf(true) }
    // Back cannot minimize an unsuccessful first launch into an invisible ghost player.
    // Explicitly paused videos that previously played still retain their session.
    var playbackStarted by remember(playback.videoId) { mutableStateOf(false) }
    var playbackState by remember { mutableIntStateOf(Player.STATE_BUFFERING) }
    var playWhenReady by remember { mutableStateOf(true) }
    val positionState = remember(playback.videoId) { mutableLongStateOf(startPositionMs) }
    var position by positionState
    var duration by remember(playback.videoId) { mutableLongStateOf(playback.durationMs) }
    var speed by remember { mutableFloatStateOf(1f) }
    var tracks by remember { mutableStateOf<Tracks?>(null) }
    var completionPending by remember { mutableStateOf(false) }
    val resume = rememberYouTubePlaybackResume(playback.videoId, startPositionMs,
        BackgroundPlaybackSession.externalSeekVersion)
    val metadata = checkNotNull(LocalPlaybackMetadata.current)
    val currentOnCompleted by rememberUpdatedState(onCompleted)
    val target = remember(presetKey, maxVideoHeight) {
        com.ambient.tv.youtube.YouTubeDeviceVideo.videoTarget(context, presetKey, maxVideoHeight)
    }
    val startupAudioLanguage = remember(playback.adaptiveFormats, sponsorPrefs.playbackAudioLanguage) {
        com.ambient.tv.youtube.youtubeStartupAudioLanguage(playback.adaptiveFormats, sponsorPrefs.playbackAudioLanguage)
    }
    val player = remember(playback.videoId, playback.uri, playback.headers, startPositionMs, audioPassthroughEnabled, streamTuning, refreshGeneration, startupAudioLanguage, playback.accountStateVersion) {
        BackgroundPlaybackSession.acquire(context, metadata, "media3",
            listOf(playback.uri, playback.headers, startPositionMs, audioPassthroughEnabled, streamTuning, refreshGeneration, playback.accountStateVersion)) {
            val appContext = context.applicationContext
            // In the release gate like every player: after MPV/VLC, YouTube opens its stream only
            // once the previous player closed ("Vorheriger Player wird beendet…" on their side).
            com.ambient.tv.ui.player.PlaybackEngineFactory.gatedMedia3Handle(appContext) { deferPrepare -> com.ambient.tv.ui.player.PlaybackEngineFactory.create(
                appContext, playback.uri, if (playback.isLive) 0 else startPositionMs,
                deferPrepare = deferPrepare,
                profileMetadata = metadata,
                streamHeaders = playback.headers, mimeType = playback.mimeType,
                audioPassthroughEnabled = audioPassthroughEnabled,
                preferredAudioLanguage = startupAudioLanguage,
                maxVideoHeight = target.height,
                // Choose the codec at the highest playable source resolution. A blanket VP9
                // preference could keep Media3 on a 360p-only group while H.264 has 1080p.
                preferredVideoMimeType = com.ambient.tv.youtube.youtubeMedia3PreferredVideoFamily(
                    playback.adaptiveFormats, target,
                    com.ambient.tv.youtube.YouTubeDeviceVideo.decodeCheck(context),
                )?.let(::youtubeFamilyMimeType),
                maxVideoFrameRate = target.fps,
                // Only an explicit profile; "automatic" keeps Media3's adaptive selection.
                youtubeQualityProfile = target.takeIf { com.ambient.tv.youtube.youtubeVideoPreset(presetKey) != null },
                preferOriginalAudio = true,
                centerYouTubeCaptions = true,
                streamTuning = streamTuning,
                liveStream = playback.isLive,
                startupTraceNs = playback.startupStartedNs,
                streamUrlRenewer = { expired ->
                    val host = android.net.Uri.parse(expired).host.orEmpty()
                    if (host == "googlevideo.com" || host.endsWith(".googlevideo.com"))
                        com.ambient.tv.youtube.YouTubeStreamRelay.renewer?.invoke(playback.videoId, expired, playback.accountStateVersion)
                            ?.takeIf { it.headers == playback.headers }?.url
                    else null
                },
            ).apply {
                setSeekParameters(SeekParameters.CLOSEST_SYNC)
            } }
        }.player
    }
    // Acquire the session first: it initializes the presentation for the new item or renderer.
    var resizeMode by remember(player, playback.videoId) { mutableIntStateOf(BackgroundPlaybackSession.videoPresentation.value.resizeMode) }
    var aspectKey by remember(player, playback.videoId) { mutableStateOf(BackgroundPlaybackSession.videoPresentation.value.aspectKey()) }
    var zoomFactor by remember(player, playback.videoId) { mutableFloatStateOf(BackgroundPlaybackSession.videoPresentation.value.zoom) }
    var panX by remember(player, playback.videoId) { mutableFloatStateOf(BackgroundPlaybackSession.videoPresentation.value.panX) }
    var panY by remember(player, playback.videoId) { mutableFloatStateOf(BackgroundPlaybackSession.videoPresentation.value.panY) }
    // Errors and track overrides belong to this decoder, including a same-video reload.
    var error by remember(player) { mutableStateOf<String?>(null) }
    var defaultAudioTrackApplied by remember(player) { mutableStateOf(false) }
    val seekIsCurrent = rememberYouTubeSeekOwner(player, playback.videoId)
    // A refreshed source has a new decoder. Do not keep a target already consumed by the
    // outgoing player; its acknowledgement and polling lifetime ended with that player.
    val seekCoordinator = remember(player) { PlaybackSeekCoordinator(holdSeekTargetUntilReached = !playback.isLive) }
    var seekCommitVersion by remember(player) { mutableIntStateOf(0) }
    SyncYouTubeSessionSeek(seekCoordinator, playback, seekCoordinator)
    var liveDvrWindow by remember(player) { mutableStateOf<YouTubeLiveDvrWindow?>(null) }
    com.ambient.tv.ui.player.RestoreMedia3PlaybackProfile(player, metadata)
    com.ambient.tv.ui.player.Media3RenderOverloadDialog(player, panelNavigation) { panelNavigation.openVideoSettings() }
    com.ambient.tv.ui.player.ObserveMedia3DisplayFormat(player, onVideoFormatChanged)
    LaunchedEffect(com.ambient.tv.ui.player.Media3AudioProcessing.session(player)?.bitstreamPermitted) { speed = player.playbackParameters.speed }
    val ytAudio = com.ambient.tv.ui.player.Media3AudioProcessing.session(player)
    val nerdStats = rememberMedia3NerdStats(player, ytAudio?.performanceHint == true)
    val persistentVideoHost = LocalPersistentPlaybackVideoHost.current
    var sleepTimer by rememberPlaybackSleepTimer(player)
    val forcedAspectRatio = when (aspectKey) {
        "16:9" -> 16f / 9f
        "4:3" -> 4f / 3f
        "21:9" -> 21f / 9f
        else -> null
    }
    LaunchedEffect(player, resizeMode, forcedAspectRatio, zoomFactor, panX, panY) {
        (BackgroundPlaybackSession.activeHandle() as? Media3PlaybackHandle)
            ?.takeIf { it.player === player }
            ?.setVideoPresentation(resizeMode, forcedAspectRatio, zoomFactor, panX, panY)
    }
    val currentRenderer by rememberUpdatedState(rendererKey)
    val switchRenderer by rememberUpdatedState(onRenderer)
    val decoderErrorMessage = stringResource(R.string.player_error_video_decoder)
    com.ambient.tv.ui.player.Media3VideoTrackGuard(player) {
        val vlcPossible = (!playback.isLive && playback.adaptiveVideoUri != null && playback.adaptiveAudioUri != null) ||
            youtubeVlcPlaybackUri(playback.uri, playback.mimeType, playback.progressiveUri) != null
        when {
            currentRenderer == "auto" && vlcPossible -> switchRenderer("vlc", player.currentPosition, false)
            currentRenderer == "auto" && MpvBackendAvailability.isAvailable -> switchRenderer("mpv", player.currentPosition, false)
            else -> {
                error = decoderErrorMessage
                player.pause()
            }
        }
    }
    DisposableEffect(player) {
        val httpRetryHandler = android.os.Handler(player.applicationLooper)
        var httpRetryCount = 0
        var behindLiveWindowResets = 0
        playing = player.isPlaying
        if (playing) playbackStarted = true
        playbackState = player.playbackState
        playWhenReady = player.playWhenReady
        tracks = player.currentTracks
        speed = player.playbackParameters.speed
        val listener = object : Player.Listener {
                override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
                    // Pairs with the "commit" line: a commit without this line never reached the decoder.
                    if (reason == Player.DISCONTINUITY_REASON_SEEK || reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT) {
                        com.ambient.tv.diagnostics.DiagnosticLog.info("seek",
                            "youtube media3 applied ${old.positionMs}->${new.positionMs} reason=$reason")
                    }
                }
                override fun onIsPlayingChanged(value: Boolean) {
                    playing = value
                    if (value) playbackStarted = true
                }
                override fun onPlayWhenReadyChanged(ready: Boolean, reason: Int) { playWhenReady = ready }
                override fun onPlayerError(e: PlaybackException) {
                    // The outgoing listener survives until Compose disposes the screen. A
                    // surface/decoder teardown failure must not redirect the replacement engine.
                    val active = BackgroundPlaybackSession.activeHandle() as? Media3PlaybackHandle
                    if (active == null || active.player !== player || active.isRetiring) return
                    if (com.ambient.tv.ui.player.isPlaybackHeapExhaustion(e)) {
                        error = context.getString(R.string.player_out_of_memory)
                        BackgroundPlaybackSession.stop(keepSleepTimer = true)
                        return
                    }
                    // A failing image effect chain continues without effects instead of an error.
                    if (com.ambient.tv.ui.player.Media3ImageProcessing.recoverFromEffectFailure(player, e)) return
                    // The desired profile picked a representation the decoder rejects: continue
                    // once with Media3's automatic selection before any renderer fallback.
                    if (com.ambient.tv.youtube.youtubeProfileDecoderFailure(e.errorCode) &&
                        (player.trackSelector as? com.ambient.tv.youtube.YouTubeMedia3TrackSelector)?.abandonProfile() == true) {
                        com.ambient.tv.diagnostics.DiagnosticLog.info("playback",
                            "YouTube Media3 ${e.errorCodeName}: quality profile dropped, automatic selection")
                        error = null
                        val resume = player.currentPosition.coerceAtLeast(0L)
                        val resumePlaying = player.playWhenReady
                        if (!playback.isLive) player.seekTo(resume) else player.seekToDefaultPosition()
                        player.prepare()
                        player.playWhenReady = resumePlaying
                        return
                    }
                    // A sliding live HLS playlist can age out the segment we were reading.
                    // Retry from the *manifest's current default position*, not seekTo(0)
                    // or the old clock. Bound the attempt to avoid an endless recovery loop.
                    if (playback.isLive && e.errorCodeName == "ERROR_CODE_BEHIND_LIVE_WINDOW" &&
                        behindLiveWindowResets++ < 2) {
                        error = null
                        player.seekToDefaultPosition()
                        player.prepare()
                        player.playWhenReady = true
                        return
                    }
                    if (playback.isLive && (e.errorCodeName == "ERROR_CODE_BEHIND_LIVE_WINDOW" ||
                            e.errorCodeName.startsWith("ERROR_CODE_IO_")) &&
                        onLiveSourceError()) {
                        error = null
                        return
                    }
                    android.util.Log.e(
                        "AmbientYouTube",
                        "Media3 ${e.errorCodeName} uri=${playback.uri.take(160)} cause=${e.cause?.javaClass?.simpleName}:${e.cause?.message}".withoutUrlQueries(),
                        e,
                    )
                    com.ambient.tv.diagnostics.DiagnosticLog.error("playback",
                        "YouTube Media3 ${e.errorCodeName} ${com.ambient.tv.diagnostics.diagnosticUrl(playback.uri)}", e)
                    error = listOfNotNull(e.errorCodeName, e.cause?.message ?: e.message).joinToString(": ")
                    // ExoPlaybackException often wraps HttpDataSource errors more than one level deep.
                    val httpStatus = generateSequence(e as Throwable?) { it.cause }
                        .filterIsInstance<androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException>()
                        .firstOrNull()?.responseCode
                    if (!playback.isLive && httpStatus != null && httpStatus in setOf(403, 410) && onStreamHttpError(httpStatus)) {
                        error = null
                        return
                    }
                    if (!playback.isLive && httpStatus == 403 && httpRetryCount < 2) {
                        // A fresh response may still hit a briefly refused CDN edge. Only
                        // after full source renewal, allow bounded in-place retry.
                        val resume = player.currentPosition.coerceAtLeast(0L)
                        val resumePlaying = player.playWhenReady
                        val backoffMs = 250L shl httpRetryCount++
                        error = null
                        httpRetryHandler.postDelayed({
                            if ((BackgroundPlaybackSession.activeHandle() as? Media3PlaybackHandle)?.player === player) {
                                player.seekTo(resume)
                                player.prepare()
                                player.playWhenReady = resumePlaying
                            }
                        }, backoffMs)
                        return
                    }
                    if (httpStatus != null) {
                        // Do not send the same rejected URL to another renderer.
                        BackgroundPlaybackSession.stop()
                        com.ambient.tv.notifications.notifyStreamHttpError("youtube", playback.title, httpStatus)
                        return
                    }
                    if (currentRenderer == "auto" && !playback.isLive) {
                        val vlcPossible = playback.adaptiveVideoUri != null && playback.adaptiveAudioUri != null ||
                            youtubeVlcPlaybackUri(playback.uri, playback.mimeType, playback.progressiveUri) != null
                        when {
                            vlcPossible -> switchRenderer("vlc", player.currentPosition, false)
                            MpvBackendAvailability.isAvailable -> switchRenderer("mpv", player.currentPosition, false)
                        }
                    }
                }
                override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
                    val format = player.videoFormat
                    onVideoFormatChanged(format?.frameRate?.takeIf { it > 0f } ?: 0f, videoSize.width.takeIf { it > 0 }, videoSize.height.takeIf { it > 0 })
                }
                override fun onTracksChanged(value: Tracks) {
                    tracks = value
                    player.videoFormat?.let { format ->
                        onVideoFormatChanged(format.frameRate.takeIf { it > 0f } ?: 0f, format.width.takeIf { it > 0 }, format.height.takeIf { it > 0 })
                    }
                    if (!defaultAudioTrackApplied && value.groups.isNotEmpty()) {
                        applyYouTubeDefaultAudioTrack(player, value,
                            com.ambient.tv.youtube.youtubePreferredAudioLanguage(com.ambient.tv.ui.player.videoImagePreferences(context).playbackAudioLanguage))
                        defaultAudioTrackApplied = true
                    }
                }
                override fun onPlaybackStateChanged(newPlaybackState: Int) {
                    playbackState = newPlaybackState
                    if (newPlaybackState == Player.STATE_READY) player.videoFormat?.let { format ->
                        onVideoFormatChanged(format.frameRate.takeIf { it > 0f } ?: 0f, format.width.takeIf { it > 0 }, format.height.takeIf { it > 0 })
                    }
                    if (!playback.isLive && newPlaybackState == Player.STATE_ENDED) {
                        completionPending = true
                    }
                }
        }
        // Adaptive tracks can change cadence without a size or track-group change.
        val formatListener = object : androidx.media3.exoplayer.analytics.AnalyticsListener {
            override fun onVideoInputFormatChanged(
                eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                format: androidx.media3.common.Format,
                decoderReuseEvaluation: androidx.media3.exoplayer.DecoderReuseEvaluation?,
            ) {
                onVideoFormatChanged(format.frameRate.takeIf { it > 0f } ?: 0f,
                    format.width.takeIf { it > 0 }, format.height.takeIf { it > 0 })
            }
        }
        player.addListener(listener)
        player.addAnalyticsListener(formatListener)
        onDispose {
            httpRetryHandler.removeCallbacksAndMessages(null)
            player.removeAnalyticsListener(formatListener)
            player.removeListener(listener)
        }
    }
    LaunchedEffect(completionPending) {
        if (completionPending) {
            completionPending = false
            currentOnCompleted()
        }
    }
    LaunchedEffect(player, playback.isLive) {
        while (true) {
            // A YouTube live manifest may expose a sliding, seekable DVR window. Its default
            // position is the safe live edge, rather than the playlist's final timestamp.
            val timeline = player.currentTimeline
            val currentWindow = player.currentMediaItemIndex.takeIf { it in 0 until timeline.windowCount }
                ?.let { timeline.getWindow(it, androidx.media3.common.Timeline.Window()) }
            liveDvrWindow = youtubeLiveDvrWindow(
                playback.isLive,
                player.isCurrentMediaItemSeekable && currentWindow?.isSeekable == true,
                currentWindow?.durationMs?.takeIf { it > 0L } ?: player.duration,
                currentWindow?.defaultPositionMs,
            )
            // The LIVE player default is a safe *position* behind the end, never the
            // length of its constantly refreshed HLS/DASH seekable window.
            duration = if (playback.isLive) liveDvrWindow?.durationMs ?: 0L
                else player.duration.takeIf { it > 0L } ?: duration
            position = seekCoordinator.displayedPositionLogged(player.currentPosition.coerceAtLeast(0L))
            delay(250)
        }
    }
    com.ambient.tv.ui.player.PlayerControlsAutoHide(
        controls, playing, panelOpen, changingItem,
    ) { controls = it }
    fun commitSeek(targetMs: Long) {
        if (!seekIsCurrent()) return logDroppedYouTubeSeek("commit", "target=$targetMs")
        // A decoder seek to the end of a live manifest is not an EOF seek. Media3 knows the
        // current default live position even while the manifest's window keeps moving.
        com.ambient.tv.diagnostics.DiagnosticLog.info("seek",
            "youtube media3 commit target=$targetMs shown=$position engine=${player.currentPosition} duration=$duration seekable=${player.isCurrentMediaItemSeekable}")
        if (playback.isLive && liveDvrWindow?.targetsLiveEdge(targetMs) == true) player.seekToDefaultPosition()
        else player.seekToPlaybackPosition(targetMs)
    }
    fun seek(delta: Long) {
        if (!seekIsCurrent()) return logDroppedYouTubeSeek("request", "delta=$delta")
        if (playback.isLive && liveDvrWindow == null) return
        BackgroundPlaybackSession.userSeek()
        osd.interact()
        resume.userSeek()
        val window = liveDvrWindow
        val limit = if (playback.isLive) window?.windowEndMs ?: return
            else duration.takeIf { it > 0L } ?: playback.durationMs
        val initial = seekCoordinator.requestRelative(delta, position, limit)
        // Chapter navigation may know a slightly shorter (rounded/session) duration than the
        // decoder; a forward step that stops just short of EOF still means "finish the video".
        val requested = (window?.clampDecoderPositionMs(initial) ?: initial).let {
            if (playback.isLive) it else com.ambient.tv.ui.player.snapForwardSeekToPlaybackEnd(it, limit, delta > 0L)
        }
        val landing = if (!playback.isLive && com.ambient.tv.ui.player.isPlaybackEndSeek(requested, limit)) requested
            else adjustedYouTubeSeekTarget(requested, playback, limit, sponsorPrefs, metadata.sponsorSkipEnabled, delta < 0L)
        position = if (landing != initial) seekCoordinator.requestAbsolute(landing) else initial
        // Live DVR edge != VOD EOF: preserve #307's terminal VOD handling without
        // forcing completion when a running live broadcast reaches its current edge.
        val terminalVodSeek = !playback.isLive &&
            com.ambient.tv.ui.player.isPlaybackEndSeek(requested, limit)
        val immediateSeek = terminalVodSeek || window?.targetsLiveEdge(requested) == true ||
            window?.targetsWindowStart(requested) == true
        seekCoordinator.consumeCommit(force = immediateSeek)?.let(::commitSeek)
        seekCommitVersion++
        // Finish at once instead of waiting for the decoder tail (userSeek() above took an
        // earlier request back).
        if (terminalVodSeek) BackgroundPlaybackSession.markUserEndSeek()
        if (terminalVodSeek) {
            val session = BackgroundPlaybackSession.snapshot.value
            if (com.ambient.tv.ui.player.shouldPlayThroughPlaybackEnd(
                    requested, limit, session.wantsToPlay, session.status.ended
                )) BackgroundPlaybackSession.play()
        }
    }
    fun playFromStart() {
        if (!seekIsCurrent() || playback.isLive) return
        BackgroundPlaybackSession.userSeek()
        resume.userSeek()
        position = seekCoordinator.requestAbsolute(0L)
        seekCoordinator.consumeCommit(force = true)?.let(::commitSeek)
        seekCommitVersion++
        BackgroundPlaybackSession.userPlay()
    }
    fun seekInMode(delta: Long) {
        if (playback.isLive && liveDvrWindow == null) osd.reveal() else {
            seek(delta)
            osd.showSeekFeedback()
        }
    }
    fun jumpToLive() {
        val window = liveDvrWindow ?: return
        // Right edge is the latest DVR boundary; commitSeek chooses the player's current
        // default live position at execution time, even when the window has just slid.
        seek((window.windowEndMs - (seekCoordinator.pendingTarget ?: position)).coerceAtLeast(0L))
    }
    // Children and the debounce get callbacks that always run this composition's functions: a
    // reference to a local function (::commitSeek) stayed on the first composition's copy, so after
    // Next Up every debounced seek still checked the previous video's player and was dropped.
    YouTubeSeekCommit(seekCommitVersion, seekCoordinator,
        com.ambient.tv.ui.player.rememberLatestCallback(@DontMemoize { target: Long -> commitSeek(target) }))
    val seekLatest = com.ambient.tv.ui.player.rememberLatestCallback(@DontMemoize { delta: Long -> seek(delta) })
    val playFromStartLatest = com.ambient.tv.ui.player.rememberLatestAction(@DontMemoize { playFromStart() })
    val jumpToLiveLatest = com.ambient.tv.ui.player.rememberLatestAction(@DontMemoize { jumpToLive() })
    LaunchedEffect(player, resume, playback.resumeMs, playback.resumeResolved) {
        if (!seekIsCurrent()) return@LaunchedEffect
        val target = resume.resolve(playback.isLive, playback.resumeMs, playback.resumeResolved,
            BackgroundPlaybackSession.externalSeekVersion) ?: return@LaunchedEffect
        position = seekCoordinator.requestAbsolute(target)
        seekCoordinator.consumeCommit()?.let(player::seekToPlaybackPosition)
    }
    val videoChoices = remember(tracks, context) { tracks?.let { ytTrackChoices(context, it, C.TRACK_TYPE_VIDEO) }.orEmpty() }
    val audioChoices = remember(tracks, context) { tracks?.let { ytTrackChoices(context, it, C.TRACK_TYPE_AUDIO) }.orEmpty() }
    // Languages, like Plex's audio tracks: one entry per language instead of one per codec/bitrate.
    val audioLanguages = remember(tracks) { tracks?.let(::ytAudioLanguages).orEmpty() }
    val streamAudio = streams?.takeIf { audioLanguages.size < 2 && it.audioOptions.size > 1 && onStreamAudio != null }
    val audioKinds = rememberYouTubeAudioKindNames()
    val audioFallback = stringResource(R.string.player_default_track)
    val audioLocale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
    // Quality: Media3 adapts by itself ("automatic", bounded by the display); a choice pins one track.
    var pinnedVideo by remember(player) { mutableStateOf("auto") }
    // The desired profile is part of Media3's first track selection (YouTubeMedia3TrackSelector);
    // "auto" only clears a manual pin and lets that selector decide again.
    LaunchedEffect(player, tracks, pinnedVideo) {
        if (tracks == null) return@LaunchedEffect
        if (pinnedVideo != "auto" && videoChoices.none { it.key == pinnedVideo }) {
            pinnedVideo = "auto"
            applyTrackChoice(player, videoChoices, "auto", C.TRACK_TYPE_VIDEO)
        }
    }
    val subtitleChoices = remember(tracks, context) { tracks?.let { ytTrackChoices(context, it, C.TRACK_TYPE_TEXT) }.orEmpty() }
    // Adaptive renderer format changes do not necessarily change Tracks or transport
    // chrome state. Observe the shared renderer-event snapshot, not incidental clock ticks.
    val runtime = com.ambient.tv.ui.player.rememberMedia3UiRuntime(player)
    val vf = runtime.videoFormat
    val af = runtime.audioFormat
    // Live streams and on-demand videos follow the Back setting on every device.
    val handheldUi = com.ambient.tv.ui.mobile.LocalHandheldUi.current
    val backMinimizes = com.ambient.tv.ui.player.rememberBackMinimizesPlayback()
    // Gate on !panelOpen so panel BackHandler is not order-fragile.
    BackHandler(enabled = !panelOpen) {
        if (controls && !handheldUi) controls = false
        else if (playbackStarted && player.playerError == null && com.ambient.tv.ui.player.backLeavesPlaybackRunning(false, handheldUi, backMinimizes())) onBack()
        else BackgroundPlaybackSession.stop()
    }

    // One remote handling for the engine and, while the focus is in the OSD or panel above it, the host.
    val chapterNavigation = com.ambient.tv.ui.player.LocalPlaybackNavigation.current
    val itemControls = LocalPlaybackItemControls.current
    val osdKeys: (androidx.compose.ui.input.key.KeyEvent) -> Boolean = osdKeys@{ e ->
        if (!seekIsCurrent()) return@osdKeys false
        // Shared remote handling (PlayerOsdKeys); only the actions below are Media3's own.
        val seekRelative: (Long) -> Unit = { seek(it) }
        val seekWithBar: (Long) -> Unit = { seekInMode(it) }
        handlePlayerOsdKey(
            e.key, e.type == KeyEventType.KeyDown,
            OsdKeyState(OsdContent.VIDEO, controls && !osd.seekFeedback && !osd.closing, panelOpen, osd.seekFeedback, closing = osd.closing, seekBarFocused = osd.seekBarFocused),
            progressiveOsdSeekSteps(BackgroundPlaybackSession.seekJumpMs(bigSeekSeconds * 1000L),
                seekCoordinator.pendingTarget ?: position,
                if (playback.isLive) liveDvrWindow?.windowEndMs ?: 0L else duration.takeIf { it > 0L } ?: playback.durationMs, osd),
            object : OsdKeyTarget {
                override fun chapterSeekDelta(direction: Int): Long? {
                    val base = seekCoordinator.pendingTarget ?: position
                    return chapterNavigation?.chapterStep(base, direction, seekCoordinator.chapterPositionMs(base))
                }
                override fun isPlaying() = player.isPlaying
                override fun togglePlayback() { BackgroundPlaybackSession.userToggle() }
                override fun play() { BackgroundPlaybackSession.userPlay() }
                override fun pause() { BackgroundPlaybackSession.userPause() }
                override fun stop() { BackgroundPlaybackSession.stop() }
                override fun seek(deltaMs: Long, revealOsd: Boolean) {
                    if (revealOsd) { seekRelative(deltaMs); osd.reveal() } else seekWithBar(deltaMs)
                }
                override fun showOsd() { osd.reveal() }
                override fun hideSeekFeedback() { osd.reveal() }
                override fun restart() {
                    itemControls?.previous?.invoke()
                }
                override fun next() { itemControls?.next?.invoke() }
                override fun previousTrack() = Unit
                override fun zap(delta: Int) = Unit
            },
        )
    }
    com.ambient.tv.ui.player.PublishPlayerPanelKeys(osdKeys)
    Box(Modifier.fillMaxSize().background(if (persistentVideoHost) Color.Transparent else Color.Black).onPreviewKeyEvent(osdKeys).focusRequester(com.ambient.tv.ui.player.rememberPlayerEngineFocus()).focusable()) {
        if (!persistentVideoHost) Media3VideoTexture(
            player = player,
            resizeMode = resizeMode,
            aspectRatio = forcedAspectRatio,
            zoom = zoomFactor,
            panX = panX, panY = panY,
            modifier = Modifier.fillMaxSize(),
        )
        PlayerBufferingSpinner(
            visible = media3WaitingForPlaybackPicture(playbackState, playWhenReady),
            modifier = Modifier.align(Alignment.Center),
        )
        PlayerTouchLayer(
            onToggleControls = { if (!panelOpen) { if (!controls || osd.closing) osd.reveal() else osd.close() } },
            onTogglePlayback = { BackgroundPlaybackSession.userToggle() },
            onSeekBack = if (playback.isLive && liveDvrWindow == null) null else {{ seek(-BackgroundPlaybackSession.seekJumpMs(bigSeekSeconds * 1000L)) }},
            onSeekForward = if (playback.isLive && liveDvrWindow == null) null else {{ seek(BackgroundPlaybackSession.seekJumpMs(bigSeekSeconds * 1000L)) }},
            pinchZoom = PlayerPinchZoom(
                key = player,
                enabled = !panelOpen && ytAudio?.audioOnly != true,
                presentation = VideoPresentation(resizeMode, forcedAspectRatio, zoomFactor, panX, panY),
                sourceAspectRatio = { player.pinchVideoAspectRatio(metadata.sourceAspectRatioHint) },
                onChanged = {
                    resizeMode = it.resizeMode
                    aspectKey = "auto"
                    zoomFactor = it.zoom
                    panX = it.panX; panY = it.panY
                },
            ),
        )
        val ytPlan = ytAudio?.outputPlan()
        LaunchedEffect(player, playback.uri, ytPlan?.needsMpv, ytPlan?.mode) {
            if (ytPlan?.needsMpv == true && BackgroundPlaybackSession.tryAudioRedirect(Media3PlaybackHandle.forPlayer(player), playback.uri)) {
                onRenderer("mpv", player.currentPosition.coerceAtLeast(0L), false)
            }
        }
        PlaybackPerformanceNotice(media3LoadHint(player, nerdStats))
        val showNerdOverlay = ytAudio?.performanceHint == true
        val showFpsOverlay = ytAudio?.showFpsOverlay == true
        PlaybackNerdStatsOverlay(
            audioConversion = ytAudio?.activeLocalConversion?.let { "${stringResource(com.ambient.tv.R.string.audio_conversion_local)} · $it" },
            enabled = showNerdOverlay,
            model = rememberMedia3NerdOverlayModel(
                player = player,
                stats = nerdStats,
                enabled = showNerdOverlay,
                audioOutputMode = ytAudio?.outputPlan()?.mode,
            ),
        )
        PlaybackFpsOverlay(
            enabled = showFpsOverlay,
            fps = rememberMedia3PlaybackFps(player, showFpsOverlay),
            cadenceFps = vf?.frameRate?.toDouble(),
            refreshHz = rememberDisplayRefreshHz(),
            nerdStatsVisible = showNerdOverlay,
        )
        Box(Modifier.fillMaxSize().zIndex(if (panelOpen) PLAYER_SETTINGS_PANEL_Z_INDEX else 0f)) {
            YouTubeControls(
                controlsVisible = controls,
                playback = playback,
                backend = "Media3",
                position = positionState,
                duration = duration,
                playing = playing,
                loading = media3WaitingForPlaybackPicture(playbackState, playWhenReady),
                paused = com.ambient.tv.ui.player.shouldShowPlayerPaused(playWhenReady,
                    active = playbackState != Player.STATE_IDLE && playbackState != Player.STATE_ENDED,
                    changingItem = changingItem),
                rendererKey = rendererKey,
                seekJumpMs = bigSeekSeconds * 1000L,
                onToggle = { BackgroundPlaybackSession.userToggle() },
                onSeek = seekLatest,
                onBack = onBack,
                onRenderer = { key, global -> onRenderer(key, position, global) },
                info = listOfNotNull(
                    vf?.let { "${it.width}×${it.height}".takeIf { _ -> it.width > 0 && it.height > 0 } },
                    HdrSupport.sourceStandard(vf)?.label,
                    vf?.codecs ?: vf?.sampleMimeType?.substringAfter('/'),
                    af?.codecs ?: af?.sampleMimeType?.substringAfter('/'),
                ),
                panelConfig = YouTubePanelConfig(
                    hasVideo = true,
                    scalingKey = when (resizeMode) { AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> "zoom"; AspectRatioFrameLayout.RESIZE_MODE_FILL -> "stretch"; else -> "fit" },
                    aspectKey = aspectKey,
                    zoomFactor = zoomFactor,
                    speed = speed,
                    onScalingChanged = { key -> panX = 0f; panY = 0f; resizeMode = when (key) { "zoom" -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM; "stretch" -> AspectRatioFrameLayout.RESIZE_MODE_FILL; else -> AspectRatioFrameLayout.RESIZE_MODE_FIT } },
                    onAspectChanged = { panX = 0f; panY = 0f; aspectKey = it },
                    onZoomChanged = { panX = 0f; panY = 0f; zoomFactor = it },
                    onSpeedChanged = if (playback.isLive || com.ambient.tv.ui.player.Media3AudioProcessing.session(player)?.bitstreamPermitted == true) null else ({ value -> speed = value; player.setPlaybackSpeed(value) }),
                    qualityOptions = if (videoChoices.isEmpty()) emptyList() else
                        listOf("auto" to stringResource(R.string.player_quality_auto, vf?.let { f -> listOfNotNull(f.height.takeIf { it > 0 }?.let { "${com.ambient.tv.youtube.youtubeQualityHeight(f.width, it)}p" }, com.ambient.tv.youtube.youtubeFpsLabel(f.frameRate.toDouble())).joinToString(" · ") } ?: "–")) +
                            videoChoices.sortedWith(compareByDescending<YtTrackChoice> { choice -> choice.group.getTrackFormat(choice.index).let { com.ambient.tv.youtube.youtubeQualityHeight(it.width, it.height) } }.thenByDescending { it.group.getTrackFormat(it.index).frameRate }).map { it.key to it.label },
                    selectedQuality = pinnedVideo,
                    onQualitySelected = { key ->
                        pinnedVideo = key
                        applyTrackChoice(player, videoChoices, key, C.TRACK_TYPE_VIDEO)
                    },
                    audioOptions = when {
                        audioLanguages.size > 1 -> audioLanguages.map { language ->
                            val name = com.ambient.tv.youtube.youtubeAudioLabel(language.option, audioLocale, audioKinds, audioFallback)
                            language.option.key to (com.ambient.tv.youtube.youtubeAudioDetails(language.option)?.let { "$name · $it" } ?: name)
                        }
                        streamAudio != null -> streamAudio.audioOptions
                        else -> audioChoices.map { it.key to it.label }.ifEmpty { listOf("auto" to audioFallback) }
                    },
                    selectedAudio = when {
                        audioLanguages.size > 1 -> audioLanguages.firstOrNull { language -> language.groups.any { it.isSelected } }?.option?.key ?: "auto"
                        streamAudio != null -> streamAudio.selectedAudio
                        else -> audioChoices.firstOrNull { it.group.isTrackSelected(it.index) }?.key ?: "auto"
                    },
                    onAudioSelected = { key ->
                        when {
                            audioLanguages.size > 1 -> audioLanguages.firstOrNull { it.option.key == key }?.let { applyYtAudioLanguage(player, it) }
                            streamAudio != null -> if (key != streamAudio.selectedAudio) onStreamAudio?.invoke(key, player.currentPosition)
                            else -> applyTrackChoice(player, audioChoices, key, C.TRACK_TYPE_AUDIO)
                        }
                    },
                    subtitleOptions = listOf("off" to stringResource(R.string.player_subtitles_off)) + subtitleChoices.map { it.key to it.label },
                    selectedSubtitle = subtitleChoices.firstOrNull { it.group.isTrackSelected(it.index) }?.key ?: "off",
                    onSubtitleSelected = { key ->
                        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, key == "off").build()
                        if (key != "off") applyTrackChoice(player, subtitleChoices, key, C.TRACK_TYPE_TEXT)
                    },
                    sleepTimer = sleepTimer,
                    onSleepChanged = { sleepTimer = it },
                    infoLines = buildList {
                        add(stringResource(R.string.player_nerd_image_pipeline) to com.ambient.tv.ui.player.Media3ImageProcessing.get(context, player).diagnosticSummary())
                        add(stringResource(R.string.player_nerd_backend) to "Media3")
                        vf?.let { format ->
                            listOfNotNull(
                                if (format.width > 0 && format.height > 0) "${format.width}×${format.height}" else null,
                                format.frameRate.takeIf { it > 0f }?.let { "%.3f fps".format(java.util.Locale.US, it) },
                                format.codecs ?: format.sampleMimeType?.substringAfter('/'),
                            ).joinToString(" · ").takeIf { it.isNotBlank() }?.let { add(stringResource(R.string.player_video) to it) }
                            formatNerdBitrate(format.bitrate.takeIf { it > 0 }?.toLong())?.let { add(stringResource(R.string.player_nerd_video_bitrate) to it) }
                            HdrSupport.sourceStandard(format)?.label?.let { add(stringResource(R.string.player_nerd_hdr) to it) }
                        }
                        nerdStats.videoDecoderName?.let { add(stringResource(R.string.player_nerd_video_decoder) to it) }
                        nerdStats.surfaceSize?.let { add(stringResource(R.string.player_nerd_surface) to it) }
                        (context as? android.app.Activity)?.let(androidx.core.content.ContextCompat::getDisplayOrDefault)?.refreshRate?.takeIf { it > 0f }?.let { add(stringResource(R.string.player_nerd_display_refresh) to formatNerdHz(it.toDouble()).orEmpty()) }
                        nerdStats.renderedVideoFrames?.let { add(stringResource(R.string.player_nerd_rendered_frames) to it.toString()) }
                        nerdStats.droppedVideoFrames?.let { add(stringResource(R.string.player_nerd_dropped_frames) to it.toString()) }
                        nerdStats.skippedVideoFrames?.takeIf { it > 0 }?.let { add(stringResource(R.string.player_nerd_skipped_frames) to it.toString()) }
                        af?.let { format ->
                            listOfNotNull(
                                format.codecs ?: format.sampleMimeType?.substringAfter('/'),
                                format.channelCount.takeIf { it > 0 }?.let { "$it ch" },
                                format.sampleRate.takeIf { it > 0 }?.let { "%.1f kHz".format(java.util.Locale.US, it / 1000.0) },
                            ).joinToString(" · ").takeIf { it.isNotBlank() }?.let { add(stringResource(R.string.player_audio) to it) }
                            formatNerdBitrate(format.bitrate.takeIf { it > 0 }?.toLong())?.let { add(stringResource(R.string.player_nerd_audio_bitrate) to it) }
                        }
                        nerdStats.audioDecoderName?.let { add(stringResource(R.string.player_nerd_audio_decoder) to it) }
                        nerdStats.audioUnderruns.takeIf { it > 0 }?.let { add(stringResource(R.string.player_nerd_audio_underruns) to it.toString()) }
                        formatNerdDurationMs(nerdStats.bufferDurationMs)?.let { add(stringResource(R.string.player_nerd_buffer_health) to it) }
                        formatNerdBitrate(nerdStats.bandwidthEstimateBitsPerSecond)?.let { add(stringResource(R.string.player_nerd_network_throughput) to it) }
                    },
                    audioSession = com.ambient.tv.ui.player.Media3AudioProcessing.session(player),
                    hasVideoExtras = onStreamTuning != null,
                    videoExtras = {
                        onStreamTuning?.let { change -> YouTubeStreamTuningControls(streamTuning) { change(it, player.currentPosition) } }
                    },
                ),
                panelNavigation = panelNavigation,
                onPlayFromStart = playFromStartLatest,
                liveDvrWindow = liveDvrWindow,
                onGoLive = jumpToLiveLatest,
                pendingSeek = { seekIsCurrent() && seekCoordinator.pendingTarget != null },
                canSeek = runtime.canSeek,
            )
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.align(Alignment.TopCenter).padding(24.dp)) }
    }
}

/** A native demuxer may silently retry an exhausted relay (e.g. video buffered but audio
 * denied), without raising a controller error. Observe the source-owned terminal status too. */
@Composable
private fun WatchRejectedNativeYouTubeStream(
    controller: com.ambient.tv.ui.player.PlaybackHandle,
    playback: YouTubePlayback,
    onStreamHttpError: (Int) -> Boolean,
) {
    val refresh by rememberUpdatedState(onStreamHttpError)
    LaunchedEffect(controller, playback.videoId, playback.accountStateVersion, playback.sourceEpoch) {
        if (playback.isLive) return@LaunchedEffect
        while (BackgroundPlaybackSession.owns(controller)) {
            val status = com.ambient.tv.youtube.YouTubeStreamRelay.takeTerminalHttpError(
                playback.videoId, playback.accountStateVersion, playback.sourceEpoch)
            if (status != null) {
                if (!refresh(status)) {
                    BackgroundPlaybackSession.stop()
                    com.ambient.tv.notifications.notifyStreamHttpError("youtube", playback.title, status)
                }
                return@LaunchedEffect
            }
            kotlinx.coroutines.delay(500)
        }
    }
}

@Composable
private fun YouTubeVlcPlayback(playback: YouTubePlayback, audioUri: String?, streams: YouTubeStreamPanel?, startPositionMs: Long, rendererKey: String, bigSeekSeconds: Int, preferences: AppPreferences, onBack: () -> Unit, onCompleted: () -> Unit, onRenderer: (String, Long, Boolean) -> Unit, onVideoFormatChanged: (Float, Int?, Int?) -> Unit, onLiveSourceError: () -> Boolean = { false }, refreshGeneration: Int = 0, onStreamHttpError: (Int) -> Boolean = { false }) {
    val context = LocalContext.current
    val controller = rememberVlcPlaybackController(
        context,
        playback.uri,
        startPositionMs,
        playback.headers,
        initialScalingFilter = preferences.vlcScalingFilterKey,
        initialAudioPassthrough = preferences.mediaAudioPassthroughEnabled,
        networkCache = true,
        audioSlaveUrl = audioUri,
        refreshToken = refreshGeneration,
        startupTraceNs = playback.startupStartedNs,
    )
    if (controller == null) { LaunchedEffect(Unit) { onRenderer("media3", startPositionMs, false) }; return }
    val persistentVideoHost = LocalPersistentPlaybackVideoHost.current
    var controls by com.ambient.tv.ui.player.rememberPlayerControlsVisible()
    val osd = com.ambient.tv.ui.player.rememberPlayerOsdController()
    val changingItem = com.ambient.tv.ui.player.LocalPlayerChangingItem.current
    val panelNavigation = rememberPlayerPanelNavigation(playback.videoId)
    val panelOpen = panelNavigation.panel != UnifiedPlayerPanel.NONE
    val snapshot = rememberVlcPlaybackSnapshot(controller, controller.audioSession.performanceHint || controller.audioSession.showFpsOverlay)
    var playbackStarted by remember(controller) { mutableStateOf(false) }
    LaunchedEffect(controller, snapshot.isPlaying, playback.startupStartedNs) {
        if (snapshot.isPlaying && !playbackStarted && controller.startupTraceNs == playback.startupStartedNs) {
            playbackStarted = true
            com.ambient.tv.ui.player.logPlaybackStartup("youtube-vlc", "playing_observed", controller.startupTraceNs)
        }
    }
    // Bounded diagnostic-only sampling, owned by the controller's original launch.
    LaunchedEffect(controller, playback.startupStartedNs) {
        repeat(200) {
            if (controller.observeStartupPicture(playback.startupStartedNs)) return@LaunchedEffect
            kotlinx.coroutines.delay(100)
        }
    }
    val liveDvrWindow = youtubeLiveDvrWindow(playback.isLive, controller.canSeekNow(), snapshot.durationMs)
    // A failure the VLC controller could not recover from itself: continue in Media3 at the
    // same position instead of leaving a black picture (YouTube always plays there).
    WatchRejectedNativeYouTubeStream(controller, playback, onStreamHttpError)
    val outputStuck = com.ambient.tv.ui.player.rememberOutputStuck()
    LaunchedEffect(controller.errorMessage, outputStuck) {
        val message = controller.errorMessage ?: return@LaunchedEffect
        if (!BackgroundPlaybackSession.owns(controller)) return@LaunchedEffect
        if (message == context.getString(R.string.audio_output_release_failed) &&
            controller.previousReleasePending && !outputStuck) return@LaunchedEffect
        if (playback.isLive && onLiveSourceError()) return@LaunchedEffect
        val httpStatus = youtubeRejectedStreamHttpStatus(message)
            ?: com.ambient.tv.youtube.YouTubeStreamRelay.takeTerminalHttpError(playback.videoId, playback.accountStateVersion, playback.sourceEpoch)
        if (httpStatus != null) {
            if (onStreamHttpError(httpStatus)) return@LaunchedEffect
            BackgroundPlaybackSession.stop()
            com.ambient.tv.notifications.notifyStreamHttpError("youtube", playback.title, httpStatus)
            return@LaunchedEffect
        }
        if (com.ambient.tv.ui.player.PlayerOutputRecovery.outputStuck) {
            // Every engine is refused until the app restarts; do not hop to Media3.
            com.ambient.tv.diagnostics.DiagnosticLog.warn("playback", "YouTube VLC failed with a stuck native output: $message")
            com.ambient.tv.notifications.AppNotifications.post(com.ambient.tv.notifications.AppNotice(
                "playback:output-stuck", R.string.player_output_stuck,
                kind = com.ambient.tv.notifications.NoticeKind.PLAYBACK,
            ))
            com.ambient.tv.ui.player.PlayerOutputRecovery.restartSoon(context)
            BackgroundPlaybackSession.stop()
            return@LaunchedEffect
        }
        com.ambient.tv.diagnostics.DiagnosticLog.warn("playback", "YouTube VLC failed; trying Media3: $message")
        com.ambient.tv.notifications.AppNotifications.post(com.ambient.tv.notifications.AppNotice(
            "playback:backend-switch", R.string.notice_switched_to_media3, subject = "VLC",
            kind = com.ambient.tv.notifications.NoticeKind.PLAYBACK, interruptPlayback = false,
        ))
        onRenderer("media3", snapshot.positionMs.takeIf { it > 0L } ?: startPositionMs, false)
    }
    // "Vorheriger Player wird beendet…" and, after a dialog, focus back on the panel row.
    com.ambient.tv.ui.player.VlcRenderOverloadDialog(controller, panelNavigation)
    LaunchedEffect(controller, onVideoFormatChanged) {
        var lastFormat = ""
        while (true) {
            val stats = controller.runtimeStats()
            val fps = stats?.videoFps?.toFloat() ?: 0f
            val width = stats?.videoWidth
            val height = stats?.videoHeight
            val signature = "$fps:$width:$height"
            if ((fps > 0f || width != null || height != null) && signature != lastFormat) {
                onVideoFormatChanged(fps, width, height)
                lastFormat = signature
            }
            delay(750)
        }
    }
    val seekCoordinator = remember(controller) { PlaybackSeekCoordinator(holdSeekTargetUntilReached = !playback.isLive) }
    val seekIsCurrent = rememberYouTubeSeekOwner(controller, playback.videoId)
    SyncYouTubeSessionSeek(seekCoordinator, playback, seekCoordinator)
    val resume = rememberYouTubePlaybackResume(playback.videoId, startPositionMs,
        BackgroundPlaybackSession.externalSeekVersion)
    var seekCommitVersion by remember(controller) { mutableIntStateOf(0) }
    val displayedPositionState = remember(controller) { mutableLongStateOf(startPositionMs.coerceAtLeast(0L)) }
    var displayedPosition by displayedPositionState
    var resize by remember(controller, playback.videoId) { mutableStateOf(BackgroundPlaybackSession.videoPresentation.value.resizeKey()) }
    var aspect by remember(controller, playback.videoId) { mutableStateOf(BackgroundPlaybackSession.videoPresentation.value.aspectKey()) }
    var zoom by remember(controller, playback.videoId) { mutableFloatStateOf(BackgroundPlaybackSession.videoPresentation.value.zoom) }
    var panX by remember(controller, playback.videoId) { mutableFloatStateOf(BackgroundPlaybackSession.videoPresentation.value.panX) }
    var panY by remember(controller, playback.videoId) { mutableFloatStateOf(BackgroundPlaybackSession.videoPresentation.value.panY) }
    var speed by remember { mutableFloatStateOf(1f) }
    LaunchedEffect(controller.bitstreamPermitted) { if (controller.bitstreamPermitted) speed = 1f }
    var sleepTimer by rememberPlaybackSleepTimer(controller)
    val videoTracks = controller.videoTracks()
    val audioTracks = controller.audioTracks()
    val subtitleTracks = controller.subtitleTracks()
    val displayLocale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0] ?: java.util.Locale.ROOT
    val enginePositionMs by rememberUpdatedState(snapshot.positionMs)
    LaunchedEffect(controller) {
        while (true) {
            displayedPosition = seekCoordinator.displayedPositionLogged(enginePositionMs)
            delay(250)
        }
    }
    LaunchedEffect(controller) {
        repeat(24) { attempt ->
            if (attempt > 0) delay(250)
            val currentAudio = controller.audioTracks()
            if (currentAudio.isEmpty()) return@repeat
            val preferredAudio = currentAudio.firstOrNull { isYouTubeOriginalAudioTrack(null, it.second) }
            preferredAudio?.first?.let(controller::selectAudioTrack)
            return@LaunchedEffect
        }
    }
    LaunchedEffect(controller.ended) { if (!playback.isLive && controller.ended) onCompleted() }
    val sponsorSkipEnabled = LocalPlaybackMetadata.current?.sponsorSkipEnabled == true
    fun commitSeek(targetMs: Long) {
        if (!seekIsCurrent()) return logDroppedYouTubeSeek("commit", "target=$targetMs")
        val edge = liveDvrWindow
        // libVLC can mistake an exact seek to the end of a live buffer for EOF.
        val decoderTarget = if (playback.isLive && edge?.targetsLiveEdge(targetMs) == true)
            (edge.livePositionMs - 1_000L).coerceAtLeast(0L) else targetMs
        com.ambient.tv.diagnostics.DiagnosticLog.info("seek",
            "youtube vlc commit target=$decoderTarget shown=$displayedPosition engine=${snapshot.positionMs} duration=${snapshot.durationMs} seekable=${controller.canSeekNow()}")
        controller.seekTo(decoderTarget)
    }
    fun seek(delta: Long) {
        if (!seekIsCurrent()) return logDroppedYouTubeSeek("request", "delta=$delta")
        if (playback.isLive && liveDvrWindow == null) return
        BackgroundPlaybackSession.userSeek()
        osd.interact()
        resume.userSeek()
        val window = liveDvrWindow
        val limit = if (playback.isLive) window?.windowEndMs ?: return
            else snapshot.durationMs.takeIf { it > 0L } ?: playback.durationMs
        val initial = seekCoordinator.requestRelative(delta, displayedPosition, limit)
        // Chapter navigation may know a slightly shorter (rounded/session) duration than the
        // decoder; a forward step that stops just short of EOF still means "finish the video".
        val requested = (window?.clampDecoderPositionMs(initial) ?: initial).let {
            if (playback.isLive) it else com.ambient.tv.ui.player.snapForwardSeekToPlaybackEnd(it, limit, delta > 0L)
        }
        val landing = if (!playback.isLive && com.ambient.tv.ui.player.isPlaybackEndSeek(requested, limit)) requested
            else adjustedYouTubeSeekTarget(requested, playback, limit, preferences, sponsorSkipEnabled, delta < 0L)
        displayedPosition = if (landing != initial) seekCoordinator.requestAbsolute(landing) else initial
        // Live DVR edge != VOD EOF: preserve #307's terminal VOD handling without
        // forcing completion when a running live broadcast reaches its current edge.
        val terminalVodSeek = !playback.isLive &&
            com.ambient.tv.ui.player.isPlaybackEndSeek(requested, limit)
        val immediateSeek = terminalVodSeek || window?.targetsLiveEdge(requested) == true ||
            window?.targetsWindowStart(requested) == true
        seekCoordinator.consumeCommit(force = immediateSeek)?.let(::commitSeek)
        seekCommitVersion++
        // Finish at once instead of waiting for the decoder tail (userSeek() above took an
        // earlier request back).
        if (terminalVodSeek) BackgroundPlaybackSession.markUserEndSeek()
        if (terminalVodSeek) {
            val session = BackgroundPlaybackSession.snapshot.value
            if (com.ambient.tv.ui.player.shouldPlayThroughPlaybackEnd(
                    requested, limit, session.wantsToPlay, session.status.ended
                )) BackgroundPlaybackSession.play()
        }
    }
    fun playFromStart() {
        if (!seekIsCurrent() || playback.isLive) return
        BackgroundPlaybackSession.userSeek()
        resume.userSeek()
        displayedPosition = seekCoordinator.requestAbsolute(0L)
        seekCoordinator.consumeCommit(force = true)?.let(::commitSeek)
        seekCommitVersion++
        BackgroundPlaybackSession.userPlay()
    }
    fun seekInMode(delta: Long) {
        if (playback.isLive && liveDvrWindow == null) osd.reveal() else {
            seek(delta)
            osd.showSeekFeedback()
        }
    }
    fun jumpToLive() {
        val window = liveDvrWindow ?: return
        seek((window.windowEndMs - (seekCoordinator.pendingTarget ?: displayedPosition)).coerceAtLeast(0L))
    }
    // Children and the debounce get callbacks that always run this composition's functions: a
    // reference to a local function (::commitSeek) stayed on the first composition's copy, so after
    // Next Up every debounced seek still checked the previous video's player and was dropped.
    YouTubeSeekCommit(seekCommitVersion, seekCoordinator,
        com.ambient.tv.ui.player.rememberLatestCallback(@DontMemoize { target: Long -> commitSeek(target) }))
    val seekLatest = com.ambient.tv.ui.player.rememberLatestCallback(@DontMemoize { delta: Long -> seek(delta) })
    val playFromStartLatest = com.ambient.tv.ui.player.rememberLatestAction(@DontMemoize { playFromStart() })
    val jumpToLiveLatest = com.ambient.tv.ui.player.rememberLatestAction(@DontMemoize { jumpToLive() })
    LaunchedEffect(controller, resume, playback.resumeMs, playback.resumeResolved) {
        if (!seekIsCurrent()) return@LaunchedEffect
        val target = resume.resolve(playback.isLive, playback.resumeMs, playback.resumeResolved,
            BackgroundPlaybackSession.externalSeekVersion) ?: return@LaunchedEffect
        displayedPosition = seekCoordinator.requestAbsolute(target)
        seekCoordinator.consumeCommit()?.let(controller::seekTo)
    }
    com.ambient.tv.ui.player.PlayerControlsAutoHide(
        controls, snapshot.isPlaying, panelOpen, changingItem,
    ) { controls = it }
    // Live streams and on-demand videos follow the Back setting on every device.
    val handheldUi = com.ambient.tv.ui.mobile.LocalHandheldUi.current
    val backMinimizes = com.ambient.tv.ui.player.rememberBackMinimizesPlayback()
    // Gate on !panelOpen so panel BackHandler is not order-fragile.
    BackHandler(enabled = !panelOpen) {
        if (controls && !handheldUi) controls = false
        else if (playbackStarted && controller.errorMessage == null && com.ambient.tv.ui.player.backLeavesPlaybackRunning(false, handheldUi, backMinimizes())) onBack()
        else BackgroundPlaybackSession.stop()
    }
    // One remote handling for the engine and, while the focus is in the OSD or panel above it, the host.
    val chapterNavigation = com.ambient.tv.ui.player.LocalPlaybackNavigation.current
    val itemControls = LocalPlaybackItemControls.current
    val osdKeys: (androidx.compose.ui.input.key.KeyEvent) -> Boolean = osdKeys@{ e ->
        if (!seekIsCurrent()) return@osdKeys false
        // Shared remote handling (PlayerOsdKeys); only the actions below are VLC's own.
        val seekRelative: (Long) -> Unit = { seek(it) }
        val seekWithBar: (Long) -> Unit = { seekInMode(it) }
        handlePlayerOsdKey(
            e.key, e.type == KeyEventType.KeyDown,
            OsdKeyState(OsdContent.VIDEO, controls && !osd.seekFeedback && !osd.closing, panelOpen, osd.seekFeedback, closing = osd.closing, seekBarFocused = osd.seekBarFocused),
            progressiveOsdSeekSteps(BackgroundPlaybackSession.seekJumpMs(bigSeekSeconds * 1000L),
                seekCoordinator.pendingTarget ?: displayedPosition,
                if (playback.isLive) liveDvrWindow?.windowEndMs ?: 0L else snapshot.durationMs.takeIf { it > 0L } ?: playback.durationMs, osd),
            object : OsdKeyTarget {
                override fun chapterSeekDelta(direction: Int): Long? {
                    val base = seekCoordinator.pendingTarget ?: displayedPosition
                    return chapterNavigation?.chapterStep(base, direction, seekCoordinator.chapterPositionMs(base))
                }
                override fun isPlaying() = snapshot.isPlaying
                override fun togglePlayback() { BackgroundPlaybackSession.userToggle() }
                override fun play() { BackgroundPlaybackSession.userPlay() }
                override fun pause() { BackgroundPlaybackSession.userPause() }
                override fun stop() { BackgroundPlaybackSession.stop() }
                override fun seek(deltaMs: Long, revealOsd: Boolean) {
                    if (revealOsd) { seekRelative(deltaMs); osd.reveal() } else seekWithBar(deltaMs)
                }
                override fun showOsd() { osd.reveal() }
                override fun hideSeekFeedback() { osd.reveal() }
                override fun restart() {
                    itemControls?.previous?.invoke()
                }
                override fun next() { itemControls?.next?.invoke() }
                override fun previousTrack() = Unit
                override fun zap(delta: Int) = Unit
            },
        )
    }
    com.ambient.tv.ui.player.PublishPlayerPanelKeys(osdKeys)
    Box(Modifier.fillMaxSize().background(if (persistentVideoHost) Color.Transparent else Color.Black).onPreviewKeyEvent(osdKeys).focusRequester(com.ambient.tv.ui.player.rememberPlayerEngineFocus()).focusable()) {
        if (!persistentVideoHost) VlcVideoSurface(controller, Modifier.fillMaxSize(), LocalPlaybackMetadata.current?.sourceAspectRatioHint)
        PlayerBufferingSpinner(
            visible = waitingForPlaybackPicture(snapshot.wantsToPlay, snapshot.isPlaying),
            modifier = Modifier.align(Alignment.Center),
        )
        PlayerTouchLayer(
            onToggleControls = { if (!panelOpen) { if (!controls || osd.closing) osd.reveal() else osd.close() } },
            onTogglePlayback = { BackgroundPlaybackSession.userToggle() },
            onSeekBack = if (playback.isLive && liveDvrWindow == null) null else {{ seek(-BackgroundPlaybackSession.seekJumpMs(bigSeekSeconds * 1000L)) }},
            onSeekForward = if (playback.isLive && liveDvrWindow == null) null else {{ seek(BackgroundPlaybackSession.seekJumpMs(bigSeekSeconds * 1000L)) }},
            pinchZoom = if (controller.audioSession.audioOnly) null else PlayerPinchZoom(
                key = controller,
                enabled = !panelOpen,
                presentation = VideoPresentation(videoResizeMode(resize), videoAspectRatio(aspect), zoom, panX, panY),
                sourceAspectRatio = { controller.videoAspectRatio() },
                onChanged = {
                    resize = "fit"
                    aspect = "auto"
                    zoom = it.zoom
                    panX = it.panX; panY = it.panY
                    BackgroundPlaybackSession.setVideoPresentation(it)
                },
            ),
        )
        val ytVlcPlan = controller.audioSession.outputPlan()
        LaunchedEffect(controller, playback.uri, ytVlcPlan.needsMpv, ytVlcPlan.mode) {
            if (ytVlcPlan.needsMpv && BackgroundPlaybackSession.tryAudioRedirect(controller, playback.uri)) {
                onRenderer("mpv", snapshot.positionMs, false)
            }
        }
        PlaybackPerformanceNotice(vlcLoadHint(controller, snapshot))
        val showNerdOverlay = controller.audioSession.performanceHint
        val showFpsOverlay = controller.audioSession.showFpsOverlay
        PlaybackNerdStatsOverlay(
            audioConversion = controller.audioSession.activeLocalConversion?.let { "${stringResource(com.ambient.tv.R.string.audio_conversion_local)} · $it" },
            enabled = showNerdOverlay,
            model = rememberVlcNerdOverlayModel(
                snapshot = snapshot,
                enabled = showNerdOverlay,
                audioOutputMode = controller.audioSession.outputPlan().mode,
            ),
        )
        PlaybackFpsOverlay(
            enabled = showFpsOverlay,
            fps = snapshot.runtimeStats?.videoFps,
            // As in the library player: the FPS card names what SVP is doing.
            svpStatus = snapshot.svpStatus,
            svpTargetFps = snapshot.svpState?.takeIf { it.active }?.targetFps,
            refreshHz = rememberDisplayRefreshHz(),
            nerdStatsVisible = showNerdOverlay,
        )
        Box(Modifier.fillMaxSize().zIndex(if (panelOpen) PLAYER_SETTINGS_PANEL_Z_INDEX else 0f)) {
            YouTubeControls(
                controlsVisible = controls,
                playback, "VLC", displayedPositionState, snapshot.durationMs, snapshot.isPlaying,
                waitingForPlaybackPicture(snapshot.wantsToPlay, snapshot.isPlaying),
                com.ambient.tv.ui.player.shouldShowPlayerPaused(snapshot.wantsToPlay,
                    changingItem = changingItem,
                    ended = BackgroundPlaybackSession.snapshot.value.status.ended),
                rendererKey, bigSeekSeconds * 1000L, BackgroundPlaybackSession::userToggle, seekLatest, onBack,
                { key, global -> onRenderer(key, displayedPosition, global) },
                if (snapshot.hasVideo) listOfNotNull(
                    snapshot.runtimeStats?.let { stats ->
                        if (stats.videoWidth != null && stats.videoHeight != null) "${stats.videoWidth}×${stats.videoHeight}" else null
                    },
                    controller.sourceHdrStandard?.label,
                    formatNerdFps(snapshot.runtimeStats?.videoFps),
                    snapshot.runtimeStats?.videoCodec,
                    snapshot.runtimeStats?.audioCodec,
                ) else listOf(stringResource(R.string.player_audio_only)),
                YouTubePanelConfig(
                    hasVideo = snapshot.hasVideo,
                    scalingKey = resize,
                    aspectKey = aspect,
                    zoomFactor = zoom,
                    speed = speed,
                    onScalingChanged = { panX = 0f; panY = 0f; resize = it; controller.setVideoPresentation(resize, aspect.takeUnless { value -> value == "auto" }, zoom) },
                    onAspectChanged = { panX = 0f; panY = 0f; aspect = it; controller.setVideoPresentation(resize, it.takeUnless { value -> value == "auto" }, zoom) },
                    onZoomChanged = { panX = 0f; panY = 0f; zoom = it; controller.setVideoPresentation(resize, aspect.takeUnless { value -> value == "auto" }, zoom) },
                    onSpeedChanged = if (playback.isLive || controller.bitstreamPermitted) null else ({ value -> speed = value; controller.setSpeed(value) }),
                    // YouTube's own audio choices (language, codec, bitrate) whenever the formats name them;
                    // mpv's track list only knows the joined stream ("und · opus").
                    audioOptions = streams?.audioOptions?.takeIf { it.isNotEmpty() }
                        ?: audioTracks.map { it.first.toString() to youtubeTrackLabel(it.second, displayLocale) }.ifEmpty { listOf("auto" to stringResource(R.string.player_default_track)) },
                    selectedAudio = if (!streams?.audioOptions.isNullOrEmpty()) streams.selectedAudio else controller.currentAudioTrackId().toString(),
                    onAudioSelected = { key -> if (!streams?.audioOptions.isNullOrEmpty()) streams.onAudio(key) else key.toIntOrNull()?.let(controller::selectAudioTrack) },
                    qualityOptions = streams?.qualityOptions ?: videoTracks.takeIf { it.size > 1 }.orEmpty().map { it.first.toString() to it.second },
                    selectedQuality = streams?.selectedQuality ?: controller.currentVideoTrackId().toString(),
                    onQualitySelected = streams?.onQuality ?: { key -> key.toIntOrNull()?.let(controller::selectVideoTrack); Unit },
                    subtitleOptions = listOf("-1" to stringResource(R.string.player_subtitles_off)) + subtitleTracks.map { it.first.toString() to youtubeTrackLabel(it.second, displayLocale) },
                    selectedSubtitle = controller.currentSubtitleTrackId().toString(),
                    onSubtitleSelected = { controller.selectSubtitleTrack(it.toIntOrNull()?.takeIf { id -> id >= 0 }) },
                    sleepTimer = sleepTimer,
                    onSleepChanged = { sleepTimer = it },
                    infoLines = buildList {
                        add(stringResource(R.string.player_nerd_backend) to "VLC")
                        if (snapshot.hasVideo) {
                            val runtimeVideo = snapshot.runtimeStats
                            listOfNotNull(
                                runtimeVideo?.let { stats -> if (stats.videoWidth != null && stats.videoHeight != null) "${stats.videoWidth}×${stats.videoHeight}" else null },
                                formatNerdFps(runtimeVideo?.videoFps),
                                runtimeVideo?.videoCodec?.takeIf { it.isNotBlank() }?.uppercase(),
                            ).joinToString(" · ").takeIf { it.isNotBlank() }?.let { add(stringResource(R.string.player_video) to it) }
                            formatNerdBitrate(runtimeVideo?.videoBitrateBitsPerSecond)?.let { add(stringResource(R.string.player_nerd_video_bitrate) to it) }
                            add(stringResource(R.string.player_nerd_scaler_configured) to controller.currentScalingFilter())
                            add(stringResource(R.string.player_nerd_image_processing_configured) to if (controller.imageOptions.softwareProcessing) "Software / SDR" else "Hardware")
                            (context as? android.app.Activity)?.let(androidx.core.content.ContextCompat::getDisplayOrDefault)?.refreshRate?.takeIf { it > 0f }?.let { add(stringResource(R.string.player_nerd_display_refresh) to formatNerdHz(it.toDouble()).orEmpty()) }
                        }
                        controller.currentDeinterlace()?.let { add(stringResource(R.string.player_nerd_deinterlace_configured) to it) }
                        snapshot.runtimeStats?.let { stats ->
                            stats.decodedVideo?.let { add(stringResource(R.string.player_nerd_decoded_video_frames) to it.toString()) }
                            stats.displayedPictures?.let { add(stringResource(R.string.player_nerd_displayed_frames) to it.toString()) }
                            stats.lostPictures?.let { add(stringResource(R.string.player_nerd_lost_frames) to it.toString()) }
                            stats.demuxCorrupted?.takeIf { it > 0 }?.let { add(stringResource(R.string.player_nerd_corrupted_demux) to it.toString()) }
                            stats.demuxDiscontinuity?.takeIf { it > 0 }?.let { add(stringResource(R.string.player_nerd_demux_discontinuities) to it.toString()) }
                            formatNerdBytes(stats.readBytes)?.let { add(stringResource(R.string.player_nerd_input_read) to it) }
                            formatNerdBytes(stats.demuxReadBytes)?.let { add(stringResource(R.string.player_nerd_demux_read) to it) }
                        }
                        audioTracks.firstOrNull { it.first == controller.currentAudioTrackId() }?.second?.takeIf { it.isNotBlank() }?.let { add(stringResource(R.string.player_audio) to it) }
                        snapshot.runtimeStats?.let { stats ->
                            stats.decodedAudio?.let { add(stringResource(R.string.player_nerd_decoded_audio_buffers) to it.toString()) }
                            stats.playedAudioBuffers?.let { add(stringResource(R.string.player_nerd_played_audio_buffers) to it.toString()) }
                            stats.lostAudioBuffers?.takeIf { it > 0 }?.let { add(stringResource(R.string.player_nerd_lost_audio_buffers) to it.toString()) }
                        }
                    },
                    audioSession = controller.audioSession,
                    hasVideoExtras = videoTracks.size > 1,
                    videoExtras = {
                        if (videoTracks.size > 1) com.ambient.tv.ui.common.RightPanelSectionTitle(stringResource(R.string.settings_advanced_title))
                        if (videoTracks.size > 1) PlayerDropUpSelector(
                            stringResource(R.string.player_quality),
                            videoTracks.firstOrNull { it.first == controller.currentVideoTrackId() }?.second ?: stringResource(R.string.player_automatic),
                            videoTracks.map { it.first.toString() to it.second },
                            controller.currentVideoTrackId().toString(),
                            modifier = androidx.compose.ui.Modifier.describesSetting(stringResource(R.string.about_player_quality)),
                        ) { it.toIntOrNull()?.let(controller::selectVideoTrack) }
                    },
                ),
                panelNavigation = panelNavigation,
                onPlayFromStart = playFromStartLatest,
                liveDvrWindow = liveDvrWindow,
                onGoLive = jumpToLiveLatest,
                pendingSeek = { seekIsCurrent() && seekCoordinator.pendingTarget != null },
                canSeek = controller.canSeekNow(),
                svp = snapshot.svpState,
            )
        }
    }
}

@Composable
private fun YouTubeMpvPlayback(playback: YouTubePlayback, streams: YouTubeStreamPanel?, startPositionMs: Long, rendererKey: String, bigSeekSeconds: Int, preferences: AppPreferences, onBack: () -> Unit, onCompleted: () -> Unit, onRenderer: (String, Long, Boolean) -> Unit, onVideoFormatChanged: (Float, Int?, Int?) -> Unit, onLiveSourceError: () -> Boolean = { false }, refreshGeneration: Int = 0, onStreamHttpError: (Int) -> Boolean = { false }) {
    val context = LocalContext.current
    // Live: open the single HLS variant instead of the master (see resolveYouTubeLiveMpvUrl).
    // Only the first source of this video waits for that; a refreshed live URL opens directly,
    // so a recovery never tears the running controller down for a manifest round trip.
    val firstLiveUri = remember(playback.videoId) { playback.uri.takeIf { playback.isLive } }
    val firstLiveGeneration = remember(playback.videoId) { refreshGeneration }
    val resolveFirstLive = playback.isLive && com.ambient.tv.youtube.shouldResolveYouTubeLiveVariant(
        firstLiveUri, playback.uri, firstLiveGeneration, refreshGeneration,
    )
    var liveVariant by remember(playback.videoId) { mutableStateOf<String?>(null) }
    if (firstLiveUri != null && resolveFirstLive) LaunchedEffect(playback.videoId, firstLiveUri, firstLiveGeneration) {
        val started = System.nanoTime()
        liveVariant = com.ambient.tv.youtube.resolveYouTubeLiveMpvUrl(firstLiveUri, playback.headers, preferences.youtubeMaxVideoHeight)
            .also { chosen ->
                com.ambient.tv.ui.player.logPlaybackStartup("youtube-mpv", "hls_variant_ready", playback.startupStartedNs,
                    "stage_ms=${(System.nanoTime() - started) / 1_000_000} single_variant=${chosen != firstLiveUri}")
                if (chosen != firstLiveUri) com.ambient.tv.diagnostics.DiagnosticLog.info("playback", "YouTube live MPV: single HLS variant selected")
            }
    }
    val openUri = when {
        !resolveFirstLive -> playback.uri
        else -> liveVariant ?: run {
            Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
                PlayerBufferingSpinner(visible = true)
            }
            return
        }
    }
    val controller = rememberMpvPlaybackController(
        context, openUri, startPositionMs, playback.headers,
        audioPassthroughEnabled = preferences.mediaAudioPassthroughEnabled,
        videoOutputMode = preferences.mpvVideoOutputModeKey,
        networkCache = true,
        refreshToken = refreshGeneration,
        startupTraceNs = playback.startupStartedNs,
    )
    if (controller == null) { LaunchedEffect(Unit) { onRenderer("media3", startPositionMs, false) }; return }
    val persistentVideoHost = LocalPersistentPlaybackVideoHost.current
    var controls by com.ambient.tv.ui.player.rememberPlayerControlsVisible()
    val osd = com.ambient.tv.ui.player.rememberPlayerOsdController()
    val changingItem = com.ambient.tv.ui.player.LocalPlayerChangingItem.current
    val panelNavigation = rememberPlayerPanelNavigation(playback.videoId)
    val panelOpen = panelNavigation.panel != UnifiedPlayerPanel.NONE
    val snapshot = rememberMpvPlaybackSnapshot(controller, controller.audioSession.performanceHint || controller.audioSession.showFpsOverlay)
    var playbackStarted by remember(controller) { mutableStateOf(false) }
    LaunchedEffect(controller, snapshot.isPlaying, playback.startupStartedNs) {
        // An existing background controller is not a new native startup. Never attach
        // its playing state to the trace of a later selection or a retained item.
        if (snapshot.isPlaying && !playbackStarted && controller.startupTraceNs == playback.startupStartedNs) {
            playbackStarted = true
            com.ambient.tv.ui.player.logPlaybackStartup("youtube-mpv", "playing_observed", controller.startupTraceNs)
        }
    }
    // The optional DVR-window probe must not compete with the player's first CDN request.
    // Wait for playback readiness, and run at most once for this controller's selected URL.
    LaunchedEffect(controller, openUri, playbackStarted) {
        if (playback.isLive && playbackStarted && com.ambient.tv.diagnostics.DiagnosticLog.verbose &&
            BackgroundPlaybackSession.owns(controller)) {
            com.ambient.tv.youtube.logYouTubeLiveWindow(openUri, playback.headers)
        }
    }
    // mpv reports no duration for many live HLS playlists although it can seek inside them.
    // The played clock is then the known right edge: everything behind it stays reachable.
    val liveDvrWindow = youtubeLiveDvrWindow(playback.isLive, controller.canSeekNow(),
        snapshot.durationMs.takeIf { it > 0L } ?: snapshot.positionMs)
    // A failure the MPV controller could not recover from itself: continue in Media3 at the
    // same position instead of leaving a black picture (YouTube always plays there).
    WatchRejectedNativeYouTubeStream(controller, playback, onStreamHttpError)
    val outputStuck = com.ambient.tv.ui.player.rememberOutputStuck()
    LaunchedEffect(controller.errorMessage, outputStuck) {
        val message = controller.errorMessage ?: return@LaunchedEffect
        if (!BackgroundPlaybackSession.owns(controller)) return@LaunchedEffect
        if (message == context.getString(R.string.audio_output_release_failed) &&
            controller.previousReleasePending && !outputStuck) return@LaunchedEffect
        if (playback.isLive && onLiveSourceError()) return@LaunchedEffect
        val httpStatus = youtubeRejectedStreamHttpStatus(message)
            ?: com.ambient.tv.youtube.YouTubeStreamRelay.takeTerminalHttpError(playback.videoId, playback.accountStateVersion, playback.sourceEpoch)
        if (httpStatus != null) {
            if (onStreamHttpError(httpStatus)) return@LaunchedEffect
            BackgroundPlaybackSession.stop()
            com.ambient.tv.notifications.notifyStreamHttpError("youtube", playback.title, httpStatus)
            return@LaunchedEffect
        }
        if (com.ambient.tv.ui.player.PlayerOutputRecovery.outputStuck) {
            // Every engine is refused until the app restarts; do not hop to Media3.
            com.ambient.tv.diagnostics.DiagnosticLog.warn("playback", "YouTube MPV failed with a stuck native output: $message")
            com.ambient.tv.notifications.AppNotifications.post(com.ambient.tv.notifications.AppNotice(
                "playback:output-stuck", R.string.player_output_stuck,
                kind = com.ambient.tv.notifications.NoticeKind.PLAYBACK,
            ))
            com.ambient.tv.ui.player.PlayerOutputRecovery.restartSoon(context)
            BackgroundPlaybackSession.stop()
            return@LaunchedEffect
        }
        com.ambient.tv.diagnostics.DiagnosticLog.warn("playback", "YouTube MPV failed; trying Media3: $message")
        com.ambient.tv.notifications.AppNotifications.post(com.ambient.tv.notifications.AppNotice(
            "playback:backend-switch", R.string.notice_switched_to_media3, subject = "MPV",
            kind = com.ambient.tv.notifications.NoticeKind.PLAYBACK, interruptPlayback = false,
        ))
        onRenderer("media3", snapshot.positionMs.takeIf { it > 0L } ?: startPositionMs, false)
    }
    LaunchedEffect(controller, snapshot.videoSize, snapshot.containerFps) {
        val dimensions = com.ambient.tv.ui.player.DisplayRefreshRateMatcher.parseVideoDimensions(snapshot.videoSize)
        val fps = snapshot.containerFps?.toFloat() ?: 0f
        if (fps > 0f || dimensions != null) onVideoFormatChanged(fps, dimensions?.first, dimensions?.second)
    }
    com.ambient.tv.ui.player.MpvRenderOverloadDialog(controller, panelNavigation)
    val seekCoordinator = remember(controller) { PlaybackSeekCoordinator(holdSeekTargetUntilReached = !playback.isLive) }
    val seekIsCurrent = rememberYouTubeSeekOwner(controller, playback.videoId)
    SyncYouTubeSessionSeek(seekCoordinator, playback, seekCoordinator)
    val resume = rememberYouTubePlaybackResume(playback.videoId, startPositionMs,
        BackgroundPlaybackSession.externalSeekVersion)
    var seekCommitVersion by remember(controller) { mutableIntStateOf(0) }
    val displayedPositionState = remember(controller) { mutableLongStateOf(startPositionMs.coerceAtLeast(0L)) }
    var displayedPosition by displayedPositionState
    var resize by remember(controller, playback.videoId) { mutableStateOf(BackgroundPlaybackSession.videoPresentation.value.resizeKey()) }
    var aspect by remember(controller, playback.videoId) { mutableStateOf(BackgroundPlaybackSession.videoPresentation.value.aspectKey()) }
    var zoom by remember(controller, playback.videoId) { mutableFloatStateOf(BackgroundPlaybackSession.videoPresentation.value.zoom) }
    var panX by remember(controller, playback.videoId) { mutableFloatStateOf(BackgroundPlaybackSession.videoPresentation.value.panX) }
    var panY by remember(controller, playback.videoId) { mutableFloatStateOf(BackgroundPlaybackSession.videoPresentation.value.panY) }
    var speed by remember { mutableFloatStateOf(1f) }
    LaunchedEffect(controller.bitstreamPermitted) { if (controller.bitstreamPermitted) speed = 1f }
    var sleepTimer by rememberPlaybackSleepTimer(controller)
    val videoTracks = controller.videoTracks()
    val audioTracks = controller.audioTracks()
    val subtitleTracks = controller.subtitleTracks()
    val displayLocale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0] ?: java.util.Locale.ROOT
    val enginePositionMs by rememberUpdatedState(snapshot.positionMs)
    LaunchedEffect(controller) {
        while (true) {
            displayedPosition = seekCoordinator.displayedPositionLogged(enginePositionMs)
            delay(250)
        }
    }
    LaunchedEffect(controller) {
        repeat(24) { attempt ->
            if (attempt > 0) delay(250)
            val currentAudio = controller.audioTracks()
            if (currentAudio.isEmpty()) return@repeat
            val audio = currentAudio.firstOrNull { isYouTubeOriginalAudioTrack(it.language, it.title) }
            if (audio != null && !audio.selected) controller.selectAudio(audio.id)
            return@LaunchedEffect
        }
    }
    LaunchedEffect(controller.ended) { if (!playback.isLive && controller.ended) onCompleted() }
    val sponsorSkipEnabled = LocalPlaybackMetadata.current?.sponsorSkipEnabled == true
    fun commitSeek(targetMs: Long) {
        if (!seekIsCurrent()) return logDroppedYouTubeSeek("commit", "target=$targetMs")
        val edge = liveDvrWindow
        // mpv's live timeline ends at the current window edge, not the end of the video.
        val decoderTarget = if (playback.isLive && edge?.targetsLiveEdge(targetMs) == true)
            (edge.livePositionMs - 1_000L).coerceAtLeast(0L) else targetMs
        com.ambient.tv.diagnostics.DiagnosticLog.info("seek",
            "youtube mpv commit target=$decoderTarget shown=$displayedPosition engine=${snapshot.positionMs} duration=${snapshot.durationMs} seekable=${controller.canSeekNow()}")
        controller.seekTo(decoderTarget)
    }
    fun seek(delta: Long) {
        if (!seekIsCurrent()) return logDroppedYouTubeSeek("request", "delta=$delta")
        if (playback.isLive && liveDvrWindow == null) return
        BackgroundPlaybackSession.userSeek()
        osd.interact()
        resume.userSeek()
        val window = liveDvrWindow
        val limit = if (playback.isLive) window?.windowEndMs ?: return
            else snapshot.durationMs.takeIf { it > 0L } ?: playback.durationMs
        val initial = seekCoordinator.requestRelative(delta, displayedPosition, limit)
        // Chapter navigation may know a slightly shorter (rounded/session) duration than the
        // decoder; a forward step that stops just short of EOF still means "finish the video".
        val requested = (window?.clampDecoderPositionMs(initial) ?: initial).let {
            if (playback.isLive) it else com.ambient.tv.ui.player.snapForwardSeekToPlaybackEnd(it, limit, delta > 0L)
        }
        val landing = if (!playback.isLive && com.ambient.tv.ui.player.isPlaybackEndSeek(requested, limit)) requested
            else adjustedYouTubeSeekTarget(requested, playback, limit, preferences, sponsorSkipEnabled, delta < 0L)
        displayedPosition = if (landing != initial) seekCoordinator.requestAbsolute(landing) else initial
        // Live DVR edge != VOD EOF: preserve #307's terminal VOD handling without
        // forcing completion when a running live broadcast reaches its current edge.
        val terminalVodSeek = !playback.isLive &&
            com.ambient.tv.ui.player.isPlaybackEndSeek(requested, limit)
        val immediateSeek = terminalVodSeek || window?.targetsLiveEdge(requested) == true ||
            window?.targetsWindowStart(requested) == true
        seekCoordinator.consumeCommit(force = immediateSeek)?.let(::commitSeek)
        seekCommitVersion++
        // Finish at once instead of waiting for the decoder tail (userSeek() above took an
        // earlier request back).
        if (terminalVodSeek) BackgroundPlaybackSession.markUserEndSeek()
        if (terminalVodSeek) {
            val session = BackgroundPlaybackSession.snapshot.value
            if (com.ambient.tv.ui.player.shouldPlayThroughPlaybackEnd(
                    requested, limit, session.wantsToPlay, session.status.ended
                )) BackgroundPlaybackSession.play()
        }
    }
    fun playFromStart() {
        if (!seekIsCurrent() || playback.isLive) return
        BackgroundPlaybackSession.userSeek()
        resume.userSeek()
        displayedPosition = seekCoordinator.requestAbsolute(0L)
        seekCoordinator.consumeCommit(force = true)?.let(::commitSeek)
        seekCommitVersion++
        BackgroundPlaybackSession.userPlay()
    }
    fun seekInMode(delta: Long) {
        if (playback.isLive && liveDvrWindow == null) osd.reveal() else {
            seek(delta)
            osd.showSeekFeedback()
        }
    }
    fun jumpToLive() {
        val window = liveDvrWindow ?: return
        seek((window.windowEndMs - (seekCoordinator.pendingTarget ?: displayedPosition)).coerceAtLeast(0L))
    }
    // Children and the debounce get callbacks that always run this composition's functions: a
    // reference to a local function (::commitSeek) stayed on the first composition's copy, so after
    // Next Up every debounced seek still checked the previous video's player and was dropped.
    YouTubeSeekCommit(seekCommitVersion, seekCoordinator,
        com.ambient.tv.ui.player.rememberLatestCallback(@DontMemoize { target: Long -> commitSeek(target) }))
    val seekLatest = com.ambient.tv.ui.player.rememberLatestCallback(@DontMemoize { delta: Long -> seek(delta) })
    val playFromStartLatest = com.ambient.tv.ui.player.rememberLatestAction(@DontMemoize { playFromStart() })
    val jumpToLiveLatest = com.ambient.tv.ui.player.rememberLatestAction(@DontMemoize { jumpToLive() })
    LaunchedEffect(controller, resume, playback.resumeMs, playback.resumeResolved) {
        if (!seekIsCurrent()) return@LaunchedEffect
        val target = resume.resolve(playback.isLive, playback.resumeMs, playback.resumeResolved,
            BackgroundPlaybackSession.externalSeekVersion) ?: return@LaunchedEffect
        displayedPosition = seekCoordinator.requestAbsolute(target)
        seekCoordinator.consumeCommit()?.let(controller::seekTo)
    }
    com.ambient.tv.ui.player.PlayerControlsAutoHide(
        controls, snapshot.isPlaying, panelOpen, changingItem,
    ) { controls = it }
    // Live streams and on-demand videos follow the Back setting on every device.
    val handheldUi = com.ambient.tv.ui.mobile.LocalHandheldUi.current
    val backMinimizes = com.ambient.tv.ui.player.rememberBackMinimizesPlayback()
    // Gate on !panelOpen so panel BackHandler is not order-fragile.
    BackHandler(enabled = !panelOpen) {
        if (controls && !handheldUi) controls = false
        else if (playbackStarted && controller.errorMessage == null && com.ambient.tv.ui.player.backLeavesPlaybackRunning(false, handheldUi, backMinimizes())) onBack()
        else BackgroundPlaybackSession.stop()
    }
    // One remote handling for the engine and, while the focus is in the OSD or panel above it, the host.
    val chapterNavigation = com.ambient.tv.ui.player.LocalPlaybackNavigation.current
    val itemControls = LocalPlaybackItemControls.current
    val osdKeys: (androidx.compose.ui.input.key.KeyEvent) -> Boolean = osdKeys@{ e ->
        if (!seekIsCurrent()) return@osdKeys false
        // Shared remote handling (PlayerOsdKeys); only the actions below are MPV's own.
        val seekRelative: (Long) -> Unit = { seek(it) }
        val seekWithBar: (Long) -> Unit = { seekInMode(it) }
        handlePlayerOsdKey(
            e.key, e.type == KeyEventType.KeyDown,
            OsdKeyState(OsdContent.VIDEO, controls && !osd.seekFeedback && !osd.closing, panelOpen, osd.seekFeedback, closing = osd.closing, seekBarFocused = osd.seekBarFocused),
            progressiveOsdSeekSteps(BackgroundPlaybackSession.seekJumpMs(bigSeekSeconds * 1000L),
                seekCoordinator.pendingTarget ?: displayedPosition,
                if (playback.isLive) liveDvrWindow?.windowEndMs ?: 0L else snapshot.durationMs.takeIf { it > 0L } ?: playback.durationMs, osd),
            object : OsdKeyTarget {
                override fun chapterSeekDelta(direction: Int): Long? {
                    val base = seekCoordinator.pendingTarget ?: displayedPosition
                    return chapterNavigation?.chapterStep(base, direction, seekCoordinator.chapterPositionMs(base))
                }
                override fun isPlaying() = snapshot.isPlaying
                override fun togglePlayback() { BackgroundPlaybackSession.userToggle() }
                override fun play() { BackgroundPlaybackSession.userPlay() }
                override fun pause() { BackgroundPlaybackSession.userPause() }
                override fun stop() { BackgroundPlaybackSession.stop() }
                override fun seek(deltaMs: Long, revealOsd: Boolean) {
                    if (revealOsd) { seekRelative(deltaMs); osd.reveal() } else seekWithBar(deltaMs)
                }
                override fun showOsd() { osd.reveal() }
                override fun hideSeekFeedback() { osd.reveal() }
                override fun restart() {
                    itemControls?.previous?.invoke()
                }
                override fun next() { itemControls?.next?.invoke() }
                override fun previousTrack() = Unit
                override fun zap(delta: Int) = Unit
            },
        )
    }
    com.ambient.tv.ui.player.PublishPlayerPanelKeys(osdKeys)
    Box(Modifier.fillMaxSize().background(if (persistentVideoHost) Color.Transparent else Color.Black).onPreviewKeyEvent(osdKeys).focusRequester(com.ambient.tv.ui.player.rememberPlayerEngineFocus()).focusable()) {
        if (!persistentVideoHost) MpvVideoSurface(controller, Modifier.fillMaxSize(), LocalPlaybackMetadata.current?.sourceAspectRatioHint)
        PlayerBufferingSpinner(
            visible = waitingForPlaybackPicture(snapshot.wantsToPlay, snapshot.isPlaying),
            modifier = Modifier.align(Alignment.Center),
        )
        PlayerTouchLayer(
            onToggleControls = { if (!panelOpen) { if (!controls || osd.closing) osd.reveal() else osd.close() } },
            onTogglePlayback = { BackgroundPlaybackSession.userToggle() },
            onSeekBack = if (playback.isLive && liveDvrWindow == null) null else {{ seek(-BackgroundPlaybackSession.seekJumpMs(bigSeekSeconds * 1000L)) }},
            onSeekForward = if (playback.isLive && liveDvrWindow == null) null else {{ seek(BackgroundPlaybackSession.seekJumpMs(bigSeekSeconds * 1000L)) }},
            pinchZoom = if (controller.audioOnly) null else PlayerPinchZoom(
                key = controller,
                enabled = !panelOpen,
                presentation = VideoPresentation(videoResizeMode(resize), videoAspectRatio(aspect), zoom, panX, panY),
                sourceAspectRatio = { controller.videoAspectRatio() },
                onChanged = {
                    resize = "fit"
                    aspect = "auto"
                    zoom = it.zoom
                    panX = it.panX; panY = it.panY
                    BackgroundPlaybackSession.setVideoPresentation(it)
                },
            ),
        )
        PlaybackPerformanceNotice(mpvLoadHint(controller, snapshot))
        val showNerdOverlay = controller.audioSession.performanceHint
        val showFpsOverlay = controller.audioSession.showFpsOverlay
        val displayRefreshHz = rememberDisplayRefreshHz()
        PlaybackNerdStatsOverlay(
            audioConversion = controller.audioSession.activeLocalConversion?.let { "${stringResource(com.ambient.tv.R.string.audio_conversion_local)} · $it" },
            enabled = showNerdOverlay,
            model = rememberMpvNerdOverlayModel(
                snapshot = snapshot,
                enabled = showNerdOverlay,
                audioOutputMode = controller.audioSession.outputPlan().mode,
            ),
        )
        PlaybackFpsOverlay(
            enabled = showFpsOverlay,
            fps = playbackOverlayFps(snapshot.fps, snapshot.containerFps),
            // As in the library player: the FPS card names what SVP is doing.
            svpStatus = snapshot.svpStatus,
            svpTargetFps = snapshot.svpState?.takeIf { it.active }?.targetFps,
            sourceFps = snapshot.containerFps,
            refreshHz = snapshot.displayFps ?: displayRefreshHz,
            nerdStatsVisible = showNerdOverlay,
        )
        Box(Modifier.fillMaxSize().zIndex(if (panelOpen) PLAYER_SETTINGS_PANEL_Z_INDEX else 0f)) {
            YouTubeControls(
                controlsVisible = controls,
                playback, "MPV", displayedPositionState, snapshot.durationMs, snapshot.isPlaying,
                waitingForPlaybackPicture(snapshot.wantsToPlay, snapshot.isPlaying),
                com.ambient.tv.ui.player.shouldShowPlayerPaused(snapshot.wantsToPlay,
                    changingItem = changingItem,
                    ended = BackgroundPlaybackSession.snapshot.value.status.ended),
                rendererKey, bigSeekSeconds * 1000L, BackgroundPlaybackSession::userToggle, seekLatest, onBack,
                { key, global -> onRenderer(key, displayedPosition, global) },
                listOfNotNull(snapshot.videoSize, controller.sourceHdrStandard?.label, snapshot.videoCodec, snapshot.audioCodec, snapshot.decoder),
                YouTubePanelConfig(
                    hasVideo = com.ambient.tv.ui.player.mpvPanelHasVideo(snapshot.videoCodec, controller.audioOnly || snapshot.confirmedAudioOnly),
                    scalingKey = resize,
                    aspectKey = aspect,
                    zoomFactor = zoom,
                    speed = speed,
                    onScalingChanged = { panX = 0f; panY = 0f; resize = it; controller.setVideoPresentation(resize, aspect.takeUnless { value -> value == "auto" }, zoom) },
                    onAspectChanged = { panX = 0f; panY = 0f; aspect = it; controller.setVideoPresentation(resize, it.takeUnless { value -> value == "auto" }, zoom) },
                    onZoomChanged = { panX = 0f; panY = 0f; zoom = it; controller.setVideoPresentation(resize, aspect.takeUnless { value -> value == "auto" }, zoom) },
                    onSpeedChanged = if (playback.isLive || controller.bitstreamPermitted) null else ({ value -> speed = value; controller.setSpeed(value) }),
                    audioOptions = streams?.audioOptions?.takeIf { it.isNotEmpty() }
                        ?: audioTracks.map { it.id.toString() to youtubeTrackLabel(it.label, displayLocale) }.ifEmpty { listOf("auto" to stringResource(R.string.player_default_track)) },
                    selectedAudio = if (!streams?.audioOptions.isNullOrEmpty()) streams.selectedAudio else audioTracks.firstOrNull { it.selected }?.id?.toString() ?: "auto",
                    onAudioSelected = { key -> if (!streams?.audioOptions.isNullOrEmpty()) streams.onAudio(key) else controller.selectAudio(key.toIntOrNull()) },
                    qualityOptions = streams?.qualityOptions ?: if (videoTracks.size > 1) listOf("auto" to stringResource(R.string.player_automatic)) + videoTracks.map { it.id.toString() to it.label } else emptyList(),
                    selectedQuality = streams?.selectedQuality ?: videoTracks.firstOrNull { it.selected }?.id?.toString() ?: "auto",
                    onQualitySelected = streams?.onQuality ?: { key -> controller.selectVideo(key.toIntOrNull()) },
                    subtitleOptions = listOf("off" to stringResource(R.string.player_subtitles_off)) + subtitleTracks.map { it.id.toString() to youtubeTrackLabel(it.label, displayLocale) },
                    selectedSubtitle = subtitleTracks.firstOrNull { it.selected }?.id?.toString() ?: "off",
                    onSubtitleSelected = { controller.selectSubtitle(it.toIntOrNull()) },
                    sleepTimer = sleepTimer,
                    onSleepChanged = { sleepTimer = it },
                    infoLines = buildList {
                        add(stringResource(R.string.player_nerd_backend) to "MPV")
                        snapshot.videoOutput?.let { add(stringResource(R.string.player_nerd_vo) to it) }
                        snapshot.audioOutputDriver?.let { add(stringResource(R.string.player_nerd_ao) to it) }
                        snapshot.audioOutputFormat?.let { add(stringResource(R.string.player_nerd_audio_output_format) to it) }
                        listOfNotNull(snapshot.videoSize, formatNerdFps(snapshot.fps), snapshot.videoCodec?.uppercase()).joinToString(" · ").takeIf { it.isNotBlank() }?.let { add(stringResource(R.string.player_video) to it) }
                        snapshot.decoder?.let { add(stringResource(R.string.player_nerd_hardware_decode) to it) }
                        snapshot.pixelFormat?.let { add(stringResource(R.string.player_nerd_pixel_format) to it) }
                        snapshot.outputPixelFormat?.takeIf { it != snapshot.pixelFormat }?.let { add(stringResource(R.string.player_nerd_output_pixel_format) to it) }
                        formatNerdBitrate(snapshot.videoBitrateBitsPerSecond)?.let { add(stringResource(R.string.player_nerd_video_bitrate) to it) }
                        formatNerdHz(snapshot.displayFps)?.let { add(stringResource(R.string.player_nerd_display_refresh) to it) }
                        snapshot.frameDropCount?.let { add(stringResource(R.string.player_nerd_dropped_frames) to it.toString()) }
                        snapshot.decoderFrameDropCount?.takeIf { it > 0 }?.let { add(stringResource(R.string.player_nerd_decoder_drops) to it.toString()) }
                        formatNerdSeconds(snapshot.avSyncSeconds)?.let { add(stringResource(R.string.player_nerd_av_sync) to it) }
                        formatNerdSeconds(snapshot.cacheDurationSeconds)?.let { add(stringResource(R.string.player_nerd_buffer_health) to it) }
                        formatNerdByteRate(snapshot.cacheSpeedBytesPerSecond)?.let { add(stringResource(R.string.player_nerd_cache_speed) to it) }
                        if (controller.supportsGpuFilters) {
                            formatMpvUpscalerForStats(controller.imageOptions.scaler, snapshot.activeScaler, snapshot.activeShaderPreset, snapshot.activeUpscaling, sparsam = snapshot.sparsam)?.let { add(stringResource(R.string.player_nerd_upscaler) to it) }
                            formatMpvScalerStat(snapshot.activeChromaScaler, controller.imageOptions.chromaScaler, snapshot.sparsam)?.let { add(stringResource(R.string.player_nerd_chroma_scaler) to it) }
                            formatMpvScalerStat(snapshot.activeDownscaler, controller.imageOptions.downscaler, snapshot.sparsam)?.let { add(stringResource(R.string.player_nerd_downscaler) to it) }
                            formatMpvDebandStat(controller.imageOptions.deband, snapshot.sparsam, "Enabled")?.let { add(stringResource(R.string.player_nerd_deband_configured) to it) }
                            if (snapshot.sparsam) add(stringResource(R.string.player_nerd_sparsam) to stringResource(R.string.settings_performance_low))
                        }
                        if (snapshot.processingSampled) add(
                            stringResource(R.string.player_nerd_video_filters) to
                                com.ambient.tv.ui.player.summarizeMpvVideoFilters(
                                    snapshot.activeVideoFilters, snapshot.activeImageShaders, snapshot.activeBuiltinSharpen,
                                )
                        )
                        controller.loadedImageShaders().takeIf { it.isNotEmpty() }?.let { add("Shaders (loaded; conditional)" to it.joinToString()) }
                        snapshot.audioCodec?.takeIf { it.isNotBlank() }?.let { add(stringResource(R.string.player_audio) to it.uppercase()) }
                        formatNerdBitrate(snapshot.audioBitrateBitsPerSecond)?.let { add(stringResource(R.string.player_nerd_audio_bitrate) to it) }
                    },
                    audioSession = controller.audioSession,
                    hasVideoExtras = videoTracks.size > 1,
                    videoExtras = {
                        if (videoTracks.size > 1) com.ambient.tv.ui.common.RightPanelSectionTitle(stringResource(R.string.settings_advanced_title))
                        if (videoTracks.size > 1) PlayerDropUpSelector(
                            stringResource(R.string.player_quality),
                            videoTracks.firstOrNull { it.selected }?.label ?: stringResource(R.string.player_automatic),
                            listOf("auto" to stringResource(R.string.player_automatic)) + videoTracks.map { it.id.toString() to it.label },
                            videoTracks.firstOrNull { it.selected }?.id?.toString() ?: "auto",
                            modifier = androidx.compose.ui.Modifier.describesSetting(stringResource(R.string.about_player_quality)),
                        ) { controller.selectVideo(it.toIntOrNull()) }
                    },
                ),
                panelNavigation = panelNavigation,
                onPlayFromStart = playFromStartLatest,
                liveDvrWindow = liveDvrWindow,
                onGoLive = jumpToLiveLatest,
                pendingSeek = { seekIsCurrent() && seekCoordinator.pendingTarget != null },
                canSeek = controller.canSeekNow(),
                svp = snapshot.svpState,
            )
        }
    }
}

/** Timeline consumers use window-relative time; actions retain decoder time. */
internal fun youtubeOsdDisplayPosition(position: Long, isLive: Boolean, window: YouTubeLiveDvrWindow?): Long =
    if (isLive) window?.displayPositionMs(position) ?: 0L else position

internal data class YouTubeOsdSeekButtons(val back: Boolean, val forward: Boolean, val goLive: Boolean)

internal fun youtubeOsdSeekButtons(
    position: Long,
    isLive: Boolean,
    window: YouTubeLiveDvrWindow?,
    duration: Long,
    canSeek: Boolean,
): YouTubeOsdSeekButtons {
    val seekable = (!isLive || window != null) && canSeek
    val shown = youtubeOsdDisplayPosition(position, isLive, window)
    return YouTubeOsdSeekButtons(
        back = seekable && shown > 0L,
        forward = seekable && duration > 0L && shown < duration,
        goLive = window?.canJumpToLive(position) == true,
    )
}

/** Relative publication labels no longer depend on a 250 ms transport tick. */
@Composable
private fun rememberYouTubeOsdPublication(playback: YouTubePlayback): String? {
    if (playback.isLive) return null
    val epoch = playback.publishedAtMs ?: return com.ambient.tv.youtube.youtubePublicationText(playback.publishedDate)
    return com.ambient.tv.ui.player.rememberPlayerPublicationLabel(epoch)
}

/** The YouTube OSD (Media3, VLC and MPV alike), drawn by PersistentPlayerOverlays above the engine. */
internal data class YouTubeOsdModel(
    val playback: YouTubePlayback,
    val backend: String,
    val position: Long,
    val duration: Long,
    val playing: Boolean,
    val loading: Boolean,
    val paused: Boolean = false,
    val seekJumpMs: Long,
    val onToggle: () -> Unit,
    val onSeek: (Long) -> Unit,
    val onBack: () -> Unit,
    val info: List<String>,
    /** Active SVP interpolation (MPV/VLC); Media3 has none. */
    val svp: com.ambient.tv.ui.player.backend.SvpState? = null,
    /** "Passthrough", "→ PCM", "E-AC3 5.1 → PCM 5.1"; null for plain AAC/Opus decode. */
    val audioBadge: String? = null,
    val channel: YouTubeChannelOsd? = null,
    val itemControls: PlaybackItemControls? = null,
    val liveDvrWindow: YouTubeLiveDvrWindow? = null,
    val onGoLive: (() -> Unit)? = null,
    val pendingSeek: () -> Boolean = { false },
    val onPlayFromStart: (() -> Unit)? = null,
    val hasVideo: Boolean = true,
    val canSeek: Boolean = true,
    /** The existing renderer-owned seek clock; legacy fixtures may supply a fixed position. */
    val positionState: State<Long>? = null,
) : com.ambient.tv.ui.player.PlayerOsdSpec {
    override fun hasPendingSeek(): Boolean = pendingSeek()

    @Composable
    override fun Content(visible: Boolean, panel: UnifiedPlayerPanel) {
        val seekFocusRequester = com.ambient.tv.ui.player.rememberPlayerSeekFocus()
        val osd = com.ambient.tv.ui.player.rememberPlayerOsdController()
        val playFocusRequester = com.ambient.tv.ui.player.rememberPlayerPlayFocus()
        val navigation = LocalPlayerPanelNavigation.current
        val seekable = !playback.isLive || liveDvrWindow != null
        val timelineKey = "youtube:${playback.videoId}"
        val seekDurationMs = rememberPlayerTimelineDuration(
            sourceIdentity = timelineKey,
            durationMs = if (playback.isLive) liveDvrWindow?.durationMs ?: 0L
                else duration,
            retainDuration = !playback.isLive,
            fallbackDurationMs = if (playback.isLive) 0L else playback.durationMs,
        )
        val seekButtons = remember(positionState, position, playback.isLive, liveDvrWindow, seekDurationMs, canSeek) {
            derivedStateOf(structuralEqualityPolicy()) {
                youtubeOsdSeekButtons(positionState?.value ?: position, playback.isLive, liveDvrWindow, seekDurationMs, canSeek)
            }
        }
        // Shared visibility hides controls while panels own the screen and Back.
        PlayerOverlayVisibility(visible = visible) {
            ReferencePlayerOverlayBackground()
            ReferencePlayerClock(
                liveLabel = if (playback.isLive) stringResource(R.string.youtube_live_badge) else null,
                modifier = Modifier.align(Alignment.TopEnd).padding(top = 34.dp, end = deviceDp(48.dp, 16.dp)),
            )
            ReferencePlayerBottomContent(onTogglePlayback = onToggle) {
                val publication = rememberYouTubeOsdPublication(playback)
                ReferencePlayerHeader(
                    title = playback.title,
                    artworkUrl = youtubePanelThumbnailUrls(playback.videoId).firstOrNull(),
                    artworkFallbackUrls = (listOfNotNull(playback.backgroundUrl, playback.imageUrl) + youtubePanelThumbnailUrls(playback.videoId).drop(1)).distinct(),
                    subtitle = playback.author,
                    // Keep publication metadata below the title, also while the channel
                    // name is still missing. System and renderer belong to diagnostics.
                    subtitleTrailingText = publication,
                    showPaused = playback.isLive && paused && liveDvrWindow == null,
                )
                PlayerTimelineSlot {
                    if (seekable) {
                        TvPlayerSeekBar(
                            positionMs = youtubeOsdDisplayPosition(positionState?.value ?: position, playback.isLive, liveDvrWindow).coerceIn(0L, seekDurationMs),
                            durationMs = seekDurationMs,
                            timelineKey = timelineKey,
                            paused = paused,
                            onSeekBy = onSeek,
                            onInteraction = osd::interact,
                            onTogglePlayback = onToggle,
                            onPlay = { if (!playing) onToggle() },
                            showEndTime = !playback.isLive,
                            modifier = Modifier.focusRequester(seekFocusRequester),
                        )
                    } else {
                        // Non-DVR live streams retain their passive LIVE indicator.
                        com.ambient.tv.ui.player.PlayerOsdProgressTrack(
                            progress = 1f,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
                PlayerTechBadgeRow {
                    MetaBadge(com.ambient.tv.ui.common.systemName(com.ambient.tv.ui.common.MediaSystem.YOUTUBE), emphasized = true)
                    MetaBadge(backend)
                    com.ambient.tv.ui.player.PlayerStreamBadges(info, svp, hasVideo = hasVideo)
                    audioBadge?.let { MetaBadge(it) }
                }
                PlayerControlBar(
                    player = com.ambient.tv.ui.player.OsdPlayer.YOUTUBE,
                    leftContent = {
                        val buttons = seekButtons.value
                        val canSeekBack = buttons.back
                        val canSeekForward = buttons.forward
                        itemControls?.let { actions ->
                            PlayerIconButton(Icons.Filled.SkipPrevious,
                                stringResource(R.string.player_previous_item),
                                { actions.previous?.invoke() }, enabled = actions.hasPreviousItem && actions.previous != null,
                                osd = com.ambient.tv.ui.player.OsdButton.NEXT)
                        }
                        val seekJumpSeconds = (BackgroundPlaybackSession.seekJumpMs(seekJumpMs) / 1000L).toInt().coerceAtLeast(1)
                        if (seekable) PlayerIconButton(Icons.Filled.FastRewind, stringResource(R.string.player_seek_back, seekJumpSeconds), { if (canSeekBack) onSeek(-BackgroundPlaybackSession.seekJumpMs(seekJumpMs)) }, enabled = canSeekBack, osd = com.ambient.tv.ui.player.OsdButton.SEEK)
                        PlayerIconButton(
                            if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            stringResource(if (playing) R.string.player_pause else R.string.player_play),
                            onToggle,
                            modifier = Modifier.focusRequester(playFocusRequester),
                            primary = true,
                            loading = loading,
                        )
                        if (!playback.isLive && hasVideo) onPlayFromStart?.let { restart ->
                            com.ambient.tv.ui.common.PlayerPlayFromStartButton(restart, enabled = canSeekBack)
                        }
                        PlayerIconButton(Icons.Filled.Stop, stringResource(R.string.player_stop), BackgroundPlaybackSession::stop, osd = com.ambient.tv.ui.player.OsdButton.STOP)
                        if (seekable) PlayerIconButton(Icons.Filled.FastForward, stringResource(R.string.player_seek_forward, seekJumpSeconds), { if (canSeekForward) onSeek(BackgroundPlaybackSession.seekJumpMs(seekJumpMs)) }, enabled = canSeekForward, osd = com.ambient.tv.ui.player.OsdButton.SEEK)
                        if (liveDvrWindow != null && onGoLive != null) {
                            // Keep the button mounted while at the live edge so TV focus does not jump.
                            PlayerIconButton(Icons.Filled.LiveTv, stringResource(R.string.timeshift_go_live),
                                onGoLive, enabled = buttons.goLive,
                                osd = com.ambient.tv.ui.player.OsdButton.GO_LIVE)
                        }
                        itemControls?.let { actions ->
                            PlayerIconButton(Icons.Filled.SkipNext, stringResource(R.string.player_next_item),
                                { actions.next?.invoke() }, enabled = actions.next != null,
                                osd = com.ambient.tv.ui.player.OsdButton.NEXT)
                        }
                    },
                    rightContent = {
                        PlayerExitButton(onBack)
                        channel?.let { osd ->
                            PlayerIconButton(Icons.Filled.AccountCircle, osd.channel.title ?: stringResource(R.string.youtube_channel_open), osd.onOpen, osd = com.ambient.tv.ui.player.OsdButton.CHANNEL, imageUrl = osd.channel.avatarUrl)
                            // Signed out the subscription is unknown and cannot be changed.
                            osd.channel.subscribed?.let { subscribed ->
                                PlayerIconButton(
                                    Icons.Filled.Subscriptions,
                                    stringResource(if (subscribed) R.string.youtube_subscribed else R.string.youtube_subscribe),
                                    osd.onToggleSubscription,
                                    selected = subscribed,
                                    osd = com.ambient.tv.ui.player.OsdButton.SUBSCRIBE,
                                )
                            }
                        }
                        PlayerIconButton(Icons.AutoMirrored.Filled.VolumeUp, stringResource(R.string.player_audio), { navigation?.open(UnifiedPlayerPanel.AUDIO) }, selected = panel.isAudio, osd = com.ambient.tv.ui.player.OsdButton.AUDIO)
                        PlayerIconButton(Icons.Filled.Subtitles, stringResource(R.string.player_subtitles), { navigation?.open(UnifiedPlayerPanel.SUBTITLES) }, selected = panel == UnifiedPlayerPanel.SUBTITLES, osd = com.ambient.tv.ui.player.OsdButton.SUBTITLES)
                        PlayerIconButton(Icons.Filled.Movie, stringResource(R.string.player_video), { navigation?.open(UnifiedPlayerPanel.VIDEO) }, selected = panel.isVideo, osd = com.ambient.tv.ui.player.OsdButton.VIDEO)
                        PlayerSleepTimerButton({ navigation?.open(UnifiedPlayerPanel.SLEEP) }, selected = panel == UnifiedPlayerPanel.SLEEP)
                        com.ambient.tv.ui.player.PlayerDetailsButton()
                        com.ambient.tv.ui.common.PlayerDiagnosticsButtons()
                        com.ambient.tv.ui.common.PlayerToolButtons()
                        PlayerIconButton(Icons.Filled.Settings, stringResource(R.string.player_playback_settings), { navigation?.open(UnifiedPlayerPanel.SETTINGS) }, selected = panel != UnifiedPlayerPanel.NONE)
                    },
                )
            }
        }
    }
}

@Composable
private fun YouTubeControls(
    controlsVisible: Boolean,
    playback: YouTubePlayback,
    backend: String,
    position: State<Long>,
    duration: Long,
    playing: Boolean,
    loading: Boolean,
    paused: Boolean,
    rendererKey: String,
    seekJumpMs: Long,
    onToggle: () -> Unit,
    onSeek: (Long) -> Unit,
    onBack: () -> Unit,
    onRenderer: (String, Boolean) -> Unit,
    info: List<String>,
    panelConfig: YouTubePanelConfig,
    panelNavigation: com.ambient.tv.ui.common.PlayerPanelNavigation,
    onPlayFromStart: () -> Unit,
    liveDvrWindow: YouTubeLiveDvrWindow? = null,
    onGoLive: (() -> Unit)? = null,
    pendingSeek: () -> Boolean = { false },
    canSeek: Boolean = true,
    svp: com.ambient.tv.ui.player.backend.SvpState? = null,
) {
    val primaryFocusRequester = com.ambient.tv.ui.player.rememberPlayerPlayFocus()
    val panel by panelNavigation
    RequestPlayerOverlayFocus(
        requester = primaryFocusRequester,
        enabled = controlsVisible && panel == UnifiedPlayerPanel.NONE,
        playbackStarted = playing,
        panelNavigation = panelNavigation,
    )
    CompositionLocalProvider(LocalPlayerPanelNavigation provides panelNavigation) {
    // Drawn by PersistentPlayerOverlays above the engine, so both survive a renderer switch.
    com.ambient.tv.ui.player.PublishPlayerOsd(YouTubeOsdModel(
        playback = playback,
        backend = backend,
        position = 0L,
        positionState = position,
        duration = duration,
        playing = playing,
        loading = loading,
        paused = paused,
        seekJumpMs = seekJumpMs,
        onToggle = onToggle,
        onSeek = onSeek,
        onBack = onBack,
        info = info,
        svp = svp,
        audioBadge = com.ambient.tv.ui.player.audioOutputBadge(panelConfig.audioSession),
        channel = LocalYouTubeChannelOsd.current,
        itemControls = LocalPlaybackItemControls.current,
        liveDvrWindow = liveDvrWindow,
        onGoLive = onGoLive,
        pendingSeek = pendingSeek,
        canSeek = canSeek,
        onPlayFromStart = onPlayFromStart,
        hasVideo = panelConfig.hasVideo && panelConfig.audioSession?.audioOnly != true,
    ), visible = controlsVisible)
    com.ambient.tv.ui.player.PublishPlayerPanel(com.ambient.tv.ui.player.PlayerPanelModel(
        scrimAlpha = 0.32f,
        projectMBrowser = com.ambient.tv.ui.common.projectm.LocalProjectMBrowser.current,
        audioSession = panelConfig.audioSession,
        hasVideo = panelConfig.hasVideo,
        isLive = playback.isLive,
        scalingKey = panelConfig.scalingKey,
        aspectKey = panelConfig.aspectKey,
        zoomFactor = panelConfig.zoomFactor,
        speed = panelConfig.speed,
        onScalingChanged = panelConfig.onScalingChanged,
        onAspectChanged = panelConfig.onAspectChanged,
        onZoomChanged = panelConfig.onZoomChanged,
        onSpeedChanged = panelConfig.onSpeedChanged,
        audioOptions = panelConfig.audioOptions,
        selectedAudio = panelConfig.selectedAudio,
        onAudioSelected = panelConfig.onAudioSelected,
        subtitleOptions = panelConfig.subtitleOptions,
        selectedSubtitle = panelConfig.selectedSubtitle,
        onSubtitleSelected = panelConfig.onSubtitleSelected,
        sleepTimer = panelConfig.sleepTimer,
        onSleepChanged = panelConfig.onSleepChanged,
        qualityOptions = panelConfig.qualityOptions,
        selectedQuality = panelConfig.selectedQuality,
        onQualitySelected = panelConfig.onQualitySelected,
        youtubeQualityProfile = LocalPlaybackMetadata.current?.isTrailer != true,
        rendererKey = rendererKey,
        onRendererSelected = onRenderer,
        infoLines = panelConfig.infoLines,
        // The heading comes with the quality choice itself: with one stream it stayed empty.
        hasVideoExtras = panelConfig.hasVideoExtras,
        videoExtras = panelConfig.videoExtras,
    ))
    }
}

/** All YouTube backends share the same uncompressed timeline and SponsorBlock seek policy. */
private fun adjustedYouTubeSeekTarget(
    requestedMs: Long,
    playback: YouTubePlayback,
    durationMs: Long,
    preferences: AppPreferences,
    enabled: Boolean,
    backward: Boolean,
): Long = if (enabled && preferences.youtubeSponsorBlockEnabled && !playback.isLive) {
    com.ambient.tv.ui.player.sponsorBlockSeekTarget(
        requestedMs, playback.sponsorSegments, durationMs, preferences.youtubeSponsorBlockEffectiveModes,
        backward = backward)
} else requestedMs

/** Retained OSD callbacks must not seek the retired decoder during a Next Up hand-over. */
@Composable
private fun rememberYouTubeSeekOwner(owner: Any, videoId: String): () -> Boolean = {
    // Ownership is "this engine is the active one and still plays this title". A generation
    // captured at first composition went stale when the same engine reloaded the title
    // (quality/stream refresh bumps the session generation without a new controller), and every
    // later seek was dropped although the right player was on screen.
    val session = BackgroundPlaybackSession.snapshot.value
    val active = BackgroundPlaybackSession.activeHandle()
    val sameTitle = session.metadata?.let { it.source == "youtube" && it.mediaId == videoId } == true
    val activeOwner = (active as? Media3PlaybackHandle)?.player ?: active
    val current = com.ambient.tv.ui.player.playbackSeekOwnerIsCurrent(
        owner, session.generation, activeOwner, session.generation, session.replacingSource,
    ) && sameTitle
    // Diagnostics for a later "seek dropped" line: which of the conditions failed.
    youtubeSeekOwnerMismatch = if (current) null else
        "owner=${owner.javaClass.simpleName}@${Integer.toHexString(System.identityHashCode(owner))} " +
            "active=${activeOwner?.javaClass?.simpleName}@${activeOwner?.let { Integer.toHexString(System.identityHashCode(it)) }} " +
            "sameOwner=${owner === activeOwner} title=$videoId sameTitle=$sameTitle"
    current
}

/** Why the last seek ownership check failed; main thread only, diagnostics only. */
private var youtubeSeekOwnerMismatch: String? = null

/**
 * A service-driven SponsorBlock seek supersedes any pending manual target. Without this
 * notification the OSD can stay on a time inside the skipped range while the decoder plays
 * well past it, because the coordinator waits for a landing near the obsolete manual target.
 */
@Composable
private fun SyncYouTubeSessionSeek(
    owner: Any,
    playback: YouTubePlayback,
    coordinator: PlaybackSeekCoordinator,
) {
    val baseline = remember(owner) { BackgroundPlaybackSession.committedSeekVersion }
    val version = BackgroundPlaybackSession.committedSeekVersion
    LaunchedEffect(owner, playback.videoId, version) {
        if (version != baseline && BackgroundPlaybackSession.snapshot.value.metadata?.let {
            it.source == "youtube" && it.mediaId == playback.videoId
        } == true) {
            coordinator.followExternalSeek(BackgroundPlaybackSession.committedSeekPositionMs)
        }
    }
}

/** Diagnostics only: a seek the viewer requested that does not reach the decoder. */
private fun logDroppedYouTubeSeek(stage: String, detail: String) {
    val session = BackgroundPlaybackSession.snapshot.value
    com.ambient.tv.diagnostics.DiagnosticLog.warn("seek",
        "youtube seek dropped at $stage: $detail generation=${session.generation} replacing=${session.replacingSource} backend=${session.backend} " +
            "media=${session.metadata?.source}/${session.metadata?.mediaId}" +
            (youtubeSeekOwnerMismatch?.let { " $it" } ?: ""))
}

/** [PlaybackSeekCoordinator.displayedPosition], reporting a target that is given up away from the decoder clock. */
private fun PlaybackSeekCoordinator.displayedPositionLogged(enginePositionMs: Long): Long {
    val before = pendingTarget
    val shown = displayedPosition(enginePositionMs)
    if (before != null && pendingTarget == null && enginePositionMs !in (before - 5_000L)..(before + 2_500L))
        logDroppedYouTubeSeek("osd", "target=$before given up engine=$enginePositionMs")
    return shown
}

@Composable
private fun YouTubeSeekCommit(
    generation: Int,
    coordinator: PlaybackSeekCoordinator,
    commit: (Long) -> Unit,
) {
    val commitState = rememberUpdatedState(commit)
    LaunchedEffect(coordinator, generation) {
        if (generation == 0) return@LaunchedEffect
        delay(coordinator.debounceMs)
        // This effect is the debounce: a newer request restarted it. Do not let clock rounding
        // (delay vs. elapsedRealtime) re-apply the window and drop the only commit of this burst.
        coordinator.consumeCommit(force = true)?.let { commitState.value(it) }
    }
}

private fun ytTrackChoices(context: android.content.Context, tracks: Tracks, type: Int): List<YtTrackChoice> = buildList {
    val displayLocale = context.resources.configuration.locales[0]
    tracks.groups.forEachIndexed { gi, group ->
        if (group.type != type) return@forEachIndexed
        repeat(group.length) { ti ->
            val f = group.getTrackFormat(ti)
            // Like SmartTube, list SDR video streams a decoder reports as too large or too fast too
            // (many TV chips under-report 4K/60 fps); they are marked and only played on request.
            val handled = group.isTrackSupported(ti)
            val exceeds = type == C.TRACK_TYPE_VIDEO && group.getTrackSupport(ti) == C.FORMAT_EXCEEDS_CAPABILITIES &&
                com.ambient.tv.youtube.youtubeHdrKind(f.codecs) == null
            if (!handled && !exceeds) return@repeat
            val label = when (type) {
                C.TRACK_TYPE_VIDEO -> {
                    val family = com.ambient.tv.youtube.youtubeVideoFamily(f.codecs ?: f.sampleMimeType)
                    if (f.height > 0 && family != null) com.ambient.tv.youtube.YouTubeVideoOption("", com.ambient.tv.youtube.youtubeQualityHeight(f.width, f.height), f.frameRate.toInt(), family,
                        com.ambient.tv.youtube.youtubeHdrKind(f.codecs), hardware = handled, frameRate = f.frameRate.toDouble()).label
                    else listOfNotNull(if (f.height > 0) "${f.height}p" else null, f.codecs ?: f.sampleMimeType?.substringAfter('/'), com.ambient.tv.youtube.youtubeFpsLabel(f.frameRate.toDouble())).joinToString(" · ").ifBlank { context.getString(R.string.vlc_video_track_fallback, ti + 1) }
                }
                C.TRACK_TYPE_AUDIO -> listOfNotNull(f.language, f.label, f.codecs ?: f.sampleMimeType?.substringAfter('/'), if (f.channelCount > 0) "${f.channelCount}ch" else null).joinToString(" · ").let { youtubeTrackLabel(it, displayLocale) }.ifBlank { context.getString(R.string.vlc_audio_track_fallback, ti + 1) }
                else -> listOfNotNull(f.language, f.label).joinToString(" · ").let { youtubeTrackLabel(it, displayLocale) }.ifBlank { context.getString(R.string.vlc_subtitle_track_fallback, ti + 1) }
            }
            add(
                YtTrackChoice(
                    key = "$gi:$ti",
                    label = label,
                    language = f.language,
                    forced = f.selectionFlags and C.SELECTION_FLAG_FORCED != 0,
                    group = group,
                    index = ti,
                ),
            )
        }
    }
}

/** One audio language among Media3's tracks: the DASH adaptation sets that carry it (MP4 and WebM). */
private data class YtAudioLanguage(val option: com.ambient.tv.youtube.YouTubeAudioOption, val groups: List<Tracks.Group>)

/** Media3's audio groups by language, original first; SmartTube's MPD writes one adaptation set per language and container. */
private fun ytAudioLanguages(tracks: Tracks): List<YtAudioLanguage> {
    val languages = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO && it.isSupported }
        .groupBy { it.getTrackFormat(0).language?.lowercase(java.util.Locale.ROOT).orEmpty() }
        .map { (raw, groups) ->
            val format = groups.first().getTrackFormat(0)
            val parsed = com.ambient.tv.youtube.youtubeParseAudioTrack(raw)
            // Codec and bitrate shown: the track playing in this language, else its best one.
            val tracksOf = groups.flatMap { group -> (0 until group.length).filter(group::isTrackSupported).map { group to it } }
            val shown = (tracksOf.firstOrNull { (group, index) -> group.isTrackSelected(index) }
                ?: tracksOf.maxByOrNull { (group, index) -> group.getTrackFormat(index).bitrate })
                ?.let { (group, index) -> group.getTrackFormat(index) } ?: format
            YtAudioLanguage(
                com.ambient.tv.youtube.YouTubeAudioOption(
                    key = "m:$raw",
                    language = parsed?.first ?: raw.takeIf(String::isNotBlank),
                    original = parsed?.second == "original" || isYouTubeOriginalAudioTrack(format.language, format.label),
                    kind = parsed?.second,
                    codec = com.ambient.tv.youtube.youtubeAudioCodecName(shown.codecs ?: shown.sampleMimeType),
                    bitrate = shown.bitrate.toLong().coerceAtLeast(0L),
                ),
                groups,
            )
        }
    val order = com.ambient.tv.youtube.youtubeSortAudioOptions(languages.map { it.option })
    return languages.sortedBy { order.indexOf(it.option) }
}

/** Plays [language], adaptive within its group; the group already playing keeps its codec. */
private fun applyYtAudioLanguage(player: ExoPlayer, language: YtAudioLanguage) {
    val group = language.groups.firstOrNull { it.isSelected } ?: language.groups.first()
    // Automatic/original selection frequently already picked this AdaptationSet. Re-applying an
    // explicit override after onTracksChanged can briefly put Media3 back into BUFFERING.
    if ((0 until group.length).any(group::isTrackSelected)) return
    val indices = (0 until group.length).filter(group::isTrackSupported)
    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
        .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
        .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, indices))
        .build()
}

/**
 * Starts in the original language: YouTube can mark an auto-dub as the manifest default. Without
 * an original marker Media3's manifest selection stays untouched.
 */
private fun applyYouTubeDefaultAudioTrack(player: ExoPlayer, tracks: Tracks, preferLanguage: String? = null) {
    val languages = ytAudioLanguages(tracks)
    if (languages.size < 2) return
    // A preferred language (SmartTube setting "app language") wins when offered, original first.
    val preferred = preferLanguage?.let { tag ->
        languages.filter { com.ambient.tv.youtube.youtubeSameLanguage(it.option.language, tag) && it.option.kind != "dubbed-auto" }
            .sortedBy { if (it.option.original) 0 else 1 }.firstOrNull()
    }
    (preferred ?: languages.firstOrNull { it.option.original })?.let { applyYtAudioLanguage(player, it) }
}

private fun applyTrackChoice(player: ExoPlayer, options: List<YtTrackChoice>, key: String, type: Int) {
    val builder = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(type, false)
    if (key == "auto") {
        builder.clearOverridesOfType(type)
    } else {
        options.firstOrNull { it.key == key }?.let { choice -> builder.setOverrideForType(TrackSelectionOverride(choice.group.mediaTrackGroup, listOf(choice.index))) }
    }
    player.trackSelectionParameters = builder.build()
}
private fun time(ms: Long): String = com.ambient.tv.ui.common.formatPlaybackClock(ms)

/** Media3 sample MIME type of a YouTube codec family. */
private fun youtubeFamilyMimeType(family: String): String? = when (family) {
    "avc" -> androidx.media3.common.MimeTypes.VIDEO_H264
    "vp9" -> androidx.media3.common.MimeTypes.VIDEO_VP9
    "av1" -> androidx.media3.common.MimeTypes.VIDEO_AV1
    else -> null
}

/** SmartTube's player options "Network engine" and "Buffer size", as in its own player settings. */
@Composable
private fun YouTubeStreamTuningControls(
    tuning: com.ambient.tv.ui.player.Media3StreamTuning,
    onChange: (com.ambient.tv.ui.player.Media3StreamTuning) -> Unit,
) {
    val engines = com.ambient.tv.ui.player.MEDIA3_NETWORK_ENGINES.map { engine ->
        engine to stringResource(when (engine) {
            com.ambient.tv.ui.player.MEDIA3_NETWORK_CRONET -> R.string.settings_youtube_network_engine_play
            com.ambient.tv.ui.player.MEDIA3_NETWORK_DEFAULT -> R.string.settings_youtube_network_engine_default
            else -> R.string.settings_youtube_network_engine_classic
        })
    }
    val buffers = com.ambient.tv.ui.player.MEDIA3_BUFFER_KEYS.map { key ->
        key to stringResource(when (key) {
            "low" -> R.string.settings_youtube_buffer_low
            "high" -> R.string.settings_youtube_buffer_high
            else -> R.string.settings_youtube_buffer_medium
        })
    }
    com.ambient.tv.ui.common.RightPanelSectionTitle(stringResource(R.string.player_youtube_stream))
    PlayerDropUpSelector(
        stringResource(R.string.settings_youtube_network_engine),
        engines.firstOrNull { it.first == tuning.networkEngine }?.second ?: engines.first().second,
        engines,
        tuning.networkEngine,
        modifier = androidx.compose.ui.Modifier.describesSetting(stringResource(R.string.settings_youtube_network_engine_hint)),
    ) { key -> if (key != tuning.networkEngine) onChange(tuning.copy(networkEngine = key)) }
    PlayerDropUpSelector(
        stringResource(R.string.settings_youtube_buffer),
        buffers.firstOrNull { it.first == tuning.bufferKey }?.second ?: buffers[1].second,
        buffers,
        tuning.bufferKey,
        modifier = androidx.compose.ui.Modifier.describesSetting(stringResource(R.string.settings_youtube_buffer_hint)),
    ) { key -> if (key != tuning.bufferKey) onChange(tuning.copy(bufferKey = key)) }
    Text(stringResource(R.string.player_youtube_stream_hint), style = MaterialTheme.typography.bodySmall)
}

/** A matching initial width has already applied the same source-local renderer policy. */
internal fun youtubeNeedsRuntimeRendererProfile(initialWidth: Int?, actualWidth: Int, isTrailer: Boolean): Boolean {
    if (isTrailer) return false
    val actual = com.ambient.tv.data.local.VideoResolutionClass.key(actualWidth) ?: return false
    return com.ambient.tv.data.local.VideoResolutionClass.key(initialWidth) != actual
}
