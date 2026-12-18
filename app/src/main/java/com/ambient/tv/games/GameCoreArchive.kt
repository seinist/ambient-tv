package com.ambient.tv.games

import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/** Extract a unique requested library, bounding all ZIP entry work, including ignored entries. */
internal fun extractCoreArchive(
    input: InputStream,
    output: OutputStream,
    coreId: String,
    maxCompressedBytes: Long,
    maxExpandedBytes: Long,
    maxEntries: Int = 4096,
    checkActive: () -> Unit = {},
) = extractCoreArchiveInternal(input, output, setOf(coreId), maxCompressedBytes, maxExpandedBytes, maxEntries, null, checkActive)

/** As [extractCoreArchive], for a library that may carry any of [coreIds] (buildbot file stems). */
internal fun extractCoreArchiveNamed(
    input: InputStream,
    output: OutputStream,
    coreIds: Set<String>,
    maxCompressedBytes: Long,
    maxExpandedBytes: Long,
    checkActive: () -> Unit = {},
) = extractCoreArchiveInternal(input, output, coreIds, maxCompressedBytes, maxExpandedBytes, 4096, null, checkActive)

/** Bind the exact bytes consumed during installation to the signed release, not an earlier read of the ZIP. */
internal fun extractVerifiedCoreArchive(
    input: InputStream,
    output: OutputStream,
    coreId: String,
    maxCompressedBytes: Long,
    maxExpandedBytes: Long,
    integrity: CoreArchiveIntegrity,
    maxEntries: Int = 4096,
    checkActive: () -> Unit = {},
) = extractCoreArchiveInternal(input, output, setOf(coreId), maxCompressedBytes, maxExpandedBytes, maxEntries, integrity, checkActive)

private fun extractCoreArchiveInternal(
    input: InputStream,
    output: OutputStream,
    coreIds: Set<String>,
    maxCompressedBytes: Long,
    maxExpandedBytes: Long,
    maxEntries: Int,
    integrity: CoreArchiveIntegrity?,
    checkActive: () -> Unit,
) {
    checkActive()
    require(maxCompressedBytes >= 0L && maxExpandedBytes >= 0L && maxEntries >= 0)
    if (integrity != null) {
        validateSignedCoreArchiveIdentity(integrity.sha256, integrity.size)
        if (integrity.size > maxCompressedBytes) throw GameCoreSignatureException("Core ZIP exceeds download limit")
    }
    val compressedLimit = integrity?.size ?: maxCompressedBytes
    val digest = integrity?.let { MessageDigest.getInstance("SHA-256") }
    val boundedInput = object : FilterInputStream(input) {
        private var bytes = 0L
        private var eof = false

        private fun invalid(message: String): Nothing {
            if (integrity != null) throw GameCoreSignatureException(message)
            throw IOException(message)
        }

        private fun count(n: Int) {
            if (n.toLong() > compressedLimit - bytes) invalid("Core ZIP exceeds compressed size limit")
            bytes += n
        }

        fun finish(scratch: ByteArray) {
            // ZipInputStream stops at the central directory (or other non-local-header bytes).
            // Its read-ahead bytes have already passed this wrapper. Consume only the still
            // unread physical suffix, including comments/trailers, before accepting the archive.
            while (!eof) read(scratch, 0, scratch.size)
            checkActive()
            if (integrity != null) {
                if (bytes != integrity.size) invalid("Core ZIP size does not match signed manifest")
                val expected = ByteArray(32) { index ->
                    integrity.sha256.substring(index * 2, index * 2 + 2).toInt(16).toByte()
                }
                if (!MessageDigest.isEqual(checkNotNull(digest).digest(), expected))
                    invalid("Core ZIP checksum does not match signed manifest")
            }
            checkActive()
        }
        override fun read(): Int {
            checkActive()
            if (eof) return -1
            val value = super.read()
            checkActive()
            if (value !in -1..255) invalid("Invalid core ZIP byte")
            if (value >= 0) {
                count(1)
                digest?.update(value.toByte())
            } else eof = true
            return value
        }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            checkActive()
            if (len == 0) return 0
            if (eof) return -1
            val remaining = compressedLimit - bytes
            val wanted = if (remaining < len) (remaining + 1).toInt() else len
            val n = super.read(b, off, wanted)
            checkActive()
            if (n == -1) {
                eof = true
                return -1
            }
            if (n !in 1..wanted) invalid("Invalid or stalled core ZIP read")
            count(n)
            digest?.update(b, off, n)
            return n
        }
    }
    require(coreIds.isNotEmpty())
    val coreId = coreIds.first()
    val expected = coreIds.flatMap { listOf("${it}_libretro_android.so", "${it}_libretro.so") }.toSet()
    val buffer = ByteArray(minOf(64L * 1024, maxOf(1L, maxExpandedBytes)).toInt())
    var expanded = 0L
    var entries = 0
    var found = false
    ZipInputStream(boundedInput).use { zip ->
        while (true) {
            checkActive()
            val entry = zip.nextEntry
            checkActive()
            if (entry == null) break
            if (++entries > maxEntries) throw GameCoreIncompatibleException("Too many core ZIP entries")
            val name = entry.name.replace('\\', '/').substringAfterLast('/')
            val wanted = !entry.isDirectory && name in expected
            if (wanted && found) throw GameCoreIncompatibleException("Multiple matching $coreId libraries in archive")
            if (entry.size > maxExpandedBytes - expanded)
                throw GameCoreIncompatibleException("Core ZIP exceeds expanded size limit")
            // Drain explicitly: nextEntry would otherwise inflate skipped entries internally,
            // bypassing the expanded-size budget and per-chunk cancellation checks.
            while (true) {
                checkActive()
                val remaining = maxExpandedBytes - expanded
                val requested = if (remaining < buffer.size) (remaining + 1).toInt() else buffer.size
                val n = zip.read(buffer, 0, requested)
                checkActive()
                if (n == -1) break
                if (n !in 1..requested) throw IOException("Invalid or stalled decoded core ZIP read")
                if (n.toLong() > remaining)
                    throw GameCoreIncompatibleException("Core ZIP exceeds expanded size limit")
                expanded += n
                if (wanted) output.write(buffer, 0, n)
                checkActive()
            }
            if (wanted) found = true
        }
        // Reuse the decode buffer where possible; very small expanded limits must not
        // force one-byte reads of a potentially large compressed-only suffix.
        boundedInput.finish(if (buffer.size >= 8192) buffer else ByteArray(8192))
    }
    checkActive()
    if (!found) throw GameCoreIncompatibleException("No matching $coreId library in archive")
}
