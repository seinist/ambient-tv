package com.ambient.tv.moonlight

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.coroutines.CoroutineContext

/**
 * One deferred flush per physical/remote port and sensor. Every operation is
 * called under the engine's session lock; elapsed callbacks must reacquire it.
 * A completed delay retains its identity until the input worker consumes it.
 */
internal class MoonlightMotionTimers {
    private val jobs = mutableMapOf<Pair<Int, Byte>, Job>()

    fun startIfAbsent(key: Pair<Int, Byte>, scope: CoroutineScope, context: CoroutineContext,
                      delayMs: Long, elapsed: (Job) -> Unit): Boolean {
        if (key in jobs) return false
        lateinit var job: Job
        job = scope.launch(context, start = CoroutineStart.LAZY) {
            delay(delayMs)
            elapsed(job)
        }
        jobs[key] = job
        job.start()
        return true
    }

    fun isCurrent(key: Pair<Int, Byte>, job: Job): Boolean = jobs[key] === job

    fun consume(key: Pair<Int, Byte>, job: Job): Boolean {
        if (!isCurrent(key, job)) return false
        jobs.remove(key)
        return true
    }

    fun cancel(key: Pair<Int, Byte>) { jobs.remove(key)?.cancel() }

    fun cancelPort(port: Int) {
        val iterator = jobs.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.key.first == port) {
                val job = entry.value
                iterator.remove()
                job.cancel()
            }
        }
    }

    fun clear() {
        jobs.values.forEach { it.cancel() }
        jobs.clear()
    }
}
