package com.ambient.tv.ui.player

import android.content.Context
import android.content.Intent
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.core.content.ContextCompat
import com.ambient.tv.ui.player.teletext.TeletextUi
import com.ambient.tv.util.runBestEffort
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Immutable navigation/reporting data: never retain an Activity, View or ViewModel. */
data class NextUpCandidate(
    val mediaId: String,
    val title: String,
    val subtitle: String = "",
    val artworkUrl: String? = null,
    val artworkHeaders: Map<String, String> = emptyMap(),
    val source: String,
    val mediaType: String = "video",
    val season: Int? = null,
    val episode: Int? = null,
    val year: Int? = null,
    val durationMs: Long? = null,
    val contentRating: String? = null,
    val posterUrl: String? = null,
    val posterFallbackUrl: String? = null,
)

data class NextUpConfig(
    val enabled: Boolean = false,
    val leadSeconds: Int = 30,
    val autoplay: Boolean = false,
    val stillWatchingEvery: Int = 3,
    /** Off: advance silently at the end; the card only appears for the still-watching check. */
    val showOverlay: Boolean = true,
    val creditsDelaySeconds: Int = 0,
    /** Presentation only; both layouts use the same countdown and transition rules. */
    val minimal: Boolean = false,
    val confirmationTimeoutSeconds: Int = (NEXT_UP_CONFIRMATION_TIMEOUT_MS / 1_000L).toInt(),
)

data class PlaybackMetadata(
    val route: String,
    val title: String,
    val subtitle: String = "",
    val source: String,
    val mediaId: String,
    val hasVideo: Boolean = true,
    val artworkUrl: String? = null,
    val artworkHeaders: Map<String, String> = emptyMap(),
    val artworkFallbackUrls: List<String> = emptyList(),
    val artworkAspectRatio: Float = 16f / 9f,
    /** Provider geometry used only until the renderer reports its pixel-correct display aspect. */
    val sourceAspectRatioHint: Float? = null,
    val sourceWidth: Int? = null,
    val sourceHeight: Int? = null,
    val isLive: Boolean = false,
    val liveProgramStartMs: Long? = null,
    val liveProgramEndMs: Long? = null,
    val timelineOffsetMs: Long = 0,
    val durationMs: Long = 0,
    val resumeState: Any? = null,
    val nextUp: NextUpCandidate? = null,
    val creditsSkipMode: String = "off",
    val introSkipMode: String = "off",
    val nextUpConfig: NextUpConfig = NextUpConfig(),
    val successorsLoading: Boolean = false,
    val historyScope: String? = null,
    val isTrailer: Boolean = false,
    val liveTvSession: com.ambient.tv.livetv.LiveTvPlaybackSession? = null,
    val subtitleTracks: List<com.ambient.tv.domain.model.MediaTrack> = emptyList(),
    val externalSubtitlesAllowed: Boolean = true,
    val timelineSeekToken: Long = 0,
    val timelineSeekMs: Long? = null,
    /** Declared direct/direct-stream range, used only by handheld UI-HDR when a backend cannot expose it. */
    val handheldHdrStandard: HdrStandard? = null,
    /** HDR10/HLG base layer of a Dolby Vision source, so a non-DV display still gets HDR. */
    val hdrBaseLayer: HdrStandard? = null,
    val companionMedia: com.ambient.tv.companion.CompanionMedia? = null,
    val parentMediaIds: List<String> = emptyList(),
    val companionNext: NextUpCandidate? = null,
    /** Stable server identity for live-channel settings; excludes unrelated live streams. */
    val liveTvSourceId: String? = null,
    val liveRendererOrigin: com.ambient.tv.ui.tvheadend.LiveRendererOrigin? = null,
    /** Title data for an online subtitle search; null where it makes no sense (live TV, music). */
    val subtitleSearch: SubtitleSearchInfo? = null,
    val playbackSegments: List<com.ambient.tv.domain.model.PlaybackSegment> = emptyList(),
    /** SponsorBlock is an independent automatic-skip switch; never reclassify sponsorship as credits. */
    val sponsorSkipEnabled: Boolean = false,
    /** Server, season, series and collections for scoped playback settings; null outside libraries. */
    val videoScope: PlaybackVideoScope? = null,
    /** Source restriction stays known even when a decoder reports only the HDR10 base layer. */
    val dolbyVisionSource: Boolean = false,
    /** Original local relay URL binds a Files report to its source incarnation, also in Auto. */
    val fileProgressStreamUrl: String? = null,
    /** Local source incarnation for playback owners without a PlayerUiState.Ready, e.g. Auto. */
    val localProgressScope: String? = null,
    /** Exact endpoint/account that authorized this session; never inferred from a reused item ID. */
    val sourceAccessIdentity: String? = null,
)

/** Library context of a title: where "remember changes for" can store besides the title itself. */
data class PlaybackVideoScope(
    val serverId: String? = null,
    val seasonId: String? = null,
    val seasonLabel: String? = null,
    val seriesId: String? = null,
    val seriesLabel: String? = null,
    /** Collections of the movie, or of the series for an episode. */
    val collections: List<com.ambient.tv.domain.model.MediaTag> = emptyList(),
    val episode: Boolean = false,
)

data class SubtitleSearchInfo(
    val title: String,
    val year: Int? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val imdbId: String? = null,
    /** A Files/NAS media key: the file can be hashed for exact matches. */
    val fileMediaId: String? = null,
)

val LocalPlaybackMetadata = staticCompositionLocalOf<PlaybackMetadata?> { null }

/** Shared controls keep the global skip preference and the active playback in sync. */
data class SegmentSkipControls(
    val introMode: String,
    val creditsMode: String,
    val onIntroModeChanged: ((String) -> Unit)? = null,
    val onCreditsModeChanged: ((String) -> Unit)? = null,
    // The server delivered usable segments for this item (Plex markers, Jellyfin MediaSegments, Emby chapter markers).
    val hasIntro: Boolean = false,
    val hasCredits: Boolean = false,
)

val LocalSegmentSkipControls = staticCompositionLocalOf<SegmentSkipControls?> { null }

/** Next Up options of the playing source for the player panel; changes apply to this playback at once. */
data class NextUpControls(
    val autoplay: Boolean,
    val onAutoplayChanged: ((Boolean) -> Unit)?,
    val settings: com.ambient.tv.data.local.NextUpPanelSettings,
    val onSettingsChanged: (com.ambient.tv.data.local.NextUpPanelSettings) -> Unit,
)

val LocalNextUpControls = staticCompositionLocalOf<NextUpControls?> { null }

data class PlaybackStatus(
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val playing: Boolean = false,
    val ended: Boolean = false,
    val error: String? = null,
)

