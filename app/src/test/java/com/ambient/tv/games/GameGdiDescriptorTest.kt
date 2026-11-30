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

    @Test fun strictTrackNamesRejectMalformedQuotesAndControls() {
        for (index in 1..100) {
            val name = "track$index.bin"
            val unicode = "track $index ä 漢 😀.bin"
            assertEquals(listOf(name), parseGdiTrackNames("1\n1 0 4 2352 $name 0"))
            assertEquals(listOf(unicode), parseGdiTrackNames("1\n1 0 4 2352 \"$unicode\" 0"))
            for (bad in listOf("\"$name", "$name\"", "\"$name\"extra", "track\"$index.bin")) {
                assertThrows(IOException::class.java) {
                    parseGdiTrackNames("1\n1 0 4 2352 $bad 0")
                }
            }
        }
        for (code in (0..31).toList() + 127) {
            val bad = "\"a" + code.toChar() + "b.bin\""
            assertThrows(IOException::class.java) {
                parseGdiTrackNames("1\n1 0 4 2352 $bad 0")
            }
        }
        for (bad in listOf("\"", "\"\"", "\" \"", "\"a\"b\"", "\"\"a\"\"")) {
            assertThrows(IOException::class.java) {
                parseGdiTrackNames("1\n1 0 4 2352 $bad 0")
            }
        }
        assertEquals(listOf("foo.bin"), legacyGdiTrackNames("1\n1 0 4 2352 \"foo.bin 0"))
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

    @Test fun directGdiValidatesAllNamesAndRechecksSourceBeforeReturning() {
        val bytes = "1\n1 0 4 2352 track.bin 0".toByteArray()
        for (invalid in listOf("bad\uD800.gdi", "bad\uDC00.gdi", "a".repeat(4097),
            "é".repeat(2049), "folder/game.gdi", "folder\\game.gdi", "TRACK.BIN")) {
            assertThrows(IOException::class.java) {
                readDirectGdiNames(Source(bytes, bytes.size), bytes.size.toLong(), invalid, 8)
            }
        }
        assertEquals(listOf("game😀.gdi", "track.bin"),
            readDirectGdiNames(Source(bytes, 3), bytes.size.toLong(), "game😀.gdi", 8))
        val oversizedTrack = ("1\n1 0 4 2352 " + "é".repeat(2049) + " 0").toByteArray()
        assertThrows(IOException::class.java) {
            readDirectGdiNames(Source(oversizedTrack, 8192), oversizedTrack.size.toLong(), "game.gdi", 8)
        }
        for (delta in listOf(-1L, 1L)) {
            val changed = object : SeekableMedia {
                private var read = false
                override val size: Long get() = bytes.size.toLong() + if (read) delta else 0L
                override fun read(position: Long, buffer: ByteArray, count: Int): Int {
                    read = true
                    val n = minOf(count, bytes.size - position.toInt())
                    bytes.copyInto(buffer, 0, position.toInt(), position.toInt() + n)
                    return n
                }
                override fun close() = Unit
            }
            assertThrows(IOException::class.java) {
                readDirectGdiNames(changed, bytes.size.toLong(), "game.gdi", 8)
            }
        }
        var checks = 0
        readDirectGdiNames(Source(bytes, bytes.size), bytes.size.toLong(), "game.gdi", 8) { checks++ }
        for (cancelAt in 1..checks) {
            var current = 0
            assertThrows(CancellationException::class.java) {
                readDirectGdiNames(Source(bytes, bytes.size), bytes.size.toLong(), "game.gdi", 8) {
                    if (++current == cancelAt) throw CancellationException()
                }
            }
        }
    }

    @Test fun directGdiCancellationTakesPrecedenceOverInvalidSizeOrReadCount() {
        val raw = "1\n1 0 4 2352 track.bin 0".toByteArray()
        for (stage in listOf("initial", "read", "final")) {
            for (bad in listOf(false, true)) {
                val media = object : SeekableMedia {
                    var queries = 0
                    override val size: Long
                        get() {
                            val cancel = (++queries == 1 && stage == "initial") ||
                                (queries == 2 && stage == "final")
                            if (cancel) Thread.currentThread().interrupt()
                            return raw.size.toLong() + if (cancel && bad) 1 else 0
                        }
                    override fun read(position: Long, buffer: ByteArray, count: Int): Int {
                        check(stage != "initial")
                        if (stage == "read") Thread.currentThread().interrupt()
                        if (stage == "read" && bad) return 0
                        raw.copyInto(buffer, 0, position.toInt(), position.toInt() + count)
                        return count
                    }
                    override fun close() = Unit
                }
                try {
                    assertThrows(java.io.InterruptedIOException::class.java) {
                        readDirectGdiNames(media, raw.size.toLong(), "game.gdi", 8)
                    }
                    assertTrue(Thread.interrupted())
                } finally { Thread.interrupted() }
            }
        }
    }

    @Test fun malformedGdiRechecksSourceAndRetainsOriginalParseFailure() {
        val raw = "2\n1 0 4 2352 a.bin 0".toByteArray()
        for (changed in listOf(false, true)) {
            val source = object : SeekableMedia {
                var observations = 0
                override val size: Long
                    get() = raw.size.toLong() + if (++observations == 2 && changed) 1 else 0
                override fun read(position: Long, buffer: ByteArray, count: Int): Int {
                    raw.copyInto(buffer, 0, position.toInt(), position.toInt() + count)
                    return count
                }
                override fun close() = Unit
            }
            val error = assertThrows(IOException::class.java) {
                readDirectGdiNames(source, raw.size.toLong(), "game.gdi", 8)
            }
            assertEquals(2, source.observations)
            if (changed) {
                assertEquals("Changed GDI descriptor size", error.message)
                assertEquals("Incomplete GDI track list", error.suppressed.single().message)
            } else assertEquals("Incomplete GDI track list", error.message)
        }
    }
}
