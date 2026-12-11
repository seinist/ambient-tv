package com.ambient.tv.diagnostics

import android.app.Activity
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.view.FrameMetrics
import android.view.Window
import com.ambient.tv.data.browse.BrowseWorkBudget

/**
 * One frame as the system measured it, in milliseconds per phase. [budgetMs] is the frame's
 * deadline: a frame that takes longer reaches the screen late.
 */
internal class NavigationFrame(
    val totalMs: Float,
    val budgetMs: Float,
    val delayMs: Float,
    val inputMs: Float,
    val animationMs: Float,
    val layoutMs: Float,
    val drawMs: Float,
    val syncMs: Float,
    val commandsMs: Float,
    val swapMs: Float,
    val gpuMs: Float,
)

/**
 * The frames of one stretch of navigation (key presses and the scrolls they start), summed up
 * for the diagnostic log: how many missed their deadline, where the slow ones spent their time
 * and the worst one. The phases say which side is slow: delay is the main thread still busy with
 * other work when the frame was due, animation/layout/draw are the app's main thread (Compose),
 * sync/commands/swap the RenderThread (bitmap uploads, drawing), gpu the GPU.
 */
internal class NavigationFrameBurst {
    private var frames = 0
    private var slow = 0
    private var frozen = 0
    private val slowSum = FloatArray(PHASES.size)
    private var worst: NavigationFrame? = null

    val isEmpty: Boolean get() = frames == 0

    fun add(frame: NavigationFrame) {
        frames++
        if (frame.totalMs <= frame.budgetMs) return
        slow++
        if (frame.totalMs >= FROZEN_MS) frozen++
        frame.phases().forEachIndexed { index, value -> slowSum[index] += value }
        if (frame.totalMs > (worst?.totalMs ?: 0f)) worst = frame
    }

    /** The line for the log, or null when too few frames were seen to say anything. */
    fun summary(): String? {
        if (frames < MIN_FRAMES) return null
        val share = slow * 100 / frames
        val head = "frames=$frames slow=$slow ($share %) frozen=$frozen"
        val worst = worst ?: return head
        val average = PHASES.indices.joinToString(" ") { "${PHASES[it]}=${(slowSum[it] / slow).tenths()}" }
        val worstPhases = worst.phases().mapIndexed { index, value -> "${PHASES[index]}=${value.tenths()}" }.joinToString(" ")
        return "$head budget=${worst.budgetMs.tenths()} ms · slow frames on average: $average · " +
            "worst ${worst.totalMs.tenths()} ms: $worstPhases"
    }

    private fun NavigationFrame.phases() =
        floatArrayOf(delayMs, inputMs, animationMs, layoutMs, drawMs, syncMs, commandsMs, swapMs, gpuMs)

    private fun Float.tenths(): String = (Math.round(this * 10f) / 10f).toString()

    private companion object {
        val PHASES = arrayOf("delay", "input", "anim", "layout", "draw", "sync", "cmd", "swap", "gpu")
        const val FROZEN_MS = 100f
        const val MIN_FRAMES = 8
    }
}

/**
 * While the diagnostic log is on, writes one line per stretch of navigation with the frame
 * timing the system reports for the window (tag "nav-frames"). Nothing is measured, and no
 * listener is installed, while the log is off. The listener runs on its own background thread.
 */
object NavigationFrameTiming {
    private const val QUIET_MS = 900L
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var listener: Window.OnFrameMetricsAvailableListener? = null
    private var window: Window? = null
    private var resumed: Activity? = null
    private val main = Handler(android.os.Looper.getMainLooper())
    private var burst = NavigationFrameBurst()
    private val flush = Runnable { flushBurst() }

    /** Main thread, from the Activity's onResume. */
    fun attach(activity: Activity) {
        detach()
        resumed = activity
        install(activity)
    }

    /** Any thread: the log was switched on or off while the Activity is showing. */
    internal fun refresh() {
        val _ = main.post {
            val activity = resumed ?: return@post
            remove()
            install(activity)
        }
    }

    private fun install(activity: Activity) {
        if (!DiagnosticLog.enabled) return
        val thread = HandlerThread("nav-frames", Process.THREAD_PRIORITY_BACKGROUND).apply { start() }
        val handler = Handler(thread.looper)
        @Suppress("DEPRECATION")
        val display = if (Build.VERSION.SDK_INT >= 30) activity.display else activity.windowManager.defaultDisplay
        val refreshMs = 1000f / (display?.refreshRate?.takeIf { it >= 1f } ?: 60f)
        val listener = Window.OnFrameMetricsAvailableListener { _, metrics, _ ->
            // Only frames of navigation: an idle screen with a marquee or a video is not the question.
            if (!BrowseWorkBudget.recentlyInteracting(QUIET_MS)) return@OnFrameMetricsAvailableListener
            if (metrics.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 1L) return@OnFrameMetricsAvailableListener
            burst.add(metrics.toFrame(refreshMs))
            handler.removeCallbacks(flush)
            handler.postDelayed(flush, QUIET_MS)
        }
        activity.window.addOnFrameMetricsAvailableListener(listener, handler)
        this.thread = thread
        this.handler = handler
        this.listener = listener
        window = activity.window
    }

    /** Main thread, from the Activity's onPause. */
    fun detach() {
        resumed = null
        remove()
    }

    private fun remove() {
        val listener = listener ?: return
        runCatching { window?.removeOnFrameMetricsAvailableListener(listener) }
        handler?.post(flush)
        thread?.quitSafely()
        this.listener = null
        window = null
        handler = null
        thread = null
    }

    /** On the listener's thread. */
    private fun flushBurst() {
        val finished = burst
        burst = NavigationFrameBurst()
        finished.summary()?.let {
            DiagnosticLog.log(DiagnosticLevel.INFO, "nav-frames", it, null, deduplicate = false)
            // Device diagnosis builds: readable over adb, where the app's own log file is not.
            if (com.ambient.tv.BuildConfig.LOGCAT_DIAGNOSTICS) android.util.Log.i("nav-frames", it)
        }
    }

    private fun FrameMetrics.toFrame(refreshMs: Float): NavigationFrame {
        fun ms(id: Int) = getMetric(id) / 1_000_000f
        // The total runs from the intended vsync until the GPU is done; thanks to the render
        // pipeline a frame still shows on time up to its deadline (two refresh periods on a
        // 60 Hz Philips TA1), not after one period. Before API 31 there is no deadline: assume
        // the same two periods.
        val deadline = if (Build.VERSION.SDK_INT >= 31) ms(FrameMetrics.DEADLINE).takeIf { it > 0f } else null
        return NavigationFrame(
            totalMs = ms(FrameMetrics.TOTAL_DURATION),
            budgetMs = deadline ?: (refreshMs * 2f),
            delayMs = ms(FrameMetrics.UNKNOWN_DELAY_DURATION),
            inputMs = ms(FrameMetrics.INPUT_HANDLING_DURATION),
            animationMs = ms(FrameMetrics.ANIMATION_DURATION),
            layoutMs = ms(FrameMetrics.LAYOUT_MEASURE_DURATION),
            drawMs = ms(FrameMetrics.DRAW_DURATION),
            syncMs = ms(FrameMetrics.SYNC_DURATION),
            commandsMs = ms(FrameMetrics.COMMAND_ISSUE_DURATION),
            swapMs = ms(FrameMetrics.SWAP_BUFFERS_DURATION),
            gpuMs = if (Build.VERSION.SDK_INT >= 31) ms(FrameMetrics.GPU_DURATION) else 0f,
        )
    }
}
