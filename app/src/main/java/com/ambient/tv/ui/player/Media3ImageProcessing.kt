@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ambient.tv.ui.player

import android.content.Context
import android.os.Build
import android.os.Handler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import androidx.compose.runtime.*
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.effect.Brightness
import androidx.media3.effect.Contrast
import androidx.media3.effect.HslAdjustment
import androidx.media3.effect.LanczosResample
import androidx.media3.effect.GlEffect
import com.ambient.tv.data.local.Media3ImageOptions
import com.ambient.tv.ui.player.backend.effectiveMedia3ImageOptions
import com.ambient.tv.ui.player.backend.media3ImageOptionsAfterOverload
import com.ambient.tv.ui.player.backend.media3RenderOverloaded
import com.ambient.tv.ui.player.backend.mpvRenderSampleSeconds
import java.lang.ref.WeakReference
import java.util.WeakHashMap

internal enum class Media3ImageSourceRestriction { UNKNOWN_VIDEO, DRM, DOLBY_VISION, HDR, UNKNOWN_COLOR }

/** One source policy for both the running chain and the reason shown by the filter panel. */
internal fun media3ImageEffectsRestriction(
    format: Format?,
    declaredDolbyVision: Boolean = false,
): Media3ImageSourceRestriction? {
    // A decoder may report only the base layer. Do not lose the source's DV protection.
    if (declaredDolbyVision) return Media3ImageSourceRestriction.DOLBY_VISION
    format ?: return Media3ImageSourceRestriction.UNKNOWN_VIDEO
    if (format.drmInitData != null || format.cryptoType != C.CRYPTO_TYPE_NONE) return Media3ImageSourceRestriction.DRM
    if (RendererCapabilityPolicy.isDolbyVision(format.codecs, format.sampleMimeType, null)) {
        return Media3ImageSourceRestriction.DOLBY_VISION
    }
    // Fail closed when the stream does not identify itself as SDR, unless the codec profile
    // cannot carry HDR without saying so (most H.264 and 8-bit encodes write no colour info).
    val transfer = format.colorInfo?.colorTransfer?.takeIf { it != Format.NO_VALUE }
    if (media3TransferIsSdr(transfer) || transfer == null && media3UnsignalledIsSdr(format.sampleMimeType, format.codecs)) return null
    return if (transfer == C.COLOR_TRANSFER_ST2084 || transfer == C.COLOR_TRANSFER_HLG)
        Media3ImageSourceRestriction.HDR else Media3ImageSourceRestriction.UNKNOWN_COLOR
}

/** Remains SDR-only: the same predicate also guards the separate SDR-to-HDR conversion path. */
internal fun media3ImageEffectsAllowed(format: Format?): Boolean = media3ImageEffectsRestriction(format) == null

/**
 * Streams without a transfer characteristic that are SDR in practice: AVC, MPEG-2/4, VC-1 and the
 * 8-bit profiles of HEVC (Main), VP9 (profile 0) and AV1. HDR10 and HLG always signal their
 * transfer; an unsignalled 10-bit HEVC/VP9/AV1 stream stays fail-closed.
 */
internal fun media3UnsignalledIsSdr(mimeType: String?, codecs: String?): Boolean {
    val codec = codecs?.split(',')?.map { it.trim().lowercase() }?.firstOrNull { it.isNotEmpty() }.orEmpty()
    return when (mimeType) {
        MimeTypes.VIDEO_H264, MimeTypes.VIDEO_MPEG2, MimeTypes.VIDEO_MP4V, MimeTypes.VIDEO_VC1, MimeTypes.VIDEO_H263 -> true
        MimeTypes.VIDEO_H265 -> codec.startsWith("hvc1.1.") || codec.startsWith("hev1.1.")
        MimeTypes.VIDEO_VP9 -> codec.startsWith("vp09.00.")
        MimeTypes.VIDEO_AV1 -> codec.split('.').getOrNull(3) == "08"
        else -> false
    }
}

/** Whether a playback error comes from the video effect chain (shader, GPU feature, frame processor). */
internal fun media3EffectFailure(errorCode: Int, error: Throwable?): Boolean =
    errorCode == PlaybackException.ERROR_CODE_VIDEO_FRAME_PROCESSING_FAILED ||
        errorCode == PlaybackException.ERROR_CODE_VIDEO_FRAME_PROCESSOR_INIT_FAILED ||
        generateSequence(error) { it.cause }.any { it is VideoFrameProcessingException } ||
        (errorCode == PlaybackException.ERROR_CODE_TIMEOUT && media3NoProgressTimeout(error))

