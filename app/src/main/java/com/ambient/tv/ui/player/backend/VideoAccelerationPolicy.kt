package com.ambient.tv.ui.player.backend

import com.ambient.tv.data.local.VlcImageOptions

import kotlinx.serialization.Serializable
import com.ambient.tv.data.local.MpvImageOptions
import com.ambient.tv.ui.player.HdrStandard
import com.ambient.tv.ui.player.nativeHdrSurfacePreferred

internal fun mpvNeedsGpuProcessing(o: MpvImageOptions): Boolean =
    o.scaler != "bilinear" || o.chromaScaler != "bilinear" || o.downscaler != "bilinear" ||
        o.deband != "off" || o.sharpening != "off" || o.denoise != "off" || o.deblock != "off" || o.filmGrain != "off" ||
        o.superResolution || o.antiring > 0 || o.sigmoid || o.svpMode != "off" ||
        o.brightness != 0 || o.contrast != 0 || o.saturation != 0 || o.gamma != 0 ||
        o.toneMapping != "auto" || o.ditherDepth !in setOf("auto", "no") || o.colorMatrix != "auto" ||
        // mpv's own smoothing blends on the GPU: "Automatisch" must not pick the direct output for it.
        o.smoothing

@Serializable
data class VulkanDecodeProfile(val codec: String, val bits: Int, val width: Int, val height: Int)

@Serializable
data class VulkanSurfaceFormat(val format: Int, val colorSpace: Int)

@Serializable
data class VulkanDeviceCapabilities(
    val render: Boolean = false,
    val device: String = "",
    val version: Long = 0,
    val profiles: List<VulkanDecodeProfile> = emptyList(),
    val reason: String = "probe_unavailable",
    val hostQueryReset: Boolean = false,
    // Present only in newer probes; absence must not be mistaken for a negative result.
    val surfaceColorSpaces: List<Int>? = null,
    val surfaceFormats: List<VulkanSurfaceFormat>? = null,
    val androidHardwareBufferImport: Boolean? = null,
    val foreignQueueFamily: Boolean? = null,
    val samplerYcbcrConversion: Boolean? = null,
    val syncFdImportExport: Boolean? = null,
    val deviceUuid: String = "",
    /**
     * Diagnostic: the driver's compression of typical intermediate images (VK_EXT_image_compression_control),
     * e.g. "rgba8" -> "default" (lossless, AFBC on Mali), "rgba8Storage" -> "none". Null when not queryable.
     */
    val imageCompression: Map<String, String>? = null,
) {
    /** Hardware prerequisites only, not a claim that the loaded vout implements interop. */
    val androidInteropPrerequisites: Boolean get() = render && androidHardwareBufferImport == true &&
        foreignQueueFamily == true && samplerYcbcrConversion == true && syncFdImportExport == true
    val hdr10SurfaceSupported: Boolean? get() = surfaceColorSpaces?.contains(1000104008)
}

/** Reuse only immutable device evidence for the same validated device. Surface data is fresh. */
internal fun mergeValidatedVulkanSurface(device: VulkanDeviceCapabilities, surface: VulkanDeviceCapabilities): VulkanDeviceCapabilities {
    if (!device.render || !surface.render || surface.device != device.device || surface.version != device.version ||
        surface.deviceUuid != device.deviceUuid)
        return surface.copy(render = false, reason = if (surface.render) "device_changed" else surface.reason)
    return device.copy(surfaceColorSpaces = surface.surfaceColorSpaces, surfaceFormats = surface.surfaceFormats)
}

data class VideoAccelerationCapabilities(
    val checked: Boolean = false,
    val device: VulkanDeviceCapabilities = VulkanDeviceCapabilities(),
    val mpvOutputBuilt: Boolean = false,
    val mpvDecodeBuilt: Boolean = false,
    val vlcOutputBuilt: Boolean = false,
    /** EGL offers EGL_EXT_gl_colorspace_bt2020_pq plus a 10-bit RGB window config ([MpvEglHdrProbe]). */
    val eglHdr10Pq: Boolean = false,
    /** The loaded libmpv contains the EGL HDR surface patch ([MpvNativeFeatures.EGL_HDR_SURFACE]). */
    val mpvEglHdrSurface: Boolean = false,
    /** The window surface dataspace can be read back (libambientvulkan), so the EGL route can be confirmed. */
    val surfaceDataSpaceReadable: Boolean = false,
) {
    /** EGL PQ passthrough is possible: device EGL support, patched libmpv and a verifiable surface. */
    val mpvEglHdrRoute get() = checked && eglHdr10Pq && mpvEglHdrSurface && surfaceDataSpaceReadable
    val mpvVulkanOutput get() = checked && device.render && device.hostQueryReset && device.version >= ((1L shl 22) or (2L shl 12)) && mpvOutputBuilt
    val mpvVulkanDecode get() = mpvVulkanOutput && mpvDecodeBuilt && device.profiles.isNotEmpty()
    val vlcVulkanOutput get() = checked && device.render && vlcOutputBuilt
}

