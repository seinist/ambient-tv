package com.ambient.tv.romm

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
