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
 * mpv's own smoothing ([blend], see [mpvSvpBlendWanted]) needs display-resample timing; it is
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
 * "mpv smoothing as fallback" ([com.ambient.tv.data.local.SvpOptions.blend]): mpv blends
 * neighbouring pictures (`interpolation`, `tscale=oversample`) while SVP is wanted for this
 * source ([svpWanted]: switched on, allowed and needed) but does not interpolate (overloaded,
 * bypassed, passing through or still starting). Only on GPU outputs and where the playback can
 * be re-timed to the display (no bitstream audio, no live stream). mpv blends to the display
 * rate, so not with a lower SVP target ([svpFullRate] false, e.g. "at most 30 fps" on 60 Hz,
 * where the TV's own smoothing is meant to take the rest).
 */
internal fun mpvSvpBlendWanted(
    blend: Boolean,
    svpWanted: Boolean,
    svpInterpolating: Boolean,
    gpuOutput: Boolean,
    encodedAudio: Boolean,
    liveStream: Boolean,
    svpFullRate: Boolean = true,
): Boolean = blend && svpWanted && svpFullRate && !svpInterpolating && gpuOutput && !encodedAudio && !liveStream

/** Seconds of "SVP not interpolating" before mpv's smoothing steps in (in ms). */
internal const val MPV_BLEND_SETTLE_MS = 2_000L
