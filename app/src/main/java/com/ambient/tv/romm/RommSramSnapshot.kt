package com.ambient.tv.romm

import com.ambient.tv.games.sameFirmwareFileSnapshot
import java.io.IOException
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest

/** The exact local payload paired with its observed file version. */
internal class RommSramSnapshot private constructor(
    val attributes: BasicFileAttributes?,
    val bytes: ByteArray,
    val digest: String,
) {
    val modified: Long get() = attributes?.lastModifiedTime()?.toMillis() ?: 0L
    val exists: Boolean get() = attributes != null
    val stamp: String get() = "${bytes.size}:$modified:$digest"

    /** New mirrors are content-bound; legacy mirrors retain the previous stamp semantics. */
    fun matchesMirror(local: String?): Boolean {
        if (!exists || local == null) return false
        if (local == "${bytes.size}:$modified") return true
        val parts = local.split(':', limit = 4)
        return parts.size == 3 && parts[0] == bytes.size.toString() &&
            parts[1].toLongOrNull() != null && parts[2] == digest
    }

    companion object {
        const val MAX_BYTES = 32L * 1024 * 1024

        fun capture(stat: () -> BasicFileAttributes?, read: () -> ByteArray?,
                    check: () -> Unit): RommSramSnapshot {
            check()
            val before = stat()
            val bytes = when {
                before == null -> ByteArray(0)
                !before.isRegularFile || before.size() !in 0L..MAX_BYTES ->
                    throw IOException("Invalid SRAM snapshot")
                before.size() == 0L -> ByteArray(0)
                else -> read() ?: throw IOException("Cannot read SRAM snapshot")
            }
            check()
            val after = stat()
            if (before == null && after != null ||
                before != null && (after == null || !sameFirmwareFileSnapshot(before, after) ||
                    before.size() != bytes.size.toLong()))
                throw IOException("SRAM changed during capture")
            val digest = digest(bytes, check)
            check()
            return RommSramSnapshot(before, bytes, digest)
        }

        fun stampFor(bytes: ByteArray, modified: Long, check: () -> Unit): String =
            "${bytes.size}:$modified:${digest(bytes, check)}"

        private fun digest(bytes: ByteArray, check: () -> Unit): String {
            val hash = MessageDigest.getInstance("SHA-256")
            var offset = 0
            while (offset < bytes.size) {
                check()
                val count = minOf(64 * 1024, bytes.size - offset)
                hash.update(bytes, offset, count)
                offset += count
            }
            check()
            return hash.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
