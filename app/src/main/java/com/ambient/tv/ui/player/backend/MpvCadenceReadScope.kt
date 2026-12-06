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
        fun get(token: () -> Long?): T {
            val before = token() ?: return read()
            val old = sampled
            if (old != null) return old.value
            // A nested SVP read can observe ownership loss and clear the whole pass.
            // Do not repopulate it with a result that crossed that invalidation.
            return read().also { if (token() == before) sampled = Sample(it) }
        }
        fun clear() { sampled = null }
    }

    private val source = Cell(readSource)
    private val filtered = Cell(readFiltered)
    private val display = Cell(readDisplay)
    private val svp = Cell(readSvp)
    private var active = false
    private var revision = 0L
    private val currentToken = ::shareToken

    private fun clear() {
        revision++
        source.clear()
        filtered.clear()
        display.clear()
        svp.clear()
    }

    private fun shareToken(): Long? {
        if (!active) return null
        if (canShare()) return revision
        clear()
        return null
    }

    fun source(): Double? = source.get(currentToken)
    fun filtered(): Double = filtered.get(currentToken)
    fun display(): Double? = display.get(currentToken)
    fun svp(): S? = svp.get(currentToken)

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
