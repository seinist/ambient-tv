package com.ambient.tv.ui.performance

import java.lang.ref.WeakReference

/** Android trim levels are kept primitive for deterministic host tests. UI_HIDDEN (20)
 * is not a pressure signal. Never reduce active decoder/renderer/ROM resources here. */
internal enum class ReclaimPressure(val holdMs: Long) {
    NONE(0), LOW(10_000), CRITICAL(30_000);

    companion object {
        fun fromTrim(level: Int): ReclaimPressure = when (level) {
            10 -> LOW
            15, 60, 80 -> CRITICAL
            else -> NONE
        }
    }

    fun inactiveLimit(normal: Int): Int = when (this) {
        NONE -> normal
        LOW -> normal / 2
        CRITICAL -> 0
    }
}

/**
 * Small process-local registry for reproducible, inactive resources only. Owners are
 * weakly held; callbacks must be unbound/non-capturing and bounded/nonblocking.
 * A warning extends the monotonic cooldown. Only new pressure or escalation invokes
 * reclamation, preventing repeated identical callbacks from evicting freshly used data.
 * No worker, timer, forced GC, or initialization of unused caches.
 */
internal class MemoryReclaimRegistry(private val nowMs: () -> Long) {
    private data class State(val pressure: ReclaimPressure, val untilMs: Long)
    @Volatile private var state = State(ReclaimPressure.NONE, 0)
    private val lock = Any()
    private val owners = ArrayList<Entry<*>>()

    private class Entry<T : Any>(owner: T, val reclaim: (T, ReclaimPressure) -> Unit) {
        val reference = WeakReference(owner)
        fun invoke(pressure: ReclaimPressure) {
            reference.get()?.let { reclaim(it, pressure) }
        }
    }

    fun current(): ReclaimPressure {
        val snapshot = state
        return if (snapshot.pressure != ReclaimPressure.NONE && nowMs() < snapshot.untilMs)
            snapshot.pressure else ReclaimPressure.NONE
    }

    fun <T : Any> register(owner: T, reclaim: (T, ReclaimPressure) -> Unit) {
        synchronized(lock) {
            owners.removeAll { it.reference.get() == null }
            if (owners.none { it.reference.get() === owner }) owners += Entry(owner, reclaim)
        }
    }

    fun onTrim(level: Int) {
        val next = ReclaimPressure.fromTrim(level)
        if (next == ReclaimPressure.NONE) return
        val callbacks: List<Entry<*>>
        val admitted: ReclaimPressure
        synchronized(lock) {
            val now = nowMs()
            val old = state
            val previous = if (now < old.untilMs) old.pressure else ReclaimPressure.NONE
            admitted = maxOf(previous, next)
            state = State(admitted, maxOf(if (previous == ReclaimPressure.NONE) 0 else old.untilMs, now + next.holdMs))
            if (admitted == previous) return
            owners.removeAll { it.reference.get() == null }
            callbacks = owners.toList()
        }
        // Never invoke a cache while holding registry ownership. A retired owner may
        // disappear between snapshot and dispatch, which is intentionally harmless.
        for (entry in callbacks) runCatching { entry.invoke(admitted) }
    }
}

internal object ProcessMemoryReclaim {
    val registry = MemoryReclaimRegistry { System.nanoTime() / 1_000_000L }
}
