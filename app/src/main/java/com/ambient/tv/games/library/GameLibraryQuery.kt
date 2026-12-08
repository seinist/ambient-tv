package com.ambient.tv.games.library

import java.util.Locale

/** A local catalog request. A null limit deliberately keeps every matching library item. */
data class GameLibraryQuery(
    val section: String = "all",
    val search: String = "",
    val sort: String = "name",
    val descending: Boolean = false,
    val limit: Int? = null,
    val fileId: String? = null,
    /** Folder membership includes overlapping assignments, independently of display deduplication. */
    val folderId: String? = null,
    val afterFileId: String? = null,
)

/** Only catalog-affecting values; unrelated playback/settings preference writes compare equal. */
internal data class GameLibraryRevision(
    val catalog: Long,
    val folders: String,
    val overrides: String,
    val sources: String,
    val sourceScopes: String = "",
)

/** Decode the configuration from one preference-map snapshot, not four independent generations. */
internal fun gameCatalogPreferenceRevision(values: Map<String, *>): GameLibraryRevision = GameLibraryRevision(
    catalog = 0L,
    folders = values["game_library_folders"] as? String ?: "[]",
    overrides = values["game_library_overrides"] as? String ?: "[]",
    sources = values["file_sources"] as? String ?: "[]",
    sourceScopes = values["file_playback_scopes"] as? String ?: "{}",
)

/** Same-selection scan progress may conflate; persisted configuration must not. */
internal fun GameLibraryRevision.browseConfiguration(): GameLibraryRevision = copy(catalog = 0L)

/** Source replacement and portable settings writes share this short admission boundary.
 * Do not hold it across provider IO, catalog scans or an index rebuild. */
internal inline fun <T : Any> withCurrentGameCatalogRevision(
    lock: Any,
    expected: GameLibraryRevision,
    current: () -> GameLibraryRevision,
    action: () -> T,
): T? = synchronized(lock) {
    if (current() != expected) null else action()
}

internal data class GameLibrarySql(val sql: String, val args: Array<String>)

internal enum class GameLibraryProjection { FULL, BROWSE, INDEX }

/**
 * Android SQLite's NOCASE only folds ASCII. Persist Java's single-code-point case fold instead,
 * including final sigma, dotless i and supplementary letters, for literal substring searches.
 * This is not full Unicode case folding (which would turn ß into ss and change contains()).
 */
internal fun gameSearchKey(value: String): String {
    var at = 0
    while (at < value.length) {
        val c = value[at]
        if (c > '\u007f' || c in 'A'..'Z') break
        at++
    }
    if (at == value.length) return value
    return buildString(value.length) {
        append(value, 0, at)
        while (at < value.length) {
            val c = value[at]
            if (c <= '\u007f') {
                append(if (c in 'A'..'Z') (c.code + 32).toChar() else c)
                at++
            } else {
                val point = value.codePointAt(at)
                appendCodePoint(Character.toLowerCase(Character.toUpperCase(point)))
                at += Character.charCount(point)
            }
        }
    }
}

/** The same bucket drives title ordering, the visible index and all alphabet jumps. */
internal fun gameIndexLetter(title: String): Char {
    val initial = title.firstOrNull { !it.isWhitespace() }
    return initial?.takeIf { it.isLetter() }?.uppercaseChar() ?: '#'
}

/** Group digits/symbols before letters, preserving ROOT lowercase UTF-16 order within each group. */
internal fun gameSortKey(value: String): ByteArray {
    val lower = value.lowercase(Locale.ROOT)
    return ByteArray(1 + lower.length * 2).also { bytes ->
        bytes[0] = if (gameIndexLetter(value) == '#') 0 else 1
        lower.forEachIndexed { index, character ->
            bytes[1 + index * 2] = (character.code ushr 8).toByte()
            bytes[2 + index * 2] = character.code.toByte()
        }
    }
}

private val filenameWhitespace = Regex("\\s+")

internal fun gameDisplayFileName(filename: String): String =
    filename.substringBeforeLast('.', filename)
        .replace('_', ' ').replace(filenameWhitespace, " ").trim()

internal fun gameQueryDigest(values: Iterable<String>): String {
    val digest = java.security.MessageDigest.getInstance("SHA-256")
    // UTF-8 conversion replaces isolated UTF-16 surrogates, which would alias
    // different folder, source and projection identities. Hash code units exactly.
    // The same bounded buffer is reused across all fields, including long titles.
    val buffer = ByteArray(512)
    values.forEach { value ->
        val length = value.length
        buffer[0] = (length ushr 24).toByte()
        buffer[1] = (length ushr 16).toByte()
        buffer[2] = (length ushr 8).toByte()
        buffer[3] = length.toByte()
        digest.update(buffer, 0, 4)
        var used = 0
        for (character in value) {
            buffer[used++] = (character.code ushr 8).toByte()
            buffer[used++] = character.code.toByte()
            if (used == buffer.size) {
                digest.update(buffer)
                used = 0
            }
        }
        if (used != 0) digest.update(buffer, 0, used)
    }
    val hex = "0123456789abcdef"
    return buildString(64) {
        digest.digest().forEach { byte ->
            val unsigned = byte.toInt() and 255
            append(hex[unsigned ushr 4]); append(hex[unsigned and 15])
        }
    }
}

