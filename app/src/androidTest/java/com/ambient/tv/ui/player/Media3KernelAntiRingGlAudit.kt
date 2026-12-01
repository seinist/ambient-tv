@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ambient.tv.ui.player

import android.opengl.GLES20
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import java.nio.ByteBuffer

/** Compare actual generated separable shaders and automatic small EWA reuse on the device GL context. */
internal fun auditMedia3KernelAntiRingParity(log: (String) -> Unit) {
    if (!media3FragmentHighp()) {
        log("SKIP kernel anti-ringing parity: fragment highp unavailable")
        return
    }
    val capabilities = media3CurrentGlCapabilities()
    var comparisons = 0
    var polarComparisons = 0
    for ((key, kernel) in MEDIA3_KERNELS) {
        val widePolar = kernel.polar && kernel.taps >= 3
        val packed = kernel.packedLut
        val resources = media3LutGlResources(
            listOf(media3KernelShader(kernel, antiring = 100.takeIf { kernel.polar } ?: 0, referencePolar = true),
                if (widePolar) generateMedia3KernelShader(kernel, false, 100,
                    referencePolar = true, prunePolarSupport = true)
                else media3KernelShader(kernel, antiring = 100)),
            listOf(Media3LutUpload(packed.rgba, MEDIA3_KERNEL_LUT_SIZE, 1, GLES20.GL_LINEAR)),
        )
        try {
            for ((w, h) in listOf(3 to 5, 17 to 11, 31 to 19)) {
                val ow = w * 2 + 1
                val oh = h * 2 + 1
                val owner = Media3ShaderResources()
                try {
                    owner.build {
                        val input = acquire({ GlUtil.createTexture(w, h, false) }, GlUtil::deleteTexture)
                        val mid = if (kernel.polar) null else
                            acquire({ media3Intermediate(ow, h, false, capabilities) }, Media3Intermediate::release)
                        val output = acquire({ GlUtil.createTexture(ow, oh, false) }, GlUtil::deleteTexture)
                        val fbo = acquire({ GlUtil.createFboForTexture(output) }, GlUtil::deleteFbo)
                        val inputBytes = ByteBuffer.allocateDirect(w * h * 4)
                        val pixels = ByteBuffer.allocateDirect(ow * oh * 4)
                        fun pass(program: GlProgram, texture: Int, iw: Int, ih: Int,
                                 horizontal: Boolean, sigmoid: Boolean, antiring: Float) {
                            program.use()
                            program.setSamplerTexIdUniform("uTexSampler", texture, 0)
                            program.setSamplerTexIdUniform("uLut", resources.textures[0], 1)
                            program.setFloatsUniformIfPresent("uLutValue", floatArrayOf(packed.min, packed.range))
                            program.setFloatsUniformIfPresent("uInputSize", floatArrayOf(iw.toFloat(), ih.toFloat()))
                            program.setFloatsUniformIfPresent("uDir", if (kernel.polar) floatArrayOf(1f, 1f)
                                else if (horizontal) floatArrayOf(1f, 0f) else floatArrayOf(0f, 1f))
                            program.setFloatsUniformIfPresent("uSigmoid", if (!sigmoid) floatArrayOf(0f, 0f)
                                else if (kernel.polar) floatArrayOf(1f, 1f)
                                else if (horizontal) floatArrayOf(1f, 0f) else floatArrayOf(0f, 1f))
                            program.setFloatsUniformIfPresent("uFilterScale", floatArrayOf(1f))
                            program.setFloatsUniformIfPresent("uAntiRing", floatArrayOf(antiring))
                            media3DrawQuad(program)
                        }
                        fun render(program: GlProgram, sigmoid: Boolean, antiring: Float): ByteArray {
                            if (mid != null) {
                                GlUtil.focusFramebufferUsingCurrentContext(mid.fbo, ow, h)
                                pass(program, input, w, h, true, sigmoid, 0f)
                                GlUtil.focusFramebufferUsingCurrentContext(fbo, ow, oh)
                                pass(program, mid.texture, ow, h, false, sigmoid, antiring)
                            } else {
                                GlUtil.focusFramebufferUsingCurrentContext(fbo, ow, oh)
                                pass(program, input, w, h, true, sigmoid, antiring)
                            }
                            pixels.clear()
                            GLES20.glReadPixels(0, 0, ow, oh, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixels)
                            GlUtil.checkGlError()
                            pixels.position(0)
                            return ByteArray(pixels.capacity()).also { pixels.get(it) }
                        }
                        repeat(3) { pattern ->
                            inputBytes.clear()
                            for (y in 0 until h) for (x in 0 until w) {
                                for (channel in 0..2) {
                                    val value = when (pattern) {
                                        0 -> 113
                                        1 -> if ((x + y) % 2 == 0) 0 else 255
                                        else -> (x * 31 + y * 79 + channel * 53) and 255
                                    }
                                    inputBytes.put(value.toByte())
                                }
                                inputBytes.put(255.toByte())
                            }
                            inputBytes.flip()
                            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, input)
                            GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, w, h,
                                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, inputBytes)
                            GlUtil.checkGlError()
                            for (sigmoid in listOf(false, true)) for (antiring in listOf(0f, 0.5f, 1f)) {
                                val expected = render(resources.programs[0], sigmoid, antiring)
                                val actual = render(resources.programs[1], sigmoid, antiring)
                                check(expected.contentEquals(actual)) {
                                    "$key anti-ringing mismatch at ${w}x$h, pattern=$pattern, sigmoid=$sigmoid, strength=$antiring"
                                }
                                if (kernel.polar) polarComparisons++ else comparisons++
                            }
                        }
                    }
                } finally {
                    owner.release()
                }
            }
        } finally {
            resources.release()
        }
        if (widePolar) log("PASS $key full-frame pruned polar support candidate parity")
        else if (kernel.polar) log("PASS $key full-frame polar anti-ringing candidate parity")
        else log("PASS $key full-frame two-pass kernel anti-ringing parity")
    }
    log("PASS kernel anti-ringing: $comparisons exact RGBA8 output comparisons (FP16 intermediate when supported)")
    log("PASS polar anti-ringing/support candidates: $polarComparisons exact RGBA8 output comparisons")
}
