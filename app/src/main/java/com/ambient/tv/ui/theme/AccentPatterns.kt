package com.ambient.tv.ui.theme

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.LinearGradientShader
import androidx.compose.ui.graphics.RadialGradientShader
import androidx.compose.ui.graphics.Shader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.sin

/**
 * Fine, accent-independent surface structures. Each is one tiny, lazily drawn tile (a few
 * hundred bytes) that a BitmapShader repeats: drawing costs about as much as a gradient, needs
 * no offscreen layer and no AGSL, so it also runs on API 29/30 TV SoCs. Sizes are fixed pixels
 * at the TV's UI density, like Facet's planes.
 */
internal enum class AccentPattern {
    /** Two crossing families of engraved waves, like a watch dial. */
    GUILLOCHE,

    /** Horizontal brushed-aluminium hairlines. */
    HAIRLINE;

    /** Light/shade strokes over the material; mostly transparent. */
    private val surfaceTile: Bitmap by lazy { draw(surface = true) }

    /** Opaque where light may fall: masks a gesture's band so it lights only the structure. */
    private val maskTile: Bitmap by lazy { draw(surface = false) }

    fun surfaceShader(): Shader = ImageShader(surfaceTile.asImageBitmap(), TileMode.Repeated, TileMode.Repeated)

    fun maskShader(): Shader = ImageShader(maskTile.asImageBitmap(), TileMode.Repeated, TileMode.Repeated)

    private fun draw(surface: Boolean): Bitmap = when (this) {
        GUILLOCHE -> guillocheTile(surface)
        HAIRLINE -> hairlineTile(surface)
    }

    private fun guillocheTile(surface: Boolean): Bitmap {
        val width = GUILLOCHE_PERIOD_PX
        val height = GUILLOCHE_SPACING_PX * 2
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1f
        }
        fun wave(y0: Float, phase: Double): Path = Path().apply {
            // Sampled every pixel across one full period, plus the wrap-around, so the tile is seamless.
            for (x in 0..width) {
                val y = y0 + GUILLOCHE_AMPLITUDE_PX * sin(2.0 * PI * x / width + phase).toFloat()
                if (x == 0) moveTo(x.toFloat(), y) else lineTo(x.toFloat(), y)
            }
        }
        for (family in 0..1) for (row in -1..2) {
            val y0 = row * GUILLOCHE_SPACING_PX + GUILLOCHE_SPACING_PX / 2f
            val phase = family * PI
            if (surface) {
                // An engraved groove: a shaded line with a lit edge just below it.
                paint.color = android.graphics.Color.argb(26, 0, 0, 0)
                canvas.drawPath(wave(y0, phase), paint)
                paint.color = android.graphics.Color.argb(46, 255, 255, 255)
                canvas.drawPath(wave(y0 + 1f, phase), paint)
            } else {
                paint.color = android.graphics.Color.WHITE
                canvas.drawPath(wave(y0, phase), paint)
            }
        }
        return bitmap
    }

    private fun hairlineTile(surface: Boolean): Bitmap {
        val bitmap = Bitmap.createBitmap(HAIRLINE_WIDTH_PX, 3, Bitmap.Config.ARGB_8888)
        val rows = if (surface) intArrayOf(
            android.graphics.Color.argb(20, 255, 255, 255),
            android.graphics.Color.TRANSPARENT,
            android.graphics.Color.argb(15, 0, 0, 0),
        ) else intArrayOf(
            android.graphics.Color.WHITE,
            android.graphics.Color.argb(90, 255, 255, 255),
            android.graphics.Color.argb(150, 255, 255, 255),
        )
        for (y in rows.indices) for (x in 0 until HAIRLINE_WIDTH_PX) bitmap.setPixel(x, y, rows[y])
        return bitmap
    }

    private companion object {
        const val GUILLOCHE_PERIOD_PX = 24
        const val GUILLOCHE_SPACING_PX = 4
        const val GUILLOCHE_AMPLITUDE_PX = 1.6f
        const val HAIRLINE_WIDTH_PX = 4
    }
}

/** A vertical material gradient with a structure tile composited on top. */
@Immutable
internal class PatternedMaterialBrush(
    private val stops: List<Pair<Float, Color>>,
    private val pattern: AccentPattern,
) : ShaderBrush() {
    override fun createShader(size: Size): Shader {
        val gradient = LinearGradientShader(
            from = Offset.Zero,
            to = Offset(0f, size.height.coerceAtLeast(1f)),
            colors = stops.map { it.second },
            colorStops = stops.map { it.first },
        )
        return android.graphics.ComposeShader(gradient, pattern.surfaceShader(), PorterDuff.Mode.SRC_OVER)
    }

    override fun equals(other: Any?): Boolean =
        other is PatternedMaterialBrush && other.stops == stops && other.pattern == pattern

    override fun hashCode(): Int = 31 * stops.hashCode() + pattern.hashCode()
}

/**
 * Velvet: an ellipse inscribed in the control, deep at its centre and lit at every edge. The
 * radial gradient is scaled to the control's aspect ratio, so chips, tiles and thin progress
 * tracks share the same look.
 */
@Immutable
internal class VelvetMaterialBrush(private val stops: List<Pair<Float, Color>>) : ShaderBrush() {
    override fun createShader(size: Size): Shader = scaledRadialShader(
        center = Offset(size.width / 2f, size.height / 2f),
        radiusX = size.width / 2f,
        radiusY = size.height / 2f,
        stops = stops,
    )

    override fun equals(other: Any?): Boolean = other is VelvetMaterialBrush && other.stops == stops

    override fun hashCode(): Int = stops.hashCode()
}

/** An elliptical radial gradient; degenerate radii fall back to one pixel. */
internal fun scaledRadialShader(
    center: Offset,
    radiusX: Float,
    radiusY: Float,
    stops: List<Pair<Float, Color>>,
): Shader {
    val rx = radiusX.takeIf { it.isFinite() }?.coerceAtLeast(1f) ?: 1f
    val ry = radiusY.takeIf { it.isFinite() }?.coerceAtLeast(1f) ?: 1f
    val radius = max(rx, ry)
    return RadialGradientShader(
        center = center,
        radius = radius,
        colors = stops.map { it.second },
        colorStops = stops.map { it.first },
    ).apply {
        if (rx != ry) setLocalMatrix(android.graphics.Matrix().apply {
            setScale(rx / radius, ry / radius, center.x, center.y)
        })
    }
}

/** A gesture brush whose shader depends on the drawn size (composite or scaled shaders). */
internal class SizedShaderBrush(private val build: (Size) -> Shader) : ShaderBrush() {
    override fun createShader(size: Size): Shader = build(size)
}
