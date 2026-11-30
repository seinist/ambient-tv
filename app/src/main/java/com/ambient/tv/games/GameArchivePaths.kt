package com.ambient.tv.games

import java.io.File
import java.nio.file.Files
import java.util.Locale

/** Track actual output paths, including implicit parent directories, without following links. */
internal class GameArchivePaths(private val folder: File) {
    private data class Kind(val spelling: String, val directory: Boolean)
    private val paths = HashMap<String, Kind>()
    private val root: File by lazy {
        val absolute = folder.absoluteFile
        val parent = absolute.parentFile?.canonicalFile
            ?: throw GameArchiveException("Missing archive output parent")
        val expected = File(parent, absolute.name)
        if (Files.isSymbolicLink(expected.toPath()) || (!expected.isDirectory && !expected.mkdirs()) ||
            expected.canonicalFile != expected)
            throw GameArchiveException("Unsafe archive output directory")
        expected
    }

    fun file(name: String): File {
        val relative = GameRomPreparer.safeRelativePath(name)
            ?: throw GameArchiveException("Unsafe extracted path: $name")
        val parts = relative.split('/')
        if (relative.toByteArray(Charsets.UTF_8).size > 4096 || parts.size > 64)
            throw GameArchiveException("Archive output path exceeds limit")
        var prefix = ""
        var parent = root
        for ((index, part) in parts.withIndex()) {
            prefix = if (prefix.isEmpty()) part else "$prefix/$part"
            val directory = index != parts.lastIndex
            val kind = Kind(prefix, directory)
            val key = prefix.lowercase(Locale.ROOT)
            val previous = paths.putIfAbsent(key, kind)
            if (previous != null && (previous != kind || !directory))
                throw GameArchiveException("Colliding archive output path: $prefix")
            val child = File(parent, part)
            if (Files.isSymbolicLink(child.toPath()) || child.canonicalFile != child)
                throw GameArchiveException("Unsafe archive output path: $prefix")
            if (directory) {
                if (!child.isDirectory && !child.mkdir())
                    throw GameArchiveException("Cannot create archive directory: $prefix")
                parent = child
            } else if (child.exists()) {
                throw GameArchiveException("Archive output already exists: $prefix")
            }
        }
        return File(folder, relative)
    }
}