interface PlaybackHandle {
    /** Opt-in video conversion. Other backends leave their native output untouched. */
    fun updateSdrToHdr(request: com.ambient.tv.ui.display.SdrToHdrRequest?): com.ambient.tv.ui.display.SdrToHdrStatus =
        if (request == null) com.ambient.tv.ui.display.SdrToHdrStatus.OFF else com.ambient.tv.ui.display.SdrToHdrStatus.UNAVAILABLE
    /** Runtime HDR signal suitable for UI opt-in; null means SDR or unverified output. */
    fun uiHdrStandard(): HdrStandard? = null
    /** Null means this engine does not implement SDR-to-HDR. Callers treat an active null as blocked. */
    fun sdrToHdrPath(): com.ambient.tv.ui.display.SdrToHdrPath? = null
    /** Renderer scales to the output; matching the source HDMI resolution would bypass it. */
    val usesRendererScaling: Boolean get() = false
    /** Keep the display target rate when the renderer is generating intermediate frames. */
    val usesFrameInterpolation: Boolean get() = false
    /** Display rate the renderer wants per content frame (2: twice the source rate); 1 for none. */
    val displayRateMultiplier: Float get() = 1f
    /** Highest display rate the renderer wants (smoothing "Max. 60 fps"); null for no limit. */
    val displayRateCap: Float? get() = null
    /** Interpolation wants the display at a clean multiple of the source (SVP target "to the source"). */
    val interpolationFollowsSource: Boolean get() = false
    /** Optional analysis that holds playback before it starts (HDR10+ two-pass); null: none. */
    fun preparation(): PlaybackPreparation? = null
    /** Ends a running [preparation] and continues with normal playback. False when none runs. */
    fun skipPreparation(): Boolean = false
    fun status(): PlaybackStatus
    /** Playback intent can differ from isPlaying while a newly created renderer is buffering. */
    fun wantsToPlay(): Boolean = status().playing
    /** Explicit playback intent, even when a failed decoder makes [wantsToPlay] false. */
    fun requestedPlayIntent(): Boolean = wantsToPlay()
    /** Current seek capability; a positive live clock alone never establishes a seek window. */
    fun canSeekNow(): Boolean = status().durationMs > 0L
    fun play()
    fun pause()
    fun seekTo(positionMs: Long)
    /** Silences output without pausing, for live streams that cannot hold their position. */
    fun setOutputMuted(muted: Boolean) = Unit
    /** Counts stream reopens the engine did on its own; a position jump across one is no seek. */
    fun reopenGeneration(): Int = 0
    /**
     * Reopens the audio sink after HDMI audio renegotiated (ACTION_HDMI_AUDIO_PLUG after a
     * display mode switch, as Kodi does). Media3 follows the plug on its own; default no-op.
     */
    fun reopenAudioOutput() = Unit
    fun chapters(): List<com.ambient.tv.domain.model.VideoChapter> = emptyList()
    /** Restore one logical playback after replacing only its renderer. */
    fun restoreAfterRendererSwitch(positionMs: Long, playWhenReady: Boolean, isLive: Boolean) {
        if (!isLive) seekTo(positionMs.coerceAtLeast(0L))
        if (playWhenReady) play() else pause()
    }
    /** Disconnect the renderer from its Android surface before the engine is destroyed. */
    fun detachVideoOutput() = Unit
    fun release()
}

/** Preserve explicit intent across same-item decoder and output replacement, including temporary holds. */
internal fun rendererHandoffPlayIntent(
    samePlayback: Boolean, readyToPlay: Boolean, requestedToPlay: Boolean,
    automaticHold: Boolean = false,
): Boolean = if (samePlayback) automaticHold || requestedToPlay else readyToPlay

/**
 * One service-owned engine across all sources/renderers. All access is on the main
 * looper, not merely synchronized: Media3 and native surfaces require that thread.
 * Screens borrow engines and own only their listeners/surfaces.
 */
object BackgroundPlaybackSession {
    /**
     * Source size a running MPV picked its width profile with (route, size). YouTube updates
     * [PlaybackMetadata.sourceWidth] with the adaptive stream's current size; the player keeps its
     * start size, so the panel and Settings must read the same profile instead of the current one.
     */
    @Volatile private var profileSizeLock: Pair<String, Pair<Int, Int>>? = null

    internal fun lockProfileSize(route: String, size: Pair<Int, Int>) {
        if (profileSizeLock != route to size) profileSizeLock = route to size
    }

    /** [metadata] with the size its running player chose its width profile with, if one is recorded. */
    internal fun profileMetadata(metadata: PlaybackMetadata): PlaybackMetadata {
        val (route, size) = profileSizeLock ?: return metadata
        if (route != metadata.route || (metadata.sourceWidth == size.first && metadata.sourceHeight == size.second)) return metadata
        return metadata.copy(sourceWidth = size.first, sourceHeight = size.second)
    }
    data class Snapshot(
        val metadata: PlaybackMetadata? = null,
        val backend: String = "",
        val status: PlaybackStatus = PlaybackStatus(),
        val generation: Long = 0,
        /** Play intent, including buffering; broader than [playing]. */
        val wantsToPlay: Boolean = false,
        /** A source hand-off owns the player page even after releasing the outgoing decoder. */
        val replacingSource: Boolean = false,
        /** Final user target on the absolute timeline, even before the decoder seeks. */
        val requestedTimelinePositionMs: Long? = null,
        /** An automatic EOF/terminal-segment handoff completed the outgoing item. */
        val completedByNavigation: Boolean = false,
        /** Changes even if a Pause arrives while the renderer is already focus-paused. */
        val focusPauseEpoch: Long = 0,
    ) {
        val active get() = metadata != null || replacingSource
        val playing get() = status.playing
    }

    private val mutableSnapshot = MutableStateFlow(Snapshot())
    val snapshot = mutableSnapshot.asStateFlow()
    private val browseDemand = com.ambient.tv.data.browse.PlaybackBrowseDemand()
    internal val browseActivity = browseDemand.state

    // Position ticks retain their existing snapshot, but do not wake resource waiters.
    private var publishedSnapshot: Snapshot
        get() = mutableSnapshot.value
        set(value) {
            browseDemand.update(value.generation, value.active, value.metadata?.hasVideo == true,
                value.playing, value.wantsToPlay, value.replacingSource)
            mutableSnapshot.value = value
        }

    private val mutableVideoPresentation = MutableStateFlow(VideoPresentation())
    val videoPresentation = mutableVideoPresentation.asStateFlow()
    private var handle by mutableStateOf<PlaybackHandle?>(null)
    private val audioRedirects = AudioEngineRedirectGuard()

    /** Keep a single handoff budget across same-title renderer rebuilds, but never
     * consume the current title's budget from a retired player callback. */
    internal fun tryAudioRedirect(candidate: PlaybackHandle?, streamKey: Any): Boolean {
        checkThread()
        return candidate != null && handle === candidate && !snapshot.value.replacingSource &&
            audioRedirects.once(streamKey)
    }
    private var subtitlePolicy = SubtitleSessionPolicy()
    private data class SubtitleReplacementIdentity(val route: String, val source: String, val mediaId: String, val accountEpoch: Long?)
    private fun PlaybackMetadata.subtitleIdentity() = SubtitleReplacementIdentity(route, source, mediaId, youtubePlaybackAccountEpoch(this))
    private var subtitleReplacementIdentity: SubtitleReplacementIdentity? = null
    private var subtitlePreferences: com.ambient.tv.data.local.AppPreferences? = null
    private var lastSubtitleCheck = 0L
    private val otherLiveSync = LiveSyncWatch()
    private var otherLiveSyncKey: Triple<String, String, String?>? = null
    private var otherLiveSyncGeneration = -1L
    private var otherLiveSyncSeekVersion = -1
    private var lastOtherLiveSyncAt = 0L
    private var lastTitleSettingsSave = 0L

    fun manualSubtitleSelection(key: String? = null) {
        checkThread()
        subtitlePolicy.manualSelection(key, handle?.subtitleCandidates(snapshot.value.metadata?.subtitleTracks.orEmpty()).orEmpty())
        if (TeletextUi.hostActive && snapshot.value.metadata?.isLive == true) {
            appContext?.let { TeletextUi.clearSubtitleChoice(it) }
        }
    }

    fun manualTeletextSubtitleSelection() {
        checkThread()
        subtitlePolicy.manualSelection("off")
        handle?.applySubtitle(null)
    }
    private var identity: Any? = null
    private var videoSettingsOverride by mutableStateOf<PlayerVideoSettings?>(null)

    fun videoSettings(metadata: PlaybackMetadata?, defaults: PlayerVideoSettings): PlayerVideoSettings =
        if (sameVideoSettingsPlayback(metadata, snapshot.value.metadata)) videoSettingsOverride ?: defaults else defaults

    /**
     * The output/decoder chosen in the player for this playback, null when nothing was chosen.
     * An automatic HDR "direct" ([PlayerVideoSettings.automaticHdrDirect]) is no choice.
     */
    fun videoSettingsOverride(metadata: PlaybackMetadata?): PlayerVideoSettings? =
        if (sameVideoSettingsPlayback(metadata, snapshot.value.metadata)) videoSettingsOverride?.takeUnless { it.automaticHdrDirect } else null

