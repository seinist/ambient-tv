package com.ambient.tv.romm

import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes

internal fun checkRommDataInterrupted() {
    if (Thread.currentThread().isInterrupted) throw InterruptedIOException("Core data interrupted")
}

/** Do not follow links below the app-owned save root, even if they point inside that root. */
internal fun rommDataRoot(root: File): Path {
    val path = root.toPath()
    if (!Files.isDirectory(path, NOFOLLOW_LINKS)) throw IOException("Invalid core data root")
    return root.canonicalFile.toPath()
}

/** Resolve a validated relative path without following an existing link or non-directory parent. */
internal fun rommDataPath(root: Path, relative: String): Path {
    val parts = relative.split('/')
    // Linux/Android filenames are byte-bounded, not UTF-16-code-unit bounded.
    // Reject impossible destinations before any earlier archive member can be published.
    if (relative.length > 1024 || parts.size > 65 || parts.any {
            it.isEmpty() || it == "." || it == ".." || '\\' in it || it.any(Char::isISOControl) ||
                it.toByteArray(Charsets.UTF_8).let { bytes ->
                    bytes.size > 255 || bytes.toString(Charsets.UTF_8) != it
                }
        } || relative.toByteArray(Charsets.UTF_8).size > 4096)
        throw IOException("Invalid core data path")
    var current = root
    for ((index, part) in parts.withIndex()) {
        checkRommDataInterrupted()
        current = current.resolve(part)
        if (!current.startsWith(root)) throw IOException("Unsafe core data path")
        val info = try {
            Files.readAttributes(current, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        } catch (_: NoSuchFileException) {
            null
        }
        if (info != null) {
            val valid = if (index == parts.lastIndex) info.isRegularFile else info.isDirectory
            if (!valid || info.isSymbolicLink) throw IOException("Conflicting core data path")
        }
    }
    return current
}

internal fun rommDataAttributes(path: Path): BasicFileAttributes =
    Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS).also {
        if (!it.isRegularFile) throw IOException("Invalid core data file")
    }

/** Only a genuine missing file is absent; I/O failures must not erase mirror ownership. */
internal fun rommDataFilePresent(path: Path): Boolean = try {
    rommDataAttributes(path)
    true
} catch (_: NoSuchFileException) {
    false
}

/** A scan must be complete or fail: a partial inventory can misattribute saves or delete ownership. */
internal fun scanRommData(root: File, maxFiles: Int, maxVisited: Int,
    descend: (String) -> Boolean, tracked: (String) -> Boolean,
    check: () -> Unit = ::checkRommDataInterrupted,
): Map<String, String> {
    check()
    val base = rommDataRoot(root)
    val result = linkedMapOf<String, String>()
    var visited = 0
    fun walk(directory: Path, prefix: String, depth: Int) {
        if (depth > 64) throw IOException("Core data directory depth exceeds limit")
        Files.newDirectoryStream(directory).use { children ->
            for (child in children) {
                check()
                if (++visited > maxVisited) throw IOException("Core data scan exceeds limit")
                val name = child.fileName.toString()
                if (name.startsWith(".")) continue
                val info = Files.readAttributes(child, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
                if (info.isSymbolicLink) continue
                val relative = prefix + name
                if (info.isDirectory) {
                    if (descend(name)) walk(child, "$relative/", depth + 1)
                } else if (info.isRegularFile && tracked(relative)) {
                    if (result.size >= maxFiles) throw IOException("Too many core data files")
                    result[relative] = "${info.size()}:${info.lastModifiedTime().toMillis()}"
                }
            }
        }
    }
    walk(base, "", 0)
    check()
    return result
}
