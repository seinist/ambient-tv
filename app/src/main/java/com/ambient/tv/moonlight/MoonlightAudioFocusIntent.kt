package com.ambient.tv.moonlight

import java.util.concurrent.atomic.AtomicReference

/** Session-owned focus intent, including callbacks arriving before the PCM sink exists. */
internal class MoonlightAudioFocusIntent {
    internal data class Snapshot(
        val muted: Boolean = true,
        val retired: Boolean = false,
        val lossEpoch: Long = 0,
        val callbackObserved: Boolean = false,
    )

    private val state = AtomicReference(Snapshot())

    val muted: Boolean get() = state.get().muted
    val retired: Boolean get() = state.get().retired
    fun snapshot(): Snapshot = state.get()

    /** The initial synchronous request result cannot override a newer listener event. */
    fun grantInitial() {
        val current = state.get()
        if (!current.retired && !current.callbackObserved)
            state.compareAndSet(current, current.copy(muted = false))
    }

    fun grant() = update { it.copy(muted = false, callbackObserved = true) }
    fun suspendAudio() = update {
        it.copy(muted = true, lossEpoch = if (it.muted && it.callbackObserved) it.lossEpoch else it.lossEpoch + 1,
            callbackObserved = true)
    }
    fun retire() = update { it.copy(muted = true, retired = true, lossEpoch = it.lossEpoch + 1) }

    private inline fun update(next: (Snapshot) -> Snapshot) {
        while (true) {
            val current = state.get()
            if (current.retired) return
            val updated = next(current)
            if (current == updated || state.compareAndSet(current, updated)) return
        }
    }
}
