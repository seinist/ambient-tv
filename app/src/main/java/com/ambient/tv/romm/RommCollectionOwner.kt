package com.ambient.tv.romm

/** Only select a collection whose owner is established by the authenticated profile.
 * Older servers can omit numeric IDs (zero). A missing or differently cased name is
 * not evidence of ownership; a positive ID mismatch cannot be rescued by a name.
 */
internal enum class RommCollectionOwnership { OWNED, FOREIGN, UNKNOWN }

internal fun rommCollectionOwnership(
    authenticatedId: Long,
    authenticatedName: String,
    ownerId: Long,
    ownerName: String,
): RommCollectionOwnership {
    if (authenticatedId < 0L || ownerId < 0L) return RommCollectionOwnership.UNKNOWN
    if (authenticatedId > 0L && ownerId > 0L) {
        return if (authenticatedId == ownerId) RommCollectionOwnership.OWNED else RommCollectionOwnership.FOREIGN
    }
    if (authenticatedName.isBlank() || ownerName.isBlank()) return RommCollectionOwnership.UNKNOWN
    return if (ownerName == authenticatedName) RommCollectionOwnership.OWNED else RommCollectionOwnership.FOREIGN
}
