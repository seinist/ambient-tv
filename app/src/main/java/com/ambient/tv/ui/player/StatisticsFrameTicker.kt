package com.ambient.tv.ui.player

import java.io.Closeable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Main-thread owned shared animation clock. One job regardless of graph count;
 * every lease is idempotent and only the last release retires its exact job.
 * [minIntervalMs] caps how often a new time is published (0: every frame): graphs move a few
 * pixels per second, so 30 or 10 updates a second look smooth and leave the frames to video. */
internal class StatisticsFrameTicker(
    private val scope: CoroutineScope,
    private val nowMs: () -> Long,
    private val awaitFrame: suspend () -> Unit,
    private val publish: (Long) -> Unit,
    private val minIntervalMs: Long = 0L,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
) {
    private var users = 0
    private var job: Job? = null

    fun acquire(): Closeable {
        if (users++ == 0) {
            var last = nowMs()
            publish(last)
            job = scope.launch {
                while (isActive) {
                    if (minIntervalMs > 0L) {
                        // Sleep most of the interval, then align to the next frame.
                        val wait = minIntervalMs - FRAME_SLACK_MS - (nowMs() - last)
                        if (wait > 0L) sleep(wait)
                    }
                    awaitFrame()
                    // A retired frame continuation cannot publish into a new lease.
                    ensureActive()
                    val now = nowMs()
                    if (minIntervalMs <= 0L || now - last >= minIntervalMs - FRAME_SLACK_MS || now < last) {
                        publish(now)
                        last = now
                    }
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

/** Tolerance for frame alignment: a frame a few ms early still counts as on time. */
private const val FRAME_SLACK_MS = 8L
