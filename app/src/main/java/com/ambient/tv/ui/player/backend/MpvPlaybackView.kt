package com.ambient.tv.ui.player.backend

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

import com.ambient.tv.ui.player.withTitle
import com.ambient.tv.ui.player.withResolution
import com.ambient.tv.ui.player.videoImagePreferences
import com.ambient.tv.ui.player.gpuRenderTargetMode
import com.ambient.tv.ui.player.withGlobalSvp
import android.content.Context
import android.view.SurfaceHolder
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.delay
import timber.log.Timber
import com.ambient.tv.ui.player.BackgroundPlaybackSession
import com.ambient.tv.ui.player.LocalPlaybackMetadata
import com.ambient.tv.ui.player.HdrSupport
import com.ambient.tv.ui.player.HdrStandard
import com.ambient.tv.ui.player.nativeHdrSurfacePreferred
import com.ambient.tv.ui.player.VideoSurfaceLayout
import com.ambient.tv.ui.player.applyUiHdrHeadroom
import com.ambient.tv.ui.player.ignoreVideoSurfaceFocus
import kotlinx.coroutines.flow.first

/** Below this demuxed buffer a stalled clock is network starvation, not a decoder stall. */
internal fun mpvStarvedForData(bufferedSeconds: Double): Boolean = bufferedSeconds < 1.0

data class MpvTrack(
    val id: Int,
    val type: String,
    val title: String?,
    val language: String?,
    val selected: Boolean,
    val forced: Boolean = false,
    val channels: Int = 0,
    val codec: String? = null,
) {
    val label: String get() = if (type == "audio") com.ambient.tv.ui.player.audioTrackLabel(title, language, channels, codec, "$type $id") else listOfNotNull(title?.takeIf { it.isNotBlank() }, language?.takeIf { it.isNotBlank() }).joinToString(" · ").ifBlank { "$type $id" }
}


data class MpvPlaybackSnapshot(
    val confirmedAudioOnly: Boolean = false,
    val audioOutputFormat: String? = null,
    val audioOutputDriver: String? = null,
    val isPlaying: Boolean = false,
    val wantsToPlay: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val videoCodec: String? = null,
    val audioCodec: String? = null,
    val videoSize: String? = null,
    val fps: Double = 0.0,
    val containerFps: Double? = null,
    val decoder: String? = null,
    val videoBitrateBitsPerSecond: Long? = null,
    val audioBitrateBitsPerSecond: Long? = null,
    val cacheDurationSeconds: Double? = null,
    val cacheSpeedBytesPerSecond: Long? = null,
    val avSyncSeconds: Double? = null,
    val frameDropCount: Long? = null,
    val decoderFrameDropCount: Long? = null,
    val displayFps: Double? = null,
    val pixelFormat: String? = null,
    val outputPixelFormat: String? = null,
    val activeVideoFilters: String? = null,
    /** Successfully attached user GLSL hooks (separate from the CPU vf chain). */
    val activeImageShaders: List<String>? = null,
    /** Native OpenGL sharpen property; gpu-next instead exposes CAS as a shader key. */
    val activeBuiltinSharpen: String? = null,
    val activeScaler: String? = null,
    val activeUpscaling: Boolean? = null,
    val activeChromaScaler: String? = null,
    val activeDownscaler: String? = null,
    val activeShaderPreset: String? = null,
    /** User/session scaler key (may be a GLSL preset while [activeScaler] is the builtin finish). */
    val configuredScaler: String? = null,
    val videoOutput: String? = null,
    val accelerationFallback: String? = null,
    /** SHIELD broadcast software-decoder workaround; GPU filters remain available. */
    val shieldSoftwareStatus: String? = null,
    /** True after a Stats-for-Nerds poll has read the live filter/scaler properties. */
    val processingSampled: Boolean = false,
    val activeDeinterlace: String? = null,
    /** Live SVP state (source → target fps, preset, bypass); null with SVP off. */
    val svpStatus: String? = null,
    /** Sparsam replaced the saved image options; stats show effective vs saved values. */
    val sparsam: Boolean = false,
    /** Same sample as [svpStatus]; drives the OSD SVP chip. */
    val svpState: SvpState? = null,
    /** Running smoothing (source, presented rates), same cadence; drives the OSD smoothing chip. */
    val smoothingRates: Pair<Double, Double>? = null,
    /** False on direct output, where mpv's `scale` property is not the path in effect. */
    val gpuScalerExposed: Boolean = false,
)

