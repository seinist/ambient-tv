package com.ambient.tv.ui.player.backend

import com.ambient.tv.data.local.SvpOptions
import android.content.Context
import android.hardware.display.DisplayManager
import android.view.Display
import com.ambient.tv.ui.player.performanceProfile
import com.ambient.tv.ui.player.videoImagePreferences

/** Global SVP switch, performance mode, an explicit choice under Auto and the native filter must all agree. */
internal fun svpAllowed(context: Context): Boolean {
    val preferences = videoImagePreferences(context)
    val profile = performanceProfile(context)
    return preferences.svpAvailable &&
        svpModeAllowsInterpolation(profile.playbackMode, profile.allowSvpInterpolation, preferences.svpExplicitChoice) &&
        SvpNative.isEnabledAndAvailable()
}

/**
 * Maximum runs a configured SVP mode. Auto (not low-end) runs it only after the user picked an
 * SVP mode in an SVP menu: a stored legacy value (old "auto" → light) used to start
 * interpolation by itself, forced copy-back and kept display-mode matching on the desktop rate.
 */
internal fun svpModeAllowsInterpolation(
    playbackMode: com.ambient.tv.ui.performance.PerformanceMode,
    profileAllows: Boolean,
    explicitChoice: Boolean,
): Boolean = profileAllows && (playbackMode == com.ambient.tv.ui.performance.PerformanceMode.MAXIMUM || explicitChoice)

internal fun svpDisplayFps(context: Context): Double? =
    context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
        ?.refreshRate?.toDouble()?.takeIf { it.isFinite() && it in 5.0..120.0 }

/** Native preset number. Stored "auto" is normalized to light before it gets here. */
internal fun svpPreset(mode: String): Int = when (mode) {
    "auto", "light" -> 1
    "balanced" -> 2
    "quality" -> 3
    "adaptive" -> 4
    else -> 0
}

internal fun svpTargetChanged(mode: String, before: Double?, after: Double?): Boolean =
    mode != "off" && if (before == null || after == null) before != after else kotlin.math.abs(before - after) > 0.01

/** Why SVP is not interpolating right now. Availability reasons come first. */
enum class SvpInactiveReason(val unavailable: Boolean) {
    /** The current engine/output has no SVP filter (Media3, MPV direct output, VLC without SVP). */
    ENGINE(true),
    /** Only "Maximum performance" runs SVP. */
    PERFORMANCE_MODE(true),
    /** The native library could not be loaded on this device. */
    LIBRARY(true),
    HDR(true),
    /** Source larger than the configured resolution limit. */
    RESOLUTION(false),
    /** Source above 30 fps while "film only" is set. */
    SOURCE_RATE_LIMIT(false),
    /** No constant source rate known yet (or outside 5..120 fps / more than 5x). */
    SOURCE_RATE_UNKNOWN(false),
    DISPLAY_RATE_UNKNOWN(false),
    /** Source already at or above the target rate. */
    NOT_NEEDED(false),
    /** Frames are passed through: 10-bit, interlaced, unsupported pixel format. */
    FORMAT(false),
    /** Frames are passed through: variable frame rate or timestamp gap. */
    TIMING(false),
    /** The filter is configured but produced no interpolated frames (VLC) or failed. */
    PASSTHROUGH(false),
    /** Planned; the filter is being attached. */
    STARTING(false),
    /** Too slow on this device; removed for this session. */
    OVERLOAD(false),
}

/** Decision before the filter is attached. */
internal sealed interface SvpDecision {
    data class Run(val source: Double, val target: Double) : SvpDecision
    data class Skip(val reason: SvpInactiveReason) : SvpDecision
}

private const val SVP_FILM_MAX_FPS = 30.5
/** Tolerance for codec padding such as 1920x1088. */
private const val SVP_SIZE_SLACK = 16

internal fun svpMaxWidth(maxHeight: Int): Int = when (maxHeight) { 720 -> 1280; 2160 -> 3840; else -> 1920 }

internal fun svpWithinResolution(width: Int?, height: Int?, options: SvpOptions): Boolean {
    val o = options.normalized()
    if (width == null || height == null || width <= 0 || height <= 0) return true
    return width <= svpMaxWidth(o.maxHeight) + SVP_SIZE_SLACK && height <= o.maxHeight + SVP_SIZE_SLACK
}

/**
 * The static part of the decision: unknown / VFR / too large / filtered sources stay unfiltered.
 * No guessed source rate.
 */
