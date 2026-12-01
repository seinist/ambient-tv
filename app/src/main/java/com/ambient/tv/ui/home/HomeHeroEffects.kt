package com.ambient.tv.ui.home

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import com.ambient.tv.data.local.HomeHeroStyle
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Fades moving Home Prism lights smoothly as they enter and leave the hero. */
internal fun homePrismBeamEnvelope(progress: Float): Float {
    val s = sin(progress.coerceIn(0f, 1f) * PI).toFloat()
    return s * s
}

/** Draw-only motion in the hero's own layer: no bitmap reloads, blur surfaces or row recomposition. */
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
        Brush.verticalGradient(
            listOf(
                Color.Transparent,
                tint.copy(alpha = 0.06f * strength * weight),
                tint.copy(alpha = 0.20f * strength * weight),
                tint.copy(alpha = 0.08f * strength * weight),
                Color.Transparent,
            ),
            startY = -height * 0.28f * spread,
            endY = height * 0.42f * spread,
        )
    } else null
    val ribbon = if (style == HomeHeroStyle.AURORA) Path() else null
    val beamWidth = width * 0.14f * spread
    val beam = if (style == HomeHeroStyle.CINEMA) Brush.horizontalGradient(
        listOf(Color.Transparent, warm.copy(alpha = 0.22f * strength), Color.Transparent),
        startX = -beamWidth, endX = beamWidth,
    ) else null
    val prismWidth = width * 0.13f * spread
    val prismRadius = (height * 0.64f).coerceAtLeast(1f)
    val prismWide = if (style == HomeHeroStyle.PRISM) Brush.radialGradient(
        0f to color.copy(alpha = 0.14f * strength),
        0.34f to cool.copy(alpha = 0.07f * strength),
        0.70f to cool.copy(alpha = 0.012f * strength),
        1f to Color.Transparent,
        center = Offset.Zero, radius = prismRadius,
    ) else null
    val prismCore = if (style == HomeHeroStyle.PRISM) Brush.radialGradient(
        0f to Color.White.copy(alpha = 0.24f * strength),
        0.20f to color.copy(alpha = 0.18f * strength),
        0.60f to color.copy(alpha = 0.032f * strength),
        1f to Color.Transparent,
        center = Offset.Zero, radius = prismRadius,
    ) else null
    val wash = if (classic) Brush.radialGradient(
        listOf(color.copy(alpha = 0.12f * strength), Color.Transparent),
        center = Offset(width * 0.72f, height * 0.15f), radius = width * 0.65f * spread,
    ) else null
    val duskRadius = width * 0.72f * spread
    val duskWarm = if (style == HomeHeroStyle.DUSK) Brush.radialGradient(
        listOf(warm.copy(alpha = 0.19f * strength), warm.copy(alpha = 0.07f * strength), Color.Transparent),
        center = Offset.Zero, radius = duskRadius,
    ) else null
    val duskCool = if (style == HomeHeroStyle.DUSK) Brush.radialGradient(
        listOf(cool.copy(alpha = 0.18f * strength), cool.copy(alpha = 0.06f * strength), Color.Transparent),
        center = Offset.Zero, radius = duskRadius * 0.92f,
    ) else null
    val tideHalf = height * 0.22f * spread
    val tide = if (style == HomeHeroStyle.TIDE) Brush.verticalGradient(
        listOf(
            Color.Transparent,
            color.copy(alpha = 0.05f * strength),
            color.copy(alpha = 0.16f * strength),
            lerp(color, secondary, 0.35f).copy(alpha = 0.07f * strength),
            Color.Transparent,
        ),
        startY = -tideHalf, endY = tideHalf,
    ) else null
    val focusRadius = width * 0.46f * spread
    val focusBrush = if (style == HomeHeroStyle.FOCUS) Brush.radialGradient(
        listOf(color.copy(alpha = 0.20f * strength), color.copy(alpha = 0.07f * strength), Color.Transparent),
        center = Offset.Zero, radius = focusRadius,
    ) else null
    val moonRadius = width * 0.40f * spread
    val moonBrush = if (style == HomeHeroStyle.MOON) Brush.radialGradient(
        listOf(lerp(cool, Color.White, 0.3f).copy(alpha = 0.14f * strength), cool.copy(alpha = 0.05f * strength), Color.Transparent),
        center = Offset.Zero, radius = moonRadius,
    ) else null
    val mistHalf = height * 0.16f * spread
    val mist = if (style == HomeHeroStyle.MIST) List(3) { index ->
        val tint = if (index == 1) lerp(color, cool, 0.4f) else color
        Brush.radialGradient(
            listOf(tint.copy(alpha = 0.08f * strength), tint.copy(alpha = 0.03f * strength), Color.Transparent),
            center = Offset.Zero, radius = width * 0.38f * spread,
        )
    } else null
    val candleRadius = width * 0.36f * spread
    val candleBrush = if (style == HomeHeroStyle.CANDLE) Brush.radialGradient(
        listOf(warm.copy(alpha = 0.16f * strength), lerp(warm, color, 0.4f).copy(alpha = 0.05f * strength), Color.Transparent),
        center = Offset.Zero, radius = candleRadius,
    ) else null
    val projectorWidth = width * 0.34f * spread
    val projector = if (style == HomeHeroStyle.PROJECTOR) Brush.horizontalGradient(
        listOf(Color.Transparent, lerp(warm, Color.White, 0.4f).copy(alpha = 0.07f * strength), Color.Transparent),
        startX = -projectorWidth, endX = projectorWidth,
    ) else null
    onDrawBehind {
        clipRect {
            if (classic) drawRect(checkNotNull(wash))
            val t = phase()
            when (style) {
                HomeHeroStyle.AURORA -> {
                    val path = checkNotNull(ribbon)
                    val brushes = checkNotNull(ribbons)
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
                            drawPath(path, brushes[index])
                        }
                    }
                }
                HomeHeroStyle.CINEMA -> {
                    repeat(3) { index ->
                        val x = width * (0.40f + index * 0.25f + (t - 0.5f) * 0.14f * motionStrength)
                        withTransform({ translate(x, -height * 0.3f); rotate(24f + index * 7f, Offset.Zero) }) {
                            drawRect(checkNotNull(beam), Offset(-beamWidth, 0f), Size(beamWidth * 2f, height * 1.8f))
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
                    fun sweep(progress: Float, opacity: Float, halfWidth: Float, brush: Brush) {
                        // Smooth, pathless light volume: no tapered polygon tips or diagonal
                        // facets. The radial shader is prepared once in drawWithCache.
                        val fade = homePrismBeamEnvelope(progress)
                        if (fade <= 0.001f) return
                        withTransform({
                            translate(width * (-0.25f + progress * 1.6f), height * 0.5f)
                            rotate(-18f, Offset.Zero)
                            scale(halfWidth / prismRadius, 1f, pivot = Offset.Zero)
                        }) {
                            drawCircle(brush, prismRadius, Offset.Zero, alpha = opacity * fade)
                        }
                    }
                    sweep(t, 0.4f, prismWidth * 2.1f, checkNotNull(prismWide))
                    sweep((t + 0.04f).coerceAtMost(1f), 0.7f, prismWidth * 0.42f, checkNotNull(prismCore))
                    val opening = reveal()
                    if (opening < 1f) sweep(opening, sin(opening * PI).toFloat().coerceIn(0f, 1f), prismWidth * 0.42f, checkNotNull(prismCore))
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
                        drawCircle(checkNotNull(duskWarm), duskRadius, Offset.Zero)
                    }
                    withTransform({ translate(coolAt.x, coolAt.y) }) {
                        drawCircle(checkNotNull(duskCool), duskRadius * 0.92f, Offset.Zero)
                    }
                }
                HomeHeroStyle.EMBER -> {
                    val dots = if (motionStrength < 0.5f) 8 else 12
                    repeat(dots) { index ->
                        val seed = index * 0.618034f
                        val rise = ((seed * 0.37f) + t) % 1f
                        val x = width * (0.08f + (seed % 1f) * 0.84f)
                        val y = height * (0.96f - rise * 0.82f)
                        val life = sin(rise * PI).toFloat()
                        val twinkle = 0.65f + 0.35f * sin((t * 2f + seed) * PI).toFloat()
                        val radius = (6f + index % 5 * 2f) * density * spread.coerceAtMost(1.15f)
                        val alpha = life * twinkle * strength
                        drawCircle(color.copy(alpha = 0.05f * alpha), radius * 2.3f, Offset(x, y))
                        drawCircle(warm.copy(alpha = 0.14f * alpha), radius, Offset(x, y))
                    }
                }
                HomeHeroStyle.TIDE -> {
                    val centerY = height * (0.62f + (t - 0.5f) * 0.36f * motionStrength)
                    withTransform({ translate(0f, centerY) }) {
                        drawRect(checkNotNull(tide), Offset(0f, -tideHalf), Size(width, tideHalf * 2f))
                    }
                }
                HomeHeroStyle.MOON -> {
                    val angle = (t * PI).toFloat()
                    val at = Offset(width * (0.80f - 0.10f * motionStrength * t), height * (0.18f + 0.06f * motionStrength * sin(angle)))
                    val pulse = 0.9f + 0.1f * sin(angle * 2f)
                    withTransform({ translate(at.x, at.y) }) {
                        drawCircle(checkNotNull(moonBrush), moonRadius * pulse, Offset.Zero)
                    }
                }
                HomeHeroStyle.MIST -> repeat(3) { index ->
                    val dir = if (index % 2 == 0) 1f else -1f
                    val x = width * (0.2f + index * 0.32f + dir * (t - 0.5f) * 0.30f * motionStrength)
                    val y = height * (0.70f + index * 0.08f)
                    withTransform({ translate(x, y); scale(1f, mistHalf / (width * 0.38f * spread), Offset.Zero) }) {
                        drawCircle(checkNotNull(mist)[index], width * 0.38f * spread, Offset.Zero)
                    }
                }
                HomeHeroStyle.CANDLE -> {
                    // Overlapping, unrelated frequencies read as a flame instead of a pulse.
                    val a = (t * 2f * PI).toFloat()
                    val flicker = 0.82f + 0.08f * sin(a * 7f) + 0.06f * sin(a * 13f + 1.3f) + 0.04f * sin(a * 23f + 0.4f)
                    withTransform({ translate(width * 0.18f, height * 0.86f) }) {
                        drawCircle(checkNotNull(candleBrush), candleRadius * (0.96f + 0.04f * flicker), Offset.Zero, alpha = flicker)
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
                    repeat(2) { index ->
                        val level = 0.7f + 0.3f * sin(a * (2f + index) + index * 1.7f)
                        withTransform({ translate(width * (0.62f + index * 0.14f), -height * 0.2f); rotate(14f + index * 6f, Offset.Zero) }) {
                            drawRect(checkNotNull(projector), Offset(-projectorWidth, 0f), Size(projectorWidth * 2f, height * 1.8f), alpha = level)
                        }
                    }
                }
                HomeHeroStyle.BREATH -> drawRect(color.copy(alpha = (0.05f + 0.07f * t) * strength))
                HomeHeroStyle.FOCUS -> {
                    val y = height * focusTravel().coerceIn(0.08f, 0.92f)
                    val x = width * (0.62f + sin((t * 2f) * PI).toFloat() * 0.12f * motionStrength)
                    withTransform({ translate(x, y) }) {
                        drawCircle(checkNotNull(focusBrush), focusRadius, Offset.Zero)
                    }
                }
            }
        }
    }
}
