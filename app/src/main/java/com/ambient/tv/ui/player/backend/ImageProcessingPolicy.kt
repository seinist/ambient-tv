package com.ambient.tv.ui.player.backend

import com.ambient.tv.data.local.Media3ImageOptions
import com.ambient.tv.data.local.MpvImageOptions
import com.ambient.tv.data.local.withFrameTransport
import com.ambient.tv.data.local.VlcImageOptions
import com.ambient.tv.data.local.VideoImageCatalog
import com.ambient.tv.ui.player.HdrStandard

/** A second option change during rebuffering must retain the first restart's target. */
internal fun vlcRestartPosition(pending: Long?, current: Long, preserve: Boolean): Long =
    if (preserve) (pending ?: current).coerceAtLeast(0L) else 0L

internal fun isMpvSdrTransfer(transfer: String?): Boolean = transfer?.lowercase() in setOf(
    "bt.1886", "srgb", "gamma1.8", "gamma2.0", "gamma2.2", "gamma2.4", "gamma2.6", "gamma2.8", "linear",
)

/** Confirmed HDR transfers. Unknown and SDR stay false so picture controls are not hidden early. */
internal fun isMpvHdrTransfer(transfer: String?): Boolean {
    val value = transfer?.trim()?.lowercase() ?: return false
    return value in setOf("pq", "smpte2084", "st2084", "hlg", "arib-std-b67")
}

internal fun hdrStandardFromMpvTransfer(transfer: String?): HdrStandard? = when (transfer?.trim()?.lowercase()) {
    "pq", "smpte2084", "st2084" -> HdrStandard.HDR10
    "hlg", "arib-std-b67" -> HdrStandard.HLG
    else -> null
}

/**
 * LibVLC's swscale mode is skipped when Android surface output scales the picture.
 * Software processing actually runs the scaler, including on that surface.
 * Vulkan is not the surface bypass.
 */
internal fun vlcSurfaceBypassesSwscale(outputMode: String, softwareProcessing: Boolean): Boolean =
    !softwareProcessing && outputMode != "vulkan"

internal fun vlcSurfaceBypassesSwscale(androidSurface: Boolean, softwareProcessing: Boolean): Boolean =
    androidSurface && !softwareProcessing

/** swscale-mode configures a conversion filter, never the independent libplacebo scaler. */
internal fun vlcScalerRouteLabel(vulkanOutput: Boolean, androidSurface: Boolean, softwareProcessing: Boolean,
    scaler: String): String {
    if (vlcSurfaceBypassesSwscale(androidSurface, softwareProcessing)) return "Android Surface (hardware)"
    if (vulkanOutput) return "libplacebo · default (kernel unverified)"
    val label = VideoImageCatalog.vlcScalers[scaler] ?: VideoImageCatalog.vlcScalers.getValue("bilinear")
    return "swscale · $label (configured)"
}

/**
 * Fitted scale of the video on the output (the limiting axis). Unknown geometry is
 * infinite so the current selection stays loaded until real sizes arrive.
 */
internal fun mpvFittedScale(sourceWidth: Double, sourceHeight: Double, outputWidth: Int, outputHeight: Int): Double {
    if (sourceWidth <= 0.0 || sourceHeight <= 0.0 || outputWidth <= 0 || outputHeight <= 0) {
        return Double.POSITIVE_INFINITY
    }
    return minOf(outputWidth / sourceWidth, outputHeight / sourceHeight)
}

/** Below this, enlargement is treated as 1:1. Matches the previous luma gate. */
internal const val MPV_ANY_UPSCALE_SCALE = 1.01

/**
 * Whether the fitted video is enlarged on the output surface. Unknown geometry keeps the
 * selection. This is the gate for enlargement-only helpers such as SSimSuperRes.
 * Luma upscalers use [mpvLumaUpscalerMinScale]: their //!WHEN can sit well above 1.01,
 * and a loaded-but-skipped hook still forces MediaCodec copy-back.
 */
internal fun mpvUpscaling(sourceWidth: Double, sourceHeight: Double, outputWidth: Int, outputHeight: Int): Boolean =
    mpvFittedScale(sourceWidth, sourceHeight, outputWidth, outputHeight) > MPV_ANY_UPSCALE_SCALE

/**
 * Lowest fitted scale at which this luma upscaler's bundled //!WHEN can pass.
 * NNEDI and RAVU Lite test `HOOKED/OUTPUT < 0.707106` (about √2, 1.41×) and only
 * on the axes they name. Anime4K requires both axes above 1.2. ArtCNN, FSRCNN and
 * CuNNy require both axes above 1.3. FSR, NIS and RAVU Zoom run on any enlargement.
 */
internal fun mpvLumaUpscalerMinScale(scaler: String): Double = when {
    scaler.startsWith("nnedi") || scaler.startsWith("ravu_lite") -> 1.0 / 0.707106
    scaler.startsWith("anime4k") -> 1.2
    scaler.startsWith("artcnn") || scaler.startsWith("fsrcnn") || scaler.startsWith("cunny") -> 1.3
    else -> MPV_ANY_UPSCALE_SCALE
}

internal fun mpvLumaUpscalerWouldRun(scaler: String, fittedScale: Double): Boolean =
    fittedScale > mpvLumaUpscalerMinScale(scaler)


/**
 * More than 10% dropped frames during a steady playback window means rendering cannot keep up.
 * SVP can also be too heavy before that ratio is reached: a plex-svp bypass_reason other than
 * the disabled gate (2), or analysis+synthesis above ambientsvp's per-second budget.
 * Extra arguments default so the existing VLC lost-picture call stays unchanged.
 */
internal fun mpvRenderOverloaded(
    droppedFrames: Long,
    fps: Double,
    seconds: Double,
    svpBypassReason: Int = 0,
    svpNativeCostUs: Long = 0L,
): Boolean {
    val drops = fps > 0.0 && seconds > 0.0 && droppedFrames > fps * seconds * 0.1
    return drops || mpvSvpNativeOverloaded(svpBypassReason, svpNativeCostUs, seconds)
}

/** Offer a session-only reduction for an actually running sharpening shader. */
internal fun mpvSharpeningAfterOverload(sharpening: String, loadedShaders: List<String>): String? = when {
    // Built-in Light/Medium running as CAS on gpu-next.
    sharpening in setOf("light", "medium") && "cas_$sharpening" in loadedShaders -> "off"
    // Built-in Strong running as full CAS on gpu-next.
    sharpening == "strong" && "cas" in loadedShaders -> "off"
    // Adaptive Sharpen replaced by CAS (PQ output): the next step is off.
    sharpening == "adaptive" && "adaptive" !in loadedShaders && "cas" in loadedShaders -> "off"
    sharpening !in loadedShaders -> null
    sharpening == "adaptive" -> "cas"
    sharpening == "cas" -> "off"
    else -> null
}

internal enum class MpvOverloadStep { SVP, SHARPENING, OPTIONS, HDR, NONE }