internal fun svpDecision(
    sourceFps: Double?,
    displayFps: Double?,
    options: SvpOptions = SvpOptions(),
    width: Int? = null,
    height: Int? = null,
): SvpDecision {
    val o = options.normalized()
    val source = sourceFps?.takeIf { it.isFinite() && it in 5.0..120.0 }
        ?: return SvpDecision.Skip(SvpInactiveReason.SOURCE_RATE_UNKNOWN)
    if (o.filmOnly && source > SVP_FILM_MAX_FPS) return SvpDecision.Skip(SvpInactiveReason.SOURCE_RATE_LIMIT)
    if (!svpWithinResolution(width, height, o)) return SvpDecision.Skip(SvpInactiveReason.RESOLUTION)
    val target = svpOutputFps(displayFps, o)?.takeIf { it.isFinite() && it in 5.0..120.0 }
        ?: return SvpDecision.Skip(SvpInactiveReason.DISPLAY_RATE_UNKNOWN)
    if (target <= source * 1.01) return SvpDecision.Skip(SvpInactiveReason.NOT_NEEDED)
    if (target / source > 5.0) return SvpDecision.Skip(SvpInactiveReason.SOURCE_RATE_UNKNOWN)
    return SvpDecision.Run(source, target)
}

internal fun mpvSvpFilter(
    mode: String,
    sourceFps: Double?,
    displayFps: Double?,
    options: SvpOptions = SvpOptions(),
    width: Int? = null,
    height: Int? = null,
    hardwareResident: Boolean = false,
    /** [SvpOptions.seamless] as the native filter may apply it now (see [svpSeamlessLevel]). */
    seamless: Int = 0,
    /** [SvpOptions.parallel] where the native filter knows it. */
    parallel: Boolean = false,
    /** [SvpOptions.codecVectors] where the native libraries know it. */
    codecVectors: Boolean = false,
    /** [SvpOptions.gpuMotion] where the native filter knows it; it takes precedence over [parallel]. */
    gpuMotion: Boolean = false,
    /** The native filter and engine know [SvpOptions.frameMode] / [SvpOptions.sceneBlend] (copying path). */
    frameModeSupported: Boolean = false,
    /** The native filter also times the GPU-resident route ([SvpOptions.frameModeResident]). */
    frameModeResidentSupported: Boolean = false,
): String? {
    if (mode !in setOf("auto", "light", "balanced", "quality", "adaptive")) return null
    val run = svpDecision(sourceFps, displayFps, options, width, height) as? SvpDecision.Run ?: return null
    val resident = hardwareResident && svpResidentRequested(options, width, height)
    // Before ":hwresident=1", which the HDR scene pass expects at the end of a resident filter.
    return "ambientsvp=source=${run.source}:fps=${run.target}:preset=${svpPreset(mode)}:${svpNativeOptions(options, ":")}" +
        svpFrameModeOptions(options, ":", if (resident) frameModeResidentSupported else frameModeSupported, resident) +
        (if (resident) ":hwresident=1" else "") +
        (if (seamless in 1..3) ":seamless=$seamless" else "") +
        (if (gpuMotion) ":gpumotion=1" else if (parallel) ":parallel=1" else "") +
        if (codecVectors) ":codecmv=1" else ""
}

/**
 * `frames` / `sceneblend` for the native filter: only non-default values, so the former option
 * string (and an older filter) stays untouched. [supported]: the route that runs knows them.
 * The GPU-resident route ([resident]) only takes `frames`, and only with the experimental switch
 * [SvpOptions.frameModeResident]; it has no scene-cut blending.
 */
internal fun svpFrameModeOptions(options: SvpOptions, separator: String, supported: Boolean, resident: Boolean = false): String {
    val o = options.normalized()
    if (!supported || (resident && !o.frameModeResident)) return ""
    return (if (o.frameMode != 0) "${separator}frames=${o.frameMode}" else "") +
        if (o.sceneBlend && !resident) "${separator}sceneblend=1" else ""
}

/**
 * libavcodec options for [SvpOptions.codecVectors]: H.264 up to this height leaves MediaCodec
 * and exports its motion vectors. Software decoding is capped at 1080p; empty when off, and
 * when the GPU motion search ([gpuMotionSupported] and on) replaces the CPU search they seed.
 */