@Composable
fun rememberMpvPlaybackController(
    context: Context,
    url: String,
    startPositionMs: Long,
    headers: Map<String, String>,
    audioPassthroughEnabled: Boolean = false,
    videoOutputMode: String = "direct",
    networkCache: Boolean = false,
    knownAudioCodec: String? = null,
    /** A recovered signed live URL may be unchanged, but still needs a fresh decoder. */
    refreshToken: Int = 0,
    startupTraceNs: Long = 0L,
): MpvPlaybackController? {
    var retainedController by remember { mutableStateOf<MpvPlaybackController?>(null) }
    if (com.ambient.tv.ui.player.LocalPlayerChangingItem.current && retainedController != null) return retainedController
    val metadata = LocalPlaybackMetadata.current
    val preferences = videoImagePreferences(context)
    val title = remember(metadata?.route, metadata?.source, metadata?.mediaId) { com.ambient.tv.ui.player.TitleVideoSettingsStore.load(context, metadata) }
    // The size this stream started with picks the resolution profile. A size the running player
    // reports later (YouTube, Media3 hand-off) must not change the start key: that rebuilt MPV
    // a second time right after it opened. Only a stream that started without a size takes the
    // first one it learns.
    val startSize = remember(metadata?.route, url) { MpvStartSize() }
    val profileSize = startSize.resolve(mpvSourceSize(metadata?.sourceWidth, metadata?.sourceHeight))
    val profileMetadata = metadata?.let { mpvProfileMetadata(it, profileSize) }
    // Panel, profile actions and Settings read the width profile through this lock (same size as here).
    if (metadata != null && profileSize != null) BackgroundPlaybackSession.lockProfileSize(metadata.route, profileSize)
    val resolution = remember(metadata?.route, profileSize) { com.ambient.tv.ui.player.ResolutionVideoProfileStore.load(context, profileMetadata) }
    val settings = BackgroundPlaybackSession.videoSettings(metadata,
        com.ambient.tv.ui.player.PlayerVideoSettings.from(preferences).copy(mpvOutput = videoOutputMode)
            .withResolution(resolution).withTitle(title))
    val ready = metadata?.resumeState as? com.ambient.tv.ui.player.PlayerUiState.Ready
    val softwareDvAv1 = ready?.let {
        (it.forceMpvSoftware || !it.hardwareVideoDecoder) && com.ambient.tv.ui.player.RendererCapabilityPolicy.nativeDolbyVisionAllowed(
            it.videoCodec, it.videoDynamicRange, it.videoProfile,
            it.runtimeHdrStandard == HdrStandard.DOLBY_VISION,
            it.playbackMode == com.ambient.tv.domain.playback.PlaybackMode.TRANSCODE)
    } == true
    // Device-wide hardware support (e.g. H.264) says nothing about this AV1 stream.
    val decoderMode = if (softwareDvAv1) "software" else
        effectiveMpvDecoder(settings.mpvDecoder, com.ambient.tv.ui.player.RuntimeCodecSupport.hasHardwareVideoDecoder)
    val declaredHdr = if (softwareDvAv1) HdrStandard.DOLBY_VISION else metadata?.handheldHdrStandard
    val displayHdr = HdrSupport.displayStandards(context)
    // HDR über GPU: HDR10 → HDR10 display through gpu-next/Vulkan passthrough instead of the direct surface.
    val capabilities by VideoAccelerationRuntime.capabilities.collectAsState()
    val displayKey = mpvHdrGpuDisplayKey(context, displayHdr)
    // Failures and detections follow the title (source + id), not the URL: Plex remux URLs share one path.
    val mediaKey = mpvHdrGpuMediaKey(metadata, url)
    val resolutionKey = mpvHdrGpuResolutionKey(profileMetadata)
    // Keep failures scoped to the actual media/variant instead of all codecs on this device.
    // Unknown resolutions still have a per-media scope. Do not put credentials in the scope.
    val zeroCopyScope = mpvZeroCopyScope(metadata, resolutionKey)
    val hdrFailure = MpvHdrGpuSession.failure(mediaKey, resolutionKey, displayKey)
    // The player's own HDR "direct" (automaticHdrDirect) is no explicit choice.
    val explicitDirect = mpvHdrGpuExplicitDirect(BackgroundPlaybackSession.videoSettingsOverride(metadata)?.mpvOutput,
        title?.mpvOutput, resolution?.mpvOutput, preferences.mpvVideoOutputModeKey)
    val activeSame = (BackgroundPlaybackSession.activeHandle() as? MpvPlaybackController)
        ?.takeIf { metadata != null && com.ambient.tv.ui.player.sameVideoSettingsPlayback(metadata, BackgroundPlaybackSession.snapshot.value.metadata) }
    val effectsActive = mpvHdrGpuEffectsActiveFor(context, metadata,
        activeSame?.imageOptions ?: mpvHdrGpuConfiguredImageOptions(preferences, title, resolution),
        passthroughRunning = activeSame?.hdrPassthroughRunning == true)
    val tvDevice = remember { mpvHdrGpuTvDevice(context) }
    fun decide(source: HdrStandard?) = mpvHdrGpuDecision(preferences.mpvHdrGpuEnabled, settings.mpvOutput, source, displayHdr,
        capabilities, com.ambient.tv.ui.player.reducedVideoEffects(context), hdrFailure,
        explicitDirect = explicitDirect, effectsActive = effectsActive, tvDevice = tvDevice)
    // Dolby Vision read by the running player wins at once, before the server/runtime HDR10 of
    // its base layer can route this file onto the passthrough.
    val softwareCaps = if (softwareDvAv1) remember(url, settings.mpvOutput, softwareDvAv1) {
        VideoAccelerationRuntime.current(context)
    } else capabilities
    val hdrGpu = if (softwareDvAv1) mpvSoftwareDvHdr10Decision(
        com.ambient.tv.ui.player.dolbyVision10CompatibleBase(ready.videoCodec, ready.videoDynamicRange, ready.videoProfile),
        displayHdr, softwareCaps, settings.mpvOutput, hdrFailure)
    else decide(mpvHdrGpuSourceStandard(declaredHdr, MpvHdrGpuSession.detectedHdr(mediaKey),
        dolbyVisionRuntime = activeSame?.dolbyVisionDetected == true))
    // A recorded failure plays "Direkt" without a session override, so nothing reaches the title store.
    val outputMode = if (softwareDvAv1) {
        // The capability snapshot is fixed until a deliberate output change; only a verified
        // HDR10 route or its recorded runtime failure may change the negotiated output.
        if (hdrGpu.gpu) if (hdrGpu.openGl) "gpu" else "vulkan"
        else if (settings.mpvOutput != "gpu" && softwareCaps.mpvVulkanOutput && hdrFailure != MpvHdrGpuReason.VULKAN_FALLBACK) "vulkan" else "gpu"
    } else mpvHdrGpuOutputMode(hdrGpu, settings.mpvOutput, hdrFailure)
    val hdrGpuPassthrough = hdrGpu.gpu
    val nativeHdr = !softwareDvAv1 && nativeHdrSurfacePreferred(declaredHdr, displayHdr) && !hdrGpuPassthrough
    val key = listOf(url, startPositionMs, headers, audioPassthroughEnabled, outputMode, decoderMode, networkCache, nativeHdr, hdrGpuPassthrough, refreshToken,
        (metadata?.resumeState as? com.ambient.tv.youtube.YouTubePlayback)?.accountStateVersion)
    val controller = remember(metadata?.route, key) {
        runCatching {
            val previous = (BackgroundPlaybackSession.activeHandle() as? MpvPlaybackController)
                ?.takeIf { com.ambient.tv.ui.player.sameVideoSettingsPlayback(metadata, BackgroundPlaybackSession.snapshot.value.metadata) }
            val imageOptions = previous?.imageOptions
                ?: (title?.mpv ?: resolution?.mpv ?: preferences.mpvImageOptions).withGlobalSvp(preferences)
            val saveDefaults = previous?.saveImageDefaults ?: false
            val restoreOutputState = previous?.captureOutputRestartState()
            // Decoder/output switches keep the same ViewModel startPositionMs; seed from the
            // live clock so loadfile/start is already near the right place before acquire seeks.
            val resumeMs = com.ambient.tv.ui.player.rendererReopenPositionMs(metadata?.isLive == true,
                previous?.positionMs()?.takeIf { it > 0L } ?: startPositionMs)
            val create = { MpvPlaybackController(context.applicationContext, url, resumeMs, headers, audioPassthroughEnabled, outputMode, imageOptions, networkCache, decoderMode, knownAudioCodec, nativeHdr,
                liveStream = metadata?.isLive == true, declaredHdr = declaredHdr,
                // YouTube declares HDR from the chosen format's codec string; its WebM may lack it.
                declaredColourFromCodec = metadata?.source == "youtube" && !softwareDvAv1,
                audioOnly = metadata?.hasVideo == false, preferOriginalAudio = metadata?.source == "youtube",
                reopeningTimeshift = previous?.url == url,
                broadcastSource = metadata?.isLive == true || metadata?.liveTvSourceId != null,
                hdrGpuPassthrough = hdrGpuPassthrough, zeroCopyScope = zeroCopyScope,
                expectedLibraryVideo = ready?.let { com.ambient.tv.ui.player.libraryVideoExpected(it.mediaType, it.videoCodec) } == true,
                startupTraceNs = startupTraceNs,
                // Source metadata can name the original codec even when the server
                // transcodes it. Only trust the unchanged video stream.
                knownVideoCodec = ready?.takeIf {
                    it.playbackMode != com.ambient.tv.domain.playback.PlaybackMode.TRANSCODE
                }?.videoCodec).also {
                it.saveImageDefaults = saveDefaults
                restoreOutputState?.invoke(it)
                if (previous == null) (title?.mpvDeinterlaceMode ?: resolution?.mpvDeinterlaceMode)?.let { mode ->
                    it.presetDeinterlace(mode, title?.mpvDeinterlaceFilter ?: resolution?.mpvDeinterlaceFilter ?: "auto")
                }
                if (previous == null) title?.mpvOverloadContinueSignature?.let(it::restoreOverloadContinue)
                else previous.overloadContinueSignature?.let(it::restoreOverloadContinue)
                if (previous == null) com.ambient.tv.ui.player.restoreSavedPlaybackAudio(it.audioSession, title, resolution)
                else it.audioSession.restoreFromSession(previous.audioSession)
                // Same playback rebuilt (output switch): keep this session's delay; otherwise the stored one.
                com.ambient.tv.ui.player.TitleVideoSettingsStore.attachAudio(it.audioSession, metadata,
                    if (previous == null) title?.audioDelayMs else previous.audioSession.titleDelayMs)
                (if (previous == null) title?.subtitleDelayMs else previous.subtitleDelayMs)?.takeIf { d -> d != 0 }?.let(it::setSubtitleDelay)
                com.ambient.tv.ui.player.AutomaticVideoProfiles.transfer(previous, it)
            } }
            if (metadata == null) create() else
                BackgroundPlaybackSession.acquire(context, metadata, "mpv", key, create)
        }.onFailure { Timber.e(it, "MPV backend initialization failed") }.getOrNull()
    }
    // Some live/remote streams report HDR only after the first decoded frame. Reopen
    // once on the direct surface; the session override is retained across recomposition.
    LaunchedEffect(controller?.sourceHdrStandard, controller?.dolbyVisionDetected, controller, outputMode) {
        val runtimeHdr = controller?.sourceHdrStandard
        // Dolby Vision comes from the track list on every route; the HDR10 base layer never replaces it.
        val detectedHdr = if (controller?.dolbyVisionDetected == true) HdrStandard.DOLBY_VISION else runtimeHdr
        // Remembered per title: with "HDR über GPU" a detected HDR10 reopens on the passthrough route.
        // Live channels keep it only for a while and reopen at most once per window.
        if (detectedHdr != null && mediaKey != null) MpvHdrGpuSession.recordDetected(mediaKey, detectedHdr, live = metadata?.isLive == true)
        if (!softwareDvAv1 && controller != null && metadata != null && controller.supportsGpuFilters && !controller.hdrGpuPassthrough &&
            nativeHdrSurfacePreferred(runtimeHdr, displayHdr) && !decide(detectedHdr).gpu && settings.mpvOutput != "direct") {
            // Marked automatic: routes this playback, but is neither a choice for "HDR über GPU"
            // nor stored for the title or a profile.
            BackgroundPlaybackSession.setVideoSettings(metadata, settings.withAutomaticHdrDirect())
        }
    }
    // A live channel that now reads SDR forgets its HDR detection; the next tune starts normally.
    LaunchedEffect(controller?.sourceSdrConfirmed, controller) {
        if (controller?.sourceSdrConfirmed == true && metadata?.isLive == true && mediaKey != null) MpvHdrGpuSession.forgetDetected(mediaKey)
    }
    // A confirmed passthrough clears an earlier transient NOT_CONFIRMED of this display.
    LaunchedEffect(controller?.hdrPassthroughConfirmed, controller) {
        if (controller?.hdrPassthroughConfirmed == true) MpvHdrGpuSession.recordConfirmed(displayKey)
    }
    LaunchedEffect(controller?.hdrDisplaySwitched, controller) {
        if (controller?.hdrDisplaySwitched == true) MpvHdrGpuSession.recordDisplaySwitched(displayKey)
    }
    // Passthrough not confirmed, Vulkan fallback or overload: recorded for this media (or display),
    // the decision then routes to "Direkt" without touching the user's output choice.
    LaunchedEffect(controller?.hdrGpuFailure, controller) {
        val failure = controller?.hdrGpuFailure ?: return@LaunchedEffect
        if (!controller.hdrGpuPassthrough) return@LaunchedEffect
        MpvHdrGpuSession.recordFailure(mediaKey ?: MpvHdrGpuSession.mediaKey(url), resolutionKey, displayKey, failure)
    }
    LaunchedEffect(controller, title, resolution) {
        controller ?: return@LaunchedEffect
        com.ambient.tv.ui.player.restoreSavedPlaybackAudio(controller.audioSession, title, resolution)
        val automatic = com.ambient.tv.ui.player.AutomaticVideoProfiles.state(controller)
        (title?.mpv ?: resolution?.mpv ?: preferences.mpvImageOptions).withGlobalSvp(preferences).let { image ->
            automatic.image.apply(controller.imageOptions, image) {
                controller.updateImageOptions(it)
                controller.imageOptions
            }
        }
        val mode = title?.mpvDeinterlaceMode ?: resolution?.mpvDeinterlaceMode
            ?: if (metadata?.isLive == true) tvheadendMpvDeinterlaceMode(preferences.tvheadendDeinterlaceModeKey) else "off"
        val filter = title?.mpvDeinterlaceFilter ?: resolution?.mpvDeinterlaceFilter
            ?: if (metadata?.isLive == true) preferences.tvheadendMpvDeinterlaceFilterKey else "auto"
        automatic.deinterlace.apply(controller.deinterlaceModeKey to controller.deinterlaceFilterKey, mode to filter) {
            controller.setDeinterlace(it.first != "off", it.second, it.first == "auto")
            controller.deinterlaceModeKey to controller.deinterlaceFilterKey
        }
    }
    DisposableEffect(controller) {
        onDispose { if (metadata == null) controller?.release() }
    }
    androidx.compose.runtime.SideEffect { retainedController = controller }
    return controller
}

