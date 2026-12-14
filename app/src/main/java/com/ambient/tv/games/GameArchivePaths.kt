package com.ambient.tv.games

import java.io.File
import java.nio.file.Files

/** Track actual output paths, including implicit parent directories, without following links. */
internal class GameArchivePaths(private val folder: File) {
    private val index = GameArchivePathIndex()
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
        val relative = index.add(name)
        val parts = relative.split('/')
        var prefix = ""
        var parent = root
        for ((index, part) in parts.withIndex()) {
            prefix = if (prefix.isEmpty()) part else "$prefix/$part"
            val directory = index != parts.lastIndex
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