/**
 * What "reduce" lowers after an MPV overload. SVP Quality first steps down to the preset that held;
 * otherwise sharpening and the heavy picture options go before SVP itself, so a user who chose
 * motion smoothing keeps it while cheaper extras can absorb the overload.
 */
internal fun mpvOverloadStep(
    svpActive: Boolean, svpQuality: Boolean, sharpeningReducible: Boolean,
    optionsReducible: Boolean, hdrPassthrough: Boolean,
): MpvOverloadStep = when {
    svpActive && svpQuality -> MpvOverloadStep.SVP
    sharpeningReducible -> MpvOverloadStep.SHARPENING
    optionsReducible -> MpvOverloadStep.OPTIONS
    svpActive -> MpvOverloadStep.SVP
    hdrPassthrough -> MpvOverloadStep.HDR
    else -> MpvOverloadStep.NONE
}

/**
 * One lighter step of the MPV picture options after an overload, after sharpening (SVP comes later).
 * Super resolution, then the lavfi denoise/deblock filters, grain and a strong deband.
 * Null when nothing heavy is left; scalers have their own backoff.
 *
 * [lowEndGpu]: the stock deband is the last step. On a weak GPU it is the largest single pass
 * (Mali-G57: about 8 ms of a 1080p frame, 28 ms for a 4K source), so a "reduce" that keeps it
 * often cannot end the overload. Capable GPUs keep it, as before.
 */
internal fun mpvImageOptionsAfterOverload(options: MpvImageOptions, lowEndGpu: Boolean = false): MpvImageOptions? {
    val safe = options.normalized()
    return when {
        safe.superResolution -> safe.copy(superResolution = false)
        safe.denoise != "off" -> safe.copy(denoise = "off")
        safe.deblock != "off" -> safe.copy(deblock = "off")
        safe.filmGrain != "off" -> safe.copy(filmGrain = "off")
        safe.deband == "strong" -> safe.copy(deband = MpvImageOptions().deband)
        lowEndGpu && safe.deband != "off" -> safe.copy(deband = "off")
        else -> null
    }
}

/** Media3 counts dropped and rendered output buffers; same 10% threshold as MPV and VLC. */
internal fun media3RenderOverloaded(dropped: Long, rendered: Long): Boolean =
    dropped > 0 && dropped > (dropped + rendered) * 0.1

/** One lighter step of the Media3 effect chain after an overload; null when only light stages are left. */
internal fun media3ImageOptionsAfterOverload(options: Media3ImageOptions): Media3ImageOptions? {
    val safe = options.normalized()
    return when {
        // Like MPV, remove the optional SSim reconstruction before less expensive filters.
        safe.superResolution -> safe.copy(superResolution = false)
        safe.sharpening == "adaptive" -> safe.copy(sharpening = "cas")
        safe.sharpening != "off" -> safe.copy(sharpening = "off")
        safe.denoise != "off" -> safe.copy(denoise = "off")
        safe.deblock != "off" -> safe.copy(deblock = "off")
        safe.filmGrain != "off" -> safe.copy(filmGrain = "off")
        safe.deband != "off" -> safe.copy(deband = "off")
        safe.downscaler != "display" -> safe.copy(downscaler = "display")
        safe.scaler !in setOf("bilinear", "bicubic") -> safe.copy(scaler = "bilinear")
        else -> null
    }
}

/**
 * One lighter step of LibVLC processing after an overload: SVP first, then the
 * software filters one by one, a costly swscale kernel, and finally software processing.
 */
internal fun vlcImageOptionsAfterOverload(options: VlcImageOptions): VlcImageOptions? {
    val safe = options.normalized()
    return when {
        safe.svpMode != "off" -> safe.copy(svpMode = "off")
        !safe.softwareProcessing -> null
        safe.denoise != "off" -> safe.copy(denoise = "off")
        safe.deband != "off" -> safe.copy(deband = "off")
        safe.scaler !in setOf("fast_bilinear", "bilinear") -> safe.copy(scaler = "bilinear")
        else -> safe.copy(softwareProcessing = false)
    }
}

/** A CPU deinterlacer gives way to "auto" (MediaCodec's own) once the picture options are light. */
internal fun vlcDeinterlaceFilterAfterOverload(mode: String, filter: String): String? =
    "auto".takeIf { mode != "off" && filter !in setOf("auto", "discard", "mean", "blend") }

/** ambientsvp bypasses after a source-second costs more than 850ms of analysis+synthesis. */
internal const val MPV_SVP_SLOW_WINDOW_US = 850_000L

/**
 * Only the engine's compute bypass (1) is an overload. The runtime gate (2), engine errors (3)
 * and the adapter's passthrough reasons (format, timing, unavailable backend) are reported as
 * status, never as "too slow". Cost is ignored until a sample exists.
 */
internal fun mpvSvpNativeOverloaded(bypassReason: Int, nativeCostUs: Long, seconds: Double): Boolean {
    if (bypassReason == SvpNativeReason.BYPASS_OVERLOAD) return true
    return seconds > 0.0 && nativeCostUs > (seconds * MPV_SVP_SLOW_WINDOW_US.toDouble()).toLong()
}

/**
 * SVP, NNEDI deinterlace, and a loaded heavy luma upscaler decide after about
 * 1s of steady playback plus a 2s sample. Other processing keeps 3s + 6s.
 */
internal fun mpvRenderWarmupSeconds(fastSample: Boolean): Int = if (fastSample) 1 else 3

/**
 * Settling time before frame drops count once SVP starts: clocks ramp up, the GPU pipeline is
 * built and motion analysis fills its history. Drops in this window are start-up, not overload.
 * The immediate native bypass check is not affected.
 */
internal const val MPV_SVP_WARMUP_SECONDS = 4

/** After the automatic profile fallback, a native overload counts again only after this (ms). */
internal const val MPV_SVP_AUTO_LIGHT_GRACE_MS = 10_000L

/**
 * Longest playback time the render watchdog waits for plex-svp to report "settled" after a start
 * or seek. Until then start-up stutter is not counted; an engine that never settles (older
 * engine, permanent passthrough, real overload) is watched normally afterwards.
 */
internal const val MPV_SVP_SETTLE_MAX_SECONDS = 12

internal fun mpvRenderSampleSeconds(fastSample: Boolean, configuredSeconds: Int = 0): Double =
    if (configuredSeconds in 2..60) configuredSeconds.toDouble() else if (fastSample) 2.0 else 6.0

/**
 * Quality (preset 3) is not applied until a lighter preset has survived a short probe.
 * Light is the probe: it does not use quality's heavier analysis, so the heaviest mode
 * cannot run unbounded before the first check. A failed probe stays on light.
 */
internal const val MPV_SVP_PROBE_MODE = "light"

internal fun mpvSvpAppliedMode(requested: String, qualityCleared: Boolean): String =
    if (requested == "quality" && !qualityCleared) MPV_SVP_PROBE_MODE else requested