/** sRGB and gamma 2.2 are SDR transfers too; unknown/absent transfer stays fail-closed. */
internal fun media3TransferIsSdr(transfer: Int?): Boolean =
    transfer == C.COLOR_TRANSFER_SDR || transfer == C.COLOR_TRANSFER_SRGB || transfer == C.COLOR_TRANSFER_GAMMA_2_2

/** One state per player, including while its full-screen UI is detached for the mini-player.
 * Values hold only weak player references so the registry cannot retain released decoders.
 */
@UnstableApi
/** Steady seconds before the dropped-buffer baseline is taken, like MPV's normal warm-up. */
private const val MEDIA3_RENDER_WARMUP_SECONDS = 3

internal class Media3ImageProcessing private constructor(context: Context, player: ExoPlayer) {
    val gpuEffectsSupported = media3GpuEffectsSupported(
        Build.MANUFACTURER, Build.VERSION.SDK_INT, Build.DEVICE, android.os.Process.is64Bit(),
    )
    private val appContext = context.applicationContext
    internal val processingGuard = PlaybackProcessingGuard.Session(context, "media3")
    private val playerRef = WeakReference(player)
    private val handler = Handler(player.applicationLooper)
    private val watchdogScope = CoroutineScope(SupervisorJob() + handler.asCoroutineDispatcher("media3-watchdog"))
    private var reducedEffects = reducedVideoEffects(context)
    private var format: Format? = player.videoFormat
    var sourceRenderSize by mutableStateOf(format?.let {
        media3SourceRenderSize(it.width, it.height, it.pixelWidthHeightRatio, it.rotationDegrees)
    })
        private set
    private val renderGeometry = Media3RenderGeometry()
    // Shader destinations and GPU budgets always use the confirmed surface, never a prediction.
    private val outputWidth: Int get() = renderGeometry.confirmedSurface?.first ?: 0
    private val outputHeight: Int get() = renderGeometry.confirmedSurface?.second ?: 0
    /** Scaler key the chain really upscales with; null while the display path scales. */
    private var scalerInChain: String? = null
    private var applied: Media3EffectiveChainKey? = null
    private val chainPlanning = Media3ChainPlanningCache()
    private var updatePosted = false
    private var released = false
    /** Set by a settings change (user or Sparsam); format and surface changes leave it false. */
    private var userChangePending = false
    var options by mutableStateOf(videoImagePreferences(context).media3ImageOptions)
        private set
    private val automaticOptions = AutomaticProfileValue(options)
    internal fun restoreAutomaticOptions(next: Media3ImageOptions) {
        automaticOptions.apply(options, next) { value ->
            val normalized = value.normalized()
            if (normalized != options) {
                // Automatic title/resolution refinement is not a settings interaction. Marking it
                // as one forces the "remove last effect" path through stop()/prepare(), which can
                // produce a second startup spinner after the first frame already appeared.
                // Automatic refinement must not re-enable a failed effect chain.
                options = normalized
                scheduleUpdate()
            }
            options
        }
    }
    var saveDefaults by mutableStateOf(false)
    var effectsActive by mutableStateOf(false)
        private set
    var sourceRestriction by mutableStateOf(media3ImageEffectsRestriction(player.videoFormat))
        private set
    /** True only while the current track is SDR and Media3 will actually run the effect chain. */
    var sdrEffectsAllowed by mutableStateOf(media3ImageEffectsAllowed(player.videoFormat))
        private set
    /** Preserve the display resolution as soon as the eligible processing path is requested. */
    var rendererScalingRequested by mutableStateOf(false)
        private set
    var explicitUpscalerRequested by mutableStateOf(false)
        private set
    var scaleRelation by mutableStateOf(VideoScaleRelation.UNKNOWN)
        private set
    /** Deband, sharpening or a heavy scaler is configured but skipped: the video is above the GPU budget. */
    var filtersOverBudget by mutableStateOf(false)
        private set
    /** Explain each omitted filter independently, including its actual processing workload. */
    var filterBudgetExclusions by mutableStateOf(emptyList<Media3FilterBudgetExclusion>())
        private set
    var effectReductions by mutableStateOf(emptyList<Media3EffectReduction>())
        private set
    /** The scaler which really provides sharpening; a requested NIS fallback does not count. */
    var integratedSharpening by mutableStateOf<String?>(null)
        private set
    // Media3 retains its video sink after setVideoEffects(emptyList()). Do not describe
    // an empty chain as direct output: direct output returns with the next player instance.
    var gpuPipelineInitialized by mutableStateOf(false)
        private set
    /**
     * The effect chain failed on this device (a shader that does not compile, a missing GPU
     * feature): playback continues without effects until the settings change.
     */
    var effectsFailed by mutableStateOf(false)
        private set

