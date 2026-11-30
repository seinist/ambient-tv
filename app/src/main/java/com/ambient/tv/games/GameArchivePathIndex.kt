package com.ambient.tv.games

import java.io.InterruptedIOException
import java.util.Locale

/** Validate the same normalized file graph before probing, staging or writing any entry. */
internal class GameArchivePathIndex(private val maxRetainedChars: Int = 8 * 1024 * 1024) {
    init { require(maxRetainedChars > 0) }
    private class Node(val spelling: String, val directory: Boolean) {
        var children: HashMap<String, Node>? = null
    }
    private val root = Node("", true)
    private var nodes = 0
    // Both the original spelling and the case-insensitive lookup key remain in the graph.
    private var retainedChars = 0

    fun add(name: String): String {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
        // UTF-8 needs at least one byte per UTF-16 code unit. Bound the raw
        // input before normalizing or splitting it, and reject malformed UTF-16
        // instead of letting the filesystem encoder replace or reject it later.
        if (name.length > 4096) throw GameArchiveException("Archive output path exceeds limit")
        val relative = GameRomPreparer.safeRelativePath(name)
            ?: throw GameArchiveException("Unsafe extracted path: $name")
        var bytes = 0
        var position = 0
        while (position < relative.length) {
            val c = relative[position++]
            bytes += when {
                c.isHighSurrogate() -> {
                    if (position == relative.length || !relative[position].isLowSurrogate())
                        throw GameArchiveException("Invalid Unicode in archive output path")
                    position++
                    4
                }
                c.isLowSurrogate() -> throw GameArchiveException("Invalid Unicode in archive output path")
                c.code <= 0x7f -> 1
                c.code <= 0x7ff -> 2
                else -> 3
            }
            if (bytes > 4096) throw GameArchiveException("Archive output path exceeds limit")
        }
        val parts = relative.split('/')
        if (parts.size > 64)
            throw GameArchiveException("Archive output path exceeds limit")
        var parent = root
        for ((index, part) in parts.withIndex()) {
            val directory = index != parts.lastIndex
            val key = part.lowercase(Locale.ROOT)
            val previous = parent.children?.get(key)
            if (previous != null) {
                if (previous.spelling != part || previous.directory != directory || !directory)
                    throw GameArchiveException("Colliding archive output path: $relative")
                parent = previous
            } else {
                // All remaining components are new. Check the entire suffix before
                // mutating the graph so a rejected entry cannot consume node budget.
                val missing = parts.size - index
                if (missing > 65_536 - nodes) throw GameArchiveException("Archive path graph exceeds limit")
                // A node count alone permits hundreds of MiB of retained long names.
                // Charge only the missing suffix, including Unicode lowercase expansion.
                // Compute and validate every key before modifying the graph.
                val keys = ArrayList<String>(missing)
                var addedChars = 0
                for (i in index..parts.lastIndex) {
                    val component = parts[i]
                    val folded = if (i == index) key else component.lowercase(Locale.ROOT)
                    val cost = component.length + folded.length
                    if (cost > maxRetainedChars - retainedChars - addedChars)
                        throw GameArchiveException("Archive path graph exceeds retained name budget")
                    addedChars += cost
                    keys.add(folded)
                }
                if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
                var target = parent
                for (i in index..parts.lastIndex) {
                    val component = parts[i]
                    val child = Node(component, i != parts.lastIndex)
                    val children = target.children ?: HashMap<String, Node>().also { target.children = it }
                    children[keys[i - index]] = child
                    target = child
                }
                nodes += missing
                retainedChars += addedChars
                return relative
            }
        }
        return relative
    }
}

internal fun <T> validateArchivePaths(entries: Iterable<T>, name: (T) -> String) {
    val index = GameArchivePathIndex()
    for (entry in entries) index.add(name(entry))
}