/**
 * Whether a passed quality probe still covers an edited option set. The probe runs
 * [MPV_SVP_PROBE_MODE] with [svpProbeOptions], which drops the detail values (artifacts, scene,
 * algorithm, block, overlap, pel, search). An edit of only those would repeat the identical
 * probe, so its verdict stays; everything the probe does depend on asks for a new one.
 */
internal fun mpvSvpQualityProbeStillValid(before: MpvImageOptions, after: MpvImageOptions): Boolean =
    before.svpMode == "quality" && after.svpMode == "quality" &&
        before.frameTransport == after.frameTransport &&
        svpProbeOptions(before.svp) == svpProbeOptions(after.svp)

/**
 * Quality did not hold. Live options switch to the lighter preset that is still
 * running. Saved settings take that same mode when they still say quality, or
 * when the user is saving image defaults. Otherwise the stored preset is left
 * alone so a session-only trial cannot overwrite a different saved choice.
 */
internal data class MpvSvpLevelUpdate(
    val live: MpvImageOptions,
    val stored: MpvImageOptions,
    val persisted: Boolean,
)

internal fun mpvSvpLevelAfterHeavyFailure(
    live: MpvImageOptions,
    stored: MpvImageOptions,
    survivedMode: String = MPV_SVP_PROBE_MODE,
    saveImageDefaults: Boolean = false,
): MpvSvpLevelUpdate? {
    val current = live.normalized()
    if (current.svpMode != "quality") return null
    if (survivedMode !in setOf("light", "balanced")) return null
    val nextLive = current.copy(svpMode = survivedMode, svp = svpProbeOptions(current.svp)).normalized()
    val saved = stored.normalized()
    val nextStored = if (saveImageDefaults) nextLive else saved
    return MpvSvpLevelUpdate(nextLive, nextStored, saveImageDefaults && nextStored != saved)
}

/** Neural / CNN luma scalers. Built-in mpv scalers, chroma, and sharpen shaders are not included. */
internal fun mpvHeavyLumaUpscaler(scaler: String): Boolean = scaler in VideoImageCatalog.mpvShaders

internal fun mpvHeavyScalerLoaded(scaler: String, loadedShaders: Collection<String>): Boolean =
    mpvHeavyLumaUpscaler(scaler) && scaler in loadedShaders

internal fun mpvNnediDeinterlacer(filter: String): Boolean = filter == "nnedi" || filter == "nnedi2x"

/** Short watchdog while NNEDI deinterlace or a loaded heavy luma upscaler is actually running. */
internal fun mpvFastRenderSample(
    deinterlaceEnabled: Boolean,
    deinterlaceFilter: String,
    heavyScalerLoaded: Boolean,
): Boolean = (deinterlaceEnabled && mpvNnediDeinterlacer(deinterlaceFilter)) || heavyScalerLoaded

internal const val MPV_DEINTERLACE_FALLBACK = "yadif"
internal const val MPV_UPSCALER_FALLBACK = "lanczos"

/**
 * Copy-back follows the work that still needs readable frames.
 * Removing a luma shader must not leave copy-back on by itself.
 * SVP's session latch is applied by the caller, not here.
 */
internal fun mpvCopyBackNeeded(
    shaderKeys: Collection<String>,
    cpuFilters: Boolean,
    deinterlaceEnabled: Boolean,
    rgbTwins: Boolean = false,
): Boolean = deinterlaceEnabled || cpuFilters ||
    shaderKeys.any { key -> MPV_IMAGE_SHADERS[key]?.let { mpvShaderNeedsReadableFrames(it, rgbTwins) } == true }

/**
 * A LUMA/CHROMA shader needs separate planes (copy-back) unless its RGB twin can run instead.
 * [rgbTwins]: one RGB plane reaches the renderer, i.e. OpenGL MediaCodec zero-copy (external
 * texture). Chroma-only shaders have no twin and keep asking for copy-back there.
 */
internal fun mpvShaderNeedsReadableFrames(shader: MpvShaderAsset, rgbTwins: Boolean): Boolean =
    shader.requiresCopyBack && !(rgbTwins && mpvRgbTwin(shader, null) != MpvRgbTwin.NONE)


/**
 * The first decoder must already support the chosen GPU/YUV shader. Changing the hwdec
 * preference after FILE_LOADED does not guarantee that MediaCodec recreates its active decoder.
 * For startup, assume the selected upscaler will enlarge the video until geometry is known.
 *
 * RGB-only MAIN/OUTPUT hooks (including GPU deblock) do not require copy-back.
 * FFmpeg denoise and SVP need CPU-accessible frames before their vf chain can be attached.
 */
internal fun mpvStartupRequiresCopyBack(effective: MpvImageOptions, rgbTwins: Boolean = false): Boolean =
    mpvStartupRequiresCpuFrames(effective) ||
        mpvImageShaderKeys(effective.normalized(), sdr = true).any { key ->
            MPV_IMAGE_SHADERS[key]?.let { mpvShaderNeedsReadableFrames(it, rgbTwins) } == true
        }

/** The CPU part of [mpvStartupRequiresCopyBack]: FFmpeg denoise and SVP's vf chain. */
internal fun mpvStartupRequiresCpuFrames(effective: MpvImageOptions): Boolean {
    val o = effective.normalized()
    return (o.denoise != "off" && o.frameTransport != "resident") || o.svpMode != "off"
}

/**
 * A GPU/YUV effect selected *during* playback cannot depend on mpv switching the running
 * MediaCodec decoder from opaque zero-copy to copy-back just by setting the hwdec property.
 * Reopen the same media once with an explicit copy-back plan; never mark this as a device
 * failure. Native Vulkan Video decoding and software routes are unaffected.
 */
internal fun mpvProcessingNeedsCopyBackReopen(
    plan: MpvAccelerationPlan,
    decoderInUse: String?,
    shaderKeys: Collection<String>,
    cpuFilters: Boolean,
    deinterlaceEnabled: Boolean,
): Boolean = (plan.output == "gpu" && plan.zeroCopy || plan.vulkan && plan.residentInterop) &&
    decoderInUse?.trim() == "mediacodec" &&
    // Resident Vulkan (raw planes or RGB plane with RGB twins) runs every shader without copy-back.
    if (plan.vulkan && plan.residentInterop) cpuFilters || deinterlaceEnabled
    // OpenGL zero-copy is one RGB plane as well: shaders with RGB twins run there unchanged.
    else mpvCopyBackNeeded(shaderKeys, cpuFilters, deinterlaceEnabled, rgbTwins = plan.zeroCopy)

/**
 * A registered shader list can survive in Java while mpv has recreated the GL/Vulkan output.
 * Live edits, changed transfer profiles and output-context reconfiguration all need a fresh
 * install. Stable playback with the same confirmed shader set must not recompile each frame.
 */
internal fun mpvImageShadersNeedReload(
    requested: List<String>,
    loaded: List<String>,
    outputRecreated: Boolean,
    transferProfileChanged: Boolean = false,
): Boolean = outputRecreated || requested != loaded || transferProfileChanged