    val hasConfiguredEffects: Boolean
        get() = media3EffectPlan(options, upscaling = true).isNotEmpty()

    /** Set after the effect chain drops too many output buffers; playback pauses for the dialog. */
    var renderOverloaded by mutableStateOf(false)
        private set
    var overloadDropPercent: Double? = null
        private set
    /** Chain accepted with "keep watching anyway"; captured into the title settings on stop. */
    var overloadContinueSignature: String? = null
        private set
    val canReduceAfterOverload: Boolean get() = media3ImageOptionsAfterOverload(options) != null
    private val renderWatchdog = Media3RenderWatchdog(
        postDelayed = { callback, delay -> handler.postDelayed(callback, delay) },
        remove = { handler.removeCallbacks(it) },
    ) {
        try {
            checkRender()
        } finally {
            refreshRenderWatchdog()
        }
    }
    private var renderCheckSignature: String? = null
    private var appliedWorkloadSignature: String? = null
    /** Chain which passed its sample, or which the user is adjusting by hand: not sampled again. */
    private var settledSignature: String? = null
    private val renderSample = Media3RenderSample(MEDIA3_RENDER_WARMUP_SECONDS)

    fun restoreOverloadContinue(signature: String?) {
        overloadContinueSignature = signature?.takeIf { it.isNotBlank() }
        refreshRenderWatchdog()
    }

    /** "Settings": the user adjusts by hand; the next chain change re-arms the check. */
    fun dismissRenderOverload() {
        renderOverloaded = false
        settledSignature = renderCheckSignature
        refreshRenderWatchdog()
    }

    fun continueDespiteOverload() {
        overloadContinueSignature = renderCheckSignature
        renderOverloaded = false
        playerRef.get()?.play()
        refreshRenderWatchdog()
    }

    /** One lighter step, kept like a manual change; the changed chain gets a fresh sample. */
    fun reduceAfterOverload() {
        renderOverloaded = false
        playerRef.get()?.play()
        media3ImageOptionsAfterOverload(options)?.let(::updateOptions)
        refreshRenderWatchdog()
    }

    private fun resetRenderSample() {
        renderSample.reset()
    }

    /** Even a short pause, seek or buffer event between two polls breaks the sample. */
    private fun onRenderDiscontinuity() {
        if (released) return
        resetRenderSample()
        // Restart the timer, not just its counters, so a pre-transition tick
        // cannot count toward the new steady-playback warm-up.
        renderWatchdog.update(false)
        refreshRenderWatchdog()
    }

    /** Re-evaluate on workload, playback or acceptance changes, or an active sample. */
    private fun refreshRenderWatchdog() {
        val player = playerRef.get()
        if (released || player == null) {
            renderWatchdog.close()
            return
        }
        val signature = if (effectsActive) appliedWorkloadSignature else null
        if (signature != renderCheckSignature) {
            renderCheckSignature = signature
            resetRenderSample()
        }
        val sample = videoImagePreferences(appContext).filterWatchdogMode != "off" && media3ShouldSampleRender(signature, settledSignature,
            overloadContinueSignature, renderOverloaded) && player.isPlaying
        if (!sample) resetRenderSample()
        renderWatchdog.update(sample)
    }

