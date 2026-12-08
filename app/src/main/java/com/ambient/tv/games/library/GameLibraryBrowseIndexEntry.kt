package com.ambient.tv.games.library

import com.ambient.tv.domain.model.GameBrowseItem

/** Ordered navigation entry. Keep the title, detailed-list text and exact geometry, but
 * not the full presentation/artwork record for every item in a large library. */
data class GameLibraryBrowseIndexEntry(
    override val fileId: String,
    override val systemId: String,
    override val title: String,
    override val filename: String,
    override val favorite: Boolean,
    override val metadataYear: Int?,
    override val metadataRegion: String?,
    override val coverAspectRatio: Float,
    override val metadataCategory: String? = null,
) : LocalGameBrowseItem {
    override val coverPath: String? get() = null
    override val backdropPath: String? get() = null
    override val coverModel: Any? get() = null

    /** Pending batched metadata may update a card before the next ordered revision. */
    internal fun matches(card: GameLibraryBrowseCard): Boolean =
        fileId == card.fileId && systemId == card.systemId && title == card.title &&
            filename == card.filename && favorite == card.favorite && metadataYear == card.metadataYear &&
            metadataRegion == card.metadataRegion && coverAspectRatio == card.coverAspectRatio &&
            metadataCategory == card.metadataCategory
}

internal data class GameLibraryBrowseSnapshot(
    val cards: List<GameLibraryBrowseCard>?,
    val index: List<GameLibraryBrowseIndexEntry>?,
    val initialCards: List<GameLibraryBrowseCard>,
    val revision: GameLibraryRevision,
    val titleStyle: String,
) {
    val entries: List<GameBrowseItem> get() = index ?: cards.orEmpty()
}

internal const val GAME_BROWSE_COMPACT_LIMIT = 512
internal const val GAME_BROWSE_WINDOW_LIMIT = 96
internal const val GAME_BROWSE_QUERY_BATCH = 64

/**
 * Select a bounded initial window by stable IDs. Old active/focused cards win over
 * the head of the new order. No OFFSET walk, full ID set, or per-item database lookup.
 */
internal fun initialGameBrowseWindowIds(
    entries: List<GameLibraryBrowseIndexEntry>,
    preferredIds: List<String>,
    limit: Int = GAME_BROWSE_WINDOW_LIMIT,
): List<String> {
    require(limit in 1..GAME_BROWSE_WINDOW_LIMIT)
    val preferred = preferredIds.asSequence().distinct().take(limit).toList()
    val missing = preferred.toMutableSet()
    val present = HashSet<String>(preferred.size)
    if (missing.isNotEmpty()) for (entry in entries) {
        if (missing.remove(entry.fileId)) present += entry.fileId
        if (missing.isEmpty()) break
    }
    val chosen = LinkedHashSet<String>(limit)
    preferred.forEach { if (it in present) chosen += it }
    for (entry in entries) {
        if (chosen.size == limit) break
        chosen += entry.fileId
    }
    return chosen.toList()
}
