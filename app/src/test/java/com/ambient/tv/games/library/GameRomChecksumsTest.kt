package com.ambient.tv.games.library

import java.io.IOException
import java.util.Random
import java.util.zip.CRC32
import org.junit.Assert.*
import org.junit.Test

class GameRomChecksumsTest {
    private fun crc(bytes: ByteArray) = GameRomChecksums.hex(CRC32().apply { update(bytes) }.value)

    @Test fun headerlessChecksumMatchesActualPayloadForDifferentRomSizesAndHeaderContents() {
        for (banks in listOf(1, 2, 7, 32, 96)) {
            val random = Random(banks.toLong())
            val header = ByteArray(512).also(random::nextBytes)
            val payload = ByteArray(banks * 32 * 1024).also(random::nextBytes)
            val full = header + payload
            val result = GameRomChecksums.forRom("snes", full.size.toLong(), header, crc(full))
            assertEquals("Raw provider identity must not change", crc(full), result.crc32)
            assertEquals(crc(payload), result.datCrc32)
        }
    }

    @Test fun rawReadStreamsExactlyOnceAndHandlesShortReadsAcrossTheCopierHeader() {
        val payload = ByteArray(2 * 1024 * 1024).also(Random(42)::nextBytes)
        val full = ByteArray(512).also(Random(7)::nextBytes) + payload
        var read = 0L
        val result = GameRomChecksums.read("snes", full.size.toLong()) { offset, target, count ->
            assertEquals(read, offset)
            assertTrue(count <= 128 * 1024)
            val length = minOf(count, 107)
            full.copyInto(target, 0, offset.toInt(), offset.toInt() + length)
            read += length
            length
        }
        assertEquals(full.size.toLong(), read)
        assertEquals(crc(full), result.crc32)
        assertEquals(crc(payload), result.datCrc32)
    }

    @Test fun rawReadRejectsTruncatedContentInsteadOfCachingANegativeMatch() {
        assertThrows(IOException::class.java) {
            GameRomChecksums.read("snes", 32768) { _, _, _ -> -1 }
        }
    }

    @Test fun interruptedRawReadNeverReturnsAnIdentityEvenOnTheFinalBlock() {
        for (size in listOf(1, 107, 108, 33280, 131073)) {
            for (system in listOf("gb", "snes", "nds")) {
                for (cancelOn in listOf(1, (size + 106) / 107).distinct()) {
                    var calls = 0
                    try {
                        assertThrows(InterruptedException::class.java) {
                            GameRomChecksums.read(system, size.toLong()) { _, target, count ->
                                val read = minOf(count, 107)
                                target.fill(0x55.toByte(), 0, read)
                                if (++calls == cancelOn) Thread.currentThread().interrupt()
                                read
                            }
                        }
                        assertTrue(Thread.currentThread().isInterrupted)
                        assertEquals(cancelOn, calls)
                    } finally {
                        Thread.interrupted()
                    }
                }
            }
        }
    }

    @Test fun alreadyInterruptedChecksumDoesNotReadAndKeepsInterruptFlag() {
        try {
            Thread.currentThread().interrupt()
            assertThrows(InterruptedException::class.java) {
                GameRomChecksums.read("gb", 1) { _, _, _ ->
                    throw AssertionError("Interrupted scan must not read")
                }
            }
            assertTrue(Thread.currentThread().isInterrupted)
        } finally {
            Thread.interrupted()
        }
    }

    @Test fun unheaderedAndOtherSystemsKeepOnlyTheirActualChecksum() {
        val prefix = ByteArray(512)
        assertNull(GameRomChecksums.forRom("snes", 32768, prefix, "ABCDEF12").datCrc32)
        assertNull(GameRomChecksums.forRom("gba", 32768 + 512L, prefix, "ABCDEF12").datCrc32)
        assertNull(GameRomChecksums.forRom("snes", 32768 + 512L, prefix.copyOf(511), "ABCDEF12").datCrc32)
        assertNull(GameRomChecksums.forRom("snes", 32768 + 512L, prefix, "not a crc").crc32)
        assertNull(GameRomChecksums.forRom("snes", 512, prefix, "ABCDEF12").datCrc32)
    }

