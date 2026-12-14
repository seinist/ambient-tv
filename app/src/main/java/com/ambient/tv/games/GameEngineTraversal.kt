package com.ambient.tv.games

import com.ambient.tv.data.files.FileEntry
import com.ambient.tv.data.files.FileListing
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
        ?: throw IOException("Place Quake PAKs in an id1, baseq2 or dedicated game directory; mixed ROM folders are not supported")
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
            val name = safeGameCacheRelativePath(child.name)
                ?.takeIf { it == child.name && '/' !in it }
                ?: throw IOException("Unsafe engine content path")
            val dest = if (relative.isEmpty()) name else "$relative/$name"
            if (child.directory) {
                if (engineContentDirectoryAllowed(systemId, name, depth)) {
                    if (!folded.add(dest.lowercase(Locale.ROOT)))
                        throw IOException("Colliding engine content path: $dest")
                    collect(child.path, dest, depth + 1)
                }
            } else {
                if (!engineContentFileAllowed(systemId, name) && child.path != entry.path) continue
                if (!folded.add(dest.lowercase(Locale.ROOT)) || !files.add(child.path))
                    throw IOException("Colliding engine content path: $dest")
                if (child.size < 0 || child.size > maxBytes - total)
                    throw IOException("Engine content exceeds the 4 GiB cache limit")
                total += child.size
                assets[dest] = child
            }
        }
    }
    collect(parent, base, 0)
    // Quake mission packs require the original id1 directory alongside the expansion.
    if (systemId == "quake" && base != "id1") {
        val root = parent.substringBeforeLast('/', "")
        currentCoroutineContext().ensureActive()
        val siblings = list(root, 4096)
        currentCoroutineContext().ensureActive()
        if (siblings.more || siblings.entries.size > 4096) throw IOException("Quake data root has too many entries")
        val original = siblings.entries.singleOrNull { it.directory && it.name.equals("id1", true) }
            ?: throw IOException("Quake expansion requires a sibling id1 directory")
        if (original.sourceId != entry.sourceId) throw IOException("Unexpected engine content source")
        collect(original.path, "id1", 0)
    }
    currentCoroutineContext().ensureActive()
    val selected = assets.entries.singleOrNull { it.value.path == entry.path }
        ?: throw IOException("Selected engine content is missing")
    requireEngineAssetUnchanged(entry, selected.value)
    return EngineContentPlan(assets, selected.key, total)
}