@Composable
fun MpvVideoSurface(
    controller: MpvPlaybackController,
    modifier: Modifier = Modifier,
    sourceAspectRatioHint: Float? = null,
) {
    val presentation by controller.videoPresentation.collectAsState()
    var sourceAspectRatio by remember(controller, sourceAspectRatioHint) { mutableStateOf(sourceAspectRatioHint) }
    // Render resolution "Video": the GPU buffer follows the decoder's picture size.
    var sourceVideoSize by remember(controller) { mutableStateOf<Pair<Int, Int>?>(null) }
    val appVisible by com.ambient.tv.ui.player.rememberAppVisible()
    LaunchedEffect(controller) {
        var pendingAspect: Float? = null
        var pendingCount = 0
        val sizeFilter = StableVideoSize()
        while (true) {
            val candidate = controller.videoAspectRatio()?.takeIf { it.isFinite() && it in 0.25f..4f }
            sizeFilter.offer(parseVideoSize(controller.videoSize()))?.let { sourceVideoSize = it }
            if (candidate != null) {
                val current = sourceAspectRatio
                if (current == null) {
                    // First valid decoder geometry can be used immediately.
                    sourceAspectRatio = candidate
                } else if (kotlin.math.abs(candidate - current) / current > 0.01f) {
                    // MediaCodec can briefly expose transitional dimensions while flushing or
                    // reconfiguring. Do not let one transient sample resize/crop the SurfaceView.
                    val pending = pendingAspect
                    if (pending != null && kotlin.math.abs(candidate - pending) / candidate < 0.01f) {
                        pendingCount++
                    } else {
                        pendingAspect = candidate
                        pendingCount = 1
                    }
                    if (pendingCount >= 3) {
                        sourceAspectRatio = candidate
                        pendingAspect = null
                        pendingCount = 0
                    }
                } else {
                    pendingAspect = null
                    pendingCount = 0
                }
            }
            // A temporary null/zero aspect during decoder reconfiguration deliberately keeps the
            // last known-good geometry instead of falling back to the viewport ratio.
            delay(com.ambient.tv.ui.player.playbackPollInterval(250, appVisible))
        }
    }
    val hdrHeadroom = com.ambient.tv.ui.player.videoSurfaceHdrHeadroom()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    key(controller, lifecycle) { AndroidView(
        factory = { context ->
            MpvSurfaceHost(context, controller, lifecycle)
        },
        onRelease = { it.release() },
        update = { view ->
            // Size first: a switch to VIDEO then sizes the buffer once.
            view.renderVideoSize = sourceVideoSize
            view.renderResolutionTarget = com.ambient.tv.ui.player.mpvRenderTargetMode(
                videoImagePreferences(view.context).gpuRenderResolutionKey,
                controller.supportsGpuFilters, controller.gpuRenderAtPanel, controller.gpuLowEndPlainOutput, sourceVideoSize,
            )
            view.presentation = presentation
            view.sourceAspectRatio = sourceAspectRatio
            view.ambientBackdrop = com.ambient.tv.ui.player.AmbientVideoBackdrop.active
            view.videoSurface.applyUiHdrHeadroom(hdrHeadroom)
        },
        modifier = modifier.ignoreVideoSurfaceFocus(),
    ) }
}

