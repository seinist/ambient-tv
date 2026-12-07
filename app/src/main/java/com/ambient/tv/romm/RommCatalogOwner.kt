package com.ambient.tv.romm

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** One request's account and epoch. Never retag a result with a later account's key. */
internal data class RommCatalogOwner<T : Any>(
    val revision: Long,
    val account: T,
    val serverKey: String,
) {
    fun isCurrent(revision: () -> Long, account: () -> T?): Boolean =
        revision() == this.revision && account() == this.account && revision() == this.revision
}

internal fun <T : Any> captureRommCatalogOwner(
    revision: () -> Long, account: () -> T?, key: (T) -> String,
): RommCatalogOwner<T>? {
    val epoch = revision()
    val current = account() ?: return null
    val owner = RommCatalogOwner(epoch, current, key(current))
    return owner.takeIf { it.isCurrent(revision, account) }
}

/** Opening a library must not use a retired account's cache age to admit another account. */
internal suspend fun <T : Any> rommCatalogRefreshNeeded(
    owner: RommCatalogOwner<T>,
    isCurrent: (RommCatalogOwner<T>) -> Boolean,
    fetchedAt: suspend (RommCatalogOwner<T>) -> Long?,
    now: () -> Long,
    maxAgeMs: Long,
): Boolean {
    if (!isCurrent(owner)) return false
    val timestamp = fetchedAt(owner)
    currentCoroutineContext().ensureActive()
    return isCurrent(owner) && (timestamp == null || now() - timestamp > maxAgeMs)
}

/** Inherited by IO dispatch and every paginated/fallback exchange of an owned operation. */
private class RommRequestOwner(val check: () -> Unit) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<RommRequestOwner>
}

internal suspend fun checkRommRequestCurrent() {
    val context = currentCoroutineContext()
    context.ensureActive()
    context[RommRequestOwner]?.check?.invoke()
}

internal suspend fun <T> withRommRequestOwner(
    revision: Long, changes: StateFlow<Long>, check: () -> Unit, block: suspend () -> T,
): T = withContext(RommRequestOwner(check)) {
    checkRommRequestCurrent()
    coroutineScope {
        val work = async(start = CoroutineStart.LAZY) {
            checkRommRequestCurrent()
            block().also { checkRommRequestCurrent() }
        }
        // One transient subscription per operation, no polling. Retiring the account
        // releases a blocked exchange through the structured HTTP cancellation hook.
        val retirement = launch(start = CoroutineStart.UNDISPATCHED) {
            changes.first { it != revision }
            work.cancel(CancellationException("RomM account changed"))
        }
        try {
            work.await().also { checkRommRequestCurrent() }
        } finally {
            retirement.cancel()
        }
    }
}
