package com.ambient.tv.wol

import java.util.concurrent.ConcurrentHashMap

/**
 * Whether magic-packet bursts actually left this device, per canonical MAC. A wake that ends
 * without an answer is then reported honestly: "could not be sent" (e.g. Android blocks the
 * app's network while the TV is off) instead of "the server did not respond".
 */
class WolSendLog(private val nowMs: () -> Long = System::currentTimeMillis) {
    private val successAt = ConcurrentHashMap<String, Long>()
    private val failureAt = ConcurrentHashMap<String, Long>()

    fun record(macKey: String, sent: Boolean) {
        (if (sent) successAt else failureAt)[macKey] = nowMs()
    }

    /** A burst to [macKey] was attempted since [sinceMs], and none of them left the device. */
    fun nothingSentSince(macKey: String, sinceMs: Long): Boolean =
        (failureAt[macKey] ?: Long.MIN_VALUE) >= sinceMs && (successAt[macKey] ?: Long.MIN_VALUE) < sinceMs

    /** For a machine key: its wake bursts of the last [windowMs] all failed to leave the device. */
    fun machineNothingSentRecently(machine: String, windowMs: Long = RECENT_WAKE_WINDOW_MS): Boolean =
        macOfMachine(machine)?.let { nothingSentSince(it, nowMs() - windowMs) } == true

    companion object {
        /** Longer than any wake budget (all retries), short enough not to mix separate wakes. */
        const val RECENT_WAKE_WINDOW_MS = 10 * 60_000L

        /** Process-wide log shared by [WolManager] and the wake notices. */
        val shared = WolSendLog()

        /** The MAC behind a shared machine key ("mac:<canonical>"), null for host/system keys. */
        fun macOfMachine(machine: String): String? = machine.removePrefix("mac:").takeIf { machine.startsWith("mac:") && it.isNotBlank() }
    }
}
