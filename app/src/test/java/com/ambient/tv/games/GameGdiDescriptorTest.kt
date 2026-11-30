package com.ambient.tv.games

import com.ambient.tv.data.files.SeekableMedia
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CancellationException

class GameGdiDescriptorTest {
    private class Source(val data: ByteArray, val chunk: Int, override val size: Long = data.size.toLong()) : SeekableMedia {
        override fun read(position: Long, buffer: ByteArray, count: Int): Int {
            if (position >= data.size) return -1
            val n = minOf(chunk, count, data.size - position.toInt())
            data.copyInto(buffer, 0, position.toInt(), position.toInt() + n)
            return n
        }
        override fun close() = Unit
    }

    @Test fun boundedTrackParserPreservesValidTrackNamesAndRejectsOversizedTables() {
        for (count in 1..GameDiscCompanionTraversal.MAX_FILES) {
            val text = count.toString() + "\n" + (1..count).joinToString("\r\n") {
                "$it 0 4 2352 \"track $it.bin\" 0"
            }
            val names = (1..count).map { "track $it.bin" }
            assertEquals(names, parseGdiTrackNames(text))
            assertEquals(names, GameRomPreparer.gdiFiles(text))
        }
        for (bad in listOf("513\n", "2147483647\n", "1\n1 0 4 2352 a\u0000.bin 0",
            "2\n1 0 4 2352 a.bin 0", "1\n1 0 4 2352 a.bin 0\n2 0 4 2352 b.bin 0")) {
            assertThrows(IOException::class.java) { parseGdiTrackNames(bad) }
        }
        assertThrows(IOException::class.java) {
            parseGdiTrackNames("2\n1 0 4 2352 a.bin 0\n2 0 4 2352 b.bin 0", 1)
        }
        try {
            Thread.currentThread().interrupt()
            assertThrows(java.io.InterruptedIOException::class.java) {
                parseGdiTrackNames("1\n1 0 4 2352 a.bin 0")
            }
        } finally { Thread.interrupted() }
    }

    @Test fun directGdiRequiresTheCompleteDeclaredTrackTable() {
        val bytes = "2\r\n1 0 4 2352 track01.bin 0\r\n2 45000 4 2352 \"track 02.bin\" 0\r\n".toByteArray()
        for (chunk in 1..bytes.size) {
            assertEquals(listOf("game.gdi", "track01.bin", "track 02.bin"),
                readDirectGdiNames(Source(bytes, chunk), bytes.size.toLong(), "game.gdi", 8))
        }
        for (bad in listOf("3\n1 0 4 2352 a.bin 0", "1\ninvalid", "0",
            "1\n1 0 4 2352 game.gdi 0", "1\n1 0 4 2352 ../a.bin 0",
            "2\n1 0 4 2352 a.bin 0\n2 45000 4 2352 A.BIN 0")) {
            val raw = bad.toByteArray()
            assertThrows(IOException::class.java) {
                readDirectGdiNames(Source(raw, 3), raw.size.toLong(), "game.gdi", 8)
            }
        }
        assertThrows(IOException::class.java) {
            readDirectGdiNames(Source(bytes, 3, bytes.size.toLong() + 1), bytes.size.toLong(), "game.gdi", 8)
        }
        assertThrows(IOException::class.java) {
            readDirectGdiNames(Source(bytes, 3, bytes.size.toLong() + 1), bytes.size.toLong() + 1, "game.gdi", 8)
        }
        assertThrows(IOException::class.java) {
            readDirectGdiNames(Source(bytes, 0), bytes.size.toLong(), "game.gdi", 8)
        }
        assertThrows(IOException::class.java) {
            readDirectGdiNames(Source(bytes, 3), bytes.size.toLong(), "game.gdi", 1)
        }
        var checks = 0
        assertThrows(CancellationException::class.java) {
            readDirectGdiNames(Source(bytes, 1), bytes.size.toLong(), "game.gdi", 8) {
                if (++checks == 3) throw CancellationException()
            }
        }
    }
}
