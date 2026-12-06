package com.ambient.tv.ui.player.backend

/**
 * Reuse read-only cadence/SVP data only during one synchronous MPV owner telemetry pass.
 * No getter is evaluated speculatively; null is a legitimate sampled value. Outside the
 * pass, and on invalid ownership, getters use the original fresh-read path.
 */
internal class MpvCadenceReadScope<S>(
    readSource: () -> Double?,
    readFiltered: () -> Double,
    readDisplay: () -> Double?,
    readSvp: () -> S?,
    private val canShare: () -> Boolean,
) {
    private class Cell<T>(private val read: () -> T) {
        private class Sample<T>(val value: T)
        private var sampled: Sample<T>? = null
        fun get(share: Boolean): T {
            if (!share) return read()
            val old = sampled
            if (old != null) return old.value
            return read().also { sampled = Sample(it) }
        }
        fun clear() { sampled = null }
    }

    private val source = Cell(readSource)
    private val filtered = Cell(readFiltered)
    private val display = Cell(readDisplay)
    private val svp = Cell(readSvp)
    private var active = false

    private fun clear() {
        source.clear()
        filtered.clear()
        display.clear()
        svp.clear()
    }

    private fun share(): Boolean {
        if (!active) return false
        if (canShare()) return true
        clear()
        return false
    }

    fun source(): Double? = source.get(share())
    fun filtered(): Double = filtered.get(share())
    fun display(): Double? = display.get(share())
    fun svp(): S? = svp.get(share())

    fun <T> sample(block: () -> T): T {
        check(!active) { "Nested MPV telemetry pass" }
        active = true
        return try {
            block()
        } finally {
            active = false
            clear()
        }
    }
}