/** Includes the *actual* SurfaceView buffer, not the Android TV desktop resolution. */
internal fun mpvUpscalerGeometrySignature(
    decodedDisplayWidth: Double,
    decodedDisplayHeight: Double,
    outputWidth: Int,
    outputHeight: Int,
): String {
    fun dimension(value: Double) = value.takeIf { it.isFinite() && it > 0.0 }?.toInt() ?: 0
    return "${dimension(decodedDisplayWidth)}x${dimension(decodedDisplayHeight)}->${outputWidth.coerceAtLeast(0)}x${outputHeight.coerceAtLeast(0)}"
}

internal data class MpvDeinterlaceBackoff(
    val mode: String,
    val filter: String,
    val storedMode: String,
    val storedFilter: String,
    val persisted: Boolean,
    val turnedOff: Boolean,
)

internal data class MpvUpscalerBackoff(
    val live: MpvImageOptions,
    val stored: MpvImageOptions,
    val persisted: Boolean,
)

internal sealed class MpvHeavyBackoff {
    data class Deinterlace(val update: MpvDeinterlaceBackoff) : MpvHeavyBackoff()
    data class Upscaler(val update: MpvUpscalerBackoff) : MpvHeavyBackoff()
}

/**
 * One step. NNEDI / NNEDI2x becomes Yadif. Yadif reached by that step becomes
 * off only when no heavy upscaler is still running. A heavy luma shader becomes
 * Lanczos. Unrelated image fields stay. A session-only trial does not replace
 * a different saved preset unless image defaults are being saved, and even then
 * only the scaler field is written.
 */
internal fun mpvHeavyProcessingBackoff(
    deinterlaceEnabled: Boolean,
    deinterlaceMode: String,
    deinterlaceFilter: String,
    storedDeinterlaceMode: String,
    storedDeinterlaceFilter: String,
    steppedFromNnedi: Boolean,
    allowDeinterlacePersist: Boolean,
    liveImage: MpvImageOptions,
    storedImage: MpvImageOptions,
    heavyScalerLoaded: Boolean,
    saveImageDefaults: Boolean,
): MpvHeavyBackoff? {
    if (deinterlaceEnabled && mpvNnediDeinterlacer(deinterlaceFilter)) {
        return MpvHeavyBackoff.Deinterlace(
            mpvDeinterlaceAfterOverload(
                liveMode = deinterlaceMode,
                liveFilter = deinterlaceFilter,
                storedMode = storedDeinterlaceMode,
                storedFilter = storedDeinterlaceFilter,
                step = MpvDeinterlaceStep.YADIF,
                allowPersist = allowDeinterlacePersist,
            ),
        )
    }
    if (heavyScalerLoaded) {
        val update = mpvUpscalerAfterHeavyFailure(liveImage, storedImage, saveImageDefaults) ?: return null
        return MpvHeavyBackoff.Upscaler(update)
    }
    if (deinterlaceEnabled && deinterlaceFilter == MPV_DEINTERLACE_FALLBACK && steppedFromNnedi) {
        return MpvHeavyBackoff.Deinterlace(
            mpvDeinterlaceAfterOverload(
                liveMode = deinterlaceMode,
                liveFilter = deinterlaceFilter,
                storedMode = storedDeinterlaceMode,
                storedFilter = storedDeinterlaceFilter,
                step = MpvDeinterlaceStep.OFF,
                allowPersist = allowDeinterlacePersist,
            ),
        )
    }
    return null
}

internal enum class MpvDeinterlaceStep { YADIF, OFF }

internal fun mpvDeinterlaceAfterOverload(
    liveMode: String,
    liveFilter: String,
    storedMode: String,
    storedFilter: String,
    step: MpvDeinterlaceStep,
    allowPersist: Boolean,
): MpvDeinterlaceBackoff {
    val nextMode = if (step == MpvDeinterlaceStep.OFF) "off" else liveMode
    val nextFilter = MPV_DEINTERLACE_FALLBACK
    val same = allowPersist && storedMode == liveMode && storedFilter == liveFilter
    val nextStoredMode = if (same) nextMode else storedMode
    val nextStoredFilter = if (same) nextFilter else storedFilter
    return MpvDeinterlaceBackoff(
        mode = nextMode,
        filter = nextFilter,
        storedMode = nextStoredMode,
        storedFilter = nextStoredFilter,
        persisted = same && (nextStoredMode != storedMode || nextStoredFilter != storedFilter),
        turnedOff = step == MpvDeinterlaceStep.OFF,
    )
}

internal fun mpvUpscalerAfterHeavyFailure(
    live: MpvImageOptions,
    stored: MpvImageOptions,
    saveImageDefaults: Boolean = false,
): MpvUpscalerBackoff? {
    val current = live.normalized()
    if (!mpvHeavyLumaUpscaler(current.scaler) && !current.scaler.startsWith("ewa_")) return null
    val nextLive = current.copy(scaler = MPV_UPSCALER_FALLBACK).normalized()
    val saved = stored.normalized()
    val persist = saveImageDefaults
    val nextStored = if (persist) saved.copy(scaler = MPV_UPSCALER_FALLBACK).normalized() else saved
    return MpvUpscalerBackoff(nextLive, nextStored, persist && nextStored != saved)
}

/** LibVLC reports output drops as lost pictures; keep MPV's 10% safety threshold. */
internal fun vlcRenderOverloaded(lostPictures: Long, fps: Double, seconds: Double): Boolean =
    mpvRenderOverloaded(lostPictures, fps, seconds)

/** Processing which requires a fresh LibVLC lost-picture sample after a restart. */
internal fun vlcRenderCheckSignature(
    options: VlcImageOptions,
    deinterlaceMode: String,
    deinterlaceFilter: String,
): String? = buildList {
    val safe = options.normalized()
    if (safe.softwareProcessing) {
        add("software:${safe.scaler}:${safe.denoise}:${safe.deband}:${safe.brightness}:${safe.contrast}:${safe.saturation}:${safe.gamma}")
    }
    if (safe.svpMode != "off") add("svp:${safe.svpMode}")
    if (deinterlaceMode != "off") add("deinterlace:$deinterlaceMode:$deinterlaceFilter")
}.takeIf { it.isNotEmpty() }?.joinToString("|")

/**
 * Describes the processing which is actually active in the MPV render path.
 *
 * The controller uses this to restart its dropped-frame sample after a live
 * change. Include filter values, rather than only their labels: changing a
 * denoise preset or an SVP preset must receive a fresh measurement too.
 *
 * [lowEndGpu]: the stock deband, scalers and sigmoid count as processing too. They are real GPU
 * work there; unwatched, a Mali-G57 dropped 42% of a 4K source's frames for minutes without
 * the overload dialog. On capable GPUs an unmodified session stays unwatched, as before.
 */