/**
 * MPV image work the user actually chose: what still needs a GPU after untouched defaults are
 * replaced by their cheap variant ([effectiveMpvImageOptions] with cheapDefaults). The factory
 * Lanczos/deband/sigmoid alone do not count; Auto then keeps the direct surface.
 */
internal fun mpvUserImageProcessing(o: MpvImageOptions, reducedEffects: Boolean, allowSvp: Boolean): Boolean =
    mpvNeedsGpuProcessing(effectiveMpvImageOptions(o, reducedEffects, allowSvp, cheapDefaults = true))

data class MpvAccelerationPlan(
    val output: String,
    val decoder: String,
    val fallback: String? = null,
    /**
     * vo=gpu may sample MediaCodec output through AImageReader (hwdec=mediacodec) instead of
     * copying every frame to system memory and uploading it again (mediacodec-copy). mpv falls
     * back to the next hwdec entry when the interop is unavailable. Off after a recorded failure.
     */
    val zeroCopy: Boolean = false,
    val svpResident: Boolean = false,
    val residentInterop: Boolean = false,
    val residentPlanes: Boolean = false,
    /** "Automatisch" took static HDR10/HLG resident only because raw planes keep it exact. */
    val staticHdrPlanes: Boolean = false,
    val residentHdr10Plus: Boolean = false,
    val residentDovi: Boolean = false,
    val forceCopyBack: Boolean = false,
    val preserveDynamicMetadata: Boolean = false,
    // Isolated renderaudit only. Each AHB frame must match its exact raw reference.
    val ahbFieldAudit: Boolean = false,
    val ahbFieldCertified: Boolean = false,
) {
    val residentDynamicHdr get() = residentDovi || residentHdr10Plus
    val vulkan get() = output == "vulkan"
    val gpu get() = output == "gpu" || vulkan
    val vo get() = when (output) { "vulkan" -> "gpu-next"; "gpu" -> "gpu"; else -> "mediacodec_embed" }
    val context get() = if (vulkan) "androidvk" else "android"
    val hwdec get() = when {
        decoder == "software" -> "no"
        preserveDynamicMetadata && decoder == "vulkan" -> if (forceCopyBack) "vulkan-copy" else "vulkan"
        gpu && forceCopyBack -> if (decoder == "vulkan") "vulkan-copy,mediacodec-copy" else "mediacodec-copy"
        decoder == "vulkan" -> "vulkan,mediacodec-copy"
        vulkan && residentDynamicHdr -> "mediacodec"
        vulkan && (svpResident || residentInterop) -> MPV_ZERO_COPY_HWDEC
        // Unpatched gpu-next/Vulkan needs CPU-accessible MediaCodec frames.
        vulkan -> "mediacodec-copy"
        // OpenGL: zero-copy through AImageReader first, mpv falls back to copy-back itself.
        // A runtime copy→zero-copy switch is never made (black plane after a decoder switch).
        output == "gpu" -> if (zeroCopy) MPV_ZERO_COPY_HWDEC else "mediacodec-copy"
        else -> "mediacodec"
    }
    /**
     * Decoder for OpenGL with/without copy-back.
     * [cpuFrames]: a CPU filter needs system-memory frames. Vulkan-decoded images are sampled by
     * libplacebo directly, so shader-only copy-back does not force vulkan-copy.
     */
    fun hwdecForProcessing(copyBack: Boolean, deinterlace: Boolean, cpuFrames: Boolean = copyBack): String = when {
        decoder == "software" -> "no"
        forceCopyBack -> hwdec
        residentDynamicHdr && (cpuFrames || deinterlace) -> "vulkan-copy"
        // Shaders never need copy-back on a resident Vulkan route: on raw planes the LUMA passes run,
        // on the RGB plane their RGB twins (MpvRgbShaderAdapter.kt). Only CPU work needs readable frames.
        (svpResident || residentInterop) && (cpuFrames || deinterlace) -> if (decoder == "vulkan") "vulkan-copy,mediacodec-copy" else "mediacodec-copy"
        decoder == "vulkan" && (cpuFrames || deinterlace) -> if (preserveDynamicMetadata) "vulkan-copy" else "vulkan-copy,mediacodec-copy"
        vulkan -> hwdec
        copyBack || deinterlace -> "mediacodec-copy"
        else -> hwdec
    }
}

/** Resident transport is only chosen before decoder creation. Native profile,
 * extension, bit depth and surface checks remain authoritative. */
internal fun MpvAccelerationPlan.withSvpResident(
    options: MpvImageOptions, supported: Boolean, hdr: Boolean, hdrResidentAllowed: Boolean = false,
): MpvAccelerationPlan = copy(svpResident = supported && vulkan && decoder != "software" &&
    options.frameTransport != "copy" && (!hdr || hdrResidentAllowed) && options.svpMode != "off" && svpResidentRequested(options.svp) &&
    // Luma shaders follow SVP's RGB output through their RGB twins; chroma shaders have nothing to do there.
    options.denoise == "off" && options.deblock == "off")

