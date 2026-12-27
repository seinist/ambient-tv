@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ambient.tv.ui.player

import com.ambient.tv.ui.display.SdrToHdrUnavailableReason
import androidx.media3.common.Player
import androidx.media3.common.C
import android.view.SurfaceView
import android.view.SurfaceHolder
import android.os.SystemClock
import androidx.media3.exoplayer.analytics.AnalyticsListener
import com.ambient.tv.ui.display.SdrToHdrRequest
import com.ambient.tv.ui.display.SdrToHdrStatus
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.DecoderCounters
import androidx.media3.ui.AspectRatioFrameLayout
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

class Media3PlaybackHandle(
    val player: ExoPlayer,
    /** The next MPV/VLC/Media3 player waits until this player released its stream. */
    private val joinsReleaseGate: Boolean = false,
    /** Built with deferred prepare: the previous player still closes ([previousReleaseSettled]). */
    waitingForPreviousRelease: Boolean = false,
) : PlaybackHandle, VideoPresentationTarget, FrameStepTarget {
    @Volatile var waitingForPreviousRelease = waitingForPreviousRelease
        private set

    private var releaseWaitError: String? = null

    internal fun previousReleaseTimedOut(message: String) {
        if (!released && waitingForPreviousRelease) releaseWaitError = message
    }

    /** The previous player closed: open the stream now, exactly once. */
    fun previousReleaseSettled() {
        if (!waitingForPreviousRelease) return
        waitingForPreviousRelease = false
        releaseWaitError = null
        if (!released && player.playbackState == Player.STATE_IDLE) player.prepare()
    }

    /**
     * Media3 only reads side-loaded subtitles when the item is prepared, so a subtitle found during
     * playback re-prepares the same item at the current position with it marked as default.
     */
    fun addExternalSubtitle(track: com.ambient.tv.domain.model.MediaTrack) {
        if (released) return
        val current = player.currentMediaItem ?: return
        val config = PlaybackEngineFactory.externalSubtitleConfiguration(track.copy(selected = true)) ?: return
        val existing = current.localConfiguration?.subtitleConfigurations.orEmpty()
            .filterNot { it.uri == config.uri }
            .map { it.buildUpon().setSelectionFlags(it.selectionFlags and C.SELECTION_FLAG_DEFAULT.inv()).build() }
        val position = player.currentPosition
        val playing = player.playWhenReady
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_TEXT).setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .setPreferredTextLanguage(track.languageCode ?: track.language).build()
        player.setMediaItem(current.buildUpon().setSubtitleConfigurations(existing + config).build(), position)
        player.playWhenReady = playing
        if (!waitingForPreviousRelease) player.prepare()
    }

    private var surfaceView: SurfaceView? = null
    // Analytics callbacks and holder lifecycle run on the application looper.
    private var hdrFrameRendered = false
    private var hdrSurfaceSinceMs = 0L
    private fun resetHdrFrameEvidence() {
        hdrFrameRendered = false
        hdrSurfaceSinceMs = SystemClock.elapsedRealtime()
    }
    private val hdrSurfaceCallback = object : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) {
            if (surfaceView?.holder === holder) {
                uiVideoCounterCache.clear()
                resetHdrFrameEvidence()
            }
        }
        override fun surfaceDestroyed(holder: SurfaceHolder) {
            if (surfaceView?.holder === holder) {
                uiVideoCounterCache.clear()
                resetHdrFrameEvidence()
            }
        }
        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit
    }
    private val hdrFrameEvidence = object : AnalyticsListener {
        override fun onRenderedFirstFrame(eventTime: AnalyticsListener.EventTime, output: Any, renderTimeMs: Long) {
            val surface = surfaceView?.holder?.surface ?: return
            if (surface.isValid && output === surface && renderTimeMs >= hdrSurfaceSinceMs) hdrFrameRendered = true
        }
    }
    private var released = false
    internal var isRetiring = false
        private set
    private var terminalDetachFailure: Throwable? = null
    private var frameDropGeneration = 0
    private var frameDropCounters: DecoderCounters? = null
    private val uiVideoCounterCache = Media3UiVideoCounterCache()
    private var audioSyncCounters: DecoderCounters? = null
    private val frameTimeline = Media3AudioProcessing.session(player)?.media3Frames ?: Media3FrameTimeline()
    private var frameStepCursorUs: Long? = null
    private val frameListener = androidx.media3.exoplayer.video.VideoFrameMetadataListener { ptsUs, _, _, _ ->
        frameTimeline.presentedFromOutput(ptsUs)
    }

    /** A polling window must not bridge a short seek, pause or decoder replacement. */
    internal fun frameDropSampleGeneration(): Int =
        syncFrameDropCounters(if (released) null else player.videoDecoderCounters)

    private fun syncFrameDropCounters(counters: DecoderCounters?): Int {
        if (frameDropCounters !== counters) {
            frameDropCounters = counters
            frameDropGeneration++
            uiVideoCounterCache.clear()
        }
        return frameDropGeneration
    }

    /** Optional UI diagnostics only. Safety checks deliberately take independent fresh reads. */
    internal fun readUiVideoCounters(allowReuse: Boolean = true): Media3UiVideoCounterSample? {
        if (released) return null
        val counters = player.videoDecoderCounters
        val generation = syncFrameDropCounters(counters)
        if (counters == null) return null
        return uiVideoCounterCache.read(counters, generation, SystemClock::elapsedRealtime, allowReuse) {
            captureMedia3UiVideoCounters(counters)
        }
    }

    internal fun sampleUiFrameDrops(): FrameDropReading {
        if (released) return FrameDropReading(
            realtimeMs = SystemClock.elapsedRealtime(), generation = frameDropSampleGeneration(),
        )
        val status = status()
        // FPS history needs its own fresh timestamp: a 50 ms older Nerd sample could
        // shorten a 500 ms interval below frameDropWindow's minimum.
        val sample = readUiVideoCounters(allowReuse = false) ?: return FrameDropReading(
            realtimeMs = SystemClock.elapsedRealtime(), generation = frameDropSampleGeneration(),
        )
        return FrameDropReading(
            dropped = sample.counters.dropped.toLong(),
            rendered = sample.counters.rendered.toLong(),
            positionMs = status.positionMs,
            playing = status.playing && !status.ended && status.error == null,
            fps = player.videoFormat?.frameRate?.toDouble(),
            speed = player.playbackParameters.speed.toDouble(),
            realtimeMs = sample.sampledAtMs,
            generation = sample.generation,
        )
    }

    override val usesRendererScaling: Boolean
        get() = !released && Media3ImageProcessing.rendererScalingRequested(player)
    private var outputError: String? = null
    private val missingVideoProgress = MissingVideoProgress()
    private var missingVideoCounter: Int? = null
    private var missingVideoEpoch = -1
    internal var expectedVideoFailed = false
        private set
    private var expectedVideoFailurePlayIntent = false

    /** Service tick also runs with the OSD or player screen absent; never inspect a detached surface. */
    internal fun checkExpectedVideo(expectVideo: Boolean) {
        if (expectedVideoFailed) return
        if (!expectVideo || released || waitingForPreviousRelease || !player.isPlaying ||
            player.playbackState != Player.STATE_READY || surfaceView?.holder?.surface?.isValid != true ||
            C.TRACK_TYPE_VIDEO in player.trackSelectionParameters.disabledTrackTypes || PlaybackOutputTransition.active()) {
            missingVideoProgress.reset()
            missingVideoCounter = null
            return
        }
        val epoch = frameDropSampleGeneration()
        if (missingVideoEpoch != epoch) { missingVideoEpoch = epoch; missingVideoCounter = null }
        val frames = player.videoDecoderCounters?.also { it.ensureUpdated() }?.renderedOutputBufferCount
        val missing = if (media3HasUnsupportedVideo(player.currentTracks, false, expectVideo = true)) true
            else frames?.let { it == 0 || it == missingVideoCounter }
        missingVideoCounter = frames
        if (missingVideoProgress.observe(android.os.SystemClock.elapsedRealtime(), player.currentPosition, epoch.toLong(), missing)) {
            expectedVideoFailurePlayIntent = player.playWhenReady
            expectedVideoFailed = true
            player.pause()
        }
    }
    private val hdrOutput = SdrHdrSurfaceOutput(
        disconnect = { if (!released) player.clearVideoSurface() },
        routeInput = { if (!released) player.setVideoSurface(it) },
        restore = { if (!released) player.setVideoSurfaceView(it) },
        unsafeRestore = {
            if (!released) {
                outputError = surfaceView?.context?.getString(com.ambient.tv.R.string.sdr_to_hdr_restore_failed)
                player.pause()
                player.clearVideoSurface()
            }
        },
    )
    private val conversionListener = object : Player.Listener {
        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            frameDropGeneration++
            // A step seek retains neighboring timestamps; any other seek/period transition
            // invalidates the history, including a seek issued outside this handle.
            val expected = frameStepCursorUs
            if (reason != Player.DISCONTINUITY_REASON_SEEK ||
                expected == null || kotlin.math.abs(newPosition.positionMs - expected / 1000L) > 1L) {
                frameStepCursorUs = null
                frameTimeline.clear()
            } else frameTimeline.invalidatePending()
            hdrOutput.discontinuity()
        }
        override fun onMediaItemTransition(mediaItem: androidx.media3.common.MediaItem?, reason: Int) {
            frameDropGeneration++
            uiVideoCounterCache.clear()
            resetHdrFrameEvidence()
            frameStepCursorUs = null
            frameTimeline.clear()
        }
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isPlaying && frameStepCursorUs != null) {
                frameStepCursorUs = null
                frameTimeline.clear()
            }
            frameDropGeneration++
            hdrOutput.discontinuity()
        }
        override fun onPlaybackStateChanged(playbackState: Int) {
            frameDropGeneration++
            if (playbackState == Player.STATE_IDLE || playbackState == Player.STATE_ENDED) resetHdrFrameEvidence()
        }
        override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
            uiVideoCounterCache.clear()
            if (!tracks.isTypeSelected(C.TRACK_TYPE_VIDEO)) resetHdrFrameEvidence()
        }
    }
    init {
        handles[player] = WeakReference(this)
        player.addListener(conversionListener)
        player.addAnalyticsListener(hdrFrameEvidence)
        player.setVideoFrameMetadataListener(frameListener)
    }
    internal fun attachVideoView(view: SurfaceView) {
        if (isRetiring) return
        if (surfaceView !== view) {
            surfaceView?.holder?.removeCallback(hdrSurfaceCallback)
            uiVideoCounterCache.clear()
            resetHdrFrameEvidence()
            surfaceView = view
            view.holder.addCallback(hdrSurfaceCallback)
        }
        hdrOutput.attach(view)
    }
    internal fun detachVideoView(view: SurfaceView?) {
        if (surfaceView !== view) return
        surfaceView?.holder?.removeCallback(hdrSurfaceCallback)
        surfaceView = null
        uiVideoCounterCache.clear()
        resetHdrFrameEvidence()
        frameStepCursorUs = null
        frameTimeline.clear()
        hdrOutput.detach()
    }
    override fun updateSdrToHdr(request: SdrToHdrRequest?): SdrToHdrStatus {
        if (request == null || released) return hdrOutput.update(request, false, 0, 0, 0f)
        val format = player.videoFormat
        val state = player.playbackState
        // Start only while frames flow; a confirmed session survives pause, seek and rebuffering
        // so the TV does not resync HDMI to SDR and back around each of them.
        val running = (state == Player.STATE_READY && player.isPlaying) ||
            (hdrOutput.active && (state == Player.STATE_READY || state == Player.STATE_BUFFERING))
        val eligible = !released && outputError == null && running &&
            player.playerError == null && media3ImageEffectsAllowed(format) &&
            media3SdrToHdrColorSpace(format?.colorInfo?.colorSpace) && format?.rotationDegrees == 0 &&
            !Media3ImageProcessing.gpuInitialized(player) &&
            surfaceView?.context?.let { !reducedVideoEffects(it) } == true
        return hdrOutput.update(request, eligible, format?.width ?: 0, format?.height ?: 0, format?.frameRate ?: 0f,
            playing = state == Player.STATE_READY && player.isPlaying && !PlaybackOutputTransition.active())
    }
    override fun uiHdrStandard(): HdrStandard? {
        if (released || waitingForPreviousRelease || player.playerError != null ||
            outputError != null || expectedVideoFailed ||
            C.TRACK_TYPE_VIDEO in player.trackSelectionParameters.disabledTrackTypes ||
            !player.currentTracks.isTypeSelected(C.TRACK_TYPE_VIDEO)) return null
        val surface = surfaceView?.holder?.surface?.takeIf { it.isValid } ?: return null
        val state = player.playbackState
        if (state != Player.STATE_READY && state != Player.STATE_BUFFERING) return null
        // The app conversion path confirms a submitted PQ frame itself.
        if (hdrOutput.active) return HdrStandard.HDR10
        if (!hdrFrameRendered || hdrOutput.ownsSurface) return null
        val probe = com.ambient.tv.ui.player.backend.VulkanNativeProbe
        if (!probe.available) return null
        val dataSpace = runCatching { probe.dataSpace(surface) }.getOrDefault(0)
        // The runtime Format describes INPUT. A stale producer tag cannot override
        // a known SDR source during an adaptive or media item transition.
        val source = HdrSupport.sourceStandard(player.videoFormat) ?: return null
        return compatibleHdrTransfer(source, hdrSurfaceTransferStandard(dataSpace))
    }
    override fun sdrToHdrPath(): com.ambient.tv.ui.display.SdrToHdrPath {
        val format = player.videoFormat
        val reduced = surfaceView?.context?.let { reducedVideoEffects(it) } == true
        val reason = when {
            released || format == null -> SdrToHdrUnavailableReason.NOT_READY
            outputError != null || player.playerError != null -> SdrToHdrUnavailableReason.OUTPUT_FAILED
            reduced -> SdrToHdrUnavailableReason.REDUCED_EFFECTS
            !media3ImageEffectsAllowed(format) || !media3SdrToHdrColorSpace(format.colorInfo?.colorSpace) -> SdrToHdrUnavailableReason.SOURCE_NOT_SDR
            format.rotationDegrees != 0 || Media3ImageProcessing.gpuInitialized(player) -> SdrToHdrUnavailableReason.FILTER_CONFLICT
            hdrOutput.unavailableReason != null -> hdrOutput.unavailableReason
            surfaceView?.holder?.surfaceFrame == null -> SdrToHdrUnavailableReason.NOT_READY
            surfaceView?.holder?.surfaceFrame?.let { !sdrHdrSizeAllowed(it.width(), it.height(), format.frameRate) } == true -> SdrToHdrUnavailableReason.FRAME_BUDGET
            else -> null
        }
        return com.ambient.tv.ui.display.SdrToHdrPath(
            kind = com.ambient.tv.ui.display.SdrToHdrPlayerKind.MEDIA3,
            width = format?.width ?: 0, height = format?.height ?: 0, fps = format?.frameRate ?: 0f,
            blocked = reason != null, reason = reason,
        )
    }
    private val mutableVideoPresentation = MutableStateFlow(VideoPresentation())
    val videoPresentation = mutableVideoPresentation.asStateFlow()

    fun setVideoPresentation(resizeMode: Int, aspectRatio: Float?, zoom: Float, panX: Float = 0f, panY: Float = 0f) {
        BackgroundPlaybackSession.setVideoPresentation(VideoPresentation(resizeMode, aspectRatio, zoom, panX, panY))
    }
    override fun applyVideoPresentation(presentation: VideoPresentation) {
        mutableVideoPresentation.value = presentation
    }
    override fun status() = PlaybackStatus(
        positionMs = player.currentPosition.coerceAtLeast(0),
        durationMs = player.duration.coerceAtLeast(0),
        playing = player.isPlaying,
        ended = player.playbackState == Player.STATE_ENDED,
        error = releaseWaitError ?: outputError ?: if (expectedVideoFailed)
            surfaceView?.context?.getString(com.ambient.tv.R.string.player_error_video_decoder) ?: "Video decoder failed"
        else player.playerError?.localizedMessage,
    )
    internal fun liveSyncSample(): LiveSyncSample? {
        if (released || waitingForPreviousRelease || !player.isPlaying || player.playbackState != Player.STATE_READY ||
            surfaceView?.holder?.surface?.isValid != true ||
            player.playerError != null || !player.currentTracks.isTypeSelected(C.TRACK_TYPE_VIDEO) ||
            !player.currentTracks.isTypeSelected(C.TRACK_TYPE_AUDIO)) return null
        val counters = player.videoDecoderCounters ?: return null
        counters.ensureUpdated()
        val audio = player.audioDecoderCounters
        if (audio !== audioSyncCounters) {
            audioSyncCounters = audio
            frameDropGeneration++
        }
        audio?.ensureUpdated()
        return LiveSyncSample(android.os.SystemClock.elapsedRealtime(), player.currentPosition,
            frameDropSampleGeneration(), renderedFrames = counters.renderedOutputBufferCount.toLong(),
            // Passthrough/unsupported counters may remain at zero; zero is not evidence.
            audioBuffers = audio?.renderedOutputBufferCount?.toLong()?.takeIf { it > 0L })
    }

    /** Reprepare the same source, flushing both decoders. A local buffer keeps its wall-clock position. */
    internal fun reopenForLiveSync(): Boolean {
        if (liveSyncSample() == null) return false
        val item = player.currentMediaItem ?: return false
        if (!player.reopenTimeshiftKeepingPosition("media3-live-resync")) player.setMediaItem(item)
        player.prepare()
        player.playWhenReady = true
        return true
    }

    override fun wantsToPlay(): Boolean = player.playWhenReady && player.playbackState != Player.STATE_ENDED
    override fun requestedPlayIntent(): Boolean = expectedVideoFailurePlayIntent || wantsToPlay()
    override fun canSeekNow(): Boolean = player.isCurrentMediaItemSeekable
    override fun play() {
        if (expectedVideoFailed) return // requires a fresh decoder, not audio-only resume
        if (frameStepCursorUs != null) frameTimeline.clear()
        frameStepCursorUs = null
        if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
        if (media3PrepareNow(player.playbackState == Player.STATE_IDLE, waitingForPreviousRelease)) player.prepare()
        player.play()
    }
    override fun pause() { expectedVideoFailurePlayIntent = false; player.pause() }
    /** Use known presentation timestamps for VFR; unknown frames use the nominal cadence. */
    override fun stepFrame(forward: Boolean) {
        // Ad positions are not content positions. ExoPlayer may ignore seeks in an ad;
        // retaining an advanced frame cursor in that case would corrupt the next content step.
        if (released || waitingForPreviousRelease || !player.isCurrentMediaItemSeekable || player.isPlayingAd) return
        player.pause()
        val fps = player.videoFormat?.frameRate?.takeIf { it.isFinite() && it > 1f } ?: (1000f / DEFAULT_FRAME_MS)
        val duration = player.duration.takeIf { it != C.TIME_UNSET } ?: 0L
        val timeline = player.currentTimeline
        val knownTimeline = !player.isCurrentMediaItemLive && !timeline.isEmpty &&
            !hdrOutput.active && !Media3ImageProcessing.gpuInitialized(player) &&
            timeline.getWindow(player.currentMediaItemIndex, androidx.media3.common.Timeline.Window()).let { window ->
                window.firstPeriodIndex == window.lastPeriodIndex &&
                    timeline.getPeriod(window.firstPeriodIndex, androidx.media3.common.Timeline.Period()).positionInWindowUs == 0L
            }
        val positionUs = player.currentPosition.coerceAtLeast(0L) * 1000L
        val anchor = frameStepCursorUs ?: if (knownTimeline) frameTimeline.anchor(positionUs) else positionUs
        val candidate = if (knownTimeline) frameTimeline.neighbor(anchor, forward) else null
        val plan = media3FrameStepPlan(anchor, candidate, duration, forward, fps, player.isCurrentMediaItemLive)
        // Do not issue a redundant decoder flush at the first/last picture or for
        // timestamps that the millisecond seek API cannot distinguish.
        if (forward && plan.targetMs <= anchor / 1000L || !forward && plan.targetMs >= anchor / 1000L) return
        frameStepCursorUs = plan.cursorUs
        val resetTicket = frameTimeline.expectRendererReset(retainHistory = true)
        if (!Media3ResumePrimer.retarget(player, plan.targetMs)) {
            // Scrubbing/fast seek parameters must not move this request to a sync sample.
            val previous = player.seekParameters
            player.setSeekParameters(androidx.media3.exoplayer.SeekParameters.EXACT)
            try {
                if (!player.seekToPlaybackPosition(plan.targetMs)) {
                    frameStepCursorUs = null
                    frameTimeline.cancelExpectedReset(resetTicket)
                }
            } finally { player.setSeekParameters(previous) }
        }
    }
    private var outputMuteVolume: Float? = null
    override fun setOutputMuted(muted: Boolean) {
        if (muted) {
            if (outputMuteVolume == null) outputMuteVolume = player.volume
            player.volume = 0f
        } else {
            outputMuteVolume?.let { player.volume = it }
            outputMuteVolume = null
        }
    }
    override fun seekTo(positionMs: Long) {
        frameStepCursorUs = null
        val resetTicket = frameTimeline.expectRendererReset(retainHistory = false)
        if (!Media3ResumePrimer.retarget(player, positionMs) && !player.seekToPlaybackPosition(positionMs))
            frameTimeline.cancelExpectedReset(resetTicket)
    }
    override fun restoreAfterRendererSwitch(positionMs: Long, playWhenReady: Boolean, isLive: Boolean) {
        if (!isLive) seekTo(positionMs.coerceAtLeast(0L))
        player.playWhenReady = playWhenReady
        if (media3PrepareNow(player.playbackState == Player.STATE_IDLE, waitingForPreviousRelease)) player.prepare()
    }
    override fun detachVideoOutput() {
        // BackgroundPlaybackSession detaches before release. A second blocking clear
        // can cost another surface timeout on the same stuck playback thread.
        if (isRetiring) return
        isRetiring = true
        fun attempt(action: () -> Unit) {
            try { action() } catch (error: Throwable) {
                val previous = terminalDetachFailure
                if (previous == null) terminalDetachFailure = error
                else if (previous !== error) previous.addSuppressed(error)
            }
        }
        // Do not abandon release if an ancillary view/surface detach throws.
        attempt { detachVideoView(surfaceView) }
        // The player is about to be released, not reused. A known no-progress
        // failure may have wedged its playback thread; avoid an additional
        // synchronous surface-detach wait before the actual release handshake.
        attempt { if (!media3NoProgressTimeout(player.playerError)) player.clearVideoSurface() }
    }
    override fun release() {
        if (released) return
        com.ambient.tv.diagnostics.CrashBreadcrumbs.add("media3", "release")
        val gateRelease = if (joinsReleaseGate) com.ambient.tv.ui.player.backend.nativeAudioReleases.beginRelease() else null
        var failure: Throwable? = null
        fun cleanup(action: () -> Unit) {
            try { action() } catch (error: Throwable) {
                val previous = failure
                if (previous == null) failure = error else if (previous !== error) previous.addSuppressed(error)
            }
        }
        cleanup { detachVideoOutput() }
        terminalDetachFailure?.let { detached ->
            val previous = failure
            if (previous == null) failure = detached
            else if (previous !== detached) previous.addSuppressed(detached)
        }
        released = true
        uiVideoCounterCache.clear()
        frameDropGeneration++
        frameDropCounters = null
        cleanup { Media3GaplessQueue.released(player) }
        cleanup { Media3ResumePrimer.release(player) }
        cleanup { player.removeListener(conversionListener) }
        cleanup { player.removeAnalyticsListener(hdrFrameEvidence) }
        cleanup { player.clearVideoFrameMetadataListener(frameListener) }
        frameTimeline.clear()
        cleanup { hdrOutput.release() }
        handles.remove(player)
        cleanup { Media3ImageProcessing.release(player) }
        cleanup { Media3AudioProcessing.release(player) }
        // release() stops and clears the playlist itself. Do not enqueue additional
        // playlist/decoder transitions behind a stalled effect or codec thread.
        // Even a failed ancillary cleanup must not strand the decoder or release gate.
        val nativeFailure = releaseMedia3WithEvidence(
            register = { onTimeout ->
                player.addListener(object : Player.Listener {
                    override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                        if (error.errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_TIMEOUT)
                            onTimeout(error)
                    }
                })
            },
            release = { player.release() },
        )
        if (nativeFailure == null) gateRelease?.complete(Unit)
        else {
            // As in the partial-construction failure path, retain the native owner and
            // fail closed; a timeout is not proof that its codec/surface was retired.
            com.ambient.tv.ui.player.backend.MpvRetainedOwners.retain(this)
            gateRelease?.completeExceptionally(com.ambient.tv.ui.player.backend.NativeOutputReleaseUncertain(nativeFailure))
        }
        val error = nativeFailure ?: failure
        if (error != null) {
            timber.log.Timber.e(error, "Media3 release encountered a cleanup failure")
            if (error is Error) throw error
        }
    }
    companion object {
        private val handles = WeakHashMap<ExoPlayer, WeakReference<Media3PlaybackHandle>>()
        internal fun forPlayer(player: ExoPlayer): Media3PlaybackHandle? = handles[player]?.get()
    }
}


