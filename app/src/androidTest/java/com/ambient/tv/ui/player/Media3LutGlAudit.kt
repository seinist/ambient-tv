@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ambient.tv.ui.player

import android.content.Context
import android.opengl.EGL14
import android.opengl.GLES20
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlUtil
import java.nio.ByteBuffer

/** Actual-driver qualification of the production batched LUT uploader and ownership. */
internal fun auditMedia3LutResources(androidContext: Context, log: (String) -> Unit) {
    val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    check(display != EGL14.EGL_NO_DISPLAY)
    check(EGL14.eglInitialize(display, IntArray(2), 0, IntArray(2), 0))
    var context = EGL14.EGL_NO_CONTEXT
    var surface = EGL14.EGL_NO_SURFACE
    try {
        val configurations = arrayOfNulls<android.opengl.EGLConfig>(1)
        val count = IntArray(1)
        check(EGL14.eglChooseConfig(display, intArrayOf(
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_NONE), 0, configurations, 0, 1, count, 0) && count[0] > 0)
        val configuration = checkNotNull(configurations[0])
        context = EGL14.eglCreateContext(display, configuration, EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
        if (context == EGL14.EGL_NO_CONTEXT) {
            EGL14.eglGetError()
            context = EGL14.eglCreateContext(display, configuration, EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        }
        check(context != EGL14.EGL_NO_CONTEXT)
        surface = EGL14.eglCreatePbufferSurface(display, configuration,
            intArrayOf(EGL14.EGL_WIDTH, 16, EGL14.EGL_HEIGHT, 16, EGL14.EGL_NONE), 0)
        check(surface != EGL14.EGL_NO_SURFACE)
        check(EGL14.eglMakeCurrent(display, surface, surface, context))
        val fragment = """#version 100
precision mediump float;
varying vec2 vTexSamplingCoord;
void main() { gl_FragColor = vec4(vTexSamplingCoord, 0.0, 1.0); }
"""
        val dimensions = listOf(3 to 2, 1 to 1, 5 to 3, 2 to 4)
        repeat(8) { round ->
            // Nonmonotonic sizes detect stale staging-buffer position/limit, and
            // different byte patterns detect reuse before the driver consumed the data.
            val uploads = dimensions.mapIndexed { i, (w, h) ->
                Media3LutUpload(ByteArray(w * h * 4) { (it * 31 + i * 19 + round * 7).toByte() },
                    w, h, if (i % 2 == 0) GLES20.GL_NEAREST else GLES20.GL_LINEAR)
            }
            val resources = media3LutGlResources(listOf(fragment), uploads)
            val ids = resources.textures.copyOf()
            try {
                resources.programs.single().use()
                GLES20.glUseProgram(0)
                for (i in ids.indices) {
                    val upload = uploads[i]
                    val id = ids[i]
                    check(GLES20.glIsTexture(id))
                    GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, id)
                    val value = IntArray(1)
                    for (parameter in listOf(GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_TEXTURE_MAG_FILTER)) {
                        GLES20.glGetTexParameteriv(GLES20.GL_TEXTURE_2D, parameter, value, 0)
                        check(value[0] == upload.filter)
                    }
                    val fbo = GlUtil.createFboForTexture(id)
                    try {
                        GlUtil.focusFramebufferUsingCurrentContext(fbo, upload.width, upload.height)
                        val actual = ByteBuffer.allocateDirect(upload.bytes.size)
                        GLES20.glReadPixels(0, 0, upload.width, upload.height,
                            GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, actual)
                        GlUtil.checkGlError()
                        check(upload.bytes.indices.all { actual.get(it) == upload.bytes[it] }) {
                            "LUT readback differs at round $round plane $i"
                        }
                    } finally {
                        GlUtil.deleteFbo(fbo)
                    }
                }
            } finally {
                resources.release()
            }
            resources.release() // owned names must not be deleted twice
            check(ids.none { GLES20.glIsTexture(it) })
            // Invalid filter injects a real GL error after an earlier successful upload.
            val invalid = Media3LutUpload(ByteArray(4), 1, 1, -1)
            val failure = runCatching {
                val unexpected = media3LutGlResources(listOf(fragment), listOf(uploads.first(), invalid))
                unexpected.release()
            }.exceptionOrNull()
            check(failure is VideoFrameProcessingException) { "Invalid LUT filter was not rejected" }
            GlUtil.checkGlError()
            // The next loop must allocate successfully in the same context.
        }
        // Confirm recovery after the final injected failure as well.
        val recovered = media3LutGlResources(listOf(fragment), listOf(Media3LutUpload(ByteArray(4), 1, 1)))
        recovered.release()
        GlUtil.checkGlError()
        log("PASS LUT GL resources: 32 exact plane readbacks, filters, release, 8 failure/recovery cycles")
        auditMedia3KernelAntiRingParity(log)
        auditMedia3MultipassScalerTargets(androidContext, log)
    } finally {
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
        if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
        EGL14.eglTerminate(display)
        EGL14.eglReleaseThread()
    }
}
