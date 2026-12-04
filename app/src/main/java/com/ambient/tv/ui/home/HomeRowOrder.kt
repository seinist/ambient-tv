package com.ambient.tv.ui.home

import com.ambient.tv.data.local.HomeRowDefinition

/**
 * The Home widget ("system.contentKey") a content row was built from. Widgets that fan out into
 * several rows name them with a prefix; every other row is named after its widget.
 */
internal fun homeRowSource(rowId: String): String {
    val system = rowId.substringBefore('.')
    val row = rowId.substringAfter('.', "")
    val contentKey = when {
        row.startsWith("recent") -> "recent"
        row.startsWith("collection.") -> "collections"
        row.startsWith("library.") -> "libraries"
        row.startsWith("hub.") -> HomeRowDefinition.CONTENT_HUBS
        else -> row
    }
    return "$system.$contentKey"
}

/** Configured-source fallback when there is no browse snapshot; cached shelves need no extra rows. */
internal fun homeOfflineReconnectSystems(
    definitions: List<HomeRowDefinition>,
    offline: Set<String>,
    hasSavedContent: Boolean = false,
): List<String> = if (hasSavedContent) emptyList() else definitions.asSequence()
    .filter { it.enabled && it.system in offline }
    .map { it.system }
    .distinct()
    .toList()

internal fun orderedHomeRowKeys(
    definitions: List<HomeRowDefinition>, contentIds: List<String>, shortcuts: List<HomeRowDefinition>,
    hasLive: Boolean, hasRecent: Boolean, tvRowSources: Map<String, String> = emptyMap(),
    offlineSystems: List<String> = emptyList(),
): List<String> {
    val order = definitions.filter { it.enabled }.distinctBy { it.system to it.contentKey }.withIndex().associate { "${it.value.system}.${it.value.contentKey}" to it.index }
    val groups = homeRowKeySources(contentIds, shortcuts, hasLive, hasRecent, tvRowSources, offlineSystems, definitions)
    return groups.keys.sortedBy { order[groups[it]] ?: Int.MAX_VALUE }
}

/**
 * Systems whose Home shelves hide while unavailable: only web feeds (no internet, no use).
 * A media server, TVHeadend or RomM keeps its saved shelves in place while it is offline or
 * waking, so nothing on Home jumps when a server sleeps, wakes or stays down.
 */
internal fun homeHiddenSystems(unavailable: Set<String>): Set<String> =
    unavailable.filterTo(hashSetOf()) { it in com.ambient.tv.data.browse.ONLINE_SERVICE_KEYS }

/** Availability only affects visibility, never the saved source data or other shelves. */
internal fun homeRowVisible(rowId: String, unavailable: Set<String>, systemActive: (String) -> Boolean): Boolean {
    if (rowId == HOME_PROGRAMME_REMINDER_ROW) return true
    val system = rowId.substringBefore('.')
    return system !in unavailable && systemActive(system)
}

/** The widget source of every key [orderedHomeRowKeys] can produce. */
internal fun homeRowKeySources(
    contentIds: List<String>, shortcuts: List<HomeRowDefinition>,
    hasLive: Boolean, hasRecent: Boolean, tvRowSources: Map<String, String> = emptyMap(),
    offlineSystems: List<String> = emptyList(), definitions: List<HomeRowDefinition> = emptyList(),
): Map<String, String> = buildMap {
    if (hasLive) put("live-tv", "tvheadend.live")
    if (hasRecent) put("recent-tv", "tvheadend.recent_channels")
    putAll(tvRowSources)
    shortcuts.forEach { put("shortcut:${it.id}", "${it.system}.${it.contentKey}") }
    contentIds.forEach { id -> put(id, homeRowSource(id)) }
    // Reconnect rows participate in editor order instead of being appended after Live TV.
    offlineSystems.forEach { system ->
        definitions.firstOrNull { it.enabled && it.system == system }?.let { first ->
            put(HOME_OFFLINE_ROW_PREFIX + system, "$system.${first.contentKey}")
        }
    }
}

/** Editor position of every Home row key (rows of one widget share it); unknown keys go last. */
internal fun homeRowKeyOrder(
    definitions: List<HomeRowDefinition>,
    keySources: Map<String, String>,
): (String) -> Int {
    val order = definitions.filter { it.enabled }.distinctBy { it.system to it.contentKey }.withIndex()
        .associate { "${it.value.system}.${it.value.contentKey}" to it.index }
    return { key -> keySources[key]?.let(order::get) ?: Int.MAX_VALUE }
}

/**
 * Editor position of the first row that can be used right now (or of the first row when none
 * can). Fixing it also keeps a row that arrives later with an earlier place from becoming the
 * start: it joins the ring just above the start row instead of pulling the view up.
 */
internal fun homeStartRowAnchor(rowKeys: List<String>, order: (String) -> Int, unusable: (String) -> Boolean): Int? {
    val first = rowKeys.firstOrNull { !unusable(it) } ?: rowKeys.firstOrNull() ?: return null
    return order(first).takeIf { it != Int.MAX_VALUE }
}

/**
 * Starts the ring at [anchor] (an editor position) without changing any neighbour. Rows that
 * arrive later fall into their editor place; the anchor's own row may be gone meanwhile.
 */
internal fun rotateHomeRowKeys(rowKeys: List<String>, order: (String) -> Int, anchor: Int?): List<String> {
    if (anchor == null || rowKeys.size < 2) return rowKeys
    val start = rowKeys.indexOfFirst { order(it) >= anchor }
    if (start <= 0) return rowKeys
    return rowKeys.subList(start, rowKeys.size) + rowKeys.subList(0, start)
}
