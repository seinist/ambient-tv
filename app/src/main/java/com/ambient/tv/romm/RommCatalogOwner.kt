package com.ambient.tv.romm

import kotlinx.coroutines.currentCoroutineContext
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

/** Inherited by IO dispatch and every paginated/fallback exchange of an owned operation. */
private class RommRequestOwner(val check: () -> Unit) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<RommRequestOwner>
}

internal suspend fun checkRommRequestCurrent() {
    val context = currentCoroutineContext()
    context.ensureActive()
    context[RommRequestOwner]?.check?.invoke()
}

internal suspend fun <T> withRommRequestOwner(check: () -> Unit, block: suspend () -> T): T =
    withContext(RommRequestOwner(check)) {
        checkRommRequestCurrent()
        block().also { checkRommRequestCurrent() }
    }
