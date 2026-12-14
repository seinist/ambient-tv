package com.ambient.tv.games.library

import android.os.CancellationSignal
import android.os.OperationCanceledException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible

/**
 * Runs a blocking local catalog read on IO; cancelling the caller interrupts it.
 *
 * A pooled IO thread can still carry an interrupt flag that unrelated code left behind (a
 * library or helper that restores the flag after catching InterruptedException). The catalog
 * reads stop on that flag, and [runInterruptible] reports every InterruptedException as a
 * CancellationException, even when nobody cancelled the caller. A collector that rethrows it
 * then ends silently and the page keeps showing "Loading" until a new screen is created.
 * Such a stale interrupt is told apart from real cancellation, cleared, and the read repeated.
 */
internal suspend fun <T> interruptibleCatalogRead(block: () -> T): T {
    try {
        return runInterruptible(Dispatchers.IO) { block() }
    } catch (cancelled: CancellationException) {
        // Real cancellation of the caller: propagate it.
        currentCoroutineContext().ensureActive()
        timber.log.Timber.w(cancelled, "Game catalog read hit a stale thread interrupt; retrying")
    }
    // The retry starts without a flag; only a cancellation from now on can interrupt it.
    return runInterruptible(Dispatchers.IO) {
        Thread.interrupted()
        block()
    }
}

/** A SQLite query must be cancellable before its first cursor row, not just during hydration. */
internal suspend fun <T> cancellableCatalogQuery(block: (CancellationSignal) -> T): T = coroutineScope {
    val signal = CancellationSignal()
    val cancellation = launch(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
        try {
            awaitCancellation()
        } finally {
            signal.cancel()
        }
    }
    try {
        interruptibleCatalogRead { block(signal) }
    } catch (error: OperationCanceledException) {
        currentCoroutineContext().ensureActive()
        throw error
    } finally {
        cancellation.cancel()
    }
}

/**
 * Cancel obsolete section/search/sort requests, but conflate revisions within a selection.
 * Repeated metadata updates must not starve a valid read during a long scan.
 */
internal suspend fun <T : Any, K> Flow<T?>.collectCatalogSelections(
    selectionKey: (T) -> K,
    action: suspend (T) -> Unit,
): Unit = coroutineScope {
    val latest = this@collectCatalogSelections.stateIn(this, SharingStarted.Eagerly, null)
    latest.filterNotNull().distinctUntilChangedBy(selectionKey).collectLatest { initial ->
        val key = selectionKey(initial)
        latest.filterNotNull().filter { selectionKey(it) == key }.collect { action(it) }
    }
}
