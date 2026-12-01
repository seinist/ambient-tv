@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ambient.tv.ui.player

import android.content.Context
import android.opengl.GLES20
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import com.ambient.tv.ui.player.backend.MPV_IMAGE_SHADERS
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap

/*
 * RAVU-Lite (bjin, LGPL-3.0) for Media3, built at runtime from the same bundled MPV shader files:
 * the step-1 hook is translated to GLSL ES 1.00 and its float LUT is packed into two RGBA8
 * textures (16 bit per weight), so it needs neither GLES 3 nor float-texture extensions.
 *
 * MPV runs it on the luma plane; Media3 only has RGB. Pass 1 computes the four 2x luma values per
 * source pixel from Rec.709 luma, pass 2 places them on the 2x grid, pass 3 fits the result to the
 * output and adds the luma change to the bilinear RGB picture (chroma stays bilinear, as in MPV).
 * RAVU-Zoom scales to any size in one pass at the output size, with two linearly filtered LUTs.
 */

/** Step-1 GLSL (a `vec4 ravu(vec2 pos)` function) and its LUT, from an MPV RAVU-Lite shader. */
internal class Media3RavuSource(val step1: String, val lutWidth: Int, val lutHeight: Int, val lut: FloatArray)

/** RAVU-Lite only runs from about 1.41x on, like MPV's `//!WHEN`; below that it is plain bilinear. */
internal const val MEDIA3_RAVU_MIN_SCALE = 1.0 / 0.707106

/** Height of RAVU-Zoom r3's LUT textures. */
internal const val MEDIA3_RAVU_ZOOM_LUT_ROWS = 2592

/** The MPV catalog keys Media3 offers as upscalers. */
internal val MEDIA3_RAVU_SCALERS = listOf("ravu_lite_r2", "ravu_lite_r3", "ravu_lite_r4", "ravu_zoom_r3")

/** Step GLSL (a `vec4 ravuZoom()` function) and its two LUTs, from MPV's RAVU-Zoom shader. */
internal class Media3RavuZoomSource(val glsl: String, val lut: Media3RavuLut, val lutAr: Media3RavuLut)

/** One `//!TEXTURE` block: width x height RGBA float32 values. */
internal class Media3RavuLut(val width: Int, val height: Int, val values: FloatArray)

private fun media3LutLineEnd(text: String, start: Int, end: Int): Int {
    var i = start
    while (i < end && text[i] != '\n' && text[i] != '\r') i++
    return i
}

private fun media3LutNextLine(text: String, endOfLine: Int, end: Int): Int {
    if (endOfLine >= end) return end
    return if (text[endOfLine] == '\r' && endOfLine + 1 < end && text[endOfLine + 1] == '\n') endOfLine + 2 else endOfLine + 1
}

private val MEDIA3_LUT_SIZE = Regex("""//!SIZE (\d+) (\d+)""")

