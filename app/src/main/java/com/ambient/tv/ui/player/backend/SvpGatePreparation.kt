package com.ambient.tv.ui.player.backend

/**
 * One asynchronous native preparation per process. Only the tiny native enable
 * switch is serialized here; the loader, ABI check and filesystem work never
 * run under this lock. The completion always observes the latest profile.
 */
internal class SvpGatePreparation {
    private var requested = false
    private var started = false
    private var available = false
    @Volatile var enabled = false
        private set

    @Synchronized fun request(allowed: Boolean, apply: (Boolean) -> Unit): Boolean {
        requested = allowed
        reconcile(apply)
        if (!allowed || started) return false
        started = true
        return true
    }

    @Synchronized fun finished(success: Boolean, apply: (Boolean) -> Unit) {
        available = success
        reconcile(apply)
    }

    private fun reconcile(apply: (Boolean) -> Unit) {
        val wanted = available && requested
        if (wanted == enabled) return
        apply(wanted)
        enabled = wanted
    }
}
