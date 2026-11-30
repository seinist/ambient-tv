package com.ambient.tv.games

import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.ClosedByInterruptException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption.READ
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest

/** Compare only stable identity metadata, not access time changed by reading. */
internal fun sameFirmwareFileSnapshot(before: BasicFileAttributes, after: BasicFileAttributes): Boolean =
    before.isRegularFile && after.isRegularFile &&
        before.size() == after.size() &&
        before.lastModifiedTime() == after.lastModifiedTime() &&
        before.creationTime() == after.creationTime() &&
        before.fileKey() == after.fileKey()

/** Firmware checks are bounded even for damaged or unexpectedly replaced local files. */
internal object GameFirmwareDigest {
    const val MAX_BYTES = 64L * 1024 * 1024
    private const val HEX = "0123456789abcdef"

    fun md5(file: File): String {
        fun checkInterrupted() {
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException("Firmware hash interrupted")
        }
        checkInterrupted()
        val path = file.toPath()
        val attrs = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        if (!attrs.isRegularFile || attrs.size() > MAX_BYTES) throw IOException("Invalid firmware file")
        val digest = MessageDigest.getInstance("MD5")
        try {
            FileChannel.open(path, READ, NOFOLLOW_LINKS).use { channel ->
                val size = channel.size()
                if (size != attrs.size() || size > MAX_BYTES) throw IOException("Firmware size changed")
                val bytes = ByteArray(minOf(64L * 1024, size.coerceAtLeast(1)).toInt())
                val buffer = ByteBuffer.wrap(bytes)
                var remaining = size
                while (remaining > 0) {
                    checkInterrupted()
                    buffer.clear()
                    buffer.limit(minOf(bytes.size.toLong(), remaining).toInt())
                    val count = channel.read(buffer)
                    checkInterrupted()
                    if (count <= 0) throw IOException("Incomplete firmware read")
                    digest.update(bytes, 0, count)
                    remaining -= count
                }
                checkInterrupted()
                buffer.clear()
                buffer.limit(1)
                if (channel.read(buffer) != -1 || channel.size() != size) throw IOException("Firmware size changed")
            }
        } catch (error: ClosedByInterruptException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException("Firmware hash interrupted").apply { initCause(error) }
        }
        checkInterrupted()
        val after = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        checkInterrupted()
        if (!sameFirmwareFileSnapshot(attrs, after)) throw IOException("Firmware file changed during hash")
        checkInterrupted()
        val raw = digest.digest()
        return CharArray(raw.size * 2).also { chars ->
            raw.forEachIndexed { index, byte ->
                val value = byte.toInt() and 255
                chars[index * 2] = HEX[value ushr 4]
                chars[index * 2 + 1] = HEX[value and 15]
            }
        }.concatToString()
    }
}