    /** [videoSettings] without the player's automatic HDR "direct": what profiles may store. */
    fun chosenVideoSettings(metadata: PlaybackMetadata?, defaults: PlayerVideoSettings): PlayerVideoSettings =
        videoSettings(metadata, defaults).chosen(defaults)

    fun setVideoSettings(metadata: PlaybackMetadata, settings: PlayerVideoSettings) {
        checkThread()
        if (sameVideoSettingsPlayback(metadata, snapshot.value.metadata)) videoSettingsOverride = settings
    }

    internal fun currentAudioSpectrum(): com.ambient.tv.ui.player.backend.AudioSpectrumAnalyzer? =
        (handle as? Media3PlaybackHandle)?.player?.let(PlaybackEngineFactory::audioSpectrum)

    internal fun currentAudioSession(): AudioSession? =
        (handle as? Media3PlaybackHandle)?.player?.let(Media3AudioProcessing::session)

    /** Only a real seekable Media3 window allows radio scrubbing; elapsed live time alone is not enough. */
    internal fun canSeekCurrentRadioStream(): Boolean =
        snapshot.value.metadata?.source == "radio" &&
            !snapshot.value.replacingSource &&
            snapshot.value.status.durationMs > 0L &&
            handle?.canSeekNow() == true

    /** External transports use the active renderer's window, never an elapsed live clock. */
    internal fun canSeekFromMediaSession(): Boolean {
        val state = snapshot.value
        return state.active && !state.replacingSource && state.metadata?.source != "radio" &&
            handle?.canSeekNow() == true
    }

    fun refreshMetadata(metadata: PlaybackMetadata) {
        checkThread()
        val current = snapshot.value
        if (current.active && current.metadata?.route == metadata.route && current.metadata != metadata)
            publishedSnapshot = current.copy(metadata = metadata)
    }
    private var generation = 0L
    private val recoveryPositions = PlaybackRecoveryPositions()
    private var appContext: Context? = null
    private val pauseRewind = PauseRewindPolicy()
    private var pauseRewindOwner: PlaybackHandle? = null
    private var pauseReopenGeneration = 0
    private var resumeRequestVersion = 0L
    private var resumePreparationPending = false

    private fun clearPauseRewind() {
        pauseRewind.clear()
        pauseRewindOwner = null
        resumePreparationPending = false
        resumeRequestVersion++
    }

    /** Invalidate as soon as a renderer/source choice changes, before Compose acquires it. */
    internal fun cancelResumeRewind() {
        checkThread()
        clearPauseRewind()
    }
    /** The shared sleep timer ([SleepSession]); this session is one of its targets. */
    val sleepTimer: SleepTimerConfig get() = SleepSession.config
    val sleepPromptDeadline: Long? get() = SleepSession.promptDeadline
    val sleepWarningDeadline: Long? get() = SleepSession.warningDeadline
    private val sleepTarget = object : SleepTarget {
        override fun sleepStatus() = handle?.status() ?: snapshot.value.status
        override fun sleepWantsToPlay() = handle?.wantsToPlay() ?: false
        override fun sleepPause() {
            invalidateAudioFocusResume()
            handle?.pause()
        }
        override fun sleepPlay() { handle?.play() }
        override fun sleepStop() = stop()
        override fun sleepAllowsDeviceStandby() =
            appContext?.let { com.ambient.tv.ui.mobile.isTelevision(it) } == true
        override fun sleepEnterStandby() { appContext?.let(TvSleepStandby::request) }
    }
    private val completed = ArrayDeque<Snapshot>()
    private var consecutiveAutoAdvances = 0
    private var expectedNextUp: Pair<String, String>? = null

    /** The last start of [PlaybackService] was refused (background start on Android 12+). */
    @Volatile var playbackServiceBlocked = false
        private set

    private fun startPlaybackService(context: Context) {
        playbackServiceBlocked = !startForegroundServiceSafely(
            start = { ContextCompat.startForegroundService(context, Intent(context, PlaybackService::class.java)) },
            blocked = { error ->
                // Playback still runs; notification/MediaSession/progress reports follow once
                // the app is visible again (retryBlockedPlaybackService from Activity.onStart).
                timber.log.Timber.w(error, "Playback service could not start; continuing without it")
                com.ambient.tv.diagnostics.CrashBreadcrumbs.add("session", "service start blocked: ${error.javaClass.simpleName}")
            },
        )
    }

    /** Activity.onStart: a session whose service start was refused in the background gets it now. */
    fun retryBlockedPlaybackService(context: Context) {
        // A playback that stopped in the meantime still needs the service to save its position.
        if (!playbackServiceBlocked || (!snapshot.value.active && completed.isEmpty())) return
        startPlaybackService(context.applicationContext)
    }

    private fun checkThread() = check(Looper.myLooper() == Looper.getMainLooper()) {
        "Playback must be accessed on the main looper"
    }

    private fun nextVideoPresentation(context: Context?, previous: PlaybackMetadata?, next: PlaybackMetadata): VideoPresentation {
        if (context == null || !next.hasVideo || com.ambient.tv.ui.mobile.isTelevision(context)) return VideoPresentation()
        val prefs = runCatching { videoImagePreferences(context) }.getOrNull() ?: return VideoPresentation()
        return handheldInitialVideoPresentation(mutableVideoPresentation.value, previous?.hasVideo == true,
            prefs.handheldVideoAutoFill, prefs.handheldVideoKeepZoom)
    }

