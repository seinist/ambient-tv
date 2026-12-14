package com.ambient.tv.spotify

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Deliberately not a data class: access tokens must never appear in generated toString output. */
internal class SpotifyAccessLease(val generation: Long, val revision: Long, val token: String)

internal fun spotifyAccessReusableAfter401(
    rejected: SpotifyAccessLease, current: SpotifyAccessLease, expiresAtMs: Long, nowMs: Long,
): Boolean = current.generation == rejected.generation &&
    current.revision != rejected.revision && expiresAtMs - nowMs > 60_000L

/** Inherited by paginated requests and parallel children. */
private class SpotifyRequestOwner(val check: () -> Unit) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<SpotifyRequestOwner>
}

internal suspend fun checkSpotifyRequestCurrent() {
    val context = currentCoroutineContext()
    context.ensureActive()
    context[SpotifyRequestOwner]?.check?.invoke()
}

/** Retain the original account across all attempts. Only the established 401 and read-only
 * 429 recovery policies are permitted; cancellation/other transport errors are never retried.
 */
internal suspend fun <T> spotifyRequest(
    initial: SpotifyAccessLease,
    allowRateRetry: Boolean,
    requireCurrent: (SpotifyAccessLease) -> Unit,
    refresh: suspend (SpotifyAccessLease) -> SpotifyAccessLease,
    wait: (suspend (Long) -> Unit)? = null,
    publish: (SpotifyAccessLease, T) -> Unit = { _, _ -> },
    block: suspend (String) -> T,
): T {
    var access = initial
    var refreshed = false
    var rateRetried = false
    while (true) {
        currentCoroutineContext().ensureActive()
        requireCurrent(access)
        val attempt = access
        val result = try {
            withContext(SpotifyRequestOwner { requireCurrent(attempt) }) { block(attempt.token) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            requireCurrent(access)
            if (error !is SpotifyApiException) throw error
            when {
                error.statusCode == 401 && !refreshed -> {
                    val replacement = refresh(access)
                    // Even a broken implementation of refresh must not cross accounts.
                    if (replacement.generation != initial.generation)
                        throw CancellationException("Spotify authorization changed")
                    access = replacement
                    refreshed = true
                }
                error.statusCode == 429 && allowRateRetry && !rateRetried -> {
                    rateRetried = true
                    val waitMs = (error.retryAfterSeconds ?: 1L).coerceIn(1L, 10L) * 1000L
                    if (wait == null) delay(waitMs) else wait(waitMs)
                }
                else -> throw error
            }
            continue
        }
        // Publication is not a transport attempt. An error here must never replay a write.
        currentCoroutineContext().ensureActive()
        requireCurrent(access)
        publish(access, result)
        return result
    }
}
