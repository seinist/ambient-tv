package com.ambient.tv.tvheadend.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Serialize EPG fetches, but let foreground reads retire a speculative window.
 * The idle child owns its own cancellation scope; cancelling it never stops the sync loop.
 */
internal class TvheadendGuideFetchGate {
    private val lock = Any()
    private val serial = Mutex()
    private var visible = 0
    private var idleJob: Job? = null

    suspend fun <T> visible(block: suspend () -> T): T {
        val preempt = synchronized(lock) {
            visible++
            idleJob
        }
        try {
            preempt?.cancel(CancellationException("Visible TVHeadend guide requested"))
            return serial.withLock {
                currentCoroutineContext().ensureActive()
                block()
            }
        } finally {
            synchronized(lock) { visible-- }
        }
    }

    suspend fun <T : Any> idle(block: suspend () -> T): T? = try {
        coroutineScope {
            val job = currentCoroutineContext().job
            val admitted = synchronized(lock) {
                if (visible != 0 || idleJob != null) false
                else {
                    idleJob = job
                    true
                }
            }
            if (!admitted) return@coroutineScope null
            try {
                serial.withLock {
                    currentCoroutineContext().ensureActive()
                    block()
                }
            } finally {
                synchronized(lock) {
                    if (idleJob === job) idleJob = null
                }
            }
        }
    } catch (cancelled: CancellationException) {
        // Preemption is a normal idle deferral, not an outer lifecycle cancellation.
        currentCoroutineContext().ensureActive()
        null
    }
}
