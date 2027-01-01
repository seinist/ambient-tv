package com.ambient.tv.connectivity

/** Coalesces simultaneous transport failures from services on the same machine. A verified
 * success/new generation can admit a new failure; explicit checks bypass this gate; scheduled background checks share it. */
internal class PassiveHostProbeAdmission(private val nowMs: () -> Long) {
    private val active = mutableMapOf<String, HostCheck>()
    private val lastOffline = LinkedHashMap<String, Long>()

    @Synchronized fun begin(check: HostCheck, observation: HostObservation): Boolean {
        if (check.generation != observation.generation || active[check.machine] == check) return false
        if (observation.health == HostHealth.OFFLINE &&
            lastOffline[check.machine]?.let { nowMs() - it in 0 until 15_000L } == true) return false
        active[check.machine] = check
        return true
    }

    @Synchronized fun finish(check: HostCheck, offline: Boolean) {
        if (active[check.machine] != check) return
        active.remove(check.machine)
        if (offline) {
            lastOffline.remove(check.machine)
            lastOffline[check.machine] = nowMs()
            while (lastOffline.size > 128) lastOffline.remove(lastOffline.keys.first())
        } else lastOffline.remove(check.machine)
    }
}
