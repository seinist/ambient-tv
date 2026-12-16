package com.ambient.tv.server

import com.ambient.tv.connectivity.HostHealth
import com.ambient.tv.domain.model.PlexServerIdentity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response

class ServiceConnectTest {
    private fun http(code: Int) = retrofit2.HttpException(Response.error<Any>(code, "".toResponseBody()))
    private val online = ServerConnectionState.Online(PlexServerIdentity(machineIdentifier = "m", version = "1", claimed = true))

    @Test
    fun `starting server errors are transient, login and not found are final`() {
        assertTrue(isTransientConnectFailure(http(503)))
        assertTrue(isTransientConnectFailure(http(500)))
        assertTrue(isTransientConnectFailure(http(429)))
        assertTrue(isTransientConnectFailure(java.net.ConnectException("refused")))
        assertTrue(isTransientConnectFailure(java.net.SocketTimeoutException()))
        assertTrue(isTransientConnectFailure(RuntimeException(java.io.IOException("wrapped"))))
        assertTrue(isTransientConnectFailure(com.ambient.tv.tvheadend.data.TvheadendHttpException(502, "bad gateway")))
        assertFalse(isTransientConnectFailure(http(401)))
        assertFalse(isTransientConnectFailure(http(404)))
        assertFalse(isTransientConnectFailure(IllegalStateException("not configured")))
        assertFalse(isTransientConnectFailure(kotlinx.coroutines.CancellationException()))
    }

    @Test
    fun `identity is retried after a 503 until it answers`() = runBlocking {
        var now = 0L
        val sleeps = mutableListOf<Long>()
        var calls = 0
        val result = retryTransient(deadlineMs = 60_000L, nowMs = { now }, sleep = { sleeps += it; now += it }) {
            if (++calls < 4) Result.failure(http(503)) else Result.success("identity")
        }
        assertEquals("identity", result.getOrNull())
        assertEquals(listOf(2_000L, 4_000L, 8_000L), sleeps)
    }

    @Test
    fun `identity retries stop at the deadline and report the last error`() = runBlocking {
        var now = 0L
        var calls = 0
        val result = retryTransient<String>(deadlineMs = 10_000L, nowMs = { now }, sleep = { now += it }) {
            calls++; Result.failure(http(503))
        }
        assertTrue(result.isFailure)
        // 0 s, 2 s, 6 s; the next (14 s) would pass the deadline.
        assertEquals(3, calls)
    }

    @Test
    fun `a final error is not retried`() = runBlocking {
        var calls = 0
        val result = retryTransient<String>(deadlineMs = Long.MAX_VALUE, sleep = {}) { calls++; Result.failure(http(401)) }
        assertTrue(result.isFailure)
        assertEquals(1, calls)
    }