private class MpvSurfaceHost(
    context: Context,
    private val controller: MpvPlaybackController,
    private val lifecycle: Lifecycle,
) : VideoSurfaceLayout(context), SurfaceHolder.Callback {
    private var started = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
    private var released = false
    private val lifecycleObserver = LifecycleEventObserver { _, event ->
        when (event) {
            Lifecycle.Event.ON_START -> {
                started = true
                // A SurfaceView may survive backgrounding without another surfaceCreated().
                // Rebind the existing window; the playback engine, position and audio stay alive.
                attachIfReady()
            }
            Lifecycle.Event.ON_STOP -> {
                started = false
                // Keep MPV's VO off the window before Android can retire its native Surface.
                controller.detachSurfaceAndWait(videoSurface.holder.surface)
            }
            else -> Unit
        }
    }

    init {
        renderResolutionTarget = gpuRenderTargetMode(
            videoImagePreferences(context).gpuRenderResolutionKey,
            controller.supportsGpuFilters, controller.gpuRenderAtPanel, followsVideoSize = true,
        )
        videoSurface.holder.addCallback(this)
        lifecycle.addObserver(lifecycleObserver)
    }

    override fun onDisplayRefreshRateChanged(refreshRate: Float) = controller.displayRefreshRateChanged(refreshRate)

    private fun attachIfReady() {
        if (released || !started) return
        val holder = videoSurface.holder
        if (!holder.surface.isValid) return // surfaceCreated will attach when it becomes valid.
        val frame = holder.surfaceFrame
        controller.attachSurface(holder.surface, frame.width(), frame.height())
    }

    override fun surfaceCreated(holder: SurfaceHolder) = attachIfReady()

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        attachIfReady()
        if (started && !released) controller.surfaceSizeChanged(width, height)
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        // The window is gone when this returns; wait (bounded) until the VO stopped using it.
        controller.detachSurfaceAndWait(holder.surface)
    }

    fun release() {
        if (released) return
        released = true
        lifecycle.removeObserver(lifecycleObserver)
        videoSurface.holder.removeCallback(this)
        controller.detachSurfaceAndWait(videoSurface.holder.surface)
    }
}

