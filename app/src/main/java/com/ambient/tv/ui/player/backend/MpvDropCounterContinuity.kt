package com.ambient.tv.ui.player.backend

/** Reject mixed decoder/VO counter epochs, even if their sum is monotonic. */
internal class MpvDropCounterContinuity {
    private var previousRender = Double.NaN
    private var previousDecoder = Double.NaN
    private var initialized = false

    fun reset() {
        initialized = false
        previousRender = Double.NaN
        previousDecoder = Double.NaN
    }

    /** Missing one counter is supported; a change in availability restarts the sample. */
    fun observe(render: Double, decoder: Double): Boolean {
        val r = if (render.isFinite() && render >= 0.0) render else Double.NaN
        val d = if (decoder.isFinite() && decoder >= 0.0) decoder else Double.NaN
        if ((r.isNaN() && d.isNaN()) ||
            (!r.isNaN() && !d.isNaN() && r.toLong() > Long.MAX_VALUE - d.toLong())) {
            reset()
            return false
        }
        val continuous = !initialized ||
            (sameCounter(previousRender, r) && sameCounter(previousDecoder, d))
        previousRender = r
        previousDecoder = d
        initialized = true
        return continuous
    }

    private fun sameCounter(previous: Double, current: Double): Boolean =
        if (previous.isNaN()) current.isNaN() else !current.isNaN() && current >= previous
}
