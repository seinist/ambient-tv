package com.ambient.tv.connectivity

import org.junit.Assert.*
import org.junit.Test

class PassiveHostProbeAdmissionTest {
    @Test fun coalescesFailuresAndThrottlesKnownOfflineHost() {
        var now = 0L
        val gate = PassiveHostProbeAdmission { now }
        val store = HostHealthStore { now }
        val check = store.begin("nas")
        assertTrue(gate.begin(check, store.current("nas")))
        assertFalse(gate.begin(check, store.current("nas")))
        assertTrue(store.offline(check))
        gate.finish(check, offline = true)
        val next = store.begin("nas")
        assertFalse(gate.begin(next, store.current("nas")))
        now += 14_999L
        assertFalse(gate.begin(next, store.current("nas")))
        now += 1L
        assertTrue(gate.begin(next, store.current("nas")))
        assertTrue(store.offline(next))
        gate.finish(next, offline = true)
        assertEquals(1L, store.current("nas").outages)
        store.online("nas")
        assertTrue(gate.begin(store.begin("nas"), store.current("nas")))
        assertTrue(gate.begin(store.begin("other"), store.current("other")))
    }

    @Test fun oldFailureCannotRetireNewGeneration() {
        val gate = PassiveHostProbeAdmission { 0L }
        val store = HostHealthStore()
        val old = store.begin("nas")
        assertTrue(gate.begin(old, store.current("nas")))
        store.online("nas")
        val fresh = store.begin("nas")
        assertTrue(gate.begin(fresh, store.current("nas")))
        gate.finish(old, offline = false)
        assertFalse(gate.begin(fresh, store.current("nas")))
        assertFalse(gate.begin(old, store.current("nas")))
    }
}