internal fun mpvRenderCheckSignature(
    shaderKeys: List<String>,
    cpuFilters: Map<String, String>,
    deinterlaceEnabled: Boolean,
    automaticDeinterlace: Boolean,
    explicitDeinterlaceFilter: String?,
    options: MpvImageOptions,
    /** HDR passthrough on gpu-next: watched even without filters, the direct surface is the fallback. */
    hdrPassthrough: Boolean = false,
    lowEndGpu: Boolean = false,
): String? = buildList {
    if (hdrPassthrough) add("hdr-gpu")
    shaderKeys.forEach { add("shader:$it") }
    cpuFilters.toSortedMap().forEach { (label, filter) -> add("filter:$label=$filter") }
    if (deinterlaceEnabled) add(
        "deinterlace:${explicitDeinterlaceFilter ?: if (automaticDeinterlace) "auto" else "builtin"}",
    )

    // These are MPV properties rather than entries in the vf/glsl lists, but
    // they can still add GPU work. Defaults retain the previous behaviour of
    // avoiding a watchdog for an otherwise unmodified Direct Play session.
    val safe = options.normalized()
    val defaults = MpvImageOptions()
    if (safe.deband != defaults.deband || lowEndGpu && safe.deband != "off") add("deband:${safe.deband}")
    if (safe.filmGrain != defaults.filmGrain) add("grain:${safe.filmGrain}")
    if (safe.scaler != defaults.scaler || lowEndGpu && safe.scaler != "bilinear") add("scale:${safe.scaler}")
    if (safe.chromaScaler != defaults.chromaScaler || lowEndGpu && safe.chromaScaler != "bilinear") add("cscale:${safe.chromaScaler}")
    if (safe.downscaler != defaults.downscaler || lowEndGpu && safe.downscaler != "bilinear") add("dscale:${safe.downscaler}")
    if (safe.sigmoid != defaults.sigmoid || lowEndGpu && safe.sigmoid) add("sigmoid:${safe.sigmoid}")
    if (safe.antiring != defaults.antiring) add("antiring:${safe.antiring}")
    if (safe.toneMapping != defaults.toneMapping) add("tone-map:${safe.toneMapping}")
    if (safe.ditherDepth != defaults.ditherDepth) add("dither:${safe.ditherDepth}")
    if (safe.colorMatrix != defaults.colorMatrix) add("matrix:${safe.colorMatrix}")
}.takeIf { it.isNotEmpty() }?.joinToString("|")

/**
 * @param fittedScale limiting-axis scale from [mpvFittedScale]. Null keeps the
 * historical boolean: [upscaling] true loads every selected luma hook.
 * @param svpActive plex-svp is in the vf chain. GLSL hooks run in the renderer,
 * after vf, so they cannot see source frames ahead of interpolation. Loading
 * one anyway would run NNEDI/RAVU/Anime4K on every interpolated frame. mpv has
 * no way to move glsl-shaders in front of vf; the luma upscaler and SSimSuperRes
 * stay unloaded and the built-in scaler remains lanczos for that session.
 */
internal fun mpvImageShaderKeys(
    options: MpvImageOptions,
    sdr: Boolean,
    upscaling: Boolean = true,
    fittedScale: Double? = null,
    svpActive: Boolean = false,
    /**
     * Confirmed PQ/HLG source on a GPU VO that tone-maps. Only [MpvShaderAsset.hdrSafe] hooks
     * load; grain moves to its OUTPUT variant. Unknown transfers (neither flag) load nothing.
     */
    hdr: Boolean = false,
    /** vo=gpu-next: mpv's built-in sharpen does nothing there, Light/Medium become CAS. */
    gpuNext: Boolean = false,
    /**
     * HDR passthrough: OUTPUT hooks see PQ code values for the display. Grain is tuned for an
     * SDR/tone-mapped OUTPUT and is left out there; LUMA hooks (CAS with PQ TRC, RAVU, FSR) apply.
     */
    pqOutput: Boolean = false,
): List<String> = if (!sdr && !hdr) emptyList() else buildList {
    val o = options.normalized()
    val hdrSource = !sdr
    val scale = fittedScale ?: if (upscaling) Double.POSITIVE_INFINITY else 0.0
    fun allowed(key: String) = !hdrSource || MPV_IMAGE_SHADERS[key]?.hdrSafe == true
    // Optional GPU cleanup on decoded SDR RGB pixels, before scaling and sharpening.
    // This cannot run on HDR transfer functions or Android's direct opaque surface.
    if (sdr && o.deblock != "off") add("deblock_${o.deblock}")
    if (sdr && o.denoise != "off" && o.frameTransport == "resident") add("denoise_${o.denoise}")
    // Colour correction applies to subsequent RGB hooks.
    if (o.colorMatrix != "auto" && allowed("matrix_${o.colorMatrix}")) add("matrix_${o.colorMatrix}")
    if (o.chromaScaler in VideoImageCatalog.chromaShaders && allowed(o.chromaScaler)) add(o.chromaScaler)
    // A hook that will skip its own //!WHEN must not be loaded: most luma
    // upscalers force decoder copy-back for as long as the file is attached.
    if (!svpActive && o.scaler in VideoImageCatalog.mpvShaders && allowed(o.scaler) &&
        scale > mpvLumaUpscalerMinScale(o.scaler)) {
        add(o.scaler)
    }
    // FSR and NIS already contain a sharpening stage. Do not silently stack
    // SSimSuperRes on top of their internal edge enhancement. Like the luma
    // hook, it is a renderer upscaler and would run once per SVP output frame.
    if (!svpActive && scale > MPV_ANY_UPSCALE_SCALE && o.superResolution && o.scaler !in setOf("fsr", "nis") &&
        allowed("ssim_super")) {
        add("ssim_super")
    }
    if (o.downscaler == "ssim_down" && allowed("ssim_down")) add("ssim_down")
    // FSR contains RCAS and NIS/NVScaler contains its own adaptive sharpening.
    // PQ output: Adaptive Sharpen hooks OUTPUT, which carries PQ code values there; its limits
    // are tuned for gamma-encoded SDR (bright halos). CAS with the PQ profile takes its place.
    mpvSharpeningShader(o.sharpening, o.scaler, gpuNext)
        ?.let { if (it == "adaptive" && hdrSource && pqOutput) "cas" else it }
        ?.takeIf(::allowed)?.let(::add)
    // Grain goes last so scalers and sharpeners do not amplify it.
    if (o.filmGrain != "off" && !(hdrSource && pqOutput)) add(if (hdrSource) "filmgrain_${o.filmGrain}_output" else "filmgrain_${o.filmGrain}")
}

/**
 * GLSL hook for the sharpening choice, or null when none is loaded. Light/Medium/Strong are
 * mpv's built-in unsharp mask on vo=gpu (a property, no hook); on gpu-next that property has no
 * effect, so they map to CAS at a matching strength (Strong: full CAS).
 */
internal fun mpvSharpeningShader(sharpening: String, scaler: String, gpuNext: Boolean): String? = when {
    scaler in setOf("fsr", "nis") -> null
    sharpening in setOf("cas", "adaptive") -> sharpening
    gpuNext && sharpening == "light" -> "cas_light"
    gpuNext && sharpening == "medium" -> "cas_medium"
    gpuNext && sharpening == "strong" -> "cas"
    else -> null
}

