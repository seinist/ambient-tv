package com.ambient.tv.ui.display

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import coil3.BitmapImage
import coil3.ImageLoader
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import kotlin.math.roundToInt
import timber.log.Timber

internal fun hdrArtworkGain(headroom: Float): Float =
    if (headroom.isFinite() && headroom > 1f) minOf(headroom, UI_HDR_HEADROOM_CAP) else 1f

/**
 * Only positively identified conventional SDR bitmaps are eligible for a synthetic gain.
 * Keep gainmaps, extended/HDR color spaces, F16 and unknown images on the original
 * color-managed painter. Do not copy/decode or change cache identity to classify them.
 */
@RequiresApi(35)
internal fun canLiftArtwork(bitmap: Bitmap): Boolean =
    !bitmap.isRecycled && !bitmap.hasGainmap() &&
        bitmap.config != Bitmap.Config.RGBA_F16 && bitmap.colorSpace?.isSrgb == true

/**
 * The state transform runs before Coil builds a CrossfadePainter (3.6.3). Both outgoing
 * and incoming bitmaps therefore retain their own source classification through fades.
 * The current gain is read in draw, not added to the image request or memory cache key.
 */
@Composable
internal fun HdrArtworkImage(
    model: Any?,
    contentDescription: String?,
    imageLoader: ImageLoader,
    modifier: Modifier = Modifier,
    alignment: Alignment = Alignment.Center,
    contentScale: ContentScale = ContentScale.Fit,
    onLoading: ((AsyncImagePainter.State.Loading) -> Unit)? = null,
    onSuccess: ((AsyncImagePainter.State.Success) -> Unit)? = null,
    onError: ((AsyncImagePainter.State.Error) -> Unit)? = null,
) {
    if (Build.VERSION.SDK_INT < 35) {
        // Preserve the original Coil hot path on Android versions without UI HDR.
        AsyncImage(model = model, contentDescription = contentDescription, imageLoader = imageLoader,
            modifier = modifier, alignment = alignment, contentScale = contentScale,
            onLoading = onLoading, onSuccess = onSuccess, onError = onError)
        return
    }
    val owner = rememberUpdatedState(LocalUiHdrState.current)
    val transform: (AsyncImagePainter.State) -> AsyncImagePainter.State = remember(owner) {
        { state ->
            if (Build.VERSION.SDK_INT >= 35 && state is AsyncImagePainter.State.Success) {
                val bitmap = (state.result.image as? BitmapImage)?.bitmap
                if (bitmap != null && state.painter is BitmapPainter && canLiftArtwork(bitmap)) {
                    state.copy(painter = HdrBitmapPainter(state.painter, bitmap) { owner.value?.headroom ?: 1f })
                } else state
            } else state
        }
    }
    AsyncImage(
        model = model,
        contentDescription = contentDescription,
        imageLoader = imageLoader,
        modifier = modifier,
        alignment = alignment,
        contentScale = contentScale,
        transform = transform,
        onState = { state ->
            when (state) {
                is AsyncImagePainter.State.Loading -> onLoading?.invoke(state)
                is AsyncImagePainter.State.Success -> onSuccess?.invoke(state)
                is AsyncImagePainter.State.Error -> onError?.invoke(state)
                else -> Unit
            }
        },
    )
}

@RequiresApi(35)
private class HdrBitmapPainter(
    private val delegate: Painter,
    private val bitmap: Bitmap,
    private val headroom: () -> Float,
) : Painter() {
    override val intrinsicSize: Size get() = delegate.intrinsicSize
    private var alpha = 1f
    private var colorFilter: ColorFilter? = null
    private var direct: DirectHdrArtworkPaint? = null
    private var directFailed = false

    override fun applyAlpha(alpha: Float): Boolean { this.alpha = alpha; return true }
    override fun applyColorFilter(colorFilter: ColorFilter?): Boolean {
        this.colorFilter = colorFilter
        return true
    }

    override fun DrawScope.onDraw() {
        val gain = hdrArtworkGain(headroom())
        // Exact original SDR draw. Do not retain native shader resources in SDR.
        // An explicitly supplied filter also belongs to the caller, not our HDR policy.
        if (gain <= 1f || colorFilter != null) {
            direct = null
            with(delegate) { draw(size, alpha, colorFilter) }
            return
        }
        val filter = uiHdrBitmapColorFilter(gain)
        if (filter != null) {
            direct = null
            with(delegate) { draw(size, alpha, filter) }
            return
        }
        // API35 has RuntimeShader but not RuntimeColorFilter. Sample the already
        // decoded bitmap directly in the same canvas draw (no RenderEffect/layer).
        val width = size.width.roundToInt()
        val height = size.height.roundToInt()
        if (width <= 0 || height <= 0) return
        var drawn = false
        if (!directFailed) drawIntoCanvas { canvas ->
            val shader = direct ?: try {
                DirectHdrArtworkPaint(bitmap).also { direct = it }
            } catch (error: Exception) {
                Timber.w(error, "HDR artwork shader creation failed; keeping native image")
                directFailed = true
                null
            }
            drawn = shader?.draw(canvas.nativeCanvas, width, height, gain, alpha) == true
            if (!drawn) { direct = null; directFailed = true }
        }
        if (!drawn) with(delegate) { draw(size, alpha, colorFilter) }
    }
}

internal const val DIRECT_HDR_ARTWORK_AGSL = """
    uniform shader artwork;
    uniform float2 pixelScale;
    uniform float headroom;
    half4 main(float2 p) {
        half4 c = artwork.eval(p * pixelScale);
        if (c.a <= 0.0) return c;
        float3 rgb = toLinearSrgb(float3(c.rgb) / float(c.a));
        return half4(fromLinearSrgb(rgb * headroom) * c.a, c.a);
    }
"""

/** One shader/Paint per active SDR bitmap. Uniform updates only on size/gain change. */
@RequiresApi(35)
internal class DirectHdrArtworkPaint(private val bitmap: Bitmap) {
    private val shader = RuntimeShader(DIRECT_HDR_ARTWORK_AGSL).apply {
        setInputShader("artwork", BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            setFilterMode(BitmapShader.FILTER_MODE_LINEAR)
        })
    }
    private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        shader = this@DirectHdrArtworkPaint.shader
    }
    private var lastWidth = 0
    private var lastHeight = 0
    private var lastGain = 0f

    fun draw(canvas: android.graphics.Canvas, width: Int, height: Int, gain: Float, alpha: Float): Boolean {
        if (width <= 0 || height <= 0 || bitmap.isRecycled) return false
        // Setup failure occurs before any drawing, so falling back cannot double-blend.
        try {
            if (lastWidth != width || lastHeight != height) {
                shader.setFloatUniform("pixelScale", bitmap.width.toFloat() / width, bitmap.height.toFloat() / height)
                lastWidth = width
                lastHeight = height
            }
            if (lastGain != gain) {
                shader.setFloatUniform("headroom", gain)
                lastGain = gain
            }
            paint.alpha = (alpha.coerceIn(0f, 1f) * 255f).roundToInt()
        } catch (error: Exception) {
            Timber.w(error, "HDR artwork shader setup failed; keeping native image")
            return false
        }
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        return true
    }
}
