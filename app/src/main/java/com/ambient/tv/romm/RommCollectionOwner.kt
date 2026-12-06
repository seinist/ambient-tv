package com.ambient.tv.romm

/** Only select a collection whose owner is established by the authenticated profile.
 * Older servers can omit numeric IDs (zero). A missing or differently cased name is
 * not evidence of ownership; a positive ID mismatch cannot be rescued by a name.
 */
internal fun rommCollectionBelongsToUser(
    authenticatedId: Long,
    authenticatedName: String,
    ownerId: Long,
    ownerName: String,
): Boolean {
    if (authenticatedId < 0L || ownerId < 0L) return false
    if (authenticatedId > 0L && ownerId > 0L) return authenticatedId == ownerId
    return authenticatedName.isNotBlank() && ownerName == authenticatedName
}
