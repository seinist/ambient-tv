package com.ambient.tv.games.library

import com.ambient.tv.data.files.SeekableMedia
import com.ambient.tv.games.gameMediaIo
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.text.Normalizer
import java.io.IOException
import java.util.Locale
import java.util.zip.CRC32

/** Alternate catalog checksum without changing the ROM or the provider's original checksum. */
internal object GameRomChecksums {
    data class Result(val crc32: String?, val datCrc32: String? = null)
    private val CRC = Regex("[0-9A-Fa-f]{8}")
    private val EXCLUDED = setOf("zip", "7z", "rar", "gz", "cue", "m3u", "gdi", "chd",
        "iso", "cso", "zso", "wbfs", "rvz", "ciso", "pbp", "cdi")

    fun canHash(filename: String, size: Long): Boolean {
        val extension = filename.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val limit = when (extension) {
            "nds", "dsi", "ids" -> 512L
            "3ds", "cci", "cxi" -> 4096L
            // Official engine DATs include remaster PAKs and large WAD/PK3 assets.
            // This local streaming limit does not raise the independent NAS limit.
            "wad", "iwad", "pwad", "pak", "pk3" -> 1024L
            else -> 128L
        }
        return extension !in EXCLUDED && size in 1..limit * 1024 * 1024
    }

    /** Small cartridge ROMs are still verified over NAS. Large raw dumps are matched by
     * filename/DAT and bounded header reads instead; local scans retain full verification. */
    fun canHashDuringScan(filename: String, size: Long, remote: Boolean): Boolean =
        canHash(filename, size) && (!remote || size <= 16L * 1024 * 1024)

    /** Preserve the scan's InterruptedException contract even for wrapped transport cancellation. */
    private inline fun <T> checksumIo(block: () -> T): T = try {
        gameMediaIo(block = block)
    } catch (failure: InterruptedIOException) {
        if (failure is SocketTimeoutException && !Thread.currentThread().isInterrupted) throw failure
        Thread.currentThread().interrupt()
        throw InterruptedException("ROM checksum interrupted").apply { initCause(failure) }
    }

    /** Bind a catalog CRC to the size reported by the actual open source, not a stale listing. */
    fun read(systemId: String, size: Long, media: SeekableMedia): Result {
        require(size > 0)
        if (checksumIo { media.size } != size) throw IOException("ROM size changed before checksum")
        val result = read(systemId, size, media::read)
        if (checksumIo { media.size } != size) throw IOException("ROM size changed during checksum")
        return result
    }

