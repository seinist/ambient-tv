package com.ambient.tv.data.browse

import java.io.Closeable

internal enum class BrowseSessionKind { LOCAL_GAME, MOONLIGHT, PLAYBACK_TRANSITION }

/** Native session ownership, independent of UI focus, route or public failure state. */
internal class BrowseSessionLeases(private val onChanged: () -> Unit) {
    private val lock = Any()
    private val counts = IntArray(BrowseSessionKind.entries.size)
    @Volatile private var mask = 0

    val active: Boolean get() = mask != 0
    fun active(kind: BrowseSessionKind): Boolean = mask and (1 shl kind.ordinal) != 0

    fun acquire(kind: BrowseSessionKind): Closeable {
        synchronized(lock) {
            if (++counts[kind.ordinal] == 1) {
                mask = mask or (1 shl kind.ordinal)
                onChanged()
            }
        }
        var released = false
        return Closeable {
            synchronized(lock) {
                if (!released) {
                    released = true
                    if (--counts[kind.ordinal] == 0) {
                        mask = mask and (1 shl kind.ordinal).inv()
                        onChanged()
                    }
                }
            }
        }
    }
}
