package com.ambient.tv.ui.common

import java.time.LocalDateTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Main-thread owned wall-clock subscriptions. No timer or receiver survives its last user. */
internal class WallClockTicker(
    private val scope: CoroutineScope,
    private val wallMillis: () -> Long,
    private val now: () -> LocalDateTime,
    private val registerTimeChanges: (() -> Unit) -> (() -> Unit),
    private val wait: suspend (Long) -> Unit = { delay(it) },
) {
    private class Cadence(val step: Long) {
        val listeners = linkedMapOf<Any, (LocalDateTime) -> Unit>()
        var job: Job? = null
    }

    private val minute = Cadence(60_000L)
    private val second = Cadence(1_000L)
    private var unregister: (() -> Unit)? = null

    /** Each subscriber gets a fresh value, including when joining an already-running cadence. */
    fun subscribe(seconds: Boolean, listener: (LocalDateTime) -> Unit): () -> Unit {
        val cadence = if (seconds) second else minute
        if (unregister == null) unregister = registerTimeChanges(::timeChanged)
        val key = Any()
        cadence.listeners[key] = listener
        listener(now())
        if (cadence.job == null) start(cadence)
        return {
            if (cadence.listeners.remove(key) != null) {
                if (cadence.listeners.isEmpty()) {
                    cadence.job?.cancel()
                    cadence.job = null
                }
                if (minute.listeners.isEmpty() && second.listeners.isEmpty()) {
                    unregister?.invoke()
                    unregister = null
                }
            }
        }
    }

    private fun start(cadence: Cadence) {
        cadence.job = scope.launch {
            while (true) {
                wait(cadence.step - wallMillis() % cadence.step)
                publish(cadence, now())
            }
        }
    }

    /** Clock and zone changes realign both cadences, even after a backwards time correction. */
    private fun timeChanged() {
        if (minute.listeners.isEmpty() && second.listeners.isEmpty()) return
        val value = now()
        restart(minute, value)
        restart(second, value)
    }

    private fun restart(cadence: Cadence, value: LocalDateTime) {
        if (cadence.listeners.isEmpty()) return
        cadence.job?.cancel()
        publish(cadence, value)
        start(cadence)
    }

    // Listeners only publish Compose state on Main; they do not mutate the subscription set.
    private fun publish(cadence: Cadence, value: LocalDateTime) {
        cadence.listeners.values.forEach { it(value) }
    }
}
