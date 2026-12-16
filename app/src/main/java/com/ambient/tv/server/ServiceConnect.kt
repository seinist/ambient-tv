package com.ambient.tv.server

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** Backoff between identity attempts while a server that just woke finishes starting. */
internal val CONNECT_RETRY_BACKOFF_MS = listOf(2_000L, 4_000L, 8_000L)

/**
 * How long a service whose machine already answers may still take to start before it counts
 * as down. Also the minimum time identity attempts are retried after the wait ended.
 */
internal const val SERVICE_START_GRACE_MS = 60_000L

/** Identity retries when no wake ran: a hiccup is retried, a real outage is not stretched. */
internal const val CONNECT_RETRY_GRACE_MS = 10_000L

/** A wake that ended this long ago still explains a service that is not up yet. */
internal const val RECENT_WAKE_MS = 5 * 60_000L

/**
 * How long a service that may not wake its machine itself waits for a sibling's wake to start.
 * On a cold start all services connect at once; the one with the MAC starts the shared wake only
 * after its own probes failed (log 2026-12-13: TVHeadend reported "unreachable" 2 s after start
 * while Plex's wake brought the machine up 50 s later).
 */
internal const val SIBLING_WAKE_GRACE_MS = 6_000L

/** An answered "not ready" (5xx, 408, 429) is typed, so no surface calls the running server unreachable. */
internal fun connectFailureCause(error: Throwable): ServerConnectionFailure? =
    com.ambient.tv.notifications.failureHttpCode(error)
        ?.takeIf { it >= 500 || it == 408 || it == 429 }
        ?.let { ServerConnectionFailure.SERVICE_NOT_READY }

internal fun connectBackoffMs(attempt: Int): Long =
    CONNECT_RETRY_BACKOFF_MS[attempt.coerceIn(0, CONNECT_RETRY_BACKOFF_MS.lastIndex)]

/**
 * Failures a starting server produces: no answer yet (connection refused/reset, timeouts) or
 * "not ready" (5xx, 408, 429). Authentication or "not found" answers are final.
 */
internal fun isTransientConnectFailure(error: Throwable): Boolean {
    var current: Throwable? = error
    var depth = 0
    while (current != null && depth++ < 8) {
        when (current) {
            is CancellationException -> return false
            is retrofit2.HttpException -> return current.code().let { it >= 500 || it == 408 || it == 429 }
            is com.ambient.tv.tvheadend.data.TvheadendHttpException -> return current.code.let { it >= 500 || it == 408 || it == 429 }
            is java.io.IOException -> return true
        }
        current = current.cause
    }
    return false
}

/**
 * Repeats [attempt] while it fails with a [transient] error and the next try still starts
 * before [deadlineMs]; the last result is returned either way.
 */
internal suspend fun <T> retryTransient(
    deadlineMs: Long,
    nowMs: () -> Long = System::currentTimeMillis,
    transient: (Throwable) -> Boolean = ::isTransientConnectFailure,
    backoffMs: (Int) -> Long = ::connectBackoffMs,
    sleep: suspend (Long) -> Unit = { delay(it) },
    attempt: suspend () -> Result<T>,
): Result<T> {
    var tries = 0
    while (true) {
        val result = attempt()
        val error = result.exceptionOrNull() ?: return result
        if (error is CancellationException) throw error
        if (!transient(error)) return result
        val wait = backoffMs(tries++)
        if (nowMs() + wait > deadlineMs) return result
        sleep(wait)
    }
}

/**
 * One connect per manager and endpoint at a time. A caller arriving while a connect to the same
 * [endpoint key][joinOrStart] runs joins it instead of waiting behind a lock for a second,
 * identical wake. A caller for a different endpoint (server switched, host edited) cancels the
 * stale run, waits until it has reset its state and then starts its own: it never adopts the
 * result of a connect to the old server. The run belongs to [scope], not to the caller: leaving
 * a screen (cancelling the caller) no longer aborts a wake half-way and leaves its "waking"
 * state behind.
 */
internal class SharedConnectRun(private val scope: CoroutineScope) {
    private val lock = Any()
    private var running: Deferred<Boolean>? = null
    private var runningKey: String? = null
    private var started = 0L

    val active: Boolean get() = synchronized(lock) { running?.isActive == true }

    /** Increments with every started run; a passive check compares it to detect a connect in between. */
    val generation: Long get() = synchronized(lock) { started }

    /** A connect runs now or was started after [generation] was read. */
    fun startedSince(generation: Long): Boolean = synchronized(lock) { running?.isActive == true || started != generation }

