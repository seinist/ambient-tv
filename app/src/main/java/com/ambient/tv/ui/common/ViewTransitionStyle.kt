package com.ambient.tv.ui.common

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import kotlin.math.roundToInt

/** The historic atomic TV navigation remains the default. Never animate video surfaces. */
enum class ViewTransitionStyle(val key: String) {
    OFF("off"),
    SOFT_FADE("fade"),
    MICRO_SLIDE("slide"),
    CINEMATIC("cinematic");

    companion object {
        fun fromKey(key: String?): ViewTransitionStyle =
            entries.firstOrNull { it.key == key } ?: OFF
    }
}

/**
 * Only the active NavHost destination is drawn. In particular CINEMATIC is a
 * single-page cinematic blend, not a simultaneous rendering of two 4K grids:
 * outgoing Compose destinations, their focus targets and BackHandlers are disposed
 * immediately, and the incoming destination's presentation eases in above them.
 */
internal data class ViewTransitionVisual(
    val durationMs: Int = 0,
    val initialScrim: Float = 0f,
    val offsetDp: Float = 0f,
) {
    val animate: Boolean get() = durationMs > 0
    companion object { val None = ViewTransitionVisual() }
}

internal fun viewTransitionVisual(
    style: ViewTransitionStyle,
    reducedEffects: Boolean,
    backgroundVideoVisible: Boolean,
    lowEndDevice: Boolean = false,
): ViewTransitionVisual {
    if (reducedEffects) return ViewTransitionVisual.None
    // A visible native decoder plane is never moved, scaled or momentarily exposed
    // through transparent browsing chrome. Fall back to a cheap opaque veil.
    if (backgroundVideoVisible && style != ViewTransitionStyle.OFF) {
        return ViewTransitionVisual(durationMs = 160, initialScrim = .20f)
    }
    // Explicit Balanced/Maximum on weak TV hardware should not make page
    // movement compete with image decode, EPG parsing or the player surface.
    if (lowEndDevice && style in setOf(ViewTransitionStyle.MICRO_SLIDE, ViewTransitionStyle.CINEMATIC)) {
        return ViewTransitionVisual(durationMs = 160, initialScrim = .20f)
    }
    return when (style) {
        ViewTransitionStyle.OFF -> ViewTransitionVisual.None
        ViewTransitionStyle.SOFT_FADE -> ViewTransitionVisual(durationMs = 200, initialScrim = .28f)
        ViewTransitionStyle.MICRO_SLIDE -> ViewTransitionVisual(
            durationMs = 230, initialScrim = .18f, offsetDp = 8f,
        )
        // No whole-screen scale: sub-pixel scaling re-rasterises every glyph and
        // re-filters every poster per frame (shimmer, softness, a sharpness "pop"
        // at the end). Cinematic is the slower, deeper blend with a gentle rise.
        ViewTransitionStyle.CINEMATIC -> ViewTransitionVisual(
            durationMs = 300, initialScrim = .46f, offsetDp = 6f,
        )
    }
}

internal fun shouldAnimateViewTransition(
    previousEntryId: Any?,
    targetEntryId: Any?,
    previousFullscreen: Boolean,
    targetFullscreen: Boolean,
    categorySwitchMustStayAtomic: Boolean,
    rapidNavigation: Boolean = false,
): Boolean = previousEntryId != null && targetEntryId != null &&
    !previousFullscreen && !targetFullscreen && !categorySwitchMustStayAtomic &&
    !rapidNavigation

private data class NavigationStamp(
    val route: String?,
    val entryId: Any?,
    val depth: Int,
    val fullscreen: Boolean,
)

/** Gentle ease-out: less front-loaded than FastOutSlowIn, so the visible part of the
 *  blend is not consumed by the incoming page's first (expensive) frames. */
private val ViewTransitionEasing = CubicBezierEasing(.25f, .1f, .25f, 1f)

/** Frames the incoming page may spend on its first composition/layout/decode before the
 *  clock starts. The page is already shown in the transition's start state meanwhile. */
internal const val VIEW_TRANSITION_SETTLE_FRAMES = 2

/** Whole-pixel offset: fractional translations make text and poster edges shimmer. */
internal fun viewTransitionOffsetPx(offsetDp: Float, density: Float, progress: Float, backward: Boolean): Float {
    val px = (offsetDp * density * (1f - progress.coerceIn(0f, 1f))).roundToInt().toFloat()
    return if (backward) -px else px
}

