package com.ambient.tv.ui.common.projectm

import android.content.Context
import android.opengl.EGL14
import android.opengl.GLSurfaceView
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Surface
import android.view.SurfaceHolder
import androidx.annotation.RequiresApi
import com.ambient.tv.ui.display.SdrToHdrRequest
import com.ambient.tv.ui.display.SdrToHdrStatus
import com.ambient.tv.ui.display.SDR_REFERENCE_WHITE_DEFAULT
import com.ambient.tv.ui.player.SdrHdrSession
import com.ambient.tv.ui.player.SdrHdrSessionFactory
import com.ambient.tv.ui.player.SdrHdrSizeBudget
import com.ambient.tv.ui.player.SdrHdrSurfaceOutput
import com.ambient.tv.ui.player.backend.VulkanNativeProbe
import com.ambient.tv.ui.player.sdrHdrStaticMetadata
import com.ambient.tv.util.runBestEffort
import java.util.concurrent.atomic.AtomicBoolean
import javax.microedition.khronos.egl.EGL10
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.egl.EGLDisplay
import javax.microedition.khronos.egl.EGLSurface

/**
 * projectM keeps its ordinary SDR renderer/presets. For HDR, projectM itself renders into the
 * window surface as 10-bit BT.2020 PQ: its frame goes to a 10-bit FBO and one native pass converts
 * it (see ambientprojectm.cpp). There is no second GL context, no SurfaceTexture/BufferQueue hop
 * and no extra full-screen copy. The shared [SdrHdrSurfaceOutput] still owns negotiation,
 * budget, display-mode checks and the safe restore of the window afterwards.
 *
 * Entering or leaving HDR recreates this view's EGL context, because the 10-bit config can only be
 * chosen at context creation. The renderer rebuilds the projectM instance in onSurfaceCreated.
 */
internal class ProjectMHdrView(context: Context) : GLSurfaceView(context) {
    private var hostRunning = false
    private var released = false
    private var unsafe = false
    /** Full HD unless the user opted into 4K HDR for projectM; read on every HDR update. */
    @Volatile var hdrBudget: SdrHdrSizeBudget = SdrHdrSizeBudget.FULL_HD
    /** Optional wide-gamut look for the PQ output (0 = faithful BT.709 colours). */
    @Volatile var hdrVivid: Boolean = false
    /** Display refresh preference for this surface; applied only where switching is seamless. */
    var frameRateHint: Float = 60f
        set(value) {
            if (field == value) return
            field = value
            applyFrameRateHint()
        }

    /** Session waiting to be routed (set before the output disconnects the renderer). */
    @Volatile private var pendingDirect: DirectHdrSession? = null
    /** Active session; the window surface is created as BT.2020 PQ while this is set. */
    @Volatile private var direct: DirectHdrSession? = null
    /** Chosen at EGL context creation; 10-bit RGBA1010102 only for the PQ window. */
    @Volatile private var tenBit = false
    // GL thread state.
    private var appliedHandle = 0L
    private data class AppliedHdr(val session: Any?, val peak: Float, val white: Float, val vivid: Float)
    private var appliedHdr: AppliedHdr? = null
    private var metadataSurface: android.opengl.EGLSurface? = null
    @Volatile private var samplingHoldUntilNs = 0L

    private val output = SdrHdrSurfaceOutput(
        disconnect = { dropContextAndPause() },
        routeInput = { _ ->
            direct = pendingDirect
            pendingDirect = null
            tenBit = direct != null
            if (hostRunning && !released) resumeRenderer()
        },
        restore = {
            direct = null
            tenBit = false
            if (hostRunning && !released && !unsafe) resumeRenderer()
        },
        unsafeRestore = {
            unsafe = true
            direct = null
            tenBit = false
            // A stuck/failed HDR window must not leave its last HDR buffer visible after OFF.
            alpha = 0f
            pauseRenderer()
        },
        readDataSpace = { surface ->
            // projectM's output is app-owned SDR, unlike an unknown external video stream.
            // Legacy EGL may leave the tag unspecified (0); the preset output is still sRGB.
            VulkanNativeProbe.dataSpace(surface).let { if (it == 0) SRGB else it }
        },
        budget = { hdrBudget },
        factory = SdrHdrSessionFactory { request, _, _, fps, ready, presented, failed ->
            if (Build.VERSION.SDK_INT >= 34) DirectHdrSession(this, request, fps, ready, presented, failed)
            else error("HDR output requires Android 14")
        },
    )

