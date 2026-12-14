package com.ambient.tv.ui.player

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

/** Cheap overlays above the existing HDR surface. No blur, readback or decoder recreation. */
@Composable
fun BackgroundVideoScrim(visible: Boolean, dimPercent: Int) {
    val opacity = animateFloatAsState(if (visible) 1f else 0f, tween(220), label = "background video scrim")
    val dim = animateFloatAsState(dimPercent.coerceIn(60, 90) / 100f, tween(220), label = "background video dim")
    Spacer(Modifier.fillMaxSize().backgroundVideoScrimDrawing({ opacity.value }, { dim.value }))
}

/** Keep the exact original per-stop alpha math (including quantization); only rebuild the
 * shaders when the animated values or dimensions really change. */
internal fun Modifier.backgroundVideoScrimDrawing(
    opacity: () -> Float, dim: () -> Float,
): Modifier = drawWithCache {
    val alpha = opacity()
    if (alpha > 0f) {
        val darkness = dim()
        val horizontal = Brush.horizontalGradient(listOf(
            Color.Black.copy(alpha = maxOf(.90f, darkness) * alpha),
            Color.Black.copy(alpha = darkness * alpha),
            Color.Black.copy(alpha = darkness * alpha),
        ))
        val vertical = Brush.verticalGradient(listOf(
            Color.Black.copy(alpha = .15f * alpha), Color.Transparent,
            Color.Black.copy(alpha = .35f * alpha),
        ))
        onDrawBehind {
            drawRect(horizontal)
            drawRect(vertical)
        }
    } else {
        onDrawBehind { }
    }
}
