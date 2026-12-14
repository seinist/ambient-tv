package com.ambient.tv.ui.intro

import android.graphics.Bitmap
import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.ambient.tv.R
import com.ambient.tv.data.local.IntroAnimation
import com.ambient.tv.notifications.AppNotifications
import com.ambient.tv.notifications.IntroConnectionStatus
import com.ambient.tv.ui.performance.LocalPerformanceProfile
import com.ambient.tv.ui.performance.PerformanceMode
import com.ambient.tv.ui.theme.LocalPlaybackAccent
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Settings preview: replays the given style over the whole app. */
object IntroPreviewRequests {
    val requests = MutableSharedFlow<String>(extraBufferCapacity = 1)
}

/**
 * While the intro is up it owns the screen: notification cards and the unreachable-server dialog
 * wait, and the activity routes keys here (any key skips) instead of to the hidden UI.
 */
object IntroPresentation {
    var active by mutableStateOf(false)
        private set
    internal var skipRequests by mutableIntStateOf(0)
        private set
    /**
     * True while the intro fully covers the app: the app below is still composed (it loads
     * meanwhile) but not drawn, so the GPU renders only the intro. Cleared when the fade starts.
     */
    var coversContent by mutableStateOf(false)
        private set
    internal fun setCovering(value: Boolean) { coversContent = value }

    fun skip() { skipRequests++ }
    internal fun setActive(value: Boolean) { active = value }
}

/** Strokes of ic_ambient_tv in its 48×48 viewport. */
private class LogoPaths {
    val frame = parse("M10 8H38A4 4 0 0 1 42 12V28A4 4 0 0 1 38 32H10A4 4 0 0 1 6 28V12A4 4 0 0 1 10 8Z")
    val stand = parse("M24 34.5V37M16 40H32")
}

/**
 * The full brand wordmark (docs/assets/wordmark.svg) in its own units, baseline at y 0: the Λ
 * stroke, the "mbient" fills with their x offsets, and the TV badge with its cut-out label.
 */
private class WordmarkPaths {
    val letters = listOf(
        19.828f to parse("M82 0H207V271C207 377 263 431 346 431C422 431 466 385 466 290V0H591V271C591 377 648 431 730 431C806 431 850 385 850 290V0H975V306C975 467 885 540 756 540C671 540 599 506 556 450C519 511 454 540 376 540C303 540 241 515 201 467V534H82Z"),
        42.994f to parse("M378 -7C534 -7 649 101 649 267C649 433 534 540 378 540C310 540 250 517 207 469V742H82V0H201V70C243 18 305 -7 378 -7ZM364 100C274 100 205 165 205 267C205 369 274 434 364 434C454 434 522 369 522 267C522 165 454 100 364 100Z"),
        58.086f to parse("M82 0H207V534H82ZM145 622C192 622 225 656 225 700C225 741 191 772 145 772C98 772 64 739 64 697C64 655 98 622 145 622Z"),
        64.444f to parse("M333 -7C425 -7 500 23 548 80L481 157C443 118 396 99 336 99C243 99 178 149 163 227H582C583 239 584 254 584 264C584 431 470 540 314 540C155 540 38 426 38 267C38 108 154 -7 333 -7ZM162 310C174 388 233 440 314 440C396 440 455 387 465 310Z"),
        78.128f to parse("M82 0H207V270C207 377 267 431 356 431C436 431 483 385 483 290V0H608V306C608 467 513 540 385 540C307 540 242 514 201 465V534H82Z"),
        93.198f to parse("M283 -7C328 -7 373 5 403 29L368 118C349 103 324 96 298 96C250 96 224 124 224 176V434H367V534H224V652H99V534H11V434H99V173C99 55 166 -7 283 -7Z"),
    )
    val badgeLabel = listOf(
        0f to parse("M236 0H366V590H598V700H4V590H236Z"),
        6.02f to parse("M301 0H429L734 700H604L369 161L136 700H-5Z"),
    )
}

private fun parse(data: String) = PathParser().parsePathString(data).toPath()

/** The Λ as three points (left foot, apex, right foot) and its stroke, in wordmark units. */
private val WORDMARK_PEAK = listOf(Offset(1.914f, -1.375f), Offset(9.914f, -17.375f), Offset(17.914f, -1.375f))
private const val WORDMARK_PEAK_STROKE = 2.75f
private val GLYPH_SHADOW_SPREADS = floatArrayOf(0.35f, 0.7f, 1.1f)
/**
 * The A always has the final wordmark's proportions, including while framed by the TV.
 * Fit its 16-unit height into the icon's original 15-unit A height (apex y=13, feet y=28).
 * Moving the frame and glyph with one transform eliminates the late shape/size pop.
 */
