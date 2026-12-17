package com.ambient.tv.games.library

import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class GameRomDatReaderTest {
    @Test fun noIntroAndRedumpXmlExtractOnlyValidatedNamesAndCrcs() {
        val data = """
            <?xml version="1.0"?>
            <datafile>
              <game name="Chrono Trigger (USA)"><rom name="Chrono Trigger.sfc" crc="deadbeef" size="123" /></game>
              <machine name="Sonic the Hedgehog"><rom name="sonic.md" crc="1234ABCD" /></machine>
              <game name="Invalid"><rom name="no-crc.zip" crc="NOTACRC" /></game>
            </datafile>
        """.trimIndent()
        val seen = mutableListOf<GameRomDatReader.Entry>()
        val count = GameRomDatReader.parse(ByteArrayInputStream(data.toByteArray()), seen::add)
        assertEquals(2, count)
        assertEquals("DEADBEEF", seen[0].crc32)
        assertEquals("Chrono Trigger (USA)", seen[0].title)
        assertEquals("Sonic the Hedgehog", seen[1].title)
    }

    @Test fun retroArchClrMameProDatGivesEachRomTheGameName() {
        // As in libretro-database: a header block, several roms per game, keys without a value.
        val data = "\uFEFF" + """
            clrmamepro (
                name "Nintendo - Nintendo Entertainment System"
                version "2026.11.14"
            )

            game (
                name "Duck Tales (USA)"
                region "USA"
                rom ( name "Duck Tales (USA).nes" size 131088 crc 1A2B3C4D md5 00 sha1 00 )
                rom ( name "Duck Tales (USA).unh" size 131072 crc deadbeef )
            )
            game (
                name "No Checksum (Japan)"
                rom ( name "No Checksum (Japan).nes" size 16 )
                comment ( "ignored" ( nested ) )
            )
            game (
                rom ( name "Only Rom Name (Europe).gba" crc 0000ABCD )
            )
        """.trimIndent()
        val seen = mutableListOf<GameRomDatReader.Entry>()
        val count = GameRomDatReader.parse(ByteArrayInputStream(data.toByteArray()), seen::add)
        assertEquals(3, count)
        assertEquals(GameRomDatReader.Entry("1A2B3C4D", "Duck Tales (USA)"), seen[0])
        assertEquals(GameRomDatReader.Entry("DEADBEEF", "Duck Tales (USA)"), seen[1])
        assertEquals(GameRomDatReader.Entry("0000ABCD", "Only Rom Name (Europe)"), seen[2])
    }

    @Test fun partialTextCatalogsAndExcessiveNestingCannotReplaceThePreviousCatalog() {
        val valid = "game ( name \"Complete\" rom ( name complete.pak crc 12345678 ) )"
        for (tail in listOf(
            " game ( name \"Truncated\" rom ( name partial.pak crc AABBCCDD )",
            " game ( name \"unterminated",
            " game",
            " machine ",
            " )",
            " comment " + "(".repeat(65) + ")".repeat(65),
        )) {
            assertThrows(java.io.IOException::class.java) {
                GameRomDatReader.parse(ByteArrayInputStream((valid + tail).toByteArray())) { }
            }
        }
        val seen = mutableListOf<GameRomDatReader.Entry>()
        assertEquals(1, GameRomDatReader.parse(ByteArrayInputStream(valid.toByteArray()), seen::add))
        assertEquals(GameRomDatReader.Entry("12345678", "Complete"), seen.single())
    }

    @Test fun overlongCatalogNamesAreNotSilentlyTruncatedIntoAFalseIdentity() {
        val longName = "X".repeat(161)
        val text = "game ( name \"$longName\" rom ( name game.pak crc 12345678 ) )"
        val xml = "<datafile><game name=\"$longName\"><rom crc=\"12345678\"/></game></datafile>"
        for (data in listOf(text, xml)) {
            assertEquals(0, GameRomDatReader.parse(ByteArrayInputStream(data.toByteArray())) {
                throw AssertionError("Overlong title must not be published")
            })
        }
    }

    @Test fun interruptedAndStalledDatInputsFailRatherThanPublishPartialResults() {
        Thread.currentThread().interrupt()
        try {
            assertThrows(java.io.InterruptedIOException::class.java) {
                GameRomDatReader.parse(ByteArrayInputStream("game ( )".toByteArray())) { }
            }
        } finally { Thread.interrupted() }
        val stalled = object : java.io.InputStream() {
            override fun read() = 0
            override fun read(b: ByteArray, off: Int, len: Int) = 0
        }
        assertThrows(java.io.IOException::class.java) { GameRomDatReader.parse(stalled) { } }
    }

    @Test fun xmlAfterWhitespaceIsStillReadAsXml() {
        val data = "\n  <datafile><game name=\"Tetris (World)\"><rom name=\"t.gb\" crc=\"46DF91AD\"/></game></datafile>"
        val seen = mutableListOf<GameRomDatReader.Entry>()
        GameRomDatReader.parse(ByteArrayInputStream(data.toByteArray()), seen::add)
        assertEquals(listOf(GameRomDatReader.Entry("46DF91AD", "Tetris (World)")), seen)
    }

    @Test fun doctypeIsRejectedRatherThanFollowingExternalEntities() {
        val data = "<!DOCTYPE datafile [<!ENTITY exploit SYSTEM \"file:///etc/passwd\">]><datafile />"
        assertThrows(Exception::class.java) {
            GameRomDatReader.parse(ByteArrayInputStream(data.toByteArray())) { }
        }
    }
    @Test fun nestedExtensionRecordsCannotOverwriteActiveGameOrRom() {
        val text = """
            header ( game ( name "Ignore header" rom ( crc 00000001 ) ) )
            game (
                name "Outer"
                metadata ( game ( name "Ignore game" rom ( crc 00000002 ) ) )
                rom ( name original.bin crc 12345678 extra ( rom ( name other.bin crc 00000003 ) ) )
                rom ( name second.bin crc DEADBEEF )
            )
            machine ( rom ( name fallback.bin crc AABBCCDD ) )
            rom ( name orphan.bin crc 00000004 )
        """.trimIndent()
        val xml = """
            <datafile>
                <header><game name="Ignore header"><rom crc="00000001"/></game></header>
                <game name="Outer">
                    <metadata><game name="Ignore game"><rom crc="00000002"/></game></metadata>
                    <rom name="original.bin" crc="12345678"><extra><rom name="other.bin" crc="00000003"/></extra></rom>
                    <rom name="second.bin" crc="DEADBEEF"/>
                </game>
                <machine><rom name="fallback.bin" crc="AABBCCDD"/></machine>
                <rom name="orphan.bin" crc="00000004"/>
            </datafile>
        """.trimIndent()
        val expected = listOf(
            GameRomDatReader.Entry("12345678", "Outer"),
            GameRomDatReader.Entry("DEADBEEF", "Outer"),
            GameRomDatReader.Entry("AABBCCDD", "fallback"),
        )
        for (data in listOf(text, xml)) {
            val seen = mutableListOf<GameRomDatReader.Entry>()
            assertEquals(expected.size, GameRomDatReader.parse(ByteArrayInputStream(data.toByteArray()), seen::add))
            assertEquals(expected, seen)
        }
    }

    @Test fun rootGameXmlRemainsSupportedWithoutAContainer() {
        val data = """<game name="Standalone"><rom crc="12345678"/></game>"""
        val seen = mutableListOf<GameRomDatReader.Entry>()
        assertEquals(1, GameRomDatReader.parse(ByteArrayInputStream(data.toByteArray()), seen::add))
        assertEquals(listOf(GameRomDatReader.Entry("12345678", "Standalone")), seen)
    }


    @Test fun cancellationInsideReceiveStopsEvenWithMoreBufferedEntries() {
        val text = "game ( name Game rom ( crc 12345678 ) rom ( crc AABBCCDD ) )"
        val xml = "<datafile><game name=\"Game\"><rom crc=\"12345678\"/><rom crc=\"AABBCCDD\"/></game></datafile>"
        for (data in listOf(text, xml)) {
            var received = 0
            try {
                assertThrows(java.io.InterruptedIOException::class.java) {
                    GameRomDatReader.parse(ByteArrayInputStream(data.toByteArray())) {
                        received++
                        Thread.currentThread().interrupt()
                    }
                }
            } finally { Thread.interrupted() }
            assertEquals(1, received)
        }
    }

    @Test fun textTokenCrossingCharacterBufferBoundaryKeepsExactNameAndChecksum() {
        val text = " ".repeat(4080) + "game ( name \"Spiel 日本語\" rom ( crc AABBCCDD ) )"
        val seen = mutableListOf<GameRomDatReader.Entry>()
        assertEquals(1, GameRomDatReader.parse(ByteArrayInputStream(text.toByteArray()), seen::add))
        assertEquals(listOf(GameRomDatReader.Entry("AABBCCDD", "Spiel 日本語")), seen)
    }

    @Test fun invalidInputReadLengthsFailBeforeBufferedParserCanUseThem() {
        for (result in listOf(-2, 8193)) {
            val stream = object : java.io.InputStream() {
                override fun read(): Int = result
                override fun read(b: ByteArray, off: Int, len: Int): Int = result
            }
            assertThrows(java.io.IOException::class.java) { GameRomDatReader.parse(stream) { } }
        }
    }

    @Test fun datReadBudgetLimitsUpstreamRequestsAndStaysFailedAfterOverflow() {
        for (limit in 0..64) {
            for (extra in 0..1) {
                val source = object : ByteArrayInputStream(ByteArray(limit + extra)) {
                    var requested = 0
                    var calls = 0
                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        requested = len
                        calls++
                        return super.read(b, off, len)
                    }
                }
                val input = GameDatInput(source, limit.toLong())
                val bytes = ByteArray(128)
                if (extra == 0) {
                    assertEquals(if (limit == 0) -1 else limit, input.read(bytes, 2, 100))
                    assertEquals(limit + 1, source.requested)
                    assertEquals(-1, input.read(bytes))
                    assertEquals(1, source.requested)
                } else {
                    assertThrows(java.io.IOException::class.java) { input.read(bytes, 2, 100) }
                    assertEquals(limit + 1, source.requested)
                    val calls = source.calls
                    assertThrows(java.io.IOException::class.java) { input.read(bytes) }
                    assertThrows(java.io.IOException::class.java) { input.read() }
                    assertEquals(calls, source.calls)
                }
            }
        }
    }

    @Test fun datBudgetAlsoAppliesToSingleByteAndSkipReads() {
        val single = GameDatInput(ByteArrayInputStream(byteArrayOf(1, 2)), 1)
        assertEquals(1, single.read())
        assertThrows(java.io.IOException::class.java) { single.read() }
        assertThrows(java.io.IOException::class.java) { single.read() }

        val skipped = GameDatInput(ByteArrayInputStream(ByteArray(5)), 4)
        assertEquals(4L, skipped.skip(4))
        assertThrows(java.io.IOException::class.java) { skipped.skip(1) }

        val unbounded = GameDatInput(ByteArrayInputStream(byteArrayOf(1, 2)), Long.MAX_VALUE)
        assertEquals(2, unbounded.read(ByteArray(8)))
        assertEquals(-1, unbounded.read())
    }


    @Test fun parserNeverReadsMoreThanOneByteBeyondActualDatLimit() {
        val limit = 32 * 1024 * 1024
        val prefix = "game ( name Game rom ( crc 12345678 ) )".toByteArray()
        for (extra in 0..1) {
            val source = object : java.io.InputStream() {
                var position = 0
                override fun read(): Int {
                    if (position == limit + extra) return -1
                    return (if (position < prefix.size) prefix[position++].toInt() and 255
                        else { position++; 32 })
                }
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (len == 0) return 0
                    org.junit.Assert.assertTrue(len <= limit - position + 1)
                    if (position == limit + extra) return -1
                    // A non-divisor of the parser's buffering size exposes oversize final reads.
                    val count = minOf(len, 8191, limit + extra - position)
                    repeat(count) { b[off + it] = read().toByte() }
                    return count
                }
            }
            val seen = mutableListOf<GameRomDatReader.Entry>()
            if (extra == 0) {
                assertEquals(1, GameRomDatReader.parse(source, seen::add))
            } else {
                assertThrows(java.io.IOException::class.java) {
                    GameRomDatReader.parse(source, seen::add)
                }
            }
            assertEquals(limit + extra, source.position)
            assertEquals(listOf(GameRomDatReader.Entry("12345678", "Game")), seen)
        }
    }


    @Test fun datBudgetCannotBeReusedAfterUncertainSourcePosition() {
        for (interrupt in listOf(false, true)) {
            for (bulk in listOf(false, true)) {
                val source = object : java.io.InputStream() {
                    var calls = 0
                    override fun read(): Int {
                        calls++
                        if (interrupt) {
                            Thread.currentThread().interrupt()
                            return 1
                        }
                        throw java.io.IOException("Source failed after consuming bytes")
                    }
                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        b[off] = read().toByte()
                        return 1
                    }
                }
                val input = GameDatInput(source, 1)
                try {
                    assertThrows(java.io.IOException::class.java) {
                        if (bulk) input.read(ByteArray(8)) else input.read()
                    }
                } finally { Thread.interrupted() }
                assertThrows(java.io.IOException::class.java) { input.read() }
                assertThrows(java.io.IOException::class.java) { input.read(ByteArray(8)) }
                assertEquals(1, source.calls)
            }
        }
    }


    @Test fun cmpGameNameAfterRomRecordsHasTheSameIdentityAsNameBeforeThem() {
        val expected = listOf(
            GameRomDatReader.Entry("12345678", "Canonical 日本語"),
            GameRomDatReader.Entry("DEADBEEF", "Canonical 日本語"),
            GameRomDatReader.Entry("AABBCCDD", "fallback"),
        )
        for (fields in listOf(
            """name "Canonical 日本語" rom ( name first.bin crc 12345678 ) rom ( crc deadbeef )""",
            """rom ( name first.bin crc 12345678 ) name "Canonical 日本語" rom ( crc deadbeef )""",
            """rom ( name first.bin crc 12345678 ) rom ( crc deadbeef ) name "Canonical 日本語" """,
        )) {
            val text = "game ( $fields ) machine ( rom ( name fallback.bin crc AABBCCDD ) )"
            val seen = mutableListOf<GameRomDatReader.Entry>()
            assertEquals(expected.size, GameRomDatReader.parse(text.byteInputStream(), seen::add))
            assertEquals(expected, seen)
        }
    }

    @Test fun conflictingOrIncompleteCmpRecordsDoNotPublishAnyOfTheirRoms() {
        for (text in listOf(
            """game ( name First rom ( crc 12345678 ) name Second )""",
            """game ( name First rom ( crc 12345678 ) rom ( crc 11111111 crc 22222222 ) )""",
            """game ( rom ( name first.bin name second.bin crc 12345678 ) )""",
            """game ( name First rom ( crc 12345678 )""",
            """game ( name First rom ( crc 12345678 ) name )""",
            """game ( name First rom ( crc ) )""",
            """game ( name First rom ( crc ( unexpected ) ) )""",
            """game ( name First rom ( name ) )""",
        )) {
            val seen = mutableListOf<GameRomDatReader.Entry>()
            assertThrows(java.io.IOException::class.java) {
                GameRomDatReader.parse(text.byteInputStream(), seen::add)
            }
            assertEquals(emptyList<GameRomDatReader.Entry>(), seen)
        }
        val identical = """game ( name First name First rom ( crc deadbeef crc DEADBEEF ) )"""
        val seen = mutableListOf<GameRomDatReader.Entry>()
        assertEquals(1, GameRomDatReader.parse(identical.byteInputStream(), seen::add))
        assertEquals(listOf(GameRomDatReader.Entry("DEADBEEF", "First")), seen)
    }

    @Test fun bothDatFormatsRejectMalformedUtf8InsteadOfInventingReplacementTitles() {
        for ((prefix, suffix) in listOf(
            """game ( name "Bad""" to """" rom ( crc 12345678 ) )""",
            """<datafile><game name="Bad""" to """" ><rom crc="12345678"/></game></datafile>""",
        )) {
            for (bad in listOf(byteArrayOf(0xC0.toByte(), 0xAF.toByte()),
                byteArrayOf(0xED.toByte(), 0xA0.toByte(), 0x80.toByte()),
                byteArrayOf(0xFF.toByte()), byteArrayOf(0xE2.toByte()))) {
                assertThrows(java.io.IOException::class.java) {
                    GameRomDatReader.parse((prefix.toByteArray() + bad + suffix.toByteArray()).inputStream()) { }
                }
            }
        }
        val expected = listOf(GameRomDatReader.Entry("12345678", "Ä 日本語 🕹"))
        for (data in listOf(
            """game ( name "Ä 日本語 🕹" rom ( crc 12345678 ) )""",
            """<datafile><game name="Ä 日本語 🕹"><rom crc="12345678"/></game></datafile>""",
        )) {
            for (leading in listOf("", "\uFEFF", " ".repeat(8193), "\uFEFF" + " ".repeat(8193))) {
                val seen = mutableListOf<GameRomDatReader.Entry>()
                assertEquals(1, GameRomDatReader.parse((leading + data).byteInputStream(), seen::add))
                assertEquals(expected, seen)
            }
        }
    }

    @Test fun cmpRecordBufferIsBoundedEvenIfNoValidTitleCanBeEmitted() {
        val input = buildString {
            append("game ( name \"")
            append("x".repeat(161))
            append("\" ")
            repeat(150_001) { append("rom ( crc 12345678 ) ") }
            append(")")
        }
        assertThrows(java.io.IOException::class.java) {
            GameRomDatReader.parse(input.byteInputStream()) {
                throw AssertionError("Invalid title must not be emitted")
            }
        }
    }


    @Test fun arcadeCatalogsAreKeyedBySetNameNotByThePackersCrc() {
        val data = """
            clrmamepro (
                name "FBNeo - Arcade Games"
            )

            game (
                name "Street Fighter II - The World Warrior (World 910522)"
                rom ( name sf2.zip size 1 crc C1544E79 )
            )

            game (
                name "Nested Path"
                rom ( name "sub/kof98.zip" size 1 crc 12345678 )
            )

            game (
                name "Chip Dump"
                rom ( name chip.bin size 1 crc 87654321 )
            )
        """.trimIndent()
        val seen = mutableListOf<GameRomDatReader.Entry>()
        val count = GameRomDatReader.parse(ByteArrayInputStream(data.toByteArray()), keyBySetName = true, seen::add)
        assertEquals(1, count)
        assertEquals(GameRomDatReader.Entry("S:sf2", "Street Fighter II - The World Warrior (World 910522)"), seen.single())
        val xml = """<datafile><game name="Pac-Man (Midway)"><rom name="PACMAN.ZIP" crc="00000000"/></game></datafile>"""
        val fromXml = mutableListOf<GameRomDatReader.Entry>()
        assertEquals(1, GameRomDatReader.parse(ByteArrayInputStream(xml.toByteArray()), keyBySetName = true, fromXml::add))
        assertEquals("S:pacman", fromXml.single().crc32)
    }
}
