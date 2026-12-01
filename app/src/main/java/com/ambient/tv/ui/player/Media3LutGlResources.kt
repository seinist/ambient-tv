@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ambient.tv.ui.player

import android.opengl.GLES20
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlUtil
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Upload descriptor for one RGBA8 LUT plane. */
internal class Media3LutUpload(
    val bytes: ByteArray, val width: Int, val height: Int, val filter: Int = GLES20.GL_NEAREST,
) {
    init {
        val pixels = width.toLong() * height
        require(width > 0 && height > 0 && pixels <= Int.MAX_VALUE / 4 && pixels * 4 == bytes.size.toLong())
    }
}

/** Programs and textures belong to one current GL context, never the CPU LUT cache. */
internal class Media3LutGlResources(
    private val owner: Media3ShaderResources,
    val programs: List<Int>,
    val textures: IntArray,
) {
    fun release() = owner.release()
}

internal fun media3LutGlResources(fragments: List<String>, uploads: List<Media3LutUpload>): Media3LutGlResources {
    val owner = Media3ShaderResources()
    return owner.build {
        // glTexImage2D consumes client memory synchronously. Reuse a single direct staging
        // buffer within this construction, never across GL contexts or concurrent uploads.
        val staging = ByteBuffer.allocateDirect(uploads.maxOfOrNull { it.bytes.size } ?: 0).order(ByteOrder.nativeOrder())
        val programs = fragments.map { fragment ->
            try {
                val program = acquire({ media3CompileOwnedFullscreenProgram(RAVU_VERTEX, media3FragmentSamplerPrecision(fragment)) },
                    ::media3DeleteOwnedFullscreenProgram)
                // Preserve the current-program contract of the former GlProgram constructor.
                GLES20.glUseProgram(program)
                GlUtil.checkGlError()
                program
            } catch (failure: GlUtil.GlException) {
                throw VideoFrameProcessingException(failure)
            }
        }
        val textures = IntArray(uploads.size) { i ->
            acquire<Int>({ media3LutTexture(uploads[i], staging) }, { GlUtil.deleteTexture(it) })
        }
        Media3LutGlResources(owner, programs, textures)
    }
}

/** RGBA8, with the original nearest/linear filtering and 16-bit two-byte decode. */
private fun media3LutTexture(upload: Media3LutUpload, staging: ByteBuffer): Int {
    staging.clear()
    staging.put(upload.bytes)
    staging.flip()
    val name = IntArray(1)
    try {
        GLES20.glGenTextures(1, name, 0)
        GlUtil.checkGlError()
        val id = name[0]
        if (id == 0) throw VideoFrameProcessingException("LUT texture allocation returned zero")
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, upload.filter)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, upload.filter)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, upload.width, upload.height, 0,
            GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, staging)
        GlUtil.checkGlError()
        return id
    } catch (failure: Throwable) {
        if (name[0] != 0) media3ShaderRollback(failure) { GlUtil.deleteTexture(name[0]) }
        if (failure is GlUtil.GlException) throw VideoFrameProcessingException(failure)
        throw failure
    }
}
