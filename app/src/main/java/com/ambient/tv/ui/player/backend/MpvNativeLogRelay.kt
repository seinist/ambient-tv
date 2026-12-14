package com.ambient.tv.ui.player.backend

import com.ambient.tv.diagnostics.DiagnosticLevel
import com.ambient.tv.diagnostics.DiagnosticLog

/**
 * Copies MPV's log messages into the diagnostics file. Some vendor builds (e.g. OnePlus) never
 * hand an app its own native logcat lines, so MPV warnings were missing from exported logs.
 *
 * Only while the diagnostic log is on: the native shim queues at most 512 lines and a daemon
 * thread drains them once a second. The detailed log raises new MPV instances to level "v".
 * Nothing here touches playback; a missing native symbol (older runtime) disables the relay.
 */
internal object MpvNativeLogRelay {
    private const val POLL_MS = 1_000L
    private val lock = Any()
    @Volatile private var available = true
    private var thread: Thread? = null
    private var nativeVerbose = false
    // Set by the first MPV engine. Before that, settings changes must not load libmpv.
    @Volatile private var nativeLoaded = false

    /** Before every mpv_create() (the runtime is loaded then): new instances pick up the level. */
    fun beforeCreate() {
        nativeLoaded = true
        refresh()
    }

    /** Applies the current diagnostics state; does nothing until an MPV engine was created. */
    fun refresh() {
        if (!available || !nativeLoaded) return
        val enabled = DiagnosticLog.enabled
        val verbose = DiagnosticLog.verbose
        synchronized(lock) {
            if (!setNative(enabled, verbose)) return
            nativeVerbose = verbose
            if (enabled && thread == null) {
                thread = Thread(::pump, "mpv-log-relay").apply {
                    isDaemon = true
                    priority = Thread.MIN_PRIORITY
                    start()
                }
            }
        }
    }

    private fun setNative(enabled: Boolean, verbose: Boolean): Boolean = try {
        MpvNativeBridge.nativeSetDiagnosticCapture(enabled, verbose)
        true
    } catch (_: Throwable) {
        // UnsatisfiedLinkError: a runtime without the queue. Never retried.
        available = false
        false
    }

    private fun pump() {
        try {
            while (true) {
                Thread.sleep(POLL_MS)
                drain()
                synchronized(lock) {
                    if (!DiagnosticLog.enabled) {
                        setNative(false, false)
                        thread = null
                        return
                    }
                    // The detailed log ends by itself after its time.
                    val verbose = DiagnosticLog.verbose
                    if (verbose != nativeVerbose && setNative(true, verbose)) nativeVerbose = verbose
                }
            }
        } catch (_: InterruptedException) {
            synchronized(lock) { thread = null }
        } catch (_: Throwable) {
            synchronized(lock) { thread = null }
        }
    }

    private fun drain() {
        val lines = try { MpvNativeBridge.nativeDrainDiagnosticLog() } catch (_: Throwable) { null } ?: return
        for (raw in lines) {
            val entry = parseMpvNativeLogLine(raw) ?: continue
            DiagnosticLog.log(entry.first, "mpv", entry.second)
        }
    }
}

/** "P|prefix: text" from the native queue to (priority, message). */
internal fun parseMpvNativeLogLine(raw: String): Pair<Int, String>? {
    if (raw.length < 3 || raw[1] != '|') return null
    val priority = when (raw[0]) {
        'E' -> DiagnosticLevel.ERROR
        'W' -> DiagnosticLevel.WARN
        'I' -> DiagnosticLevel.INFO
        else -> return null
    }
    val message = raw.substring(2).trim()
    return if (message.isEmpty()) null else priority to message
}
