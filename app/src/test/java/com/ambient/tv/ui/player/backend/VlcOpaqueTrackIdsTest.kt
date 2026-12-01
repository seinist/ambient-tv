package com.ambient.tv.ui.player.backend

import org.junit.Assert.*
import org.junit.Test

class VlcOpaqueTrackIdsTest {
    @Test fun replacementDiscoveryOrderCannotReassignExistingIds() {
        val old = VlcOpaqueTrackIds()
        val audioA = old.id("audio/english")
        val audioB = old.id("audio/german")
        val subtitle = old.id("subtitle/german")
        val snapshot = old.snapshot()

        val replacement = VlcOpaqueTrackIds()
        // Even discovery before restoring the not-yet-exposed controller is safe.
        replacement.id("subtitle/german")
        replacement.id("audio/german")
        replacement.restore(snapshot)
        assertEquals(audioB, replacement.id("audio/german"))
        assertEquals(subtitle, replacement.id("subtitle/german"))
        assertEquals(audioA, replacement.id("audio/english"))
        assertEquals("audio/german", replacement.raw(audioB))
        assertEquals(3, replacement.id("audio/commentary"))
        assertNull(replacement.raw(-1))
    }

    @Test fun snapshotsDoNotShareMutableStateAndLegacyIdsRemainNumeric() {
        val old = VlcOpaqueTrackIds()
        assertEquals(42, old.id(42))
        assertEquals(-1, old.id(null))
        val first = old.id("first")
        val snapshot = old.snapshot()
        old.id("later")

        val replacement = VlcOpaqueTrackIds()
        replacement.restore(snapshot)
        assertEquals(first, replacement.id("first"))
        assertEquals(1, replacement.id("different"))
        assertEquals(mapOf("first" to 0), snapshot)
        assertEquals("later", old.raw(1))
        assertEquals("different", replacement.raw(1))
    }
}
