package com.ambient.tv.games.library

import kotlinx.coroutines.CancellationException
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