/** Every `//!TEXTURE` block of an MPV shader by name; null if one is malformed. */
internal fun media3RavuLuts(mpvShader: String): Map<String, Media3RavuLut>? {
    val marker = "//!TEXTURE "
    val result = linkedMapOf<String, Media3RavuLut>()
    var start = mpvShader.indexOf(marker)
    while (start >= 0) {
        val nameStart = start + marker.length
        val next = mpvShader.indexOf(marker, nameStart)
        val end = if (next < 0) mpvShader.length else next
        val nameEnd = media3LutLineEnd(mpvShader, nameStart, end)
        val name = mpvShader.substring(nameStart, nameEnd).trim()
        val size = MEDIA3_LUT_SIZE.find(mpvShader, nameStart)?.takeIf { it.range.last < end } ?: return null
        val width = size.groupValues[1].toIntOrNull() ?: return null
        val height = size.groupValues[2].toIntOrNull() ?: return null
        val pixels = width.toLong() * height
        // RGBA float32 is 32 hexadecimal characters per pixel; bound before allocating.
        if (width <= 0 || height <= 0 || pixels > (end - nameEnd).toLong() / 32) return null
        val values = FloatArray((pixels * 4).toInt())
        var index = 0
        var nibble = 0
        var bits = 0
        var line = media3LutNextLine(mpvShader, nameEnd, end)
        while (line < end) {
            val lineEnd = media3LutLineEnd(mpvShader, line, end)
            if (!mpvShader.startsWith("//!", line)) {
                var left = line
                var right = lineEnd
                while (left < right && mpvShader[left].isWhitespace()) left++
                while (right > left && mpvShader[right - 1].isWhitespace()) right--
                while (left < right) {
                    if (index >= values.size) return null
                    val ch = mpvShader[left++]
                    val digit = when (ch) {
                        in '0'..'9' -> ch - '0'
                        in 'a'..'f' -> ch - 'a' + 10
                        in 'A'..'F' -> ch - 'A' + 10
                        else -> ch.digitToIntOrNull(16) ?: return null
                    }
                    // Each float is little-endian bytes, each byte is high nibble first.
                    val shift = (nibble / 2) * 8 + (if (nibble % 2 == 0) 4 else 0)
                    bits = bits or (digit shl shift)
                    if (++nibble == 8) {
                        val value = Float.fromBits(bits)
                        if (!value.isFinite()) return null
                        values[index++] = value
                        nibble = 0
                        bits = 0
                    }
                }
            }
            line = media3LutNextLine(mpvShader, lineEnd, end)
        }
        if (index != values.size || nibble != 0) return null
        result[name] = Media3RavuLut(width, height, values)
        start = next
    }
    return result
}

private fun ravuBoolMix(body: String): String? {
    var out = body
    for ((mpv, es) in RAVU_BOOL_MIX) {
        if (mpv !in out) return null
        out = out.replace(mpv, es)
    }
    return out
}

// MPV's step-1 lines that pick a float by a bool through mix(); GLSL ES 1.00 has no such overload.
private val RAVU_BOOL_MIX = mapOf(
    "float theta = mix(mod(atan(L1 - a, b) + 3.141592653589793, 3.141592653589793), 0.0, abs(b) < 1.192092896e-7);" to
        "float theta = abs(b) < 1.192092896e-7 ? 0.0 : mod(atan(L1 - a, b) + 3.141592653589793, 3.141592653589793);",
    "float mu = mix((sqrtL1 - sqrtL2) / (sqrtL1 + sqrtL2), 0.0, sqrtL1 + sqrtL2 < 1.192092896e-7);" to
        "float mu = sqrtL1 + sqrtL2 < 1.192092896e-7 ? 0.0 : (sqrtL1 - sqrtL2) / (sqrtL1 + sqrtL2);",
    "float strength = mix(mix(0.0, 1.0, lambda >= 0.004), mix(2.0, 3.0, lambda >= 0.05), lambda >= 0.016);" to
        "float strength = lambda >= 0.016 ? (lambda >= 0.05 ? 3.0 : 2.0) : (lambda >= 0.004 ? 1.0 : 0.0);",
    "float coherence = mix(mix(0.0, 1.0, mu >= 0.25), 2.0, mu >= 0.5);" to
        "float coherence = mu >= 0.5 ? 2.0 : (mu >= 0.25 ? 1.0 : 0.0);",
)

private val RAVU_TAP = Regex("""HOOKED_texOff\((vec2\([^()]*\))\)\.x""")

/** Null when the file does not have the expected RAVU-Lite layout; the caller then stays bilinear. */
internal fun media3RavuSource(mpvShader: String): Media3RavuSource? {
    val start = mpvShader.indexOf("vec4 hook() {")
    val step2 = mpvShader.indexOf("//!DESC RAVU-Lite-AR (step2")
    if (start < 0 || step2 < start) return null
    val lutName = Regex("""//!BIND (ravu_lite_lut\d)""").find(mpvShader)?.groupValues?.get(1) ?: return null
    val body = ravuBoolMix(mpvShader.substring(start, step2).trimEnd())
        ?.replace("vec4 hook() {", "vec4 ravu(vec2 pos) {")
        ?.replace(RAVU_TAP) { "lumaAt(pos + ${it.groupValues[1]})" }
        ?.replace("texture($lutName, ", "lut(") ?: return null
    if (listOf("HOOKED", "texture(", lutName).any { it in body }) return null
    val lut = media3RavuLuts(mpvShader)?.get(lutName) ?: return null
    return Media3RavuSource(body, lut.width, lut.height, lut.values)
}

