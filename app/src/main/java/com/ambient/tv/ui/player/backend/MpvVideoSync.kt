package com.ambient.tv.ui.player.backend

/**
 * Kodi's "Sync playback to display" for mpv: `video-sync=display-resample` times frames to
 * the display refresh rate and resamples audio to keep it in sync.
 *
 * Only on mpv GPU outputs: the Android EGL/Vulkan contexts get the real refresh rate through
 * `display-fps-override` (see MpvPlaybackEngine.displayRefreshRateChanged); mediacodec_embed
 * (direct surface) presents through MediaCodec timestamps and has no mpv vsync timing.
 * Never with passthrough (a bitstream cannot be resampled), SVP (it re-times frames
 * itself), or a live stream (which may use variable FPS and must not retime playback).
 * mpv's own smoothing ([blend], see [mpvSmoothingWanted]) needs display-resample timing; it is
 * only on where these limits hold and SVP is not interpolating.
 */
internal fun mpvVideoSync(
    syncToDisplay: Boolean,
    gpuOutput: Boolean,
    encodedAudio: Boolean,
    svpActive: Boolean,
    liveStream: Boolean = false,
    blend: Boolean = false,
): String = if (gpuOutput && !encodedAudio && !liveStream && (blend || syncToDisplay && !svpActive)) "display-resample" else "audio"

/**
 * mpv picture smoothing ([com.ambient.tv.data.local.MpvImageOptions.smoothing]) right now: mpv
 * blends neighbouring pictures (`interpolation`, `tscale` = oversample or mitchell). Only on GPU outputs and
 * where playback can be re-timed to the display (no bitstream audio, no live stream).
 * - Without SVP ([svpSelected] false): whenever the source is slower than the display.
 * - With SVP: only while SVP is needed for this source ([svpNeeded]) but does not interpolate
 *   (overloaded, bypassed, passing through or starting), and only with the display-rate target
 *   ([svpFullRate]; with e.g. "at most 30 fps" the TV is meant to smooth the rest).
 */
internal fun mpvSmoothingWanted(
    smoothing: Boolean,
    svpSelected: Boolean,
    svpNeeded: Boolean,
    svpInterpolating: Boolean,
    sourceBelowDisplay: Boolean,
    gpuOutput: Boolean,
    encodedAudio: Boolean,
    liveStream: Boolean,
    svpFullRate: Boolean = true,
): Boolean = smoothing && gpuOutput && !encodedAudio && !liveStream &&
    if (svpSelected) svpNeeded && svpFullRate && !svpInterpolating else sourceBelowDisplay

/** What picture smoothing does right now (panel status). */
enum class MpvSmoothingState { OFF, SVP_SELECTED, NO_GPU, LIVE, PASSTHROUGH, STARTING, RATES_MATCH, RUNNING }

/**
 * Smoothing and SVP are either/or: with SVP selected, smoothing stays off. Otherwise it runs
 * ([applied]) or names what holds it: no GPU output, live TV, bitstream audio, rates not known
 * yet, or a source that already matches the display.
 */
internal fun mpvSmoothingState(
    smoothing: Boolean, svpSelected: Boolean, gpuOutput: Boolean, liveStream: Boolean,
    encodedAudio: Boolean, applied: Boolean, source: Double?, display: Double?,
): MpvSmoothingState = when {
    !smoothing -> MpvSmoothingState.OFF
    svpSelected -> MpvSmoothingState.SVP_SELECTED
    !gpuOutput -> MpvSmoothingState.NO_GPU
    liveStream -> MpvSmoothingState.LIVE
    encodedAudio -> MpvSmoothingState.PASSTHROUGH
    applied -> MpvSmoothingState.RUNNING
    source == null || display == null || source <= 0.0 -> MpvSmoothingState.STARTING
    else -> MpvSmoothingState.RATES_MATCH
}

/** With SVP: time without SVP interpolation before mpv's smoothing steps in (ms). */
internal const val MPV_BLEND_SETTLE_MS = 2_000L

/** mpv's smoothing blends to the display rate, so with the "display" target the display keeps its rate. */
internal fun mpvSmoothingKeepsDisplayRate(o: com.ambient.tv.data.local.MpvImageOptions, liveStream: Boolean, audioOnly: Boolean): Boolean =
    o.smoothing && o.smoothingTarget in setOf("display", "max60") && !liveStream && !audioOnly

/** Highest display rate the smoothing target allows: 60 Hz with "max60", else none. */
internal fun mpvSmoothingDisplayRateCap(o: com.ambient.tv.data.local.MpvImageOptions, liveStream: Boolean, audioOnly: Boolean): Float? =
    if (o.smoothing && o.smoothingTarget == "max60" && !liveStream && !audioOnly) 60f else null

/** Display rate per content frame that mpv's smoothing asks for: 2 with the "double" target, else 1. */
internal fun mpvSmoothingDisplayRateMultiplier(o: com.ambient.tv.data.local.MpvImageOptions, liveStream: Boolean, audioOnly: Boolean): Float =
    if (o.smoothing && o.smoothingTarget == "double" && !liveStream && !audioOnly) 2f else 1f

/**
 * `hwdec-extra-frames` for the pooled Vulkan decoder with mpv smoothing configured. Its surface
 * pool is sized when the decoder opens, while smoothing is switched on later by its watch; mpv
 * warns that the pool may then be too small for gpu-next's mixing window. This mirrors mpv's own
 * automatic value with interpolation already on: 2·(2 + 2·ceil(radius)) − 1 referenced frames
 * plus 3 in flight (libplacebo counts the kernel radius before blur, so Sphinx counts as 2).
 * Null leaves mpv's automatic value: no smoothing, another output, or a MediaCodec decoder
 * (also its copy variants), which keeps no such pool.
 */
internal fun mpvSmoothingExtraFrames(hwdec: String, vulkanOutput: Boolean, o: com.ambient.tv.data.local.MpvImageOptions): Int? {
    val options = o.normalized()
    if (!options.smoothing || !vulkanOutput) return null
    if (hwdec.split(',').firstOrNull()?.trim() != "vulkan") return null
    val radius = if (options.smoothingFilter in setOf("oversample", "linear")) 1 else 2
    return 2 * (2 + 2 * radius) - 1 + 3
}

/**
 * `tscale-blur` for the smoothing filter: Sphinx runs narrowed to 0.65 (it then mixes only the two
 * nearest pictures, crisp edges for animation); every other filter keeps its own default (0).
 */
internal fun mpvSmoothingBlur(filter: String): String = if (filter == "sphinx") "0.65" else "0"

/** `interpolation-threshold`: mpv's default 1 % leaves nearly matching rates alone; -1 always blends. */
internal fun mpvSmoothingThreshold(o: com.ambient.tv.data.local.MpvImageOptions): String =
    if (o.smoothingAlways) "-1" else "0.01"