    suspend fun joinOrStart(key: String, block: suspend () -> Boolean): Boolean {
        val run = synchronized(lock) {
            val current = running?.takeIf { !it.isCompleted }
            if (current?.isActive == true && runningKey == key) current
            else {
                current?.cancel()
                started++
                runningKey = key
                scope.async {
                    // The stale run resets its own in-flight state on cancel; let it finish first.
                    current?.join()
                    block()
                }.also { running = it }
            }
        }
        return try {
            run.await()
        } catch (cancelled: CancellationException) {
            // Our own cancellation propagates; a run superseded by another endpoint is not a success.
            currentCoroutineContext().ensureActive()
            false
        }
    }

    /** Stops the running connect (its state is reset by the connect itself). */
    fun cancel() = synchronized(lock) { running?.cancel() }
}

/**
 * The state to fall back to when a connect is cancelled: the last settled state from before it,
 * never a "waking"/"checking" state nothing would ever end.
 */
internal fun settledStateAfterCancel(before: ServerConnectionState, paused: Boolean = false): ServerConnectionState =
    if (paused) ServerConnectionState.Offline else when (before) {
    ServerConnectionState.NotConfigured, ServerConnectionState.Offline, ServerConnectionState.WakeTimedOut,
    is ServerConnectionState.Online, is ServerConnectionState.Error -> before
    else -> ServerConnectionState.Offline
}

/** Whether [state] is one a cancelled connect must not leave behind. */
internal fun isInFlightConnectState(state: ServerConnectionState): Boolean = when (state) {
    ServerConnectionState.Checking, ServerConnectionState.SendingWakePacket, ServerConnectionState.Connecting,
    is ServerConnectionState.Waking -> true
    else -> false
}

/** How a [waitForService] ended. [failure] null: go on and request the identity until [identityDeadlineMs]. */
internal data class ServiceWaitResult(
    val failure: ServerConnectionState?,
    val identityDeadlineMs: Long,
    /** A wake or a "service starting" wait ran (identity answers may still be transient). */
    val waited: Boolean,
)

/**
 * Before a connection manager asks for its identity: is the service itself up, and if not,
 * wake its machine and/or wait until the service answers its own health request.
 *
 *  - service answers: connect right away;
 *  - machine down: wake it (when [canWake]) and wait for the service, not just for any port;
 *  - machine up but service not (yet): when the machine just woke ([hostHealth] was OFFLINE or
 *    a magic packet went out recently) the service is still starting, so wait for it without
 *    sending packets ("machine awake, service starting"); otherwise it is simply down and the
 *    identity request reports why.
 */
