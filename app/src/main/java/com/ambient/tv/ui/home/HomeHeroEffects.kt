package com.ambient.tv.ui.home

import android.graphics.BlendMode
import android.graphics.ComposeShader
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.LinearGradientShader
import androidx.compose.ui.graphics.RadialGradientShader
import androidx.compose.ui.graphics.Shader
import androidx.compose.ui.graphics.SweepGradientShader
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import com.ambient.tv.data.local.HomeHeroStyle
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

/** Fades moving Home Prism lights smoothly as they appear and vanish (0 and 1 are dark, 0.5 is full). */
internal fun homePrismBeamEnvelope(progress: Float): Float {
    val s = sin(progress.coerceIn(0f, 1f) * PI).toFloat()
    return s * s
}

/** Muted spectrum for the Prism fan, red to violet, pulled towards the artwork color. */
internal fun homePrismSpectrum(artwork: Color): List<Color> = listOf(
    Color(0xFFF06A6A), Color(0xFFF0A060), Color(0xFFE8DC78), Color(0xFF7CD69A), Color(0xFF6CC8E8), Color(0xFF9A86F0),
).map { lerp(it, artwork, 0.30f) }

/**
 * Stops of an angular light profile centered at half a turn (0.5) for a sweep gradient: transparent
 * outside, [colors] spread over ±[half] (fractions of a turn) and a soft [feather] on both sides.
 */
internal fun homeAngularStops(half: Float, feather: Float, colors: List<Color>): Pair<List<Color>, List<Float>> {
    val h = half.coerceIn(0.001f, 0.2f)
    val f = feather.coerceIn(0f, 0.2f)
    val stops = mutableListOf(0f, 0.5f - h - f)
    val tints = mutableListOf(Color.Transparent, Color.Transparent)
    colors.forEachIndexed { index, color ->
        stops += 0.5f - h + 2f * h * index / (colors.size - 1).coerceAtLeast(1)
        tints += color
    }
    stops += listOf(0.5f + h + f, 1f)
    tints += listOf(Color.Transparent, Color.Transparent)
    return tints to stops
}

/**
 * Draw-only motion in the hero's own layer: no bitmap reloads, blur surfaces or row recomposition.
 * Every soft light is a gradient drawn with a dithering paint: at the low opacities used here an
 * undithered 8-bit gradient shows as rings and steps on a large dark TV picture.
 */