@Composable
fun rememberMpvPlaybackSnapshot(
    controller: MpvPlaybackController,
    nerdStatsEnabled: Boolean = false,
): MpvPlaybackSnapshot = rememberMpvPlaybackSnapshotState(controller, nerdStatsEnabled).value

/** Exposes the existing sampler without forcing its caller to read the entire snapshot. */
@Composable
internal fun rememberMpvPlaybackSnapshotState(
    controller: MpvPlaybackController,
    nerdStatsEnabled: Boolean = false,
): androidx.compose.runtime.State<MpvPlaybackSnapshot> {
    val snapshotState = remember(controller) { mutableStateOf(MpvPlaybackSnapshot(wantsToPlay = controller.wantsToPlay())) }
    var snapshot by snapshotState
    val appVisible by com.ambient.tv.ui.player.rememberAppVisible()
    val changingItem = com.ambient.tv.ui.player.LocalPlayerChangingItem.current
    val sparsam by androidx.compose.runtime.rememberUpdatedState(
        com.ambient.tv.ui.performance.LocalPerformanceProfile.current.gateExpensiveVideoVisuals)
    LaunchedEffect(controller, nerdStatsEnabled, changingItem) {
        if (changingItem) return@LaunchedEffect
        var lastNerdPollMs = 0L
        var mediaInfoSeen = -1
        var lastMediaInfoMs = 0L
        var mediaInfoChangedAtMs = android.os.SystemClock.elapsedRealtime()
        var valuesSeen = -1L
        var changesSeen = -1L
        val startedAtMs = android.os.SystemClock.elapsedRealtime()
        while (true) {
            // With the event pump, mpv's events were already drained when they arrived.
            if (!controller.eventDriven) controller.pollEvents()
            changesSeen = controller.stateChanges.value
            val now = android.os.SystemClock.elapsedRealtime()
            // Codecs, size, decoder and frame rate change only on load/reconfigure events; read
            // them then (and every 2 s for the estimated fps) instead of on every 350 ms tick.
            val generationChanged = mediaInfoSeen != controller.mediaInfoGeneration
            if (generationChanged) mediaInfoChangedAtMs = now
            val valuesChanged = valuesSeen != controller.valuesRevision
            valuesSeen = controller.valuesRevision
            // A value requested at the change usually lands one sample later: take it then
            // (while the media info is settling) instead of on the next 2 s refresh.
            val refreshMediaInfo = mpvRefreshMediaInfo(generationChanged, valuesChanged,
                settling = now - mediaInfoChangedAtMs < MPV_MEDIA_INFO_SETTLE_MS ||
                    (snapshot.videoCodec == null && snapshot.audioCodec == null),
                sinceLastRefreshMs = now - lastMediaInfoMs)
            val timedRefresh = generationChanged || now - lastMediaInfoMs >= 2_000L
            if (refreshMediaInfo) {
                mediaInfoSeen = controller.mediaInfoGeneration
                lastMediaInfoMs = now
            }
            val observedAudioCodec = if (refreshMediaInfo) controller.audioCodec() else snapshot.audioCodec
            if (refreshMediaInfo && (timedRefresh || observedAudioCodec != snapshot.audioCodec)) controller.noteAudioCodecName(observedAudioCodec)
            // The first stats come quickly after a switch or enabling, then the normal cadence.
            val nerdWarmup = now - startedAtMs < MPV_NERD_WARMUP_MS
            val pollNerdStats = nerdStatsEnabled && (lastNerdPollMs == 0L || now - lastNerdPollMs >= mpvNerdPollIntervalMs(nerdWarmup))
            val sampleSvp = refreshMediaInfo || pollNerdStats
            val svp = if (sampleSvp) controller.svpState() else snapshot.svpState
            snapshot = snapshot.copy(
                confirmedAudioOnly = if (refreshMediaInfo) controller.isConfirmedAudioOnly() else snapshot.confirmedAudioOnly,
                audioOutputFormat = if (pollNerdStats) controller.audioOutputFormat() else snapshot.audioOutputFormat,
                // Also with the media info: the panel shows VO/AO without Stats for Nerds.
                audioOutputDriver = if (pollNerdStats || refreshMediaInfo) controller.audioOutputDriver() else snapshot.audioOutputDriver,
                isPlaying = controller.isPlaying(),
                wantsToPlay = controller.wantsToPlay(),
                positionMs = controller.positionMs(),
                durationMs = controller.durationMs(),
                videoCodec = if (refreshMediaInfo) controller.videoCodec() else snapshot.videoCodec,
                audioCodec = observedAudioCodec,
                videoSize = if (refreshMediaInfo) controller.videoSize() else snapshot.videoSize,
                fps = if (refreshMediaInfo) controller.videoFps() else snapshot.fps,
                // Source cadence drives display matching even when every stats overlay is off.
                containerFps = if (refreshMediaInfo || pollNerdStats) controller.containerFps() else snapshot.containerFps,
                decoder = if (refreshMediaInfo) controller.decoder() else snapshot.decoder,
                videoBitrateBitsPerSecond = if (pollNerdStats) controller.videoBitrateBitsPerSecond() else snapshot.videoBitrateBitsPerSecond,
                audioBitrateBitsPerSecond = if (pollNerdStats) controller.audioBitrateBitsPerSecond() else snapshot.audioBitrateBitsPerSecond,
                cacheDurationSeconds = if (pollNerdStats) controller.cacheDurationSeconds() else snapshot.cacheDurationSeconds,
                cacheSpeedBytesPerSecond = if (pollNerdStats) controller.cacheSpeedBytesPerSecond() else snapshot.cacheSpeedBytesPerSecond,
                avSyncSeconds = if (pollNerdStats) controller.avSyncSeconds() else snapshot.avSyncSeconds,
                frameDropCount = if (pollNerdStats) controller.frameDropCount() else snapshot.frameDropCount,
                decoderFrameDropCount = if (pollNerdStats) controller.decoderFrameDropCount() else snapshot.decoderFrameDropCount,
                displayFps = if (pollNerdStats) controller.displayFps() else snapshot.displayFps,
                pixelFormat = if (pollNerdStats) controller.pixelFormat() else snapshot.pixelFormat,
                outputPixelFormat = if (pollNerdStats) controller.outputPixelFormat() else snapshot.outputPixelFormat,
                activeVideoFilters = if (pollNerdStats) controller.activeVideoFilters() else snapshot.activeVideoFilters,
                activeImageShaders = if (pollNerdStats) controller.loadedImageShaders() else snapshot.activeImageShaders,
                activeBuiltinSharpen = if (pollNerdStats) controller.activeBuiltinSharpen() else snapshot.activeBuiltinSharpen,
                activeScaler = if (pollNerdStats) controller.activeScaler() else snapshot.activeScaler,
                activeUpscaling = if (pollNerdStats) controller.activeUpscaling() else snapshot.activeUpscaling,
                activeChromaScaler = if (pollNerdStats) controller.activeChromaScaler() else snapshot.activeChromaScaler,
                activeDownscaler = if (pollNerdStats) controller.activeDownscaler() else snapshot.activeDownscaler,
                activeShaderPreset = if (pollNerdStats) controller.activeShaderPreset() else snapshot.activeShaderPreset,
                configuredScaler = if (pollNerdStats) controller.imageOptions.scaler else snapshot.configuredScaler,
                sparsam = controller.supportsGpuFilters && sparsam,
                videoOutput = if (pollNerdStats || refreshMediaInfo) controller.configuredVideoOutput() else snapshot.videoOutput,
                accelerationFallback = controller.accelerationFallback,
                shieldSoftwareStatus = controller.shieldSoftwareStatus,
                processingSampled = if (pollNerdStats) true else snapshot.processingSampled,
                activeDeinterlace = if (pollNerdStats) controller.activeDeinterlace() else snapshot.activeDeinterlace,
                svpState = svp,
                svpStatus = if (sampleSvp) formatSvpStatus(svp) else snapshot.svpStatus,
                smoothingRates = if (sampleSvp) controller.smoothingChipRates() else snapshot.smoothingRates,
                gpuScalerExposed = if (pollNerdStats) controller.supportsGpuFilters else snapshot.gpuScalerExposed,
            )
            if (pollNerdStats) lastNerdPollMs = now
            if (controller.eventDriven) {
                // Rebuild on a pushed change (pause, seek, buffering, codec, end …) or on a tick
                // that only advances the position: 500 ms while playing, 2 s while paused.
                val tickMs = mpvSnapshotTickMs(snapshot.isPlaying, nerdStatsEnabled, nerdWarmup)
                val seen = changesSeen
                kotlinx.coroutines.withTimeoutOrNull(com.ambient.tv.ui.player.playbackPollInterval(tickMs, appVisible)) {
                    controller.stateChanges.first { it != seen }
                }
                delay(MPV_SNAPSHOT_MIN_SPACING_MS)
            } else {
                // Fallback without a wakeup pipe: the previous fixed poll.
                delay(com.ambient.tv.ui.player.playbackPollInterval(350, appVisible))
            }
        }
    }
    return snapshotState
}

