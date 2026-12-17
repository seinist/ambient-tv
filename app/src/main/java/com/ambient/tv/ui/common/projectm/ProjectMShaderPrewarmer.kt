package com.ambient.tv.ui.common.projectm

import android.content.Context
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import com.ambient.tv.util.runBestEffort
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** Process-wide persistent store for projectM's linked GL programs (driver-keyed, size-bounded). */
internal object ProjectMShaderCache {
    private val configured = AtomicBoolean(false)

    fun ensure(context: Context) {
        if (!ProjectMAvailability.isAvailable || !configured.compareAndSet(false, true)) return
        val directory = File(context.applicationContext.cacheDir, "projectm-programs")
        if (!directory.isDirectory && !directory.mkdirs()) {
            configured.set(false)
            return
        }
        runCatching { ProjectMNativeBridge.nativeSetProgramCacheDir(directory.absolutePath) }
            .onFailure { configured.set(false) }
    }
}

/**
 * Compiles the NEXT preset's shaders before the rotation switches to it, so the switch on the
 * visible GL thread finds a linked program binary in the cache instead of compiling for
 * hundreds of milliseconds (the visible stutter on preset changes).
 *
 * A separate, tiny projectM instance on its own offscreen GLES3 context loads the preset and
 * renders one 64×36 frame; projectM's program cache keeps the binaries. Nothing is shared with
 * the visible context. Runs on a background-priority thread; failures only disable prewarming.
 *
 * One instance per visualizer; they all share [Worker]: one thread and one EGL context for the
 * process, never destroyed. Tearing the context down and ending its thread when a visualizer
 * closed raced the visible GLSurfaceView's own teardown in the Mali driver (TA1, Android 14:
 * SIGABRT "pthread_mutex_lock called on a destroyed mutex" on projectM-prewarm). Closing the
 * last visualizer now only frees the projectM instance inside the still-current context.
 */
internal class ProjectMShaderPrewarmer {
    private val released = AtomicBoolean(false)
    // Cancels only this visualizer's pending prewarm on the shared thread.
    private val token = Any()

    init {
        Worker.handler.post { Worker.owners++ }
    }

    fun setTexturePath(path: String?) {
        if (released.get()) return
        Worker.handler.post { Worker.setTexturePath(path) }
    }

    /** Latest request wins; an already prewarmed preset is skipped. */
    fun prewarm(path: String, data: String) {
        if (released.get()) return
        Worker.handler.removeCallbacksAndMessages(token)
        Worker.handler.postAtTime({
            if (!released.get()) Worker.prewarm(path, data)
        }, token, android.os.SystemClock.uptimeMillis())
    }

    fun release() {
        if (!released.compareAndSet(false, true)) return
        Worker.handler.removeCallbacksAndMessages(token)
        Worker.handler.post {
            Worker.owners--
            if (Worker.owners <= 0) Worker.freeEngine()
        }
    }

    /** All state below is touched only on [handler]'s thread. */
    private object Worker {
        val handler: Handler by lazy {
            Handler(HandlerThread("projectM-prewarm", Process.THREAD_PRIORITY_BACKGROUND).apply { start() }.looper)
        }
        var owners = 0
        private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
        private var context: EGLContext = EGL14.EGL_NO_CONTEXT
        private var surface: EGLSurface = EGL14.EGL_NO_SURFACE
        private var handle = 0L
        private var disabled = false
        private var texturePath: String? = null
        private var lastPrewarmed: String? = null

        fun setTexturePath(path: String?) {
            texturePath = path
            if (handle != 0L && path != null && makeCurrent()) ProjectMNativeBridge.nativeSetTexturePath(handle, path)
        }

        fun prewarm(path: String, data: String) {
            if (disabled || owners <= 0 || path == lastPrewarmed) return
            runCatching {
                if (!ensureEngine()) return
                ProjectMNativeBridge.nativeLoadPreset(handle, data, false)
                // Loading applies on the next frame; that frame's preset init compiles the shaders.
                ProjectMNativeBridge.nativeRender(handle)
                ProjectMNativeBridge.nativeRender(handle)
                lastPrewarmed = path
            }.onFailure {
                timber.log.Timber.w(it, "projectM shader prewarm disabled")
                disabled = true
                freeEngine()
            }
        }

        /** The projectM instance (its textures and programs); the EGL context stays for the next visualizer. */
        fun freeEngine() {
            val current = handle
            handle = 0L
            lastPrewarmed = null
            if (current != 0L) runBestEffort { if (makeCurrent()) ProjectMNativeBridge.nativeDestroy(current) }
        }

        private fun makeCurrent(): Boolean =
            context != EGL14.EGL_NO_CONTEXT && EGL14.eglMakeCurrent(display, surface, surface, context)

        private fun ensureEngine(): Boolean {
            if (handle != 0L) return makeCurrent()
            if (!ProjectMAvailability.isAvailable || !ensureContext()) return false
            handle = ProjectMNativeBridge.nativeCreate()
            check(handle != 0L)
            ProjectMNativeBridge.nativeResize(handle, WIDTH, HEIGHT, 8, 8)
            texturePath?.let { ProjectMNativeBridge.nativeSetTexturePath(handle, it) }
            return true
        }

        private fun ensureContext(): Boolean {
            if (context != EGL14.EGL_NO_CONTEXT) return makeCurrent()
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            check(display != EGL14.EGL_NO_DISPLAY && EGL14.eglInitialize(display, IntArray(2), 0, IntArray(2), 0))
            val configs = arrayOfNulls<EGLConfig>(1)
            val count = IntArray(1)
            check(EGL14.eglChooseConfig(display, intArrayOf(
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_RENDERABLE_TYPE, 0x40, // EGL_OPENGL_ES3_BIT_KHR
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_NONE,
            ), 0, configs, 0, 1, count, 0) && count[0] > 0)
            val created = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
            check(created != EGL14.EGL_NO_CONTEXT)
            val pbuffer = EGL14.eglCreatePbufferSurface(display, configs[0],
                intArrayOf(EGL14.EGL_WIDTH, WIDTH, EGL14.EGL_HEIGHT, HEIGHT, EGL14.EGL_NONE), 0)
            if (pbuffer == EGL14.EGL_NO_SURFACE) {
                EGL14.eglDestroyContext(display, created)
                error("No prewarm pbuffer")
            }
            // Kept for the process: a failure after this point disables prewarming, never tears down.
            context = created
            surface = pbuffer
            check(makeCurrent())
            return true
        }

        const val WIDTH = 64
        const val HEIGHT = 36
    }
}
