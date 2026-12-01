@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ambient.tv.ui.player

import android.opengl.EGL14
import android.opengl.GLES20
import androidx.media3.common.util.GlUtil
import java.nio.ByteBuffer

/** Compare the production single-pass binder to the original Media3 binder on a real GL driver. */
internal fun auditMedia3SinglePassShaders(log: (String) -> Unit) {
    val vertex = """#version 100
attribute vec4 aFramePosition;
varying vec2 vTexSamplingCoord;
void main() {
    gl_Position = aFramePosition;
    vTexSamplingCoord = aFramePosition.xy * 0.5 + 0.5;
}
"""
    val fragment = """#version 100
#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif
uniform sampler2D uTexSampler;
uniform vec2 uInputSize;
uniform float uOutGamma;
uniform float uValue;
uniform float uSeed;
varying vec2 vTexSamplingCoord;
void main() {
    vec3 rgb = texture2D(uTexSampler, vTexSamplingCoord + vec2(0.25, -0.25) / uInputSize).rgb;
    gl_FragColor = vec4(pow(clamp(rgb * uValue + uSeed, 0.0, 1.0), vec3(uOutGamma)), 1.0);
}
"""
    val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    check(display != EGL14.EGL_NO_DISPLAY)
    check(EGL14.eglInitialize(display, IntArray(2), 0, IntArray(2), 0))
    try {
        for (version in listOf(2, 3)) {
            val configs = arrayOfNulls<android.opengl.EGLConfig>(1)
            val count = IntArray(1)
            val renderable = if (version == 2) EGL14.EGL_OPENGL_ES2_BIT else 0x0040 // EGL_OPENGL_ES3_BIT_KHR
            if (!EGL14.eglChooseConfig(display, intArrayOf(
                    EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                    EGL14.EGL_RENDERABLE_TYPE, renderable,
                    EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8,
                    EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8, EGL14.EGL_NONE),
                    0, configs, 0, 1, count, 0) || count[0] == 0) {
                check(version != 2) { "No GLES2 config" }
                log("SKIP GLES3 single-pass audit: no EGL config")
                continue
            }
            val config = checkNotNull(configs[0])
            val context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, version, EGL14.EGL_NONE), 0)
            if (context == EGL14.EGL_NO_CONTEXT) {
                check(version != 2) { "No GLES2 context" }
                log("SKIP GLES3 single-pass audit: context unavailable")
                continue
            }
            val surface = EGL14.eglCreatePbufferSurface(display, config,
                intArrayOf(EGL14.EGL_WIDTH, 32, EGL14.EGL_HEIGHT, 32, EGL14.EGL_NONE), 0)
            try {
                check(surface != EGL14.EGL_NO_SURFACE)
                check(EGL14.eglMakeCurrent(display, surface, surface, context))
                val legacy = media3GlProgram(fragment, vertex)
                try {
                    val optimized = Media3SinglePassProgram.create(vertex, fragment)
                    try {
                        var setups = 0
                        val setup: () -> Unit = {
                            setups++
                            optimized.setFloat("uValue", 0.75f)
                            optimized.setFloat("optimizedOut", 99f)
                        }
                        val dimensions = listOf(16 to 12, 16 to 12, 19 to 13, 19 to 13, 16 to 12)
                        dimensions.forEachIndexed { index, (width, height) ->
                            val seed = index * 0.03125f
                            val gamma = if (index < 4) 0.9f else 1.1f
                            val input = GlUtil.createTexture(width, height, false)
                            try {
                                val pixels = ByteBuffer.allocateDirect(width * height * 4)
                                for (y in 0 until height) for (x in 0 until width) {
                                    pixels.put(((x * 17 + y * 31 + index * 19) and 255).toByte())
                                    pixels.put(((x * 43 + y * 11 + index * 29) and 255).toByte())
                                    pixels.put(((x * 7 + y * 53 + index * 97) and 255).toByte())
                                    pixels.put(255.toByte())
                                }
                                pixels.position(0)
                                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, input)
                                GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, width, height,
                                    GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixels)
                                GlUtil.checkGlError()
                                fun readOutput(): ByteArray {
                                    val bytes = ByteBuffer.allocateDirect(width * height * 4)
                                    GLES20.glReadPixels(0, 0, width, height, GLES20.GL_RGBA,
                                        GLES20.GL_UNSIGNED_BYTE, bytes)
                                    GlUtil.checkGlError()
                                    return ByteArray(bytes.capacity()).also { bytes.position(0); bytes.get(it) }
                                }
                                GlUtil.focusFramebufferUsingCurrentContext(0, width, height)
                                legacy.use()
                                legacy.setSamplerTexIdUniform("uTexSampler", input, 0)
                                legacy.setFloatsUniformIfPresent("uInputSize", floatArrayOf(width.toFloat(), height.toFloat()))
                                legacy.setFloatsUniformIfPresent("uOutGamma", floatArrayOf(gamma))
                                legacy.setFloatsUniformIfPresent("uValue", floatArrayOf(0.75f))
                                legacy.setFloatsUniformIfPresent("uSeed", floatArrayOf(seed))
                                media3DrawQuad(legacy)
                                val expected = readOutput()
                                // Input textures and the active program are not owned by the optimized binder.
                                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST)
                                GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST)
                                GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + 1)
                                GLES20.glClearColor(0f, 0f, 0f, 0f)
                                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                                optimized.configure(width, height, gamma)
                                optimized.draw(input, seed, setup)
                                check(expected.contentEquals(readOutput())) {
                                    "GLES$version single-pass output differs at frame $index"
                                }
                            } finally {
                                GlUtil.deleteTexture(input)
                            }
                        }
                        check(setups == 3) { "Expected 3 static uniform setups, got $setups" }
                        log("PASS GLES$version single-pass binder, 5 full-frame comparisons")
                    } finally {
                        optimized.release()
                    }
                } finally {
                    legacy.delete()
                }
                auditMedia3FixedLutBinding(version, log)
                auditMedia3NeutralGamma(version, vertex, log)
            } finally {
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
                EGL14.eglDestroyContext(display, context)
            }
        }
    } finally {
        EGL14.eglTerminate(display)
        EGL14.eglReleaseThread()
    }
}

