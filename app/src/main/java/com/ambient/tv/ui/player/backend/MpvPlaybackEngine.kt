package com.ambient.tv.ui.player.backend

import com.ambient.tv.ui.display.SdrToHdrUnavailableReason
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue

import com.ambient.tv.data.local.MpvImageOptions
import com.ambient.tv.data.local.withFrameTransport
import com.ambient.tv.data.local.VideoImageCatalog
import com.ambient.tv.data.local.mpvProperties
import com.ambient.tv.ui.player.mpvCheapDefaults
import com.ambient.tv.ui.player.reducedVideoEffects
import com.ambient.tv.ui.player.performanceProfile
import com.ambient.tv.ui.player.videoImagePreferences
import com.ambient.tv.ui.player.gpuRenderAtPanelResolution
import com.ambient.tv.ui.player.mpvExplicitUpscalerRequestsPanel
import android.content.Context
import android.os.SystemClock
import com.ambient.tv.ui.display.SdrToHdrRequest
import com.ambient.tv.ui.display.SdrToHdrStatus
import android.view.Surface
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.delay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import timber.log.Timber
import com.ambient.tv.ui.player.HdrStandard
import com.ambient.tv.ui.player.PlaybackHandle
import com.ambient.tv.ui.player.PlaybackStatus
import com.ambient.tv.ui.player.isPlaybackEndSeek
import com.ambient.tv.ui.player.safePlaybackEndSeekTarget
import com.ambient.tv.ui.player.VideoPresentation
import com.ambient.tv.ui.player.VideoPresentationTarget
import com.ambient.tv.util.runBestEffort
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect

import kotlinx.coroutines.android.asCoroutineDispatcher

private const val MPV_EVENT_END_FILE = 7
private const val MPV_EVENT_FILE_LOADED = 8
private const val MPV_EVENT_SHUTDOWN = 1
/** Poll timeout of the event waiter; also bounds how long release waits for it. */
private const val EVENT_PUMP_POLL_MS = 1_000L
private const val MPV_EVENT_VIDEO_RECONFIG = 17
private const val MPV_EVENT_SEEK = 20
private const val MPV_EVENT_PLAYBACK_RESTART = 21
private const val MPV_EVENT_AUDIO_RECONFIG = 18
private const val MPV_EVENT_PROPERTY_CHANGE = 22

/**
 * Properties mpv pushes on change instead of being read over JNI on every UI tick. The index is
 * the observe id. time-pos is deliberately absent: it changes every frame and is read on demand.
 */
private val OBSERVED_PROPERTIES: List<Pair<String, Int>> = listOf(
    "pause" to MpvNativeBridge.FORMAT_FLAG,
    "paused-for-cache" to MpvNativeBridge.FORMAT_FLAG,
    "seeking" to MpvNativeBridge.FORMAT_FLAG,
    "eof-reached" to MpvNativeBridge.FORMAT_FLAG,
    "duration" to MpvNativeBridge.FORMAT_DOUBLE,
    "audio-codec-name" to MpvNativeBridge.FORMAT_STRING,
    "video-codec" to MpvNativeBridge.FORMAT_STRING,
    "hwdec-current" to MpvNativeBridge.FORMAT_STRING,
    "track-list/count" to MpvNativeBridge.FORMAT_DOUBLE,
    "aid" to MpvNativeBridge.FORMAT_STRING,
    "sid" to MpvNativeBridge.FORMAT_STRING,
    "speed" to MpvNativeBridge.FORMAT_STRING,
)
private const val HDR_AUDIT_TAG = "HDR-AUDIT"
private const val ZERO_COPY_CONFIRMED = Long.MIN_VALUE

/**
 * The output path a new engine starts on. Also read by [MpvPlaybackController] before the engine
 * exists, so the panel can lay out the expected (GPU or direct) options during a renderer switch.
 */
internal fun initialMpvAccelerationPlan(
    context: Context,
    videoOutputMode: String,
    decoderMode: String,
    initialImageOptions: MpvImageOptions,
    nativeHdrPreferred: Boolean,
    hdrGpuPassthrough: Boolean,
    toneMappingRequired: Boolean,
    zeroCopyScope: String? = null,
    sourceHdr: HdrStandard? = null,
    preferDeinterlacePlanes: Boolean = false,
    knownVideoCodec: String? = null,
): MpvAccelerationPlan {
    val preferences = videoImagePreferences(context)
    // An AImageReader/driver stall can block the very first synchronous property
    // read, before checkHardwareRoute has a chance to reopen. Decide before loadfile.
    val mediaCodecImportAllowed = mpvMediaCodecGpuImportAllowed(
        com.ambient.tv.ui.player.philipsTa1AffectedGpuFirmware(
            android.os.Build.MANUFACTURER, android.os.Build.VERSION.SDK_INT,
            android.os.Build.DEVICE, android.os.Process.is64Bit(),
        ),
        knownVideoCodec, preferences.mpvZeroCopyHangFormats,
    )
    val reduced = reducedVideoEffects(context)
    val svp = svpAllowed(context)
    val effective = effectiveMpvImageOptions(initialImageOptions, reduced, svp, mpvCheapDefaults(context))
    val ahbAudit = context.packageName.endsWith(".renderaudit") &&
        (java.io.File(context.cacheDir, "ahb-field-reference.txt").isFile ||
            java.io.File(context.cacheDir, "ahb-field-half-reference.txt").isFile) && sourceHdr == null &&
        !nativeHdrPreferred && !hdrGpuPassthrough && !toneMappingRequired
    val ahbCertified = !ahbAudit && preferDeinterlacePlanes && sourceHdr == null &&
        !nativeHdrPreferred && !hdrGpuPassthrough && !toneMappingRequired &&
        MpvNativeFeatures.WOVEN_RESIDENT in MpvNativeFeatures.current &&
        MpvNativeFeatures.BWDIF_VULKAN in MpvNativeFeatures.current
    // Zero-copy on Vulkan needs AHB import, a foreign queue family, YCbCr sampling and sync fds.
    // "Automatisch" only takes it when the device reports all four; an explicit choice still tries.
    val vulkanInterop = VideoAccelerationRuntime.current(context).device.androidInteropPrerequisites
    val explicitResident = initialImageOptions.normalized().frameTransport == "resident"
    val explicitSvpResident = explicitResident || initialImageOptions.svp.hardwareResident
    return planMpvAcceleration(videoOutputMode, decoderMode, VideoAccelerationRuntime.current(context),
        // Auto uses the GPU for explicit image processing, but never starts opaque zero-copy
        // when a configured LUMA/CHROMA shader will need readable hardware-decoded frames.
        gpuProcessing = mpvUserImageProcessing(initialImageOptions, reduced, svp),
        nativeHdrPreferred = nativeHdrPreferred,
        hdrPassthrough = hdrGpuPassthrough, toneMappingRequired = toneMappingRequired,
        zeroCopy = mediaCodecImportAllowed && !preferences.mpvZeroCopyFailed &&
            !mpvZeroCopyFailures.contains(zeroCopyScope) && !mpvStartupRequiresCopyBack(effective, rgbTwins = true))
        .let { plan ->
            plan.withSvpResident(effective, MpvNativeFeatures.SVP_RESIDENT in MpvNativeFeatures.current &&
                (plan.decoder == "vulkan" || mediaCodecImportAllowed && !mpvZeroCopyFailures.contains(zeroCopyScope)) &&
                (vulkanInterop || explicitSvpResident || plan.decoder == "vulkan"),
                nativeHdrPreferred || hdrGpuPassthrough || toneMappingRequired || sourceHdr != null,
                hdrResidentAllowed = svpMpvHdrResident(sourceHdr, plan.decoder))
                .withFrameTransport(effective,
                    MpvNativeFeatures.SVP_RESIDENT in MpvNativeFeatures.current &&
                        mediaCodecImportAllowed && !preferences.mpvZeroCopyFailed && !mpvZeroCopyFailures.contains(zeroCopyScope),
                    nativeHdrPreferred || hdrGpuPassthrough || toneMappingRequired || sourceHdr != null,
                    staticHdrAllowed = svpStaticHdrResident(sourceHdr),
                    planesSupported = MpvNativeFeatures.PLANES_RESIDENT in MpvNativeFeatures.current &&
                        !videoImagePreferences(context).mpvRawPlanesFailed &&
                        // Static HDR only uses planes in "Automatisch"; its own lock keeps it on copy-back.
                        !(sourceHdr in setOf(HdrStandard.HDR10, HdrStandard.HLG) && videoImagePreferences(context).mpvHdrPlanesFailed),
                    hdr10Plus = sourceHdr == HdrStandard.HDR10_PLUS,
                    hdr10PlusSupported = MpvNativeFeatures.HDRPLUS_RESIDENT in MpvNativeFeatures.current,
                    dovi = sourceHdr == HdrStandard.DOLBY_VISION,
                    doviSupported = MpvNativeFeatures.DOVI_RESIDENT in MpvNativeFeatures.current,
                    preferDeinterlacePlanes = ahbAudit || ahbCertified,
                    nativeVulkanDecode = VideoAccelerationRuntime.current(context).mpvVulkanDecode,
                    // Failures fall back to copy-back and are remembered per title (zeroCopyScope)
                    // or for the device (mpvZeroCopyFailed); both already gate `supported`.
                    autoResident = vulkanInterop)
                .let {
                    val eligible = it.residentInterop && it.residentPlanes && !it.residentDynamicHdr
                    it.copy(ahbFieldAudit = ahbAudit && eligible, ahbFieldCertified = ahbCertified && eligible)
                }
        }
}

