package com.ambient.tv.ui.theme

import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.border
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.CacheDrawScope
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import com.ambient.tv.ui.performance.LocalPerformanceProfile

/**
 * Draw inside a track-sized scope. The brush keeps the full track's coordinates while only
 * the filled geometry grows, so a stationary reflection never slides as playback advances.
 */
internal fun DrawScope.drawAccentProgress(
    brush: Brush,
    fraction: Float,
    fromRight: Boolean = false,
    radius: Float = size.height / 2f,
) {
    val bounded = if (fraction.isFinite()) fraction.coerceIn(0f, 1f) else 0f
    val fillWidth = size.width * bounded
    if (fillWidth <= 0f || size.height <= 0f) return
    drawRoundRect(
        brush = brush,
        topLeft = Offset(if (fromRight) size.width - fillWidth else 0f, 0f),
        size = Size(fillWidth, size.height),
        cornerRadius = CornerRadius(radius, radius),
    )
}

fun Modifier.accentMaterialBorder(
    width: Dp,
    color: Color,
    shape: Shape,
    accent: Color,
    active: Boolean,
): Modifier = composed {
    val style = LocalAccentStyle.current
    val gesture = currentAccentGesture
    val reduced = LocalPerformanceProfile.current.reducedEffects
    val motion = LocalAccentMotionState.current
    val retained = remember { AccentMotionFrameRetention() }
    val materialAccent = materialAccentFor(accent)
    val reveal by animateFloatAsState(
        if (active) 1f else 0f,
        tween(if (reduced) 120 else if (active) 230 else 210,
            easing = LinearOutSlowInEasing),
        label = "accent material border",
    )
    if (style == AccentStyle.LIGHT && motion == null && retained.lastFrame.strength <= 0f) {
        this.border(width, color, shape)
    } else {
        this.drawWithCache {
            val strokePx = width.toPx()
            val inset = strokePx / 2f
            val outline = shape.createOutline(
                Size((size.width - strokePx).coerceAtLeast(0f), (size.height - strokePx).coerceAtLeast(0f)),
                layoutDirection, this,
            )
            val material = accentBrush(materialAccent, style)
            val focusBorder = accentFocusBorderBrush(materialAccent, style)
            val stroke = Stroke(strokePx)
            val glowStroke = if (accentHaloDrawn(style, gesture) && !reduced) Stroke(strokePx * 2.5f) else null
            val innerRim = accentInnerRim(style, shape, strokePx)
            val motionPaints = if (motion != null || retained.lastFrame.strength > 0f)
                AccentMotionPaints(materialAccent, gesture) else null
            onDrawWithContent {
                drawContent()
                if (color.alpha > 0f && strokePx > 0f) {
                    val frame = transitionedAccentMotionFrame(motion?.value, retained, reveal)
                    translate(inset, inset) {
                        if (glowStroke != null && reveal > 0f) {
                            drawOutline(outline, material,
                                alpha = color.alpha * accentHaloAlpha(style, gesture, .12f, .11f, frame?.strength ?: 0f) * reveal,
                                style = glowStroke)
                        }
                        if (style == AccentStyle.LIGHT) drawOutline(outline, color, style = stroke)
                        else {
                            if (reveal < 1f) drawOutline(outline, color, alpha = 1f - reveal, style = stroke)
                            if (reveal > 0f) drawOutline(outline, focusBorder,
                                alpha = color.alpha * reveal, style = stroke)
                        }
                        motionPaints?.drawOutline(this, outline, frame,
                            emphasis = color.alpha * reveal, drawStyle = stroke)
                    }
                    drawAccentInnerRim(innerRim, focusBorder, color.alpha * reveal)
                }
            }
        }
    }
}

/** Filigree's second, finer rim inside the focus border (cached outline, no per-frame allocation). */
internal class AccentInnerRim(val outline: Outline, val offset: Float, val stroke: Stroke)

/**
 * Only Filigree draws a double rim: a hairline at half the border's width, set in by
 * about one and a half border widths. Null for every other material or tiny bounds.
 */
internal fun CacheDrawScope.accentInnerRim(style: AccentStyle, shape: Shape, strokePx: Float): AccentInnerRim? =
    accentInnerRim(style, shape, strokePx, size, layoutDirection, this)

internal fun accentInnerRim(
    style: AccentStyle,
    shape: Shape,
    strokePx: Float,
    size: Size,
    layoutDirection: LayoutDirection,
    density: Density,
): AccentInnerRim? {
    if (style != AccentStyle.FILIGREE || !strokePx.isFinite() || strokePx <= 0f) return null
    val width = (strokePx * .5f).coerceAtLeast(1f)
    val offset = strokePx * 1.75f + width / 2f
    val w = size.width - 2f * offset
    val h = size.height - 2f * offset
    if (!w.isFinite() || !h.isFinite() || w <= width || h <= width) return null
    return AccentInnerRim(shape.createOutline(Size(w, h), layoutDirection, density), offset, Stroke(width))
}

internal fun DrawScope.drawAccentInnerRim(rim: AccentInnerRim?, brush: Brush, alpha: Float) {
    if (rim == null || !alpha.isFinite() || alpha <= 0f) return
    translate(rim.offset, rim.offset) {
        drawOutline(rim.outline, brush, alpha = (alpha * INNER_RIM_ALPHA).coerceIn(0f, 1f), style = rim.stroke)
    }
}

private const val INNER_RIM_ALPHA = .55f
