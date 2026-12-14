package com.ambient.tv.games.metadata

import android.content.Context
import android.graphics.BitmapFactory
import android.media.ExifInterface
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.security.DigestOutputStream
import java.security.MessageDigest
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption

/** A validated app-owned temporary image, not an arbitrary source path. */
class GameArtworkFile internal constructor(
    internal val file: File,
    val bytes: Long,
    internal val extension: String,
    /** Bounds-only decode performed once while staging, never while drawing a cover. */
    val width: Int,
    val height: Int,
    internal val stamp: ArtworkStageStamp,
    private val digest: ByteArray,
) {
    internal val digestKey: String = digest.joinToString("") { "%02x".format(it.toInt() and 255) }
    internal fun matchesDigest(candidate: ByteArray): Boolean = MessageDigest.isEqual(digest, candidate)
}

internal enum class GameArtworkFailure { FORMAT, BYTES, DIMENSIONS }

/** Distinguishes a rejected image from storage/network errors without parsing diagnostics. */
internal class GameArtworkValidationException(val kind: GameArtworkFailure) : IOException(when (kind) {
    GameArtworkFailure.FORMAT -> "Artwork must be PNG, JPEG or WebP"
    GameArtworkFailure.BYTES -> "Artwork exceeds 8 MiB"
    GameArtworkFailure.DIMENSIONS -> "Artwork dimensions exceed the supported limit"
})

/**
 * Images are owned by a ROM identity. Two overlapping folders share that identity; different
 * ROMs own separate paths; identical verified bytes may share blocks through hard links,
 * without sharing deletion ownership.
 * No directories or files are touched by construction. Call all methods from an IO worker.
 */
class GameArtworkFiles(context: Context) {
    private val root = File(context.filesDir, "game_artwork")
    private val staging = File(context.cacheDir, "game_artwork_staging")

