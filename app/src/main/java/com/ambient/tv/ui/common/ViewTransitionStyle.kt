package com.ambient.tv.ui.common

import android.graphics.Bitmap
import android.graphics.Picture
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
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
 * Only the active NavHost destination is composed. The outgoing page is not kept alive: when
 * navigation starts, the screen area of the pages is captured once as a still image
 * ([ViewTransitionSnapshots]). The incoming page builds underneath it, hidden, until its first
 * expensive frames are through; then the still image fades out over it (a real crossfade).
 * Focus and Back belong to the incoming page at once.
 *
 * [initialScrim] is the fallback: a dark veil over the incoming page, used where no still image
 * is taken (a visible video plane, weak hardware, or when the capture fails).
 */
internal data class ViewTransitionVisual(
    val durationMs: Int = 0,
    val initialScrim: Float = 0f,
    val offsetDp: Float = 0f,
    val crossfade: Boolean = false,
    /** Cinematic: the outgoing page also darkens a little while it fades. */
    val outgoingDim: Float = 0f,
) {
    val animate: Boolean get() = durationMs > 0
    companion object {
        val None = ViewTransitionVisual()
        /** The cheap opaque veil, without movement. */
        val Veil = ViewTransitionVisual(durationMs = 160, initialScrim = .20f)
    }
}

/** Whether pages are captured for a crossfade at all (independent of a passing video plane). */
internal fun viewTransitionCaptures(style: ViewTransitionStyle, reducedEffects: Boolean, lowEndDevice: Boolean): Boolean =
    style != ViewTransitionStyle.OFF && !reducedEffects && !lowEndDevice

