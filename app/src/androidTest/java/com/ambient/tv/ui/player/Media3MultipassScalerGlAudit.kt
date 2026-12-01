@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ambient.tv.ui.player

import android.content.Context
import android.opengl.GLES20
import android.opengl.GLES30
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlUtil
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import java.nio.ByteBuffer

/** Exercise production scalers in an offset output viewport, including resize and fallback. */
internal fun auditMedia3MultipassScalerTargets(context: Context, log: (String) -> Unit) {
    if (!media3FragmentHighp()) {
        log("SKIP scaler target audit: fragment highp unavailable")
        return
    }
    val es3 = media3CurrentGlCapabilities().es3
    val effects: List<Pair<String, GlEffect>> = listOf(
        "ravu_lite_r2" to Media3RavuEffect("ravu_lite_r2", 32, 32),
        "ravu_lite_r3" to Media3RavuEffect("ravu_lite_r3", 32, 32),
        "ravu_lite_r4" to Media3RavuEffect("ravu_lite_r4", 32, 32),
        "spline36" to Media3KernelEffect("spline36", 32, 32, antiring = 100),
        "ewa_lanczos" to Media3KernelEffect("ewa_lanczos", 32, 32, antiring = 100),
        "spline36 downscale" to Media3KernelEffect("spline36", 16, 16, antiring = 100, downscaling = true),
    )
    var comparisons = 0
    var rebindComparisons = 0
    for ((label, effect) in effects) {
        var lumaComparisons = 0
        var lumaBlocked = false
        val program = effect.toGlShaderProgram(context, false) as BaseGlShaderProgram
        try {
            for ((w, h) in listOf(11 to 9, 25 to 25, 16 to 16, 11 to 9)) {
                val size = program.configure(w, h)
                val ow = size.width
                val oh = size.height
                val owner = Media3ShaderResources()
                try {
                    owner.build {
                        val input = acquire({ GlUtil.createTexture(w, h, false) }, GlUtil::deleteTexture)
                        val output = acquire({ GlUtil.createTexture(ow + 6, oh + 4, false) }, GlUtil::deleteTexture)
                        val fbo = acquire({ GlUtil.createFboForTexture(output) }, GlUtil::deleteFbo)
                        val readFbo = if (es3) {
                            val readTexture = acquire({ GlUtil.createTexture(1, 1, false) }, GlUtil::deleteTexture)
                            acquire({ GlUtil.createFboForTexture(readTexture) }, GlUtil::deleteFbo)
                        } else fbo
                        val bytes = ByteBuffer.allocateDirect(w * h * 4)
                        for (y in 0 until h) for (x in 0 until w) {
                            bytes.put(((x * 31 + y * 17) and 255).toByte())
                            bytes.put(((x * 11 + y * 79) and 255).toByte())
                            bytes.put(((x * 53 + y * 7) and 255).toByte())
                            bytes.put(255.toByte())
                        }
                        bytes.flip()
                        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, input)
                        GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, w, h,
                            GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, bytes)
                        GlUtil.checkGlError()
                        fun render(x: Int, y: Int, shader: BaseGlShaderProgram = program,
                                   texture: Int = input): ByteArray {
                            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo)
                            GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
                            GLES20.glClearColor(0f, 0f, 0f, 0f)
                            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                            GLES20.glViewport(x, y, ow, oh)
                            if (es3) GLES20.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, readFbo)
                            shader.drawFrame(texture, comparisons.toLong() * 33_333L)
                            val binding = IntArray(1)
                            GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, binding, 0)
                            check(binding[0] == fbo) { "$label output framebuffer lost" }
                            val viewport = IntArray(4)
                            GLES20.glGetIntegerv(GLES20.GL_VIEWPORT, viewport, 0)
                            check(viewport.contentEquals(intArrayOf(x, y, ow, oh))) { "$label output viewport lost" }
                            if (es3) {
                                GLES20.glGetIntegerv(GLES30.GL_READ_FRAMEBUFFER_BINDING, binding, 0)
                                check(binding[0] == readFbo) { "$label independent read framebuffer lost" }
                                GLES20.glBindFramebuffer(GLES30.GL_READ_FRAMEBUFFER, fbo)
                            }
                            val actual = ByteBuffer.allocateDirect(ow * oh * 4)
                            GLES20.glReadPixels(x, y, ow, oh, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, actual)
                            val guard = ByteBuffer.allocateDirect(4)
                            GLES20.glReadPixels(ow + 5, oh + 3, 1, 1, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, guard)
                            GlUtil.checkGlError()
                            check(guard.get(3) == 0.toByte()) { "$label wrote outside viewport" }
                            actual.position(0)
                            return ByteArray(actual.capacity()).also { actual.get(it) }
                        }
                        val reference = render(0, 0)
                        val offset = render(3, 2)
                        check(reference.contentEquals(offset)) { "$label output changed with viewport origin ($w x $h)" }
                        check(reference.indices.filter { it % 4 == 3 }.all { reference[it] == 255.toByte() }) {
                            "$label did not draw the full output"
                        }
                        comparisons++
                        if (label.startsWith("ravu_lite_")) {
                            val active = minOf(ow.toDouble() / w, oh.toDouble() / h) >= MEDIA3_RAVU_MIN_SCALE
                            val ravu = program as Media3RavuLumaFormat
                            val candidateFormat = ravu.lumaFormat
                            if (active) {
                                check(!ravu.usesDirectFit) { "$label active fit was replaced" }
                                checkNotNull(candidateFormat)
                                val original = Media3RavuEffect(label, 32, 32, preferSingleChannelLuma = false)
                                    .toGlShaderProgram(context, false) as BaseGlShaderProgram
                                try {
                                    val originalSize = original.configure(w, h)
                                    check(originalSize.width == ow && originalSize.height == oh)
                                    val originalFormat = checkNotNull((original as Media3RavuLumaFormat).lumaFormat)
                                    check(originalFormat != Media3IntermediateFormat.R16F)
                                    val optimized = originalFormat == Media3IntermediateFormat.RGBA16F &&
                                        candidateFormat == Media3IntermediateFormat.R16F
                                    if (optimized || originalFormat == candidateFormat) {
                                        check(reference.contentEquals(render(0, 0, original))) {
                                            "$label luma storage changed output pixels ($w x $h)"
                                        }
                                    }
                                    if (optimized) lumaComparisons++
                                    else {
                                        lumaBlocked = true
                                        log("SKIP $label R16F luma qualification: reference=$originalFormat candidate=$candidateFormat")
                                    }
                                } finally {
                                    original.release()
                                }
                            } else {
                                check(candidateFormat == null) { "$label inactive path allocated luma" }
                                if (!ravu.usesDirectFit) log("SKIP $label direct fit qualification: link unavailable")
                                var attempts = 0
                                val legacy = Media3RavuEffect(label, 32, 32, createDirectFit = {
                                    attempts++
                                    throw VideoFrameProcessingException("Injected direct fit setup failure")
                                }).toGlShaderProgram(context, false) as BaseGlShaderProgram
                                try {
                                    repeat(2) {
                                        val legacySize = legacy.configure(w, h)
                                        check(legacySize.width == ow && legacySize.height == oh)
                                        check(!(legacy as Media3RavuLumaFormat).usesDirectFit)
                                        check(reference.contentEquals(render(0, 0, legacy))) {
                                            "$label inactive direct fit changed output pixels ($w x $h)"
                                        }
                                    }
                                    check(attempts == 1) { "$label retried a failed direct fit link" }
                                } finally {
                                    legacy.release()
                                }
                            }
                            // New texture, same geometry: the borrowed passes must rebind the
                            // dynamic image/auxiliary inputs without losing static LUT uniforms.
                            val alternate = acquire({ GlUtil.createTexture(w, h, false) }, GlUtil::deleteTexture)
                            for (n in 0 until bytes.capacity()) {
                                if (n % 4 != 3) bytes.put(n, (255 - (bytes.get(n).toInt() and 255)).toByte())
                            }
                            bytes.position(0)
                            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, alternate)
                            GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, w, h,
                                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, bytes)
                            GlUtil.checkGlError()
                            val fresh = effect.toGlShaderProgram(context, false) as BaseGlShaderProgram
                            try {
                                val freshSize = fresh.configure(w, h)
                                check(freshSize.width == ow && freshSize.height == oh)
                                val expected = render(0, 0, fresh, alternate)
                                val actual = render(3, 2, program, alternate)
                                check(expected.contentEquals(actual)) { "$label stale sampler or uniform after rebinding" }
                                check(!reference.contentEquals(actual)) { "$label ignored changed input texture" }
                                rebindComparisons++
                            } finally {
                                fresh.release()
                            }
                        }
                    }
                } finally {
                    owner.release()
                }
            }
        } finally {
            program.release()
        }
        if (label.startsWith("ravu_lite_") && !lumaBlocked) {
            check(lumaComparisons == 3)
            log("PASS $label luma R16F parity: $lumaComparisons exact full-frame comparisons")
        }
        log("PASS $label production viewport and resize parity")
    }
    log("PASS scaler targets: $comparisons exact viewport comparisons, $rebindComparisons RAVU rebind comparisons; independent read framebuffer checked=$es3")
}
