package com.ambient.tv.moonlight

import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** Wait for the authoritative native owner, not a possibly failed UI phase. */
internal suspend fun awaitMoonlightOwnerIdle(busy: StateFlow<Boolean>, timeoutMs: Long): Boolean {
    if (!busy.value) return true
    return withTimeoutOrNull(timeoutMs) {
        busy.first { !it }
        true
    } ?: false
}