    init {
        setEGLContextClientVersion(3)
        preserveEGLContextOnPause = true
        setEGLConfigChooser(ConfigChooser())
        setEGLWindowSurfaceFactory(object : EGLWindowSurfaceFactory {
            override fun createWindowSurface(egl: EGL10, display: EGLDisplay, config: EGLConfig, nativeWindow: Any): EGLSurface {
                val session = direct
                if (session != null) {
                    val bits = IntArray(1)
                    val tenBitConfig = egl.eglGetConfigAttrib(display, config, EGL10.EGL_RED_SIZE, bits) && bits[0] >= 10
                    if (tenBitConfig) {
                        val surface = egl.eglCreateWindowSurface(display, config, nativeWindow,
                            intArrayOf(EGL_GL_COLORSPACE_KHR, EGL_GL_COLORSPACE_BT2020_PQ_EXT, EGL10.EGL_NONE))
                        if (surface != EGL10.EGL_NO_SURFACE) {
                            val colorSpace = IntArray(1)
                            if (egl.eglQuerySurface(display, surface, EGL_GL_COLORSPACE_KHR, colorSpace) &&
                                colorSpace[0] == EGL_GL_COLORSPACE_BT2020_PQ_EXT) {
                                timber.log.Timber.i("HDR-AUDIT projectM direct 10-bit BT.2020 PQ window surface")
                                return surface
                            }
                            egl.eglDestroySurface(display, surface)
                        }
                    }
                    // Never leave GLSurfaceView without a surface: draw SDR and revoke HDR.
                    session.fail("projectM PQ window surface unavailable (tenBitConfig=$tenBitConfig)")
                }
                // Keep the original framebuffer transfer behaviour. Do not ask EGL for an sRGB
                // framebuffer (which would gamma-encode projectM's already-encoded RGB twice).
                return egl.eglCreateWindowSurface(display, config, nativeWindow, null)
            }
            override fun destroySurface(egl: EGL10, display: EGLDisplay, surface: EGLSurface) {
                egl.eglDestroySurface(display, surface)
            }
        })
        output.attach(this)
    }

    private fun pauseRenderer() = super.onPause()
    private fun resumeRenderer() = super.onResume()

    /** The next context must use a different EGL config, so do not preserve this one. */
    private fun dropContextAndPause() {
        preserveEGLContextOnPause = false
        try {
            pauseRenderer() // Blocks until the GL thread released surface and context.
        } finally {
            preserveEGLContextOnPause = true
        }
    }

    override fun onResume() {
        if (released || unsafe) return
        hostRunning = true
        if (!output.deferUntilStopped { if (hostRunning && !released && !unsafe) resumeRenderer() }) resumeRenderer()
    }

    override fun onPause() {
        hostRunning = false
        stopHdr()
        pauseRenderer()
    }

