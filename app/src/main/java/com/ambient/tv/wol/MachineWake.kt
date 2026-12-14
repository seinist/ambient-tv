package com.ambient.tv.wol

import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.R
import com.ambient.tv.notifications.AppNotice
import com.ambient.tv.notifications.AppNotifications
import com.ambient.tv.notifications.ConnectivityDependency
import com.ambient.tv.notifications.NoticeKind
import com.ambient.tv.notifications.NoticePhase
import com.ambient.tv.notifications.sanitizeFailureDetail
import com.ambient.tv.notifications.WakeNoticeTracker
import com.ambient.tv.notifications.WakeNotices
import com.ambient.tv.notifications.withCancellableWake
import com.ambient.tv.vpn.WireGuardRouteController
import java.net.InetSocketAddress
import java.net.Socket
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runInterruptible

/** One manual wake press: who pressed it and how to reach that service afterwards. */
data class ManualWakeRequest(
    val system: String,
    val member: String = system,
    val subject: String?,
    val host: String?,
    val mac: String?,
    val probePort: Int?,
    val broadcast: String = "255.255.255.255",
    val wolPort: Int = 9,
    val wireGuardHost: String? = null,
)

/**
 * Manual wake of a whole machine: resolves the shared machine key, opens the machine's single
 * wake card (a second press while it is waking does nothing), sends one burst per distinct MAC
 * of the machine and keeps the card until the pressed service answers or the wait ends.
 */
class ManualWakeCoordinator(
    private val notices: WakeNoticeTracker,
    private val group: (system: String, host: String?, mac: String?) -> Pair<String, List<String>>,
    private val send: suspend (mac: String, broadcast: String, port: Int, wireGuardHost: String?, retry: Boolean) -> Result<Unit>,
    private val reachable: suspend (host: String, port: Int) -> Boolean,
    private val retries: () -> Int = { 0 },
    /** Wake cycles of one machine (its own wait); defaults to [retries]. */
    private val retriesFor: (machine: String) -> Int = { retries() },
    private val windowMs: Long = 60_000L,
    private val pollMs: Long = 2_500L,
    /** The machine answered: stop pending follow-up bursts of its NICs. */
    private val answered: (macs: List<String>) -> Unit = {},
) {
    enum class Outcome { AWAKE, FAILED, ALREADY_WAKING, NO_MAC }

    suspend fun wake(
        request: ManualWakeRequest,
        stillCurrent: () -> Boolean = { true },
        alreadyAwake: suspend () -> Boolean = { false },
    ): Outcome {
        suspend fun ensureCurrent() {
            currentCoroutineContext().ensureActive()
            if (!stillCurrent()) throw kotlinx.coroutines.CancellationException("Offline retry changed")
        }
        ensureCurrent()
        val (machine, macs) = group(request.system, request.host, request.mac)
        if (macs.isEmpty()) return Outcome.NO_MAC
        if (!notices.tryBegin(machine, request.system, request.subject, request.member)) return Outcome.ALREADY_WAKING
        val own = canonicalWolMacKey(request.mac)
        try {
            // Retry actions may have waited for a VPN route since their initial probe. Check
            // again immediately before the first burst; explicit Settings wake keeps its intent.
            val awake = alreadyAwake()
            ensureCurrent()
            if (awake) {
                answered(macs)
                notices.finish(machine, request.system, success = true, member = request.member)
                return Outcome.AWAKE
            }
            val host = request.host?.let(::normalizeWakeGroupHost)
            val port = request.probePort?.takeIf { it in 1..65535 }
            // One burst per NIC of the machine; WolManager coalesces equal MACs across callers.
            suspend fun burst(retry: Boolean) {
                val results = macs.map { mac ->
                    ensureCurrent()
                    if (mac == own) send(mac, request.broadcast, request.wolPort, request.wireGuardHost, retry)
                    else send(mac, "255.255.255.255", 9, null, retry)
                }
                if (results.none { it.isSuccess }) results.first().getOrThrow()
            }
            val ok = if (host == null || port == null) {
                // Nothing to probe: a sent burst is the result.
                burst(retry = false)
                currentCoroutineContext().ensureActive()
                com.ambient.tv.diagnostics.DiagnosticLog.info("wake", "$machine: magic packet burst sent (${request.system}, no probe)")
                notices.sent(machine, 0, 1, 0L)
                true
            } else wakeWithRetries(
                retries = retriesFor(machine),
                windowMs = windowMs,
                pollMs = pollMs,
                send = { attempt -> burst(retry = attempt > 0) },
                // A sibling port is sufficient to stop WOL; the caller then checks its own
                // service. This also keeps retry cancellation/endpoint guards live while waiting.
                reachable = { alreadyAwake() || reachable(host, port) },
                onAnswered = { answered(macs) },
                onSent = { attempt, attempts ->
                    currentCoroutineContext().ensureActive()
                    com.ambient.tv.diagnostics.DiagnosticLog.info("wake",
                        "$machine: magic packet burst ${attempt + 1}/$attempts sent (${request.system})")
                    notices.sent(machine, attempt, attempts, windowMs)
                },
            )
            currentCoroutineContext().ensureActive()
            com.ambient.tv.diagnostics.DiagnosticLog.info("wake", "$machine: ${if (ok) "answered" else "no answer within the wake window"}")
            notices.finish(machine, request.system, success = ok, member = request.member)
            return if (ok) Outcome.AWAKE else Outcome.FAILED
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            com.ambient.tv.diagnostics.DiagnosticLog.info("wake", "$machine: wake cancelled (${request.system})")
            notices.cancel(machine, request.system, request.member)
            throw cancelled
        } catch (error: Exception) {
            notices.finish(machine, request.system, success = false, member = request.member)
            return Outcome.FAILED
        }
    }
}

