package com.ambient.tv.ui.games

/** Serialize phase changes with progress callbacks, which may arrive on arbitrary IO threads. */
internal class GameLaunchProgress<T>(private val publish: (T) -> Unit) {
    private var current: Phase? = null

    @Synchronized
    fun begin(initial: T): Phase {
        val phase = Phase()
        current = phase
        publish(initial)
        return phase
    }

    @Synchronized
    fun invalidate() { current = null }

    inner class Phase internal constructor() : AutoCloseable {
        fun update(value: T) = synchronized(this@GameLaunchProgress) {
            if (current === this) publish(value)
        }

        override fun close() = synchronized(this@GameLaunchProgress) {
            if (current === this) current = null
        }
    }
}
