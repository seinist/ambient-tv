package com.ambient.tv.ui.player.backend

import com.ambient.tv.ui.display.SdrToHdrUnavailableReason
import com.ambient.tv.ui.player.withTitle
import com.ambient.tv.ui.player.withResolution
import com.ambient.tv.R
import com.ambient.tv.data.local.VlcImageOptions
import com.ambient.tv.data.local.withFrameTransport
import com.ambient.tv.data.local.vlcOptions
import com.ambient.tv.ui.player.reducedVideoEffects
import com.ambient.tv.ui.player.videoImagePreferences
import com.ambient.tv.ui.player.performanceProfile
import com.ambient.tv.ui.player.withGlobalSvp
import android.content.Context
import android.net.Uri
import android.view.SurfaceHolder
import android.view.SurfaceView
import com.ambient.tv.ui.player.SdrHdrSurfaceOutput
import com.ambient.tv.ui.player.HdrStandard
import com.ambient.tv.ui.display.SdrToHdrRequest
import com.ambient.tv.ui.display.SdrToHdrStatus
import android.view.ViewGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.key
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import java.io.File
import org.videolan.libvlc.interfaces.IVLCVout
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import timber.log.Timber
import com.ambient.tv.ui.player.BackgroundPlaybackSession
import com.ambient.tv.ui.player.LocalPlaybackMetadata
import com.ambient.tv.ui.player.HdrSupport
import com.ambient.tv.ui.player.nativeHdrSurfacePreferred
import com.ambient.tv.ui.player.PlaybackHandle
import com.ambient.tv.ui.player.PlaybackStatus
import com.ambient.tv.ui.player.isPlaybackEndSeek
import com.ambient.tv.ui.player.safePlaybackEndSeekTarget
import com.ambient.tv.ui.player.VideoPresentation
import com.ambient.tv.ui.player.VideoPresentationTarget
import com.ambient.tv.ui.player.VideoSurfaceLayout
import com.ambient.tv.ui.player.applyUiHdrHeadroom
import com.ambient.tv.ui.player.ignoreVideoSurfaceFocus
import com.ambient.tv.ui.player.videoAspectRatio
import com.ambient.tv.ui.player.videoResizeMode
import com.ambient.tv.util.runBestEffort
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull
import androidx.lifecycle.repeatOnLifecycle

/** Stable playback time after a stream retry before another open/network error may retry again. */
private const val STREAM_RETRY_RESET_MS = 30_000L

/** Retains brief native transitions that can start and finish between two overlay polls. */
internal class VlcFrameDropSampleState {
    var generation: Int = 0
        private set
    var buffering: Boolean = false
        private set
    var bufferProgress: Int = 0
        private set

    fun discontinuity() { generation++ }

    fun prepare() {
        buffering = false
        bufferProgress = 0
        discontinuity()
    }

    fun onEvent(type: Int, bufferPercent: Float = 100f) {
        when (type) {
            MediaPlayer.Event.Buffering -> {
                if (!bufferPercent.isFinite() || bufferPercent !in 0f..100f) return
                bufferProgress = (bufferPercent / 5f).toInt().coerceIn(0, 20)
                val active = bufferPercent < 100f
                if (active != buffering) {
                    buffering = active
                    discontinuity()
                }
            }
            MediaPlayer.Event.Opening, MediaPlayer.Event.Playing, MediaPlayer.Event.Paused,
            MediaPlayer.Event.Stopped, MediaPlayer.Event.EndReached, MediaPlayer.Event.EncounteredError ->
                discontinuity()
        }
    }
}

/** Shared target query for the experimental HDR10+ renderer and output selector.
 * Display capability alone is not proof of actual swapchain presentation. */
@Suppress("DEPRECATION")
internal fun vlcHdrPlusDisplayTarget(context: Context, source: HdrStandard?,
    output: String = "vulkan"): VlcHdrPlusTarget? = runCatching {
    val preferences = videoImagePreferences(context)
    val built = com.ambient.tv.BuildConfig.VLC_AHB_EXPERIMENT &&
        (source != HdrStandard.HDR10_PLUS || com.ambient.tv.BuildConfig.VLC_HDR10PLUS_SPATIAL_EXPERIMENT) &&
        (source != HdrStandard.DOLBY_VISION || com.ambient.tv.BuildConfig.VLC_DOVI_AHB_EXPERIMENT)
    if (!built || !preferences.vlcExperimentalFeaturesEnabled || !preferences.vlcHdrGpuEnabled ||
        source == null || android.os.Build.VERSION.SDK_INT < 34 || output !in setOf("auto", "vulkan"))
        return@runCatching null
    val dm = context.getSystemService(android.hardware.display.DisplayManager::class.java)
        ?: return@runCatching null
    val display = dm.getDisplay(android.view.Display.DEFAULT_DISPLAY) ?: return@runCatching null
    val caps = display.hdrCapabilities ?: return@runCatching null
    val types = HdrSupport.enabledHdrTypes(display)
    vlcHdrGpuTarget(built, preferences.vlcExperimentalFeaturesEnabled, preferences.vlcHdrGpuEnabled,
        output, source, android.os.Build.VERSION.SDK_INT,
        android.view.Display.HdrCapabilities.HDR_TYPE_HDR10 in types,
        android.view.Display.HdrCapabilities.HDR_TYPE_HLG in types,
        caps.desiredMinLuminance, caps.desiredMaxLuminance)
}.getOrNull()