/** Prefer explicit raw planes for plane-sensitive shaders and tagged HDR10+.
 * Native device, format, chroma and per-frame metadata checks remain authoritative.
 * Auto retains the established decoder policy and the independent SVP preference. */
internal fun MpvAccelerationPlan.withFrameTransport(
    options: MpvImageOptions, supported: Boolean, hdr: Boolean, staticHdrAllowed: Boolean = false,
    planesSupported: Boolean = false, hdr10Plus: Boolean = false, hdr10PlusSupported: Boolean = false,
    dovi: Boolean = false, doviSupported: Boolean = false,
    preferDeinterlacePlanes: Boolean = false,
    nativeVulkanDecode: Boolean = false,
    autoResident: Boolean = false,
): MpvAccelerationPlan {
    val o = options.normalized()
    if (o.frameTransport == "copy") {
        if (gpu && (dovi || hdr10Plus)) return copy(
            decoder = if (decoder == "vulkan") "vulkan" else "software",
            zeroCopy = false, svpResident = false, residentInterop = false, residentPlanes = false,
            residentHdr10Plus = false, residentDovi = false, forceCopyBack = true,
            preserveDynamicMetadata = true)
        return copy(zeroCopy = false, svpResident = false, residentInterop = false, residentPlanes = false,
            residentHdr10Plus = false, residentDovi = false, forceCopyBack = gpu)
    }
    if (o.frameTransport == "resident" && vulkan && decoder == "vulkan" && (dovi || hdr10Plus))
        return copy(preserveDynamicMetadata = true)
    // Auto: an SDR picture on Vulkan with MediaCodec stays on the GPU when the native
    // import is available; otherwise every frame is copied through system memory
    // (slow at 4K). Static HDR10/HLG takes it only as raw planes: mpv then converts the exact
    // decoded YCbCr itself, as on copy-back, instead of the driver's RGB conversion. Dynamic
    // HDR keeps its established routes unless resident is chosen.
    val autoStaticHdrPlanes = o.frameTransport == "auto" && autoResident && hdr && staticHdrAllowed &&
        planesSupported && !hdr10Plus && !dovi
    val residentRequested = o.frameTransport == "resident" ||
        o.frameTransport == "auto" && autoResident && !hdr && !hdr10Plus && !dovi || autoStaticHdrPlanes
    val eligible = residentRequested && supported &&
        vulkan && decoder == "mediacodec" && (!hdr || staticHdrAllowed || hdr10Plus && planesSupported && hdr10PlusSupported || dovi && planesSupported && doviSupported) && o.svpMode == "off"
    val requiresPlanes = (preferDeinterlacePlanes && planesSupported) || hdr10Plus || dovi || autoStaticHdrPlanes ||
        !mpvRgbResidentChromaCompatible(o) || mpvStartupRequiresCopyBack(o)
    val raw = eligible && planesSupported && requiresPlanes
    // Plane shaders prefer raw planes where the device has them (exact LUMA/CHROMA passes); without
    // them the RGB plane stays resident (luma twins run, chroma hooks idle) instead of copying every
    // frame. Dynamic HDR metadata and CPU filters still need planes or copy-back.
    val planesMandatory = hdr10Plus || dovi || autoStaticHdrPlanes || mpvStartupRequiresCpuFrames(o)
    val dynamic = dovi || hdr10Plus
    if (o.frameTransport == "resident" && gpu && dynamic &&
        !(raw && (!dovi || doviSupported) && (!hdr10Plus || hdr10PlusSupported))) {
        // Explicit GPU transport must never negotiate an ordinary MediaCodec
        // decoder that can consume RPU/EL or HDR10+ before the renderer sees it.
        return dynamicHdrFallback(vulkan && nativeVulkanDecode && decoder != "software",
            cpuFrames = mpvStartupRequiresCopyBack(o))
    }
    return copy(residentInterop = eligible && (!requiresPlanes || raw || !planesMandatory), residentPlanes = raw,
        staticHdrPlanes = raw && autoStaticHdrPlanes,
        residentHdr10Plus = raw && hdr10Plus && hdr10PlusSupported, residentDovi = raw && dovi && doviSupported)
}

/** The import performs YCbCr conversion on the GPU; chroma scaling and chroma hooks only apply on planes. */
internal fun mpvRgbResidentChromaCompatible(options: MpvImageOptions): Boolean =
    options.chromaScaler in setOf("bilinear", "lanczos")

/** A raw dynamic HDR importer may reject FEL, AV1 P10, or an unsupported
 * base signal. Retain the native FFmpeg RPU/EL path; do not silently decode
 * just the compatible base with a MediaCodec copy-back decoder. */
internal fun MpvAccelerationPlan.dynamicHdrFallback(vulkanDecode: Boolean, cpuFrames: Boolean): MpvAccelerationPlan =
    copy(decoder = if (vulkanDecode) "vulkan" else "software",
        zeroCopy = false, svpResident = false, residentInterop = false, residentPlanes = false,
        residentDovi = false, residentHdr10Plus = false, forceCopyBack = cpuFrames,
        preserveDynamicMetadata = true)