/** Exercise the one/two/four private sampler layouts used by polar kernels, NIS and RAVU-Zoom. */
private fun auditMedia3FixedLutBinding(version: Int, log: (String) -> Unit) {
    for (count in listOf(1, 2, 4)) {
        val names = List(count) { "uLut$it" }
        val declarations = names.joinToString("\n") { "uniform sampler2D $it;" }
        val taps = names.joinToString(" + ") { "texture2D($it, uv).rgb" }
        val fragment = """#version 100
#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif
uniform sampler2D uTexSampler;
uniform vec2 uInputSize;
uniform vec2 uCoef;
$declarations
varying vec2 vTexSamplingCoord;
void main() {
    vec2 uv = vTexSamplingCoord + vec2(0.25, -0.25) / uInputSize;
    vec3 lut = ($taps) / ${count}.0;
    gl_FragColor = vec4(clamp(texture2D(uTexSampler, uv).rgb * uCoef.x + lut * uCoef.y, 0.0, 1.0), 1.0);
}
"""
        val uploads = List(count) { i ->
            Media3LutUpload(ByteArray(16) { j -> ((j * 17 + i * 41) and 255).toByte() }, 2, 2)
        }
        val legacy = media3LegacyLutAuditResources(listOf(fragment), uploads)
        try {
            val resources = media3LutGlResources(listOf(fragment), uploads)
            try {
                val optimized = Media3SinglePassProgram.forLuts(resources, names)
                val program = legacy.programs.single()
                var setups = 0
                val setup: () -> Unit = {
                    setups++
                    optimized.setVec2("uCoef", 0.75f, 0.25f)
                }
                val sequence = listOf(16 to 12, 16 to 12, 19 to 13, 19 to 13, 16 to 12)
                for ((index, size) in sequence.withIndex()) {
                    val (width, height) = size
                    val input = GlUtil.createTexture(width, height, false)
                    try {
                        val bytes = ByteBuffer.allocateDirect(width * height * 4)
                        repeat(width * height * 4) { i -> bytes.put(((i * 13 + index * 29) and 255).toByte()) }
                        bytes.position(0)
                        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, input)
                        GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, width, height,
                            GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, bytes)
                        GlUtil.checkGlError()
                        fun readOutput(): ByteArray {
                            val output = ByteBuffer.allocateDirect(width * height * 4)
                            GLES20.glReadPixels(0, 0, width, height, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, output)
                            GlUtil.checkGlError()
                            return ByteArray(output.capacity()).also { output.position(0); output.get(it) }
                        }
                        GlUtil.focusFramebufferUsingCurrentContext(0, width, height)
                        program.use()
                        program.setSamplerTexIdUniform("uTexSampler", input, 0)
                        names.forEachIndexed { i, name -> program.setSamplerTexIdUniform(name, legacy.textures[i], i + 1) }
                        program.setFloatsUniformIfPresent("uInputSize", floatArrayOf(width.toFloat(), height.toFloat()))
                        program.setFloatsUniformIfPresent("uCoef", floatArrayOf(0.75f, 0.25f))
                        media3DrawQuad(program)
                        val expected = readOutput()
                        // Another effect can disturb every unit binding, but cannot mutate private LUT objects.
                        for (unit in 0..count) {
                            GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + unit)
                            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, input)
                        }
                        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST)
                        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST)
                        GLES20.glClearColor(0f, 0f, 0f, 0f)
                        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                        optimized.configure(width, height, 1f)
                        optimized.draw(input, 0f, setup)
                        check(expected.contentEquals(readOutput())) {
                            "GLES$version $count-LUT output differs at frame $index"
                        }
                        val value = IntArray(1)
                        for (unit in 1..count) {
                            GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + unit)
                            GLES20.glGetTexParameteriv(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, value, 0)
                            check(value[0] == GLES20.GL_LINEAR)
                        }
                        GlUtil.checkGlError()
                    } finally {
                        GlUtil.deleteTexture(input)
                    }
                }
                check(setups == 3)
                optimized.release()
                log("PASS GLES$version $count private LUTs, 5 full-frame comparisons")
            } finally {
                resources.release()
            }
        } finally {
            legacy.release()
        }
    }
}

