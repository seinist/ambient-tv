package com.ambient.tv.ui.search

import com.ambient.tv.spotify.SpotifyBrowseOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * A search belongs to its original account. Opening/cancelling PKCE can retire the
 * request session without retiring that account. Retry that case once; never adopt
 * a replacement account here (the account observer owns that reload).
 */
internal suspend fun <T> loadSpotifySearchForAccount(
    initial: SpotifyBrowseOwner,
    capture: () -> SpotifyBrowseOwner,
    load: suspend (SpotifyBrowseOwner) -> T,
    settleRetired: (SpotifyBrowseOwner) -> Unit,
    publish: (SpotifyBrowseOwner, Result<T>) -> Boolean,
) {
    var request = initial
    repeat(2) { attempt ->
        currentCoroutineContext().ensureActive()
        val result = try {
            Result.success(load(request))
        } catch (cancelled: CancellationException) {
            // Cancellation of this search (query/source/page retirement) is not
            // an API failure. A retired inner authorization request can be retried.
            currentCoroutineContext().ensureActive()
            Result.failure(cancelled)
        } catch (error: Exception) {
            Result.failure(error)
        }
        currentCoroutineContext().ensureActive()
        if (publish(request, result)) return
        val current = capture()
        if (!current.authorized || current.accountGeneration != initial.accountGeneration) return
        if (attempt == 1 || current == request) {
            // No request result is safe to publish now. Settle only this account's
            // status under its account fence, not another request-generation snapshot.
            currentCoroutineContext().ensureActive()
            settleRetired(initial)
            return
        }
        request = current
    }
}

/** A queued tile callback must match the result snapshot, not only the current login. */
internal fun spotifySearchSelectionAllowed(
    owner: SpotifyBrowseOwner,
    displayedAccount: Long?,
    resultAccount: Long?,
    displayedRevision: Long,
    resultRevision: Long,
    present: Boolean,
): Boolean = owner.authorized && displayedAccount != null &&
    displayedAccount == owner.accountGeneration && resultAccount == displayedAccount &&
    displayedRevision == resultRevision && present