/** mpv `sharpen` value: built-in unsharp mask, only on vo=gpu (gpu-next uses [mpvSharpeningShader]). */
internal fun mpvBuiltinSharpen(sharpening: String, scaler: String, processing: Boolean, gpuNext: Boolean): String =
    if (!processing || gpuNext || scaler in setOf("fsr", "nis")) "0" else when (sharpening) {
        "light" -> "0.2"
        "medium" -> "0.5"
        "strong" -> "0.8"
        else -> "0"
    }

/**
 * MPV executes lavfi (CPU) before GLSL hooks (GPU). If both are registered, both process the
 * same frame. During a live CPU -> GPU handoff, the old CPU filter must therefore be removed
 * *before* the new shader is attached, not merely omitted from the desired filter map.
 */
internal fun mpvDeblockCpuMustRetireBeforeGpu(
    upcomingShaderKeys: Collection<String>,
    activeCpuFilterNames: Collection<String>,
): Boolean = "plex-deblock" in activeCpuFilterNames &&
    upcomingShaderKeys.any { it in setOf("deblock_light", "deblock_medium", "deblock_strong") }

/** Keep the lavfi deblock as a fallback if the MPV GPU hook could not be loaded. */
internal fun mpvCpuImageFilters(
    options: MpvImageOptions, sdr: Boolean, hardwareDeblock: Boolean = false, hardwareDenoise: Boolean = false,
): Map<String, String> = buildMap {
    if (!sdr) return@buildMap
    val o = options.normalized()
    if (!hardwareDenoise) when (o.denoise) {
        "light" -> put("plex-denoise", "lavfi=[hqdn3d=1.5:1.5:3:3]")
        "medium" -> put("plex-denoise", "lavfi=[hqdn3d=3:2:4.5:3]")
        "strong" -> put("plex-denoise", "lavfi=[hqdn3d=6:4.5:9:6.75]")
    }
    if (!hardwareDeblock) when (o.deblock) {
        "light" -> put("plex-deblock", "lavfi=[deblock=filter=weak:block=8]")
        "medium" -> put("plex-deblock", "lavfi=[deblock=filter=strong:block=8]")
        "strong" -> put("plex-deblock", "lavfi=[deblock=filter=strong:block=8:alpha=0.15:beta=0.09:gamma=0.08:delta=0.08]")
    }
}

private val MPV_CPU_FILTER_ORDER = listOf("plex-denoise", "plex-deblock")

internal fun orderedMpvCpuImageFilters(filters: Map<String, String>): List<Pair<String, String>> =
    MPV_CPU_FILTER_ORDER.mapNotNull { label -> filters[label]?.let { label to it } } +
        filters.filterKeys { it !in MPV_CPU_FILTER_ORDER }.toList()

/** VLC's FFmpeg scaler is used only when conversion/resizing actually runs in swscale. */
internal fun vlcSwscaleMode(filterKey: String): Int = when (filterKey) {
    "fast_bilinear" -> 0
    "bilinear" -> 1
    "bicubic" -> 2
    "nearest" -> 4
    "area" -> 5
    "bicublin" -> 6
    "gaussian" -> 7
    "sinc" -> 8
    "lanczos" -> 9
    "spline" -> 10
    else -> 1
}

/** Only modules confirmed in the bundled libVLC 3.7.5 ARM runtime are exposed. */
internal fun vlcImageMediaOptions(options: VlcImageOptions, svpTargetFps: Double? = null,
    hardwareResident: Boolean = false, hdrSceneOptions: List<String> = emptyList()): List<String> = buildList {
    val target = svpTargetFps?.takeIf { it.isFinite() && it in 5.0..120.0 }
    val svpOn = options.normalized().svpMode != "off" && target != null
    // "SVP priority": with SVP on, the CPU extras (denoise, deband) and a costly scaler give way.
    // VLC fixes its filter chain at the start, so this holds whenever SVP is switched on.
    val o = options.normalized().let { if (svpOn && it.svp.priority) it.copy(deband = "off", denoise = "off",
        scaler = it.scaler.takeIf { scaler -> scaler in setOf("fast_bilinear", "bilinear", "nearest") } ?: "bilinear") else it }
    add(":swscale-mode=${vlcSwscaleMode(o.scaler)}")
    val filters = mutableListOf<String>()
    if (o.softwareProcessing && o.denoise != "off") {
        filters += "hqdn3d"
        val values = when (o.denoise) {
            "light" -> listOf(1.5, 1.5, 3.0, 3.0)
            "strong" -> listOf(6.0, 4.5, 9.0, 6.75)
            else -> listOf(3.0, 2.0, 4.5, 3.0)
        }
        listOf("luma-spat", "chroma-spat", "luma-temp", "chroma-temp").zip(values).forEach { (key, value) -> add(":hqdn3d-$key=$value") }
    }
    if (o.softwareProcessing && o.deband != "off") {
        filters += "gradfun"
        add(":gradfun-radius=16")
        add(":gradfun-strength=${when (o.deband) { "light" -> 1.2; "strong" -> 3.0; else -> 2.0 }}")
    }
    if (o.softwareProcessing && (o.brightness != 0 || o.contrast != 0 || o.saturation != 0 || o.gamma != 0)) {
        filters += "adjust"
        add(":brightness=${1.0 + o.brightness / 100.0}")
        add(":contrast=${1.0 + o.contrast / 100.0}")
        add(":saturation=${1.0 + o.saturation / 100.0}")
        add(":gamma=${1.0 + o.gamma / 100.0}")
    }
    if (svpOn) {
        val resident = hardwareResident && !o.softwareProcessing && svpResidentRequested(o.svp)
        // The GPU-resident route has its own (GPU) search; these modes concern the standard engine.
        // An older filter ignores unknown options. The GPU search excludes the parallel CPU search.
        val modes = when {
            resident -> ""
            o.svp.gpuMotion -> ",gpumotion=1"
            o.svp.parallel -> ",parallel=1"
            else -> ""
        }
        val transport = modes + svpFrameModeOptions(o.svp, ",", supported = true, resident = resident) +
            if (resident) ",hwresident=1" + hdrSceneOptions.joinToString("") { ",$it" } else ""
        filters += "ambientsvp{fps=$target,preset=${svpPreset(o.svpMode)},${svpNativeOptions(o.svp, ",")}$transport}"
        if (resident) {
            add(":mediacodec-dr")
            if (hdrSceneOptions.isEmpty()) add(":mediacodec-svp-vulkan")
        } else add(":no-mediacodec-dr")
    }
    if (filters.isNotEmpty()) add(":video-filter=${filters.joinToString(":")}")
}