    private fun stopHdr(): SdrToHdrStatus = output.update(null, false, 0, 0, 0f)

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        stopHdr()
        super.surfaceDestroyed(holder)
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        super.surfaceCreated(holder)
        applyFrameRateHint()
        if (hostRunning && !released && !unsafe) {
            if (!output.deferUntilStopped { if (hostRunning && !released && !unsafe) resumeRenderer() }) {
                resumeRenderer()
            }
        }
    }

    private fun applyFrameRateHint() {
        if (Build.VERSION.SDK_INT < 31) return
        val surface = holder.surface ?: return
        if (!surface.isValid) return
        // Seamless only: never force an HDMI mode change (black screen) just for the visualizer.
        runBestEffort {
            surface.setFrameRate(frameRateHint, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT,
                Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS)
        }
    }

    fun updateHdr(request: SdrToHdrRequest?, enabled: Boolean, producerFps: Float = display?.refreshRate ?: 0f): SdrToHdrStatus {
        if (request == null || !enabled || released || unsafe || !hostRunning || Build.VERSION.SDK_INT < 34)
            return stopHdr()
        val frame = holder.surfaceFrame
        // The user's HDR peak (300..600 nits) applies; SDR white stays at the BT.2408 default.
        return output.update(request.copy(referenceWhiteNits = 0), VulkanNativeProbe.available,
            frame.width(), frame.height(), producerFps)
    }

    fun releaseHdr() {
        hostRunning = false
        released = true
        output.release()
    }

    /** Preset loads/transitions are not GPU-overload samples (shader compile, two presets). */
    fun holdPerformanceSampling(untilNs: Long) {
        samplingHoldUntilNs = maxOf(samplingHoldUntilNs, untilNs)
    }

    /**
     * Renders one projectM frame on the GL thread, applying the direct HDR state first.
     * Use instead of calling [ProjectMNativeBridge.nativeRender] directly.
     */
    fun renderFrame(handle: Long) {
        val session = direct
        val state = AppliedHdr(session, session?.peakNits ?: 0f, session?.referenceWhiteNits ?: 0f,
            if (session != null && hdrVivid) VIVID_STRENGTH else 0f)
        if (handle != appliedHandle || state != appliedHdr) {
            ProjectMNativeBridge.nativeSetHdrOutput(handle, session != null, state.peak, state.white, state.vivid)
            appliedHandle = handle
            appliedHdr = state
        }
        if (session != null) applyStaticMetadata(session)
        val status = ProjectMNativeBridge.nativeRender(handle)
        if (session != null) {
            if (status != 0) session.fail("projectM HDR target unavailable")
            else session.frameRendered(System.nanoTime(), samplingHoldUntilNs)
        }
    }

    private fun applyStaticMetadata(session: DirectHdrSession) {
        val display = EGL14.eglGetCurrentDisplay()
        val surface = EGL14.eglGetCurrentSurface(EGL14.EGL_DRAW)
        if (surface == EGL14.EGL_NO_SURFACE || surface == metadataSurface) return
        metadataSurface = surface
        val extensions = EGL14.eglQueryString(display, EGL14.EGL_EXTENSIONS).orEmpty().split(' ').toSet()
        // MaxFALL: visualizer frames are mostly dark; a full-frame average at SDR white is a
        // realistic bound and keeps TVs from tone-mapping the whole picture down.
        val metadata = sdrHdrStaticMetadata(session.peakNits, extensions,
            maxFallNits = minOf(session.peakNits, SDR_REFERENCE_WHITE_DEFAULT.toFloat()))
        for ((attribute, value) in metadata) {
            if (!EGL14.eglSurfaceAttrib(display, surface, attribute, value)) {
                timber.log.Timber.w("HDR-AUDIT projectM EGL metadata rejected attribute=0x%s", attribute.toString(16))
            }
        }
    }

    private fun endDirect(session: DirectHdrSession) {
        if (pendingDirect === session) pendingDirect = null
        if (direct === session) {
            direct = null
            tenBit = false
        }
    }

    private inner class ConfigChooser : EGLConfigChooser {
        override fun chooseConfig(egl: EGL10, display: EGLDisplay): EGLConfig {
            if (tenBit) {
                pick(egl, display, 10, 2)?.let { return it }
                direct?.fail("no 10-bit RGBA1010102 GLES3 window config")
            }
            // projectM renders into its own FBOs; the window needs no depth/stencil buffer.
            return pick(egl, display, 8, 0) ?: pick(egl, display, 8, 8)
                ?: throw IllegalArgumentException("No GLES3 RGB888 EGL config")
        }

        private fun pick(egl: EGL10, display: EGLDisplay, bits: Int, alpha: Int): EGLConfig? {
            val attributes = intArrayOf(
                EGL10.EGL_RED_SIZE, bits, EGL10.EGL_GREEN_SIZE, bits, EGL10.EGL_BLUE_SIZE, bits,
                EGL10.EGL_ALPHA_SIZE, alpha, EGL10.EGL_SURFACE_TYPE, EGL10.EGL_WINDOW_BIT,
                EGL10.EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT, EGL10.EGL_NONE,
            )
            val count = IntArray(1)
            if (!egl.eglChooseConfig(display, attributes, null, 0, count) || count[0] <= 0) return null
            val configs = arrayOfNulls<EGLConfig>(count[0])
            if (!egl.eglChooseConfig(display, attributes, configs, configs.size, count)) return null
            fun attr(config: EGLConfig, name: Int): Int {
                val value = IntArray(1)
                return if (egl.eglGetConfigAttrib(display, config, name, value)) value[0] else -1
            }
            // EGL sorts deeper colour first; require the exact channel sizes, then the fewest
            // depth/stencil bits.
            return configs.filterNotNull().filter { config ->
                attr(config, EGL10.EGL_RED_SIZE) == bits && attr(config, EGL10.EGL_GREEN_SIZE) == bits &&
                    attr(config, EGL10.EGL_BLUE_SIZE) == bits && attr(config, EGL10.EGL_ALPHA_SIZE) == alpha
            }.minByOrNull { attr(it, EGL10.EGL_DEPTH_SIZE) + attr(it, EGL10.EGL_STENCIL_SIZE) }
        }
    }

    /**
     * [SdrHdrSession] for the direct path. prepare() only checks support; projectM's own GL thread
     * then draws PQ into the routed window. Frame cadence is checked like the old conversion
     * session did: sustained dropped frames revoke HDR (not playback).
     */
    @RequiresApi(34)
    private class DirectHdrSession(
        private val view: ProjectMHdrView,
        request: SdrToHdrRequest,
        private val fps: Float,
        private val ready: (Surface) -> Unit,
        private val presented: () -> Unit,
        private val failed: (Throwable) -> Unit,
    ) : SdrHdrSession {
        val peakNits = request.peakNits.toFloat()
        @Volatile var referenceWhiteNits = request.effectiveReferenceWhiteNits.toFloat()
            private set
        private val stopped = AtomicBoolean(false)
        private val main = Handler(Looper.getMainLooper())
        // GL thread state.
        private var firstFrame = true
        private var measurementStart = 0L
        private var lastFrame = 0L
        private var frames = 0
        private var expected = 0
        private var badWindows = 0

        override fun prepare() {
            runCatching { checkDirectHdrSupport() }.onFailure {
                fail(it.message ?: "projectM direct HDR unsupported")
                return
            }
            view.pendingDirect = this
            ready(view.holder.surface)
        }

        /** projectM renders straight into the routed window; nothing else to connect. */
        override fun connect(surface: Surface) = check(surface.isValid)

        override fun referenceWhite(nits: Int) {
            referenceWhiteNits = nits.toFloat()
        }

        override fun close(done: (Boolean) -> Unit) {
            stopped.set(true)
            view.endDirect(this)
            // The output already paused (disconnected) the renderer: the PQ surface is gone.
            main.post { done(true) }
        }

        fun fail(message: String) {
            if (!stopped.getAndSet(true)) failed(IllegalStateException(message))
        }

        fun frameRendered(now: Long, holdUntil: Long) {
            if (stopped.get()) return
            if (firstFrame) {
                firstFrame = false
                measurementStart = now + WARMUP_NS
                presented()
            }
            val previous = lastFrame
            lastFrame = now
            if (now < measurementStart || now < holdUntil || previous == 0L || now - previous > 250_000_000L) {
                // Warm-up, preset load/transition or pause: restart the window.
                measurementStart = maxOf(measurementStart, now)
                frames = 0
                expected = 0
                return
            }
            val period = 1_000_000_000.0 / fps.coerceAtLeast(1f)
            frames++
            expected += Math.round((now - previous) / period).toInt().coerceIn(1, 8)
            if (now - measurementStart >= WINDOW_NS) {
                val missed = expected - frames
                badWindows = if (expected >= 30 && missed * 10 > expected) badWindows + 1 else 0
                measurementStart = now
                frames = 0
                expected = 0
                if (badWindows >= 2) fail("projectM HDR output dropped frames")
            }
        }

        private fun checkDirectHdrSupport() {
            val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            check(display != EGL14.EGL_NO_DISPLAY && EGL14.eglInitialize(display, IntArray(2), 0, IntArray(2), 0))
            val extensions = EGL14.eglQueryString(display, EGL14.EGL_EXTENSIONS).orEmpty().split(' ').toSet()
            check("EGL_KHR_gl_colorspace" in extensions && "EGL_EXT_gl_colorspace_bt2020_pq" in extensions) {
                "EGL BT.2020 PQ colour space unsupported"
            }
            val configs = arrayOfNulls<android.opengl.EGLConfig>(1)
            val count = IntArray(1)
            check(EGL14.eglChooseConfig(display, intArrayOf(
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                EGL14.EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT,
                EGL14.EGL_RED_SIZE, 10, EGL14.EGL_GREEN_SIZE, 10, EGL14.EGL_BLUE_SIZE, 10, EGL14.EGL_ALPHA_SIZE, 2,
                EGL14.EGL_NONE,
            ), 0, configs, 0, 1, count, 0) && count[0] > 0) { "no 10-bit GLES3 window config" }
        }

        private companion object {
            const val WARMUP_NS = 3_000_000_000L
            const val WINDOW_NS = 6_000_000_000L
        }
    }

    private companion object {
        const val SRGB = (1 shl 16) or (2 shl 22) or (1 shl 27)
        /** Share of the Display-P3 interpretation; full P3 shifts skin/orange hues too much. */
        const val VIVID_STRENGTH = 0.7f
        const val EGL_OPENGL_ES3_BIT = 0x40
        const val EGL_GL_COLORSPACE_KHR = 0x309D
        const val EGL_GL_COLORSPACE_BT2020_PQ_EXT = 0x3340
    }
}
