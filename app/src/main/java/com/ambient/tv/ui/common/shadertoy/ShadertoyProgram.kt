package com.ambient.tv.ui.common.shadertoy

import android.graphics.Bitmap
import android.opengl.GLES30
import android.opengl.GLUtils
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Calendar

/**
 * GL-thread renderer of one Shadertoy program: the Common code, Buffer A–D (ping-pong
 * framebuffers, half-float where the GPU can render to it) and the image pass, with Shadertoy's
 * uniforms. Everything here must run on the GL thread of the context that created it.
 */
internal class ShadertoyProgram private constructor(
    private val spec: ShadertoyProgramSpec,
    private val passes: List<CompiledPass>,
    private val images: Map<ShadertoyInput.Image, Int>,
    private val samplers: MutableMap<ShadertoySampler, Int>,
) {
    private class CompiledPass(val pass: ShadertoyPass, val program: Int, val uniforms: Uniforms) {
        val samplerIds = IntArray(4)
        val sizes = FloatArray(12)
        val textures = IntArray(4)
    }

    private class Uniforms(program: Int) {
        val resolution = GLES30.glGetUniformLocation(program, "iResolution")
        val time = GLES30.glGetUniformLocation(program, "iTime")
        val timeDelta = GLES30.glGetUniformLocation(program, "iTimeDelta")
        val frameRate = GLES30.glGetUniformLocation(program, "iFrameRate")
        val frame = GLES30.glGetUniformLocation(program, "iFrame")
        val channelTime = GLES30.glGetUniformLocation(program, "iChannelTime")
        val channelResolution = GLES30.glGetUniformLocation(program, "iChannelResolution")
        val mouse = GLES30.glGetUniformLocation(program, "iMouse")
        val date = GLES30.glGetUniformLocation(program, "iDate")
        val sampleRate = GLES30.glGetUniformLocation(program, "iSampleRate")
        val channels = IntArray(4) { GLES30.glGetUniformLocation(program, "iChannel$it") }
    }

    private class Buffer(val textures: IntArray, val framebuffer: Int) {
        var front = 0
    }

    private val buffers = arrayOfNulls<Buffer>(4)
    private var width = 0
    private var height = 0
    private var frame = 0
    private val channelTimes = FloatArray(4)
    private val mipmapped = BooleanArray(4) { index ->
        passes.any { pass -> pass.pass.inputs.any {
            it is ShadertoyInput.Buffer && it.index == index && it.sampler.filter == ShadertoySampler.Filter.MIPMAP
        } }
    }
    private val imageSizes = mutableMapOf<Int, Pair<Int, Int>>()
    // One calendar for iDate, never one per frame.
    private val date = Calendar.getInstance()
    private val colorAttachment = intArrayOf(GLES30.GL_COLOR_ATTACHMENT0)

    val usesAudio: Boolean get() = spec.usesAudio

    /** Reallocates the buffers for a new surface size; Shadertoy starts the buffers over then too. */
    fun resize(newWidth: Int, newHeight: Int, halfFloat: Boolean): Boolean {
        if (newWidth == width && newHeight == height) return true
        releaseBuffers()
        width = newWidth
        height = newHeight
        frame = 0
        if (width <= 0 || height <= 0) return true
        // Some drivers advertise half-float but cannot complete the framebuffer at this size.
        // Rebuild the entire set in RGBA8 before reporting a failure.
        if (halfFloat && allocateBuffers(true)) return true
        return allocateBuffers(false)
    }

    private fun allocateBuffers(halfFloat: Boolean): Boolean {
        for (compiled in passes) {
            val index = compiled.pass.buffer
            if (index >= 0) {
                buffers[index] = createBuffer(width, height, halfFloat, mipmapped[index])
                if (buffers[index] == null) {
                    releaseBuffers()
                    return false
                }
            }
        }
        return true
    }

    /** Resolve immutable input metadata once, outside the draw loop. */
    private fun prepareInputs() {
        for (compiled in passes) {
            compiled.pass.inputs.forEachIndexed { channel, input ->
                compiled.samplerIds[channel] = sampler(when (input) {
                    is ShadertoyInput.Image -> input.sampler
                    is ShadertoyInput.Buffer -> input.sampler
                    ShadertoyInput.Keyboard -> ShadertoySampler(ShadertoySampler.Filter.NEAREST)
                    else -> ShadertoySampler()
                })
                val size = when (input) {
                    is ShadertoyInput.Image -> {
                        val id = images.getValue(input)
                        compiled.textures[channel] = id
                        imageSizes.getValue(id)
                    }
                    ShadertoyInput.Audio -> ShadertoyAudioTexture.BANDS to 2
                    ShadertoyInput.Keyboard -> 256 to 3
                    else -> 0 to 0
                }
                compiled.sizes[channel * 3] = size.first.toFloat()
                compiled.sizes[channel * 3 + 1] = size.second.toFloat()
                compiled.sizes[channel * 3 + 2] = 1f
            }
        }
    }

    /** Draws one frame: the buffers in order, then the picture into the current framebuffer. */
    fun draw(time: Float, delta: Float, fps: Float, audio: Int, keyboard: Int) {
        if (width <= 0 || height <= 0) return
        date.timeInMillis = System.currentTimeMillis()
        val seconds = date.get(Calendar.HOUR_OF_DAY) * 3600f + date.get(Calendar.MINUTE) * 60f +
            date.get(Calendar.SECOND) + date.get(Calendar.MILLISECOND) / 1000f
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        for (compiled in passes) {
            val pass = compiled.pass
            val target = if (pass.buffer >= 0) buffers[pass.buffer] else null
            if (target != null) {
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, target.framebuffer)
                GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
                    GLES30.GL_TEXTURE_2D, target.textures[1 - target.front], 0)
                // The pass covers every pixel: tile-based GPUs need not load the old contents.
                GLES30.glInvalidateFramebuffer(GLES30.GL_FRAMEBUFFER, 1, colorAttachment, 0)
            } else {
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            }
            GLES30.glViewport(0, 0, width, height)
            GLES30.glUseProgram(compiled.program)
            val u = compiled.uniforms
            for (channel in 0 until 4) {
                GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + channel)
                val texture = when (val input = pass.inputs[channel]) {
                    is ShadertoyInput.Buffer -> {
                        val buffer = checkNotNull(buffers[input.index])
                        compiled.sizes[channel * 3] = width.toFloat()
                        compiled.sizes[channel * 3 + 1] = height.toFloat()
                        buffer.textures[buffer.front]
                    }
                    ShadertoyInput.Audio -> audio
                    ShadertoyInput.Keyboard -> keyboard
                    else -> compiled.textures[channel]
                }
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
                GLES30.glBindSampler(channel, compiled.samplerIds[channel])
                if (u.channels[channel] >= 0) GLES30.glUniform1i(u.channels[channel], channel)
                channelTimes[channel] = time
            }
            if (u.resolution >= 0) GLES30.glUniform3f(u.resolution, width.toFloat(), height.toFloat(), 1f)
            if (u.time >= 0) GLES30.glUniform1f(u.time, time)
            if (u.timeDelta >= 0) GLES30.glUniform1f(u.timeDelta, delta)
            if (u.frameRate >= 0) GLES30.glUniform1f(u.frameRate, fps)
            if (u.frame >= 0) GLES30.glUniform1i(u.frame, frame)
            if (u.channelTime >= 0) GLES30.glUniform1fv(u.channelTime, 4, channelTimes, 0)
            if (u.channelResolution >= 0) GLES30.glUniform3fv(u.channelResolution, 4, compiled.sizes, 0)
            if (u.mouse >= 0) GLES30.glUniform4f(u.mouse, 0f, 0f, 0f, 0f)
            if (u.date >= 0) GLES30.glUniform4f(u.date, date.get(Calendar.YEAR).toFloat(),
                date.get(Calendar.MONTH).toFloat(), date.get(Calendar.DAY_OF_MONTH).toFloat(), seconds)
            if (u.sampleRate >= 0) GLES30.glUniform1f(u.sampleRate, SAMPLE_RATE)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
            if (target != null) {
                target.front = 1 - target.front
                if (mipmapped[pass.buffer]) {
                    GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, target.textures[target.front])
                    GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
                }
            }
        }
        for (channel in 0 until 4) GLES30.glBindSampler(channel, 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        frame++
    }

    fun release() {
        releaseBuffers()
        passes.forEach { GLES30.glDeleteProgram(it.program) }
        if (images.isNotEmpty()) GLES30.glDeleteTextures(images.size, images.values.toIntArray(), 0)
        if (samplers.isNotEmpty()) GLES30.glDeleteSamplers(samplers.size, samplers.values.toIntArray(), 0)
    }

    private fun sampler(value: ShadertoySampler): Int = samplers.getOrPut(value) {
        val id = IntArray(1).also { GLES30.glGenSamplers(1, it, 0) }[0]
        val (min, mag) = when (value.filter) {
            ShadertoySampler.Filter.NEAREST -> GLES30.GL_NEAREST to GLES30.GL_NEAREST
            ShadertoySampler.Filter.LINEAR -> GLES30.GL_LINEAR to GLES30.GL_LINEAR
            ShadertoySampler.Filter.MIPMAP -> GLES30.GL_LINEAR_MIPMAP_LINEAR to GLES30.GL_LINEAR
        }
        val wrap = if (value.repeat) GLES30.GL_REPEAT else GLES30.GL_CLAMP_TO_EDGE
        GLES30.glSamplerParameteri(id, GLES30.GL_TEXTURE_MIN_FILTER, min)
        GLES30.glSamplerParameteri(id, GLES30.GL_TEXTURE_MAG_FILTER, mag)
        GLES30.glSamplerParameteri(id, GLES30.GL_TEXTURE_WRAP_S, wrap)
        GLES30.glSamplerParameteri(id, GLES30.GL_TEXTURE_WRAP_T, wrap)
        id
    }

    private fun createBuffer(w: Int, h: Int, halfFloat: Boolean, mipmap: Boolean): Buffer? {
        val textures = IntArray(2).also { GLES30.glGenTextures(2, it, 0) }
        textures.forEach { texture ->
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
            if (halfFloat) {
                GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA16F, w, h, 0, GLES30.GL_RGBA, GLES30.GL_HALF_FLOAT, null)
            } else {
                GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, w, h, 0, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null)
            }
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        }
        val framebuffer = IntArray(1).also { GLES30.glGenFramebuffers(1, it, 0) }[0]
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, framebuffer)
        // Shadertoy's buffers start black and transparent.
        textures.forEach { texture ->
            GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, texture, 0)
            if (texture == 0 || framebuffer == 0 ||
                GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) != GLES30.GL_FRAMEBUFFER_COMPLETE
            ) {
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
                GLES30.glDeleteFramebuffers(1, intArrayOf(framebuffer), 0)
                GLES30.glDeleteTextures(2, textures, 0)
                return null
            }
            GLES30.glClearColor(0f, 0f, 0f, 0f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
            if (mipmap) {
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
                GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
            }
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        return Buffer(textures, framebuffer)
    }

    private fun releaseBuffers() {
        buffers.forEachIndexed { index, buffer ->
            if (buffer != null) {
                GLES30.glDeleteFramebuffers(1, intArrayOf(buffer.framebuffer), 0)
                GLES30.glDeleteTextures(2, buffer.textures, 0)
                buffers[index] = null
            }
        }
    }

    companion object {
        private const val SAMPLE_RATE = 48_000f

        /** Shadertoy's uniforms in GLSL ES 3.00; also compiled in CI by scripts/check_shadertoy_presets.py. */
        const val IMAGE_HEADER = """#version 300 es
precision highp float;
precision highp int;
precision highp sampler2D;
uniform vec3 iResolution;
uniform float iTime;
uniform float iTimeDelta;
uniform float iFrameRate;
uniform int iFrame;
uniform float iChannelTime[4];
uniform vec3 iChannelResolution[4];
uniform vec4 iMouse;
uniform vec4 iDate;
uniform float iSampleRate;
uniform sampler2D iChannel0;
uniform sampler2D iChannel1;
uniform sampler2D iChannel2;
uniform sampler2D iChannel3;
out vec4 ambientFragColor;
#define iGlobalTime iTime
#define texture2D texture
#define texture2DLod textureLod
#define HW_PERFORMANCE 0
"""

        /** The visible picture is opaque; shaders often leave alpha undefined. */
        const val IMAGE_FOOTER = """
void main(void) {
    vec4 color = vec4(0.0, 0.0, 0.0, 1.0);
    mainImage(color, gl_FragCoord.xy);
    ambientFragColor = vec4(color.rgb, 1.0);
}
"""

        /** Buffers keep all four channels; many store state in alpha. */
        const val BUFFER_FOOTER = """
void main(void) {
    vec4 color = vec4(0.0);
    mainImage(color, gl_FragCoord.xy);
    ambientFragColor = color;
}
"""

        private const val VERTEX = """#version 300 es
void main(void) {
#ifdef AMBIENT_VERTEX
    ambientPrepare();
#endif
    vec2 position = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));
    gl_Position = vec4(position * 2.0 - 1.0, 0.0, 1.0);
}
"""

        /** Whether this context can render to half-float buffers. */
        fun halfFloatBuffers(): Boolean {
            val extensions = GLES30.glGetString(GLES30.GL_EXTENSIONS).orEmpty()
            return "GL_EXT_color_buffer_half_float" in extensions || "GL_EXT_color_buffer_float" in extensions
        }

        /** Shared 512×2 audio and 256×3 keyboard textures, created per context. */
        fun createDataTexture(width: Int, height: Int): Int {
            val id = IntArray(1).also { GLES30.glGenTextures(1, it, 0) }[0]
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, id)
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
            val zeros = ByteBuffer.allocateDirect(width * height).order(ByteOrder.nativeOrder())
            GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D, 0, GLES30.GL_R8, width, height, 0, GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, zeros)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
            return id
        }

        /** Uploads Shadertoy's audio rows: [data] holds 512 spectrum, then 512 waveform bytes. */
        fun uploadAudio(texture: Int, data: ByteBuffer) {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
            data.position(0)
            GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, ShadertoyAudioTexture.BANDS, 2,
                GLES30.GL_RED, GLES30.GL_UNSIGNED_BYTE, data)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
        }

        /**
         * Compiles every pass. [loadImage] decodes one image input (missing images fail the load).
         * Throws [ShadertoyCompileException] with the driver's log when a pass does not compile.
         */
        fun create(spec: ShadertoyProgramSpec, loadImage: (ShadertoyInput.Image) -> Bitmap?): ShadertoyProgram {
            val programs = mutableListOf<CompiledPass>()
            val images = mutableMapOf<ShadertoyInput.Image, Int>()
            val sizes = mutableMapOf<Int, Pair<Int, Int>>()
            try {
                for (pass in spec.passes) {
                    val footer = if (pass.buffer == ShadertoyPass.IMAGE) IMAGE_FOOTER else BUFFER_FOOTER
                    val body = spec.common + "\n" + pass.code + "\n" + footer
                    // A few presets scan the same audio bins for every pixel. Evaluate these
                    // once per triangle vertex, then broadcast flat values without an extra pass.
                    val program = if (spec.prepareAudio) {
                        val vertex = IMAGE_HEADER.substringBefore("out vec4 ambientFragColor;") +
                            "#define AMBIENT_VERTEX 1\n" + pass.code + "\n" + VERTEX.substringAfter('\n')
                        try {
                            link(IMAGE_HEADER + "#define AMBIENT_PREPARED 1\n" + body, vertex)
                        } catch (_: ShadertoyCompileException) {
                            link(IMAGE_HEADER + body)
                        }
                    } else link(IMAGE_HEADER + body)
                    programs += CompiledPass(pass, program, Uniforms(program))
                }
                spec.passes.flatMap { it.inputs }.filterIsInstance<ShadertoyInput.Image>().distinct().forEach { input ->
                    // Inputs sharing an image file but not its flip get their own texture.
                    val bitmap = loadImage(input) ?: throw ShadertoyCompileException("Missing input texture")
                    try {
                        val texture = IntArray(1).also { GLES30.glGenTextures(1, it, 0) }[0]
                        images[input] = texture
                        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
                        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bitmap, 0)
                        GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
                        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
                        sizes[texture] = bitmap.width to bitmap.height
                    } finally {
                        bitmap.recycle()
                    }
                }
            } catch (error: Throwable) {
                programs.forEach { GLES30.glDeleteProgram(it.program) }
                if (images.isNotEmpty()) GLES30.glDeleteTextures(images.size, images.values.toIntArray(), 0)
                throw error
            }
            return ShadertoyProgram(spec, programs, images, mutableMapOf()).also {
                it.imageSizes += sizes
                it.prepareInputs()
            }
        }

        private fun link(fragmentSource: String, vertexSource: String = VERTEX): Int {
            val vertex = compile(GLES30.GL_VERTEX_SHADER, vertexSource)
            val fragment = try {
                compile(GLES30.GL_FRAGMENT_SHADER, fragmentSource)
            } catch (error: Throwable) {
                GLES30.glDeleteShader(vertex)
                throw error
            }
            val program = GLES30.glCreateProgram()
            GLES30.glAttachShader(program, vertex)
            GLES30.glAttachShader(program, fragment)
            GLES30.glLinkProgram(program)
            GLES30.glDeleteShader(vertex)
            GLES30.glDeleteShader(fragment)
            val status = IntArray(1)
            GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, status, 0)
            if (status[0] == 0) {
                val log = GLES30.glGetProgramInfoLog(program)
                GLES30.glDeleteProgram(program)
                throw ShadertoyCompileException(log)
            }
            return program
        }

        private fun compile(type: Int, source: String): Int {
            val shader = GLES30.glCreateShader(type)
            GLES30.glShaderSource(shader, source)
            GLES30.glCompileShader(shader)
            val status = IntArray(1)
            GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, status, 0)
            if (status[0] == 0) {
                val log = GLES30.glGetShaderInfoLog(shader)
                GLES30.glDeleteShader(shader)
                throw ShadertoyCompileException(log)
            }
            return shader
        }
    }
}

class ShadertoyCompileException(log: String?) : IllegalStateException(log?.lineSequence()?.firstOrNull { it.isNotBlank() }?.take(240) ?: "compile error")