private const val BLOOM_TV_A_SCALE = 15f / 16f
private val BLOOM_TV_A_ORIGIN = Offset(24f, 13f) - WORDMARK_PEAK[1] * BLOOM_TV_A_SCALE
internal val introBloomPeakInTv = WORDMARK_PEAK.map { BLOOM_TV_A_ORIGIN + it * BLOOM_TV_A_SCALE }
private const val GLYPH_SCALE = 0.022f
private const val LABEL_SCALE = 0.01f
private val BADGE_TOP_LEFT = Offset(110.526f, -16f)
private val BADGE_SIZE = Size(25f, 18f)
/** Center the TV glyph's 13.32-unit ink bounds inside the 25-unit badge. */
private val LABEL_ORIGIN = Offset(116.326f, -3.5f)
/** Ink bounds of the wordmark, Λ stroke and badge included. */
private const val WORDMARK_LEFT = 0.5f
private const val WORDMARK_RIGHT = 135.6f
private const val WORDMARK_TOP = -18.8f
private const val WORDMARK_BOTTOM = 2f
/** Composition center as a fraction of the height: the lower third stays free for the status card. */
private const val STAGE_Y = 0.40f
private const val IDLE_SECONDS = 6.4f
/** Draw-time seconds for the still (Sparsam) frame: every reveal has finished. */
private const val SETTLED_SECONDS = 60f

private class IntroFrame(
    val seconds: Float,
    val breath: Float,
    val accent: Color,
    val second: Color,
    val ink: Color,
    val cutout: Color,
    val logo: LogoPaths?,
    val wordmark: WordmarkPaths,
    val lite: Boolean,
    val still: Boolean,
    val resources: IntroDrawResources,
)

private fun phase(t: Float, start: Float, end: Float) = ((t - start) / (end - start)).coerceIn(0f, 1f)
/** Sine in-out: slow on both ends, no snap. */
private fun soft(x: Float) = (1f - cos(x * PI.toFloat())) / 2f
/** Backdrops remain visible in the settled/low-power frame and throughout the exit fade. */
internal fun introBackdropPresence(seconds: Float): Float = soft(phase(seconds, 0f, 1.25f))
/** Breathing curve over one loop: 0 at the loop seam, 1 halfway. */
private fun wave(t: Float) = (1f - cos(t * 2f * PI.toFloat())) / 2f
private fun drift(t: Float, period: Float, offset: Float = 0f) = sin(t * 2f * PI.toFloat() / period + offset)

/** The A and TV shell always share the same translation and scale. */
internal fun introBloomPeakAt(iconOrigin: Offset, iconUnit: Float): List<Offset> =
    introBloomPeakInTv.map { iconOrigin + it * iconUnit }

/**
 * Full-screen intro in the current accent (and playback accent when a pair is set). The app
 * composes underneath. The light and brand reveal finish within five seconds, including the exit
 * fade; connection work continues independently. The composition sits in the upper part so the
 * compact connection status below never covers it. Any key or tap continues to the app.
 */