    fun <T : PlaybackHandle> acquire(
        context: Context,
        metadata: PlaybackMetadata,
        backend: String,
        key: Any,
        create: () -> T,
    ): T {
        checkThread()
        val current = snapshot.value
        if (current.metadata?.route != metadata.route || current.metadata.mediaId != metadata.mediaId) {
            mutableVideoPresentation.value = nextVideoPresentation(context, current.metadata, metadata)
        }
        if (handle != null && current.metadata?.route == metadata.route &&
            current.backend == backend && identity == key) {
            publishedSnapshot = current.copy(metadata = metadata)
            @Suppress("UNCHECKED_CAST")
            return handle as T
        }
        // First decoder construction may block before a playback snapshot exists.
        val browseLease = com.ambient.tv.data.browse.BrowseWorkBudget.enterSession(
            com.ambient.tv.data.browse.BrowseSessionKind.PLAYBACK_TRANSITION,
        )
        try {
        clearPauseRewind()
        val previous = handle
        val automaticHold = DisplayPlaybackStartup.isWaiting(previous) || DisplaySwitchPlayIntent.isHeld(previous)
        DisplayPlaybackStartup.clearFor(previous)
        DisplaySwitchPlayIntent.cancel(previous)
        val replacementPlayIntent = current.wantsToPlay.takeIf { current.replacingSource }
        val previousMetadata = current.metadata
        val samePlayback = previous != null && previousMetadata != null && sameVideoSettingsPlayback(previousMetadata, metadata)
        appContext = context.applicationContext
        if (previous != null) runBestEffort {
            TitleVideoSettingsStore.capture(context, current.metadata, previous, videoSettingsOverride)
        }
        lastTitleSettingsSave = SystemClock.elapsedRealtime()
        if (!samePlayback) {
            audioRedirects.reset()
            videoSettingsOverride = null
        }
        // Duration and inactivity timers belong to the listening session, including zapping,
        // autoplay and renderer switches. An end-of-item timer belongs to its current item.
        if (!samePlayback) SleepSession.itemChanged(sleepTarget)
        SleepSession.begin(sleepTarget, { videoImagePreferences(context) }, metadata.isLive,
            hadPlayer = previous != null, replacingSource = current.replacingSource)
        val continuesNextUpChain = expectedNextUp == (metadata.source to metadata.mediaId)
        startPlaybackService(context.applicationContext)
        val previousStatus = previous?.status()
        val previousAudio = if (samePlayback) playbackProfileAudio(previous) else null
        val previousSubtitleDelay = if (samePlayback) (previous as? SubtitleDelayTarget)?.subtitleDelayMs else null
        val previousZeroReady = rendererZeroPositionReady(previous)
        if (previous != null) PlaybackOutputTransition.begin(context)
        val previousPlayIntent = previous?.let { outgoing ->
            rendererHandoffPlayIntent(samePlayback,
                outgoing.wantsToPlay(), outgoing.requestedPlayIntent(), automaticHold)
        } ?: previousStatus?.playing ?: true
        // SurfaceView/PlayerView disposal happens on the next Compose apply pass. Native players
        // must release their video output before their engine is destroyed, otherwise the old
        // renderer can crash while its Surface is still owned by the persistent mini-player host.
        subtitlePreferences = videoImagePreferences(context)
        val incomingSubtitleIdentity = metadata.subtitleIdentity()
        val sameLogicalReplacement = current.replacingSource && subtitleReplacementIdentity == incomingSubtitleIdentity
        if (samePlayback) subtitlePolicy.replaceRenderer(previous, previousMetadata.subtitleTracks)
        else if (!sameLogicalReplacement) subtitlePolicy = SubtitleSessionPolicy()
        subtitleReplacementIdentity = null
        lastSubtitleCheck = 0L
        // Same title, new renderer (reload, renderer switch, output change): keep its last picture
        // on screen until the replacement draws. Copy before the outgoing output is detached.
        if (previous != null && samePlayback) VideoFrameHold.captureForHandOff() else VideoFrameHold.clear()
        previous?.detachVideoOutput()
        // A renderer replacement is not a stopped playback. Reporting it as stopped makes Plex/
        // Jellyfin briefly close the active session and can also move the resume point backwards.
        // The outgoing report is final even if the next item is still loading; the service
        // correctly rejects active transition heartbeats marked replacingSource.
        if (previous != null && !samePlayback) {
            completed.addLast(current.copy(status = previousStatus ?: current.status, replacingSource = false))
        }
        // Retire the outgoing owner before acquiring the next one. Native teardown may finish
        // asynchronously; the snapshot stays active so the UI cannot mistake this handoff for Stop.
        //
        // Clear the session handle before release() so listeners still attached to the outgoing
        // Compose surface (TVHeadend Media3/VLC/MPV) can see that this engine is no longer active
        // and ignore teardown errors instead of marking a live channel unavailable.
        handle = null
        com.ambient.tv.diagnostics.CrashBreadcrumbs.add("session",
            "acquire backend=$backend previous=${current.backend} same=$samePlayback")
        previous?.release()
        if (metadata.hasVideo) (context.applicationContext as? com.ambient.tv.AmbientTvApplication)
            ?.reclaimPlaybackHeap()
        val created = try {
            create()
        } catch (error: Throwable) {
            // Same cleanup as stop(): the outgoing playback ended here, so report it as stopped
            // (a renderer switch had deliberately not queued it above).
            if (previous != null && samePlayback) completed.addLast(current.copy(status = previousStatus ?: current.status, replacingSource = false))
            PlaybackOutputTransition.clear()
            VideoFrameHold.clear()
            handle = null
            identity = null
            mutableVideoPresentation.value = VideoPresentation()
            videoSettingsOverride = null
            consecutiveAutoAdvances = 0
            expectedNextUp = null
            // A renderer that failed to start is retried or replaced; the listening timer stays.
            SleepSession.end(sleepTarget, keep = true)
            publishedSnapshot = Snapshot(generation = ++generation)
            throw error
        }
        handle = created
        VideoFrameHold.handOffTo(created)
        // A destination renderer may have read title defaults before the outgoing save completed.
        // Carry current edits directly so a quick renderer switch cannot restore stale audio.
        previousAudio?.let { playbackProfileAudio(created)?.restoreFromSession(it) }
        previousSubtitleDelay?.let { (created as? SubtitleDelayTarget)?.setSubtitleDelay(it) }
        created.applySubtitle(null)
        identity = key
        (created as? VideoPresentationTarget)?.applyVideoPresentation(mutableVideoPresentation.value)
        if (samePlayback && previousStatus != null) {
            // During a renderer hand-off the outgoing decoder may already report zero while the
            // newly created one carries the requested resume time. Preserve that request.
            val previousPositionMs = rendererSwitchPositionMs(previousStatus.positionMs, created.status().positionMs, previousZeroReady)
            created.restoreAfterRendererSwitch(
                positionMs = ((if (previousMetadata.timelineSeekToken != metadata.timelineSeekToken)
                    metadata.timelineSeekMs ?: previousPositionMs
                else previousPositionMs + previousMetadata.timelineOffsetMs) - metadata.timelineOffsetMs).coerceAtLeast(0L),
                playWhenReady = previousPlayIntent,
                isLive = metadata.isLive,
            )
        } else if (replacementPlayIntent != null) {
            // A new item was constructed at its own start/resume position. Re-seeking its
            // not-yet-ready decoder (especially VLC at zero) can stall the incoming stream.
            // Constructors already request Play; only carry an explicit pending Pause.
            if (!replacementPlayIntent) created.pause()
        }
        // Prepare and discover the source format, but do not visibly play its first frames
        // before a TV's automatic resolution/refresh change has completed.
        DisplayPlaybackStartup.arm(context, metadata, created, samePlayback || sameLogicalReplacement)
        publishedSnapshot = Snapshot(
            metadata, backend, created.status(), ++generation,
            wantsToPlay = created.wantsToPlay() || DisplayPlaybackStartup.isWaiting(created),
            completedByNavigation = samePlayback && current.completedByNavigation,
        )
        if (previous != null || current.replacingSource) PlaybackOutputTransition.begin(context)
        if (!continuesNextUpChain) consecutiveAutoAdvances = 0
        expectedNextUp = null
        return created
        } finally {
            browseLease.close()
        }
    }

    private var seekOwner: PlaybackHandle? = null
    private var seekState: PlaybackSeekState? = null

    internal fun registerSeekState(owner: PlaybackHandle?, state: PlaybackSeekState) {
        if (owner == null || !owns(owner)) return
        seekOwner = owner
        seekState = state
    }

    internal fun unregisterSeekState(state: PlaybackSeekState) {
        if (seekState !== state) return
        seekOwner = null
        seekState = null
    }

    private fun completedSnapshot(current: Snapshot, status: PlaybackStatus): Snapshot =
        current.copy(status = status, replacingSource = false, requestedTimelinePositionMs =
            if (handle != null && seekOwner === handle) seekState?.pendingTargetMs else null)

    fun owns(candidate: PlaybackHandle) = handle === candidate

    /**
     * Gapless: the running engine already moved on to the next item by itself. The session now
     * belongs to [metadata] with the same engine; the finished item is reported as played to its end.
     */
    fun continueWithNextItem(fromRoute: String, metadata: PlaybackMetadata): Boolean {
        checkThread()
        val current = snapshot.value
        if (handle == null || current.replacingSource || current.metadata?.route != fromRoute) return false
        val finishedDuration = current.status.durationMs.takeIf { it > 0 } ?: current.metadata.durationMs
        completed.addLast(current.copy(status = current.status.copy(positionMs = finishedDuration, ended = true, playing = false),
            requestedTimelinePositionMs = null))
        // Like a normal item change: the finished title keeps its own edits, the next one starts
        // from its stored settings, and per-item tools (A-B points) do not carry over.
        appContext?.let { context ->
            runBestEffort { TitleVideoSettingsStore.capture(context, current.metadata, handle, videoSettingsOverride) }
        }
        lastTitleSettingsSave = SystemClock.elapsedRealtime()
        clearPauseRewind()
        audioRedirects.reset()
        videoSettingsOverride = null
        AbRepeat.clear()
        setVideoPresentation(nextVideoPresentation(appContext, current.metadata, metadata))
        SleepSession.itemChanged(sleepTarget)
        publishedSnapshot = current.copy(metadata = metadata, generation = ++generation, requestedTimelinePositionMs = null,
            completedByNavigation = false,
            status = handle?.status() ?: current.status)
        return true
    }

