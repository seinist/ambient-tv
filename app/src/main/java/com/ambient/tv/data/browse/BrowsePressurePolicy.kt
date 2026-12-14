package com.ambient.tv.data.browse

/**
 * Admission for disposable background work only. Values correspond to Android's
 * PowerManager thermal statuses and ComponentCallbacks2 trim levels, kept here as
 * primitive values so the policy can be tested without an Android runtime.
 *
 * Severe thermal pressure waits for a real recovery event (light or lower).
 * Memory warnings have bounded cooldowns because Android does not guarantee a
 * corresponding recovery callback. UI_HIDDEN is a lifecycle event, not pressure.
 */
internal class BrowsePressurePolicy(private val nowMs: () -> Long) {
    @Volatile private var thermalBlocked = false
    @Volatile private var memoryHoldUntilMs = 0L

    /** True when a transition changes admission. Ignore unavailable/unknown values. */
    @Synchronized fun thermalStatus(status: Int): Boolean {
        if (status !in 0..6) return false
        val blocked = when {
            status >= 3 -> true  // THERMAL_STATUS_SEVERE and above
            status <= 1 -> false // THERMAL_STATUS_LIGHT or NONE
            else -> thermalBlocked
        }
        if (blocked == thermalBlocked) return false
        thermalBlocked = blocked
        return true
    }

    /** Do not shorten an existing cooldown if a weaker warning follows a stronger one. */
    @Synchronized fun memoryTrim(level: Int): Boolean {
        val holdMs = when (level) {
            10, 40 -> 10_000L // RUNNING_LOW or BACKGROUND (Android 14+)
            15, 60, 80 -> 30_000L // RUNNING_CRITICAL, MODERATE, COMPLETE
            else -> return false
        }
        val until = nowMs() + holdMs
        if (until <= memoryHoldUntilMs) return false
        memoryHoldUntilMs = until
        return true
    }

    /** null: wait for a thermal event; positive: one monotonic deadline; zero: ready. */
    fun delayMs(): Long? =
        if (thermalBlocked) null else (memoryHoldUntilMs - nowMs()).coerceAtLeast(0L)
}