/** Shortest gap between two snapshot rebuilds, so a burst of property changes costs one. */
private const val MPV_SNAPSHOT_MIN_SPACING_MS = 100L

/** Position-only refresh interval of the event-driven snapshot. */
internal fun mpvSnapshotTickMs(playing: Boolean, nerdStats: Boolean, nerdWarmup: Boolean = false): Long = when {
    nerdStats -> mpvNerdPollIntervalMs(nerdWarmup)
    playing -> 500L
    else -> 2_000L
}

/** Stats for Nerds poll faster for this long after a renderer switch or enabling them. */
internal const val MPV_NERD_WARMUP_MS = 3_000L

/** Media info is re-read on every pushed value change for this long after a load/reconfigure. */
internal const val MPV_MEDIA_INFO_SETTLE_MS = 5_000L

internal fun mpvNerdPollIntervalMs(warmup: Boolean): Long = if (warmup) 250L else 750L

/**
 * Whether the snapshot re-reads codec, size, decoder, fps and outputs: on a load/reconfigure, every
 * 2 s, and while the info is still settling whenever the controller delivered new values.
 */
internal fun mpvRefreshMediaInfo(
    generationChanged: Boolean,
    valuesChanged: Boolean,
    settling: Boolean,
    sinceLastRefreshMs: Long,
): Boolean = generationChanged || sinceLastRefreshMs >= 2_000L || (valuesChanged && settling)

