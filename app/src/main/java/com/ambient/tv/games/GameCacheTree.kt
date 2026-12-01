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
    if (Files.notExists(path, LinkOption.NOFOLLOW_LINKS)) { checkActive(); return 0L }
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
} catch (interrupted: java.nio.channels.ClosedByInterruptException) {
    throw interrupted
} catch (_: IOException) {
    checkActive()
    false
} catch (_: SecurityException) {
    checkActive()
    false
}

/** Bind maintenance to an observed root; these checks are not a filesystem CAS. */
private class CacheRoot(private val cache: File, private val identity: BasicFileAttributes) {
    val isDirectory: Boolean get() = identity.isDirectory

    fun check() {
        val current = Files.readAttributes(cache.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        val same = if (identity.fileKey() != null || current.fileKey() != null)
            identity.fileKey() == current.fileKey() else identity.creationTime() == current.creationTime()
        if (!same || current.isDirectory != identity.isDirectory ||
            current.isRegularFile != identity.isRegularFile || current.isSymbolicLink != identity.isSymbolicLink)
            throw IOException("Game cache root changed")
    }

    fun children(): List<File> {
        check()
        val children = cache.listFiles()?.toList() ?: throw IOException("Cannot list game cache")
        check()
        return children
    }

    companion object {
        fun observe(cache: File): CacheRoot? {
            val attrs = try {
                Files.readAttributes(cache.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            } catch (_: java.nio.file.NoSuchFileException) { return null }
            return CacheRoot(cache, attrs)
        }
    }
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
    val root = CacheRoot.observe(cache)
    if (root == null || !root.isDirectory) { checkActive(); return }
    val guard = { checkActive(); root.check() }
    val children = root.children()
    val sizes = children.associateWith { guard(); gameCacheTreeBytes(it, guard) }
    var total = sizes.values.fold(0L, Math::addExact)
    guard()
    if (total <= limit) return
    for (entry in evictionCandidates(children, keep, protectedKeys, guard)) {
        guard()
        if (total <= limit) break
        if (deleteGameCacheTree(entry, guard)) total -= sizes.getValue(entry)
    }
    guard()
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
    val root = CacheRoot.observe(cache)
    var available = freeBytes().coerceAtLeast(0L)
    if (root != null && root.isDirectory) {
        val guard = { checkActive(); root.check() }
        guard()
        if (available < required) for (entry in evictionCandidates(root.children(), keep, protectedKeys, guard)) {
            guard()
            deleteGameCacheTree(entry, guard)
            guard()
            available = freeBytes().coerceAtLeast(0L)
            guard()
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
    val root = CacheRoot.observe(cache)
    if (root == null) { checkActive(); return }
    if (!root.isDirectory) {
        checkActive()
        // Remove only the observed non-directory root, never a later replacement.
        root.check()
        if (protectedKeys.isEmpty()) {
            try { Files.deleteIfExists(cache.toPath()) }
            catch (error: java.io.InterruptedIOException) { throw error }
            catch (error: java.nio.channels.ClosedByInterruptException) { throw error }
            catch (_: IOException) { } catch (_: SecurityException) { }
        }
        checkActive()
        return
    }
    val guard = { checkActive(); root.check() }
    for (child in root.children()) {
        guard()
        if (child.name !in protectedKeys) deleteGameCacheTree(child, guard)
    }
    guard()
    if (protectedKeys.isEmpty()) {
        // Never recursively delete a second time.
        try { Files.deleteIfExists(cache.toPath()) }
        catch (error: java.io.InterruptedIOException) { throw error }
        catch (error: java.nio.channels.ClosedByInterruptException) { throw error }
        catch (_: IOException) { } catch (_: SecurityException) { }
    }
    checkActive()
}