internal fun Modifier.fancyHeroAmbient(
    style: String,
    artworkAccent: () -> Color,
    secondary: Color,
    phase: () -> Float,
    reveal: () -> Float,
    motionStrength: Float,
    intensityScale: Float,
    radiusScale: Float,
    focusTravel: () -> Float = { 0.42f },
): Modifier = drawWithCache {
    val color = artworkAccent()
    val strength = intensityScale.coerceIn(0f, 100f / 60f) * motionStrength
    val width = size.width
    val height = size.height
    // No draw consumer: avoid constructing any paths or gradients for an empty/disabled layer.
    if (!(strength > 0f && width > 0f && height > 0f)) return@drawWithCache onDrawBehind { }
    val classic = style == HomeHeroStyle.AURORA || style == HomeHeroStyle.CINEMA || style == HomeHeroStyle.PRISM
    val spread = radiusScale.coerceIn(0.72f, 1.32f)
    val cool = lerp(color, Color(0xFF79AFFF), 0.55f)
    val warm = lerp(color, Color(0xFFFFD394), 0.65f)
    // Framework paint: Compose's paint does not expose dithering.
    val light = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
    fun radial(radius: Float, vararg stops: Pair<Float, Color>, center: Offset = Offset.Zero): Shader =
        RadialGradientShader(center, radius.coerceAtLeast(1f), stops.map { it.second }, stops.map { it.first })
    fun vertical(from: Float, to: Float, colors: List<Color>): Shader =
        LinearGradientShader(Offset(0f, from), Offset(0f, to), colors)
    /** A sweep (angular) profile faded with distance by a radial mask: a soft cone of light from the origin. */
    fun cone(half: Float, feather: Float, colors: List<Color>, length: Float, vararg fade: Pair<Float, Float>): Shader {
        val (tints, stops) = homeAngularStops(half, feather, colors)
        val sweep = SweepGradientShader(Offset.Zero, tints, stops)
        val mask = radial(length, *fade.map { it.first to Color.White.copy(alpha = it.second) }.toTypedArray())
        return ComposeShader(sweep, mask, PorterDuff.Mode.DST_IN)
    }
    // Color-space interpolation is invariant across all stars and phase frames until this
    // draw cache is invalidated by an artwork accent change.
    val starTint = if (style == HomeHeroStyle.STARDUST) lerp(warm, Color.White, 0.5f) else null
    val ribbons = if (style == HomeHeroStyle.AURORA) List(4) { index ->
        val tint = when (index) {
            0 -> color
            1 -> cool
            2 -> lerp(color, secondary, 0.5f)
            else -> lerp(cool, warm, 0.35f)
        }
        // The counter-ribbon adds depth, not area.
        val weight = if (index == 3) 0.6f else 1f
        vertical(
            -height * 0.28f * spread, height * 0.42f * spread,
            listOf(
                Color.Transparent,
                tint.copy(alpha = 0.06f * strength * weight),
                tint.copy(alpha = 0.20f * strength * weight),
                tint.copy(alpha = 0.08f * strength * weight),
                Color.Transparent,
            ),
        )
    } else null
    val ribbon = if (style == HomeHeroStyle.AURORA) Path() else null
    // Cinema: soft cones of light, feathered at both ends (no hard beam ends).
    val beamWidth = width * 0.14f * spread
    val beamLength = height * 1.05f
    val beam = if (style == HomeHeroStyle.CINEMA) radial(
        beamLength,
        0f to warm.copy(alpha = 0.22f * strength),
        0.45f to warm.copy(alpha = 0.09f * strength),
        1f to Color.Transparent,
    ) else null
    // Prism: a thin white ray meets an invisible prism and fans out into a soft, muted spectrum.
    val prismFanLength = width * 0.95f
    val prismFan = if (style == HomeHeroStyle.PRISM) cone(
        half = 0.028f * spread, feather = 0.018f,
        colors = homePrismSpectrum(color).map { it.copy(alpha = 0.30f * strength) },
        length = prismFanLength,
        0f to 0f, 0.05f to 1f, 0.40f to 0.55f, 0.75f to 0.18f, 1f to 0f,
    ) else null
    // The incoming ray: a very narrow cone that is brightest where it meets the prism.
    val prismRayLength = width * 0.55f
    val prismRay = if (style == HomeHeroStyle.PRISM) cone(
        half = 0.0035f * spread, feather = 0.0035f,
        colors = listOf(0.5f, 1f, 0.5f).map { lerp(Color.White, color, 0.25f).copy(alpha = 0.28f * strength * it) },
        length = prismRayLength,
        0f to 1f, 0.5f to 0.45f, 1f to 0f,
    ) else null
    val prismGlintRadius = height * 0.07f * spread
    val prismGlint = if (style == HomeHeroStyle.PRISM) radial(
        prismGlintRadius,
        0f to Color.White.copy(alpha = 0.30f * strength),
        0.35f to lerp(Color.White, color, 0.5f).copy(alpha = 0.10f * strength),
        1f to Color.Transparent,
    ) else null
    val wash = if (classic) radial(
        width * 0.65f * spread,
        0f to color.copy(alpha = 0.12f * strength), 1f to Color.Transparent,
        center = Offset(width * 0.72f, height * 0.15f),
    ) else null
    val duskRadius = width * 0.72f * spread
    val duskWarm = if (style == HomeHeroStyle.DUSK) radial(
        duskRadius, 0f to warm.copy(alpha = 0.19f * strength), 0.5f to warm.copy(alpha = 0.07f * strength), 1f to Color.Transparent,
    ) else null
    val duskCool = if (style == HomeHeroStyle.DUSK) radial(
        duskRadius * 0.92f, 0f to cool.copy(alpha = 0.18f * strength), 0.5f to cool.copy(alpha = 0.06f * strength), 1f to Color.Transparent,
    ) else null
    // Tide: two broad bands of light drifting against each other with a slow tilt.
    val tideHalf = height * 0.22f * spread
    val tide = if (style == HomeHeroStyle.TIDE) List(2) { index ->
        val tint = if (index == 0) color else lerp(color, cool, 0.5f)
        val weight = if (index == 0) 1f else 0.8f
        vertical(
            -tideHalf, tideHalf,
            listOf(
                Color.Transparent,
                tint.copy(alpha = 0.05f * strength * weight),
                tint.copy(alpha = 0.15f * strength * weight),
                lerp(tint, secondary, 0.35f).copy(alpha = 0.06f * strength * weight),
                Color.Transparent,
            ),
        )
    } else null
    val focusRadius = width * 0.46f * spread
    val focusShader = if (style == HomeHeroStyle.FOCUS) radial(
        focusRadius, 0f to color.copy(alpha = 0.20f * strength), 0.5f to color.copy(alpha = 0.07f * strength), 1f to Color.Transparent,
    ) else null
    val moonRadius = width * 0.40f * spread
    val moonShader = if (style == HomeHeroStyle.MOON) radial(
        moonRadius,
        0f to lerp(cool, Color.White, 0.3f).copy(alpha = 0.14f * strength), 0.5f to cool.copy(alpha = 0.05f * strength), 1f to Color.Transparent,
    ) else null
    val mistRadius = width * 0.38f * spread
    val mistHalf = height * 0.16f * spread
    val mist = if (style == HomeHeroStyle.MIST) List(3) { index ->
        val tint = if (index == 1) lerp(color, cool, 0.4f) else color
        radial(mistRadius, 0f to tint.copy(alpha = 0.08f * strength), 0.5f to tint.copy(alpha = 0.03f * strength), 1f to Color.Transparent)
    } else null
    val candleRadius = width * 0.36f * spread
    val candleShader = if (style == HomeHeroStyle.CANDLE) radial(
        candleRadius,
        0f to warm.copy(alpha = 0.16f * strength), 0.5f to lerp(warm, color, 0.4f).copy(alpha = 0.05f * strength), 1f to Color.Transparent,
    ) else null
    // Ember: glowing, slightly stretched sparks over a faint heat glow at the bottom.
    val sparkRadius = 100f
    val spark = if (style == HomeHeroStyle.EMBER) radial(
        sparkRadius,
        0f to lerp(warm, Color.White, 0.35f).copy(alpha = 0.26f * strength),
        0.30f to warm.copy(alpha = 0.12f * strength),
        0.65f to color.copy(alpha = 0.03f * strength),
        1f to Color.Transparent,
    ) else null
    val heatRadius = width * 0.62f * spread
    val heat = if (style == HomeHeroStyle.EMBER) radial(
        heatRadius,
        0f to warm.copy(alpha = 0.09f * strength), 0.5f to color.copy(alpha = 0.03f * strength), 1f to Color.Transparent,
    ) else null
    // Projector: one flickering cone of light from above the frame, with dust drifting in it.
    val projectorHalf = 0.020f * spread
    val projectorLength = height * 1.45f
    val projector = if (style == HomeHeroStyle.PROJECTOR) {
        val beamTint = lerp(warm, Color.White, 0.4f)
        cone(
            half = projectorHalf, feather = 0.016f,
            colors = listOf(0.55f, 1f, 0.55f).map { beamTint.copy(alpha = 0.18f * strength * it) },
            length = projectorLength,
            0f to 1f, 0.55f to 0.5f, 1f to 0f,
        )
    } else null
    // Breath: a light that breathes from one point and drifts between the artwork color and a cool tint.
    val breathRadius = width * 0.62f * spread
    val breath = if (style == HomeHeroStyle.BREATH) radial(
        breathRadius, 0f to color.copy(alpha = 0.16f * strength), 0.5f to color.copy(alpha = 0.05f * strength), 1f to Color.Transparent,
    ) else null
    val breathCool = if (style == HomeHeroStyle.BREATH) radial(
        breathRadius,
        0f to lerp(cool, color, 0.3f).copy(alpha = 0.12f * strength), 0.5f to cool.copy(alpha = 0.04f * strength), 1f to Color.Transparent,
    ) else null
    onDrawBehind {
        val canvas = drawContext.canvas.nativeCanvas
        fun paint(shader: Shader, alpha: Float = 1f, blend: BlendMode = BlendMode.SRC_OVER): Paint = light.apply {
            this.shader = shader
            this.alpha = (alpha.coerceIn(0f, 1f) * 255f).toInt()
            blendMode = blend
        }
        clipRect {
            if (classic) canvas.drawRect(0f, 0f, width, height, paint(checkNotNull(wash)))
            val t = phase()
            when (style) {
                HomeHeroStyle.AURORA -> {
                    val path = checkNotNull(ribbon)
                    val shaders = checkNotNull(ribbons)
                    repeat(4) { index ->
                        val dir = if (index == 3) -1f else 1f
                        val wave = sin((t * 2f + index * 0.55f) * PI).toFloat()
                        val bend = dir * height * (0.12f + wave * 0.18f * motionStrength)
                        val centerY = height * (0.10f + index * 0.16f)
                        val thickness = height * 0.24f * spread
                        path.reset()
                        path.moveTo(-width * 0.1f, -thickness)
                        path.cubicTo(width * 0.28f, bend - thickness, width * 0.65f, -bend - thickness, width * 1.1f, -thickness)
                        path.lineTo(width * 1.1f, thickness)
                        path.cubicTo(width * 0.65f, -bend + thickness, width * 0.28f, bend + thickness, -width * 0.1f, thickness)
                        path.close()
                        withTransform({ translate(0f, centerY); rotate(-8f + index * 4.5f, Offset.Zero) }) {
                            canvas.drawPath(path, paint(shaders[index]))
                        }
                    }
                }
                HomeHeroStyle.CINEMA -> {
                    repeat(3) { index ->
                        val x = width * (0.40f + index * 0.25f + (t - 0.5f) * 0.14f * motionStrength)
                        withTransform({
                            translate(x, height * 0.30f)
                            rotate(24f + index * 7f, Offset.Zero)
                            scale(beamWidth / beamLength, 1f, Offset.Zero)
                        }) {
                            canvas.drawCircle(0f, 0f, beamLength, paint(checkNotNull(beam), blend = BlendMode.PLUS))
                        }
                    }
                    // Fixed seeds keep particles stable across focus/metadata updates.
                    val dots = if (motionStrength < 0.5f) 8 else 16
                    repeat(dots) { index ->
                        val seed = index * 0.618034f
                        val x = width * ((seed % 1f) + sin((t * 2f + index) * PI).toFloat() * 0.02f * motionStrength)
                        val y = height * (((index * 0.381966f) % 1f) * 0.8f + (t - 0.5f) * 0.10f * motionStrength)
                        val twinkle = 0.5f + 0.5f * sin((t * 2f + seed) * PI).toFloat()
                        val radius = (4f + index % 4 * 2f) * density * spread.coerceAtMost(1.15f)
                        drawCircle(warm.copy(alpha = 0.03f * strength * twinkle), radius * 2.2f, Offset(x, y))
                        drawCircle(warm.copy(alpha = (0.08f + twinkle * 0.10f) * strength), radius, Offset(x, y))
                    }
                }
                HomeHeroStyle.PRISM -> {
                    // The prism drifts a little, the fan turns and breathes slowly; a new hero fades it in.
                    val a = (t * PI).toFloat()
                    val opening = reveal().coerceIn(0f, 1f)
                    val show = 0.35f + 0.65f * opening
                    val at = Offset(
                        width * (0.30f + 0.04f * motionStrength * sin(a)),
                        height * (0.30f + 0.04f * motionStrength * cos(a)),
                    )
                    val rayAngle = 205f + 3f * motionStrength * sin(a)
                    withTransform({ translate(at.x, at.y); rotate(rayAngle - 180f, Offset.Zero) }) {
                        canvas.drawCircle(0f, 0f, prismRayLength, paint(checkNotNull(prismRay), show, BlendMode.PLUS))
                    }
                    val fanAngle = 14f + 9f * motionStrength * sin(a)
                    val breathe = 0.9f + 0.1f * sin(a * 2f)
                    withTransform({
                        translate(at.x, at.y)
                        // The sweep profile is centered at half a turn: turn it onto the fan direction.
                        rotate(fanAngle - 180f, Offset.Zero)
                        scale(breathe * (0.55f + 0.45f * opening), breathe * (0.55f + 0.45f * opening), Offset.Zero)
                    }) {
                        canvas.drawCircle(0f, 0f, prismFanLength, paint(checkNotNull(prismFan), show, BlendMode.PLUS))
                    }
                    // A soft glint where the ray splits, brightest while a new hero opens.
                    val glint = 0.6f + 0.4f * maxOf(homePrismBeamEnvelope(opening), 0.5f + 0.5f * sin(a * 3f))
                    withTransform({ translate(at.x, at.y) }) {
                        canvas.drawCircle(0f, 0f, prismGlintRadius, paint(checkNotNull(prismGlint), glint * show, BlendMode.PLUS))
                    }
                }
                HomeHeroStyle.DUSK -> {
                    val angle = (t * 2f * PI).toFloat()
                    val travel = 0.14f * motionStrength
                    val warmAt = Offset(
                        width * (0.28f + travel * sin(angle)),
                        height * (0.74f + 0.10f * motionStrength * sin(angle * 2f)),
                    )
                    val coolAt = Offset(
                        width * (0.74f + travel * sin(angle + PI.toFloat())),
                        height * (0.22f + 0.08f * motionStrength * cos(angle)),
                    )
                    withTransform({ translate(warmAt.x, warmAt.y) }) {
                        canvas.drawCircle(0f, 0f, duskRadius, paint(checkNotNull(duskWarm)))
                    }
                    withTransform({ translate(coolAt.x, coolAt.y) }) {
                        canvas.drawCircle(0f, 0f, duskRadius * 0.92f, paint(checkNotNull(duskCool)))
                    }
                }
                HomeHeroStyle.EMBER -> {
                    val pulse = 0.85f + 0.15f * sin((t * 2f * PI).toFloat())
                    withTransform({ translate(width * 0.5f, height * 1.05f); scale(1f, 0.45f, Offset.Zero) }) {
                        canvas.drawCircle(0f, 0f, heatRadius, paint(checkNotNull(heat), pulse))
                    }
                    val dots = if (motionStrength < 0.5f) 8 else 12
                    repeat(dots) { index ->
                        val seed = index * 0.618034f
                        val rise = ((seed * 0.37f) + t) % 1f
                        // Sparks drift sideways as they rise and lean into the drift.
                        val sway = sin((rise * 2.2f + seed * 3f) * PI).toFloat()
                        val x = width * (0.08f + (seed % 1f) * 0.84f + sway * 0.025f * motionStrength)
                        val y = height * (0.96f - rise * 0.82f)
                        val life = sin(rise * PI).toFloat()
                        val twinkle = 0.65f + 0.35f * sin((t * 2f + seed) * PI).toFloat()
                        val radius = (7f + index % 5 * 2.4f) * density * spread.coerceAtMost(1.15f)
                        withTransform({
                            translate(x, y)
                            rotate(sway * 14f, Offset.Zero)
                            scale(radius / sparkRadius, radius * 2.3f / sparkRadius, Offset.Zero)
                        }) {
                            canvas.drawCircle(0f, 0f, sparkRadius, paint(checkNotNull(spark), life * twinkle, BlendMode.PLUS))
                        }
                    }
                }
                HomeHeroStyle.TIDE -> {
                    val shaders = checkNotNull(tide)
                    val a = (t * 2f * PI).toFloat()
                    repeat(2) { index ->
                        val dir = if (index == 0) 1f else -1f
                        val centerY = height * (0.58f + dir * (t - 0.5f) * 0.40f * motionStrength - index * 0.08f)
                        val tilt = dir * 3.5f * motionStrength * sin(a + index * 1.3f)
                        withTransform({ translate(width * 0.5f, centerY); rotate(tilt, Offset.Zero) }) {
                            canvas.drawRect(-width * 0.7f, -tideHalf, width * 0.7f, tideHalf, paint(shaders[index]))
                        }
                    }
                }
                HomeHeroStyle.MOON -> {
                    val angle = (t * PI).toFloat()
                    val at = Offset(width * (0.80f - 0.10f * motionStrength * t), height * (0.18f + 0.06f * motionStrength * sin(angle)))
                    val pulse = 0.9f + 0.1f * sin(angle * 2f)
                    withTransform({ translate(at.x, at.y) }) {
                        canvas.drawCircle(0f, 0f, moonRadius * pulse, paint(checkNotNull(moonShader)))
                    }
                }
                HomeHeroStyle.MIST -> repeat(3) { index ->
                    val dir = if (index % 2 == 0) 1f else -1f
                    val x = width * (0.2f + index * 0.32f + dir * (t - 0.5f) * 0.30f * motionStrength)
                    val y = height * (0.70f + index * 0.08f)
                    withTransform({ translate(x, y); scale(1f, mistHalf / mistRadius, Offset.Zero) }) {
                        canvas.drawCircle(0f, 0f, mistRadius, paint(checkNotNull(mist)[index]))
                    }
                }
                HomeHeroStyle.CANDLE -> {
                    // Overlapping, unrelated frequencies read as a flame instead of a pulse.
                    val a = (t * 2f * PI).toFloat()
                    val flicker = 0.82f + 0.08f * sin(a * 7f) + 0.06f * sin(a * 13f + 1.3f) + 0.04f * sin(a * 23f + 0.4f)
                    withTransform({ translate(width * 0.18f, height * 0.86f) }) {
                        canvas.drawCircle(0f, 0f, candleRadius * (0.96f + 0.04f * flicker), paint(checkNotNull(candleShader), flicker))
                    }
                }
                HomeHeroStyle.STARDUST -> {
                    val stars = if (motionStrength < 0.5f) 14 else 26
                    val tint = checkNotNull(starTint)
                    repeat(stars) { index ->
                        val seed = index * 0.618034f
                        val x = width * (0.04f + (seed % 1f) * 0.92f)
                        val y = height * (0.04f + ((index * 0.381966f) % 1f) * 0.86f)
                        val glow = 0.5f + 0.5f * sin(((t * 3f + seed * 2f) * PI)).toFloat()
                        val radius = (1f + index % 2 * 0.8f) * density
                        drawCircle(Color.White.copy(alpha = 0.03f * glow * strength), radius * 3f, Offset(x, y))
                        drawCircle(tint.copy(alpha = (0.06f + glow * 0.22f) * strength), radius, Offset(x, y))
                    }
                }
                HomeHeroStyle.PROJECTOR -> {
                    val a = (t * 2f * PI).toFloat()
                    val level = 0.78f + 0.12f * sin(a * 2f) + 0.06f * sin(a * 9f + 1.7f) + 0.04f * sin(a * 17f)
                    val source = Offset(width * 0.64f, -height * 0.12f)
                    val direction = 100f + 4f * motionStrength * sin(a)
                    withTransform({ translate(source.x, source.y); rotate(direction - 180f, Offset.Zero) }) {
                        canvas.drawCircle(0f, 0f, projectorLength, paint(checkNotNull(projector), level, BlendMode.PLUS))
                    }
                    // Dust drifts slowly through the cone and only shows inside it.
                    val motes = if (motionStrength < 0.5f) 6 else 12
                    val rad = (direction * PI / 180f).toFloat()
                    val spreadTan = tan((projectorHalf * 2f * PI).toFloat())
                    repeat(motes) { index ->
                        val seed = index * 0.618034f
                        val along = ((seed + t * 0.35f) % 1f) * 0.85f + 0.1f
                        val distance = projectorLength * along
                        val lateral = ((index * 0.381966f) % 1f - 0.5f) * 1.6f * spreadTan * distance
                        val x = source.x + cos(rad) * distance - sin(rad) * lateral
                        val y = source.y + sin(rad) * distance + cos(rad) * lateral
                        val twinkle = 0.5f + 0.5f * sin((t * 4f + seed * 2f) * PI).toFloat()
                        val radius = (1.2f + index % 3 * 0.6f) * density
                        drawCircle(warm.copy(alpha = (0.05f + 0.12f * twinkle) * strength * level), radius, Offset(x, y))
                    }
                }
                HomeHeroStyle.BREATH -> {
                    val at = Offset(
                        width * (0.68f + 0.04f * motionStrength * sin((t * PI).toFloat())),
                        height * 0.32f,
                    )
                    val scale = 0.82f + 0.28f * t
                    withTransform({ translate(at.x, at.y); scale(scale, scale, Offset.Zero) }) {
                        canvas.drawCircle(0f, 0f, breathRadius, paint(checkNotNull(breath), 0.55f + 0.45f * t))
                        canvas.drawCircle(0f, 0f, breathRadius * 0.8f, paint(checkNotNull(breathCool), (1f - t) * 0.7f))
                    }
                }
                HomeHeroStyle.FOCUS -> {
                    val y = height * focusTravel().coerceIn(0.08f, 0.92f)
                    val x = width * (0.62f + sin((t * 2f) * PI).toFloat() * 0.12f * motionStrength)
                    withTransform({ translate(x, y) }) {
                        canvas.drawCircle(0f, 0f, focusRadius, paint(checkNotNull(focusShader)))
                    }
                }
            }
        }
    }
}
