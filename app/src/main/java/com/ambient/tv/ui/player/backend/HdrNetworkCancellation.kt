package com.ambient.tv.ui.player.backend

import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.net.HttpURLConnection

/** Disconnect outside the control dispatcher. The network operation's
 * owner remains responsible for its finally block and bounded retirement. */
internal fun disconnectHdrHttp(connection: HttpURLConnection) {
    runCatching { kotlin.concurrent.thread(name = "hdr-http-cancel", isDaemon = true) {
        runCatching { connection.disconnect() }
    } }
}

@OptIn(InternalCoroutinesApi::class)
internal suspend fun hdrCancellationRegistration(cancel: () -> Unit): kotlinx.coroutines.DisposableHandle? {
    val context = currentCoroutineContext()
    context.ensureActive()
    return context[Job]?.invokeOnCompletion(onCancelling = true, invokeImmediately = true) { failure ->
        if (failure != null) cancel()
    }
}
