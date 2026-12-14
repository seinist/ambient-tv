package com.ambient.tv.ui.home

import android.os.SystemClock
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull

/** Hold the first Home paint for local media and independent shelves, with a bounded fallback. */
internal class HomeColdStartReveal(private val now: () -> Long = SystemClock::elapsedRealtime) {
    var active = false
        private set
    private var waitsForMediaCache = false
    private var startMs = 0L
    private var lastPublicationMs: Long? = null
    private var mediaRestoredMs: Long? = null
    private val changes = Channel<Unit>(Channel.CONFLATED)

    var reason: String = ""
        private set

    val elapsed: Long get() = now() - startMs

    fun begin(mediaConfigured: Boolean) {
        active = true
        waitsForMediaCache = mediaConfigured
        startMs = now()
        lastPublicationMs = null
        mediaRestoredMs = null
        changes.tryReceive()
        reason = ""
    }

    /** A source has handed over rows while the reveal is held. */
    fun published() {
        if (!active) return
        lastPublicationMs = now()
        changes.trySend(Unit)
    }

    /** An empty local cache is a completed read as well. */
    fun mediaCacheRestored() {
        if (!active || mediaRestoredMs != null) return
        mediaRestoredMs = now()
        changes.trySend(Unit)
    }

    suspend fun awaitReady(): Boolean {
        while (active) {
            val remaining = remainingMillis()
            if (remaining == 0L) return true
            withTimeoutOrNull(remaining) { changes.receive() }
        }
        return false
    }

    fun remainingMillis(): Long {
        val time = now()
        val cap = startMs + if (waitsForMediaCache) MEDIA_CAP_MS else CAP_MS
        if (waitsForMediaCache && mediaRestoredMs == null) {
            if (time >= cap) reason = "media cache not read within cap"
            return (cap - time).coerceAtLeast(0)
        }
        val lastEvent = maxOf(lastPublicationMs ?: Long.MIN_VALUE, mediaRestoredMs ?: Long.MIN_VALUE)
        val quiet = lastEvent + QUIET_MS
        if (lastEvent != Long.MIN_VALUE && time >= quiet) {
            reason = "saved shelves together"
            return 0
        }
        if (time >= cap) reason = "cap"
        val deadline = if (lastEvent == Long.MIN_VALUE) cap else minOf(cap, quiet)
        return (deadline - time).coerceAtLeast(0)
    }

    fun end() {
        active = false
        changes.trySend(Unit)
    }

    companion object {
        const val QUIET_MS = 250L
        const val CAP_MS = 1_500L
        const val MEDIA_CAP_MS = 8_000L
    }
}
