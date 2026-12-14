package com.ambient.tv.games

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GamePackageUpdatesTest {
    private val day = 24L * 60 * 60 * 1000

    @Test
    fun checkIsDueOnlyOncePerInterval() {
        assertTrue(packageUpdateCheckDue(now = 5_000, last = 0, intervalMs = day))
        assertFalse(packageUpdateCheckDue(now = 5_000 + day - 1, last = 5_000, intervalMs = day))
        assertTrue(packageUpdateCheckDue(now = 5_000 + day, last = 5_000, intervalMs = day))
        // A clock set back must not postpone the check indefinitely.
        assertTrue(packageUpdateCheckDue(now = 1_000, last = 5_000, intervalMs = day))
    }

    @Test
    fun fingerprintIgnoresOrderAndSeparatesFindings() {
        assertEquals(
            packageUpdateFingerprint(listOf("snes9x/ambient", "mgba/optimized"), "abc"),
            packageUpdateFingerprint(listOf("mgba/optimized", "snes9x/ambient"), "abc"),
        )
        assertNotEquals(
            packageUpdateFingerprint(listOf("snes9x/ambient"), null),
            packageUpdateFingerprint(listOf("snes9x/ambient"), "abc"),
        )
        assertNotEquals(
            packageUpdateFingerprint(listOf("snes9x/ambient"), "abc"),
            packageUpdateFingerprint(listOf("snes9x/ambient"), "def"),
        )
        assertEquals("", packageUpdateFingerprint(emptyList(), null))
    }

    @Test
    fun failedPartKeepsItsPreviousFinding() {
        val previous = GamePackageUpdateState(cores = 3, shaders = true)
        assertNull(mergePackageUpdateState(previous, cores = null, shaders = null))
        assertEquals(GamePackageUpdateState(0, true), mergePackageUpdateState(previous, cores = 0, shaders = null))
        assertEquals(GamePackageUpdateState(3, false), mergePackageUpdateState(previous, cores = null, shaders = false))
        assertEquals(GamePackageUpdateState(2, false), mergePackageUpdateState(previous, cores = 2, shaders = false))
        assertFalse(GamePackageUpdateState().any)
        assertTrue(GamePackageUpdateState(shaders = true).any)
    }

    @Test
    fun coreIdsComeFromTheCoreEntriesOfAFinding() {
        assertEquals(setOf("snes9x", "mgba"),
            packageUpdateCoreIds(listOf("snes9x/ambient", "mgba/optimized", "snes9x/optimized-a57", "shader:abc")))
        assertEquals(emptySet<String>(), packageUpdateCoreIds(listOf("shader:abc", "")))
        val previous = GamePackageUpdateState(cores = 1, coreIds = setOf("mgba"))
        assertEquals(setOf("mgba"), mergePackageUpdateState(previous, cores = null, shaders = true)!!.coreIds)
    }
}
