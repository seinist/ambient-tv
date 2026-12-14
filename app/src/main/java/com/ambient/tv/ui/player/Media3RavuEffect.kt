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

// Only ASCII uses the contiguous fast path. Other hexadecimal Unicode digits
// and words split across lines keep the existing scalar decoder.
private val MEDIA3_LUT_ASCII_HEX = IntArray(128) { it.toChar().digitToIntOrNull(16) ?: -1 }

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
                // Decode complete little-endian float words without updating the
                // per-nibble state. Do not look across a trimmed line boundary.
                while (nibble == 0 && right - left >= 8) {
                    if (index >= values.size) return null
                    val c0 = mpvShader[left].code
                    val c1 = mpvShader[left + 1].code
                    val c2 = mpvShader[left + 2].code
                    val c3 = mpvShader[left + 3].code
                    val c4 = mpvShader[left + 4].code
                    val c5 = mpvShader[left + 5].code
                    val c6 = mpvShader[left + 6].code
                    val c7 = mpvShader[left + 7].code
                    if ((c0 or c1 or c2 or c3 or c4 or c5 or c6 or c7) >= 128) break
                    val d0 = MEDIA3_LUT_ASCII_HEX[c0]
                    val d1 = MEDIA3_LUT_ASCII_HEX[c1]
                    val d2 = MEDIA3_LUT_ASCII_HEX[c2]
                    val d3 = MEDIA3_LUT_ASCII_HEX[c3]
                    val d4 = MEDIA3_LUT_ASCII_HEX[c4]
                    val d5 = MEDIA3_LUT_ASCII_HEX[c5]
                    val d6 = MEDIA3_LUT_ASCII_HEX[c6]
                    val d7 = MEDIA3_LUT_ASCII_HEX[c7]
                    if ((d0 or d1 or d2 or d3 or d4 or d5 or d6 or d7) < 0) return null
                    val value = Float.fromBits((d0 shl 4) or d1 or (d2 shl 12) or (d3 shl 8) or
                        (d4 shl 20) or (d5 shl 16) or (d6 shl 28) or (d7 shl 24))
                    if (!value.isFinite()) return null
                    values[index++] = value
                    left += 8
                }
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

private sealed interface Media3RavuPackedSource
private class Media3RavuPackedLite(step1: String, val lut: Media3PackedLut) : Media3RavuPackedSource {
    val fragments = listOf(
        RAVU_HEADER + RAVU_LUT_HEADER + step1 + RAVU_STEP1_MAIN,
        RAVU_HEADER + RAVU_STEP2, RAVU_HEADER + RAVU_FIT,
    )
}
private class Media3RavuPackedZoom(
    glsl: String, val lut: Media3PackedLut, val lutAr: Media3PackedLut,
) : Media3RavuPackedSource {
    val fragments = listOf(RAVU_HEADER + RAVU_ZOOM_LUT_HEADER + glsl + RAVU_ZOOM_MAIN)
}

private fun Media3RavuLut.pack() = Media3PackedLut(width, height, media3RavuLutPlanes(values))

private val ravuSources = Media3ShaderResourceCache<String, Media3RavuPackedSource>()

/** Translate and quantize once per bundled scaler; do not retain the original float arrays. */
private fun ravuSource(context: Context, scaler: String): Media3RavuPackedSource? {
    if (scaler !in MEDIA3_RAVU_SCALERS) return null
    return ravuSources.getOrLoad(scaler) {
        val resource = MPV_IMAGE_SHADERS[scaler]?.resourceId ?: return@getOrLoad null
        val text = runCatching { context.resources.openRawResource(resource).bufferedReader().use { it.readText() } }.getOrNull()
            ?: return@getOrLoad null
        if (scaler.startsWith("ravu_zoom")) {
            media3RavuZoomSource(text)?.let { Media3RavuPackedZoom(it.glsl, it.lut.pack(), it.lutAr.pack()) }
        } else {
            media3RavuSource(text)?.let {
                Media3RavuPackedLite(it.step1, Media3PackedLut(it.lutWidth, it.lutHeight, media3RavuLutPlanes(it.lut)))
            }
        }
    }
}