@Composable
fun IntroAnimationOverlay(styleKey: String, onFinished: () -> Unit, modifier: Modifier = Modifier) {
    val style = IntroAnimation.normalize(styleKey)
    val finished by rememberUpdatedState(onFinished)
    val accent = MaterialTheme.colorScheme.primary
    val playback = LocalPlaybackAccent.current.indicator
    // Single-accent themes still get a second tone, a lighter cut of the same color.
    val second = if (playback == accent) lerp(accent, Color.White, 0.45f) else playback
    val background = MaterialTheme.colorScheme.background
    // UI accents are made for buttons; as light they look neon. Calm them like film stock.
    val lightA = remember(accent) { filmicLight(accent) }
    val lightB = remember(second) { filmicLight(second) }
    val ink = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.92f)
    val profile = LocalPerformanceProfile.current
    // Sparsam: the settled frame without motion; reduced effects: motion without grain and extra light.
    val still = profile.mode == PerformanceMode.LOW
    val lite = profile.reducedEffects
    val handheld = com.ambient.tv.ui.mobile.LocalHandheldUi.current
    val windowInfo = LocalWindowInfo.current
    val startedAtMillis = remember { SystemClock.uptimeMillis() }
    // Drawing time is scaled to finish each reveal before the exit fade. Read only while drawing.
    val clock = remember { mutableFloatStateOf(0f) }
    val exit = remember { Animatable(1f) }
    val statusAlpha = remember { Animatable(0f) }
    var statusReady by remember { mutableStateOf(false) }
    val notices = AppNotifications.store.state
    val connectivity = remember(notices) { notices.map { it.connectivity }.distinctUntilChanged() }
    val status by connectivity.collectAsState(initial = notices.value.connectivity)
    DisposableEffect(Unit) {
        IntroPresentation.setActive(true)
        IntroPresentation.setCovering(style != IntroAnimation.OFF)
        onDispose { IntroPresentation.setActive(false); IntroPresentation.setCovering(false) }
    }
    // Taken at composition: a key pressed before the effect starts still skips.
    val skipBaseline = remember { IntroPresentation.skipRequests }
    LaunchedEffect(style) {
        if (style == IntroAnimation.OFF) { finished(); return@LaunchedEffect }
        val ticker = if (still) null else launch {
            while (true) withFrameNanos {
                clock.floatValue = IntroTiming.animationSeconds(SystemClock.uptimeMillis() - startedAtMillis)
            }
        }
        try {
            runIntroTimeline(
                startedAtMillis = startedAtMillis,
                nowMillis = SystemClock::uptimeMillis,
                still = still,
                awaitSkip = {
                    snapshotFlow { IntroPresentation.skipRequests }.first { it != skipBaseline }
                },
                fadeOut = { duration ->
                    // The light keeps moving under the fade instead of freezing for its last frame.
                    IntroPresentation.setCovering(false)
                    exit.animateTo(0f, tween(duration, easing = LinearEasing))
                },
            )
        } finally {
            ticker?.cancel()
        }
        IntroPresentation.setCovering(false)
        finished()
    }
    LaunchedEffect(Unit) {
        delay((IntroTiming.STATUS_DELAY_MS - (SystemClock.uptimeMillis() - startedAtMillis)).coerceAtLeast(0L))
        statusReady = true
        statusAlpha.animateTo(1f, tween(if (lite || still) 0 else IntroTiming.STATUS_FADE_DURATION_MS))
    }
    // Count the session as shown only when its compact content is actually on screen. This same
    // presentation state carries over to Home, without replaying each completed startup notice.
    val statusHasOpacity by remember { derivedStateOf { statusAlpha.value > 0f && exit.value > 0f } }
    val statusPresented = style != IntroAnimation.OFF && statusReady && status.visible && status.hasErrors && !status.working &&
        statusHasOpacity && windowInfo.isWindowFocused
    LaunchedEffect(status.sessionId, statusPresented) {
        if (statusPresented) AppNotifications.store.markConnectivityPresented()
    }
    if (style == IntroAnimation.OFF) return
    // Only the light-field intro draws the TV shell. The other styles need just the wordmark.
    val logo = remember(style) {
        if (style == IntroAnimation.HORIZON || style == IntroAnimation.SIGNATURE || style == IntroAnimation.PRISM) null
        else LogoPaths()
    }
    val wordmark = remember { WordmarkPaths() }
    val grain = remember(lite, still) { if (lite || still) null else grainBrush() }
    val resources = remember(style) { IntroDrawResources() }
    val openSeconds = IntroAnimation.durationMs(style) / 1000f
    Box(
        modifier.fillMaxSize()
            .graphicsLayer { alpha = exit.value }
            .pointerInput(Unit) { detectTapGestures { IntroPresentation.skip() } },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            resources.beginFrame()
            val seconds = if (still) SETTLED_SECONDS else clock.floatValue
            // wave(1) and wave(0) both sit at 0, so the idle breath continues the opening without a pop.
            val breath = if (still) 0.5f else wave(
                if (seconds <= openSeconds) seconds / openSeconds
                else ((seconds - openSeconds) % IDLE_SECONDS) / IDLE_SECONDS,
            )
            val frame = IntroFrame(seconds, breath, lightA, lightB, ink, background, logo, wordmark, lite, still, resources)
            drawRect(background)
            // A slow camera push gives the whole scene depth; it settles and stays put.
            val push = if (still) 1f else 1f + 0.018f * soft(phase(seconds, 0f, 6f))
            val pushPivot = stageCenter()
            withTransform({ scale(push, push, pivot = pushPivot) }) {
                when (style) {
                    IntroAnimation.HORIZON -> drawDaybreak(frame)
                    IntroAnimation.SIGNATURE -> drawSignature(frame)
                    IntroAnimation.PRISM -> drawPrism(frame)
                    else -> drawLightField(frame)
                }
            }
            // Plain alpha: an Overlay blend reads back the full frame, costly at 4K on TV GPUs.
            grain?.let { drawRect(it, alpha = 0.025f) }
            if (!lite) drawVignette(resources)
            // Calms the light under the status card so its text keeps full contrast.
            val scrim = statusAlpha.value
            if (scrim > 0f) {
                drawRect(
                    resources.scrim.get(background, Offset(0f, size.height), 0f, scrim) {
                        Brush.verticalGradient(
                            0f to Color.Transparent,
                            1f to background.copy(alpha = 0.85f * scrim),
                            startY = size.height * 0.55f,
                            endY = size.height,
                        )
                    },
                )
            }
        }
        if (statusReady) {
            Column(
                Modifier.align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .then(
                        if (handheld) {
                            Modifier.windowInsetsPadding(WindowInsets.safeDrawing)
                        } else Modifier
                    )
                    .padding(horizontal = if (handheld) 24.dp else 40.dp)
                    .padding(bottom = if (handheld) 32.dp else 56.dp)
                    .graphicsLayer { alpha = statusAlpha.value },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // Waking and connecting show in the header's network icon; the intro names only a failure.
                if (status.visible && status.hasErrors && !status.working) {
                    IntroConnectionStatus(status = status, modifier = Modifier.widthIn(max = 440.dp))
                }
                Text(
                    stringResource(if (handheld) R.string.intro_skip_touch_hint else R.string.intro_skip_hint),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/** Per-overlay exact last-value cache; no alpha rounding or change to gradient interpolation. */
internal class IntroDrawMemo<T : Any> {
    private var color = Color.Unspecified
    private var point = Offset.Zero
    private var radiusBits = 0
    private var alphaBits = 0
    private var value: T? = null

    inline fun get(color: Color, point: Offset, radius: Float, alpha: Float, create: () -> T): T {
        val existing = value
        if (existing != null && this.color == color && this.point == point &&
            radiusBits == radius.toRawBits() && alphaBits == alpha.toRawBits()) return existing
        val next = create()
        this.color = color
        this.point = point
        radiusBits = radius.toRawBits()
        alphaBits = alpha.toRawBits()
        value = next
        return next
    }
}

/** At most eight light-pool shaders plus the two static overlays per intro, never a frame history. */
internal class IntroDrawResources {
    private var peakStart = Offset.Zero
    private var peakMiddle = Offset.Zero
    private var peakEnd = Offset.Zero
    private var peakHasEnd = false
    private var lastPeak: Path? = null

    /** Publish a fresh immutable-by-convention path only on actual geometry changes. */
    fun peakPath(start: Offset, middle: Offset, end: Offset, hasEnd: Boolean): Path {
        val existing = lastPeak
        if (existing != null && peakStart == start && peakMiddle == middle &&
            peakHasEnd == hasEnd && (!hasEnd || peakEnd == end)) return existing
        val path = Path().apply {
            moveTo(start.x, start.y)
            lineTo(middle.x, middle.y)
            if (hasEnd) lineTo(end.x, end.y)
        }
        peakStart = start
        peakMiddle = middle
        peakEnd = end
        peakHasEnd = hasEnd
        lastPeak = path
        return path
    }

    val vignette = IntroDrawMemo<Brush>()
    val scrim = IntroDrawMemo<Brush>()
    private val pools = Array(8) { IntroDrawMemo<Brush>() }
    private var nextPool = 0

    fun beginFrame() { nextPool = 0 }

    fun light(color: Color, at: Offset, radius: Float, alpha: Float): Brush {
        val slot = nextPool++
        return if (slot < pools.size) {
            pools[slot].get(color, at, radius, alpha) { buildLight(color, at, radius, alpha) }
        } else buildLight(color, at, radius, alpha)
    }

    private fun buildLight(color: Color, at: Offset, radius: Float, alpha: Float): Brush =
        Brush.radialGradient(
            *Array(GAUSSIAN_FALLOFF.size) { i ->
                val (stop, k) = GAUSSIAN_FALLOFF[i]
                stop to color.copy(alpha = alpha * k)
            },
            center = at,
            radius = radius,
        )
}

/** Fine monochrome noise, tiled and overlaid: it dithers the gradients so dark screens show no banding. */
private fun grainBrush(): ShaderBrush {
    val side = 128
    val random = java.util.Random(7)
    val pixels = IntArray(side * side) {
        val v = 96 + random.nextInt(64)
        android.graphics.Color.argb(255, v, v, v)
    }
    val bitmap = Bitmap.createBitmap(pixels, side, side, Bitmap.Config.ARGB_8888)
    return ShaderBrush(ImageShader(bitmap.asImageBitmap(), TileMode.Repeated, TileMode.Repeated))
}

private fun DrawScope.stageCenter() = Offset(center.x, size.height * STAGE_Y)

/** A soft pool of light, added onto what is below. [squash] flattens it vertically. */
private fun DrawScope.lightPool(frame: IntroFrame, color: Color, at: Offset, radius: Float, alpha: Float, squash: Float = 1f) {
    if (alpha <= 0.002f) return
    withTransform({ scale(1f, squash, pivot = at) }) {
        drawCircle(
            frame.resources.light(color, at, radius, alpha),
            radius = radius,
            center = at,
            blendMode = BlendMode.Plus,
        )
    }
}

/** Gaussian falloff reaching exactly zero at the rim: soft light without a visible edge or rings. */
private val GAUSSIAN_FALLOFF: List<Pair<Float, Float>> = (0..12).map { i ->
    val r = i / 12f
    val floor = kotlin.math.exp(-4.5f)
    r to ((kotlin.math.exp(-4.5f * r * r) - floor) / (1f - floor)).coerceIn(0f, 1f)
}

/** Slightly desaturated, warmed accent: reads as light, not as a UI colour. */
private fun filmicLight(color: Color): Color {
    val luma = 0.2126f * color.red + 0.7152f * color.green + 0.0722f * color.blue
    val calm = lerp(color, Color(luma, luma, luma, color.alpha), 0.22f)
    return lerp(calm, Color(0xFFFFE6CC), 0.12f)
}

/** Fast start, long gentle landing. */
private fun expoOut(x: Float): Float = if (x >= 1f) 1f else (1f - kotlin.math.exp(-6f * x)) / (1f - kotlin.math.exp(-6f))

private fun DrawScope.drawVignette(resources: IntroDrawResources) {
    val center = stageCenter()
    val radius = size.maxDimension * 0.75f
    drawRect(resources.vignette.get(Color.Black, center, radius, 0.35f) {
        Brush.radialGradient(
            0f to Color.Transparent,
            0.55f to Color.Transparent,
            1f to Color.Black.copy(alpha = 0.35f),
            center = center,
            radius = radius,
        )
    })
}


private fun mix(a: Offset, b: Offset, f: Float) = a + (b - a) * f
private fun mix(a: Float, b: Float, f: Float) = a + (b - a) * f

/**
 * The full wordmark centered on [at], [width] wide, starting at [start]. With [fromIcon] the TV
 * TV icon stands in the light first. Its A already has the final wordmark shape and stays
 * centered in the TV as they move and scale together; only the shell fades. Otherwise Λ gathers on its own.
 * "mbient" follows letter by letter, and the TV badge switches on last: a line of light opens
 * into the badge, then the label appears.
 */
private fun DrawScope.drawWordmark(
    frame: IntroFrame,
    at: Offset,
    width: Float,
    start: Float,
    fromIcon: Boolean,
    signature: Boolean = false,
    fixedPeak: Boolean = false,
) {
    val t = frame.seconds - start
    val unit = width / (WORDMARK_RIGHT - WORDMARK_LEFT)
    val origin = Offset(
        at.x - (WORDMARK_LEFT + WORDMARK_RIGHT) / 2f * unit,
        at.y - (WORDMARK_TOP + WORDMARK_BOTTOM) / 2f * unit,
    )
    fun mark(p: Offset) = origin + p * unit
    val lettersFrom = if (signature) 1.0f else if (fromIcon) 1.8f else 1.1f
    val badgeFrom = if (signature) 2.1f else lettersFrom + 1.1f
    val appear = if (signature) 1f else soft(phase(t, 0f, if (fromIcon) 1.1f else 1.6f))
    val move = if (fromIcon) soft(phase(t, 1.1f, 2.3f)) else 1f
    val peakLeft: Offset
    val peakApex: Offset
    val peakRight: Offset
    val peakStroke: Float
    if (fromIcon) {
        // Travel the original TV path without changing the A's shape at the end.
        // Converting by the fixed glyph scale places all three peak points exactly on the
        // completed wordmark at move=1; the frame uses this same transform until it fades.
        val bigUnit = width * 0.30f / 48f
        val bigOrigin = at - Offset(24f, 24f) * bigUnit
        val endUnit = unit / BLOOM_TV_A_SCALE
        val endOrigin = mark(WORDMARK_PEAK[1]) - introBloomPeakInTv[1] * endUnit
        val iconUnit = mix(bigUnit, endUnit, move)
        val iconOrigin = mix(bigOrigin, endOrigin, move)
        peakLeft = iconOrigin + introBloomPeakInTv[0] * iconUnit
        peakApex = iconOrigin + introBloomPeakInTv[1] * iconUnit
        peakRight = iconOrigin + introBloomPeakInTv[2] * iconUnit
        peakStroke = WORDMARK_PEAK_STROKE * BLOOM_TV_A_SCALE * iconUnit
        val shell = appear * (1f - soft(phase(t, 1.5f, 2.4f)))
        if (shell > 0f) {
            val shellColor = lerp(frame.ink, frame.accent, 0.25f)
            withTransform({
                translate(iconOrigin.x, iconOrigin.y)
                scale(iconUnit, iconUnit, pivot = Offset.Zero)
            }) {
                val style = Stroke(3.2f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                val shellPaths = checkNotNull(frame.logo)
                drawPath(shellPaths.frame, shellColor.copy(alpha = frame.ink.alpha * shell), style = style)
                drawPath(shellPaths.stand, shellColor.copy(alpha = frame.ink.alpha * shell), style = style)
            }
        }
    } else {
        val grow = if (signature || fixedPeak) 1f else 1.08f - 0.08f * appear
        val pivot = mark(Offset(9.914f, -9.375f))
        peakLeft = pivot + (mark(WORDMARK_PEAK[0]) - pivot) * grow
        peakApex = pivot + (mark(WORDMARK_PEAK[1]) - pivot) * grow
        peakRight = pivot + (mark(WORDMARK_PEAK[2]) - pivot) * grow
        peakStroke = WORDMARK_PEAK_STROKE * unit
    }
    if (appear > 0f) {
        if (!frame.lite && !signature) {
            val glowAt = Offset(peakApex.x, (peakLeft.y + peakApex.y) / 2f)
            val glowSize = (peakRight.x - peakLeft.x) * 1.6f
            lightPool(frame, lerp(frame.accent, frame.second, frame.breath), glowAt, glowSize, (0.10f + 0.08f * frame.breath) * appear)
        }
        if (!signature || t > 0f) {
            val path = if (signature) {
                // Trace the actual brand A, not a temporary shape that morphs at the end.
                val rise = soft(phase(t, 0f, 0.85f))
                val fall = soft(phase(t, 0.85f, 1.55f))
                val tip = mix(peakLeft, peakApex, rise)
                val foot = if (fall > 0f) mix(peakApex, peakRight, fall) else Offset.Zero
                frame.resources.peakPath(peakLeft, tip, foot, fall > 0f)
            } else frame.resources.peakPath(peakLeft, peakApex, peakRight, true)
            val strokeAlpha = if (signature) soft(phase(t, 0f, 0.15f)) else appear
            drawPath(path, frame.accent.copy(alpha = strokeAlpha), style = Stroke(peakStroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
    val line = soft(phase(t, badgeFrom, badgeFrom + 0.5f))
    // The sheen envelope and its travel position are identical for every glyph.
    val sheen = if (frame.lite || frame.still) 0f
        else soft(phase(t, badgeFrom + 0.2f, badgeFrom + 0.6f)) * (1f - soft(phase(t, badgeFrom + 1.2f, badgeFrom + 1.7f)))
    val sheenCenter = if (sheen > 0f) -20f + 170f * soft(phase(t, badgeFrom + 0.2f, badgeFrom + 1.7f)) else 0f
    if (line > 0f && !frame.lite) {
        val badgeCenter = mark(BADGE_TOP_LEFT + Offset(BADGE_SIZE.width / 2f, BADGE_SIZE.height / 2f))
        lightPool(frame, lerp(frame.accent, frame.second, frame.breath), badgeCenter, BADGE_SIZE.width * unit * 1.4f, 0.12f * line, squash = 0.7f)
    }
    withTransform({
        translate(origin.x, origin.y)
        scale(unit, unit, pivot = Offset.Zero)
    }) {
        frame.wordmark.letters.forEachIndexed { i, (x, glyph) ->
            val from = lettersFrom + (if (signature) 0.18f else 0.12f) * i
            val raw = phase(t, from, from + (if (signature) 1f else 1.2f))
            val letter = soft(raw)
            // Movement lands softly (expo-out) while the opacity still fades in evenly.
            val rise = if (signature) 0f else 2.4f * (1f - expoOut(raw))
            val outline = if (signature) {
                soft(phase(t, from, from + 0.4f)) * (1f - soft(phase(t, from + 0.4f, from + 0.95f)))
            } else 0f
            if (letter <= 0f && outline <= 0f) return@forEachIndexed
            if (letter > 0f && !frame.lite) {
                // Soft contact shadow: three widening, fading copies below the glyph.
                for (i in GLYPH_SHADOW_SPREADS.indices) {
                    val spread = GLYPH_SHADOW_SPREADS[i]
                    withTransform({
                        translate(x + spread * 0.25f, rise + spread)
                        scale(GLYPH_SCALE, -GLYPH_SCALE, pivot = Offset.Zero)
                    }) {
                        drawPath(glyph, Color.Black.copy(alpha = 0.16f * letter / (i + 1)))
                    }
                }
            }
            if (letter in 0.001f..0.999f && !frame.lite) {
                // Arriving out of focus: two faint ghosts close in on the glyph as it settles.
                val spread = 1.4f * (1f - letter)
                for (ghost in 0..1) {
                    val dy = if (ghost == 0) -spread else spread
                    withTransform({
                        translate(x, rise + dy)
                        scale(GLYPH_SCALE, -GLYPH_SCALE, pivot = Offset.Zero)
                    }) {
                        drawPath(glyph, frame.ink.copy(alpha = frame.ink.alpha * letter * 0.22f))
                    }
                }
            }
            withTransform({
                translate(x, rise)
                scale(GLYPH_SCALE, -GLYPH_SCALE, pivot = Offset.Zero)
            }) {
                if (outline > 0f) {
                    drawPath(glyph, frame.ink.copy(alpha = frame.ink.alpha * outline * 0.28f), style = Stroke(16f, join = StrokeJoin.Round))
                }
                if (letter > 0f) drawPath(glyph, frame.ink.copy(alpha = frame.ink.alpha * letter))
                // One glint travels across the finished lettering, then never again.
                if (letter > 0.98f && sheen > 0f) {
                    val bandX = (sheenCenter - x) / GLYPH_SCALE
                    val half = 9f / GLYPH_SCALE
                    drawPath(glyph, Brush.linearGradient(
                        0f to Color.Transparent,
                        0.5f to Color.White.copy(alpha = 0.55f * sheen),
                        1f to Color.Transparent,
                        start = Offset(bandX - half, -half * 0.6f),
                        end = Offset(bandX + half, half * 0.6f),
                    ))
                }
            }
        }
        if (line > 0f) {
            // Switches on like a screen: a bright line, opening to the full badge.
            val open = soft(phase(t, badgeFrom + 0.3f, badgeFrom + 1.1f))
            val height = BADGE_SIZE.height * (0.08f + 0.92f * open)
            val middle = BADGE_TOP_LEFT.y + BADGE_SIZE.height / 2f
            val radius = minOf(4f, height / 2f)
            drawRoundRect(
                lerp(frame.accent, Color.White, 0.5f * (1f - open)).copy(alpha = line),
                topLeft = Offset(BADGE_TOP_LEFT.x, middle - height / 2f),
                size = Size(BADGE_SIZE.width, height),
                cornerRadius = CornerRadius(radius, radius),
            )
            val label = soft(phase(t, badgeFrom + 0.8f, badgeFrom + 1.6f))
            if (label > 0f) {
                frame.wordmark.badgeLabel.forEach { (x, glyph) ->
                    withTransform({
                        translate(LABEL_ORIGIN.x + x, LABEL_ORIGIN.y)
                        scale(LABEL_SCALE, -LABEL_SCALE, pivot = Offset.Zero)
                    }) {
                        drawPath(glyph, frame.cutout.copy(alpha = label))
                    }
                }
            }
        }
    }
}

/** Two or three wide pools of the accents drift on long, unrelated periods; the icon settles into the wordmark. */
private fun DrawScope.drawLightField(frame: IntroFrame) {
    val t = frame.seconds
    val gather = soft(phase(t, 0f, 2.6f)) * (0.85f + 0.15f * frame.breath)
    val span = size.maxDimension
    val stage = stageCenter()
    lightPool(
        frame,
        frame.accent,
        Offset(size.width * (0.36f + 0.07f * drift(t, 19f)), stage.y + size.height * 0.05f * drift(t, 23f, 1f)),
        span * 0.55f, 0.22f * gather,
    )
    lightPool(
        frame,
        frame.second,
        Offset(size.width * (0.64f + 0.06f * drift(t, 21f, 2f)), stage.y + size.height * 0.06f * drift(t, 17f, 4f)),
        span * 0.48f, 0.18f * gather,
    )
    if (!frame.lite) {
        lightPool(
            frame,
            lerp(frame.accent, frame.second, 0.5f),
            Offset(size.width * (0.5f + 0.12f * drift(t, 29f, 3f)), size.height * (0.2f + 0.06f * drift(t, 31f))),
            span * 0.4f, 0.10f * gather,
        )
    }
    drawWordmark(frame, stage, size.minDimension * 0.62f, start = 0.5f, fromIcon = true)
}

/** Light rises slowly from below the screen edge like early morning; the wordmark appears in the upper calm. */
private fun DrawScope.drawDaybreak(frame: IntroFrame) {
    val t = frame.seconds
    val rise = soft(phase(t, 0f, 3.6f))
    val glow = 0.85f + 0.15f * frame.breath
    val sun = Offset(center.x, size.height * (1.38f - 0.2f * rise))
    lightPool(frame, lerp(frame.second, frame.accent, 0.35f), sun, size.width * 0.8f, 0.26f * rise * glow, squash = 0.6f)
    lightPool(frame, lerp(frame.second, Color.White, 0.3f), sun, size.width * 0.38f, 0.16f * rise * glow, squash = 0.5f)
    drawRect(
        Brush.verticalGradient(
            0f to frame.accent.copy(alpha = 0.06f * rise),
            0.5f to Color.Transparent,
            startY = 0f,
            endY = size.height,
        ),
        blendMode = BlendMode.Plus,
    )
    drawWordmark(frame, stageCenter(), size.minDimension * 0.62f, start = 0.9f, fromIcon = false)
}


/**
 * Signatur: a wide, low studio-light halo supporting the precisely drawn A and wordmark.
 * The light stays after the reveal; reduced/low mode keeps one steady gradient and halo.
 */
private fun DrawScope.drawSignatureBackdrop(frame: IntroFrame) {
    val presence = introBackdropPresence(frame.seconds)
    if (presence <= 0.002f) return

    val stage = stageCenter()
    val width = size.minDimension * 0.62f
    val reduced = frame.lite || frame.still
    val breathe = if (reduced) 0.88f else 0.78f + 0.22f * frame.breath

    // Lift the dark backdrop gently, without brightening the space reserved for status.
    drawRect(
        Brush.verticalGradient(
            0f to frame.accent.copy(alpha = 0.035f * presence),
            0.52f to frame.second.copy(alpha = 0.012f * presence),
            1f to Color.Transparent,
            startY = 0f,
            endY = size.height * 0.85f,
        ),
        blendMode = BlendMode.Plus,
    )
    // Horizontally stretched light behind the lettering; no hard line or moving shapes.
    lightPool(
        frame,
        lerp(frame.accent, frame.second, 0.22f),
        at = Offset(stage.x, stage.y - width * 0.015f),
        radius = width * 1.08f,
        alpha = 0.15f * presence * breathe,
        squash = 0.30f,
    )
    if (!reduced) {
        // A slightly warmer pocket of light gives the first glyph a gentle visual anchor.
        lightPool(
            frame,
            frame.accent,
            at = Offset(stage.x - width * 0.33f, stage.y),
            radius = width * 0.48f,
            alpha = 0.095f * presence * breathe,
            squash = 0.60f,
        )
    }
}

/** A quiet line-signature: the native A is traced, glyph outlines settle into ink. */
private fun DrawScope.drawSignature(frame: IntroFrame) {
    val t = frame.seconds
    val stage = stageCenter()
    val width = size.minDimension * 0.62f
    drawSignatureBackdrop(frame)
    if (!frame.lite && !frame.still) {
        val trace = soft(phase(t, 0.25f, 1.0f)) * (1f - soft(phase(t, 1.5f, 3.3f)))
        val idle = soft(phase(t, 4.1f, 4.8f))
        val glow = 0.055f * trace + 0.015f * idle * (0.65f + 0.35f * frame.breath)
        lightPool(frame, frame.accent, Offset(stage.x - width * 0.43f, stage.y), width * 0.20f, glow)
    }
    drawWordmark(frame, stage, width, start = 0.4f, fromIcon = false, signature = true)
}

/**
 * Soft timing envelope for a sweeping Prism light. The gradient itself now fades to zero
 * around its elliptical footprint instead of ending on a polygon silhouette.
 */
internal fun prismRibbonEnvelope(progress: Float): Float {
    val u = progress.coerceIn(0f, 1f)
    val edge = minOf(u, 1f - u)
    return soft((edge / 0.18f).coerceIn(0f, 1f))
}

/**
 * GPU-friendly soft light beam with Gaussian-style radial falloff.
 *
 * Rotating and stretching a shaded ellipse avoids tessellated cone polygons: no triangular
 * facets, clipped end caps or sharp silhouette, even on portrait/4K surfaces. One gradient
 * draw per beam also reduces fill/geometry work relative to the old 20-segment path.
 */
private fun DrawScope.prismRibbon(
    x: Float,
    top: Float,
    bottom: Float,
    width: Float,
    slant: Float,
    color: Color,
    opacity: Float,
) {
    if (opacity <= 0.002f || bottom <= top || width <= 0f) return
    val height = bottom - top
    val length = kotlin.math.sqrt(height * height + slant * slant).coerceAtLeast(1f)
    val radius = length * 0.5f
    val angle = -kotlin.math.atan2(slant, height) * (180f / PI.toFloat())
    val beam = Brush.radialGradient(
        0f to color.copy(alpha = opacity * 0.82f),
        0.22f to color.copy(alpha = opacity * 0.55f),
        0.50f to color.copy(alpha = opacity * 0.20f),
        0.78f to color.copy(alpha = opacity * 0.045f),
        1f to Color.Transparent,
        center = Offset.Zero, radius = radius,
    )
    withTransform({
        translate(x, (top + bottom) * 0.5f)
        rotate(angle, pivot = Offset.Zero)
        scale(width / length, 1f, pivot = Offset.Zero)
    }) {
        drawCircle(beam, radius = radius, center = Offset.Zero, blendMode = BlendMode.Plus)
    }
}

/**
 * Prisma: broad color pools and translucent diagonal facets stay behind the light sweep.
 * Keeping the settled background prevents the intro from returning to a blank screen on WOL.
 */
private fun DrawScope.drawPrismBackdrop(frame: IntroFrame) {
    val presence = introBackdropPresence(frame.seconds)
    if (presence <= 0.002f) return

    val stage = stageCenter()
    val width = size.minDimension * 0.62f
    val reduced = frame.lite || frame.still
    val breathe = if (reduced) 0.88f else 0.78f + 0.22f * frame.breath
    val driftX = if (reduced) 0f else 0.018f * drift(frame.seconds, 27f)

    drawRect(
        Brush.verticalGradient(
            0f to frame.second.copy(alpha = 0.022f * presence),
            0.65f to Color.Transparent,
            startY = 0f,
            endY = size.height * 0.80f,
        ),
        blendMode = BlendMode.Plus,
    )
    lightPool(
        frame,
        lerp(frame.accent, frame.second, 0.20f),
        at = Offset(size.width * (0.29f + driftX), stage.y - width * 0.08f),
        radius = size.maxDimension * 0.41f,
        alpha = 0.13f * presence * breathe,
        squash = 0.55f,
    )
    lightPool(
        frame,
        lerp(frame.second, frame.accent, 0.30f),
        at = Offset(size.width * (0.71f - driftX), stage.y + width * 0.05f),
        radius = size.maxDimension * 0.37f,
        alpha = 0.11f * presence * breathe,
        squash = 0.54f,
    )
    if (!reduced) {
        // These wide, near-transparent facets form the background, not moving foreground beams.
        prismRibbon(
            x = size.width * (0.30f + driftX),
            top = 0f, bottom = size.height * 0.78f,
            width = size.width * 0.45f, slant = size.width * 0.28f,
            color = frame.accent, opacity = 0.075f * presence * breathe,
        )
        prismRibbon(
            x = size.width * (0.73f - driftX),
            top = 0f, bottom = size.height * 0.78f,
            width = size.width * 0.37f, slant = -size.width * 0.20f,
            color = frame.second, opacity = 0.060f * presence * breathe,
        )
        // A low, blurred reflection adds depth without touching the bottom status area.
        lightPool(
            frame,
            lerp(frame.accent, frame.second, 0.48f),
            at = Offset(stage.x, stage.y + width * 0.17f),
            radius = width * 0.77f,
            alpha = 0.048f * presence * breathe,
            squash = 0.18f,
        )
    }
}

/** Two soft refracted light planes reveal the logo; a restrained glint crosses the final wordmark. */
private fun DrawScope.drawPrism(frame: IntroFrame) {
    val t = frame.seconds
    val stage = stageCenter()
    val wordWidth = size.minDimension * 0.62f
    drawPrismBackdrop(frame)
    if (!frame.lite && !frame.still) {
        val intensity = soft(phase(t, 0f, 0.9f)) * (1f - soft(phase(t, 3.5f, 5.15f)))
        val crossing = soft(phase(t, 0.2f, 4.4f))
        val sweepFade = prismRibbonEnvelope(crossing)
        prismRibbon(
            x = size.width * (-0.18f + 1.25f * crossing),
            top = 0f, bottom = size.height,
            width = size.width * 0.32f, slant = size.width * 0.28f,
            color = frame.accent, opacity = 0.15f * intensity * sweepFade,
        )
        prismRibbon(
            x = size.width * (1.15f - 1.04f * crossing),
            top = 0f, bottom = size.height,
            width = size.width * 0.25f, slant = -size.width * 0.17f,
            color = frame.second, opacity = 0.12f * intensity * sweepFade,
        )
    }

    // The logo never changes position or scale as the planes pass.
    drawWordmark(frame, stage, wordWidth, start = 0.6f, fromIcon = false, fixedPeak = true)

    if (!frame.lite && !frame.still) {
        val sheen = soft(phase(t, 2.0f, 2.25f)) * (1f - soft(phase(t, 4.5f, 5.1f)))
        val sweep = soft(phase(t, 2.0f, 4.7f))
        prismRibbon(
            x = stage.x + wordWidth * (-0.56f + 1.12f * sweep),
            top = stage.y - wordWidth * 0.11f,
            bottom = stage.y + wordWidth * 0.11f,
            width = wordWidth * 0.09f, slant = wordWidth * 0.075f,
            color = lerp(frame.second, Color.White, 0.35f),
            opacity = 0.10f * sheen * prismRibbonEnvelope(sweep),
        )
        val idle = soft(phase(t, 5.1f, 5.7f))
        lightPool(frame, lerp(frame.accent, frame.second, frame.breath), stage, wordWidth * 0.65f,
            0.015f * idle * (0.65f + 0.35f * frame.breath), squash = 0.22f)
    }
}
