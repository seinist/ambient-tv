package com.ambient.tv.data.local

import kotlinx.serialization.Serializable

/** Stable, validated persistence keys shared by settings, player controls and renderer adapters. */
object VideoImageCatalog {
    val mpvBuiltins = linkedMapOf(
        "bilinear" to "Bilinear", "bicubic" to "Bicubic", "catmull_rom" to "Catmull-Rom",
        "mitchell" to "Mitchell", "hermite" to "Hermite", "robidoux" to "Robidoux",
        "robidouxsharp" to "RobidouxSharp", "spline16" to "Spline16", "spline36" to "Spline36",
        "spline64" to "Spline64", "lanczos" to "Lanczos", "sinc" to "Sinc",
        "ginseng" to "Ginseng", "gaussian" to "Gaussian", "ewa_lanczos" to "EWA Lanczos",
        "ewa_lanczossharp" to "EWA LanczosSharp", "ewa_lanczos4sharpest" to "EWA Lanczos4Sharpest",
        "ewa_lanczossoft" to "EWA LanczosSoft", "ewa_robidoux" to "EWA Robidoux",
        "ewa_robidouxsharp" to "EWA RobidouxSharp", "nearest" to "Nearest", "oversample" to "Oversample",
    )
    val mpvShaders = linkedMapOf<String, String>().apply {
        Nnedi3QualityCatalog.presets.forEach { preset -> put(preset.key, preset.displayName) }
        putAll(linkedMapOf(
        "ravu_lite_r2" to "RAVU Lite AR · r2", "ravu_lite_r3" to "RAVU Lite AR · r3",
        "ravu_zoom_r3" to "RAVU Zoom AR · r3", "ravu_lite_r4" to "RAVU Lite AR · r4",
        "fsrcnnx8" to "FSRCNNX · 8", "fsrcnnx16" to "FSRCNNX · 16",
        "artcnn16" to "ArtCNN · C4F16", "artcnn32" to "ArtCNN · C4F32",
        "artcnn16_ds" to "ArtCNN · C4F16 · DS", "artcnn16_dn" to "ArtCNN · C4F16 · DN",
        "artcnn32_ds" to "ArtCNN · C4F32 · DS", "artcnn32_dn" to "ArtCNN · C4F32 · DN",
        "anime4k" to "Anime4K · CNN x2 S", "anime4k_denoise" to "Anime4K · Denoise CNN x2 S",
        "anime4k_m" to "Anime4K · CNN x2 M", "anime4k_denoise_m" to "Anime4K · Denoise CNN x2 M",
        "cunny_fast_ds" to "CuNNy · Fast DS",
        "cunny_faster_ds" to "CuNNy · Faster DS",
        "cunny_fast_soft" to "CuNNy · Fast SOFT",
        "cunny_faster_soft" to "CuNNy · Faster SOFT",
        "cunny_veryfast_soft" to "CuNNy · Veryfast SOFT",
        "cunny_fast_soft_q" to "CuNNy · Fast SOFT · dp4a (Vulkan)",
        "cunny_faster_soft_q" to "CuNNy · Faster SOFT · dp4a (Vulkan)",
        "cunny_veryfast_soft_q" to "CuNNy · Veryfast SOFT · dp4a (Vulkan)",
        "nis" to "NVIDIA NIS · NVScaler",
        "fsr" to "FSR · EASU + RCAS",
        ))
    }
    val mpvScalers = mpvBuiltins + mpvShaders
    /** Chroma scalers that are GLSL hooks; cscale stays on its built-in fallback while they run. */
    val chromaShaders = linkedMapOf(
        "krig" to "KrigBilateral",
        "cfl_lite" to "CfL Prediction · Lite",
        "cfl" to "CfL Prediction",
    )
    val chromaScalers = mpvBuiltins.filterKeys { it != "oversample" } + chromaShaders
    val downscalers = mpvBuiltins.filterKeys { it !in setOf("oversample", "ewa_lanczos4sharpest") } + ("ssim_down" to "SSimDownscaler")
    val vlcScalers = linkedMapOf(
        "fast_bilinear" to "Fast bilinear", "bilinear" to "Bilinear", "bicubic" to "Bicubic",
        "nearest" to "Nearest", "area" to "Area", "bicublin" to "Bicublin",
        "gaussian" to "Gaussian", "sinc" to "Sinc", "lanczos" to "Lanczos", "spline" to "Spline",
    )
    val strengths = setOf("off", "light", "medium", "strong")
    val sharpening = setOf("off", "light", "medium", "strong", "cas", "adaptive")
    /**
     * Media3 GPU upscalers, defined once for the panel, settings overview and Stats for Nerds.
     * Bicubic and Catmull-Rom use mpv's B/C values; FSR brings its own RCAS sharpening.
     */
    val media3Scalers = linkedMapOf(
        "bilinear" to "Bilinear", "bicubic" to "Bicubic", "catmull_rom" to "Catmull-Rom",
        "lanczos" to "Lanczos", "fsr" to "FSR · EASU + RCAS",
        // MPV's other built-in kernels, sampled like MPV does (Media3KernelScalers).
        "mitchell" to "Mitchell", "hermite" to "Hermite", "robidoux" to "Robidoux",
        "robidouxsharp" to "RobidouxSharp", "spline16" to "Spline16", "spline36" to "Spline36",
        "spline64" to "Spline64", "sinc" to "Sinc", "ginseng" to "Ginseng", "gaussian" to "Gaussian",
        "ewa_lanczos" to "EWA Lanczos", "ewa_lanczossharp" to "EWA LanczosSharp",
        "ewa_lanczos4sharpest" to "EWA Lanczos4Sharpest", "ewa_lanczossoft" to "EWA LanczosSoft",
        "ewa_robidoux" to "EWA Robidoux", "ewa_robidouxsharp" to "EWA RobidouxSharp",
        "nearest" to "Nearest", "oversample" to "Oversample",
        // MPV's RAVU shader files, translated for Media3 at runtime (Media3RavuEffect).
        "ravu_lite_r2" to "RAVU Lite AR · r2", "ravu_lite_r3" to "RAVU Lite AR · r3", "ravu_lite_r4" to "RAVU Lite AR · r4",
        "ravu_zoom_r3" to "RAVU Zoom AR · r3",
        // NVScaler ported from MPV's compute shader to a fragment shader (Media3NisEffect).
        "nis" to "NVIDIA NIS · NVScaler",
        // Original Anime4K 3.2 CNN weights shared with MPV, multi-pass FP16 in Media3.
        "anime4k" to "Anime4K · CNN x2 S",
        "anime4k_denoise" to "Anime4K · Denoise CNN x2 S",
        "anime4k_m" to "Anime4K · CNN x2 M",
        "anime4k_denoise_m" to "Anime4K · Denoise CNN x2 M",
        // FSRCNNX luma CNN weights are loaded from MPV resources and evaluated via FP16.
        "fsrcnnx8" to "FSRCNNX · 8",
        "fsrcnnx16" to "FSRCNNX · 16",
        // ArtCNN and CuNNy non-quantized models need GLES3.1 compute.
        "artcnn16" to "ArtCNN · C4F16",
        "artcnn32" to "ArtCNN · C4F32",
        "artcnn16_ds" to "ArtCNN · C4F16 · DS",
        "artcnn16_dn" to "ArtCNN · C4F16 · DN",
        "artcnn32_ds" to "ArtCNN · C4F32 · DS",
        "artcnn32_dn" to "ArtCNN · C4F32 · DN",
        "cunny_fast_ds" to "CuNNy · Fast DS",
        "cunny_faster_ds" to "CuNNy · Faster DS",
        "cunny_fast_soft" to "CuNNy · Fast SOFT",
        "cunny_faster_soft" to "CuNNy · Faster SOFT",
        "cunny_veryfast_soft" to "CuNNy · Veryfast SOFT",
        // Packed 4x8 signed dot products exactly emulated using GLES3.1 integer arithmetic.
        "cunny_fast_soft_q" to "CuNNy · Fast SOFT · packed 8-bit (GLES)",
        "cunny_faster_soft_q" to "CuNNy · Faster SOFT · packed 8-bit (GLES)",
        "cunny_veryfast_soft_q" to "CuNNy · Veryfast SOFT · packed 8-bit (GLES)",
    ).apply {
        // Same NNEDI3 quality presets and source labels as the bundled MPV renderer.
        Nnedi3QualityCatalog.presets.forEach { preset -> put(preset.key, preset.displayName) }
    }
    /** Explicit downsampling is opt-in; "display" preserves the existing direct display scaling.
     * Lanczos uses Media3's own effect; the other options use band-limited separable kernels, in
     * MPV's order. MPV's polar (EWA) kernels are not offered: polar downscaling grows quadratically.
     */
    val media3Downscalers = linkedMapOf(
        "display" to "Display",
        "bilinear" to "Bilinear", "bicubic" to "Bicubic", "catmull_rom" to "Catmull-Rom",
        "mitchell" to "Mitchell", "hermite" to "Hermite", "robidoux" to "Robidoux",
        "robidouxsharp" to "RobidouxSharp", "spline16" to "Spline16", "spline36" to "Spline36",
        "spline64" to "Spline64", "lanczos" to "Lanczos", "sinc" to "Sinc",
        "ginseng" to "Ginseng", "gaussian" to "Gaussian", "nearest" to "Nearest",
        "ssim_down" to "SSimDownscaler",
    )
    /** light/medium/strong: unsharp mask; cas: AMD Contrast Adaptive Sharpening; adaptive: bacondither's Adaptive Sharpen. */
    val media3Sharpening = setOf("off", "light", "medium", "strong", "cas", "adaptive")
    val media3Deband = strengths
    val toneMapping = setOf("auto", "bt.2390", "reinhard", "hable", "mobius", "clip")
    val svpModes = setOf("off", "light", "balanced", "quality", "adaptive")
    /**
     * Preset SVP starts from when it is off and gets switched on indirectly (custom details,
     * a deleted profile): the lightest one, which runs smoothly on the most devices (ARM TVs, Shield).
     */
    const val svpDefaultMode = "light"
    val colorMatrix = setOf("auto", "601_to_709", "709_to_601")
}