    /** Keep the outgoing picture/OSD until the next request is ready, without an EOF/Stop gap. */
    fun beginItemTransition(): Long {
        checkThread()
        clearPauseRewind()
        val current = snapshot.value
        SleepSession.itemChanged(sleepTarget)
        publishedSnapshot = current.copy(
            generation = ++generation, replacingSource = true, wantsToPlay = true,
            status = current.status.copy(ended = false),
        )
        return generation
    }

    fun stopIfCurrent(route: String, expectedGeneration: Long) {
        checkThread()
        val current = snapshot.value
        if (current.metadata?.route == route && current.generation == expectedGeneration && !current.replacingSource) stop()
    }

    /** Release an upstream subscription without publishing Stop or resetting listening timers. */
    fun beginSourceReplacement(replacementMetadata: PlaybackMetadata? = null, playWhenReadyOverride: Boolean? = null): Long {
        checkThread()
        // An accepted resume seek can itself replace the source. Preserve its request token
        // until its preparation callback completes, but never arm another jump for the handoff.
        pauseRewind.clear()
        pauseRewindOwner = null
        val current = snapshot.value
        val previous = handle
        val automaticHold = DisplayPlaybackStartup.isWaiting(previous) || DisplaySwitchPlayIntent.isHeld(previous)
        DisplayPlaybackStartup.clearFor(previous)
        DisplaySwitchPlayIntent.cancel(previous)
        val status = previous?.status() ?: current.status
        val playIntent = playWhenReadyOverride ?: previous?.let { automaticHold || it.requestedPlayIntent() } ?: if (current.active) current.wantsToPlay else true
        if (previous != null) {
            subtitleReplacementIdentity = current.metadata?.subtitleIdentity()
            subtitlePolicy.replaceRenderer(previous, current.metadata?.subtitleTracks.orEmpty())
        }
        appContext?.let { context ->
            runBestEffort { TitleVideoSettingsStore.capture(context, current.metadata, previous, videoSettingsOverride) }
        }
        if (previous != null) completed.addLast(current.copy(status = status, replacingSource = false))
        handle = null
        identity = null
        videoSettingsOverride = null
        // A renderer change or stream refresh keeps the same picture. A new item follows the handheld preference.
        if (replacementMetadata != null && (replacementMetadata.route != current.metadata?.route || replacementMetadata.mediaId != current.metadata.mediaId)) {
            mutableVideoPresentation.value = nextVideoPresentation(appContext, current.metadata, replacementMetadata)
        } else if (appContext?.let { com.ambient.tv.ui.mobile.isTelevision(it) } != false) {
            // Preserve the established TV replacement behaviour.
            mutableVideoPresentation.value = VideoPresentation()
        }
        audioRedirects.reset()
        SleepSession.itemChanged(sleepTarget)
        publishedSnapshot = current.copy(
            metadata = replacementMetadata ?: current.metadata,
            status = if (replacementMetadata != null) PlaybackStatus() else status.copy(playing = false, ended = false, error = null),
            generation = ++generation, wantsToPlay = playIntent, replacingSource = true,
            completedByNavigation = replacementMetadata == null && current.completedByNavigation,
        )
        val token = generation
        appContext?.let(PlaybackOutputTransition::begin)
        try {
            try { previous?.detachVideoOutput() } finally { previous?.release() }
        } catch (error: Throwable) {
            cancelSourceReplacement(token)
            throw error
        }
        return token
    }

    fun failSourceReplacement(token: Long, message: String) {
        checkThread()
        if (isSourceReplacement(token)) publishedSnapshot = snapshot.value.copy(
            status = snapshot.value.status.copy(error = message), wantsToPlay = false)
    }

    fun isSourceReplacement(token: Long): Boolean =
        snapshot.value.generation == token && snapshot.value.replacingSource

    fun cancelSourceReplacement(token: Long) {
        checkThread()
        if (isSourceReplacement(token)) stop()
    }
    fun activeHandle(): PlaybackHandle? = handle
    internal fun recoveryOwner(): PlaybackRecoveryOwner {
        checkThread()
        val state = snapshot.value
        return PlaybackRecoveryOwner(state.generation, state.metadata?.route,
            state.metadata?.sourceAccessIdentity, handle, state.replacingSource)
    }

    /** An old player callback must never pause/stop a newer title, renderer or account. */
    internal fun pauseForRecovery(owner: PlaybackRecoveryOwner, route: String, sourceIdentity: String): Boolean {
        if (!owner.owns(route, sourceIdentity) || !owner.matches(recoveryOwner())) return false
        pause()
        return true
    }

    internal fun stopForRecovery(owner: PlaybackRecoveryOwner, route: String, sourceIdentity: String): Boolean {
        if (!owner.owns(route, sourceIdentity) || !owner.matches(recoveryOwner())) return false
        stop(keepSleepTimer = true)
        return true
    }

    internal fun rememberRecoveryPosition(owner: PlaybackRecoveryOwner) {
        if (!owner.matches(recoveryOwner())) return
        val state = snapshot.value
        recordRecoveryPosition(state, handle?.status() ?: state.status, failure = true)
    }

    internal fun recoveryPosition(route: String, sourceIdentity: String): Long? = recoveryPositions.resume(route, sourceIdentity)
    internal fun clearRecoveryPosition(route: String, sourceIdentity: String) = recoveryPositions.clear(route, sourceIdentity)

    private fun recordRecoveryPosition(state: Snapshot, status: PlaybackStatus, failure: Boolean = status.error != null) {
        val metadata = state.metadata ?: return
        val identity = metadata.sourceAccessIdentity ?: return
        val initial = when (val resume = metadata.resumeState) {
            is PlayerUiState.Ready -> resume.startPositionMs + resume.timelineOffsetMs
            is com.ambient.tv.ui.tvheadend.TvheadendPlayerState.Ready -> resume.source.startPositionMs
            is ServiceAudioResumeState -> resume.startPositionMs
            else -> metadata.timelineOffsetMs
        }
        recoveryPositions.observe(metadata.route, identity, state.generation, metadata.isLive,
            status.positionMs, state.requestedTimelinePositionMs ?: (status.positionMs + metadata.timelineOffsetMs),
            initial, status.playing, failure, requestedSeek = state.requestedTimelinePositionMs != null)
    }

    fun currentStatus(): PlaybackStatus? {
        checkThread()
        return handle?.status()
    }
    fun setVideoPresentation(value: VideoPresentation) {
        checkThread()
        val effective = value.normalized()
        mutableVideoPresentation.value = effective
        (handle as? VideoPresentationTarget)?.applyVideoPresentation(effective)
    }
    fun updateMetadata(metadata: PlaybackMetadata) {
        if (snapshot.value.metadata?.route == metadata.route) {
            publishedSnapshot = snapshot.value.copy(metadata = metadata)
        }
    }
    // Do not reuse a failed YouTube stream's signed URLs on a revisit. Keep the established
    // caching policy for local providers (Plex/TVHeadend/etc.) completely unchanged.
    fun cached(route: String): Any? {
        val current = snapshot.value.takeUnless { it.replacingSource } ?: return null
        val metadata = current.metadata?.takeIf { it.route == route } ?: return null
        if (metadata.source == "youtube" &&
            (handle == null || current.status.error != null || handle?.status()?.error != null)) return null
        return metadata.resumeState
    }
    fun setSleepTimer(value: SleepTimerConfig) {
        checkThread()
        SleepSession.set(value)
        // "Stop after this item" must not leave the next song queued in a minimized engine.
        Media3GaplessQueue.refresh()
    }

    /** "OK: +30 min" on the pre-warning or "Extend" in the notification. */
    fun extendSleepTimer() {
        checkThread()
        SleepSession.extend()
        registerUserInteraction()
    }

