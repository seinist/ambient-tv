package com.ambient.tv.games.metadata

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributes

internal fun gameProviderLabelsFresh(modified: Long, now: Long, maxAge: Long): Boolean =
    modified >= 0 && modified <= now && now - modified < maxAge

/** Public reference labels only. Cache failure is optional, but cancellation is not. */
internal class GameProviderLabelCache(directory: File, private val maxBytes: Int, private val maxAge: Long) {
    private val directory = directory.absoluteFile.toPath()
    private val validKey = Regex("[a-zA-Z]{1,32}")
    internal data class Snapshot(val bytes: ByteArray, val modified: Long)

    init { require(maxBytes > 0 && maxAge > 0) }

    private fun path(key: String): Path {
        require(validKey.matches(key))
        return directory.resolve("tgdb_$key.json")
    }

    private fun attrs(path: Path): BasicFileAttributes? = try {
        Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
    } catch (_: java.nio.file.NoSuchFileException) { null }

    private fun sameIdentity(a: BasicFileAttributes, b: BasicFileAttributes): Boolean =
        if (a.fileKey() != null || b.fileKey() != null) a.fileKey() == b.fileKey()
        else a.creationTime() == b.creationTime()

    private fun sameDirectory(before: BasicFileAttributes): Boolean =
        attrs(directory)?.let { it.isDirectory && sameIdentity(before, it) } == true

    private fun sameFile(a: BasicFileAttributes, b: BasicFileAttributes?): Boolean =
        b != null && a.isRegularFile && b.isRegularFile && sameIdentity(a, b) &&
            a.size() == b.size() && a.lastModifiedTime() == b.lastModifiedTime()

    private inline fun <T> optional(checkActive: () -> Unit, action: () -> T): T? {
        checkActive()
        return try { action().also { checkActive() } }
        catch (error: java.io.InterruptedIOException) { throw error }
        catch (error: java.nio.channels.ClosedByInterruptException) { throw error }
        catch (_: IOException) { checkActive(); null }
    }

    fun read(key: String, now: Long, checkActive: () -> Unit): Snapshot? = optional(checkActive) {
        val file = path(key)
        val parent = attrs(directory)?.takeIf { it.isDirectory } ?: return@optional null
        val before = attrs(file)?.takeIf { it.isRegularFile && it.size() in 1..maxBytes.toLong() &&
            gameProviderLabelsFresh(it.lastModifiedTime().toMillis(), now, maxAge) } ?: return@optional null
        val bytes = ByteArray(before.size().toInt())
        Files.newInputStream(file, NOFOLLOW_LINKS).use { input ->
            var offset = 0
            while (offset < bytes.size) {
                checkActive()
                val requested = minOf(32 * 1024, bytes.size - offset)
                val count = input.read(bytes, offset, requested)
                checkActive()
                if (count !in 1..requested) return@optional null
                offset += count
            }
            checkActive()
            val extra = input.read()
            checkActive()
            if (extra != -1) return@optional null
        }
        checkActive()
        if (!sameDirectory(parent) || !sameFile(before, attrs(file))) return@optional null
        Snapshot(bytes, before.lastModifiedTime().toMillis())
    }

    fun write(key: String, bytes: ByteArray, checkActive: () -> Unit): Boolean = optional(checkActive) {
        val target = path(key)
        if (bytes.size !in 1..maxBytes) return@optional false
        if (attrs(directory) == null) {
            try { Files.createDirectory(directory) } catch (_: java.nio.file.FileAlreadyExistsException) { }
        }
        val parent = attrs(directory)?.takeIf { it.isDirectory } ?: return@optional false
        val previous = attrs(target)
        if (previous != null && !previous.isRegularFile) return@optional false
        val stage = Files.createTempFile(directory, ".labels-", ".part")
        val initial = attrs(stage)?.takeIf { it.isRegularFile } ?: return@optional false
        try {
            checkActive()
            if (!sameDirectory(parent) || !sameFile(initial, attrs(stage))) return@optional false
            Files.newOutputStream(stage, WRITE, NOFOLLOW_LINKS).use { output ->
                var offset = 0
                while (offset < bytes.size) {
                    checkActive()
                    val count = minOf(32 * 1024, bytes.size - offset)
                    output.write(bytes, offset, count)
                    offset += count
                }
            }
            checkActive()
            val sealed = attrs(stage) ?: return@optional false
            if (!sealed.isRegularFile || sealed.size() != bytes.size.toLong() ||
                !sameIdentity(initial, sealed)) return@optional false
            checkActive()
            val current = attrs(target)
            if (!sameDirectory(parent) || !sameFile(sealed, attrs(stage)) ||
                (if (previous == null) current != null else !sameFile(previous, current))) return@optional false
            Files.move(stage, target, ATOMIC_MOVE, REPLACE_EXISTING)
            true
        } finally {
            try {
                if (sameDirectory(parent)) {
                    val current = attrs(stage)
                    if (current != null && current.isRegularFile &&
                        sameIdentity(initial, current)) Files.deleteIfExists(stage)
                }
            } catch (_: IOException) { /* Staging cleanup must not mask cancellation. */ }
        }
    } ?: false
}