/**
 * SVP tuning. Each native player (MPV, VLC) keeps its own copy inside its image options.
 * Zero in [algorithm], [block], [overlap] and [pel] follows the selected preset; any other
 * value there or in [search] makes the setup "custom" ([isCustom]).
 */
@Serializable
data class SvpOptions(
    /**
     * 1 display refresh rate, 2 half of it, 3 at most 60 fps, 4 at most 30 fps (3 and 4: the smallest
     * integer divisor of the display rate that stays within the limit), 5 "to the source": the
     * display moves to the cleanest multiple of the source rate with the least synthesis (25 → 50 Hz,
     * 23.976 → 59.94 Hz) and SVP fills that rate (MPV; elsewhere it acts like 1).
     */
    val rateDivisor: Int = 1,
    /** 0 off, 2 medium, 3 strong. The old value 1 ("off" with an explicit cover mask) reads as 0. */
    val artifacts: Int = 0,
    /** 1 sensitive, 2 normal, 3 relaxed. The old preset value 0 was always normal. */
    val scene: Int = 2,
    val algorithm: Int = 0,
    val block: Int = 0,
    val overlap: Int = 0,
    val pel: Int = 0,
    /** 0 SVP's standard search, 1..3 light/medium/strong. */
    val search: Int = 0,
    val backend: Int = 0,
    val threads: Int = 0,
    /** Largest source height that is interpolated: 720, 1080 or 2160. */
    val maxHeight: Int = 1080,
    /** Interpolate only sources up to 30 fps (film and TV), not 50/60 fps video. */
    val filmOnly: Boolean = true,
    /** Explicit GPU-only decoder transport (also set by frame transport "resident"). */
    val hardwareResident: Boolean = false,
    /** SVP transport "Standard" picked explicitly; otherwise MPV's automatic transport uses zero-copy. */
    val copyBackChosen: Boolean = false,
    /** Explicitly opt in to a full first playback followed by automatic HDR10+ replay. */
    val hdrTwoPass: Boolean = false,
    /** GPU-resident processing resolution: 0 automatic (half on slow GPUs), 1 full, 2 half. */
    val processingScale: Int = 0,
    /**
     * How SVP's start is handled (MPV): 0 as before (originals play while the engine is built,
     * then it switches), 1 seamless (start and seek wait until SVP delivers), 2 seamless with a
     * reserve (SVP and the decoder also run on their own threads), 3 warm-up in the background
     * (like 2, but playback starts at once with originals while SVP runs along on the same
     * pictures, then it switches without a pause). Needs the native filter feature; without it
     * this reads as 0, and 3 as 2 where only the older feature exists.
     */
    val seamless: Int = 0,
    /**
     * SVP has priority on the GPU (MPV): while SVP interpolates the current source, the
     * picture extras that compete with it for the GPU (sharpening, deband, denoise, deblock,
     * super resolution, film grain, expensive scalers) are skipped. The saved choices stay and
     * apply again without SVP.
     */
    val priority: Boolean = false,
    /**
     * Parallel computing (MPV): the CPU motion search for the next source pair runs on its own
     * thread while the GPU renders the current in-between pictures, instead of one after the
     * other. A frame then costs about the longer of the two. Needs the native option.
     */
    val parallel: Boolean = false,
    /**
     * Codec vectors (MPV, experimental): H.264 up to 1080p (and [maxHeight]) is decoded in
     * software so its motion vectors can seed SVP's analysis, which then tests a few candidates
     * instead of searching. Cheaper analysis, less precise; other codecs are unaffected.
     */
    val codecVectors: Boolean = false,
    /**
     * GPU motion search (MPV and VLC, experimental): the motion search runs as a Vulkan compute
     * pass instead of on the CPU. Relieves weak CPUs; the GPU then carries search and rendering.
     * Excludes [parallel] (which keeps the search on the CPU); the GPU search wins.
     */
    val gpuMotion: Boolean = false,
    /**
     * Stored value of the former SVP sub-option "mpv smoothing as fallback"; read once into
     * [MpvImageOptions.smoothing] (its own mode now) and then cleared by [MpvImageOptions.normalized].
     */
    val blend: Boolean = false,
    /**
     * How many output pictures are synthesized: 0 uniform (every output picture at its exact
     * time, the most fluid; former behaviour), 1 fewer artifacts ("1m"), 2 fewest ("2m", needs
     * twice the source rate, otherwise it runs as 1). On the copying route snapped pictures are
     * copies of originals: no extra load, rather less. The GPU-resident route still renders them.
     */
    val frameMode: Int = 0,
    /** At a scene cut, blend the two pictures instead of repeating one. */
    val sceneBlend: Boolean = false,
    /**
     * Experimental: [frameMode] also on the GPU-resident route (zero-copy); [sceneBlend] stays a
     * copying-route option. Off, that route keeps its former uniform timing.
     */
    val frameModeResident: Boolean = false,
    /** Linked own SVP profile ([SvpProfile.id]); null when the values are not from a profile. */
    val profileId: String? = null,
) {
    fun normalized() = copy(
        rateDivisor = rateDivisor.takeIf { it in 1..5 } ?: 1,
        artifacts = artifacts.takeIf { it in setOf(2, 3) } ?: 0,
        scene = scene.takeIf { it in 1..3 } ?: 2,
        algorithm = algorithm.takeIf { it in setOf(0, 13, 21, 23) } ?: 0,
        block = block.takeIf { it in setOf(0, 8, 16, 32) } ?: 0,
        // 1/8 of an 8 px block is odd; CPU synthesis (also Vulkan's fallback) needs even overlap.
        overlap = if (block == 8 && overlap == 2) 3 else overlap.takeIf { it in 0..4 } ?: 0,
        pel = pel.takeIf { it in setOf(0, 1, 2, 4) } ?: 0,
        search = search.takeIf { it in 0..3 } ?: 0,
        backend = backend.takeIf { it in 0..2 } ?: 0,
        threads = threads.takeIf { it in 0..8 } ?: 0,
        maxHeight = maxHeight.takeIf { it in SVP_MAX_HEIGHTS } ?: 1080,
        processingScale = processingScale.takeIf { it in 0..2 } ?: 0,
        seamless = seamless.takeIf { it in 0..3 } ?: 0,
        frameMode = frameMode.takeIf { it in 0..2 } ?: 0,
    )

    /** Analysis values that differ from the preset: the UI shows "custom". */
    val isCustom: Boolean get() = normalized().let { it.algorithm != 0 || it.block != 0 || it.overlap != 0 || it.pel != 0 || it.search != 0 }

    /** Choosing a preset again returns the analysis to that preset; output and device choices stay. */
    fun withoutAnalysisOverrides() = copy(algorithm = 0, block = 0, overlap = 0, pel = 0, search = 0).normalized()

    companion object {
        val SVP_MAX_HEIGHTS = setOf(720, 1080, 2160)
        /** MPV's defaults: target "to the source" (VLC has no display switch and keeps 1). */
        val MPV_DEFAULT = SvpOptions(rateDivisor = 5)
    }
}