    @Test fun catalogSearchIgnoresPunctuationSpacingAndAccents() {
        assertEquals("supermarioworld", gameDatSearchKey("SUPER MARIOWORLD"))
        assertEquals("supermarioworldusa", gameDatSearchKey("Super Mario World (USA)"))
        assertEquals("pokemonblue", gameDatSearchKey("Pokémon_Blue"))
        assertEquals("", gameDatSearchKey(" %_[()] "))
    }

    @Test fun trimmedDsChecksumMatchesFullyPaddedCartridge() {
        val rom = ByteArray(100_000).also(Random(42)::nextBytes)
        "ABCD".toByteArray().copyInto(rom, 0x0c)
        rom[0x12] = 0
        rom[0x14] = 0
        java.nio.ByteBuffer.wrap(rom).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(0x80, rom.size)
        val padded = rom.copyOf(128 * 1024).apply { fill(0xff.toByte(), rom.size) }
        val result = GameRomChecksums.forRom("nds", rom.size.toLong(), rom.copyOf(512), crc(rom))
        assertEquals(crc(rom), result.crc32)
        assertEquals(crc(padded), result.datCrc32)
        assertTrue(GameRomChecksums.canHash("game.nds", 512L * 1024 * 1024))
        assertFalse(GameRomChecksums.canHash("game.nds", 512L * 1024 * 1024 + 1))
        assertTrue(GameRomChecksums.canHash("game.3ds", 4L * 1024 * 1024 * 1024))
        assertFalse(GameRomChecksums.canHash("game.3ds", 4L * 1024 * 1024 * 1024 + 1))
    }

    @Test fun remoteScansKeepSmallCartridgeVerificationButSkipLargeRawImages() {
        assertTrue(GameRomChecksums.canHashDuringScan("game.sfc", 4L * 1024 * 1024, true))
        assertTrue(GameRomChecksums.canHashDuringScan("game.nds", 16L * 1024 * 1024, true))
        assertFalse(GameRomChecksums.canHashDuringScan("game.nds", 16L * 1024 * 1024 + 1, true))
        assertFalse(GameRomChecksums.canHashDuringScan("game.3ds", 4L * 1024 * 1024 * 1024, true))
        assertTrue(GameRomChecksums.canHashDuringScan("game.3ds", 4L * 1024 * 1024 * 1024, false))
    }

    @Test fun engineCatalogChecksumsUseBoundedLocalStreamingWithoutLargeNasReads() {
        for (ext in listOf("wad", "iwad", "pwad", "pak", "pk3")) {
            assertTrue(GameRomChecksums.canHashDuringScan("game.$ext", 1024L * 1024 * 1024, false))
            assertFalse(GameRomChecksums.canHashDuringScan("game.$ext", 1024L * 1024 * 1024 + 1, false))
            assertTrue(GameRomChecksums.canHashDuringScan("game.$ext", 16L * 1024 * 1024, true))
            assertFalse(GameRomChecksums.canHashDuringScan("game.$ext", 16L * 1024 * 1024 + 1, true))
        }
        assertTrue(GameRomChecksums.canHash("pak0.pak", 760105822))
        val bytes = ByteArray(4096).also(Random(1)::nextBytes)
        for (system in listOf("doom", "quake", "quake2")) {
            val result = GameRomChecksums.read(system, bytes.size.toLong()) { offset, target, count ->
                val length = minOf(count, 97)
                bytes.copyInto(target, 0, offset.toInt(), offset.toInt() + length)
                length
            }
            assertEquals(crc(bytes), result.crc32)
            assertNull(result.datCrc32)
        }
    }