internal fun mpvCodecVectorDecoderOptions(svpMode: String, options: SvpOptions, nativeSupported: Boolean,
                                          svpResident: Boolean, gpuMotionSupported: Boolean = false): String {
    val o = options.normalized()
    if (!nativeSupported || svpResident || com.ambient.tv.data.local.normalizeSvpMode(svpMode) == "off" || !o.codecVectors ||
        (o.gpuMotion && gpuMotionSupported)) return ""
    return "flags2=+export_mvs,h264_sw_max_height=${minOf(o.maxHeight, 1080)}"
}

/**
 * The seamless level the filter gets. The native filter must know the option; a live or
 * unseekable stream cannot be restarted at the attach point, and holding its video there
 * would let the audio run ahead, so it keeps the old start.
 */
internal fun svpSeamlessLevel(
    options: SvpOptions,
    nativeSupported: Boolean,
    restartable: Boolean,
    /** The filter also knows 3 (warm-up behind originals); otherwise 3 runs as 2. */
    warmSupported: Boolean = false,
): Int {
    if (!nativeSupported || !restartable) return 0
    val level = options.normalized().seamless
    return if (level == 3 && !warmSupported) 2 else level
}

/**
 * Whether [filter] holds the first picture after its creation: 1 and 2, and 3 on the resident
 * Vulkan path, which has no warm-up behind originals. 3 on the host path never holds.
 */
internal fun svpSeamlessHolds(filter: String): Boolean =
    when (Regex(":seamless=(\\d)").find(filter)?.groupValues?.get(1)) {
        "1", "2" -> true
        "3" -> ":hwresident=1" in filter
        else -> false
    }

/**
 * A seamless filter holds the first picture until SVP delivers. That only hides the start
 * when the player is waiting for video anyway: before its first picture or during a seek.
 * Attached in running playback it needs a restart at the current position.
 */
internal fun svpSeamlessNeedsRestart(before: String?, after: String?, awaitingStart: Boolean, seeking: Boolean): Boolean =
    after != null && after != before && svpSeamlessHolds(after) && !awaitingStart && !seeking

/**
 * Integer display divisors preserve display cadence, including fractional refresh rates.
 * "At most 60" picks the smallest divisor that brings 100/120/144 Hz down to <= 60 fps, "at most
 * 30" the one that brings 50/60 Hz down to 25/30 fps (and 120 Hz to 30).
 */
internal fun svpOutputFps(displayFps: Double?, options: SvpOptions): Double? {
    val display = displayFps?.takeIf { it.isFinite() && it in 5.0..120.0 } ?: return null
    val divisor = when (options.normalized().rateDivisor) {
        2 -> 2
        3 -> generateSequence(1) { it + 1 }.first { display / it <= 60.5 }
        4 -> generateSequence(1) { it + 1 }.first { display / it <= 30.5 }
        else -> 1
    }
    return display / divisor
}

internal fun svpNativeOptions(options: SvpOptions, separator: String): String {
    val o = options.normalized()
    return listOf("backend=${o.backend}", "threads=${o.threads}", "artifacts=${o.artifacts}",
        "scene=${o.scene}", "algo=${o.algorithm}", "block=${o.block}", "overlap=${o.overlap}",
        "pel=${o.pel}", "search=${o.search}").joinToString(separator)
}

/** The independent resident algorithm supports SDR8 and verified high-depth/1080p.
 * Dynamic HDR and Dolby Vision require a compatible metadata-aware renderer.
 * An explicit CPU backend must never be overridden by the transport choice.
 * Unknown sizes are checked again by the native decoder before importing. */
internal fun svpStaticHdrResident(source: com.ambient.tv.ui.player.HdrStandard?): Boolean =
    source == com.ambient.tv.ui.player.HdrStandard.HDR10 || source == com.ambient.tv.ui.player.HdrStandard.HLG

/** Dynamic metadata must reach the renderer in the original decoded
 * Vulkan frames; the opaque MediaCodec RGB route cannot guarantee it. */
internal fun svpMpvHdrResident(source: com.ambient.tv.ui.player.HdrStandard?, decoder: String): Boolean =
    svpStaticHdrResident(source) || decoder == "vulkan" &&
        (source == com.ambient.tv.ui.player.HdrStandard.HDR10_PLUS ||
            source == com.ambient.tv.ui.player.HdrStandard.DOLBY_VISION)

