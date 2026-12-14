package com.ambient.tv.ui.games

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Main-confined ownership of the exact folder-picker operation, including manual wake. */
internal class GameFolderPickerRequests(private val scope: CoroutineScope) {
    private var owner: Any? = null
    private var active: Job? = null
    private var coalescingKey: Any? = null

    fun replace(onFinished: () -> Unit, coalesceKey: Any? = null, action: suspend (() -> Boolean) -> Unit) {
        if (coalesceKey != null && coalesceKey == coalescingKey) return
        val next = Any()
        coalescingKey = coalesceKey
        owner = next // Retire the previous owner before its cancellation cleanup can run.
        active?.cancel()
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                action { owner === next }
            } finally {
                if (owner === next) {
                    owner = null
                    coalescingKey = null
                    active = null
                    onFinished()
                }
            }
        }
        active = job
        job.start()
    }

    fun cancel() {
        owner = null
        coalescingKey = null
        val previous = active
        active = null
        previous?.cancel()
    }
}
