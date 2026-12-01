package com.ambient.tv.ui.player

/** Owns at most one scheduled render sample. All calls belong to the player's looper. */
internal class Media3RenderWatchdog(
    private val postDelayed: (Runnable, Long) -> Boolean,
    private val remove: (Runnable) -> Unit,
    private val sample: () -> Unit,
) {
    private var active = false
    private var posted = false
    private var closed = false
    private val callback = Runnable {
        posted = false
        if (!active || closed) return@Runnable
        try {
            sample()
        } finally {
            postIfNeeded()
        }
    }

    fun update(enabled: Boolean) {
        if (closed) return
        active = enabled
        if (active) postIfNeeded() else cancelPending()
    }

    fun close() {
        closed = true
        active = false
        cancelPending()
    }

    private fun cancelPending() {
        if (!posted) return
        posted = false
        remove(callback)
    }

    private fun postIfNeeded() {
        if (active && !closed && !posted) posted = postDelayed(callback, 1_000L)
    }
}

/** An accepted or successfully sampled workload needs no further periodic callbacks. */
internal fun media3ShouldSampleRender(
    signature: String?, settled: String?, accepted: String?, overloaded: Boolean,
): Boolean = signature != null && signature != settled && signature != accepted && !overloaded
