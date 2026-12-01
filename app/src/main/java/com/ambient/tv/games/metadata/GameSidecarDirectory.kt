package com.ambient.tv.games.metadata

import com.ambient.tv.data.files.FileEntry
import com.ambient.tv.data.files.FilePaths

/** SAF providers can expose multiple children with the same display name. Never let
 * listing order choose which document supplies metadata or artwork. */
internal fun <T> uniqueGameSidecarEntries(entries: Iterable<T>, nameOf: (T) -> String): Map<String, T> {
    val result = LinkedHashMap<String, T>()
    val ambiguous = HashSet<String>()
    for (entry in entries) {
        val name = nameOf(entry)
        if (name in ambiguous) continue
        if (result.containsKey(name)) {
            result.remove(name)
            ambiguous.add(name)
        } else {
            result[name] = entry
        }
    }
    return result
}

/** Validate the actual backend entry, not just the requested display name. SAF document IDs
 * are opaque, whereas every network backend uses FilePaths.child for direct children. */
internal fun validatedGameSidecarEntries(
    entries: List<FileEntry>, sourceId: String, parent: String, localSaf: Boolean,
    checkActive: () -> Unit,
): Map<String, FileEntry> {
    val paths = HashSet<String>()
    val ambiguousPaths = HashSet<String>()
    val valid = ArrayList<FileEntry>()
    for (entry in entries) {
        checkActive()
        if (entry.sourceId != sourceId || entry.path == parent ||
            !validSidecarText(entry.path, 16_384) || !validSidecarText(entry.name, 4096) ||
            entry.name == "." || entry.name == ".." ||
            entry.name.any { it == '/' || it == '\\' || it == ':' }) continue
        if (!localSaf && entry.path != FilePaths.child(parent, entry.name)) continue
        if (!paths.add(entry.path)) ambiguousPaths.add(entry.path)
        valid.add(entry)
    }
    // Duplicate paths with different display names are just as ambiguous as duplicate names.
    val unique = uniqueGameSidecarEntries(valid) {
        checkActive()
        if (!it.directory && it.name.equals("gamelist.xml", true)) "gamelist.xml" else it.name
    }
    return unique.filterValues {
        checkActive()
        it.path !in ambiguousPaths
    }.also { checkActive() }
}

private fun validSidecarText(value: String, maxChars: Int): Boolean {
    if (value.isBlank() || value.length > maxChars) return false
    var index = 0
    while (index < value.length) {
        val ch = value[index++]
        if (ch.isISOControl()) return false
        if (ch.isHighSurrogate()) {
            if (index == value.length || !value[index++].isLowSurrogate()) return false
        } else if (ch.isLowSurrogate()) return false
    }
    return true
}

/** SAF can return an ancestor document under a different name. Never revisit it or walk
 * an arbitrarily deep reference; direct network paths also use this bounded traversal. */
internal suspend fun resolveGameSidecarEntry(
    root: String, parts: List<String>, directory: suspend (String) -> Map<String, FileEntry>,
): FileEntry? {
    if (parts.size !in 1..64) return null
    val visited = hashSetOf(root)
    var parent = root
    for ((index, name) in parts.withIndex()) {
        val child = directory(parent)[name] ?: return null
        if (!visited.add(child.path)) return null
        if (index == parts.lastIndex) return child
        if (!child.directory) return null
        parent = child.path
    }
    return null
}