private val RAVU_ZOOM_TAP = Regex("""HOOKED_tex\(\((pos \+ vec2\([^()]*\))\) \* HOOKED_pt\)\.x""")

/** MPV's RAVU-Zoom (one pass at the output size); null when the layout is not the expected one. */
internal fun media3RavuZoomSource(mpvShader: String): Media3RavuZoomSource? {
    val start = mpvShader.indexOf("#define LUTPOS")
    val end = mpvShader.indexOf("//!TEXTURE ")
    if (start < 0 || end < start || "vec4 hook() {" !in mpvShader) return null
    val names = Regex("""//!BIND (ravu_zoom_lut\d)""").find(mpvShader)?.groupValues?.get(1) ?: return null
    val arName = "${names}_ar"
    val body = ravuBoolMix(mpvShader.substring(start, end).trimEnd())
        ?.replace("vec4 hook() {", "vec4 ravuZoom() {")
        ?.replace("vec2 pos = HOOKED_pos * HOOKED_size;", "vec2 pos = vTexSamplingCoord * uInputSize;")
        ?.replace(RAVU_ZOOM_TAP) { "lumaAtPos(${it.groupValues[1]})" }
        ?.replace("texture($arName, ", "lutB(")
        ?.replace("texture($names, ", "lutA(") ?: return null
    if (listOf("HOOKED", "texture(", "ravu_zoom_lut").any { it in body }) return null
    val luts = media3RavuLuts(mpvShader) ?: return null
    return Media3RavuZoomSource(body, luts[names] ?: return null, luts[arName] ?: return null)
}

/** The LUT as two RGBA8 planes (high and low byte of a 16-bit value) plus its range. */
internal class Media3RavuLutPlanes(val high: ByteArray, val low: ByteArray, val min: Float, val range: Float)

internal fun media3RavuLutPlanes(lut: FloatArray): Media3RavuLutPlanes {
    val min = lut.min()
    val range = (lut.max() - min).takeIf { it > 0f } ?: 1f
    val high = ByteArray(lut.size)
    val low = ByteArray(lut.size)
    lut.forEachIndexed { i, v ->
        val q = (((v - min) / range) * 65535f + 0.5f).toInt().coerceIn(0, 65535)
        high[i] = (q ushr 8).toByte()
        low[i] = (q and 0xff).toByte()
    }
    return Media3RavuLutPlanes(high, low, min, range)
}

/** Decodes what the shader's `lut()` returns for one packed value (tests mirror the GLSL). */
internal fun media3RavuLutDecode(planes: Media3RavuLutPlanes, index: Int): Float {
    val q = (planes.high[index].toInt() and 0xff) * 256 + (planes.low[index].toInt() and 0xff)
    return q / 65535f * planes.range + planes.min
}

private val ravuSources = ConcurrentHashMap<String, Any>()

/** Translated once per scaler: a [Media3RavuSource] or a [Media3RavuZoomSource]. */
private fun ravuSource(context: Context, scaler: String): Any? = ravuSources[scaler] ?: run {
    val resource = MPV_IMAGE_SHADERS[scaler]?.resourceId ?: return null
    val text = runCatching { context.resources.openRawResource(resource).bufferedReader().use { it.readText() } }.getOrNull()
        ?: return null
    val source: Any = (if (scaler.startsWith("ravu_zoom")) media3RavuZoomSource(text) else media3RavuSource(text)) ?: return null
    source.also { ravuSources[scaler] = it }
}

