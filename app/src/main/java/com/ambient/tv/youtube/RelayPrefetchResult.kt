package com.ambient.tv.youtube

import java.io.Closeable
import java.io.IOException
import java.util.concurrent.CountDownLatch

/**
 * Single-consumer response handoff. The producer owns a response until
 * publication, then await or cancellation takes ownership exactly once.
 * A response arriving after cancellation is closed by the producer.
 */
internal class RelayPrefetchResult<T : Closeable> {
    private val lock = Any()
    private val ready = CountDownLatch(1)
    private var value: T? = null
    private var failure: Exception? = null
    private var terminal = false
    private var taken = false

    fun publish(response: T) {
        val discard = synchronized(lock) {
            if (terminal) true
            else {
                value = response
                terminal = true
                ready.countDown()
                false
            }
        }
        if (discard) close(response)
    }

    fun fail(error: Exception) {
        synchronized(lock) {
            if (!terminal) {
                failure = error
                terminal = true
                ready.countDown()
            }
        }
    }

    fun await(): T {
        try {
            ready.await()
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IOException("Relay prefetch interrupted", error)
        }
        return synchronized(lock) {
            if (taken) throw IOException("Relay prefetch already consumed")
            taken = true
            value?.also { value = null } ?: throw (failure as? IOException
                ?: IOException("Relay prefetch unavailable", failure))
        }
    }

    fun cancel() {
        val discard = synchronized(lock) {
            terminal = true
            taken = true
            ready.countDown()
            value.also { value = null }
        }
        discard?.let(::close)
    }

    private fun close(response: T) {
        try { response.close() } catch (_: Exception) {}
    }
}