internal const val MPV_ZERO_COPY_HWDEC = "mediacodec,mediacodec-copy"

/**
 * Expert option "compressed intermediate images": libplacebo (gpu-next on Vulkan) then creates its
 * intermediate images without storage usage unless a compute shader writes them, because storage
 * usage disables Arm Mali's lossless framebuffer compression (AFBC). Mali only: other GPUs gain
 * nothing from it, and compute scalers run as fragment shaders instead.
 */
internal fun mpvFragmentFbos(enabled: Boolean, vulkanDevice: String): Boolean =
    enabled && vulkanDevice.contains("Mali", ignoreCase = true)

/** libplacebo option of prepare_mpv_placebo_afbc.py; an older runtime only logs it as unknown. */
internal const val MPV_FRAGMENT_FBOS_OPTION = "ambient_fragment_fbos=yes"

/**
 * SVP on ARM Mali GPUs runs on a half-size picture (2x2 averaged in the AHB conversion; mpv scales
 * back up). Measured on a Mali-G57 at 1080p: full-size motion search alone took 250-610 ms per
 * source pair and the VO ~16 ms per fresh frame, far beyond the 60 fps budget.
 */
internal fun mpvSvpHalfResident(svpResident: Boolean, vulkanDevice: String, nativeSupported: Boolean,
    processingScale: Int = 0): Boolean =
    svpResident && nativeSupported && when (processingScale) {
        1 -> false
        2 -> true
        else -> vulkanDevice.contains("Mali", ignoreCase = true)
    }

/**
 * On the half-size SVP route the GPU has no budget left for VO work: on a Mali-G57 CAS and deband
 * cost ~10 ms per fresh frame and the Lanczos 2x upscale another ~10 ms, while SVP itself already
 * uses ~60 % of the GPU at 60 fps. While SVP runs there they are skipped and the upscale is
 * bilinear; the saved choice is untouched and applies again without SVP.
 */
internal fun mpvSvpGpuBudget(options: MpvImageOptions, halfRoute: Boolean, svpInterpolates: Boolean = false): MpvImageOptions = when {
    options.svpMode == "off" -> options
    // "SVP priority" ([SvpOptions.priority]): every extra that competes with SVP for the GPU goes.
    // Shield (log_14): these extras alone took ~16.5 ms of each 16.7 ms frame at 60 fps.
    svpInterpolates && options.svp.priority -> options.copy(sharpening = "off", deband = "off", denoise = "off",
        deblock = "off", superResolution = false, filmGrain = "off", scaler = "bilinear",
        chromaScaler = "bilinear", downscaler = "bilinear", sigmoid = false)
    halfRoute -> options.copy(sharpening = "off", deband = "off", scaler = "bilinear")
    else -> options
}

/** hwdec-current of a zero-copy plan that ended on copy-back: the AImageReader interop failed. */
internal fun mpvZeroCopyInteropFailed(plan: MpvAccelerationPlan, hwdecCurrent: String?): Boolean =
    (plan.zeroCopy && plan.output == "gpu" || plan.residentInterop && plan.vulkan) && hwdecCurrent?.trim() == "mediacodec-copy"

/** Effective decoder path for stats: zero-copy, copy-back, Vulkan or software. Blank: not settled yet. */
internal fun mpvDecoderPathLabel(hwdecCurrent: String?): String = when (hwdecCurrent?.trim()) {
    null, "" -> "–"
    "no" -> "Software"
    "mediacodec" -> "MediaCodec (zero-copy)"
    "mediacodec-copy" -> "MediaCodec (copy-back)"
    "vulkan" -> "Vulkan Video (zero-copy)"
    "vulkan-copy" -> "Vulkan Video (copy-back)"
    else -> hwdecCurrent.trim()
}

/** Software is an emergency path only: with a hardware decoder present a stored "software" acts as Auto. */
fun mpvDecoderChoices(hardwareDecoder: Boolean): List<String> =
    if (hardwareDecoder) listOf("auto", "mediacodec", "vulkan") else listOf("auto", "mediacodec", "vulkan", "software")

fun effectiveMpvDecoder(decoder: String, hardwareDecoder: Boolean): String =
    if (decoder == "software" && hardwareDecoder) "auto" else decoder

internal fun fallbackMpvAcceleration(current: MpvAccelerationPlan, reason: String): MpvAccelerationPlan =
    // OpenGL accepts both hardware-copy and software frames; an embedded MediaCodec Surface cannot.
    if (current.residentDynamicHdr || current.preserveDynamicMetadata)
        MpvAccelerationPlan("gpu", "software", reason, preserveDynamicMetadata = true)
    else MpvAccelerationPlan("gpu", if (current.decoder == "software") "software" else "mediacodec", reason)

/** Device + bundled backend capability intersection. FFmpeg validates the exact stream profile
 * and Vulkan video formats/session limits before accepting hwdec=vulkan, then tries MediaCodec.
 * Auto preserves direct presentation unless GPU processing was requested. */