/**
 * Animates an already-switched route's drawing only. The NavHost itself still
 * changes destinations atomically so outgoing pages never own focus/Back at the
 * same time as incoming pages. No layout animation, blur, bitmap copy or extra grid.
 *
 * Animated values are read by layer properties and by a separate veil overlay only.
 * The page itself is recorded once into its own layer and never re-drawn per frame:
 * drawing the veil on the page's own node used to re-record the entire grid on
 * every animation frame, which was the main source of judder.
 * Rapid repeated navigation cuts the new tween rather than stacking effects.
 * A new route cancels the previous tween; initial composition stays unanimated.
 */
@Composable
internal fun ViewTransitionHost(
    styleKey: String,
    route: String?,
    entryId: Any?,
    backStackDepth: Int,
    fullscreen: Boolean,
    reducedEffects: Boolean,
    backgroundVideoVisible: Boolean,
    lowEndDevice: Boolean = false,
    skipTransition: (String?, String?) -> Boolean = { _, _ -> false },
    content: @Composable () -> Unit,
) {
    val style = ViewTransitionStyle.fromKey(styleKey)
    val visual = viewTransitionVisual(style, reducedEffects, backgroundVideoVisible, lowEndDevice)
    val density = LocalDensity.current.density
    val progress = remember { mutableFloatStateOf(1f) }
    var active by remember { mutableStateOf(ViewTransitionVisual.None) }
    var previous by remember { mutableStateOf(NavigationStamp(route, entryId, backStackDepth, fullscreen)) }
    var backward by remember { mutableStateOf(false) }
    // One tween per navigation. Later flips of video/perf flags must not restart it.
    val serial = remember { mutableIntStateOf(0) }

    if ((style == ViewTransitionStyle.OFF || reducedEffects) && active.animate) {
        // Disabling the option/performance effects mid-transition ends the
        // tween immediately; the content itself never gets removed.
        active = ViewTransitionVisual.None
        progress.floatValue = 1f
    }

    if (previous.entryId != entryId || previous.route != route) {
        // Read without observation: composition must not re-run on every animation frame.
        val running = Snapshot.withoutReadObservation { progress.floatValue < .95f }
        val eligible = shouldAnimateViewTransition(
            previous.entryId, entryId, previous.fullscreen, fullscreen,
            skipTransition(previous.route, route),
            rapidNavigation = active.animate && running,
        )
        active = if (eligible) visual else ViewTransitionVisual.None
        backward = backStackDepth < previous.depth
        progress.floatValue = if (active.animate) 0f else 1f
        previous = NavigationStamp(route, entryId, backStackDepth, fullscreen)
        serial.intValue++
    }

    LaunchedEffect(serial.intValue) {
        val tweenSpec = active
        if (!tweenSpec.animate) {
            progress.floatValue = 1f
            return@LaunchedEffect
        }
        // Let the new destination compose, lay out and draw its first frames while it
        // sits in the start state; otherwise those long frames eat most of the tween
        // and the blend shows up as a cut followed by a short jerk.
        repeat(VIEW_TRANSITION_SETTLE_FRAMES) { withFrameNanos { } }
        Animatable(progress.floatValue).animateTo(
            1f, tween(tweenSpec.durationMs, easing = ViewTransitionEasing),
        ) {
            progress.floatValue = value
        }
    }

    // Keep the same Box and NavHost composition slots even in OFF and reduced
    // modes; changing the wrapper tree would re-create the navigation host.
    // Both children own a permanent layer (alpha 1, no offscreen buffer): a draw
    // invalidation is confined to the invalidated layer, so animating the veil or the
    // offset never re-records the page, and starting/ending a transition never adds or
    // removes a layer (which would itself force a full re-record mid-blend).
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier.fillMaxSize().graphicsLayer {
                val visual = active
                translationY = if (visual.animate && visual.offsetDp != 0f) {
                    viewTransitionOffsetPx(visual.offsetDp, density, progress.floatValue, backward)
                } else 0f
            },
        ) { content() }
        // Separate, input-transparent overlay: invalidating it re-records one rect only.
        Spacer(
            Modifier.matchParentSize().graphicsLayer().drawBehind {
                val scrim = active.initialScrim
                if (scrim <= 0f) return@drawBehind
                val alpha = scrim * (1f - progress.floatValue)
                if (alpha > .001f) drawRect(Color.Black.copy(alpha = alpha))
            },
        )
    }
}
