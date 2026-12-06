package com.ambient.tv.data.browse

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** Wait for navigation to settle without periodically waking the waiting coroutine. */
internal class BrowseQuietWindow(private val nowMs: () -> Long) {
    val scrolling = AtomicInteger()
    private val changes = MutableStateFlow(0L)
    @Volatile private var lastInputMs = 0L

    @Synchronized fun interact() {
        lastInputMs = nowMs()
        changes.value += 1
    }

    fun recentlyInteracting(quietMs: Long): Boolean =
        scrolling.get() > 0 || nowMs() - lastInputMs < quietMs

    /** The maximum wait is per pending publication, not restarted by continued input. */
    suspend fun await(quietMs: Long, maxWaitMs: Long) {
        require(quietMs >= 0 && maxWaitMs > 0)
        withTimeoutOrNull(maxWaitMs) {
            while (true) {
                // Read the revision first so an interaction between the condition and
                // subscription is observable even if the notification arrived early.
                val revision = changes.value
                if (scrolling.get() > 0) {
                    changes.first { it != revision }
                } else {
                    val remaining = quietMs - (nowMs() - lastInputMs)
                    if (remaining <= 0) return@withTimeoutOrNull
                    withTimeoutOrNull(remaining) { changes.first { it != revision } }
                }
            }
        }
    }
}
