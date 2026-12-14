package com.ambient.tv.moonlight

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** Wait for the authoritative native owner, not a possibly failed UI phase. */
internal suspend fun awaitMoonlightOwnerIdle(busy: StateFlow<Boolean>, timeoutMs: Long): Boolean {
    currentCoroutineContext().ensureActive()
    if (!busy.value) return true
    return withTimeoutOrNull(timeoutMs) {
        // A replacement may acquire ownership before the waiter resumes.
        // Recheck the live value; each iteration suspends on an event.
        while (busy.value) busy.first { !it }
        currentCoroutineContext().ensureActive()
        true
    } ?: false
}
