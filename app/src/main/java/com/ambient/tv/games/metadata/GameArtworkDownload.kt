package com.ambient.tv.games.metadata

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributes
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

private fun invalidArtwork(): Nothing = throw GameMetadataProviderException(GameMetadataFailure.INVALID_RESPONSE)

internal fun validateArtworkResponse(status: Int, hasContentRange: Boolean, image: Boolean) {
    if (status != 200 || hasContentRange || !image) invalidArtwork()
}

/** A bounded complete decoded body, with at most one byte read beyond the applicable limit. */
internal fun copyCompleteArtwork(input: InputStream, output: OutputStream, declaredLength: Long,
                                 maxBytes: Long, checkActive: () -> Unit): Long {
    require(maxBytes > 0)
    checkActive()
    if (declaredLength < -1 || declaredLength == 0L || declaredLength > maxBytes) invalidArtwork()
    val limit = if (declaredLength >= 0) declaredLength else maxBytes
    val buffer = ByteArray(32 * 1024)
    var total = 0L
    while (true) {
        checkActive()
        val remaining = limit - total
        val requested = if (remaining >= buffer.size) buffer.size else remaining.toInt() + 1
        val count = input.read(buffer, 0, requested)
        checkActive()
        if (count == -1) break
        if (count !in 1..requested || count.toLong() > remaining) invalidArtwork()
        output.write(buffer, 0, count)
        checkActive()
        total += count
    }
    if (total == 0L || declaredLength >= 0 && total != declaredLength) invalidArtwork()
    checkActive()
    return total
}

/** The HTTP callback receives an already opened stream, never the caller's pathname. */
internal class GameArtworkDownloadTarget(destination: File, private val maxBytes: Long) {
    private val path = destination.absoluteFile.toPath()
    private val parent = path.parent ?: throw IOException("Missing artwork staging directory")
    private val parentIdentity = attrs(parent)?.takeIf { it.isDirectory }
        ?: throw IOException("Unsafe artwork staging directory")
    private val original = attrs(path)

    init {
        require(maxBytes > 0)
        if (original != null && !original.isRegularFile) throw IOException("Unsafe artwork staging target")
        if (!sameParent()) throw IOException("Artwork staging directory changed")
    }

    private fun attrs(path: Path): BasicFileAttributes? = try {
        Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
    } catch (_: java.nio.file.NoSuchFileException) { null }

    private fun sameIdentity(a: BasicFileAttributes, b: BasicFileAttributes): Boolean =
        if (a.fileKey() != null || b.fileKey() != null) a.fileKey() == b.fileKey()
        else a.creationTime() == b.creationTime()

    private fun sameParent(): Boolean = attrs(parent)?.let { it.isDirectory && sameIdentity(parentIdentity, it) } == true

    private fun sameSnapshot(a: BasicFileAttributes?, b: BasicFileAttributes?): Boolean =
        if (a == null || b == null) a == null && b == null
        else a.isRegularFile && b.isRegularFile && sameIdentity(a, b) &&
            a.size() == b.size() && a.lastModifiedTime() == b.lastModifiedTime()

    private fun unchangedTarget(): Boolean = sameParent() && sameSnapshot(original, attrs(path))

    /** Keep the existing miss/error cleanup contract, but do not delete an observed replacement. */
    fun discardDestination() {
        if (original != null && unchangedTarget()) Files.deleteIfExists(path)
    }

    suspend fun download(transfer: suspend (OutputStream, () -> Unit) -> Boolean): Boolean {
        val context = currentCoroutineContext()
        fun active() = context.ensureActive()
        active()
        if (!unchangedTarget()) throw IOException("Artwork staging target changed")
        val temporary = Files.createTempFile(parent, ".artwork-", ".part")
        val initial = attrs(temporary) ?: throw IOException("Artwork transfer stage disappeared")
        var failure: Throwable? = null
        try {
            val available = Files.newOutputStream(temporary, WRITE, NOFOLLOW_LINKS).use { transfer(it, ::active) }
            active()
            if (!available) return false
            val staged = attrs(temporary) ?: throw IOException("Artwork transfer stage disappeared")
            if (!staged.isRegularFile || staged.size() !in 1..maxBytes ||
                initial.fileKey() != null && initial.fileKey() != staged.fileKey())
                throw IOException("Artwork transfer stage changed")
            if (!unchangedTarget()) throw IOException("Artwork staging target changed")
            active()
            if (!sameSnapshot(staged, attrs(temporary)) || !unchangedTarget())
                throw IOException("Artwork transfer changed before publication")
            active()
            Files.move(temporary, path, ATOMIC_MOVE, REPLACE_EXISTING)
            return true
        } catch (error: Throwable) {
            failure = error
            throw error
        } finally {
            // A late HTTP callback owns only an already closed stream; it cannot reopen the path.
            try {
                if (sameParent()) {
                    val remaining = attrs(temporary)
                    if (remaining != null && remaining.isRegularFile &&
                        (initial.fileKey() == null || initial.fileKey() == remaining.fileKey()))
                        Files.deleteIfExists(temporary)
                }
            } catch (cleanup: IOException) {
                // Preserve INVALID_RESPONSE (mirror fallback), cancellation and the primary IO error.
                val primary = failure
                if (primary != null) primary.addSuppressed(cleanup) else throw cleanup
            }
        }
    }
}