    private val recentContent = object : LinkedHashMap<String, File>(256, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, File>?): Boolean = size > 4096
    }

    internal fun budgetBytes(configuredMb: Int, existingBytes: Long): Long =
        gameArtworkBudgetBytes(configuredMb, root.parentFile?.usableSpace ?: 0L, existingBytes)

    fun stage(input: InputStream): GameArtworkFile {
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
        ensureArtworkDirectory(staging)
        val file = Files.createTempFile(staging.toPath(), "artwork-", ".part").toFile()
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            val count = Files.newOutputStream(file.toPath(), StandardOpenOption.WRITE, NOFOLLOW_LINKS)
                .buffered().use { copyGameArtwork(input, DigestOutputStream(it, digest)) }
            val expectedDigest = digest.digest()
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val stamp = artworkStageStamp(staging, file)
            if (stamp.bytes != count) throw IOException("Artwork stage changed during copy")
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, options)
            val extension = when (options.outMimeType) {
                "image/png" -> "png"
                "image/jpeg" -> "jpg"
                "image/webp" -> "webp"
                else -> throw GameArtworkValidationException(GameArtworkFailure.FORMAT)
            }
            if (!validDimensions(options.outWidth, options.outHeight)) {
                throw GameArtworkValidationException(GameArtworkFailure.DIMENSIONS)
            }
            val (width, height) = displayedDimensions(file, options)
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            if (!MessageDigest.isEqual(expectedDigest, artworkStageDigest(staging, file, stamp, MAX_IMAGE_BYTES)))
                throw IOException("Artwork stage changed during decode")
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            return GameArtworkFile(file, count, extension, width, height, stamp, expectedDigest)
        } catch (failure: Throwable) {
            try { discardStage(file) } catch (cleanup: IOException) { failure.addSuppressed(cleanup) }
            throw failure
        }
    }

    fun discard(staged: GameArtworkFile) {
        // A stale handle must not unlink a replacement at the same staging path.
        val current = try { artworkStageStamp(staging, staged.file) } catch (_: IOException) { return }
        val originalKey = staged.stamp.key
        if (if (originalKey != null) current.key == originalKey else current == staged.stamp)
            discardStage(staged.file)
    }

    private fun discardStage(file: File) {
        if (artworkOwnedFile(staging, file)) file.delete()
    }

    private fun ownedRomDirectory(directory: File): Boolean =
        directory.name.matches(directoryKeyPattern) && artworkOwnedDirectory(root, directory)

    private fun ownedImage(file: File): Boolean {
        val directory = file.parentFile ?: return false
        return ownedRomDirectory(directory) && artworkOwnedFile(directory, file)
    }

    @Synchronized internal fun commit(fileId: String, kind: GameArtworkKind, staged: GameArtworkFile): String {
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
        require(staged.extension in setOf("png", "jpg", "webp"))
        ensureArtworkDirectory(root)
        val directory = File(root, directoryKey(fileId))
        ensureArtworkDirectory(directory)
        if (!ownedRomDirectory(directory) || !artworkOwnedFile(staging, staged.file) ||
            staged.bytes !in 1..MAX_IMAGE_BYTES || staged.bytes != staged.stamp.bytes ||
            !staged.matchesDigest(artworkStageDigest(staging, staged.file, staged.stamp, MAX_IMAGE_BYTES)))
            throw IOException("Unsafe or changed artwork stage")
        // The digest read can take time; recheck both boundaries immediately before rename.
        if (!ownedRomDirectory(directory) || artworkStageStamp(staging, staged.file) != staged.stamp)
            throw IOException("Artwork location changed before commit")
        val target = File(directory, "${kind.key}-${UUID.randomUUID()}.${staged.extension}")
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
        // Only reuse an owned, currently verified payload. A stale digest-cache entry
        // is not authority to link a replaced or modified file.
        val existing = recentContent[staged.digestKey]
        var linked = false
        if (existing != null && ownedImage(existing)) {
            var created = false
            try {
                val parent = existing.parentFile ?: throw IOException("Missing artwork directory")
                val stamp = artworkStageStamp(parent, existing)
                if (stamp.bytes == staged.bytes &&
                    staged.matchesDigest(artworkStageDigest(parent, existing, stamp, MAX_IMAGE_BYTES)) &&
                    ownedImage(existing) && ownedRomDirectory(directory)) {
                    if (Thread.currentThread().isInterrupted) throw InterruptedException()
                    Files.createLink(target.toPath(), existing.toPath())
                    created = true
                    val targetStamp = artworkStageStamp(directory, target)
                    linked = targetStamp.bytes == staged.bytes &&
                        staged.matchesDigest(artworkStageDigest(directory, target, targetStamp, MAX_IMAGE_BYTES))
                }
            } catch (_: IOException) {
                // A stale candidate or unsupported filesystem is a cache miss.
            } catch (_: UnsupportedOperationException) {
                // Hard links are optional; retain the validated staged image.
            } finally {
                if (created && !linked && artworkOwnedFile(directory, target) && !target.delete())
                    throw IOException("Cannot discard failed artwork link")
            }
        }
        if (!linked) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            if (!ownedRomDirectory(directory) || artworkStageStamp(staging, staged.file) != staged.stamp ||
                Files.exists(target.toPath(), NOFOLLOW_LINKS) || !staged.file.renameTo(target))
                throw IOException("Cannot commit artwork")
        } else {
            discard(staged)
        }
        recentContent[staged.digestKey] = target
        return target.absolutePath
    }

    /**
     * Upgrade only our previously validated local images. No arbitrary provider path, ROM or
     * network source is opened, and bounds decoding never allocates the full image bitmap.
     */
    internal fun dimensions(path: String): Pair<Int, Int>? {
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
        val file = File(path)
        if (!ownedImage(file)) return null
        val directory = file.parentFile ?: return null
        val stamp = try { artworkStageStamp(directory, file) } catch (_: IOException) { return null }
        if (stamp.bytes !in 1..MAX_IMAGE_BYTES) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
        val result = if (bounds.outMimeType in setOf("image/png", "image/jpeg", "image/webp") &&
            validDimensions(bounds.outWidth, bounds.outHeight)) displayedDimensions(file, bounds) else null
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
        val unchanged = try { artworkStageStamp(directory, file) == stamp && ownedImage(file) }
            catch (_: IOException) { false }
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
        return result.takeIf { unchanged }
    }

    private fun displayedDimensions(file: File, bounds: BitmapFactory.Options): Pair<Int, Int> {
        val orientation = try {
            ExifInterface(file.absolutePath).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        } catch (_: IOException) { ExifInterface.ORIENTATION_NORMAL }
        val rotated = orientation == ExifInterface.ORIENTATION_ROTATE_90 ||
            orientation == ExifInterface.ORIENTATION_ROTATE_270 ||
            orientation == ExifInterface.ORIENTATION_TRANSPOSE || orientation == ExifInterface.ORIENTATION_TRANSVERSE
        return if (rotated) bounds.outHeight to bounds.outWidth else bounds.outWidth to bounds.outHeight
    }

    internal fun removePath(path: String) {
        val file = File(path)
        // Only an image directly within an app-owned, digest-named ROM directory is eligible.
        val directory = file.parentFile ?: return
        if (!ownedImage(file)) return
        file.delete()
        if (directory.list()?.isEmpty() == true) directory.delete()
    }

    internal fun remove(fileId: String) {
        val directory = File(root, directoryKey(fileId))
        if (!ownedRomDirectory(directory)) return
        directory.listFiles()?.forEach { file ->
            if (artworkOwnedFile(directory, file)) file.delete()
        }
        directory.delete()
    }

    /** Recover abandoned images after a crash between file rename and the SQLite commit. */
    internal fun reconcile(paths: Set<String>) {
        // Android can expose the same app storage through different path aliases across
        // process starts. Compare file identities before treating a stored cover as orphaned.
        if (Files.isDirectory(root.toPath(), NOFOLLOW_LINKS)) {
            val retained = paths.asSequence().map(::File).filter(::ownedImage)
                .mapTo(hashSetOf()) { it.canonicalPath }
            root.listFiles()?.forEach { directory ->
                if (!ownedRomDirectory(directory)) return@forEach
                directory.listFiles()?.forEach { image ->
                    if (artworkOwnedFile(directory, image) && image.canonicalPath !in retained)
                        removePath(image.absolutePath)
                }
                if (directory.list()?.isEmpty() == true) directory.delete()
            }
        }
        // Live stages are short-lived; don't disturb another request while reconciling.
        val cutoff = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
        if (Files.isDirectory(staging.toPath(), NOFOLLOW_LINKS)) {
            staging.listFiles()?.forEach {
                if (artworkOwnedFile(staging, it) && it.lastModified() < cutoff) it.delete()
            }
        }
    }

    companion object {
        private val directoryKeyPattern = Regex("[0-9a-f]{64}")
        const val MAX_IMAGE_BYTES = 8L * 1024 * 1024
        const val MAX_IMAGE_PIXELS = 16_777_216L
        const val CACHE_BYTES = 2L * 1024 * 1024 * 1024

        fun validDimensions(width: Int?, height: Int?): Boolean =
            width != null && height != null && width in 1..8192 && height in 1..8192 &&
                width.toLong() * height <= MAX_IMAGE_PIXELS

        internal fun directoryKey(fileId: String): String = gameMetadataDigest(fileId)
    }
}

