package com.ambient.tv.ui.player

import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES20
import java.io.Closeable

/** Owns one isolated instrumentation context. Select a config for each requested API. */
internal class Media3AuditEglSession private constructor(
    private val display: EGLDisplay,
    private val context: EGLContext,
    private val surface: EGLSurface,
) : Closeable {
    private var closed = false

    override fun close() {
        if (closed) return
        closed = true
        release(display, context, surface)
    }

    companion object {
        private fun release(display: EGLDisplay, context: EGLContext, surface: EGLSurface) {
            media3ReleaseShaderResources(
                { check(EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)) },
                { if (surface != EGL14.EGL_NO_SURFACE) check(EGL14.eglDestroySurface(display, surface)) },
                { if (context != EGL14.EGL_NO_CONTEXT) check(EGL14.eglDestroyContext(display, context)) },
                { check(EGL14.eglTerminate(display)) },
                { check(EGL14.eglReleaseThread()) },
            )
        }

        fun create(width: Int, height: Int, log: (String) -> Unit): Media3AuditEglSession {
            val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            check(display != EGL14.EGL_NO_DISPLAY)
            var initialized = false
            var context = EGL14.EGL_NO_CONTEXT
            var surface = EGL14.EGL_NO_SURFACE
            try {
                check(EGL14.eglInitialize(display, IntArray(2), 0, IntArray(2), 0))
                initialized = true
                for (major in listOf(3, 2)) {
                    val configurations = arrayOfNulls<EGLConfig>(1)
                    val count = IntArray(1)
                    // EGL_OPENGL_ES3_BIT_KHR is not implied by EGL_OPENGL_ES2_BIT.
                    val renderable = if (major == 3) 0x0040 else EGL14.EGL_OPENGL_ES2_BIT
                    val chosen = EGL14.eglChooseConfig(display, intArrayOf(
                        EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                        EGL14.EGL_RENDERABLE_TYPE, renderable,
                        EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8,
                        EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                        EGL14.EGL_NONE), 0, configurations, 0, 1, count, 0)
                    if (!chosen) {
                        val error = EGL14.eglGetError()
                        check(major == 3 && error == EGL14.EGL_BAD_ATTRIBUTE) { "EGL config selection failed: $error" }
                        continue
                    }
                    if (count[0] == 0) continue
                    val config = checkNotNull(configurations[0])
                    context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT,
                        intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, major, EGL14.EGL_NONE), 0)
                    if (context == EGL14.EGL_NO_CONTEXT) {
                        val error = EGL14.eglGetError()
                        // Only unsupported API/configuration errors permit the ES2 fallback.
                        check(major == 3 && error in setOf(EGL14.EGL_BAD_MATCH, EGL14.EGL_BAD_CONFIG,
                            EGL14.EGL_BAD_ATTRIBUTE)) { "EGL context creation failed: $error" }
                        continue
                    }
                    surface = EGL14.eglCreatePbufferSurface(display, config,
                        intArrayOf(EGL14.EGL_WIDTH, width, EGL14.EGL_HEIGHT, height, EGL14.EGL_NONE), 0)
                    check(surface != EGL14.EGL_NO_SURFACE) { "EGL pbuffer creation failed" }
                    check(EGL14.eglMakeCurrent(display, surface, surface, context))
                    val version = checkNotNull(GLES20.glGetString(GLES20.GL_VERSION))
                    if (major == 3) {
                        check(version.startsWith("OpenGL ES 3")) { "GLES3 context returned $version" }
                    } else {
                        log("SKIP GLES3 audit context unavailable; running GLES2 fallback")
                    }
                    log("INFO audit EGL requested GLES$major; actual $version")
                    val session = Media3AuditEglSession(display, context, surface)
                    return session
                }
                error("No supported EGL pbuffer context")
            } catch (failure: Throwable) {
                media3ShaderRollback(failure) {
                    if (initialized) release(display, context, surface) else check(EGL14.eglReleaseThread())
                }
                throw failure
            }
        }
    }
}