/** RAVU-Lite 2x or RAVU-Zoom, fitted to the output size like the other Media3 upscalers. */
internal class Media3RavuEffect(
    private val scaler: String,
    private val outputWidth: Int,
    private val outputHeight: Int,
    private val preferSingleChannelLuma: Boolean = true,
    // Injectable only for the existing GL audit's same-filter setup-failure reference.
    private val createDirectFit: () -> Media3SinglePassProgram = {
        Media3SinglePassProgram.create(RAVU_HEADER + RAVU_DIRECT_FIT)
    },
) : GlEffect {
    override fun isNoOp(inputWidth: Int, inputHeight: Int): Boolean =
        media3FitSize(inputWidth, inputHeight, outputWidth, outputHeight) == (inputWidth to inputHeight)

    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram {
        media3RequireFragmentHighp("RAVU")
        // RAVU-Zoom's LUTs are 2592 texels tall; older GPUs stop at 2048. Lite r3 is the same
        // network family with a 288-row LUT.
        val key = if (scaler.startsWith("ravu_zoom") && media3MaxTextureSize() < MEDIA3_RAVU_ZOOM_LUT_ROWS) "ravu_lite_r3" else scaler
        return when (val source = ravuSource(context, key)) {
            is Media3RavuPackedLite -> Media3RavuShaderProgram(useHdr, source, outputWidth, outputHeight, preferSingleChannelLuma, createDirectFit)
            is Media3RavuPackedZoom -> Media3RavuZoomShaderProgram(useHdr, source, outputWidth, outputHeight)
            null -> throw VideoFrameProcessingException("RAVU shader $scaler unavailable")
        }
    }
}

/** Configuration-time audit only; no GL queries or per-frame bookkeeping. */
internal interface Media3RavuLumaFormat {
    val lumaFormat: Media3IntermediateFormat?
    val usesDirectFit: Boolean
}

private class Media3RavuShaderProgram(
    useHighPrecision: Boolean,
    source: Media3RavuPackedLite,
    private val outputWidth: Int,
    private val outputHeight: Int,
    private val preferSingleChannelLuma: Boolean,
    private val createDirectFit: () -> Media3SinglePassProgram,
) : BaseGlShaderProgram(media3IntermediatePrecision(useHighPrecision), /* texturePoolCapacity= */ 1), Media3RavuLumaFormat {
    private val useHighPrecision = media3IntermediatePrecision(useHighPrecision)
    private val planes = source.lut.planes
    private val resources = media3LutGlResources(
        source.fragments,
        listOf(
            Media3LutUpload(planes.high, source.lut.width, source.lut.height),
            Media3LutUpload(planes.low, source.lut.width, source.lut.height),
        ),
    )
    private val passes = Media3SinglePassProgram.forPasses(resources, listOf(
        Media3FullscreenPassSpec(listOf("uLutHigh", "uLutLow")),
        Media3FullscreenPassSpec(),
        Media3FullscreenPassSpec(auxiliaryName = "uLuma"),
    ))
    private val step1 = passes[0]
    private val step2 = passes[1]
    private val fit = passes[2]
    private var directFit: Media3SinglePassProgram? = null
    private var directFitAttempted = false
    private var downscale = 1f
    private val step1Uniforms: () -> Unit = {
        step1.setFloat("uLutMin", planes.min)
        step1.setFloat("uLutRange", planes.range)
    }
    private val step2Uniforms: () -> Unit = {}
    private val fitUniforms: () -> Unit = {
        fit.setFloat("uRavu", if (ravuActive) 1f else 0f)
        fit.setVec2("uLumaSize", inputWidth * 2f, inputHeight * 2f)
        fit.setFloat("uDownscale", downscale)
    }
    private var inputWidth = 1
    private var inputHeight = 1
    private var ravuActive = false
    private var intermediate: Media3Intermediate? = null
    private var luma: Media3Intermediate? = null
    override val lumaFormat: Media3IntermediateFormat? get() = luma?.format
    override val usesDirectFit: Boolean get() = configured && !ravuActive && directFit != null
    private var configured = false
    private val frameTargets = Media3FrameTargets()
    private var es3 = false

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
                // Step 2 stores replicated luminance; fit observes only .r.
                // Keep the original high-precision path and compatible fallback.
                luma = if (preferSingleChannelLuma && !useHighPrecision) {
                    media3NeuralLumaIntermediate(inputWidth * 2, inputHeight * 2, allowCompatibleFallback = true)
                } else media3Intermediate(inputWidth * 2, inputHeight * 2, useHighPrecision, capabilities)
                es3 = capabilities.es3
            }
            // 2x grid texels per output pixel: above 1 the 2x luma is downscaled (MPV: dscale).
            downscale = maxOf(1f, inputWidth * 2f / width)
            step1.configure(inputWidth, inputHeight, 1f)
            step2.configure(inputWidth, inputHeight, 1f)
            fit.configure(inputWidth, inputHeight, 1f)
            if (!ravuActive) {
                // No extra link for active-only playback. A recoverable setup failure
                // retains the original fit for this GL program's entire lifetime.
                if (!directFitAttempted) {
                    directFitAttempted = true
                    directFit = try {
                        createDirectFit()
                    } catch (_: VideoFrameProcessingException) {
                        null
                    } catch (_: IllegalStateException) {
                        null
                    }
                }
                directFit?.configure(inputWidth, inputHeight, 1f)
            }
            configured = true
        } catch (t: Throwable) {
            media3ShaderRollback(t) { releaseIntermediates() }
            throw t
        }
        return Size(width, height)
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        check(configured)
        try {
            val intermediate = intermediate
            val luma = luma
            if (ravuActive && intermediate != null && luma != null) {
                frameTargets.render(es3) {
                    // Pass 1: four 2x luma values per source pixel.
                    focus(intermediate.fbo, inputWidth, inputHeight)
                    step1.draw(inputTexId, 0f, step1Uniforms)
                    // Pass 2: each 2x pixel takes its quarter of the source pixel.
                    focus(luma.fbo, inputWidth * 2, inputHeight * 2)
                    step2.draw(intermediate.texture, 0f, step2Uniforms)
                    output()
                    drawFit(inputTexId, luma.texture)
                }
            } else {
                // The inactive fit is plain clamped bilinear RGB. Keep the original
                // fit as the same-filter fallback if the specialized link failed.
                val direct = directFit?.takeUnless { ravuActive }
                if (direct != null) direct.draw(inputTexId, 0f, step2Uniforms)
                else drawFit(inputTexId, luma?.texture?.takeIf { ravuActive } ?: inputTexId)
            }
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e, presentationTimeUs)
        }
    }

    private fun drawFit(inputTexId: Int, lumaTexture: Int) {
        // Bilinear RGB fitted to the output, plus the RAVU luma change.
        fit.drawWithAuxiliary(inputTexId, lumaTexture, 0f, fitUniforms)
    }

    override fun release() {
        try {
            media3ReleaseShaderResources({ super.release() }, { releaseIntermediates() }, {
                val old = directFit
                directFit = null
                old?.release()
            }, { resources.release() })
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e)
        }
    }

    private fun releaseIntermediates() {
        configured = false
        val oldIntermediate = intermediate
        val oldLuma = luma
        intermediate = null
        luma = null
        media3ReleaseShaderResources({ oldIntermediate?.release() }, { oldLuma?.release() })
    }

}

