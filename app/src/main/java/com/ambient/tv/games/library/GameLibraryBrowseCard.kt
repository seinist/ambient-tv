package com.ambient.tv.games.library

import com.ambient.tv.domain.model.GameBrowseItem

/** Local presentation fields shared by a compact browse card and a complete ROM record. */
interface LocalGameBrowseItem : GameBrowseItem {
    val filename: String
    val metadataRegion: String?
    val coverPath: String?
    val backdropPath: String?
    /** [com.ambient.tv.games.metadata.GameCategory] key; null until a genre is known. */
    val metadataCategory: String? get() = null
}

/**
 * The ordered browse snapshot retains only fields actually rendered by the library.
 * File transport, scan state and detailed metadata stay in SQLite until explicit selection.
 */
data class GameLibraryBrowseCard(
    override val fileId: String,
    override val systemId: String,
    override val title: String,
    override val filename: String,
    override val favorite: Boolean,
    override val metadataYear: Int?,
    override val coverPath: String?,
    override val backdropPath: String?,
    override val metadataRegion: String?,
    override val coverAspectRatio: Float,
    override val metadataCategory: String? = null,
) : LocalGameBrowseItem {
    override val coverModel: Any? get() = coverPath?.let(::gameArtworkModel)
}