    @Test fun explicitChecksumScansStayBoundedAndExcludeArchivesAndDiscImages() {
        assertTrue(GameRomChecksums.canHash("game.smc", 2L * 1024 * 1024))
        assertFalse(GameRomChecksums.canHash("game.smc", 128L * 1024 * 1024 + 1))
        assertFalse(GameRomChecksums.canHash("game.smc", 0))
        for (extension in listOf("zip", "7z", "rar", "gz", "iso", "cue", "chd", "m3u", "pbp", "cdi"))
            assertFalse(GameRomChecksums.canHash("game.$extension", 1024))
    }

    @Test fun erasedPaddingPowersMatchStreamingCrcAcrossDsCapacities() {
        val random = Random(594)
        val erased = ByteArray(64 * 1024) { 0xff.toByte() }
        for (capacity in 0..12) {
            val nominal = 128L * 1024 shl capacity
            val sizes = if (capacity <= 3) listOf(512, 513, 8191, 8192, 8193) else listOf(8193)
            for (size in sizes) {
                val rom = ByteArray(size).also(random::nextBytes)
                "ABCD".toByteArray().copyInto(rom, 0x0c)
                rom[0x12] = 0
                rom[0x14] = capacity.toByte()
                java.nio.ByteBuffer.wrap(rom).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(0x80, size)
                val raw = crc(rom)
                val expected = CRC32().apply {
                    update(rom)
                    var remaining = nominal - size
                    while (remaining > 0) {
                        val count = minOf(remaining, erased.size.toLong()).toInt()
                        update(erased, 0, count)
                        remaining -= count
                    }
                }
                val result = GameRomChecksums.forRom("nds", size.toLong(), rom.copyOf(512), raw)
                assertEquals(raw, result.crc32)
                assertEquals(GameRomChecksums.hex(expected.value), result.datCrc32)
                assertNull(GameRomChecksums.forRom("nds", nominal, rom.copyOf(512), raw).datCrc32)
                assertNull(GameRomChecksums.forRom("nds", size.toLong(),
                    rom.copyOf(512).apply { this[0x12] = 2 }, raw).datCrc32)
            }
        }
    }

    @Test fun trimmedDsSharedPowersMatchStreamingReferenceAcrossCapacitiesAndThreads() {
        val executor = java.util.concurrent.Executors.newFixedThreadPool(4)
        try {
            val tasks = (0..12).flatMap { capacity ->
                val nominal = 128L * 1024 shl capacity
                // Cover single-bit and dense padding lengths, including the highest DS bit.
                listOf(1L, minOf(nominal - 512, 0x55555L), nominal - 512).distinct().map { padding ->
                    java.util.concurrent.Callable {
                        val size = nominal - padding
                        val header = ByteArray(512).also(Random(size)::nextBytes)
                        "ABCD".toByteArray().copyInto(header, 0x0c)
                        header[0x12] = 0
                        header[0x14] = capacity.toByte()
                        java.nio.ByteBuffer.wrap(header).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(0x80, size.toInt())
                        val crc = CRC32().apply { update(header) }
                        val zeros = ByteArray(128 * 1024)
                        var left = size - header.size
                        while (left > 0) {
                            val length = minOf(left, zeros.size.toLong()).toInt()
                            crc.update(zeros, 0, length)
                            left -= length
                        }
                        val raw = GameRomChecksums.hex(crc.value)
                        val erased = ByteArray(128 * 1024) { 0xff.toByte() }
                        left = padding
                        while (left > 0) {
                            val length = minOf(left, erased.size.toLong()).toInt()
                            crc.update(erased, 0, length)
                            left -= length
                        }
                        val result = GameRomChecksums.forRom("nds", size, header, raw)
                        assertEquals(raw, result.crc32)
                        assertEquals("capacity=$capacity padding=$padding", GameRomChecksums.hex(crc.value), result.datCrc32)
                    }
                }
            }
            executor.invokeAll(tasks).forEach { it.get() }
        } finally {
            executor.shutdownNow()
        }
    }