internal class MpvPlaybackEngine(
    private val context: Context,
    val audioSession: com.ambient.tv.ui.player.AudioSession,
    private val workerHandler: android.os.Handler,
    private val onOutputTransition: () -> Unit,
    val url: String,
    private val initialStartPositionMs: Long,
    private val headers: Map<String, String>,
    audioPassthroughEnabled: Boolean = false,
    videoOutputMode: String = "direct",
    initialImageOptions: MpvImageOptions = MpvImageOptions(),
    networkCache: Boolean = false,
    decoderMode: String = "auto",
    knownAudioCodec: String? = null,
    private val nativeHdrPreferred: Boolean = false,
    /** HDR10 → HDR10 display via gpu-next/Vulkan passthrough ([mpvHdrGpuDecision]). */
    private val hdrGpuPassthrough: Boolean = false,
    private val liveStream: Boolean = false,
    private val declaredHdr: HdrStandard? = null,
    /** [declaredHdr] comes from the stream's codec string, not its container ([mpvDeclaredColourOptions]). */
    private val declaredColourFromCodec: Boolean = false,
    private val audioOnly: Boolean = false,
    private val preferOriginalAudio: Boolean = false,
    reopeningTimeshift: Boolean = false,
    /** Live TV or a TVHeadend recording: broadcast transport streams that can be interlaced. */
    private val broadcastSource: Boolean = liveStream,
    /** Names the running native step for the stall log ([MpvOwnerStep]); never read back here. */
    private val ownerStep: MpvOwnerStep? = null,
    private val zeroCopyScope: String? = null,
    private val expectedLibraryVideo: Boolean = false,
    /** Shared with the controller so the UI thread can read it without the owner thread. */
    private val preparationState: com.ambient.tv.ui.player.PlaybackPreparationState =
        com.ambient.tv.ui.player.PlaybackPreparationState(),
    private val startupTraceNs: Long = 0L,
    private val processingGuard: com.ambient.tv.ui.player.PlaybackProcessingGuard.Session =
        com.ambient.tv.ui.player.PlaybackProcessingGuard.Session(context, "mpv"),
    knownVideoCodec: String? = null,
) : PlaybackHandle, VideoPresentationTarget, com.ambient.tv.ui.player.SubtitleDelayTarget {
    init { check(android.os.Looper.myLooper() === workerHandler.looper) }

    // Only the controller's synchronous demand-query phase shares these read-only values.
    // The engine's status, native event processing, recovery and render watchdog remain fresh.
    private val cadenceReads = MpvCadenceReadScope(
        readSource = ::readContainerFps,
        readFiltered = ::readVideoFps,
        readDisplay = ::readDisplayFps,
        readSvp = ::readSvpState,
        canShare = { !nativeCommandsBlocked() && !filterRetirementFailed && !retiringNative },
    )

    internal fun <T> sampleTelemetry(block: () -> T): T {
        check(android.os.Looper.myLooper() === workerHandler.looper)
        return cadenceReads.sample(block)
    }

    private val missingVideoProgress = com.ambient.tv.ui.player.MissingVideoProgress()
    private val startupConstructionAt = System.nanoTime()
    private var streamOpened = reopeningTimeshift
    private val networkCacheEnabled = mpvUsesNetworkCache(url, networkCache)
    private var appliedAudioGraph = ""
    private var appliedAc3Filter = false
    /** Audio events are coalesced on the native worker; only a new source format replans. */
    private var appliedAudioSource: List<String?>? = null
    private var audioReplanPending = false
    private var audioReplanIdlePolls = 0
    val bitstreamPermitted: Boolean get() = audioSession.bitstreamPermitted
    private val displayHdrStandards = com.ambient.tv.ui.player.HdrSupport.displayStandards(context)
    // Software DV cannot drive a vendor DV surface; output a deliberately tone-mapped picture.
    private val softwareDv = decoderMode == "software" && declaredHdr == HdrStandard.DOLBY_VISION
    private val declaredColourOptions = if (declaredColourFromCodec) mpvDeclaredColourOptions(declaredHdr) else ""
    private fun needsHdrToSdr(source: HdrStandard?): Boolean = source != null &&
        (if (softwareDv) !hdrGpuPassthrough else !com.ambient.tv.ui.player.nativeHdrSurfacePreferred(source, displayHdrStandards))
    private var acceleration = initialMpvAccelerationPlan(context, videoOutputMode, decoderMode, initialImageOptions,
        nativeHdrPreferred, hdrGpuPassthrough, needsHdrToSdr(declaredHdr), zeroCopyScope = zeroCopyScope, sourceHdr = declaredHdr,
        preferDeinterlacePlanes = broadcastSource, knownVideoCodec = knownVideoCodec)
    /** One copy-back reopen per engine after zero-copy failed at runtime. */
    private var zeroCopyRetried = false
    // Sticky for this native owner: a resource/submit failure is not plane-format-specific.
    private var hardAhbImportRejected = false
    private val affectedGpuFirmware = com.ambient.tv.ui.player.philipsTa1AffectedGpuFirmware(
        android.os.Build.MANUFACTURER, android.os.Build.VERSION.SDK_INT,
        android.os.Build.DEVICE, android.os.Process.is64Bit(),
    )
    /** Formats whose zero-copy route froze the player before ([AppPreferences.mpvZeroCopyHangFormats]). */
    private val zeroCopyHangFormats = videoImagePreferences(context).mpvZeroCopyHangFormats
    /** The CPU decoder took over a hardware plan and this engine reopened on hardware once. */
    private var cpuFallbackRetried = false
    /** The half-size SVP interop was configured: the GPU is too slow for SVP plus VO shaders. */
    private var svpHalfRoute = false
    /** This playback decodes H.264 (up to 1080p) in software for SVP codec vectors. */
    private var codecVectorDecode = false
    private var zeroCopyFrameCheckSinceNs = 0L
    private val zeroCopyFrameWatch = ZeroCopyFrameWatch()
    private var accelerationRetried = false
    /** Runtime verdict for the passthrough route; the UI reopens on the direct surface when set. */
    var hdrGpuFailure by mutableStateOf<MpvHdrGpuReason?>(null)
        private set
    private val hdrPassthroughMonitor = MpvHdrPassthroughMonitor()
    /**
     * PQ reaches the display through gpu-next/Vulkan or vo=gpu on an EGL BT2020_PQ surface:
     * OUTPUT hooks see PQ code values.
     */
    private val hdrPassthroughActive: Boolean get() = hdrGpuPassthrough && acceleration.gpu && hdrGpuFailure == null
    /** EGL PQ route ([MpvHdrGpuDecision.openGl]): vo=gpu renders PQ/BT.2020 explicitly. */
    private val hdrPassthroughOpenGl: Boolean get() = hdrPassthroughActive && !acceleration.vulkan
    /** The passthrough route runs (Vulkan or EGL PQ; read by the UI, [hdrPassthroughActive] is engine-internal). */
    val hdrPassthroughVulkan: Boolean get() = hdrPassthroughActive
    /** [MpvHdrPassthroughMonitor] confirmed PQ/BT.2020 on the display for this player. */
    var hdrPassthroughConfirmed by mutableStateOf(false)
        private set
    /** See [MpvHdrPassthroughMonitor.displaySwitched]. */
    var hdrDisplaySwitched by mutableStateOf<Boolean?>(null)
        private set

    /** One software reopen per engine; this does not change the user's stored decoder choice. */
    private var shieldSoftwareDecode = false
    val shieldSoftwareStatus: String? get() = if (shieldSoftwareDecode)
        context.getString(com.ambient.tv.R.string.mpv_shield_broadcast_software) else null
    private var lastPlaybackPositionMs = initialStartPositionMs
    private var fallbackTrackSelection: List<String?>? = null
    private var requestedSubtitleId: String? = null
    /** First AO init failure re-plans. A second -14 is what forces stereo PCM. */
    private var audioAoInitRetried = false
    /** Bitstream opens that never reach PLAYBACK_RESTART fall back to PCM instead of loading forever. */
    private val bitstreamStartWatch = MpvBitstreamStartWatch()
    /** Result of [probeBitstreamOpen] for [bitstreamOpenHintCodec]; null when not tested. */
    private var bitstreamOpenHint: Boolean? = null
    private var bitstreamOpenHintCodec: String? = null
    private var bitstreamSeekSinceMs = 0L
    private var bitstreamBlockedProbeAtMs = 0L
    internal var restoredOutputAudioSelection = false
        private set

    private var lastOutputRestartState: List<String?> = emptyList()
    internal fun captureOutputRestartState(): List<String?> {
        fallbackTrackSelection?.let { return it }
        val audio = observedString("aid") ?: getPropertyString("aid")
        val subtitle = requestedSubtitleId ?: observedString("sid") ?: getPropertyString("sid")
        val speed = observedString("speed") ?: getPropertyString("speed")
        val previous = lastOutputRestartState
        if (previous.size == 3 && previous[0] == audio && previous[1] == subtitle && previous[2] == speed) return previous
        return listOf(audio, subtitle, speed).also { lastOutputRestartState = it }
    }

    internal fun restoreOutputRestartState(selection: List<String?>) {
        fallbackTrackSelection = selection
        restoredOutputAudioSelection = selection.firstOrNull() != null
    }
    var accelerationFallback: String? = acceleration.fallback
        private set
    private val vulkanRequested = videoOutputMode == "vulkan" || decoderMode == "vulkan"
    // Before the startup probe finishes the plan is the provisional safe path, not a verdict.
    init { if (vulkanRequested && acceleration.fallback != null && !nativeHdrPreferred && VideoAccelerationRuntime.capabilities.value.checked) VideoAccelerationRuntime.notifyUnavailable() }
    private val gpuQualityMode get() = acceleration.gpu
    val supportsGpuFilters: Boolean get() = gpuQualityMode
    /**
     * GPU buffer at the physical HDMI mode instead of the logical window size
     * ([gpuRenderAtPanelResolution]: "Renderauflösung" Auto/Panel/UI).
     */
    val gpuRenderAtPanel: Boolean get() = gpuRenderAtPanelResolution(
        videoImagePreferences(context).gpuRenderResolutionKey, gpuQualityMode,
        performanceProfile(context).lowEndDevice && !mpvExplicitUpscalerRequestsPanel(imageOptions),
        loadedShaderKeys.isNotEmpty() || mpvUserImageProcessing(imageOptions, reducedVideoEffects(context), svpAllowed(context)),
        preferPanelInAuto = acceleration.vulkan,
        // On this 32-bit TV, even the ordinary 4K SDR passes exceeded the 25fps
        // frame budget. Preserve explicit Panel and native HDR choices.
        conservativeAuto = affectedGpuFirmware && declaredHdr == null &&
            sourceHdrStandard == null && !hdrGpuPassthrough,
    )
    /**
     * Low-end GPU with nothing heavy selected: no shaders, no chosen processing or SVP, and no
     * HDR tone mapping. A 4K source then follows its own size ([mpvLowEndAutoFollowsVideo]).
     */
    val gpuLowEndPlainOutput: Boolean get() = gpuQualityMode && performanceProfile(context).lowEndDevice &&
        loadedShaderKeys.isEmpty() && !mpvUserImageProcessing(imageOptions, reducedVideoEffects(context), svpAllowed(context)) &&
        (!isMpvHdrTransfer(lastImageTransfer) || hdrPassthroughActive)
    override val usesRendererScaling: Boolean get() = gpuQualityMode
    private val configuredVo: String get() = mpvColorAwareVo(acceleration, softwareDv)
    /** gpu-next ignores mpv's --sharpen; before the VO is up, the configured one decides. */
    private fun rendersWithGpuNext(): Boolean =
        (getPropertyString("current-vo")?.takeIf { it.isNotBlank() } ?: configuredVo).trim().lowercase() == "gpu-next"
    private val handle: Long
    // Event-driven state (declared before init, which starts the pump).
    /** Owner-thread values; the public controller publishes immutable UI snapshots. */
    private val observed: MutableMap<String, Any?> = java.util.Collections.synchronizedMap(HashMap())
    private val _stateChanges = MutableStateFlow(0L)
    /** Ticks on every pushed property change or player event; the UI waits on it instead of polling. */
    val stateChanges: kotlinx.coroutines.flow.StateFlow<Long> = _stateChanges.asStateFlow()
    /** True once the event pump runs; without a wakeup fd the periodic sampling fallback remains. */
    @Volatile var eventDriven = false
        private set
    private val pumpRunning = java.util.concurrent.atomic.AtomicBoolean(false)
    private val drainPosted = java.util.concurrent.atomic.AtomicBoolean(false)
    private val eventHandler = workerHandler
    private var eventPump: Thread? = null
    private var packedEventPollAvailable = true
    private var nativeShaderListAvailable = true
    private val geometryReader = MpvGeometryReader(::readNativeMpvGeometry, { name -> getPropertyDouble(name, 0.0) })
    private val renderSampleReader = MpvRenderSampleReader(::readNativeRenderSample, ::getPropertyDouble, ::getPropertyString)
    private val textSampleReader = MpvTextSampleReader(::readNativeTextSample, ::getPropertyString)
    private val trackReader = MpvTrackReader(::readNativeTrackSelection, ::readNativeTrackEntry, ::getPropertyString, ::getPropertyDouble)
    private val sdrToHdrProperties: MpvHdrProperties = object : MpvHdrProperties {
        override fun outputDataSpace(): Int = attachedSurface?.takeIf { it.isValid }?.let {
            if (VulkanNativeProbe.available) runCatching { VulkanNativeProbe.dataSpace(it) }.getOrDefault(0) else 0
        } ?: 0
        override fun get(name: String): String? = getPropertyString(name)
        override fun set(name: String, value: String): Boolean = trySetProperty(name, value)
    }
    private val sdrToHdr = MpvSdrToHdrController(sdrToHdrProperties)
    private var conversionSampleStarted = 0L
    private var renderMeasurementGeneration = 0L
    private val conversionCounterContinuity = MpvDropCounterContinuity()

    /** All sampling runs on the MPV owner. Reset even for transitions between timer ticks. */
    private fun invalidateRenderMeasurements() {
        renderMeasurementGeneration++
        conversionSampleStarted = 0L
        conversionCounterContinuity.reset()
        resetResidentVideoWatch()
        zeroCopyFrameWatch.breakEvidence()
    }

    private fun resetUnconfirmedZeroCopyWatch() {
        if (zeroCopyFrameCheckSinceNs == ZERO_COPY_CONFIRMED) return
        zeroCopyFrameCheckSinceNs = 0L
        zeroCopyFrameWatch.reset()
    }

    private fun noteOutputTransition() {
        invalidateRenderMeasurements()
        onOutputTransition()
    }
    private val sdrToHdrDisplayWatch = SdrToHdrDisplayWatch()
    private var conversionSampleDrops = 0L
    private var conversionOutputUnsafe = false
    private var attached = false
    private var attachedSurface: Surface? = null
    private var sdrSurfaceOriginal: Int? = null
    private var sdrSurfaceFailed = false
    private var hdr10SwapchainSupported: Boolean? = null
    private var detachedVideoSelection: String? = null
    private var startupOpenedAt = 0L
    private var startupRestartAt = 0L
    /**
     * Set by every loadfile, cleared by mpv's PLAYBACK_RESTART (first decoded frames ready) or a
     * terminal end. mpv is already unpaused while it opens the file, so `pause=no` alone made
     * the player report "playing" and hid the buffering spinner over a black surface; a YouTube
     * live HLS master (all variants probed) made that black phase several seconds long.
     */
    @Volatile private var awaitingPlaybackStart = false
    private var loaded = false
    private val deferredSeek = MpvDeferredSeek(initialStartPositionMs.takeIf { !liveStream && it > 0 })
    private val dvResumeWorkaround get() = !liveStream && !gpuQualityMode &&
        com.ambient.tv.ui.player.needsDolbyVisionResumePriming(android.os.Build.MANUFACTURER,
            android.os.Build.VERSION.SDK_INT, declaredHdr, 1L)
    private var dvPrimeTarget: Long? = null
    private var dvPrimeSeeking = false
    private var dvPrimeMute: String? = null
    private var dvPrimeTask: Runnable? = null
    private var dvSurfaceRestart = false
    private fun finishDvPrime(restorePlayIntent: Boolean = true) {
        dvPrimeTask?.let(workerHandler::removeCallbacks)
        dvPrimeTask = null
        dvPrimeTarget = null
        dvPrimeSeeking = false
        if (!released) {
            dvPrimeMute?.let { setProperty("mute", it) }
            if (restorePlayIntent) setProperty("pause", if (nativePlayWanted) "no" else "yes")
        }
        dvPrimeMute = null
    }

    private fun beginDvPrime(target: Long) {
        finishDvPrime()
        dvPrimeTarget = target
        dvPrimeMute = getPropertyString("mute") ?: "no"
        setProperty("mute", "yes")
        val started = android.os.SystemClock.elapsedRealtime()
        val deadline = started + 10_000L
        val task = object : Runnable {
            override fun run() {
                if (released || dvPrimeTarget == null) return
                val position = getPropertyDouble("time-pos", 0.0) * 1000.0
                val seeking = getPropertyString("seeking") == "yes"
                if (!dvPrimeSeeking && fileReady && position >= 250 &&
                    getPropertyString("video-out-params/pixelformat") != null) {
                    dvPrimeSeeking = true
                    command("seek", (dvPrimeTarget!! / 1000.0).toString(), "absolute+exact")
                    Timber.i("DV MPV first frame primed; seek target=%d", dvPrimeTarget)
                } else if (dvPrimeSeeking && !seeking && kotlin.math.abs(position - dvPrimeTarget!!) < 1000) {
                    lastPlaybackPositionMs = dvPrimeTarget!!
                    finishDvPrime()
                    return
                }
                if (android.os.SystemClock.elapsedRealtime() >= deadline) {
                    errorMessage = context.getString(com.ambient.tv.R.string.player_seek_failed)
                    finishDvPrime()
                    setProperty("pause", "yes")
                    return
                }
                workerHandler.postDelayed(this, 50L)
            }
        }
        dvPrimeTask = task
        workerHandler.postDelayed(task, 50L)
    }
    private var fileReady = false
    /** Vulkan output is confirmed once per loaded file, not on every status tick. */
    private var vulkanOutputReported = false
    private var explicitDeinterlaceFilter: String? = null
    private var deinterlaceRequested = false
    private var deinterlaceGpu = false
    private var deinterlaceGpuRejected = false
    private var pendingCpuDeinterlaceRestore = false
    private var residentVideoExpected = false
    private val residentVideoWatch = MpvResidentVideoWatch()
    private fun resetResidentVideoWatch() = residentVideoWatch.reset()
    /** Live field-rate input (50/59.94 fps reported): the deinterlacer runs single-rate. */
    private var deinterlaceSingleRate = false
    /** Method actually in the chain, after reduced-effects mapping. */
    private var appliedDeinterlaceKey = "auto"
    private var deinterlaceSingleRateAttempt: Boolean? = null
    private var deinterlaceAutomatic = false
    private var deinterlaceUpdateJob: Job? = null
    /** Applied mode/filter. The player panel mirrors these after an automatic backoff. */
    var deinterlaceModeKey by mutableStateOf("off")
        private set
    var deinterlaceFilterKey by mutableStateOf("auto")
        private set

    override var subtitleDelayMs by mutableStateOf(0)
        private set

    /** mpv keeps `sub-delay` across the file reloads this controller does (fallbacks, AO retry). */
    override fun setSubtitleDelay(delayMs: Int) {
        val clamped = delayMs.coerceIn(-com.ambient.tv.ui.player.SubtitleDelayTarget.LIMIT_MS, com.ambient.tv.ui.player.SubtitleDelayTarget.LIMIT_MS)
        if (released) return
        if (trySetProperty("sub-delay", (clamped / 1000.0).toString())) subtitleDelayMs = clamped
    }

    /** One frame forward or back; mpv pauses on its own. Backwards decodes from the previous keyframe. */
    fun stepFrame(forward: Boolean) {
        if (!released) optionalCommand(if (forward) "frame-step" else "frame-back-step")
    }

    /** Deinterlacing remembered for this title; applied by the player content's first setDeinterlace. */
    internal fun presetDeinterlace(mode: String, filter: String) {
        deinterlaceModeKey = mode
        deinterlaceFilterKey = filter
    }
    /** Bumped only when overload replaces the running deinterlacer. Zero is the initial selection. */
    var deinterlaceBackoffGeneration by mutableStateOf(0)
        private set
    /** Yadif is the step after NNEDI. A later overload may turn that step off. User changes clear it. */
    private var deinterlaceSteppedFromNnedi = false
    var deinterlaceFailed by mutableStateOf(false)
        private set
    private var released = false
    private var desiredPlayWhenReady = true
    /**
     * A failed passthrough holds the frame natively but keeps the play intent: the direct reopen
     * takes it over through [wantsToPlay] ([mpvHdrFailureHold]). It holds only while a surface
     * shows it; detached (background) audio plays on ([mpvHdrNativePlayAllowed]).
     */
    private val nativePlayWanted: Boolean get() = hdrSceneHold.allowsPlayback(mpvHdrNativePlayAllowed(desiredPlayWhenReady, hdrGpuFailure, attached))
    private var activeShaderPresetKey: String? = null
    private var loadedShaderKeys = emptyList<String>()
    private var loadedShaderTransferKey: String? = null
    private val imageShaderCache by lazy {
        MpvImageShaderCache(File(context.noBackupFilesDir, "mpv-shaders"), immutableResources = true) { resourceId, resourceName ->
            val resolvedResourceId = resourceId ?: resourceName
                ?.let { name -> context.resources.getIdentifier(name, "raw", context.packageName) }
                ?.takeIf { it != 0 }
                ?: error("Bundled shader resource is missing: $resourceName")
            context.resources.openRawResource(resolvedResourceId).bufferedReader().use { it.readText() }
        }
    }
    private val activeCpuImageFilters = linkedMapOf<String, String>()
    private var lastImageTransfer: String? = null
    private val lastSvpSignature = MpvSvpRefreshSignature()
    /** Diagnostics: how long SVP takes after each start/seek and what it costs (see [SvpRestartMarks]). */
    private val svpRestartMarks = SvpRestartMarks()
    private var svpRestartLogJob: Job? = null
    private var svpOverloaded = false
    /**
     * The own analysis profile ([SvpOptions.isCustom]) overloaded SVP in this playback: the
     * preset's analysis runs instead ([svpProbeOptions]); the saved choice stays. Set once per
     * playback before SVP is given up (see [trySvpAutoLight]); an explicit edit clears it.
     */
    private var svpAutoLight = false
    private var svpAutoLightAtMs = 0L
    /** The SVP filter decision was applied for the loaded file (see [mpvSvpInterpolationIntended]). */
    private var svpFilterDecided = false
    /** Last adapter reason read from plex-svp metadata; null while interpolating. */
    @Volatile private var svpRuntimeReason: SvpInactiveReason? = null
    /** What the SVP adapter actually reports, for the OSD status and its log line only. */
    @Volatile private var svpStatusReason: SvpInactiveReason? = null
    /** Diagnostics only: the last SVP runtime state written to the log (see [logSvpRuntime]). */
    private var svpLoggedState: String? = null
    private var svpLogRetryAtMs = 0L
    /** Quality stays on the light preset until that probe survives a short sample. */
    private var svpQualityCleared = false
    /** Probe failed: keep light for the session and do not promote or re-prompt. */
    private var svpQualityProbeFailed = false
    /** True only while plex-svp is requested and still in the vf chain. */
    private var svpCopyBackSession = false
    private var lastImageUpscaling = true
    /** Geometry changes even when both sizes are above the same scaler //!WHEN threshold. */
    private val lastImageGeometry = MpvGeometryRefreshState()
    /** Separate from [lastImageUpscaling]: NNEDI/RAVU need ~1.41×, not 1.01×. */
    private var lastLumaShaderEligible = true
    /**
     * An image update was dropped because the source or output changed while its shaders were
     * prepared. Its gates (above) were already recorded, so [refreshImageSource] would not notice
     * a change below the thresholds; this makes it apply the current options once more.
     */
    private var imageApplyStale = false
    /**
     * A new file/VO/Surface or late GPU API probe can invalidate the native shader pipeline even
     * when the saved shader keys have not changed. Reinstall exactly once on the owner thread.
     */
    private var nativeShaderRefreshRequired = false
    private var lastShaderRouteVo: String? = null
    private var lastShaderRouteApi: String? = null
    /** Avoid a tight retry/recompile loop for permanently unsupported shader sources. */
    private var shaderRetryAfterMs = 0L
    private var shaderReloadFailures = 0
    /** mpv's own linear-downscaling value, restored when SSimDownscaler is not running. */
    private var linearDownscalingDefault: String? = null
    private var surfaceWidth = 0
    private var surfaceHeight = 0
    /** SurfaceHolder dimensions, not a display-mode estimate or the decoded source size. */
    val renderSurfaceSize: Pair<Int, Int>?
        get() = if (attached && surfaceWidth > 0 && surfaceHeight > 0) surfaceWidth to surfaceHeight else null
    internal var renderCheckSignature: String? = null
        private set
    private var renderCheckJob: Job? = null
    private val imageScope = CoroutineScope(SupervisorJob() + workerHandler.asCoroutineDispatcher("mpv-control"))
    private var imageUpdateJob: Job? = null
    private val hdrSceneHold = HdrScenePlaybackHold()
    override fun preparation(): com.ambient.tv.ui.player.PlaybackPreparation? = preparationState.current

    /** Owner thread. The viewer chose to watch now: retire the analysis, keep playing. */
    override fun skipPreparation(): Boolean {
        if (released || !hdrSceneHold.active || hdrSceneJob?.isCompleted != false) return false
        desiredPlayWhenReady = true
        preparationState.clear()
        // Before adoption the visible filter has no scene pass, so nothing else retires.
        cancelHdrScenePassAndRetireFilter()
        return true
    }
    private var retiringNative = false
    internal fun analysisScopeCompletion(): Job = checkNotNull(imageScope.coroutineContext[Job])
    private fun nativeCommandsBlocked(): Boolean = released || (!retiringNative && nativeAudioReleases.hasUncertainOwnership())
    private fun reportUncertainNativeOutput() {
        errorMessage = context.getString(com.ambient.tv.R.string.audio_output_release_failed)
    }
    private var hdrSceneJob: Job? = null
    private var filterRetirementFailed = false
    private var pendingHdrSeekPositionMs: Long? = null
    private val hdrTransitions = HdrTransitionBarrier(
        dispatch = { work -> workerHandler.post { work() } },
        canRun = { !nativeCommandsBlocked() && !filterRetirementFailed && !retiringNative },
        onIdle = { if (!ended) setProperty("pause", if (nativePlayWanted) "no" else "yes") },
    )
    private fun deferHdrTransition(key: String, action: () -> Unit): Boolean {
        if (hdrSceneSession == null && hdrSceneJob?.isCompleted == false) cancelHdrScenePass()
        return hdrTransitions.defer(key,action)
    }
    internal fun deferSurfaceAttach(action: () -> Unit): Boolean = deferHdrTransition("surface-attach",action)
    private fun failFilterRetirement() {
        // Keep the native filter map intact. Block new media/seek/play until
        // this owner is destroyed by the ordinary renderer error/stop path.
        trySetProperty("pause","yes")
        filterRetirementFailed = true
        reportUncertainNativeOutput()
    }
    private fun clearNativeVideoFilters(): Boolean {
        if (!optionalCommand("vf","clr","")) {
            failFilterRetirement()
            return false
        }
        activeCpuImageFilters.clear()
        explicitDeinterlaceFilter = null
        return true
    }
    private fun reclaimRetiredHdrSources() {
        if (filterRetirementFailed || activeCpuImageFilters["plex-svp"]?.contains(":hdr-pass=") == true) return
        // FILE_LOADED is evidence that the old demux was replaced; compare
        // the actual MPV path as well, not merely a queued loadfile command.
        val current = getPropertyString("path")?.takeIf { it.isNotBlank() } ?: return
        val safe = retiredHdrScenes.filter {
            val path = it.analysisPath()
            current != path && current != "file://$path"
        }
        safe.forEach { scene ->
            if (!reclaimingHdrScenes.add(scene)) return@forEach
            // Do not remove the scene from the release list until cleanup
            // actually ran. Cancellation before dispatch must not orphan it.
            imageScope.launchHdrAnalysis {
                try {
                    withContext(Dispatchers.IO) { scene.cleanupAndAwait() }
                    retiredHdrScenes.remove(scene)
                } finally { reclaimingHdrScenes.remove(scene) }
            }
        }
    }
    private var hdrSceneSession: HdrSceneSession? = null
    private val retiredHdrScenes = mutableListOf<HdrSceneSession>()
    private val reclaimingHdrScenes = mutableSetOf<HdrSceneSession>()
    private var hdrSceneAttempted = false
    private var hdrSceneBaseFilter: String? = null
    var imageOptions by mutableStateOf(initialImageOptions.normalized())
        private set
    /**
     * Only an SVP that runs (or can still run for this file) keeps display-mode matching off, and
     * mpv's own smoothing with the "display rate" target: it blends to the display's rate.
     */
    override val usesFrameInterpolation: Boolean
        get() = gpuQualityMode && (mpvSmoothingKeepsDisplayRate(smoothingOptions, liveStream, audioOnly) || svpInterpolationIntended)
    /** SVP part of [usesFrameInterpolation] alone (the video-sync decision must not see mpv's smoothing). */
    private val svpInterpolationIntended: Boolean
        get() = gpuQualityMode && mpvSvpInterpolationIntended(
            modeOn = effectiveMpvImageOptions(imageOptions, reducedVideoEffects(context), svpAllowed(context), mpvCheapDefaults(context)).svpMode != "off",
            overloaded = svpOverloaded,
            hdr = hdrImageTransfer && !hdrResidentAllowed(imageOptions),
            decided = fileReady && svpFilterDecided,
            inChain = "plex-svp" in activeCpuImageFilters,
            runtimeReason = svpRuntimeReason,
            waitingForDisplayRate = svpWaitingForDisplayRate,
        )
    /**
     * SVP target "to the source": the display matcher picks a clean multiple of the source rate.
     * Only while SVP is meant to interpolate this file, so a source SVP rejects (resolution, film
     * only, HDR, overload) keeps the normal rate matching instead of a cadence it would not fill.
     */
    override val interpolationFollowsSource: Boolean
        get() = svpInterpolationIntended && imageOptions.normalized().svp.rateDivisor == 5 && !liveStream && !audioOnly
    /** The smoothing target "max60" keeps the display at most at 60 Hz (not while SVP interpolates). */
    override val displayRateCap: Float?
        get() = if (gpuQualityMode && !svpInterpolationIntended)
            mpvSmoothingDisplayRateCap(smoothingOptions, liveStream, audioOnly) else null
    /** mpv smoothing's "twice the source rate" target asks the display for 2× the content rate. */
    override val displayRateMultiplier: Float
        get() = if (gpuQualityMode && !usesFrameInterpolation &&
            mpvSmoothingDisplayRateMultiplier(smoothingOptions, liveStream, audioOnly) == 2f) 2f else 1f
    var saveImageDefaults by mutableStateOf(false)
    var imageOptionWarnings by mutableStateOf<List<String>>(emptyList())
        private set
    var sdrImageProcessing by mutableStateOf(false)
        private set
    /** True only after mpv reports an HDR transfer. Saved picture options are left unchanged. */
    var hdrImageTransfer by mutableStateOf(false)
        private set
    var sourceHdrStandard by mutableStateOf<HdrStandard?>(null)
        private set
    /**
     * Dolby Vision profile of the loaded file's video track, read once per file on every route
     * (null until the track list is known, 0 = no Dolby Vision).
     */
    private var dolbyVisionProfile: Int? = null
    /** The loaded file carries Dolby Vision ([dolbyVisionProfile] > 0), whatever route plays it. */
    var dolbyVisionDetected by mutableStateOf(false)
        private set
    /** mpv reported an SDR transfer for the loaded file (live TV: an earlier HDR reading is stale). */
    var sourceSdrConfirmed by mutableStateOf(false)
        private set
    /** Set once when loaded shaders/filters drop frames; the player pauses and asks to adjust them. */
    var overloadDropPercent: Double? = null
        private set
    var renderOverloaded by mutableStateOf(false)
        private set
    /**
     * "Keep watching anyway" holds for exactly these settings: the render-check signature that
     * overloaded. Any filter change produces a new signature and checking resumes.
     * Also restored from [com.ambient.tv.ui.player.TitleVideoSettingsStore] for this title.
     */
    private var overloadSuspendedSignature: String? = null
    /** Signature currently accepted for this title; captured into title settings on stop. */
    val overloadContinueSignature: String? get() = overloadSuspendedSignature
    /** The automatic step down (deinterlace, upscaler, SVP) offered by the dialog, not applied unasked. */
    private var pendingOverloadReduce: (() -> Unit)? = null
    val canReduceAfterOverload: Boolean get() = pendingOverloadReduce != null

    /** "Settings": the user adjusts manually; the next change re-arms the check. */
    fun dismissRenderOverload() { renderOverloaded = false; pendingOverloadReduce = null }

    /** Restore a previously accepted "keep watching anyway" for this title's filter set. */
    fun restoreOverloadContinue(signature: String?) {
        overloadSuspendedSignature = signature?.takeIf { it.isNotBlank() }
    }

    fun continueDespiteOverload() {
        overloadSuspendedSignature = renderCheckSignature
        renderCheckJob?.cancel()
        renderCheckJob = null
        dismissRenderOverload()
        play()
    }

    fun reduceAfterOverload() {
        val reduce = pendingOverloadReduce
        dismissRenderOverload()
        reduce?.invoke()
        play()
    }

    private fun raiseRenderOverload(dropPercent: Double?, reduce: (() -> Unit)?) {
        overloadDropPercent = dropPercent
        if (renderCheckSignature != null && renderCheckSignature == overloadSuspendedSignature) return
        pause()
        pendingOverloadReduce = reduce
        renderOverloaded = true
    }
    fun loadedImageShaders(): List<String> = loadedShaderKeys


    var errorMessage by mutableStateOf<String?>(null)
        private set
    var ended by mutableStateOf(false)
        private set
    private var awaitingEofReset = false
    private val mutableVideoPresentation = MutableStateFlow(VideoPresentation())
    val videoPresentation = mutableVideoPresentation.asStateFlow()

    init {
        check(MpvBackendAvailability.nativeRuntimeAvailable) { "MPV native runtime is not bundled for this device" }
        // Diagnostics only: lets MPV's messages reach the in-app log (no playback option).
        MpvNativeLogRelay.beforeCreate()
        handle = MpvNativeBridge.nativeCreate()
        check(handle != 0L) { "mpv_create() failed" }
        try {
        // Android MediaCodec textures use samplerExternalOES. NVIDIA also exposes desktop
        // OpenGL, whose shader overloads cannot sample these textures. Keep Android on GLES,
        // including a later Vulkan-to-OpenGL recovery.
        setOption("opengl-es", "yes")
        // libmpv starts with config=no, so it cannot discover a default persistent GPU cache.
        // Reuse the same compiled programs across playback/VO restarts on OpenGL and Vulkan.
        // Keep this optional: a missing/unwritable Android cache must not block initialization.
        runCatching { mpvGpuShaderCacheDirectory(context.cacheDir) }.getOrNull()?.let {
            setOption("gpu-shader-cache-dir", it.absolutePath)
        }
        // Configure the Android VO up front but defer loadfile until a Surface exists. Starting
        // NVIDIA MediaCodec against vo=null leaves it permanently without a native window.
        // SurfaceView allows MediaCodec to feed the Android video plane directly. This preserves
        // HDR signalling and avoids the GPU/TextureView copy path that produced audio-only output
        // on SHIELD. Geometry is handled by the shared native surface host.
        if (acceleration.vulkan) {
            setOption("vo", acceleration.vo)
            setOption("gpu-api", "vulkan")
            setOption("gpu-context", "androidvk")
            setOption("vulkan-device", VideoAccelerationRuntime.capabilities.value.device.device)
            if ((acceleration.svpResident || acceleration.residentInterop) && acceleration.decoder == "mediacodec") {
                setOption("gpu-hwdec-interop", when {
                    acceleration.residentDovi -> "mediacodec-dovi-vulkan"
                    acceleration.residentHdr10Plus -> "mediacodec-hdr10plus-vulkan"
                    acceleration.residentPlanes -> "mediacodec-planes-vulkan"
                    mpvSvpHalfResident(acceleration.svpResident,
                        VideoAccelerationRuntime.capabilities.value.device.device,
                        MpvNativeFeatures.SVP_HALF_RESIDENT in MpvNativeFeatures.current,
                        initialImageOptions.normalized().svp.processingScale) -> {
                        svpHalfRoute = true
                        "mediacodec-svp-half-vulkan"
                    }
                    else -> "mediacodec-svp-vulkan"
                })
            }
            setOption("hwdec", acceleration.hwdec)
            // Smoothing starts later: room for its mixing window in the Vulkan decoder's pool.
            mpvSmoothingExtraFrames(acceleration.hwdec, acceleration.vo == "gpu-next",
                initialImageOptions.let { if (it.svpMode != "off" && videoImagePreferences(context).svpAvailable) it.copy(smoothing = false) else it })?.let {
                setOption("hwdec-extra-frames", it.toString())
                Timber.i("MPV hwdec-extra-frames=%d for picture smoothing on the Vulkan decoder", it)
            }
            if (mpvFragmentFbos(videoImagePreferences(context).mpvFragmentFbos,
                    VideoAccelerationRuntime.capabilities.value.device.device)) {
                setOption("libplacebo-opts", MPV_FRAGMENT_FBOS_OPTION)
                Timber.i("MPV fragment-only intermediate images requested (Mali AFBC)")
            }
            // Passthrough: the swapchain carries the source's PQ/BT.2020 instead of tone-mapping to SDR.
            if (hdrGpuPassthrough) MPV_HDR_PASSTHROUGH_OPTIONS.forEach { (name, value) -> setOption(name, value) }
        } else if (gpuQualityMode) {
            // GPU quality path: MediaCodec still decodes in hardware, but frames pass through
            // mpv's Android OpenGL renderer. This is required for scale/cscale/dscale, deband
            // and GLSL user shaders such as NNEDI3. It is intentionally opt-in because the
            // direct MediaCodec surface path is more reliable for HDR/Dolby Vision on SHIELD.
            // Legacy vo=gpu restores the original pre-RPU colour system. Never use it
            // for software Dolby Vision, even after a Vulkan failure.
            setOption("vo", configuredVo)
            if (softwareDv) setOption("gpu-api", "opengl")
            setOption("gpu-context", "android")
            setOption("hwdec", acceleration.hwdec)
            // EGL PQ passthrough (no Vulkan HDR10): PQ/BT.2020 into a 10-bit BT2020_PQ window surface.
            if (hdrGpuPassthrough) MPV_HDR_OPENGL_OPTIONS.forEach { (name, value) -> setOption(name, value) }
        } else {
            setOption("vo", "mediacodec_embed")
            setOption("hwdec", acceleration.hwdec)
        }
        // Only a direct display surface may engage native Dolby Vision, decided per display like
        // Kodi; GPU outputs leave SD MPEG-2/MPEG-4 to software instead ([mpvLavcDecoderOptions]).
        val decoderOptions = mpvLavcDecoderOptions(directSurface = !acceleration.vulkan && !gpuQualityMode,
            display = displayHdrStandards, softwareDecoder = acceleration.decoder == "software")
        if (declaredColourOptions.isNotEmpty()) Timber.i("%s MPV declared colour %s", HDR_AUDIT_TAG, declaredColourOptions)
        // SVP codec vectors: software H.264 (up to 1080p) exports its motion vectors.
        val codecVectorOptions = if (gpuQualityMode) mpvCodecVectorDecoderOptions(initialImageOptions.svpMode,
            initialImageOptions.svp, MpvNativeFeatures.SVP_CODEC_VECTORS in MpvNativeFeatures.current,
            acceleration.svpResident, MpvNativeFeatures.SVP_GPU_MOTION in MpvNativeFeatures.current) else ""
        codecVectorDecode = codecVectorOptions.isNotEmpty()
        if (codecVectorDecode) Timber.i("MPV SVP codec vectors: %s", codecVectorOptions)
        listOf(decoderOptions, declaredColourOptions.takeUnless { acceleration.decoder == "software" }.orEmpty(), codecVectorOptions, when {
            acceleration.ahbFieldAudit -> {
                val half = java.io.File(context.cacheDir, "ahb-field-half-reference.txt")
                if (context.packageName.endsWith(".renderaudit") && half.isFile)
                    "dolbyvision=0,ambient_woven_fields=2,ambient_field_reference=" + half.absolutePath
                else "dolbyvision=0,ambient_field_reference=" +
                    java.io.File(context.cacheDir, "ahb-field-reference.txt").absolutePath
            }
            acceleration.ahbFieldCertified -> "dolbyvision=0,ambient_woven_fields=1"
            acceleration.residentDovi -> "dolbyvision=0,ambient_raw_dovi=1"
            acceleration.residentHdr10Plus -> "dolbyvision=0,ambient_raw_hdrplus=1"
            else -> ""
        })
            .filter { it.isNotBlank() }.joinToString(",").takeIf { it.isNotEmpty() }?.let { setOption("vd-lavc-o", it) }
        if (softwareDv && gpuQualityMode) {
            // Disable optional HDR detail recovery, not RPU processing or tone mapping.
            // Host RPU comparisons exposed non-deterministic contrast reconstruction.
            setOption("hdr-contrast-recovery", "0")
        }
        if (gpuQualityMode && needsHdrToSdr(declaredHdr)) {
            // Describe the actual SDR output; never send PQ/BT.2020 code values to it.
            setOption("target-prim", "bt.709")
            setOption("target-trc", sdrCurveTransfer().also { appliedSdrCurve = it })
            setOption("target-peak", "100")
        }
        setOption("hwdec-codecs", MPV_MEDIACODEC_FORMATS.joinToString(","))
        // The CPU decoder is the last resort: a few damaged packets must not leave hardware decoding.
        if (MpvNativeBridge.nativeSetOptionString(handle, "hwdec-software-fallback", MPV_HWDEC_SOFTWARE_FALLBACK_FRAMES) < 0)
            setOption("vd-lavc-software-fallback", MPV_HWDEC_SOFTWARE_FALLBACK_FRAMES)
        setOption("force-window", "no")
        setOption("idle", "yes")
        setOption("keep-open", "yes")
        if (initialImageOptions.normalized().let { it.svpMode != "off" && it.svp.seamless in 2..3 } &&
            MpvNativeFeatures.SVP_SEAMLESS in MpvNativeFeatures.current && svpAllowed(context)) {
            // Seamless with reserve and warm-up: decoding gets its own thread so it runs beside SVP.
            setOption("vd-queue-enable", "yes")
            setOption("vd-queue-max-samples", "6")
        }
        // VideoSurfaceLayout owns fit/crop/stretch. Do not letterbox again inside that surface.
        setOption("keepaspect", "no")
        setOption("audio-display", "no")
        setOption("input-default-bindings", "no")
        setOption("input-vo-keyboard", "no")
        setOption("network-timeout", "15")
        if (mpvNeedsReconnect(url)) setOption("stream-lavf-o", MPV_NETWORK_RECONNECT)
        MpvTlsTrust.caFile(context)?.let { setOption("tls-ca-file", it.absolutePath) }
        // Plex LAN range requests can stall in mpv's extra file cache on SHIELD. YouTube
        // googlevideo seeks and remote servers need that cache, otherwise every jump or
        // throughput dip waits on a cold HTTP range.
        if (networkCacheEnabled) {
            setOption("cache", "yes")
            val cache = com.ambient.tv.ui.player.mpvNetworkCache(videoImagePreferences(context).networkBufferKey,
                com.ambient.tv.ui.player.lowRamDevice(context))
            setOption("demuxer-max-bytes", cache.maxBytes)
            setOption("demuxer-readahead-secs", cache.readaheadSecs.toString())
            com.ambient.tv.ui.player.mpvTimeshiftCacheOptions(com.ambient.tv.livetv.isLiveTimeshiftUrl(url))
                .forEach { (name, value) -> setOption(name, value) }
        } else {
            setOption("cache", "no")
        }
        if (!preferOriginalAudio) setOption("alang", com.ambient.tv.data.local.LanguagePreferences.playbackLanguageTags(
            videoImagePreferences(context).playbackAudioLanguage).joinToString(","))
        setOption("slang", com.ambient.tv.data.local.LanguagePreferences.playbackLanguageTags(
            videoImagePreferences(context).playbackSubtitleLanguage).joinToString(","))
        setOption("sub-auto", "fuzzy")
        // Text subtitle look from Settings › Subtitles; ASS/SSA keep their own styles.
        videoImagePreferences(context).subtitleAppearance.mpvProperties().forEach { (name, value) -> setOption(name, value) }
        setOption("audio-client-name", com.ambient.tv.branding.AppBrand.name)
        // File options must be configured before mpv_initialize(). Setting `start` afterwards can
        // leave mediacodec_embed on SHIELD displaying the requested frame with a stalled clock.
        if (!liveStream && initialStartPositionMs > 0L) {
            setOption("start", if (dvResumeWorkaround) "0" else (initialStartPositionMs / 1000.0).toString())
        }
        // AAudio/OpenSL ES are PCM paths. Select the encoded-capable Android AO when
        // passthrough is requested; a codec whitelist alone does not choose that output.
        setOption("ao", "audiotrack")
        knownAudioCodec?.trim()?.takeIf { it.isNotEmpty() }?.let { audioSession.sourceCodec = it }
        audioSession.refreshRoute(context)
        // The logged failed IEC test was performed before consulting remembered
        // route failures. Do not retry an already rejected audio output at startup.
        avoidRememberedBitstreamFailure()
        setOption("audio-spdif", audioSession.outputPlan().spdifCodecs.joinToString(","))
        probeBitstreamOpen()
        Timber.i("%s MPV init vo=%s hwdec=%s gpuFilters=%s passthrough=%s", HDR_AUDIT_TAG, configuredVo, acceleration.hwdec, gpuQualityMode, bitstreamPermitted)
        // A saved choice the device cannot run was replaced when the plan was made.
        when (acceleration.fallback) {
            "decode_unavailable" -> com.ambient.tv.notifications.PlaybackFallbackNotices.post(com.ambient.tv.notifications.PlaybackFallback.VIDEO_VULKAN_DECODE,
                com.ambient.tv.notifications.PlaybackFallbackNotices.DEVICE)
            "output_unavailable" -> VideoAccelerationRuntime.notifyUnavailable()
        }
        if (headers.isNotEmpty()) {
            val fields = headers.entries
                .filter { it.key.isNotBlank() && it.value.isNotBlank() }
                // A string list: an unescaped comma (e.g. "(KHTML, like Gecko)" in a user agent)
                // would split one header into two broken ones.
                .joinToString(",") { "${it.key}: ${it.value}".replace(",", "\\,") }
            if (fields.isNotBlank()) setOption("http-header-fields", fields)
        }
        ownerStep?.mark("initialize:mpv_initialize")
        val init = MpvNativeBridge.nativeInitialize(handle)
        check(init >= 0) { "mpv_initialize() failed: $init" }
        com.ambient.tv.ui.player.logPlaybackStartup("youtube-mpv", "native_initialized", startupTraceNs,
            "stage_ms=${(System.nanoTime() - startupConstructionAt) / 1_000_000}")
        if (audioOnly) {
            // Music must open even when no video plane is composed (background/visualizer).
            setProperty("vid", "no")
            setProperty("vo", "null")
            setProperty("force-window", "no")
            command("loadfile", playbackUrlForOpen(), "replace")
            awaitingPlaybackStart = true
            svpRestartMarks.requested("start")
            loaded = true
            deferredSeek.takeOpenPosition()
            setProperty("pause", if (nativePlayWanted) "no" else "yes")
        }
        startEventPump()
        updateImageOptions(imageOptions)
        applyAudioOptions()
        imageScope.launch {
            videoImagePreferences(context).keyChanges().collect { key ->
                if (key == null || key == "filter_watchdog_mode") {
                    if (released || retiringNative) return@collect
                    val mode = videoImagePreferences(context).filterWatchdogMode
                    if (mode != "auto" && renderOverloaded) { dismissRenderOverload(); play() }
                    renderCheckSignature = null
                    armRenderCheck()
                }
            }
        }
        } catch (failure: Throwable) {
            // A constructor exception otherwise loses the only reference to the native handle.
            runBestEffort { imageScope.cancel() }
            val retirement = nativeAudioReleases.beginRelease()
            val main = android.os.Handler(android.os.Looper.getMainLooper())
            armNativeRetirementDeadline(retirement, delay = { ms, block -> main.postDelayed({ block() }, ms) }) {
                MpvRetainedOwners.retain(this)
            }
            runCatching {
                released = true
                stopEventPump()
                MpvNativeBridge.nativeDestroy(handle)
            }.onSuccess { retirement.complete(Unit) }.onFailure { destroyFailure ->
                MpvRetainedOwners.retain(this)
                retirement.completeExceptionally(NativeOutputReleaseUncertain(destroyFailure))
                if (destroyFailure !== failure) failure.addSuppressed(destroyFailure)
            }
            throw failure
        }
    }

    /** [mpvVideoSync] for the current audio plan and SVP state. */
    private fun currentVideoSync(): String = mpvVideoSync(
        syncToDisplay = videoImagePreferences(context).syncPlaybackToDisplay,
        gpuOutput = gpuQualityMode,
        encodedAudio = audioSession.outputPlan().encoded,
        // A seamless start settles the sync mode before SVP is attached, not while it starts.
        svpActive = "plex-svp" in activeCpuImageFilters ||
            (svpSeamless(imageOptions.svp) > 0 && svpInterpolationIntended),
        liveStream = liveStream,
        blend = mpvBlendApplied,
    )

    /** mpv picture smoothing ([com.ambient.tv.data.local.MpvImageOptions.smoothing]) is on right now. */
    @Volatile private var mpvBlendApplied = false
    private var mpvBlendWatch: kotlinx.coroutines.Job? = null

    /** SVP is chosen (and SVP available at all): smoothing then stays off, either/or. */
    private val svpSelected: Boolean
        get() = imageOptions.normalized().svpMode != "off" && videoImagePreferences(context).svpAvailable

    /** The image options as smoothing sees them: smoothing off while SVP is chosen. */
    private val smoothingOptions: com.ambient.tv.data.local.MpvImageOptions
        get() = imageOptions.normalized().let { if (it.smoothing && svpSelected) it.copy(smoothing = false) else it }

    /** Live smoothing status for the panel; source/display rates while it decides. */
    @Volatile var smoothingState: MpvSmoothingState = MpvSmoothingState.OFF
        private set
    @Volatile var smoothingRates: Pair<Double, Double>? = null
        private set

    /** SVP takes part in the smoothing decision (switched on and allowed here). */
    private fun mpvSmoothingWithSvp(): Boolean =
        effectiveMpvImageOptions(imageOptions, reducedVideoEffects(context), svpAllowed(context), mpvCheapDefaults(context)).svpMode != "off" &&
            performanceProfile(context).allowSvpInterpolation

    /** [mpvSmoothingWanted] now; reads SVP's native status (worker thread). */
    private fun mpvBlendWantedNow(): Boolean {
        if (!smoothingOptions.smoothing || !fileReady || audioOnly) return false
        val effective = effectiveMpvImageOptions(imageOptions, reducedVideoEffects(context), svpAllowed(context), mpvCheapDefaults(context))
        val withSvp = mpvSmoothingWithSvp()
        val size = sourceDimensions()
        val display = displayFps() ?: svpDisplayFps(context)
        val source = pipelineFps()
        // "Also at nearly equal rates" blends 23.976 on 24 Hz too (mpv interpolation-threshold=-1).
        val margin = if (imageOptions.normalized().smoothingAlways) 0.001 else 0.5
        val sourceBelowDisplay = source != null && display != null && source > 0.0 && source < display - margin
        smoothingRates = if (source != null && display != null && source > 0.0) source to display else null
        val needed = withSvp && svpDecision(source, display, effective.svp, size?.first, size?.second) is SvpDecision.Run
        val target = svpOutputFps(display, effective.svp)
        val fullRate = display != null && target != null && target >= display - 0.5
        val inChain = "plex-svp" in activeCpuImageFilters
        if (inChain) {
            renderSampleReader.read(MPV_SAMPLE_SVP_RUNTIME)
            renderSampleReader.readSvpStatus()
        }
        val interpolating = inChain && svpRuntimeReason(renderSampleReader.statusBypass, renderSampleReader.statusPassthrough) == null
        return mpvSmoothingWanted(true, withSvp, needed, interpolating, sourceBelowDisplay, gpuQualityMode,
            audioSession.outputPlan().encoded, liveStream, fullRate)
    }

    private fun setMpvBlend(on: Boolean) {
        mpvBlendApplied = on
        if (on) trySetProperty("tscale", imageOptions.normalized().smoothingFilter)
        if (on) trySetProperty("tscale-blur", mpvSmoothingBlur(imageOptions.normalized().smoothingFilter))
        if (on) trySetProperty("interpolation-threshold", mpvSmoothingThreshold(imageOptions.normalized()))
        trySetProperty("interpolation", if (on) "yes" else "no")
        currentVideoSync().let { if (getPropertyString("video-sync") != it) trySetProperty("video-sync", it) }
        Timber.i("%s MPV smoothing %s (%s)", HDR_AUDIT_TAG, if (on) "on" else "off",
            if (mpvSmoothingWithSvp()) "SVP ${if (on) "not interpolating" else "interpolating or not needed"}"
            else "without SVP")
    }

    /**
     * Watches once a second while mpv picture smoothing is on. Without SVP it follows the source
     * and output rules directly; with SVP it starts after [MPV_BLEND_SETTLE_MS] without SVP
     * interpolation (no flapping during SVP's own start) and stops as soon as SVP interpolates
     * again or the option, the source or the output rule it out.
     */
    private fun publishSmoothingState() {
        val o = imageOptions.normalized()
        smoothingState = mpvSmoothingState(o.smoothing, svpSelected, gpuQualityMode, liveStream,
            audioSession.outputPlan().encoded, mpvBlendApplied, smoothingRates?.first, smoothingRates?.second)
    }

    private fun ensureMpvBlendWatch() {
        if (!smoothingOptions.smoothing || !gpuQualityMode) {
            if (mpvBlendApplied) setMpvBlend(false)
            publishSmoothingState()
            return
        }
        if (mpvBlendWatch?.isActive == true) return
        mpvBlendWatch = imageScope.launch {
            var since = 0L
            while (!released) {
                if (!nativeCommandsBlocked()) {
                    if (!smoothingOptions.smoothing) {
                        if (mpvBlendApplied) setMpvBlend(false)
                        publishSmoothingState()
                        break
                    }
                    val wanted = mpvBlendWantedNow()
                    val now = SystemClock.elapsedRealtime()
                    since = if (!wanted) 0L else if (since == 0L) now else since
                    val settle = if (mpvSmoothingWithSvp()) MPV_BLEND_SETTLE_MS else 0L
                    val apply = wanted && now - since >= settle
                    if (apply != mpvBlendApplied) setMpvBlend(apply)
                    publishSmoothingState()
                }
                delay(1_000)
            }
        }
    }

    /**
     * Before mpv_initialize (no AudioTrack of this mpv exists yet), opens and at once releases a
     * test IEC 61937 track like the one mpv will open, once per output and codec in this process.
     * Only a hint: a refused test shortens the bitstream start watch, mpv's real start decides.
     */
    private fun probeBitstreamOpen() {
        val plan = audioSession.outputPlan()
        if (!plan.encoded) return
        val codec = com.ambient.tv.ui.player.normalizeSourceCodec(mpvEncodedOutputCodec(plan.mode) ?: audioSession.sourceCodec) ?: return
        val (rate, mask) = mpvIec61937Layout(codec)
        bitstreamOpenHintCodec = codec
        bitstreamOpenHint = com.ambient.tv.ui.player.Iec61937OpenHints.opens(audioSession.effectiveRoute, codec, rate, mask)
    }

    /**
     * The same bitstream already failed on this output (same device types and announced
     * formats) within the last hours: plan PCM straight away instead of waiting for it again.
     * A soundbar switched on later announces itself as a different output and is tried fresh.
     */
    private fun avoidRememberedBitstreamFailure() {
        val codec = audioSession.sourceCodec
        val key = com.ambient.tv.ui.player.normalizeSourceCodec(codec)
        // AC-3 encoded by mpv and DTS core leave as the same IEC61937 bitstream as passthrough:
        // where they failed, the plan goes straight to PCM.
        for (encoded in listOf("ac3", "dts")) {
            if (encoded == key || encoded in audioSession.codecRejects.current().rejected) continue
            if (!com.ambient.tv.ui.player.AudioOutputFailureMemory.failed(context, audioSession.effectiveRoute, encoded)) continue
            audioSession.codecRejects.reject(encoded)
            com.ambient.tv.ui.player.logAudioRouteLine("MPV: $encoded bitstream failed on this output recently; not planning it")
        }
        key ?: return
        if (!mpvBitstreamCodec(codec) || key in audioSession.codecRejects.current().rejected) return
        if (!com.ambient.tv.ui.player.AudioOutputFailureMemory.failed(context, audioSession.effectiveRoute, codec)) return
        audioAoInitRetried = true
        audioSession.codecRejects.reject(codec)
        com.ambient.tv.ui.player.logAudioRouteLine("MPV: $key bitstream failed on this output recently; re-planning without it")
        com.ambient.tv.notifications.PlaybackFallbackNotices.post(com.ambient.tv.notifications.PlaybackFallback.AUDIO_BITSTREAM, url)
    }

    fun applyAudioOptions() {
        if (released) return
        audioSession.sourceChannels = getPropertyDouble("audio-params/channel-count", 0.0).toInt().takeIf { it > 0 }
        audioSession.refreshRoute(context, getPropertyString("audio-codec-name") ?: audioCodec())
        avoidRememberedBitstreamFailure()
        val plan = audioSession.outputPlan()
        val raw = audioSession.options
        val dsp = audioSession.optionsForPcm()
        val rejected = mutableListOf<String>()
        fun option(name: String, value: String) { if (!trySetProperty(name, value)) rejected.add(name) }
        if (plan.encoded) setPropertyDouble("speed", 1.0)
        // Passthrough cannot be resampled: leave display-resample before a bitstream opens.
        if (gpuQualityMode) currentVideoSync().let { sync -> if (getPropertyString("video-sync") != sync) option("video-sync", sync) }
        option("audio-spdif", plan.spdifCodecs.joinToString(","))
        option("audio-delay", (raw.delayMs / 1000.0).toString())
        option("audio-channels", mpvAudioChannels(plan.channels, plan.encoded, dsp.upmix && audioSession.sourceChannels == 2, plan.applyDsp,
            audioSession.sourceChannels, raw.forcedChannels(audioSession.effectiveRoute.pcmChannels)))
        option("replaygain", if (!plan.applyDsp || dsp.replayGain == "off") "no" else dsp.replayGain)
        option("replaygain-clip", "no")
        if (fileReady) {
            val rate = getPropertyDouble("audio-params/samplerate", 48000.0).toInt().coerceAtLeast(8000)
            val graphOptions = if (plan.mode == com.ambient.tv.ui.player.AudioOutputMode.LOCAL_AC3) dsp.copy(channels = "5.1", upmix = false) else dsp
            val graph = if (plan.applyDsp) mpvAudioGraph(graphOptions, rate, audioSession.sourceChannels) else ""
            syncAudioFilters(graph, plan.mode == com.ambient.tv.ui.player.AudioOutputMode.LOCAL_AC3, rejected)
            if (plan.mode == com.ambient.tv.ui.player.AudioOutputMode.LOCAL_AC3 && !appliedAc3Filter) {
                // Failed native filters must change the actual plan, including diagnostics.
                audioSession.localEncoderFailed = true
                Timber.w("Local AC3 encoder rejected; recovering with local PCM")
                com.ambient.tv.notifications.PlaybackFallbackNotices.post(com.ambient.tv.notifications.PlaybackFallback.AUDIO_AC3, url)
                applyAudioOptions()
                return
            }
        }
        audioSession.warning = rejected.takeIf { it.isNotEmpty() }?.joinToString()
    }

    private fun syncAudioFilters(graph: String, encodeAc3: Boolean, rejected: MutableList<String>) {
        if (graph == appliedAudioGraph && encodeAc3 == appliedAc3Filter) return
        val previousGraph = appliedAudioGraph
        val previousEncoder = appliedAc3Filter
        fun publish() {
            audioSession.activeLocalConversion = if (appliedAc3Filter) com.ambient.tv.ui.player.audioConversionFormats(
                audioSession.sourceCodec, audioSession.sourceChannels, "ac3", 6) else null
        }
        // Remove in reverse order. A rejected operation must not erase the last
        // confirmed state or allow a duplicate label to be installed.
        if (appliedAc3Filter) {
            if (!optionalCommand("af", "remove", "@plex-ac3")) {
                rejected.add("af remove @plex-ac3")
                publish()
                return
            }
            appliedAc3Filter = false
        }
        if (appliedAudioGraph.isNotEmpty()) {
            if (!optionalCommand("af", "remove", "@plex-audio")) {
                rejected.add("af remove @plex-audio")
                if (previousEncoder && optionalCommand("af", "add", "@plex-ac3:$MPV_LOCAL_AC3_FILTER")) appliedAc3Filter = true
                publish()
                return
            }
            appliedAudioGraph = ""
        }
        if (graph.isNotEmpty()) {
            if (optionalCommand("af", "add", "@plex-audio:lavfi=[$graph]")) {
                appliedAudioGraph = graph
            } else {
                rejected.add("af")
                if (previousGraph.isNotEmpty() &&
                    optionalCommand("af", "add", "@plex-audio:lavfi=[$previousGraph]")) appliedAudioGraph = previousGraph
                if (encodeAc3 && previousEncoder &&
                    optionalCommand("af", "add", "@plex-ac3:$MPV_LOCAL_AC3_FILTER")) appliedAc3Filter = true
                publish()
                return
            }
        }
        if (encodeAc3) {
            if (optionalCommand("af", "add", "@plex-ac3:$MPV_LOCAL_AC3_FILTER")) appliedAc3Filter = true
            else rejected.add("lavcac3enc")
        }
        publish()
    }

    private fun setOption(name: String, value: String) {
        val result = MpvNativeBridge.nativeSetOptionString(handle, name, value)
        if (result < 0) Timber.w("AV-AUDIT MPV option rejected: %s (%d)", name, result)
    }

    fun attachSurface(surface: Surface, width: Int = 0, height: Int = 0) {
        if (audioOnly || nativeCommandsBlocked() || filterRetirementFailed || conversionOutputUnsafe || !surface.isValid) return
        if (attachedSurface === surface) return
        invalidateRenderMeasurements()
        resetUnconfirmedZeroCopyWatch()
        detachSurface()
        if (sdrToHdr.rollbackFailed) {
            stopUnsafeConversionOutput()
            return
        }
        hdr10SwapchainSupported = null
        ownerStep?.mark("surface:vulkan_probe")
        if (acceleration.vulkan && !VideoAccelerationRuntime.surfaceSupported(surface, "mpv") {
                hdr10SwapchainSupported = it.hdr10SurfaceSupported
            }) {
            fallbackAcceleration("surface", reload = false)
            // Passthrough does not switch to OpenGL; the view reopens on the direct surface.
            if (hdrGpuFailure != null) return
        }
        ownerStep?.mark("surface:attach")
        MpvNativeBridge.nativeAttachSurface(handle, surface)
        // The native reference is now owned even if a subsequent geometry/property call fails.
        attached = true
        attachedSurface = surface
        surfaceWidth = width
        surfaceHeight = height
        if (gpuQualityMode && width > 0 && height > 0) {
            setProperty("android-surface-size", "${width}x$height")
        }
        Timber.i("%s MPV surface attached size=%dx%d valid=%s", HDR_AUDIT_TAG, width, height, surface.isValid)
        if (!loaded) {
            setProperty("vo", configuredVo)
            detachedVideoSelection?.let { setProperty("vid", it) }
            // Matches mpv-android's first-surface ordering: attach, force a window, then load.
            ownerStep?.mark("surface:force_window")
            setProperty("force-window", "yes")
            startupOpenedAt = System.nanoTime()
            startupRestartAt = startupOpenedAt
            com.ambient.tv.ui.player.logPlaybackStartup("youtube-mpv", "native_load_requested", startupTraceNs,
                "native_open_ns=$startupOpenedAt reopen=$reopenGeneration")
            com.ambient.tv.ui.player.logPlaybackStartup("mpv", "initial_load_requested", startupConstructionAt,
                "cache=$networkCacheEnabled readahead_s=${if (networkCacheEnabled) 20 else 0}")
            val requestedResume = deferredSeek.takeOpenPosition()
            if (requestedResume != null) lastPlaybackPositionMs = requestedResume
            val prime = dvResumeWorkaround && (requestedResume ?: 0) > 0
            if (prime) beginDvPrime(requestedResume!!)
            val resume = requestedResume?.takeUnless { prime }
            ended = false
            errorMessage = null
            ownerStep?.mark("surface:loadfile")
            if (prime) command("loadfile", playbackUrlForOpen(), "replace", "-1", "start=0")
            else if (resume == null || resume == 0L) command("loadfile", playbackUrlForOpen(), "replace")
            else command("loadfile", playbackUrlForOpen(), "replace", "-1", "start=${resume / 1000.0}")
            awaitingPlaybackStart = true
            svpRestartMarks.requested("start")
            loaded = true
            detachedVideoSelection?.let { setProperty("vid", it) }
            detachedVideoSelection = null
            setProperty("pause", if (nativePlayWanted || dvPrimeTarget != null) "no" else "yes")
        } else {
            setProperty("vo", configuredVo)
            setProperty("force-window", "yes")
            detachedVideoSelection?.let { setProperty("vid", it) }
            detachedVideoSelection = null
        }
        // Background/foreground surface recreation may change the render target (UI vs 4K
        // panel) while preserving the same file and transfer. Do not wait for a new codec event.
        if (gpuQualityMode && fileReady) {
            nativeShaderRefreshRequired = true
            shaderRetryAfterMs = 0L
            imageApplyStale = true
            refreshImageSource()
        }
    }

    fun surfaceSizeChanged(width: Int, height: Int) {
        if (released) return
        val geometryChanged = surfaceWidth != width || surfaceHeight != height
        if (geometryChanged) {
            noteOutputTransition()
        }
        surfaceWidth = width
        surfaceHeight = height
        if (gpuQualityMode && width > 0 && height > 0) {
            // mpv documents android-surface-size for gpu-context=android. mediacodec_embed
            // renders directly to the Surface and does not consume this GPU-context property.
            setProperty("android-surface-size", "${width}x$height")
            Timber.i("%s MPV GPU surface size changed=%dx%d", HDR_AUDIT_TAG, width, height)
        }
        // A late 1080p -> 4K SurfaceView resize must replan source-space user shaders
        // even if the decoded video is unchanged. Also covers aspect/display-mode changes.
        if (geometryChanged && gpuQualityMode && fileReady) {
            nativeShaderRefreshRequired = true
            shaderRetryAfterMs = 0L
            imageApplyStale = true
            refreshImageSource()
        }
    }

    private var outputRefreshRate = 0f
    fun displayRefreshRateChanged(refreshRate: Float) {
        if (released || !gpuQualityMode || !refreshRate.isFinite() || refreshRate <= 0f || outputRefreshRate == refreshRate) return
        // Android/EGL's VO does not implement GET_DISPLAY_FPS. Feed the actual mode,
        // not source FPS or the requested mode (HDMI switching is asynchronous).
        if (MpvNativeBridge.nativeSetPropertyString(handle, "display-fps-override", refreshRate.toString()) >= 0) {
            outputRefreshRate = refreshRate
            invalidateRenderMeasurements()
            // SVP chosen while the display ran at the source rate, or SVP "to the source" whose
            // display just moved to its cadence: decide again at the new rate.
            if ((svpWaitingForDisplayRate || interpolationFollowsSource) && fileReady) updateImageOptions(imageOptions)
        }
    }

    fun detachSurface(surface: Surface? = null) {
        if (surface != null && attachedSurface !== surface) return
        if (!attached || released) return
        invalidateRenderMeasurements()
        resetUnconfirmedZeroCopyWatch()
        if (hdrSceneSession != null || hdrSceneJob != null) cancelHdrScenePassAndRetireFilter()
        restoreSdrSurface()
        sdrSurfaceFailed = false
        sdrToHdr.reset()
        if (dvResumeWorkaround && loaded) {
            val resume = deferredSeek.takeReopenPosition(positionMs(), preferPendingSeek = true)
            finishDvPrime()
            fallbackTrackSelection = captureOutputRestartState()
            dvSurfaceRestart = true
            command("stop")
            deferredSeek.resetForOpen(resume)
            loaded = false
            fileReady = false
            svpFilterDecided = false
            lastPlaybackPositionMs = resume
        }
        detachedVideoSelection = getPropertyString("vid") ?: "auto"
        // Stop the decoder before changing wid/VO; otherwise MediaCodec-copy can
        // deadlock while recreating its buffers against an output being removed.
        if (fileReady && getPropertyString("current-tracks/video/id")?.isNotBlank() == true) {
            check(trySetProperty("vid", "no")) { "MPV could not retire active video decoder" }
        } else setProperty("vid", "no")
        // Disable the VO before releasing its native window; demuxing/audio remain alive.
        // On rejection keep the native reference and attached flag for a later retry or
        // engine destruction. Never tell SurfaceHolder that an unconfirmed VO is retired.
        check(trySetProperty("force-window", "no")) { "MPV could not disable forced window" }
        check(trySetProperty("vo", "null")) { "MPV could not retire video output" }
        MpvNativeBridge.nativeDetachSurface(handle)
        attached = false
        attachedSurface = null
        // A failed passthrough only held the picture; in the background its audio plays on and
        // the view reopens on the direct surface when it returns.
        if (hdrGpuFailure != null && loaded) setProperty("pause", if (nativePlayWanted) "no" else "yes")
    }

    override fun detachVideoOutput() = detachSurface()

    fun playPause() {
        if (wantsToPlay()) pause() else play()
    }

    override fun play() {
        if (nativeCommandsBlocked() || filterRetirementFailed) { if (!released) reportUncertainNativeOutput(); return }
        invalidateRenderMeasurements()
        desiredPlayWhenReady = true
        if (ended) { seekTo(0); ended = false }
        // Record intent immediately, but do not resume the visible decoder during capture.
        if (hdrSceneHold.allowsPlayback(true)) setProperty("pause", "no")
    }
    /**
     * HDMI audio came back after a display mode switch: re-plan for the (possibly changed) sink
     * capabilities, then let mpv reopen its AudioTrack (`ao-reload`) like Kodi reopens AudioEngine.
     */
    override fun reopenAudioOutput() {
        if (nativeCommandsBlocked() || filterRetirementFailed || !loaded) return
        if (deferHdrTransition("audio-route") { reopenAudioOutput() }) return
        // The route cache may still hold the capabilities from before the mode switch.
        com.ambient.tv.ui.player.AudioPassthroughPolicy.invalidateCache()
        applyAudioOptions()
        command("ao-reload")
        Timber.i("%s MPV audio output reopened after HDMI audio plug", HDR_AUDIT_TAG)
    }

    private var outputMuteRestore: String? = null
    override fun setOutputMuted(muted: Boolean) {
        if (released) return
        if (muted) {
            if (outputMuteRestore == null) outputMuteRestore = dvPrimeMute ?: getPropertyString("mute") ?: "no"
            if (dvPrimeMute != null) dvPrimeMute = "yes" else setProperty("mute", "yes")
        } else {
            val restore = outputMuteRestore ?: return
            outputMuteRestore = null
            if (dvPrimeMute != null) dvPrimeMute = restore else setProperty("mute", restore)
        }
    }

    override fun pause() {
        invalidateRenderMeasurements()
        resetUnconfirmedZeroCopyWatch()
        desiredPlayWhenReady = false
        if (dvPrimeTarget == null) setProperty("pause", "yes")
    }

    override fun wantsToPlay(): Boolean = !released && desiredPlayWhenReady && !ended && errorMessage == null
    override fun canSeekNow(): Boolean = !nativeCommandsBlocked() && !filterRetirementFailed && fileReady && getPropertyString("seekable") == "yes"

    fun seekBy(deltaMs: Long) {
        if (nativeCommandsBlocked() || filterRetirementFailed) return
        if (hdrSceneSession != null || hdrSceneJob?.isCompleted == false || hdrTransitions.waiting) {
            seekTo(((pendingHdrSeekPositionMs ?: positionMs())+deltaMs).coerceAtLeast(0L))
            return
        }
        cancelHdrSceneForSeek()
        invalidateRenderMeasurements()
        dvPrimeTarget?.let { seekTo((it + deltaMs).coerceAtLeast(0)); return }
        val seconds = deltaMs / 1000.0
        // Interactive seeks should land on the nearest keyframe. With MediaCodec, `exact`
        // makes mpv decode every frame from the preceding keyframe up to the requested timestamp;
        // on long-GOP HEVC this can leave the video plane apparently frozen while audio advances.
        svpRestartMarks.requested("seek")
        command("seek", seconds.toString(), "relative+keyframes")
    }

    override fun seekTo(positionMs: Long) {
        if (nativeCommandsBlocked() || filterRetirementFailed) return
        if (deferHdrTransition("seek") {
                val target = pendingHdrSeekPositionMs ?: positionMs
                pendingHdrSeekPositionMs = null
                seekTo(target)
            }) {
            pendingHdrSeekPositionMs = positionMs
            return
        }
        pendingHdrSeekPositionMs = null
        // Do not enqueue an impossible native seek (even on live streams without timeshift).
        if (fileReady && getPropertyString("seekable") == "no") {
            Timber.w("MPV cannot seek this file (seekable=no); target=%d", positionMs)
            if (!liveStream) errorMessage = context.getString(com.ambient.tv.R.string.player_seek_failed)
            return
        }
        val wasScene = hdrSceneSession != null
        cancelHdrSceneForSeek()
        if (filterRetirementFailed) return
        if (wasScene) {
            fallbackTrackSelection = listOf("aid","sid","speed").map(::getPropertyString)
            reopenStream(positionMs.coerceAtLeast(0L),preferPendingSeek=false)
            return
        }
        val duration = durationMs()
        val endSeek = !liveStream && isPlaybackEndSeek(positionMs, duration)
        if (endSeek && ended) {
            // Retire a stale priming task without releasing mpv's automatic EOF pause.
            finishDvPrime(restorePlayIntent = false)
            return
        }
        val target = if (endSeek) {
            // Priming publishes its pending target, not the decoder's current clock.
            val current = if (dvPrimeTarget != null)
                (getPropertyDouble("time-pos", 0.0).coerceAtLeast(0.0) * 1000.0).toLong()
            else this.positionMs()
            safePlaybackEndSeekTarget(current, duration) ?: run {
                // Already in the tail: do not rewind it, but supersede an older seek that is
                // still waiting for FILE_LOADED. Replay will check the ready clock again.
                deferredSeek.defer(positionMs, loadRequested = loaded, fileReady = fileReady, openPositionMs = current)
                // The tail can play out; an older priming seek must not run afterwards.
                if (dvPrimeTarget != null || dvPrimeTask != null || dvPrimeMute != null) finishDvPrime()
                return
            }
        } else positionMs.coerceAtLeast(0L)
        invalidateRenderMeasurements()
        val wasEnded = ended
        val reopenEndedFile = ended && !fileReady
        awaitingEofReset = ended || awaitingEofReset
        ended = false
        observed["eof-reached"] = false
        if (reopenEndedFile) {
            com.ambient.tv.diagnostics.DiagnosticLog.info("seek", "mpv seek target=$target reopens the ended file")
            reopenStream(target, preferPendingSeek = false)
            return
        }
        if (dvPrimeTarget != null) {
            com.ambient.tv.diagnostics.DiagnosticLog.info("seek", "mpv seek target=$target taken over by priming seeking=$dvPrimeSeeking")
            dvPrimeTarget = target
            if (dvPrimeSeeking) command("seek", (dvPrimeTarget!! / 1000.0).toString(), "absolute+exact")
            return
        }
        // loadfile returns before the demuxer/decoder is ready. A seek during that window
        // would fail or be discarded; before the first surface it belongs in loadfile's start
        // option, afterwards the newest target is replayed at FILE_LOADED.
        if (deferredSeek.defer(positionMs, loadRequested = loaded, fileReady = fileReady, openPositionMs = target)) {
            com.ambient.tv.diagnostics.DiagnosticLog.info("seek", "mpv seek target=$target deferred until the file is ready loadRequested=$loaded")
            return
        }
        // Prefer a keyframe seek for the Android hardware decoder for the same reason as seekBy().
        // The final tail must be exact so a preceding keyframe cannot replay the last chapter.
        svpRestartMarks.requested("seek")
        command("seek", (target / 1000.0).toString(), if (endSeek) "absolute+exact" else "absolute+keyframes")
        // mpv queues a valid seek; the sampled clock, not the command return, confirms landing.
        val seekable = getPropertyString("seekable")
        com.ambient.tv.diagnostics.DiagnosticLog.info("seek",
            "mpv seek target=$target time-pos=${lastPlaybackPositionMs} seekable=$seekable duration=$duration")
        // keep-open pauses mpv internally at EOF without changing the user's play intent.
        // Seeking back must release that automatic pause, while preserving an explicit Pause.
        if (wasEnded) setProperty("pause", if (nativePlayWanted) "no" else "yes")
    }

    override fun restoreAfterRendererSwitch(positionMs: Long, playWhenReady: Boolean, isLive: Boolean) {
        desiredPlayWhenReady = playWhenReady
        if (isLive) deferredSeek.resetForOpen(null)
        else seekTo(positionMs.coerceAtLeast(0L))
        setProperty("pause", if (playWhenReady || dvPrimeTarget != null) "no" else "yes")
    }

    fun setSpeed(speed: Float) {
        setPropertyDouble("speed", if (bitstreamPermitted) 1.0 else speed.toDouble())
        // Frames dropped by design at another rate (display-resample) are no overload: restart.
        invalidateRenderMeasurements()
    }

    override fun applyVideoPresentation(presentation: VideoPresentation) {
        mutableVideoPresentation.value = presentation
    }

    fun isConfirmedAudioOnly(): Boolean {
        if (!fileReady) return false
        val snapshot = trackSnapshot()
        return snapshot.tracks("video").isEmpty() && snapshot.tracks("audio").isNotEmpty()
    }

    fun setDeinterlace(enabled: Boolean, filter: String = "auto", automatic: Boolean = false) {
        val requestedMode = when {
            !enabled -> "off"
            automatic -> "auto"
            else -> "on"
        }
        val effectiveFilter = effectiveDeinterlaceFilter(filter, reducedVideoEffects(context))
        if ((requestedMode != deinterlaceModeKey || effectiveFilter != deinterlaceFilterKey) && deferHdrTransition("deinterlace") { setDeinterlace(enabled,filter,automatic) }) return
        // Reapplying the backoff result (TVH recomposition) must not forget the Yadif step.
        // A different manual choice does, so the next overload will not turn that choice off.
        if (requestedMode != deinterlaceModeKey || effectiveFilter != deinterlaceFilterKey) {
            if (!released) noteOutputTransition()
            deinterlaceSteppedFromNnedi = false
            deinterlaceGpuRejected = false
        }
        deinterlaceUpdateJob?.cancel()
        if (released) return
        val previousModeKey = deinterlaceModeKey
        val previousFilterKey = deinterlaceFilterKey
        // Record the selection immediately so the panel matches, including direct output
        // where applyDeinterlace cannot run the software filter chain.
        deinterlaceModeKey = requestedMode
        deinterlaceFilterKey = filter
        if (!gpuQualityMode) return
        // AHB does not prove interlaced field layout; keep the established CPU route.
        deinterlaceUpdateJob = imageScope.launch {
            val weights = if (enabled && effectiveFilter in setOf("nnedi", "nnedi2x")) {
                try {
                    withContext(Dispatchers.IO) { NnediDeinterlaceWeights.path(context) }
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    Timber.w(error, "NNEDI weights unavailable")
                    deinterlaceFailed = true
                    deinterlaceModeKey = previousModeKey
                    deinterlaceFilterKey = previousFilterKey
                    return@launch
                }
            } else null
            if (!released && !applyDeinterlace(enabled, effectiveFilter, automatic, weights)) {
                // The panel must show what is actually running, not the rejected choice.
                deinterlaceModeKey = previousModeKey
                deinterlaceFilterKey = previousFilterKey
            }
        }
    }

    private fun applyDeinterlace(enabled: Boolean, effectiveFilter: String, automatic: Boolean, weights: String?, preferGpu: Boolean = true): Boolean {
        if (!gpuQualityMode) {
            // Direct surface output cannot execute this app's software vf chain.
            return false
        }
        // Live TS reports interlaced channels at the field rate and decodes one picture per
        // field. Doubling those again (2x methods, mpv's send_field built-in) produced 100 fps.
        val provenWoven = acceleration.ahbFieldAudit || (acceleration.ahbFieldCertified &&
            getPropertyString("hwdec-current") == "mediacodec" && getPropertyString("video-codec-name") in setOf("mpeg2video", "h264", "hevc"))
        val singleRate = enabled && !provenWoven && mpvSingleRateDeinterlace(broadcastSource, containerFps(), effectiveFilter, shieldSoftwareDecode)
        val graph = if (enabled) mpvDeinterlaceGraph(effectiveFilter, automatic, weights, singleRate) else null
        val previousGpu = deinterlaceGpu
        val previousEnabled = deinterlaceRequested
        val previousAutomatic = deinterlaceAutomatic
        val previousExplicitFilter = explicitDeinterlaceFilter
        val previousSingleRate = deinterlaceSingleRate
        val previousAppliedKey = appliedDeinterlaceKey
        deinterlaceRequested = enabled
        deinterlaceAutomatic = automatic
        deinterlaceSingleRate = singleRate
        appliedDeinterlaceKey = effectiveFilter
        deinterlaceFailed = false
        // The same budgeted view as applyImageOptions: "SVP priority" drops denoise/deblock while SVP
        // runs, which allows the zero-copy route; an unbudgeted plan here would ask for copy-back.
        val desiredFilters = desiredImageFilters(budgetedImageOptions(imageOptions), sdrImageProcessing)
        // A live edit can turn resident transport off; use the actual requested filter,
        // not merely the startup decoder plan, to decide if readable frames are needed.
        val cpuFramesNeeded = (activeCpuImageFilters + desiredFilters).any { (label, filter) ->
            label != "plex-svp" || !filter.endsWith(":hwresident=1")
        }
        val gpuGraph = if (enabled && preferGpu && !deinterlaceGpuRejected &&
            mpvVulkanDeinterlaceDecoderEligible(acceleration, getPropertyString("hwdec-current"), getPropertyString("video-codec-name"))) mpvVulkanDeinterlaceGraph(
            effectiveFilter, automatic, singleRate, MpvNativeFeatures.BWDIF_VULKAN in MpvNativeFeatures.current,
            acceleration, imageOptions.frameTransport, cpuFramesNeeded || imageOptions.svpMode != "off") else null
        deinterlaceGpu = gpuGraph != null
        val vf = (gpuGraph ?: graph)?.let { "lavfi=[$it]" }
        val copyBackNeeded = mpvCopyBackNeeded(
            loadedShaderKeys,
            cpuFramesNeeded,
            enabled && !deinterlaceGpu,
            rgbTwins = acceleration.zeroCopy,
        )
        if (!trySetGpuDecoder(copyBackNeeded, cpuFrames = cpuFramesNeeded)) {
            // A deliberate reopen owns restoration; do not roll back the
            // viewer's newly requested deinterlace selection underneath it.
            if (!fileReady && pendingCpuDeinterlaceRestore && !filterRetirementFailed) return true
            deinterlaceGpu = previousGpu
            deinterlaceRequested = previousEnabled
            deinterlaceAutomatic = previousAutomatic
            deinterlaceSingleRate = previousSingleRate
            appliedDeinterlaceKey = previousAppliedKey
            deinterlaceFailed = true
            return false
        }
        if (!rebuildMpvVideoFilterChain(desiredFilters, vf)) {
            if (deinterlaceGpu) {
                deinterlaceGpuRejected = true
                deinterlaceGpu = false
                return applyDeinterlace(enabled, effectiveFilter, automatic, weights, preferGpu = false)
            }
            // Restore the previous chain if a live remove/add was rejected by mpv.
            deinterlaceGpu = previousGpu
            deinterlaceRequested = previousEnabled
            deinterlaceAutomatic = previousAutomatic
            deinterlaceSingleRate = previousSingleRate
            appliedDeinterlaceKey = previousAppliedKey
            rebuildMpvVideoFilterChain(desiredFilters, previousExplicitFilter)
            updateGpuDecoder()
            deinterlaceFailed = true
            return false
        }
        deinterlaceModeKey = when {
            !enabled -> "off"
            automatic -> "auto"
            else -> "on"
        }
        deinterlaceFilterKey = effectiveFilter
        // Deinterlacing changes the live vf chain independently of image options.
        // Start a new steady-playback sample for its actual, applied configuration.
        armRenderCheck()
        return true
    }

    fun updateImageOptions(options: MpvImageOptions) {
        // Persist the user's selection; Sparsam applies a cheap effective view at the boundary.
        val next = options.normalized()
        if (next != imageOptions && deferHdrTransition("image-options") { updateImageOptions(next) }) return
        if (next != imageOptions) {
            if (hdrSceneSession != null || hdrSceneJob != null) cancelHdrScenePassAndRetireFilter()
            noteOutputTransition()
            // A new explicit panel selection must not inherit the last shader's retry backoff.
            shaderReloadFailures = 0
            shaderRetryAfterMs = 0L
        }
        // An explicit edit needs a new probe; automatic refreshes keep the safety verdict.
        if (next.svp.copy(profileId = null) != imageOptions.svp.copy(profileId = null) || next.svpMode != imageOptions.svpMode || next.frameTransport != imageOptions.frameTransport) {
            svpOverloaded = false
            svpAutoLight = false
            // A detail-only edit would repeat the identical light probe (and a second filter
            // rebuild after it); a verdict that already passed stays valid for it.
            if (!mpvSvpQualityProbeStillValid(imageOptions, next)) svpQualityCleared = false
            svpQualityProbeFailed = false
        }
        imageOptions = next
        if (!gpuQualityMode || released) return
        imageUpdateJob?.cancel()
        imageApplyStale = false
        imageUpdateJob = imageScope.launch {
            val optionsSnapshot = imageOptions
            val effective = budgetedImageOptions(optionsSnapshot)
            val transfer = currentMpvTransfer()
            val sdr = fileReady && isMpvSdrTransfer(transfer)
            // PQ/HLG on this GPU VO: mpv tone-maps; only HDR-safe hooks may load.
            val hdr = fileReady && isMpvHdrTransfer(transfer)
            val gpuNext = rendersWithGpuNext()
            val pqOutput = hdr && hdrPassthroughActive
            val fittedScale = currentMpvFittedScale()
            val upscaling = fittedScale > MPV_ANY_UPSCALE_SCALE
            // Renderer hooks cannot run before vf. Skip them while SVP will
            // interpolate, instead of scaling every synthetic frame.
            val svpActive = "plex-svp" in desiredImageFilters(effective, sdr)
            sdrImageProcessing = sdr
            lastImageUpscaling = upscaling
            lastLumaShaderEligible = mpvLumaUpscalerWouldRun(effective.scaler, fittedScale)
            val sourceTransfer = currentMpvSourceTransfer()
            hdrImageTransfer = isMpvHdrTransfer(sourceTransfer)
            sourceHdrStandard = runtimeSourceHdrStandard(sourceTransfer)
            val requestedShaders = mpvImageShaderKeys(effective, sdr, upscaling, fittedScale, svpActive, hdr = hdr, gpuNext = gpuNext, pqOutput = pqOutput)
            val hasComputeShader = requestedShaders.any { MPV_IMAGE_SHADERS[it]?.requiresCompute == true }
            val computeSupport = if (hasComputeShader) {
                mpvComputeSupport(getPropertyString("gpu-api"))
            } else MpvComputeSupport.SUPPORTED
            val gpuNextVulkan = mpvGpuNextVulkan(getPropertyString("current-vo"), getPropertyString("gpu-api"))
            val shaderKeys = requestedShaders.filterNot {
                (MPV_IMAGE_SHADERS[it]?.requiresCompute == true && computeSupport == MpvComputeSupport.UNSUPPORTED) ||
                    (MPV_IMAGE_SHADERS[it]?.requiresGpuNext == true && !gpuNextVulkan)
            }
            // Capture all native metadata on the MPV owner thread. In particular, CAS needs
            // the source range as well as its transfer; querying it during IO rejects the
            // shader at the native thread check, while non-transfer-aware shaders still load.
            val transferAware = mpvTransferAwareShaderLoaded(shaderKeys)
            val transferProfile = if (transferAware) casTransferProfile(transfer) else null
            val shaderReloadNeeded = mpvImageShadersNeedReload(
                requested = shaderKeys, loaded = loadedShaderKeys,
                outputRecreated = nativeShaderRefreshRequired,
                transferProfileChanged = transferAware && transferProfile?.suffix != loadedShaderTransferKey,
            )
            // Extract files on IO; all native changes stay on the single MPV owner thread.
            val shaderFiles = if (shaderKeys.isNotEmpty() && shaderReloadNeeded) withContext(Dispatchers.IO) {
                shaderKeys.associateWith { key -> MPV_IMAGE_SHADERS[key]?.let { materializeShader(it, transferProfile, gpuNextVulkan) } }
            } else emptyMap()
            ensureActive()
            val liveTransfer = currentMpvTransfer()
            val liveTransferProfile = if (transferAware) casTransferProfile(liveTransfer) else null
            val liveSdr = fileReady && isMpvSdrTransfer(liveTransfer)
            val liveSvp = "plex-svp" in desiredImageFilters(effective, liveSdr)
            val liveGpuNext = rendersWithGpuNext()
            val liveGpuNextVulkan = mpvGpuNextVulkan(getPropertyString("current-vo"), getPropertyString("gpu-api"))
            if (released || optionsSnapshot != imageOptions || gpuNext != liveGpuNext ||
                gpuNextVulkan != liveGpuNextVulkan || transfer != liveTransfer ||
                transferProfile != liveTransferProfile || fittedScale != currentMpvFittedScale() ||
                svpActive != liveSvp ||
                sdr != liveSdr) {
                // A newer option change has its own job; anything else is retried by the poll.
                if (!released && optionsSnapshot == imageOptions) imageApplyStale = true
                return@launch
            }
            logImageOptions(effective, shaderKeys, fittedScale, sdr, hdr)
            applyImageOptions(effective, requestedShaders, shaderKeys, shaderFiles, sdr, transferProfile, computeSupport, hdr, gpuNext)
        }
    }

    private var lastImageLog: String? = null

    /** One line per distinct effective result: confirms Sparsam/Auto, scalers, shaders and SVP on a device. */
    private fun logImageOptions(effective: MpvImageOptions, shaderKeys: List<String>, fittedScale: Double, sdr: Boolean, hdr: Boolean) {
        val profile = performanceProfile(context)
        val line = mpvImageOptionsLogLine(
            playbackMode = profile.playbackMode.key, lowEnd = profile.lowEndDevice, reduced = profile.gateExpensiveVideoVisuals,
            stored = imageOptions, effective = effective, shaderKeys = shaderKeys, svpAllowed = svpAllowed(context),
            fittedScale = fittedScale, sdr = sdr, hdr = hdr, vo = configuredVo,
        )
        val sourceW = getPropertyDouble("video-params/dw", 0.0).toInt()
        val sourceH = getPropertyDouble("video-params/dh", 0.0).toInt()
        val geometry = "source=${sourceW}x$sourceH surface=${surfaceWidth}x$surfaceHeight" +
            " render=${when {
                gpuRenderAtPanel -> "panel"
                com.ambient.tv.ui.player.mpvLowEndAutoFollowsVideo(videoImagePreferences(context).gpuRenderResolutionKey,
                    gpuQualityMode, false, gpuLowEndPlainOutput, sourceW, sourceH) -> "video(auto)"
                else -> videoImagePreferences(context).gpuRenderResolutionKey.takeIf { it == com.ambient.tv.data.local.AppPreferences.GPU_RENDER_VIDEO } ?: "ui"
            }}" +
            " hwdec-current=${getPropertyString("hwdec-current") ?: "pending"}"
        val diagnostic = "$line $geometry"
        if (diagnostic == lastImageLog) return
        lastImageLog = diagnostic
        Timber.i("%s %s", HDR_AUDIT_TAG, diagnostic)
    }

    private fun applyImageOptions(
        o: MpvImageOptions,
        requestedShaders: List<String>,
        shaderKeys: List<String>,
        shaderFiles: Map<String, File?>,
        sdr: Boolean,
        transferProfile: MpvCasTransferProfile?,
        computeSupport: MpvComputeSupport,
        hdr: Boolean = false,
        gpuNext: Boolean = false,
    ) {
        conversionSampleStarted = 0L
        // Arm before native commands or shader loading can block the owner thread.
        val heavyProcessing = com.ambient.tv.ui.player.PlaybackProcessingGuard.mpvHeavyFields(o, listOf("configured"))
        val newGuard = processingGuard.arm(url, heavyProcessing)
        if (newGuard || heavyProcessing.isEmpty()) {
            processingGuardJob?.cancel()
            processingGuardJob = null
        }
        if (newGuard) armProcessingGuardRelease()
        val warnings = mutableListOf<String>()
        fun property(name: String, value: String, fallback: String? = null) {
            // Keep the latest user choice for restoration without replacing conversion's curve.
            if (sdrToHdr.updateBaseline(name, value)) return
            if (getPropertyString(name) == value) return
            if (!trySetProperty(name, value)) {
                warnings += name
                if (fallback != null) trySetProperty(name, fallback)
            }
        }
        if (requestedShaders.any { MPV_IMAGE_SHADERS[it]?.requiresGpuNext == true && it !in shaderKeys }) {
            warnings += "shader-needs-vulkan"
        }
        if (requestedShaders.any { MPV_IMAGE_SHADERS[it]?.requiresCompute == true }) {
            when (computeSupport) {
                MpvComputeSupport.UNKNOWN -> warnings += "nis-compute-unknown"
                MpvComputeSupport.UNSUPPORTED -> warnings += "nis-compute-unsupported"
                MpvComputeSupport.SUPPORTED -> Unit
            }
        }
        // Live handoff: mpv's CPU lavfi filters precede GPU GLSL hooks in the video pipeline.
        // Adding the GPU deblock hook first briefly applies BOTH to the same frames. A failed
        // later vf/remove can leave them stacked indefinitely. Retire CPU before the GPU
        // shader is activated; if that removal fails, keep CPU and retry without loading GPU.
        val readyShaders = shaderKeys.filter { it in loadedShaderKeys || shaderFiles[it] != null }
        if ("plex-denoise" in activeCpuImageFilters && readyShaders.any { it.startsWith("denoise_") }) {
            noteOutputTransition()
            if (optionalCommand("vf", "remove", "@plex-denoise")) activeCpuImageFilters.remove("plex-denoise")
            else {
                imageApplyStale = true
                imageOptionWarnings = (warnings + "denoise-cpu-remove").distinct()
                return
            }
        }
        if (mpvDeblockCpuMustRetireBeforeGpu(readyShaders, activeCpuImageFilters.keys)) {
            noteOutputTransition()
            if (optionalCommand("vf", "remove", "@plex-deblock")) {
                activeCpuImageFilters.remove("plex-deblock")
            } else {
                imageApplyStale = true
                imageOptionWarnings = (warnings + "deblock-cpu-remove").distinct()
                Timber.w("%s CPU deblock removal rejected; keeping CPU fallback, GPU hook not enabled", HDR_AUDIT_TAG)
                return
            }
        }
        if (mpvImageShadersNeedReload(
                requested = shaderKeys, loaded = loadedShaderKeys,
                outputRecreated = nativeShaderRefreshRequired,
                transferProfileChanged = mpvTransferAwareShaderLoaded(shaderKeys) &&
                    transferProfile?.suffix != loadedShaderTransferKey,
            )
        ) {
            val installed = mpvReplaceShaderList(
                keys = shaderKeys,
                files = shaderFiles,
                setAll = ::trySetNativeShaderList,
                clear = { optionalCommand("change-list", "glsl-shaders", "clr", "") },
                append = { optionalCommand("change-list", "glsl-shaders", "append", it) },
                rejected = { warnings += it },
                forceReload = nativeShaderRefreshRequired || shaderKeys == loadedShaderKeys,
            )
            if (installed != null) {
                loadedShaderKeys = installed
                loadedShaderTransferKey = if (mpvTransferAwareShaderLoaded(loadedShaderKeys)) transferProfile?.suffix else null
                nativeShaderRefreshRequired = loadedShaderKeys != shaderKeys
                logShaderRoute()
            } else {
                warnings += "glsl-shaders"
                nativeShaderRefreshRequired = true
            }
            if (nativeShaderRefreshRequired) {
                // A materialization/native failure must not leave the user's chosen shader idle
                // forever. Retry when the output stabilizes, but avoid hammering JNI every frame.
                imageApplyStale = true
                shaderReloadFailures++
                val retryDelayMs = when (shaderReloadFailures) {
                    1 -> 1_500L
                    2 -> 5_000L
                    else -> 15_000L
                }
                shaderRetryAfterMs = SystemClock.elapsedRealtime() + retryDelayMs
            } else {
                shaderReloadFailures = 0
                shaderRetryAfterMs = 0L
            }
        }
        activeShaderPresetKey = o.scaler.takeIf { it in loadedShaderKeys }
        val desiredFilters = desiredImageFilters(o, sdr)
        val cpuFiltersNeeded = (activeCpuImageFilters + desiredFilters).any { (label, filter) ->
            label != "plex-svp" || !filter.endsWith(":hwresident=1")
        }
        if (deinterlaceGpu && (cpuFiltersNeeded || o.frameTransport != "resident" || o.svpMode != "off")) {
            if (!applyDeinterlace(true, appliedDeinterlaceKey, deinterlaceAutomatic, null, preferGpu = false)) {
                imageApplyStale = true
                return
            }
        }
        if (mpvProcessingNeedsCopyBackReopen(
                acceleration, getPropertyString("hwdec-current"), loadedShaderKeys,
                cpuFiltersNeeded, deinterlaceRequested && !deinterlaceGpu,
            )) {
            // The shader may have been selected while an opaque MediaCodec decoder was already
            // running (e.g. SmartTube switches to NNEDI3 mid-playback). Merely setting "hwdec"
            // will not reconstruct that decoder; reopen at the same position instead.
            Timber.i("%s MPV GPU shader requires readable decoder frames; reopen on MediaCodec copy-back", HDR_AUDIT_TAG)
            failZeroCopy("gpu_filter_copyback", remember = false)
            return
        }
        // Latch only for the add itself. It is cleared once plex-svp is gone
        // so copy-back does not stick for the rest of the session.
        if ("plex-svp" in desiredFilters) svpCopyBackSession = true
        // Set frame access before adding filters. The SVP latch is only the
        // moment before plex-svp is linked; it is cleared once that filter leaves.
        val copyBackNeeded = mpvCopyBackNeeded(
            loadedShaderKeys,
            cpuFiltersNeeded,
            deinterlaceRequested && !deinterlaceGpu,
            rgbTwins = acceleration.zeroCopy,
        )
        if (!trySetGpuDecoder(copyBackNeeded, cpuFrames = cpuFiltersNeeded)) {
            imageApplyStale = true
            imageOptionWarnings = (warnings + "hwdec").distinct()
            return
        }
        if (!rebuildMpvVideoFilterChain(desiredFilters, explicitDeinterlaceFilter)) warnings += "vf-order"
        if ("plex-svp" !in activeCpuImageFilters) svpCopyBackSession = false
        svpFilterDecided = fileReady
        updateGpuDecoder()
        val (scale, cscale, dscale) = mpvEffectiveScalers(o)
        property("scale", scale, "lanczos")
        property("cscale", cscale, "lanczos")
        property("dscale", dscale, "mitchell")
        // SSimDownscaler is tuned for dscale=mitchell on gamma-light input, not linear light.
        val defaultLinearDownscaling = linearDownscalingDefault
            ?: getPropertyString("linear-downscaling")?.also { linearDownscalingDefault = it }
        defaultLinearDownscaling?.let { default ->
            property("linear-downscaling", if ("ssim_down" in loadedShaderKeys) "no" else default)
        }
        property("sigmoid-upscaling", if (o.sigmoid) "yes" else "no")
        property("scale-antiring", (o.antiring / 100.0).toString())
        property("cscale-antiring", (o.antiring / 100.0).toString())
        property("dscale-antiring", (o.antiring / 100.0).toString())
        val deband = mpvDebandPlan(
            chosen = o.deband,
            highBitDepthSource = mpvHighBitDepthSource(
                listOf(getPropertyString("video-params/pixelformat"), getPropertyString("video-params/hw-pixelformat"),
                    getPropertyString("video-dec-params/pixelformat")),
                getPropertyString("current-tracks/video/codec-profile"),
            ),
            hdrSource = hdr || isMpvHdrTransfer(currentMpvTransfer()),
            lowEndGpu = performanceProfile(context).lowEndDevice,
            sourceWidth = getPropertyDouble("video-params/dw", 0.0).toInt(),
            sourceHeight = getPropertyDouble("video-params/dh", 0.0).toInt(),
            surfaceWidth = surfaceWidth, surfaceHeight = surfaceHeight,
        )
        appliedDeband = deband.deband
        if ("${o.deband}:${deband.reason}" != debandPlanLog) {
            debandPlanLog = "${o.deband}:${deband.reason}"
            if (deband.reason != null) Timber.i("%s MPV deband %s skipped: %s", HDR_AUDIT_TAG, o.deband, deband.reason)
        }
        property("deband", if (deband.deband != "off") "yes" else "no")
        if (deband.deband != "off") {
            val strength = when (deband.deband) { "light" -> 16; "strong" -> 48; else -> 32 }
            property("deband-iterations", if (deband.deband == "strong") "2" else "1")
            property("deband-threshold", strength.toString())
            property("deband-range", deband.range.toString())
            property("deband-grain", if (deband.deband == "light") "8" else "24")
        }
        // vo=gpu: mpv's unsharp mask, also on a tone-mapped HDR source. gpu-next ignores it,
        // so Light/Medium run as CAS there (see mpvSharpeningShader).
        val sharpen = mpvBuiltinSharpen(o.sharpening, o.scaler, sdr || hdr, gpuNext)
        property("sharpen", sharpen)
        property("brightness", if (sdr) o.brightness.toString() else "0")
        property("contrast", if (sdr) o.contrast.toString() else "0")
        property("saturation", if (sdr) o.saturation.toString() else "0")
        property("gamma", if (sdr) o.gamma.toString() else "0")
        val toneMapToSdr = needsHdrToSdr(sourceHdrStandard ?: declaredHdr)
        property("target-prim", when {
            toneMapToSdr -> "bt.709"
            hdrPassthroughOpenGl -> "bt.2020"
            else -> "auto"
        })
        // "SDR-Kurve": the SDR target curve is explicit so the surface tag can follow it.
        val sdrCurve = if (toneMapToSdr || (sdr && !hdrPassthroughActive)) sdrCurveTransfer() else null
        appliedSdrCurve = sdrCurve
        property("target-trc", when {
            sdrCurve != null -> sdrCurve
            // The EGL surface was created PQ; keep rendering PQ into it.
            hdrPassthroughOpenGl -> "pq"
            else -> "auto"
        })
        property("target-peak", if (toneMapToSdr) "100" else "auto")
        property("tone-mapping", o.toneMapping, "auto")
        property("dither-depth", o.ditherDepth, "auto")
        // mpv's own smoothing stays as its watch last decided (see ensureMpvBlendWatch).
        if (mpvBlendApplied) property("tscale", imageOptions.normalized().smoothingFilter)
        if (mpvBlendApplied) property("tscale-blur", mpvSmoothingBlur(imageOptions.normalized().smoothingFilter))
        if (mpvBlendApplied) property("interpolation-threshold", mpvSmoothingThreshold(imageOptions.normalized()))
        property("interpolation", if (mpvBlendApplied) "yes" else "no")
        property("video-sync", currentVideoSync())
        ensureMpvBlendWatch()
        applyGpuRenderPath(o.copy(deband = deband.deband), sharpen, sdr, hdr, ::property)
        if (shieldSoftwareDecode) warnings += MPV_SHIELD_SOFTWARE_WARNING
        imageOptionWarnings = warnings.distinct()
        armRenderCheck()
    }

    private var gpuRenderPathLabel: String? = null
    /** Deband that actually runs ([mpvDebandPlan]); null before the first apply. */
    private var appliedDeband: String? = null
    private var debandPlanLog: String? = null
    private var lastImageHwdec: String? = null

    /**
     * vo=gpu only: single pass for a picture already at output size, compact intermediates on
     * Mali ([mpvGpuRenderPath]). Never changes what reaches the screen, only how it gets there.
     */
    private fun applyGpuRenderPath(o: MpvImageOptions, sharpen: String, sdr: Boolean, hdr: Boolean,
        property: (String, String, String?) -> Unit) {
        if (configuredVo != "gpu") {
            // Never leave vo=gpu's tuning behind for another renderer in this engine.
            if (gpuRenderPathLabel != null) {
                trySetProperty("fbo-format", "auto")
                trySetProperty("gpu-dumb-mode", "auto")
                gpuRenderPathLabel = null
            }
            return
        }
        val path = mpvGpuRenderPath(
            vo = configuredVo,
            sourceWidth = getPropertyDouble("video-params/dw", 0.0).toInt(),
            sourceHeight = getPropertyDouble("video-params/dh", 0.0).toInt(),
            surfaceWidth = surfaceWidth, surfaceHeight = surfaceHeight,
            zeroCopyFrames = getPropertyString("hwdec-current")?.trim() == "mediacodec",
            options = o, sharpen = sharpen, shaders = loadedShaderKeys,
            sdrOutput = sdr && !hdr && !hdrPassthroughActive,
            otherRendererWork = sdrToHdr.engaged || deinterlaceGpu || hdrPassthroughActive,
            maliGpu = VideoAccelerationRuntime.current(context).device.device.contains("Mali", ignoreCase = true),
            linearDownscaling = getPropertyString("linear-downscaling")?.trim() != "no",
        )
        property("fbo-format", path.fboFormat, "auto")
        property("gpu-dumb-mode", path.dumbMode, "auto")
        if (path.label != gpuRenderPathLabel) {
            gpuRenderPathLabel = path.label
            Timber.i("%s MPV GPU render path=%s", HDR_AUDIT_TAG, path.label)
        }
    }

    private var shaderRouteLogJob: Job? = null

    /** Diagnostics only: which variant of the loaded shaders runs (planes or RGB twins). */
    private fun logShaderRoute() {
        shaderRouteLogJob?.cancel()
        val keys = loadedShaderKeys
        if (keys.isEmpty()) return
        shaderRouteLogJob = imageScope.launch {
            delay(4_000)
            if (!attached || loadedShaderKeys != keys) return@launch
            // OpenGL MediaCodec zero-copy is one RGB plane too (no chroma shaders run there: they copy back).
            val rgb = rgbPlaneRoute() || (acceleration.zeroCopy && getPropertyString("hwdec-current")?.trim() == "mediacodec")
            Timber.i("%s MPV shader route %s for %s: %d RGB twin passes active", HDR_AUDIT_TAG,
                if (rgb) "rgb-plane" else "planes", keys.joinToString(","), mpvRgbTwinPassCount(renderingPasses()))
        }
    }

    /**
     * Non-SVP processing: 3 s of steady playback, then the configured sample (auto: 6 s).
     * SVP, NNEDI deinterlace, and a loaded heavy luma upscaler use 1 s plus a 2 s sample.
     * SVP also watches native cost and plex-svp bypass.
     * All active processing keeps checking decoder and renderer pressure after warmup. Quality (preset 3)
     * is not installed until the light preset survives one of these samples.
     * One overload takes one fallback step, then the existing pause dialog.
     */
    private fun armRenderCheck() {
        val effective = budgetedImageOptions(imageOptions)
        val signature = mpvRenderCheckSignature(
            shaderKeys = loadedShaderKeys,
            cpuFilters = activeCpuImageFilters,
            deinterlaceEnabled = deinterlaceRequested,
            automaticDeinterlace = deinterlaceAutomatic,
            explicitDeinterlaceFilter = explicitDeinterlaceFilter,
            options = appliedDeband?.let { effective.copy(deband = it) } ?: effective,
            hdrPassthrough = hdrPassthroughActive,
            lowEndGpu = performanceProfile(context).lowEndDevice,
        )
        // Any other filter state ends a "keep watching anyway" for the previous one.
        if (signature != overloadSuspendedSignature) overloadSuspendedSignature = null
        if (signature == renderCheckSignature) return
        renderCheckSignature = signature
        renderCheckJob?.cancel()
        renderCheckJob = null
        if (signature == null || signature == overloadSuspendedSignature || videoImagePreferences(context).filterWatchdogMode == "off") return
        val svpAtStart = "plex-svp" in activeCpuImageFilters
        // SVP preparation must not mute, cover or seek the current playback.
        // The native adapter passes source frames through during asynchronous setup.
        val fastSample = svpAtStart || mpvFastRenderSample(
            deinterlaceEnabled = deinterlaceRequested,
            deinterlaceFilter = deinterlaceFilterKey,
            // EWA kernels are built-in but as heavy as a shader upscaler: same short check.
            heavyScalerLoaded = mpvHeavyScalerLoaded(effective.scaler, loadedShaderKeys) || effective.scaler.startsWith("ewa_"),
        )
        val warmup = if (svpAtStart) MPV_SVP_WARMUP_SECONDS else mpvRenderWarmupSeconds(fastSample)
        val sampleSeconds = mpvRenderSampleSeconds(fastSample, videoImagePreferences(context).frameDropTestSeconds)
        val verdictSecond = warmup + sampleSeconds.toInt()
        // SVP warms up silently in the background (no hint). The watchdog does not count drops
        // until the engine reports itself settled (after start and after each seek), at most
        // MPV_SVP_SETTLE_MAX_SECONDS of playback; a native bypass is still acted on at once.
        renderCheckJob = imageScope.launch {
            var steadySeconds = 0
            var baseline = 0L
            var costBaseline = 0L
            var generation = renderMeasurementGeneration
            var svpSettledSeen = false
            var svpUnsettledSeconds = 0
            val continuity = MpvDropCounterContinuity()
            while (true) {
                delay(1_000)
                if (videoImagePreferences(context).filterWatchdogMode == "off") { renderCheckSignature = null; return@launch }
                if (generation != renderMeasurementGeneration) {
                    generation = renderMeasurementGeneration
                    steadySeconds = 0
                    continuity.reset()
                    // A seek or output change restarts SVP's history: wait for it to settle again.
                    svpSettledSeen = false
                    svpUnsettledSeconds = 0
                }
                val svpNow = "plex-svp" in activeCpuImageFilters
                val fps = if (svpNow) svpOutputFps(displayFps() ?: svpDisplayFps(context), imageOptions.svp) else pipelineFps()
                if (!fileReady || !attached || fps == null || !isPlaying() || com.ambient.tv.ui.player.PlaybackOutputTransition.active() ||
                    getPropertyString("paused-for-cache") == "yes" || getPropertyString("seeking") == "yes" ||
                    !renderSampleSpeedNormal(getPropertyDouble("speed", 1.0))) {
                    steadySeconds = 0
                    continuity.reset()
                    continue
                }
                // Originals still play while SVP warms up behind them (at most two bounded warm-ups:
                // one rebuild after an overload while warming). Not an overload, and not counted
                // towards the settle bound either.
                if (svpNow && !svpSettledSeen && getPropertyString("vf-metadata/plex-svp/warming") == "1") {
                    steadySeconds = 0
                    continuity.reset()
                    continue
                }
                if (svpNow && !svpSettledSeen) {
                    if (getPropertyString("vf-metadata/plex-svp/settled") == "1") svpSettledSeen = true
                    else if (++svpUnsettledSeconds < MPV_SVP_SETTLE_MAX_SECONDS) {
                        // Still starting: start-up stutter is not an overload.
                        steadySeconds = 0
                        continuity.reset()
                        continue
                    }
                }
                renderSampleReader.read(if (svpNow) MPV_SAMPLE_DROPS_SVP else MPV_SAMPLE_DROPS)
                val dropped = renderSampleReader.dropped
                val bypass = renderSampleReader.bypass
                val nativeCost = renderSampleReader.nativeCost
                if (continuity.observe(renderSampleReader.renderDropCount, renderSampleReader.decoderDropCount)) {
                    steadySeconds++
                } else {
                    // A reset of either counter or an unavailable sample cannot qualify a workload.
                    // Keep the immediate native SVP bypass check below, independent of elapsed time.
                    steadySeconds = 0
                    baseline = dropped
                    costBaseline = nativeCost
                }
                if (steadySeconds == warmup) {
                    baseline = dropped
                    costBaseline = nativeCost
                }
                val sampleElapsed = (steadySeconds - warmup).coerceAtLeast(0)
                val costDelta = (nativeCost - costBaseline).coerceAtLeast(0L)
                val reachedVerdict = steadySeconds >= verdictSecond
                if (mpvRenderOverloaded(
                        droppedFrames = if (reachedVerdict) dropped - baseline else 0L,
                        fps = if (reachedVerdict) fps else 0.0,
                        seconds = when {
                            reachedVerdict -> sampleSeconds
                            svpNow && sampleElapsed > 0 -> sampleElapsed.toDouble()
                            else -> 0.0
                        },
                        svpBypassReason = if (svpNow) bypass else 0,
                        // The explicitly adaptive native preset has its own cost
                        // ladder. Keep decoder/render-drop and actual bypass
                        // checks, but don't interrupt its first cost adjustment.
                        svpNativeCostUs = if (svpNow && sampleElapsed > 0 && effective.svpMode != "adaptive") costDelta else 0L,
                    )
                ) {
                    when (videoImagePreferences(context).filterWatchdogMode) {
                        "off" -> return@launch
                        "warn" -> { com.ambient.tv.ui.player.postFilterWatchdogWarning("MPV"); return@launch }
                    }
                    if (sdrToHdr.engaged) {
                        // Prefer removing the optional conversion before the existing effects
                        // watchdog pauses playback. Re-sample the original effects afterward.
                        sdrToHdr.fail()
                        if (sdrToHdr.rollbackFailed) stopUnsafeConversionOutput()
                        else {
                            renderCheckSignature = null
                            updateImageOptions(imageOptions)
                        }
                        return@launch
                    }
                    // Deinterlace and upscaler step first so one overload does not also
                    // drop SVP. Nothing is reduced until the dialog's "reduce" is chosen.
                    if (heavyProcessingStep() != null) {
                        raiseRenderOverload(com.ambient.tv.ui.player.frameDropPercent(dropped - baseline, fps * sampleElapsed)) { fallbackHeavyProcessing() }
                    } else {
                        engageRenderOverload(signature, dropped - baseline, fps, bypass, costDelta, sampleElapsed.toDouble())
                    }
                    return@launch
                }
                if (!reachedVerdict) continue
                // Rendering held a full sample with this processing: the upscaler is not stalling.
                processingGuard.disarm()
                // A smooth source-only sample during async setup cannot qualify
                // SVP or its quality probe. Keep the watchdog running separately.
                val settled = svpNow && getPropertyString("vf-metadata/plex-svp/settled") == "1"
                val passthrough = if (svpNow) getPropertyString("vf-metadata/plex-svp/passthrough") else null
                val starting = svpNow && (passthrough == "5" ||
                    getPropertyString("vf-metadata/plex-svp/backend") == "off" &&
                    (passthrough == null || passthrough == "0"))
                // Do not promote the quality probe during a source-only sample.
                // FEL scheduling is kept on its existing watchdog contract.
                val felScheduled = svpNow && (getPropertyString("vf-metadata/plex-svp/fel-scheduled-frames")?.toLongOrNull() ?: 0L) > 0L
                if (qualityProbePending() && !starting && (settled || felScheduled)) {
                    if (svpQualityProbeFailed) return@launch
                    svpQualityCleared = true
                    svpQualityMemoryKey(effective).let { key ->
                        SvpSessionMemory.rememberQuality(key)
                        if (key != null && svpSeamless(effective.svp) > 0) videoImagePreferences(context).let {
                            it.svpQualityHeldKeys = SvpSessionMemory.storedWith(it.svpQualityHeldKeys, key)
                        }
                    }
                    updateImageOptions(imageOptions)
                    return@launch
                }
                steadySeconds = warmup
                baseline = dropped
                costBaseline = nativeCost
            }
        }
    }

    private var processingGuardJob: kotlinx.coroutines.Job? = null

    /** Ten seconds of actual playback with heavy processing: it does not stall this device. */
    private fun armProcessingGuardRelease() {
        if (processingGuardJob?.isActive == true) return
        processingGuardJob = imageScope.launch {
            var playing = 0
            while (playing < 10) {
                delay(1_000)
                if (fileReady && attached && isPlaying() && getPropertyString("seeking") != "yes") playing++
            }
            processingGuard.disarm()
        }
    }

    private fun readNativeRenderSample(mode: Int, out: DoubleArray): Boolean {
        check(android.os.Looper.myLooper() === workerHandler.looper)
        return !nativeCommandsBlocked() && MpvNativeBridge.nativeReadRenderSample(handle, mode, out)
    }

    private fun qualityProbePending(): Boolean =
        !svpQualityCleared && !svpQualityProbeFailed && "plex-svp" in activeCpuImageFilters &&
            effectiveMpvImageOptions(imageOptions, reducedVideoEffects(context), svpAllowed(context), mpvCheapDefaults(context)).svpMode == "quality"

    /**
     * Same path for dropped frames, native cost, and plex-svp bypass_reason:
     * pause and show the render-overload dialog. Quality can use the
     * lighter preset that held without changing the saved selection. Other modes still
     * drop SVP for the session.
     */
    private fun engageRenderOverload(
        signature: String,
        dropped: Long,
        fps: Double,
        bypass: Int,
        nativeCostUs: Long,
        sampleSeconds: Double,
    ) {
        Timber.w(
            "MPV render overload: drops=%d fps=%.3f bypass=%d costUs=%d sample=%.1f probe=%s sig=%s",
            dropped, fps, bypass, nativeCostUs, sampleSeconds, qualityProbePending(), signature,
        )
        val svpActive = "plex-svp" in activeCpuImageFilters
        // "SVP priority" already skips the picture extras while SVP runs: SVP is the step.
        val extrasSkipped = svpActive && imageOptions.svp.priority
        val reducedSharpening = if (extrasSkipped) null else mpvSharpeningAfterOverload(imageOptions.sharpening, loadedShaderKeys)
        val effective = effectiveMpvImageOptions(imageOptions, reducedVideoEffects(context),
            svpAllowed(context), mpvCheapDefaults(context))
        // Only a deband that actually runs is worth a "reduce" (cheap defaults may already skip it).
        val lighterOptions = if (extrasSkipped) null else mpvImageOptionsAfterOverload(imageOptions,
            lowEndGpu = performanceProfile(context).lowEndDevice && (appliedDeband ?: effective.deband) != "off")
        val svpQuality = svpActive && effective.svpMode == "quality"
        raiseRenderOverload(com.ambient.tv.ui.player.frameDropPercent(dropped, fps * sampleSeconds),
            when (mpvOverloadStep(svpActive, svpQuality, reducedSharpening != null, lighterOptions != null, hdrPassthroughActive)) {
                MpvOverloadStep.SVP -> ({ reduceSvpAfterOverload() })
                MpvOverloadStep.SHARPENING -> ({ updateImageOptions(imageOptions.copy(sharpening = reducedSharpening!!)) })
                MpvOverloadStep.OPTIONS -> ({ updateImageOptions(lighterOptions!!) })
                // Nothing lighter on the GPU path: "reduce" reopens the title on the direct surface.
                MpvOverloadStep.HDR -> ({ failHdrPassthrough(MpvHdrGpuReason.OVERLOAD) })
                MpvOverloadStep.NONE -> null
            })
    }

    /** Quality steps to the preset that held for this playback only. */
    private fun reduceSvpAfterOverload() {
        if ("plex-svp" !in activeCpuImageFilters) return
        if (trySvpAutoLight("render-overload")) return
        if (effectiveMpvImageOptions(imageOptions, reducedVideoEffects(context), svpAllowed(context), mpvCheapDefaults(context)).svpMode == "quality") {
            rememberSurvivedSvpLevel()
            return
        }
        svpOverloaded = true
        updateImageOptions(imageOptions)
        com.ambient.tv.notifications.PlaybackFallbackNotices.post(com.ambient.tv.notifications.PlaybackFallback.SVP_PAUSED, url)
    }

    /**
     * First answer to an SVP overload with an own analysis profile (block 8, pel 4, deep search):
     * the preset's analysis for the rest of this playback, without pausing. False when the
     * preset analysis already runs (nothing lighter here) or it was already tried.
     */
    private fun trySvpAutoLight(cause: String): Boolean {
        if ("plex-svp" !in activeCpuImageFilters || svpAutoLight) return false
        val o = effectiveMpvImageOptions(imageOptions, reducedVideoEffects(context), svpAllowed(context), mpvCheapDefaults(context))
        val probing = o.svpMode == "quality" && mpvSvpAppliedMode(o.svpMode, svpQualityCleared && !svpQualityProbeFailed) != "quality"
        if (!svpAutoLightHelps(o.svp, probing)) return false
        svpAutoLight = true
        svpAutoLightAtMs = SystemClock.elapsedRealtime()
        Timber.w("%s MPV SVP own analysis profile overloaded (%s); preset analysis for this playback", HDR_AUDIT_TAG, cause)
        updateImageOptions(imageOptions)
        com.ambient.tv.notifications.PlaybackFallbackNotices.post(com.ambient.tv.notifications.PlaybackFallback.SVP_SIMPLIFIED, url)
        return true
    }

    /** Preserve the selected SVP mode; use the verified probe mode only for this playback. */
    private fun rememberSurvivedSvpLevel() {
        svpQualityMemoryKey(budgetedImageOptions(imageOptions)).let { key ->
            SvpSessionMemory.forgetQuality(key)
            if (key != null) videoImagePreferences(context).let {
                it.svpQualityHeldKeys = SvpSessionMemory.storedWithout(it.svpQualityHeldKeys, key)
            }
        }
        svpQualityProbeFailed = true
        svpQualityCleared = false
        updateImageOptions(imageOptions)
        val level = context.getString(com.ambient.tv.ui.player.svpModeLabelRes(MPV_SVP_PROBE_MODE))
        com.ambient.tv.notifications.AppNotifications.post(
            com.ambient.tv.notifications.AppNotice(
                key = "playback:svp-level",
                message = com.ambient.tv.R.string.notice_svp_set_to,
                title = com.ambient.tv.R.string.fallback_svp_reduced_title,
                args = listOf(level),
                kind = com.ambient.tv.notifications.NoticeKind.PLAYBACK,
                phase = com.ambient.tv.notifications.NoticePhase.INFO,
                interruptPlayback = true,
            ),
        )
    }


    /**
     * One lighter preset per overload, then the dialog already armed by the caller.
     * Direct output applies nothing. Sparsam still forces its cheap effective view;
     * a reduced session may step live, but it does not rewrite a saved preset.
     */
    private fun heavyProcessingStep(): MpvHeavyBackoff? {
        if (!gpuQualityMode) return null
        val reduced = reducedVideoEffects(context)
        val preferences = videoImagePreferences(context)
        val effective = effectiveMpvImageOptions(imageOptions, reduced, svpAllowed(context), mpvCheapDefaults(context))
        return mpvHeavyProcessingBackoff(
            deinterlaceEnabled = deinterlaceRequested && deinterlaceModeKey != "off",
            deinterlaceMode = deinterlaceModeKey,
            deinterlaceFilter = deinterlaceFilterKey,
            storedDeinterlaceMode = preferences.tvheadendDeinterlaceModeKey,
            storedDeinterlaceFilter = preferences.tvheadendMpvDeinterlaceFilterKey,
            steppedFromNnedi = deinterlaceSteppedFromNnedi,
            allowDeinterlacePersist = false,
            liveImage = imageOptions,
            storedImage = preferences.mpvImageOptions,
            // An overloaded EWA kernel steps to Lanczos like a heavy shader upscaler.
            heavyScalerLoaded = mpvHeavyScalerLoaded(effective.scaler, loadedShaderKeys) || effective.scaler.startsWith("ewa_"),
            saveImageDefaults = false,
        )
    }

    private fun fallbackHeavyProcessing(): Boolean {
        val step = heavyProcessingStep() ?: return false
        deinterlaceUpdateJob?.cancel()
        when (step) {
            is MpvHeavyBackoff.Deinterlace -> {
                val update = step.update
                if (!update.turnedOff) deinterlaceSteppedFromNnedi = true
                val applied = applyDeinterlace(
                    update.mode != "off",
                    update.filter,
                    update.mode == "auto",
                    null,
                )
                if (!applied) return true
                deinterlaceBackoffGeneration++
                postPlaybackNotice(
                    key = "playback:deinterlace-level",
                    message = if (update.turnedOff) com.ambient.tv.R.string.notice_deinterlace_turned_off
                    else com.ambient.tv.R.string.notice_deinterlace_set_yadif,
                )
            }
            is MpvHeavyBackoff.Upscaler -> {
                val update = step.update
                // Lanczos drops the luma shader. applyImageOptions then clears copy-back
                // unless deinterlace, a CPU filter, or another copy-back shader still needs it.
                updateImageOptions(update.live)
                postPlaybackNotice(
                    key = "playback:upscaler-level",
                    message = com.ambient.tv.R.string.notice_upscaler_set_lanczos,
                )
            }
        }
        return true
    }

    private fun postPlaybackNotice(key: String, message: Int) {
        com.ambient.tv.notifications.AppNotifications.post(
            com.ambient.tv.notifications.AppNotice(
                key = key,
                message = message,
                kind = com.ambient.tv.notifications.NoticeKind.PLAYBACK,
                phase = com.ambient.tv.notifications.NoticePhase.INFO,
                interruptPlayback = true,
            ),
        )
    }

    private fun rebuildMpvVideoFilterChain(
        desiredFilters: Map<String, String>,
        desiredDeinterlaceFilter: String?,
    ): Boolean {
        val svpBefore = activeCpuImageFilters["plex-svp"]
        return applyMpvVideoFilterChain(desiredFilters, desiredDeinterlaceFilter).also {
            restartForSeamlessSvp(svpBefore, activeCpuImageFilters["plex-svp"])
        }
    }

    private fun applyMpvVideoFilterChain(
        desiredFilters: Map<String, String>,
        desiredDeinterlaceFilter: String?,
    ): Boolean {
        if (activeCpuImageFilters == desiredFilters && explicitDeinterlaceFilter == desiredDeinterlaceFilter) {
            return trySetProperty("deinterlace", if (desiredDeinterlaceFilter != null || !deinterlaceRequested) "no"
                else if (deinterlaceAutomatic) "auto" else "yes")
        }

        val svpBefore = activeCpuImageFilters["plex-svp"]
        val svpAfter = desiredFilters["plex-svp"]
        if (svpBefore != svpAfter) {
            // A replaced plex-svp starts a new engine (warm-up); the log shows when and why.
            Timber.i("%s MPV SVP filter %s seeking=%s", HDR_AUDIT_TAG, when {
                svpBefore == null -> "add $svpAfter"
                svpAfter == null -> "remove $svpBefore"
                else -> "replace $svpBefore -> $svpAfter"
            }, getPropertyString("seeking"))
        }
        noteOutputTransition()
        // SVP is normally the last filter. Preserve an unchanged prefix when
        // toggling it so existing deinterlace/cleanup filters are not reopened.
        // If deinterlace changes, keep the full rebuild path below.
        if (explicitDeinterlaceFilter == desiredDeinterlaceFilter) {
            val current = activeCpuImageFilters.toList()
            val desired = orderedMpvCpuImageFilters(desiredFilters)
            val prefix = current.zip(desired).takeWhile { (a, b) -> a == b }.size
            for ((label, _) in current.drop(prefix).asReversed()) {
                if (!optionalCommand("vf", "remove", "@$label")) return false
                activeCpuImageFilters.remove(label)
            }
            if (!trySetProperty("deinterlace", if (desiredDeinterlaceFilter != null || !deinterlaceRequested) "no"
                    else if (deinterlaceAutomatic) "auto" else "yes")) return false
            for ((label, filter) in desired.drop(prefix)) {
                if (!optionalCommand("vf", "add", "@$label:$filter")) return false
                activeCpuImageFilters[label] = filter
            }
            return true
        }
        var success = true
        activeCpuImageFilters.keys.toList().forEach { label ->
            if (optionalCommand("vf", "remove", "@$label")) activeCpuImageFilters.remove(label) else success = false
        }
        if (explicitDeinterlaceFilter != null) {
            if (optionalCommand("vf", "remove", "@plex-deint")) explicitDeinterlaceFilter = null else success = false
        }
        if (!success) return false

        if (desiredDeinterlaceFilter != null) {
            setProperty("deinterlace", "no")
            if (optionalCommand("vf", "add", "@plex-deint:$desiredDeinterlaceFilter")) {
                explicitDeinterlaceFilter = desiredDeinterlaceFilter
            } else {
                return false
            }
        } else {
            setProperty("deinterlace", if (!deinterlaceRequested) "no" else if (deinterlaceAutomatic) "auto" else "yes")
        }

        var addSuccess = true
        orderedMpvCpuImageFilters(desiredFilters).forEach { (label, filter) ->
            if (optionalCommand("vf", "add", "@$label:$filter")) {
                activeCpuImageFilters[label] = filter
            } else {
                addSuccess = false
            }
        }
        return addSuccess
    }

    private fun trySetGpuDecoder(copyBack: Boolean, cpuFrames: Boolean = copyBack): Boolean {
        // Image-processing changes must not silently override a Vulkan/software choice.
        // svpCopyBackSession covers the moment before plex-svp is linked into vf.
        // After the filter leaves the chain the latch is cleared, and copy-back
        // stays only for deinterlace, a CPU filter, or a shader that still needs it.
        val svpCpu = svpCopyBackSession && !acceleration.svpResident
        val desired = acceleration.hwdecForProcessing(copyBack || svpCpu, deinterlaceRequested && !deinterlaceGpu,
            cpuFrames = cpuFrames || svpCpu)
        val current = getPropertyString("hwdec")
        if (current == desired) return true
        if (acceleration.residentDynamicHdr && desired != acceleration.hwdec) {
            // The stripping contract belongs to the custom native device.
            failZeroCopy("dynamic_hdr_filter_copyback", remember = false)
            return false
        }
        if (fileReady && acceleration.residentInterop && desired != acceleration.hwdec) {
            // Do not change only hwdec beneath the running AHB/filter chain.
            failZeroCopy("gpu_filter_copyback", remember = false)
            return false
        }
        if (deferHdrTransition("decoder") { refreshImageSource();updateImageOptions(imageOptions) }) return false
        // Zero-copy only from the start of a file: copy→opaque MediaCodec on a running vo=gpu
        // left a black video plane. Keep copy-back until the next open.
        if (desired == MPV_ZERO_COPY_HWDEC && current != null && current.isNotBlank()) return true
        noteOutputTransition()
        return trySetProperty("hwdec", desired)
    }

    private fun updateGpuDecoder(): Boolean {
        val cpu = activeCpuImageFilters.any { (label, filter) ->
            label != "plex-svp" || !filter.endsWith(":hwresident=1")
        }
        return gpuQualityMode && trySetGpuDecoder(
            mpvCopyBackNeeded(loadedShaderKeys, cpu, deinterlaceRequested && !deinterlaceGpu, rgbTwins = acceleration.zeroCopy), cpuFrames = cpu,
        )
    }

    private fun currentMpvLevels(): String? = getPropertyString(MPV_PROP_COLORLEVELS)
        ?.takeIf { it.isNotBlank() } ?: getPropertyString(MPV_PROP_DEC_COLORLEVELS)

    /** CAS curve for the current source; HDR also follows the luma range (limited/full). */
    private fun casTransferProfile(transfer: String?): MpvCasTransferProfile? =
        // SDR profiles do not use levels; avoid native metadata reads on every CAS refresh.
        mpvCasTransferProfile(transfer, if (isMpvHdrTransfer(transfer)) currentMpvLevels() else null)

    private fun normalizeMpvTransfer(value: String?): String? =
        value?.trim()?.lowercase()?.takeIf { it.isNotBlank() }

    private fun currentMpvTransfer(): String? = normalizeMpvTransfer(getPropertyString("video-params/gamma"))

    private fun readNativeTextSample(mode: Int, out: Array<String?>): Boolean {
        check(android.os.Looper.myLooper() === workerHandler.looper)
        return !nativeCommandsBlocked() && MpvNativeBridge.nativeReadTextSample(handle, mode, out)
    }

    private var hdrPassthroughCheckedAt = 0L
    private var lastHdrSurfaceDiagnostic: String? = null

    private fun checkHdrPassthrough(sourceGamma: String?) {
        if (!hdrPassthroughActive || released || !attached) return
        val now = SystemClock.elapsedRealtime()
        // The surface dataspace is a JNI query; twice a second is enough for a 3 s window.
        if (now - hdrPassthroughCheckedAt < 500L && hdr10SwapchainSupported != false) return
        hdrPassthroughCheckedAt = now
        val display = com.ambient.tv.ui.display.defaultDisplay(context)
        val displayRatio = com.ambient.tv.ui.display.displayHdrSdrRatio(display)
        // Only readings while the surface is marked PQ count as proof of the ratio signal.
        com.ambient.tv.ui.display.DisplayHdrRatioEvidence.note(display, displayRatio, hdrOutput = hdrPassthroughMonitor.confirmed)
        val openGlRoute = acceleration.output == "gpu"
        val playing = isPlaying() && getPropertyString("seeking") != "yes" &&
            getPropertyString("paused-for-cache") != "yes" && !com.ambient.tv.ui.player.PlaybackOutputTransition.active()
        textSampleReader.read(MPV_TEXT_HDR_TARGET)
        val facts = MpvHdrPassthroughFacts(
            fileReady = fileReady,
            playing = playing,
            sourceGamma = sourceGamma,
            targetGamma = textSampleReader.first,
            targetPrimaries = textSampleReader.second,
            targetPixelFormat = textSampleReader.third,
            dataSpace = if (fileReady && isMpvHdrTransfer(sourceGamma)) sdrToHdrProperties.outputDataSpace() else 0,
            openGl = openGlRoute,
            dataSpaceReadable = VulkanNativeProbe.available,
            swapchainHdr10 = hdr10SwapchainSupported,
            targetMaxLuma = getPropertyDouble("video-target-params/max-luma", 0.0).takeIf { it > 0.0 },
            targetMaxCll = getPropertyDouble("video-params/max-cll", 0.0).takeIf { it > 0.0 },
            displayHdrSdrRatio = displayRatio,
            displayRatioReliable = com.ambient.tv.ui.display.DisplayHdrRatioEvidence.reliable(display),
        )
        val wasConfirmed = hdrPassthroughMonitor.confirmed
        val wasSwitched = hdrPassthroughMonitor.displaySwitched
        val diagnostic = "target=${facts.targetGamma}/${facts.targetPrimaries}/${facts.targetPixelFormat} " +
            "dataspace=0x${facts.dataSpace.toString(16)} swapchainHdr10=${facts.swapchainHdr10} " +
            "maxLuma=${facts.targetMaxLuma} sourceMaxCll=${facts.targetMaxCll} " +
            "displayHdrSdrRatio=${facts.displayHdrSdrRatio ?: "unavailable"}"
        if (diagnostic != lastHdrSurfaceDiagnostic) {
            Timber.i("%s MPV HDR surface %s", HDR_AUDIT_TAG, diagnostic)
            lastHdrSurfaceDiagnostic = diagnostic
        }
        hdrPassthroughMonitor.update(facts, now)?.let(::failHdrPassthrough)
        if (!wasConfirmed && hdrPassthroughMonitor.confirmed) {
            hdrPassthroughConfirmed = true
            // Marked, not proven: this is the app's own swapchain/dataspace, not the TV's mode.
            Timber.i("%s MPV HDR surface marked (gpu-next, PQ/BT.2020); display=%s max-luma=%s max-cll=%s plausible=%s",
                HDR_AUDIT_TAG, mpvHdrDisplayStateLabel(hdrPassthroughMonitor.displaySwitched),
                facts.targetMaxLuma, facts.targetMaxCll, hdrPassthroughMonitor.metadataPlausible)
        }
        if (wasSwitched != hdrPassthroughMonitor.displaySwitched) {
            hdrDisplaySwitched = hdrPassthroughMonitor.displaySwitched
            Timber.i("%s MPV HDR display %s ratio=%s", HDR_AUDIT_TAG,
                mpvHdrDisplayStateLabel(hdrDisplaySwitched), facts.displayHdrSdrRatio ?: "unavailable")
        }
    }

    private fun failHdrPassthrough(reason: MpvHdrGpuReason) {
        if (hdrGpuFailure != null || !hdrGpuPassthrough) return
        Timber.w("%s MPV HDR passthrough failed: %s", HDR_AUDIT_TAG, reason)
        com.ambient.tv.notifications.PlaybackFallbackNotices.post(com.ambient.tv.notifications.PlaybackFallback.HDR_ADJUSTED, url)
        hdrPassthroughMonitor.fail(reason)
        renderCheckJob?.cancel()
        renderCheckJob = null
        val hold = mpvHdrFailureHold(desiredPlayWhenReady, attached)
        conversionSampleStarted = 0L
        if (hold.pauseNative && dvPrimeTarget == null) setProperty("pause", "yes")
        desiredPlayWhenReady = hold.playIntent
        hdrGpuFailure = reason
    }

    /**
     * Dolby Vision: the PQ base layer looks like HDR10, only the track's DV profile tells. Read
     * once per file as soon as the video track is known, on every route, so the view can keep a
     * DV file off the passthrough before it ever opens there ([dolbyVisionDetected]).
     */
    private fun latchDolbyVisionProfile(): Int? {
        dolbyVisionProfile?.let { return it }
        if (!fileReady || getPropertyDouble(MPV_PROP_VIDEO_TRACK_ID, 0.0) <= 0.0) return null
        val profile = getPropertyDouble(MPV_PROP_DOLBY_VISION_PROFILE, 0.0).toInt().coerceAtLeast(0)
        dolbyVisionProfile = profile
        if (dolbyVisionDetected != (profile > 0)) dolbyVisionDetected = profile > 0
        if (profile > 0) Timber.i("%s MPV Dolby Vision profile %d", HDR_AUDIT_TAG, profile)
        return profile
    }

    /**
     * Runtime standard reported to the players. The passthrough player keeps reporting Dolby
     * Vision after its failure (no flip back to HDR10); the direct route keeps its native DV
     * handling and reports the transfer, its DV reading is [dolbyVisionDetected].
     */
    private fun runtimeSourceHdrStandard(sourceGamma: String?): HdrStandard? {
        val profile = latchDolbyVisionProfile()
        return mpvRuntimeHdrStandard(sourceGamma, profile.takeIf { hdrGpuPassthrough && isMpvHdrTransfer(sourceGamma) })
    }

    private fun decodedMpvHdrTransfer(): String? =
        getPropertyString("video-dec-params/gamma")?.trim()?.lowercase()?.takeIf(::isMpvHdrTransfer)

    private fun currentMpvSourceTransfer(): String? = decodedMpvHdrTransfer() ?: currentMpvTransfer()

    private fun readNativeMpvGeometry(display: Boolean, values: DoubleArray): Boolean =
        MpvNativeBridge.nativeReadGeometry(handle, display, values)

    private fun readMpvGeometry(display: Boolean) {
        check(android.os.Looper.myLooper() === workerHandler.looper)
        if (nativeCommandsBlocked()) geometryReader.clear() else geometryReader.read(display)
    }

    fun sourceDimensions(): Pair<Int, Int>? {
        readMpvGeometry(display = false)
        val width = geometryReader.width.toInt()
        val height = geometryReader.height.toInt()
        return if (width > 0 && height > 0) width to height else null
    }

    private fun currentMpvFittedScale(): Double {
        readMpvGeometry(display = true)
        return mpvFittedScale(geometryReader.width, geometryReader.height, surfaceWidth, surfaceHeight)
    }

    private fun cancelHdrScenePass() {
        hdrTransitions.retire(hdrSceneJob)
        hdrSceneJob = null
        hdrSceneSession?.let { it.abort(); retiredHdrScenes += it }
        hdrSceneSession = null
        hdrSceneBaseFilter = null
        hdrSceneAttempted = true
    }

    private fun cancelHdrSceneForSeek() {
        if (imageOptions.svp.hdrTwoPass) hdrSceneAttempted = true
        if (hdrSceneSession != null || hdrSceneJob != null) cancelHdrScenePassAndRetireFilter()
    }

    private fun cancelHdrScenePassAndRetireFilter() {
        val base = hdrSceneBaseFilter
        cancelHdrScenePass()
        if (base != null && activeCpuImageFilters["plex-svp"]?.contains(":hdr-pass=") == true) {
            val filters = activeCpuImageFilters.toMutableMap()
            filters["plex-svp"] = base
            if (!rebuildMpvVideoFilterChain(filters, explicitDeinterlaceFilter)) failFilterRetirement()
        }
    }

    private fun hdrSceneFilter(base: String): String {
        val session = hdrSceneSession ?: return base
        if (!session.valid() || base != hdrSceneBaseFilter || !base.endsWith(":hwresident=1")) {
            cancelHdrScenePass()
            return base
        }
        // Keep the resident suffix: existing decoder policy checks it.
        return base.removeSuffix(":hwresident=1") + session.mpvOptions() + ":hwresident=1"
    }

    private fun maybeStartHdrScenePass() {
        if (hdrSceneAttempted || hdrSceneJob != null || released || ended || !attached || !fileReady ||
            liveStream || broadcastSource || audioOnly || initialStartPositionMs > 0 ||
            !imageOptions.svp.hdrTwoPass || !imageOptions.svp.withFrameTransport(imageOptions.frameTransport, autoResident = true).hardwareResident ||
            (declaredHdr ?: sourceHdrStandard) != HdrStandard.HDR10_PLUS || !svpAllowed(context) ||
            getPropertyString("seekable") != "yes" || !HdrScenePlanner.supportedSource(url)) return
        val base = activeCpuImageFilters["plex-svp"]?.takeIf { it.endsWith(":hwresident=1") } ?: return
        if (imageOptions.svpMode == "quality" && !svpQualityCleared && !svpQualityProbeFailed) return
        val source = pipelineFps() ?: return
        val target = svpOutputFps(displayFps() ?: svpDisplayFps(context), imageOptions.svp) ?: return
        hdrSceneAttempted = true
        // Do not restart a film after the viewer has already started watching.
        if (positionMs() > 250L) return
        hdrSceneJob = imageScope.launchHdrAnalysis {
            var owned: HdrSceneSession? = null
            var adopted = false
            var held = false
            try {
                coroutineContext.ensureActive()
                hdrSceneHold.acquire()
                held = true
                if (!trySetProperty("pause", "yes") || positionMs() > 250L) return@launchHdrAnalysis
                preparationState.report(com.ambient.tv.ui.player.PlaybackPreparationPhase.SCAN)
                val result = try {
                HdrScenePlanner.scan(context, url, headers, source, target, false, File(context.noBackupFilesDir, "hdr-scene"), preparationState)
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { Timber.w(e, "HDR scene plan unavailable"); null }
                if (result == null) { Timber.i("HDR10+ automatic scene plan not supported for this file"); return@launchHdrAnalysis }
                owned = result
                if (released || !attached || !fileReady || positionMs() > 250L || !imageOptions.svp.hdrTwoPass ||
                    activeCpuImageFilters["plex-svp"] != base || kotlin.math.abs(result.plan.source-source) > 0.0001 ||
                    kotlin.math.abs(result.plan.target-target) > 0.0001) return@launchHdrAnalysis
                // Hold applies to the complete planning/capture lifecycle, not
                // just the second native instance. Never rewind active playback.
                coroutineContext.ensureActive()
                val capture = base.removeSuffix(":hwresident=1") + result.mpvOptions() + ":hwresident=1"
                val device = VideoAccelerationRuntime.capabilities.value.device.device
                val profile = "mpv|$base|${acceleration.hwdec}|$device"
                preparationState.report(com.ambient.tv.ui.player.PlaybackPreparationPhase.CAPTURE, 0f)
                val captureProgress = preparationState.reporter(com.ambient.tv.ui.player.PlaybackPreparationPhase.CAPTURE)
                val analyzed = try {
                    result.withRangeCancellation { result.restoreCapture(profile) || HdrOffscreenAnalysis.mpv(result,capture,acceleration.hwdec,device,captureProgress) }
                } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                catch (e: Exception) { Timber.w(e,"MPV offscreen HDR capture unavailable"); false }
                coroutineContext.ensureActive()
                if (!analyzed) { result.discardIncompleteCapture(); return@launchHdrAnalysis }
                result.persistCapture(profile)
                if (released || ended || !attached || !fileReady || !result.valid() || !imageOptions.svp.hdrTwoPass ||
                    activeCpuImageFilters["plex-svp"] != base) return@launchHdrAnalysis
                // Offscreen renderer has retired. Restart uses the latest user play intent.
                hdrSceneHold.release()
                hdrSceneSession = result
                hdrSceneBaseFilter = base
                adopted = true
                if (!restartHdrScenePass()) cancelHdrScenePass()
            } finally {
                preparationState.clear()
                try { if (!adopted) owned?.cleanupAndAwait() }
                finally { if (held) {
                    hdrSceneHold.release()
                    if (!released && !ended && !nativeAudioReleases.hasUncertainOwnership())
                        setProperty("pause", if (nativePlayWanted) "no" else "yes")
                } }
            }
        }
    }

    private fun restartHdrScenePass(): Boolean {
        val base = hdrSceneBaseFilter ?: return false
        val session = hdrSceneSession ?: return false
        if (!session.valid() || !attached || released) return false
        val filters = activeCpuImageFilters.toMutableMap()
        filters["plex-svp"] = hdrSceneFilter(base)
        if (hdrSceneSession == null) return false
        val wasPlaying = nativePlayWanted
        val resume = positionMs()
        fallbackTrackSelection = listOf("aid", "sid", "speed").map(::getPropertyString)
        setProperty("pause", "yes")
        // Stop the previous decoder first: never create a scene filter on
        // a mid-file frame before the requested full-start loadfile.
        if (!optionalCommand("stop")) {
            setProperty("pause", if (wasPlaying) "no" else "yes")
            return false
        }
        if (!rebuildMpvVideoFilterChain(filters, explicitDeinterlaceFilter)) {
            cancelHdrScenePassAndRetireFilter()
            reopenStream(resume, preferPendingSeek = false)
            setProperty("pause", if (wasPlaying) "no" else "yes")
            return false
        }
        ended = false
        reopenStream(0, preferPendingSeek = false, hdrSceneRestart = true)
        setProperty("pause", if (wasPlaying) "no" else "yes")
        return true
    }

    /**
     * Effective picture options with SVP's GPU budget ([mpvSvpGpuBudget]): the half-size route,
     * and "SVP priority" while SVP interpolates this source.
     */
    private fun budgetedImageOptions(options: MpvImageOptions): MpvImageOptions {
        val base = effectiveMpvImageOptions(options, reducedVideoEffects(context), svpAllowed(context), mpvCheapDefaults(context))
        val interpolates = base.svp.priority && base.svpMode != "off" &&
            "plex-svp" in desiredImageFilters(base, fileReady && isMpvSdrTransfer(currentMpvTransfer()))
        return processingGuard.mpvOptions(url, mpvSvpGpuBudget(base, svpHalfRoute, interpolates))
    }

    private fun desiredImageFilters(o: MpvImageOptions, sdr: Boolean): Map<String, String> =
        if (hdrSceneSession != null && !fileReady) activeCpuImageFilters.toMap() else desiredCopyBackImageFilters(o, sdr)

    private fun hdrResidentAllowed(o: MpvImageOptions): Boolean = acceleration.svpResident &&
        !deinterlaceRequested && o.denoise == "off" && o.deblock == "off" && svpResidentRequested(o.svp.withFrameTransport(o.frameTransport, autoResident = true)) &&
        svpMpvHdrResident(if (dolbyVisionDetected) HdrStandard.DOLBY_VISION else declaredHdr ?: sourceHdrStandard,
            acceleration.decoder)

    /**
     * SVP is on but the display already runs at the source rate (matching switched to 24 Hz
     * before SVP was chosen during playback): nothing to interpolate *at this rate*. Display-mode
     * matching then keeps the desktop rate and the filter is decided again once it applies.
     */
    private var svpWaitingForDisplayRate = false
    private var lastSvpKeptLog: String? = null

    private fun desiredCopyBackImageFilters(o: MpvImageOptions, sdr: Boolean): Map<String, String> = buildMap {
        svpWaitingForDisplayRate = false
        // The GPU hook replaces, never stacks with, FFmpeg's CPU filter.
        // When shader loading failed, retain the existing CPU fallback.
        putAll(mpvCpuImageFilters(o, sdr,
            hardwareDeblock = sdr && o.deblock != "off" && "deblock_${o.deblock}" in loadedShaderKeys,
            hardwareDenoise = sdr && o.denoise != "off" && "denoise_${o.denoise}" in loadedShaderKeys))
        desiredSvpFilter(o, sdr)?.let { put("plex-svp", it) }
    }

    /**
     * plex-svp for the current plan, kept stable across seeks: while its inputs are briefly
     * unknown (seeking, video params or rates not read yet) the attached filter stays, so a
     * seek only resets its history instead of rebuilding and re-warming the engine.
     */
    private fun desiredSvpFilter(o: MpvImageOptions, sdr: Boolean): String? {
        val fresh = plannedSvpFilter(o, sdr)
        val held = activeCpuImageFilters["plex-svp"] ?: return fresh
        val stillWanted = fileReady && hdrSceneSession == null && !svpOverloaded && o.svpMode != "off" && svpAllowed(context)
        val transient = stillWanted && (getPropertyString("seeking") == "yes" || currentMpvTransfer() == null ||
            pipelineFps() == null || displayFps() == null || sourceDimensions() == null)
        val chosen = if (stillWanted) mpvSvpHeldFilter(held, fresh, transient) else fresh
        if (chosen == held && fresh != held) {
            // The held filter still interpolates; a provisional "not needed" plan is not reported.
            svpWaitingForDisplayRate = false
            // Diagnostics: an exported log shows each avoided rebuild and why (once per plan).
            val line = "transient=$transient planned=${fresh ?: "none"}"
            if (line != lastSvpKeptLog) {
                lastSvpKeptLog = line
                Timber.i("%s MPV SVP filter kept %s", HDR_AUDIT_TAG, line)
            }
        } else lastSvpKeptLog = null
        return chosen
    }

    private fun plannedSvpFilter(o: MpvImageOptions, sdr: Boolean): String? {
        adoptRememberedSvpQuality(o)
        if (((sdr && declaredHdr == null && !dolbyVisionDetected) ||
                ((hdrImageTransfer || declaredHdr != null || dolbyVisionDetected) && hdrResidentAllowed(o))) && !svpOverloaded && svpAllowed(context)) {
            // Quality waits on light. Sparsam already forced svpMode off above this call.
            val mode = mpvSvpAppliedMode(o.svpMode, svpQualityCleared && !svpQualityProbeFailed)
            val tuning = if ((o.svpMode == "quality" && mode != "quality") || svpAutoLight) svpProbeOptions(o.svp) else o.svp
            val size = sourceDimensions()
            val resident = acceleration.svpResident && !deinterlaceRequested && o.denoise == "off" && o.deblock == "off" &&
                svpResidentRequested(tuning, size?.first, size?.second)
            // Unsupported HDR geometry must never select the old SDR CPU filter.
            if ((!sdr || declaredHdr != null || dolbyVisionDetected) && !resident) return null
            val display = displayFps() ?: svpDisplayFps(context)
            svpWaitingForDisplayRate = mode != "off" &&
                (svpDecision(pipelineFps(), display, tuning, size?.first, size?.second) as? SvpDecision.Skip)?.reason == SvpInactiveReason.NOT_NEEDED
            return mpvSvpFilter(mode, pipelineFps(), display, tuning, size?.first, size?.second,
                hardwareResident = resident, seamless = svpSeamless(tuning),
                parallel = tuning.parallel && MpvNativeFeatures.SVP_PARALLEL in MpvNativeFeatures.current,
                gpuMotion = tuning.gpuMotion && MpvNativeFeatures.SVP_GPU_MOTION in MpvNativeFeatures.current,
                codecVectors = codecVectorDecode && tuning.codecVectors,
                frameModeSupported = MpvNativeFeatures.SVP_FRAME_MODE in MpvNativeFeatures.current,
                frameModeResidentSupported = MpvNativeFeatures.SVP_FRAME_MODE_RESIDENT in MpvNativeFeatures.current)
                ?.let { hdrSceneFilter(it) }
        }
        return null
    }

    /** [svpSeamlessLevel] for this player: needs the native option and a source that can restart. */
    private fun svpSeamless(options: com.ambient.tv.data.local.SvpOptions): Int = svpSeamlessLevel(options,
        nativeSupported = MpvNativeFeatures.SVP_SEAMLESS in MpvNativeFeatures.current,
        restartable = !liveStream && getPropertyString("seekable") != "no",
        warmSupported = MpvNativeFeatures.SVP_SEAMLESS_WARM in MpvNativeFeatures.current)

    /**
     * A seamless plex-svp was attached while playback already runs (SVP switched on, the
     * quality preset replaced the probe, the display rate changed): restart at the current
     * position so the player waits for SVP instead of letting the audio run ahead.
     */
    private fun restartForSeamlessSvp(before: String?, after: String?) {
        if (!fileReady || !svpSeamlessNeedsRestart(before, after, awaitingPlaybackStart, getPropertyString("seeking") == "yes")) return
        // The HDR scene pass manages its own replay from the start of the file.
        if (hdrSceneSession != null || ":hdr-pass=" in before.orEmpty() || ":hdr-pass=" in after.orEmpty()) return
        val position = getPropertyDouble("time-pos", -1.0).takeIf { it >= 0.0 } ?: return
        Timber.i("%s MPV SVP seamless attach in running playback; restart at %.3f", HDR_AUDIT_TAG, position)
        svpRestartMarks.requested("attach")
        optionalCommand("seek", position.toString(), "absolute+exact")
    }

    /**
     * Diagnostics only: one line about five seconds after each start or seek with SVP in the
     * chain. It shows how long the player waited for the first picture, when SVP settled and
     * what was lost meanwhile, so the seamless levels can be compared on a device.
     */
    private fun logSvpRestart() {
        val mark = svpRestartMarks.restarted(SystemClock.elapsedRealtime(), if (awaitingPlaybackStart) "start" else "seek")
        svpRestartLogJob?.cancel()
        if ("plex-svp" !in activeCpuImageFilters) return
        fun count(name: String) = getPropertyString(name)?.toLongOrNull() ?: 0L
        val drops = count("frame-drop-count"); val decoderDrops = count("decoder-frame-drop-count")
        val delayed = count("vo-delayed-frame-count"); val mistimed = count("mistimed-frame-count")
        val level = Regex(":seamless=(\\d)").find(activeCpuImageFilters["plex-svp"].orEmpty())?.groupValues?.get(1) ?: "0"
        svpRestartLogJob = imageScope.launch {
            var settledAfterMs = -1L
            var originalsSeen = false
            repeat(50) {
                delay(100)
                if (released || "plex-svp" !in activeCpuImageFilters) return@launch
                if (getPropertyString("vf-metadata/plex-svp/passthrough") == "5") originalsSeen = true
                if (settledAfterMs < 0 && getPropertyString("vf-metadata/plex-svp/settled") == "1")
                    settledAfterMs = SystemClock.elapsedRealtime() - mark.restartedAtMs
            }
            // seamless=3: how long originals ran while SVP warmed up, and how it ended
            // (1 settled, 2 bound reached, 3 rebuilt after an overload while warming, 0 ended by
            // the stream; -1 no warm-up).
            val warmMs = if (level == "3") getPropertyString("vf-metadata/plex-svp/warm-ms")?.toLongOrNull() ?: -1L else -1L
            val warmEnd = if (level == "3") getPropertyString("vf-metadata/plex-svp/warm-end")?.toIntOrNull() ?: -1 else -1
            Timber.i("%s MPV SVP restart kind=%s seamless=%s wait_ms=%d settled_ms=%d warm_ms=%d warm_end=%d originals=%s " +
                "dropped=%d decoder_dropped=%d delayed=%d mistimed=%d transport=%s",
                HDR_AUDIT_TAG, mark.kind, level, mark.waitMs, settledAfterMs, warmMs, warmEnd, originalsSeen,
                count("frame-drop-count") - drops, count("decoder-frame-drop-count") - decoderDrops,
                count("vo-delayed-frame-count") - delayed, count("mistimed-frame-count") - mistimed,
                getPropertyString("vf-metadata/plex-svp/transport"))
        }
    }

    /** Key of a held quality preset for the current cadence and size (see [SvpSessionMemory]). */
    private fun svpQualityMemoryKey(o: MpvImageOptions): String? {
        val size = sourceDimensions()
        return SvpSessionMemory.qualityKey(o.frameTransport, o.svp, pipelineFps(),
            displayFps() ?: svpDisplayFps(context), size?.first, size?.second)
    }

    /** Quality held before for this cadence and size in this process: start there, no probe swap. */
    private fun adoptRememberedSvpQuality(o: MpvImageOptions) {
        if (o.svpMode != "quality" || svpQualityCleared || svpQualityProbeFailed) return
        val key = svpQualityMemoryKey(o)
        // Across app starts only for a seamless start, where a later preset swap would restart playback.
        val stored = key != null && svpSeamless(o.svp) > 0 &&
            key in SvpSessionMemory.storedKeys(videoImagePreferences(context).svpQualityHeldKeys)
        if (!SvpSessionMemory.qualityHeld(key) && !stored) return
        svpQualityCleared = true
        Timber.i("%s MPV SVP quality held earlier for this cadence; starting at quality", HDR_AUDIT_TAG)
    }

    private fun refreshImageSource() {
        if (released || hdrTransitions.waiting || filterRetirementFailed) return
        if (fileReady) textSampleReader.read(MPV_TEXT_TRANSFER)
        val transfer = if (fileReady) normalizeMpvTransfer(textSampleReader.first) else null
        // Decoded HDR still takes precedence; no persistent source metadata cache.
        val sourceGamma = if (fileReady) normalizeMpvTransfer(textSampleReader.second)
            ?.takeIf(::isMpvHdrTransfer) ?: transfer else null
        val hdr = isMpvHdrTransfer(sourceGamma)
        if (hdrImageTransfer != hdr) hdrImageTransfer = hdr
        val sdrConfirmed = fileReady && isMpvSdrTransfer(sourceGamma)
        if (sourceSdrConfirmed != sdrConfirmed) sourceSdrConfirmed = sdrConfirmed
        sourceHdrStandard = runtimeSourceHdrStandard(sourceGamma)
        if (fileReady && acceleration.gpu && imageOptions.frameTransport in setOf("resident", "copy") &&
            sourceHdrStandard in setOf(HdrStandard.DOLBY_VISION, HdrStandard.HDR10_PLUS) &&
            acceleration.decoder != "software" && !acceleration.residentDynamicHdr &&
            !acceleration.preserveDynamicMetadata) {
            failZeroCopy("dynamic_hdr_discovered", remember = false)
            return
        }
        // Software P10.1 is admitted only by the explicit HDR10-compatible policy. The
        // monitor still verifies target transfer, primaries and the producer dataspace.
        if (dolbyVisionDetected && hdrPassthroughActive && !(softwareDv && dolbyVisionProfile == 10))
            failHdrPassthrough(MpvHdrGpuReason.DOLBY_VISION)
        checkHdrPassthrough(sourceGamma)
        // Network/live inputs may omit HDR until decoding starts. Reopen once on GL
        // rather than leaving the direct codec surface to present HDR as SDR.
        if (!gpuQualityMode && needsHdrToSdr(sourceHdrStandard) && fallbackAcceleration("hdr_to_sdr")) return
        // HDR found only now on a zero-copy plan: tone mapping runs on copy-back (not a zero-copy failure).
        if (gpuQualityMode && acceleration.zeroCopy && !zeroCopyRetried && needsHdrToSdr(sourceHdrStandard)) {
            failZeroCopy("hdr_to_sdr", remember = false)
            return
        }
        if (!gpuQualityMode) return
        if (fileReady && deinterlaceGpu) {
            textSampleReader.read(MPV_TEXT_DECODER)
            if (!mpvVulkanDeinterlaceDecoderEligible(acceleration, textSampleReader.first, textSampleReader.second)) {
                deinterlaceGpuRejected = true
                applyDeinterlace(true, appliedDeinterlaceKey, deinterlaceAutomatic, null, preferGpu = false)
            }
        }
        // current-vo / gpu-api arrive after the first decoded frame on some EGL/Vulkan paths.
        // Replan once they settle; gpu-next-only shaders need the confirmed Vulkan API.
        textSampleReader.read(MPV_TEXT_ROUTE)
        val shaderVo = textSampleReader.first ?: configuredVo
        val shaderApi = textSampleReader.second ?: "pending"
        if (shaderVo != lastShaderRouteVo || shaderApi != lastShaderRouteApi) {
            lastShaderRouteVo = shaderVo
            lastShaderRouteApi = shaderApi
            nativeShaderRefreshRequired = true
            shaderRetryAfterMs = 0L
        }
        refreshSdrCurve()
        if (probeShieldBroadcast()) return
        // container-fps arrives after the first setDeinterlace. Re-plan once per verdict so a
        // field-rate live input switches to the single-rate deinterlacer (50 fps, not 100).
        if (broadcastSource && deinterlaceRequested && fileReady && deinterlaceUpdateJob?.isActive != true) {
            val fieldRate = mpvSingleRateDeinterlace(broadcastSource, containerFps(), appliedDeinterlaceKey, shieldSoftwareDecode)
            if (fieldRate != deinterlaceSingleRate && fieldRate != deinterlaceSingleRateAttempt) {
                deinterlaceSingleRateAttempt = fieldRate
                setDeinterlace(true, appliedDeinterlaceKey, deinterlaceAutomatic)
            }
        }
        // Read live source metadata; target-trc changes video-target-params, not video-params.
        if (sdrToHdr.engaged && (sourceGamma == "linear" || !isMpvSdrTransfer(sourceGamma))) {
            sdrToHdr.reset()
            if (sdrToHdr.rollbackFailed) stopUnsafeConversionOutput()
        }
        // Geometry only matters once SDR (or HDR-safe) shaders can load; skip the reads otherwise.
        val sdrTransfer = transfer != null && (isMpvSdrTransfer(transfer) || isMpvHdrTransfer(transfer))
        // One JNI transition for the two live display dimensions, reused by all decisions.
        if (sdrTransfer) readMpvGeometry(display = true)
        val decodedWidth = if (sdrTransfer) geometryReader.width else 0.0
        val decodedHeight = if (sdrTransfer) geometryReader.height else 0.0
        val fittedScale = if (sdrTransfer) {
            mpvFittedScale(decodedWidth, decodedHeight, surfaceWidth, surfaceHeight)
        } else 0.0
        val upscaling = if (sdrTransfer) fittedScale > MPV_ANY_UPSCALE_SCALE else lastImageUpscaling
        val lumaEligible = if (sdrTransfer) {
            mpvLumaUpscalerWouldRun(
                effectiveMpvImageOptions(imageOptions, reducedVideoEffects(context), svpAllowed(context), mpvCheapDefaults(context)).scaler,
                fittedScale,
            )
        } else lastLumaShaderEligible
        // Capture at the same point as the previous string signature. Off mode still skips
        // all SVP-specific queries; avoid a formatted string and source-size Pair per refresh.
        val svpEnabled = imageOptions.svpMode != "off"
        val svpPermitted = svpEnabled && svpAllowed(context)
        val svpSourceFps = if (svpEnabled) pipelineFps() else null
        val svpTargetFps = if (svpEnabled) displayFps() ?: svpDisplayFps(context) else null
        if (svpEnabled) readMpvGeometry(display = false)
        val svpWidth = if (svpEnabled) geometryReader.width.toInt() else 0
        val svpHeight = if (svpEnabled) geometryReader.height.toInt() else 0
        // Only a native compute overload removes SVP work; format/timing passthrough is reported, not escalated.
        val svpInChain = "plex-svp" in activeCpuImageFilters
        if (svpInChain) renderSampleReader.read(MPV_SAMPLE_SVP_RUNTIME)
        val svpBypass = if (svpInChain) renderSampleReader.bypass else 0
        svpRuntimeReason = if (svpInChain) svpRuntimeReason(svpBypass, renderSampleReader.passthrough) else null
        // Status display and its log read the real (string) metadata; the watchdog and the
        // display-rate decision above keep their previous input unchanged.
        if (svpInChain) renderSampleReader.readSvpStatus()
        svpStatusReason = if (svpInChain) svpRuntimeReason(renderSampleReader.statusBypass, renderSampleReader.statusPassthrough) else null
        logSvpRuntime(svpInChain)
        // Do not wait out the frame sample when native already bypassed a heavy mode.
        // An own analysis profile first falls back to the preset's analysis, without a pause; the
        // rebuilt filter gets time to report before a bypass counts again (metadata may lag).
        if (mpvSvpNativeOverloaded(svpBypass, 0L, 0.0) && !svpOverloaded && !renderOverloaded &&
            SystemClock.elapsedRealtime() - svpAutoLightAtMs >= MPV_SVP_AUTO_LIGHT_GRACE_MS &&
            (renderCheckSignature == null || renderCheckSignature != overloadSuspendedSignature)) {
            if (!trySvpAutoLight("native-bypass")) engageRenderOverload("plex-svp-bypass", 0L, 0.0, svpBypass, 0L, 0.0)
        }
        val geometrySurfaceWidth = surfaceWidth
        val geometrySurfaceHeight = surfaceHeight
        // Range metadata can settle after the first frame without changing gamma or geometry.
        // Rebuild a loaded CAS profile once it changes, respecting the normal retry backoff.
        val transferProfileChanged = mpvTransferAwareShaderLoaded(loadedShaderKeys) &&
            casTransferProfile(transfer)?.suffix != loadedShaderTransferKey
        val svpSignatureChanged = lastSvpSignature.update(svpEnabled, svpPermitted, svpSourceFps,
            svpTargetFps, svpWidth, svpHeight)
        val geometryChanged = lastImageGeometry.update(sdrTransfer, decodedWidth, decodedHeight,
            geometrySurfaceWidth, geometrySurfaceHeight)
        // vo=gpu: the single-pass route depends on zero-copy, which the decoder settles late.
        val renderHwdec = if (configuredVo == "gpu") getPropertyString("hwdec-current")?.trim() else null
        val renderHwdecChanged = renderHwdec != lastImageHwdec
        if (transfer != lastImageTransfer || upscaling != lastImageUpscaling ||
            lumaEligible != lastLumaShaderEligible || svpSignatureChanged ||
            geometryChanged || renderHwdecChanged ||
            ((imageApplyStale || nativeShaderRefreshRequired || transferProfileChanged) &&
                imageUpdateJob?.isActive != true &&
                SystemClock.elapsedRealtime() >= shaderRetryAfterMs)
        ) {
            lastImageTransfer = transfer
            lastImageUpscaling = upscaling
            lastLumaShaderEligible = lumaEligible
            lastImageHwdec = renderHwdec
            updateImageOptions(imageOptions)
        }
    }

    /**
     * Diagnostics only, no effect on playback: one log line per change of what plex-svp does,
     * so an exported log shows whether it interpolates and with which backend and transport.
     * The metadata is read at most once a second and only until the engine reports a backend.
     */
    private fun logSvpRuntime(inChain: Boolean) {
        if (!inChain) { svpLoggedState = null; return }
        val reason = svpStatusReason
        if (reason != null) {
            if (reason.name != svpLoggedState) {
                svpLoggedState = reason.name
                Timber.i("%s MPV SVP not interpolating reason=%s", HDR_AUDIT_TAG, reason.name)
            }
            return
        }
        if (svpLoggedState == "running") return
        val now = SystemClock.elapsedRealtime()
        if (now < svpLogRetryAtMs) return
        svpLogRetryAtMs = now + 1_000L
        val backend = getPropertyString("vf-metadata/plex-svp/backend")
        // "off" until the engine exists; the filter has not seen a frame yet.
        if (backend != "cpu" && backend != "vulkan") return
        svpLoggedState = "running"
        Timber.i("%s MPV SVP interpolating backend=%s transport=%s filter=%s", HDR_AUDIT_TAG, backend,
            getPropertyString("vf-metadata/plex-svp/transport"), activeCpuImageFilters["plex-svp"])
    }

    private fun materializeShader(shader: MpvShaderAsset, transferProfile: MpvCasTransferProfile?, gpuNextVulkan: Boolean): File? = runCatching {
        imageShaderCache.materialize(shader, transferProfile, gpuNextVulkan)
    }.onFailure { error ->
        Timber.e(error, "Could not prepare MPV image shader %s", shader.fileName)
    }.getOrNull()

    fun videoTracks(): List<MpvTrack> = tracks("video")
    fun preferredAudioTrack(language: String?): MpvTrack? = com.ambient.tv.ui.player.choosePreferredAudioTrack(
        audioTracks(), language, audioSession.settings.tracks,
    ) { com.ambient.tv.ui.player.AudioTrackMetadata(it.language, it.title, it.channels) }

    override fun chapters(): List<com.ambient.tv.domain.model.VideoChapter> = buildList {
        val count = getPropertyDouble("chapter-list/count", 0.0).toInt().coerceIn(0, 2_000)
        repeat(count) { index ->
            val seconds = getPropertyDouble("chapter-list/$index/time", -1.0)
            if (seconds >= 0 && seconds.isFinite()) add(com.ambient.tv.domain.model.VideoChapter(
                (seconds * 1000).toLong(), getPropertyString("chapter-list/$index/title")))
        }
    }

    private val externalSubtitleRequests = mutableSetOf<String>()
    fun ensureExternalSubtitle(track: com.ambient.tv.domain.model.MediaTrack) {
        val url = track.externalUrl ?: return
        if (!fileReady || released || !externalSubtitleRequests.add(url)) return
        val title = (track.title ?: track.languageCode ?: track.language ?: "") + if (track.forced) " [Forced]" else ""
        // sub-add supports detached execution; never wait on a subtitle HTTP request on the UI thread.
        if (nativeCommandsBlocked()) return
        val result = MpvNativeBridge.nativeCommand(handle, arrayOf("async", "sub-add", url, "auto", title, track.languageCode ?: track.language ?: ""))
        if (result < 0) Timber.w("MPV external subtitle could not be scheduled (%d)", result)
    }

    fun selectExternalSubtitle(track: com.ambient.tv.domain.model.MediaTrack) {
        val url = track.externalUrl ?: return
        require(fileReady && !nativeCommandsBlocked()) { "Subtitle renderer is not ready" }
        val title = (track.title ?: track.languageCode ?: track.language ?: "") + if (track.forced) " [Forced]" else ""
        requestedSubtitleId = null
        externalSubtitleRequests.add(url)
        // "select" also selects an already loaded external track; never infer it from list order.
        check(MpvNativeBridge.nativeCommand(handle, arrayOf("async", "sub-add", url, "select", title, track.languageCode ?: track.language ?: "")) >= 0)
    }

    fun audioTracks(): List<MpvTrack> = tracks("audio")
    fun currentSpeed(): Float = getPropertyDouble("speed", 1.0).toFloat()
    fun subtitleTracks(): List<MpvTrack> = tracks("sub")

    fun selectVideo(id: Int?) {
        if (deferHdrTransition("video-track") { selectVideo(id) }) return
        if (hdrSceneSession != null || hdrSceneJob != null) cancelHdrScenePassAndRetireFilter()
        setProperty("vid", id?.toString() ?: "auto")
    }
    fun selectAudio(id: Int?) {
        val selection = id?.toString() ?: "auto"
        if (!trySetProperty("aid", selection)) return
        fallbackTrackSelection = fallbackTrackSelection?.mapIndexed { index, value -> if (index == 0) selection else value }
        // The actual decoder format is asynchronous. Wait for native acknowledgement,
        // never re-plan against the outgoing track or a fixed timer.
        audioAoInitRetried = false
        audioDroppedSinceNs = 0L
        audioOutputMissingSinceMs = 0L
        audioReplanPending = true
    }
    fun selectSubtitle(id: Int?) {
        val selection = id?.toString() ?: "no"
        requestedSubtitleId = selection
        // A restore captured before the current selection must not override this command.
        fallbackTrackSelection = fallbackTrackSelection?.mapIndexed { index, value -> if (index == 1) selection else value }
        setProperty("sid", selection)
    }

    fun cycleAudioTrack(): String? {
        val tracks = audioTracks()
        if (tracks.isEmpty()) return null
        val index = tracks.indexOfFirst { it.selected }
        val next = tracks[(if (index < 0) 0 else index + 1) % tracks.size]
        selectAudio(next.id)
        return next.label
    }

    fun cycleSubtitleTrack(): String? {
        val tracks = subtitleTracks()
        val selected = tracks.indexOfFirst { it.selected }
        if (tracks.isEmpty() || selected == tracks.lastIndex) {
            selectSubtitle(null)
            return null
        }
        val next = tracks[if (selected < 0) 0 else selected + 1]
        selectSubtitle(next.id)
        return next.label
    }

    private fun tracks(type: String): List<MpvTrack> = trackSnapshot().tracks(type)

    private val trackCache = MpvTrackSnapshotCache(MPV_TRACK_SELECTION_PROPERTIES)

    private fun readNativeTrackSelection(out: Array<String?>): Boolean {
        check(android.os.Looper.myLooper() === workerHandler.looper)
        return !nativeCommandsBlocked() && MpvNativeBridge.nativeReadTrackSelection(handle, out)
    }

    private fun readNativeTrackEntry(index: Int, text: Array<String?>, numbers: DoubleArray): Boolean {
        check(android.os.Looper.myLooper() === workerHandler.looper)
        return !nativeCommandsBlocked() && MpvNativeBridge.nativeReadTrackEntry(handle, index, text, numbers)
    }

    /** Reuse the read-only track lists until count, selection or file generation changes. */
    @Synchronized
    private fun trackSnapshot(): MpvTrackSnapshot {
        val count = (observedDouble("track-list/count") ?: getPropertyDouble("track-list/count", 0.0)).toInt().coerceAtLeast(0)
        return trackCache.refreshBatch(count, trackReader::readSelection) {
            buildList {
                repeat(count) { i -> trackReader.readEntry(i)?.let { add(it) } }
            }
        }
    }

    @Synchronized
    private fun invalidateTracks() {
        trackCache.invalidate()
    }

    fun positionMs(): Long {
        dvPrimeTarget?.let { return it }
        // A reopen can still expose the old file's clock until FILE_LOADED. Missing time-pos
        // during detach/VO teardown uses NaN so it cannot be mistaken for a real seek to zero.
        if (fileReady) lastPlaybackPositionMs = mpvConfirmedPositionMs(
            getPropertyDouble("time-pos", Double.NaN), lastPlaybackPositionMs,
        )
        return lastPlaybackPositionMs.coerceAtLeast(0L)
    }
    fun durationMs(): Long = ((if (isObserved("duration")) observedDouble("duration") ?: 0.0
        else getPropertyDouble("duration", 0.0)).coerceAtLeast(0.0) * 1000.0).toLong()
    fun isPaused(): Boolean = if (dvPrimeTarget != null) !desiredPlayWhenReady
        else observedFlag("pause") ?: (getPropertyString("pause") == "yes")
    fun isPlaying(): Boolean = dvPrimeTarget == null && !released && loaded && !isPaused() && !ended && errorMessage == null
    private fun restoreSdrSurface(): Boolean {
        val original = sdrSurfaceOriginal ?: return true
        sdrSurfaceOriginal = null
        val surface = attachedSurface?.takeIf { it.isValid } ?: return true
        // A new swapchain may already have switched to PQ/HLG. Never overwrite it.
        return runCatching {
            !VulkanNativeProbe.available || VulkanNativeProbe.dataSpace(surface) !in MPV_SDR_SURFACE_DATASPACES ||
                VulkanNativeProbe.restoreDataSpace(surface, original)
        }.getOrDefault(false)
    }

    /**
     * Configured SDR curve for target-trc ([mpvSdrCurveTransfer]). Auto reads the display's HDR state from
     * the HDR/SDR ratio (API 34+) with the R1 evidence; below API 34 there is no ratio, so Auto stays BT.1886.
     */
    private fun sdrCurveTransfer(): String {
        val display = com.ambient.tv.ui.display.defaultDisplay(context)
        return mpvSdrCurveTransfer(videoImagePreferences(context).mpvSdrCurveKey,
            mpvSdrAutoDisplayInHdr(com.ambient.tv.ui.display.displayHdrSdrRatio(display),
                com.ambient.tv.ui.display.DisplayHdrRatioEvidence.reliable(display)))
    }

    /** SDR curve last sent as target-trc; null while target-trc is not an SDR curve (PQ, auto, conversion). */
    private var appliedSdrCurve: String? = null
    private var sdrCurveCheckedAtMs = 0L

    /**
     * Auto follows the display: after a display or HDR/SDR mode change (re-read every 2 s while playing)
     * the SDR curve is updated in place; the surface tag follows via [syncSdrSurface].
     */
    private fun refreshSdrCurve() {
        val applied = appliedSdrCurve ?: return
        val now = SystemClock.elapsedRealtime()
        if (now - sdrCurveCheckedAtMs < 2_000L) return
        sdrCurveCheckedAtMs = now
        if (sdrToHdr.engaged) return
        val desired = sdrCurveTransfer()
        if (mpvSdrCurveNeedsUpdate(applied, desired, getPropertyString("target-trc")) && trySetProperty("target-trc", desired)) {
            appliedSdrCurve = desired
            Timber.i("%s MPV SDR curve re-evaluated: %s -> %s", HDR_AUDIT_TAG, applied, desired)
        }
    }

    /** Surface tag requested for SDR GPU output, null while untagged (stats). */
    @Volatile var sdrSurfaceDataSpace: Int? = null
        private set

    private fun syncSdrSurface() {
        if (released || !attached || !fileReady || sdrSurfaceFailed) return
        val surface = attachedSurface?.takeIf { it.isValid } ?: return
        if (!VulkanNativeProbe.available) return
        val vo = getPropertyString("current-vo")
        val desired = mpvSdrSurfaceDataSpaceLazy(
            vo = vo,
            sourceTransfer = { getPropertyString("video-params/gamma") },
            filteredTransfer = { getPropertyString("video-out-params/gamma") },
            primaries = { getPropertyString("video-params/primaries") },
            targetTransfer = { getPropertyString("video-target-params/gamma") },
            targetPrimaries = { getPropertyString("video-target-params/primaries") },
            converting = sdrToHdr.engaged,
            toneMappedToSdr = gpuQualityMode && !hdrPassthroughActive && needsHdrToSdr(sourceHdrStandard ?: declaredHdr),
            hasCustomColorProfile = { mpvHasCustomColorProfile { getPropertyString(it) } },
        )
        sdrSurfaceDataSpace = desired
        if (desired == null) {
            if (!restoreSdrSurface()) stopUnsafeConversionOutput()
            return
        }
        try {
            val current = VulkanNativeProbe.dataSpace(surface)
            if (current == desired) return
            if (sdrSurfaceOriginal == null) sdrSurfaceOriginal = current
            if (!VulkanNativeProbe.restoreDataSpace(surface, desired)) error("Native window rejected BT.709")
            Timber.i("HDR-AUDIT MPV SDR surface: %s, vo=%s", mpvSdrSurfaceLabel(desired), vo)
        } catch (e: Exception) {
            if (!restoreSdrSurface()) stopUnsafeConversionOutput()
            sdrSurfaceFailed = true
            Timber.w(e, "MPV SDR surface colour signalling unavailable")
        }
    }

    /**
     * Arms the bitstream start watch for an open whose audio leaves as IEC61937 (passthrough or
     * local AC3). Logs the starting state so a stalled start can be compared with a good one.
     */
    private fun armBitstreamStartWatch() {
        val plan = audioSession.outputPlan()
        if (!plan.encoded || getPropertyString("aid") == "no" || !awaitingPlaybackStart) {
            bitstreamStartWatch.disarm()
            return
        }
        val iecCodec = mpvEncodedOutputCodec(plan.mode) ?: audioSession.sourceCodec
        val suspect = bitstreamOpenHint == false && bitstreamOpenHintCodec == com.ambient.tv.ui.player.normalizeSourceCodec(iecCodec)
        bitstreamStartWatch.arm(android.os.SystemClock.elapsedRealtime(), suspect)
        bitstreamSeekSinceMs = 0L
        bitstreamBlockedProbeAtMs = 0L
        val (iecRate, iecMask) = mpvIec61937Layout(iecCodec)
        val iecDirect = com.ambient.tv.ui.player.AudioPassthroughPolicy.iec61937DirectSupport(iecRate, iecMask)
        com.ambient.tv.ui.player.logAudioRouteLine(
            "MPV bitstream start watch armed mode=${plan.mode} codec=${audioSession.sourceCodec ?: "?"} " +
                "timeout_ms=$MPV_BITSTREAM_START_TIMEOUT_MS iec61937Direct=${iecDirect ?: "?"}@${iecRate}Hz " +
                "testTrack=${bitstreamOpenHint ?: "?"} suspect=$suspect")
        com.ambient.tv.ui.player.logAudioRouteLine(mpvStartProbeLine("file-loaded", 0L, ::getPropertyString))
    }

    /**
     * mpv can open a file and its video decoder but never open the AudioTrack for an IEC61937
     * stream and never send PLAYBACK_RESTART (seen on HDMI-ARC). No AO error arrives, so the
     * AO-init recovery would not run and the player loads forever. After
     * [MPV_BITSTREAM_START_TIMEOUT_MS] of unblocked waiting this rejects the passthrough codec for
     * this playback and reopens at the same position with the PCM plan, like a failed AO init.
     */
    private fun checkBitstreamStart() {
        if (!bitstreamStartWatch.armed) return
        if (!awaitingPlaybackStart || !fileReady || ended) {
            bitstreamStartWatch.disarm()
            return
        }
        val now = android.os.SystemClock.elapsedRealtime()
        // The resume seek of a bitstream start completes only at PLAYBACK_RESTART, which never
        // comes when the IEC61937 AudioTrack never opens (Philips TA1, AC3/DTS over HDMI-ARC):
        // "seeking" stayed yes forever and the watch never counted. A seek may only pause the
        // watch for a bounded time; cache waits are still reported by paused-for-cache.
        val seeking = getPropertyString("seeking") == "yes"
        if (!seeking) bitstreamSeekSinceMs = 0L else if (bitstreamSeekSinceMs == 0L) bitstreamSeekSinceMs = now
        val waitingForCache = getPropertyString("paused-for-cache") == "yes"
        // Everything needed is read (demuxer idle, no cache wait) and still no audio output is
        // open: the seek is not waiting for data but for an output that will not come. Such a
        // seek does not pause the watch, and the stall is detected after a short continuous time.
        val outputStalled = mpvAudioOutputStalled(waitingForCache, getPropertyString("demuxer-cache-idle") == "yes",
            getPropertyString("demuxer-cache-duration")?.toDoubleOrNull(), getPropertyString("current-ao"))
        val seekBlocks = seeking && !outputStalled && now - bitstreamSeekSinceMs < MPV_BITSTREAM_SEEK_BLOCK_MS
        val blocked = !desiredPlayWhenReady || hdrSceneHold.active || dvPrimeTarget != null ||
            (!audioOnly && !attached) ||
            com.ambient.tv.ui.player.PlaybackOutputTransition.active() ||
            waitingForCache || seekBlocks
        if (blocked && now - bitstreamBlockedProbeAtMs >= MPV_BITSTREAM_START_PROBE_MS * 2) {
            bitstreamBlockedProbeAtMs = now
            com.ambient.tv.ui.player.logAudioRouteLine(
                "MPV bitstream start blocked play=$desiredPlayWhenReady hold=${hdrSceneHold.active} dvPrime=${dvPrimeTarget != null} " +
                    "attached=$attached transition=${com.ambient.tv.ui.player.PlaybackOutputTransition.active()} " +
                    "seekingFor_ms=${if (seeking) now - bitstreamSeekSinceMs else 0} " +
                    mpvStartProbeLine("blocked", bitstreamStartWatch.waitedMs, ::getPropertyString))
        }
        when (bitstreamStartWatch.observe(now, blocked, outputStalled)) {
            MpvBitstreamStartWatch.Action.NONE -> Unit
            MpvBitstreamStartWatch.Action.PROBE ->
                com.ambient.tv.ui.player.logAudioRouteLine(mpvStartProbeLine("waiting", bitstreamStartWatch.waitedMs, ::getPropertyString))
            MpvBitstreamStartWatch.Action.EXPIRED -> {
                val line = mpvStartProbeLine("stalled", bitstreamStartWatch.waitedMs, ::getPropertyString)
                com.ambient.tv.ui.player.logAudioRouteLine(line)
                com.ambient.tv.diagnostics.DiagnosticLog.error("playback",
                    "MPV bitstream audio did not start within ${bitstreamStartWatch.waitedMs / 1000} s " +
                        "(codec=${audioSession.sourceCodec ?: "?"}, mode=${audioSession.outputPlan().mode}); reopening with PCM")
                recoverAudioOutputFailure("bitstream start timeout", positionMs())
            }
        }
    }

    private var audioOutputMissingSinceMs = 0L
    /** Reopening the output was tried for the current missing-output episode (after / during an output change). */
    private var audioOutputReloaded = false
    private var audioOutputReloadedInTransition = false
    /** Stereo PCM failed too: the screen's fallback takes over; do not report it twice. */
    private var audioOutputAbandoned = false

    /**
     * Any open, reopen or track switch whose selected audio track never gets an output: mpv has
     * read what it needs (demuxer idle, no cache wait) and should be playing, but no AO is open,
     * so its clock and a pending seek never move and the player looks hung. Unlike the bitstream
     * start watch this also covers PCM and the time after the start. After
     * [MPV_AUDIO_OUTPUT_MISSING_MS] of continuous evidence it re-plans like a failed AO init
     * (bitstream → AC-3 encode or PCM → stereo); when stereo PCM has failed as well, the
     * screen's fallback (server conversion, another player) takes over instead of a hang.
     */
    private fun checkMissingAudioOutput() {
        val transition = com.ambient.tv.ui.player.PlaybackOutputTransition.active()
        // During an output change only an early reload may run, once the display mode is confirmed.
        val candidate = !audioOutputAbandoned && fileReady && !ended && desiredPlayWhenReady &&
            !bitstreamStartWatch.armed && !hdrSceneHold.active && dvPrimeTarget == null &&
            (audioOnly || attached) && (!transition ||
                com.ambient.tv.ui.player.PlaybackOutputTransition.settledFor(MPV_AUDIO_OUTPUT_RELOAD_MS))
        // Cheapest read first: normally an output is open and nothing else is queried.
        val currentAo = if (candidate) getPropertyString("current-ao") else null
        val missing = candidate && mpvAudioOutputMissing(
            currentAo = currentAo,
            currentAudioId = { getPropertyString("current-tracks/audio/id") },
            audioPts = { getPropertyString("audio-pts") },
            paused = { getPropertyString("pause") == "yes" },
            waitingForCache = { getPropertyString("paused-for-cache") == "yes" },
            demuxerIdle = { getPropertyString("demuxer-cache-idle") == "yes" },
        )
        val now = android.os.SystemClock.elapsedRealtime()
        if (!missing) {
            audioOutputMissingSinceMs = 0L
            // An open output ends the episode: a later loss may be reloaded once again.
            if (!currentAo.isNullOrBlank()) {
                audioOutputReloaded = false
                audioOutputReloadedInTransition = false
            }
            return
        }
        if (audioOutputMissingSinceMs == 0L) audioOutputMissingSinceMs = now
        val waited = now - audioOutputMissingSinceMs
        when (mpvMissingAudioOutputStep(waited, audioOutputReloaded, audioOutputReloadedInTransition, transition)) {
            MpvMissingAudioOutputStep.WAIT -> return
            MpvMissingAudioOutputStep.RELOAD -> {
                // An AudioTrack opened while the TV switched its HDMI mode (and with it ARC) can
                // hang without an error; reopening the same output usually succeeds once the
                // switch is over and keeps the planned layout (5.1 instead of stereo).
                // mpv's `ao-reload` does nothing without an output; selecting the track again
                // rebuilds its decoder, filters and output.
                if (transition) audioOutputReloadedInTransition = true else audioOutputReloaded = true
                audioOutputMissingSinceMs = now
                com.ambient.tv.ui.player.logAudioRouteLine(mpvStartProbeLine("no-output-reload", waited, ::getPropertyString))
                getPropertyString("current-tracks/audio/id")?.takeIf { it.isNotBlank() }?.let { track ->
                    setProperty("aid", "no")
                    setProperty("aid", track)
                    audioReplanPending = true
                }
                return
            }
            MpvMissingAudioOutputStep.GIVE_UP -> Unit
        }
        audioOutputMissingSinceMs = 0L
        com.ambient.tv.ui.player.logAudioRouteLine(mpvStartProbeLine("no-output", waited, ::getPropertyString))
        com.ambient.tv.diagnostics.DiagnosticLog.error("playback",
            "MPV audio output did not open within ${waited / 1000} s " +
                "(codec=${audioSession.sourceCodec ?: "?"}, mode=${audioSession.outputPlan().mode}, stereo=${audioSession.forceStereoPcm})")
        if (!audioSession.forceStereoPcm) {
            recoverAudioOutputFailure("no audio output", positionMs())
            return
        }
        abandonAudioOutput("no audio output even as stereo PCM")
    }

    /**
     * mpv gets no usable output even as stereo PCM. The screens own the fallbacks that still
     * work (Plex/Jellyfin: server audio conversion or another player such as Media3; YouTube:
     * Media3; Live TV: its recovery); the "MPV audio:" prefix routes it as an audio failure.
     */
    private fun abandonAudioOutput(reason: String) {
        if (audioOutputAbandoned) return
        audioOutputAbandoned = true
        com.ambient.tv.ui.player.logAudioRouteLine("MPV audio output unavailable ($reason); handing over to the player fallback")
        errorMessage = "MPV audio: $reason"
    }

    private var outputRateLoggedAtMs = 0L

    /**
     * Diagnostics: every 10 s of playback, what mpv actually delivers to the VO against what
     * the source and the display run at, plus the decoder path. Shows e.g. SVP reporting a
     * 60 fps target while only source-rate frames reach the screen, or copy-back after a
     * failed zero-copy import.
     */
    private fun logOutputRate() {
        if (!fileReady || ended || !attached) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - outputRateLoggedAtMs < 10_000L) return
        outputRateLoggedAtMs = now
        val read = { name: String -> getPropertyString(name)?.takeIf { it.isNotBlank() }?.replace(' ', '_') ?: "?" }
        timber.log.Timber.i("MPV output-rate vo=%s hwdec=%s container-fps=%s estimated-vf-fps=%s display-fps=%s " +
            "estimated-display-fps=%s video-sync=%s frame-drop=%s decoder-drop=%s vo-delayed=%s mistimed=%s " +
            "vf=%s svp=%s zeroCopy=%s resident=%s copyBack=%s pause=%s",
            read("current-vo"), read("hwdec-current"), read("container-fps"), read("estimated-vf-fps"),
            read("display-fps"), read("estimated-display-fps"), read("video-sync"), read("frame-drop-count"),
            read("decoder-frame-drop-count"), read("vo-delayed-frame-count"), read("mistimed-frame-count"),
            read("vf"), svpState()?.let { "${it.active}:${it.sourceFps}->${it.targetFps}" } ?: "off",
            acceleration.zeroCopy, acceleration.residentInterop || acceleration.svpResident,
            acceleration.forceCopyBack, read("pause"))
        if (svpState() != null) {
            val m = { key: String -> read("vf-metadata/plex-svp/$key") }
            // bypass: engine reason (1 overload, 2 gate, 3 error); passthrough: adapter reason.
            // The resident GPU path counts its frames as gpu-generated-frames, not interpolated-frames.
            timber.log.Timber.i("MPV SVP state bypass=%s passthrough=%s settled=%s interpolated-frames=%s " +
                "gpu-generated-frames=%s output-frames=%s analysis-us=%s synthesis-us=%s backend=%s transport=%s " +
                "codec-vector-pairs=%s",
                m("bypass"), m("passthrough"), m("settled"), m("interpolated-frames"),
                m("gpu-generated-frames"), m("output-frames"),
                m("analysis-us"), m("synthesis-us"), m("backend"), m("transport"), m("codec-vector-pairs"))
        }
        // GPU cost of every rendered (fresh) frame, per pass: shows whether the VO or SVP
        // limits the output rate (SVP's own stages: "SVP GPU timing" from AmbientSvpReader).
        mpvVoPassSummary(getPropertyString("vo-passes"))?.let {
            timber.log.Timber.i("MPV vo-passes fresh %s surface=%s", it, renderSurfaceSize?.let { (w, h) -> "${w}x$h" } ?: "?")
        }
    }

    private fun checkExpectedPicture() {
        if (!expectedLibraryVideo || !attached || attachedSurface?.isValid != true || !frameDropSampleReady() ||
            !desiredPlayWhenReady || hdrSceneHold.active || dvPrimeTarget != null ||
            com.ambient.tv.ui.player.PlaybackOutputTransition.active()) {
            missingVideoProgress.reset()
            return
        }
        // On GPU routes video-out-params is published only once a frame reaches the VO.
        // Embedded MediaCodec does not expose a portable display counter; use confirmed track loss there.
        val selected = getPropertyDouble(MPV_PROP_VIDEO_TRACK_ID, 0.0) > 0.0
        val missing = !selected || (gpuQualityMode && getPropertyDouble("video-out-params/w", 0.0) <= 0.0)
        if (missingVideoProgress.observe(android.os.SystemClock.elapsedRealtime(), positionMs(), reopenGeneration.toLong(), missing)) {
            if (acceleration.vulkan && fallbackAcceleration("no_video_frames")) { missingVideoProgress.reset(); return }
            // Preserve the requested play intent for the next controller, but never let audio run alone.
            setProperty("pause", "yes")
            errorMessage = context.getString(com.ambient.tv.R.string.player_error_video_decoder)
            missingVideoProgress.reset()
        }
    }

    override fun status(): PlaybackStatus {
        if (nativeCommandsBlocked() || filterRetirementFailed) {
            if (!released) reportUncertainNativeOutput()
            return PlaybackStatus(lastPlaybackPositionMs, 0L, false, false, errorMessage)
        }
        pollEvents()
        if (hdrSceneSession?.valid() == false && fileReady && !ended) {
            val resume = positionMs()
            fallbackTrackSelection = listOf("aid","sid","speed").map(::getPropertyString)
            cancelHdrScenePassAndRetireFilter()
            if (!filterRetirementFailed) reopenStream(resume,preferPendingSeek=false)
            return PlaybackStatus(resume,durationMs(),false,false,errorMessage)
        }
        maybeStartHdrScenePass()
        syncSdrSurface()
        checkExpectedPicture()
        checkBitstreamStart()
        checkMissingAudioOutput()
        logOutputRate()
        if (!vulkanOutputReported && acceleration.vulkan && attached && fileReady &&
            getPropertyString("current-vo") == "gpu-next" && outputPixelFormat() != null) {
            vulkanOutputReported = true
            VideoAccelerationRuntime.reportOutput("mpv")
        }
        val eof = observedFlag("eof-reached") ?: (getPropertyString("eof-reached") == "yes")
        if (!eof) awaitingEofReset = false
        if (loaded && fileReady && !awaitingEofReset && dvPrimeTarget == null && eof && hdrSceneSession?.mode != 1) ended = true
        // Like Media3's isPlaying: an open that has not produced its first frames is not playing
        // yet, so the players keep their buffering spinner instead of a bare black surface.
        return PlaybackStatus(positionMs(), durationMs(), isPlaying() && !awaitingPlaybackStart, ended, errorMessage)
    }
    /** First picture shown (or audio file loaded): ends the watchdog's opening phase. */
    fun openingDone(): Boolean = mpvOpeningDone(fileReady, audioOnly,
        if (fileReady && !audioOnly) getPropertyDouble("video-params/w", 0.0).toInt() else 0)
    fun videoCodec(): String? = getPropertyString("video-codec") ?: getPropertyString("video-format")
    fun audioCodec(): String? = if (isObserved("audio-codec-name")) (observed["audio-codec-name"] as? String)?.takeIf(String::isNotEmpty)
        else getPropertyString("audio-codec-name")

    /** Called by both the native event pump and the existing codec discovery path. */
    fun noteAudioCodecName(codec: String?) {
        if (codec.isNullOrBlank()) return
        audioReplanPending = true
        replanObservedAudio()
    }

    private fun replanObservedAudio() {
        if (!audioReplanPending || !fileReady || nativeCommandsBlocked()) return
        val id = getPropertyString("current-tracks/audio/id")?.takeIf { it.isNotBlank() } ?: run {
            // No audio track is selected (disabled, video-only or still opening). A later
            // aid/codec/AUDIO_RECONFIG event raises the flag again, so stop reading native
            // properties on every idle pump once the absence is explicit or has persisted.
            if (getPropertyString("aid") == "no" || ++audioReplanIdlePolls >= 50) {
                audioReplanPending = false
                audioReplanIdlePolls = 0
            }
            return
        }
        audioReplanIdlePolls = 0
        val codec = getPropertyString("audio-codec-name")?.takeIf { it.isNotBlank() } ?: return
        val channels = getPropertyString("audio-params/channel-count") ?: return
        val rate = getPropertyString("audio-params/samplerate") ?: return
        val signature = listOf(id, codec, channels, rate, getPropertyString("audio-params/format"))
        audioReplanPending = false
        if (signature == appliedAudioSource) return
        appliedAudioSource = signature
        audioSession.selectAudioStream(id)
        applyAudioOptions()
    }
    fun videoSize(): String? {
        readMpvGeometry(display = false)
        val w = geometryReader.width.toInt()
        val h = geometryReader.height.toInt()
        return if (w > 0 && h > 0) "${w}×${h}" else null
    }
    fun videoAspectRatio(): Float? {
        val reported = getPropertyDouble("video-params/aspect", 0.0).toFloat()
        if (reported.isFinite() && reported > 0f) return reported
        readMpvGeometry(display = false)
        val width = geometryReader.width.toFloat()
        val height = geometryReader.height.toFloat()
        return if (width > 0f && height > 0f) width / height else null
    }
    fun containerFps(): Double? = cadenceReads.source()
    private fun readContainerFps(): Double? = getPropertyDouble("container-fps", Double.NaN).takeIf { it.isFinite() && it > 0.0 }
    /**
     * Picture rate leaving the deinterlacer: the SVP source and the expected render rate.
     * Broadcast only (live TV, TVHeadend recordings); other VOD keeps container-fps as before.
     */
    private fun pipelineFps(): Double? = if (broadcastSource) {
        mpvDeinterlacedFps(containerFps(), deinterlaceRequested, appliedDeinterlaceKey, deinterlaceSingleRate)
    } else containerFps()
    fun videoFps(): Double = cadenceReads.filtered()
    private fun readVideoFps(): Double = getPropertyDouble("estimated-vf-fps", 0.0)
    /** Expected output cadence before speed, using the applied chain rather than display Hz. */
    fun targetVideoFps(): Double? {
        if (released || !fileReady || audioOnly) return null
        val svp = svpState()
        return mpvTargetVideoFps(
            sourceFps = containerFps(),
            filteredFps = if (deinterlaceRequested) videoFps() else null,
            svpActive = svp?.active == true,
            svpTargetFps = svp?.targetFps,
            deinterlaceEnabled = deinterlaceRequested,
            deinterlaceAutomatic = deinterlaceAutomatic,
            deinterlaceFilter = appliedDeinterlaceKey,
            deinterlaceSingleRate = deinterlaceSingleRate,
            smoothingFps = smoothingOutputFps(svp),
        )
    }
    /**
     * Display rate while mpv smoothing presents a picture per vsync; null otherwise (or with SVP).
     * Interpolation only works in display-sync mode, so mpv falling back to free-running timing
     * (it reports display-sync-active=no) also falls back to the source cadence here.
     */
    private fun smoothingOutputFps(svp: SvpState? = svpState()): Double? =
        if (smoothingState != MpvSmoothingState.RUNNING || svp?.active == true ||
            getPropertyString("display-sync-active") == "no") null
        else displayFps() ?: smoothingRates?.second
    /** OSD chip while smoothing runs: (source, presented) rates, like SVP's "23.976 → 60". */
    fun smoothingChipRates(): Pair<Double, Double>? {
        if (released || !fileReady || audioOnly) return null
        val output = smoothingOutputFps() ?: return null
        val source = pipelineFps()?.takeIf { it.isFinite() && it > 0.0 } ?: smoothingRates?.first ?: return null
        return source to output
    }
    /** True while [targetVideoFps] and [outputDropCount] count vsyncs of running smoothing. */
    fun smoothingCountsVsyncs(): Boolean = !released && fileReady && !audioOnly && smoothingOutputFps() != null
    fun decoder(): String? = getPropertyString("hwdec-current")?.takeIf { it.isNotBlank() && it != "no" }

    /** Performance OSD: (realtime ms, analysis+synthesis µs) of the previous [svpEngineShare]. */
    private var svpLoadSample: Pair<Long, Long>? = null
    /**
     * Share of wall time the SVP engine spent computing since the previous call, in percent
     * (analysis + synthesis; the engine gives up above about 85 % per source-second). Null
     * without SVP or on the first call.
     */
    fun svpEngineShare(): Double? {
        if (svpState() == null) { svpLoadSample = null; return null }
        val read = { key: String -> getPropertyString("vf-metadata/plex-svp/$key")?.trim()?.toLongOrNull() }
        val cost = (read("analysis-us") ?: return null) + (read("synthesis-us") ?: 0L)
        val now = android.os.SystemClock.elapsedRealtime()
        val previous = svpLoadSample
        svpLoadSample = now to cost
        return mpvSvpEngineShare(previous, now, cost)
    }
    /** Performance OSD: (analysis µs, source pictures) of the previous [svpSearchMsPerPicture]. */
    private var svpSearchSample: Pair<Long, Long>? = null
    /**
     * Milliseconds the motion search took per source picture since the previous call (copy-back
     * engine). Null without SVP, before two samples, across a reset or without new pictures.
     */
    fun svpSearchMsPerPicture(): Double? {
        if (svpState() == null) { svpSearchSample = null; return null }
        val read = { key: String -> getPropertyString("vf-metadata/plex-svp/$key")?.trim()?.toLongOrNull() }
        val analysis = read("analysis-us") ?: return null
        val inputs = read("input-frames") ?: return null
        val previous = svpSearchSample
        svpSearchSample = analysis to inputs
        return mpvSvpSearchMsPerPicture(previous, analysis, inputs)
    }
    /** The time one source picture may take (ms), for [svpSearchMsPerPicture]. */
    fun svpSourceFrameMs(): Double? = pipelineFps()?.takeIf { it.isFinite() && it > 0.0 }?.let { 1000.0 / it }
    /** The preset's analysis replaced the own profile in this playback ([trySvpAutoLight]). */
    fun svpProfileSimplified(): Boolean = svpAutoLight

    /** GPU time mpv's renderer needs per fresh frame (all passes), in milliseconds. */
    fun renderGpuMsPerFrame(): Double? = if (released || !fileReady || audioOnly) null
        else mpvVoFreshFrameMs(getPropertyString("vo-passes"))

    fun videoBitrateBitsPerSecond(): Long? = getPropertyDouble("video-bitrate", -1.0).takeIf { it > 0.0 }?.toLong()
    fun audioBitrateBitsPerSecond(): Long? = getPropertyDouble("audio-bitrate", -1.0).takeIf { it > 0.0 }?.toLong()
    /** A low/disabled cache is normal playback; only actual seeks and cache pauses interrupt a sample. */
    fun frameDropSampleReady(): Boolean {
        if (!fileReady || audioOnly || !isPlaying()) return false
        val pausedForCache = observedFlag("paused-for-cache") ?: (getPropertyString("paused-for-cache") == "yes")
        val seeking = observedFlag("seeking") ?: (getPropertyString("seeking") == "yes")
        return !pausedForCache && !seeking
    }
    /**
     * True while a missing picture is explained by the network, not by a stuck decoder: mpv is
     * seeking, paused for its cache, or holds less than a second of demuxed data. A stuck
     * MediaCodec instead stops consuming an already filled demuxer queue.
     */
    fun waitingForData(): Boolean {
        val pausedForCache = observedFlag("paused-for-cache") ?: (getPropertyString("paused-for-cache") == "yes")
        val seeking = observedFlag("seeking") ?: (getPropertyString("seeking") == "yes")
        if (pausedForCache || seeking) return true
        val buffered = cacheDurationSeconds() ?: return false
        return mpvStarvedForData(buffered)
    }

    fun cacheDurationSeconds(): Double? = (if (isObserved("demuxer-cache-duration")) observedDouble("demuxer-cache-duration") ?: Double.NaN
        else getPropertyDouble("demuxer-cache-duration", Double.NaN)).takeIf { it.isFinite() && it >= 0.0 }
    fun cacheSpeedBytesPerSecond(): Long? = getPropertyDouble("cache-speed", -1.0).takeIf { it > 0.0 }?.toLong()
    fun avSyncSeconds(): Double? = getPropertyDouble("avsync", Double.NaN).takeIf { it.isFinite() }
    fun frameDropCount(): Long? = getPropertyDouble("frame-drop-count", Double.NaN).takeIf { it.isFinite() && it >= 0.0 }?.toLong()
    /**
     * Drops in the unit of [targetVideoFps]: source pictures normally, missed vsyncs while
     * smoothing runs (delayed presentations plus dropped pictures scaled to vsyncs).
     */
    fun outputDropCount(): Long? {
        val dropped = frameDropCount()
        if (!smoothingCountsVsyncs()) return dropped
        val delayed = getPropertyDouble("vo-delayed-frame-count", Double.NaN).takeIf { it.isFinite() && it >= 0.0 }?.toLong()
        return mpvSmoothingMissedVsyncs(delayed, dropped, smoothingRates?.first, displayFps())
    }
    internal fun isMuted(): Boolean = getPropertyString("mute") == "yes"
    fun decoderFrameDropCount(): Long? = getPropertyDouble("decoder-frame-drop-count", Double.NaN).takeIf { it.isFinite() && it >= 0.0 }?.toLong()
    fun displayFps(): Double? = cadenceReads.display()
    private fun readDisplayFps(): Double? = getPropertyDouble("display-fps", Double.NaN).takeIf { it.isFinite() && it > 0.0 }
    fun pixelFormat(): String? = getPropertyString("video-params/pixelformat")?.takeIf { it.isNotBlank() }
    fun hardwarePixelFormat(): String? = getPropertyString("video-params/hw-pixelformat")?.takeIf { it.isNotBlank() }
    // Report observed frame formats, not merely the requested decoder mode.
    fun frameTransportEvidence(): String? = mpvObservedFrameTransport(
        decoder(), pixelFormat(), hardwarePixelFormat(), outputPixelFormat(),
        getPropertyString("hwdec-interop"), activeCpuImageFilters.values.any { !it.endsWith(":hwresident=1") } ||
            (deinterlaceRequested && !deinterlaceGpu))
    fun renderingPasses(): String? = getPropertyString("vo-passes")
    /** One RGB plane reaches the renderer: luma shaders run as RGB twins, chroma scaling/hooks idle. */
    fun rgbPlaneRoute(): Boolean = acceleration.vulkan && (acceleration.residentInterop || acceleration.svpResident) &&
        mpvRgbHardwareFormat(getPropertyString("video-out-params/hw-pixelformat"))
    fun outputPixelFormat(): String? = getPropertyString("video-out-params/pixelformat")?.takeIf { it.isNotBlank() }
    fun activeVideoFilters(): String? = getPropertyString("vf")?.takeIf { it.isNotBlank() && it != "[]" }
    /** Raw mpv `deinterlace` property (yes/no/auto). Explicit vf deinterlacers leave this at "no". */
    fun activeDeinterlace(): String? = getPropertyString("deinterlace")?.takeIf { it.isNotBlank() }
    /** Live SVP state for the panel; null with SVP off. */
    fun svpState(): SvpState? = cadenceReads.svp()
    private fun readSvpState(): SvpState? {
        val mode = imageOptions.svpMode
        if (mode == "off") return null
        val inChain = "plex-svp" in activeCpuImageFilters
        val effective = effectiveMpvImageOptions(imageOptions, reducedVideoEffects(context), svpAllowed(context), mpvCheapDefaults(context))
        val unavailable = when {
            !gpuQualityMode -> SvpInactiveReason.ENGINE
            !performanceProfile(context).allowSvpInterpolation -> SvpInactiveReason.PERFORMANCE_MODE
            !SvpNative.isEnabledAndAvailable() -> SvpInactiveReason.LIBRARY
            effective.svpMode == "off" -> SvpInactiveReason.PERFORMANCE_MODE
            hdrImageTransfer && !hdrResidentAllowed(effective) -> SvpInactiveReason.HDR
            else -> null
        }
        val size = sourceDimensions()
        if (inChain) renderSampleReader.read(MPV_SAMPLE_SVP_RUNTIME)
        if (inChain) renderSampleReader.readSvpStatus()
        val runtime = if (inChain) svpRuntimeReason(renderSampleReader.statusBypass, renderSampleReader.statusPassthrough) else null
        val backend = if (inChain) when (getPropertyString("vf-metadata/plex-svp/backend")) {
            "vulkan" -> 2; "cpu" -> 1; else -> 0
        } else 0
        return svpState(
            mode = mode,
            custom = imageOptions.svp.isCustom,
            unavailable = unavailable,
            overloaded = svpOverloaded,
            decision = svpDecision(pipelineFps(), displayFps() ?: svpDisplayFps(context), effective.svp, size?.first, size?.second),
            inChain = inChain,
            runtimeReason = runtime,
            backend = backend,
            transport = if (backend != 0) getPropertyString("vf-metadata/plex-svp/transport") else null,
        )
    }
    fun svpStatus(): String? = formatSvpStatus(svpState())
    fun activeScaler(): String? = if (supportsGpuFilters) getPropertyString("scale")?.takeIf { it.isNotBlank() } else null
    /** `scale` is a configured property even when the source already fits the output. */
    fun activeUpscaling(): Boolean? = currentMpvFittedScale().takeIf { it.isFinite() }
        ?.let { it > MPV_ANY_UPSCALE_SCALE }
    fun activeChromaScaler(): String? = if (supportsGpuFilters) getPropertyString("cscale")?.takeIf { it.isNotBlank() } else null
    fun activeDownscaler(): String? = if (supportsGpuFilters) getPropertyString("dscale")?.takeIf { it.isNotBlank() } else null
    fun activeShaderPreset(): String? = if (supportsGpuFilters) activeShaderPresetKey else null
    /** OpenGL's built-in sharpen knob is not in vf or glsl-shaders; gpu-next ignores it. */
    fun activeBuiltinSharpen(): String? = if (supportsGpuFilters && !rendersWithGpuNext()) {
        getPropertyString("sharpen")?.takeIf { it.toFloatOrNull()?.let { value -> value.isFinite() && value > 0f } == true }
    } else null
    fun configuredVideoOutput(): String? = getPropertyString("current-vo")?.takeIf { it.isNotBlank() }
        ?.let { if (it == "gpu-next") "$it / ${if (acceleration.vulkan) "Vulkan" else "OpenGL"}" else it }
    /** Output format plus the layout mpv hands to the AO, e.g. "s16 · 5.1 · 6 ch". */
    fun audioOutputFormat(): String? = getPropertyString("audio-out-params/format")?.takeIf { it.isNotBlank() }?.let { format ->
        mpvAudioOutputText(format, getPropertyString("audio-out-params/channels"),
            getPropertyDouble("audio-out-params/channel-count", 0.0).toInt())
    }

    private var lastAudioOutputLog: String? = null
    private var lastAudioOutputLogDiagnostics = false

    /** Logs the opened audio output once per change (source layout, AO layout, driver, plan). */
    private fun logAudioOutput() {
        val format = getPropertyString("audio-out-params/format")?.takeIf { it.isNotBlank() } ?: return
        val plan = audioSession.outputPlan()
        val line = "MPV audio output ao=${getPropertyString("current-ao") ?: "?"} " +
            "in=${getPropertyString("audio-params/channels") ?: "?"}(${getPropertyDouble("audio-params/channel-count", 0.0).toInt()}ch) " +
            "out=$format ${getPropertyString("audio-out-params/channels") ?: "?"}(${getPropertyDouble("audio-out-params/channel-count", 0.0).toInt()}ch) " +
            "audio-channels=${getPropertyString("audio-channels") ?: "?"} spdif=${getPropertyString("audio-spdif").orEmpty().ifEmpty { "-" }} " +
            "plan=${plan.mode}/${plan.channels} routePcmChannels=${audioSession.route.pcmChannels}"
        val diagnostics = com.ambient.tv.diagnostics.DiagnosticLog.enabled
        if (line == lastAudioOutputLog && diagnostics == lastAudioOutputLogDiagnostics) return
        lastAudioOutputLog = line
        lastAudioOutputLogDiagnostics = diagnostics
        com.ambient.tv.ui.player.logAudioRouteLine(line)
    }
    fun audioOutputDriver(): String? = getPropertyString("current-ao")?.takeIf { it.isNotBlank() }

    /** Bumped when codecs, geometry or decoder may have changed (load, end, A/V reconfig). */
    @Volatile var mediaInfoGeneration = 0
        private set


    private fun observedFlag(name: String): Boolean? = observed[name] as? Boolean
    private fun observedString(name: String): String? = observed[name] as? String
    private fun observedDouble(name: String): Double? = observed[name] as? Double
    private fun isObserved(name: String) = name in observed

    /**
     * Subscribes to [OBSERVED_PROPERTIES] and starts a waiter thread that blocks on mpv's wakeup
     * counter. Events are drained only on the MPV owner thread, never on the Android main looper.
     */
    private fun startEventPump() {
        OBSERVED_PROPERTIES.forEachIndexed { index, (name, format) ->
            MpvNativeBridge.nativeObserveProperty(handle, index + 1L, name, format)
        }
        val fd = MpvNativeBridge.nativeWakeupFd(handle)
        if (fd < 0) return
        pumpRunning.set(true)
        eventDriven = true
        eventPump = Thread({
            while (pumpRunning.get()) {
                val woken = MpvNativeBridge.nativeWaitWakeup(fd, EVENT_PUMP_POLL_MS.toInt())
                if (woken < 0) break
                if (woken == 1 && pumpRunning.get() && drainPosted.compareAndSet(false, true)) {
                    eventHandler.post {
                        drainPosted.set(false)
                        if (!released) pollEvents()
                    }
                }
            }
        }, "mpv-events").apply {
            isDaemon = true
            start()
        }
    }

    /**
     * Ends the waiter before closing its native wakeup fd. This runs on the MPV owner,
     * never the UI thread. A slow waiter keeps ownership of the release gate until it exits;
     * freeing a live fd (or permanently leaking a context after one timeout) is unsafe.
     */
    private fun stopEventPump() {
        pumpRunning.set(false)
        eventDriven = false
        runBestEffort { MpvNativeBridge.nativeInterruptWakeup(handle) }
        val pump = eventPump ?: return
        val deadline = android.os.SystemClock.elapsedRealtime() + 2_000L
        var interrupted = false
        try {
            while (pump.isAlive) {
                val remaining = deadline - android.os.SystemClock.elapsedRealtime()
                if (remaining <= 0L) {
                    MpvRetainedOwners.retain(this)
                    throw NativeOutputReleaseUncertain(IllegalStateException("MPV event waiter did not retire"))
                }
                try { pump.join(remaining) } catch (_: InterruptedException) { interrupted = true }
            }
            eventPump = null
        } finally {
            if (interrupted) Thread.currentThread().interrupt()
        }
    }

    private fun recordPropertyChange(packed: Long) {
        val hasPacked = packed >= 0L
        val id = if (hasPacked) mpvPackedPropertyId(packed) else MpvNativeBridge.nativeEventPropertyId(handle).toInt()
        val index = id - 1
        val name = OBSERVED_PROPERTIES.getOrNull(index)?.first ?: return
        val value = when (if (hasPacked) mpvPackedPropertyFormat(packed) else MpvNativeBridge.nativeEventPropertyFormat(handle)) {
            MpvNativeBridge.FORMAT_FLAG -> if (hasPacked) mpvPackedPropertyFlag(packed) else MpvNativeBridge.nativeEventPropertyFlag(handle)
            MpvNativeBridge.FORMAT_DOUBLE -> MpvNativeBridge.nativeEventPropertyDouble(handle)
            MpvNativeBridge.FORMAT_STRING -> MpvNativeBridge.nativeEventPropertyString(handle)
            else -> null
        }
        observed[name] = value
        if (name == "audio-codec-name" || name == "video-codec" || name == "hwdec-current") mediaInfoGeneration++
        if (name == "audio-codec-name" || name == "aid") audioReplanPending = true
        // Observe even a short seek/cache pause which starts and ends between HDR polls.
        if (value == true && (name == "pause" || name == "seeking" || name == "paused-for-cache")) {
            invalidateRenderMeasurements()
            if (name != "paused-for-cache") resetUnconfirmedZeroCopyWatch()
        }
    }

    private var missingHardwareVideoSinceNs = 0L
    private var audioDroppedSinceNs = 0L

    /**
     * mpv's AO init failure ends only audio-only files with -14. With video, mpv drops the audio
     * track and keeps playing silent video. The same re-plan therefore also runs when the
     * selected audio track has had no active output for [MPV_AUDIO_DROP_CONFIRM_NS].
     */
    private fun checkDroppedAudio(): Boolean {
        // Cheapest read first: normally an audio track is active and nothing else is queried.
        val dropped = !audioOutputAbandoned && fileReady && desiredPlayWhenReady && !audioOnly &&
            dvPrimeTarget == null && getPropertyString("current-tracks/audio/id").isNullOrBlank() &&
            positionMs() > 1_500 &&
            mpvAudioOutputDropped(
                selectedAid = getPropertyString("aid"),
                currentAudioId = null,
                hasAudioTracks = runCatching { audioTracks().isNotEmpty() }.getOrDefault(false),
                hasVideoTracks = runCatching { videoTracks().isNotEmpty() }.getOrDefault(false),
            )
        if (!dropped) {
            audioDroppedSinceNs = 0L
            return false
        }
        val now = System.nanoTime()
        if (audioDroppedSinceNs == 0L) audioDroppedSinceNs = now
        if (now - audioDroppedSinceNs < MPV_AUDIO_DROP_CONFIRM_NS) return false
        audioDroppedSinceNs = 0L
        if (audioSession.forceStereoPcm) {
            // Stereo PCM was dropped as well: hand over instead of playing on silently.
            abandonAudioOutput("audio track dropped by mpv even as stereo PCM")
            return true
        }
        recoverAudioOutputFailure("audio track dropped by mpv", positionMs())
        return true
    }

    /**
     * MPV_ERROR_AO_INIT_FAILED or a dropped audio track. Reject only the passthrough codec and
     * re-plan (multichannel PCM or local AC3). Force stereo if that open fails as well.
     */
    private fun recoverAudioOutputFailure(cause: String, reopenPositionMs: Long) {
        if (deferHdrTransition("audio-recovery") { recoverAudioOutputFailure(cause,reopenPositionMs) }) return
        bitstreamStartWatch.disarm()
        audioOutputReloaded = false
        audioOutputReloadedInTransition = false
        // The plan that just failed, before anything below changes the session.
        val failedPlan = audioSession.outputPlan().mode
        fallbackTrackSelection = listOf("aid", "sid", "speed").map(::getPropertyString)
        val rejected = mutableListOf<String>()
        syncAudioFilters("", false, rejected)
        fileReady = false
        svpFilterDecided = false
        ended = false
        // Only a bitstream codec has a different plan to fall back to. A PCM codec
        // (AAC, MP3, FLAC, Opus) would reopen the same PCM output, so it goes
        // straight to the stereo retry.
        val codec = audioSession.sourceCodec
        val failedEncoding = mpvEncodedOutputCodec(failedPlan)
            ?.takeIf { it !in audioSession.codecRejects.current().rejected }
        if (audioSession.options.normalized().forcesOutput() && !audioSession.forcedChannelsFailed) {
            // A forced 5.1/7.1 asked for more than the output accepts: follow the
            // route again for this playback; the saved setting stays as it is.
            audioSession.forcedChannelsFailed = true
            com.ambient.tv.ui.player.logAudioRouteLine("MPV audio output rejected forced output " +
                "(${audioSession.options.forceChannels}ch, ${audioSession.options.output}; $cause); using the reported output for this playback")
            com.ambient.tv.notifications.PlaybackFallbackNotices.post(com.ambient.tv.notifications.PlaybackFallback.AUDIO_CHANNELS, url)
        } else if (failedEncoding != null) {
            // mpv's own AC-3 encode or DTS core failed, not the source: the next plan is PCM
            // (multichannel where the output takes it), then stereo.
            audioSession.codecRejects.reject(failedEncoding)
            com.ambient.tv.ui.player.AudioOutputFailureMemory.record(context, audioSession.effectiveRoute, failedEncoding)
            com.ambient.tv.ui.player.logAudioRouteLine("MPV audio output failed ($cause); " +
                "no $failedEncoding bitstream ($failedPlan) on this output, re-planning")
            com.ambient.tv.notifications.PlaybackFallbackNotices.post(com.ambient.tv.notifications.PlaybackFallback.AUDIO_BITSTREAM, url)
        } else if (!audioAoInitRetried && failedPlan == com.ambient.tv.ui.player.AudioOutputMode.PASSTHROUGH && mpvBitstreamCodec(codec)) {
            // Passthrough failed: the next plan is AC-3 encoded by mpv where the output only takes
            // stereo PCM and confirms AC-3 (see bitstreamFailureKeepsSurround), otherwise PCM.
            audioAoInitRetried = true
            audioSession.codecRejects.reject(codec)
            com.ambient.tv.ui.player.AudioOutputFailureMemory.record(context, audioSession.effectiveRoute, codec)
            com.ambient.tv.ui.player.logAudioRouteLine("MPV audio output failed ($cause); " +
                "no bitstream for $codec in this playback, re-planning")
            com.ambient.tv.notifications.PlaybackFallbackNotices.post(com.ambient.tv.notifications.PlaybackFallback.AUDIO_BITSTREAM, url)
        } else {
            audioSession.forceStereoPcm = true
            com.ambient.tv.ui.player.logAudioRouteLine("MPV audio output failed ($cause); stereo PCM for this playback")
            com.ambient.tv.notifications.PlaybackFallbackNotices.post(com.ambient.tv.notifications.PlaybackFallback.AUDIO_STEREO, url)
        }
        applyAudioOptions()
        reopenStream(reopenPositionMs)
    }

    fun pollEvents() {
        if (nativeCommandsBlocked()) return
        repeat(64) {
            // Old optional JNI builds retain the original event path. Missing symbols are
            // detected once per engine; no event has been consumed when resolution fails.
            val packed = if (packedEventPollAvailable) {
                try {
                    MpvNativeBridge.nativePollEventPacked(handle)
                } catch (_: UnsatisfiedLinkError) {
                    packedEventPollAvailable = false
                    -1L
                }
            } else -1L
            val event = if (packed >= 0L) mpvPackedEventType(packed)
                else MpvNativeBridge.nativePollEvent(handle)
            if (mpvPackedHardAhbRejection(packed) && acceleration.residentInterop) {
                hardAhbImportRejected = true
            }
            if (event == MPV_EVENT_FILE_LOADED || event == MPV_EVENT_END_FILE ||
                event == MPV_EVENT_VIDEO_RECONFIG || event == MPV_EVENT_AUDIO_RECONFIG) mediaInfoGeneration++
            if (event == MPV_EVENT_AUDIO_RECONFIG) {
                logAudioOutput()
                audioReplanPending = true
            }
            if (event != 0) _stateChanges.value++
            if (event == MPV_EVENT_PROPERTY_CHANGE) {
                recordPropertyChange(packed)
                return@repeat
            }
            when (event) {
                0 -> {
                    replanObservedAudio()
                    refreshImageSource()
                    maybeStartHdrScenePass()
                    // mediacodec_embed cannot present software frames. MPV can drop an
                    // unsupported video track (e.g. AV1 on Shield) without an end-file error
                    // and continue playing audio. Reopen once on GLES after playback has
                    // advanced, so normal decoder startup and audio-only files are excluded.
                    if (fileReady && attached && desiredPlayWhenReady && !nativeHdrPreferred &&
                        acceleration.output == "direct" && getPropertyString("vid") != "no" && !accelerationRetried && positionMs() > 1_000 &&
                        getPropertyString("hwdec-current").let { it.isNullOrBlank() || it == "no" } &&
                        videoTracks().isNotEmpty()) {
                        val now = System.nanoTime()
                        if (missingHardwareVideoSinceNs == 0L) missingHardwareVideoSinceNs = now
                        // Surface reattachment briefly clears hwdec-current even for supported
                        // codecs. Require a sustained absence before replacing the video path.
                        if (now - missingHardwareVideoSinceNs >= 2_000_000_000L) {
                            fallbackAcceleration("mediacodec_unavailable")
                            missingHardwareVideoSinceNs = 0L
                            return
                        }
                    } else missingHardwareVideoSinceNs = 0L
                    if (checkDroppedAudio()) return
                    // A detached surface intentionally disables video while audio continues.
                    // Decoder negotiation/watchdogs must not reload the file or re-enable
                    // MediaCodec against an already retired window (including background audio).
                    val videoActive = fileReady && attached && !audioOnly && getPropertyString("vid") != "no"
                    if (videoActive && acceleration.gpu) { if (checkHardwareRoute()) return }
                    // Reopening, audio only, detached or direct: no zero-copy route runs now.
                    else ownerStep?.zeroCopyFormat = null
                    if (videoActive && (acceleration.zeroCopy || acceleration.residentInterop) && checkZeroCopy()) return
                    if (videoActive && acceleration.decoder == "vulkan") {
                        getPropertyString("hwdec-current")?.takeIf { !it.startsWith("vulkan") && it.isNotBlank() }?.let {
                            val fallback = "Vulkan Video → $it: decoder negotiation"
                            if (accelerationFallback != fallback && vulkanRequested) VideoAccelerationRuntime.notifyUnavailable()
                            accelerationFallback = fallback
                        }
                    }
                    return
                }
                MPV_EVENT_END_FILE -> {
                    invalidateRenderMeasurements()
                    bitstreamStartWatch.disarm()?.let { waited ->
                        com.ambient.tv.ui.player.logAudioRouteLine(mpvStartProbeLine("ended-before-start", waited, ::getPropertyString))
                    }
                    // Swallow only the END_FILE of our own "stop"; later failures must surface.
                    if (dvSurfaceRestart) { dvSurfaceRestart = false; return@repeat }
                    // Stop/loadfile/redirect are lifecycle events, not a completed episode.
                    // Older optional JNI libraries do not expose the reason: only accept their
                    // explicit eof-reached flag or a real playback error.
                    val reason = runCatching { MpvNativeBridge.nativeEndReason(handle) }.getOrDefault(-1)
                    val nativeError = runCatching { MpvNativeBridge.nativePlaybackError(handle) }.getOrDefault(0)
                    val eof = observedFlag("eof-reached") ?: (getPropertyString("eof-reached") == "yes")
                    if (!mpvTerminalEnd(reason, nativeError, eof)) return@repeat
                    awaitingPlaybackStart = false
                    val scene = hdrSceneSession
                    if (scene != null) {
                        if (nativeError >= 0 && (eof || reason == 0) && scene.mode == 1 && scene.advance() && restartHdrScenePass()) return@repeat
                        cancelHdrScenePassAndRetireFilter()
                    }
                    // Before the track cache goes: did the file open with a video track?
                    val loadedWithVideo = fileReady && runCatching { videoTracks().isNotEmpty() }.getOrDefault(false)
                    invalidateTracks()
                    sdrToHdr.reset()
                    if (sdrToHdr.rollbackFailed) {
                        stopUnsafeConversionOutput()
                        return
                    }
                    val error = nativeError
                    if (error < 0) com.ambient.tv.diagnostics.DiagnosticLog.error("playback", "MPV end-file error $error ${com.ambient.tv.diagnostics.diagnosticUrl(url)}")
                    // MPV_ERROR_AO_INIT_FAILED. Reject only the passthrough codec and re-plan
                    // (multichannel PCM or local AC3). Force stereo if that open also returns -14.
                    if (error == -14 && !audioSession.forceStereoPcm) {
                        recoverAudioOutputFailure("AO init $error", lastPlaybackPositionMs)
                        return@repeat
                    }
                    // Only a video output/decoder failure is a zero-copy failure; network, demux
                    // and load errors would lock zero-copy for a problem it did not cause.
                    if ((acceleration.zeroCopy || acceleration.residentInterop) && !zeroCopyRetried &&
                        (mpvZeroCopyFailureError(error, loadedWithVideo) ||
                            acceleration.residentDynamicHdr && error == MPV_ERROR_NOTHING_TO_PLAY)) {
                        failZeroCopy("playback_error_$error")
                        return@repeat
                    }
                    if (error < 0 && error != -14 && fallbackAcceleration("playback_error_$error")) return@repeat
                    val durationAtEnd = runCatching { durationMs() }.getOrDefault(0L)
                    val endedEarly = error >= 0 && mpvEndedEarly(lastPlaybackPositionMs, durationAtEnd)
                    ended = error >= 0 && !endedEarly
                    fileReady = false
                    svpFilterDecided = false
                    if (error < 0) errorMessage = if (error == -14) "MPV audio: $error" else "MPV: $error"
                    // Worded so the players treat it as a lost connection (server check, retry).
                    if (endedEarly) errorMessage = "MPV: unexpected end of stream at ${lastPlaybackPositionMs / 1000}s of ${durationAtEnd / 1000}s"
                }
                MPV_EVENT_FILE_LOADED -> {
                    invalidateRenderMeasurements()
                    reclaimRetiredHdrSources()
                    zeroCopyFrameCheckSinceNs = 0L
                    zeroCopyFrameWatch.reset()
                    resetResidentVideoWatch()
                    residentVideoExpected = false
                    // A new file: read its Dolby Vision profile again (latchDolbyVisionProfile).
                    dolbyVisionProfile = null
                    dvSurfaceRestart = false
                    // A reload/reopen drops sub-add tracks; allow them to be added again.
                    externalSubtitleRequests.clear()
                    com.ambient.tv.ui.player.logPlaybackStartup("mpv", "file_loaded_event", startupOpenedAt)
                    if (startupOpenedAt != 0L) {
                        com.ambient.tv.ui.player.logPlaybackStartup("youtube-mpv", "native_file_loaded", startupTraceNs,
                            "native_open_ns=$startupOpenedAt stage_ms=${(System.nanoTime() - startupOpenedAt) / 1_000_000} reopen=$reopenGeneration")
                    }
                    startupOpenedAt = 0L
                    invalidateTracks()
                    sdrToHdr.reset()
                    if (sdrToHdr.rollbackFailed) {
                        stopUnsafeConversionOutput()
                        return
                    }
                    fileReady = true
                    appliedAudioSource = null
                    audioReplanPending = true
                    deferredSeek.takePendingPosition()?.let(::seekTo)
                    if (shieldSoftwareDecode || pendingCpuDeinterlaceRestore) {
                        pendingCpuDeinterlaceRestore = false
                        setDeinterlace(deinterlaceModeKey != "off", deinterlaceFilterKey, deinterlaceModeKey == "auto")
                        if (!fileReady) return@repeat
                    }
                    vulkanOutputReported = false
                    ended = false
                    applyAudioOptions()
                    fallbackTrackSelection?.let { values ->
                        listOf("aid", "sid", "speed").zip(values).forEach { (name, value) ->
                            if (value != null && (name != "sid" || requestedSubtitleId == null)) setProperty(name, value)
                        }
                        fallbackTrackSelection = null
                    }
                    requestedSubtitleId?.let { setProperty("sid", it) }
                    logHdrDiagnostics("file-loaded")
                    setProperty("pause", if (nativePlayWanted || dvPrimeTarget != null) "no" else "yes")
                    armBitstreamStartWatch()
                    // FILE_LOADED is the first reliable opportunity to install upscalers:
                    // startup often had no video transfer/geometry and planned no shaders.
                    if (gpuQualityMode && !audioOnly) {
                        nativeShaderRefreshRequired = true
                        shaderRetryAfterMs = 0L
                        imageApplyStale = true
                        refreshImageSource()
                    }
                }
                MPV_EVENT_SEEK -> {
                    invalidateRenderMeasurements()
                    resetUnconfirmedZeroCopyWatch()
                }
                MPV_EVENT_PLAYBACK_RESTART -> {
                    logSvpRestart()
                    awaitingPlaybackStart = false
                    bitstreamStartWatch.disarm()?.let { waited ->
                        com.ambient.tv.ui.player.logAudioRouteLine(mpvStartProbeLine("started", waited, ::getPropertyString))
                    }
                    invalidateRenderMeasurements()
                    // Native playback restart is not a display-present callback, but separates
                    // decoder/cache startup from the earlier FILE_LOADED event.
                    if (fileReady && startupRestartAt != 0L) {
                        com.ambient.tv.ui.player.logPlaybackStartup("mpv", "playback_restart_event", startupRestartAt)
                        // Decoder/cache readiness only; not a Surface presentation callback.
                        com.ambient.tv.ui.player.logPlaybackStartup("youtube-mpv", "native_playback_restart", startupTraceNs,
                            "native_open_ns=$startupRestartAt stage_ms=${(System.nanoTime() - startupRestartAt) / 1_000_000} reopen=$reopenGeneration")
                        startupRestartAt = 0L
                    }
                }
                MPV_EVENT_VIDEO_RECONFIG -> {
                    invalidateRenderMeasurements()
                    // SmartTube adaptive format switches and MPV track changes may update the
                    // source dimensions while keeping the same transfer and upscale thresholds.
                    // A GLSL property update can itself emit VIDEO_RECONFIG. Replan here, but
                    // force native shader re-install only when the *output context* (VO/GPU API
                    // or Surface) actually changed, to avoid a self-triggered recompile loop.
                    if (gpuQualityMode && fileReady && !audioOnly) {
                        imageApplyStale = true
                        refreshImageSource()
                    }
                }
                MPV_EVENT_SHUTDOWN -> { errorMessage = context.getString(com.ambient.tv.R.string.mpv_shutdown); return }
            }
        }
        workerHandler.post { if (!released) pollEvents() }
    }

    /** Resolve a fresh timeshift live edge on every reopen, including surface recovery. */
    private fun playbackUrlForOpen(): String {
        // A scene filter is bound to this exact private source. A failed
        // source must not silently reopen the original URL with that filter.
        return hdrSceneSession?.analysisPath()
            ?: com.ambient.tv.livetv.LiveTimeshift.playbackUrl(url, streamOpened).also { streamOpened = true }
    }

    /** Keep checking incomplete metadata; MediaCodec's absent interlace flag is not a negative. */
    private fun probeShieldBroadcast(): Boolean {
        if (shieldSoftwareDecode || !fileReady || !attached ||
            !mpvShieldSoftwareEligible(currentDeviceIsShield, acceleration, broadcastSource)) return false
        val height = (getPropertyDouble("current-tracks/video/demux-h", 0.0).takeIf { it > 0.0 }
            ?: getPropertyDouble("video-params/h", 0.0)).toInt().takeIf { it > 0 }
        val signals = MpvInterlaceSignals(videoCodec(), null, false, containerFps(), height)
        if (!mpvShieldSoftwareRequired(signals)) return false
        switchShieldBroadcastToSoftware()
        return true
    }

    private fun switchShieldBroadcastToSoftware() {
        if (deferHdrTransition("shield-decoder") { switchShieldBroadcastToSoftware() }) return
        if (!clearNativeVideoFilters()) return
        // Recordings reopen where they were; live always reopens at its live edge.
        val resumeAt = if (liveStream) 0L else (positionMs().takeIf { it > 0L } ?: lastPlaybackPositionMs)
        shieldSoftwareDecode = true
        acceleration = acceleration.copy(decoder = "software")
        accelerationFallback = shieldSoftwareStatus
        Timber.i("%s SHIELD broadcast: reopen with hwdec=no, vo=%s, codec=%s fps=%s; CPU frames for GPU filters",
            HDR_AUDIT_TAG, configuredVo, videoCodec(), containerFps())
        noteOutputTransition()
        deinterlaceUpdateJob?.cancel()
        imageUpdateJob?.cancel()
        fallbackTrackSelection = listOf("aid", "sid", "speed").map(::getPropertyString)
        deinterlaceRequested = false
        deinterlaceGpu = false
        svpCopyBackSession = false
        loadedShaderKeys = emptyList()
        lastImageTransfer = null
        lastImageUpscaling = true
        lastLumaShaderEligible = true
        lastSvpSignature.reset()
        trySetProperty("glsl-shaders", "")
        trySetProperty("deinterlace", "no")
        setProperty("vo", "null")
        setProperty("hwdec", acceleration.hwdec)
        setProperty("vo", configuredVo)
        fileReady = false
        svpFilterDecided = false
        ended = false
        reopenStream(resumeAt)
        setProperty("pause", if (nativePlayWanted) "no" else "yes")
        // FILE_LOADED restores deinterlacing; the normal image-source refresh restores shaders.
    }

    /** Read by the display-switch hold: a reopen moves the position without a user seek. */
    @Volatile var reopenGeneration = 0
        private set

    internal fun liveSyncSample(): com.ambient.tv.ui.player.LiveSyncSample? {
        if (!liveStream || !attached || !frameDropSampleReady() || !nativePlayWanted ||
            getPropertyString("vid") == "no" || getPropertyString("aid") == "no") return null
        // avsync describes the last video frame. If video is frozen that value and time-pos
        // can both stay unchanged, so observe the independent audio playback clock as well.
        val sync = avSyncSeconds()
        val audioClock = getPropertyDouble("audio-pts", Double.NaN).takeIf { it.isFinite() }
        val videoClock = getPropertyDouble("time-pos", Double.NaN).takeIf { it.isFinite() }
        if (sync == null && (audioClock == null || videoClock == null)) return null
        return com.ambient.tv.ui.player.LiveSyncSample(android.os.SystemClock.elapsedRealtime(),
            audioClock?.let { (it * 1000).toLong() } ?: positionMs(), reopenGeneration,
            avSyncSeconds = sync, videoPositionMs = videoClock?.takeIf { audioClock != null }?.let { (it * 1000).toLong() },
            avSyncCompensated = true)
    }

    internal fun reopenForLiveSync(expectedGeneration: Int) {
        if (expectedGeneration != reopenGeneration || liveSyncSample() == null) return
        val position = positionMs()
        val localUrl = com.ambient.tv.livetv.LiveTimeshift.playbackUrlKeepingPosition(url, position, "mpv-live-resync")?.first
        fallbackTrackSelection = listOf("aid", "sid", "speed").map(::getPropertyString)
        ended = false
        reopenStream(position, preferPendingSeek = false, liveUrlOverride = localUrl)
        setProperty("pause", if (nativePlayWanted) "no" else "yes")
    }

    private fun reopenStream(positionMs: Long, preferPendingSeek: Boolean = true, liveUrlOverride: String? = null, hdrSceneRestart: Boolean = false) {
        if (nativeCommandsBlocked() || filterRetirementFailed) return
        if (!hdrSceneRestart && deferHdrTransition("reopen") { reopenStream(positionMs,preferPendingSeek,liveUrlOverride) }) return
        if ((!hdrSceneRestart || hdrSceneSession?.valid() == false) && (hdrSceneSession != null || hdrSceneJob != null))
            cancelHdrScenePassAndRetireFilter()
        // The native filter rebuild may fail. Never load a different source
        // until the active filter map proves the old pass has been removed.
        if (hdrSceneSession == null && activeCpuImageFilters["plex-svp"]?.contains(":hdr-pass=") == true) {
            errorMessage = context.getString(com.ambient.tv.R.string.audio_output_release_failed)
            return
        }
        val resumeAllowed = !liveStream && getPropertyString("seekable") != "no"
        val resumePositionMs = deferredSeek.takeReopenPosition(
            if (resumeAllowed) positionMs else 0L, preferPendingSeek && resumeAllowed,
        )
        fileReady = false
        lastPlaybackPositionMs = resumePositionMs
        reopenGeneration++
        invalidateRenderMeasurements()
        // Same watchdog allowance as the first open while loadfile and the first frames run.
        ownerStep?.reopening("reopen:loadfile")
        startupOpenedAt = System.nanoTime()
        startupRestartAt = startupOpenedAt
        com.ambient.tv.ui.player.logPlaybackStartup("youtube-mpv", "native_load_requested", startupTraceNs,
            "native_open_ns=$startupOpenedAt reopen=$reopenGeneration")
        if (liveStream) command("loadfile", liveUrlOverride ?: playbackUrlForOpen(), "replace")
        else if (resumePositionMs == 0L) command("loadfile", playbackUrlForOpen(), "replace")
        else command("loadfile", playbackUrlForOpen(), "replace", "-1", "start=${com.ambient.tv.ui.player.rendererReopenPositionMs(false, resumePositionMs) / 1000.0}")
        awaitingPlaybackStart = true
        svpRestartMarks.requested("start")
    }

    /**
     * Hardware first, CPU last ([mpvHardwareRouteAction]): reopen once on hardware when mpv fell
     * back to the CPU for a MediaCodec format, and leave a zero-copy route that froze the player
     * before for copy-back. Also keeps [MpvOwnerStep.zeroCopyFormat] current for the watchdog.
     */
    private fun checkHardwareRoute(): Boolean {
        val current = getPropertyString("hwdec-current")
        val format = getPropertyString("video-format")
        ownerStep?.zeroCopyFormat = mpvZeroCopyHangKey(configuredVo, current, format)
        // The native SD policy deliberately refuses MediaCodec for these coded dimensions.
        // Do not mistake its successful CPU decode for hardware failure and reload live TV.
        val sdSoftware = if (current == "no" && format?.trim()?.lowercase() in setOf("mpeg2video", "mpeg4")) {
            val codedHeight = getPropertyDouble("current-tracks/video/demux-h", 0.0).takeIf { it > 0.0 }
                ?: getPropertyDouble("video-dec-params/h", 0.0)
            // FILE_LOADED can precede decoded dimensions; wait before deciding that the
            // intentional SD route was a failed HD route.
            if (codedHeight <= 0.0 && MpvNativeFeatures.SD_SOFTWARE in MpvNativeFeatures.current) return false
            mpvSdSoftwareIntended(format, codedHeight.toInt())
        } else false
        when (mpvHardwareRouteAction(acceleration.decoder, acceleration.gpu, configuredVo, current, format,
            zeroCopyHangFormats, cpuFallbackRetried, zeroCopyRetried,
            dynamicHdrRoute = acceleration.residentDynamicHdr || acceleration.preserveDynamicMetadata,
            hardwareDecoderFor = { it in com.ambient.tv.ui.player.RuntimeCodecSupport.hardwareVideoMimes },
            softwareIntended = sdSoftware || (codecVectorDecode && format?.trim()?.lowercase() == "h264"))) {
            MpvHardwareRouteAction.NONE -> return false
            MpvHardwareRouteAction.REOPEN_HARDWARE -> {
                cpuFallbackRetried = true
                Timber.w("%s MPV fell back to the CPU decoder for %s (planned %s, hwdec=%s); reopening on hardware once",
                    HDR_AUDIT_TAG, format, acceleration.decoder, acceleration.hwdec)
                failZeroCopy("cpu_fallback", remember = false)
            }
            MpvHardwareRouteAction.COPY_BACK -> {
                Timber.w("%s MPV zero-copy froze the player for %s before; copy-back for this playback", HDR_AUDIT_TAG, format)
                ownerStep?.zeroCopyFormat = null
                failZeroCopy("zero_copy_hang_before", remember = false)
            }
        }
        return true
    }

    /**
     * Zero-copy watchdog on vo=gpu: mpv ending on mediacodec-copy means the AImageReader interop
     * is unavailable (remember it, nothing to reopen); an engaged zero-copy decoder whose VO has
     * no output parameters after 3 s of real playback (not buffering, clock advancing) is treated as a
     * black plane, reopened on copy-back and remembered; see [ZeroCopyFrameWatch].
     */
    private fun checkZeroCopy(): Boolean {
        // Copy-back chosen at runtime for a filter/shader is not a zero-copy failure.
        val dynamicHdr = acceleration.residentDynamicHdr
        if (getPropertyString("hwdec") != (if (dynamicHdr) acceleration.hwdec else MPV_ZERO_COPY_HWDEC)) {
            resetResidentVideoWatch()
            resetUnconfirmedZeroCopyWatch()
            return false
        }
        val current = getPropertyString("hwdec-current")
        // Unlike the RGB route, a dynamic HDR import can fail on a later scene.
        // Keep checking after the first presented frame and retire the options on fallback.
        if (dynamicHdr && !zeroCopyRetried && (current?.trim() in setOf("mediacodec-copy", "no", "software") ||
            (current.isNullOrBlank() && !getPropertyString("video-out-params/w").isNullOrBlank()))) {
            failZeroCopy("dynamic_hdr_decoder_negotiation")
            return true
        }
        // Continue checking after startup: video can disappear during a later scene.
        val nowWatch = System.nanoTime()
        // Track-list may itself disappear when mpv gives up on video.
        if (!residentVideoExpected && videoTracks().isNotEmpty()) residentVideoExpected = true
        val expectVideo = attached && nativePlayWanted && !audioOnly &&
            dvPrimeTarget == null && !ended && residentVideoExpected
        val watchActive = expectVideo && getPropertyString("paused-for-cache") != "yes" &&
            getPropertyString("seeking") != "yes" && getPropertyString("pause") != "yes"
        if (!watchActive) resetResidentVideoWatch()
        else {
            val missing = getPropertyString("current-tracks/video/id").isNullOrBlank() ||
                getPropertyString("video-out-params/w").isNullOrBlank()
            if (residentVideoWatch.observeMissing(nowWatch, missing) && !zeroCopyRetried) {
                failZeroCopy("resident_video_missing", remember = false)
                return true
            }
            val queued = getPropertyDouble("ambient-video-frames", Double.NaN)
            if (queued.isFinite() && queued >= 0.0) {
                // A video-only source has no independent audio clock. Use actual queue
                // progress without paying for unused PTS queries on every poll.
                if (residentVideoWatch.observeQueue(nowWatch, queued) && !zeroCopyRetried &&
                    (containerFps() ?: 0.0) >= 1.0) {
                    failZeroCopy("resident_frame_queue_stalled", remember = false)
                    return true
                }
            } else {
                val video = getPropertyDouble("ambient-video-pts", Double.NaN)
                    .takeIf { it.isFinite() } ?: getPropertyDouble("time-pos", Double.NaN)
                val audio = getPropertyDouble("audio-pts", Double.NaN)
                if (residentVideoWatch.observeClocks(nowWatch, video, audio) && !zeroCopyRetried) {
                    failZeroCopy("resident_video_clock_stalled", remember = false)
                    return true
                }
            }
        }
        if (mpvZeroCopyInteropFailed(acceleration, current)) {
            Timber.w("%s MPV zero-copy unavailable (hwdec-current=%s); copy-back from now on", HDR_AUDIT_TAG, current)
            failZeroCopy("decoder_negotiation", remember = true)
            return true
        }
        if (zeroCopyFrameCheckSinceNs == ZERO_COPY_CONFIRMED) return false
        if (current?.trim() != "mediacodec" || !attached || !nativePlayWanted ||
            dvPrimeTarget != null || getPropertyString("pause") == "yes" ||
            getPropertyString("seeking") == "yes" || videoTracks().isEmpty()) {
            resetUnconfirmedZeroCopyWatch()
            return false
        }
        val now = System.nanoTime()
        if (zeroCopyFrameCheckSinceNs == 0L) zeroCopyFrameCheckSinceNs = now
        if (getPropertyString("video-out-params/w").isNullOrBlank()) {
            val buffering = getPropertyString("paused-for-cache") == "yes"
            val clock = getPropertyDouble("time-pos", Double.NaN)
            val position = if (clock.isFinite() && clock >= 0.0) (clock * 1000.0).toLong() else -1L
            val verdict = zeroCopyFrameWatch.poll(now, buffering, position)
            if (verdict is ZeroCopyNoFrames.Fail && !zeroCopyRetried) {
                failZeroCopy(if (verdict.remember) "no_video_frames" else "no_video_frames_unconfirmed", remember = verdict.remember)
                return true
            }
        } else {
            // Frames reach the VO: the check is done for this file.
            zeroCopyFrameCheckSinceNs = ZERO_COPY_CONFIRMED
        }
        return false
    }

    /**
     * Reopen this file on mediacodec-copy (once per engine). [remember] records a real failure
     * for this app version; a planned switch (HDR→SDR found at runtime) does not lock zero-copy.
     */
    private fun rememberZeroCopyFailure() {
        val scope = zeroCopyScope
        if (scope != null) mpvZeroCopyFailures.record(scope)
        else videoImagePreferences(context).mpvZeroCopyFailed = true
    }

    private fun restoreOrdinaryDecoderOptions(): Boolean {
        val software = acceleration.decoder == "software"
        val options = listOf(mpvLavcDecoderOptions(directSurface = false, display = displayHdrStandards,
            softwareDecoder = software), declaredColourOptions.takeUnless { software }.orEmpty())
            .filter { it.isNotBlank() }.joinToString(",")
        if (trySetProperty("vd-lavc-o", options)) return true
        Timber.e("MPV could not restore ordinary decoder options; rejecting unsafe reopen")
        failFilterRetirement()
        return false
    }

    private fun failZeroCopy(reason: String, remember: Boolean = true) {
        if (deferHdrTransition("decoder-fallback") { failZeroCopy(reason,remember) }) return
        Timber.w("%s MPV zero-copy %s (%s); reopening on safe decoder", HDR_AUDIT_TAG,
            if (remember) "failed" else "not used", reason)
        val wasResidentDynamicHdr = acceleration.residentDynamicHdr
        val wasFieldAudit = acceleration.ahbFieldAudit || acceleration.ahbFieldCertified
        val preserveDynamicHdr = wasResidentDynamicHdr || reason == "dynamic_hdr_discovered"
        // Raw planes were only preferred (plane shaders, chroma scaler): when the device cannot
        // import them (MediaTek NV21 is external-format only on Mali), stay zero-copy on the RGB
        // import, where #733's RGB shader twins run, instead of copying every frame back.
        // Static HDR took planes for exactness: never fall to the driver's RGB conversion; copy back
        // instead and keep later HDR there, without locking zero-copy for SDR.
        val staticHdrPlanes = acceleration.staticHdrPlanes
        if (staticHdrPlanes && remember) videoImagePreferences(context).mpvHdrPlanesFailed = true
        val sharedInteropFailure = hardAhbImportRejected || affectedGpuFirmware
        val planesToRgb = !sharedInteropFailure && !staticHdrPlanes && reason == "decoder_negotiation" && acceleration.residentInterop &&
            acceleration.residentPlanes && !preserveDynamicHdr && !wasFieldAudit &&
            !mpvStartupRequiresCpuFrames(imageOptions)
        if (planesToRgb) {
            Timber.w("%s MPV raw-plane import unavailable; retrying zero-copy on the RGB import", HDR_AUDIT_TAG)
            videoImagePreferences(context).mpvRawPlanesFailed = true
            zeroCopyFrameCheckSinceNs = 0L
            zeroCopyFrameWatch.reset()
            resetResidentVideoWatch()
            val position = positionMs().takeIf { it > 0L } ?: lastPlaybackPositionMs
            fallbackTrackSelection = captureOutputRestartState()
            noteOutputTransition()
            fileReady = false
            acceleration = acceleration.copy(residentPlanes = false)
            svpHalfRoute = false
            imageApplyStale = true
            lastImageTransfer = null
            lastImageGeometry.reset()
            accelerationFallback = "MediaCodec zero-copy: raw planes → RGB import"
            if (!trySetProperty("vo", "null") ||
                !trySetProperty("gpu-hwdec-interop", "mediacodec-svp-vulkan") ||
                !trySetProperty("hwdec", acceleration.hwdec) ||
                !trySetProperty("vo", configuredVo)) {
                failFilterRetirement()
                return
            }
            svpFilterDecided = false
            ended = false
            if (attached) reopenStream(position)
            return
        }
        if (sharedInteropFailure && acceleration.residentPlanes && reason == "decoder_negotiation") {
            Timber.w("%s MPV shared AHB import failure; skipping redundant RGB retry", HDR_AUDIT_TAG)
        }
        // Profile-specific incompatibility must not lock every MediaCodec source.
        if (remember && !preserveDynamicHdr && !wasFieldAudit && !staticHdrPlanes) rememberZeroCopyFailure()
        if (remember && !preserveDynamicHdr) com.ambient.tv.notifications.PlaybackFallbackNotices.post(com.ambient.tv.notifications.PlaybackFallback.VIDEO_ROUTE, url)
        zeroCopyRetried = true
        zeroCopyFrameCheckSinceNs = 0L
        zeroCopyFrameWatch.reset()
        resetResidentVideoWatch()
        val restoreDeinterlace = deinterlaceRequested || deinterlaceModeKey != "off"
        val position = positionMs().takeIf { it > 0L } ?: lastPlaybackPositionMs
        fallbackTrackSelection = captureOutputRestartState()
        noteOutputTransition()
        if (!clearNativeVideoFilters()) return
        deinterlaceGpuRejected = true
        deinterlaceGpu = false
        svpCopyBackSession = false
        fileReady = false
        val wasResidentInterop = acceleration.residentInterop || acceleration.svpResident
        svpHalfRoute = false
        acceleration = if (preserveDynamicHdr) {
            acceleration.dynamicHdrFallback(acceleration.vulkan && VideoAccelerationRuntime.current(context).mpvVulkanDecode,
                deinterlaceRequested || imageOptions.frameTransport == "copy" ||
                    reason in setOf("dynamic_hdr_filter_copyback", "gpu_filter_copyback"))
        } else acceleration.copy(zeroCopy = false, svpResident = false, residentInterop = false, residentPlanes = false,
            staticHdrPlanes = false, residentHdr10Plus = false, residentDovi = false, ahbFieldAudit = false, ahbFieldCertified = false)
        // Force image options to re-apply to the replacement decoder, even if the source's
        // transfer, scaler gate and surface dimensions are numerically unchanged.
        imageApplyStale = true
        lastImageTransfer = null
        lastImageGeometry.reset()
        accelerationFallback = if (preserveDynamicHdr) "Dynamic HDR → ${acceleration.decoder}: $reason"
            else "MediaCodec zero-copy → copy-back: $reason"
        if (!trySetProperty("vo", "null") ||
            (wasResidentInterop && !trySetProperty("gpu-hwdec-interop", "auto")) ||
            ((wasResidentDynamicHdr || wasFieldAudit) && !restoreOrdinaryDecoderOptions()) ||
            !trySetProperty("hwdec", acceleration.hwdec) ||
            !trySetProperty("vo", configuredVo)) {
            failFilterRetirement()
            return
        }
        pendingCpuDeinterlaceRestore = restoreDeinterlace
        svpFilterDecided = false
        ended = false
        if (attached) reopenStream(position)
    }

    private fun fallbackAcceleration(reason: String, reload: Boolean = true): Boolean {
        if (acceleration.residentDynamicHdr && !zeroCopyRetried && reload && !released && !filterRetirementFailed) {
            failZeroCopy(reason, remember = false)
            return true
        }
        // OpenGL cannot signal HDR on Android: leave the passthrough player to the direct reopen.
        if (!acceleration.preserveDynamicMetadata && mpvHdrPassthroughBlocksGlFallback(hdrGpuPassthrough, acceleration.gpu, released)) {
            Timber.w("MPV HDR passthrough: %s fallback (%s), reopening on the direct surface",
                if (acceleration.vulkan) "Vulkan" else "EGL PQ", reason)
            failHdrPassthrough(if (acceleration.vulkan) MpvHdrGpuReason.VULKAN_FALLBACK else MpvHdrGpuReason.OPENGL_FALLBACK)
            return true
        }
        val directDecoderFallback = acceleration.output == "direct" && reason in setOf("mediacodec_unavailable", "hdr_to_sdr")
        // An OpenGL SDR fallback must not silently replace native HDR presentation.
        if (acceleration.preserveDynamicMetadata && hdrGpuPassthrough) return false
        if ((!acceleration.vulkan && !directDecoderFallback) || accelerationRetried || released || filterRetirementFailed) return false
        if (deferHdrTransition("renderer-fallback") { fallbackAcceleration(reason,reload) }) return true
        val savedDeinterlaceFilter = if (deinterlaceGpu) mpvDeinterlaceGraph(appliedDeinterlaceKey, deinterlaceAutomatic,
            singleRate = deinterlaceSingleRate)?.let { "lavfi=[$it]" } else explicitDeinterlaceFilter
        if (!clearNativeVideoFilters()) return false
        deinterlaceGpu = false
        sdrToHdr.reset()
        if (sdrToHdr.rollbackFailed) {
            stopUnsafeConversionOutput()
            return false
        }
        VideoAccelerationRuntime.reportFallback("mpv", reason)
        if (vulkanRequested) VideoAccelerationRuntime.notifyUnavailable()
        accelerationRetried = true
        val position = positionMs().takeIf { it > 0L } ?: lastPlaybackPositionMs
        fallbackTrackSelection = captureOutputRestartState()
        val previousOutput = if (acceleration.vulkan) "Vulkan" else "MediaCodec Surface"
        val wasResidentDynamicHdr = acceleration.residentDovi || acceleration.residentHdr10Plus
        val wasFieldAudit = acceleration.ahbFieldAudit || acceleration.ahbFieldCertified
        acceleration = fallbackMpvAcceleration(acceleration, reason).copy(ahbFieldAudit = false, ahbFieldCertified = false)
        accelerationFallback = "$previousOutput → OpenGL / ${acceleration.decoder}: $reason"
        Timber.w("MPV output fallback: %s", reason)
        loadedShaderKeys = emptyList()
        svpCopyBackSession = false
        svpHalfRoute = false
        lastImageTransfer = null
        lastImageUpscaling = true
        lastLumaShaderEligible = true
        lastSvpSignature.reset()
        if (!trySetProperty("glsl-shaders", "") ||
            !trySetProperty("vo", "null") ||
            !trySetProperty("gpu-api", "opengl") ||
            !trySetProperty("gpu-context", "android") ||
            !trySetProperty("gpu-hwdec-interop", "auto") ||
            ((wasResidentDynamicHdr || wasFieldAudit) && !restoreOrdinaryDecoderOptions()) ||
            !trySetProperty("hwdec", acceleration.hwdec) ||
            !trySetProperty("vo", configuredVo)) {
            failFilterRetirement()
            return true
        }
        if (deinterlaceRequested) {
            if (!trySetGpuDecoder(true) || !rebuildMpvVideoFilterChain(emptyMap(), savedDeinterlaceFilter)) {
                deinterlaceFailed = true
            }
        }
        if (reload && attached) {
            fileReady = false
            svpFilterDecided = false
            ended = false
            reopenStream(position)
            setProperty("pause", if (nativePlayWanted || dvPrimeTarget != null) "no" else "yes")
        }
        return true
    }

    override fun updateSdrToHdr(request: SdrToHdrRequest?): SdrToHdrStatus {
        if (released) return SdrToHdrStatus.OFF
        // Do not change the selected renderer, decoder or acceleration mode for this option.
        // Check decoded AND filtered frames: HDR tone-mapped by another filter is not SDR input.
        val supported = request != null && !conversionOutputUnsafe && attached && fileReady && !ended && errorMessage == null &&
            !performanceProfile(context).gateSdrToHdr && acceleration.vulkan && hdr10SwapchainSupported != false &&
            (isPlaying() || sdrToHdr.active) &&
            getPropertyString("current-gpu-context") == "androidvk" &&
            supportsMpvSdrToHdrInput(getPropertyString("current-vo"), getPropertyString("gpu-api"),
                getPropertyString("video-dec-params/gamma"), getPropertyString("video-params/gamma"),
                getPropertyString("video-out-params/gamma"), getPropertyString("video-params/primaries")) &&
            !mpvHasCustomColorProfile { getPropertyString(it) }
        val now = SystemClock.elapsedRealtime()
        val status = sdrToHdr.update(request, supported, now)
        if (sdrToHdr.rollbackFailed) {
            stopUnsafeConversionOutput()
            return SdrToHdrStatus.FAILED
        }
        if (status != SdrToHdrStatus.ACTIVE) sdrToHdrDisplayWatch.reset()
        else {
            val display = com.ambient.tv.ui.display.defaultDisplay(context)
            val ratio = com.ambient.tv.ui.display.displayHdrSdrRatio(display)
            com.ambient.tv.ui.display.DisplayHdrRatioEvidence.note(display, ratio, hdrOutput = true)
            val displayHdr = com.ambient.tv.ui.display.displayHdrModeFromRatio(ratio,
                com.ambient.tv.ui.display.DisplayHdrRatioEvidence.reliable(display))
            if (sdrToHdrDisplayWatch.update(displayHdr,
                    isPlaying() && !com.ambient.tv.ui.player.PlaybackOutputTransition.active(), now)) {
                Timber.w("%s SDR to HDR disabled: display stayed SDR (ratio=%s); back to SDR output", HDR_AUDIT_TAG, ratio)
                sdrToHdr.fail()
                if (sdrToHdr.rollbackFailed) stopUnsafeConversionOutput()
                conversionSampleStarted = 0L
                return SdrToHdrStatus.FAILED
            }
        }
        if (videoImagePreferences(context).filterWatchdogMode == "off" || status != SdrToHdrStatus.ACTIVE || !isPlaying() ||
            getPropertyString("seeking") == "yes" || getPropertyString("paused-for-cache") == "yes" ||
            com.ambient.tv.ui.player.PlaybackOutputTransition.active()) {
            conversionSampleStarted = 0L
            conversionCounterContinuity.reset()
        } else {
            renderSampleReader.read(MPV_SAMPLE_DROPS)
            val dropped = renderSampleReader.dropped
            if (!conversionCounterContinuity.observe(renderSampleReader.renderDropCount, renderSampleReader.decoderDropCount)) {
                conversionSampleStarted = 0L
            } else if (conversionSampleStarted == 0L) {
                // Leave mode-switch warmup out of the steady-playback sample.
                conversionSampleStarted = now + 3_000L
                conversionSampleDrops = dropped
            } else if (now < conversionSampleStarted) {
                conversionSampleDrops = dropped
            } else if (now - conversionSampleStarted >= (mpvRenderSampleSeconds(false, videoImagePreferences(context).frameDropTestSeconds) * 1_000).toLong()) {
                val seconds = (now - conversionSampleStarted) / 1000.0
                if (mpvRenderOverloaded(dropped - conversionSampleDrops, containerFps() ?: 0.0, seconds)) {
                    if (videoImagePreferences(context).filterWatchdogMode == "warn") {
                        com.ambient.tv.ui.player.postFilterWatchdogWarning("MPV")
                        conversionSampleStarted = now
                        conversionSampleDrops = dropped
                        return status
                    }
                    Timber.w("SDR to HDR disabled for this player: sustained frame drops")
                    sdrToHdr.fail()
                    if (sdrToHdr.rollbackFailed) stopUnsafeConversionOutput()
                    conversionSampleStarted = 0L
                    return SdrToHdrStatus.FAILED
                }
                conversionSampleStarted = now
                conversionSampleDrops = dropped
            }
        }
        return status
    }

    private fun stopUnsafeConversionOutput() {
        if (conversionOutputUnsafe || released) return
        conversionOutputUnsafe = true
        Timber.e("SDR to HDR rollback failed; stopping unverified video output")
        pause()
        detachSurface()
        errorMessage = context.getString(com.ambient.tv.R.string.sdr_to_hdr_restore_failed)
    }

    override fun uiHdrStandard(): com.ambient.tv.ui.player.HdrStandard? {
        if (released || !fileReady || !attached || ended || errorMessage != null ||
            conversionOutputUnsafe || attachedSurface?.isValid != true) return null
        // ACTIVE already requires a confirmed PQ target and producer tag.
        if (sdrToHdr.active) return com.ambient.tv.ui.player.HdrStandard.HDR10
        if (sdrToHdr.engaged) return null
        val vo = getPropertyString("current-vo")
        val gamma = mpvHdrOutputGamma(vo, getPropertyString("video-out-params/gamma"), getPropertyString("video-target-params/gamma"))
        val target = when (mpvNativeHdrOutput(vo, gamma)) {
            "hdr10" -> com.ambient.tv.ui.player.HdrStandard.HDR10
            "hlg" -> com.ambient.tv.ui.player.HdrStandard.HLG
            else -> return null
        }
        // A renderer target does not establish its negotiated Android surface format.
        // Unknown/SDR/mismatching producer tags remain unverified, including GPU tone maps.
        return com.ambient.tv.ui.player.compatibleHdrTransfer(target,
            com.ambient.tv.ui.player.hdrSurfaceTransferStandard(sdrToHdrProperties.outputDataSpace()))
    }

    override fun sdrToHdrPath(): com.ambient.tv.ui.display.SdrToHdrPath {
        val vo = getPropertyString("current-vo")?.trim()?.lowercase()
        val api = getPropertyString("gpu-api")?.trim()?.lowercase()
        val vulkanGpuNext = acceleration.vulkan && (vo.isNullOrBlank() || vo == "gpu-next") &&
            (api.isNullOrBlank() || api == "vulkan")
        val supportedInput = fileReady && supportsMpvSdrToHdrInput(vo, api,
            getPropertyString("video-dec-params/gamma"), getPropertyString("video-params/gamma"),
            getPropertyString("video-out-params/gamma"), getPropertyString("video-params/primaries"))
        val reason = when {
            released || !attached || !fileReady || ended -> SdrToHdrUnavailableReason.NOT_READY
            errorMessage != null || sdrToHdr.conversionFailed || conversionOutputUnsafe -> SdrToHdrUnavailableReason.OUTPUT_FAILED
            !vulkanGpuNext || getPropertyString("current-gpu-context") != "androidvk" -> SdrToHdrUnavailableReason.PLAYER_OUTPUT
            performanceProfile(context).gateSdrToHdr -> SdrToHdrUnavailableReason.REDUCED_EFFECTS
            hdr10SwapchainSupported == false -> SdrToHdrUnavailableReason.SWAPCHAIN_NO_HDR10
            !supportedInput -> SdrToHdrUnavailableReason.SOURCE_NOT_SDR
            listOf("icc-profile", "image-lut", "target-lut").any { !getPropertyString(it).isNullOrBlank() } -> SdrToHdrUnavailableReason.FILTER_CONFLICT
            else -> null
        }
        return com.ambient.tv.ui.display.SdrToHdrPath(
            kind = if (vulkanGpuNext) com.ambient.tv.ui.display.SdrToHdrPlayerKind.MPV_VULKAN
            else com.ambient.tv.ui.display.SdrToHdrPlayerKind.MPV_UNSUPPORTED,
            blocked = reason != null, reason = reason,
        )
    }

    private fun logHdrDiagnostics(reason: String) {
        val names = listOf(
            "current-vo", "current-ao", "audio-codec-name", "audio-params/channels", "audio-params/channel-count",
            "audio-out-params/format", "audio-out-params/channels", "audio-out-params/channel-count", "audio-spdif",
            "video-codec", "video-codec-name", "video-format", "hwdec-current",
            "width", "height", "video-params/pixelformat", "video-params/aspect",
            "video-params/primaries", "video-params/gamma", "video-params/colormatrix",
            "video-params/colorlevels", "video-params/sig-peak", "video-params/max-cll",
            "video-params/max-fall", "video-out-params/pixelformat",
            "video-out-params/primaries", "video-out-params/gamma",
            "video-out-params/colormatrix", "video-out-params/colorlevels"
        )
        val values = names.joinToString(" | ") { name ->
            "$name=${getPropertyString(name) ?: getPropertyDouble(name, Double.NaN).takeIf { !it.isNaN() }?.toString() ?: "?"}"
        }
        Timber.i("%s MPV %s | %s", HDR_AUDIT_TAG, reason, values)
    }

    private fun command(vararg args: String) {
        check(android.os.Looper.myLooper() === workerHandler.looper)
        if (nativeCommandsBlocked()) return
        if (args.firstOrNull() == "loadfile" && (filterRetirementFailed || hdrSceneSession == null && activeCpuImageFilters["plex-svp"]?.contains(":hdr-pass=") == true)) { reportUncertainNativeOutput(); return }
        val rc = MpvNativeBridge.nativeCommand(handle, args)
        if (rc < 0) errorMessage = context.getString(com.ambient.tv.R.string.mpv_command_failed, rc)
    }

    private fun trySetNativeShaderList(paths: Array<String>): Boolean {
        check(android.os.Looper.myLooper() === workerHandler.looper)
        if (!nativeShaderListAvailable || nativeCommandsBlocked()) return false
        return try {
            MpvNativeBridge.nativeSetShaderList(handle, paths) >= 0
        } catch (_: UnsatisfiedLinkError) {
            nativeShaderListAvailable = false
            false
        }
    }

    private fun optionalCommand(vararg args: String): Boolean {
        check(android.os.Looper.myLooper() === workerHandler.looper)
        if (nativeCommandsBlocked()) return false
        if (args.firstOrNull() == "loadfile" && (filterRetirementFailed || hdrSceneSession == null && activeCpuImageFilters["plex-svp"]?.contains(":hdr-pass=") == true)) return false
        val rc = MpvNativeBridge.nativeCommand(handle, args)
        if (rc < 0) Timber.w("Optional MPV command failed (%d): %s", rc, args.joinToString(" "))
        return rc >= 0
    }

    private fun setProperty(name: String, value: String) {
        trySetProperty(name, value)
    }

    /** LOGCAT_DIAGNOSTICS benchmarking only: see DiagnosticImageReceiver. */
    internal fun diagnosticProperty(name: String, value: String) {
        Timber.i("DIAG property %s=%s -> %s", name, value, trySetProperty(name, value))
    }

    private fun trySetProperty(name: String, value: String): Boolean {
        check(android.os.Looper.myLooper() === workerHandler.looper)
        if (nativeCommandsBlocked()) return false
        // Also gate indirect resume requests (surface reattach, output recovery,
        // and renderer hand-off), not just the public play() entry point.
        if (name == "pause" && value == "no" && (hdrSceneHold.active || hdrTransitions.waiting || filterRetirementFailed)) return true
        val result = MpvNativeBridge.nativeSetPropertyString(handle, name, value)
        if (result < 0) Timber.w("AV-AUDIT MPV property rejected: %s (%d)", name, result)
        return result >= 0
    }

    private fun setPropertyDouble(name: String, value: Double) {
        if (!nativeCommandsBlocked()) MpvNativeBridge.nativeSetPropertyDouble(handle, name, value)
    }

    private fun getPropertyString(name: String): String? {
        check(android.os.Looper.myLooper() === workerHandler.looper)
        return if (!nativeCommandsBlocked()) MpvNativeBridge.nativeGetPropertyString(handle, name) else null
    }
    private fun getPropertyDouble(name: String, fallback: Double): Double {
        check(android.os.Looper.myLooper() === workerHandler.looper)
        return if (!nativeCommandsBlocked()) MpvNativeBridge.nativeGetPropertyDouble(handle, name, fallback) else fallback
    }

    override fun release() {
        if (released) return
        retiringNative = true
        if (mpvStopsStreamBeforeDestroy(liveStream, broadcastSource)) {
            // Drop the server connection first, without waiting for mpv's reply: the old live
            // subscription closes while the event pump and mpv_terminate_destroy finish, and the
            // next player does not wait on a network read.
            runCatching { MpvNativeBridge.nativeCommand(handle, arrayOf("async", "stop")) }
                .onFailure { Timber.w(it, "MPV async stop before destroy failed") }
        }
        fun cleanup(action: () -> Unit) {
            runCatching(action).onFailure { Timber.w(it, "MPV ancillary release failed") }
        }
        cleanup { finishDvPrime() }
        cleanup { sdrToHdr.reset() }
        cleanup { cancelHdrScenePass() }
        cleanup { imageScope.cancel() }
        cleanup { detachVideoOutput() }
        released = true
        try {
            stopEventPump()
            MpvNativeBridge.nativeDestroy(handle)
        } catch (failure: Throwable) {
            retiredHdrScenes.forEach(HdrSceneSession::quarantine)
            MpvRetainedOwners.retain(this)
            throw failure
        }
        retiredHdrScenes.forEach { scene -> cleanup { scene.cleanup() } }
        retiredHdrScenes.clear()
        // The native player closed normally.
        cleanup { processingGuard.disarm() }
    }
}

