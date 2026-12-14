package com.ambient.tv.wol

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** How one bundled machine wake ended. */
enum class MachineWakeResult { AWAKE, TIMED_OUT, UNREACHABLE }

/** Progress of one machine wake, shared by every service and button that waits for it. */
data class MachineWakeProgress(
    val machine: String,
    val startedAtMs: Long,
    val budgetMs: Long,
    val packetsSent: Int = 0,
    val packets: Int = 0,
    val windowMs: Long = 0L,
    /** Started by a button (panel, settings, detail), not by a service connect. */
    val manual: Boolean = false,
)

/**
 * One wake per physical machine. Plex, Jellyfin, TVHeadend and a NAS share on the same server
 * join the first wake instead of each running its own packet bursts, countdown and retries. A
 * service whose own automatic wake is off still waits for a wake that another service started.
 * The wake belongs to [scope], not to the caller: leaving a screen never stops it half-way;
 * [cancel] does.
 */
internal class MachineWakeRegistry(
    private val scope: CoroutineScope,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private val lock = Any()
    private val sessions = mutableMapOf<String, Deferred<MachineWakeResult>>()
    private val mutableProgress = MutableStateFlow<Map<String, MachineWakeProgress>>(emptyMap())
    val progress: StateFlow<Map<String, MachineWakeProgress>> = mutableProgress.asStateFlow()

    fun isWaking(machine: String): Boolean = current(machine) != null

    fun current(machine: String): Deferred<MachineWakeResult>? =
        synchronized(lock) { sessions[machine]?.takeIf { it.isActive } }

    /**
     * Starts [wake] for [machine], or returns the wake that already runs for it. [wake] reports
     * each burst (sent, of at most, wait after each) through its argument.
     */
    fun start(
        machine: String,
        budgetMs: Long,
        manual: Boolean = false,
        wake: suspend (report: (packetsSent: Int, packets: Int, windowMs: Long) -> Unit) -> MachineWakeResult,
    ): Deferred<MachineWakeResult> = synchronized(lock) {
        sessions[machine]?.takeIf { it.isActive } ?: launchSession(machine, budgetMs, manual, wake)
    }

    /** Caller holds [lock]. */
    private fun launchSession(
        machine: String,
        budgetMs: Long,
        manual: Boolean,
        wake: suspend (report: (packetsSent: Int, packets: Int, windowMs: Long) -> Unit) -> MachineWakeResult,
    ): Deferred<MachineWakeResult> {
        mutableProgress.update { it + (machine to MachineWakeProgress(machine, nowMs(), budgetMs, manual = manual)) }
        val session = scope.async(start = CoroutineStart.LAZY) {
            try {
                wake { sent, total, window ->
                    mutableProgress.update { current ->
                        val entry = current[machine] ?: return@update current
                        current + (machine to entry.copy(packetsSent = sent, packets = total, windowMs = window))
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: WolNotOnLocalNetworkException) {
                MachineWakeResult.UNREACHABLE
            } catch (error: Exception) {
                com.ambient.tv.diagnostics.DiagnosticLog.warn("wake", "$machine: wake failed: ${error.message}")
                MachineWakeResult.TIMED_OUT
            }
        }
        sessions[machine] = session
        session.invokeOnCompletion {
            synchronized(lock) {
                if (sessions[machine] === session) {
                    sessions.remove(machine)
                    mutableProgress.update { it - machine }
                }
            }
        }
        session.start()
        return session
    }

    /**
     * Waits for the wake of [machine]; null when none runs. A cancelled wake counts as not awake
     * unless the caller itself was cancelled.
     */
    suspend fun join(machine: String): MachineWakeResult? {
        val session = current(machine) ?: return null
        return await(session)
    }

    suspend fun await(session: Deferred<MachineWakeResult>): MachineWakeResult = try {
        session.await()
    } catch (cancelled: CancellationException) {
        currentCoroutineContext().ensureActive()
        MachineWakeResult.TIMED_OUT
    }

    fun cancel(machine: String): Boolean {
        val session = synchronized(lock) { sessions[machine]?.takeIf { it.isActive } } ?: return false
        session.cancel()
        return true
    }

    fun cancelAll() {
        synchronized(lock) { sessions.values.toList() }.forEach { it.cancel() }
    }
}

/** App-wide registry; see [MachineWakeRegistry]. */
object MachineWakeSessions {
    internal val registry = MachineWakeRegistry(CoroutineScope(SupervisorJob() + Dispatchers.IO))
    val progress: StateFlow<Map<String, MachineWakeProgress>> get() = registry.progress
    fun isWaking(machine: String): Boolean = registry.isWaking(machine)
    fun cancel(machine: String): Boolean = registry.cancel(machine)
    fun cancelAll() = registry.cancelAll()
}
