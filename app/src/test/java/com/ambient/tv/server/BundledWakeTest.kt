package com.ambient.tv.server

import com.ambient.tv.connectivity.HostHealth
import com.ambient.tv.wol.MachineWakeRegistry
import com.ambient.tv.wol.MachineWakeResult
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** One wake per machine, however many of its services connect at the same time. */
class BundledWakeTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val registry = MachineWakeRegistry(scope)

    @After fun tearDown() = scope.cancel()

    private class Clock { private val now = java.util.concurrent.atomic.AtomicLong(100_000_000L); fun read(): Long = now.addAndGet(500L) }

    @Test
    fun `services on one machine share a single wake and all connect`() = runBlocking {
        val sends = AtomicInteger()
        val probes = AtomicInteger()
        val clock = Clock()
        val machineAwake: suspend () -> Boolean = { probes.incrementAndGet() >= 12 }
        val results = listOf("plex", "jellyfin", "tvheadend").map { system ->
            async(Dispatchers.Default) {
                system to waitForService(
                    serviceReady = { probes.get() >= 12 },
                    machineAwake = machineAwake,
                    hostHealth = { HostHealth.OFFLINE },
                    canWake = true,
                    send = { sends.incrementAndGet() },
                    retries = 2, windowMs = 60_000L, pollMs = 1L,
                    setState = {}, lastWakeAtMs = { 0L }, nowMs = clock::read,
                    machine = "mac:aabbccddeeff", sessions = registry,
                )
            }
        }.awaitAll()
        results.forEach { (system, result) ->
            assertNull("$system failed: ${result.failure}", result.failure)
        }
        assertEquals(1, sends.get())
        assertFalse(registry.isWaking("mac:aabbccddeeff"))
    }

    @Test
    fun `a service that may not wake by itself waits for the running wake of its machine`() = runBlocking {
        val release = CompletableDeferred<Unit>()
        val session = registry.start("mac:aabbccddeeff", budgetMs = 60_000L) {
            release.await()
            MachineWakeResult.AWAKE
        }
        val states = mutableListOf<ServerConnectionState>()
        val joined = async(Dispatchers.Default) {
            waitForService(
                serviceReady = { session.isCompleted },
                machineAwake = { session.isCompleted },
                hostHealth = { HostHealth.OFFLINE },
                canWake = false,
                send = { error("joins, never sends") },
                retries = 2, windowMs = 60_000L, pollMs = 1L,
                setState = { synchronized(states) { states += it } }, lastWakeAtMs = { 0L }, nowMs = Clock()::read,
                machine = "mac:aabbccddeeff", sessions = registry,
            )
        }
        kotlinx.coroutines.delay(50)
        release.complete(Unit)
        val result = joined.await()
        assertNull(result.failure)
        assertTrue(synchronized(states) { states.any { it is ServerConnectionState.Waking } })
    }

    @Test
    fun `a service that may not wake joins a sibling's wake that starts a moment later`() = runBlocking {
        val release = CompletableDeferred<Unit>()
        val states = mutableListOf<ServerConnectionState>()
        // Real time here: the sibling starts its wake 100 ms after this service gave up probing.
        val joined = async(Dispatchers.Default) {
            waitForService(
                serviceReady = { release.isCompleted },
                machineAwake = { release.isCompleted },
                hostHealth = { HostHealth.UNKNOWN },
                canWake = false,
                send = { error("joins, never sends") },
                retries = 2, windowMs = 60_000L, pollMs = 10L,
                setState = { synchronized(states) { states += it } }, lastWakeAtMs = { 0L },
                machine = "mac:aabbccddeeff", sessions = registry, siblingWakeGraceMs = 5_000L,
            )
        }
        kotlinx.coroutines.delay(100)
        registry.start("mac:aabbccddeeff", budgetMs = 60_000L) {
            release.await()
            MachineWakeResult.AWAKE
        }
        kotlinx.coroutines.delay(100)
        release.complete(Unit)
        val result = joined.await()
        assertNull(result.failure)
        assertTrue(synchronized(states) { states.any { it is ServerConnectionState.Waking } })
    }

    @Test
    fun `without a running wake a service that may not wake stays offline`() = runBlocking {
        val result = waitForService(
            serviceReady = { false }, machineAwake = { false }, hostHealth = { HostHealth.OFFLINE },
            canWake = false, send = { error("no wake") },
            retries = 1, windowMs = 5_000L, pollMs = 1L, setState = {}, lastWakeAtMs = { 0L }, nowMs = Clock()::read,
            machine = "mac:aabbccddeeff", sessions = registry,
        )
        assertEquals(ServerConnectionState.Offline, result.failure)
    }

    @Test
    fun `a cancelled machine wake leaves the waiting services timed out, not waking`() = runBlocking {
        val started = CompletableDeferred<Unit>()
        registry.start("mac:aabbccddeeff", budgetMs = 60_000L) {
            started.complete(Unit)
            kotlinx.coroutines.awaitCancellation()
        }
        started.await()
        val waiting = async(Dispatchers.Default) {
            waitForService(
                serviceReady = { false }, machineAwake = { false }, hostHealth = { HostHealth.OFFLINE },
                canWake = true, send = { error("joins the running wake") },
                retries = 1, windowMs = 60_000L, pollMs = 1L, setState = {}, lastWakeAtMs = { 0L }, nowMs = Clock()::read,
                machine = "mac:aabbccddeeff", sessions = registry,
            )
        }
        kotlinx.coroutines.delay(50)
        assertTrue(registry.cancel("mac:aabbccddeeff"))
        assertEquals(ServerConnectionState.WakeTimedOut, waiting.await().failure)
    }

    @Test
    fun `a machine outside every local network ends the shared wake as offline`() = runBlocking {
        val result = waitForService(
            serviceReady = { false }, machineAwake = { false }, hostHealth = { HostHealth.OFFLINE },
            canWake = true, send = { throw com.ambient.tv.wol.WolNotOnLocalNetworkException("192.168.1.5") },
            retries = 2, windowMs = 60_000L, pollMs = 1L, setState = {}, lastWakeAtMs = { 0L }, nowMs = Clock()::read,
            machine = "mac:aabbccddeeff", sessions = registry,
        )
        assertEquals(ServerConnectionState.Offline, result.failure)
    }

    @Test
    fun `a service that may not wake stops waiting for a sibling's wake once the machine answers`() = runBlocking {
        // Log 2026-12-16: Plex reached the machine without a wake; TVHeadend still waited the whole
        // grace for a wake that never came and then reported "no connection".
        var probes = 0
        val result = waitForService(
            serviceReady = { false }, machineAwake = { false },
            hostHealth = { if (++probes > 3) HostHealth.ONLINE else HostHealth.OFFLINE },
            canWake = false, send = { error("no wake") },
            retries = 1, windowMs = 5_000L, pollMs = 1L, setState = {}, lastWakeAtMs = { 0L }, nowMs = Clock()::read,
            machine = "mac:aabbccddeeff", sessions = registry, siblingWakeGraceMs = 60_000L,
            hostRecovered = { true },
        )
        assertNull(result.failure)
        assertTrue(result.waited)
        assertTrue(probes < 20)
    }
}