internal fun svpResidentRequested(options: SvpOptions, width: Int? = null, height: Int? = null): Boolean =
    options.hardwareResident && options.normalized().backend != 1 &&
        (width == null || width in 32..(if (options.hdrTwoPass && options.maxHeight == 2160) 3840 else 1920)) &&
        (height == null || height in 32..(if (options.hdrTwoPass && options.maxHeight == 2160) 2160 else 1080))

/** Probe and recovery must use the same cheap analysis, even with explicit quality overrides. */
internal fun svpProbeOptions(options: SvpOptions): SvpOptions = SvpOptions(
    rateDivisor = options.rateDivisor, backend = options.backend, threads = options.threads,
    maxHeight = options.maxHeight, filmOnly = options.filmOnly, hardwareResident = options.hardwareResident,
    copyBackChosen = options.copyBackChosen, hdrTwoPass = options.hdrTwoPass,
    seamless = options.seamless, priority = options.priority, parallel = options.parallel,
    codecVectors = options.codecVectors, gpuMotion = options.gpuMotion, blend = options.blend,
    // Picture timing, not analysis: the probe must not show a different cadence than the final run.
    frameMode = options.frameMode, sceneBlend = options.sceneBlend, frameModeResident = options.frameModeResident,
).normalized()

/**
 * plex-svp metadata. `bypass` is the engine's own reason (1 overload, 2 runtime gate, 3 engine
 * error); `passthrough` is the adapter's reason for handing frames through unchanged.
 */
internal object SvpNativeReason {
    const val BYPASS_OVERLOAD = 1
    const val BYPASS_GATE = 2
    const val PASSTHROUGH_FORMAT = 1
    const val PASSTHROUGH_UNAVAILABLE = 2
    const val PASSTHROUGH_TIMING = 3
    const val PASSTHROUGH_ERROR = 4
    const val PASSTHROUGH_STARTING = 5
}

/** Adapter/engine signals turned into an inactive reason; null while interpolating. */
internal fun svpRuntimeReason(bypass: Int, passthrough: Int): SvpInactiveReason? = when {
    bypass == SvpNativeReason.BYPASS_OVERLOAD -> SvpInactiveReason.OVERLOAD
    passthrough == SvpNativeReason.PASSTHROUGH_FORMAT -> SvpInactiveReason.FORMAT
    passthrough == SvpNativeReason.PASSTHROUGH_TIMING -> SvpInactiveReason.TIMING
    passthrough == SvpNativeReason.PASSTHROUGH_STARTING -> SvpInactiveReason.STARTING
    passthrough != 0 -> SvpInactiveReason.PASSTHROUGH
    bypass == SvpNativeReason.BYPASS_GATE -> SvpInactiveReason.PERFORMANCE_MODE
    bypass != 0 -> SvpInactiveReason.PASSTHROUGH
    else -> null
}

/**
 * MPV: whether display-mode matching must keep the refresh rate for SVP. Until the filter
 * decision is made for the loaded file, an SVP that can still run counts as intended,
 * otherwise a 24 Hz switch would make SVP unnecessary before it starts. Afterwards only a
 * filter that is in the chain counts, and not when it permanently passes frames through
 * (unsupported format, overload). A timing gap is transient and must not switch modes.
 * SVP chosen during playback after matching already switched to the source rate also counts,
 * so the display returns to the desktop rate and the filter can start.
 */
internal fun mpvSvpInterpolationIntended(
    modeOn: Boolean,
    overloaded: Boolean,
    hdr: Boolean,
    decided: Boolean,
    inChain: Boolean,
    runtimeReason: SvpInactiveReason?,
    /** Decided, but skipped only because the display already runs at the source rate. */
    waitingForDisplayRate: Boolean = false,
): Boolean = when {
    !modeOn || overloaded || hdr -> false
    !decided || waitingForDisplayRate -> true
    else -> inChain && runtimeReason != SvpInactiveReason.FORMAT && runtimeReason != SvpInactiveReason.OVERLOAD
}

/** Rates closer than this (relative) are the same cadence; mpv and Android report e.g. 59.94 vs 59.94006. */
internal const val SVP_RATE_HOLD_TOLERANCE = 0.0005

private fun svpFilterParams(filter: String): Map<String, String>? {
    val body = filter.removePrefix("ambientsvp=").takeIf { it != filter } ?: return null
    return body.split(':').associate { part ->
        val i = part.indexOf('=')
        if (i < 0) part to "" else part.substring(0, i) to part.substring(i + 1)
    }
}