/** RAVU-Lite 2x or RAVU-Zoom, fitted to the output size like the other Media3 upscalers. */
internal class Media3RavuEffect(
    private val scaler: String,
    private val outputWidth: Int,
    private val outputHeight: Int,
) : GlEffect {
    override fun isNoOp(inputWidth: Int, inputHeight: Int): Boolean =
        media3FitSize(inputWidth, inputHeight, outputWidth, outputHeight) == (inputWidth to inputHeight)

    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram {
        media3RequireFragmentHighp("RAVU")
        // RAVU-Zoom's LUTs are 2592 texels tall; older GPUs stop at 2048. Lite r3 is the same
        // network family with a 288-row LUT.
        val key = if (scaler.startsWith("ravu_zoom") && media3MaxTextureSize() < MEDIA3_RAVU_ZOOM_LUT_ROWS) "ravu_lite_r3" else scaler
        return when (val source = ravuSource(context, key)) {
            is Media3RavuSource -> Media3RavuShaderProgram(useHdr, source, outputWidth, outputHeight)
            is Media3RavuZoomSource -> Media3RavuZoomShaderProgram(useHdr, source, outputWidth, outputHeight)
            else -> throw VideoFrameProcessingException("RAVU shader $scaler unavailable")
        }
    }
}

private class Media3RavuShaderProgram(
    useHighPrecision: Boolean,
    source: Media3RavuSource,
    private val outputWidth: Int,
    private val outputHeight: Int,
) : BaseGlShaderProgram(media3IntermediatePrecision(useHighPrecision), /* texturePoolCapacity= */ 1) {
    private val useHighPrecision = media3IntermediatePrecision(useHighPrecision)
    private val step1 = media3GlProgram(RAVU_HEADER + RAVU_LUT_HEADER + source.step1 + RAVU_STEP1_MAIN)
    private val step2 = media3GlProgram(RAVU_HEADER + RAVU_STEP2)
    private val fit = media3GlProgram(RAVU_HEADER + RAVU_FIT)
    private val planes = media3RavuLutPlanes(source.lut)
    private val lutHigh = media3LutTexture(planes.high, source.lutWidth, source.lutHeight)
    private val lutLow = media3LutTexture(planes.low, source.lutWidth, source.lutHeight)
    private var inputWidth = 1
    private var inputHeight = 1
    private var ravuActive = false
    private var intermediate: Media3Intermediate? = null
    private var luma: Media3Intermediate? = null
    private var configured = false
    private val framebufferState = IntArray(1)
    private val viewportState = IntArray(4)

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        val (width, height) = media3FitSize(inputWidth, inputHeight, outputWidth, outputHeight)
        // Both the active two-target path and the no-intermediate fallback
        // retain their configuration while geometry and the GL program agree.
        if (configured && this.inputWidth == inputWidth && this.inputHeight == inputHeight)
            return Size(width, height)
        releaseIntermediates()
        this.inputWidth = inputWidth
        this.inputHeight = inputHeight
        ravuActive = minOf(width.toDouble() / inputWidth, height.toDouble() / inputHeight) >= MEDIA3_RAVU_MIN_SCALE
        try {
            if (ravuActive) {
                val capabilities = media3CurrentGlCapabilities()
                intermediate = media3Intermediate(inputWidth, inputHeight, useHighPrecision, capabilities)
                luma = media3Intermediate(inputWidth * 2, inputHeight * 2, useHighPrecision, capabilities)
                step2.setSamplerTexIdUniform("uTexSampler", checkNotNull(intermediate).texture, 0)
            }
            val inputSize = floatArrayOf(inputWidth.toFloat(), inputHeight.toFloat())
            step1.setSamplerTexIdUniform("uLutHigh", lutHigh, 1)
            step1.setSamplerTexIdUniform("uLutLow", lutLow, 2)
            step1.setFloatsUniformIfPresent("uInputSize", inputSize)
            step1.setFloatsUniformIfPresent("uLutMin", floatArrayOf(planes.min))
            step1.setFloatsUniformIfPresent("uLutRange", floatArrayOf(planes.range))
            step2.setFloatsUniformIfPresent("uInputSize", inputSize)
            fit.setFloatsUniformIfPresent("uInputSize", inputSize)
            fit.setFloatsUniformIfPresent("uRavu", floatArrayOf(if (ravuActive) 1f else 0f))
            fit.setFloatsUniformIfPresent("uLumaSize", floatArrayOf(inputWidth * 2f, inputHeight * 2f))
            // 2x grid texels per output pixel: above 1 the 2x luma is downscaled (MPV: dscale).
            fit.setFloatsUniformIfPresent("uDownscale", floatArrayOf(maxOf(1f, inputWidth * 2f / width)))
            configured = true
        } catch (t: Throwable) {
            releaseIntermediates()
            throw t
        }
        return Size(width, height)
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, framebufferState, 0)
        val outputFbo = framebufferState[0]
        val viewport = viewportState
        GLES20.glGetIntegerv(GLES20.GL_VIEWPORT, viewport, 0)
        try {
            media3LinearFilter(inputTexId)
            val intermediate = intermediate
            val luma = luma
            if (ravuActive && intermediate != null && luma != null) {
                // Pass 1: four 2x luma values per source pixel.
                GlUtil.focusFramebufferUsingCurrentContext(intermediate.fbo, inputWidth, inputHeight)
                step1.use()
                step1.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
                media3DrawQuad(step1)
                // Pass 2: each 2x pixel takes its quarter of the source pixel.
                GlUtil.focusFramebufferUsingCurrentContext(luma.fbo, inputWidth * 2, inputHeight * 2)
                step2.use()
                media3DrawQuad(step2)
                media3LinearFilter(luma.texture)
            }
            // Pass 3: bilinear RGB fitted to the output, plus the RAVU luma change.
            GlUtil.focusFramebufferUsingCurrentContext(outputFbo, viewport[2], viewport[3])
            fit.use()
            fit.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
            fit.setSamplerTexIdUniform("uLuma", luma?.texture?.takeIf { ravuActive } ?: inputTexId, 1)
            media3DrawQuad(fit)
        } catch (e: GlUtil.GlException) {
            try {
                GlUtil.focusFramebufferUsingCurrentContext(outputFbo, viewport[2], viewport[3])
            } catch (restore: GlUtil.GlException) {
                e.addSuppressed(restore)
            }
            throw VideoFrameProcessingException(e, presentationTimeUs)
        }
    }

    override fun release() {
        super.release()
        try {
            releaseIntermediates()
            GlUtil.deleteTexture(lutHigh)
            GlUtil.deleteTexture(lutLow)
            step1.delete()
            step2.delete()
            fit.delete()
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e)
        }
    }

    private fun releaseIntermediates() {
        configured = false
        intermediate?.release()
        luma?.release()
        intermediate = null
        luma = null
    }

}