    fun tick() {
        checkThread()
        val player = handle ?: run {
            otherLiveSync.resetSession()
            otherLiveSyncKey = null
            return
        }
        // The foreground collectors normally handle this synchronously. A minimized
        // session may have no screen listener: still retire the exhausted owner rather
        // than keep failed sample queues, retry from a watchdog or replay as a codec error.
        if (player is Media3PlaybackHandle && isPlaybackHeapExhaustion(player.player.playerError)) {
            val metadata = snapshot.value.metadata
            (appContext as? com.ambient.tv.AmbientTvApplication)?.reclaimPlaybackHeap(force = true)
            rememberRecoveryPosition(recoveryOwner())
            stop(keepSleepTimer = true)
            com.ambient.tv.notifications.notifyResult(
                key = "playback:heap", system = metadata?.source, subject = metadata?.title,
                success = false, kind = com.ambient.tv.notifications.NoticeKind.PLAYBACK,
                failureMessage = com.ambient.tv.R.string.player_out_of_memory,
            )
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (now - lastSubtitleCheck >= 1_000L) {
            lastSubtitleCheck = now
            val metadata = snapshot.value.metadata
            if (metadata?.hasVideo == true) (appContext as? com.ambient.tv.AmbientTvApplication)
                ?.reclaimPlaybackHeap()
            val nativeSubtitlesSuppressed = metadata?.isLive == true && TeletextUi.subtitlesActive
            val prefs = subtitlePreferences
            if (prefs != null) {
                // SmartTube has its own switch instead of the app-wide mode (default off).
                val subtitleDefaults = if (metadata?.source == "youtube") prefs.subtitlePreferences.copy(
                    mode = if (prefs.youtubeSubtitlesEnabled) com.ambient.tv.data.local.SubtitleMode.FULL
                        else com.ambient.tv.data.local.SubtitleMode.OFF,
                    forcedInUiLanguage = false,
                ) else prefs.subtitlePreferences
                subtitlePolicy.apply(player, metadata?.subtitleTracks.orEmpty(), subtitleDefaults,
                    prefs.playbackAudioLanguage,
                    com.ambient.tv.data.local.LanguagePreferences.systemLanguageTag(), metadata?.externalSubtitlesAllowed == true,
                    nativeSubtitlesSuppressed = nativeSubtitlesSuppressed,
                    // SmartTube: "on" means any caption track when none matches the UI language.
                    anyLanguageFallback = metadata?.source == "youtube" && prefs.youtubeSubtitlesEnabled)
            } else if (nativeSubtitlesSuppressed) player.applySubtitle(null)
        }
        val ready = snapshot.value.metadata?.resumeState as? PlayerUiState.Ready
        (player as? Media3PlaybackHandle)?.checkExpectedVideo(ready?.let {
            libraryVideoExpected(it.mediaType, it.videoCodec)
        } == true && !snapshot.value.replacingSource)
        val status = player.status()
        // Persist edits while playing/paused, not only on clean Stop. MPV exposes cached state here.
        if (now - lastTitleSettingsSave >= 1_000L) {
            lastTitleSettingsSave = now
            appContext?.let { context ->
                runBestEffort { TitleVideoSettingsStore.capture(context, snapshot.value.metadata, player, videoSettingsOverride) }
            }
        }
        val current = snapshot.value
        recordRecoveryPosition(current, status)
        publishedSnapshot = current.copy(status = status,
            wantsToPlay = if (current.replacingSource) current.wantsToPlay
                else player.wantsToPlay() || DisplayPlaybackStartup.isWaiting(player) || DisplaySwitchPlayIntent.isHeld(player))
        SleepSession.tick(sleepTarget)
        if (handle === player) pollOtherLiveSync(player, now)
    }

    /**
     * TVHeadend keeps its provider-specific recovery in its view model. Extend the same
     * bounded recovery to other non-seekable live video, including the persistent player.
     * Never reopen DVR/timeshift windows here: their provider owns the wall-clock position.
     */
    private fun pollOtherLiveSync(player: PlaybackHandle, now: Long) {
        val current = snapshot.value
        val metadata = current.metadata
        val key = metadata?.let { Triple(it.route, it.mediaId, it.sourceAccessIdentity) }
        if (key != otherLiveSyncKey) {
            otherLiveSync.resetSession()
            otherLiveSyncKey = key
            lastOtherLiveSyncAt = 0L
        }
        if (otherLiveSyncGeneration != current.generation || otherLiveSyncSeekVersion != externalSeekVersion) {
            otherLiveSyncGeneration = current.generation
            otherLiveSyncSeekVersion = externalSeekVersion
            otherLiveSync.resetObservation()
        }
        if (metadata == null || !metadata.isLive || !metadata.hasVideo || metadata.source == "tvheadend" ||
            current.replacingSource || !current.wantsToPlay || !current.status.playing ||
            current.status.error != null || !player.requestedPlayIntent() ||
            DisplayPlaybackStartup.isWaiting(player) || PlaybackOutputTransition.active() ||
            com.ambient.tv.livetv.LiveTimeshift.current != null || runCatching { player.canSeekNow() }.getOrDefault(true)) {
            otherLiveSync.resetObservation()
            return
        }
        if (now - lastOtherLiveSyncAt < 1_000L) return
        lastOtherLiveSyncAt = now
        val sample = runCatching {
            when (player) {
                is Media3PlaybackHandle -> player.liveSyncSample()
                is com.ambient.tv.ui.player.backend.VlcPlaybackController -> player.liveSyncSample()
                is com.ambient.tv.ui.player.backend.MpvPlaybackController -> player.liveSyncSample()
                else -> null
            }
        }.getOrNull()?.takeIf { now - it.atMs in -250L..2_500L }
        val delayMs = playbackProfileAudio(player)?.options?.delayMs ?: 0
        val fault = otherLiveSync.observe(sample, delayMs) ?: return
        if (handle !== player || snapshot.value.generation != current.generation) return
        val reopened = runCatching {
            when (player) {
                is Media3PlaybackHandle -> player.reopenForLiveSync()
                is com.ambient.tv.ui.player.backend.VlcPlaybackController -> player.reopenForLiveSync()
                is com.ambient.tv.ui.player.backend.MpvPlaybackController -> player.reopenForLiveSync(requireNotNull(sample).generation)
                else -> false
            }
        }.onFailure { timber.log.Timber.w(it, "Live playback resync failed") }.getOrDefault(false)
        if (reopened) timber.log.Timber.w("Live playback resync backend=%s reason=%s", current.backend, fault)
    }

    /** Bumped on every user key/touch; player OSD auto-hide restarts its timeout on it. */
    var userInputVersion by mutableIntStateOf(0)
        private set

    fun registerUserInteraction() {
        checkThread()
        SleepSession.userInput()
        userInputVersion++
    }

    /**
     * Bumped when the user pauses (remote, OSD, keyboard, a DLNA controller). The foreground
     * player shows its OSD then and keeps it while paused, as Kodi keeps its seek bar.
     */
    var userPauseVersion by mutableIntStateOf(0)
        private set

    /** Answer to the sleep prompt: resume with the timer off, or with the same timer started again. */
    fun continueAfterSleep(rearm: Boolean) {
        checkThread()
        SleepSession.continueAfter(rearm)
        registerUserInteraction()
    }

    fun play() {
        checkThread()
        DisplayPlaybackStartup.userOverride(handle)
        DisplaySwitchPlayIntent.cancel(handle)
        clearPauseRewind()
        handle?.play()
        if (snapshot.value.replacingSource) publishedSnapshot = snapshot.value.copy(wantsToPlay = true)
        tick()
    }
    /** Only the focus controller may pause without revoking its pending resume ticket. */
    internal fun audioFocusResumeOwner(): Pair<Long, Long> =
        snapshot.value.let { it.generation to it.focusPauseEpoch }

    private fun invalidateAudioFocusResume() {
        val current = snapshot.value
        // Publish the revoked intent together with its epoch. A Main.immediate
        // collector must not see the old wantsToPlay and reacquire focus during Pause.
        publishedSnapshot = current.copy(
            focusPauseEpoch = current.focusPauseEpoch + 1, wantsToPlay = false,
        )
    }

    internal fun resumeAfterAudioFocus(owner: Pair<Long, Long>): Boolean {
        checkThread()
        if (!snapshot.value.active || owner != audioFocusResumeOwner()) return false
        play()
        return true
    }

    fun pause() {
        checkThread()
        invalidateAudioFocusResume()
        pauseForAudioFocus()
    }

    internal fun pauseForAudioFocus() {
        checkThread()
        DisplayPlaybackStartup.userOverride(handle)
        DisplaySwitchPlayIntent.cancel(handle)
        clearPauseRewind()
        handle?.pause()
        if (snapshot.value.replacingSource) publishedSnapshot = snapshot.value.copy(wantsToPlay = false)
        tick()
    }
    fun toggle() { if (DisplayPlaybackStartup.isWaiting(handle) || DisplaySwitchPlayIntent.isHeld(handle) || (handle?.wantsToPlay() ?: snapshot.value.wantsToPlay)) pause() else play() }

    /** One current global value for keyboard, touch and transport buttons, including panel edits. */
    fun seekJumpMs(fallbackMs: Long): Long =
        subtitlePreferences?.bigSeekJumpSeconds?.times(1_000L) ?: fallbackMs

    internal fun resumeCapabilities(): PlaybackResumeCapabilities {
        val metadata = snapshot.value.metadata ?: return PlaybackResumeCapabilities()
        val player = handle ?: return PlaybackResumeCapabilities()
        val video = metadata.hasVideo && metadata.source != "spotify"
        val live = metadata.isLive
        val buffer = com.ambient.tv.livetv.LiveTimeshift.current
        val source = com.ambient.tv.companion.CompanionPlaybackControls.current()
        val seekable = if (live) {
            buffer != null && com.ambient.tv.livetv.LiveTimeshift.anchor.value != null &&
                com.ambient.tv.livetv.LiveTimeshift.resumeSeekHandler != null &&
                buffer.liveWallMs > buffer.oldestWallMs
        } else player.canSeekNow() || source.resumeSeekCanReload && source.resumeSeek != null && metadata.durationMs > 0L
        val savesProgress = !metadata.isTrailer && metadata.source in setOf(
            "plex", "jellyfin", "emby", "files", "mymedia", "dlna", "youtube", "telegram", "tvheadend", "iptv",
        )
        return playbackResumeCapabilities(video, live, seekable, savesProgress)
    }

    private fun resumeTimelinePosition(player: PlaybackHandle, metadata: PlaybackMetadata?): Long {
        val offset = if (metadata?.isLive == true) com.ambient.tv.livetv.LiveTimeshift.anchor.value ?: 0L
            else metadata?.timelineOffsetMs ?: 0L
        return offset + player.status().positionMs.coerceAtLeast(0L)
    }

    /** Explicit user transport is separate from buffering, audio focus and display-mode pauses. */
    fun userPause() {
        checkThread()
        invalidateAudioFocusResume()
        resumePreparationPending = false
        resumeRequestVersion++
        registerUserInteraction()
        val player = handle
        val wasPlaying = player?.wantsToPlay() == true || DisplayPlaybackStartup.isWaiting(player) || DisplaySwitchPlayIntent.isHeld(player)
        DisplayPlaybackStartup.userOverride(player)
        DisplaySwitchPlayIntent.cancel(player)
        val eligible = player != null && resumeCapabilities().pauseRewind
        if (wasPlaying && eligible) {
            pauseRewindOwner = player
            pauseReopenGeneration = player.reopenGeneration()
        }
        pauseRewind.userPaused(SystemClock.elapsedRealtime(),
            player?.let { resumeTimelinePosition(it, snapshot.value.metadata) } ?: 0L,
            wasPlaying, eligible)
        player?.pause()
        if (snapshot.value.replacingSource) publishedSnapshot = snapshot.value.copy(wantsToPlay = false)
        userPauseVersion++
        tick()
    }

    fun userPlay() {
        userPlayAt(explicitTargetMs = null)
    }

    /** Restart the absolute title timeline, waiting for a replacement compatibility stream. */
    fun userPlayFromStart() {
        checkThread()
        val current = snapshot.value
        val metadata = current.metadata ?: return
        if (handle == null || current.replacingSource || metadata.isLive || !metadata.hasVideo) return
        userSeek()
        userPlayAt(explicitTargetMs = 0L)
    }

    /** Play/Pause during a pre-playback analysis means "watch now": skip it, keep playing. */
    private fun skipPlaybackPreparation(): Boolean {
        if (handle?.skipPreparation() != true) return false
        registerUserInteraction()
        tick()
        return true
    }

    private fun userPlayAt(explicitTargetMs: Long?) {
        checkThread()
        if (skipPlaybackPreparation()) return
        registerUserInteraction()
        if (resumePreparationPending) return // Repeated Play must not bypass the pending seek.
        val requestVersion = ++resumeRequestVersion
        val player = handle
        DisplayPlaybackStartup.userOverride(player)
        DisplaySwitchPlayIntent.cancel(player)
        val metadata = snapshot.value.metadata
        val prefs = subtitlePreferences
        val buffer = com.ambient.tv.livetv.LiveTimeshift.current.takeIf { metadata?.isLive == true }
        val source = com.ambient.tv.companion.CompanionPlaybackControls.current()
        val position = player?.let { resumeTimelinePosition(it, metadata) } ?: 0L
        val target = explicitTargetMs ?: pauseRewind.resumeTarget(
            nowMs = SystemClock.elapsedRealtime(), positionMs = position,
            alreadyPlaying = player?.wantsToPlay() == true,
            eligible = player != null && pauseRewindOwner === player &&
                pauseReopenGeneration == player.reopenGeneration() && resumeCapabilities().pauseRewind,
            rewindSeconds = prefs?.pauseRewindSeconds ?: 0,
            minimumPauseSeconds = prefs?.pauseRewindMinPauseSeconds ?: 10,
            earliestMs = buffer?.oldestWallMs ?: if (source.resumeSeekCanReload) 0L else metadata?.timelineOffsetMs ?: 0L,
            latestMs = buffer?.liveWallMs ?: metadata?.durationMs?.takeIf { it > 0L }
                ?: player?.status()?.durationMs?.takeIf { it > 0L }?.plus(metadata?.timelineOffsetMs ?: 0L)
                ?: Long.MAX_VALUE,
        )
        pauseRewindOwner = null
        if (target == null || player == null || metadata == null) {
            play()
            return
        }
        resumePreparationPending = true
        val restartSeekState = seekState.takeIf { explicitTargetMs != null && seekOwner === player }
        if (explicitTargetMs != null) {
            // Retire an earlier pending seek, but show the real clock until zero is prepared.
            // A failed/cancelled reload must not leave the paused OSD at an unplayed zero.
            restartSeekState?.cancelPendingSeek(position)
            // A server may need time to prepare an earlier transcode segment. Do not briefly
            // continue the old position while the viewer has asked to start from the beginning.
            player.pause()
            tick()
        }
        val reopenGeneration = player.reopenGeneration()
        val stillCurrent = {
            val current = snapshot.value.metadata
            resumeRequestVersion == requestVersion && current != null && current.route == metadata.route &&
                current.source == metadata.source && current.mediaId == metadata.mediaId &&
                (handle !== player || player.reopenGeneration() == reopenGeneration)
        }
        val prepared: (Boolean) -> Unit = { success ->
            // Ordinary Play still resumes after a failed pause-rewind. Explicit restart must
            // reach the requested beginning; failure leaves the old position paused instead.
            val currentRequest = stillCurrent()
            if (resumeRequestVersion == requestVersion) {
                resumePreparationPending = false
                val mayPlay = currentRequest && (success || explicitTargetMs == null)
                if (handle === player && seekOwner === player && seekState === restartSeekState) {
                    if (mayPlay) restartSeekState?.followExternalSeek(target)
                    else restartSeekState?.cancelPendingSeek(resumeTimelinePosition(player, snapshot.value.metadata))
                }
                if (mayPlay) play() else {
                    clearPauseRewind()
                    tick()
                }
            }
        }
        when {
            metadata.isLive -> {
                val seek = com.ambient.tv.livetv.LiveTimeshift.resumeSeekHandler
                if (seek == null) play() else seek(target, stillCurrent, prepared)
            }
            source.resumeSeek != null -> source.resumeSeek.invoke(target, stillCurrent, prepared)
            else -> {
                // Decoder zero is not the title beginning when a server stream has an offset.
                if (explicitTargetMs != null && (target < metadata.timelineOffsetMs || !player.canSeekNow())) {
                    prepared(false)
                } else {
                    player.seekTo((target - metadata.timelineOffsetMs).coerceAtLeast(0L))
                    if (explicitTargetMs != null) prepared(true) else play()
                }
            }
        }
    }

    fun userToggle() {
        checkThread()
        if (skipPlaybackPreparation()) return
        if (DisplayPlaybackStartup.isWaiting(handle) || DisplaySwitchPlayIntent.isHeld(handle) || resumePreparationPending ||
            (handle?.wantsToPlay() ?: snapshot.value.wantsToPlay)) userPause() else userPlay()
    }

    /** Call when the user begins a seek, including an uncommitted timeline preview. */
    fun userSeek() {
        checkThread()
        // A seek is no Play/Pause decision: a start still held for the display mode keeps its
        // pending resume (cancelling it left the title paused at its new position).
        clearPauseRewind()
        clearUserEndSeek()
        externalSeekVersion++
        registerUserInteraction()
    }

    /** User seeks, including previews, invalidate late resume. Automatic sponsor skips do not. */
    var externalSeekVersion by mutableIntStateOf(0)
        private set

    /**
     * Generation of the item the user deliberately sought to the end of (last-chapter skip, seek
     * past EOF), else -1. The decoders only seek into the last 1.5 s and play that tail, which
     * looks like a jump back and can repeat on a keyframe-seeking backend; with this set the
     * session content finishes the item at once, like a real EOF. See [userEndSeekRequested].
     */
    private var userEndSeekGeneration by mutableStateOf(-1L)
    fun markUserEndSeek() {
        checkThread()
        val current = snapshot.value
        if (current.metadata == null || current.replacingSource) return
        userEndSeekGeneration = current.generation
        // Reported as watched to the end, like an autoplay hand-over.
        publishedSnapshot = current.copy(completedByNavigation = true)
    }
    /** Any later seek away from the end takes the request back. */
    fun clearUserEndSeek() {
        checkThread()
        if (userEndSeekGeneration == -1L) return
        val current = snapshot.value
        if (current.generation == userEndSeekGeneration && !current.replacingSource) {
            publishedSnapshot = current.copy(completedByNavigation = false)
        }
        userEndSeekGeneration = -1L
    }
    fun userEndSeekRequested(generation: Long): Boolean = userEndSeekGeneration == generation
    /** Committed decoder seeks (also background SponsorBlock), used to align the OSD clock. */
    var committedSeekVersion by mutableIntStateOf(0)
        private set
    var committedSeekPositionMs by mutableStateOf(0L)
        private set

    fun seekTo(positionMs: Long, automatic: Boolean = false) {
        checkThread()
        clearPauseRewind()
        if (!automatic) { externalSeekVersion++; clearUserEndSeek() }
        val metadata = snapshot.value.metadata
        val prefs = subtitlePreferences
        val youtube = metadata?.resumeState as? com.ambient.tv.youtube.YouTubePlayback
        val duration = metadata?.durationMs?.takeIf { it > 0L }
            ?: snapshot.value.status.durationMs
        val requested = positionMs.coerceAtLeast(0L)
        // The user's original timeline is never compressed. Redirect targets *inside* auto
        // ranges before asking any backend to seek, including DLNA/media-session/phone seeks.
        val target = if (!automatic && metadata?.sponsorSkipEnabled == true &&
            prefs?.youtubeSponsorBlockEnabled == true && youtube != null && !youtube.isLive) {
            sponsorBlockSeekTarget(requested, youtube.sponsorSegments, duration,
                prefs.youtubeSponsorBlockEffectiveModes,
                backward = requested < snapshot.value.status.positionMs)
        } else requested
        handle?.seekTo(target)
        if (handle != null && seekOwner === handle) {
            seekState?.followExternalSeek(target + (metadata?.timelineOffsetMs ?: 0L))
        }
        committedSeekPositionMs = target
        committedSeekVersion++
        tick()
    }

    fun shouldConfirmNextUp(limit: Int): Boolean = limit > 0 && consecutiveAutoAdvances >= limit
    fun recordAutomaticNextUp(candidate: NextUpCandidate, completed: Boolean = false) {
        consecutiveAutoAdvances++
        expectedNextUp = candidate.source to candidate.mediaId
        if (completed) publishedSnapshot = snapshot.value.copy(completedByNavigation = true)
    }
    fun recordManualNextUp(candidate: NextUpCandidate) {
        consecutiveAutoAdvances = 0
        expectedNextUp = candidate.source to candidate.mediaId
    }

    /**
     * [keepSleepTimer]: an internal stop (TVHeadend retry, server unreachable) that is followed by
     * a new start; the user's sleep timer survives it for [KEEP_TIMER_WINDOW_MS].
     */
    fun stop(preserveNextUpChain: Boolean = false, keepSleepTimer: Boolean = false) {
        audioRedirects.reset()
        checkThread()
        clearPauseRewind()
        com.ambient.tv.diagnostics.CrashBreadcrumbs.add("session",
            "stop backend=${snapshot.value.backend} live=${snapshot.value.metadata?.isLive} keepTimer=$keepSleepTimer")
        PlaybackOutputTransition.clear()
        VideoFrameHold.clear()
        if (keepSleepTimer || preserveNextUpChain) SleepSession.end(sleepTarget, keep = true) else SleepSession.end(sleepTarget)
        val previous = handle
        DisplayPlaybackStartup.clearFor(previous)
        DisplaySwitchPlayIntent.cancel(previous)
        subtitleReplacementIdentity = null
        appContext?.let { context ->
            runBestEffort { TitleVideoSettingsStore.capture(context, snapshot.value.metadata, previous, videoSettingsOverride) }
        }
        // The next start of any title compares "changed in this session" against what is stored then.
        TitleVideoSettingsStore.endSession()
        if (previous != null) completed.addLast(completedSnapshot(snapshot.value, previous.status()))
        // Stop publishes the idle snapshot before release; keep optional work excluded
        // until the synchronous teardown has returned.
        val browseLease = if (previous != null) com.ambient.tv.data.browse.BrowseWorkBudget.enterSession(
            com.ambient.tv.data.browse.BrowseSessionKind.PLAYBACK_TRANSITION,
        ) else null
        try {
        previous?.detachVideoOutput()
        // Invalidate before release; synchronous callbacks cannot revive the old owner.
        handle = null
        identity = null
        mutableVideoPresentation.value = VideoPresentation()
        videoSettingsOverride = null
        publishedSnapshot = Snapshot(generation = ++generation)
        if (!preserveNextUpChain) {
            consecutiveAutoAdvances = 0
            expectedNextUp = null
        }
        previous?.release()
        } finally {
            browseLease?.close()
        }
    }

    fun takeCompleted(): List<Snapshot> = buildList {
        while (completed.isNotEmpty()) add(completed.removeFirst())
    }
}

/**
 * startForegroundService() throws ForegroundServiceStartNotAllowedException (an
 * IllegalStateException) from the background on Android 12+, and SecurityException on some
 * vendor builds. Neither may take down playback; returns false when refused.
 */
internal fun startForegroundServiceSafely(start: () -> Unit, blocked: (Throwable) -> Unit): Boolean = try {
    start()
    true
} catch (error: IllegalStateException) {
    blocked(error)
    false
} catch (error: SecurityException) {
    blocked(error)
    false
}
