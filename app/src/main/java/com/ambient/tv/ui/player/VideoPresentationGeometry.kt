@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ambient.tv.ui.player

import androidx.media3.ui.AspectRatioFrameLayout
import kotlin.math.roundToInt

internal fun videoPresentationSize(
    width: Int, height: Int, presentation: VideoPresentation, sourceAspectRatio: Float?,
): Pair<Int, Int> {
    if (width <= 0 || height <= 0) return 0 to 0
    val effective = presentation.normalized()
    val viewportRatio = width.toFloat() / height
    val ratio = effective.aspectRatio
        ?: sourceAspectRatio?.takeIf { it.isFinite() && it > 0f } ?: viewportRatio
    var w = width.toFloat()
    var h = height.toFloat()
    when (effective.resizeMode) {
        AspectRatioFrameLayout.RESIZE_MODE_FIT -> if (ratio > viewportRatio) h = width / ratio else w = height * ratio
        AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> if (ratio > viewportRatio) w = height * ratio else h = width / ratio
    }
    return (w * effective.zoom).roundToInt().coerceAtLeast(1) to
        (h * effective.zoom).roundToInt().coerceAtLeast(1)
}

/** Clamp translation independently per axis; an unfilled dimension stays centred. */
internal fun videoPanLimit(viewport: Int, picture: Float): Float =
    if (viewport > 0) ((picture - viewport) / 2f / viewport).coerceAtLeast(0f) else 0f

internal fun videoPanPixels(viewport: Int, picture: Float, fraction: Float): Float {
    val limit = videoPanLimit(viewport, picture)
    return (fraction.takeIf { it.isFinite() } ?: 0f).coerceIn(-limit, limit) * viewport
}

internal fun VideoPresentation.clampPan(width: Int, height: Int, ratio: Float?): VideoPresentation {
    val effective = normalized()
    val (w, h) = videoPresentationSize(width, height, effective, ratio)
    val x = videoPanLimit(width, w.toFloat())
    val y = videoPanLimit(height, h.toFloat())
    return effective.copy(panX = effective.panX.coerceIn(-x, x), panY = effective.panY.coerceIn(-y, y))
}

internal fun VideoPresentation.canPan(width: Int, height: Int, ratio: Float?): Boolean {
    val effective = normalized()
    if (effective.zoom <= 1f && effective.resizeMode != AspectRatioFrameLayout.RESIZE_MODE_ZOOM) return false
    val (w, h) = videoPresentationSize(width, height, this, ratio)
    return w > width || h > height
}
