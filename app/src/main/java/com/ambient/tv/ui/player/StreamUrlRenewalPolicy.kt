package com.ambient.tv.ui.player

/** Shared bounded per-player URL renewal state, independent of the selected HTTP transport. */
internal class StreamUrlRenewalPolicy(
    private val waiterTimeoutMs: Long = 30_000L,
    private val renew: (String) -> String?,
) {
    init { require(waiterTimeoutMs > 0) }
    private val replacements = LinkedHashMap<String, String>()
    private val attempted = LinkedHashMap<String, Long>()
    // A replacement may itself be refused. Bound the total number of format requests
    // across changing signed URLs and concurrent audio/video/segment loads.
    private val renewalTimes = ArrayDeque<Long>()
    private val inFlight = HashMap<String, java.util.concurrent.CompletableFuture<String?>>()
    private companion object {
        val workers = java.util.concurrent.ThreadPoolExecutor(
            0, 4, 30L, java.util.concurrent.TimeUnit.SECONDS,
            java.util.concurrent.SynchronousQueue<Runnable>(),
            { work -> Thread(work, "media-url-renewal").apply { isDaemon = true } },
            java.util.concurrent.ThreadPoolExecutor.AbortPolicy(),
        )
    }

    @Synchronized fun current(url: String): String = replacements[url] ?: url

    fun replacement(original: String, failed: String): String? {
        val (flight, owner) = synchronized(this) {
            current(original).takeIf { it != failed }?.let { return it }
            inFlight[failed]?.let { return@synchronized it to false }
            val now = System.nanoTime()
            attempted[failed]?.let { if (now - it < 30_000_000_000L) return null }
            while (renewalTimes.isNotEmpty() && now - renewalTimes.first() >= 30_000_000_000L) renewalTimes.removeFirst()
            if (inFlight.size >= 64 || renewalTimes.size >= 4) return null
            renewalTimes.addLast(now)
            attempted[failed] = now
            while (attempted.size > 64) attempted.remove(attempted.keys.first())
            java.util.concurrent.CompletableFuture<String?>().also { inFlight[failed] = it } to true
        }
        // A provider refresh may perform network I/O. Never hold the cache monitor
        // during that refresh or while another range request waits for the same URL.
        if (owner) {
            try {
                workers.execute {
                    val fresh = runCatching { renew(failed) }.getOrNull()
                        ?.takeIf { it.isNotBlank() && it != failed }
                    synchronized(this) {
                        if (inFlight[failed] === flight) {
                            storeReplacement(original, failed, fresh)
                            inFlight.remove(failed)
                            flight.complete(fresh)
                        }
                    }
                }
            } catch (_: java.util.concurrent.RejectedExecutionException) {
                synchronized(this) {
                    if (inFlight[failed] === flight) inFlight.remove(failed)
                    flight.complete(null)
                }
            }
        }
        val fresh = try {
            flight.get(waiterTimeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            if (owner) synchronized(this) {
                if (inFlight[failed] === flight) {
                    inFlight.remove(failed)
                    flight.complete(null)
                }
            }
            Thread.currentThread().interrupt()
            return null
        } catch (_: java.util.concurrent.TimeoutException) {
            // Only the owner retires the shared flight. A timed-out late result
            // cannot overwrite a later URL; a waiter must not cancel the owner.
            if (owner) synchronized(this) {
                if (inFlight[failed] === flight) {
                    inFlight.remove(failed)
                    flight.complete(null)
                }
            }
            return null
        } catch (_: java.util.concurrent.ExecutionException) {
            return null
        }
        return synchronized(this) { storeReplacement(original, failed, fresh) }
    }

    /** Called under the monitor; never overwrite a newer successful replacement. */
    private fun storeReplacement(original: String, failed: String, fresh: String?): String? {
        current(original).takeIf { it != failed }?.let { return it }
        if (fresh == null) return null
        replacements[original] = fresh
        while (replacements.size > 64) replacements.remove(replacements.keys.first())
        return fresh
    }
}

