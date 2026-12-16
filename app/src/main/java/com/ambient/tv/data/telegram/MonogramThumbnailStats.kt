package com.ambient.tv.data.telegram

/**
 * Diagnostics for Monogram card images that needed Telegram (disk hits are not counted): one
 * line per slow or failed download and per FLOOD_WAIT, plus a summary every [SUMMARY_EVERY]
 * downloads, so the diagnostic export shows where the time went without one line per card.
 */
internal class MonogramThumbnailStats(private val log: (String) -> Unit = {
    timber.log.Timber.tag("monogram").i(it)
}) {
    private val lock = Any()
    private val durations = ArrayList<Long>(SUMMARY_EVERY)
    // Only visible cards: a prefetch also waits for idle input and catalog calls by design.
    private var visibleWaits = 0L
    private var visible = 0
    private var misses = 0
    private var failures = 0

    /** [queuedAt]: when the card asked; [startedAt]: when its request was admitted. */
    fun loaded(target: Int, foreground: Boolean, queuedAt: Long, startedAt: Long, found: Boolean,
        now: Long = android.os.SystemClock.elapsedRealtime()) {
        val load = now - startedAt
        val wait = startedAt - queuedAt
        if (load >= SLOW_MS) log("thumbnail slow: target=$target ${lane(foreground)} wait=${wait}ms load=${load}ms found=$found")
        record(load, wait, foreground, miss = !found, failure = false)
    }

    fun failed(target: Int, foreground: Boolean, queuedAt: Long, startedAt: Long, failure: Exception,
        now: Long = android.os.SystemClock.elapsedRealtime()) {
        val load = now - startedAt
        val kind = classifyTelegramFailure(failure.message)
        val reason = if (kind == TelegramFailureKind.FLOOD)
            "FLOOD_WAIT ${telegramFloodWaitSeconds(failure.message) ?: "?"} s" else failure.javaClass.simpleName
        log("thumbnail failed: target=$target ${lane(foreground)} wait=${startedAt - queuedAt}ms load=${load}ms reason=$reason")
        record(load, startedAt - queuedAt, foreground, miss = false, failure = true)
    }

    private fun record(load: Long, wait: Long, foreground: Boolean, miss: Boolean, failure: Boolean) {
        val summary = synchronized(lock) {
            durations += load
            if (foreground) { visibleWaits += wait; visible++ }
            if (miss) misses++
            if (failure) failures++
            if (durations.size < SUMMARY_EVERY) null else {
                val sorted = durations.sorted()
                val visibleWait = if (visible == 0) "-" else "${visibleWaits / visible}ms"
                ("thumbnails: ${sorted.size} downloads (visible $visible) median=${sorted[sorted.size / 2]}ms " +
                    "max=${sorted.last()}ms visibleWait=$visibleWait missing=$misses failed=$failures")
                    .also { durations.clear(); visibleWaits = 0; visible = 0; misses = 0; failures = 0 }
            }
        }
        summary?.let(log)
    }

    private fun lane(foreground: Boolean) = if (foreground) "visible" else "prefetch"

    companion object {
        const val SUMMARY_EVERY = 25
        const val SLOW_MS = 1_500L
    }
}