    /** One bounded streaming pass over a raw ROM, never an in-memory ROM or cache copy. */
    fun read(systemId: String, size: Long, readAt: (Long, ByteArray, Int) -> Int): Result {
        require(size > 0)
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
        val crc = CRC32()
        val chunk = ByteArray(minOf(128L * 1024, size).toInt())
        // Only these two formats use an alternate header-derived DAT checksum.
        val prefix = when {
            systemId == "nds" && size >= 512 -> ByteArray(0x84)
            systemId == "snes" && size >= 32 * 1024 + 512 && size % (32 * 1024) == 512L -> ByteArray(512)
            else -> null
        }
        var offset = 0L
        while (offset < size) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val length = minOf(chunk.size.toLong(), size - offset).toInt()
            val read = checksumIo { readAt(offset, chunk, length) }
            if (read <= 0 || read > length) throw IOException("ROM read truncated")
            if (prefix != null && offset < prefix.size) chunk.copyInto(prefix, offset.toInt(), 0,
                minOf(read, prefix.size - offset.toInt()))
            crc.update(chunk, 0, read)
            offset += read
        }
        val result = forRom(systemId, size, prefix, hex(crc.value))
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
        return result
    }

    /**
     * SNES copier dumps prepend 512 bytes to a whole number of 32 KiB ROM banks.
     * When a whole-ROM CRC is available (from archive metadata or a verified stream),
     * the prefix already read for the internal title is sufficient to derive the alternate CRC.
     * CRC(A + B) = shift(CRC(A), length(B)) xor CRC(B), so removing the prefix needs no full
     * decompression, ROM allocation, second network pass, or cache copy.
     */
    fun forRom(systemId: String, size: Long, prefix: ByteArray?, crc32: String?): Result {
        val raw = crc32?.takeIf { it.matches(CRC) }?.uppercase(Locale.ROOT)
        if (raw != null && systemId == "nds") return Result(raw, ndsPaddedCrc(size, prefix, raw))
        if (raw == null || systemId != "snes" || size < 32 * 1024 + 512 ||
            size % (32 * 1024) != 512L || prefix == null || prefix.size < 512) return Result(raw)
        val header = CRC32().apply { update(prefix, 0, 512) }.value
        return Result(raw, hex(raw.toLong(16) xor shift(header, size - 512)))
    }

    /**
     * A trimmed DS dump omits trailing cartridge padding. Try its nominal capacity with
     * erased (FF) bytes as a second checksum, never replacing the actual ROM identity.
     * Only an exact DAT CRC match can confirm this hypothesis; no ROM bytes are synthesized.
     */
    private fun ndsPaddedCrc(size: Long, prefix: ByteArray?, raw: String): String? {
        if (prefix == null || prefix.size < 0x84 || size < 0x200) return null
        // Only standard DS cartridges. DSi has additional layout/size rules.
        if (prefix[0x12].toInt() != 0) return null
        if ((0x0c..0x0f).any { (prefix[it].toInt() and 255).let { c -> c !in 48..57 && c !in 65..90 } }) return null
        val capacity = prefix[0x14].toInt() and 255
        if (capacity !in 0..12) return null
        val nominal = 128L * 1024 shl capacity
        val used = (0..3).fold(0L) { acc, i -> acc or ((prefix[0x80 + i].toLong() and 255) shl (8 * i)) }
        if (used < 0x200 || used > size || size >= nominal) return null
        var remaining = nominal - size
        var power = 0
        var result = raw.toLong(16)
        // Reuse immutable byte-shift and erased-block powers across the entire scan.
        while (remaining > 0) {
            if (remaining and 1L != 0L) result = CrcPowers.appendErased(result, power)
            remaining = remaining ushr 1
            power += 1
        }
        return hex(result)
    }

    fun hex(crc: Long): String = crc.toString(16).uppercase(Locale.ROOT).padStart(8, '0')

    /** Apply the reflected CRC-32 polynomial for [bytes] zero bytes in O(log(bytes)). */
    private fun shift(crc: Long, bytes: Long): Long {
        var remaining = bytes
        var result = crc
        var power = 0
        while (remaining > 0) {
            if (remaining and 1L != 0L) result = CrcPowers.shift(result, power)
            remaining = remaining ushr 1
            power += 1
        }
        return result
    }

    /** Lazy JVM object initialization safely publishes read-only tables to concurrent scans.
     * Each index represents 2^index bytes; 63 entries cover every positive Long length.
     * The tables cost about 17 KiB and no matrices are allocated per ROM or padding block.
     */
    private object CrcPowers {
        private fun apply(matrix: LongArray, value: Long): Long {
            var bits = value
            var result = 0L
            while (bits != 0L) {
                result = result xor matrix[java.lang.Long.numberOfTrailingZeros(bits)]
                bits = bits and (bits - 1)
            }
            return result
        }

        private fun square(matrix: LongArray) = LongArray(32) { apply(matrix, matrix[it]) }

        private val shifts = Array(63) { LongArray(32) }.apply {
            var matrix = LongArray(32) { if (it == 0) 0xEDB88320L else 1L shl (it - 1) }
            repeat(3) { matrix = square(matrix) } // one bit -> one byte
            this[0] = matrix
            for (i in 1 until size) this[i] = square(this[i - 1])
        }
        private val erased = LongArray(shifts.size).apply {
            this[0] = CRC32().apply { update(255) }.value
            for (i in 1 until size) this[i] = shift(this[i - 1], i - 1) xor this[i - 1]
        }

        fun shift(crc: Long, power: Int): Long = apply(shifts[power], crc)
        fun appendErased(crc: Long, power: Int): Long = shift(crc, power) xor erased[power]
    }
}

/** Catalog searches ignore title punctuation/spacing, but always return the exact DAT name. */
internal fun gameDatSearchKey(value: String): String =
    Normalizer.normalize(value.lowercase(Locale.ROOT), Normalizer.Form.NFKD).filter(Char::isLetterOrDigit)