class VlcPlaybackController(
    private val context: Context,
    val url: String,
    private val startPositionMs: Long,
    private val headers: Map<String, String>,
    initialDeinterlaceMode: String = "off",
    initialDeinterlaceFilter: String = "auto",
    initialScalingFilter: String = "bilinear",
    initialAudioVisualization: Boolean = false,
    private val initialAudioPassthrough: Boolean = false,
    initialImageOptions: VlcImageOptions = VlcImageOptions(scaler = initialScalingFilter),
    private val networkCache: Boolean = false,
    private val videoOutputMode: String = "auto",
    /** Separate audio stream played alongside [url] (YouTube's video-only + audio-only files). */
    private val audioSlaveUrl: String? = null,
    private var nativeHdrPreferred: Boolean = false,
    private val liveStream: Boolean = false,
    val sourceHdrStandard: HdrStandard? = null,
    val audioOnly: Boolean = false,
    private val preferOriginalAudio: Boolean = false,
    private val reopeningTimeshift: Boolean = false,
    private val sourceHdrBaseLayer: HdrStandard? = null,
    private val expectedLibraryVideo: Boolean = false,
    internal val startupTraceNs: Long = 0L,
) : PlaybackHandle, VideoPresentationTarget, com.ambient.tv.ui.player.SubtitleDelayTarget {
    init { VlcBackendAvailability.requireReady(context) }
    // Snapshot device settings at controller creation; a settings change
    // applies on the next playback/reopen, not mid-native-player lifetime.
    private val experimentalFeaturesEnabled = videoImagePreferences(context).vlcExperimentalFeaturesEnabled
    private val missingVideoProgress = com.ambient.tv.ui.player.MissingVideoProgress()
    private var lastPictureCheckMs = 0L
    private var lastPictureCounter: Int? = null
    private var lastPictureCounters: VlcPictureCounters? = null
    private var pictureCounterGeneration = -1
    private val startupConstructionAt = System.nanoTime()
    private var initialOpenReported = false
    private val frameDropSamples = VlcFrameDropSampleState()
    // HDR on an SDR display still needs the decoder/vout's tone mapping. CPU picture
    // filters must not strip its precision or feed it through SDR-to-HDR a second time.
    private val preserveHdrSource = nativeHdrPreferred || sourceHdrStandard != null
    private val toneMappingRequired: Boolean get() = sourceHdrStandard != null && !nativeHdrPreferred
    private val doviRpuDecoderRequired: Boolean get() = vlcDoviRpuDecoderRequired(
        com.ambient.tv.BuildConfig.VLC_DOVI_AHB_EXPERIMENT &&
            experimentalFeaturesEnabled,
        sourceHdrStandard == HdrStandard.DOLBY_VISION,
        nativeHdrPreferred, audioOnly, hardwareRoute = doviAhbActive,
    )
    override val usesRendererScaling: Boolean get() = true
    val audioSession = com.ambient.tv.ui.player.AudioSession(videoImagePreferences(context), "vlc", initialAudioPassthrough, audioOnly = audioOnly)
    val bitstreamPermitted: Boolean get() = audioSession.bitstreamPermitted
    private val nightProcessing = VlcNightProcessing(context)
    // A separate default-off preference permits characterized HDR output
    // via Vulkan, including Auto. Explicit Android output remains direct.
    private val hdrPlusTarget = if (!audioOnly && initialImageOptions.frameTransport != "copy" && sourceHdrStandard != null &&
        experimentalFeaturesEnabled &&
        vlcOptionsForNativeHdr(effectiveVlcImageOptions(initialImageOptions,
            reducedVideoEffects(context), vlcSvpAllowed(context)), nativeHdrPreferred,
            sourceHdrStandard).let { !it.softwareProcessing })
        vlcHdrPlusDisplayTarget(context, sourceHdrStandard, videoOutputMode) else null


    private var lastHdrTargetCheckMs = Long.MIN_VALUE
    private fun hdrPlusDisplayChanged(): Boolean {
        val expected = hdrPlusTarget ?: return false
        val id = attachedView?.display?.displayId ?: return false
        return vlcHdrPlusTargetChanged(expected, id, android.view.Display.DEFAULT_DISPLAY,
            if (id == android.view.Display.DEFAULT_DISPLAY) vlcHdrPlusDisplayTarget(context, sourceHdrStandard) else null)
    }

    private var vulkanOutput = !audioOnly && useVlcVulkan(videoOutputMode, VideoAccelerationRuntime.current(context),
        gpuProcessing = hdrPlusTarget != null || toneMappingRequired || initialImageOptions.softwareProcessing && !reducedVideoEffects(context) ||
            vlcCombinedSdrResidentEligible(com.ambient.tv.BuildConfig.VLC_SVP_HDR_BRIDGE && experimentalFeaturesEnabled &&
                VlcNativeRetirement.supported && !VlcNativeRetirement.isQuarantined, preserveHdrSource,
                effectiveVlcImageOptions(initialImageOptions, reducedVideoEffects(context), vlcSvpAllowed(context))),
        nativeHdrPreferred = nativeHdrPreferred && hdrPlusTarget == null)
    /** Live picture path. Software processing can still run swscale on this surface. */
    var usesAndroidSurfaceOutput by mutableStateOf(!vulkanOutput)
        private set
    private var vulkanSurfaceChecked = false
    private var vulkanProbePending = false
    private var vulkanProbeGeneration = 0L

    private fun invalidateVulkanProbe() {
        vulkanSurfaceChecked = false
        vulkanProbePending = false
        vulkanProbeGeneration++
        vulkanOutputWatch.reset()
        ahbOpeningWatch.reset()
    }
    private val vulkanOutputWatch = VlcVulkanOutputWatch()
    private val ahbOpeningWatch = VlcAhbOpeningWatch()
    var accelerationFallback: String? = if (!audioOnly && videoOutputMode == "vulkan" && !vulkanOutput)
        if (nativeHdrPreferred) "Vulkan → Android: native HDR surface" else "Vulkan → Android: unavailable" else null
        private set
    private val vulkanRequested = !audioOnly && videoOutputMode == "vulkan"
    // Before the startup probe finishes the plan is the provisional safe path, not a verdict.
    init { if (accelerationFallback != null && !nativeHdrPreferred && VideoAccelerationRuntime.capabilities.value.checked) VideoAccelerationRuntime.notifyUnavailable() }
    /** VLC renders the picture itself (libplacebo, GL tone mapping, or no MediaCodec direct rendering). */
    val rendersVideoOnGpu: Boolean get() = !audioOnly &&
        (vulkanOutput || toneMappingRequired || configuredSoftwareProcessing || configuredSvpMode != "off")
    /**
     * "Renderauflösung" ([gpuRenderAtPanelResolution]). The direct MediaCodec path never fixes the
     * buffer size; before, every VLC surface was forced to the physical 4K mode.
     */
    val gpuRenderAtPanel: Boolean get() = com.ambient.tv.ui.player.gpuRenderAtPanelResolution(
        videoImagePreferences(context).gpuRenderResolutionKey, rendersVideoOnGpu,
        com.ambient.tv.ui.player.performanceProfile(context).lowEndDevice,
        effectiveImage().copy(svpMode = "off", svp = VlcImageOptions().svp, frameTransport = "auto") != VlcImageOptions().normalized().copy(svp = VlcImageOptions().svp),
        preferPanelInAuto = vulkanOutput,
    )
    /** Confirmed SurfaceHolder size, independent of the UI and decoded source dimensions. */
    var renderSurfaceSize by mutableStateOf<Pair<Int, Int>?>(null)
        private set
    val videoOutputDescription: String get() = when {
        configuredHdrSceneMode != 0 -> "libplacebo / Vulkan · HDR10+ SVP"
        ahbExperimentActive && hdrPlusTarget != null -> "libplacebo / Vulkan · ${sourceHdrStandard?.label} → " +
            if (hdrPlusTarget.mode == 1) "HDR10/PQ (experimental)" else "HLG (experimental)"
        doviAhbActive -> "libplacebo / Vulkan · Dolby Vision AHB (experimental)"
        doviRpuDecoderRequired && vulkanOutput -> "libplacebo / Vulkan · Dolby Vision RPU (SW)"
        doviRpuDecoderRequired -> "OpenGL ES · Dolby Vision RPU (SW)"
        vulkanOutput -> "libplacebo / Vulkan"
        toneMappingRequired -> "OpenGL ES / HDR → SDR"
        else -> "Android Surface / OpenGL ES"
    }
    private var residentRejected = false
    // Initialized before configuredSvpMode and configuredResident evaluate the route.
    private var ahbCopyBackRetried = false
    private var ahbFallbackPending = false
    private val hdrSceneScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val hdrSceneHold = HdrScenePlaybackHold()
    private val preparationState = com.ambient.tv.ui.player.PlaybackPreparationState()
    override fun preparation(): com.ambient.tv.ui.player.PlaybackPreparation? = preparationState.current

    /** The viewer chose to watch now: retire the analysis and resume with the visible player. */
    override fun skipPreparation(): Boolean {
        if (released || !hdrSceneHold.active || hdrSceneJob?.isCompleted != false) return false
        desiredPlayWhenReady = true
        preparationState.clear()
        // The hold stays with the job; its retirement resumes playback through onIdle.
        cancelHdrScenePass()
        return true
    }
    private var hdrSceneJob: Job? = null
    private val hdrTransitions = HdrTransitionBarrier(
        dispatch = { work -> android.os.Handler(android.os.Looper.getMainLooper()).post { work() } },
        canRun = { !released && !restartStopFailed && !nativeAudioReleases.hasUncertainOwnership() },
        onIdle = { if (!nativeCommandsBlocked() && prepared && !openingOrRestarting && !ended && desiredPlayWhenReady) player.play() },
    )
    private fun deferHdrTransition(key: String, action: () -> Unit): Boolean {
        if (!hdrSceneRestartPending && hdrSceneSession == null && hdrSceneJob?.isCompleted == false) cancelHdrScenePass()
        return hdrTransitions.defer(key,action)
    }
    private var hdrSceneSession: HdrSceneSession? = null
    private val retiredHdrScenes = mutableListOf<HdrSceneSession>()
    private var hdrSceneAttempted = false
    private var hdrSceneRestartPending = false
    private var hdrSceneReattaching = false
    private var configuredHdrSceneMode = 0
    // The old extended AAR marker alone cannot prove the SVP renderer is linked.
    private val extendedHdrSceneVlc: Boolean get() =
        com.ambient.tv.BuildConfig.VLC_SVP_HDR_BRIDGE && experimentalFeaturesEnabled &&
            VlcNativeRetirement.supported && !VlcNativeRetirement.isQuarantined &&
            SvpNative.hdrResidentOutputsOrNull() != null
    private fun combinedHdrResidentRoute(): Boolean =
        extendedHdrSceneVlc && vulkanOutput && hdrPlusTarget != null && !ahbCopyBackRetried &&
            nativeHdrPreferred && sourceHdrStandard in setOf(HdrStandard.HDR10, HdrStandard.HLG,
                HdrStandard.HDR10_PLUS, HdrStandard.DOLBY_VISION)
    private fun combinedSdrResidentRoute(): Boolean =
        extendedHdrSceneVlc && vulkanOutput && !preserveHdrSource && !ahbCopyBackRetried
    private fun combinedResidentRoute(): Boolean = combinedHdrResidentRoute() || combinedSdrResidentRoute()
    private fun residentTransportAvailable(): Boolean =
        if (com.ambient.tv.BuildConfig.VLC_AHB_EXPERIMENT) combinedResidentRoute()
        else !vulkanOutput && (!preserveHdrSource || nativeHdrPreferred && svpStaticHdrResident(sourceHdrStandard))
    private fun hdrSceneOutputOptions(): List<String>? = runCatching {
        if (!combinedHdrResidentRoute() || sourceHdrStandard != HdrStandard.HDR10_PLUS || hdrPlusDisplayChanged())
            return@runCatching null
        val target = hdrPlusTarget ?: return@runCatching null
        if (target.mode != 1) return@runCatching null
        listOf("--vout=libplacebo,none", "--pl-gpu=pl_vulkan,none", "--vk-platform=vk_android,none",
            "--vk-device=${VideoAccelerationRuntime.capabilities.value.device.device}",
            "--vk-ambient-ahb", "--vk-ambient-hdr10plus", "--vk-ambient-hdr10plus-spatial",
            "--vk-ambient-hdr-target-transfer=${target.mode}", "--vk-ambient-hdr-target-min=${target.minNits}",
            "--vk-ambient-hdr-target-max=${target.maxNits}")
    }.getOrNull()

    private fun cancelHdrScenePass() {
        hdrTransitions.retire(hdrSceneJob)
        hdrSceneJob = null
        hdrSceneSession?.let { it.abort(); retiredHdrScenes += it }
        hdrSceneSession = null
        hdrSceneRestartPending = false
        hdrSceneAttempted = true
    }

    private fun maybeStartHdrScenePass() {
        if (hdrSceneAttempted || hdrSceneJob != null || released || !prepared || openingOrRestarting ||
            liveStream || audioOnly || startPositionMs > 0 || !nativeHdrPreferred ||
            sourceHdrStandard != HdrStandard.HDR10_PLUS || !imageOptions.svp.hdrTwoPass ||
            !imageOptions.svp.withFrameTransport(imageOptions.frameTransport).hardwareResident || imageOptions.svpMode == "off" || !vlcSvpAllowed(context) ||
            residentRejected || nativeCommandsBlocked() || audioSlaveUrl != null || hdrSceneOutputOptions() == null || !player.isSeekable || attachedView?.holder?.surface?.isValid != true ||
            !HdrScenePlanner.supportedSource(url) ||
            SvpNative.residentOutputsOrNull() == null || !VideoAccelerationRuntime.current(context).let { it.checked && it.device.render }) return
        val source = measuredSourceFps ?: return
        val target = svpOutputFps(svpDisplayFps(context), imageOptions.svp) ?: return
        val settings = imageOptions
        hdrSceneAttempted = true
        if (confirmedPlaybackTimeMs() > 250L) return
        hdrSceneJob = hdrSceneScope.launchHdrAnalysis {
            var owned: HdrSceneSession? = null
            var adopted = false
            var held = false
            val visiblePlayer = player
            try {
                coroutineContext.ensureActive()
                hdrSceneHold.acquire()
                held = true
                visiblePlayer.pause()
                if (confirmedPlaybackTimeMs() > 250L) return@launchHdrAnalysis
                preparationState.report(com.ambient.tv.ui.player.PlaybackPreparationPhase.SCAN)
                val result = try {
                HdrScenePlanner.scan(context, url, headers, source, target, true, File(context.noBackupFilesDir, "hdr-scene"), preparationState)
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { Timber.w(e, "VLC HDR scene plan unavailable"); null }
                if (result == null) { Timber.i("VLC automatic HDR10+ scene plan not supported for this file"); return@launchHdrAnalysis }
                owned = result
                if (released || player !== visiblePlayer || !prepared || openingOrRestarting || confirmedPlaybackTimeMs() > 250L || imageOptions != settings ||
                    attachedView?.holder?.surface?.isValid != true || kotlin.math.abs(result.plan.source-source) > 0.0001 ||
                    svpOutputFps(svpDisplayFps(context), imageOptions.svp) != target) return@launchHdrAnalysis
                val route = hdrSceneOutputOptions() ?: return@launchHdrAnalysis
                val effective = vlcOptionsForNativeHdr(
                    effectiveVlcImageOptions(settings,reducedVideoEffects(context),vlcSvpAllowed(context)),
                    nativeHdrPreferred,sourceHdrStandard,true)
                if (effective.svpMode == "off") return@launchHdrAnalysis
                val options = vlcImageMediaOptions(effective,target,true,result.vlcOptions())
                    .filter { it.startsWith(":video-filter=") || it in setOf(":mediacodec-dr",":no-mediacodec-dr") }
                    .map { "--"+it.removePrefix(":") } + route
                coroutineContext.ensureActive()
                val profile = "vlc|$effective|$target|${route.joinToString("|")}"
                preparationState.report(com.ambient.tv.ui.player.PlaybackPreparationPhase.CAPTURE, 0f)
                val captureProgress = preparationState.reporter(com.ambient.tv.ui.player.PlaybackPreparationPhase.CAPTURE)
                val analyzed = try { result.withRangeCancellation { result.restoreCapture(profile) || HdrOffscreenAnalysis.vlc(context,result,options,captureProgress) } }
                    catch (e: kotlinx.coroutines.CancellationException) { throw e }
                    catch (e: Exception) { Timber.w(e,"VLC offscreen HDR capture unavailable"); false }
                coroutineContext.ensureActive()
                if (!analyzed) { result.discardIncompleteCapture(); return@launchHdrAnalysis }
                result.persistCapture(profile)
                if (released || ended || player !== visiblePlayer || !prepared || openingOrRestarting || imageOptions != settings ||
                    attachedView?.holder?.surface?.isValid != true || !result.valid()) return@launchHdrAnalysis
                hdrSceneHold.release()
                hdrSceneSession = result
                adopted = true
                restartHdrScenePass()
            } finally {
                preparationState.clear()
                try { if (!adopted) owned?.cleanupAndAwait() }
                finally { if (held) {
                    val restoreVisiblePlayer = hdrSceneHold.active
                    hdrSceneHold.release()
                    // A cancelled analysis must never resume a replaced/released player.
                    if (restoreVisiblePlayer && !adopted && !hdrTransitions.waiting && !nativeCommandsBlocked() && !nativeAudioReleases.hasUncertainOwnership() && !ended && player === visiblePlayer && prepared &&
                        !openingOrRestarting && errorMessage == null && desiredPlayWhenReady) visiblePlayer.play()
                } }
            }
        }
    }

    private fun restartHdrScenePass() {
        hdrSceneRestartPending = true
        rememberTrackSelection()
        pendingRestorePositionMs = null
        restartAfterStop(0L, desiredPlayWhenReady)
    }

    private fun hdrScenePlaybackEnded() {
        val session = hdrSceneSession
        if (session?.mode == 1 && session.advance()) {
            openingOrRestarting = true
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                if (!released && hdrSceneSession === session) restartHdrScenePass()
            }
            return
        }
        if (session != null) cancelHdrScenePass()
        ended = true
    }

    private fun hdrResidentAvailable(): Boolean = nativeHdrPreferred && residentTransportAvailable() &&
        !residentRejected && !audioOnly &&
        (svpStaticHdrResident(sourceHdrStandard) || combinedHdrResidentRoute()) &&
        svpResidentRequested(com.ambient.tv.data.local.SvpOptions(hardwareResident = true,
            hdrTwoPass = hdrSceneSession != null, maxHeight = if (hdrSceneSession != null) 2160 else 1080), measuredSourceSize?.first, measuredSourceSize?.second) &&
        com.ambient.tv.BuildConfig.VLC_SVP &&
        SvpNative.residentOutputsOrNull() != null && VideoAccelerationRuntime.current(context).let { it.checked && it.device.render }
    private fun effectiveImage(): VlcImageOptions = vlcOptionsForNativeHdr(
        effectiveVlcImageOptions(if (imageProcessingFallback) imageOptions.copy(softwareProcessing = false) else imageOptions, reducedVideoEffects(context), vlcSvpAllowed(context)), nativeHdrPreferred, sourceHdrStandard, hdrResidentAvailable(), combinedHdrResidentRoute())
        .let { if (it.svpMode != "off" && !vlcSvpApplies(measuredSourceFps, svpOutputFps(svpDisplayFps(context), it.svp), it.svp, measuredSourceSize?.first, measuredSourceSize?.second)) it.copy(svpMode = "off") else it }
    /** Source frame rate of the video track once known; SVP is bypassed when it already meets the target. */
    private var measuredSourceFps: Double? = null
    /** Source size once known; SVP stays off above the configured resolution limit. */
    private var measuredSourceSize: Pair<Int, Int>? = null
    private fun currentSourceSize(): Pair<Int, Int>? = runCatching { trackAccess.currentVideoTrack }.getOrNull()
        ?.takeIf { it.width > 0 && it.height > 0 }?.let { it.width to it.height }
    /** libVLC exposes no filter metadata: the shared native counter shows whether frames are synthesized. */
    private var svpFramesSeen = -1L
    private var svpFramesChangedAt = 0L
    private var svpHasProgress = false
    private fun currentSourceFps(): Double? = runCatching { trackAccess.currentVideoTrack }.getOrNull()
        ?.takeIf { it.frameRateDen > 0 && it.frameRateNum > 0 }?.let { it.frameRateNum.toDouble() / it.frameRateDen }
    private var configuredSvpMode = vlcOptionsForNativeHdr(
        effectiveVlcImageOptions(initialImageOptions, reducedVideoEffects(context), vlcSvpAllowed(context)), nativeHdrPreferred, sourceHdrStandard, hdrResidentAvailable(), combinedHdrResidentRoute()).svpMode
    private var configuredSoftwareProcessing = vlcOptionsForNativeHdr(
        effectiveVlcImageOptions(initialImageOptions, reducedVideoEffects(context), vlcSvpAllowed(context)), nativeHdrPreferred, sourceHdrStandard, hdrResidentAvailable(), combinedHdrResidentRoute()).softwareProcessing
    private var configuredFrameTransport = initialImageOptions.normalized().frameTransport
    private var configuredSvpOptions = effectiveVlcImageOptions(initialImageOptions, reducedVideoEffects(context), vlcSvpAllowed(context)).svp
    private var configuredSvpRate = svpOutputFps(svpDisplayFps(context), configuredSvpOptions)
    internal var deinterlaceMode by mutableStateOf(initialDeinterlaceMode)
        private set
    internal var deinterlaceFilter by mutableStateOf(com.ambient.tv.data.local.DeinterlaceCatalog.normalize("vlc", initialDeinterlaceFilter))
        private set
    private var configuredDeinterlaceMode = if (preserveHdrSource) "off" else deinterlaceMode
    private var configuredDeinterlaceFilter = if (preserveHdrSource) "auto" else effectiveDeinterlaceFilter(deinterlaceFilter, reducedVideoEffects(context))
    private var residentLastOutput: Long? = null
    private var residentLastProgressMs = 0L
    private var residentHasProgress = false
    private fun residentOutputCount(): Long? = if (combinedResidentRoute()) SvpNative.hdrResidentOutputsOrNull() else SvpNative.residentOutputsOrNull()
    private fun wantsResident(options: VlcImageOptions, deint: String): Boolean =
        !residentRejected && !audioOnly && residentTransportAvailable() && (!preserveHdrSource || hdrResidentAvailable()) && deint == "off" &&
            !options.softwareProcessing && options.svpMode != "off" &&
            svpResidentRequested(options.svp, measuredSourceSize?.first, measuredSourceSize?.second) &&
            com.ambient.tv.BuildConfig.VLC_SVP && SvpNative.residentOutputsOrNull() != null &&
            VideoAccelerationRuntime.current(context).let { it.checked && it.device.render }
    private var configuredResident = wantsResident(initialImageOptions.copy(svpMode = configuredSvpMode,
        svp = configuredSvpOptions, softwareProcessing = configuredSoftwareProcessing), configuredDeinterlaceMode)
    // Serialize the posted fallback with Surface callbacks and other reopens.
    private var vulkanFallbackPosted = false
    private val ahbExperimentActive: Boolean get() = (configuredFrameTransport != "copy" || hdrPlusTarget != null) && vlcAhbExperimentEligible(
        com.ambient.tv.BuildConfig.VLC_AHB_EXPERIMENT &&
            experimentalFeaturesEnabled && VlcNativeRetirement.supported,
        vulkanOutput, preserveHdrSource,
        configuredSoftwareProcessing, if (configuredResident && combinedResidentRoute()) "off" else configuredSvpMode,
        configuredDeinterlaceMode, ahbCopyBackRetried,
        supportedHdrGpu = android.os.Build.VERSION.SDK_INT >= 34 &&
            (!nativeHdrPreferred || hdrPlusTarget != null) &&
            (sourceHdrStandard == HdrStandard.HDR10 || sourceHdrStandard == HdrStandard.HLG ||
             sourceHdrStandard == HdrStandard.HDR10_PLUS ||
             (sourceHdrStandard == HdrStandard.DOLBY_VISION && com.ambient.tv.BuildConfig.VLC_DOVI_AHB_EXPERIMENT &&
                 experimentalFeaturesEnabled)),
    )
    private val doviAhbActive: Boolean get() = ahbExperimentActive &&
        com.ambient.tv.BuildConfig.VLC_DOVI_AHB_EXPERIMENT &&
        experimentalFeaturesEnabled &&
        sourceHdrStandard == HdrStandard.DOLBY_VISION
    override val usesFrameInterpolation: Boolean
        get() = effectiveImage().svpMode != "off"
    /** An option this LibVLC build does not know fails the whole instance: retry without the subtitle look. */
    private fun createLibVlc(): LibVLC {
        VlcNativeRetirement.ensureAvailable()
        return runCatching { createLibVlc(subtitleLook = true) }.getOrElse { error ->
            VlcNativeRetirement.ensureAvailable()
            if (configuredResident) {
                Timber.w(error, "VLC rejected SVP resident transport; retaining the normal renderer")
                residentRejected = true
                cancelHdrScenePass()
                configuredHdrSceneMode = 0
                configuredResident = false
                if (preserveHdrSource) configuredSvpMode = "off"
                runCatching { createLibVlc(subtitleLook = true) }.getOrElse {
                    VlcNativeRetirement.ensureAvailable()
                    createLibVlc(subtitleLook = false)
                }
            } else {
                Timber.w(error, "VLC rejected the subtitle look options; using its defaults")
                createLibVlc(subtitleLook = false)
            }
        }
    }
    private fun createLibVlc(subtitleLook: Boolean) = LibVLC(
        context,
        arrayListOf(
            "--network-caching=1200",
            "--audio-time-stretch",
            "--audiotrack-session-id=${nightProcessing.sessionId}",
            if (doviRpuDecoderRequired) "--avcodec-hw=none" else "--avcodec-hw=any",
            "--clock-jitter=0",
            // Release players stay quiet unless a hung native stop armed full logs (VlcStopTrace).
            if (com.ambient.tv.BuildConfig.DEBUG || nativeTrace) "--verbose=2" else "--verbose=0",
        ).apply {
            // Text subtitle look from Settings › Subtitles (freetype renderer, instance level).
            if (subtitleLook) addAll(videoImagePreferences(context).subtitleAppearance.vlcOptions())
            addAll(vlcDeinterlaceOptions(configuredDeinterlaceMode, configuredDeinterlaceFilter))
            // VLC 4's vout filter chain is inherited from the instance/player,
            // not from Media options. Media-only video-filter is silently ignored.
            addAll(vlcImageMediaOptions(VlcImageOptions(svpMode = configuredSvpMode, svp = configuredSvpOptions), configuredSvpRate, configuredResident, hdrSceneSession?.vlcOptions().orEmpty())
                .filter { it.startsWith(":video-filter=") || it in setOf(":no-mediacodec-dr", ":mediacodec-dr", ":mediacodec-svp-vulkan") }
                .filterNot { com.ambient.tv.BuildConfig.VLC_AHB_EXPERIMENT && it == ":mediacodec-svp-vulkan" }
                .map { "--" + it.removePrefix(":") })
            // VLC 4 owns vout at player level, not at input/media level.
            // "none" ends implicit module search so a failed Vulkan initialization
            // reaches our observable default-path retry instead of silently using GL.
            addAll(vlcHdrToSdrOutputOptions(vulkanOutput, toneMappingRequired))
            if (configuredResident && !com.ambient.tv.BuildConfig.VLC_AHB_EXPERIMENT) add("--vout=android-display")
            if (vulkanOutput) addAll(listOf(
                "--vout=libplacebo,none", "--pl-gpu=pl_vulkan,none",
                "--vk-platform=vk_android,none",
                "--vk-device=${VideoAccelerationRuntime.capabilities.value.device.device}",
                if (ahbExperimentActive) "--vk-ambient-ahb" else "--no-mediacodec-dr",
            ))
            if (ahbExperimentActive && sourceHdrStandard == HdrStandard.HDR10_PLUS) {
                add("--vk-ambient-hdr10plus")
                if (com.ambient.tv.BuildConfig.VLC_HDR10PLUS_SPATIAL_EXPERIMENT &&
                    experimentalFeaturesEnabled &&
                    (toneMappingRequired || hdrPlusTarget != null)) {
                    add("--vk-ambient-hdr10plus-spatial")
                }
            }
            if (ahbExperimentActive) hdrPlusTarget?.let {
                add("--vk-ambient-hdr-target-transfer=${it.mode}")
                add("--vk-ambient-hdr-target-min=${it.minNits}")
                add("--vk-ambient-hdr-target-max=${it.maxNits}")
            }
            if (doviAhbActive) {
                add("--vk-ambient-dovi-ahb")
                if (com.ambient.tv.BuildConfig.VLC_DOVI_FEL_EXPERIMENT &&
                    experimentalFeaturesEnabled)
                    add("--vk-ambient-dovi-fel")
            }
            // MediaCodec copy-back lacks VLC's DOVI picture ancillary. Use
            // avcodec's RPU-aware software decoder, but keep the GPU renderer.
            if (doviRpuDecoderRequired) add("--no-mediacodec")
        },
    )
    /** Decided once per player, before its first LibVLC instance (also used for any rebuild of it). */
    private val nativeTrace = !com.ambient.tv.BuildConfig.DEBUG && VlcStopTrace.takeVerboseSession(context)
    private var libVlc = createLibVlc()
    /** A DV-surface swap retires a player asynchronously; its LibVLC must outlive it. */
    private val libVlcRelease = VlcLibraryReleaseGate<LibVLC> { it.release() }
    private fun createPlayerWithNewLibrary(library: LibVLC): MediaPlayer =
        try { MediaPlayer(library) } catch (failure: Throwable) {
            VlcNativeRetirement.releaseUnopenedLibrary(library)
            throw failure
        }
    var player = createPlayerWithNewLibrary(libVlc)
        private set
    private val timedMetadataInbox = VlcTimedMetadataInbox()
    private var timedMetadataReceiver: VlcTimedMetadataReceiver? = null
    /** Timestamped raw boxes, scoped to this controller and current media. */
    val timedMetadata = timedMetadataInbox.events

    private fun closeTimedMetadataReceiver() {
        timedMetadataInbox.beginSession()
        timedMetadataReceiver?.close()
        timedMetadataReceiver = null
    }
    internal var trackAccess = VlcTrackAccess(player)
        private set
    // libVLC exposes only a small native HTTP-header subset. Relay arbitrary supplied
    // headers for direct streams and capability-scoped HLS/DASH without exposing
    // credentials to the native MRL.
    private val needsHeaderRelay = url.startsWith("http", ignoreCase = true) &&
        headers.keys.any { key -> key.lowercase(java.util.Locale.ROOT) !in setOf("user-agent", "referer", "cookie") }
    private val relaySupported = vlcHttpRelaySupported(url)
    private val authProxy: AuthenticatedStreamProxy? =
        if (needsHeaderRelay && relaySupported)
            runCatching { AuthenticatedStreamProxy(url, headers.toMap()) }.getOrNull() else null
    // Separate audio has an independent upstream and capability. Never forward the primary
    // video's credentials to a different origin; both URLs must be explicit HTTP media files.
    private val audioAuthProxy: AuthenticatedStreamProxy? =
        audioSlaveUrl?.takeIf { needsHeaderRelay && vlcDirectHttpRelaySupported(it) && vlcSameHttpOrigin(url, it) }
            ?.let { audioUrl -> runCatching { AuthenticatedStreamProxy(audioUrl, headers.toMap()) }.getOrNull() }
    var errorMessage by mutableStateOf<String?>(null)
        private set
    var ended by mutableStateOf(false)
        private set
    private var attachedView: SurfaceView? = null
    private var pendingAttachView: SurfaceView? = null
    private var deferredPrepareGeneration = 0
    private val hdrOutput = SdrHdrSurfaceOutput(
        disconnect = { if (!nativeCommandsBlocked()) player.vlcVout.detachViews() },
        routeInput = { surface ->
            if (!nativeCommandsBlocked()) {
                player.vlcVout.setVideoSurface(surface, null)
                player.vlcVout.attachViews()
            }
        },
        restore = { view ->
            if (!nativeCommandsBlocked() && attachedView === view) {
                player.vlcVout.setVideoView(view)
                player.vlcVout.attachViews()
                reportWindowSize(view.holder.surfaceFrame.width(), view.holder.surfaceFrame.height())
            }
        },
        unsafeRestore = {
            pendingAttachView = null
            if (!nativeCommandsBlocked()) {
                pause()
                player.setVideoTrackEnabled(false)
                errorMessage = context.getString(R.string.sdr_to_hdr_restore_failed)
            }
        },
    )
    override fun updateSdrToHdr(request: SdrToHdrRequest?): SdrToHdrStatus {
        if (request == null || nativeCommandsBlocked() || preserveHdrSource) return hdrOutput.update(null, false, 0, 0, 0f)
        val track = if (nativeCommandsBlocked()) null else runCatching { trackAccess.currentVideoTrack }.getOrNull()
        val fps = track?.takeIf { it.frameRateDen > 0 }?.let { it.frameRateNum.toFloat() / it.frameRateDen } ?: 0f
        // Start only while frames flow; a confirmed session survives pause and seek so the TV
        // does not switch HDR -> SDR -> HDR (an HDMI resync each time) around every pause.
        val eligible = !released && !vulkanOutput && prepared && !openingOrRestarting &&
            !ended && errorMessage == null && (player.isPlaying || hdrOutput.active) && !audioVisualizationEnabled &&
            !userVideoDisabled && !reducedVideoEffects(context) && !imageOptions.softwareProcessing &&
            imageOptions.svpMode == "off" && track?.orientation == 0 && track.projection == 0
        return hdrOutput.update(request, eligible, track?.width ?: 0, track?.height ?: 0, fps,
            playing = player.isPlaying && !com.ambient.tv.ui.player.PlaybackOutputTransition.active())
    }
    override fun uiHdrStandard(): HdrStandard? {
        // Never consult a retiring/disabled/ended surface or infer HDR from source labels.
        if (nativeCommandsBlocked() || !prepared || !nativeMediaOpened || openingOrRestarting ||
            ended || errorMessage != null || audioOnly || userVideoDisabled || audioVisualizationEnabled) return null
        if (hdrOutput.active) return HdrStandard.HDR10
        if (hdrOutput.ownsSurface) return null
        // A reused Surface may retain its previous producer tag. Only examine a route
        // configured for HDR, never a known tone-mapped SDR/ordinary SDR route.
        val configuredForHdr = nativeHdrPreferred || vulkanOutput && ahbExperimentActive && hdrPlusTarget != null
        if (!configuredForHdr || !VulkanNativeProbe.available) return null
        val surface = attachedView?.holder?.surface?.takeIf { it.isValid } ?: return null
        val dataSpace = runCatching { VulkanNativeProbe.dataSpace(surface) }.getOrDefault(0)
        return com.ambient.tv.ui.player.hdrSurfaceTransferStandard(dataSpace)
    }
    override fun sdrToHdrPath(): com.ambient.tv.ui.display.SdrToHdrPath {
        val track = if (nativeCommandsBlocked()) null else runCatching { trackAccess.currentVideoTrack }.getOrNull()
        val fps = track?.takeIf { it.frameRateDen > 0 }?.let { it.frameRateNum.toFloat() / it.frameRateDen } ?: 0f
        val reason = when {
            released || !prepared || ended || track == null -> SdrToHdrUnavailableReason.NOT_READY
            errorMessage != null -> SdrToHdrUnavailableReason.OUTPUT_FAILED
            preserveHdrSource -> SdrToHdrUnavailableReason.SOURCE_NOT_SDR
            vulkanOutput -> SdrToHdrUnavailableReason.PLAYER_OUTPUT
            reducedVideoEffects(context) -> SdrToHdrUnavailableReason.REDUCED_EFFECTS
            audioVisualizationEnabled || imageOptions.softwareProcessing || imageOptions.svpMode != "off" ||
                userVideoDisabled || track.orientation != 0 || track.projection != 0 -> SdrToHdrUnavailableReason.FILTER_CONFLICT
            hdrOutput.unavailableReason != null -> hdrOutput.unavailableReason
            attachedView?.holder?.surfaceFrame == null -> SdrToHdrUnavailableReason.NOT_READY
            attachedView?.holder?.surfaceFrame?.let { !com.ambient.tv.ui.player.sdrHdrSizeAllowed(it.width(), it.height(), fps) } == true -> SdrToHdrUnavailableReason.FRAME_BUDGET
            else -> null
        }
        return com.ambient.tv.ui.display.SdrToHdrPath(
            kind = if (vulkanOutput) com.ambient.tv.ui.display.SdrToHdrPlayerKind.VLC_VULKAN
            else com.ambient.tv.ui.display.SdrToHdrPlayerKind.VLC_GL,
            width = track?.width ?: 0, height = track?.height ?: 0, fps = fps,
            blocked = reason != null, reason = reason,
        )
    }
    private val dvResumeWorkaround get() = !liveStream &&
        com.ambient.tv.ui.player.needsDolbyVisionResumePriming(android.os.Build.MANUFACTURER,
            android.os.Build.VERSION.SDK_INT, sourceHdrStandard, 1L)
    private var dvPrimeTask: Runnable? = null
    private var dvPrimeWaiting = false
    private var dvPrimeActive = false
    private var dvSurfacePosition: Long? = null

    private fun finishDvPrime() {
        dvPrimeTask?.let(pendingSeekHandler::removeCallbacks)
        dvPrimeTask = null
        dvPrimeWaiting = false
        dvPrimeActive = false
        if (!nativeCommandsBlocked()) restorePausedSeekVolume()
    }

    private fun beginDvPrime() {
        dvPrimeTask?.let(pendingSeekHandler::removeCallbacks)
        dvPrimeWaiting = true
        dvPrimeActive = true
        if (pausedSeekVolume == null) pausedSeekVolume = player.volume.takeIf { it >= 0 } ?: 100
        Timber.i("DV VLC prime volume=%s", pausedSeekVolume)
        player.setVolume(0)
        val deadline = android.os.SystemClock.elapsedRealtime() + 8_000L
        val task = object : Runnable {
            override fun run() {
                if (nativeCommandsBlocked() || !dvPrimeWaiting) return
                // VLC counts submitted pictures, not Android's first presented frame.
                // Let the NVIDIA DV presentation pipeline settle before flushing it
                // for the resume seek (P8.1 can otherwise keep a black surface).
                if ((readRuntimeCounters { VlcMediaCounterReader.int(it, "displayedPictures") } ?: 0) >= 3 && player.time >= 1_000L) {
                    dvPrimeWaiting = false
                    dvPrimeTask = null
                    Timber.i("DV VLC first frame primed; seek target=%s", pendingRestorePositionMs)
                    pendingRestorePositionMs?.let(::seekTo)
                    return
                }
                if (android.os.SystemClock.elapsedRealtime() >= deadline) {
                    dvPrimeWaiting = false
                    dvPrimeActive = false
                    dvPrimeTask = null
                    errorMessage = context.getString(R.string.player_seek_failed)
                    player.pause()
                    restorePausedSeekVolume()
                    return
                }
                pendingSeekHandler.postDelayed(this, 50L)
            }
        }
        dvPrimeTask = task
        pendingSeekHandler.postDelayed(task, 50L)
    }

    private var prepared = false
    private var nativeMediaOpened = false
    // Native VLC 4 stop waits for Stopped. All internal reopens share one asynchronous
    // stop, then apply the newest requested position/play state on the main thread.
    private var restartStop: java.util.concurrent.CompletableFuture<Unit>? = null
    // Non-null until a fully destroyed player has been replaced. Unlike an
    // ordinary stop, this future owns BOTH the player and library release.
    private var rebuildRetirement: java.util.concurrent.CompletableFuture<Unit>? = null
    private var restartDurationMs = 0L
    private var forceOutputRebuild = false
    private var restartStopFailed = false
    private var headerRelayFailed = false
    private var dvRetirementPending = false
    // All main-thread callbacks must recheck after a call that can initiate a reopen.
    private fun nativeCommandsBlocked(): Boolean = released || restartStopFailed || VlcNativeRetirement.isQuarantined || nativeAudioReleases.hasUncertainOwnership() ||
        vulkanFallbackPosted || restartStop != null || rebuildRetirement != null || dvRetirementPending
    private val previousAudioRelease = nativeAudioReleases.snapshot()
    internal val previousReleasePending: Boolean get() = !previousAudioRelease.isDone
    private val createdAt = android.os.SystemClock.elapsedRealtime()
    private var awaitingAudioRelease = false
    /** Null until the previous player's teardown settled (main thread). */
    private var previousReleaseOutcome: PreviousReleaseOutcome? = null
    /**
     * The previous player is still closing its output: a short hint, not an error. Only after
     * [PREVIOUS_RELEASE_LIMIT_MS] does this player report one (and Live TV picks another renderer).
     */
    var waitingForPreviousPlayer by mutableStateOf(false)
        private set
    private var released = false
    private var desiredPlayWhenReady = true
    private var streamOpenRetried = false
    // Last known playback or requested resume clock. VLC can report zero while opening.
    private var lastPlaybackTimeMs = startPositionMs.coerceAtLeast(0L)
    private var lastPlaybackSeekable = false
    private var streamRetryPlayingSince = 0L
    private var openingOrRestarting = true
    private val seekState = VlcSeekState().apply {
        if (!liveStream && startPositionMs > 0L) request(startPositionMs)
    }
    private var nextMetadataSeekId = 0L
    private var metadataSeekId = 0L
    private val taggedSeekMethod by lazy {
        runCatching { MediaPlayer::class.java.getMethod("ambientSetTimeWithId", java.lang.Long.TYPE, java.lang.Long.TYPE) }.getOrNull()
    }
    private val seekResultMethod by lazy {
        runCatching { MediaPlayer::class.java.getMethod("ambientSeekResult") }.getOrNull()
    }
    private var pendingRestorePositionMs: Long?
        get() = seekState.targetMs
        set(value) {
            if (value == null) {
                seekState.clear()
                metadataSeekId = 0L
            } else {
                seekState.request(value)
                metadataSeekId = ++nextMetadataSeekId
            }
        }
    private val pendingSeekHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var pendingSeekTask: Runnable? = null
    private var pauseAfterRestorePositionMs: Long? = null
    private var pausedSeekVolume: Int? = null
    private var outputMuteVolume: Int? = null
    private var deferredOutputMute: Boolean? = null
    override fun setOutputMuted(muted: Boolean) {
        if (released) return
        if (nativeCommandsBlocked()) { deferredOutputMute = muted; return }
        deferredOutputMute = null
        if (muted) {
            if (outputMuteVolume == null) outputMuteVolume = pausedSeekVolume ?: player.volume.takeIf { it >= 0 } ?: 100
            player.setVolume(0)
        } else {
            val volume = outputMuteVolume ?: return
            outputMuteVolume = null
            if (pausedSeekVolume == null) player.setVolume(volume)
        }
    }
    private fun restorePausedSeekVolume() {
        if (nativeCommandsBlocked()) return
        if (outputMuteVolume != null) {
            pausedSeekVolume = null
            return
        }
        pausedSeekVolume?.let {
            val result = player.setVolume(it)
            Timber.i("VLC seek volume restored target=%d actual=%d result=%d", it, player.volume, result)
        }
        pausedSeekVolume = null
    }
    private var detachedVideoTrack: Int? = null
    private var resumeVideoSeekMs: Long? = null
    private var videoRestoreTask: Runnable? = null
    private var userVideoDisabled = false
    private val renderCheckHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var renderCheckTask: Runnable? = null
    private var renderCheckSignature: String? = null
    private var dismissedRenderCheckSignature: String? = null
    /** Signature accepted via "keep watching anyway"; captured into title settings on stop. */
    val overloadContinueSignature: String? get() = dismissedRenderCheckSignature
    /** Set after LibVLC loses too many pictures while a live processing change is active. */
    var overloadDropPercent: Double? = null
        private set
    var renderOverloaded by mutableStateOf(false)
        private set
    fun dismissRenderOverload() {
        renderOverloaded = false
        dismissedRenderCheckSignature = renderCheckSignature
    }

    /** Restore a previously accepted "keep watching anyway" for this title's filter set. */
    fun restoreOverloadContinue(signature: String?) {
        dismissedRenderCheckSignature = signature?.takeIf { it.isNotBlank() }
    }

    fun continueDespiteOverload() {
        dismissRenderOverload()
        play()
    }

    /** One lighter step (SVP, software filters, CPU deinterlacer), kept like a manual change; the next sample re-checks. */
    val canReduceAfterOverload: Boolean
        get() = vlcImageOptionsAfterOverload(imageOptions) != null ||
            vlcDeinterlaceFilterAfterOverload(deinterlaceMode, deinterlaceFilter) != null

    fun reduceAfterOverload() {
        renderOverloaded = false
        val lighter = vlcImageOptionsAfterOverload(imageOptions)
        val filter = vlcDeinterlaceFilterAfterOverload(deinterlaceMode, deinterlaceFilter)
        // Resume first: the reopen below keeps whatever play state is wanted.
        play()
        when {
            lighter != null -> updateImageOptions(lighter)
            filter != null -> setDeinterlace(deinterlaceMode, filter)
        }
    }
    private val surfaceCallback = object : IVLCVout.Callback {
        override fun onSurfacesCreated(vout: IVLCVout) {
            if (released || vout !== player.vlcVout) return
            invalidateGeometry(reset = true)
            attachedView?.let(::restoreVideoTrackWhenSurfaceIsReady)
        }
        override fun onSurfacesDestroyed(vout: IVLCVout) {
            if (released || vout !== player.vlcVout) return
            invalidateGeometry(reset = true)
            invalidateVulkanProbe()
            attachedView?.let { view -> videoRestoreTask?.let(view::removeCallbacks) }
            videoRestoreTask = null
        }
    }

    /**
     * libVLC scales into the vout only once it knows the target geometry. Without this the picture
     * is rendered at source resolution anchored to the surface origin instead of filling it.
     */
    private val surfaceSizeCallback = object : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) {
            val view = attachedView ?: return
            if (released || view.holder !== holder) return
            // AWindow detaches itself on surfaceDestroyed (including a buffer-size change).
            // The SurfaceView can survive that event, so Compose will not call attach again.
            if (vulkanFallbackPosted || restartStop != null || restartStopFailed || dvRetirementPending) return
            if (!player.vlcVout.areViewsAttached()) {
                player.vlcVout.setVideoView(view)
                player.vlcVout.attachViews()
            }
            reportWindowSize(holder.surfaceFrame.width(), holder.surfaceFrame.height())
            restoreVideoTrackWhenSurfaceIsReady(view)
        }
        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            if (attachedView?.holder === holder) reportWindowSize(width, height)
        }
        override fun surfaceDestroyed(holder: SurfaceHolder) {
            if (attachedView?.holder === holder) {
                renderSurfaceSize = null
                // A surviving SurfaceView may get an entirely new native window.
                invalidateVulkanProbe()
                // The window is valid only until this callback returns. Without this the GL
                // vout kept swapping into the abandoned BufferQueue (Philips TA1: every 80 ms),
                // never closed, and the later native stop timed out after 15 s (quarantine).
                if (!released && !nativeCommandsBlocked() && !VlcNativeRetirement.isQuarantined) {
                    Timber.i("AV-AUDIT VLC surfaceDestroyed: disabling video before the window goes (track=%d)",
                        trackAccess.videoTrack)
                    trackAccess.videoTrack.takeIf { it >= 0 }?.let { detachedVideoTrack = it }
                    runCatching { player.setVideoTrackEnabled(false) }
                        .onFailure { Timber.w(it, "VLC video disable on surfaceDestroyed failed") }
                }
            }
        }
    }

    private fun reportWindowSize(width: Int, height: Int) {
        if (released || width <= 0 || height <= 0) return
        renderSurfaceSize = width to height
        // Native stop owns the MediaPlayer until completion. Geometry is re-applied when
        // its new media opens instead of racing that stop on the main thread.
        if (vulkanFallbackPosted || restartStop != null || restartStopFailed || dvRetirementPending) return
        runCatching {
            // The host already fits the surface. Fill it instead of preserving source DAR again.
            player.setAspectRatio("$width:$height")
            player.setScale(0f)
            player.vlcVout.setWindowSize(width, height)
        }
            .onFailure { Timber.w(it, "AV-AUDIT VLC: setWindowSize(%d, %d) failed", width, height) }
    }
    var imageOptions by mutableStateOf(initialImageOptions.normalized())
        private set
    var saveImageDefaults by mutableStateOf(false)
    var imageProcessingFallback by mutableStateOf(false)
        private set
    private var pendingImageTrackSelection: Triple<Int, Int, Float>? = null
    private val audioSelectionIntent = VlcAudioSelectionIntent()
    private var requestedSubtitleId: Int? = null
    private var pendingAudioTrackId: Int? = null
    private var audioTrackCheck: Runnable? = null
    private var audioTrackRequestEpoch = 0L
    // VLC 3/4 bindings may expose different event sets; use the event when present,
    // with the bounded selected-ID observation as the compatibility path.
    private val esSelectedEvent = runCatching {
        MediaPlayer.Event::class.java.getField("ESSelected").getInt(null)
    }.getOrNull()
    internal var restoredOutputAudioSelection = false
        private set

    internal fun captureOutputRestartState(): (VlcPlaybackController) -> Unit {
        val selection = pendingImageTrackSelection ?: if (!nativeCommandsBlocked() && nativeMediaOpened)
            Triple(trackAccess.audioTrack, trackAccess.spuTrack, player.rate) else null
        val intendedAudio = audioSelectionIntent.restorable(pendingAudioTrackId, selection?.first)
        val trackIds = trackAccess.snapshotIds()
        return { target ->
            target.trackAccess.restoreIds(trackIds)
            target.pendingImageTrackSelection = selection
            intendedAudio?.let(target.audioSelectionIntent::defer)
            target.restoredOutputAudioSelection = intendedAudio != null
        }
    }
    var audioVisualizationEnabled by mutableStateOf(initialAudioVisualization && !bitstreamPermitted)
        private set
    private val mutableVideoPresentation = MutableStateFlow(VideoPresentation())
    val videoPresentation = mutableVideoPresentation.asStateFlow()

    private val mutableGeometrySignal = MutableStateFlow(VlcGeometrySignal())
    internal val geometrySignal = mutableGeometrySignal.asStateFlow()
    private fun invalidateGeometry(reset: Boolean = false, closed: Boolean = false) {
        mutableGeometrySignal.update { it.next(reset, closed) }
    }
    // Bindings differ across VLC versions; missing format events are covered by the timed fallback.
    private val geometryEvents = listOf("Vout", "ESDeleted", "ESSelected", "ESUpdated").mapNotNull { name ->
        runCatching { MediaPlayer.Event::class.java.getField(name).getInt(null) }.getOrNull()
    }.toSet()

    private var startupOpenedAt = 0L
    private var startupPlayingReported = false
    private var startupPictureReported = false

    private var appliedAudioDevice: String? = null

    private fun configurePlayer() {
        invalidateGeometry(reset = true)
        audioSelectionIntent.remember(pendingAudioTrackId, pendingImageTrackSelection?.first)
        cancelAudioTrackCheck()
        appliedAudioDevice = null
        // Android's AudioTrack backend has an explicit encoded-output gate. --spdif alone
        // does not control this Java-side route/encoding detection, especially when OFF.
        val audioOutputSet = player.setAudioOutput("audiotrack")
        audioSession.refreshRoute(context)
        // The source codec is not necessarily known during controller construction. Keep digital
        // output off until updateSourceCodec()/track discovery has a concrete codec and plan.
        val digital = audioSession.outputPlan().mode == com.ambient.tv.ui.player.AudioOutputMode.PASSTHROUGH
        val digitalOutputSet = applyAudioOutputDevice()
        Timber.i("AV-AUDIT VLC AudioTrack=%s digital-request=%s accepted=%s", audioOutputSet, digital, digitalOutputSet)
        player.vlcVout.addCallback(surfaceCallback)
        val eventPlayer = player
        player.setEventListener { event ->
            if (nativeCommandsBlocked() || player !== eventPlayer) return@setEventListener
            if (event.type == MediaPlayer.Event.Opening || event.type == MediaPlayer.Event.Playing ||
                event.type == MediaPlayer.Event.ESAdded || event.type in geometryEvents) {
                invalidateGeometry(reset = event.type == MediaPlayer.Event.Opening)
            }
            frameDropSamples.onEvent(event.type,
                if (event.type == MediaPlayer.Event.Buffering) event.buffering else 100f)
            if (event.type == esSelectedEvent && nativeMediaOpened && !openingOrRestarting) {
                val epoch = audioTrackRequestEpoch
                pendingSeekHandler.post {
                    if (player === eventPlayer && epoch == audioTrackRequestEpoch && !nativeCommandsBlocked() &&
                        nativeMediaOpened && !openingOrRestarting && pendingAudioTrackId == null) {
                        refreshSelectedAudioCodec()
                    }
                }
            }
            when (event.type) {
                MediaPlayer.Event.EncounteredError -> {
                    if (hdrSceneSession != null || hdrSceneJob != null) cancelHdrScenePass()
                    com.ambient.tv.diagnostics.DiagnosticLog.error("playback", "VLC error ${com.ambient.tv.diagnostics.diagnosticUrl(url)}")
                    if (fallbackVulkan("playback_error")) {
                        // prepare() reopens this media with VLC's normal Android output.
                    } else if (effectiveImage().softwareProcessing && !imageProcessingFallback) {
                        // A filter/format/decoder combination can be unsupported. Retry once with
                        // the normal hardware path; a persistent source error still reaches the UI.
                        imageProcessingFallback = true
                        android.os.Handler(android.os.Looper.getMainLooper()).post {
                            if (!released) refreshEffectiveOverrides(
                                preservePosition = pendingRestorePositionMs != null || player.isSeekable,
                            )
                        }
                    } else if (!streamOpenRetried) {
                        // Renderer switches can leave the previous live HTTP subscription open for
                        // a brief moment. Retry the same URL once before surfacing a hard error.
                        streamOpenRetried = true
                        // Resume a VOD where it failed; a live stream (never seekable) returns to the live edge.
                        val resumePosition = vlcRestartPosition(
                            pendingRestorePositionMs, lastPlaybackTimeMs,
                            pendingRestorePositionMs != null || lastPlaybackSeekable,
                        )
                        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                            if (player !== eventPlayer || nativeCommandsBlocked()) return@postDelayed
                            restartAfterStop(pendingRestorePositionMs ?: resumePosition, desiredPlayWhenReady)
                        }, 350L)
                    } else errorMessage = context.getString(com.ambient.tv.R.string.vlc_playback_error)
                }
                // VLC 4 reuses EndReached's number for Stopping. Only the final
                // Stopped event can finish that session; explicit restarts are guarded.
                MediaPlayer.Event.EndReached -> if (!trackAccess.modern && !openingOrRestarting && pendingRestorePositionMs == null) hdrScenePlaybackEnded()
                MediaPlayer.Event.Stopped -> if (trackAccess.modern && !openingOrRestarting && pendingRestorePositionMs == null) hdrScenePlaybackEnded()
                MediaPlayer.Event.ESAdded -> attachedView?.let(::restoreVideoTrackWhenSurfaceIsReady)
                MediaPlayer.Event.TimeChanged -> {
                    if (!openingOrRestarting && pendingRestorePositionMs == null && player.time >= 0L) {
                        lastPlaybackTimeMs = player.time
                        lastPlaybackSeekable = player.isSeekable
                    }
                    // A recovered stream earns a new retry after it has played stably again.
                    if (streamOpenRetried && streamRetryPlayingSince > 0L &&
                        android.os.SystemClock.elapsedRealtime() - streamRetryPlayingSince >= STREAM_RETRY_RESET_MS) {
                        streamOpenRetried = false
                        streamRetryPlayingSince = 0L
                    }
                    observePendingSeek()
                }
                MediaPlayer.Event.Playing -> {
                    // A queued native Playing callback must not defeat the capture hold.
                    if (hdrSceneHold.active) {
                        player.pause()
                        return@setEventListener
                    }
                    if (!startupPlayingReported) {
                        startupPlayingReported = true
                        com.ambient.tv.ui.player.logPlaybackStartup("vlc", "playing_event", startupOpenedAt)
                        if (startupOpenedAt != 0L) com.ambient.tv.ui.player.logPlaybackStartup("youtube-vlc", "native_playing_event", startupTraceNs,
                            "native_open_ns=$startupOpenedAt stage_ms=${(System.nanoTime() - startupOpenedAt) / 1_000_000}")
                    }
                    openingOrRestarting = false
                    if (streamOpenRetried && streamRetryPlayingSince == 0L) {
                        streamRetryPlayingSince = android.os.SystemClock.elapsedRealtime()
                    }
                    ended = false
                    // Resume does not invalidate already observed output; prepare and surface loss do.
                    attachedView?.let(::restoreVideoTrackWhenSurfaceIsReady)
                    // Seek before audio discovery. refreshSelectedAudioCodec() can restart the
                    // media when the passthrough plan changes; that restart must see the resume
                    // target, not player.time still sitting at 0 while setTime is in flight.
                    (if (liveStream || dvPrimeWaiting) null else pendingRestorePositionMs ?: resumeVideoSeekMs)?.let { position ->
                        lastPlaybackTimeMs = position
                        lastPlaybackSeekable = true
                        if (!desiredPlayWhenReady) pauseAfterRestorePositionMs = position
                        seekState.beginReadyWait(android.os.SystemClock.elapsedRealtime())
                        if (pendingRestorePositionMs == null) seekTo(position)
                        else {
                            submitPendingSeek()
                            retryPendingSeekWhenReady()
                        }
                    }
                    resumeVideoSeekMs = null
                    // Restore transport intent before evaluating the selected codec. Otherwise
                    // the default track on reopen can trigger a second, incorrect audio restart.
                    if (nativeCommandsBlocked() || player !== eventPlayer) return@setEventListener
                    val restore = pendingImageTrackSelection
                    val wantedSubtitle = requestedSubtitleId ?: restore?.second
                    val wantedAudio = if (restore != null || audioSelectionIntent.deferred != null)
                        audioSelectionIntent.restorable(pendingAudioTrackId, restore?.first) else null
                    pendingImageTrackSelection = null
                    wantedAudio?.let { requestAudioTrackSelection(it) }
                    if (restore != null) player.setRate(restore.third)
                    if (wantedSubtitle != null && (wantedSubtitle < 0 || subtitleTracks().any { it.first == wantedSubtitle }))
                        trackAccess.setSpuTrack(wantedSubtitle)
                    // While selection is pending, the acknowledgement will replan for the
                    // actual track. Do not replan against the outgoing/default track.
                    if (pendingAudioTrackId == null) refreshSelectedAudioCodec()
                    if (nativeCommandsBlocked() || player !== eventPlayer) return@setEventListener
                    applyAudioLiveOptions()
                    if (nativeCommandsBlocked() || player !== eventPlayer) return@setEventListener
                    logHdrDiagnostics("playing")
                    deferredOutputMute?.let(::setOutputMuted)
                    deferredSpeed?.let(::setSpeed)
                    if (outputMuteVolume != null || dvPrimeActive) player.setVolume(0)
                    if (!dvPrimeActive && !desiredPlayWhenReady && pauseAfterRestorePositionMs == null) player.pause()
                    if (desiredPlayWhenReady) armRenderCheck()
                }
            }
        }
    }

    init {
        configurePlayer()
        audioSession.supportsNight = nightProcessing.available
        audioSession.apply = { old, _ ->
            val before = audioSession.outputPlan(options = old)
            val after = audioSession.outputPlan()
            if (before.mode != after.mode || before.encoded != after.encoded) restartAudio()
            else applyAudioLiveOptions()
        }
        audioSession.routeChanged = { before, after ->
            if (before.encoded != after.encoded || before.spdifCodecs != after.spdifCodecs) restartAudio()
            else applyAudioLiveOptions()
        }
        audioSession.routeDeviceChanged = { _, _ -> restartAudio() }
        audioSession.startRouteMonitoring(context)
        player.setVideoTrackEnabled(false)
        hdrSceneScope.launch {
            videoImagePreferences(context).keyChanges().collect { key ->
                if (key == null || key == "filter_watchdog_mode") {
                    if (released) return@collect
                    if (videoImagePreferences(context).filterWatchdogMode != "auto" && renderOverloaded) {
                        dismissRenderOverload()
                        play()
                    }
                    armRenderCheck()
                }
            }
        }
        // Creating a Vulkan surface temporarily connects its native window. Probe
        // it before VLC starts, never while another renderer owns the same window.
        if (!vulkanOutput) android.os.Handler(android.os.Looper.getMainLooper()).post {
            // Audio-only playback can start headless. Video prepare waits for its surface.
            if (!released && !prepared) prepare()
        }
    }

    /**
     * The same bitstream already failed on this output (VLC or mpv, both send IEC 61937): plan PCM
     * straight away, like a refused encoded device, instead of trying it again.
     */
    private fun avoidRememberedBitstreamFailure() {
        if (audioSession.encodedOutputRejected) return
        if (audioSession.outputPlan().mode != com.ambient.tv.ui.player.AudioOutputMode.PASSTHROUGH) return
        val codec = audioSession.sourceCodec
        if (!com.ambient.tv.ui.player.AudioOutputFailureMemory.failed(context, audioSession.effectiveRoute, codec)) return
        audioSession.encodedOutputRejected = true
        com.ambient.tv.ui.player.logAudioRouteLine("VLC: $codec bitstream failed on this output recently; planning PCM")
        com.ambient.tv.notifications.PlaybackFallbackNotices.post(com.ambient.tv.notifications.PlaybackFallback.AUDIO_BITSTREAM, url)
    }

    fun updateSourceCodec(codec: String?, channels: Int? = audioSession.sourceChannels, trackId: Int? = null) {
        val normalized = com.ambient.tv.ui.player.normalizeSourceCodec(codec) ?: codec?.trim()?.lowercase()
        val before = audioSession.outputPlan()
        val selectionChanged = trackId != null && audioSession.codecRejects.current().sourceKey != trackId
        if (trackId != null) audioSession.selectAudioStream(trackId)
        if (!selectionChanged && audioSession.sourceCodec == normalized && audioSession.sourceChannels == channels) return
        audioSession.sourceCodec = normalized
        audioSession.sourceChannels = channels
        audioSession.refreshRoute(context)
        avoidRememberedBitstreamFailure()
        val after = audioSession.outputPlan()
        if (before.mode != after.mode || before.encoded != after.encoded) restartAudio()
        else applyAudioLiveOptions()
    }

    private fun fourCc(value: Int): String = buildString(4) {
        repeat(4) { index ->
            val c = (value ushr (index * 8)) and 0xff
            if (c in 32..126) append(c.toChar())
        }
    }

    private fun refreshSelectedAudioCodec(trackId: Int? = null) {
        if (nativeCommandsBlocked() || pendingAudioTrackId != null || audioSelectionIntent.deferred != null) return
        val selected = trackId ?: currentAudioTrackId()
        // During opening VLC may not have selected any audio track yet. Only an
        // acknowledged explicit disable (below) can clear the retained codec facts.
        if (selected < 0) return
        trackAccess.mediaTracks(0).firstOrNull { it.id == selected }?.let { updateSourceCodec(it.codec, it.channels, selected) }
    }

    fun refreshAudioCodec() = refreshSelectedAudioCodec()

    /** Prefer the live clock; during async seeks/teardown fall back to the last confirmed time. */
    private fun confirmedPlaybackTimeMs(): Long = pendingRestorePositionMs
        ?: if (nativeCommandsBlocked())
            lastPlaybackTimeMs
        else player.time.takeIf { it > 0L } ?: lastPlaybackTimeMs

    /** Live timeshift: VLC clock position to keep across the next [prepare] (audio/route restart). */
    private var pendingTimeshiftKeepMs: Long? = null

    private fun restartAudio() {
        // Initial prepare and any in-flight stop already consume the newest plan.
        // Do not open a stream from a route callback inside configurePlayer, or
        // access a native owner while its output is being retired.
        if (!nativeMediaOpened || nativeCommandsBlocked()) return
        if (liveStream) pendingTimeshiftKeepMs = confirmedPlaybackTimeMs().coerceAtLeast(0L)
        val position = vlcRestartPosition(
            pendingRestorePositionMs,
            confirmedPlaybackTimeMs(),
            pendingRestorePositionMs != null || (if (nativeCommandsBlocked()) lastPlaybackSeekable else player.isSeekable) || lastPlaybackTimeMs > 0L,
        )
        val playing = desiredPlayWhenReady && !ended
        rememberTrackSelection()
        nightProcessing.release()
        if (audioSession.outputPlan().encoded) audioVisualizationEnabled = false
        restartAfterStop(position, playing)
    }

    private fun rememberTrackSelection() {
        val previous = pendingImageTrackSelection ?: if (!nativeCommandsBlocked() && nativeMediaOpened)
            Triple(trackAccess.audioTrack, trackAccess.spuTrack, player.rate) else null
        audioSelectionIntent.remember(pendingAudioTrackId, previous?.first)
        pendingImageTrackSelection = previous?.copy(third = if (bitstreamPermitted) 1f else previous.third)
        cancelAudioTrackCheck()
    }

    override var subtitleDelayMs by mutableStateOf(0)
        private set

    override fun setSubtitleDelay(delayMs: Int) {
        subtitleDelayMs = delayMs.coerceIn(-com.ambient.tv.ui.player.SubtitleDelayTarget.LIMIT_MS, com.ambient.tv.ui.player.SubtitleDelayTarget.LIMIT_MS)
        if (!nativeCommandsBlocked())
            runBestEffort { player.setSpuDelay(subtitleDelayMs * 1000L) }
    }

    private fun requestedAudioDevice(): String =
        vlcRequestedAudioDevice(audioSession.outputPlan(), audioSession.outputPcmChannels)

    private fun applyAudioOutputDevice(): Boolean {
        // Only configure the device while opening; an active stream is reopened below.
        repeat(3) {
            val device = requestedAudioDevice()
            if (appliedAudioDevice == device) return true
            // Explicit devices bypass LibVLC Java's cached digital-output toggle.
            if (player.setAudioOutputDevice(device)) {
                appliedAudioDevice = device
                return true
            }
            // A failed call does not confirm that the previous device is still configured.
            appliedAudioDevice = null
            Timber.w("VLC audio device refused: %s", device)
            when (vlcAudioDeviceFallback(device, audioSession.options.localFallback != "off")) {
                VlcAudioDeviceFallback.PCM -> {
                    audioSession.encodedOutputRejected = true
                    com.ambient.tv.ui.player.AudioOutputFailureMemory.record(context, audioSession.effectiveRoute, audioSession.sourceCodec)
                    com.ambient.tv.notifications.PlaybackFallbackNotices.post(com.ambient.tv.notifications.PlaybackFallback.AUDIO_BITSTREAM, url)
                }
                VlcAudioDeviceFallback.STEREO -> {
                    audioSession.forceStereoPcm = true
                    com.ambient.tv.notifications.PlaybackFallbackNotices.post(com.ambient.tv.notifications.PlaybackFallback.AUDIO_STEREO, url)
                }
                VlcAudioDeviceFallback.NONE -> return false
            }
        }
        return false
    }

    private fun applyAudioLiveOptions() {
        if (nativeCommandsBlocked()) return
        // The current codec may still describe the outgoing/default track. Reapply
        // the latest options when the pending native selection is acknowledged.
        if (nativeMediaOpened && (pendingAudioTrackId != null || audioSelectionIntent.deferred != null)) return
        // A transport change needs a fresh AudioTrack, including PCM width changes.
        // Leave the actual selection and clock intact until the stop/reopen path owns them.
        if (nativeMediaOpened && appliedAudioDevice != requestedAudioDevice()) {
            restartAudio()
            return
        }
        // Re-applied with the audio options, which run again after every media restart.
        runBestEffort { player.setSpuDelay(subtitleDelayMs * 1000L) }
        val errors = mutableListOf<String>()
        if (!applyAudioOutputDevice()) {
            audioSession.warning = "audio output"
            return
        }
        val plan = audioSession.outputPlan()
        val raw = audioSession.options
        val o = if (plan.applyDsp && !plan.encoded) raw.pcmOptions(audioSession.sourcePassthrough, encodedOutput = false) else raw.pcmOptions(audioSession.sourcePassthrough, encodedOutput = true)
        if (!nightProcessing.apply(o.night)) errors.add("Android DynamicsProcessing")
        if (!player.setAudioDelay(raw.delayMs * 1000L)) errors.add("audio delay")
        val reserve = if (!plan.encoded && appliedAudioDevice == "stereo")
            vlcDownmixHeadroomDb(audioSession.sourceChannels) else 0f
        val eq = if (o.eqEnabled || o.dialogue > 0 || reserve > 0f) MediaPlayer.Equalizer.create().apply {
            val gains = List(10) { i ->
                (if (o.eqEnabled) o.eqDb[i] else 0) + (if (i == 4 || i == 5) o.dialogue else 0)
            }
            // Reserve headroom for boosts even when the optional Android limiter is off.
            val preamp = (if (o.eqEnabled) o.preampDb else 0) - (gains.maxOrNull() ?: 0).coerceAtLeast(0) - reserve
            val excess = (-20f - preamp).coerceAtLeast(0f)
            setPreAmp(preamp.coerceAtLeast(-20f))
            repeat(minOf(10, MediaPlayer.Equalizer.getBandCount())) { setAmp(it, (gains[it] - excess).coerceAtLeast(-20f)) }
        } else null
        if (!player.setEqualizer(eq)) errors.add("equalizer")
        audioSession.warning = errors.takeIf { it.isNotEmpty() }?.joinToString()
    }

    fun attach(view: SurfaceView) {
        if (audioOnly && !audioVisualizationEnabled) return
        if (released || restartStopFailed || VlcNativeRetirement.isQuarantined) return
        // A request to keep the current surface supersedes a queued replacement.
        if (attachedView === view) {
            pendingAttachView = null
            return
        }
        if (pendingAttachView === view) return
        pendingAttachView = view
        if (deferHdrTransition("surface-attach") {
                if (pendingAttachView === view && !released) {
                    pendingAttachView = null
                    if (view.holder.surface?.isValid == true) attach(view)
                }
            }) return
        if (vulkanFallbackPosted || restartStop != null || dvRetirementPending) return
        if (hdrOutput.deferUntilStopped(replacementView = view) {
                if (pendingAttachView === view && !released) {
                    pendingAttachView = null
                    attach(view)
                }
            }) return
        pendingAttachView = null
        attachedView?.let(::detach)
        dvSurfacePosition?.let { position ->
            dvSurfacePosition = null
            val retiring = player
            restartDurationMs = runCatching { retiring.length }.getOrDefault(0L).coerceAtLeast(0L)
            val retiringVolume = pausedSeekVolume ?: retiring.volume.takeIf { it >= 0 } ?: 100
            retiring.setEventListener(null)
            retiring.vlcVout.removeCallback(surfaceCallback)
            player = MediaPlayer(libVlc)
            nativeMediaOpened = false
            // A newly created VLC audio output can report an unset volume (-1).
            // Carry the intended volume into priming instead of reading that sentinel.
            player.setVolume(retiringVolume)
            pausedSeekVolume = retiringVolume
            trackAccess.rebind(player)
            prepared = false
            detachedVideoTrack = null
            resumeVideoSeekMs = null
            pendingRestorePositionMs = position
            configurePlayer()
            val retiringLibVlc = libVlc
            libVlcRelease.retiring(retiringLibVlc)
            dvRetirementPending = true
            // Do not hand the new player a Surface until the old native owner retires.
            pendingAttachView = view
            val retirement = nativeAudioReleases.beginRelease(recoverableRetirement = true)
            armVlcRetirementDeadline(retirement)
            pendingSeekHandler.postDelayed({
                if (!released && dvRetirementPending && !retirement.isDone) {
                    restartStopFailed = true
                    errorMessage = context.getString(R.string.audio_output_release_failed)
                }
            }, VLC_RETIREMENT_LIMIT_MS)
            kotlin.concurrent.thread(name = "vlc-dv-surface-stop", isDaemon = true) {
                val closed = runCatching {
                    VlcNativeRetirement.stop(retiring, retiringLibVlc)
                    VlcNativeRetirement.release(retiring, retiringLibVlc)
                    VlcNativeRetirement.releaseLibrary(retiring, retiringLibVlc) { libVlcRelease.retired(retiringLibVlc) }
                }
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    dvRetirementPending = false
                    closed.onSuccess { retirement.complete(Unit) }
                        .onFailure { retirement.completeExceptionally(NativeOutputReleaseUncertain(it)) }
                    if (!released && !restartStopFailed) {
                        if (closed.isSuccess) {
                            consumePendingAttachView()
                            if (!prepared) prepare()
                            attachedView?.let(::restoreVideoTrackWhenSurfaceIsReady)
                        } else {
                            restartStopFailed = true
                            errorMessage = context.getString(R.string.audio_output_release_failed)
                        }
                    }
                }
            }
            return
        }
        attachedView = view
        hdrOutput.attach(view)
        // VLC 4's newly selected MediaCodec decoder needs fresh keyframe input
        // after being recreated while paused. Seek only when the user resumes.
        if (trackAccess.modern && detachedVideoTrack != null && !desiredPlayWhenReady && player.isSeekable)
            resumeVideoSeekMs = player.time.coerceAtLeast(0L)
        if (vulkanOutput) vulkanOutputWatch.reset()
        player.vlcVout.setVideoView(view)
        player.vlcVout.attachViews()
        view.holder.addCallback(surfaceSizeCallback)
        // A surface that already exists gets no fresh surfaceChanged on re-attach.
        view.holder.surface?.takeIf { it.isValid }?.let {
            val frame = view.holder.surfaceFrame
            reportWindowSize(frame.width(), frame.height())
        }
        Timber.i("HDR-AUDIT VLC surface attached view=%dx%d", view.width, view.height)
        restoreVideoTrackWhenSurfaceIsReady(view)
    }

    private fun consumePendingAttachView() {
        val nextView = pendingAttachView ?: return
        pendingAttachView = null
        attach(nextView)
    }

    private fun restoreVideoTrackWhenSurfaceIsReady(view: SurfaceView) {
        videoRestoreTask?.let(view::removeCallbacks)
        var attempt = 0
        val task = object : Runnable {
            override fun run() {
                if (released || attachedView !== view || userVideoDisabled ||
                    restartStopFailed || vulkanFallbackPosted || restartStop != null || dvRetirementPending) return
                // Surface creation and ES discovery are independent. The old one-second
                // timer could expire while AudioTrack/HDMI or network initialization continued.
                if (view.holder.surface.isValid) {
                    if (vulkanOutput && !vulkanSurfaceChecked) {
                        if (!vulkanProbePending) {
                            vulkanProbePending = true
                            val generation = ++vulkanProbeGeneration
                            val target = java.lang.ref.WeakReference(this@VlcPlaybackController)
                            val viewRef = java.lang.ref.WeakReference(view)
                            VideoAccelerationRuntime.probeSurfaceAsync(view.holder.surface) { probed ->
                                val current = target.get()
                                val window = viewRef.get()
                                if (current != null && window != null)
                                    current.completeVulkanProbe(window, generation, probed)
                            }
                        }
                        return
                    }
                    // surfaceCreated may have arrived while native stop owned the player.
                    // Rebind after it settles before preparing or re-enabling video.
                    if (!player.vlcVout.areViewsAttached()) {
                        player.vlcVout.setVideoView(view)
                        player.vlcVout.attachViews()
                        val frame = view.holder.surfaceFrame
                        reportWindowSize(frame.width(), frame.height())
                    }
                    if (!prepared) prepare()
                    if (nativeCommandsBlocked() || headerRelayFailed ||
                        previousReleaseOutcome == PreviousReleaseOutcome.BLOCKED ||
                        previousReleaseOutcome == PreviousReleaseOutcome.TIMED_OUT) return
                    if (!prepared) {
                        if (++attempt < 80) view.postDelayed(this, 125L)
                        return
                    }
                    val available = videoTracks().map { it.first }.filter { it >= 0 }
                    val preferred = detachedVideoTrack?.takeIf { it in available }
                    if (preferred != null) trackAccess.setVideoTrack(preferred) else {
                        player.setVideoTrackEnabled(true)
                    }
                    // VLC 4 accepts selection asynchronously; a successful request
                    // is not proof that a decoder/vout has reattached yet.
                    if (trackAccess.videoTrack >= 0) {
                        detachedVideoTrack = null
                        videoRestoreTask = null
                        Timber.i("AV-AUDIT VLC video restored track=%d attempts=%d", trackAccess.videoTrack, attempt)
                        return
                    }
                }
                if (++attempt < 80) view.postDelayed(this, 125L) else {
                    videoRestoreTask = null
                    if (videoTracks().any { it.first >= 0 }) Timber.w("AV-AUDIT VLC: video ES exists but could not be enabled on the attached surface")
                }
            }
        }
        videoRestoreTask = task
        view.post(task)
    }

    private fun completeVulkanProbe(view: SurfaceView, generation: Long, probed: VulkanDeviceCapabilities) {
        if (released || generation != vulkanProbeGeneration) return
        vulkanProbePending = false
        if (nativeCommandsBlocked()) return
        if (!vulkanOutput || attachedView !== view || !view.holder.surface.isValid) return
        if (!VideoAccelerationRuntime.acceptSurfaceProbe(probed, "vlc")) {
            fallbackVulkan("surface")
            return
        }
        vulkanSurfaceChecked = true
        restoreVideoTrackWhenSurfaceIsReady(view)
    }

    fun detach(view: SurfaceView) = detach(view, releasing = false)

    /**
     * [releasing]: the player is about to be stopped. Disabling the video track first is then
     * pointless (stop tears the vout down) and harmful: libVLC removes the video ES
     * asynchronously, and on a paused player its decoder waits for pictures the paused vout
     * never returns, so the following native stop never finishes (seen on MediaTek TVs, also
     * while playing 4K YouTube).
     */
    private fun detach(view: SurfaceView, releasing: Boolean) {
        if (pendingAttachView === view) pendingAttachView = null
        if (released || attachedView !== view) return
        if (!hdrSceneReattaching && (hdrSceneSession != null || hdrSceneJob != null)) cancelHdrScenePass()
        if (dvResumeWorkaround && prepared && nativeMediaOpened && !nativeCommandsBlocked()) {
            dvSurfacePosition = confirmedPlaybackTimeMs()
            rememberTrackSelection()
        }
        finishDvPrime()
        hdrOutput.detach()
        view.holder.removeCallback(surfaceSizeCallback)
        videoRestoreTask?.let(view::removeCallbacks)
        videoRestoreTask = null
        if (!nativeCommandsBlocked()) {
            val videoTrack = trackAccess.videoTrack
            videoTrack.takeIf { it >= 0 }?.let { detachedVideoTrack = it }
            Timber.i("AV-AUDIT VLC detach track=%d releasing=%s playing=%s", videoTrack, releasing,
                runCatching { player.isPlaying }.getOrNull())
            // Disable vout before its surface disappears; audio and demuxing keep running.
            if (!releasing) player.setVideoTrackEnabled(false)
        }
        // Detach on ordinary asynchronous stop, but never enter the JNI
        // owner again after an uncertain native timeout.
        if (!VlcNativeRetirement.isQuarantined) player.vlcVout.detachViews()
        attachedView = null
        invalidateVulkanProbe()
        renderSurfaceSize = null
    }

    /**
     * The session calls this only right before [release] (stop, renderer switch, source
     * replacement): the vout goes down with the native stop, so the video track stays enabled.
     * Disabling it on a playing player left the following stop hanging for 15 s and quarantined
     * VLC until restart (YouTube 4K on MediaTek, most such stops); see [detach].
     */
    override fun detachVideoOutput() {
        pendingAttachView = null
        if (released) return
        attachedView?.let { detach(it, releasing = true) }
    }

    /** Coalesce reopens while a native stop is outstanding; never stop twice concurrently. */
    private fun restartAfterStop(position: Long, playing: Boolean) {
        if (released || restartStopFailed) return
        // Also preserve acknowledged selections for error recovery and filter rebuilds.
        rememberTrackSelection()
        pendingRestorePositionMs = position.takeUnless { liveStream }
        desiredPlayWhenReady = playing
        openingOrRestarting = true
        ended = false
        if (deferHdrTransition("restart") { restartAfterStop(pendingRestorePositionMs ?: position,desiredPlayWhenReady) }) return
        if (vulkanFallbackPosted || restartStop != null || dvRetirementPending) return
        if (!nativeMediaOpened) {
            dvSurfacePosition = null
            consumePendingAttachView()
            prepare(position, playing)
            return
        }
        finishDvPrime()
        pendingSeekTask?.let(pendingSeekHandler::removeCallbacks)
        pendingSeekTask = null
        renderCheckTask?.let(renderCheckHandler::removeCallbacks)
        renderCheckTask = null
        restartDurationMs = runCatching { player.length }.getOrDefault(0L).coerceAtLeast(0L)
        prepared = false
        val stopping = player
        val stoppingLibrary = libVlc
        val stop = java.util.concurrent.CompletableFuture<Unit>()
        restartStop = stop
        // A driver may never return from stop(). Do not leave the UI in an
        // endless reopen state, and never free or restart a player still
        // owned by that native thread. Keep the future for release() to join.
        val stopOwnership = nativeAudioReleases.beginRelease(recoverableRetirement = true)
        armVlcRetirementDeadline(stopOwnership)
        pendingSeekHandler.postDelayed({
            if (!released && restartStop === stop && player === stopping && !stop.isDone) {
                restartStopFailed = true
                openingOrRestarting = false
                errorMessage = context.getString(R.string.audio_output_release_failed)
                Timber.e("VLC experimental reopen: native stop timed out; player quarantined")
            }
        }, VLC_RETIREMENT_LIMIT_MS)
        kotlin.concurrent.thread(name = "vlc-reopen-stop", isDaemon = true) {
            val result = runCatching { VlcNativeRetirement.stop(stopping, stoppingLibrary) }
            result.onSuccess { stop.complete(Unit); stopOwnership.complete(Unit) }
                .onFailure { stop.completeExceptionally(it); stopOwnership.completeExceptionally(NativeOutputReleaseUncertain(it)) }
            pendingSeekHandler.post {
                if (released || restartStop !== stop || player !== stopping) return@post
                restartStop = null
                // A late successful stop may permit safe release, but must
                // not resurrect a session that already reported terminal failure.
                if (restartStopFailed) return@post
                if (result.isFailure) {
                    restartStopFailed = true
                    Timber.w(result.exceptionOrNull(), "VLC internal restart stop failed")
                    errorMessage = context.getString(R.string.audio_output_release_failed)
                    return@post
                }
                nativeMediaOpened = false
                // A completed native stop already reset the decoder. Do not
                // initiate another DV surface retirement for the same media.
                dvSurfacePosition = null
                consumePendingAttachView()
                val view = attachedView
                if (view != null && view.holder.surface.isValid && !player.vlcVout.areViewsAttached()) {
                    player.vlcVout.setVideoView(view)
                    player.vlcVout.attachViews()
                    val frame = view.holder.surfaceFrame
                    reportWindowSize(frame.width(), frame.height())
                }
                if (!prepared) prepare(pendingRestorePositionMs ?: position, desiredPlayWhenReady)
                attachedView?.let(::restoreVideoTrackWhenSurfaceIsReady)
            }
        }
    }

    private fun prepare(resumePositionMs: Long = pendingRestorePositionMs ?: startPositionMs, resumePlaying: Boolean = desiredPlayWhenReady) {
        if (nativeAudioReleases.hasUncertainOwnership()) { errorMessage = context.getString(R.string.audio_output_release_failed); return }
        if (released || restartStopFailed || headerRelayFailed || vulkanFallbackPosted ||
            restartStop != null || dvRetirementPending) return
        if (deferHdrTransition("prepare") { prepare(pendingRestorePositionMs ?: resumePositionMs,desiredPlayWhenReady) }) return
        if (runCatching { VlcNativeRetirement.verify(player, libVlc) }.isFailure) {
            restartStopFailed = true
            errorMessage = context.getString(R.string.audio_output_release_failed)
            return
        }
        if (ahbExperimentActive && hdrPlusDisplayChanged()) {
            pendingRestorePositionMs = resumePositionMs.takeUnless { liveStream }
            desiredPlayWhenReady = resumePlaying
            fallbackVulkan("hdr_target_changed_before_open")
            return
        }
        if (!hdrSceneRestartPending && hdrSceneHold.active) {
            // Explicit media reopen supersedes the old analysis. Release the
            // hold before cancellation so its finally cannot resume the old
            // media or pause the replacement player's Playing event.
            hdrSceneHold.release()
            cancelHdrScenePass()
        }
        frameDropSamples.prepare()
        invalidateGeometry(reset = true)
        if (previousReleaseOutcome == null && previousAudioRelease.isDone) {
            // Nothing to wait for: open in this call, not one main-thread round trip later.
            previousReleaseOutcome = previousReleaseOutcome(true, previousAudioRelease.failed, 0L, blocked = previousAudioRelease.blocked)
            if (previousReleaseOutcome == PreviousReleaseOutcome.READY_AFTER_FAILURE)
                Timber.w(previousAudioRelease.failure, "VLC start: previous player failed to close; starting anyway")
        }
        if (previousReleaseOutcome == null) {
            pendingRestorePositionMs = resumePositionMs
            desiredPlayWhenReady = resumePlaying
            if (!awaitingAudioRelease) {
                awaitingAudioRelease = true
                val main = android.os.Handler(android.os.Looper.getMainLooper())
                waitingForPreviousPlayer = !previousAudioRelease.isDone
                previousAudioRelease.whenSettled(delay = { ms, block -> main.postDelayed(block, ms) }) { outcome ->
                    main.post {
                        awaitingAudioRelease = false
                        waitingForPreviousPlayer = false
                        previousReleaseOutcome = outcome
                        val waited = android.os.SystemClock.elapsedRealtime() - createdAt
                        com.ambient.tv.diagnostics.CrashBreadcrumbs.add("vlc", "previous player $outcome after $waited ms")
                        when (outcome) {
                            PreviousReleaseOutcome.BLOCKED -> {
                                if (!released) errorMessage = context.getString(R.string.audio_output_release_failed)
                            }
                            PreviousReleaseOutcome.TIMED_OUT -> {
                                Timber.w("VLC start: previous player still closing after %d ms; not starting", waited)
                                if (!released) errorMessage = context.getString(com.ambient.tv.R.string.audio_output_release_failed)
                                val target = java.lang.ref.WeakReference(this@VlcPlaybackController)
                                val previous = previousAudioRelease
                                previous.future.whenComplete { _, _ -> main.post {
                                    val current = target.get() ?: return@post
                                    if (!current.released && !previous.blocked) {
                                        current.previousReleaseOutcome = previousReleaseOutcome(true, previous.failed, 0L)
                                        current.errorMessage = null
                                        current.prepare()
                                    }
                                } }
                            }
                            PreviousReleaseOutcome.READY_AFTER_FAILURE -> {
                                Timber.w(previousAudioRelease.failure, "VLC start: previous player failed to close; starting anyway")
                                if (!released) prepare()
                            }
                            PreviousReleaseOutcome.READY -> {
                                if (waited >= 1_000L) Timber.i("VLC start waited %d ms for the previous player", waited)
                                if (!released) prepare()
                            }
                        }
                    }
                }
            }
            return
        }
        if (previousReleaseOutcome == PreviousReleaseOutcome.TIMED_OUT || previousReleaseOutcome == PreviousReleaseOutcome.BLOCKED) {
            errorMessage = context.getString(R.string.audio_output_release_failed)
            return
        }
        if (!applyAudioOutputDevice()) {
            errorMessage = context.getString(com.ambient.tv.R.string.audio_output_config_failed)
            return
        }
        // Compose can acquire the next controller one frame before its SurfaceView exists.
        // VLC 4 may select the new media's video track despite setVideoTrackEnabled(false).
        // Opening here would let EGL create a window against an unready surface and leave
        // the decoder stuck at zero. attach() retries once the actual output is ready.
        if (!audioOnly && attachedView?.holder?.surface?.isValid != true) {
            prepared = false
            pendingRestorePositionMs = resumePositionMs.takeIf { !liveStream && (it > 0L || pendingRestorePositionMs != null) }
            desiredPlayWhenReady = resumePlaying
            return
        }
        // Only the real, currently attached native window can validate Vulkan output.
        if (vulkanOutput && !vulkanSurfaceChecked && !audioOnly) {
            pendingRestorePositionMs = resumePositionMs.takeUnless { liveStream }
            desiredPlayWhenReady = resumePlaying
            attachedView?.let(::restoreVideoTrackWhenSurfaceIsReady)
            return
        }
        if (BackgroundPlaybackSession.owns(this)) com.ambient.tv.ui.player.PlaybackOutputTransition.begin(context)
        val prepareToken = ++deferredPrepareGeneration
        if (hdrOutput.ownsSurface) {
            pendingRestorePositionMs = resumePositionMs.takeUnless { liveStream }
            desiredPlayWhenReady = resumePlaying
            if (hdrOutput.deferUntilStopped {
                    // Coalesce restarts; a seek/play/pause during GPU teardown is newer intent.
                    if (!released && prepareToken == deferredPrepareGeneration)
                        prepare(pendingRestorePositionMs ?: resumePositionMs, desiredPlayWhenReady)
                }) return
        }
        pendingSeekTask?.let(pendingSeekHandler::removeCallbacks)
        pendingSeekTask = null
        startupOpenedAt = System.nanoTime()
        startupPlayingReported = false
        com.ambient.tv.ui.player.logPlaybackStartup("youtube-vlc", "native_open_requested", startupTraceNs,
            "native_open_ns=$startupOpenedAt reopening=$initialOpenReported")
        val reopening = initialOpenReported
        if (!initialOpenReported) {
            initialOpenReported = true
            com.ambient.tv.ui.player.logPlaybackStartup("vlc", "initial_open_requested", startupConstructionAt,
                "network_cache_ms=1200 separate_audio=${audioSlaveUrl != null}")
        }
        openingOrRestarting = true
        errorMessage = null
        ended = false
        desiredPlayWhenReady = resumePlaying
        // Live clocks can be positive without being seekable. A filter/audio restart must
        // reopen at the live edge, not queue a VOD seek into an unbounded transport stream.
        val hadPendingSeek = pendingRestorePositionMs != null
        pendingRestorePositionMs = com.ambient.tv.ui.player.rendererReopenPositionMs(liveStream, resumePositionMs)
            .takeIf { !liveStream && (it > 0L || hadPendingSeek) }
        pauseAfterRestorePositionMs = null
        if (liveStream) resumeVideoSeekMs = null
        if (hdrSceneSession != null && (!hdrSceneRestartPending || resumePositionMs != 0L || hdrSceneSession?.valid() != true)) cancelHdrScenePass()
        val effectiveImage = effectiveImage()
        val targetRate = svpOutputFps(svpDisplayFps(context), effectiveImage.svp)
        val effectiveDeinterlaceMode = if (preserveHdrSource) "off" else deinterlaceMode
        val effectiveDeinterlace = if (preserveHdrSource) "auto" else effectiveDeinterlaceFilter(deinterlaceFilter, reducedVideoEffects(context))
        val desiredResident = wantsResident(effectiveImage, effectiveDeinterlaceMode)
        if (hdrSceneSession != null && (!desiredResident || hdrSceneSession?.plan?.target != targetRate)) {
            cancelHdrScenePass()
            prepare(resumePositionMs, resumePlaying)
            return
        }
        val desiredSceneMode = hdrSceneSession?.mode ?: 0
        val rebuild = forceOutputRebuild || configuredHdrSceneMode != desiredSceneMode ||
            configuredResident != desiredResident || configuredSoftwareProcessing != effectiveImage.softwareProcessing ||
            configuredFrameTransport != effectiveImage.frameTransport ||
            configuredSvpOptions != effectiveImage.svp || configuredSvpMode != effectiveImage.svpMode || svpTargetChanged(effectiveImage.svpMode, configuredSvpRate, targetRate) ||
            configuredDeinterlaceMode != effectiveDeinterlaceMode || configuredDeinterlaceFilter != effectiveDeinterlace
        if (rebuild && nativeMediaOpened) {
            restartAfterStop(resumePositionMs, resumePlaying)
            return
        }
        if (rebuild) {
            forceOutputRebuild = false
            val view = attachedView
            hdrSceneReattaching = true
            try { view?.let(::detach) } finally { hdrSceneReattaching = false }
            player.setEventListener(null)
            player.vlcVout.removeCallback(surfaceCallback)
            // A previously opened player has completed restartAfterStop. Finish
            // native destruction off-main before creating its replacement.
            val retiringPlayer = player
            val retiringLib = libVlc
            val retirement = java.util.concurrent.CompletableFuture<Unit>()
            restartStop = retirement
            rebuildRetirement = retirement
            val rebuildOwnership = nativeAudioReleases.beginRelease(recoverableRetirement = true)
            armVlcRetirementDeadline(rebuildOwnership)
            pendingSeekHandler.postDelayed({
                if (!released && restartStop === retirement && !retirement.isDone) {
                    restartStopFailed = true
                    openingOrRestarting = false
                    errorMessage = context.getString(R.string.audio_output_release_failed)
                }
            }, VLC_RETIREMENT_LIMIT_MS)
            prepared = false
            if (pendingAttachView == null) pendingAttachView = view
            val retiringScenes = retiredHdrScenes.toList()
            retiredHdrScenes.clear()
            configuredSoftwareProcessing = effectiveImage.softwareProcessing
            configuredFrameTransport = effectiveImage.frameTransport
            configuredResident = desiredResident
            configuredHdrSceneMode = desiredSceneMode
            configuredSvpOptions = effectiveImage.svp
            configuredSvpMode = effectiveImage.svpMode
            configuredSvpRate = targetRate
            configuredDeinterlaceMode = effectiveDeinterlaceMode
            configuredDeinterlaceFilter = effectiveDeinterlace
            kotlin.concurrent.thread(name = "vlc-rebuild-release", isDaemon = true) {
                val closed = runCatching {
                    VlcNativeRetirement.release(retiringPlayer, retiringLib)
                    VlcNativeRetirement.releaseLibrary(retiringPlayer, retiringLib) { libVlcRelease.releaseWhenIdle(retiringLib) }
                }
                closed.onSuccess {
                    retiringScenes.forEach { runBestEffort { it.cleanup() } }
                    retirement.complete(Unit); rebuildOwnership.complete(Unit)
                }.onFailure { retiringScenes.forEach(HdrSceneSession::quarantine) }
                    .onFailure { retirement.completeExceptionally(it); rebuildOwnership.completeExceptionally(NativeOutputReleaseUncertain(it)) }
                pendingSeekHandler.post {
                    if (released || restartStop !== retirement) return@post
                    restartStop = null
                    if (restartStopFailed) return@post
                    if (closed.isFailure) {
                        restartStopFailed = true
                        errorMessage = context.getString(R.string.audio_output_release_failed)
                        return@post
                    }
                    val replacement = runCatching {
                        val library = createLibVlc()
                        library to createPlayerWithNewLibrary(library)
                    }.getOrElse { failure ->
                        restartStopFailed = true
                        Timber.e(failure, "VLC replacement creation failed")
                        errorMessage = context.getString(R.string.audio_output_release_failed)
                        return@post
                    }
                    libVlc = replacement.first; player = replacement.second
                    rebuildRetirement = null
                    trackAccess.rebind(player); configurePlayer()
                    ahbFallbackPending = false
                    consumePendingAttachView()
                    if (!prepared) prepare(pendingRestorePositionMs ?: resumePositionMs, desiredPlayWhenReady)
                }
            }
            return
        }
        // A new Media drops added slaves and renumbers tracks: forget old subtitle ids and requests.
        externalSubtitleRequests.clear()
        externalSubtitleSources.clear()
        pendingExternalSubtitle = null
        manualExternalSubtitleUrl = null
        // An audio/route restart keeps the timeshift position; other reopens go to the live edge.
        val keepTimeshiftMs = pendingTimeshiftKeepMs.also { pendingTimeshiftKeepMs = null }
        val playbackUrl = keepTimeshiftMs?.let { com.ambient.tv.livetv.LiveTimeshift.playbackUrlKeepingPosition(url, it, "vlc-audio")?.first }
            ?: com.ambient.tv.livetv.LiveTimeshift.playbackUrl(url, reopening || reopeningTimeshift)
        val snapshot = hdrSceneSession?.analysisPath()
        if (hdrSceneSession?.valid() == false || snapshot == null && configuredHdrSceneMode != 0) {
            // Restart with no scene options before ever reopening the original URL.
            cancelHdrScenePass()
            prepare(resumePositionMs, resumePlaying)
            return
        }
        if (snapshot == null && playbackUrl == url && needsHeaderRelay &&
            (authProxy == null || audioSlaveUrl != null && audioAuthProxy == null)) {
            // Do not open an unauthenticated stream or drop mandatory headers silently.
            headerRelayFailed = true
            errorMessage = context.getString(R.string.vlc_playback_error)
            prepared = false
            return
        }
        hdrSceneRestartPending = false
        val media = Media(libVlc, if (snapshot != null) Uri.fromFile(File(snapshot)) else Uri.parse(if (playbackUrl == url) authProxy?.url ?: url else playbackUrl))
        closeTimedMetadataReceiver()
        if (com.ambient.tv.BuildConfig.VLC_AHB_EXPERIMENT && experimentalFeaturesEnabled) {
            val generation = timedMetadataInbox.beginSession()
            timedMetadataReceiver = VlcTimedMetadataReceiver.open { timedMetadataInbox.offer(generation, it) }
            timedMetadataReceiver?.let { media.addOption(":mp4-ambient-metadata-socket=" + it.socketName) }
        }
        if (!preferOriginalAudio) media.addOption(":audio-language=" + com.ambient.tv.data.local.LanguagePreferences.playbackLanguageTags(
            videoImagePreferences(context).playbackAudioLanguage).joinToString(","))
        media.addOption(":sub-language=" + com.ambient.tv.data.local.LanguagePreferences.playbackLanguageTags(
            videoImagePreferences(context).playbackSubtitleLanguage).joinToString(","))
        // Re-added on every (re)open: slaves belong to the Media, which each prepare recreates.
        audioSlaveUrl?.let {
            // The MP4 demuxer consumes whole YouTube fragments per demux call;
            // paired audio can run seconds ahead and reset the shared clock.
            // avformat demuxes packets and keeps the slave aligned with video.
            media.addOption(":demux=avformat")
            media.addSlave(org.videolan.libvlc.interfaces.IMedia.Slave(org.videolan.libvlc.interfaces.IMedia.Slave.Type.Audio, 4, audioAuthProxy?.url ?: it))
        }
        // Seek on Playing instead of :start-time. VLC 4 treats start-time as a
        // clipped timeline, which otherwise shifts both duration and later seeks.
        // Respect VLC/device codec blacklists and retain software fallback.
        // Sparsam forces hardware/direct (no hqdn3d/gradfun software path) without mutating prefs.
        media.setHWDecoderEnabled(!effectiveImage.softwareProcessing && !doviRpuDecoderRequired, false)
        if (doviRpuDecoderRequired) {
            // Media-level decoder options must not undo the instance-level
            // RPU-preserving software decoder fallback on an AHB retry.
            media.addOption(":no-mediacodec")
            media.addOption(":avcodec-hw=none")
        }
        if ((vulkanOutput || toneMappingRequired) && !ahbExperimentActive) {
            // Normal Vulkan and HDR processing keep CPU-accessible MediaCodec output.
            // The isolated experiment may negotiate opaque AImage input for eligible SDR/PQ/HLG.
            media.addOption(":no-mediacodec-dr")
        }
        applyDeinterlaceOptions(media)
        vlcImageMediaOptions(effectiveImage, configuredSvpRate, configuredResident, hdrSceneSession?.vlcOptions().orEmpty())
            .filterNot { com.ambient.tv.BuildConfig.VLC_AHB_EXPERIMENT && it == ":mediacodec-svp-vulkan" }.forEach(media::addOption)
        residentLastOutput = if (configuredResident) residentOutputCount() else null
        residentLastProgressMs = 0L
        residentHasProgress = false
        svpFramesSeen = (if (configuredResident) residentOutputCount() else SvpNative.hostTargetOutputsOrNull() ?: SvpNative.interpolatedFramesOrNull()) ?: -1L
        svpFramesChangedAt = 0L
        svpHasProgress = false
        if (audioVisualizationEnabled && !bitstreamPermitted) {
            // VLC's visual module performs a real FFT over decoded audio and renders it through
            // the same vout surface. This is preferable to synthesizing movement in Compose.
            media.addOption(":audio-visual=visual")
            media.addOption(":effect-list=spectrum")
            media.addOption(":visual-80-bands=1")
            media.addOption(":visual-peaks=1")
            media.addOption(":effect-width=1280")
            media.addOption(":effect-height=720")
        }
        if (authProxy == null || playbackUrl != url) {
            headers.entries.firstOrNull { it.key.equals("User-Agent", true) }?.value?.takeIf { it.isNotBlank() }?.let { media.addOption(":http-user-agent=$it") }
            headers.entries.firstOrNull { it.key.equals("Referer", true) }?.value?.takeIf { it.isNotBlank() }?.let { media.addOption(":http-referrer=$it") }
            headers.entries.firstOrNull { it.key.equals("Cookie", true) }?.value?.takeIf { it.isNotBlank() }?.let { media.addOption(":http-cookie=$it") }
        }
        // Reconnect at the current offset when an HTTP stream breaks off (all sources, not only YouTube).
        if (url.startsWith("http", ignoreCase = true)) media.addOption(":http-reconnect")
        // Live TV: tolerate clock jitter instead of resetting the clock; more cache on the
        // timeshift loopback (added after the YouTube cache below would not apply there).
        com.ambient.tv.ui.player.vlcLiveMediaOptions(liveStream, com.ambient.tv.livetv.isLiveTimeshiftUrl(playbackUrl))
            .forEach(media::addOption)
        if (networkCache) {
            // YouTube-only. googlevideo range requests drop without reconnect. Keep VLC's
            // 1200 ms cache so the first frame is not held behind a larger buffer.
            // Media-level caching overrides LibVLC's default.
            media.addOption(":network-caching=1200")
        } else if (!com.ambient.tv.livetv.isLiveTimeshiftUrl(playbackUrl) && !url.startsWith("file", ignoreCase = true) &&
            !url.startsWith("/")) {
            // Global network buffer; the timeshift loopback keeps its own caching from above.
            media.addOption(":network-caching=${com.ambient.tv.ui.player.vlcNetworkCachingMs(videoImagePreferences(context).networkBufferKey)}")
        }
        // Direct replay/error recovery can replace Media without a separate stop.
        if (nativeMediaOpened) rememberTrackSelection()
        player.media = media
        media.release()
        prepared = true
        if (dvResumeWorkaround && (pendingRestorePositionMs ?: 0) > 0) beginDvPrime()
        // SVP setup continues with source frames; no additional mute or rewind.
        applyAudioLiveOptions()
        renderSurfaceSize?.let { (width, height) -> reportWindowSize(width, height) }
        vulkanOutputWatch.reset()
        ahbOpeningWatch.reset()
        nativeMediaOpened = true
        player.play()
        // Pause on the Playing event, after demux and the pending seek are ready.
        // Pausing immediately can interrupt VLC 4's initial stream probe.
    }


    private fun fallbackVulkan(reason: String): Boolean {
        if (released || restartStopFailed) return false
        if (vulkanFallbackPosted || ahbFallbackPending) return true // Coalesce duplicate error events before the posted reopen.
        if (!vulkanOutput) return false
        // A failed explicit HDR swapchain must return to the original native
        // HDR/SDR policy, not a copy-back Vulkan route with no target proof.
        val hdrTargetFailed = ahbExperimentActive && hdrPlusTarget != null
        val retryCopyBack = ahbExperimentActive && !hdrTargetFailed
        val retryDoviRpu = doviAhbActive
        if (retryCopyBack) {
            ahbCopyBackRetried = true
            ahbFallbackPending = true
            accelerationFallback = if (retryDoviRpu) "Dolby Vision AHB → FFmpeg RPU (SW): $reason"
                else "Vulkan AHB → Vulkan Copy-back: $reason"
            Timber.w("VULKAN VLC AHB fallback: %s", accelerationFallback)
        } else {
            if (hdrTargetFailed) {
                // A display replacement or force-SDR change invalidates the
                // original native-HDR decision too. Recompute before the
                // Android/GL instance is constructed, without retrying AHB.
                val attachedStandards = attachedView?.display?.let { display ->
                    runCatching { HdrSupport.displayStandards(display) }.getOrNull()
                }
                nativeHdrPreferred = vlcHdrPlusFallbackNativeHdr(nativeHdrPreferred, attachedStandards,
                    sourceHdrStandard, sourceHdrBaseLayer)
                ahbCopyBackRetried = true
                ahbFallbackPending = true
            } else {
                VideoAccelerationRuntime.reportFallback("vlc", reason)
                if (vulkanRequested) VideoAccelerationRuntime.notifyUnavailable()
            }
            vulkanOutput = false // Prevent retry loops before posting the asynchronous restart.
            usesAndroidSurfaceOutput = true
            accelerationFallback = "Vulkan → Android Surface / OpenGL ES: $reason"
            Timber.w("VULKAN VLC fallback: %s", reason)
        }
        vulkanOutputWatch.reset()
        val position = vlcRestartPosition(
            pendingRestorePositionMs,
            confirmedPlaybackTimeMs(),
            pendingRestorePositionMs != null || player.isSeekable || lastPlaybackTimeMs > 0L,
        )
        rememberTrackSelection()
        forceOutputRebuild = true
        restartDurationMs = runCatching { player.length }.getOrDefault(0L).coerceAtLeast(0L)
        pendingRestorePositionMs = position.takeUnless { liveStream }
        vulkanFallbackPosted = true
        openingOrRestarting = true
        pendingSeekTask?.let(pendingSeekHandler::removeCallbacks)
        pendingSeekTask = null
        pendingSeekHandler.post {
            vulkanFallbackPosted = false
            if (!released) restartAfterStop(pendingRestorePositionMs ?: position, desiredPlayWhenReady)
        }
        return true
    }

    private fun checkVulkanOutput(batch: VlcCounterBatch? = null) {
        if (!vulkanOutput || nativeCommandsBlocked()) return
        if (runCatching { VlcNativeRetirement.verify(player, libVlc) }.isFailure) {
            restartStopFailed = true
            errorMessage = context.getString(R.string.audio_output_release_failed)
            return
        }
        val now = android.os.SystemClock.elapsedRealtime()
        // Check the display even while opening/paused; frame progress may
        // never become ready if the new display cannot present this format.
        if (!ahbFallbackPending && ahbExperimentActive && hdrPlusTarget != null &&
            (lastHdrTargetCheckMs == Long.MIN_VALUE || now - lastHdrTargetCheckMs >= 1000L)) {
            lastHdrTargetCheckMs = now
            if (hdrPlusDisplayChanged()) {
                fallbackVulkan("hdr_target_changed")
                return
            }
        }
        val eligible = !ahbFallbackPending && prepared && vulkanSurfaceChecked && restartStop == null &&
            !restartStopFailed && !dvRetirementPending && !userVideoDisabled && !audioOnly &&
            attachedView?.holder?.surface?.isValid == true && !ended && errorMessage == null
        val ready = eligible && frameDropSampleReady()
        // The ordinary observer deliberately ignores buffering, opening and pending
        // seeks. Bound these states separately if the user still requests playback.
        val surfaceReady = attachedView?.holder?.surface?.isValid == true
        val openingActive = ahbExperimentActive && !ahbFallbackPending && !audioOnly &&
            !userVideoDisabled && surfaceReady && desiredPlayWhenReady && !ended &&
            errorMessage == null && !ready
        // Include probe and media-opening transitions, not only prepared playback.
        val stage = (if (vulkanSurfaceChecked) 2L else if (vulkanProbePending) 1L else 0L) +
            (if (nativeMediaOpened) 4L else 0L) + (if (prepared) 8L else 0L)
        val progress = (frameDropSamples.generation.toLong() * 21L + frameDropSamples.bufferProgress) * 16L + stage
        if (ahbOpeningWatch.observe(now, progress, openingActive)) {
            fallbackVulkan("ahb_opening_stalled")
            return
        }
        if (!ready) {
            vulkanOutputWatch.suspendObservation()
            return
        }
        vulkanOutputWatch.onPlaybackGeneration(frameDropSampleGeneration())
        if (!vulkanOutputWatch.shouldSample(now)) return
        val epoch = counterEpoch() ?: return
        val counters = readCounterSnapshot(VlcCounterDemand.VIDEO, batch)
        if (!epoch.matches(counterEpoch())) return
        when (vulkanOutputWatch.observe(now, counters?.decodedVideo, counters?.displayedPictures, continuous = ahbExperimentActive)) {
            VlcVulkanOutputVerdict.CONFIRMED -> VideoAccelerationRuntime.reportOutput("vlc", frames = true)
            VlcVulkanOutputVerdict.STALLED -> fallbackVulkan("no_video_frames")
            null -> Unit
        }
    }

    /**
     * VLC applies filter and deinterlacer changes by reopening the media. Once that reopened
     * session is actually playing, sample its lost-picture counter with the same steady 3+6 s
     * window used by MPV. Stats are optional in libVLC, so absent counters never pause playback.
     */
    private fun armRenderCheck() {
        val effective = effectiveImage()
        val effectiveDeinterlace = if (preserveHdrSource) "auto" else effectiveDeinterlaceFilter(deinterlaceFilter, reducedVideoEffects(context))
        val signature = vlcRenderCheckSignature(effective, if (preserveHdrSource) "off" else deinterlaceMode, effectiveDeinterlace)
        renderCheckTask?.let(renderCheckHandler::removeCallbacks)
        renderCheckTask = null
        renderCheckSignature = signature
        // "Keep watching anyway" covers only the settings that overloaded; any change ends it.
        if (signature != dismissedRenderCheckSignature) dismissedRenderCheckSignature = null
        if (signature == null || signature == dismissedRenderCheckSignature || videoImagePreferences(context).filterWatchdogMode == "off") return

        val sampleSeconds = mpvRenderSampleSeconds(false, videoImagePreferences(context).frameDropTestSeconds)
        val keepChecking = effective.svpMode != "off"
        val task = object : Runnable {
            val window = VlcRenderSampleWindow(sampleSeconds.toInt())

            override fun run() {
                if (videoImagePreferences(context).filterWatchdogMode == "off" || !desiredPlayWhenReady || !isPlayingNow() || renderCheckSignature != signature) {
                    renderCheckTask = null
                    return
                }
                // Not at another speed: VLC drops/repeats frames there by design (no overload).
                if (com.ambient.tv.ui.player.PlaybackOutputTransition.active() || !frameDropSampleEligible() ||
                    !renderSampleSpeedNormal(currentSpeed().toDouble())) {
                    window.reset()
                    renderCheckHandler.postDelayed(this, 1_000L)
                    return
                }
                val sourceFps = runCatching { VlcMediaCounterReader.videoFps(trackAccess.currentVideoTrack) }.getOrNull()
                val fps = vlcRenderSampleFps(sourceFps, configuredSvpMode, configuredSvpRate)
                val lost = readRuntimeCounters { VlcMediaCounterReader.int(it, "lostPictures") }?.toLong()
                val dropped = window.observe(frameDropSampleGeneration(), lost.takeIf { fps != null })
                if (fps == null || dropped == null) {
                    renderCheckHandler.postDelayed(this, 1_000L)
                    return
                }
                if (vlcRenderOverloaded(dropped, fps, sampleSeconds)) {
                    Timber.w("VLC render overload: %d lost pictures in %.0f s at %.3f fps with %s", dropped, sampleSeconds, fps, signature)
                    when (videoImagePreferences(context).filterWatchdogMode) {
                        "off" -> { renderCheckTask = null; return }
                        "warn" -> { com.ambient.tv.ui.player.postFilterWatchdogWarning("VLC"); renderCheckTask = null; return }
                    }
                    pause()
                    overloadDropPercent = com.ambient.tv.ui.player.frameDropPercent(dropped, fps * sampleSeconds)
                    renderOverloaded = true
                    renderCheckTask = null
                    return
                }
                if (!keepChecking) {
                    renderCheckTask = null
                    return
                }
                renderCheckHandler.postDelayed(this, 1_000L)
            }
        }
        renderCheckTask = task
        renderCheckHandler.postDelayed(task, 1_000L)
    }

    private fun applyDeinterlaceOptions(media: Media) {
        val mode = when (if (preserveHdrSource) "off" else deinterlaceMode) {
            "auto" -> -1
            "on" -> 1
            else -> 0
        }
        val filter = if (preserveHdrSource) "auto" else effectiveDeinterlaceFilter(deinterlaceFilter, reducedVideoEffects(context))
        media.addOption(":deinterlace=$mode")
        // Explicit CPU algorithms need non-opaque pictures; retain MediaCodec decoding.
        if (mode != 0 && filter != "auto") media.addOption(":no-mediacodec-dr")
        if (filter.isNotBlank()) media.addOption(":deinterlace-mode=$filter")
    }

    fun setDeinterlace(modeKey: String, filterKey: String, preservePosition: Boolean = true) {
        if (released) return
        val normalizedMode = modeKey.takeIf { it in setOf("off", "auto", "on") } ?: "off"
        val normalizedFilter = com.ambient.tv.data.local.DeinterlaceCatalog.normalize("vlc", filterKey)
        if (normalizedMode == deinterlaceMode && normalizedFilter == deinterlaceFilter) return
        deinterlaceMode = normalizedMode
        deinterlaceFilter = normalizedFilter
        if (preserveHdrSource) return
        val resumePosition = vlcRestartPosition(pendingRestorePositionMs, confirmedPlaybackTimeMs(), preservePosition)
        val resumePlaying = requestedPlayIntent()
        rememberTrackSelection()
        restartAfterStop(resumePosition, resumePlaying)
    }

    fun updateImageOptions(
        options: VlcImageOptions,
        preservePosition: Boolean = true,
        automaticFallback: Boolean = false,
    ) {
        val safe = options.normalized()
        val retryFallback = imageProcessingFallback && !automaticFallback
        if (!automaticFallback) imageProcessingFallback = false
        if (!automaticFallback && (safe.svp.hardwareResident != imageOptions.svp.hardwareResident ||
                safe.frameTransport != imageOptions.frameTransport)) residentRejected = false
        if (released || safe == imageOptions && !retryFallback) return
        if (hdrSceneSession != null || hdrSceneJob != null) cancelHdrScenePass()
        imageOptions = safe
        if (preserveHdrSource && !svpStaticHdrResident(sourceHdrStandard) && !combinedHdrResidentRoute()) return
        val resumePosition = vlcRestartPosition(pendingRestorePositionMs, confirmedPlaybackTimeMs(), preservePosition)
        val resumePlaying = requestedPlayIntent()
        rememberTrackSelection()
        restartAfterStop(resumePosition, resumePlaying)
    }

    internal fun retryProcessingFallback() {
        if (released || !imageProcessingFallback) return
        imageProcessingFallback = false
        refreshEffectiveOverrides(preservePosition = !liveStream)
    }

    /** Re-open media so Sparsam effective overrides (or leaving Low) take effect without changing prefs. */
    fun refreshEffectiveOverrides(preservePosition: Boolean = true) {
        if (released || preserveHdrSource && !svpStaticHdrResident(sourceHdrStandard) && !combinedHdrResidentRoute()) return
        val resumePosition = vlcRestartPosition(pendingRestorePositionMs, confirmedPlaybackTimeMs(), preservePosition)
        val resumePlaying = requestedPlayIntent()
        rememberTrackSelection()
        restartAfterStop(resumePosition, resumePlaying)
    }

    fun setAudioVisualizationEnabled(enabled: Boolean, preservePosition: Boolean = true) {
        if (released) return
        if (enabled && bitstreamPermitted) return
        if (enabled == audioVisualizationEnabled) return
        val resumePosition = vlcRestartPosition(pendingRestorePositionMs, confirmedPlaybackTimeMs(), preservePosition)
        val resumePlaying = requestedPlayIntent()
        rememberTrackSelection()
        audioVisualizationEnabled = enabled
        restartAfterStop(resumePosition, resumePlaying)
    }

    fun playPause() {
        if (released) return
        if (wantsToPlay()) pause() else play()
    }

    override fun play() {
        if (released || nativeAudioReleases.hasUncertainOwnership()) return
        if (!desiredPlayWhenReady) frameDropSamples.discontinuity()
        desiredPlayWhenReady = true
        // Keep the intent for replay/fallback; the separate analysis owns the hold.
        if (hdrSceneHold.active || hdrTransitions.waiting) return
        if (nativeCommandsBlocked()) return
        if (!dvPrimeActive) restorePausedSeekVolume()
        hdrOutput.discontinuity()
        pauseAfterRestorePositionMs = null
        // A decoder recreated on a paused surface may need fresh input before
        // VLC emits Playing. Submit the saved seek before waiting for that event.
        resumeVideoSeekMs?.takeIf { !liveStream }?.let { position ->
            resumeVideoSeekMs = null
            seekTo(position)
        }
        if (!prepared) prepare(resumePlaying = true) else if (ended) prepare(0, true) else if (errorMessage != null) prepare(confirmedPlaybackTimeMs(), true) else player.play()
    }

    override fun pause() {
        if (!released && desiredPlayWhenReady) frameDropSamples.discontinuity()
        hdrOutput.discontinuity()
        desiredPlayWhenReady = false
        pauseAfterRestorePositionMs = null
        if (!dvPrimeActive && !nativeCommandsBlocked()) player.pause()
    }

    override fun wantsToPlay(): Boolean = !released && desiredPlayWhenReady && !ended && errorMessage == null
    override fun requestedPlayIntent(): Boolean = !released && desiredPlayWhenReady && !ended

    /** Native playing flag for UI snapshots; false once released (the native player may be gone). */
    fun isPlayingNow(): Boolean = !nativeCommandsBlocked() && runCatching { player.isPlaying }.getOrDefault(false)

    /** A transcoded HTTP response may have no VLC seek index despite having a server start offset. */
    override fun canSeekNow(): Boolean = !nativeCommandsBlocked() && prepared && !openingOrRestarting && player.isSeekable

    internal fun hasPendingSeek(): Boolean = pendingRestorePositionMs != null
    /** Read-only native diagnostics for instrumentation audits. */
    internal fun nativePlaybackTimeMs(): Long = if (nativeCommandsBlocked()) -1L else player.time
    internal fun nativePlaybackVolume(): Int = if (nativeCommandsBlocked()) -1 else player.volume

    internal fun frameDropSampleGeneration(): Int = frameDropSamples.generation

    /** Reopens and priming can move counters before ordinary playback has resumed. */
    private fun frameDropSampleEligible(): Boolean = !released && prepared && !openingOrRestarting &&
        pendingRestorePositionMs == null && pauseAfterRestorePositionMs == null && !dvPrimeActive &&
        !frameDropSamples.buffering && !ended && errorMessage == null

    fun frameDropSampleReady(): Boolean = frameDropSampleEligible() && isPlayingNow()

    internal fun liveSyncSample(): com.ambient.tv.ui.player.LiveSyncSample? {
        if (!liveStream || audioOnly || userVideoDisabled || !frameDropSampleReady() ||
            attachedView?.holder?.surface?.isValid != true ||
            trackAccess.currentVideoTrack == null || trackAccess.currentAudioTrack == null) return null
        val counters = readRuntimeCounters {
            // displayedPictures stays 0 on some MediaCodec direct-render devices; decoded pictures stand in.
            (VlcMediaCounterReader.int(it, "displayedPictures")?.takeIf { n -> n > 0 }
                ?: VlcMediaCounterReader.int(it, "decodedVideo")) to VlcMediaCounterReader.int(it, "playedAbuffers")
        } ?: return null
        val frames = counters.first?.toLong() ?: return null
        return com.ambient.tv.ui.player.LiveSyncSample(android.os.SystemClock.elapsedRealtime(),
            player.time.coerceAtLeast(0L), frameDropSampleGeneration(), renderedFrames = frames,
            audioBuffers = counters.second?.toLong()?.takeIf { it > 0 })
    }

    internal fun reopenForLiveSync(): Boolean {
        if (liveSyncSample() == null) return false
        // The established audio restart path also flushes video and retains local Timeshift.
        restartAudio()
        return true
    }

    private fun checkExpectedPicture(batch: VlcCounterBatch?) {
        if (!expectedLibraryVideo || userVideoDisabled || attachedView?.holder?.surface?.isValid != true ||
            !frameDropSampleReady() || !desiredPlayWhenReady || hdrSceneHold.active ||
            com.ambient.tv.ui.player.PlaybackOutputTransition.active()) {
            missingVideoProgress.reset()
            lastPictureCounter = null
            lastPictureCounters = null
            return
        }
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastPictureCheckMs < 1_000L) return
        lastPictureCheckMs = now
        val generation = frameDropSampleGeneration()
        if (pictureCounterGeneration != generation) { lastPictureCounter = null; lastPictureCounters = null; pictureCounterGeneration = generation }
        val epoch = counterEpoch() ?: return
        val counters = readCounterSnapshot(VlcCounterDemand.PICTURE, batch)?.let {
            VlcPictureCounters(it.displayedPictures, it.decodedVideo, it.decodedAudio, it.playedAudioBuffers)
        }
        val frames = counters?.displayed
        if (!epoch.matches(counterEpoch())) return
        val hasVideoTrack = trackAccess.currentVideoTrack != null
        val missing = vlcPictureMissing(hasVideoTrack, counters, lastPictureCounters)
        if (missing != false) Timber.w("VLC picture check missing=%s counters=%s previous=%s track=%s position=%d vulkan=%s",
            missing, counters, lastPictureCounters, hasVideoTrack, confirmedPlaybackTimeMs(), vulkanOutput)
        lastPictureCounter = frames
        lastPictureCounters = counters
        if (missingVideoProgress.observe(now, confirmedPlaybackTimeMs(), generation.toLong(), missing)) {
            Timber.w("VLC expected picture missing: reporting video decoder failure (counters=%s)", counters)
            if (vulkanOutput) { fallbackVulkan("no_video_frames"); missingVideoProgress.reset(); return }
            player.pause() // do not clear desiredPlayWhenReady during automatic recovery
            errorMessage = context.getString(R.string.player_error_video_decoder)
            missingVideoProgress.reset()
        }
    }

    // A batch is local to one synchronous status/OSD tick; no counter cache survives a tick.
    internal fun counterBatch(includeOverlay: Boolean): VlcCounterBatch? = when {
        includeOverlay -> VlcCounterBatch(VlcCounterDemand.OVERLAY)
        vulkanOutput && expectedLibraryVideo -> VlcCounterBatch(VlcCounterDemand.PICTURE)
        else -> null
    }

    override fun status(): PlaybackStatus = statusWithCounters(counterBatch(false))

    /** Rate badge and drop history need only frame counters and the source cadence. */
    internal fun sampleFrameDropReading(): com.ambient.tv.ui.player.FrameDropReading {
        val batch = VlcCounterBatch(VlcCounterDemand.DROPS)
        val status = statusWithCounters(batch)
        val epoch = counterEpoch()
        val reading = if (epoch == null) com.ambient.tv.ui.player.FrameDropReading() else {
            val counters = readCounterSnapshot(VlcCounterDemand.DROPS, batch)
            val sourceFps = if (epoch.matches(counterEpoch()))
                runCatching { VlcMediaCounterReader.videoFps(trackAccess.currentVideoTrack) }.getOrNull()
                else null
            val sampled = if (epoch.matches(counterEpoch())) com.ambient.tv.ui.player.FrameDropReading(
                dropped = counters?.lostPictures?.toLong(),
                rendered = counters?.renderedFramesForUi(),
                positionMs = status.positionMs,
                playing = status.playing && !status.ended && status.error == null && frameDropSampleReady(),
                fps = targetVideoFps(sourceFps),
                speed = currentSpeed().toDouble(),
                sourceFps = sourceFps,
            ) else com.ambient.tv.ui.player.FrameDropReading()
            if (epoch.matches(counterEpoch())) sampled else com.ambient.tv.ui.player.FrameDropReading()
        }
        return reading.copy(
            realtimeMs = android.os.SystemClock.elapsedRealtime(),
            generation = frameDropSampleGeneration(),
        )
    }

    internal fun snapshotStatus(batch: VlcCounterBatch?): PlaybackStatus {
        var checked = false
        val status = statusWithCounters(batch) { checked = true }
        // Keep the former OSD fallback when status returned early, without a second check
        // after the normal watchdog path. Native retirement is guarded in the watchdog itself.
        if (!checked) checkVulkanOutput(batch)
        return status
    }

    private fun statusWithCounters(batch: VlcCounterBatch?, watchdogChecked: (() -> Unit)? = null): PlaybackStatus {
        if (released) return PlaybackStatus()
        if (nativeAudioReleases.hasUncertainOwnership()) {
            errorMessage = context.getString(R.string.audio_output_release_failed)
            return PlaybackStatus(lastPlaybackTimeMs, restartDurationMs, false, false, errorMessage)
        }
        if (hdrTransitions.waiting) return PlaybackStatus(pendingRestorePositionMs ?: lastPlaybackTimeMs,restartDurationMs,false,false,errorMessage)
        if (nativeCommandsBlocked())
            return PlaybackStatus(pendingRestorePositionMs ?: lastPlaybackTimeMs, restartDurationMs, false, false, errorMessage)
        if (hdrSceneSession?.valid() == false && !openingOrRestarting && restartStop == null) {
            cancelHdrScenePass()
            refreshEffectiveOverrides()
            return PlaybackStatus(lastPlaybackTimeMs, restartDurationMs, false, false, errorMessage)
        }
        if (imageOptions.svpMode != "off" || configuredSvpMode != "off") {
            if (measuredSourceFps == null) measuredSourceFps = currentSourceFps()
            if (measuredSourceSize == null) measuredSourceSize = currentSourceSize()
            maybeStartHdrScenePass()
            // prepare() returns early without a valid surface; restarting here would stop/prepare every poll.
            val outputReady = audioOnly || attachedView?.holder?.surface?.isValid == true
            val effective = effectiveImage()
            val effectiveMode = effective.svpMode
            if (configuredResident && outputReady && frameDropSampleReady() &&
                !com.ambient.tv.ui.player.PlaybackOutputTransition.active()) {
                val now = android.os.SystemClock.elapsedRealtime()
                // Count actual renderer output on the HDR display route.
                // Old native libraries retain the playback-clock fallback.
                val frames = residentOutputCount()
                if (residentLastProgressMs == 0L || frames != residentLastOutput) {
                    val previous = residentLastOutput
                    if (frames != null && previous != null && frames > previous) residentHasProgress = true
                    residentLastOutput = frames
                    residentLastProgressMs = now
                } else if (now - residentLastProgressMs > if (residentHasProgress || hdrSceneSession != null) VLC_SVP_STALL_MS else VLC_SVP_STARTUP_MS) {
                    // Unsupported codec/profile, rejected external format or native backpressure.
                    // Retry the existing copy-back filter, not the experimental Surface again.
                    Timber.w("VLC resident SVP produced no output; reopening on standard transport")
                    residentRejected = true
                    if (combinedSdrResidentRoute()) ahbCopyBackRetried = true
                    if (hdrSceneSession != null) cancelHdrScenePass()
                }
            } else residentLastProgressMs = 0L
            val wanted = wantsResident(effective, if (preserveHdrSource) "off" else deinterlaceMode)
            if (outputReady && !ended && !openingOrRestarting && !hdrSceneRestartPending && !hdrSceneHold.active && (configuredHdrSceneMode != (hdrSceneSession?.mode ?: 0) || wanted != configuredResident || effectiveMode != configuredSvpMode ||
                    svpTargetChanged(effectiveMode, configuredSvpRate, svpOutputFps(svpDisplayFps(context), imageOptions.svp))))
                refreshEffectiveOverrides(player.isSeekable)
        }
        watchdogChecked?.invoke()
        checkVulkanOutput(batch)
        // Effective-option refresh can itself initiate native stop before the
        // watchdog runs. Never read the old player after either transition.
        if (nativeCommandsBlocked())
            return PlaybackStatus(pendingRestorePositionMs ?: lastPlaybackTimeMs, restartDurationMs, false, false, errorMessage)
        checkExpectedPicture(batch)
        if (nativeCommandsBlocked())
            return PlaybackStatus(pendingRestorePositionMs ?: lastPlaybackTimeMs, restartDurationMs, false, false, errorMessage)
        return PlaybackStatus(confirmedPlaybackTimeMs().coerceAtLeast(0), player.length.coerceAtLeast(0), player.isPlaying && errorMessage == null && (!dvPrimeActive || desiredPlayWhenReady), ended, errorMessage)
    }

    fun seekBy(deltaMs: Long) {
        // Key handlers can still fire between Stop and the next recomposition; a released
        // libVLC MediaPlayer throws IllegalStateException on every native call.
        if (released || restartStopFailed || VlcNativeRetirement.isQuarantined || nativeAudioReleases.hasUncertainOwnership()) return
        val restarting = nativeCommandsBlocked() || hdrTransitions.waiting
        val length = (if (restarting) restartDurationMs else player.length).takeIf { it > 0L } ?: Long.MAX_VALUE
        val position = if (restarting) pendingRestorePositionMs ?: lastPlaybackTimeMs else confirmedPlaybackTimeMs()
        seekTo((position + deltaMs).coerceIn(0L, length))
    }

    override fun seekTo(positionMs: Long) {
        // Live no longer means unseekable: YouTube HLS/DASH can advertise a real DVR window.
        // Still reject streams without a native seek index (ordinary live channels).
        if (released || restartStopFailed || VlcNativeRetirement.isQuarantined || nativeAudioReleases.hasUncertainOwnership() || (liveStream && !canSeekNow())) return
        if (nativeCommandsBlocked()) {
            pendingRestorePositionMs = positionMs.coerceAtLeast(0L)
            return
        }
        invalidateGeometry(reset = true)
        if (imageOptions.svp.hdrTwoPass) hdrSceneAttempted = true
        if (deferHdrTransition("seek") { seekTo(pendingRestorePositionMs ?: positionMs) }) {
            pendingRestorePositionMs = positionMs.coerceAtLeast(0L)
            return
        }
        if (hdrSceneSession != null || hdrSceneJob != null) cancelHdrScenePass()
        val duration = player.length
        val length = duration.takeIf { it > 0L } ?: Long.MAX_VALUE
        // At the end of a live window, a seek is not VOD EOF.
        val endSeek = !liveStream && isPlaybackEndSeek(positionMs, duration)
        if (endSeek && ended) {
            finishEndSeekWithoutJump()
            return
        }
        val target = if (endSeek) {
            // A pending tail/restore target is not proof the decoder already reached it.
            val current = if (dvPrimeActive || pendingRestorePositionMs != null) player.time.coerceAtLeast(0L)
            else confirmedPlaybackTimeMs()
            safePlaybackEndSeekTarget(current, duration) ?: run {
                finishEndSeekWithoutJump()
                return
            }
        } else positionMs.coerceIn(0L, length)
        frameDropSamples.discontinuity()
        if (ended) {
            ended = false
            prepare(target, desiredPlayWhenReady)
            return
        }
        if (dvPrimeWaiting) { pendingRestorePositionMs = target; return }
        hdrOutput.discontinuity()
        lastPlaybackTimeMs = target
        pendingSeekTask?.let(pendingSeekHandler::removeCallbacks)
        pendingSeekTask = null
        pendingRestorePositionMs = target // Zero is an explicit seek, not "no restore".
        if (!prepared || openingOrRestarting) return
        seekState.beginReadyWait(android.os.SystemClock.elapsedRealtime())
        if (!desiredPlayWhenReady) pauseAfterRestorePositionMs = target
        submitPendingSeek()
        retryPendingSeekWhenReady()
    }

    /** Retire old seek work so a no-op at the tail can still emit its natural EOF. */
    private fun finishEndSeekWithoutJump() {
        pendingSeekTask?.let(pendingSeekHandler::removeCallbacks)
        pendingSeekTask = null
        pendingRestorePositionMs = null
        pauseAfterRestorePositionMs = null
        resumeVideoSeekMs = null
        finishDvPrime()
        if (!ended && !desiredPlayWhenReady) player.pause()
    }

    private fun submitPendingSeek() {
        val now = android.os.SystemClock.elapsedRealtime()
        if (!seekState.shouldSubmit(prepared && !openingOrRestarting && player.isSeekable, now)) return
        val target = pendingRestorePositionMs ?: return
        // Precise seeking avoids exposing a preceding keyframe as the requested landing.
        val tagged = if (timedMetadataReceiver != null && seekResultMethod != null) taggedSeekMethod else null
        // Every native submission has a distinct identity. Never interpret a
        // completed earlier attempt as the result of a newly queued control.
        if (tagged != null || metadataSeekId == 0L) metadataSeekId = ++nextMetadataSeekId
        // Never encode an ID into an ordinary playback timestamp. Older AARs
        // still seek normally, but cannot prove post-seek metadata identity.
        val metadataFence = timedMetadataInbox.clearForSeek(
            target.coerceAtMost(Long.MAX_VALUE / 1000L) * 1000L, if (tagged != null) metadataSeekId else 0L)
        val accepted = runCatching {
            if (tagged != null) tagged.invoke(player, target, metadataSeekId) == true
            else player.setTime(target, false) >= 0L
        }.getOrDefault(false)
        if (!accepted) timedMetadataInbox.rejectSeek(metadataFence)
        else if (tagged == null) timedMetadataInbox.acceptSeek(metadataFence)
        // Tagged queue acceptance is provisional until the demux result or
        // matching AFM epoch confirms execution.
        seekState.submitted(accepted, now)
        // VLC 4 can keep its native clock frozen on a paused seek, especially zero.
        // Decode silently until the requested native clock is confirmed, then pause again.
        if (accepted && !desiredPlayWhenReady && !player.isPlaying) {
            if (pausedSeekVolume == null) pausedSeekVolume = player.volume.takeIf { it >= 0 } ?: 100
            player.setVolume(0)
            player.play()
        }
    }

    private fun observePendingSeek() {
        if (nativeCommandsBlocked() || dvPrimeWaiting || openingOrRestarting || errorMessage != null) return
        if (pendingRestorePositionMs != null && metadataSeekId != 0L && timedMetadataReceiver != null && seekResultMethod != null) {
            val result = runCatching { (seekResultMethod?.invoke(player) as? Long) ?: 0L }.getOrDefault(0L)
            if (result == metadataSeekId) timedMetadataInbox.completeRequest(metadataSeekId, true)
            else if (result == -metadataSeekId) {
                timedMetadataInbox.completeRequest(metadataSeekId, false)
                if (ahbExperimentActive && fallbackVulkan("ahb_seek_demux_failed")) return
                errorMessage = context.getString(R.string.player_seek_failed)
                pauseAfterRestorePositionMs = null
                player.pause()
                restorePausedSeekVolume()
                return
            } else if (taggedSeekMethod != null) return // no completed native control yet
        }
        if (!seekState.observe(player.time, android.os.SystemClock.elapsedRealtime())) return
        lastPlaybackTimeMs = player.time.coerceAtLeast(0L)
        lastPlaybackSeekable = player.isSeekable
        pendingSeekTask?.let(pendingSeekHandler::removeCallbacks)
        pendingSeekTask = null
        pauseAfterRestorePositionMs = null
        if (!desiredPlayWhenReady) player.pause()
        restorePausedSeekVolume()
        dvPrimeActive = false
        Timber.i("AV-AUDIT VLC seek clock confirmed at %d", lastPlaybackTimeMs)
    }

    private fun retryPendingSeekWhenReady() {
        if (pendingSeekTask != null || released || pendingRestorePositionMs == null) return
        val task = object : Runnable {
            override fun run() {
                pendingSeekTask = null
                if (!prepared || nativeCommandsBlocked() || errorMessage != null || pendingRestorePositionMs == null) return
                observePendingSeek()
                if (pendingRestorePositionMs == null) return
                if (seekState.expired(android.os.SystemClock.elapsedRealtime())) {
                    // Preserve the request for a renderer fallback/retry. Continuing at zero
                    // would silently lose the user's position and rewrite server progress.
                    Timber.w("AV-AUDIT VLC seek not confirmed; target=%d", pendingRestorePositionMs)
                    timedMetadataInbox.completeRequest(metadataSeekId, false)
                    // The experimental decoder may fail specifically after a flush/seek.
                    // Retry the same pending position on the safe route before reporting failure.
                    if (ahbExperimentActive && fallbackVulkan("ahb_seek_stalled")) return
                    errorMessage = context.getString(R.string.player_seek_failed)
                    pauseAfterRestorePositionMs = null
                    player.pause()
                    restorePausedSeekVolume()
                    return
                }
                submitPendingSeek()
                pendingSeekTask = this
                pendingSeekHandler.postDelayed(this, 200L)
            }
        }
        pendingSeekTask = task
        pendingSeekHandler.postDelayed(task, 200L)
    }

    override fun restoreAfterRendererSwitch(positionMs: Long, playWhenReady: Boolean, isLive: Boolean) {
        if (released) return
        desiredPlayWhenReady = playWhenReady
        if (!isLive) {
            val resume = positionMs.coerceAtLeast(0L)
            pendingRestorePositionMs = resume
            lastPlaybackTimeMs = resume
            lastPlaybackSeekable = true
            if (prepared) seekTo(resume)
        }
        // A newly created engine has no Media yet; prepare() consumes this intent.
        if (prepared && !openingOrRestarting && !nativeCommandsBlocked()) {
            if (!hdrTransitions.waiting && hdrSceneHold.allowsPlayback(playWhenReady)) player.play()
            else if (pendingRestorePositionMs == null) player.pause()
        }
    }

    fun setVideoPresentation(resizeMode: String, aspect: String?, zoomFactor: Float) {
        BackgroundPlaybackSession.setVideoPresentation(VideoPresentation(
            resizeMode = videoResizeMode(resizeMode),
            aspectRatio = videoAspectRatio(aspect),
            zoom = zoomFactor,
        ))
    }

    override fun applyVideoPresentation(presentation: VideoPresentation) {
        mutableVideoPresentation.value = presentation
    }

    private fun logHdrDiagnostics(reason: String) {
        if (nativeCommandsBlocked()) return
        val track = if (nativeCommandsBlocked()) null else runCatching { trackAccess.currentVideoTrack }.getOrNull()
        val sar = track?.let { if (it.sarNum > 0 && it.sarDen > 0) "${it.sarNum}:${it.sarDen}" else "?" } ?: "?"
        Timber.i(
            "HDR-AUDIT VLC %s | videoTrack=%d size=%dx%d sar=%s time=%d length=%d playing=%s sourceHdr=%s nativeHdrRequested=%s output=%s pendingSeek=%s",
            reason, trackAccess.videoTrack, track?.width ?: 0, track?.height ?: 0, sar,
            player.time, player.length, player.isPlaying, sourceHdrStandard, nativeHdrPreferred, videoOutputDescription, pendingRestorePositionMs
        )
    }

    fun videoAspectRatio(): Float? = runCatching {
        if (nativeCommandsBlocked()) return@runCatching null
        val track = trackAccess.currentVideoTrack ?: return@runCatching null
        val sampleAspect = if (track.sarNum > 0 && track.sarDen > 0) {
            track.sarNum.toFloat() / track.sarDen
        } else 1f
        (track.width.toFloat() * sampleAspect / track.height)
            .takeIf { it.isFinite() && it > 0f }
    }.getOrNull()

    fun sourceDimensions(): Pair<Int, Int>? = runCatching {
        if (nativeCommandsBlocked()) return@runCatching null
        val track = trackAccess.currentVideoTrack ?: return@runCatching null
        if (track.width > 0 && track.height > 0) track.width to track.height else null
    }.getOrNull()

    fun preferredAudioTrack(language: String?): Pair<Int, String>? {
        if (nativeCommandsBlocked()) return null
        val metadata = trackAccess.mediaTracks(org.videolan.libvlc.interfaces.IMedia.Track.Type.Audio).associateBy { it.id }
        return com.ambient.tv.ui.player.choosePreferredAudioTrack(
            audioTracks().filter { it.first >= 0 }, language, audioSession.settings.tracks,
        ) {
            val track = metadata[it.first]
            com.ambient.tv.ui.player.AudioTrackMetadata(track?.language, it.second, track?.channels ?: 0)
        }
    }

    override fun chapters(): List<com.ambient.tv.domain.model.VideoChapter> =
        if (nativeCommandsBlocked()) emptyList() else player.getChapters(player.title.coerceAtLeast(0))?.map { chapter ->
            com.ambient.tv.domain.model.VideoChapter(chapter.timeOffset, chapter.name,
                endMs = (chapter.timeOffset + chapter.duration).takeIf { chapter.duration > 0 })
        }.orEmpty()

    fun audioTracks(): List<Pair<Int, String>> =
        if (nativeCommandsBlocked()) emptyList() else {
            val metadata = trackAccess.mediaTracks(0).associateBy { it.id }
            trackAccess.getAudioTracks().map { track ->
                val info = metadata[track.id] ?: track
                track.id to com.ambient.tv.ui.player.audioTrackLabel(track.name ?: info.name, info.language, info.channels, info.codec,
                    context.getString(com.ambient.tv.R.string.vlc_audio_track_fallback, track.id))
            }
        }

    fun subtitleTracks(): List<Pair<Int, String>> =
        if (nativeCommandsBlocked()) emptyList() else trackAccess.getSpuTracks().map { it.id to (it.name ?: context.getString(com.ambient.tv.R.string.vlc_subtitle_track_fallback, it.id)) }

    internal fun sampleTrackPresence(previousVideo: Boolean, previousAudio: Boolean): VlcTrackPresence =
        vlcTrackPresence(previousVideo, previousAudio, audioOnly, !nativeCommandsBlocked(),
            videoCount = { trackAccess.getVideoTracks().size },
            audioCount = { trackAccess.getAudioTracks().size })

    fun videoTracks(): List<Pair<Int, String>> = runCatching {
        if (nativeCommandsBlocked()) return@runCatching emptyList()
        // TrackDescription exposes public fields, not getId()/getName() methods.
        trackAccess.getVideoTracks().map { it.id to (it.name ?: context.getString(R.string.vlc_video_track_fallback, it.id)) }
    }.getOrDefault(emptyList())

    fun currentVideoTrackId(): Int = if (nativeCommandsBlocked()) -1 else trackAccess.videoTrack
    fun selectVideoTrack(id: Int) {
        if (nativeCommandsBlocked()) return
        if (hdrSceneSession != null || hdrSceneJob != null) cancelHdrScenePass()
        userVideoDisabled = id < 0
        trackAccess.setVideoTrack(id)
        invalidateGeometry(reset = true)
    }

    fun currentAudioTrackId(): Int = if (nativeCommandsBlocked())
        audioSelectionIntent.restorable(pendingAudioTrackId, pendingImageTrackSelection?.first) ?: -1 else trackAccess.audioTrack
    private val externalSubtitleRequests = mutableSetOf<String>()
    private var pendingExternalSubtitle: com.ambient.tv.domain.model.MediaTrack? = null
    private var manualExternalSubtitleUrl: String? = null
    private var subtitleIdsBeforeAdd = emptySet<Int>()
    private var subtitleAddStarted = 0L
    private val externalSubtitleSources = mutableMapOf<Int, com.ambient.tv.domain.model.MediaTrack>()

    fun externalSubtitleSource(id: Int): com.ambient.tv.domain.model.MediaTrack? {
        collectExternalSubtitle()
        return externalSubtitleSources[id]
    }
    private fun collectExternalSubtitle() {
        if (nativeCommandsBlocked()) return
        val pending = pendingExternalSubtitle ?: return
        val added = subtitleTracks().firstOrNull { it.first >= 0 && it.first !in subtitleIdsBeforeAdd }
        if (added != null) {
            externalSubtitleSources[added.first] = pending; pendingExternalSubtitle = null
            if (manualExternalSubtitleUrl == pending.externalUrl) { trackAccess.setSpuTrack(added.first); manualExternalSubtitleUrl = null }
        }
        else if (android.os.SystemClock.elapsedRealtime() - subtitleAddStarted > 10_000) {
            pendingExternalSubtitle = null
            if (manualExternalSubtitleUrl == pending.externalUrl) {
                pending.externalUrl?.let(externalSubtitleRequests::remove)
                manualExternalSubtitleUrl = null
            }
        }
    }
    fun ensureExternalSubtitle(track: com.ambient.tv.domain.model.MediaTrack) {
        collectExternalSubtitle()
        val url = track.externalUrl ?: return
        if (nativeCommandsBlocked() || player.length <= 0 || pendingExternalSubtitle != null || !externalSubtitleRequests.add(url)) return
        subtitleIdsBeforeAdd = subtitleTracks().map { it.first }.toSet()
        subtitleAddStarted = android.os.SystemClock.elapsedRealtime()
        pendingExternalSubtitle = track
        if (!runCatching { player.addSlave(org.videolan.libvlc.interfaces.IMedia.Slave.Type.Subtitle, Uri.parse(url), false) }.getOrDefault(false)) {
            pendingExternalSubtitle = null
            if (manualExternalSubtitleUrl == url) {
                externalSubtitleRequests.remove(url)
                manualExternalSubtitleUrl = null
            }
        }
    }

    fun selectExternalSubtitle(track: com.ambient.tv.domain.model.MediaTrack) {
        val url = track.externalUrl ?: return
        collectExternalSubtitle()
        externalSubtitleSources.entries.firstOrNull { it.value.externalUrl == url }?.let { selectSubtitleTrack(it.key); return }
        require(!nativeCommandsBlocked() && player.length > 0) { "Subtitle renderer is not ready" }
        require(pendingExternalSubtitle == null || pendingExternalSubtitle?.externalUrl == url) { "A subtitle load is pending" }
        if (pendingExternalSubtitle == null) externalSubtitleRequests.remove(url) // An explicit retry, not an automatic fetch loop.
        requestedSubtitleId = null
        manualExternalSubtitleUrl = url
        ensureExternalSubtitle(track)
        if (pendingExternalSubtitle == null) {
            manualExternalSubtitleUrl = null
            externalSubtitleRequests.remove(url)
            error("Subtitle could not be loaded")
        }
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        val requestedAt = subtitleAddStarted
        val selectedPlayer = player
        val poll = object : Runnable {
            override fun run() {
                if (nativeCommandsBlocked() || player !== selectedPlayer || manualExternalSubtitleUrl != url || requestedAt != subtitleAddStarted) return
                collectExternalSubtitle()
                if (pendingExternalSubtitle != null && manualExternalSubtitleUrl == url) handler.postDelayed(this, 100)
                else manualExternalSubtitleUrl = null
            }
        }
        handler.post(poll)
    }

    fun subtitleTrackLanguages(): Map<Int, String?> = mediaTrackLanguages(org.videolan.libvlc.interfaces.IMedia.Track.Type.Text)
    fun audioTrackLanguage(): String? = mediaTrackLanguages(org.videolan.libvlc.interfaces.IMedia.Track.Type.Audio)[currentAudioTrackId()]
        ?: com.ambient.tv.ui.player.PlaybackLanguagePolicy.inferLanguageFromLabel(audioTracks().firstOrNull { it.first == currentAudioTrackId() }?.second)

    private fun mediaTrackLanguages(type: Int): Map<Int, String?> {
        if (nativeCommandsBlocked()) return emptyMap()
        return trackAccess.mediaTracks(type).associate { it.id to it.language }
    }

    fun currentSubtitleTrackId(): Int = if (nativeCommandsBlocked()) pendingImageTrackSelection?.second ?: -1 else trackAccess.spuTrack
    fun currentScalingFilter(): String = imageOptions.scaler
    /** Filters, deinterlace, and SVP actually passed to the current LibVLC instance. */
    internal fun appliedVideoProcessing(): com.ambient.tv.ui.player.AppliedVideoProcessing =
        com.ambient.tv.ui.player.vlcInstanceAppliedProcessing(
            deinterlaceMode = configuredDeinterlaceMode,
            deinterlaceFilter = configuredDeinterlaceFilter,
            svpMode = configuredSvpMode,
            svpTargetFps = configuredSvpRate,
            upscaler = appliedUpscaler(),
        )

    private fun appliedUpscaler(): String {
        val image = effectiveImage()
        return vlcScalerRouteLabel(vulkanOutput, usesAndroidSurfaceOutput, image.softwareProcessing, image.scaler)
    }

    fun currentDeinterlace(): String? = when (deinterlaceMode) {
        "off" -> null
        "auto" -> "Auto${deinterlaceFilter.takeIf { it != "auto" }?.let { " · $it" }.orEmpty()}"
        else -> deinterlaceFilter.takeIf { it.isNotBlank() } ?: deinterlaceMode
    }
    private fun cancelAudioTrackCheck() {
        audioTrackRequestEpoch++
        audioTrackCheck?.let(pendingSeekHandler::removeCallbacks)
        audioTrackCheck = null
        pendingAudioTrackId = null
    }

    private fun requestAudioTrackSelection(id: Int) {
        if (nativeCommandsBlocked()) {
            audioSelectionIntent.defer(id)
            cancelAudioTrackCheck()
            return
        }
        audioSelectionIntent.submitted()
        cancelAudioTrackCheck()
        val selectedPlayer = player
        val epoch = audioTrackRequestEpoch
        pendingAudioTrackId = id
        // Populate VLC 4's opaque-ID map before selecting a restored track.
        trackAccess.getAudioTracks()
        var accepted = trackAccess.setAudioTrack(id)
        var attempts = 0
        val check = object : Runnable {
            override fun run() {
                if (epoch != audioTrackRequestEpoch || player !== selectedPlayer || released) return
                if (nativeCommandsBlocked()) {
                    audioSelectionIntent.defer(id)
                    cancelAudioTrackCheck()
                    return
                }
                val selected = currentAudioTrackId()
                if (vlcAudioTrackSelectionSettled(id, selected, ++attempts)) {
                    audioSelectionIntent.acknowledge(id, selected)
                    pendingImageTrackSelection = pendingImageTrackSelection?.copy(first = selected)
                    cancelAudioTrackCheck()
                    if (selected != id) {
                        Timber.w("VLC audio track selection refused or timed out: requested=%d actual=%d accepted=%s", id, selected, accepted)
                    }
                    if (id < 0 && selected < 0) updateSourceCodec(null, null, selected)
                    else refreshSelectedAudioCodec(selected)
                    // Codec discovery can retire this player. If it did not, also
                    // apply options that arrived while selection was pending.
                    if (!nativeCommandsBlocked() && player === selectedPlayer && !openingOrRestarting)
                        applyAudioLiveOptions()
                    return
                }
                if (!accepted && id >= 0 && trackAccess.getAudioTracks().any { it.id == id })
                    accepted = trackAccess.setAudioTrack(id)
                pendingSeekHandler.postDelayed(this, 100L)
            }
        }
        audioTrackCheck = check
        // Native track selection may complete later, even when the player is paused.
        // Confirm the actual selected ID, never apply a stale request after a newer one.
        pendingSeekHandler.post(check)
    }

    fun selectAudioTrack(id: Int) {
        if (released) return
        if (nativeCommandsBlocked() || openingOrRestarting || !nativeMediaOpened) {
            audioSelectionIntent.defer(id)
            cancelAudioTrackCheck()
            return
        }
        requestAudioTrackSelection(id)
    }
    fun selectSubtitleTrack(id: Int?) {
        if (released) return
        val selection = id ?: -1
        requestedSubtitleId = selection
        pendingImageTrackSelection = pendingImageTrackSelection?.copy(second = selection)
        manualExternalSubtitleUrl = null
        if (!nativeCommandsBlocked()) trackAccess.setSpuTrack(selection)
    }

    /** Actual playback rate, so the panel follows renderer restores and bitstream resets. */
    fun currentSpeed(): Float = if (nativeCommandsBlocked()) pendingImageTrackSelection?.third ?: 1f
        else runCatching { player.rate }.getOrDefault(1f)

    /** Expected output cadence before speed, based on this LibVLC instance's configuration. */
    fun targetVideoFps(sourceFps: Double?): Double? {
        if (released || audioOnly) return null
        val svp = svpState()
        return vlcTargetVideoFps(
            sourceFps, svp?.active == true, svp?.targetFps,
            configuredDeinterlaceMode, configuredDeinterlaceFilter,
        )
    }

    private var deferredSpeed: Float? = null
    fun setSpeed(speed: Float) {
        if (released) return
        if (nativeCommandsBlocked()) { deferredSpeed = speed; return }
        deferredSpeed = null
        player.setRate(if (bitstreamPermitted) 1f else speed)
    }

    fun cycleAudioTrack(): String? {
        if (nativeCommandsBlocked()) return null
        val tracks = trackAccess.getAudioTracks()
        if (tracks.isEmpty()) return null
        val current = trackAccess.audioTrack
        val nextIndex = (tracks.indexOfFirst { it.id == current }.let { if (it < 0) 0 else it + 1 }) % tracks.size
        val track = tracks[nextIndex]
        selectAudioTrack(track.id)
        return track.name
    }

    fun cycleSubtitleTrack(): String? {
        if (nativeCommandsBlocked()) return null
        val tracks = trackAccess.getSpuTracks().filter { it.id >= 0 }
        if (tracks.isEmpty()) {
            BackgroundPlaybackSession.manualSubtitleSelection("off")
            selectSubtitleTrack(null)
            return null
        }
        val current = trackAccess.spuTrack
        if (current == -1) {
            val track = tracks.first()
            BackgroundPlaybackSession.manualSubtitleSelection(track.id.toString())
            selectSubtitleTrack(track.id)
            return track.name
        }
        val idx = tracks.indexOfFirst { it.id == current }
        if (idx < 0 || idx == tracks.lastIndex) {
            BackgroundPlaybackSession.manualSubtitleSelection("off")
            selectSubtitleTrack(null)
            return null
        }
        val track = tracks[idx + 1]
        BackgroundPlaybackSession.manualSubtitleSelection(track.id.toString())
        selectSubtitleTrack(track.id)
        return track.name
    }

    /** Same live SVP state as MPV. libVLC reports no bypass, so the native frame counter decides. */
    fun svpState(): SvpState? {
        val mode = imageOptions.svpMode
        if (mode == "off") return null
        val track = if (nativeCommandsBlocked()) null else runCatching { trackAccess.currentVideoTrack }.getOrNull()
        val source = track?.takeIf { it.frameRateDen > 0 && it.frameRateNum > 0 }?.let { it.frameRateNum.toDouble() / it.frameRateDen }
            ?: measuredSourceFps
        val size = track?.takeIf { it.width > 0 && it.height > 0 }?.let { it.width to it.height } ?: measuredSourceSize
        val options = imageOptions.svp.normalized()
        val unavailable = when {
            !com.ambient.tv.BuildConfig.VLC_SVP -> SvpInactiveReason.ENGINE
            !performanceProfile(context).allowSvpInterpolation -> SvpInactiveReason.PERFORMANCE_MODE
            !SvpNative.isEnabledAndAvailable() -> SvpInactiveReason.LIBRARY
            preserveHdrSource && (!hdrResidentAvailable() || !svpResidentRequested(options)) -> SvpInactiveReason.HDR
            effectiveVlcImageOptions(imageOptions, reducedVideoEffects(context), vlcSvpAllowed(context)).svpMode == "off" ->
                SvpInactiveReason.PERFORMANCE_MODE
            else -> null
        }
        val target = configuredSvpRate ?: svpOutputFps(svpDisplayFps(context), options)
        // VLC probes an unknown MediaCodec rate itself; only known facts can rule SVP out here.
        val decision = if (source == null) {
            if (svpWithinResolution(size?.first, size?.second, options)) target?.let { SvpDecision.Run(0.0, it) }
                ?: SvpDecision.Skip(SvpInactiveReason.DISPLAY_RATE_UNKNOWN)
            else SvpDecision.Skip(SvpInactiveReason.RESOLUTION)
        } else svpDecision(source, svpDisplayFps(context), options, size?.first, size?.second)
        val configured = configuredSvpMode != "off"
        return svpState(
            mode = mode,
            custom = options.isCustom,
            unavailable = unavailable,
            overloaded = false,
            decision = decision,
            inChain = configured,
            runtimeReason = if (configured) vlcSvpRuntimeReason() else null,
        )
    }

    fun svpStatus(): String? = formatSvpStatus(svpState())

    private fun vlcSvpRuntimeReason(): SvpInactiveReason? {
        val frames = (if (configuredResident) residentOutputCount() else SvpNative.hostTargetOutputsOrNull() ?: SvpNative.interpolatedFramesOrNull())
            ?: return SvpInactiveReason.PASSTHROUGH
        val now = android.os.SystemClock.elapsedRealtime()
        val playing = !released && runCatching { player.isPlaying }.getOrDefault(false)
        if (frames != svpFramesSeen || !playing || svpFramesSeen < 0 || svpFramesChangedAt == 0L) {
            if (svpFramesSeen >= 0 && frames > svpFramesSeen) svpHasProgress = true
            svpFramesSeen = frames
            svpFramesChangedAt = now
        }
        val timeout = if (svpHasProgress) VLC_SVP_STALL_MS else VLC_SVP_STARTUP_MS
        return when {
            now - svpFramesChangedAt > timeout -> SvpInactiveReason.PASSTHROUGH
            !svpHasProgress -> SvpInactiveReason.STARTING
            else -> null
        }
    }

    // Compose polling can outlive session release until its disposal is applied.
    // LibVLC's Media.getStats JNI dereferences the native handle even after release.
    private fun runtimeStatsBlocked(): Boolean = nativeCommandsBlocked()

    private inline fun <T> readRuntimeCounters(readStats: (Any) -> T): T? = runCatching {
        if (runtimeStatsBlocked()) return@runCatching null
        VlcMediaCounterReader.read(player, readStats)
    }.getOrNull()

    private fun counterEpoch(): VlcCounterEpoch? =
        if (runtimeStatsBlocked()) null else VlcCounterEpoch(player, frameDropSampleGeneration(), geometrySignal.value.generation)

    private fun readCounterSnapshot(demand: VlcCounterDemand, batch: VlcCounterBatch?): VlcCounterSnapshot? {
        fun load(fields: VlcCounterDemand): VlcCounterSnapshot? =
            readRuntimeCounters { VlcCounterSnapshot.capture(it, fields) }
        if (batch != null) return batch.read(demand, ::counterEpoch, android.os.SystemClock::elapsedRealtime, ::load)
        return readVlcCounterInEpoch(::counterEpoch) { load(demand) }
    }

    /**
     * Startup diagnostics only, main thread. Read just the displayed-picture counter;
     * decoded frames and Playing are not equivalent to a displayed picture.
     * Return true when this immutable launch no longer needs to be sampled.
     */
    internal fun observeStartupPicture(traceNs: Long): Boolean {
        if (startupPictureReported || traceNs == 0L || traceNs != startupTraceNs ||
            !BackgroundPlaybackSession.owns(this) || released || audioOnly || ended || errorMessage != null ||
            (!com.ambient.tv.BuildConfig.DEBUG && !com.ambient.tv.diagnostics.DiagnosticLog.enabled)) return true
        if (!prepared || !nativeMediaOpened || startupOpenedAt == 0L || openingOrRestarting ||
            userVideoDisabled || dvPrimeActive || hdrSceneHold.active ||
            frameDropSamples.buffering || attachedView?.holder?.surface?.isValid != true) return false
        val openedAt = startupOpenedAt
        val displayed = readVlcCounterInEpoch(::counterEpoch) {
            readRuntimeCounters { VlcMediaCounterReader.int(it, "displayedPictures") }
        }
        // A replacement or reopened source must not publish the old picture as startup evidence.
        if (!BackgroundPlaybackSession.owns(this)) return true
        if (startupOpenedAt != openedAt || displayed == null || displayed <= 0) return false
        startupPictureReported = true
        com.ambient.tv.ui.player.logPlaybackStartup("youtube-vlc", "first_picture_observed", startupTraceNs,
            "native_open_ns=$openedAt displayed=$displayed")
        return true
    }

    /** Lightweight optional telemetry. Keep the full Nerd Stats contract separate, and
     * never read video tracks or full transport counters for an audio bitrate badge. */
    internal fun performanceStats(
        sourceFps: Boolean = false,
        audioCodec: Boolean = false,
        audioBitrate: Boolean = false,
        lostAudio: Boolean = false,
    ): VlcRuntimeStats? = runCatching {
        readVlcCounterInEpoch(::counterEpoch) {
            val video = if (sourceFps) trackAccess.currentVideoTrack else null
            val audio = if (audioCodec || audioBitrate) trackAccess.currentAudioTrack else null
            VlcRuntimeStats(
                videoFps = if (sourceFps) VlcMediaCounterReader.videoFps(video) else null,
                audioCodec = if (audioCodec && audio != null) vlcTrackCodec(audio) else null,
                audioBitrateBitsPerSecond = if (audioBitrate) audio?.bitrate?.toLong()?.takeIf { it > 0L } else null,
                lostAudioBuffers = if (lostAudio) readRuntimeCounters { VlcMediaCounterReader.int(it, "lostAbuffers") } else null,
            )
        }
    }.getOrNull()

    fun runtimeStats(includeCounters: Boolean = true): VlcRuntimeStats? = runtimeStats(includeCounters, null)

    internal fun runtimeStats(includeCounters: Boolean, batch: VlcCounterBatch?): VlcRuntimeStats? = runCatching {
        // Compose polling can outlive session release until its disposal is applied.
        // LibVLC's Media.getStats JNI dereferences the native handle even after release.
        if (nativeCommandsBlocked()) return@runCatching null
        fun member(instance: Any, name: String): Any? = ReflectiveMembers.value(instance, name)

        var result = VlcRuntimeStats()
        var hasAnyValue = false

        val currentVideoTrack = trackAccess.currentVideoTrack
        if (currentVideoTrack != null) {
            val width = (member(currentVideoTrack, "width") as? Number)?.toInt()?.takeIf { it > 0 }
            val height = (member(currentVideoTrack, "height") as? Number)?.toInt()?.takeIf { it > 0 }
            val fps = VlcMediaCounterReader.videoFps(currentVideoTrack)
            val bitrate = (member(currentVideoTrack, "bitrate") as? Number)?.toLong()?.takeIf { it > 0L }
            val codec = vlcTrackCodec(currentVideoTrack)
            result = result.copy(
                videoWidth = width,
                videoHeight = height,
                videoFps = fps,
                videoBitrateBitsPerSecond = bitrate,
                videoCodec = codec,
            )
            hasAnyValue = width != null || height != null || fps != null || bitrate != null || codec != null
        }

        trackAccess.currentAudioTrack?.let { audio ->
            result = result.copy(
                audioCodec = vlcTrackCodec(audio),
                audioChannels = audio.channels.takeIf { it > 0 },
                audioSampleRate = audio.rate.takeIf { it > 0 },
                audioBitrateBitsPerSecond = audio.bitrate.toLong().takeIf { it > 0 },
            )
            hasAnyValue = hasAnyValue || result.audioCodec != null || result.audioChannels != null || result.audioSampleRate != null
        }
        if (includeCounters) readCounterSnapshot(VlcCounterDemand.OVERLAY, batch)?.let { counters ->
            result = result.copy(
                readBytes = counters.readBytes,
                demuxReadBytes = counters.demuxReadBytes,
                demuxCorrupted = counters.demuxCorrupted,
                demuxDiscontinuity = counters.demuxDiscontinuity,
                decodedVideo = counters.decodedVideo,
                decodedAudio = counters.decodedAudio,
                displayedPictures = counters.displayedPictures,
                lostPictures = counters.lostPictures,
                playedAudioBuffers = counters.playedAudioBuffers,
                lostAudioBuffers = counters.lostAudioBuffers,
            )
            hasAnyValue = hasAnyValue || counters.hasAnyValue()
        }

        result.takeIf { hasAnyValue }
    }.getOrNull()

    override fun release() {
        if (released) return
        cancelAudioTrackCheck()
        hdrSceneHold.release()
        cancelHdrScenePass()
        hdrSceneScope.cancel()
        com.ambient.tv.diagnostics.CrashBreadcrumbs.add("vlc", "release vulkan=$vulkanOutput")
        pendingSeekTask?.let(pendingSeekHandler::removeCallbacks)
        pendingSeekTask = null
        dvPrimeTask?.let(pendingSeekHandler::removeCallbacks)
        dvPrimeTask = null
        renderCheckTask?.let(renderCheckHandler::removeCallbacks)
        renderCheckTask = null
        val audioRelease = nativeAudioReleases.beginRelease(recoverableRetirement = true)
        armVlcRetirementDeadline(audioRelease)
        fun cleanup(action: () -> Unit) {
            runCatching(action).onFailure { Timber.w(it, "VLC ancillary release failed") }
        }
        val ownedRebuild = rebuildRetirement
        val inFlightStop = restartStop
        cleanup { closeTimedMetadataReceiver() }
        // Rebuild detached this exact player before handing it to the worker.
        // Never acquire its synchronized Java monitor while release is running.
        if (ownedRebuild == null) cleanup {
            pendingAttachView = null
            attachedView?.let { detach(it, releasing = true) }
        }
        released = true
        invalidateGeometry(reset = true, closed = true)
        pendingAttachView = null
        cleanup { audioSession.release() }
        cleanup { hdrOutput.release() }
        cleanup { nightProcessing.release() }
        if (ownedRebuild == null && inFlightStop == null) {
            cleanup { player.setEventListener(null) }
            cleanup { player.vlcVout.removeCallback(surfaceCallback) }
        }
        // The upstream connection is dropped right after the native stop (below), never before:
        // closing the relay under a running input left libVLC's stop waiting on its reader.
        // A hung stop still closes it, so a live subscription never outlives the hand-off.
        val retiringProxies = listOfNotNull(authProxy, audioAuthProxy)
        val retiringPlayer = player
        val retiringLibVlc = libVlc
        val retiringScenes = retiredHdrScenes.toList()
        retiredHdrScenes.clear()
        attachedView = null
        // VLC 4's Java stop waits for native Stopped. A blocked network/decoder
        // must not freeze Back or a renderer handoff on the application thread.
        // Surface detachment and listener removal have already happened above.
        kotlin.concurrent.thread(name = "vlc-stop", isDaemon = true) {
            val started = android.os.SystemClock.elapsedRealtime()
            // A Back/renderer switch can arrive while a same-player reopen is stopping.
            // Never call stop/release on the same MediaPlayer concurrently.
            val closed = runCatching {
                if (ownedRebuild != null) {
                    // The rebuild worker already owns both releases; joining is
                    // sufficient even if its UI completion callback is queued.
                    ownedRebuild.join()
                } else {
                    if (inFlightStop != null) {
                        inFlightStop.join()
                        retiringPlayer.setEventListener(null)
                        retiringPlayer.vlcVout.removeCallback(surfaceCallback)
                    } else if (!retiringPlayer.isReleased) {
                        try {
                            VlcNativeRetirement.stop(retiringPlayer, retiringLibVlc, onSlow = {
                                // A stuck input must not retain an authenticated upstream forever.
                                retiringProxies.forEach { p -> runBestEffort { p.close() } }
                            })
                        }
                        finally { retiringProxies.forEach { p -> runBestEffort { p.close() } } }
                    }
                    if (!retiringPlayer.isReleased) VlcNativeRetirement.release(retiringPlayer, retiringLibVlc)
                    VlcNativeRetirement.releaseLibrary(retiringPlayer, retiringLibVlc) { libVlcRelease.releaseWhenIdle(retiringLibVlc) }
                }
            }
            // Rebuild/in-flight paths stopped the player without the block above.
            retiringProxies.forEach { p -> runBestEffort { p.close() } }
            closed.onSuccess {
                retiringScenes.forEach { runBestEffort { it.cleanup() } }
                audioRelease.complete(Unit)
            }.onFailure {
                retiringScenes.forEach(HdrSceneSession::quarantine)
                audioRelease.completeExceptionally(NativeOutputReleaseUncertain(it))
            }
            com.ambient.tv.diagnostics.CrashBreadcrumbs.add("vlc", if (closed.isSuccess) "native release settled" else "native release failed")
            if (closed.isSuccess) Timber.i("VLC native release settled in %d ms", android.os.SystemClock.elapsedRealtime() - started)
            else Timber.e(closed.exceptionOrNull(), "VLC native release failed after %d ms", android.os.SystemClock.elapsedRealtime() - started)
        }
    }
}