fun planMpvAcceleration(
    output: String,
    decoder: String,
    capabilities: VideoAccelerationCapabilities,
    gpuProcessing: Boolean = false,
    forceDefault: Boolean = false,
    nativeHdrPreferred: Boolean = false,
    /** [mpvHdrGpuDecision] chose gpu-next/Vulkan passthrough for HDR10 on an HDR10 display. */
    hdrPassthrough: Boolean = false,
    /** HDR that cannot be presented natively needs a shader-capable output, even with neutral filters. */
    toneMappingRequired: Boolean = false,
    /** vo=gpu may try zero-copy MediaCodec ([MpvAccelerationPlan.zeroCopy]); false after a failure. */
    zeroCopy: Boolean = false,
): MpvAccelerationPlan = planMpvAccelerationPath(output, decoder, capabilities, gpuProcessing, forceDefault,
    nativeHdrPreferred, hdrPassthrough, toneMappingRequired).let { plan ->
    // Tone mapping needs exact source colour metadata on the frames; the AImageReader OES path
    // lets the driver convert YUV and does not carry them reliably, so HDR→SDR stays on copy-back.
    if (zeroCopy && !hdrPassthrough && !toneMappingRequired && plan.output == "gpu" && plan.decoder == "mediacodec" &&
        plan.fallback == null) plan.copy(zeroCopy = true) else plan
}

/**
 * mpv end-file errors that point at the zero-copy video path: VO init failed (-15,
 * MPV_ERROR_VO_INIT_FAILED), or nothing was played (-16, MPV_ERROR_NOTHING_TO_PLAY) from a file
 * that opened with a video track (decoder/hwdec init or no frame). Loading failures (-13),
 * unknown formats (-17), audio (-14) and generic stream errors (-20) are not caused by zero-copy.
 */
internal fun mpvZeroCopyFailureError(error: Int, loadedWithVideo: Boolean): Boolean = when (error) {
    MPV_ERROR_VO_INIT_FAILED -> true
    MPV_ERROR_NOTHING_TO_PLAY -> loadedWithVideo
    else -> false
}

internal const val MPV_ERROR_VO_INIT_FAILED = -15
internal const val MPV_ERROR_NOTHING_TO_PLAY = -16

private fun planMpvAccelerationPath(
    output: String,
    decoder: String,
    capabilities: VideoAccelerationCapabilities,
    gpuProcessing: Boolean,
    forceDefault: Boolean,
    nativeHdrPreferred: Boolean,
    hdrPassthrough: Boolean,
    toneMappingRequired: Boolean,
): MpvAccelerationPlan {
    // EGL PQ passthrough ([MpvHdrGpuDecision.openGl]): vo=gpu with copy-back frames (P010 stays 10-bit).
    if (hdrPassthrough && output == "gpu") return MpvAccelerationPlan("gpu", if (decoder == "software") "software" else "mediacodec")
    if (hdrPassthrough && capabilities.mpvVulkanOutput) return MpvAccelerationPlan("vulkan", when {
        decoder == "software" -> "software"
        decoder in setOf("auto", "vulkan") && capabilities.mpvVulkanDecode -> "vulkan"
        else -> "mediacodec"
    })
    // A GPU copy is not a verified Android HDR surface. Preserve the codec's native
    // HDR dataspace instead of sending PQ/BT.2020 pixels through an SDR vout.
    if (nativeHdrPreferred) return MpvAccelerationPlan("direct", "mediacodec",
        if (gpuProcessing || output !in setOf("auto", "direct") || decoder !in setOf("auto", "mediacodec")) "hdr_native_surface" else null)
    if (forceDefault) return fallbackMpvAcceleration(MpvAccelerationPlan(output, decoder), "runtime")
    var reason: String? = null
    var selectedOutput = when (output) {
        "vulkan" -> if (capabilities.mpvVulkanOutput) "vulkan" else "direct".also { reason = "output_unavailable" }
        "gpu" -> "gpu"
        "auto" -> if (gpuProcessing) { if (capabilities.mpvVulkanOutput) "vulkan" else "gpu" } else "direct"
        else -> "direct"
    }
    if (toneMappingRequired && selectedOutput == "direct") {
        selectedOutput = if (capabilities.mpvVulkanOutput) "vulkan" else "gpu"
        reason = "hdr_to_sdr"
    }
    // Auto and explicit MediaCodec always prefer hardware. Software is only used when chosen.
    var selectedDecoder = when (decoder) {
        "software" -> "software"
        "vulkan" -> if (capabilities.mpvVulkanDecode && selectedOutput in setOf("vulkan", "direct") && output != "direct") {
            selectedOutput = "vulkan"; "vulkan"
        } else "mediacodec".also { reason = "decode_unavailable" }
        "auto" -> if (selectedOutput == "vulkan" && capabilities.mpvVulkanDecode) "vulkan" else "mediacodec"
        else -> "mediacodec"
    }
    if (selectedDecoder == "software" && selectedOutput == "direct") selectedOutput = "gpu"
    return MpvAccelerationPlan(selectedOutput, selectedDecoder, reason)
}

