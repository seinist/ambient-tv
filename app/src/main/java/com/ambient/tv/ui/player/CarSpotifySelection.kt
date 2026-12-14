package com.ambient.tv.ui.player

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * A Spotify start from Android Auto completes asynchronously. Only its still-current
 * selection may restore the previous media-session owner when the start fails.
 */
internal class CarSpotifySelection {
    internal data class Request(val generation: Long, val previousAccount: Long?) {
        val previousActive: Boolean get() = previousAccount != null
    }

    private var generation = 0L
    private var confirmedAccount: Long? = null
    var accountGeneration: Long? = null
        private set
    val active: Boolean get() = accountGeneration != null

    /** A confirmed selection survives same-account credential rotation, not replacement. */
    fun ownsAccount(account: Long, authorized: Boolean): Boolean =
        authorized && accountGeneration == account

    fun begin(account: Long): Request {
        // A pending start is not a playable session to restore. A confirmed
        // session belonging to another account must not be resurrected either.
        val previous = confirmedAccount?.takeIf { it == account }
        confirmedAccount = previous
        accountGeneration = account
        return Request(++generation, previous)
    }

    /** Another source, user Stop or a newer playback generation supersedes pending starts. */
    fun clear() {
        accountGeneration = null
        confirmedAccount = null
        generation++
    }

    fun confirm(request: Request) {
        if (active && request.generation == generation) confirmedAccount = accountGeneration
    }

    /** Return true only when this failure belongs to the current selection. */
    fun rollbackFailed(request: Request): Boolean {
        if (!active || request.generation != generation) return false
        accountGeneration = request.previousAccount
        confirmedAccount = request.previousAccount
        generation++
        return true
    }
}

/**
 * A repository start runs in a separate scope. Account retirement or a cancelled start
 * can terminate the Job without invoking its result callback. Never strand the media
 * session waiting for that callback, and cancel only this start when its caller leaves.
 */
internal suspend fun awaitCarSpotifyStart(operation: Job, result: CompletableDeferred<Boolean>): Boolean {
    val completion = operation.invokeOnCompletion { cause ->
        if (cause == null) result.complete(false) else result.completeExceptionally(cause)
    }
    try {
        // Deferred.await's already-completed fast path need not suspend/check cancellation.
        currentCoroutineContext().ensureActive()
        val success = result.await()
        currentCoroutineContext().ensureActive()
        return success
    } catch (cancelled: CancellationException) {
        operation.cancel()
        throw cancelled
    } finally {
        completion.dispose()
    }
}

/** A pending start may already have reached Connect. Its cleanup must remain owner-bound. */
internal fun cleanupPendingCarSpotify(
    stopRequested: Boolean,
    previouslyConfirmed: Boolean,
    withCurrentOwner: (() -> Unit) -> Boolean,
    stop: () -> Unit,
    pause: () -> Unit,
): Boolean = withCurrentOwner {
    if (stopRequested || !previouslyConfirmed) stop() else pause()
}