data class VlcRuntimeStats(
    val videoWidth: Int? = null,
    val videoHeight: Int? = null,
    val videoFps: Double? = null,
    val videoBitrateBitsPerSecond: Long? = null,
    val videoCodec: String? = null,
    val audioCodec: String? = null,
    val audioChannels: Int? = null,
    val audioSampleRate: Int? = null,
    val audioBitrateBitsPerSecond: Long? = null,
    val readBytes: Long? = null,
    val demuxReadBytes: Long? = null,
    val demuxCorrupted: Int? = null,
    val demuxDiscontinuity: Int? = null,
    val decodedVideo: Int? = null,
    val decodedAudio: Int? = null,
    val displayedPictures: Int? = null,
    val lostPictures: Int? = null,
    val playedAudioBuffers: Int? = null,
    val lostAudioBuffers: Int? = null,
)

data class VlcPlaybackSnapshot(
    val isPlaying: Boolean = false,
    val wantsToPlay: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val hasVideo: Boolean = true,
    val hasAudio: Boolean = false,
    val runtimeStats: VlcRuntimeStats? = null,
    val videoOutput: String? = null,
    val accelerationFallback: String? = null,
    val processingSampled: Boolean = false,
    val appliedVideoFilters: String? = null,
    val appliedDeinterlacer: String? = null,
    val appliedUpscaler: String? = null,
    val appliedFrameInterpolation: String? = null,
    val svpStatus: String? = null,
    /** Same sample as [svpStatus]; drives the OSD SVP chip. */
    val svpState: SvpState? = null,
)

