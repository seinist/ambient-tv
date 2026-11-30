package com.ambient.tv.games

import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.channels.ClosedByInterruptException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption.READ
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest

/** Optional JPEG previews must not grow an unbounded allocation before their size is checked. */
internal class GameStatePreviewOutput(private val maxBytes: Int) : OutputStream() {
    init { require(maxBytes > 0) }
    private val chunks = ArrayList<ByteArray>()
    private var size = 0
    private var failed = false
    private var interrupted: InterruptedIOException? = null

    private fun checkActive() {
        interrupted?.let { throw it }
        try {
            checkGameStateInterrupted()
        } catch (error: InterruptedIOException) {
            // A native encoder may catch an OutputStream exception. Never return its partial data.
            interrupted = error
            throw error
        }
    }

    private fun reserve(count: Int) {
        checkActive()
        if (failed || count > maxBytes - size) {
            failed = true
            throw IOException("Save preview exceeds limit")
        }
    }

    private fun chunk(): ByteArray {
        if (size % CHUNK_BYTES == 0) chunks.add(ByteArray(minOf(CHUNK_BYTES, maxBytes - size)))
        return chunks.last()
    }

    override fun write(value: Int) {
        reserve(1)
        chunk()[size % CHUNK_BYTES] = value.toByte()
        size++
    }

    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        if (offset < 0 || length < 0 || offset > bytes.size - length) throw IndexOutOfBoundsException()
        reserve(length)
        var copied = 0
        while (copied < length) {
            checkActive()
            val block = chunk()
            val position = size % CHUNK_BYTES
            val count = minOf(length - copied, block.size - position)
            bytes.copyInto(block, position, offset + copied, offset + copied + count)
            copied += count
            size += count
        }
    }

    fun finish(encoded: Boolean = true): ByteArray? {
        checkActive()
        if (!encoded || failed || size == 0) return null
        if (chunks.size == 1 && chunks[0].size == size)
            return chunks[0].copyOf().also { checkActive() }
        val result = ByteArray(size)
        var offset = 0
        for (block in chunks) {
            checkActive()
            val count = minOf(block.size, size - offset)
            block.copyInto(result, offset, 0, count)
            offset += count
        }
        checkActive()
        return result
    }

    companion object { private const val CHUNK_BYTES = 16 * 1024 }
}

/** Optional encoding failures discard only the preview, but observed cancellation is terminal. */
internal fun encodeGameStatePreview(maxBytes: Int, encode: (OutputStream) -> Boolean): ByteArray? {
    val output = GameStatePreviewOutput(maxBytes)
    val encoded = try {
        encode(output)
    } catch (error: InterruptedIOException) {
        throw error
    } catch (error: java.util.concurrent.CancellationException) {
        throw error
    } catch (_: Exception) {
        false
    }
    return output.finish(encoded)
}

/** Core provenance uses the observed, bounded regular file rather than an unbounded stream. */
internal fun gameStateCoreStamp(
    file: File,
    maxBytes: Long = 128L * 1024 * 1024,
    checkActive: () -> Unit = ::checkGameStateInterrupted,
): String {
    require(maxBytes > 0)
    checkActive()
    val path = file.toPath()
    fun stat() = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
    val before = stat()
    val size = before.size()
    if (!before.isRegularFile || size !in 1..maxBytes) throw IOException("Invalid core file for state provenance")
    val digest = MessageDigest.getInstance("SHA-256")
    try {
        FileChannel.open(path, READ, NOFOLLOW_LINKS).use { channel ->
            if (channel.size() != size || !sameFirmwareFileSnapshot(before, stat()))
                throw IOException("Core changed before hashing")
            val bytes = ByteArray(minOf(256L * 1024, size).toInt())
            val buffer = ByteBuffer.wrap(bytes)
            var remaining = size
            while (remaining > 0) {
                checkActive()
                buffer.clear()
                buffer.limit(minOf(bytes.size.toLong(), remaining).toInt())
                val count = channel.read(buffer)
                checkActive()
                if (count <= 0) throw IOException("Incomplete core hash read")
                digest.update(bytes, 0, count)
                remaining -= count
            }
            checkActive()
            buffer.clear()
            buffer.limit(1)
            val eof = channel.read(buffer)
            checkActive()
            if (eof != -1 || channel.size() != size)
                throw IOException("Core size changed during hashing")
        }
    } catch (error: ClosedByInterruptException) {
        Thread.currentThread().interrupt()
        throw InterruptedIOException("Core hash interrupted").apply { initCause(error) }
    }
    checkActive()
    if (!sameFirmwareFileSnapshot(before, stat())) throw IOException("Core changed during hashing")
    checkActive()
    val hex = "0123456789abcdef"
    return "sha256:" + digest.digest().joinToString("") {
        val value = it.toInt() and 255
        "" + hex[value ushr 4] + hex[value and 15]
    }
}
