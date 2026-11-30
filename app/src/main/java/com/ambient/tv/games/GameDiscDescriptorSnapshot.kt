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

internal fun observeDiscDescriptorSize(media: SeekableMedia, checkActive: () -> Unit = {}): Long {
    checkDiscDescriptorActive(checkActive)
    val size = media.size
    checkDiscDescriptorActive(checkActive)
    return size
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
        val count = media.read(position.toLong(), scratch, wanted)
        checkDiscDescriptorActive(checkActive)
        if (count !in 1..wanted) throw IOException("Incomplete disc descriptor read")
        scratch.copyInto(bytes, position, 0, count)
        position += count
    }
    checkDiscDescriptorActive(checkActive)
    return bytes
}

private data class LocalDiscStamp(val size: Long, val modified: FileTime, val key: Any?)

private fun localDiscStamp(file: File): LocalDiscStamp {
    checkDiscDescriptorActive()
    // Follow existing legitimate filesystem aliases; compare the target's observed identity.
    val attrs = Files.readAttributes(file.toPath(), BasicFileAttributes::class.java)
    checkDiscDescriptorActive()
    if (!attrs.isRegularFile) throw IOException("Disc descriptor is not a regular file")
    return LocalDiscStamp(attrs.size(), attrs.lastModifiedTime(), attrs.fileKey())
}

/** Local readers also prove EOF and recheck observed identity after closing and parsing. */
internal fun <T> readLocalDiscSnapshot(
    file: File, validateSize: (Long) -> Int, parse: (ByteArray) -> T,
): T {
    checkDiscDescriptorActive()
    val observed = file.length()
    checkDiscDescriptorActive()
    val size = validateSize(observed)
    require(size in 1..GameDiscCompanionTraversal.MAX_DESCRIPTOR_BYTES && size.toLong() == observed)
    val stamp = localDiscStamp(file)
    if (stamp.size != observed) throw IOException("Disc descriptor changed before reading")
    val bytes = ByteArray(size)
    file.inputStream().use { input ->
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
    }
    checkDiscDescriptorActive()
    val result = parse(bytes)
    checkDiscDescriptorActive()
    val finalSize = file.length()
    checkDiscDescriptorActive()
    if (finalSize != observed || localDiscStamp(file) != stamp)
        throw IOException("Disc descriptor changed while reading")
    return result
}