    /**
     * Same guard as MPV and VLC: after a short warm-up, more than 10% dropped output buffers
     * over the sample window (6 s, or the configured frame-drop test) pause playback.
     */
    private fun checkRender() {
        val player = playerRef.get() ?: return
        val signature = renderCheckSignature
        if (videoImagePreferences(appContext).filterWatchdogMode == "off" || !media3ShouldSampleRender(signature, settledSignature, overloadContinueSignature, renderOverloaded) ||
            !player.isPlaying || PlaybackOutputTransition.active() ||
            // Another speed drops output buffers by design; that is no overload.
            !com.ambient.tv.ui.player.backend.renderSampleSpeedNormal(player.playbackParameters.speed.toDouble())) {
            resetRenderSample()
            return
        }
        val counters = player.videoDecoderCounters
        if (counters == null) {
            resetRenderSample()
            return
        }
        counters.ensureUpdated()
        // Counter instances belong to a decoder generation; numeric monotonicity
        // alone cannot establish that the samples came from the same decoder.
        if (!renderSample.observe(counters, counters.droppedBufferCount.toLong(),
                counters.renderedOutputBufferCount.toLong())) return
        val sampleSeconds = mpvRenderSampleSeconds(false, videoImagePreferences(appContext).frameDropTestSeconds)
        val result = renderSample.finishIfReady(sampleSeconds.toInt()) ?: return
        val droppedInSample = result.dropped
        val renderedInSample = result.rendered
        if (!media3RenderOverloaded(droppedInSample, renderedInSample)) {
            settledSignature = signature
            return
        }
        com.ambient.tv.diagnostics.DiagnosticLog.warn("playback",
            "Media3 render overload: $droppedInSample dropped / $renderedInSample rendered in ${sampleSeconds.toInt()} s with $signature")
        overloadDropPercent = frameDropPercent(droppedInSample, (droppedInSample + renderedInSample).toDouble())
        when (videoImagePreferences(appContext).filterWatchdogMode) {
            "off" -> return
            "warn" -> { settledSignature = signature; postFilterWatchdogWarning("Media3"); return }
        }
        player.pause()
        renderOverloaded = true
    }

    private val analyticsListener = object : AnalyticsListener {
        override fun onIsPlayingChanged(eventTime: AnalyticsListener.EventTime, isPlaying: Boolean) {
            onRenderDiscontinuity()
        }
        override fun onPlaybackStateChanged(eventTime: AnalyticsListener.EventTime, state: Int) {
            onRenderDiscontinuity()
        }
        // A speed change restarts the sample (frames before it ran at another rate).
        override fun onPlaybackParametersChanged(eventTime: AnalyticsListener.EventTime,
            playbackParameters: androidx.media3.common.PlaybackParameters) {
            onRenderDiscontinuity()
        }
        override fun onPositionDiscontinuity(eventTime: AnalyticsListener.EventTime,
            oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            onRenderDiscontinuity()
        }
        override fun onVideoInputFormatChanged(eventTime: AnalyticsListener.EventTime, inputFormat: Format, decoderReuseEvaluation: DecoderReuseEvaluation?) {
            if (released) return
            format = inputFormat
            sourceRenderSize = media3SourceRenderSize(inputFormat.width, inputFormat.height,
                inputFormat.pixelWidthHeightRatio, inputFormat.rotationDegrees)
            scheduleUpdate()
        }
        override fun onSurfaceSizeChanged(eventTime: AnalyticsListener.EventTime, width: Int, height: Int) {
            if (!released && renderGeometry.updateSurface(width, height)) scheduleUpdate()
        }
    }

    init {
        player.addAnalyticsListener(analyticsListener)
        watchdogScope.launch {
            videoImagePreferences(appContext).keyChanges().collect { key ->
                if (key == null || key == "filter_watchdog_mode") {
                    if (released) return@collect
                    if (videoImagePreferences(appContext).filterWatchdogMode != "auto" && renderOverloaded) {
                        renderOverloaded = false
                        playerRef.get()?.play()
                    }
                    settledSignature = null
                    resetRenderSample()
                    renderWatchdog.update(false)
                    refreshRenderWatchdog()
                }
            }
        }
        scheduleUpdate()
    }

    /** Ten seconds of actual playback with the effect chain: it does not stall this device. */
    private var processingGuardPlayed = 0
    private val processingGuardRelease = object : Runnable {
        override fun run() {
            if (released) return
            if (playerRef.get()?.isPlaying == true) processingGuardPlayed++
            if (processingGuardPlayed >= 10) processingGuard.disarm()
            else handler.postDelayed(this, 1_000L)
        }
    }

    private fun armProcessingGuardRelease() {
        handler.removeCallbacks(processingGuardRelease)
        processingGuardPlayed = 0
        handler.postDelayed(processingGuardRelease, 1_000L)
    }

