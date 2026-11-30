package com.ambient.tv.games

import java.io.File
import java.io.IOException
import java.util.Locale

internal class GameDiscCompanionTraversal {
    private data class PathKind(val spelling: String, val file: Boolean)
    private val paths = HashMap<String, PathKind>()
    private val active = HashSet<String>()
    private val complete = HashSet<String>()
    private var files = 0

    /** Returns false for an already completed shared track; cycles and collisions are errors. */
    fun begin(relative: String, depth: Int): Boolean {
        if (depth !in 0..8 || GameRomPreparer.safeRelativePath(relative) != relative)
            throw IOException("Unsafe or excessively nested disc companion: $relative")
        val parts = relative.split('/')
        if (parts.size > 32) throw IOException("Disc companion path is too deeply nested")
        var prefix = ""
        for ((index, part) in parts.withIndex()) {
            prefix = if (prefix.isEmpty()) part else "$prefix/$part"
            val key = prefix.lowercase(Locale.ROOT)
            val kind = PathKind(prefix, index == parts.lastIndex)
            val previous = paths.putIfAbsent(key, kind)
            if (previous != null && previous != kind) throw IOException("Colliding disc path: $prefix")
            if (previous == null && kind.file && ++files > MAX_FILES)
                throw IOException("Too many disc companions")
        }
        if (relative in complete) return false
        if (!active.add(relative)) throw IOException("Cyclic disc descriptor: $relative")
        return true
    }

    fun finish(relative: String) {
        check(active.remove(relative))
        complete.add(relative)
    }

    companion object {
        const val MAX_FILES = 512
        const val MAX_DESCRIPTOR_BYTES = 256 * 1024
    }
}

internal fun discCompanionPath(descriptor: String, reference: String): String {
    val relative = GameRomPreparer.safeRelativePath(reference)
        ?: throw IOException("Unsafe disc companion path: $reference")
    val parent = descriptor.substringBeforeLast('/', "")
    return if (parent.isEmpty()) relative else "$parent/$relative"
}

/** Read only descriptor files, with the same limits for cached and freshly copied games. */
internal fun discCompanionNames(file: File): List<String> {
    val extension = file.extension.lowercase(Locale.ROOT)
    if (extension !in setOf("cue", "gdi", "m3u")) return emptyList()
    if (file.length() !in 1L..GameDiscCompanionTraversal.MAX_DESCRIPTOR_BYTES.toLong())
        throw IOException("Invalid disc descriptor size: ${file.name}")
    val text = file.readText()
    val names = when (extension) {
        "cue" -> GameRomPreparer.cueFiles(text)
        "gdi" -> GameRomPreparer.gdiFiles(text).also { tracks ->
            val count = text.lineSequence().firstOrNull()?.trim()?.toIntOrNull()
            if (count != tracks.size || text.lineSequence().count { it.isNotBlank() } != tracks.size + 1)
                throw IOException("Malformed GDI track list")
        }
        else -> GameRomPreparer.m3uFiles(text)
    }
    if (names.isEmpty() || names.size > GameDiscCompanionTraversal.MAX_FILES)
        throw IOException("Invalid disc companion count: ${file.name}")
    return names
}

internal fun validateDiscCompanions(main: File): Boolean = try {
    val root = main.absoluteFile.parentFile?.canonicalFile ?: throw IOException("Missing disc directory")
    val traversal = GameDiscCompanionTraversal()
    fun walk(relative: String, depth: Int) {
        if (!traversal.begin(relative, depth)) return
        val file = File(root, relative)
        if (file.canonicalFile != file || !file.isFile || file.length() <= 0L)
            throw IOException("Missing or unsafe disc companion: $relative")
        for (reference in discCompanionNames(file)) walk(discCompanionPath(relative, reference), depth + 1)
        traversal.finish(relative)
    }
    walk(main.name, 0)
    true
} catch (_: IOException) {
    false
} catch (_: SecurityException) {
    false
}
