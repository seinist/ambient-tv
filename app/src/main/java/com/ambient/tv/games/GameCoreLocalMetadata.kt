package com.ambient.tv.games

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.channels.Channels
import java.nio.charset.CodingErrorAction
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.READ

private fun ensureCoreMetadataActive() {
    if (Thread.currentThread().isInterrupted) throw InterruptedIOException("Core metadata operation interrupted")
}

/** Bound app-private JSON even when a file is malformed, replaced or unexpectedly large. */
internal fun readCoreLocalMetadata(file: File, maxBytes: Int): String {
    require(maxBytes > 0)
    ensureCoreMetadataActive()
    val path = file.toPath()
    if (!Files.isRegularFile(path, NOFOLLOW_LINKS))
        throw IOException("Invalid core metadata file")
    return Files.newByteChannel(path, READ, NOFOLLOW_LINKS).use { channel ->
        // Size and bytes must refer to the same opened inode, not a concurrently replaced path.
        val size = channel.size()
        ensureCoreMetadataActive()
        if (size > maxBytes) throw IOException("Invalid core metadata file")
        val bytes = readCoreLocalMetadataBytes(Channels.newInputStream(channel), size.toInt())
        if (channel.size() != size) throw IOException("Core metadata changed while reading")
        val result = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes)).toString()
        ensureCoreMetadataActive()
        result
    }
}

/** Read only the size observed on the opened channel, plus one EOF probe byte. */
internal fun readCoreLocalMetadataBytes(input: InputStream, size: Int): ByteArray {
    require(size >= 0)
    ensureCoreMetadataActive()
    val buffer = ByteArray(minOf(8192, maxOf(1, size)))
    val output = ByteArrayOutputStream(buffer.size)
    while (true) {
        ensureCoreMetadataActive()
        val remaining = size - output.size()
        val requested = if (remaining < buffer.size) remaining + 1 else buffer.size
        val n = input.read(buffer, 0, requested)
        ensureCoreMetadataActive()
        if (n == -1) break
        if (n !in 1..requested || n > remaining) throw IOException("Invalid or changed core metadata")
        output.write(buffer, 0, n)
    }
    if (output.size() != size) throw IOException("Core metadata changed while reading")
    return output.toByteArray()
}

/** The staged origin and the options cache use the same byte-budget contract as readers. */
internal fun encodeCoreLocalMetadata(text: String, maxBytes: Int): ByteArray {
    require(maxBytes > 0)
    ensureCoreMetadataActive()
    if (text.length > maxBytes) throw IOException("Core metadata exceeds size limit")
    val encoded = Charsets.UTF_8.newEncoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
        .encode(CharBuffer.wrap(text))
    if (encoded.remaining() > maxBytes) throw IOException("Core metadata exceeds size limit")
    val bytes = ByteArray(encoded.remaining()).also { encoded.get(it) }
    ensureCoreMetadataActive()
    return bytes
}

/** A failed options-cache update must not truncate the last readable snapshot. */
internal fun writeCoreLocalMetadata(file: File, text: String, maxBytes: Int) {
    val bytes = encodeCoreLocalMetadata(text, maxBytes)
    val parent = file.absoluteFile.parentFile ?: throw IOException("Missing core metadata directory")
    ensureCoreMetadataActive()
    Files.createDirectories(parent.toPath())
    ensureCoreMetadataActive()
    val temporary = Files.createTempFile(parent.toPath(), "core-metadata-", ".tmp")
    try {
        ensureCoreMetadataActive()
        Files.write(temporary, bytes)
        ensureCoreMetadataActive()
        Files.move(temporary, file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
    } finally {
        Files.deleteIfExists(temporary)
    }
}