/** Real production bodies, actual binder and automatic setup fallback, with exact neutral-gamma parity. */
private fun auditMedia3NeutralGamma(version: Int, vertex: String, log: (String) -> Unit) {
    data class Filter(val label: String, val body: String, val levels: List<List<Pair<String, Float>>>)
    val filters = listOf(
        Filter("Deband", MEDIA3_DEBAND_SHADER, listOf(
            listOf("uRange" to 8f, "uThreshold" to 0.004f, "uGrain" to 0.002f),
            listOf("uRange" to 16f, "uThreshold" to 0.008f, "uGrain" to 0.003f),
            listOf("uRange" to 24f, "uThreshold" to 0.012f, "uGrain" to 0.004f),
        )),
        Filter("Deblock", MEDIA3_DEBLOCK_SHADER, listOf(0.25f, 0.5f, 0.75f).map {
            listOf("uDeblockStrength" to it)
        }),
        Filter("Film Grain", MEDIA3_FILM_GRAIN_SHADER, listOf(0.03f, 0.06f, 0.10f).map {
            listOf("uIntensity" to it)
        }),
        Filter("Unsharp", MEDIA3_UNSHARP_SHADER, listOf(0.4f, 0.8f, 1.2f).map {
            listOf("uAmount" to it)
        }),
        Filter("CAS", MEDIA3_CAS_SHADER, listOf(listOf("uSharpness" to 0.6f))),
        Filter("RCAS", MEDIA3_RCAS_SHADER, listOf(listOf("uSharpnessStops" to 0.2f))),
        Filter("Denoise", MEDIA3_DENOISE_SHADER, listOf("light", "medium", "strong").map {
            val (spatial, range) = media3DenoiseSigmas(it)
            listOf("uSpatial" to 1f / (2f * spatial * spatial), "uRange" to 1f / (2f * range * range))
        }),
    )
    for ((label, body, levels) in filters) {
        var comparisons = 0
        var fallback = false
        for (level in levels) {
            val (reference, referenceSpecialized) = media3CreateFragmentEffectProgram(body, 1f, forceReference = true) {
                Media3SinglePassProgram.create(vertex, it)
            }
            try {
                check(!referenceSpecialized)
                val (candidate, specialized) = media3CreateFragmentEffectProgram(body, 1f) {
                    Media3SinglePassProgram.create(vertex, it)
                }
                try {
                    fallback = fallback || !specialized
                    for ((width, height) in listOf(16 to 12, 19 to 13, 1 to 17, 16 to 12)) {
                        val input = GlUtil.createTexture(width, height, false)
                        try {
                            for (frame in 0..2) {
                                val pixels = ByteBuffer.allocateDirect(width * height * 4)
                                for (y in 0 until height) for (x in 0 until width) {
                                    val rgb = when (frame) {
                                        0 -> intArrayOf(91, 91, 91)
                                        1 -> intArrayOf((x * 17 + y * 31) and 255, (x * 43 + y * 11) and 255,
                                            (x * 7 + y * 53) and 255)
                                        else -> intArrayOf((x / 8 % 2) * 255, (y / 8 % 2) * 255, ((x + y) / 8 % 2) * 255)
                                    }
                                    rgb.forEach { pixels.put(it.toByte()) }
                                    pixels.put(255.toByte())
                                }
                                pixels.position(0)
                                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, input)
                                GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, width, height,
                                    GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixels)
                                GlUtil.checkGlError()
                                fun render(program: Media3SinglePassProgram): ByteArray {
                                    GlUtil.focusFramebufferUsingCurrentContext(0, width, height)
                                    GLES20.glClearColor(0f, 0f, 0f, 0f)
                                    GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
                                    program.configure(width, height, 1f)
                                    program.draw(input, listOf(0f, 499.123f, 999.5f)[frame]) {
                                        level.forEach { (name, value) -> program.setFloat(name, value) }
                                    }
                                    val output = ByteBuffer.allocateDirect(width * height * 4)
                                    GLES20.glReadPixels(0, 0, width, height, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, output)
                                    GlUtil.checkGlError()
                                    val bytes = ByteArray(output.capacity()).also { output.position(0); output.get(it) }
                                    check((3 until bytes.size step 4).all { bytes[it] == 255.toByte() })
                                    return bytes
                                }
                                check(render(reference).contentEquals(render(candidate))) {
                                    "GLES$version $label neutral gamma differs at ${width}x$height frame $frame"
                                }
                                comparisons++
                            }
                        } finally {
                            GlUtil.deleteTexture(input)
                        }
                    }
                } finally {
                    candidate.release()
                }
            } finally {
                reference.release()
            }
        }
        check(comparisons == levels.size * 12)
        if (fallback) log("SKIP GLES$version $label neutral gamma qualification: compile fallback")
        else log("PASS GLES$version $label neutral gamma: $comparisons exact full-frame comparisons")
    }
}