/** A nonempty read request must make progress or report EOF; do not spin on broken sources. */
internal fun copyGameArtwork(input: InputStream, output: OutputStream): Long {
    val buffer = ByteArray(32 * 1024)
    var count = 0L
    while (true) {
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
        // Probe at most one byte beyond the limit; never fetch a full extra NAS/HTTP block.
        val requested = minOf(buffer.size.toLong(), GameArtworkFiles.MAX_IMAGE_BYTES - count + 1).toInt()
        val read = input.read(buffer, 0, requested)
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
        if (read == -1) return count
        if (read !in 1..requested) throw IOException("Artwork input returned an invalid read length")
        count += read
        if (count > GameArtworkFiles.MAX_IMAGE_BYTES)
            throw GameArtworkValidationException(GameArtworkFailure.BYTES)
        output.write(buffer, 0, read)
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
    }
}

/** Conservative logical-byte budget (shared hard-link blocks may use less actual space). */
internal fun gameArtworkBudgetBytes(configuredMb: Int, usableBytes: Long, existingBytes: Long): Long {
    val mib = 1024L * 1024L
    val preferred = if (configuredMb > 0) configuredMb.toLong() * mib else GameArtworkFiles.CACHE_BYTES
    if (usableBytes <= 0L) return minOf(preferred, 128L * mib)
    val available = usableBytes.coerceAtMost(Long.MAX_VALUE - existingBytes.coerceAtLeast(0L)) +
        existingBytes.coerceAtLeast(0L)
    val desired = if (configuredMb > 0) preferred else minOf(preferred, maxOf(128L * mib, available / 5 * 2))
    return minOf(desired, (available - 128L * mib).coerceAtLeast(0L))
}
