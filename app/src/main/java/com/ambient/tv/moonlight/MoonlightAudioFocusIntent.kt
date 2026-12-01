package com.ambient.tv.moonlight

import java.util.concurrent.atomic.AtomicReference

/** Session-owned focus intent, including callbacks arriving before the PCM sink exists. */
internal class MoonlightAudioFocusIntent {
    private enum class State { MUTED, AUDIBLE, RETIRED }
    private val state = AtomicReference(State.MUTED)

    val muted: Boolean get() = state.get() != State.AUDIBLE
    val retired: Boolean get() = state.get() == State.RETIRED

    fun grant() = update(State.AUDIBLE)
    fun suspendAudio() = update(State.MUTED)
    fun retire() { state.set(State.RETIRED) }

    private fun update(next: State) {
        while (true) {
            val current = state.get()
            if (current == State.RETIRED || current == next) return
            if (state.compareAndSet(current, next)) return
        }
    }
}
