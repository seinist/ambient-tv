package com.ambient.tv.games

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.charset.CodingErrorAction
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE

private fun ensureCoreMetadataActive() {
    if (Thread.currentThread().isInterrupted) throw InterruptedIOException("Core metadata operation interrupted")
}

private fun metadataAttributes(path: Path): BasicFileAttributes? = try {
    Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
} catch (_: NoSuchFileException) { null }

private fun metadataDirectory(path: Path): BasicFileAttributes =
    metadataAttributes(path)?.takeIf { it.isDirectory }
        ?: throw IOException("Invalid core metadata directory")

private fun metadataRegular(path: Path): BasicFileAttributes? = metadataAttributes(path)?.also {
    if (!it.isRegularFile) throw IOException("Invalid core metadata file")
}

// On providers without file keys the type check still applies; do not compare directory
// timestamps, since publishing a sibling file legitimately changes them.
private fun sameMetadataIdentity(before: BasicFileAttributes, after: BasicFileAttributes): Boolean =
    before.fileKey() == null || before.fileKey() == after.fileKey()

private fun requireMetadataDirectory(path: Path, before: BasicFileAttributes) {
    if (!sameMetadataIdentity(before, metadataDirectory(path)))
        throw IOException("Core metadata directory changed")
}

private fun sameMetadataStamp(before: BasicFileAttributes, after: BasicFileAttributes): Boolean =
    sameMetadataIdentity(before, after) && before.size() == after.size() &&
        before.lastModifiedTime() == after.lastModifiedTime()

/** Bound app-private JSON even when a file is malformed, replaced or unexpectedly large. */
internal fun readCoreLocalMetadata(file: File, maxBytes: Int): String {
    require(maxBytes > 0)
    ensureCoreMetadataActive()
    val path = file.toPath().toAbsolutePath().normalize()
    val parent = path.parent ?: throw IOException("Missing core metadata directory")
    val directory = metadataDirectory(parent)
    metadataRegular(path) ?: throw IOException("Missing core metadata file")
    val result = Files.newByteChannel(path, READ, NOFOLLOW_LINKS).use { channel ->
        // Size and bytes must refer to the same opened inode, not a concurrently replaced path.
        val size = channel.size()
        ensureCoreMetadataActive()
        if (size !in 0L..maxBytes.toLong()) throw IOException("Invalid core metadata file")
        val bytes = readCoreLocalMetadataBytes(Channels.newInputStream(channel), size.toInt())
        if (channel.size() != size) throw IOException("Core metadata changed while reading")
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString()
    }
    ensureCoreMetadataActive()
    requireMetadataDirectory(parent, directory)
    // Do not compare pathname inode stamps across the read: a legitimate atomic
    // replacement can change them (and an inode number can be reused after close).
    metadataRegular(path) ?: throw IOException("Missing core metadata file after read")
    ensureCoreMetadataActive()
    return result
}

/** Read only the size observed on the opened channel, plus one EOF probe byte. */
internal fun readCoreLocalMetadataBytes(input: InputStream, size: Int): ByteArray {
    require(size >= 0)
    ensureCoreMetadataActive()
    val bytes = ByteArray(size)
    var offset = 0
    while (offset < size) {
        ensureCoreMetadataActive()
        val requested = minOf(8192, size - offset)
        val n = input.read(bytes, offset, requested)
        ensureCoreMetadataActive()
        if (n !in 1..requested) throw IOException("Invalid or changed core metadata")
        offset += n
    }
    ensureCoreMetadataActive()
    val extra = input.read(ByteArray(1), 0, 1)
    ensureCoreMetadataActive()
    if (extra != -1) throw IOException("Invalid or changed core metadata")
    return bytes
}

/** Compare a staged payload with its source without allocating another full metadata buffer. */
internal fun verifyCoreLocalMetadataBytes(input: InputStream, expected: ByteArray) {
    ensureCoreMetadataActive()
    val scratch = ByteArray(minOf(8192, maxOf(1, expected.size)))
    var offset = 0
    while (offset < expected.size) {
        val requested = minOf(scratch.size, expected.size - offset)
        ensureCoreMetadataActive()
        val n = input.read(scratch, 0, requested)
        ensureCoreMetadataActive()
        if (n !in 1..requested) throw IOException("Invalid core metadata stage")
        for (i in 0 until n) if (scratch[i] != expected[offset + i])
            throw IOException("Core metadata stage verification failed")
        offset += n
    }
    ensureCoreMetadataActive()
    val extra = input.read(scratch, 0, 1)
    ensureCoreMetadataActive()
    if (extra != -1) throw IOException("Invalid core metadata stage")
}