/** Stored "auto" was the light preset with a different name; it reads as light. */
internal fun normalizeSvpMode(mode: String): String = when (mode) {
    "auto" -> "light"
    in VideoImageCatalog.svpModes -> mode
    else -> "off"
}

@Serializable
data class MpvImageOptions(
    val scaler: String = "lanczos",
    val chromaScaler: String = "lanczos",
    val downscaler: String = "mitchell",
    val deband: String = "medium",
    val sharpening: String = "off",
    val denoise: String = "off",
    val deblock: String = "off",
    val superResolution: Boolean = false,
    val antiring: Int = 0,
    val sigmoid: Boolean = true,
    val brightness: Int = 0,
    val contrast: Int = 0,
    val saturation: Int = 0,
    val gamma: Int = 0,
    val toneMapping: String = "auto",
    val ditherDepth: String = "auto",
    /** Open-SVPFlow motion compensation; effective only in Maximum performance mode. */
    val svpMode: String = "off",
    /**
     * MPV starts SVP with the target "to the source" ([SvpOptions.MPV_DEFAULT]): the cheapest
     * clean cadence. A stored SVP block keeps its own target (a missing value there reads as 1).
     */
    val svp: SvpOptions = SvpOptions.MPV_DEFAULT,
    /** Synthetic film grain on luma, applied after scaling and sharpening. */
    val filmGrain: String = "off",
    /**
     * Colour matrix correction on the decoded RGB: "601_to_709" fixes HD/4K video that the
     * decoder/driver converted with the SD matrix (red, too warm), "709_to_601" the reverse.
     */
    val colorMatrix: String = "auto",
    /** Decoder-to-renderer transport preference; applied when opening playback. */
    val frameTransport: String = "auto",
    /**
     * mpv picture smoothing, a mode of its own beside SVP (default off): mpv blends neighbouring
     * pictures to the display rate (`interpolation`, `tscale=oversample`, timed with
     * `video-sync=display-resample`). Without SVP it runs whenever the source is slower than the
     * display; with SVP it stands in while SVP does not interpolate (overloaded, not possible for
     * this source or still starting). Not with bitstream audio or live streams (no re-timing).
     */
    val smoothing: Boolean = false,
    /**
     * mpv's time filter for [smoothing]: "oversample" (Smoothmotion, lightest) or "mitchell"
     * (softer transitions, more GPU work, slightly blurrier motion).
     */
    val smoothingFilter: String = "oversample",
    /**
     * Rate the display runs at while [smoothing] is on, since mpv blends to the display's rate:
     * "display" keeps the current display rate (60 Hz on a 60 Hz UI, like SVP); "double" asks the
     * display for twice the source rate (24 → 48 Hz) where it offers it; "max60" keeps the display
     * rate but at most 60 Hz (a 120 Hz screen runs at 60), like SVP's "Max. 60 fps". Rate matching to
     * the source itself would leave nothing to blend.
     */
    val smoothingTarget: String = "display",
    /**
     * Blend also when source and display rate nearly match (23.976 on 24 Hz): mpv's
     * `interpolation-threshold=-1` instead of its default 1 %, which plays such a source unchanged.
     */
    val smoothingAlways: Boolean = false,
) {
    fun normalized(): MpvImageOptions {
        val safeScaler = scaler.takeIf { it in VideoImageCatalog.mpvScalers } ?: "lanczos"
        return copy(
            scaler = safeScaler,
            chromaScaler = chromaScaler.takeIf { it in VideoImageCatalog.chromaScalers } ?: "lanczos",
            downscaler = downscaler.takeIf { it in VideoImageCatalog.downscalers } ?: "mitchell",
            deband = deband.takeIf { it in VideoImageCatalog.strengths } ?: "off",
            sharpening = sharpening.takeIf { it in VideoImageCatalog.sharpening } ?: "off",
            denoise = denoise.takeIf { it in VideoImageCatalog.strengths } ?: "off",
            deblock = deblock.takeIf { it in VideoImageCatalog.strengths } ?: "off",
            superResolution = superResolution && safeScaler !in setOf("fsr", "nis"),
            antiring = antiring.coerceIn(0, 100), brightness = brightness.coerceIn(-20, 20),
            contrast = contrast.coerceIn(-20, 20), saturation = saturation.coerceIn(-20, 20), gamma = gamma.coerceIn(-20, 20),
            toneMapping = toneMapping.takeIf { it in VideoImageCatalog.toneMapping } ?: "auto",
            ditherDepth = ditherDepth.takeIf { it in setOf("auto", "no", "8", "10") } ?: "auto",
            // The former SVP fallback option becomes the separate smoothing mode.
            svp = svp.normalized().copy(blend = false),
            smoothing = smoothing || svp.blend,
            smoothingFilter = smoothingFilter.takeIf { it in MPV_SMOOTHING_FILTERS } ?: "oversample",
            smoothingTarget = smoothingTarget.takeIf { it in setOf("display", "double", "max60") } ?: "display",
            svpMode = normalizeSvpMode(svpMode),
            filmGrain = filmGrain.takeIf { it in VideoImageCatalog.strengths } ?: "off",
            colorMatrix = colorMatrix.takeIf { it in VideoImageCatalog.colorMatrix } ?: "auto",
            frameTransport = normalizeFrameTransport(frameTransport),
        )
    }
}