    @Test
    fun `callers join one running connect and it survives a cancelled caller`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val run = SharedConnectRun(scope)
        val gate = CompletableDeferred<Unit>()
        var started = 0
        val first = async(Dispatchers.Default) { run.joinOrStart("a") { started++; gate.await(); true } }
        while (!run.active) kotlinx.coroutines.delay(1)
        val second = async(Dispatchers.Default) { run.joinOrStart("a") { started++; true } }
        kotlinx.coroutines.delay(20)
        first.cancel()
        assertTrue(run.active)
        gate.complete(Unit)
        assertTrue(withTimeout(5_000) { second.await() })
        assertEquals(1, started)
    }

    @Test
    fun `a connect for another endpoint cancels the stale run and starts its own`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val run = SharedConnectRun(scope)
        val order = java.util.Collections.synchronizedList(mutableListOf<String>())
        val stale = async(Dispatchers.Default) {
            run.joinOrStart("old") {
                order += "old-start"
                try { kotlinx.coroutines.awaitCancellation() } finally { order += "old-reset" }
            }
        }
        while (!run.active) kotlinx.coroutines.delay(1)
        val generation = run.generation
        val fresh = async(Dispatchers.Default) { run.joinOrStart("new") { order += "new-start"; true } }
        assertTrue(withTimeout(5_000) { fresh.await() })
        // The superseded caller gets no success from the old server.
        assertFalse(withTimeout(5_000) { stale.await() })
        // The stale run finished its reset before the new run touched the state.
        assertEquals(listOf("old-start", "old-reset", "new-start"), order.toList())
        assertTrue(run.startedSince(generation))
    }

    @Test
    fun `the same endpoint joins and a passive check sees no connect in between`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val run = SharedConnectRun(scope)
        val generation = run.generation
        assertFalse(run.startedSince(generation))
        assertTrue(run.joinOrStart("a") { true })
        // A connect that ran (and finished) during a background check still counts.
        assertTrue(run.startedSince(generation))
        assertFalse(run.startedSince(run.generation))
    }

    @Test
    fun `a cancelled caller still propagates its own cancellation`(): Unit = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val run = SharedConnectRun(scope)
        val gate = CompletableDeferred<Unit>()
        val caller = async(Dispatchers.Default) { run.joinOrStart("a") { gate.await(); true } }
        while (!run.active) kotlinx.coroutines.delay(1)
        caller.cancel()
        assertTrue(runCatching { caller.await() }.exceptionOrNull() is kotlinx.coroutines.CancellationException)
        gate.complete(Unit)
    }

    @Test
    fun `a cancelled connect never leaves a waking state behind`() {
        assertEquals(ServerConnectionState.Offline, settledStateAfterCancel(ServerConnectionState.Checking))
        assertEquals(ServerConnectionState.Offline, settledStateAfterCancel(ServerConnectionState.Waking(3, 60)))
        assertEquals(online, settledStateAfterCancel(online))
        assertEquals(ServerConnectionState.WakeTimedOut, settledStateAfterCancel(ServerConnectionState.WakeTimedOut))
        assertTrue(isInFlightConnectState(ServerConnectionState.SendingWakePacket))
        assertTrue(isInFlightConnectState(ServerConnectionState.Waking(1, 60)))
        assertFalse(isInFlightConnectState(online))
    }

    private class Clock { var now = 100_000_000L; fun read(): Long { now += 1_000L; return now } }

    @Test
    fun `a running service connects at once`() = runBlocking {
        val states = mutableListOf<ServerConnectionState>()
        val result = waitForService({ true }, { error("not asked") }, { HostHealth.UNKNOWN }, canWake = true, send = { error("no wake") },
            retries = 2, windowMs = 10_000L, pollMs = 1L, setState = { states += it })
        assertNull(result.failure)
        assertFalse(result.waited)
        assertTrue(states.isEmpty())
    }

    @Test
    fun `a server outside every local network ends the wait at once as offline`() = runBlocking {
        val clock = Clock()
        val states = mutableListOf<ServerConnectionState>()
        var sends = 0
        val result = waitForService(
            serviceReady = { false },
            machineAwake = { false },
            hostHealth = { HostHealth.OFFLINE },
            canWake = true,
            send = { sends++; throw com.ambient.tv.wol.WolNotOnLocalNetworkException("192.168.1.5") },
            retries = 2, windowMs = 60_000L, pollMs = 1L,
            setState = { states += it }, lastWakeAtMs = { 0L }, nowMs = clock::read,
        )
        assertEquals(ServerConnectionState.Offline, result.failure)
        assertFalse(result.waited)
        assertEquals(1, sends)
    }

    @Test
    fun `a sleeping machine is woken and the wait ends only when the service answers`() = runBlocking {
        val clock = Clock()
        val states = mutableListOf<ServerConnectionState>()
        val sent = mutableListOf<Int>()
        var polls = 0
        val result = waitForService(
            serviceReady = { ++polls >= 25 },
            machineAwake = { polls >= 10 },
            hostHealth = { HostHealth.OFFLINE },
            canWake = true, send = { sent += it },
            retries = 2, windowMs = 60_000L, pollMs = 1L,
            setState = { states += it }, lastWakeAtMs = { 0L }, nowMs = clock::read,
        )
        assertNull(result.failure)
        assertTrue(result.waited)
        assertEquals(listOf(0), sent)
        val waking = states.filterIsInstance<ServerConnectionState.Waking>()
        assertFalse(waking.first().serviceStarting)
        // "Machine awake, service starting" once its other ports answer.
        assertTrue(waking.last().serviceStarting)
        assertEquals(180, waking.last().totalSeconds)
    }

    @Test
    fun `an awake machine whose service still starts after a wake is waited for without packets`() = runBlocking {
        val clock = Clock()
        val states = mutableListOf<ServerConnectionState>()
        var polls = 0
        val result = waitForService(
            serviceReady = { ++polls >= 5 }, machineAwake = { true }, hostHealth = { HostHealth.OFFLINE },
            canWake = true, send = { error("no packets for an awake machine") },
            retries = 2, windowMs = 60_000L, pollMs = 1L,
            setState = { states += it }, lastWakeAtMs = { 0L }, nowMs = clock::read,
        )
        assertNull(result.failure)
        assertTrue(states.filterIsInstance<ServerConnectionState.Waking>().all { it.serviceStarting })
        assertTrue(states.none { it == ServerConnectionState.SendingWakePacket })
    }

    @Test
    fun `an awake machine with a long dead service is not waited for`() = runBlocking {
        val clock = Clock()
        val result = waitForService({ false }, { true }, { HostHealth.ONLINE }, canWake = true, send = { error("no wake") },
            retries = 2, windowMs = 60_000L, pollMs = 1L, setState = { error("no waiting state") },
            lastWakeAtMs = { 0L }, nowMs = clock::read)
        assertNull(result.failure)
        assertFalse(result.waited)
    }

    @Test
    fun `a machine that never answers ends as wake timed out, without wake as offline`() = runBlocking {
        val timedOut = waitForService({ false }, { false }, { HostHealth.OFFLINE }, canWake = true, send = {},
            retries = 1, windowMs = 5_000L, pollMs = 1L, setState = {}, lastWakeAtMs = { 0L }, nowMs = Clock()::read)
        assertEquals(ServerConnectionState.WakeTimedOut, timedOut.failure)
        val offline = waitForService({ false }, { false }, { HostHealth.OFFLINE }, canWake = false, send = {},
            retries = 1, windowMs = 5_000L, pollMs = 1L, setState = {}, lastWakeAtMs = { 0L }, nowMs = Clock()::read)
        assertEquals(ServerConnectionState.Offline, offline.failure)
    }

    @Test
    fun `an awake machine without a wake MAC is connected at once, never shown as waking`() = runBlocking {
        val states = mutableListOf<ServerConnectionState>()
        val result = waitForService({ false }, { true }, { HostHealth.OFFLINE }, canWake = false,
            send = { error("no wake without a MAC") },
            retries = 1, windowMs = 5_000L, pollMs = 1L, setState = { states += it },
            lastWakeAtMs = { 0L }, nowMs = Clock()::read)
        assertEquals(null, result.failure)
        assertEquals(false, result.waited)
        assertTrue(states.none { it is ServerConnectionState.Waking })
    }

    @Test
    fun `a server unreachable from this network and not wakeable is offline without any probe`() = runBlocking {
        val result = waitForService({ error("no probe") }, { error("no probe") }, { HostHealth.UNKNOWN }, canWake = false,
            send = { error("no wake") }, retries = 1, windowMs = 5_000L, pollMs = 1L, setState = {},
            lastWakeAtMs = { 0L }, nowMs = Clock()::read, unreachableFromHere = true)
        assertEquals(ServerConnectionState.Offline, result.failure)
    }

    @Test
    fun `a machine that answered a probe is asked even when its address looks home-only`() = runBlocking {
        var asked = 0
        val result = waitForService({ asked++; true }, { true }, { HostHealth.ONLINE }, canWake = false,
            send = { error("no wake") }, retries = 1, windowMs = 5_000L, pollMs = 1L, setState = {},
            lastWakeAtMs = { 0L }, nowMs = Clock()::read, unreachableFromHere = true)
        assertEquals(null, result.failure)
        assertEquals(1, asked)
    }

    @Test
    fun `a machine that just came back gets the service start time even without a wake MAC`() = runBlocking {
        val clock = Clock()
        val states = mutableListOf<ServerConnectionState>()
        val result = waitForService({ false }, { true }, { HostHealth.ONLINE }, canWake = false,
            send = { error("no wake without a MAC") },
            retries = 1, windowMs = 5_000L, pollMs = 1L, setState = { states += it },
            lastWakeAtMs = { 0L }, nowMs = clock::read, hostRecovered = { true })
        assertNull(result.failure)
        // No countdown for a wake never sent, but the identity outlasts a 503 while it starts.
        assertTrue(states.none { it is ServerConnectionState.Waking })
        assertTrue(result.waited)
        assertTrue(result.identityDeadlineMs - clock.now >= SERVICE_START_GRACE_MS - 2_000L)
    }

    @Test
    fun `a wakeable machine that just came back is shown as starting until its service answers`() = runBlocking {
        val clock = Clock()
        val states = mutableListOf<ServerConnectionState>()
        var polls = 0
        val result = waitForService(
            serviceReady = { ++polls >= 4 }, machineAwake = { true }, hostHealth = { HostHealth.ONLINE },
            canWake = true, send = { error("no packets for an awake machine") },
            retries = 2, windowMs = 60_000L, pollMs = 1L,
            setState = { states += it }, lastWakeAtMs = { 0L }, nowMs = clock::read, hostRecovered = { true },
        )
        assertNull(result.failure)
        assertTrue(result.waited)
        val waking = states.filterIsInstance<ServerConnectionState.Waking>()
        assertTrue(waking.isNotEmpty() && waking.all { it.serviceStarting })
    }

    @Test
    fun `an answered not ready is typed, unreachable and login answers are not`() {
        assertEquals(ServerConnectionFailure.SERVICE_NOT_READY, connectFailureCause(http(503)))
        assertEquals(ServerConnectionFailure.SERVICE_NOT_READY, connectFailureCause(http(502)))
        assertEquals(ServerConnectionFailure.SERVICE_NOT_READY, connectFailureCause(http(429)))
        assertNull(connectFailureCause(http(401)))
        assertNull(connectFailureCause(http(404)))
        assertNull(connectFailureCause(java.net.ConnectException("ECONNREFUSED")))
    }
}