fun useVlcVulkan(output: String, capabilities: VideoAccelerationCapabilities, gpuProcessing: Boolean = false,
    nativeHdrPreferred: Boolean = false): Boolean =
    !nativeHdrPreferred && capabilities.vlcVulkanOutput && (output == "vulkan" || output == "auto" && gpuProcessing)

/** Direct/opaque Android presentation bypasses VLC's GPU colorspace conversion. */
internal fun vlcHdrToSdrOutputOptions(vulkan: Boolean, toneMappingRequired: Boolean): List<String> =
    if (toneMappingRequired && !vulkan) listOf("--vout=gles2,none", "--no-mediacodec-dr")
    else emptyList()

/**
 * A failed opaque MediaCodec path can be specific to the source format, resolution or the
 * current driver state. Do not poison every other title for the lifetime of the app version.
 * The legacy device-wide lock remains an explicit fallback for callers without source identity.
 * Cache only process-local media/format keys, expire transient failures, and bound memory.
 */
internal class MpvZeroCopyFailureCache(
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val ttlMs: Long = 30 * 60 * 1000L,
    private val capacity: Int = 64,
) {
    private val failed = LinkedHashMap<String, Long>(16, 0.75f, true)
    private fun prune(now: Long) {
        failed.entries.removeAll { now - it.value !in 0 until ttlMs }
    }
    @Synchronized fun contains(scope: String?): Boolean {
        prune(nowMs())
        return scope != null && failed[scope] != null
    }
    @Synchronized fun record(scope: String) {
        val now = nowMs()
        prune(now)
        failed[scope] = now
        while (failed.size > capacity) failed.remove(failed.keys.first())
    }
    @Synchronized fun any(): Boolean {
        prune(nowMs())
        return failed.isNotEmpty()
    }
    @Synchronized fun clear() { failed.clear() }
}

internal val mpvZeroCopyFailures = MpvZeroCopyFailureCache()

/**
 * Failure scope for the opaque MediaCodec path: one media item and variant (YouTube included).
 * A source-wide YouTube scope sent every following video to copy-back for the cache lifetime
 * after a single failure, which made playback visibly less smooth. A video whose zero-copy
 * start fails still reopens on copy-back within its own scope.
 */
internal fun mpvZeroCopyScope(metadata: com.ambient.tv.ui.player.PlaybackMetadata?, resolutionKey: String?): String? =
    metadata?.let {
        listOf(it.source, it.mediaId, it.route.substringBefore('?'), it.liveTvSourceId.orEmpty(),
            resolutionKey.orEmpty(), it.handheldHdrStandard?.name.orEmpty()).joinToString("|")
    }

/** The experimental MediaCodec path has no RPU output. When the display
 * requires Dolby Vision GPU conversion, select the existing FFmpeg decoder
 * which attaches RPU metadata to each decoded picture. Native HDR remains
 * untouched. This is intentionally a correctness fallback, not zero-copy. */
internal fun vlcDoviRpuDecoderRequired(
    experiment: Boolean,
    dolbyVision: Boolean,
    nativeHdrPreferred: Boolean,
    audioOnly: Boolean,
    hardwareRoute: Boolean = false,
): Boolean = experiment && dolbyVision && !nativeHdrPreferred && !audioOnly && !hardwareRoute

/** Explicit default-off Vulkan HDR output. Android capability, not source metadata. */
internal data class VlcHdrPlusTarget(val mode: Int, val minNits: Float, val maxNits: Float)

internal fun vlcHdrPlusTarget(
    enabled: Boolean, explicitVulkan: Boolean, hdr10PlusSource: Boolean, api: Int,
    pqSupported: Boolean, hlgSupported: Boolean, minNits: Float, maxNits: Float,
): VlcHdrPlusTarget? {
    if (!enabled || !explicitVulkan || !hdr10PlusSource || api < 34 ||
        !minNits.isFinite() || !maxNits.isFinite() || maxNits !in 100f..10000f ||
        minNits < 0f || minNits >= maxNits) return null
    if (pqSupported) return VlcHdrPlusTarget(1, minNits, maxNits)
    if (!hlgSupported) return null
    val gamma = maxOf(1.0, 1.2 + 0.42 * Math.log10(maxNits / 1000.0))
    val beta = Math.sqrt(3.0 * Math.pow((minNits / maxNits).toDouble(), 1.0 / gamma))
    return if (beta < 1.0) VlcHdrPlusTarget(2, minNits, maxNits) else null
}

/** Prefer a matching HLG display transfer for HLG, otherwise PQ when
 * available. Dolby Vision is reconstructed to HDR10/HLG, never advertised
 * as a proprietary Dolby Vision output. No characterized target => native. */