/** Wait after each manual burst; the same window as a service connect's wake. */
private const val MANUAL_WAKE_WINDOW_MS = 60_000L

/** App-scoped manual wake: survives leaving the Settings page while the machine boots. */
@Singleton
class MachineWake @Inject constructor(
    private val wolManager: WolManager,
    private val machines: WakeMachines,
    private val preferences: AppPreferences,
    private val wireGuardRoute: WireGuardRouteController,
    private val hosts: com.ambient.tv.connectivity.HostConnectivity,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val jobs = mutableMapOf<String, Deferred<ManualWakeCoordinator.Outcome>>()
    private val lastRequests = linkedMapOf<String, ManualWakeRequest>()

    /** Bounded, process-local endpoint data; no credentials and no Activity references. */
    fun retryRequests(): Map<String, ManualWakeRequest> = synchronized(lock) { lastRequests.toMap() }

    private val coordinator = ManualWakeCoordinator(
        notices = WakeNotices,
        group = machines::groupFor,
        send = { mac, broadcast, port, wireGuardHost, retry ->
            wolManager.sendWakeBurst(mac, broadcast, port, wireGuardHost = wireGuardHost, retry = retry)
        },
        reachable = { host, port ->
            val check = com.ambient.tv.connectivity.matchingHostEndpoint(hosts.endpoints(), host, port)
                ?.let { hosts.begin(it.system) }
            runInterruptible(Dispatchers.IO) {
                try { Socket().use { it.connect(InetSocketAddress(host, port), 900) }; true } catch (_: java.io.IOException) { false }
            }.also { reachable ->
                // A successful Settings/manual wake also ends the cancelled outage. Merely
                // sending packets (without an answering endpoint) is not recovery evidence.
                if (reachable) hosts.online(check)
            }
        },
        retries = { preferences.wolRetryCount },
        retriesFor = preferences::wolRetryCountFor,
        answered = { macs -> macs.forEach(wolManager::machineAnswered) },
    )

    fun machineKey(system: String, host: String?, mac: String?): String =
        machines.keyFor(system, host, mac)

    /** Fire-and-forget: progress and result appear on the machine's shared wake card. */
    fun wake(request: ManualWakeRequest) { enqueue(request) }

    /** Keep one retry operation alive until the shared manual wake has actually finished. */
    suspend fun wakeAndAwait(
        request: ManualWakeRequest,
        recoveryInProgress: () -> Boolean = { false },
        stillCurrent: () -> Boolean = { true },
        alreadyAwake: suspend () -> Boolean,
    ): ManualWakeCoordinator.Outcome {
        currentCoroutineContext().ensureActive()
        return enqueue(request, alreadyAwake, recoveryInProgress, stillCurrent)?.await()
            ?: ManualWakeCoordinator.Outcome.ALREADY_WAKING
    }

    private fun enqueue(
        request: ManualWakeRequest,
        alreadyAwake: (suspend () -> Boolean)? = null,
        recoveryInProgress: () -> Boolean = { false },
        stillCurrent: () -> Boolean = { true },
    ): Deferred<ManualWakeCoordinator.Outcome>? {
        val machine = machines.keyFor(request.system, request.host, request.mac)
        val job = synchronized(lock) {
            val previous = jobs[machine]
            if (previous != null && !previous.isCompleted && !previous.isCancelled) return previous
            if (WakeNotices.isWaking(machine)) return null
            lastRequests.remove(machine)
            lastRequests[machine] = request
            while (lastRequests.size > 32) lastRequests.remove(lastRequests.keys.first())
            scope.async(start = CoroutineStart.LAZY) {
                withCancellableWake(machine) {
                    // A quick retry cannot be overwritten by the previous attempt's cleanup.
                    previous?.join()
                    if (!stillCurrent()) throw kotlinx.coroutines.CancellationException("Offline retry changed")
                    var coordinated = false
                    fun report(phase: NoticePhase, message: Int, blockedBy: ConnectivityDependency? = null,
                        cancelled: Boolean = false, args: List<String> = emptyList()) = AppNotifications.post(AppNotice(
                        key = WakeNotices.noticeKey(machine), message = message, systems = listOf(request.system),
                        subject = request.subject, phase = phase, kind = NoticeKind.WAKE,
                        machine = machine, blockedBy = blockedBy, cancelled = cancelled, args = args,
                    ))
                    try {
                        val vpnHost = request.wireGuardHost?.takeIf(String::isNotBlank)
                        // Retry already has a busy action. Announce waking only if it is
                        // actually needed; a concurrent service connect owns its own feedback.
                        if (alreadyAwake == null) report(NoticePhase.WORKING, R.string.notice_connecting,
                            ConnectivityDependency.VPN.takeIf { vpnHost != null })
                        if (vpnHost != null) {
                            val activation = wireGuardRoute.ensureForWakeHost(vpnHost)
                            if (activation.isFailure) {
                                val reason = activation.exceptionOrNull()?.message?.let(::sanitizeFailureDetail)?.takeIf(String::isNotBlank)
                                report(NoticePhase.ERROR,
                                    if (reason != null) R.string.notice_vpn_failed_reason else R.string.notice_vpn_failed,
                                    ConnectivityDependency.VPN, args = listOfNotNull(reason))
                                return@withCancellableWake ManualWakeCoordinator.Outcome.FAILED
                            }
                        }
                        currentCoroutineContext().ensureActive()
                        val awake = alreadyAwake?.invoke() == true
                        currentCoroutineContext().ensureActive()
                        if (!awake && recoveryInProgress())
                            return@withCancellableWake ManualWakeCoordinator.Outcome.ALREADY_WAKING
                        if (!awake && !request.mac.isNullOrBlank() && !wolManager.wakePossible(request.mac,
                                request.host?.takeIf(String::isNotBlank), request.wireGuardHost, request.broadcast)) {
                            val outside = wolManager.serverUnreachableFromHere(request.host, request.wireGuardHost)
                            // wol_not_local_network names the server; without it the text could not be formatted.
                            report(NoticePhase.ERROR,
                                if (outside) R.string.wol_not_local_network else R.string.wol_network_unavailable,
                                args = if (outside) listOf(request.subject?.takeIf(String::isNotBlank)
                                    ?: request.host?.takeIf(String::isNotBlank) ?: request.system) else emptyList())
                            return@withCancellableWake ManualWakeCoordinator.Outcome.FAILED
                        }
                        currentCoroutineContext().ensureActive()
                        if (!stillCurrent()) throw kotlinx.coroutines.CancellationException("Offline retry changed")
                        coordinated = true
                        var initialProbe = true
                        val registry = MachineWakeSessions.registry
                        val running = registry.current(machine)
                        val outcome = if (running != null) {
                            // A service connect (or another button) already wakes this machine:
                            // one wake per machine, so this press shares its result.
                            if (registry.await(running) == MachineWakeResult.AWAKE) ManualWakeCoordinator.Outcome.AWAKE
                            else ManualWakeCoordinator.Outcome.FAILED
                        } else {
                            var own: ManualWakeCoordinator.Outcome? = null
                            val session = registry.start(machine,
                                wakeBudgetMs(preferences.wolRetryCountFor(machine), MANUAL_WAKE_WINDOW_MS), manual = true) { _ ->
                                val result = coordinator.wake(request, stillCurrent) {
                                    if (initialProbe) {
                                        initialProbe = false
                                        awake
                                    } else alreadyAwake?.invoke() == true
                                }
                                own = result
                                if (result == ManualWakeCoordinator.Outcome.AWAKE) MachineWakeResult.AWAKE
                                else MachineWakeResult.TIMED_OUT
                            }
                            val shared = try {
                                registry.await(session)
                            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                                // This press was cancelled: its packets and wait stop as well.
                                session.cancel()
                                throw cancelled
                            }
                            own ?: if (shared == MachineWakeResult.AWAKE) ManualWakeCoordinator.Outcome.AWAKE
                                else ManualWakeCoordinator.Outcome.FAILED
                        }
                        when (outcome) {
                            ManualWakeCoordinator.Outcome.NO_MAC ->
                                report(NoticePhase.ERROR, R.string.notice_wake_failed)
                            else -> Unit
                        }
                        outcome
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        if (!coordinated) report(NoticePhase.INFO, R.string.notice_wake_cancelled, cancelled = true)
                        throw cancelled
                    } catch (_: Exception) {
                        if (!currentCoroutineContext().isActive) {
                            if (!coordinated) report(NoticePhase.INFO, R.string.notice_wake_cancelled, cancelled = true)
                            currentCoroutineContext().ensureActive()
                        }
                        report(NoticePhase.ERROR, R.string.notice_wake_failed)
                        ManualWakeCoordinator.Outcome.FAILED
                    }
                }
            }.also { jobs[machine] = it }
        }
        job.invokeOnCompletion { synchronized(lock) { if (jobs[machine] === job) jobs.remove(machine) } }
        job.start()
        return job
    }
}
