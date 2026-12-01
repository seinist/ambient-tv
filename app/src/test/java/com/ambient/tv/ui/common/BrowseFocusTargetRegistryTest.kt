package com.ambient.tv.ui.common

import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class BrowseFocusTargetRegistryTest {
    @Test fun activeOrderFollowsRegistrationRatherThanCallbackOrder() {
        val registry = BrowseFocusTargetRegistry<String>()
        registry.register("outer", false)
        registry.register("inner", false)
        registry.focusChanged("inner", true)
        registry.focusChanged("outer", true)
        registry.focusChanged("outer", true)
        assertEquals(listOf("outer", "inner"), registry.focused)
        registry.remove("outer")
        registry.focusChanged("outer", true)
        assertEquals(listOf("inner"), registry.focused)
        registry.register("outer", true)
        assertEquals(listOf("inner", "outer"), registry.focused)
        registry.clear()
        assertTrue(registry.focused.isEmpty())
        assertTrue(registry.keys.isEmpty())
    }

    @Test fun randomizedRegistryMatchesFullScanIncludingLateCallbacks() {
        val random = Random(642)
        val registry = BrowseFocusTargetRegistry<Int>()
        val reference = linkedMapOf<Int, Boolean>()
        val flags = BooleanArray(200)
        repeat(20_000) {
            val target = random.nextInt(flags.size)
            val focused = random.nextBoolean()
            when (random.nextInt(20)) {
                0 -> { registry.clear(); reference.clear() }
                in 1..5 -> { registry.register(target, flags[target]); reference[target] = flags[target] }
                in 6..9 -> { registry.remove(target); reference.remove(target) }
                else -> {
                    flags[target] = focused
                    registry.focusChanged(target, focused)
                    if (target in reference) reference[target] = focused
                }
            }
            assertEquals(reference.keys.toList(), registry.keys.toList())
            assertEquals(reference.filterValues { it }.keys.toList(), registry.focused)
            assertEquals(target in reference, target in registry)
        }
    }

    @Test fun unchangedFocusAddressKeepsSnapshotAndDoesNotMarkDirtyAgain() {
        val buffer = BrowseFocusBuffer()
        buffer.update("home", "tile", null)
        val snapshot = buffer.get("home")
        assertNotNull(snapshot)
        assertEquals(listOf("home" to snapshot), buffer.drain())
        buffer.update("home", "tile", null)
        assertSame(snapshot, buffer.get("home"))
        assertTrue(buffer.drain().isEmpty())
        buffer.update("home", "tile", "row")
        assertNotSame(snapshot, buffer.get("home"))
        assertEquals("row", buffer.drain().single().second.rowId)
    }
}