internal fun normalizeFrameTransport(value: String): String =
    value.takeIf { it in setOf("auto", "resident", "copy") } ?: "auto"

/** Auto preserves the user's legacy SVP choice; explicit transport applies to both. */
/** [autoResident]: under "auto", zero-copy unless SVP's own "Standard" was chosen (MPV only). */
internal fun SvpOptions.withFrameTransport(transport: String, autoResident: Boolean = false): SvpOptions =
    when (normalizeFrameTransport(transport)) {
        "resident" -> copy(hardwareResident = true)
        "copy" -> copy(hardwareResident = false)
        else -> if (autoResident && !copyBackChosen) copy(hardwareResident = true) else this
    }

@Serializable
data class VlcImageOptions(
    val softwareProcessing: Boolean = false,
    val scaler: String = "bilinear",
    val deband: String = "off",
    val denoise: String = "off",
    val brightness: Int = 0,
    val contrast: Int = 0,
    val saturation: Int = 0,
    val gamma: Int = 0,
    val svpMode: String = "off",
    val svp: SvpOptions = SvpOptions(),
    val frameTransport: String = "auto",
) {
    fun normalized() = copy(
        frameTransport = normalizeFrameTransport(frameTransport),
        svp = svp.normalized(),
        svpMode = normalizeSvpMode(svpMode),
        scaler = scaler.takeIf { it in VideoImageCatalog.vlcScalers } ?: "bilinear",
        deband = deband.takeIf { it in VideoImageCatalog.strengths } ?: "off",
        denoise = denoise.takeIf { it in VideoImageCatalog.strengths } ?: "off",
        brightness = brightness.coerceIn(-20, 20), contrast = contrast.coerceIn(-20, 20),
        saturation = saturation.coerceIn(-20, 20), gamma = gamma.coerceIn(-20, 20),
    )
}