/** Rebinds all cached uniforms/textures, including values prepared by configure(). */
internal fun media3DrawQuad(program: GlProgram) {
    program.bindAttributesAndUniforms()
    GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    GlUtil.checkGlError()
}

internal fun media3GlProgram(fragment: String, vertex: String = RAVU_VERTEX): GlProgram = try {
    GlProgram(vertex, media3FragmentSamplerPrecision(fragment)).apply {
        setBufferAttribute("aFramePosition", GlUtil.getNormalizedCoordinateBounds(), GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE)
    }
} catch (e: GlUtil.GlException) {
    throw VideoFrameProcessingException(e)
}

internal fun media3LinearFilter(texture: Int) {
    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
}

/**
 * RGBA8 LUT plane. NEAREST reads exact texel centers like MPV's `//!FILTER NEAREST`; LINEAR stays
 * exact across the two planes because the 16-bit decode is linear in both bytes.
 */
internal fun media3LutTexture(bytes: ByteArray, width: Int, height: Int, filter: Int = GLES20.GL_NEAREST): Int {
    val id = IntArray(1).also { GLES20.glGenTextures(1, it, 0) }[0]
    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id)
    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, filter)
    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, filter)
    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
    GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
    val buffer = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).put(bytes).apply { position(0) }
    GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, width, height, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buffer)
    try { GlUtil.checkGlError() } catch (e: GlUtil.GlException) { throw VideoFrameProcessingException(e) }
    return id
}

