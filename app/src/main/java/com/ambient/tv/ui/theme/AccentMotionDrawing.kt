package com.ambient.tv.ui.theme

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.DrawStyle
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.LinearGradientShader
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.sin

/**
 * Peak opacity of one gesture, for a stroke (border) or a fill. Callers scale it by their own
 * emphasis. The border carries each gesture; behind text the surface part stays subtle,
 * because ControlColors reserves this fill peak plus the material wash in its 4.5:1
 * text-contrast budget. Halo animates its halo stroke instead (see InteractionStyle).
 */
internal fun accentMotionPeakAlpha(gesture: AccentGesture, stroke: Boolean): Float = when (gesture) {
    AccentGesture.BREATH -> if (stroke) .28f else .30f
    AccentGesture.SHEEN -> if (stroke) .55f else .07f
    AccentGesture.GLINT -> if (stroke) .95f else .10f
    AccentGesture.FLASH -> if (stroke) .90f else .10f
    AccentGesture.HALO -> 0f
    AccentGesture.IRIDESCENCE -> if (stroke) .85f else .07f
    AccentGesture.LAMP -> if (stroke) .70f else .045f
    AccentGesture.SPARKLE -> if (stroke) .90f else .10f
    AccentGesture.SMOKE -> if (stroke) .60f else .08f
    AccentGesture.GLOSS -> if (stroke) .90f else .08f
    AccentGesture.ENGRAVING -> if (stroke) .85f else .12f
    AccentGesture.NAP -> if (stroke) .60f else .10f
    AccentGesture.SPARK -> if (stroke) 1f else .08f
    AccentGesture.BRUSHED -> if (stroke) .75f else .10f
}

/** The gesture a material shows when the motion choice matches it. */
internal fun accentMotionPeakAlpha(style: AccentStyle, stroke: Boolean): Float =
    accentMotionPeakAlpha(style.gesture, stroke)

/** Thin progress tracks carry no text: they show the gesture at a share of the border peak. */
private const val TRACK_MOTION_SHARE = .6f

/**
 * Each gesture is subtle, on the border and on the surface:
 * - Light: border and surface breathe once.
 * - Satin: a broad, soft sheen glides across and briefly lifts top and bottom edge.
 * - Glass: a glint runs along the upper edge, like light catching a glass rim.
 * - Chrome (metal): a fast, narrow angled flash.
 * - Glow: nothing here; its halo breathes.
 * - Pearl: the accent's neighbouring hues travel once around the border and flow across.
 * - Ceramic: a soft lamp reflection wanders along the top of the glaze.
 * - Facet: the border's corners and a few planes sparkle one after another.
 * - Smoke: a soft, edgeless veil drifts through.
 * - Gloss: a narrow streak glides along the upper reflection band.
 * - Engraving: a passing band lights only fine engraved waves.
 * - Nap: shade then light sweep across, like brushing velvet against the pile.
 * - Spark: a single bright point runs once around the outline.
 * - Brushed: a soft band travels down across fine hairlines.
 * Gestures are independent of the material (AccentGesture); each draws its own structure.
 * Geometry is in dp, independent of the control's aspect ratio. Brushes that depend on the
 * phase are created when needed; repeated border passes reuse the same gradient.
 * Only the focused control (or its card) owns a clock.
 * All gradient stops, including transparent ones, retain the accent's color space.
 */
internal class AccentMotionPaints(private val accent: Color, val gesture: AccentGesture) {
    /** The gesture the material pairs with by default. */
    constructor(accent: Color, style: AccentStyle) : this(accent, style.gesture)

