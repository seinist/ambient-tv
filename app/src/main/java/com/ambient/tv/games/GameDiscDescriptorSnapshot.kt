package com.ambient.tv.games

import com.ambient.tv.data.files.SeekableMedia
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.file.Files
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime

/** Keep format errors distinct from incomplete reads, and give cancellation precedence. */
internal fun checkDiscDescriptorActive(checkActive: () -> Unit = {}) {
    checkActive()
    if (Thread.currentThread().isInterrupted) throw InterruptedIOException("Disc descriptor read interrupted")
}

internal inline fun <T> discDescriptorIo(checkActive: () -> Unit = {}, block: () -> T): T {
    checkDiscDescriptorActive(checkActive)
    val result = try { block() } catch (failure: Exception) {
        rethrowDirectGameCancellation(failure)
        checkDiscDescriptorActive(checkActive)
        throw failure
    }
    checkDiscDescriptorActive(checkActive)
    return result
}

internal fun observeDiscDescriptorSize(media: SeekableMedia, checkActive: () -> Unit = {}): Long =
    discDescriptorIo(checkActive) { media.size }

/** A format rejection is authoritative only if the observed source still matches.
 * Never revalidate on cancellation, and preserve the original error for diagnosis. */
internal inline fun <T> parseObservedDiscSnapshot(verify: () -> Unit, parse: () -> T): T {
    val result = try { discDescriptorIo { parse() } } catch (failure: IOException) {
        rethrowDirectGameCancellation(failure)
        try {
            verify()
        } catch (changed: Exception) {
            if (changed !== failure) changed.addSuppressed(failure)
            throw changed
        }
        throw failure
    }
    verify()
    return result
}

/** SeekableMedia reads into offset zero; use one bounded scratch buffer across short reads. */
internal fun readSeekableDiscSnapshot(
    media: SeekableMedia, size: Int, checkActive: () -> Unit = {},
): ByteArray {
    checkDiscDescriptorActive(checkActive)
    require(size in 1..GameDiscCompanionTraversal.MAX_DESCRIPTOR_BYTES)
    val bytes = ByteArray(size)
    val scratch = ByteArray(minOf(size, 8192))
    var position = 0
    while (position < size) {
        checkDiscDescriptorActive(checkActive)
        val wanted = minOf(scratch.size, size - position)
        val count = discDescriptorIo(checkActive) { media.read(position.toLong(), scratch, wanted) }
        if (count !in 1..wanted) throw IOException("Incomplete disc descriptor read")
        scratch.copyInto(bytes, position, 0, count)
        position += count
    }
    checkDiscDescriptorActive(checkActive)
    return bytes
}

internal data class LocalDiscStamp(val size: Long, val modified: FileTime, val key: Any?)

internal fun localDiscStamp(file: File): LocalDiscStamp {
    // Follow existing legitimate filesystem aliases; compare the target's observed identity.
    val attrs = discDescriptorIo { Files.readAttributes(file.toPath(), BasicFileAttributes::class.java) }
    if (!attrs.isRegularFile) throw IOException("Disc descriptor is not a regular file")
    return LocalDiscStamp(attrs.size(), attrs.lastModifiedTime(), attrs.fileKey())
}

/** Local readers also prove EOF and recheck observed identity after closing and parsing. */
internal fun <T> readLocalDiscSnapshot(
    file: File, validateSize: (Long) -> Int, parse: (ByteArray) -> T,
): T {
    checkDiscDescriptorActive()
    val observed = discDescriptorIo { file.length() }
    val stamp = localDiscStamp(file)
    if (stamp.size != observed) throw IOException("Disc descriptor changed before reading")
    fun verify() {
        val finalSize = discDescriptorIo { file.length() }
        if (finalSize != observed || localDiscStamp(file) != stamp)
            throw IOException("Disc descriptor changed while reading")
    }
    val size = try { validateSize(observed) } catch (failure: IOException) {
        // A missing/nonregular source or a changed size is not a malformed playlist.
        parseObservedDiscSnapshot(::verify) { throw failure }
    }
    require(size in 1..GameDiscCompanionTraversal.MAX_DESCRIPTOR_BYTES && size.toLong() == observed)
    val bytes = ByteArray(size)
    discDescriptorIo { file.inputStream().use { input ->
        var position = 0
        while (position < size) {
            checkDiscDescriptorActive()
            val wanted = minOf(8192, size - position)
            val count = input.read(bytes, position, wanted)
            checkDiscDescriptorActive()
            if (count !in 1..wanted) throw IOException("Incomplete disc descriptor read")
            position += count
        }
        checkDiscDescriptorActive()
        val extra = input.read()
        checkDiscDescriptorActive()
        if (extra != -1) throw IOException("Disc descriptor changed while reading")
    } }
    return parseObservedDiscSnapshot(::verify) { parse(bytes) }
}