internal fun gameLibrarySql(
    query: GameLibraryQuery,
    titleStyle: String,
    projection: GameLibraryProjection = GameLibraryProjection.FULL,
    searchMask: GameSearchMask? = null,
    fileIds: List<String>? = null,
): GameLibrarySql {
    val style = when (titleStyle) { "internal", "filename" -> titleStyle; else -> "auto" }
    val predicates = mutableListOf<String>()
    val args = mutableListOf<String>()
    when (query.section) {
        "all" -> Unit
        "favorites" -> predicates += "q.favorite=1"
        "recent" -> predicates += "q.last_played!=0"
        else -> { predicates += "q.system_id=?"; args += query.section }
    }
    query.fileId?.let { predicates += "q.file_id=?"; args += it }
    if (fileIds != null) {
        require(fileIds.size <= GAME_BROWSE_WINDOW_LIMIT)
        if (fileIds.isEmpty()) predicates += "0"
        else {
            predicates += "q.file_id IN (${fileIds.joinToString(",") { "?" }})"
            args += fileIds
        }
    }
    query.folderId?.let {
        predicates += "EXISTS(SELECT 1 FROM game_entries member WHERE member.folder_id=? AND member.file_id=q.file_id)"
        args += it
    }
    query.afterFileId?.let { predicates += "q.file_id>?"; args += it }
    if (query.search.isNotBlank()) {
        predicates += "(instr(q.search_$style,?)>0 OR instr(q.search_filename_raw,?)>0)"
        val needle = gameSearchKey(query.search)
        args += needle
        args += needle
        if (searchMask != null) {
            predicates += "q.rowid IN (${GameSearchMask.CANDIDATES})"
            args += searchMask.arguments()
        }
    }
    val reversed = query.descending && query.section != "recent"
    val direction = if (reversed) "DESC" else "ASC"
    val recentDirection = if (reversed) "ASC" else "DESC"
    val order = when {
        fileIds != null -> "q.file_id ASC" // Identity index, not this window, owns display order.
        query.folderId != null -> "q.file_id ASC"
        query.section == "recent" -> "q.last_played DESC,q.folder_depth DESC,q.file_id ASC"
        query.sort == "recent" -> "q.last_played $recentDirection,q.sort_$style $direction,q.folder_depth $recentDirection,q.file_id $direction"
        query.sort == "system" -> "q.sort_system $direction,q.sort_$style $direction,q.file_id $direction"
        else -> "q.sort_$style $direction,q.file_id $direction"
    }
    val where = if (predicates.isEmpty()) "" else "WHERE " + predicates.joinToString(" AND ")
    val limit = query.limit?.let { " LIMIT ${it.coerceIn(0, 200_000)}" }.orEmpty()
    // Both projections use exactly the same membership, ordering and tie-breaks.
    // The browse index needs presentation only, not source paths, ROM or scan fields.
    val columns = when (projection) {
        GameLibraryProjection.FULL -> """g.folder_id,g.file_id,g.source_id,g.path,g.filename,g.system_id,
            q.title_$style,g.internal_title,g.file_size,g.modified,q.favorite,q.last_played,
            q.custom_title,g.verified_title,q.metadata_title,q.metadata_year,q.cover_path,q.backdrop_path,
            q.cover_width,q.cover_height,q.metadata_region,q.metadata_platform,g.dat_version,q.metadata_category"""
        GameLibraryProjection.BROWSE -> """q.file_id,q.system_id,q.title_$style,g.filename,
            q.favorite,q.metadata_year,q.cover_path,q.backdrop_path,q.cover_width,q.cover_height,
            q.metadata_region,q.metadata_platform,q.metadata_category"""
        GameLibraryProjection.INDEX -> """q.file_id,q.system_id,q.title_$style,g.filename,
            q.favorite,q.metadata_year,q.cover_width,q.cover_height,q.metadata_region,q.metadata_platform,q.metadata_category"""
    }
    return GameLibrarySql("""SELECT $columns
        FROM game_query q JOIN game_entries g ON g.folder_id=q.folder_id AND g.file_id=q.file_id
        $where ORDER BY $order$limit""".trimIndent(), args.toTypedArray())
}

/** Both plans count a unique (folder_id,file_id) membership against the unique
 * display row. Never count the winning display folder or double-count overlaps. */
internal fun gameFolderCountSql(
    folderId: String,
    systemId: String?,
    membershipFirst: Boolean,
    missingArtwork: Boolean = false,
    backdrops: Boolean = false,
    titleScreens: Boolean = false,
): GameLibrarySql {
    val args = mutableListOf(folderId)
    val sql = buildString {
        if (membershipFirst) {
            // CROSS JOIN fixes the small membership set as the outer loop, even if
            // SQLite's estimates prefer scanning a popular system first.
            append("SELECT COUNT(*) FROM game_entries g CROSS JOIN game_query q ON q.file_id=g.file_id WHERE g.folder_id=?")
        } else {
            append("SELECT COUNT(*) FROM game_query q WHERE EXISTS(SELECT 1 FROM game_entries g WHERE g.folder_id=? AND g.file_id=q.file_id)")
        }
        if (systemId != null) {
            append(" AND q.system_id=?")
            args += systemId
        }
        if (missingArtwork) {
            append(" AND (q.cover_path IS NULL")
            if (backdrops) append(" OR NOT EXISTS(SELECT 1 FROM game_artwork a WHERE a.file_id=q.file_id AND a.kind='backdrop')")
            if (titleScreens) append(" OR NOT EXISTS(SELECT 1 FROM game_artwork a WHERE a.file_id=q.file_id AND a.kind='title')")
            append(")")
        }
    }
    return GameLibrarySql(sql, args.toTypedArray())
}

internal const val GAME_FOLDER_COUNT_PROBE_LIMIT = 2048