/** mpv's actual scale/cscale/dscale for these effective options (see applyImageOptions). */
internal fun mpvEffectiveScalers(o: MpvImageOptions): Triple<String, String, String> = Triple(
    o.scaler.takeIf { it in VideoImageCatalog.mpvBuiltins } ?: "lanczos",
    o.chromaScaler.takeIf { it !in VideoImageCatalog.chromaShaders } ?: "lanczos",
    o.downscaler.takeIf { it != "ssim_down" } ?: "mitchell",
)

/** Stable diagnostic line for `adb logcat | grep "MPV image"`. */
internal fun mpvImageOptionsLogLine(
    playbackMode: String,
    lowEnd: Boolean,
    reduced: Boolean,
    stored: MpvImageOptions,
    effective: MpvImageOptions,
    shaderKeys: List<String>,
    svpAllowed: Boolean,
    fittedScale: Double,
    sdr: Boolean,
    hdr: Boolean,
    vo: String? = null,
): String {
    val (scale, cscale, dscale) = mpvEffectiveScalers(effective)
    val fitted = if (fittedScale.isFinite()) String.format(java.util.Locale.ROOT, "%.3f", fittedScale) else "unknown"
    return "MPV image profile=$playbackMode lowEnd=$lowEnd reduced=$reduced vo=${vo ?: "?"} " +
        "scale=$scale cscale=$cscale dscale=$dscale storedScaler=${stored.normalized().scaler} " +
        "deband=${effective.deband} sharpen=${effective.sharpening} shaders=${shaderKeys.joinToString(",").ifEmpty { "none" }} " +
        "svpAllowed=$svpAllowed svp=${effective.svpMode} fittedScale=$fitted sdr=$sdr hdr=$hdr"
}

/**
 * Effective MPV options at the player/render boundary; saved prefs stay intact.
 * [cheapDefaults] (Sparsam, or any mode on a low-end device): only fields still at their
 * [MpvImageOptions] default are replaced by the cheap variant (bilinear scaling, no deband, no
 * sigmoid). Untouched settings must not cost GPU time on a weak device, where 1080p→4K Lanczos plus
 * deband drops frames on vo=gpu/gpu-next. A value the user chose differs from the default and
 * applies as chosen. [reducedEffects] (Sparsam) additionally keeps SVP off. Brightness, contrast,
 * saturation, gamma and tone-mapping are intentional settings and always apply.
 */
internal fun effectiveMpvImageOptions(
    options: MpvImageOptions,
    reducedEffects: Boolean,
    allowSvp: Boolean = false,
    cheapDefaults: Boolean = reducedEffects,
): MpvImageOptions {
    val o = options.normalized().let { it.copy(svp = it.svp.withFrameTransport(it.frameTransport, autoResident = true)) }
        .let { if (allowSvp && !reducedEffects) it else it.copy(svpMode = "off") }
    if (!reducedEffects && !cheapDefaults) return o
    val d = MpvImageOptions()
    return o.copy(
        scaler = if (o.scaler == d.scaler) "bilinear" else o.scaler,
        chromaScaler = if (o.chromaScaler == d.chromaScaler) "bilinear" else o.chromaScaler,
        downscaler = if (o.downscaler == d.downscaler) "bilinear" else o.downscaler,
        deband = if (o.deband == d.deband) "off" else o.deband,
        sigmoid = if (o.sigmoid == d.sigmoid) false else o.sigmoid,
    )
}

/** [cheapDefaults][effectiveMpvImageOptions] replaces this saved MPV field because it is still at its default. */
internal fun mpvSparsamReplacesDefault(stored: String, default: String, reduced: Boolean): Boolean = reduced && stored == default

internal fun effectiveVlcImageOptions(options: VlcImageOptions, reducedEffects: Boolean, allowSvp: Boolean = false): VlcImageOptions {
    val o = options.normalized().let { it.copy(svp = it.svp.withFrameTransport(it.frameTransport)) }
        .let { if (allowSvp && !reducedEffects) it else it.copy(svpMode = "off") }
    if (!reducedEffects) return o
    return o.copy(
        softwareProcessing = false,
        scaler = "fast_bilinear",
        deband = "off",
        denoise = "off",
    )
}

/** Preserve HDR precision before either native presentation or HDR-to-SDR tone mapping. */
internal fun vlcOptionsForNativeHdr(
    options: VlcImageOptions,
    nativeHdrPreferred: Boolean,
    sourceHdrStandard: com.ambient.tv.ui.player.HdrStandard? = null,
    hdrResidentAvailable: Boolean = false,
    hdrBridgeAvailable: Boolean = false,
): VlcImageOptions =
    if (!nativeHdrPreferred && sourceHdrStandard == null) options else options.copy(
        softwareProcessing = false, svpMode = if (nativeHdrPreferred && hdrResidentAvailable &&
            (svpStaticHdrResident(sourceHdrStandard) || sourceHdrStandard == com.ambient.tv.ui.player.HdrStandard.HDR10_PLUS && (options.svp.hdrTwoPass || hdrBridgeAvailable) ||
                sourceHdrStandard == com.ambient.tv.ui.player.HdrStandard.DOLBY_VISION && hdrBridgeAvailable) && svpResidentRequested(options.svp)) options.svpMode else "off",
        deband = "off", denoise = "off",
        brightness = 0, contrast = 0, saturation = 0, gamma = 0,
    )

internal fun effectiveMedia3ImageOptions(
    options: com.ambient.tv.data.local.Media3ImageOptions,
    reducedEffects: Boolean,
): com.ambient.tv.data.local.Media3ImageOptions {
    val safe = options.normalized()
    return if (reducedEffects)
        safe.copy(enabled = false) else safe
}

/** Suppress only double-rate (2×) deinterlacers; Auto/basic yadif/bwdif stay available. */
internal fun effectiveDeinterlaceFilter(filter: String, reducedEffects: Boolean): String {
    if (!reducedEffects) return filter
    return when (filter) {
        "yadif2x" -> "yadif"
        "bwdif2x" -> "bwdif"
        "w3fdif2x" -> "w3fdif"
        "estdif2x" -> "estdif"
        "nnedi2x" -> "nnedi"
        "linear", "phosphor" -> "yadif"
        "mcdeint", "mcdeint_bff" -> "yadif"
        "bob" -> "yadif"
        else -> filter
    }
}

internal fun effectiveScreensaverQualityKey(qualityKey: String, reducedEffects: Boolean): String =
    if (reducedEffects) "economy" else qualityKey




/** SVP replaces the output track and can remove its reported frame rate. */
internal fun vlcRenderSampleFps(sourceFps: Double?, svpMode: String, targetFps: Double?): Double? =
    (if (svpMode != "off") targetFps else sourceFps)?.takeIf { it.isFinite() && it > 0.0 }
        ?: sourceFps?.takeIf { it.isFinite() && it > 0.0 }

/**
 * How vo=gpu (OpenGL) renders: mpv's single-pass mode and the format of its intermediate
 * images. Both only engage where the picture is provably identical to the normal route.
 */
