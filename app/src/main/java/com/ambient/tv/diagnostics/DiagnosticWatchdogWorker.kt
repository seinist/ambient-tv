package com.ambient.tv.diagnostics

/** Single diagnostic worker generation. Toggling never joins a sleeping or stalled worker. */
internal class DiagnosticWatchdogWorker(private val create: () -> Thread) {
    @Volatile private var owner: Thread? = null

    fun ownsCurrentThread(): Boolean = owner === Thread.currentThread()

    @Synchronized
    fun refresh(enabled: () -> Boolean) {
        // Read the live setting under ownership lock, not a stale value from a caller.
        if (!enabled()) {
            val previous = owner
            owner = null
            previous?.interrupt()
            return
        }
        if (owner?.isAlive == true) return
        val next = create()
        owner = next
        try {
            next.start()
        } catch (error: Throwable) {
            owner = null
            throw error
        }
    }

    /** A retired worker must not report a previous logging session's stall. */
    @Synchronized
    fun ifCurrent(block: () -> Unit) {
        if (ownsCurrentThread()) block()
    }
}
