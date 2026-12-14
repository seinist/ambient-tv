package com.ambient.tv.moonlight

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/**
 * Session-local, conflated notification of focus intent changes. The sink
 * reads the latest intent (including its loss epoch), not the callback's old
 * value. A blocked device operation can therefore leave at most one wakeup
 * pending, and an idle worker remains suspended.
 */
internal class MoonlightAudioFocusReconciler {
    private val signals = Channel<Unit>(Channel.CONFLATED)
    private var worker: Job? = null
    private var retired = false

    @Synchronized
    fun request(scope: CoroutineScope, dispatcher: CoroutineDispatcher, reconcile: () -> Unit) {
        if (retired) return
        if (worker?.isActive != true) {
            worker = scope.launch(dispatcher) {
                for (signal in signals) reconcile()
            }
        }
        signals.trySend(Unit)
    }

    /** The engine retires the atomic focus intent before cancelling the worker.
     * An already executing sink call is serialized by the existing sink lock. */
    @Synchronized
    fun retire() {
        retired = true
        signals.cancel()
        worker?.cancel()
        worker = null
    }
}