// Unlike MPV (gated behind MpvBackendAvailability before this is ever called), VLC has no
// upfront availability probe - the AUTO backend can fall back into VLC after any Media3 error
// with no guarantee libvlc's native library actually loads on this device/ABI. Constructing
// LibVLC/MediaPlayer can throw (e.g. UnsatisfiedLinkError), and since this used to run directly
// inside `remember`, that exception was uncaught and crashed the whole activity. Returning null
// on failure lets the caller report a normal playback error instead.
@Composable
fun rememberVlcPlaybackController(
    context: Context,
    url: String,
    startPositionMs: Long,
    headers: Map<String, String>,
    initialDeinterlaceMode: String = "off",
    initialDeinterlaceFilter: String = "auto",
    initialScalingFilter: String = "bilinear",
    initialAudioVisualization: Boolean = false,
    initialAudioPassthrough: Boolean = false,
    networkCache: Boolean = false,
    audioSlaveUrl: String? = null,
    /** Retry a live URL as a new player even if the provider returned the same signed URI. */
    refreshToken: Int = 0,
    startupTraceNs: Long = 0L,
): VlcPlaybackController? {
    var retainedController by remember { mutableStateOf<VlcPlaybackController?>(null) }
    if (com.ambient.tv.ui.player.LocalPlayerChangingItem.current && retainedController != null) return retainedController
    val metadata = LocalPlaybackMetadata.current
    val preferences = videoImagePreferences(context)
    val title = remember(metadata?.route, metadata?.source, metadata?.mediaId) { com.ambient.tv.ui.player.TitleVideoSettingsStore.load(context, metadata) }
    val resolution = remember(metadata?.route, metadata?.sourceWidth, metadata?.sourceHeight) { com.ambient.tv.ui.player.ResolutionVideoProfileStore.load(context, metadata) }
    val videoOutputMode = BackgroundPlaybackSession.videoSettings(metadata,
        com.ambient.tv.ui.player.PlayerVideoSettings.from(preferences).withResolution(resolution).withTitle(title)).vlcOutput
    val nativeHdr = nativeHdrSurfacePreferred(metadata?.handheldHdrStandard, HdrSupport.displayStandards(context), metadata?.hdrBaseLayer)
    val key = listOf(url, startPositionMs, headers, initialAudioPassthrough, networkCache, videoOutputMode, audioSlaveUrl, nativeHdr, metadata?.handheldHdrStandard, metadata?.hdrBaseLayer, preferences.vlcExperimentalFeaturesEnabled, preferences.vlcHdrGpuEnabled, refreshToken,
        (metadata?.resumeState as? com.ambient.tv.youtube.YouTubePlayback)?.accountStateVersion)
    val controller = remember(metadata?.route, key) {
        runCatching {
            val previous = (BackgroundPlaybackSession.activeHandle() as? VlcPlaybackController)
                ?.takeIf { com.ambient.tv.ui.player.sameVideoSettingsPlayback(metadata, BackgroundPlaybackSession.snapshot.value.metadata) }
            val imageOptions = previous?.imageOptions
                ?: (title?.vlc ?: resolution?.vlc ?: preferences.vlcImageOptions).withGlobalSvp(preferences)
            val saveDefaults = previous?.saveImageDefaults ?: false
            val restoreOutputState = previous?.captureOutputRestartState()
            val deinterlaceMode = previous?.deinterlaceMode ?: title?.vlcDeinterlaceMode ?: resolution?.vlcDeinterlaceMode ?: initialDeinterlaceMode
            val deinterlaceFilter = previous?.deinterlaceFilter ?: title?.vlcDeinterlaceFilter ?: resolution?.vlcDeinterlaceFilter ?: initialDeinterlaceFilter
            // Same-title output switches must not reopen at the ViewModel's original start.
            val resumeMs = previous?.status()?.positionMs?.takeIf { it > 0L } ?: startPositionMs
            val create = { VlcPlaybackController(context.applicationContext, url, resumeMs, headers,
                deinterlaceMode, deinterlaceFilter, initialScalingFilter, initialAudioVisualization, initialAudioPassthrough, imageOptions, networkCache, videoOutputMode, audioSlaveUrl, nativeHdr,
                liveStream = metadata?.isLive == true, sourceHdrStandard = metadata?.handheldHdrStandard, audioOnly = metadata?.hasVideo == false, preferOriginalAudio = metadata?.source == "youtube",
                reopeningTimeshift = previous?.url == url, sourceHdrBaseLayer = metadata?.hdrBaseLayer,
                expectedLibraryVideo = (metadata?.resumeState as? com.ambient.tv.ui.player.PlayerUiState.Ready)?.let {
                    com.ambient.tv.ui.player.libraryVideoExpected(it.mediaType, it.videoCodec)
                } == true, startupTraceNs = startupTraceNs).also {
                it.saveImageDefaults = saveDefaults
                if (previous == null) title?.vlcOverloadContinueSignature?.let(it::restoreOverloadContinue)
                else previous.overloadContinueSignature?.let(it::restoreOverloadContinue)
                if (previous == null) com.ambient.tv.ui.player.restoreSavedPlaybackAudio(it.audioSession, title, resolution)
                else it.audioSession.restoreFromSession(previous.audioSession)
                // Same playback rebuilt (output switch): keep this session's delay; otherwise the stored one.
                com.ambient.tv.ui.player.TitleVideoSettingsStore.attachAudio(it.audioSession, metadata,
                    if (previous == null) title?.audioDelayMs else previous.audioSession.titleDelayMs)
                (if (previous == null) title?.subtitleDelayMs else previous.subtitleDelayMs)?.takeIf { d -> d != 0 }?.let(it::setSubtitleDelay)
                com.ambient.tv.ui.player.AutomaticVideoProfiles.transfer(previous, it)
                restoreOutputState?.invoke(it)
            } }
            if (metadata == null) create() else
                BackgroundPlaybackSession.acquire(context, metadata, "vlc", key, create)
        }.onFailure { Timber.e(it, "VLC backend unavailable") }.getOrNull()
    }
    LaunchedEffect(controller, title, resolution) {
        controller ?: return@LaunchedEffect
        com.ambient.tv.ui.player.restoreSavedPlaybackAudio(controller.audioSession, title, resolution)
        val automatic = com.ambient.tv.ui.player.AutomaticVideoProfiles.state(controller)
        (title?.vlc ?: resolution?.vlc ?: preferences.vlcImageOptions).withGlobalSvp(preferences).let { image ->
            automatic.image.apply(controller.imageOptions, image) {
                controller.updateImageOptions(it)
                controller.imageOptions
            }
        }
        val mode = title?.vlcDeinterlaceMode ?: resolution?.vlcDeinterlaceMode
            ?: if (metadata?.isLive == true) preferences.tvheadendDeinterlaceModeKey else "off"
        val filter = title?.vlcDeinterlaceFilter ?: resolution?.vlcDeinterlaceFilter
            ?: if (metadata?.isLive == true) preferences.tvheadendDeinterlaceFilterKey else "auto"
        automatic.deinterlace.apply(controller.deinterlaceMode to controller.deinterlaceFilter, mode to filter) {
            controller.setDeinterlace(it.first, it.second)
            controller.deinterlaceMode to controller.deinterlaceFilter
        }
    }
    DisposableEffect(controller) {
        onDispose { if (metadata == null) controller?.release() }
    }
    androidx.compose.runtime.SideEffect { retainedController = controller }
    return controller
}

