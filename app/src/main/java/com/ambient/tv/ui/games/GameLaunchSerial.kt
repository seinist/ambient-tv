package com.ambient.tv.ui.games

import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Serialize the actual IO owner, not just its latest requested job. A cancelled queued
 * replacement must not let a third operation overtake the still-unwinding first one.
 * The owner is observed and changed only on the ViewModel's main dispatcher.
 */
internal class GameLaunchSerial {
    private val mutex = Mutex()
    var active: Job? = null
        private set

    suspend fun run(block: suspend () -> Unit) {
        mutex.withLock {
            val context = currentCoroutineContext()
            context.ensureActive()
            active = context[Job]
            try {
                block()
            } finally {
                active = null
            }
        }
    }
}