/** Copy the optional UI fields once after Media3 publishes its decoder counters. */
internal fun captureMedia3UiVideoCounters(counters: DecoderCounters): Media3UiVideoCounters {
    counters.ensureUpdated()
    return Media3UiVideoCounters(
        rendered = counters.renderedOutputBufferCount,
        dropped = counters.droppedBufferCount,
        skipped = counters.skippedOutputBufferCount,
        maxConsecutiveDropped = counters.maxConsecutiveDroppedBufferCount,
        decoderInitCount = counters.decoderInitCount,
        processingOffsetUs = counters.totalVideoFrameProcessingOffsetUs,
        processingOffsetCount = counters.videoFrameProcessingOffsetCount,
    )
}

/** Media3 1.11.1 reports an internal release timeout synchronously via
 * Player.Listener.onPlayerError and then returns normally. Never infer
 * native retirement from that normal return alone. If listener installation
 * fails, still release, but treat the ownership evidence as uncertain. */
internal fun releaseMedia3WithEvidence(
    register: ((Throwable) -> Unit) -> Unit,
    release: () -> Unit,
): Throwable? {
    var reported: Throwable? = null
    val registrationFailure = runCatching { register { reported = it } }.exceptionOrNull()
    val releaseFailure = runCatching(release).exceptionOrNull()
    return releaseFailure ?: reported ?: registrationFailure
}

/**
 * Same SDR primaries as MPV: BT.709 and BT.601 (SD/DVB/DVD). The GL pass reads the exact
 * primaries from the frame's dataspace; unspecified colour info is never guessed.
 */
internal fun media3SdrToHdrColorSpace(colorSpace: Int?): Boolean =
    colorSpace == C.COLOR_SPACE_BT709 || colorSpace == C.COLOR_SPACE_BT601
