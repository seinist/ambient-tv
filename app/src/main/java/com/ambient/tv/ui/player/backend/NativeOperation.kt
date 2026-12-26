package com.ambient.tv.ui.player.backend

import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/** Deadline without interrupting or cancelling ownership of a native call. */
internal fun <T> boundedNativeOperation(timeoutMs: Long, operation: () -> T): T =
    nativeOperation(timeoutMs, onSlow = null, operation = operation)

/**
 * A slow retirement is still owned by this worker. The caller must keep its release gate
 * pending and arm a separate watchdog for UI recovery. Report the deadline once, but only
 * return after the actual operation has completed successfully or failed. Never call JNI
 * again on the same player while the first call is running.
 */
internal fun <T> awaitRecoverableNativeOperation(timeoutMs: Long, onSlow: () -> Unit, operation: () -> T): T =
    nativeOperation(timeoutMs, onSlow, operation)

private fun <T> nativeOperation(timeoutMs: Long, onSlow: (() -> Unit)?, operation: () -> T): T {
    val task = FutureTask<T> { operation() }
    Thread(task, "vlc-native-retirement-call").apply { isDaemon = true }.start()
    try {
        return try {
            task.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            if (onSlow == null) throw e
            // Diagnostics must not turn a still-running JNI call into a permanent failure.
            runCatching { onSlow() }
            task.get()
        }
    } catch (e: ExecutionException) {
        throw e.cause ?: e
    } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        throw e
    }
}
