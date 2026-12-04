package com.ambient.tv.diagnostics

import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/** A main-thread block this long is logged with the main thread's stack. */
internal const val MAIN_STALL_REPORT_MS = 1_500L
private const val MAIN_STALL_TICK_MS = 500L

/**
 * Logs where the main thread hangs before Android declares "App reagiert nicht": a
 * background thread pings the main looper and, when a ping is not answered within
 * [MAIN_STALL_REPORT_MS], writes the main thread's current stack once per stall.
 * ANR reports from the system often lack the app stack; this fills that gap.
 */
object MainThreadStallWatchdog {
    @Volatile private var started = false

    fun start() {
        if (started) return
        started = true
        val main = Handler(Looper.getMainLooper())
        val thread = Thread({ watch(main) }, "main-stall-watchdog")
        thread.isDaemon = true
        thread.priority = Thread.MIN_PRIORITY
        thread.start()
    }

    private fun watch(main: Handler) {
        val tracker = StallTracker(MAIN_STALL_REPORT_MS)
        while (true) {
            val sent = SystemClock.uptimeMillis()
            tracker.pinged(sent)
            main.post { tracker.answered(SystemClock.uptimeMillis()) }
            do {
                try { Thread.sleep(MAIN_STALL_TICK_MS) } catch (_: InterruptedException) { return }
                val now = SystemClock.uptimeMillis()
                when (val event = tracker.check(now)) {
                    is StallTracker.Event.Stalled -> runCatching {
                        val stack = Looper.getMainLooper().thread.stackTrace
                            .take(40).joinToString("\n") { "    at $it" }
                        DiagnosticLog.warn("main-stall", "Main thread blocked for ${event.blockedMs} ms\n$stack")
                    }
                    is StallTracker.Event.Recovered -> DiagnosticLog.warn("main-stall",
                        "Main thread free again after ${event.blockedMs} ms")
                    null -> Unit
                }
            } while (!tracker.idle)
        }
    }
}

/** Pure bookkeeping for [MainThreadStallWatchdog], so it can be tested without a looper. */
internal class StallTracker(private val reportMs: Long) {
    sealed class Event {
        data class Stalled(val blockedMs: Long) : Event()
        data class Recovered(val blockedMs: Long) : Event()
    }

    @Volatile private var sentAt = 0L
    @Volatile private var answeredAt = -1L
    private var reported = false

    /** True when the last ping was answered (a new one may be sent). */
    val idle: Boolean get() = answeredAt >= sentAt

    fun pinged(nowMs: Long) {
        sentAt = nowMs
        answeredAt = -1L
        reported = false
    }

    fun answered(nowMs: Long) {
        answeredAt = nowMs
    }

    fun check(nowMs: Long): Event? {
        if (idle) {
            val blocked = answeredAt - sentAt
            return if (reported) Event.Recovered(blocked).also { reported = false } else null
        }
        val blocked = nowMs - sentAt
        if (!reported && blocked >= reportMs) {
            reported = true
            return Event.Stalled(blocked)
        }
        return null
    }
}
