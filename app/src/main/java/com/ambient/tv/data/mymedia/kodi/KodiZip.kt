package com.ambient.tv.data.mymedia.kodi

import com.ambient.tv.data.files.SeekableMedia
import java.io.InputStream

/**
 * Random access to a ZIP on a [SeekableMedia]: the central directory (ZIP64 included) is read
 * from the end, entries are inflated on demand. Only stored and deflated entries are supported.
 */
class SeekableZip private constructor(private val media: SeekableMedia, val entries: List<Entry>) : java.io.Closeable {
    data class Entry(val name: String, val method: Int, val compressedSize: Long, val size: Long, val localHeader: Long, val crc: Long)

    fun open(entry: Entry): InputStream {
        val header = read(entry.localHeader, 30)
        require(le32(header, 0) == 0x04034b50L) { "Bad ZIP entry" }
        val start = entry.localHeader + 30 + le16(header, 26) + le16(header, 28)
        require(start in 0..media.size && entry.compressedSize in 0..(media.size - start)) { "Invalid ZIP data range" }
        val raw = object : InputStream() {
            private var position = start
            private val end = start + entry.compressedSize
            override fun read(): Int = ByteArray(1).let { if (read(it, 0, 1) <= 0) -1 else it[0].toInt() and 0xFF }
            override fun read(target: ByteArray, offset: Int, length: Int): Int {
                if (position >= end) return -1
                val wanted = minOf(length.toLong(), end - position, 256L * 1024).toInt()
                val buffer = ByteArray(wanted)
                val count = media.read(position, buffer, wanted)
                if (count <= 0) return -1
                System.arraycopy(buffer, 0, target, offset, count)
                position += count
                return count
            }
        }
        val content = when (entry.method) {
            0 -> raw
            8 -> java.util.zip.InflaterInputStream(raw, java.util.zip.Inflater(true), 64 * 1024)
            else -> throw java.io.IOException("Unsupported ZIP method ${entry.method}")
        }
        return Bounded(content, entry.size, entry.crc)
    }

    /** Never more than the size the directory states: an entry that inflates beyond it is refused. */
    private class Bounded(private val input: InputStream, private val limit: Long, private val expectedCrc: Long) : InputStream() {
        private val crc = java.util.zip.CRC32()
        private var count = 0L
        override fun read(): Int = ByteArray(1).let { if (read(it, 0, 1) <= 0) -1 else it[0].toInt() and 0xFF }
        override fun read(target: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            val n = input.read(target, offset, length)
            if (n > 0) {
                if (n > limit - count) throw java.io.IOException("ZIP entry larger than stated")
                count += n
                crc.update(target, offset, n)
            } else if (n < 0 && (count != limit || crc.value != expectedCrc)) {
                throw java.io.IOException("Incomplete or corrupt ZIP entry")
            }
            return n
        }
        override fun close() = input.close()
    }

    override fun close() = media.close()

    private fun read(position: Long, count: Int): ByteArray = read(media, position, count)

    companion object {
        fun open(media: SeekableMedia): SeekableZip {
            try {
                val size = media.size
                val tailLength = minOf(size, 65_557L).toInt()
                val tail = read(media, size - tailLength, tailLength)
                var eocd = -1
                for (i in tail.size - 22 downTo 0) if (le32(tail, i) == 0x06054b50L && i + 22 + le16(tail, i + 20) == tail.size) { eocd = i; break }
                require(eocd >= 0) { "Not a ZIP file" }
                var count = le16(tail, eocd + 10).toLong()
                var cdSize = le32(tail, eocd + 12)
                var cdOffset = le32(tail, eocd + 16)
                if (count == 0xFFFFL || cdSize == 0xFFFFFFFFL || cdOffset == 0xFFFFFFFFL) {
                    val locator = eocd - 20
                    require(locator >= 0 && le32(tail, locator) == 0x07064b50L) { "ZIP64 locator missing" }
                    val record = read(media, le64(tail, locator + 8), 56)
                    require(le32(record, 0) == 0x06064b50L) { "ZIP64 record missing" }
                    count = le64(record, 32); cdSize = le64(record, 40); cdOffset = le64(record, 48)
                }
                require(cdSize in 0..(64L * 1024 * 1024) && count in 0..2_000_000L) { "ZIP directory too large" }
                val cd = read(media, cdOffset, cdSize.toInt())
                val entries = ArrayList<Entry>(count.coerceAtMost(100_000L).toInt())
                var p = 0
                while (p + 46 <= cd.size && le32(cd, p) == 0x02014b50L) {
                    val method = le16(cd, p + 10)
                    var compressed = le32(cd, p + 20)
                    var uncompressed = le32(cd, p + 24)
                    val nameLength = le16(cd, p + 28); val extraLength = le16(cd, p + 30); val commentLength = le16(cd, p + 32)
                    var offset = le32(cd, p + 42)
                    val flags = le16(cd, p + 8)
                    require(p + 46 + nameLength + extraLength + commentLength <= cd.size) { "Truncated ZIP directory" }
                    require(flags and 1 == 0) { "Encrypted ZIP not supported" }
                    val name = String(cd, p + 46, nameLength, if (flags and 0x800 != 0) Charsets.UTF_8 else Charsets.ISO_8859_1)
                    var e = p + 46 + nameLength
                    val extraEnd = e + extraLength
                    while (e + 4 <= extraEnd) {
                        val id = le16(cd, e); val length = le16(cd, e + 2)
                        require(e + 4 + length <= extraEnd) { "Invalid ZIP extra field" }
                        if (id == 1) {
                            val needed = listOf(uncompressed, compressed, offset).count { it == 0xFFFFFFFFL } * 8
                            require(length >= needed) { "Truncated ZIP64 sizes" }
                            var q = e + 4
                            if (uncompressed == 0xFFFFFFFFL) { uncompressed = le64(cd, q); q += 8 }
                            if (compressed == 0xFFFFFFFFL) { compressed = le64(cd, q); q += 8 }
                            if (offset == 0xFFFFFFFFL) { offset = le64(cd, q) }
                        }
                        e += 4 + length
                    }
                    require(uncompressed >= 0 && compressed in 0..size && offset in 0..(size - 30)) { "Invalid ZIP sizes" }
                    entries += Entry(name, method, compressed, uncompressed, offset, le32(cd, p + 16))
                    p = extraEnd + commentLength
                }
                require(entries.size.toLong() == count) { "Incomplete ZIP directory" }
                return SeekableZip(media, entries)
            } catch (error: Throwable) {
                media.close()
                throw error
            }
        }

        private fun read(media: SeekableMedia, position: Long, count: Int): ByteArray {
            require(position in 0..media.size && count >= 0 && count <= media.size - position) { "Invalid ZIP range" }
            val out = ByteArray(count)
            var done = 0
            val buffer = ByteArray(minOf(count, 256 * 1024).coerceAtLeast(1))
            while (done < count) {
                val n = media.read(position + done, buffer, minOf(buffer.size, count - done))
                if (n <= 0) throw java.io.EOFException("ZIP cut short")
                System.arraycopy(buffer, 0, out, done, n)
                done += n
            }
            return out
        }

        private fun le16(b: ByteArray, i: Int): Int = (b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8)
        private fun le32(b: ByteArray, i: Int): Long = (le16(b, i).toLong()) or (le16(b, i + 2).toLong() shl 16)
        private fun le64(b: ByteArray, i: Int): Long = le32(b, i) or (le32(b, i + 4) shl 32)
    }
}
