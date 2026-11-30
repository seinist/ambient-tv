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

/** Return the actual reachable graph, retaining the caller's cache-directory spelling. */
internal fun collectDiscCompanionFiles(main: File, rootReferences: ((File) -> List<String>)? = null): List<File>? = try {
    val parent = main.absoluteFile.parentFile ?: throw IOException("Missing disc directory")
    val root = parent.canonicalFile
    val traversal = GameDiscCompanionTraversal()
    val files = ArrayList<File>()
    fun walk(relative: String, depth: Int) {
        if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
        if (!traversal.begin(relative, depth)) return
        val file = File(root, relative)
        if (file.canonicalFile != file || !file.isFile || file.length() <= 0L)
            throw IOException("Missing or unsafe disc companion: $relative")
        files.add(File(parent, relative))
        val references = if (depth == 0 && rootReferences != null) rootReferences(file) else discCompanionNames(file)
        for (reference in references) walk(discCompanionPath(relative, reference), depth + 1)
        traversal.finish(relative)
    }
    walk(main.name, 0)
    files
} catch (error: java.io.InterruptedIOException) {
    throw error
} catch (_: IOException) {
    null
} catch (_: SecurityException) {
    null
}

internal fun validateDiscCompanions(main: File): Boolean = collectDiscCompanionFiles(main) != null

internal fun discCacheStamp(stamp: String, doom: Boolean): String = "disc-v1:$stamp:${if (doom) "doom" else "disc"}"

internal fun discCacheManifestMatches(marker: File, main: File, stamp: String,
                                     rootReferences: ((File) -> List<String>)? = null): Boolean {
    val root = main.absoluteFile.parentFile ?: return false
    val recorded = readGameCacheManifest(marker, root, stamp, GameDiscCompanionTraversal.MAX_FILES) ?: return false
    val current = collectDiscCompanionFiles(main, rootReferences) ?: return false
    return recorded.size == current.size && recorded.toSet() == current.toSet()
}

internal fun writeDiscCacheManifest(marker: File, main: File, stamp: String,
                                    rootReferences: ((File) -> List<String>)? = null) {
    val root = main.absoluteFile.parentFile ?: throw IOException("Missing disc directory")
    val files = collectDiscCompanionFiles(main, rootReferences) ?: throw IOException("Incomplete or unsafe disc game")
    writeGameCacheManifest(marker, root, stamp, files, GameDiscCompanionTraversal.MAX_FILES)
}
