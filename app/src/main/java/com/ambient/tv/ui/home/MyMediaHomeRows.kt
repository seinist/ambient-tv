package com.ambient.tv.ui.home

import android.content.Context
import com.ambient.tv.data.local.HomeRowDefinition
import com.ambient.tv.data.mymedia.MyMediaRepository
import com.ambient.tv.ui.common.ContentRowData
import com.ambient.tv.ui.common.MediaTileStyle
import com.ambient.tv.ui.common.displayTitle

/**
 * My Media's Home rows: continue watching, recently added films and shows, new episodes. They
 * come from the local database (no network), so they are built in one go.
 */
internal suspend fun myMediaHomeRows(
    context: Context,
    definitions: List<HomeRowDefinition>,
    repository: MyMediaRepository,
    limit: Int,
): List<ContentRowData> {
    val wanted = definitions.filter { it.enabled && it.system == HomeRowDefinition.SYSTEM_MY_MEDIA }.distinctBy { it.contentKey }
    if (wanted.isEmpty() || !repository.hasLibraries()) return emptyList()
    val sections = repository.getLibrarySections().getOrNull().orEmpty()
    return wanted.mapNotNull { row ->
        val (items, style) = when (row.contentKey) {
            HomeRowDefinition.MY_MEDIA_CONTINUE -> repository.getOnDeck().getOrNull().orEmpty() to MediaTileStyle.CONTINUE
            HomeRowDefinition.MY_MEDIA_EPISODES -> sections.filter { it.type == "show" }
                .flatMap { repository.getRecentEpisodes(it.key, limit).getOrNull().orEmpty() }
                .sortedByDescending { it.addedAt ?: 0L } to MediaTileStyle.EPISODE
            HomeRowDefinition.MY_MEDIA_RECENT -> sections.filter { it.type != "artist" }
                .flatMap { repository.getSectionPreview(it.key, "addedAt:desc", limit).getOrNull().orEmpty() }
                .sortedByDescending { it.addedAt ?: 0L } to MediaTileStyle.AUTO
            else -> return@mapNotNull null
        }
        if (items.isEmpty()) return@mapNotNull null
        val tileStyle = when (row.displayMode) {
            HomeRowDefinition.DISPLAY_LANDSCAPE -> MediaTileStyle.LANDSCAPE
            else -> style
        }
        ContentRowData(row.displayTitle(context), items.take(limit), tileStyle, "${HomeRowDefinition.SYSTEM_MY_MEDIA}.${row.contentKey}",
            showDescription = row.contentKey != HomeRowDefinition.MY_MEDIA_CONTINUE)
    }
}