/** A known source size, or null while width or height is missing. */
internal fun mpvSourceSize(width: Int?, height: Int?): Pair<Int, Int>? =
    if (width != null && height != null && width > 0 && height > 0) width to height else null

/** The first known source size of one stream; later reports do not replace it. */
internal class MpvStartSize {
    private var size: Pair<Int, Int>? = null
    fun resolve(current: Pair<Int, Int>?): Pair<Int, Int>? = mpvStartSize(size, current).also { size = it }
}

internal fun mpvStartSize(started: Pair<Int, Int>?, current: Pair<Int, Int>?): Pair<Int, Int>? = started ?: current

/** [metadata] with the size the start key uses; unchanged when no size is known. */
internal fun mpvProfileMetadata(metadata: com.ambient.tv.ui.player.PlaybackMetadata, size: Pair<Int, Int>?) =
    if (size == null) metadata else metadata.copy(sourceWidth = size.first, sourceHeight = size.second)

/** "1920×1080" as reported by the engine; null for anything else. */
internal fun parseVideoSize(text: String?): Pair<Int, Int>? {
    val parts = text?.split('×')?.takeIf { it.size == 2 } ?: return null
    val width = parts[0].trim().toIntOrNull() ?: return null
    val height = parts[1].trim().toIntOrNull() ?: return null
    return (width to height).takeIf { width > 0 && height > 0 }
}

/**
 * Source size for the "Video" render target. The first size is taken at once; a change must be
 * seen on [CONFIRMATIONS] samples in a row, so a decoder flush or reconfiguration that briefly
 * reports other dimensions does not reallocate the GPU buffer. Null samples keep the last size.
 */
internal class StableVideoSize {
    private var accepted: Pair<Int, Int>? = null
    private var pending: Pair<Int, Int>? = null
    private var count = 0

    /** The size to use after this sample, or null while none is known yet. */
    fun offer(sample: Pair<Int, Int>?): Pair<Int, Int>? {
        if (sample == null || sample == accepted) {
            if (sample != null) { pending = null; count = 0 }
            return accepted
        }
        if (accepted == null) { accepted = sample; return sample }
        if (sample == pending) count++ else { pending = sample; count = 1 }
        if (count >= CONFIRMATIONS) { accepted = sample; pending = null; count = 0 }
        return accepted
    }

    private companion object { const val CONFIRMATIONS = 3 }
}