internal fun vlcHdrGpuTarget(
    built: Boolean, experiment: Boolean, hdrGpu: Boolean, output: String,
    source: HdrStandard?, api: Int, pqSupported: Boolean, hlgSupported: Boolean,
    minNits: Float, maxNits: Float,
): VlcHdrPlusTarget? = vlcHdrPlusTarget(
    built && experiment && hdrGpu, output in setOf("auto", "vulkan"), source != null, api,
    pqSupported && !(source == HdrStandard.HLG && hlgSupported), hlgSupported, minNits, maxNits,
)

/** Validate a previously negotiated target on the actual attached display.
 * No display is not a confirmed mismatch (surface replacement can be pending). */
internal fun vlcHdrPlusTargetChanged(expected: VlcHdrPlusTarget?, displayId: Int?,
    defaultDisplayId: Int, actual: VlcHdrPlusTarget?): Boolean =
    expected != null && displayId != null &&
        (displayId != defaultDisplayId || actual != expected)

/** Reevaluate the original source/base-layer native route after an HDR GPU failure. */
internal fun vlcHdrPlusFallbackNativeHdr(previous: Boolean, attachedStandards: Set<HdrStandard>?,
    source: HdrStandard? = HdrStandard.HDR10_PLUS, baseLayer: HdrStandard? = null): Boolean =
    attachedStandards?.let { nativeHdrSurfacePreferred(source, it, baseLayer) } ?: previous

/** Auto may choose the extended Vulkan route for opted-in SDR SVP.
 * Actual decoder colorimetry and surface capability are checked natively. */
internal fun vlcCombinedSdrResidentEligible(bridge: Boolean, preserveHdr: Boolean,
    options: VlcImageOptions): Boolean = bridge && !preserveHdr && !options.softwareProcessing &&
    options.svpMode != "off" && svpResidentRequested(options.svp)

/** Opaque SDR or explicitly supported HDR GPU processing, with no CPU filters. */
internal fun vlcAhbExperimentEligible(
    experiment: Boolean,
    vulkan: Boolean,
    preserveHdr: Boolean,
    softwareProcessing: Boolean,
    svpMode: String,
    deinterlaceMode: String,
    copyBackRetried: Boolean,
    supportedHdrGpu: Boolean = false,
): Boolean = experiment && vulkan && (!preserveHdr || supportedHdrGpu) && !softwareProcessing &&
    svpMode == "off" && deinterlaceMode == "off" && !copyBackRetried

/** The legacy MPV GPU renderer drops Dolby Vision reshaping. Software DV must
 * retain gpu-next/libplacebo on both graphics APIs; normal SDR and HDR10
 * routes keep their existing renderer. No fallback to a legacy DV picture. */
internal fun mpvColorAwareVo(plan: MpvAccelerationPlan, softwareDolbyVision: Boolean): String =
    if (softwareDolbyVision && plan.gpu) "gpu-next" else plan.vo

/** Observed decoder/filtered frame evidence, not an end-to-end zero-copy claim. */
internal fun mpvObservedFrameTransport(decoder: String?, format: String?, hwFormat: String?,
    outputFormat: String?, interop: String?, cpuFilters: Boolean): String? {
    if (decoder == null) return null
    if (decoder.endsWith("-copy")) return "copy"
    if (cpuFilters || format == null || outputFormat == null) return null
    val vulkanFrames = format == "vulkan" && outputFormat == "vulkan" && !hwFormat.isNullOrBlank()
    if (decoder == "vulkan" && vulkanFrames) return "vulkan"
    if (decoder == "mediacodec" && vulkanFrames && interop?.contains("mediacodec-") == true)
        return if (hwFormat in setOf("nv12", "p010", "p010le")) "ahb-planes" else "ahb-rgb"
    return null
}

/** Renderer input of one RGB plane (AHB import without raw planes, SVP resident output). */
internal fun mpvRgbHardwareFormat(hwFormat: String?): Boolean =
    hwFormat?.trim()?.lowercase()?.let { it.startsWith("rgb") || it.startsWith("bgr") } == true

/** Number of shader passes from the RGB twins in mpv's `vo-passes` (see MpvRgbShaderAdapter.kt). */
internal fun mpvRgbTwinPassCount(voPasses: String?): Int =
    voPasses?.let { Regex(Regex.escape(MPV_RGB_DESC_SUFFIX)).findAll(it).count() } ?: 0

private val MPV_VO_PASS = Regex("\"desc\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"[^{}]*?\"avg\"\\s*:\\s*(\\d+)")

/** Average GPU passes of a freshly rendered frame from mpv's "vo-passes": (description, ns). */
private fun mpvVoFreshPasses(voPasses: String?): List<Pair<String, Long>> {
    val fresh = voPasses?.substringAfter("\"fresh\"", "")?.substringBefore("\"redraw\"")?.takeIf { it.isNotBlank() }
        ?: return emptyList()
    return MPV_VO_PASS.findAll(fresh).map { it.groupValues[1] to it.groupValues[2].toLong() }.toList()
}