    private fun blend(target: Color, fraction: Float) = lerp(accent, target.convert(accent.colorSpace), fraction)
    // White-on-white has no visible motion. Very light accents use a slightly shaded light
    // and glint, which keeps every gesture readable (including HDR white).
    private val veryLight = accent.luminance() > .8f
    private val light = if (veryLight) blend(Color.Black, .18f) else blend(Color.White, .30f)
    private val glint = if (veryLight) blend(Color.Black, .22f) else blend(Color.White, .48f)
    private val clearLight = light.copy(alpha = 0f)
    private val clearGlint = glint.copy(alpha = 0f)
    private val cool = accentHueShift(accent, -30f).let { lerp(it, light, .35f) }
    private val warm = accentHueShift(accent, 30f).let { lerp(it, light, .35f) }
    private val solidLight = SolidColor(light)
    // These colors depend only on the owning paint's immutable accent, not the arc position.
    private val shade = blend(Color.Black, .45f)
    private val pearlColors = if (gesture == AccentGesture.IRIDESCENCE)
        listOf(cool.copy(alpha = 0f), cool, light, warm, warm.copy(alpha = 0f)) else emptyList()
    // Draw-cache-owned, bounded to one stroke gradient. Repeated halo/border passes
    // share phase, size and density; alpha and stroke width are applied by the caller.
    private var strokeBrush: Brush? = null
    private var strokePhase = Float.NaN
    private var strokeWidth = Float.NaN
    private var strokeHeight = Float.NaN
    private var strokeDensity = Float.NaN

    private inline fun motionBrush(
        stroke: Boolean, phase: Float, width: Float, height: Float, density: Float,
        build: () -> Brush,
    ): Brush {
        if (!stroke) return build()
        val cached = strokeBrush
        if (cached != null && phase.toRawBits() == strokePhase.toRawBits() &&
            width.toRawBits() == strokeWidth.toRawBits() && height.toRawBits() == strokeHeight.toRawBits() &&
            density.toRawBits() == strokeDensity.toRawBits()
        ) return cached
        return build().also {
            strokeBrush = it
            strokePhase = phase
            strokeWidth = width
            strokeHeight = height
            strokeDensity = density
        }
    }