internal data class MpvGpuRenderPath(val singlePass: Boolean, val compactIntermediates: Boolean) {
    val dumbMode: String get() = if (singlePass) "yes" else "auto"
    val fboFormat: String get() = if (compactIntermediates && !singlePass) "rgb10_a2" else "auto"
    val label: String get() = when {
        singlePass -> "single"
        compactIntermediates -> "rgb10_a2"
        else -> "default"
    }
}

/**
 * [sourceWidth]x[sourceHeight] is the display size mpv reports for the video, [surfaceWidth]x
 * [surfaceHeight] the render buffer. [zeroCopyFrames]: the decoder hands mpv an external RGB
 * texture (hwdec-current=mediacodec), so mpv's chroma scaler has nothing to do.
 *
 * Single pass (gpu-dumb-mode=yes): mpv reads the frame and writes the screen in one shader,
 * keeping colour conversion, tone mapping, the target curve and dithering. Without scaling
 * the scaler kernels, sigmoid and linear light have no effect, so the only features it drops
 * are chroma upsampling (hence zero-copy or an already bilinear choice), deband, sharpening,
 * user shaders and a 3D LUT. It engages only when none of those is in use, and only for SDR
 * output: HDR tone mapping keeps its peak measurement on the normal route.
 *
 * Compact intermediates (rgb10_a2 instead of rgba16f, half the memory traffic): Mali GPUs do
 * not compress rgba16f render targets. 10-bit fixed point holds an SDR picture in its own
 * gamma exactly enough for an 8-bit output, but not linear light (shadow banding) or HDR
 * values above 1, and user shaders store signed intermediates. Fixed point also clips the
 * overshoot of a sharp chroma upscaler or the input of sharpening a pass earlier than float.
 * So only SDR output without linear-light scaling, shaders, sharpening or chroma upscaling.
 */
internal fun mpvGpuRenderPath(
    vo: String,
    sourceWidth: Int,
    sourceHeight: Int,
    surfaceWidth: Int,
    surfaceHeight: Int,
    zeroCopyFrames: Boolean,
    options: MpvImageOptions,
    sharpen: String,
    shaders: List<String>,
    sdrOutput: Boolean,
    otherRendererWork: Boolean,
    maliGpu: Boolean,
    linearDownscaling: Boolean,
): MpvGpuRenderPath {
    if (vo != "gpu" || otherRendererWork || shaders.isNotEmpty()) return MpvGpuRenderPath(false, false)
    val known = minOf(sourceWidth, sourceHeight, surfaceWidth, surfaceHeight) > 0
    val nativeSize = known && sourceWidth == surfaceWidth && sourceHeight == surfaceHeight
    val plainChroma = zeroCopyFrames || options.chromaScaler == "bilinear"
    val noSharpen = (sharpen.toDoubleOrNull() ?: 1.0) == 0.0
    val singlePass = nativeSize && sdrOutput && plainChroma && options.deband == "off" && noSharpen
    val scale = if (known) mpvFittedScale(sourceWidth.toDouble(), sourceHeight.toDouble(), surfaceWidth, surfaceHeight)
        else Double.POSITIVE_INFINITY
    val linearLight = when {
        !known -> true
        scale > MPV_ANY_UPSCALE_SCALE -> options.sigmoid
        scale < 1.0 / MPV_ANY_UPSCALE_SCALE -> linearDownscaling
        else -> false
    }
    return MpvGpuRenderPath(singlePass, maliGpu && sdrOutput && !linearLight && plainChroma && noSharpen)
}

/** What actually runs of the chosen MPV deband. [reason] names why it was left out. */
internal data class MpvDebandPlan(val deband: String, val range: Int, val reason: String?)

private val MPV_HIGH_DEPTH_FORMAT = Regex("""p0[1-9][0-9]|p[2-4]1[0-6]|p(9|1[0-6])(le|be)?$|y21[0-6]|xv3[06]|x2[rb]g[rb]10|gbrap?1[0-6]|rgba?(48|64)""")

/** A pixel format or codec profile that proves at least 10 bits per sample; unknown is not. */
internal fun mpvHighBitDepthSource(pixelFormats: List<String?>, codecProfile: String?): Boolean {
    if (pixelFormats.any { it != null && MPV_HIGH_DEPTH_FORMAT.containsMatchIn(it.trim().lowercase()) }) return true
    val profile = codecProfile?.trim()?.lowercase() ?: return false
    // HEVC/H.264 "Main 10", "High 10", "Main 12", "Rext"-style "4:2:2 10"; VP9 profiles 2 and 3.
    return Regex("""\b1[0-6]\b|main ?1[0-6]|high ?1[0-6]""").containsMatchIn(profile) ||
        profile == "profile 2" || profile == "profile 3"
}

/**
 * Deband is the most expensive single pass on weak GPUs (Mali-G57: 7.8 ms of a 14.5 ms 1080p
 * frame, 28 ms for a 4K source drawn at 1080p), because it runs at source resolution and
 * reads five scattered samples per pixel.
 *
 * - 10-bit and deeper sources (including every PQ/HLG source) are left out: deband targets the
 *   coarse steps of 8-bit material.
 * - [lowEndGpu]: a 4K source ([largeVideoSource]) or one drawn at half size or less is left out.
 *   Deband runs at source resolution: 28 ms per 4K frame, whether it is then averaged down to a
 *   1080p buffer or drawn 1:1 into a 4K one ([mpvLowEndAutoFollowsVideo]); sharpness wins over
 *   deband there. The search radius is 8 instead of 16 pixels, which keeps the scattered reads
 *   in the texture cache.
 */
/** At least twice 1080p's pixels (UHD/DCI 4K). 1440p and below are not. */
internal fun largeVideoSource(width: Int, height: Int): Boolean =
    width > 0 && height > 0 && width.toLong() * height > 2L * 1920 * 1080

internal fun mpvDebandPlan(
    chosen: String,
    highBitDepthSource: Boolean,
    hdrSource: Boolean,
    lowEndGpu: Boolean,
    sourceWidth: Int,
    sourceHeight: Int,
    surfaceWidth: Int,
    surfaceHeight: Int,
): MpvDebandPlan {
    val range = if (lowEndGpu) 8 else 16
    if (chosen == "off") return MpvDebandPlan("off", range, null)
    if (highBitDepthSource || hdrSource) return MpvDebandPlan("off", range, "high-bit-depth")
    val scale = mpvFittedScale(sourceWidth.toDouble(), sourceHeight.toDouble(), surfaceWidth, surfaceHeight)
    if (lowEndGpu && largeVideoSource(sourceWidth, sourceHeight)) return MpvDebandPlan("off", range, "4k-source")
    if (lowEndGpu && scale <= 0.5) return MpvDebandPlan("off", range, "downscaled")
    return MpvDebandPlan(chosen, range, null)
}

/**
 * Frame drops are only judged at normal speed: at another rate the player drops or repeats
 * frames by design (e.g. 1.5x of 60 fps on a 60 Hz display), which is no render overload.
 */
internal fun renderSampleSpeedNormal(speed: Double): Boolean = kotlin.math.abs(speed - 1.0) < 0.01
