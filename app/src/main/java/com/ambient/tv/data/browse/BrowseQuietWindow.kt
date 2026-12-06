package com.ambient.tv.data.browse

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** Wait for navigation to settle without periodically waking the waiting coroutine. */
internal class BrowseQuietWindow(private val nowMs: () -> Long) {
    val scrolling = AtomicInteger()
    private val changes = MutableStateFlow(0L)
    val revisions: StateFlow<Long> get() = changes
    @Volatile private var lastInputMs = 0L

    @Synchronized fun interact() {
        lastInputMs = nowMs()
        changes.value += 1
    }

    /** Signal a non-input state transition without extending the navigation quiet window. */
    @Synchronized fun signal() {
        changes.value += 1
    }

    fun recentlyInteracting(quietMs: Long): Boolean =
        scrolling.get() > 0 || nowMs() - lastInputMs < quietMs

    private fun quietDelayMs(quietMs: Long): Long? =
        if (scrolling.get() > 0) null else (quietMs - (nowMs() - lastInputMs)).coerceAtLeast(0L)

    /**
     * Wait for optional-work admission. Only subscribe while someone is waiting; a new
     * activity/priority/owner event cancels the outstanding quiet deadline immediately.
     * Consumers must recheck their authority before starting work after a suspension.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun awaitAdmission(
        quietMs: Long,
        externalChanges: Flow<Boolean>,
        override: Flow<Boolean>,
        ready: () -> Boolean,
        unrestricted: () -> Boolean = { false },
        additionalDelayMs: () -> Long? = { 0L },
        respectNavigation: Boolean = true,
    ) {
        require(quietMs >= 0L)
        combine(revisions, externalChanges, override) { _, _, bypass -> bypass }
            .transformLatest { bypass ->
                if (bypass || unrestricted()) {
                    emit(Unit)
                } else {
                    while (ready()) {
                        val quietRemaining = if (respectNavigation) quietDelayMs(quietMs) ?: break else 0L
                        val additionalRemaining = additionalDelayMs() ?: break
                        val remaining = maxOf(quietRemaining, additionalRemaining)
                        if (remaining <= 0L) {
                            emit(Unit)
                            break
                        }
                        delay(remaining)
                        // Re-read both deadlines: a new pressure or input event may have
                        // arrived just as the old timer completed.
                    }
                }
            }.first()
    }

    /** Focus paging is cancelled on owner changes; wait only for the last scroll owner to leave. */
    suspend fun awaitScrollIdle() {
        currentCoroutineContext().ensureActive()
        if (scrolling.get() == 0) return
        revisions.first { scrolling.get() == 0 }
    }

    /** The maximum wait is per pending publication, not restarted by continued input. */
    suspend fun await(quietMs: Long, maxWaitMs: Long) {
        require(quietMs >= 0 && maxWaitMs > 0)
        currentCoroutineContext().ensureActive()
        if (!recentlyInteracting(quietMs)) return
        // Optional prefill may wait indefinitely, but must not install a huge timer.
        if (maxWaitMs == Long.MAX_VALUE) awaitQuiet(quietMs)
        else withTimeoutOrNull(maxWaitMs) { awaitQuiet(quietMs) }
    }

    private suspend fun awaitQuiet(quietMs: Long) {
        while (true) {
            // Read the revision first so an interaction between the condition and
            // subscription is observable even if the notification arrived early.
            val revision = changes.value
            if (scrolling.get() > 0) {
                changes.first { it != revision }
            } else {
                val remaining = quietMs - (nowMs() - lastInputMs)
                if (remaining <= 0) return
                withTimeoutOrNull(remaining) { changes.first { it != revision } }
            }
        }
    }
}
