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
    internal data class Request(val generation: Long, val previousActive: Boolean)

    private var generation = 0L
    private var confirmed = false
    var active: Boolean = false
        private set

    fun begin(): Request {
        // An earlier pending start is not a playable Spotify session to restore.
        val previous = confirmed
        active = true
        return Request(++generation, previous)
    }

    /** Another source, user Stop or a newer playback generation supersedes pending starts. */
    fun clear() {
        active = false
        confirmed = false
        generation++
    }

    fun confirm(request: Request) {
        if (active && request.generation == generation) confirmed = true
    }

    /** Return true only when this failure belongs to the current selection. */
    fun rollbackFailed(request: Request): Boolean {
        if (!active || request.generation != generation) return false
        active = request.previousActive
        confirmed = request.previousActive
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