/** Count valid Unicode scalars before allocating the exact output, not the advertised budget. */
internal fun encodeCoreLocalMetadata(text: String, maxBytes: Int, checkActive: () -> Unit = {}): ByteArray {
    require(maxBytes > 0)
    fun active() {
        checkActive()
        ensureCoreMetadataActive()
    }
    active()
    if (text.length > maxBytes) throw IOException("Core metadata exceeds size limit")
    var index = 0
    var nextCheck = 4096
    var size = 0
    while (index < text.length) {
        if (index >= nextCheck) {
            active()
            nextCheck = index + minOf(4096, text.length - index)
        }
        val c = text[index++]
        val width = when {
            c.code <= 0x7f -> 1
            c.code <= 0x7ff -> 2
            Character.isHighSurrogate(c) -> {
                if (index >= text.length || !Character.isLowSurrogate(text[index]))
                    throw IOException("Invalid core metadata UTF-16")
                index++
                4
            }
            Character.isLowSurrogate(c) -> throw IOException("Invalid core metadata UTF-16")
            else -> 3
        }
        if (width > maxBytes - size) throw IOException("Core metadata exceeds size limit")
        size += width
    }
    active()
    val bytes = ByteArray(size)
    val output = ByteBuffer.wrap(bytes)
    val input = CharBuffer.wrap(text)
    val encoder = Charsets.UTF_8.newEncoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
    // Keep surrogate pairs within each window. One encoder writes directly into the
    // exact result buffer; no intermediate growing buffer or full payload copy.
    do {
        active()
        val remaining = text.length - input.position()
        var end = input.position() + minOf(4096, remaining)
        if (end < text.length && Character.isHighSurrogate(text[end - 1])) end--
        input.limit(end)
        val result = encoder.encode(input, output, end == text.length)
        if (result.isError) result.throwException()
        if (!result.isUnderflow || input.position() != end)
            throw IOException("Invalid core metadata encoding extent")
    } while (input.position() < text.length)
    val flushed = encoder.flush(output)
    if (flushed.isError) flushed.throwException()
    if (!flushed.isUnderflow || output.position() != size)
        throw IOException("Invalid core metadata encoding extent")
    active()
    return bytes
}

/** A failed options-cache update must not truncate the last readable snapshot. */
internal fun writeCoreLocalMetadata(file: File, text: String, maxBytes: Int, checkActive: () -> Unit = {}) {
    fun active() {
        checkActive()
        ensureCoreMetadataActive()
    }
    active()
    val bytes = encodeCoreLocalMetadata(text, maxBytes, ::active)
    val target = file.toPath().toAbsolutePath().normalize()
    val parent = target.parent ?: throw IOException("Missing core metadata directory")
    active()
    val existingParent = metadataAttributes(parent)
    if (existingParent == null) Files.createDirectories(parent)
    val directory = metadataDirectory(parent)
    if (existingParent != null && !sameMetadataIdentity(existingParent, directory))
        throw IOException("Core metadata directory changed")
    active()
    requireMetadataDirectory(parent, directory)
    metadataRegular(target)
    val temporary = Files.createTempFile(parent, "core-metadata-", ".tmp")
    val identity = metadataRegular(temporary) ?: throw IOException("Missing core metadata stage")
    var failure: Throwable? = null
    var published = false
    try {
        FileChannel.open(temporary, WRITE, NOFOLLOW_LINKS).use { channel ->
            val buffer = ByteBuffer.wrap(bytes)
            while (buffer.hasRemaining()) {
                active()
                if (channel.write(buffer) <= 0) throw IOException("Incomplete core metadata write")
            }
            active()
            channel.force(true)
        }
        active()
        requireMetadataDirectory(parent, directory)
        val written = metadataRegular(temporary) ?: throw IOException("Missing core metadata stage")
        if (!sameMetadataIdentity(identity, written) || written.size() != bytes.size.toLong())
            throw IOException("Core metadata stage changed")
        Files.newByteChannel(temporary, READ, NOFOLLOW_LINKS).use { channel ->
            if (channel.size() != bytes.size.toLong()) throw IOException("Core metadata stage verification failed")
            verifyCoreLocalMetadataBytes(Channels.newInputStream(channel), bytes)
            if (channel.size() != bytes.size.toLong()) throw IOException("Core metadata stage verification failed")
        }
        active()
        requireMetadataDirectory(parent, directory)
        val verified = metadataRegular(temporary) ?: throw IOException("Missing core metadata stage")
        if (!sameMetadataStamp(written, verified)) throw IOException("Core metadata stage changed")
        // Concurrent valid writers may replace the target; never replace a nonregular entry.
        metadataRegular(target)
        ensureCoreMetadataActive()
        Files.move(temporary, target, ATOMIC_MOVE, REPLACE_EXISTING)
        published = true
    } catch (error: Throwable) {
        failure = error
        throw error
    } finally {
        if (!published) try {
            val remaining = metadataAttributes(temporary)
            // If file keys are unavailable, leave a questionable stage rather than unlink
            // an unrelated replacement. Ordinary filesystems expose stable file keys.
            if (remaining != null && remaining.isRegularFile && identity.fileKey() != null &&
                sameMetadataIdentity(identity, remaining) &&
                metadataAttributes(parent)?.let { it.isDirectory && directory.fileKey() != null &&
                    sameMetadataIdentity(directory, it) } == true)
                Files.deleteIfExists(temporary)
        } catch (cleanup: Exception) {
            if (failure != null) failure.addSuppressed(cleanup) else throw cleanup
        }
    }
}
