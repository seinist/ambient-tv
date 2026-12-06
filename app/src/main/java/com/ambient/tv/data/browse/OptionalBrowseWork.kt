package com.ambient.tv.data.browse

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** A bounded optional admission wait reacts to source and ownership events, not a polling timer. */
@OptIn(ExperimentalCoroutinesApi::class)
internal suspend fun awaitOptionalBrowseWindow(
    changes: Flow<Unit>,
    current: () -> Boolean,
    available: () -> Boolean,
    idle: () -> Boolean,
    awaitIdle: suspend () -> Unit,
    maxWaitMs: Long,
): Boolean = withTimeoutOrNull(maxWaitMs) {
    changes.transformLatest {
        while (current() && available()) {
            awaitIdle()
            if (current() && available() && idle()) emit(true)
        }
        if (!current()) emit(false)
    }.buffer(0).first { !it || (current() && available() && idle()) }
} == true

/**
 * Close only this optional request on revocation or caller cancellation. The watcher is
 * installed before entering potentially blocking I/O, and runs on IO independently of it.
 * A revoked result is never accepted even if admission is restored before the call returns.
 */
internal suspend fun <T> interruptOptionalBrowseWork(
    changes: Flow<Unit>,
    current: () -> Boolean,
    cancel: () -> Unit,
    block: suspend () -> T,
): T = withContext(Dispatchers.IO) {
    coroutineScope {
        check(current()) { "Optional browse admission lost" }
        val state = AtomicInteger(0) // 0: running, 1: revoked, 2: completed
        val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                changes.first { !current() }
            } finally {
                if (state.compareAndSet(0, 1)) cancel()
            }
        }
        try {
            currentCoroutineContext().ensureActive()
            check(state.get() == 0 && current()) { "Optional browse admission lost" }
            val result = block()
            currentCoroutineContext().ensureActive()
            check(current() && state.compareAndSet(0, 2)) { "Optional browse admission lost" }
            result
        } finally {
            watcher.cancel()
        }
    }
}