/** Live TV and Tvheadend recordings stop their stream before the handle is destroyed. */
internal fun mpvStopsStreamBeforeDestroy(liveStream: Boolean, broadcastSource: Boolean): Boolean =
    liveStream || broadcastSource

/** Audio stays off with an audio track selected: mpv dropped it after an output failure. */
internal fun mpvAudioOutputDropped(selectedAid: String?, currentAudioId: String?, hasAudioTracks: Boolean, hasVideoTracks: Boolean): Boolean =
    hasVideoTracks && hasAudioTracks && selectedAid != null && selectedAid != "no" && selectedAid != "false" &&
        currentAudioId.isNullOrBlank()

/** Continuous time a selected audio track may stay without an output while mpv has its data. */
internal const val MPV_AUDIO_OUTPUT_MISSING_MS = 5_000L

/** Missing output time after which mpv's audio output is reopened once before a fallback. */
internal const val MPV_AUDIO_OUTPUT_RELOAD_MS = 1_500L

internal enum class MpvMissingAudioOutputStep { WAIT, RELOAD, GIVE_UP }

/**
 * Missing output for [MPV_AUDIO_OUTPUT_RELOAD_MS]: reload the output once ([reloaded]); the
 * remainder of [MPV_AUDIO_OUTPUT_MISSING_MS] then decides, so the fallback comes no later than
 * before. During a confirmed display switch ([transition]) one extra early reload may run
 * ([reloadedInTransition]); giving up waits until the switch window is over.
 */