    @Test fun smallRomReadsUseRightSizedBuffersAndPreserveShortReadSemantics() {
        for (system in listOf("gb", "doom", "nds", "snes")) {
            for (size in listOf(1, 131, 132, 511, 512, 513, 32768, 33280, 131073)) {
                val rom = ByteArray(size).also(Random(size.toLong())::nextBytes)
                if (system == "nds" && size >= 512) {
                    "ABCD".toByteArray().copyInto(rom, 0x0c)
                    rom[0x12] = 0
                    rom[0x14] = 2
                    java.nio.ByteBuffer.wrap(rom).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(0x80, size)
                }
                val raw = crc(rom)
                val expected = GameRomChecksums.forRom(system, size.toLong(), rom.copyOf(minOf(size, 512)), raw)
                var consumed = 0L
                val result = GameRomChecksums.read(system, size.toLong()) { offset, target, count ->
                    assertEquals(minOf(size, 128 * 1024), target.size)
                    assertEquals(consumed, offset)
                    val read = minOf(count, 107)
                    rom.copyInto(target, 0, offset.toInt(), offset.toInt() + read)
                    consumed += read
                    read
                }
                assertEquals(size.toLong(), consumed)
                assertEquals(raw, result.crc32)
                assertEquals(expected.datCrc32, result.datCrc32)
            }
        }
    }

    @Test fun openMediaChecksumRejectsStaleSizesWithoutExtraPayloadProbe() {
        val raw = ByteArray(8193) { (it * 31).toByte() }
        for (stage in listOf("stable", "initial", "final", "unknown")) {
            val media = object : com.ambient.tv.data.files.SeekableMedia {
                var observations = 0
                var consumed = 0
                override val size: Long
                    get() {
                        observations++
                        return when {
                            stage == "unknown" -> -1L
                            stage == "initial" && observations == 1 -> raw.size + 1L
                            stage == "final" && observations == 2 -> raw.size - 1L
                            else -> raw.size.toLong()
                        }
                    }
                override fun read(position: Long, buffer: ByteArray, count: Int): Int {
                    assertEquals(consumed.toLong(), position)
                    assertTrue(position + count <= raw.size)
                    val n = minOf(count, 97)
                    raw.copyInto(buffer, 0, position.toInt(), position.toInt() + n)
                    consumed += n
                    return n
                }
                override fun close() = Unit
            }
            if (stage == "stable") {
                assertEquals(crc(raw), GameRomChecksums.read("gb", raw.size.toLong(), media).crc32)
            } else assertThrows(IOException::class.java) {
                GameRomChecksums.read("gb", raw.size.toLong(), media)
            }
            assertEquals(if (stage in listOf("initial", "unknown")) 0 else raw.size, media.consumed)
            assertEquals(if (stage in listOf("initial", "unknown")) 1 else 2, media.observations)
        }
    }

    @Test fun wrappedBackendInterruptRetainsChecksumScanExceptionContract() {
        for (stage in listOf("initial", "read", "final")) {
            val cause = java.nio.channels.ClosedByInterruptException()
            val failure = IOException(cause)
            val media = object : com.ambient.tv.data.files.SeekableMedia {
                var observations = 0
                override val size: Long
                    get() {
                        observations++
                        if ((stage == "initial" && observations == 1) ||
                            (stage == "final" && observations == 2)) throw failure
                        return 1L
                    }
                override fun read(position: Long, buffer: ByteArray, count: Int): Int =
                    if (stage == "read") throw failure else 1
                override fun close() = Unit
            }
            try {
                val error = assertThrows(InterruptedException::class.java) {
                    GameRomChecksums.read("gb", 1, media)
                }
                assertSame(cause, error.cause?.cause)
                assertTrue(Thread.interrupted())
            } finally { Thread.interrupted() }
        }
        val timeout = java.net.SocketTimeoutException("ordinary timeout")
        assertSame(timeout, assertThrows(java.net.SocketTimeoutException::class.java) {
            GameRomChecksums.read("gb", 1) { _, _, _ -> throw timeout }
        })
    }
}
