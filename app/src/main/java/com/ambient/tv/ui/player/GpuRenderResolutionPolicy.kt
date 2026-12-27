package com.ambient.tv.ui.player

import com.ambient.tv.data.local.AppPreferences

/**
 * Whether a GPU video output (mpv vo=gpu/gpu-next, VLC libplacebo/GL tone mapping) renders its
 * buffer at the physical HDMI mode (e.g. 4K behind a 1080p TV desktop) or at the logical window
 * size. A 4K buffer costs 4× the shader work, a 4K FP16/10-bit swapchain and usually CLIENT
 * (GPU) composition in SurfaceFlinger; those dropped frames on TVs even without filters.
 *
 * - [AppPreferences.GPU_RENDER_PANEL]: always physical.
 * - [AppPreferences.GPU_RENDER_UI]: follows the UI render buffer; the display/HWC scales.
 * - [AppPreferences.GPU_RENDER_VIDEO]: the source's own resolution, at most the physical one;
 *   filters run there and the display/TV scaler does the upscaling.
 * - Auto: MPV and VLC Vulkan use physical output. Other GPU paths use physical output on capable
 *   devices with selected image processing. MPV OpenGL also permits a deliberately selected
 *   upscaler to request physical output on low-end devices. Otherwise Auto follows the logical
 *   window resolution, except that a low-end device draws a plain 4K source at its own size
 *   ([mpvLowEndAutoFollowsVideo]). Direct MediaCodec output keeps its native plane.
 *
 * [gpuOutput] false (direct MediaCodec/Android surface) never fixes the buffer size.
 */
internal fun gpuRenderAtPanelResolution(
    key: String,
    gpuOutput: Boolean,
    lowEndDevice: Boolean,
    userImageProcessing: Boolean,
    preferPanelInAuto: Boolean = false,
    // Known GPU firmware failure: Auto stays at window resolution; explicit Panel still wins.
    conservativeAuto: Boolean = false,
): Boolean = gpuOutput && when (key) {
    AppPreferences.GPU_RENDER_PANEL -> true
    AppPreferences.GPU_RENDER_UI, AppPreferences.GPU_RENDER_VIDEO -> false
    else -> !conservativeAuto && (preferPanelInAuto || (!lowEndDevice && userImageProcessing))
}

/**
 * Auto on a low-end GPU keeps the UI buffer, 1080p on most 4K TVs. For a 4K source that meant
 * averaging 4K down to 1080p on the GPU (Mali-G57: Mitchell 20 ms, deband 28 ms per frame) and
 * letting the TV scale it back up: much work for 1080p detail. With nothing heavy selected
 * ([lowEndPlainOutput]: no shaders, chosen processing or SVP; SDR or HDR passthrough) the buffer
 * follows the source instead, at most the panel, and the picture is drawn 1:1 (single pass,
 * #812). Deband is skipped for such sources ([com.ambient.tv.ui.player.backend.mpvDebandPlan]).
 * Below 4K nothing changes: upscaling stays with the TV.
 */
internal fun mpvLowEndAutoFollowsVideo(
    key: String,
    gpuOutput: Boolean,
    atPanel: Boolean,
    lowEndPlainOutput: Boolean,
    sourceWidth: Int,
    sourceHeight: Int,
): Boolean = gpuOutput && !atPanel && lowEndPlainOutput && key == AppPreferences.GPU_RENDER_AUTO &&
    com.ambient.tv.ui.player.backend.largeVideoSource(sourceWidth, sourceHeight)

/** MPV's buffer target: [gpuRenderTargetMode], or the source size for [mpvLowEndAutoFollowsVideo]. */
internal fun mpvRenderTargetMode(
    key: String,
    gpuOutput: Boolean,
    atPanel: Boolean,
    lowEndPlainOutput: Boolean,
    sourceSize: Pair<Int, Int>?,
): VideoRenderTargetMode =
    if (mpvLowEndAutoFollowsVideo(key, gpuOutput, atPanel, lowEndPlainOutput, sourceSize?.first ?: 0, sourceSize?.second ?: 0)) {
        VideoRenderTargetMode.VIDEO
    } else {
        gpuRenderTargetMode(key, gpuOutput, atPanel, followsVideoSize = true)
    }

/** A UI-only resolution preference must not silently lower Auto's original video target. */
internal fun gpuRenderTargetMode(
    resolutionKey: String,
    gpuOutput: Boolean,
    atDisplayResolution: Boolean,
    /** Only an engine that reports its source size can follow it; the others keep the window size. */
    followsVideoSize: Boolean = false,
): VideoRenderTargetMode = when {
    !gpuOutput || resolutionKey == AppPreferences.GPU_RENDER_UI -> VideoRenderTargetMode.UI
    resolutionKey == AppPreferences.GPU_RENDER_VIDEO ->
        if (followsVideoSize) VideoRenderTargetMode.VIDEO else VideoRenderTargetMode.WINDOW
    atDisplayResolution -> VideoRenderTargetMode.DISPLAY
    else -> VideoRenderTargetMode.WINDOW
}

/**
 * A deliberately selected MPV OpenGL scaler needs a real GPU output target. On low-end devices
 * Render Resolution=Auto previously always kept the 1080p UI buffer even if a user explicitly
 * selected NNEDI/RAVU/FSR or another upscaler to render 1080p sources at a 4K HDMI mode.
 * Respect an explicit UI target, but let an explicit upscale choice opt out of the automatic
 * low-end cap. The frame-drop watchdog still handles devices unable to sustain that work.
 */
internal fun mpvExplicitUpscalerRequestsPanel(options: com.ambient.tv.data.local.MpvImageOptions): Boolean {
    val scaler = options.normalized().scaler
    return scaler != com.ambient.tv.data.local.MpvImageOptions().scaler && scaler != "bilinear"
}

/** Stats describe the selected coordinate space and the confirmed native surface dimensions. */
internal fun gpuRenderResolutionLabel(
    gpuOutput: Boolean, panel: Boolean, width: Int?, height: Int?, windowResolution: Boolean = false,
    videoResolution: Boolean = false,
): String {
    val size = if (width != null && height != null && width > 0 && height > 0) " ${width}×$height" else ""
    return when {
        !gpuOutput -> "Direct$size"
        videoResolution -> "Video$size"
        panel -> "Panel$size"
        windowResolution -> "Window$size"
        else -> "UI$size"
    }
}