    private fun releaseFrom(player: ExoPlayer) {
        if (released) return
        released = true
        watchdogScope.cancel()
        processingGuard.disarm()
        renderWatchdog.close()
        resetRenderSample()
        chainPlanning.clear()
        handler.removeCallbacksAndMessages(null)
        updatePosted = false
        player.removeAnalyticsListener(analyticsListener)
    }

    /** Compose-visible copy of the chain last handed to ExoPlayer. */
    var appliedForStats by mutableStateOf(
        media3AppliedProcessing(effectsActive = false, scaler = null, stages = emptyList()),
    )
        private set
    private var appliedStages: List<Media3Stage> = emptyList()

    /** Effect chain last handed to ExoPlayer, not the saved settings defaults. */
    fun appliedProcessing(): AppliedVideoProcessing {
        return media3AppliedProcessing(
            effectsActive = effectsActive,
            scaler = scalerInChain,
            stages = appliedStages,
        )
    }

    private fun publishApplied() {
        appliedForStats = appliedProcessing()
    }

    fun diagnosticSummary(): String = when {
        effectsActive -> "SDR GPU requested · " + appliedStages.joinToString(" · ") { media3StageSummary(it) }
        effectsFailed -> "Effects bypassed after GPU failure"
        gpuPipelineInitialized -> "GPU initialized · effects bypassed"
        !gpuEffectsSupported && options.enabled -> "Direct · GPU effects bypassed on affected device"
        options.enabled -> "Direct · waiting for eligible SDR track"
        else -> "Direct · effects disabled"
    }

    internal fun retryProcessingGuard() {
        processingGuard.retry()
        effectsFailed = false
        userChangePending = true
        scheduleUpdate()
    }

    fun updateOptions(value: Media3ImageOptions) {
        val next = value.normalized()
        if (next != options) {
            PlaybackOutputTransition.begin(appContext)
            userChangePending = true
            // Other settings get their own attempt.
            effectsFailed = false
        }
        options = next
        scheduleUpdate()
    }

    internal fun updatePerformancePolicy(reduced: Boolean) {
        if (reducedEffects == reduced) return
        reducedEffects = reduced
        userChangePending = true
        scheduleUpdate()
    }

    internal fun attachRenderTarget(owner: Any) {
        if (renderGeometry.attach(owner)) scheduleUpdate()
    }

    internal fun updateRenderTarget(owner: Any, size: Pair<Int, Int>?) {
        if (renderGeometry.updateTarget(owner, size)) scheduleUpdate()
    }

    internal fun detachRenderTarget(owner: Any) {
        if (renderGeometry.detach(owner)) scheduleUpdate()
    }

    private fun scheduleUpdate() {
        if (released || updatePosted) return
        updatePosted = handler.post {
            updatePosted = false
            if (released) return@post
            try {
                applyOptions()
            } finally {
                // Even a chain-key cache hit can represent a new source workload.
                refreshRenderWatchdog()
            }
        }
    }

