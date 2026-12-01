package com.ambient.tv.games.metadata

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GameArtworkThumbFlightsTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun sameIdentityWaitsAndDifferentIdentityDoesNot() = runBlocking {
        withTimeout(5_000) {
            val flights = GameArtworkThumbFlights()
            val release = CompletableDeferred<Unit>()
            val entered = CompletableDeferred<Unit>()
            val first = launch(start = CoroutineStart.UNDISPATCHED) {
                flights.withFlight("a") { entered.complete(Unit); release.await() }
            }
            entered.await()
            val second = async(start = CoroutineStart.UNDISPATCHED) { flights.withFlight("a") { 2 } }
            assertFalse(second.isCompleted)
            assertEquals(3, flights.withFlight("b") { 3 })
            assertEquals(1, flights.activeKeys())
            release.complete(Unit)
            first.join()
            assertEquals(2, second.await())
            assertEquals(0, flights.activeKeys())
        }
        Unit
    }

    @Test fun cancelledWaiterAndFailedOwnerDoNotLeakOrReplaceFlight() = runBlocking {
        withTimeout(5_000) {
            val flights = GameArtworkThumbFlights()
            val release = CompletableDeferred<Unit>()
            val owner = launch(start = CoroutineStart.UNDISPATCHED) {
                flights.withFlight("a") { release.await() }
            }
            val cancelled = launch(start = CoroutineStart.UNDISPATCHED) {
                flights.withFlight("a") { fail("Cancelled waiter entered") }
            }
            val remaining = async(start = CoroutineStart.UNDISPATCHED) { flights.withFlight("a") { 42 } }
            cancelled.cancelAndJoin()
            assertEquals(1, flights.activeKeys())
            assertFalse(remaining.isCompleted)
            owner.cancelAndJoin()
            assertEquals(42, remaining.await())
            assertEquals(0, flights.activeKeys())
            try {
                flights.withFlight("a") { throw IllegalStateException("decode failed") }
            } catch (_: IllegalStateException) {}
            assertEquals(0, flights.activeKeys())
            assertEquals(7, flights.withFlight("a") { 7 })
        }
        Unit
    }

    @Test fun alreadyCancelledRequestNeverEntersAnUncontendedFlight() = runBlocking {
        val flights = GameArtworkThumbFlights()
        var checked = false
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            currentCoroutineContext()[Job]!!.cancel()
            try {
                flights.withFlight("a") { fail("Cancelled owner entered") }
            } catch (_: CancellationException) {
                checked = true
            }
        }
        job.join()
        assertTrue(checked)
        assertEquals(0, flights.activeKeys())
    }

    @Test fun onlyOwnedRegularBoundedImagesShareCanonicalIdentity() {
        val app = temporary.newFolder("app")
        val root = File(app, "files/game_artwork").apply { mkdirs() }
        val rom = File(root, "a".repeat(64)).apply { mkdir() }
        val file = File(rom, "cover.png").apply { writeText("image") }
        val alias = File(temporary.root, "alias")
        val romLink = File(root, "b".repeat(64))
        val fileLink = File(rom, "other.png")
        val outside = temporary.newFolder("other-app")
        val external = File(outside, "files/game_artwork/${rom.name}/cover.png").apply {
            parentFile!!.mkdirs()
            writeText("other")
        }
        try {
            Files.createSymbolicLink(alias.toPath(), app.toPath())
            Files.createSymbolicLink(romLink.toPath(), rom.toPath())
            Files.createSymbolicLink(fileLink.toPath(), file.toPath())
            assertEquals(file.canonicalFile, ownedArtworkThumbFile(root, file))
            assertEquals(file.canonicalFile, ownedArtworkThumbFile(root, File(alias, "files/game_artwork/${rom.name}/cover.png")))
            assertNull(ownedArtworkThumbFile(root, File(romLink, file.name)))
            assertNull(ownedArtworkThumbFile(root, fileLink))
            assertNull(ownedArtworkThumbFile(root, external))
            assertNull(ownedArtworkThumbFile(root, File(rom, "missing.png")))
            val empty = File(rom, "empty.png").apply { createNewFile() }
            assertNull(ownedArtworkThumbFile(root, empty))
            java.io.RandomAccessFile(empty, "rw").use { it.setLength(GameArtworkFiles.MAX_IMAGE_BYTES + 1) }
            assertNull(ownedArtworkThumbFile(root, empty))
        } finally {
            listOf(fileLink, romLink, alias).forEach { Files.deleteIfExists(it.toPath()) }
        }
    }
}
