package com.ambient.tv.ui.player.backend

import kotlin.math.abs

private fun validTargetFrameRate(value: Double?): Double? =
    value?.takeIf { it.isFinite() && it > 0.0 }

/**
 * Nominal output cadence before playback speed is applied. SVP's live target is authoritative;
 * display Hz and a merely selected interpolation option are not video frame rates. Running
 * smoothing (mpv interpolation) is the exception: it presents a blended picture on every
 * vsync, so [smoothingFps] (the display rate, only passed while it runs) is the cadence.
 *
 * MPV's estimated-vf-fps describes filter timestamps, not presented frames. For automatic
 * deinterlacing/IVTC it can identify a known cadence, but must not lower the target to an
 * arbitrary measured rate when decoding falls behind or a seek unsettles the estimate.
 * See https://github.com/mpv-player/mpv/blob/master/DOCS/man/input.rst.
 */
internal fun mpvTargetVideoFps(
    sourceFps: Double?,
    filteredFps: Double?,
    svpActive: Boolean,
    svpTargetFps: Double?,
    deinterlaceEnabled: Boolean,
    deinterlaceAutomatic: Boolean,
    deinterlaceFilter: String,
    deinterlaceSingleRate: Boolean,
    smoothingFps: Double? = null,
): Double? {
    if (svpActive) return validTargetFrameRate(svpTargetFps)
    validTargetFrameRate(smoothingFps)?.let { return it }
    val source = validTargetFrameRate(sourceFps) ?: return null
    if (!deinterlaceEnabled) return source

    if (deinterlaceFilter == "ivtc") {
        return matchingFilterCadence(filteredFps, source, source * 0.8)
    }
    val nominal = mpvDeinterlacedFps(source, true, deinterlaceFilter, deinterlaceSingleRate)
        ?.let(::validTargetFrameRate) ?: return null
    // A single-rate method retains its cadence even when Auto bypasses progressive input.
    if (!deinterlaceAutomatic || nominal == source) return nominal
    return matchingFilterCadence(filteredFps, source, nominal)
}

/** Allow timestamp quantization without presenting a transient slowdown as a new target. */
private fun matchingFilterCadence(filteredFps: Double?, vararg candidates: Double): Double? {
    val filtered = validTargetFrameRate(filteredFps) ?: return null
    return candidates.filter { it.isFinite() && it > 0.0 }
        .minByOrNull { abs(filtered - it) / it }
        ?.takeIf { abs(filtered - it) / it <= 0.02 }
}

/**
 * VLC exposes the track rate, but no live interlace flag or filter-output cadence here.
 * Its software deinterlacer maps the Auto method to X (one output per input); an explicit
 * double-rate method doubles only when forced on. Auto activation and IVTC remain unknown.
 * See https://github.com/videolan/vlc/blob/master/modules/video_filter/deinterlace/deinterlace.c.
 */
internal fun vlcTargetVideoFps(
    sourceFps: Double?,
    svpActive: Boolean,
    svpTargetFps: Double?,
    deinterlaceMode: String,
    deinterlaceFilter: String,
): Double? {
    if (svpActive) return validTargetFrameRate(svpTargetFps)
    val source = validTargetFrameRate(sourceFps) ?: return null
    if (deinterlaceMode == "off") return source
    if (deinterlaceMode != "on" && deinterlaceMode != "auto") return null
    return when (deinterlaceFilter) {
        "auto", "discard", "mean", "blend", "x", "yadif" -> source
        "bob", "linear", "yadif2x", "phosphor" ->
            if (deinterlaceMode == "on") validTargetFrameRate(source * 2.0) else null
        else -> null
    }
}

/**
 * Missed vsyncs while smoothing runs, cumulative: mpv's delayed presentations plus dropped
 * source pictures converted to the vsyncs they would have filled (24 → 60: one is 2.5).
 * Null when neither counter is known.
 */
internal fun mpvSmoothingMissedVsyncs(delayed: Long?, dropped: Long?, sourceFps: Double?, displayFps: Double?): Long? {
    val ratio = if (sourceFps != null && displayFps != null && sourceFps.isFinite() && displayFps.isFinite() &&
        sourceFps > 0.0 && displayFps > 0.0) displayFps / sourceFps else 1.0
    if (delayed == null && dropped == null) return null
    return (delayed ?: 0L).coerceAtLeast(0L) + kotlin.math.round((dropped ?: 0L).coerceAtLeast(0L) * ratio).toLong()
}