    private fun applyOptions() {
        val player = playerRef.get() ?: return
        val sourceMetadata = BackgroundPlaybackSession.snapshot.value.metadata.takeIf {
            (BackgroundPlaybackSession.activeHandle() as? Media3PlaybackHandle)?.player === player
        }
        sourceRestriction = media3ImageEffectsRestriction(format,
            declaredDolbyVision = sourceMetadata?.dolbyVisionSource == true ||
                sourceMetadata?.handheldHdrStandard == HdrStandard.DOLBY_VISION)
        sdrEffectsAllowed = sourceRestriction == null
        val viewport = renderGeometry.scalerViewport
        scaleRelation = if (viewport == null) VideoScaleRelation.UNKNOWN else
            format?.takeIf { it.width > 0 && it.height > 0 }?.let {
                when {
                    media3NeedsUpscaling(it.width, it.height, viewport.first, viewport.second,
                        it.pixelWidthHeightRatio, it.rotationDegrees) -> VideoScaleRelation.UPSCALE
                    media3NeedsDownscaling(it.width, it.height, viewport.first, viewport.second,
                        it.pixelWidthHeightRatio, it.rotationDegrees) -> VideoScaleRelation.DOWNSCALE
                    else -> VideoScaleRelation.NATIVE
                }
            } ?: VideoScaleRelation.UNKNOWN
        // Sparsam disables the effect chain without clearing saved preferences.
        val mediaKey = player.currentMediaItem?.localConfiguration?.uri?.toString()
        val gated = processingGuard.media3Options(mediaKey, effectiveMedia3ImageOptions(options, reducedEffects))
        val enabled = gpuEffectsSupported && !effectsFailed && gated.enabled && sdrEffectsAllowed
        // This must not wait for a Scale stage: the display matcher could otherwise switch to
        // the source's 1080p mode before the 4K surface makes that very stage available.
        rendererScalingRequested = enabled
        explicitUpscalerRequested = enabled && gated.scaler != "bilinear"
        // Player release clears the playlist. Never revive a stopped/released session.
        if (player.mediaItemCount == 0 || player.playbackState == Player.STATE_IDLE) return
        // Admission is deliberately evaluated above, even on a cache hit: the same
        // geometry can move between SDR, protected playback and Dolby Vision.
        val plan = if (enabled) chainPlanning.get(Media3ChainPlanningInput(
            options = gated,
            source = format?.let {
                Media3PlanningSource(it.width, it.height, it.pixelWidthHeightRatio,
                    it.rotationDegrees, it.frameRate, it.colorInfo?.colorTransfer)
            },
            outputWidth = outputWidth,
            outputHeight = outputHeight,
        )) else Media3ChainPlan.EMPTY
        val stages = plan.stages
        filterBudgetExclusions = plan.exclusions
        effectReductions = plan.reductions
        filtersOverBudget = enabled && (filterBudgetExclusions.isNotEmpty() || effectReductions.isNotEmpty())
        // New workload geometry/fps/transfer still re-arms the watchdog even if
        // the GPU chain key itself is unchanged.
        appliedWorkloadSignature = plan.workloadSignature
        val userChange = userChangePending
        userChangePending = false
        val fused = plan.fused
        val profile = performanceProfile(appContext)
        val halfFloat = media3HalfFloatPasses(fused.size, profile.lowEndDevice, profile.reducedPlayback)
        val signature = media3EffectiveChainKey(stages, outputWidth, outputHeight, halfFloat)
        // Changes to dormant filter options or a surface resize with no scaling stage need
        // not recreate shaders, pools or decoder output. Stats/budget still update above.
        if (signature == applied) return
        val scaler = stages.firstNotNullOfOrNull { (it as? Media3Stage.Scale)?.scaler }
        val newGuard = processingGuard.arm(mediaKey, if (enabled && fused.isNotEmpty()) PlaybackProcessingGuard.media3HeavyFields(gated) else emptyMap())
        val effects = fused.map {
            media3BindEffectPrecision(media3Effect(it.stage, outputWidth, outputHeight, it.gamma), halfFloat)
        }
        applied = signature
        appliedStages = stages
        when (media3ChainTransition(prevActive = effectsActive, nextEmpty = effects.isEmpty(),
            gpuInitialized = gpuPipelineInitialized, userChange = userChange)) {
            // Even an empty list before prepare would unnecessarily enable the GPU sink.
            Media3ChainTransition.NONE -> Unit
            // First chain: 1.4.1+ only creates the sink when enabling/resetting the renderer.
            // Last effect removed by a settings change: the same restart, so the picture (also
            // when paused) shows the unfiltered frame right away instead of keeping the filtered one.
            // A source/surface size change that drops the scaler only updates the chain.
            Media3ChainTransition.RESTART -> restartWithEffects(player, effects)
            Media3ChainTransition.UPDATE -> player.setVideoEffects(effects)
        }
        effectsActive = enabled && effects.isNotEmpty()
        if (newGuard) armProcessingGuardRelease()
        else if (!effectsActive) handler.removeCallbacks(processingGuardRelease)
        scalerInChain = scaler
        integratedSharpening = when {
            !effectsActive -> null
            scaler == "nis" -> "nis"
            scaler == "fsr" && Media3Stage.Sharpen("rcas") in stages -> "fsr"
            else -> null
        }
        publishApplied()
    }