@Serializable
data class Media3ImageOptions(
    val enabled: Boolean = false,
    val scaler: String = "bilinear",
    val brightness: Int = 0,
    val contrast: Int = 0,
    val saturation: Int = 0,
    /** Added later: profiles and backups without these fields read as off / 0. */
    val sharpening: String = "off",
    val deband: String = "off",
    val gamma: Int = 0,
    /** Synthetic film grain, after sharpening; older profiles read as off. */
    val filmGrain: String = "off",
    /** Edge-preserving GPU denoise on source pixels, before deband; older profiles read as off. */
    val denoise: String = "off",
    /** Separate downsampling control. "display" keeps the legacy display pipeline untouched. */
    val downscaler: String = "display",
    /** Suppress extrema outside neighbouring source samples (0..100%). */
    val antiring: Int = 0,
    /** MPV-style sigmoid sampling on supported separable/EWA kernel upscalers. */
    val sigmoid: Boolean = true,
    /** Edge-aware block-boundary smoothing on SDR input. */
    val deblock: String = "off",
    /** SSimSuperRes retains both original and upscaled RGB for the reconstruction. */
    val superResolution: Boolean = false,
    /** Colour cast correction as in MPV ([VideoImageCatalog.colorMatrix]); older profiles read as off. */
    val colorMatrix: String = "auto",
) {
    /**
     * A setting that runs a GPU stage is chosen. Anti-ringing, sigmoid and SSimSuperRes only
     * modify the scaler and do not count on their own.
     */
    fun hasProcessing(): Boolean = scaler != "bilinear" || downscaler != "display" ||
        sharpening != "off" || deband != "off" || filmGrain != "off" || denoise != "off" || deblock != "off" ||
        brightness != 0 || contrast != 0 || saturation != 0 || gamma != 0 || colorMatrix != "auto"

    /**
     * What the controls show. [enabled] is no user switch any more (as in MPV, a chosen setting
     * simply runs): options stored with the old master switch off read as nothing chosen, so
     * leftovers behind that switch cannot come back with the first change.
     */
    fun shown(): Media3ImageOptions = if (enabled) this else Media3ImageOptions()

    /** [enabled] follows the choices: the direct path stays in use while nothing is chosen. */
    fun withProcessingFromChoices(): Media3ImageOptions = copy(enabled = hasProcessing())

    fun normalized() = copy(
        scaler = scaler.takeIf { it in VideoImageCatalog.media3Scalers } ?: "bilinear",
        superResolution = superResolution && !scaler.startsWith("nnedi3") &&
            scaler !in VideoImageCatalog.mpvShaders.keys.intersect(
                setOf("fsr", "nis", "anime4k", "anime4k_denoise", "anime4k_m", "anime4k_denoise_m",
                    "fsrcnnx8", "fsrcnnx16", "artcnn16", "artcnn32", "artcnn16_ds", "artcnn16_dn",
                    "artcnn32_ds", "artcnn32_dn", "cunny_fast_ds", "cunny_faster_ds",
                    "cunny_fast_soft", "cunny_faster_soft", "cunny_veryfast_soft",
                    "cunny_fast_soft_q", "cunny_faster_soft_q", "cunny_veryfast_soft_q")) &&
            scaler != "bilinear",
        downscaler = downscaler.takeIf { it in VideoImageCatalog.media3Downscalers } ?: "display",
        antiring = antiring.coerceIn(0, 100),
        deblock = deblock.takeIf { it in VideoImageCatalog.strengths } ?: "off",
        colorMatrix = colorMatrix.takeIf { it in VideoImageCatalog.colorMatrix } ?: "auto",
        brightness = brightness.coerceIn(-20, 20), contrast = contrast.coerceIn(-20, 20),
        saturation = saturation.coerceIn(-20, 20),
        sharpening = sharpening.takeIf { it in VideoImageCatalog.media3Sharpening } ?: "off",
        deband = deband.takeIf { it in VideoImageCatalog.media3Deband } ?: "off",
        gamma = gamma.coerceIn(-20, 20),
        filmGrain = filmGrain.takeIf { it in VideoImageCatalog.strengths } ?: "off",
        denoise = denoise.takeIf { it in VideoImageCatalog.strengths } ?: "off",
    )
}

/** mpv `tscale` filters offered for picture smoothing (lightest first). */
internal val MPV_SMOOTHING_FILTERS = listOf("oversample", "sphinx", "linear", "mitchell", "catmull_rom")