internal suspend fun waitForService(
    serviceReady: suspend () -> Boolean,
    machineAwake: suspend () -> Boolean,
    hostHealth: () -> com.ambient.tv.connectivity.HostHealth,
    canWake: Boolean,
    send: suspend (attempt: Int) -> Unit,
    retries: Int,
    windowMs: Long,
    pollMs: Long,
    setState: (ServerConnectionState) -> Unit,
    lastWakeAtMs: () -> Long = { com.ambient.tv.wol.WolManager.lastWakeBurstAtMs },
    nowMs: () -> Long = System::currentTimeMillis,
    /** The machine answered after a wake: stops pending follow-up bursts. */
    onAnswered: () -> Unit = {},
    /** A private server outside this device's networks (no tunnel): offline without any probe. */
    unreachableFromHere: Boolean = false,
    /**
     * The shared machine key and wake registry: with both, a machine is woken once for all its
     * services ([MachineWakeRegistry]); a service that may not wake itself joins a running wake.
     */
    machine: String? = null,
    sessions: com.ambient.tv.wol.MachineWakeRegistry? = null,
    /** See [SIBLING_WAKE_GRACE_MS]; 0 = do not wait for a sibling's wake. */
    siblingWakeGraceMs: Long = SIBLING_WAKE_GRACE_MS,
    /**
     * This machine was seen offline and answers again a moment ago (machine-specific evidence,
     * also after the app restarted itself mid-wake): its services may still be starting.
     */
    hostRecovered: () -> Boolean = { false },
): ServiceWaitResult {
    val bundled = machine != null && sessions != null
    // Another service or a button is already waking this machine: wait for it like the others.
    var joinable = bundled && sessions.isWaking(machine)
    // "Home network only" is a guess from this device's routes; a machine that answered a probe
    // (e.g. through a VPN app) is reachable, so the service is asked after all (log 2026-12-04).
    if (unreachableFromHere && !canWake && !joinable &&
        hostHealth() != com.ambient.tv.connectivity.HostHealth.ONLINE
    ) return ServiceWaitResult(ServerConnectionState.Offline, 0L, waited = false)
    val hostWasOffline = hostHealth() == com.ambient.tv.connectivity.HostHealth.OFFLINE
    if (serviceReady()) return ServiceWaitResult(null, nowMs() + CONNECT_RETRY_GRACE_MS, waited = false)
    var machineUp = machineAwake()
    if (!machineUp && !canWake && bundled && !sessions.isWaking(machine) && siblingWakeGraceMs > 0) {
        // A sibling service with the MAC may be about to start the machine's wake: join it
        // instead of reporting this service unreachable a few seconds into the start. A sibling
        // may also find the machine already up (no wake needed): that ends the wait as well
        // (log 2026-12-16: TVHeadend reported "no connection" 5 s after Plex reached the machine).
        val until = nowMs() + siblingWakeGraceMs
        while (!sessions.isWaking(machine) && hostHealth() != com.ambient.tv.connectivity.HostHealth.ONLINE &&
            nowMs() < until) kotlinx.coroutines.delay(minOf(pollMs, 250L))
        if (sessions.isWaking(machine)) {
            com.ambient.tv.diagnostics.DiagnosticLog.info("connect", "joins the wake of $machine started by another service")
        } else if (hostHealth() == com.ambient.tv.connectivity.HostHealth.ONLINE) {
            com.ambient.tv.diagnostics.DiagnosticLog.info("connect", "$machine answered meanwhile; waiting for the service")
            machineUp = true
        }
    }
    joinable = bundled && sessions.isWaking(machine)
    if (!machineUp && !canWake && !joinable)
        return ServiceWaitResult(ServerConnectionState.Offline, 0L, waited = false)
    val recovered = machineUp && hostRecovered()
    // Only a machine this device can wake (MAC set) gets the wake countdown. Without a MAC
    // an awake machine is connected to at once; a slow service start is covered by the
    // connect retry instead of a "waking" wait for a wake that was never sent.
    val recentlyWoken = (canWake || joinable) &&
        (joinable || hostWasOffline || recovered || nowMs() - lastWakeAtMs() in 0 until RECENT_WAKE_MS)
    // A machine that just came back without a wake from here: no countdown, but the identity
    // request outlasts a service start (503, refused) instead of failing after 10 s.
    if (machineUp && !recentlyWoken) return ServiceWaitResult(null,
        nowMs() + if (recovered) SERVICE_START_GRACE_MS else CONNECT_RETRY_GRACE_MS, waited = recovered)
    if (bundled && !machineUp) return waitForBundledWake(
        machine = machine, sessions = sessions, canWake = canWake, serviceReady = serviceReady,
        machineAwake = machineAwake, send = send, retries = retries, windowMs = windowMs, pollMs = pollMs,
        setState = setState, nowMs = nowMs, onAnswered = onAnswered,
    )

    val window = if (machineUp) SERVICE_START_GRACE_MS else windowMs
    val budgetMs = if (machineUp) window else com.ambient.tv.wol.wakeBudgetMs(retries, windowMs)
    val started = nowMs()
    var awake = machineUp
    // A private server outside every local network cannot be woken from here: stop at once
    // instead of counting the whole wake budget down (the notice says why).
    val ready = try { com.ambient.tv.wol.awaitServiceAfterWake(
        retries = retries,
        windowMs = window,
        pollMs = pollMs,
        serviceReady = serviceReady,
        machineAwake = machineAwake,
        send = send,
        sendPackets = !machineUp,
        nowMs = nowMs,
        onAnswered = onAnswered,
        onProgress = { progress ->
            when (progress) {
                is com.ambient.tv.wol.ServiceWakeProgress.Sending -> setState(ServerConnectionState.SendingWakePacket)
                is com.ambient.tv.wol.ServiceWakeProgress.Waiting -> {
                    awake = progress.machineAwake
                    setState(ServerConnectionState.Waking(
                        elapsedSeconds = progress.elapsedSeconds,
                        totalSeconds = (budgetMs / 1000).toInt(),
                        packetsSent = progress.packetsSent,
                        packets = progress.packets,
                        windowSeconds = if (progress.packets > 0) (window / 1000).toInt() else 0,
                        serviceStarting = progress.machineAwake,
                    ))
                }
            }
        },
    ) } catch (_: com.ambient.tv.wol.WolNotOnLocalNetworkException) {
        return ServiceWaitResult(ServerConnectionState.Offline, 0L, waited = false)
    }
    return when {
        ready -> ServiceWaitResult(null, maxOf(started + budgetMs, nowMs() + CONNECT_RETRY_GRACE_MS), waited = true)
        !awake -> ServiceWaitResult(ServerConnectionState.WakeTimedOut, 0L, waited = true)
        // The machine woke but the service never answered: one identity request says why.
        else -> ServiceWaitResult(null, nowMs(), waited = true)
    }
}

/**
 * The machine is down: join its running wake or start the one shared wake for all its services,
 * then wait until this service answers. Packets go out once per machine, however many services
 * wait; each service only follows the shared progress and then checks its own health request.
 */