    /**
     * A failing effect chain must not end playback: drop the effects and continue where the
     * picture stopped. A second failure without effects is a real playback error.
     */
    private fun recover(error: PlaybackException): Boolean {
        val player = playerRef.get() ?: return false
        if (released || effectsFailed || !effectsActive || !media3EffectFailure(error.errorCode, error)) return false
        com.ambient.tv.diagnostics.DiagnosticLog.error("playback",
            "Media3 effects failed (${appliedStages.joinToString { media3StageSummary(it) }}); continuing without them", error)
        effectsFailed = true
        rendererScalingRequested = false
        explicitUpscalerRequested = false
        applied = media3EffectiveChainKey(emptyList(), outputWidth, outputHeight, false)
        appliedStages = emptyList()
        // Publish the bypass before calling the player: callbacks during the restart must
        // not treat a second failure as another effect recovery.
        effectsActive = false
        processingGuard.disarm()
        scalerInChain = null
        integratedSharpening = null
        filterBudgetExclusions = emptyList()
        effectReductions = emptyList()
        filtersOverBudget = false
        publishApplied()
        // Stop/prepare is a bounded attempt, not a guarantee that a wedged GL sink recovers.
        // On a second error the normal renderer failure path remains eligible.
        try {
            restartWithEffects(player, emptyList())
        } catch (failure: RuntimeException) {
            com.ambient.tv.diagnostics.DiagnosticLog.error("playback", "Media3 effect bypass restart failed", failure)
            return false
        } finally {
            refreshRenderWatchdog()
        }
        return true
    }

    /** stop() resets the renderers outside foreground mode; setVideoEffects MUST precede prepare(). */
    private fun restartWithEffects(player: ExoPlayer, effects: List<Effect>) {
        val index = player.currentMediaItemIndex
        val position = player.currentPosition.coerceAtLeast(0L)
        val playWhenReady = player.playWhenReady
        val live = player.isCurrentMediaItemLive ||
            ((BackgroundPlaybackSession.activeHandle() as? Media3PlaybackHandle)?.player === player &&
                BackgroundPlaybackSession.snapshot.value.metadata?.isLive == true)
        player.setForegroundMode(false)
        player.stop()
        player.setVideoEffects(effects)
        // The renderer keeps its video sink until release, even with an empty chain.
        gpuPipelineInitialized = true
        // Timeshift: continue where the viewer is, like an audio restart, not at the live edge.
        if (!player.reopenTimeshiftKeepingPosition("media3-effects")) {
            if (live) player.seekToDefaultPosition() else player.seekTo(index, position)
        }
        player.playWhenReady = playWhenReady
        player.prepare()
    }

    companion object {
        private val instances = WeakHashMap<ExoPlayer, Media3ImageProcessing>()
        fun gpuInitialized(player: ExoPlayer): Boolean = instances[player]?.gpuPipelineInitialized == true
        fun rendererScalingRequested(player: ExoPlayer): Boolean = instances[player]?.rendererScalingRequested == true
        /** True when [error] came from the effect chain and playback restarted without it. */
        fun recoverFromEffectFailure(player: ExoPlayer, error: PlaybackException): Boolean =
            instances[player]?.recover(error) == true
        /** No processor means nothing has been applied. Does not create one. */
        fun peekApplied(player: ExoPlayer): AppliedVideoProcessing =
            instances[player]?.appliedForStats ?: media3AppliedProcessing(effectsActive = false, scaler = null, stages = emptyList())
        fun get(context: Context, player: ExoPlayer): Media3ImageProcessing =
            instances.getOrPut(player) { Media3ImageProcessing(context.applicationContext, player) }
        fun release(player: ExoPlayer) {
            instances.remove(player)?.releaseFrom(player)
        }
    }
}

/** GL effect for one planned stage; the built-in matrix effects merge into one pass. */
private fun media3Effect(stage: Media3Stage, outputWidth: Int, outputHeight: Int, gamma: Int = 0): Effect = when (stage) {
    is Media3Stage.ColorMatrix -> media3ColorMatrixEffect(stage.kind)
    is Media3Stage.Deblock -> Media3DeblockEffect(stage.strength, gamma)
    is Media3Stage.Denoise -> Media3DenoiseEffect(stage.strength, gamma)
    is Media3Stage.Deband -> Media3DebandEffect(stage.strength, gamma)
    is Media3Stage.Scale -> {
        val upscale = media3ScalerEffect(stage, outputWidth, outputHeight, gamma)
        if (stage.superResolution) Media3SsimSuperEffect(upscale) else upscale
    }
    is Media3Stage.Downscale -> when (stage.scaler) {
        "ssim_down" -> Media3SsimDownEffect(outputWidth, outputHeight)
        "lanczos" -> LanczosResample.scaleToFit(outputWidth, outputHeight)
        else -> Media3KernelEffect(stage.scaler, outputWidth, outputHeight,
            antiring = stage.antiring, sigmoid = false, downscaling = true)
    }
    is Media3Stage.Sharpen -> Media3SharpenEffect(stage.kind, gamma)
    is Media3Stage.Grain -> Media3FilmGrainEffect(stage.strength, gamma)
    is Media3Stage.Brightness -> Brightness(stage.value / 100f)
    is Media3Stage.Contrast -> Contrast(stage.value / 100f)
    is Media3Stage.Saturation -> HslAdjustment.Builder().adjustSaturation(stage.value.toFloat()).build()
    is Media3Stage.Gamma -> Media3GammaEffect(stage.value)
}