internal fun mpvMissingAudioOutputStep(
    waitedMs: Long, reloaded: Boolean, reloadedInTransition: Boolean = false, transition: Boolean = false,
): MpvMissingAudioOutputStep = when {
    transition -> if (!reloadedInTransition && !reloaded && waitedMs >= MPV_AUDIO_OUTPUT_RELOAD_MS)
        MpvMissingAudioOutputStep.RELOAD else MpvMissingAudioOutputStep.WAIT
    !reloaded -> if (waitedMs >= MPV_AUDIO_OUTPUT_RELOAD_MS) MpvMissingAudioOutputStep.RELOAD else MpvMissingAudioOutputStep.WAIT
    waitedMs >= MPV_AUDIO_OUTPUT_MISSING_MS - MPV_AUDIO_OUTPUT_RELOAD_MS -> MpvMissingAudioOutputStep.GIVE_UP
    else -> MpvMissingAudioOutputStep.WAIT
}

/**
 * mpv should be producing audio but has no output: a track is active, no audio has been played
 * since it was (re)initialised, mpv is not paused and not waiting for its cache, and the demuxer
 * has stopped reading because it has what it needs. A healthy open has its AO before the first
 * FILE_LOADED poll; track switches reopen it within a second. An audio track that has ended
 * keeps its last audio-pts, so it never counts. Lazy reads keep the normal case (an open AO)
 * to one property read.
 */
