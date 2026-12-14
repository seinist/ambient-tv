package com.ambient.tv.ui.performance

import java.lang.ref.WeakReference

/**
 * Observe the two actual lazy memory caches without owning their loader lifetimes.
 * A settings change and first cache construction are serialized so neither misses
 * the latest chosen budget. Snapshotting or resizing never invokes a factory.
 */
internal class ArtworkCacheOwners<T : Any> {
    private val lock = Any()
    private var card: WeakReference<T>? = null
    private var backdrop: WeakReference<T>? = null
    private var chosenMb: Int? = null

    fun create(isBackdrop: Boolean, defaultChoice: () -> Int, factory: (Int) -> T): T = synchronized(lock) {
        factory(chosenMb ?: defaultChoice()).also {
            if (isBackdrop) backdrop = WeakReference(it) else card = WeakReference(it)
        }
    }

    fun snapshot(): Pair<T?, T?> = synchronized(lock) { card?.get() to backdrop?.get() }

    fun resizeExisting(choice: Int, resize: (T, Boolean) -> Unit) = synchronized(lock) {
        chosenMb = choice
        card?.get()?.let { resize(it, false) }
        backdrop?.get()?.let { resize(it, true) }
        Unit
    }
}