@Composable
fun VlcVideoSurface(
    controller: VlcPlaybackController,
    modifier: Modifier = Modifier,
    sourceAspectRatioHint: Float? = null,
) {
    val presentation by controller.videoPresentation.collectAsState()
    var sourceAspectRatio by remember(controller, sourceAspectRatioHint) { mutableStateOf(sourceAspectRatioHint) }
    var surfaceView by remember(controller) { mutableStateOf<SurfaceView?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(controller, lifecycle, sourceAspectRatioHint) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val debounce = VlcAspectDebounce()
            var generation = Long.MIN_VALUE
            while (true) {
                val signal = controller.geometrySignal.value
                if (signal.closed) break
                if (generation != signal.generation) {
                    debounce.reset()
                    generation = signal.generation
                }
                val sampledAt = android.os.SystemClock.elapsedRealtime()
                val candidate = controller.videoAspectRatio()
                val afterSample = controller.geometrySignal.value
                // A native event may arrive during the track query. A sample from a retired
                // generation must not finish the pending debounce of the replacement output.
                if (afterSample.closed) break
                if (afterSample.acceptsSampleFrom(signal)) {
                    debounce.observe(candidate, sourceAspectRatio)?.let { sourceAspectRatio = it }
                } else {
                    debounce.reset()
                }
                // During discovery or a transition keep the original sampling cadence. Events
                // wake the stable fallback promptly, but never compress the three-sample debounce.
                if (debounce.pollIntervalMs == VlcAspectDebounce.FAST_MS) {
                    delay(VlcAspectDebounce.FAST_MS)
                } else {
                    withTimeoutOrNull(debounce.pollIntervalMs) {
                        controller.geometrySignal.first { it != signal }
                    }
                    val remaining = VlcAspectDebounce.FAST_MS -
                        (android.os.SystemClock.elapsedRealtime() - sampledAt)
                    if (remaining > 0) delay(remaining)
                }
            }
        }
    }
    val currentSurfaceView by rememberUpdatedState(surfaceView)
    DisposableEffect(controller, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            val view = currentSurfaceView
            if (view != null) when (event) {
                Lifecycle.Event.ON_START -> controller.attach(view)
                Lifecycle.Event.ON_STOP -> controller.detach(view)
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            currentSurfaceView?.let(controller::detach)
        }
    }
    val hdrHeadroom = com.ambient.tv.ui.player.videoSurfaceHdrHeadroom()
    key(controller) { AndroidView(
        factory = { context ->
            VlcSurfaceHost(context).also {
                it.renderResolutionTarget = com.ambient.tv.ui.player.gpuRenderTargetMode(
                    videoImagePreferences(context).gpuRenderResolutionKey,
                    controller.rendersVideoOnGpu, controller.gpuRenderAtPanel,
                )
                it.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                // Keep Android View focus off the video surface so it never competes with the
                // Compose Box that owns onPreviewKeyEvent for the on-screen buttons.
                it.isFocusable = false
                it.isFocusableInTouchMode = false
                surfaceView = it.videoSurface
                controller.attach(it.videoSurface)
            }
        },
        onRelease = { controller.detach(it.videoSurface) },
        update = {
            it.renderResolutionTarget = com.ambient.tv.ui.player.gpuRenderTargetMode(
                videoImagePreferences(it.context).gpuRenderResolutionKey,
                controller.rendersVideoOnGpu, controller.gpuRenderAtPanel,
            )
            it.presentation = presentation
            it.sourceAspectRatio = sourceAspectRatio
            it.ambientBackdrop = com.ambient.tv.ui.player.AmbientVideoBackdrop.active
            it.videoSurface.applyUiHdrHeadroom(hdrHeadroom)
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) controller.attach(it.videoSurface)
        },
        modifier = modifier.ignoreVideoSurfaceFocus(),
    ) }
}