    private fun passes(
        scope: DrawScope,
        frame: AccentMotionFrame?,
        emphasis: Float,
        stroke: Boolean,
        peak: Float = accentMotionPeakAlpha(gesture, stroke),
        draw: (Brush, Float) -> Unit,
    ) {
        if (frame == null || !frame.strength.isFinite() || !frame.phase.isFinite() ||
            frame.strength <= 0f || !emphasis.isFinite() || emphasis <= 0f) return
        val w = scope.size.width
        val h = scope.size.height
        if (w <= 0f || h <= 0f) return
        val phase = frame.phase.coerceIn(0f, 1f)
        val alpha = frame.strength.coerceIn(0f, 1f) * emphasis.coerceIn(0f, 1f) * peak
        if (alpha <= 0f) return
        val dp = scope.density
        when (gesture) {
            AccentGesture.BREATH -> draw(solidLight, alpha)
            AccentGesture.SHEEN -> {
                val band = maxOf(60f * dp, w * .6f)
                val x = -band + phase * (w + band)
                draw(motionBrush(stroke, phase, w, h, dp) {
                    Brush.linearGradient(0f to clearLight, .5f to light, 1f to clearLight,
                        start = Offset(x, 0f), end = Offset(x + band, 0f))
                }, alpha)
            }
            AccentGesture.GLINT -> {
                val radius = 17f * dp
                val x = -radius + phase * (w + 2f * radius)
                draw(motionBrush(stroke, phase, w, h, dp) {
                    Brush.radialGradient(0f to glint, 1f to clearGlint,
                        center = Offset(x, 0f), radius = radius)
                }, alpha)
            }
            AccentGesture.FLASH -> {
                val band = 12f * dp
                // Band lines tilted 22° from vertical; the gradient runs along their normal.
                val nx = .927f
                val ny = .375f
                val x = -2f * band + phase * (w + 4f * band)
                val cx = x
                val cy = h / 2f
                draw(motionBrush(stroke, phase, w, h, dp) {
                    Brush.linearGradient(0f to clearGlint, .5f to glint, 1f to clearGlint,
                        start = Offset(cx - nx * band / 2f, cy - ny * band / 2f),
                        end = Offset(cx + nx * band / 2f, cy + ny * band / 2f))
                }, alpha)
            }
            AccentGesture.HALO -> Unit
            AccentGesture.IRIDESCENCE -> if (stroke) {
                // One iridescent arc travels once around the outline.
                draw(motionBrush(stroke, phase, w, h, dp) { pearlSweepBrush(phase, w, h) }, alpha)
            } else {
                val span = w * 2f
                val shift = phase * span
                draw(Brush.linearGradient(
                    0f to cool, .25f to accent, .5f to warm, .75f to accent, 1f to cool,
                    start = Offset(-shift, 0f), end = Offset(-shift + span, 0f),
                    tileMode = TileMode.Repeated,
                ), alpha)
            }
            AccentGesture.LAMP -> {
                val radius = minOf(32f * dp, maxOf(h * .65f, 16f * dp))
                val x = -radius + phase * (w + 2f * radius)
                val y = h * .05f - radius * .35f * sin(PI.toFloat() * phase)
                draw(motionBrush(stroke, phase, w, h, dp) {
                    Brush.radialGradient(0f to light, 1f to clearLight,
                        center = Offset(x, y), radius = radius)
                }, alpha)
            }
            AccentGesture.SPARKLE -> {
                val count = if (stroke) 4 else 3
                val radius = (if (stroke) 8f else 9f) * dp
                val k = phase * count
                val index = k.toInt().coerceIn(0, count - 1)
                val point = if (stroke) when (index) {
                    0 -> Offset(0f, 0f)
                    1 -> Offset(w, 0f)
                    2 -> Offset(w, h)
                    else -> Offset(0f, h)
                } else when (index) {
                    0 -> Offset(w * .25f, h * .6f)
                    1 -> Offset(w * .55f, h * .3f)
                    else -> Offset(w * .8f, h * .6f)
                }
                val flash = sin(PI.toFloat() * (k - index)).let { it * it }
                draw(motionBrush(stroke, phase, w, h, dp) {
                    Brush.radialGradient(0f to glint, 1f to clearGlint,
                        center = point, radius = radius)
                }, alpha * flash)
            }
            AccentGesture.SMOKE -> {
                // A wide, edgeless haze: an ellipse twice as wide as it is tall.
                val ry = maxOf(h * .9f, 18f * dp)
                val rx = ry * 2.2f
                val x = -rx + phase * (w + 2f * rx)
                draw(motionBrush(stroke, phase, w, h, dp) {
                    SizedShaderBrush {
                        scaledRadialShader(Offset(x, h / 2f), rx, ry,
                            listOf(0f to light, .5f to light.copy(alpha = light.alpha * .45f), 1f to clearLight))
                    }
                }, alpha)
            }
            AccentGesture.GLOSS -> {
                // A long, narrow streak at the height of a lacquer reflection (the top edge on a rim).
                val length = maxOf(48f * dp, w * .3f)
                val x = -length + phase * (w + 2f * length)
                val y = if (stroke) 0f else h * .16f
                val half = if (stroke) 5f * dp else maxOf(2.5f * dp, h * .07f)
                draw(motionBrush(stroke, phase, w, h, dp) {
                    SizedShaderBrush {
                        val streak = LinearGradientShader(Offset(x, 0f), Offset(x + length, 0f),
                            listOf(clearGlint, glint, clearGlint), listOf(0f, .5f, 1f))
                        val band = LinearGradientShader(Offset(0f, y - half), Offset(0f, y + half),
                            listOf(clearGlint, glint, clearGlint), listOf(0f, .5f, 1f))
                        android.graphics.ComposeShader(streak, band, android.graphics.PorterDuff.Mode.DST_IN)
                    }
                }, alpha)
            }
            AccentGesture.ENGRAVING -> {
                val band = maxOf(56f * dp, w * .45f)
                val x = -band + phase * (w + 2f * band)
                draw(motionBrush(stroke, phase, w, h, dp) {
                    SizedShaderBrush {
                        val lit = LinearGradientShader(Offset(x, 0f), Offset(x + band, 0f),
                            listOf(clearGlint, glint, clearGlint), listOf(0f, .5f, 1f))
                        android.graphics.ComposeShader(lit, AccentPattern.GUILLOCHE.maskShader(),
                            android.graphics.PorterDuff.Mode.DST_IN)
                    }
                }, alpha)
            }
            AccentGesture.NAP -> {
                val band = maxOf(80f * dp, w * .7f)
                val x = -band + phase * (w + 2f * band)
                draw(motionBrush(stroke, phase, w, h, dp) {
                    Brush.linearGradient(0f to shade.copy(alpha = 0f), .35f to shade, .65f to light, 1f to clearLight,
                        start = Offset(x, 0f), end = Offset(x + band, 0f))
                }, alpha)
            }
            AccentGesture.SPARK -> {
                // One point travels clockwise around the bounds, from the top-left corner.
                val perimeter = 2f * (w + h)
                val d = phase * perimeter
                val point = when {
                    d < w -> Offset(d, 0f)
                    d < w + h -> Offset(w, d - w)
                    d < 2f * w + h -> Offset(w - (d - w - h), h)
                    else -> Offset(0f, h - (d - 2f * w - h))
                }
                val radius = (if (stroke) 6f else 10f) * dp
                draw(motionBrush(stroke, phase, w, h, dp) {
                    Brush.radialGradient(0f to glint, .35f to glint.copy(alpha = glint.alpha * .55f), 1f to clearGlint,
                        center = point, radius = radius)
                }, alpha)
            }
            AccentGesture.BRUSHED -> {
                val band = maxOf(h * .6f, 14f * dp)
                val y = -band + phase * (h + 2f * band)
                draw(motionBrush(stroke, phase, w, h, dp) {
                    SizedShaderBrush {
                        val lit = LinearGradientShader(Offset(0f, y), Offset(0f, y + band),
                            listOf(clearLight, light, clearLight), listOf(0f, .5f, 1f))
                        android.graphics.ComposeShader(lit, AccentPattern.HAIRLINE.maskShader(),
                            android.graphics.PorterDuff.Mode.DST_IN)
                    }
                }, alpha)
            }
        }
    }

