package com.ambient.tv.games.metadata

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

/**
 * Serialize only equal image identities. Reference counts include waiters so cancellation
 * cannot remove a lock that a different request is still using. No decoded bytes are retained.
 */
internal class GameArtworkThumbFlights {
    private class Flight(val mutex: Mutex = Mutex(), var users: Int = 0)
    private val flights = HashMap<String, Flight>()

    suspend fun <T> withFlight(key: String, block: suspend () -> T): T {
        currentCoroutineContext().ensureActive()
        val flight = synchronized(flights) {
            flights.getOrPut(key) { Flight() }.also { it.users++ }
        }
        try {
            return flight.mutex.withLock {
                currentCoroutineContext().ensureActive()
                block()
            }
        } finally {
            synchronized(flights) {
                if (--flight.users == 0) flights.remove(key)
            }
        }
    }

    internal fun activeKeys(): Int = synchronized(flights) { flights.size }
}

private val artworkRomHash = Regex("[0-9a-f]{64}")

/** Accept real storage aliases but reject links at the artwork root, ROM directory or file. */
internal fun ownedArtworkThumbFile(root: File, file: File): File? {
    val directory = file.parentFile ?: return null
    if (!directory.name.matches(artworkRomHash)) return null
    if (!artworkOwnedDirectory(root, directory) || !artworkOwnedFile(directory, file)) return null
    if (file.length() !in 1..GameArtworkFiles.MAX_IMAGE_BYTES) return null
    return file.canonicalFile
}
