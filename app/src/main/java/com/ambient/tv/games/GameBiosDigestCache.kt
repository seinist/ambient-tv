package com.ambient.tv.games

import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.channels.ClosedByInterruptException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime

/** A digest is reusable only for the same stable file, not just an equal size/date XOR. */
internal class GameBiosDigestCache(private val digest: (File) -> String) {
    private data class Stamp(val size: Long, val modified: FileTime, val created: FileTime, val key: Any?)
    private val lock = Any()
    private val checked = HashMap<String, Pair<Stamp, String>>()
    // Invalidation must not be undone by an in-flight digest, even for an unchanged stamp.
    // One generation avoids retaining a separate tombstone for every invalidated path.
    private var generation = Any()

    fun invalidate(file: File) = synchronized(lock) {
        checked.remove(file.absolutePath)
        generation = Any()
    }

    private fun stamp(file: File): Stamp? = try {
        val attrs = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        if (attrs.isRegularFile) Stamp(attrs.size(), attrs.lastModifiedTime(), attrs.creationTime(), attrs.fileKey()) else null
    } catch (_: NoSuchFileException) { null }

    private fun checkInterrupted() {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException("Firmware hash interrupted")
    }

    private inline fun <T> readOr(fallback: () -> T, read: () -> T): T {
        checkInterrupted()
        val result = try { read() }
        catch (error: InterruptedIOException) { throw error }
        catch (error: ClosedByInterruptException) {
            throw InterruptedIOException("Firmware hash interrupted").apply { initCause(error) }
        }
        catch (_: IOException) { checkInterrupted(); fallback() }
        checkInterrupted()
        return result
    }

    /** null means absent; an empty digest means present but not verified. Retry one raced read. */
    fun lookup(file: File): String? {
        val path = file.absolutePath
        repeat(2) {
            val observed = synchronized(lock) { generation }
            val identity = readOr({ return "" }) { stamp(file) }
            synchronized(lock) {
                checkInterrupted()
                if (observed !== generation) return@repeat
                if (identity == null) { checked.remove(path); return null }
                if (identity.size > GameFirmwareDigest.MAX_BYTES) { checked.remove(path); return "" }
                checked[path]?.let { cached ->
                    if (identity.key != null && cached.first == identity) return cached.second
                    checked.remove(path)
                }
            }
            val value = readOr<String?>({ null }) { digest(file) }
            val after = readOr({ return "" }) { stamp(file) }
            synchronized(lock) {
                checkInterrupted()
                if (observed !== generation) return@repeat
                if (after == null) { checked.remove(path); return null }
                if (identity == after) {
                    if (value != null && identity.key != null) checked[path] = identity to value
                    return value.orEmpty()
                }
            }
        }
        // Continuous replacement/invalidation is not evidence that the current BIOS is valid.
        checkInterrupted()
        return ""
    }
}
