package com.ambient.tv.network

import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/**
 * The caller owns an IO worker and exactly one blocking HTTP call. A structured,
 * undispatched watcher is armed before the call starts and remains attached while
 * reading the response body. Unconfined cancellation can interrupt that call even
 * when its IO worker is blocked in a socket read. No requests are replayed.
 */
internal suspend fun <T> withBlockingHttpCancellation(
    cancelCall: () -> Unit,
    block: suspend () -> T,
): T = coroutineScope {
    ensureActive()
    val finished = AtomicBoolean(false)
    val watcher = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
        try {
            awaitCancellation()
        } finally {
            if (!finished.get()) cancelCall()
        }
    }
    try {
        ensureActive()
        val value = block()
        ensureActive()
        value
    } catch (error: IOException) {
        // OkHttp reports a canceled blocking exchange as IOException. Do not
        // let that masquerade as a failed provider or trigger a fallback.
        ensureActive()
        throw error
    } finally {
        finished.set(true)
        watcher.cancel()
    }
}