/** Rebinds all cached uniforms/textures, including values prepared by configure(). */
internal fun media3DrawQuad(program: GlProgram) {
    program.bindAttributesAndUniforms()
    GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    GlUtil.checkGlError()
}

internal fun media3GlProgram(fragment: String, vertex: String = RAVU_VERTEX): GlProgram = try {
    val program = GlProgram(vertex, media3FragmentSamplerPrecision(fragment))
    try {
        program.setBufferAttribute("aFramePosition", GlUtil.getNormalizedCoordinateBounds(), GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE)
        program
    } catch (failure: Throwable) {
        media3ShaderRollback(failure) { program.delete() }
        throw failure
    }
} catch (e: GlUtil.GlException) {
    throw VideoFrameProcessingException(e)
}

internal fun media3LinearFilter(texture: Int) {
    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
    GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
}

/** RAVU-Zoom: one pass at the fitted output size, luma change added to bilinear RGB. */
private class Media3RavuZoomShaderProgram(
    useHighPrecision: Boolean,
    source: Media3RavuPackedZoom,
    private val outputWidth: Int,
    private val outputHeight: Int,
) : BaseGlShaderProgram(media3IntermediatePrecision(useHighPrecision), /* texturePoolCapacity= */ 1) {
    private val planesA = source.lut.planes
    private val planesB = source.lutAr.planes
    private val resources = media3LutGlResources(
        source.fragments,
        listOf(
            Media3LutUpload(planesA.high, source.lut.width, source.lut.height, GLES20.GL_LINEAR),
            Media3LutUpload(planesA.low, source.lut.width, source.lut.height, GLES20.GL_LINEAR),
            Media3LutUpload(planesB.high, source.lutAr.width, source.lutAr.height, GLES20.GL_LINEAR),
            Media3LutUpload(planesB.low, source.lutAr.width, source.lutAr.height, GLES20.GL_LINEAR),
        ),
    )
    private val zoom = Media3SinglePassProgram.forLuts(resources,
        listOf("uLutAHigh", "uLutALow", "uLutBHigh", "uLutBLow"))
    private val configureUniforms: () -> Unit = {
        zoom.setVec2("uLutA", planesA.min, planesA.range)
        zoom.setVec2("uLutB", planesB.min, planesB.range)
    }

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        val (w, h) = media3FitSize(inputWidth, inputHeight, outputWidth, outputHeight)
        zoom.configure(inputWidth, inputHeight, 1f)
        return Size(w, h)
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        try {
            zoom.draw(inputTexId, 0f, configureUniforms)
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e, presentationTimeUs)
        }
    }

    override fun release() {
        try {
            media3ReleaseShaderResources({ super.release() }, { zoom.release() }, { resources.release() })
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e)
        }
    }
}

internal const val RAVU_VERTEX = """#version 100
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

// Separate program: the active fit retains its exact original compiler input.
private const val RAVU_DIRECT_FIT = """
void main() {
  vec3 base = texture2D(uTexSampler, vTexSamplingCoord).rgb;
  gl_FragColor = vec4(clamp(base, 0.0, 1.0), 1.0);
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
