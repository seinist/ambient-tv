package com.ambient.tv.data.dlna

import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.wol.wakeWithRetries
import com.ambient.tv.R
import com.ambient.tv.notifications.AppNotice
import com.ambient.tv.notifications.AppNotifications
import com.ambient.tv.notifications.NoticeKind
import com.ambient.tv.notifications.NoticePhase
import com.ambient.tv.notifications.notifyResult
import com.ambient.tv.wol.WolManager
import com.ambient.tv.notifications.withCancellableWake
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible

/**
 * DLNA counterpart of the Files/NAS wake helper: before browsing a server with auto-wake, probe
 * its ContentDirectory endpoint and, if it does not answer, send a magic-packet burst through
 * [WolManager] (shared coalescing with the other systems) and wait until it is reachable.
 */
@Singleton
class DlnaWake @Inject constructor(
    private val wolManager: WolManager,
    private val preferences: AppPreferences,
    private val machines: com.ambient.tv.wol.WakeMachines,
) {
    private val lastOnline = ConcurrentHashMap<String, Long>()

    suspend fun ensureAwake(server: DlnaServer) {
        if (!server.wolAuto || server.wolMac.isBlank()) return
        val target = dlnaWakeEndpoint(server) ?: return
        val key = "${target.first}:${target.second}"
        val now = System.nanoTime()
        if (lastOnline[key]?.let { now - it in 0 until RECENT_NS } == true) return
        if (online(target)) { remember(key); return }
        wakeAndWait(server, target, key)
    }

    /** After its machine woke, the DLNA service may need a moment longer. */
    private suspend fun awaitOnline(target: Pair<String, Int>): Boolean {
        val deadline = System.currentTimeMillis() + WAIT_MS
        while (true) {
            if (online(target)) return true
            if (System.currentTimeMillis() >= deadline) return false
            kotlinx.coroutines.delay(POLL_MS)
        }
    }

    suspend fun wake(server: DlnaServer): Result<Unit> =
        wolManager.sendWakeBurst(server.wolMac)

    private suspend fun wakeAndWait(server: DlnaServer, target: Pair<String, Int>, key: String) {
        // Mobile data without a tunnel or a server outside this network: nothing to send.
        if (!wolManager.wakePossible(server.wolMac, target.first, report = true))
            throw java.net.SocketTimeoutException("Wake not possible from this network")
        val machine = machines.keyFor("dlna", target.first, server.wolMac)
        val member = "dlna:${server.id}"
        val retries = preferences.wolRetryCountFor(machine)
        val budget = com.ambient.tv.wol.wakeBudgetMs(retries, WAIT_MS)
        // One wake per machine: a DLNA server on an already waking machine joins that wake.
        val registry = com.ambient.tv.wol.MachineWakeSessions.registry
        registry.current(machine)?.let { running ->
            if (registry.await(running) == com.ambient.tv.wol.MachineWakeResult.AWAKE && awaitOnline(target)) {
                remember(key)
                return
            }
            throw java.net.SocketTimeoutException("Wake timeout")
        }
        com.ambient.tv.notifications.WakeNotices.begin(machine, "dlna", server.name, member, budgetMs = budget)
        withCancellableWake(machine) {
        try {
            val session = registry.start(machine, budget) { report ->
                val cycles = com.ambient.tv.wol.wakeCycles(retries)
                val answered = wakeWithRetries(
                    retries = retries,
                    windowMs = WAIT_MS,
                    pollMs = POLL_MS,
                    send = { attempt -> wolManager.sendWakeBurst(server.wolMac, retry = attempt > 0).getOrThrow() },
                    reachable = { online(target) },
                    onAnswered = { wolManager.machineAnswered(server.wolMac) },
                    onSent = { attempt, attempts ->
                        report(attempt + 1, cycles, WAIT_MS)
                        com.ambient.tv.notifications.WakeNotices.sent(machine, attempt, attempts, WAIT_MS)
                    },
                )
                if (answered) com.ambient.tv.wol.MachineWakeResult.AWAKE else com.ambient.tv.wol.MachineWakeResult.TIMED_OUT
            }
            val ready = try {
                registry.await(session) == com.ambient.tv.wol.MachineWakeResult.AWAKE && awaitOnline(target)
            } catch (cancelled: CancellationException) {
                session.cancel()
                throw cancelled
            }
            if (!ready) throw java.net.SocketTimeoutException("Wake timeout")
            remember(key)
            com.ambient.tv.notifications.WakeNotices.finish(machine, "dlna", success = true, member = member)
        } catch (cancelled: CancellationException) {
            com.ambient.tv.notifications.WakeNotices.cancel(machine, "dlna", member)
            throw cancelled
        } catch (error: Exception) {
            com.ambient.tv.notifications.WakeNotices.finish(machine, "dlna", success = false, member = member)
            throw error
        }
        }
    }

    private fun remember(key: String) {
        val now = System.nanoTime()
        lastOnline.entries.removeAll { now - it.value >= RECENT_NS }
        if (lastOnline.size >= 64) lastOnline.clear()
        lastOnline[key] = now
    }

    private suspend fun online(target: Pair<String, Int>): Boolean = runInterruptible(Dispatchers.IO) {
        try {
            Socket().use { it.connect(InetSocketAddress(target.first, target.second), 900) }
            true
        } catch (_: java.io.IOException) {
            false
        }
    }

    private companion object {
        const val RECENT_NS = 30_000_000_000L
        const val WAIT_MS = 60_000L
        const val POLL_MS = 1_500L
    }
}

/** Host and TCP port of the ContentDirectory control URL (the endpoint browsing talks to). */
internal fun dlnaWakeEndpoint(server: DlnaServer): Pair<String, Int>? = runCatching {
    val uri = URI(server.contentDirectoryUrl)
    val host = uri.host?.takeIf(String::isNotBlank) ?: return null
    val port = if (uri.port > 0) uri.port else if (uri.scheme.equals("https", true)) 443 else 80
    host to port
}.getOrNull()
