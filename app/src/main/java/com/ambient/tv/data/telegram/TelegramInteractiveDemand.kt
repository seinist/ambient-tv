package com.ambient.tv.data.telegram

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withTimeoutOrNull

/** Local native RPC demand, separate from the shared browse budget and playback deadlines. */
internal class TelegramInteractiveDemand {
    private val lock = Any()
    private var count = 0
    private val active = MutableStateFlow(false)

    suspend fun <T> track(block: suspend () -> T): T {
        synchronized(lock) { if (++count == 1) active.value = true }
        try { return block() }
        finally { synchronized(lock) { if (--count == 0) active.value = false } }
    }

    suspend fun awaitIdle(maxWaitMs: Long, promoted: StateFlow<Boolean>? = null) {
        if (!active.value || promoted?.value == true) return
        withTimeoutOrNull(maxWaitMs) {
            combine(active, promoted ?: flowOf(false)) { busy, visible -> !busy || visible }.first { it }
        }
    }
}
