package com.ambient.tv.ui.player

import kotlin.math.roundToInt

/**
 * UI follows the embedded render buffer; WINDOW preserves the original logical window; VIDEO
 * renders at the source's own resolution (never above DISPLAY) and leaves upscaling to the
 * display, which costs the GPU a fraction of a 4K target.
 */
internal enum class VideoRenderTargetMode { UI, WINDOW, DISPLAY, VIDEO }

internal fun VideoRenderTargetMode.fixesBuffer(uiScaled: Boolean): Boolean = when (this) {
    VideoRenderTargetMode.UI -> false
    VideoRenderTargetMode.WINDOW -> uiScaled
    VideoRenderTargetMode.DISPLAY, VideoRenderTargetMode.VIDEO -> true
}

/**
 * VIDEO target: the picture rectangle at physical size ([displayWidth]x[displayHeight]) shrunk
 * to the source resolution. Never larger than the physical rectangle (a 4K source on a 4K panel
 * stays 4K), same shape as the rectangle, even dimensions.
 */
internal fun sourceVideoRenderSize(displayWidth: Int, displayHeight: Int, videoWidth: Int, videoHeight: Int): Pair<Int, Int>? {
    if (minOf(displayWidth, displayHeight) <= 0) return null
    if (minOf(videoWidth, videoHeight) <= 0) return displayWidth to displayHeight
    val scale = minOf(1.0, maxOf(videoWidth.toDouble() / displayWidth, videoHeight.toDouble() / displayHeight))
    fun even(value: Double) = ((value / 2.0).roundToInt() * 2).coerceAtLeast(2)
    return even(displayWidth * scale) to even(displayHeight * scale)
}

/** Map the video rectangle (including letterbox/zoom/miniplayer geometry) to output pixels.
 * Android TV may expose a 1080p logical desktop while its physical mode is 2160p. */
internal fun physicalVideoRenderSize(
    viewWidth: Int, viewHeight: Int,
    logicalWidth: Int, logicalHeight: Int,
    physicalWidth: Int, physicalHeight: Int,
    windowScaleX: Double = 1.0, windowScaleY: Double = 1.0,
): Pair<Int, Int>? {
    if (minOf(viewWidth, viewHeight, logicalWidth, logicalHeight, physicalWidth, physicalHeight) <= 0) return null
    if (!validWindowScale(windowScaleX, windowScaleY)) return null
    return (viewWidth.toDouble() * windowScaleX * physicalWidth / logicalWidth).roundToInt().coerceAtLeast(1) to
        (viewHeight.toDouble() * windowScaleY * physicalHeight / logicalHeight).roundToInt().coerceAtLeast(1)
}

/** Auto's non-panel path keeps its old video budget when only the UI render buffer changes. */
internal fun windowVideoRenderSize(
    viewWidth: Int, viewHeight: Int,
    windowScaleX: Double = 1.0, windowScaleY: Double = 1.0,
): Pair<Int, Int>? {
    if (minOf(viewWidth, viewHeight) <= 0 || !validWindowScale(windowScaleX, windowScaleY)) return null
    return (viewWidth * windowScaleX).roundToInt().coerceAtLeast(1) to
        (viewHeight * windowScaleY).roundToInt().coerceAtLeast(1)
}

private fun validWindowScale(x: Double, y: Double): Boolean =
    x.isFinite() && y.isFinite() && x > 0.0 && y > 0.0