/** RAVU-Zoom: one pass at the fitted output size, luma change added to bilinear RGB. */
private class Media3RavuZoomShaderProgram(
    useHighPrecision: Boolean,
    source: Media3RavuZoomSource,
    private val outputWidth: Int,
    private val outputHeight: Int,
) : BaseGlShaderProgram(media3IntermediatePrecision(useHighPrecision), /* texturePoolCapacity= */ 1) {
    private val zoom = media3GlProgram(RAVU_HEADER + RAVU_ZOOM_LUT_HEADER + source.glsl + RAVU_ZOOM_MAIN)
    private val planesA = media3RavuLutPlanes(source.lut.values)
    private val planesB = media3RavuLutPlanes(source.lutAr.values)
    private val textures = intArrayOf(
        media3LutTexture(planesA.high, source.lut.width, source.lut.height, GLES20.GL_LINEAR),
        media3LutTexture(planesA.low, source.lut.width, source.lut.height, GLES20.GL_LINEAR),
        media3LutTexture(planesB.high, source.lutAr.width, source.lutAr.height, GLES20.GL_LINEAR),
        media3LutTexture(planesB.low, source.lutAr.width, source.lutAr.height, GLES20.GL_LINEAR),
    )
    private var lutConfigured = false
    private var configuredWidth = 0
    private var configuredHeight = 0
    private var configuredSize: Size? = null

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        if (configuredWidth == inputWidth && configuredHeight == inputHeight) {
            configuredSize?.let { return it }
        }
        // GlProgram keeps these values for this GL program's entire lifetime.
        // A resize changes only the source geometry, not the four LUTs.
        // Invalidate before setting any uniforms so a failed update is retried.
        configuredSize = null
        if (!lutConfigured) {
            listOf("uLutAHigh", "uLutALow", "uLutBHigh", "uLutBLow").forEachIndexed { i, name ->
                zoom.setSamplerTexIdUniform(name, textures[i], i + 1)
            }
            zoom.setFloatsUniformIfPresent("uLutA", floatArrayOf(planesA.min, planesA.range))
            zoom.setFloatsUniformIfPresent("uLutB", floatArrayOf(planesB.min, planesB.range))
            lutConfigured = true
        }
        zoom.setFloatsUniformIfPresent("uInputSize", floatArrayOf(inputWidth.toFloat(), inputHeight.toFloat()))
        val (w, h) = media3FitSize(inputWidth, inputHeight, outputWidth, outputHeight)
        val result = Size(w, h)
        configuredWidth = inputWidth
        configuredHeight = inputHeight
        configuredSize = result
        return result
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        try {
            media3LinearFilter(inputTexId)
            zoom.use()
            zoom.setSamplerTexIdUniform("uTexSampler", inputTexId, 0)
            media3DrawQuad(zoom)
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e, presentationTimeUs)
        }
    }

    override fun release() {
        configuredSize = null
        lutConfigured = false
        super.release()
        try {
            textures.forEach(GlUtil::deleteTexture)
            zoom.delete()
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e)
        }
    }
}

private const val RAVU_VERTEX = """#version 100
attribute vec4 aFramePosition;
varying vec2 vTexSamplingCoord;
void main() {
  gl_Position = aFramePosition;
  vTexSamplingCoord = aFramePosition.xy * 0.5 + 0.5;
}
"""

private const val RAVU_HEADER = """#version 100
#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif
uniform sampler2D uTexSampler;
uniform vec2 uInputSize;
varying vec2 vTexSamplingCoord;
float lumaOf(vec3 c) { return dot(c, vec3(0.2126, 0.7152, 0.0722)); }
"""

