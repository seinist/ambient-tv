package com.ambient.tv.ui.performance

import org.junit.Assert.*
import org.junit.Test

class MemoryReclaimRegistryTest {
    private class Owner { val events = mutableListOf<ReclaimPressure>() }

    @Test fun warningCooldownsEscalateWithoutExtendingCriticalByMildWarnings() {
        var clock = -100_000L // System.nanoTime has an arbitrary origin.
        val registry = MemoryReclaimRegistry { clock }
        val owner = Owner()
        registry.register(owner) { target, pressure -> target.events += pressure }
        registry.register(owner) { _, _ -> error("duplicate registration") }
        for (level in listOf(0, 5, 20, 99)) registry.onTrim(level)
        assertEquals(ReclaimPressure.NONE, registry.current())
        assertTrue(owner.events.isEmpty())
        registry.onTrim(10)
        registry.onTrim(10)
        assertEquals(listOf(ReclaimPressure.LOW), owner.events)
        registry.onTrim(15)
        assertEquals(listOf(ReclaimPressure.LOW, ReclaimPressure.CRITICAL), owner.events)
        clock += 29_000
        registry.onTrim(40)
        assertEquals(ReclaimPressure.CRITICAL, registry.current())
        clock += 1_000
        assertEquals(ReclaimPressure.LOW, registry.current())
        clock += 9_000
        assertEquals(ReclaimPressure.NONE, registry.current())
        registry.onTrim(80)
        assertEquals(3, owner.events.size)
        assertEquals(ReclaimPressure.CRITICAL, registry.current())
    }

    @Test fun lateOwnerUsesCurrentPolicyAndFailedCallbackDoesNotBlockOthers() {
        var clock = 0L
        val registry = MemoryReclaimRegistry { clock }
        val broken = Owner()
        val healthy = Owner()
        registry.register(broken) { _, _ -> error("broken cache") }
        registry.register(healthy) { owner, pressure -> owner.events += pressure }
        registry.onTrim(60)
        val late = Owner()
        registry.register(late) { owner, pressure -> owner.events += pressure }
        assertEquals(0, registry.current().inactiveLimit(96))
        assertTrue(late.events.isEmpty())
        assertEquals(listOf(ReclaimPressure.CRITICAL), healthy.events)
        clock = 30_000
        assertEquals(96, registry.current().inactiveLimit(96))
        registry.onTrim(40)
        assertEquals(48, registry.current().inactiveLimit(96))
        assertEquals(listOf(ReclaimPressure.LOW), late.events)
    }
}
