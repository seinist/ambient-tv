package com.ambient.tv.games.library

import java.io.Closeable
import com.ambient.tv.ui.performance.MemoryReclaimRegistry
import com.ambient.tv.ui.performance.ProcessMemoryReclaim
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * One immutable catalog snapshot owns one window. Only composed, active destinations
 * hold leases; duplicate card/preview compositions are counted independently.
 * Retain active cards plus a fixed-size LRU of inactive neighbours, never the full catalog.
 */
class GameLibraryBrowseWindow internal constructor(
    seed: List<GameLibraryBrowseCard>,
    private val inactiveLimit: Int = GAME_BROWSE_WINDOW_LIMIT,
    private val memory: MemoryReclaimRegistry = ProcessMemoryReclaim.registry,
) {
    private val lock = Any()
    private val active = LinkedHashMap<String, Int>()
    private val cache = LinkedHashMap<String, GameLibraryBrowseCard>(16, .75f, true)
    private val mutableCards = MutableStateFlow<Map<String, GameLibraryBrowseCard>>(emptyMap())
    private val mutableDemand = MutableStateFlow<List<String>>(emptyList())
    internal val demands = mutableDemand.asStateFlow()

    init {
        require(inactiveLimit >= 0)
        memory.register(this) { owner, _ -> owner.reclaimInactive() }
        install(seed)
    }

    internal fun current(fileId: String): GameLibraryBrowseCard? = mutableCards.value[fileId]
    internal fun observe(fileId: String): Flow<GameLibraryBrowseCard?> =
        mutableCards.map { it[fileId] }.distinctUntilChanged()

    internal fun activeIds(): List<String> = synchronized(lock) { active.keys.toList() }
    internal val retainedCount: Int get() = mutableCards.value.size

    internal fun acquire(fileId: String): Closeable {
        synchronized(lock) {
            val count = active[fileId] ?: 0
            active[fileId] = count + 1
            cache[fileId] // Touch the LRU even if the existing card is already hydrated.
            if (count == 0) mutableDemand.value = active.keys.toList()
        }
        val closed = AtomicBoolean()
        return Closeable {
            if (closed.compareAndSet(false, true)) synchronized(lock) {
                val count = active[fileId] ?: return@synchronized
                if (count == 1) {
                    active.remove(fileId)
                    mutableDemand.value = active.keys.toList()
                    pruneAndPublish()
                } else active[fileId] = count - 1
            }
        }
    }

    /** Recheck demand after each bounded read; retired composed items need no further I/O. */
    internal fun missing(ids: List<String>): List<String> = synchronized(lock) {
        ids.filter { it in active && it !in cache }
    }

    internal fun install(cards: List<GameLibraryBrowseCard>) = synchronized(lock) {
        for (card in cards) cache[card.fileId] = card
        pruneAndPublish()
    }

    private fun reclaimInactive() = synchronized(lock) { pruneAndPublish() }

    private fun pruneAndPublish() {
        val limit = memory.current().inactiveLimit(inactiveLimit)
        var inactive = cache.keys.count { it !in active }
        val iterator = cache.entries.iterator()
        while (inactive > limit && iterator.hasNext()) {
            if (iterator.next().key !in active) {
                iterator.remove()
                inactive--
            }
        }
        // LinkedHashMap's access order is private. Published immutable-by-contract copies
        // change only when actual card values/membership change.
        mutableCards.value = HashMap(cache)
    }
}