private suspend fun waitForBundledWake(
    machine: String,
    sessions: com.ambient.tv.wol.MachineWakeRegistry,
    canWake: Boolean,
    serviceReady: suspend () -> Boolean,
    machineAwake: suspend () -> Boolean,
    send: suspend (attempt: Int) -> Unit,
    retries: Int,
    windowMs: Long,
    pollMs: Long,
    setState: (ServerConnectionState) -> Unit,
    nowMs: () -> Long,
    onAnswered: () -> Unit,
): ServiceWaitResult {
    val budgetMs = com.ambient.tv.wol.wakeBudgetMs(retries, windowMs)
    val session = sessions.current(machine) ?: if (canWake) sessions.start(machine, budgetMs) { report ->
        val cycles = com.ambient.tv.wol.wakeCycles(retries)
        val awake = com.ambient.tv.wol.wakeWithRetries(
            retries = retries,
            windowMs = windowMs,
            pollMs = pollMs,
            send = send,
            reachable = machineAwake,
            nowMs = nowMs,
            onSent = { attempt, _ -> report(attempt + 1, cycles, windowMs) },
            onAnswered = onAnswered,
        )
        if (awake) com.ambient.tv.wol.MachineWakeResult.AWAKE else com.ambient.tv.wol.MachineWakeResult.TIMED_OUT
    } else null
    session ?: return ServiceWaitResult(ServerConnectionState.Offline, 0L, waited = false)
    val waitStarted = nowMs()
    fun waking(serviceStarting: Boolean) {
        val progress = sessions.progress.value[machine]
        val started = progress?.startedAtMs ?: waitStarted
        val budget = progress?.budgetMs ?: budgetMs
        setState(ServerConnectionState.Waking(
            elapsedSeconds = ((nowMs() - started) / 1000).toInt().coerceAtLeast(0),
            totalSeconds = (budget / 1000).toInt(),
            packetsSent = progress?.packetsSent ?: 0,
            packets = progress?.packets ?: 0,
            windowSeconds = ((progress?.windowMs ?: 0L) / 1000).toInt(),
            serviceStarting = serviceStarting,
        ))
    }
    setState(ServerConnectionState.SendingWakePacket)
    val result = kotlinx.coroutines.coroutineScope {
        val ticker = launch {
            while (true) {
                waking(serviceStarting = false)
                delay(pollMs)
            }
        }
        try { sessions.await(session) } finally { ticker.cancel() }
    }
    when (result) {
        com.ambient.tv.wol.MachineWakeResult.UNREACHABLE ->
            return ServiceWaitResult(ServerConnectionState.Offline, 0L, waited = false)
        com.ambient.tv.wol.MachineWakeResult.TIMED_OUT ->
            // A wake cancelled by the user or one that saw no answer: the machine still sleeps.
            return if (machineAwake()) ServiceWaitResult(null, nowMs(), waited = true)
            else ServiceWaitResult(ServerConnectionState.WakeTimedOut, 0L, waited = true)
        com.ambient.tv.wol.MachineWakeResult.AWAKE -> Unit
    }
    // The machine answers: only this service may still be starting.
    val serviceStarted = nowMs()
    val ready = com.ambient.tv.wol.awaitServiceAfterWake(
        retries = 0,
        windowMs = SERVICE_START_GRACE_MS,
        pollMs = pollMs,
        serviceReady = serviceReady,
        machineAwake = { true },
        send = {},
        sendPackets = false,
        nowMs = nowMs,
        onProgress = { progress ->
            if (progress is com.ambient.tv.wol.ServiceWakeProgress.Waiting) setState(ServerConnectionState.Waking(
                elapsedSeconds = ((nowMs() - waitStarted) / 1000).toInt(),
                totalSeconds = ((budgetMs + SERVICE_START_GRACE_MS) / 1000).toInt(),
                serviceStarting = true,
            ))
        },
    )
    return if (ready) ServiceWaitResult(null, maxOf(serviceStarted + SERVICE_START_GRACE_MS, nowMs() + CONNECT_RETRY_GRACE_MS), waited = true)
    // The machine woke but the service never answered: one identity request says why.
    else ServiceWaitResult(null, nowMs(), waited = true)
}

/** Runs [block] and calls [onWaking] whenever [state] shows a wake meanwhile (also for a joined run). */
internal suspend fun <T> watchWaking(
    state: kotlinx.coroutines.flow.StateFlow<ServerConnectionState>,
    onWaking: (() -> Unit)?,
    block: suspend () -> T,
): T = kotlinx.coroutines.coroutineScope {
    val watcher = onWaking?.let { callback ->
        launch {
            state.collect { if (it == ServerConnectionState.SendingWakePacket || it is ServerConnectionState.Waking) callback() }
        }
    }
    try { block() } finally { watcher?.cancel() }
}