/**
 * Which plex-svp filter to keep in the chain. Replacing the filter destroys its engine, so the
 * next frames run without interpolation until a new one has warmed up: visible as a stutter.
 *
 * [held] stays attached while the plan only *looks* different because its inputs are briefly
 * unknown ([inputsTransient]: seeking, no video params/geometry/rate yet), or because the same
 * source or display rate was read through another path with a rounding difference. A real
 * change (preset, options, other cadence, HDR detected, SVP turned off) uses [fresh].
 */
internal fun mpvSvpHeldFilter(held: String?, fresh: String?, inputsTransient: Boolean): String? {
    if (held == null || fresh == held) return fresh
    if (fresh == null) return if (inputsTransient) held else null
    val a = svpFilterParams(held) ?: return fresh
    val b = svpFilterParams(fresh) ?: return fresh
    for (key in a.keys + b.keys) {
        val x = a[key]
        val y = b[key]
        if (x == y) continue
        when (key) {
            "source", "fps" -> {
                val xd = x?.toDoubleOrNull() ?: return fresh
                val yd = y?.toDoubleOrNull() ?: return fresh
                if (kotlin.math.abs(xd - yd) > maxOf(xd, yd) * SVP_RATE_HOLD_TOLERANCE) return fresh
            }
            // Resident admission without known geometry is provisional; keep the running transport.
            "hwresident" -> if (!inputsTransient) return fresh
            else -> return fresh
        }
    }
    return held
}

/**
 * Process-wide SVP knowledge that outlives one player: the next episode, a NextUp start or
 * "next" builds a new MPV instance. A quality preset that already held for the same cadence,
 * size and probe options starts directly at quality instead of light-then-swap (each swap
 * rebuilds the filter and warms up again). Overload handling still applies and forgets it.
 */
internal object SvpSessionMemory {
    private val qualityPassed = java.util.Collections.synchronizedSet(LinkedHashSet<String>())

    fun qualityKey(frameTransport: String, options: SvpOptions, sourceFps: Double?, targetFps: Double?,
                   width: Int?, height: Int?): String? {
        val source = sourceFps?.takeIf { it.isFinite() && it > 0.0 } ?: return null
        val target = targetFps?.takeIf { it.isFinite() && it > 0.0 } ?: return null
        val w = width?.takeIf { it > 0 } ?: return null
        val h = height?.takeIf { it > 0 } ?: return null
        return "$frameTransport|${svpProbeOptions(options)}|${"%.2f".format(java.util.Locale.ROOT, source)}" +
            "|${"%.2f".format(java.util.Locale.ROOT, target)}|${w}x$h"
    }

    fun qualityHeld(key: String?): Boolean = key != null && key in qualityPassed

    /** Verdicts kept across app starts (seamless start only): newline-separated keys, newest last. */
    fun storedKeys(stored: String): List<String> = stored.split('\n').filter(String::isNotBlank)
    fun storedWith(stored: String, key: String): String = (storedKeys(stored) - key + key).takeLast(32).joinToString("\n")
    fun storedWithout(stored: String, key: String): String = (storedKeys(stored) - key).joinToString("\n")
    fun rememberQuality(key: String?) {
        if (key == null) return
        synchronized(qualityPassed) {
            if (qualityPassed.size >= 32) qualityPassed.remove(qualityPassed.first())
            qualityPassed.add(key)
        }
    }
    fun forgetQuality(key: String?) { if (key != null) qualityPassed.remove(key) }

    internal fun resetForTest() { qualityPassed.clear() }
}

/**
 * Diagnostics: pairs the request of a start or seek with mpv's playback restart, so the log
 * can say how long the player waited for its first picture.
 */
internal class SvpRestartMarks(private val now: () -> Long = { android.os.SystemClock.elapsedRealtime() }) {
    data class Mark(val kind: String, val waitMs: Long, val restartedAtMs: Long)
    private var requestedAtMs = 0L
    private var requestedKind: String? = null

    /** The first request of a burst counts: repeated seeks before a restart are one wait. */
    @Synchronized fun requested(kind: String) {
        if (requestedKind == null) { requestedAtMs = now(); requestedKind = kind }
    }

    /** [fallbackKind] names a restart nobody announced here (the file's own start). */
    @Synchronized fun restarted(atMs: Long, fallbackKind: String): Mark {
        val mark = Mark(requestedKind ?: fallbackKind, if (requestedKind == null) -1L else atMs - requestedAtMs, atMs)
        requestedKind = null
        return mark
    }
}