    private fun pearlSweepBrush(phase: Float, width: Float, height: Float): Brush {
        val steps = 24
        val stops = Array(steps + 1) { i ->
            val position = i / steps.toFloat()
            val t = ((position - phase) % 1f + 1f) % 1f
            position to pearlArc(t)
        }
        return Brush.sweepGradient(*stops, center = Offset(width / 2f, height / 2f))
    }

    /** Pearl's travelling arc: transparent, cool hue, light, warm hue, transparent. */
    private fun pearlArc(t: Float): Color {
        val stops = PEARL_ARC
        if (t >= stops.last()) return clearLight
        for (i in 1 until stops.size) {
            if (t <= stops[i]) {
                val f = (t - stops[i - 1]) / (stops[i] - stops[i - 1])
                return lerp(pearlColors[i - 1], pearlColors[i], f.coerceIn(0f, 1f))
            }
        }
        return clearLight
    }

    fun drawOutline(
        scope: DrawScope,
        outline: Outline,
        frame: AccentMotionFrame?,
        emphasis: Float = 1f,
        drawStyle: DrawStyle = Fill,
    ) = passes(scope, frame, emphasis, drawStyle is Stroke) { brush, alpha ->
        scope.drawOutline(outline, brush, alpha = alpha, style = drawStyle)
    }

    fun drawProgress(
        scope: DrawScope,
        frame: AccentMotionFrame?,
        fraction: Float,
        fromRight: Boolean,
        radius: Float,
    ) {
        val bounded = if (fraction.isFinite()) fraction.coerceIn(0f, 1f) else 0f
        val width = scope.size.width * bounded
        if (width <= 0f || scope.size.height <= 0f) return
        // Draw exactly the filled geometry in the full-track scope. Neither the gradient's
        // coordinates nor the progress endpoint depends on the decorative phase.
        passes(scope, frame, .75f, stroke = false,
            peak = accentMotionPeakAlpha(gesture, stroke = true) * TRACK_MOTION_SHARE) { brush, alpha ->
            scope.drawRoundRect(
                brush = brush,
                topLeft = Offset(if (fromRight) scope.size.width - width else 0f, 0f),
                size = Size(width, scope.size.height),
                cornerRadius = CornerRadius(radius, radius),
                alpha = alpha,
            )
        }
    }

    private companion object {
        val PEARL_ARC = floatArrayOf(0f, .11f, .19f, .28f, .39f)
    }
}

internal fun DrawScope.drawAccentProgressMotion(
    paints: AccentMotionPaints,
    motion: AccentMotionFrame?,
    fraction: Float,
    fromRight: Boolean = false,
    radius: Float = size.height / 2f,
) = paints.drawProgress(this, motion, fraction, fromRight, radius)
