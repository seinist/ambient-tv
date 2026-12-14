package com.ambient.tv.ui.player

import java.io.Closeable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Main-thread owned shared animation clock. One job regardless of graph count;
 * every lease is idempotent and only the last release retires its exact job. */
internal class StatisticsFrameTicker(
    private val scope: CoroutineScope,
    private val nowMs: () -> Long,
    private val awaitFrame: suspend () -> Unit,
    private val publish: (Long) -> Unit,
) {
    private var users = 0
    private var job: Job? = null

    fun acquire(): Closeable {
        if (users++ == 0) {
            publish(nowMs())
            job = scope.launch {
                while (isActive) {
                    awaitFrame()
                    // A retired frame continuation cannot publish into a new lease.
                    ensureActive()
                    publish(nowMs())
                }
            }
        }
        var closed = false
        return Closeable {
            if (!closed) {
                closed = true
                if (--users == 0) {
                    job?.cancel()
                    job = null
                }
            }
        }
    }
}
