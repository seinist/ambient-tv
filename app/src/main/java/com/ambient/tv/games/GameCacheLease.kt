package com.ambient.tv.games

import java.io.IOException

/** One reservation per preparation, retained separately by the native session until teardown. */
class GameCacheLease internal constructor(
    private val registry: GameCacheReservations,
    internal val key: String,
) : AutoCloseable {
    private var closed = false

    @Synchronized
    internal fun retain(): GameCacheLease {
        check(!closed) { "Game cache lease already released" }
        return registry.retain(key)
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        registry.release(key)
    }
}

/** No disk I/O under this monitor. New reservations and cache mutations share the preparer's mutex. */
internal class GameCacheReservations {
    private val references = HashMap<String, Int>()

    @Synchronized
    fun reserve(key: String): GameCacheLease {
        if (key in references) throw IOException("Game cache is still in use")
        references[key] = 1
        return GameCacheLease(this, key)
    }

    @Synchronized
    fun retain(key: String): GameCacheLease {
        references[key] = Math.addExact(checkNotNull(references[key]), 1)
        return GameCacheLease(this, key)
    }

    @Synchronized
    fun release(key: String) {
        val count = checkNotNull(references[key])
        if (count == 1) references.remove(key) else references[key] = count - 1
    }

    @Synchronized
    fun protectedKeys(): Set<String> = references.keys.toSet()
}
