package com.ambient.tv.games

import java.io.InterruptedIOException
import java.util.Locale

/** Validate the same normalized file graph before probing, staging or writing any entry. */
internal class GameArchivePathIndex {
    private class Node(val spelling: String, val directory: Boolean) {
        var children: HashMap<String, Node>? = null
    }
    private val root = Node("", true)
    private var nodes = 0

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
            val children = parent.children ?: HashMap<String, Node>().also { parent.children = it }
            val previous = children[key]
            if (previous != null) {
                if (previous.spelling != part || previous.directory != directory || !directory)
                    throw GameArchiveException("Colliding archive output path: $relative")
                parent = previous
            } else {
                if (++nodes > 65_536) throw GameArchiveException("Archive path graph exceeds limit")
                parent = Node(part, directory).also { children[key] = it }
            }
        }
        return relative
    }
}

internal fun <T> validateArchivePaths(entries: Iterable<T>, name: (T) -> String) {
    val index = GameArchivePathIndex()
    for (entry in entries) index.add(name(entry))
}