private class VlcSurfaceHost(context: Context) : VideoSurfaceLayout(context)

@Composable
fun rememberVlcPlaybackSnapshot(
    controller: VlcPlaybackController,
    nerdStatsEnabled: Boolean = false,
): VlcPlaybackSnapshot = rememberVlcPlaybackSnapshotState(controller, nerdStatsEnabled).value

/** Exposes the existing sampler without forcing its caller to read the entire snapshot. */
@Composable
internal fun rememberVlcPlaybackSnapshotState(
    controller: VlcPlaybackController,
    nerdStatsEnabled: Boolean = false,
): androidx.compose.runtime.State<VlcPlaybackSnapshot> {
    val snapshotState = remember(controller) { mutableStateOf(
        VlcPlaybackSnapshot(isPlaying = controller.isPlayingNow(), wantsToPlay = controller.wantsToPlay()),
    ) }
    var snapshot by snapshotState
    val appVisible by com.ambient.tv.ui.player.rememberAppVisible()
    val changingItem = com.ambient.tv.ui.player.LocalPlayerChangingItem.current
    LaunchedEffect(controller, nerdStatsEnabled, changingItem) {
        if (changingItem) return@LaunchedEffect
        var lastNerdPollMs = 0L
        val startedAtMs = android.os.SystemClock.elapsedRealtime()
        while (true) {
            val now = android.os.SystemClock.elapsedRealtime()
            // Right after a renderer switch the stream is still being parsed: look again soon.
            val warmup = vlcStreamInfoWarmup(now - startedAtMs, snapshot.runtimeStats != null)
            // Stream properties also feed codec badges and the information panel.
            val pollStreamInfo = lastNerdPollMs == 0L || now - lastNerdPollMs >= vlcStreamInfoIntervalMs(warmup)
            val pollNerdStats = nerdStatsEnabled && pollStreamInfo
            val batch = controller.counterBatch(pollNerdStats)
            val status = controller.snapshotStatus(batch)
            val applied = if (pollNerdStats) controller.appliedVideoProcessing() else null
            val svp = if (pollStreamInfo) controller.svpState() else snapshot.svpState
            val trackPresence = controller.sampleTrackPresence(snapshot.hasVideo, snapshot.hasAudio)
            snapshot = snapshot.copy(
                isPlaying = status.playing,
                wantsToPlay = controller.wantsToPlay(),
                positionMs = status.positionMs,
                durationMs = status.durationMs,
                hasVideo = trackPresence.hasVideo,
                hasAudio = trackPresence.hasAudio,
                runtimeStats = if (pollStreamInfo) controller.runtimeStats(nerdStatsEnabled, batch) else snapshot.runtimeStats,
                svpState = svp,
                svpStatus = if (pollStreamInfo) formatSvpStatus(svp) else snapshot.svpStatus,
                videoOutput = controller.videoOutputDescription,
                accelerationFallback = controller.accelerationFallback,
                processingSampled = if (pollNerdStats) true else snapshot.processingSampled,
                appliedVideoFilters = if (pollNerdStats) applied?.videoFilters else snapshot.appliedVideoFilters,
                appliedDeinterlacer = if (pollNerdStats) applied?.deinterlacer else snapshot.appliedDeinterlacer,
                appliedUpscaler = if (pollNerdStats) applied?.upscaler else snapshot.appliedUpscaler,
                appliedFrameInterpolation = if (pollNerdStats) applied?.frameInterpolation else snapshot.appliedFrameInterpolation,
            )
            if (pollStreamInfo) lastNerdPollMs = now
            delay(com.ambient.tv.ui.player.playbackPollInterval(if (warmup) VLC_WARMUP_POLL_MS else 500L, appVisible))
        }
    }
    return snapshotState
}

