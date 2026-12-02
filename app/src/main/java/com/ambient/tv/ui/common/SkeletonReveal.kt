package com.ambient.tv.ui.common

import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import com.ambient.tv.ui.performance.LocalPerformanceProfile

/** Short enough that arriving content never feels delayed, long enough to hide the hard swap. */
internal const val SKELETON_REVEAL_MS = 160

/**
 * Content starts partly visible, not transparent: the skeleton is gone in the same frame, and a
 * start at zero would show the bare page background for a moment, most noticeably on detail pages.
 */
internal const val SKELETON_REVEAL_START_ALPHA = 0.4f

internal fun skeletonRevealAlpha(progress: Float): Float =
    SKELETON_REVEAL_START_ALPHA + (1f - SKELETON_REVEAL_START_ALPHA) * progress.coerceIn(0f, 1f)

/**
 * Reports the one composition in which loaded content replaces a loading skeleton. A page that
 * opens with its content already available (cache, back navigation) never reports it, so only a
 * real skeleton-to-content swap is eased in.
 */
internal class SkeletonRevealTracker(initialLoading: Boolean) {
    private var wasLoading = initialLoading

    fun contentArrived(loading: Boolean): Boolean {
        val arrived = wasLoading && !loading
        wasLoading = loading
        return arrived
    }
}

/**
 * Eases content in when it replaces its loading skeleton instead of swapping it in one frame.
 * Draw-only: the alpha is read by the layer, never by composition or layout, and no offscreen
 * buffer is used. Focus, input and layout are unaffected. Off in reduced-effects mode.
 */
@Composable
internal fun Modifier.skeletonReveal(loading: Boolean): Modifier {
    val reducedEffects = LocalPerformanceProfile.current.reducedEffects
    val tracker = remember { SkeletonRevealTracker(loading) }
    val progress = remember { mutableFloatStateOf(1f) }
    var run by remember { mutableIntStateOf(0) }
    if (tracker.contentArrived(loading) && !reducedEffects) {
        // Start faded in this very composition, so the content never shows a full frame first.
        progress.floatValue = 0f
        run++
    }
    LaunchedEffect(run) {
        if (run == 0) return@LaunchedEffect
        animate(
            initialValue = progress.floatValue,
            targetValue = 1f,
            animationSpec = tween(SKELETON_REVEAL_MS, easing = LinearOutSlowInEasing),
        ) { value, _ -> progress.floatValue = value }
    }
    return graphicsLayer {
        alpha = skeletonRevealAlpha(progress.floatValue)
        compositingStrategy = CompositingStrategy.ModulateAlpha
    }
}
