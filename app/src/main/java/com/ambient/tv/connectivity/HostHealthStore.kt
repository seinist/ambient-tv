package com.ambient.tv.connectivity

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class HostHealth { UNKNOWN, ONLINE, OFFLINE }
data class HostObservation(
    val health: HostHealth = HostHealth.UNKNOWN,
    val generation: Long = 0,
    val recoveries: Long = 0,
    val outages: Long = 0,
    /** Wall-clock time of the last OFFLINE -> ONLINE change; 0 when this machine never came back. */
    val recoveredAtMs: Long = 0,
)
data class HostCheck(val machine: String, val generation: Long)

/**
 * How long after its machine came back a service may still be starting (Jellyfin answered 503
 * for about 25 s after its machine answered, log 2026-12-16). Passed this, a failing service is
 * simply down and reported as such.
 */
internal const val HOST_RECOVERY_START_MS = 120_000L

/** A success invalidates every failure that was already in flight for this machine. */
class HostHealthStore(private val nowMs: () -> Long = System::currentTimeMillis) {
    private val mutable = MutableStateFlow<Map<String, HostObservation>>(emptyMap())
    val states = mutable.asStateFlow()
    @Synchronized fun begin(machine: String) = HostCheck(machine, current(machine).generation)
    @Synchronized fun current(machine: String) = mutable.value[machine] ?: HostObservation()
    @Synchronized fun online(machine: String) {
        val previous = current(machine)
        val recovered = previous.health == HostHealth.OFFLINE
        mutable.value = mutable.value + (machine to HostObservation(HostHealth.ONLINE, previous.generation + 1,
            previous.recoveries + if (recovered) 1L else 0L, previous.outages,
            recoveredAtMs = if (recovered) nowMs() else previous.recoveredAtMs))
    }
    @Synchronized fun offline(check: HostCheck): Boolean {
        if (current(check.machine).generation != check.generation) return false
        val previous = current(check.machine)
        mutable.value = mutable.value + (check.machine to HostObservation(HostHealth.OFFLINE, check.generation + 1,
            previous.recoveries, previous.outages + if (previous.health != HostHealth.OFFLINE) 1L else 0L, previous.recoveredAtMs))
        return true
    }

    /**
     * The machine answers again after this app saw it offline, at most [withinMs] ago: its
     * services may still be starting (refused, 503) rather than be down.
     */
    @Synchronized fun recentlyRecovered(machine: String, withinMs: Long = HOST_RECOVERY_START_MS): Boolean {
        val observation = current(machine)
        if (observation.health != HostHealth.ONLINE || observation.recoveredAtMs <= 0L) return false
        return nowMs() - observation.recoveredAtMs in 0 until withinMs
    }
}