/** GPU time mpv's renderer spends on one fresh frame, in milliseconds; null without passes. */
internal fun mpvVoFreshFrameMs(voPasses: String?): Double? =
    mpvVoFreshPasses(voPasses).takeIf { it.isNotEmpty() }?.sumOf { it.second }?.let { it / 1e6 }

/**
 * Summary of mpv's `vo-passes` (JSON node) for fresh frames: total average GPU time per
 * frame and the most expensive passes. Diagnostics only; null when absent or unparsable.
 */
internal fun mpvVoPassSummary(voPasses: String?, top: Int = 4): String? {
    val passes = mpvVoFreshPasses(voPasses)
    if (passes.isEmpty()) return null
    val ms = { ns: Long -> "%.2f".format(java.util.Locale.ROOT, ns / 1e6) }
    return "total=${ms(passes.sumOf { it.second })}ms passes=${passes.size} top=" +
        passes.sortedByDescending { it.second }.take(top).joinToString(";") { (desc, ns) -> "${desc.take(40)}:${ms(ns)}" }
}

/** Video formats MPV hands to MediaCodec ("hwdec-codecs"); FFmpeg has no MediaCodec decoder for others. */
internal val MPV_MEDIACODEC_FORMATS = listOf("h264", "hevc", "mpeg4", "mpeg2video", "vp8", "vp9", "av1")

/**
 * Consecutive frames a hardware decoder may fail before mpv tries its next decoding method
 * (zero-copy → copy-back → CPU). mpv's default of 3 let a few damaged packets at a stream start
 * end on the CPU for the rest of the file.
 */
internal const val MPV_HWDEC_SOFTWARE_FALLBACK_FRAMES = "12"

/** MediaCodec MIME type of an mpv video format ([MPV_MEDIACODEC_FORMATS]). */
internal fun mpvFormatMime(format: String?): String? = when (format?.trim()?.lowercase()) {
    "h264" -> "video/avc"
    "hevc" -> "video/hevc"
    "mpeg4" -> "video/mp4v-es"
    "mpeg2video" -> "video/mpeg2"
    "vp8" -> "video/x-vnd.on2.vp8"
    "vp9" -> "video/x-vnd.on2.vp9"
    "av1" -> "video/av01"
    else -> null
}

internal enum class MpvHardwareRouteAction { NONE, REOPEN_HARDWARE, COPY_BACK }

/**
 * The CPU decoder is the last resort: a planned hardware route that ended on hwdec=no for a
 * format this device has a MediaCodec hardware decoder for ([hardwareDecoderFor], by MIME type)
 * is reopened once on hardware; only a second failure keeps the CPU.
 * A format whose zero-copy route froze the player before ([hangFormats]) moves to copy-back
 * (still MediaCodec) as soon as it runs zero-copy on vo=gpu. Explicit CPU choices (setting,
 * Dolby Vision without a hardware decoder, SHIELD broadcasts) plan "software" and stay untouched.
 */
internal fun mpvHardwareRouteAction(
    plannedDecoder: String,
    gpuOutput: Boolean,
    vo: String,
    hwdecCurrent: String?,
    videoFormat: String?,
    hangFormats: Set<String>,
    cpuFallbackRetried: Boolean,
    zeroCopyRetried: Boolean,
    dynamicHdrRoute: Boolean = false,
    /** Software decoding is intended for this format (SVP codec vectors): no hardware reopen. */
    softwareIntended: Boolean = false,
    hardwareDecoderFor: (String) -> Boolean = { true },
): MpvHardwareRouteAction {
    val current = hwdecCurrent?.trim().orEmpty()
    val format = videoFormat?.trim()?.lowercase().orEmpty()
    if (!gpuOutput || current.isEmpty() || format.isEmpty()) return MpvHardwareRouteAction.NONE
    // Dynamic HDR routes have their own decoder watchdog (checkZeroCopy) and fallback order.
    if (current == "no" && plannedDecoder != "software" && !cpuFallbackRetried && !dynamicHdrRoute && !softwareIntended &&
        mpvFormatMime(format)?.let(hardwareDecoderFor) == true)
        return MpvHardwareRouteAction.REOPEN_HARDWARE
    if (vo == "gpu" && current == "mediacodec" && format in hangFormats && !zeroCopyRetried)
        return MpvHardwareRouteAction.COPY_BACK
    return MpvHardwareRouteAction.NONE
}

/** The video format whose zero-copy route is running now, for the hang guard; null otherwise. */
internal fun mpvZeroCopyHangKey(vo: String, hwdecCurrent: String?, videoFormat: String?): String? =
    videoFormat?.trim()?.lowercase()?.takeIf { it.isNotEmpty() && vo == "gpu" && hwdecCurrent?.trim() == "mediacodec" }

/** Adds [format] to the frozen zero-copy formats; false if it was already there. */
internal fun recordMpvZeroCopyHang(preferences: com.ambient.tv.data.local.AppPreferences, format: String): Boolean {
    val current = preferences.mpvZeroCopyHangFormats
    if (format in current) return false
    preferences.mpvZeroCopyHangFormats = current + format
    return true
}