/** Faster stream-info polling for this long after the engine appeared, until VLC reports stats. */
internal const val VLC_STREAM_INFO_WARMUP_MS = 3_000L
internal const val VLC_WARMUP_POLL_MS = 250L

internal fun vlcStreamInfoWarmup(sinceStartMs: Long, statsKnown: Boolean): Boolean =
    sinceStartMs < VLC_STREAM_INFO_WARMUP_MS || !statsKnown && sinceStartMs < 2 * VLC_STREAM_INFO_WARMUP_MS

internal fun vlcStreamInfoIntervalMs(warmup: Boolean): Long = if (warmup) VLC_WARMUP_POLL_MS else 1_000L

/** SVP for VLC needs both the shared engine gate and a libVLC build that contains the filter. */
internal fun vlcSvpAllowed(context: Context): Boolean = com.ambient.tv.BuildConfig.VLC_SVP && svpAllowed(context)

/** Without a new synthesized frame for this long while playing, VLC reports passthrough. */
private const val VLC_SVP_STALL_MS = 4_000L
// Cold shader setup may take longer than the steady-state stall watchdog.
private const val VLC_SVP_STARTUP_MS = 12_000L

/**
 * VLC: known facts that rule SVP out (film-only limit, resolution limit, source >= target).
 * Unknown rates and sizes keep SVP; the native filter probes the rate itself.
 */
internal fun vlcSvpApplies(sourceFps: Double?, targetFps: Double?, options: com.ambient.tv.data.local.SvpOptions, width: Int?, height: Int?): Boolean {
    val o = options.normalized()
    if (!svpWithinResolution(width, height, o)) return false
    if (o.filmOnly && sourceFps != null && sourceFps > 30.5) return false
    return vlcSvpUseful(sourceFps, targetFps)
}

/** Interpolation only helps when the target rate is above the source; unknown rates keep SVP. */
internal fun vlcSvpUseful(sourceFps: Double?, targetFps: Number?): Boolean {
    val target = targetFps?.toDouble() ?: return true
    val source = sourceFps ?: return true
    return target > source * 1.01
}

/** A hung VLC stop/release must not block playback silently forever (see the gate). */
private fun armVlcRetirementDeadline(release: java.util.concurrent.CompletableFuture<Unit>) {
    val main = android.os.Handler(android.os.Looper.getMainLooper())
    armRecoverableRetirementDeadline(nativeAudioReleases, release, delay = { ms, block -> main.postDelayed({ block() }, ms) }) {
        Timber.e("VLC native teardown still running after %d ms; playback blocked until it returns or the app restarts",
            VLC_RETIREMENT_LIMIT_MS)
    }
}
