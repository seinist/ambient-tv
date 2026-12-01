package com.ambient.tv.ui.player

/** A measurement never spans decoder-counter identities or a discontinuity in either count. */
internal class Media3RenderSample(private val warmupSeconds: Int) {
    init { require(warmupSeconds > 0) }

    private var generation: Any? = null
    private var seconds = 0
    private var lastDropped = 0L
    private var lastRendered = 0L
    private var startDropped = 0L
    private var startRendered = 0L

    data class Result(val dropped: Long, val rendered: Long)

    fun reset() {
        generation = null
        seconds = 0
    }

    /** Returns true once the warm-up baseline exists. Counters are Media3 nonnegative Ints. */
    fun observe(identity: Any, dropped: Long, rendered: Long): Boolean {
        if (dropped < 0 || rendered < 0) {
            reset()
            return false
        }
        if (generation !== identity || dropped < lastDropped || rendered < lastRendered) {
            reset()
            generation = identity
        }
        lastDropped = dropped
        lastRendered = rendered
        seconds++
        if (seconds == warmupSeconds) {
            startDropped = dropped
            startRendered = rendered
        }
        return seconds >= warmupSeconds
    }

    /** Finish at the configured sample length; empty intervals provide no performance evidence. */
    fun finishIfReady(sampleSeconds: Int): Result? {
        require(sampleSeconds > 0)
        if (generation == null || seconds - warmupSeconds < sampleSeconds) return null
        val dropped = lastDropped - startDropped
        val rendered = lastRendered - startRendered
        reset()
        return if (dropped == 0L && rendered == 0L) null else Result(dropped, rendered)
    }
}