/** All Media3 scale algorithms can be wrapped by SSimSuperRes without replacing them. */
private fun media3ScalerEffect(stage: Media3Stage.Scale, outputWidth: Int, outputHeight: Int,
    gamma: Int): GlEffect = when (stage.scaler) {
    "lanczos" -> if (stage.superResolution)
        Media3KernelEffect("ssim_lanczos3", outputWidth, outputHeight, sigmoid = false)
        else LanczosResample.scaleToFit(outputWidth, outputHeight)
    "fsr" -> Media3FsrEasuEffect(outputWidth, outputHeight, gamma)
    in MEDIA3_ANIME4K_SCALERS -> Media3Anime4kEffect(stage.scaler, outputWidth, outputHeight)
    in MEDIA3_FSRCNNX_SCALERS -> Media3FsrcnnxEffect(stage.scaler, outputWidth, outputHeight)
    in MEDIA3_NNEDI3_SCALERS -> Media3Nnedi3Effect(stage.scaler, outputWidth, outputHeight)
    in MEDIA3_NEURAL_COMPUTE_SCALERS -> Media3NeuralComputeEffect(stage.scaler, outputWidth, outputHeight)
    in MEDIA3_RAVU_SCALERS -> Media3RavuEffect(stage.scaler, outputWidth, outputHeight)
    "nis" -> Media3NisEffect(outputWidth, outputHeight)
    in MEDIA3_KERNEL_SCALERS -> Media3KernelEffect(stage.scaler, outputWidth, outputHeight,
        antiring = stage.antiring, sigmoid = stage.sigmoid)
    "catmull_rom" -> Media3CubicScaleEffect(outputWidth, outputHeight, b = 0f, c = 0.5f,
        gamma = gamma, antiring = stage.antiring)
    else -> Media3CubicScaleEffect(outputWidth, outputHeight, b = 1f, c = 0f,
        gamma = gamma, antiring = stage.antiring)
}

internal enum class Media3ChainTransition { NONE, RESTART, UPDATE }

/**
 * How a new effect chain reaches ExoPlayer. [prevActive]: effects are running now; [nextEmpty]: the
 * new chain has no effect; [gpuInitialized]: the GPU video sink exists (it stays until release).
 * Before the sink exists, an empty chain changes nothing and the first effect needs a restart.
 * Removing the last effect through a settings change ([userChange]) restarts the same way, so
 * filters stop at once, also while paused. When the chain empties on its own (the source no
 * longer needs upscaling: higher YouTube quality, SD→HD programme, smaller mini-player surface),
 * an update is enough; restarting there would rebuffer on every quality step.
 */
internal fun media3ChainTransition(
    prevActive: Boolean,
    nextEmpty: Boolean,
    gpuInitialized: Boolean,
    userChange: Boolean = true,
): Media3ChainTransition = when {
    !gpuInitialized -> if (nextEmpty) Media3ChainTransition.NONE else Media3ChainTransition.RESTART
    prevActive && nextEmpty && userChange -> Media3ChainTransition.RESTART
    else -> Media3ChainTransition.UPDATE
}

/** Only active stages and parameters that affect their generated GL programs form the chain key. */
internal data class Media3EffectiveChainKey(
    val stages: List<Media3Stage>,
    val width: Int,
    val height: Int,
    val halfFloat: Boolean,
)

internal fun media3EffectiveChainKey(
    stages: List<Media3Stage>, outputWidth: Int, outputHeight: Int, halfFloat: Boolean,
): Media3EffectiveChainKey {
    val hasScale = stages.any { it is Media3Stage.Scale || it is Media3Stage.Downscale }
    return Media3EffectiveChainKey(stages, if (hasScale) outputWidth else 0,
        if (hasScale) outputHeight else 0, halfFloat && stages.isNotEmpty())
}
