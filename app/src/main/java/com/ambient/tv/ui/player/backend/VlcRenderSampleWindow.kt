package com.ambient.tv.ui.player.backend

/** Consecutive valid render samples from one playback generation. Short native
 * transitions may be over before the next timer tick, so readiness alone is not enough. */
internal class VlcRenderSampleWindow(private val sampleSeconds: Int) {
    private var generation: Int? = null
    private var steadySeconds = 0
    private var baselineLost: Long? = null
    private var previousLost: Long? = null

    init { require(sampleSeconds > 0) }

    fun reset() {
        generation = null
        steadySeconds = 0
        baselineLost = null
        previousLost = null
    }

    /** Null denotes missing/invalid evidence or an incomplete window. After a
     * completed window, continue from its endpoint without another warm-up. */
    fun observe(currentGeneration: Int, lost: Long?): Long? {
        if (lost == null || lost < 0L) {
            reset()
            return null
        }
        if (generation != currentGeneration || previousLost?.let { lost < it } == true) reset()
        generation = currentGeneration
        previousLost = lost
        steadySeconds++
        if (steadySeconds == 3) baselineLost = lost
        if (steadySeconds < 3 + sampleSeconds) return null
        val dropped = lost - checkNotNull(baselineLost)
        steadySeconds = 3
        baselineLost = lost
        return dropped
    }
}
