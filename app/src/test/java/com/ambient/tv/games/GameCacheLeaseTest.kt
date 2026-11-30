package com.ambient.tv.games

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class GameCacheLeaseTest {
    @Test fun activeNativeReaderSurvivesTrimAndClearUntilLastRelease() {
        val root = Files.createTempDirectory("game-cache-leases").toFile()
        try {
            val reservations = GameCacheReservations()
            val prepared = reservations.reserve("active")
            val native = prepared.retain()
            val active = File(root, "active").apply { mkdir() }
            val rom = File(active, "rom").apply { writeText("disc") }
            val current = File(root, "current").apply { mkdir() }
            File(current, "rom").writeText("new")
            val staged = reservations.reserve("current")
            val old = File(root, "old").apply { mkdir() }
            File(old, "rom").writeText("old")
            prepared.close()
            prepared.close()
            assertThrows(IOException::class.java) { reservations.reserve("active") }
            assertThrows(IllegalStateException::class.java) { prepared.retain() }
            trimGameCacheTree(root, current, 0, reservations.protectedKeys())
            assertFalse(old.exists())
            assertEquals("disc", rom.readText())
            clearGameCacheTree(root, reservations.protectedKeys())
            assertTrue(current.exists())
            assertEquals("disc", rom.readText())
            native.close()
            native.close()
            clearGameCacheTree(root, reservations.protectedKeys())
            assertFalse(active.exists())
            assertTrue(current.exists())
            staged.close()
            reservations.reserve("active").close()
            assertTrue(reservations.protectedKeys().isEmpty())
            clearGameCacheTree(root, reservations.protectedKeys())
            assertFalse(root.exists())
        } finally { deleteGameCacheTree(root) }
    }

    @Test fun concurrentRetainsAndReleasesCannotRemoveRootReservation() {
        val registry = GameCacheReservations()
        val lease = registry.reserve("active")
        val pool = Executors.newFixedThreadPool(8)
        try {
            val start = CountDownLatch(1)
            val tasks = List(8) {
                pool.submit {
                    start.await()
                    repeat(1000) {
                        lease.retain().use {
                            assertEquals(setOf("active"), registry.protectedKeys())
                        }
                    }
                }
            }
            start.countDown()
            tasks.forEach { it.get(30, TimeUnit.SECONDS) }
            assertEquals(setOf("active"), registry.protectedKeys())
            assertThrows(IOException::class.java) { registry.reserve("active") }
        } finally {
            pool.shutdownNow()
            lease.close()
        }
        assertTrue(registry.protectedKeys().isEmpty())
    }
}