internal fun viewTransitionVisual(
    style: ViewTransitionStyle,
    reducedEffects: Boolean,
    backgroundVideoVisible: Boolean,
    lowEndDevice: Boolean = false,
): ViewTransitionVisual {
    if (reducedEffects || style == ViewTransitionStyle.OFF) return ViewTransitionVisual.None
    // A visible native decoder plane is never moved, scaled or captured (it is not part of the
    // window's drawing), and weak TV hardware should not spend a frame on a capture.
    if (backgroundVideoVisible || lowEndDevice) return ViewTransitionVisual.Veil
    return when (style) {
        ViewTransitionStyle.OFF -> ViewTransitionVisual.None
        ViewTransitionStyle.SOFT_FADE -> ViewTransitionVisual(durationMs = 220, crossfade = true)
        ViewTransitionStyle.MICRO_SLIDE -> ViewTransitionVisual(durationMs = 260, offsetDp = 10f, crossfade = true)
        // No whole-screen scale: sub-pixel scaling re-rasterises every glyph and re-filters
        // every poster per frame. Cinematic is the slower blend; the old page sinks back.
        ViewTransitionStyle.CINEMATIC -> ViewTransitionVisual(
            durationMs = 340, offsetDp = 8f, crossfade = true, outgoingDim = .35f,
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

/**
 * When the incoming page has settled enough for the blend to start: its first frames
 * (composition, layout, first images) are long. The clock starts once two frames in a row came
 * in time, after at least [minFrames], and at the latest after [maxHoldNanos], so a slow page
 * does not keep the old picture up for long.
 */
internal class ViewTransitionSettle(
    private val minFrames: Int = 2,
    private val smoothFrameNanos: Long = 24_000_000L,
    private val smoothNeeded: Int = 2,
    private val maxHoldNanos: Long = 240_000_000L,
) {
    private var first = -1L
    private var last = -1L
    private var frames = 0
    private var smooth = 0

    fun onFrame(nanos: Long): Boolean {
        if (first < 0) {
            first = nanos
            last = nanos
            frames = 1
            return false
        }
        val delta = nanos - last
        last = nanos
        frames++
        smooth = if (delta <= smoothFrameNanos) smooth + 1 else 0
        return (frames > minFrames && smooth >= smoothNeeded) || nanos - first >= maxHoldNanos
    }
}

/** A still image of the pages' screen area, taken when navigation started. */
internal class ViewTransitionShot(val image: ImageBitmap, val windowOrigin: Offset)

/**
 * Takes the still image of the outgoing page. The app's root records its drawing into [rootLayer]
 * (see [viewTransitionCaptureRoot]), so the picture includes the app background and ambient
 * backdrop behind the page, and is opaque. [captureOutgoing] runs synchronously when navigation
 * starts (the NavController's destination listener), before the new page is composed: the
 * outgoing page's drawing is still intact then.
 */
@Stable
internal class ViewTransitionSnapshots internal constructor(internal val rootLayer: GraphicsLayer) {
    internal val recording = mutableStateOf(false)
    /**
     * True while the screensaver covers the app: no navigation needs a still then, and the app is
     * drawn directly again. Recorded and replayed through [rootLayer], the screensaver's moving
     * scene (a GL TextureView, or animated lights) was only partly repainted on TV drivers.
     */
    internal val paused = mutableStateOf(false)
    internal var density: Density = Density(1f)
    internal var rootOrigin: Offset = Offset.Zero
    internal var hostOrigin: Offset = Offset.Zero
    internal var hostSize: IntSize = IntSize.Zero
    private var pending: ViewTransitionShot? = null

    fun captureOutgoing(wanted: Boolean = true) {
        pending = null
        if (!wanted || !recording.value || paused.value || rootLayer.isReleased) return
        val size = hostSize
        if (size.width <= 0 || size.height <= 0) return
        val origin = hostOrigin - rootOrigin
        pending = runCatching {
            ViewTransitionShot(renderCrop(rootLayer, origin, size, density), hostOrigin)
        }.onFailure { timber.log.Timber.w(it, "View transition capture failed") }.getOrNull()
    }

    /** The image captured for the navigation that is now being composed, once. */
    internal fun take(): ViewTransitionShot? = pending.also { pending = null }

    private fun renderCrop(layer: GraphicsLayer, origin: Offset, size: IntSize, density: Density): ImageBitmap {
        // A hardware bitmap rendered from the recorded display lists (as GraphicsLayer's own
        // snapshot does on API 28+): no readback, and the page is not drawn a second time.
        val picture = object : Picture() {
            override fun beginRecording(width: Int, height: Int): android.graphics.Canvas = android.graphics.Canvas()
            override fun endRecording() = Unit
            override fun getWidth(): Int = size.width
            override fun getHeight(): Int = size.height
            override fun requiresHardwareAcceleration(): Boolean = true
            override fun draw(canvas: android.graphics.Canvas) {
                CanvasDrawScope().draw(
                    density, LayoutDirection.Ltr, androidx.compose.ui.graphics.Canvas(canvas),
                    Size(size.width.toFloat(), size.height.toFloat()),
                ) {
                    translate(-origin.x, -origin.y) { drawLayer(layer) }
                }
            }
        }
        return Bitmap.createBitmap(picture).asImageBitmap()
    }
}

@Composable
internal fun rememberViewTransitionSnapshots(): ViewTransitionSnapshots {
    val layer = rememberGraphicsLayer()
    return remember(layer) { ViewTransitionSnapshots(layer) }
}

/**
 * On the app's root: records its drawing into the capture layer while transitions with a
 * crossfade are chosen. The layer is replayed as is (alpha 1, no offscreen buffer).
 */
internal fun Modifier.viewTransitionCaptureRoot(snapshots: ViewTransitionSnapshots): Modifier =
    onGloballyPositioned { snapshots.rootOrigin = it.positionInWindow() }
        .drawWithContent {
            if (!snapshots.recording.value || snapshots.paused.value || snapshots.rootLayer.isReleased) {
                drawContent()
                return@drawWithContent
            }
            snapshots.rootLayer.record { this@drawWithContent.drawContent() }
            drawLayer(snapshots.rootLayer)
        }

/** Whole-pixel offset: fractional translations make text and poster edges shimmer. */
internal fun viewTransitionOffsetPx(offsetDp: Float, density: Float, progress: Float, backward: Boolean): Float {
    val px = (offsetDp * density * (1f - progress.coerceIn(0f, 1f))).roundToInt().toFloat()
    return if (backward) -px else px
}

/**
 * Animates an already-switched route's drawing only. The NavHost itself still changes
 * destinations atomically, so outgoing pages never own focus/Back at the same time as incoming
 * pages. With [snapshots], the outgoing page is a still image that fades out over the incoming
 * one; without one, a dark veil over the incoming page fades out.
 *
 * Animated values are read by layer properties and by a separate overlay only: the page itself
 * is recorded once into its own layer and never re-drawn per frame. Rapid repeated navigation
 * cuts the new transition rather than stacking effects. Initial composition stays unanimated.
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
    snapshots: ViewTransitionSnapshots? = null,
    skipTransition: (String?, String?) -> Boolean = { _, _ -> false },
    content: @Composable () -> Unit,
) {
    val style = ViewTransitionStyle.fromKey(styleKey)
    val visual = viewTransitionVisual(style, reducedEffects, backgroundVideoVisible, lowEndDevice)
    val densityValue = LocalDensity.current
    val density = densityValue.density
    val progress = remember { mutableFloatStateOf(1f) }
    var active by remember { mutableStateOf(ViewTransitionVisual.None) }
    var shot by remember { mutableStateOf<ViewTransitionShot?>(null) }
    var previous by remember { mutableStateOf(NavigationStamp(route, entryId, backStackDepth, fullscreen)) }
    var backward by remember { mutableStateOf(false) }
    // One transition per navigation. Later flips of video/perf flags must not restart it.
    val serial = remember { mutableIntStateOf(0) }
    val captures = snapshots != null && viewTransitionCaptures(style, reducedEffects, lowEndDevice)
    if (snapshots != null) {
        snapshots.density = densityValue
        SideEffect { snapshots.recording.value = captures }
    }

    if ((style == ViewTransitionStyle.OFF || reducedEffects) && active.animate) {
        // Disabling the option/performance effects mid-transition ends it immediately; the
        // content itself never gets removed.
        active = ViewTransitionVisual.None
        shot = null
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
        // Always taken, so an unused capture is never shown for a later navigation.
        val captured = snapshots?.take()
        var next = if (eligible) visual else ViewTransitionVisual.None
        if (next.crossfade && captured == null) next = ViewTransitionVisual.Veil
        active = next
        shot = if (next.crossfade) captured else null
        backward = backStackDepth < previous.depth
        progress.floatValue = if (active.animate) 0f else 1f
        previous = NavigationStamp(route, entryId, backStackDepth, fullscreen)
        serial.intValue++
    }

    LaunchedEffect(serial.intValue) {
        val spec = active
        if (!spec.animate) {
            progress.floatValue = 1f
            return@LaunchedEffect
        }
        // The incoming page composes, lays out and draws its first (long) frames while it is
        // still hidden under the old picture or the veil; the blend starts once frames come in
        // time again, so it does not show up as a cut followed by a jerk.
        val settle = ViewTransitionSettle()
        while (!settle.onFrame(withFrameNanos { it })) {
            // Wait for the next frame.
        }
        Animatable(progress.floatValue).animateTo(1f, tween(spec.durationMs, easing = ViewTransitionEasing)) {
            progress.floatValue = value
        }
        // The still image is no longer drawn; release it for the next one.
        shot = null
    }

    // Keep the same Box and NavHost composition slots even in OFF and reduced modes; changing
    // the wrapper tree would re-create the navigation host. Both children own a permanent layer
    // (alpha 1, no offscreen buffer): animating the overlay or the offset never re-records the
    // page, and starting/ending a transition never adds or removes a layer.
    Box(
        Modifier.fillMaxSize().then(
            if (snapshots == null) Modifier
            else Modifier.onGloballyPositioned {
                snapshots.hostOrigin = it.positionInWindow()
                snapshots.hostSize = it.size
            },
        ),
    ) {
        Box(
            Modifier.fillMaxSize().graphicsLayer {
                val visual = active
                translationY = if (visual.animate && visual.offsetDp != 0f) {
                    viewTransitionOffsetPx(visual.offsetDp, density, progress.floatValue, backward)
                } else 0f
            },
        ) { content() }
        // Separate, input-transparent overlay: invalidating it re-records one image or rect only.
        Spacer(
            Modifier.matchParentSize().graphicsLayer().drawBehind {
                val visual = active
                val p = progress.floatValue
                val still = shot
                if (visual.crossfade && still != null) {
                    val alpha = 1f - p
                    if (alpha <= .001f) return@drawBehind
                    // The old page leaves the other way the new one arrives.
                    val leaving = -viewTransitionOffsetPx(visual.offsetDp, density, 1f - p, backward)
                    val hostOrigin = snapshots?.hostOrigin ?: still.windowOrigin
                    translate(
                        left = still.windowOrigin.x - hostOrigin.x,
                        top = still.windowOrigin.y - hostOrigin.y + leaving,
                    ) {
                        drawImage(still.image, alpha = alpha)
                        if (visual.outgoingDim > 0f) {
                            drawRect(
                                Color.Black,
                                size = Size(still.image.width.toFloat(), still.image.height.toFloat()),
                                alpha = alpha * visual.outgoingDim * p,
                            )
                        }
                    }
                    return@drawBehind
                }
                val scrim = visual.initialScrim
                if (scrim <= 0f) return@drawBehind
                val veil = scrim * (1f - p)
                if (veil > .001f) drawRect(Color.Black.copy(alpha = veil))
            },
        )
    }
}
