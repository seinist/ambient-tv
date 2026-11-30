package com.ambient.tv.games

import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/** Check each app-owned cache directory component before using paths below it. */
internal fun checkedGameCacheDirectory(parent: File, name: String): File {
    require(name.isNotEmpty() && name != "." && name != ".." && '/' !in name && '\\' !in name)
    val child = File(parent, name)
    val path = child.toPath()
    if (Files.isSymbolicLink(path) ||
        (!Files.notExists(path, LinkOption.NOFOLLOW_LINKS) && !Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)))
        throw IOException("Unsafe game cache directory: $name")
    return child
}

/** Walk without FOLLOW_LINKS: a link is never treated as another game's bytes. */
internal fun gameCacheTreeBytes(root: File): Long {
    val path = root.toPath()
    if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) return 0L
    var total = 0L
    Files.walkFileTree(path, object : SimpleFileVisitor<Path>() {
        override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
            if (attrs.isRegularFile) total = Math.addExact(total, attrs.size())
            return FileVisitResult.CONTINUE
        }
    })
    return total
}

/** Remove links themselves, not their targets. A failed deletion must not be counted as freed space. */
internal fun deleteGameCacheTree(root: File): Boolean = try {
    val path = root.toPath()
    if (!Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) {
        Files.walkFileTree(path, object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                Files.deleteIfExists(file)
                return FileVisitResult.CONTINUE
            }
            override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                if (exc != null) throw exc
                Files.deleteIfExists(dir)
                return FileVisitResult.CONTINUE
            }
        })
    }
    true
} catch (_: IOException) {
    false
} catch (_: SecurityException) {
    false
}

/** Evict oldest copies, measuring each folder once and retaining the active game. */
internal fun trimGameCacheTree(cache: File, keep: File, limit: Long, protectedKeys: Set<String> = emptySet()) {
    require(limit >= 0L)
    // File.listFiles follows a symbolic link at the root even when children are
    // checked with NOFOLLOW_LINKS. Refuse an unsafe root before listing.
    if (!Files.isDirectory(cache.toPath(), LinkOption.NOFOLLOW_LINKS)) return
    val keepPath = keep.toPath().toAbsolutePath().normalize()
    val folders = cache.listFiles()?.filter { Files.isDirectory(it.toPath(), LinkOption.NOFOLLOW_LINKS) } ?: return
    val sizes = folders.map { it to gameCacheTreeBytes(it) }
    var total = sizes.fold(0L) { sum, entry -> Math.addExact(sum, entry.second) }
    if (total <= limit) return
    // Snapshot timestamps once; filesystem calls inside a comparator scale as O(n log n).
    val candidates = sizes.asSequence().filter { it.first.toPath().toAbsolutePath().normalize() != keepPath && it.first.name !in protectedKeys }
        .map { (folder, size) -> Triple(folder, size, folder.lastModified()) }
        .sortedBy { it.third }
    for ((folder, size) in candidates) {
        if (total <= limit) return
        if (deleteGameCacheTree(folder)) total -= size
    }
}

/** Clear only unreserved cache entries; callers serialize this with all cache mutations. */
internal fun clearGameCacheTree(cache: File, protectedKeys: Set<String>) {
    if (protectedKeys.isEmpty()) {
        deleteGameCacheTree(cache)
        return
    }
    if (!Files.isDirectory(cache.toPath(), LinkOption.NOFOLLOW_LINKS)) return
    cache.listFiles()?.forEach { child ->
        if (child.name !in protectedKeys) deleteGameCacheTree(child)
    }
}