internal fun mpvAudioOutputMissing(
    currentAo: String?,
    currentAudioId: () -> String?,
    audioPts: () -> String?,
    paused: () -> Boolean,
    waitingForCache: () -> Boolean,
    demuxerIdle: () -> Boolean,
): Boolean = currentAo.isNullOrBlank() && !currentAudioId().isNullOrBlank() && audioPts().isNullOrBlank() &&
    !paused() && !waitingForCache() && demuxerIdle()

/** Sustained time without audio output before [mpvAudioOutputDropped] counts (track switches are shorter). */
internal const val MPV_AUDIO_DROP_CONFIRM_NS = 1_500_000_000L

/**
 * Rate and channel mask of the IEC61937 stream mpv's AudioTrack opens for [codec]
 * (mpv-audiotrack-passthrough.patch): TrueHD and DTS-HD MA as 8 x 192 kHz HBR, E-AC-3 and
 * DTS-HD at 192 kHz stereo, AC-3 and DTS at 48 kHz stereo.
 */
internal fun mpvIec61937Layout(codec: String?): Pair<Int, Int> = when (codec?.lowercase()) {
    "truehd", "mlp" -> 192_000 to android.media.AudioFormat.CHANNEL_OUT_7POINT1_SURROUND
    "eac3", "dtshd", "dts-hd" -> 192_000 to android.media.AudioFormat.CHANNEL_OUT_STEREO
    else -> 48_000 to android.media.AudioFormat.CHANNEL_OUT_STEREO
}

/** The bitstream mpv makes itself for [mode] (AC-3 encode, DTS core), or null for passthrough and PCM. */
internal fun mpvEncodedOutputCodec(mode: com.ambient.tv.ui.player.AudioOutputMode): String? = when (mode) {
    com.ambient.tv.ui.player.AudioOutputMode.LOCAL_AC3 -> "ac3"
    com.ambient.tv.ui.player.AudioOutputMode.DTS_CORE -> "dts"
    else -> null
}

/** Codecs MPV may send as bitstream (passthrough, DTS core, local AC3 plan). */
internal fun mpvBitstreamCodec(codec: String?): Boolean =
    codec?.lowercase() in setOf("ac3", "eac3", "truehd", "mlp", "dts", "dca", "dtshd", "dts-hd")