private const val RAVU_LUT_HEADER = """
uniform sampler2D uLutHigh;
uniform sampler2D uLutLow;
uniform float uLutMin;
uniform float uLutRange;
float lumaAt(vec2 texel) { return lumaOf(texture2D(uTexSampler, (texel + 0.5) / uInputSize).rgb); }
vec4 lut(vec2 uv) {
  // 16-bit value from two bytes; factors below 1 keep mediump in range.
  vec4 q = texture2D(uLutHigh, uv) * (65280.0 / 65535.0) + texture2D(uLutLow, uv) * (255.0 / 65535.0);
  return q * uLutRange + uLutMin;
}
"""

private const val RAVU_STEP1_MAIN = """
void main() {
  gl_FragColor = clamp(ravu(floor(vTexSamplingCoord * uInputSize)), 0.0, 1.0);
}
"""

// MPV step 2: the quarter of the source pixel this 2x pixel lies in picks one of the four values.
private const val RAVU_STEP2 = """
void main() {
  vec2 src = vTexSamplingCoord * uInputSize;
  vec2 dir = fract(src) - 0.5;
  vec4 q = texture2D(uTexSampler, (floor(src) + 0.5) / uInputSize);
  float y = dir.x > 0.0 ? (dir.y > 0.0 ? q.w : q.z) : (dir.y > 0.0 ? q.y : q.x);
  gl_FragColor = vec4(y, y, y, 1.0);
}
"""

// Between 1.41x and 2x the 2x luma is larger than the output: like MPV's default dscale
// (Hermite, widened by the downscale factor) instead of a plain bilinear tap.
private const val RAVU_FIT = """
uniform sampler2D uLuma;
uniform float uRavu;
uniform vec2 uLumaSize;
uniform float uDownscale;
float hermite(float x) { x = min(abs(x), 1.0); return (2.0 * x - 3.0) * x * x + 1.0; }
float downscaledLuma() {
  vec2 src = vTexSamplingCoord * uLumaSize - 0.5;
  vec2 base = floor(src);
  vec2 f = src - base;
  float sum = 0.0;
  float wsum = 0.0;
  for (int y = -1; y <= 2; y++) {
    for (int x = -1; x <= 2; x++) {
      vec2 o = vec2(float(x), float(y));
      vec2 d = (o - f) / uDownscale;
      float w = hermite(d.x) * hermite(d.y);
      sum += texture2D(uLuma, (base + o + 0.5) / uLumaSize).r * w;
      wsum += w;
    }
  }
  return sum / max(wsum, 1e-6);
}
void main() {
  vec3 base = texture2D(uTexSampler, vTexSamplingCoord).rgb;
  float y = uDownscale > 1.001 ? downscaledLuma() : texture2D(uLuma, vTexSamplingCoord).r;
  vec3 color = base + uRavu * (y - lumaOf(base));
  gl_FragColor = vec4(clamp(color, 0.0, 1.0), 1.0);
}
"""

private const val RAVU_ZOOM_LUT_HEADER = """
uniform sampler2D uLutAHigh;
uniform sampler2D uLutALow;
uniform sampler2D uLutBHigh;
uniform sampler2D uLutBLow;
uniform vec2 uLutA;
uniform vec2 uLutB;
float lumaAtPos(vec2 pos) { return lumaOf(texture2D(uTexSampler, pos / uInputSize).rgb); }
vec4 lutA(vec2 uv) {
  // 16-bit value from two bytes; factors below 1 keep mediump in range.
  vec4 q = texture2D(uLutAHigh, uv) * (65280.0 / 65535.0) + texture2D(uLutALow, uv) * (255.0 / 65535.0);
  return q * uLutA.y + uLutA.x;
}
vec4 lutB(vec2 uv) {
  // 16-bit value from two bytes; factors below 1 keep mediump in range.
  vec4 q = texture2D(uLutBHigh, uv) * (65280.0 / 65535.0) + texture2D(uLutBLow, uv) * (255.0 / 65535.0);
  return q * uLutB.y + uLutB.x;
}
"""

private const val RAVU_ZOOM_MAIN = """
void main() {
  vec3 base = texture2D(uTexSampler, vTexSamplingCoord).rgb;
  float y = ravuZoom().x;
  gl_FragColor = vec4(clamp(base + (y - lumaOf(base)), 0.0, 1.0), 1.0);
}
"""
