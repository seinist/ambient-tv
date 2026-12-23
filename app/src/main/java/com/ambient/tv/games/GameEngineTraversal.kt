package com.ambient.tv.games

import com.ambient.tv.data.files.FileEntry
import com.ambient.tv.data.files.FileListing
import com.ambient.tv.data.files.ManagedGameContentSource
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class EngineContentPlan(
    val assets: Map<String, FileEntry>, val selected: String, val totalBytes: Long,
)

/** Enumerate the bounded engine tree before touching a local cache. */
internal suspend fun collectEngineContent(
    entry: FileEntry, systemId: String, maxBytes: Long,
    list: suspend (String, Int) -> FileListing,
): EngineContentPlan {
    currentCoroutineContext().ensureActive()
    require(maxBytes >= 0)
    if (entry.directory) throw IOException("Selected engine content is not a file")
    val parent = entry.path.substringBeforeLast('/', "")
    val parentName = parent.substringAfterLast('/').substringAfterLast(':')
    val base = engineContentRoot(systemId, parentName)
        ?: throw IOException("Place engine packs in their dedicated data directories (id1, baseq2, baseq3 or base); " +
            "mixed ROM folders are not supported (pack folder: \"$parentName\")")
    // Signed-package data already lives in an isolated tree, so unlike an arbitrary NAS
    // folder, preserve its full layout. Never merge with adjacent installed games.
    val managed = entry.sourceId == ManagedGameContentSource.ID
    val managedRoot = if (managed) {
        val segments = entry.path.split('/')
        if (segments.size < 3 || segments.first() != systemId ||
            safeGameCacheRelativePath(entry.path) != entry.path)
            throw IOException("Invalid managed engine content path")
        segments.take(2).joinToString("/")
    } else null
    val assets = linkedMapOf<String, FileEntry>()
    val folded = hashSetOf<String>()
    val directories = hashSetOf<String>()
    val files = hashSetOf<String>()
    var visited = 0
    var total = 0L
    suspend fun collect(remote: String, relative: String, depth: Int) {
        currentCoroutineContext().ensureActive()
        if (depth > 8) throw IOException("Engine content directory is too deeply nested")
        if (!directories.add(remote)) throw IOException("Repeated engine content directory")
        val listing = list(remote, 4096)
        currentCoroutineContext().ensureActive()
        if (listing.more || listing.entries.size > 4096)
            throw IOException("Engine content directory has too many entries")
        for (child in listing.entries) {
            currentCoroutineContext().ensureActive()
            if (++visited > 4096) throw IOException("Engine content has too many entries")
            if (child.sourceId != entry.sourceId) throw IOException("Unexpected engine content source")
            // Hidden entries (".DS_Store", "._file", ".git") are never engine data: leave them behind
            // instead of rejecting the folder; the selected file itself is never skipped.
            if (child.name.startsWith(".") && child.path != entry.path) continue
            val name = safeGameCacheRelativePath(child.name)
                ?.takeIf { it == child.name && '/' !in it }
                ?: throw IOException("Unsafe engine content path")
            if (managed && child.path != "$remote/$name") throw IOException("Unexpected managed content path")
            val stagedName = if (child.directory) quakePakDirectory(systemId, name, managed && depth == 0)
                else quakePakFilename(systemId, name)
            val dest = if (relative.isEmpty()) stagedName else "$relative/$stagedName"
            if (child.directory) {
                if (managed || engineContentDirectoryAllowed(systemId, name, depth)) {
                    if (!folded.add(dest.lowercase(Locale.ROOT)))
                        throw IOException("Colliding engine content path: $dest")
                    collect(child.path, dest, depth + 1)
                }
            } else {
                if (!managed && !engineContentFileAllowed(systemId, name) && child.path != entry.path) continue
                if (!folded.add(dest.lowercase(Locale.ROOT)) || !files.add(child.path))
                    throw IOException("Colliding engine content path: $dest")
                if (child.size < 0 || child.size > maxBytes - total)
                    throw IOException("Engine content exceeds the 4 GiB cache limit")
                total += child.size
                assets[dest] = child
            }
        }
    }
    if (managedRoot != null) {
        collect(managedRoot, "", 0)
    } else if (systemId == "tombraider") {
        // The levels sit in DATA/ below the game folder; OpenLara reads that folder's audio,
        // FMV and cutscene folders beside it, so the game folder is the staging root.
        val game = parent.substringBeforeLast('/', "")
        if (game.isEmpty()) throw IOException("Place Tomb Raider's DATA folder inside its game folder")
        collect(game, "", 0)
    } else {
        collect(parent, base, 0)
    }
    // Quake mission packs require the original game directory alongside the expansion.
    val original = when (systemId) {
        "quake" -> "id1"
        "quake2" -> "baseq2"
        "quake3" -> "baseq3"
        "doom3" -> "base"
        else -> null
    }
    if (original != null && base != original && managedRoot != null) {
        if (assets.keys.none { it.startsWith("$original/", ignoreCase = true) })
            throw IOException("Game expansion requires a sibling $original directory")
    } else if (original != null && base != original) {
        val root = parent.substringBeforeLast('/', "")
        currentCoroutineContext().ensureActive()
        val siblings = list(root, 4096)
        currentCoroutineContext().ensureActive()
        if (siblings.more || siblings.entries.size > 4096) throw IOException("Quake data root has too many entries")
        val directory = siblings.entries.singleOrNull { it.directory && it.name.equals(original, true) }
            ?: throw IOException("Game expansion requires a sibling $original directory")
        if (directory.sourceId != entry.sourceId) throw IOException("Unexpected engine content source")
        collect(directory.path, original, 0)
    }
    currentCoroutineContext().ensureActive()
    val selected = assets.entries.singleOrNull { it.value.path == entry.path }
        ?: throw IOException("Selected engine content is missing")
    requireEngineAssetUnchanged(entry, selected.value)
    return EngineContentPlan(assets, selected.key, total)
}
