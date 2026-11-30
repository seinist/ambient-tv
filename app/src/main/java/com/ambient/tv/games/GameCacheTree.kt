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
internal fun gameCacheTreeBytes(root: File, checkActive: () -> Unit = {}): Long {
    checkActive()
    val path = root.toPath()
    if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) return 0L
    var total = 0L
    Files.walkFileTree(path, object : SimpleFileVisitor<Path>() {
        override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
            checkActive()
            return FileVisitResult.CONTINUE
        }
        override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
            checkActive()
            if (attrs.isRegularFile) total = Math.addExact(total, attrs.size())
            return FileVisitResult.CONTINUE
        }
    })
    checkActive()
    return total
}

/** Remove links themselves, not their targets. A failed deletion must not be counted as freed space. */
internal fun deleteGameCacheTree(root: File, checkActive: () -> Unit = {}): Boolean = try {
    checkActive()
    val path = root.toPath()
    if (!Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) {
        Files.walkFileTree(path, object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                checkActive()
                return FileVisitResult.CONTINUE
            }
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                checkActive()
                Files.deleteIfExists(file)
                return FileVisitResult.CONTINUE
            }
            override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                if (exc != null) throw exc
                checkActive()
                Files.deleteIfExists(dir)
                return FileVisitResult.CONTINUE
            }
        })
    }
    checkActive()
    true
} catch (interrupted: java.io.InterruptedIOException) {
    throw interrupted
} catch (_: IOException) {
    false
} catch (_: SecurityException) {
    false
}

/** Snapshot immediate children without following links; the parent is app-owned. */
private fun cacheChildren(cache: File): List<File> {
    if (!Files.isDirectory(cache.toPath(), LinkOption.NOFOLLOW_LINKS)) return emptyList()
    return cache.listFiles()?.toList() ?: throw IOException("Cannot list game cache")
}

private fun evictionCandidates(children: List<File>, keep: File, protectedKeys: Set<String>,
                               checkActive: () -> Unit): List<File> {
    val keepPath = keep.toPath().toAbsolutePath().normalize()
    return children.asSequence()
        .filter { it.toPath().toAbsolutePath().normalize() != keepPath && it.name !in protectedKeys }
        .map {
            checkActive()
            it to Files.getLastModifiedTime(it.toPath(), LinkOption.NOFOLLOW_LINKS).toMillis()
        }
        .sortedWith(compareBy<Pair<File, Long>> { it.second }.thenBy { it.first.name })
        .map { it.first }.toList()
}

/** Evict oldest copies, measuring each entry once and retaining every reserved game. */
internal fun trimGameCacheTree(cache: File, keep: File, limit: Long, protectedKeys: Set<String> = emptySet(),
                               checkActive: () -> Unit = {}) {
    require(limit >= 0L)
    checkActive()
    val children = cacheChildren(cache)
    val sizes = children.associateWith { gameCacheTreeBytes(it, checkActive) }
    var total = sizes.values.fold(0L, Math::addExact)
    if (total <= limit) return
    for (entry in evictionCandidates(children, keep, protectedKeys, checkActive)) {
        checkActive()
        if (total <= limit) break
        if (deleteGameCacheTree(entry, checkActive)) total -= sizes.getValue(entry)
    }
    checkActive()
}

/**
 * Reclaim disk space before a known-size copy. The free-space supplier already excludes the
 * device reserve. Never infer physical free space from logical file sizes (hardlinks, sparse
 * files and failed/partial deletions); remeasure after each eviction. Unknown-size copies can
 * request a minimal admission threshold and remain bounded by the returned write budget.
 */
internal fun reclaimGameCacheSpace(cache: File, keep: File, required: Long, protectedKeys: Set<String> = emptySet(),
                                   freeBytes: () -> Long, checkActive: () -> Unit = {}): Long {
    require(required >= 0L)
    checkActive()
    var available = freeBytes().coerceAtLeast(0L)
    if (available < required) {
        for (entry in evictionCandidates(cacheChildren(cache), keep, protectedKeys, checkActive)) {
            checkActive()
            deleteGameCacheTree(entry, checkActive)
            checkActive()
            available = freeBytes().coerceAtLeast(0L)
            if (available >= required) break
        }
    }
    checkActive()
    return available
}

/** Bound a transfer by both the caller's remaining logical budget and current usable disk space. */
internal fun gameCacheWriteBudget(cache: File, keep: File, maximum: Long, required: Long,
                                  protectedKeys: Set<String>, reserveBytes: Long, availableBytes: () -> Long,
                                  checkActive: () -> Unit = {}): Long {
    require(reserveBytes >= 0L)
    checkActive()
    if (maximum < 0L || required < 0L || required > maximum)
        throw IOException("Game exceeds cache write budget")
    val available = reclaimGameCacheSpace(cache, keep, required, protectedKeys,
        freeBytes = {
            val free = availableBytes()
            if (free <= reserveBytes) 0L else free - reserveBytes
        },
        checkActive = checkActive)
    val budget = minOf(maximum, available)
    if (budget < required) throw IOException("Insufficient free space for the game")
    return budget
}

/** Clear only unreserved cache entries; callers serialize this with all cache mutations. */
internal fun clearGameCacheTree(cache: File, protectedKeys: Set<String>, checkActive: () -> Unit = {}) {
    checkActive()
    if (protectedKeys.isEmpty() && !Files.isDirectory(cache.toPath(), LinkOption.NOFOLLOW_LINKS)) {
        // Preserve cleanup of a non-directory root itself (including a link), never its target.
        deleteGameCacheTree(cache, checkActive)
        return
    }
    for (child in cacheChildren(cache)) {
        checkActive()
        if (child.name !in protectedKeys) deleteGameCacheTree(child, checkActive)
    }
    if (protectedKeys.isEmpty() && Files.isDirectory(cache.toPath(), LinkOption.NOFOLLOW_LINKS)) {
        checkActive()
        // Never recursively delete a second time: a new entry or failed deletion must not be hidden.
        try { Files.deleteIfExists(cache.toPath()) } catch (_: IOException) { } catch (_: SecurityException) { }
    }
    checkActive()
}
