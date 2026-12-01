package com.ambient.tv.games

import com.ambient.tv.data.files.SeekableMedia
import com.ambient.tv.games.library.GameRomChecksums
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Random
import java.util.zip.CRC32
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream
import org.apache.commons.compress.archivers.zip.ZipMethod

/** Pure JVM tests: no emulator, NAS, CoreManager or Android application initialization. */
class GameArchiveOptimizationsTest {
    private class Bytes(private val bytes: ByteArray) : SeekableMedia {
        override val size: Long get() = bytes.size.toLong()
        var bytesRead = 0L
        override fun read(position: Long, buffer: ByteArray, count: Int): Int {
            if (position < 0 || position >= bytes.size) return -1
            val n = minOf(count, bytes.size - position.toInt())
            bytes.copyInto(buffer, 0, position.toInt(), position.toInt() + n)
            bytesRead += n
            return n
        }
        override fun close() = Unit
    }

    private fun gba(name: String, size: Int = 1024): ByteArray =
        ByteArray(size).also {
            name.toByteArray(StandardCharsets.US_ASCII).copyInto(it, 0xa0)
        }

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray =
        ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { archive ->
                entries.forEach { (name, bytes) ->
                    archive.putNextEntry(ZipEntry(name))
                    archive.write(bytes)
                    archive.closeEntry()
                }
            }
        }.toByteArray()

    @Test fun rawConsoleArchiveProbeUsesSourceDirectoryAndExcludesFirmware() {
        val rom = ByteArray(4096).also(Random(37)::nextBytes)
        val pack = zip("colecovision.rom" to byteArrayOf(1), "eos.rom" to byteArrayOf(2),
            "writer.rom" to byteArrayOf(3), "game.bin" to rom)
        assertNull(GameArchives.probe("game.zip", Bytes(pack), originalPath = "/nas/unknown/game.zip"))
        val metadata = GameArchives.probe("game.zip", Bytes(pack), originalPath = "/nas/ColecoVision/game.zip")!!
        assertEquals("colecovision", metadata.system?.id)
        assertEquals("game.bin", metadata.innerName)
        assertEquals(CRC32().apply { update(rom) }.value.toString(16).uppercase().padStart(8, '0'), metadata.crc32)
        assertEquals("vectrex", GameArchives.probe("game.zip", Bytes(zip("Vectrex/game.bin" to rom)))?.system?.id)
        val compressed = ByteArrayOutputStream().also { out ->
            GZIPOutputStream(out).use { it.write(rom) }
        }.toByteArray()
        assertEquals("odyssey2", GameArchives.probe("game.bin.gz", Bytes(compressed),
            originalPath = "/nas/Videopac+/game.bin.gz")?.system?.id)
    }

    @Test fun directRawArchiveStageAndFinalSystemMatchProbeDirectoryPrecedence() {
        val rom = ByteArray(4096).also(Random(37)::nextBytes)
        val root = Files.createTempDirectory("ambient-raw-stage").toFile()
        try {
            val outer = "/nas/ColecoVision/game.zip"
            val flat = zip("colecovision.rom" to byteArrayOf(1), "game.bin" to rom)
            val staged = GameArchives.stageSingle("game.zip", Bytes(flat), File(root, "flat"),
                8192, originalPath = outer) { }!!
            assertArrayEquals(rom, staged.readBytes())
            assertEquals("colecovision", GameSystems.forPreparedFile(staged,
                GameArchives.preparedSourcePath(outer, File(root, "flat"), staged))?.id)
            assertNull(GameArchives.stageSingle("game.zip", Bytes(flat), File(root, "unknown"),
                8192, originalPath = "/nas/unknown/game.zip") { })
            val nested = zip("Vectrex/game.bin" to rom)
            val content = File(root, "nested")
            val inner = GameArchives.stageSingle("game.zip", Bytes(nested), content,
                8192, originalPath = outer) { }!!
            val combined = GameArchives.preparedSourcePath(outer, content, inner)
            assertEquals("vectrex", GameArchives.probe("game.zip", Bytes(nested), originalPath = outer)?.system?.id)
            assertEquals("vectrex", GameSystems.forPreparedFile(inner, combined)?.id)
            assertEquals("colecovision", GameSystems.forPreparedFile(inner, combined, "colecovision")?.id)
            assertEquals(outer, GameArchives.preparedSourcePath(outer, content, staged))
            val multi = zip("game.bin" to rom, "Vectrex/other.bin" to rom)
            assertNull(GameArchives.stageSingle("many.zip", Bytes(multi), File(root, "multi"),
                8192, originalPath = "/nas/ColecoVision/many.zip") { })
            val compressed = ByteArrayOutputStream().also { out ->
                GZIPOutputStream(out).use { it.write(rom) }
            }.toByteArray()
            val gzip = GameArchives.stageSingle("game.bin.gz", Bytes(compressed), File(root, "gz"),
                8192, originalPath = "/nas/Videopac+/game.bin.gz") { }!!
            assertArrayEquals(rom, gzip.readBytes())
        } finally { root.deleteRecursively() }
    }

    @Test fun contextualStagePreservesDiscAndEngineBundlesAndSupportsSevenZipCartridges() {
        val rom = ByteArray(4096).also(Random(37)::nextBytes)
        val root = Files.createTempDirectory("ambient-context-stage").toFile()
        try {
            val raw = zip("game.bin" to rom)
            val unused = File(root, "unused")
            assertNull(GameArchives.stageSingle("game.zip", Bytes(raw), unused, 8192,
                originalPath = "/nas/PSX/game.zip") { })
            assertNull(GameArchives.stageSingle("game.zip", Bytes(raw), unused, 8192,
                systemId = "snes", originalPath = "/nas/Vectrex/game.zip") { })
            for (companion in listOf("disc.iso", "disc.cue", "base.pak", "doom.wad")) {
                assertNull(GameArchives.stageSingle("game.zip",
                    Bytes(zip("game.bin" to rom, companion to byteArrayOf(1))), unused,
                    8192, originalPath = "/nas/Vectrex/game.zip") { })
            }
            assertTrue(unused.walkTopDown().none(File::isFile))
            val archive = File(root, "game.7z")
            SevenZOutputFile(archive).use { output ->
                output.putArchiveEntry(SevenZArchiveEntry().apply { name = "game.bin"; size = rom.size.toLong() })
                output.write(rom)
                output.closeArchiveEntry()
            }
            val path = "/nas/Vectrex/game.7z"
            val content = File(root, "content")
            val data = archive.readBytes()
            val staged = GameArchives.stageSingle("game.7z", Bytes(data), content, 8192,
                originalPath = path) { }!!
            assertArrayEquals(rom, staged.readBytes())
            assertEquals("vectrex", GameArchives.probe("game.7z", Bytes(data), originalPath = path)?.system?.id)
            assertEquals("vectrex", GameSystems.forPreparedFile(staged,
                GameArchives.preparedSourcePath(path, content, staged))?.id)
        } finally { root.deleteRecursively() }
    }

    @Test fun renamedShaderZipIsDetectedWithoutClassifyingOrdinaryRomsAsPacks() {
        val pack = zip("manifest.json" to "{}".toByteArray(),
            "manifest.sig" to byteArrayOf(1), "shaders/example.frag" to byteArrayOf(2))
        assertTrue(GameArchives.looksLikeShaderPack(Bytes(pack)))
        val metadata = GameArchives.probe("renamed.zip", Bytes(pack))!!
        assertTrue(metadata.shaderPack)
        assertNull(metadata.system)
        val ordinary = zip("game.gba" to gba("TEST ROM"), "manifest.json" to "{}".toByteArray())
        assertTrue(!GameArchives.looksLikeShaderPack(Bytes(ordinary)))
        assertEquals("gba", GameArchives.probe("game.zip", Bytes(ordinary))?.system?.id)
    }

    @Test fun zipCatalogMetadataGetsInternalTitleAndCrcWithoutReadingEntireRom() {
        val rom = ByteArray(2 * 1024 * 1024)
        Random(42).nextBytes(rom)
        "ADVANCE WARS".toByteArray(StandardCharsets.US_ASCII).copyInto(rom, 0xa0)
        val source = Bytes(zip("opaque-file.gba" to rom))
        val metadata = GameArchives.probe("hidden.zip", source)
        assertNotNull(metadata)
        assertEquals("gba", metadata!!.system?.id)
        assertEquals("ADVANCE WARS", metadata.internalTitle)
        val checksum = CRC32().apply { update(rom) }.value
            .toString(16).uppercase().padStart(8, '0')
        assertEquals(checksum, metadata.crc32)
        assertTrue("ZIP index scan must not download the 2MiB ROM",
            source.bytesRead < 1024L * 1024)
    }

    @Test fun headeredSnesArchivesMatchHeaderlessDatWithBoundedBrowsing() {
        val payload = ByteArray(2 * 1024 * 1024).also(Random(42)::nextBytes)
        val rom = ByteArray(512).also(Random(7)::nextBytes) + payload
        "SUPER MARIOWORLD     ".toByteArray().copyInto(rom, 512 + 0x7fc0)
        rom.copyInto(payload, 0, 512)
        fun crc(bytes: ByteArray) = CRC32().apply { update(bytes) }.value
            .toString(16).uppercase().padStart(8, '0')
        val zip = Bytes(zip("opaque.smc" to rom))
        val gzipBytes = ByteArrayOutputStream().also { output ->
            GZIPOutputStream(output).use { it.write(rom) }
        }.toByteArray()
        val zipMetadata = GameArchives.probe("opaque.zip", zip)!!
        assertEquals(crc(rom), zipMetadata.crc32)
        assertEquals(crc(payload), zipMetadata.datCrc32)
        assertTrue("ZIP DAT matching must only read its existing prefix/index", zip.bytesRead < 1024L * 1024)

        val gzip = Bytes(gzipBytes)
        val gzipMetadata = GameArchives.probe("opaque.smc.gz", gzip)!!
        assertNull("Browsing must not trust a GZIP member footer as a whole-ROM CRC", gzipMetadata.crc32)
        assertNull(gzipMetadata.datCrc32)
        assertTrue("GZIP browsing must not decompress the full ROM", gzip.bytesRead < 1024L * 1024)
        val explicitGzip = Bytes(gzipBytes)
        val verifiedGzip = GameArchives.probe("opaque.smc.gz", explicitGzip, checksumSystems = setOf("snes"))!!
        assertEquals(crc(rom), verifiedGzip.crc32)
        assertEquals(crc(payload), verifiedGzip.datCrc32)
        assertTrue(explicitGzip.bytesRead > gzip.bytesRead)
        val archive = Files.createTempFile("ambient-headered-snes", ".7z").toFile()
        try {
            SevenZOutputFile(archive).use { output ->
                output.putArchiveEntry(SevenZArchiveEntry().apply { name = "opaque.smc"; size = rom.size.toLong() })
                output.write(rom)
                output.closeArchiveEntry()
            }
            val source = Bytes(archive.readBytes())
            val fastMetadata = GameArchives.probe("opaque.7z", source)!!
            // This archive exposes only a folder CRC in commons-compress, not an entry CRC.
            // Ordinary browsing must not decompress the full ROM to obtain one.
            assertNull(fastMetadata.crc32)
            assertNull(fastMetadata.datCrc32)
            assertTrue(source.bytesRead < 1024L * 1024)
            val explicit = Bytes(archive.readBytes())
            val metadata = GameArchives.probe("opaque.7z", explicit, checksumSystems = setOf("snes"))!!
            assertEquals(crc(rom), metadata.crc32)
            assertEquals(crc(payload), metadata.datCrc32)
            assertTrue("Only an explicit DAT scan streams the missing CRC", explicit.bytesRead > source.bytesRead)
            assertTrue(explicit.bytesRead < 3L * 1024 * 1024)
        } finally { archive.delete() }
    }

    @Test fun smallSevenZipRomsUseAnAlreadyCompletePrefixForMissingChecksums() {
        val rom = ByteArray(32 * 1024 + 512).also(Random(23)::nextBytes)
        val archive = Files.createTempFile("ambient-small-headered-snes", ".7z").toFile()
        try {
            SevenZOutputFile(archive).use { output ->
                output.putArchiveEntry(SevenZArchiveEntry().apply { name = "small.smc"; size = rom.size.toLong() })
                output.write(rom)
                output.closeArchiveEntry()
            }
            val source = Bytes(archive.readBytes())
            val metadata = GameArchives.probe("small.7z", source)!!
            val raw = CRC32().apply { update(rom) }.value.toString(16).uppercase().padStart(8, '0')
            val payload = CRC32().apply { update(rom, 512, rom.size - 512) }.value.toString(16).uppercase().padStart(8, '0')
            assertEquals(raw, metadata.crc32)
            assertEquals(payload, metadata.datCrc32)
            assertTrue(source.bytesRead < 128L * 1024)
        } finally { archive.delete() }
    }

    @Test fun directZipStageWritesOnlyOneRomAndVerifiesItsBytes() {
        val rom = gba("GOLDEN SUN", 500_000)
        val bytes = zip("game.gba" to rom, "README.txt" to "safe".toByteArray())
        val folder = Files.createTempDirectory("ambient-game-stage").toFile()
        try {
            val source = Bytes(bytes)
            val result = GameArchives.stageSingle("game.zip", source, folder,
                1024L * 1024) { }
            assertNotNull(result)
            assertArrayEquals(rom, result!!.readBytes())
            assertTrue(result.name == "game.gba")
            assertTrue("Staging must not retain the compressed archive",
                folder.walkTopDown().none { it.name.endsWith(".zip") })
        } finally { folder.deleteRecursively() }
    }

    @Test fun multiRomZipDoesNotInventACoreChoiceOrStagePartialContent() {
        val folder = Files.createTempDirectory("ambient-games-multi").toFile()
        try {
            val source = Bytes(zip("one.gba" to gba("ONE ROM"),
                "two.gba" to gba("TWO ROM")))
            assertNull(GameArchives.stageSingle("many.zip", source, folder,
                1024L * 1024) { })
            assertTrue(folder.walkTopDown().none(File::isFile))
        } finally { folder.deleteRecursively() }
    }

    @Test fun singleStageCountsCandidatesBeforeFastPathEligibility() {
        val folder = Files.createTempDirectory("ambient-stage-ambiguous").toFile()
        try {
            val archive = zip("a.gba" to gba("TEST ROM"), "PSX/b.chd" to ByteArray(512))
            assertNull(GameArchives.stageSingle("mixed.zip", Bytes(archive), folder, 8192) { })
            assertTrue(folder.walkTopDown().none(File::isFile))
            val mixed = zip("a.gba" to gba("TEST ROM"), "z.nes" to ByteArray(512))
            val assigned = GameArchives.stageSingle("mixed.zip", Bytes(mixed), folder,
                8192, systemId = "gba") { }
            assertEquals("a.gba", assigned?.name)
        } finally { folder.deleteRecursively() }
    }

    @Test fun singleStageCacheIdentityIncludesAssignmentAndPolicy() {
        val stamp = "123:456"
        val automatic = GameArchives.singleStageCacheStamp(stamp, null)
        assertEquals(automatic, GameArchives.singleStageCacheStamp(stamp, "auto"))
        assertTrue(automatic != stamp)
        assertTrue(automatic != GameArchives.singleStageCacheStamp(stamp, "gba"))
        assertTrue(GameArchives.singleStageCacheStamp(stamp, "gba") != GameArchives.singleStageCacheStamp(stamp, "nes"))
        assertTrue(automatic != GameArchives.singleStageCacheStamp("123:457", null))
    }

    @Test fun directoryOnlyRecordsCountTowardsEveryZipProbeBudget() {
        val archive = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                zip.putNextEntry(ZipEntry("game.gba"))
                zip.write(gba("TEST ROM"))
                zip.closeEntry()
                repeat(GameArchives.MAX_PROBE_ENTRIES) { i ->
                    zip.putNextEntry(ZipEntry("d$i/"))
                    zip.closeEntry()
                }
            }
        }.toByteArray()
        val root = Files.createTempDirectory("ambient-probe-entries").toFile()
        try {
            assertNull(GameArchives.names("game.zip", Bytes(archive)))
            assertNull(GameArchives.probe("game.zip", Bytes(archive)))
            assertNull(GameArchives.stageSingle("game.zip", Bytes(archive), root, 8192) { })
            assertTrue(root.walkTopDown().none(File::isFile))
            assertEquals(GameArchives.MAX_PROBE_ENTRIES,
                GameArchives.boundedProbeEntries((0 until GameArchives.MAX_PROBE_ENTRIES).asSequence())?.size)
        } finally { root.deleteRecursively() }
    }

    @Test fun archiveMediaReadersReuseBuffersAndHonorShortReadAndEofContracts() {
        class PartialMedia : SeekableMedia {
            override val size = 10L
            val buffers = mutableListOf<ByteArray>()
            var broken = false
            var closed = false
            override fun read(position: Long, buffer: ByteArray, count: Int): Int {
                buffers += buffer
                if (broken) return 0
                val n = minOf(3, count, (size - position).toInt())
                repeat(n) { buffer[it] = (position + it).toByte() }
                return n
            }
            override fun close() { closed = true }
        }
        val media = PartialMedia()
        val channel = GameArchives.MediaChannel(media)
        val output = ByteBuffer.allocateDirect(10)
        assertEquals(3, channel.read(output))
        assertEquals(3, channel.read(output))
        assertEquals(3, channel.read(output))
        assertEquals(1, channel.read(output))
        assertEquals(0, channel.read(output))
        assertEquals(-1, channel.read(ByteBuffer.allocate(1)))
        assertTrue(media.buffers.all { it === media.buffers.first() })
        output.flip()
        assertArrayEquals(ByteArray(10) { it.toByte() }, ByteArray(10).also { output.get(it) })
        assertThrows(IllegalArgumentException::class.java) { channel.position(-1) }
        channel.position(2)
        media.broken = true
        assertThrows(GameArchiveException::class.java) { channel.read(ByteBuffer.allocate(3)) }
        assertEquals(2L, channel.position())
        channel.close()
        assertThrows(java.nio.channels.ClosedChannelException::class.java) { channel.read(output) }
        assertTrue(!media.closed)

        val source = PartialMedia()
        GameArchives.BoundedMediaInput(source, 5).use { input ->
            val bytes = ByteArray(8) { 99 }
            assertEquals(3, input.read(bytes, 2, 6))
            assertEquals(2, input.read(bytes, 5, 3))
            assertArrayEquals(byteArrayOf(99, 99, 0, 1, 2, 3, 4, 99), bytes)
            assertThrows(GameArchiveException::class.java) { input.read() }
            assertTrue(source.buffers.all { it === source.buffers.first() })
        }
        assertTrue(!source.closed)
    }

    @Test fun dreamcastGdiTakesPriorityOverItsRawTracks() {
        val entries = arrayOf("a-track.bin" to ByteArray(512),
            "disc/z-game.gdi" to "1\n1 0 4 2352 track.bin 0\n".toByteArray(),
            "disc/track.bin" to ByteArray(512))
        val data = zip(*entries)
        for (system in listOf(null, "dreamcast")) {
            assertEquals("disc/z-game.gdi", GameArchives.choose(entries.map { it.first }, system,
                "/nas/Dreamcast/game.zip") { it })
            assertEquals("disc/z-game.gdi", GameArchives.probe("game.zip", Bytes(data), system,
                originalPath = "/nas/Dreamcast/game.zip")?.innerName)
        }
        assertEquals("game.m3u", GameArchives.choose(listOf("game.m3u", "game.gdi", "a.bin"), "dreamcast") { it })
    }

    @Test fun sevenZipStageSkipsOnlyRecordsWithoutStreams() {
        val root = Files.createTempDirectory("ambient-seven-directory-stage").toFile()
        try {
            val rom = gba("TEST ROM", 4096)
            fun archive(name: String, precedingData: Boolean): ByteArray {
                val file = File(root, name)
                SevenZOutputFile(file).use { output ->
                    output.putArchiveEntry(SevenZArchiveEntry().apply { this.name = "docs/"; isDirectory = true })
                    output.closeArchiveEntry()
                    output.putArchiveEntry(SevenZArchiveEntry().apply { this.name = "readme.txt" })
                    if (precedingData) output.write(byteArrayOf(1))
                    output.closeArchiveEntry()
                    output.putArchiveEntry(SevenZArchiveEntry().apply { this.name = "game.gba"; size = rom.size.toLong() })
                    output.write(rom)
                    output.closeArchiveEntry()
                }
                return file.readBytes()
            }
            val staged = GameArchives.stageSingle("no-stream.7z", Bytes(archive("no-stream.7z", false)),
                File(root, "fast"), 8192) { }!!
            assertArrayEquals(rom, staged.readBytes())
            assertNull(GameArchives.stageSingle("has-stream.7z", Bytes(archive("has-stream.7z", true)),
                File(root, "slow"), 8192) { })
        } finally { root.deleteRecursively() }
    }

    @Test fun archiveSelectionCountsBothPathSeparators() {
        assertEquals("z.gba", GameArchives.choose(listOf("A\\nested\\game.gba", "z.gba")) { it })
        assertEquals("A/game.gba", GameArchives.choose(listOf("Z\\game.gba", "A/game.gba")) { it })
    }

    @Test fun ambiguousArchivePathsCannotProduceMetadataOrFastStages() {
        val root = Files.createTempDirectory("ambient-archive-index").toFile()
        try {
            for ((i, other) in listOf("game/notes.txt", "Game/ROM.GBA", "Game", "Game/rom.gba/child.txt",
                "Game\\rom.gba", "../outside.txt").withIndex()) {
                val data = zip("Game/rom.gba" to gba("TEST ROM"), other to byteArrayOf(1))
                assertNull(GameArchives.probe("game.zip", Bytes(data)))
                val output = File(root, "out-$i")
                assertThrows(GameArchiveException::class.java) {
                    GameArchives.stageSingle("game.zip", Bytes(data), output, 8192) { }
                }
                assertTrue(output.walkTopDown().none(File::isFile))
            }
        } finally { root.deleteRecursively() }
    }

    @Test fun archiveOutputRejectsImplicitDirectoryCaseCollisionsAndExistingLinks() {
        val root = Files.createTempDirectory("ambient-archive-output").toFile()
        try {
            val archive = File(root, "mixed.zip").apply {
                writeBytes(zip("Game/track.bin" to byteArrayOf(1), "game/game.gba" to gba("TEST ROM")))
            }
            assertThrows(GameArchiveException::class.java) {
                GameArchives.extract(archive, File(root, "mixed"), 8192)
            }
            val outside = File(root, "outside").apply { mkdir() }
            val sentinel = File(outside, "game.gba").apply { writeText("keep") }
            val content = File(root, "content").apply { mkdir() }
            Files.createSymbolicLink(File(content, "dir").toPath(), outside.toPath())
            val bytes = zip("dir/game.gba" to gba("TEST ROM"))
            archive.writeBytes(bytes)
            assertThrows(GameArchiveException::class.java) { GameArchives.extract(archive, content, 8192) }
            assertThrows(GameArchiveException::class.java) {
                GameArchives.stageSingle("game.zip", Bytes(bytes), content, 8192) { }
            }
            assertEquals("keep", sentinel.readText())
            File(content, "dir").delete()
        } finally { root.deleteRecursively() }
    }

    @Test fun fullSevenZipExtractionRetainsEmptyRegularFiles() {
        val root = Files.createTempDirectory("ambient-seven-empty").toFile()
        try {
            val archive = File(root, "game.7z")
            SevenZOutputFile(archive).use { output ->
                output.putArchiveEntry(SevenZArchiveEntry().apply { name = "game.gba" })
                output.write(byteArrayOf(1, 2, 3))
                output.closeArchiveEntry()
                output.putArchiveEntry(SevenZArchiveEntry().apply { name = "assets/empty.cfg" })
                output.closeArchiveEntry()
            }
            val content = File(root, "content")
            val files = GameArchives.extract(archive, content, 3)
            assertEquals(setOf("game.gba", "assets/empty.cfg"),
                files.map { it.relativeTo(content).invariantSeparatorsPath }.toSet())
            assertArrayEquals(byteArrayOf(1, 2, 3), File(content, "game.gba").readBytes())
            assertTrue(File(content, "assets/empty.cfg").isFile)
            assertEquals(0L, File(content, "assets/empty.cfg").length())
        } finally { root.deleteRecursively() }
    }

    @Test fun fullExtractionPreflightsLatePathAndSizeConflictsBeforeWriting() {
        val root = Files.createTempDirectory("archive-preflight").toFile()
        try {
            val archive = File(root, "game.zip")
            for ((i, other) in listOf("DIR/other.bin", "../escape.bin", "dir/game.gba/child").withIndex()) {
                archive.writeBytes(zip("dir/game.gba" to gba("TEST ROM"), other to byteArrayOf(1)))
                val output = File(root, "out-$i")
                assertThrows(GameArchiveException::class.java) { GameArchives.extract(archive, output, 8192) }
                assertTrue(output.walkTopDown().none(File::isFile))
            }
            archive.writeBytes(zip("first.gba" to ByteArray(4096), "second.gba" to ByteArray(4096)))
            val output = File(root, "budget")
            assertThrows(GameArchiveException::class.java) { GameArchives.extract(archive, output, 8191) }
            assertTrue(output.walkTopDown().none(File::isFile))
            val seven = File(root, "game.7z")
            SevenZOutputFile(seven).use { out ->
                for (name in listOf("first.gba", "second.gba")) {
                    out.putArchiveEntry(SevenZArchiveEntry().apply { this.name = name })
                    out.write(ByteArray(4096))
                    out.closeArchiveEntry()
                }
            }
            val sevenOutput = File(root, "seven-budget")
            assertThrows(GameArchiveException::class.java) { GameArchives.extract(seven, sevenOutput, 8191) }
            assertTrue(sevenOutput.walkTopDown().none(File::isFile))
        } finally { root.deleteRecursively() }
    }

    @Test fun gzipLaunchRejectsTrailingGarbageAndInvalidatesOnlyGzipStages() {
        val root = Files.createTempDirectory("gzip-launch-integrity").toFile()
        try {
            val packed = ByteArrayOutputStream().also { out ->
                GZIPOutputStream(out).use { it.write(gba("TEST ROM")) }
            }.toByteArray()
            val bad = packed + byteArrayOf(1, 2, 3)
            val stage = File(root, "stage")
            assertThrows(java.io.IOException::class.java) {
                GameArchives.stageSingle("game.gba.gz", Bytes(bad), stage, 8192) { }
            }
            assertTrue(stage.walkTopDown().none(File::isFile))
            val archive = File(root, "game.gba.gz").apply { writeBytes(bad) }
            assertThrows(java.io.IOException::class.java) {
                GameArchives.extract(archive, File(root, "full"), 8192)
            }
            assertEquals(GameArchives.fullExtractionCacheStamp(123),
                GameArchives.fullExtractionCacheStamp(123, "game.zip"))
            assertTrue(GameArchives.fullExtractionCacheStamp(123) !=
                GameArchives.fullExtractionCacheStamp(123, "game.GZ"))
            assertTrue(GameArchives.singleStageCacheStamp("1:2", null, "game.gz").startsWith("single-gz-v4:"))
        } finally { root.deleteRecursively() }
    }

    @Test fun fullExtractionAcceptsMixedCaseGzipSuffix() {
        val root = Files.createTempDirectory("ambient-gzip-case").toFile()
        try {
            val rom = gba("TEST ROM")
            for (suffix in listOf("gz", "GZ", "Gz", "gZ")) {
                val archive = File(root, "game.gba.$suffix")
                GZIPOutputStream(archive.outputStream()).use { it.write(rom) }
                val result = GameArchives.extract(archive, File(root, "out-$suffix"), 8192).single()
                assertEquals("game.gba", result.name)
                assertArrayEquals(rom, result.readBytes())
            }
        } finally { root.deleteRecursively() }
    }

    @Test fun fullExtractionCacheVersionRejectsLegacyUncheckedContent() {
        assertTrue(GameArchives.fullExtractionCacheStamp(123) != "123")
        assertTrue(GameArchives.fullExtractionCacheStamp(123) != GameArchives.fullExtractionCacheStamp(124))
        assertEquals(GameArchives.fullExtractionCacheStamp(123), GameArchives.fullExtractionCacheStamp(123))
    }

    @Test fun fullExtractionRejectsCorruptZipChecksum() {
        val root = Files.createTempDirectory("ambient-extract-crc").toFile()
        try {
            val archive = File(root, "bad.zip")
            val payload = byteArrayOf(1, 2, 3, 4)
            ZipArchiveOutputStream(archive).use { output ->
                val entry = ZipArchiveEntry("game.gba").apply {
                    method = ZipMethod.STORED.code
                    size = payload.size.toLong()
                    compressedSize = size
                    crc = CRC32().apply { update(payload) }.value xor 1L
                }
                output.addRawArchiveEntry(entry, ByteArrayInputStream(payload))
            }
            assertThrows(GameArchiveException::class.java) {
                GameArchives.extract(archive, File(root, "out"), 8192)
            }
        } finally { root.deleteRecursively() }
    }

    @Test fun fullExtractionBoundsDirectoryOnlyEntriesBeforeWriting() {
        val root = Files.createTempDirectory("ambient-extract-entries").toFile()
        try {
            val archive = File(root, "many.zip")
            ZipOutputStream(archive.outputStream()).use { output ->
                output.putNextEntry(ZipEntry("game.gba"))
                output.write(byteArrayOf(1))
                output.closeEntry()
                repeat(GameArchives.MAX_EXTRACT_ENTRIES) { i ->
                    output.putNextEntry(ZipEntry("dir$i/"))
                    output.closeEntry()
                }
            }
            val out = File(root, "out")
            assertThrows(GameArchiveException::class.java) { GameArchives.extract(archive, out, 8192) }
            assertTrue(out.walkTopDown().none(File::isFile))
        } finally { root.deleteRecursively() }
    }

    @Test fun zstandardZipEntriesCanBeListedButAreNotOpened() {
        val rom = "rom".toByteArray()
        // A Zstandard frame containing the three bytes above.
        val frame = Base64.getDecoder().decode("KLUv/QRYGQAAcm9tgdGXcA==")
        val folder = Files.createTempDirectory("ambient-game-zstd").toFile()
        try {
            for (method in listOf(ZipMethod.ZSTD, ZipMethod.ZSTD_DEPRECATED)) {
                val archive = File(folder, "${method.name}.zip")
                ZipArchiveOutputStream(archive).use { output ->
                    val entry = ZipArchiveEntry("game.gba").apply {
                        this.method = method.code
                        size = rom.size.toLong()
                        compressedSize = frame.size.toLong()
                        crc = CRC32().apply { update(rom) }.value
                    }
                    output.addRawArchiveEntry(entry, ByteArrayInputStream(frame))
                }
                val media = Bytes(archive.readBytes())
                val output = File(folder, "${method.name}-output")
                assertEquals(listOf("game.gba"), GameArchives.names(archive.name, media))
                assertNull(GameArchives.probe(archive.name, media))
                assertNull(GameArchives.stageSingle(archive.name, media, output, 1024) { })
                assertThrows(GameArchiveException::class.java) { GameArchives.extract(archive, output) }
                assertTrue(output.walkTopDown().none(File::isFile))
            }
        } finally { folder.deleteRecursively() }
    }

    @Test fun sevenZipFirstEntryHeaderAndSingleRomStaging() {
        val rom = gba("KIRBYMIRROR", 140_000)
        val archiveFile = Files.createTempFile("ambient-rom", ".7z").toFile()
        val folder = Files.createTempDirectory("ambient-game-seven").toFile()
        try {
            SevenZOutputFile(archiveFile).use { output ->
                val entry = SevenZArchiveEntry().apply {
                    name = "hidden.gba"
                    size = rom.size.toLong()
                }
                output.putArchiveEntry(entry)
                output.write(rom)
                output.closeArchiveEntry()
            }
            val media = Bytes(archiveFile.readBytes())
            val meta = GameArchives.probe("collection.7z", media)
            assertEquals("gba", meta?.system?.id)
            assertEquals("KIRBYMIRROR", meta?.internalTitle)
            val staged = GameArchives.stageSingle("collection.7z",
                Bytes(archiveFile.readBytes()), folder, 1024L * 1024) { }
            assertNotNull(staged)
            assertArrayEquals(rom, staged!!.readBytes())
        } finally {
            archiveFile.delete()
            folder.deleteRecursively()
        }
    }

    @Test fun concatenatedGzipMembersSurviveShortNetworkReadsAndMemberBoundaries() {
        val first = ByteArray(4096).also(Random(23)::nextBytes)
        val second = ByteArray(8192).also(Random(24)::nextBytes)
        fun member(bytes: ByteArray): ByteArray = ByteArrayOutputStream().also { out ->
            GZIPOutputStream(out).use { it.write(bytes) }
        }.toByteArray()
        val a = member(first)
        val packed = a + member(second)
        class ShortMedia(private val chunk: Int) : SeekableMedia {
            override val size = packed.size.toLong()
            override fun read(position: Long, buffer: ByteArray, count: Int): Int {
                if (position >= size) return -1
                val boundary = if (position < a.size) a.size.toLong() else size
                val n = minOf(count, chunk, (boundary - position).toInt())
                packed.copyInto(buffer, 0, position.toInt(), position.toInt() + n)
                return n
            }
            override fun close() = Unit
        }
        val root = Files.createTempDirectory("ambient-gzip-members").toFile()
        try {
            for (chunk in listOf(1, 7, 512, 4096, 131072)) {
                val source = ShortMedia(chunk)
                val input = GameArchives.BoundedMediaInput(source, source.size)
                assertTrue(input.available() > 0)
                val decoded = java.util.zip.GZIPInputStream(input).use { it.readBytes() }
                assertArrayEquals(first + second, decoded)
                val staged = GameArchives.stageSingle("game.gba.gz", ShortMedia(chunk), File(root, "out-$chunk"),
                    (first.size + second.size).toLong()) { }!!
                assertArrayEquals(first + second, staged.readBytes())
            }
            val source = ShortMedia(131072)
            val capped = GameArchives.BoundedMediaInput(source, a.size.toLong())
            val buffer = ByteArray(8192)
            assertEquals(a.size, capped.read(buffer))
            assertTrue(capped.available() > 0)
            assertThrows(GameArchiveException::class.java) { capped.read() }
            val stamp = "123:456"
            assertEquals(GameArchives.singleStageCacheStamp(stamp, null),
                GameArchives.singleStageCacheStamp(stamp, null, "game.zip"))
            assertTrue(GameArchives.singleStageCacheStamp(stamp, null) !=
                GameArchives.singleStageCacheStamp(stamp, null, "game.GZ"))
        } finally { root.deleteRecursively() }
    }

    @Test fun gzipDatChecksumCoversEveryMemberAndNeverTrustsTrailingGarbage() {
        fun member(bytes: ByteArray): ByteArray = ByteArrayOutputStream().also { out ->
            GZIPOutputStream(out).use { it.write(bytes) }
        }.toByteArray()
        val first = gba("METROIDFUS", 4096)
        val second = ByteArray(8192).also(Random(37)::nextBytes)
        val packed = member(first) + member(second)
        val combined = GameRomChecksums.hex(CRC32().apply { update(first); update(second) }.value)
        val metadata = GameArchives.probe("game.gba.gz", Bytes(packed))
        assertEquals("METROIDFUS", metadata?.internalTitle)
        assertEquals(combined, metadata?.crc32)
        assertTrue(combined != GameRomChecksums.hex(CRC32().apply { update(second) }.value))
        assertNull(GameArchives.probe("game.gba.gz", Bytes(packed + byteArrayOf(1, 2, 3)))?.crc32)
        assertNull(GameArchives.probe("game.gba.gz", Bytes(packed.copyOf(packed.size - 1)))?.crc32)
        val large = ByteArray(512 * 1024).also(Random(39)::nextBytes)
        val source = Bytes(member(large))
        val bounded = GameArchives.probe("game.gba.gz", source)
        assertNull(bounded?.crc32)
        assertTrue(source.bytesRead < large.size)
        val explicit = GameArchives.probe("game.gba.gz", Bytes(member(large)), checksumSystems = setOf("gba"))
        assertEquals(GameRomChecksums.hex(CRC32().apply { update(large) }.value), explicit?.crc32)
    }

    @Test fun gzipProbeHandlesShortFooterReadsAndRejectsRenamedNonGzipCrc() {
        val rom = gba("METROIDFUS", 2048)
        val packed = ByteArrayOutputStream().also { out ->
            GZIPOutputStream(out).use { it.write(rom) }
        }.toByteArray()
        val source = object : SeekableMedia {
            override val size = packed.size.toLong()
            override fun read(position: Long, buffer: ByteArray, count: Int): Int {
                if (position >= size) return -1
                val n = minOf(count, 3, (size - position).toInt())
                packed.copyInto(buffer, 0, position.toInt(), position.toInt() + n)
                return n
            }
            override fun close() = Unit
        }
        val metadata = GameArchives.probe("game.gba.gz", source)
        assertEquals("METROIDFUS", metadata?.internalTitle)
        assertEquals(CRC32().apply { update(rom) }.value.toString(16).uppercase().padStart(8, '0'),
            metadata?.crc32)
        assertArrayEquals(packed.takeLast(8).toByteArray(),
            GameArchives.readExactField(source, packed.size.toLong() - 8, 8))
        assertNull(GameArchives.readExactField(source, packed.size.toLong() - 7, 8))
        assertNull(GameArchives.probe("game.gba.gz", Bytes(ByteArray(32)))?.crc32)
    }

    @Test fun gzipProbeDoesNotSwallowInterruptedRead() {
        val source = object : SeekableMedia {
            override val size = 100L
            override fun read(position: Long, buffer: ByteArray, count: Int): Int {
                throw java.io.InterruptedIOException("cancelled")
            }
            override fun close() = Unit
        }
        assertThrows(java.io.InterruptedIOException::class.java) {
            GameArchives.probe("game.gba.gz", source)
        }
        assertThrows(java.io.InterruptedIOException::class.java) {
            GameArchives.system("game.gba.gz", source)
        }
    }

    @Test fun gzipTitleAndDirectStreamRequireNoArchiveCopy() {
        val rom = gba("METROIDFUS", 90_000)
        val output = ByteArrayOutputStream()
        GZIPOutputStream(output).use { it.write(rom) }
        val metadata = GameArchives.probe("game.gba.gz", Bytes(output.toByteArray()))
        assertEquals("gba", metadata?.system?.id)
        assertEquals("METROIDFUS", metadata?.internalTitle)
        val crc = CRC32().apply { update(rom) }.value
            .toString(16).uppercase().padStart(8, '0')
        assertEquals("Small GZIP stream should have a verified whole-ROM CRC", crc, metadata?.crc32)
        val folder = Files.createTempDirectory("ambient-game-gz").toFile()
        try {
            val staged = GameArchives.stageSingle("game.gba.gz",
                Bytes(output.toByteArray()), folder, 1024L * 1024) { }
            assertNotNull(staged)
            assertArrayEquals(rom, staged!!.readBytes())
        } finally { folder.deleteRecursively() }
    }

    @Test fun archiveTraversalAndDecompressionBudgetAreRejected() {
        val folder = Files.createTempDirectory("ambient-game-unsafe").toFile()
        try {
            val escaped = Bytes(zip("../escape.gba" to gba("ESCAPE")))
            assertThrows(GameArchiveException::class.java) {
                GameArchives.stageSingle("unsafe.zip", escaped, folder, 1024L * 1024) { }
            }
            val tooBig = Bytes(zip("game.gba" to gba("GAME ROM", 150_000)))
            assertThrows(GameArchiveException::class.java) {
                GameArchives.stageSingle("game.zip", tooBig, folder, 16L * 1024) { }
            }
            assertTrue(folder.walkTopDown().none(File::isFile))
        } finally { folder.deleteRecursively() }
    }

    @Test fun rarMetadataUsesOnlySafeOuterFileNameHint() {
        assertEquals("nes", GameArchives.probe("collection.nes.rar", Bytes(byteArrayOf()))?.system?.id)
        assertNull(GameArchives.probe("opaque.rar", Bytes(byteArrayOf()))?.system)
    }

    @Test fun assignedFoldersFilterByTheSelectedInnerRomNotTheArchiveSuffix() {
        val metadata = GameArchives.probe("Games.zip", Bytes(zip("Mario.gba" to gba("MARIO"))))!!
        assertNull(GameSystems.forAssignedFile(metadata.innerName!!, "snes", metadata.system))
        assertEquals("gba", GameSystems.forAssignedFile(metadata.innerName, "gba", metadata.system)?.id)
        assertNull(GameArchives.probe("Notes.zip", Bytes(zip("notes.txt" to byteArrayOf(1)))))
        assertNull(GameArchives.probe("Bios.zip", Bytes(zip("firmware/bios_E.sms" to byteArrayOf(1)))))
    }

    @Test fun packedDiscHeaderRemainsAuthoritativeAndDescriptorsKeepAssignedSystem() {
        val wii = ByteBuffer.allocate(512).order(ByteOrder.BIG_ENDIAN).putInt(0x18, 0x5D1C9EA3).array()
        val metadata = GameArchives.probe("Disc.zip", Bytes(zip("Disc.iso" to wii)))!!
        assertEquals("wii", metadata.system?.id)
        assertTrue(metadata.systemFromHeader)
        assertNull(GameSystems.forAssignedFile(metadata.innerName!!, "snes", metadata.system))
        assertNull(GameSystems.forAssignedFile(metadata.innerName, "gamecube", metadata.system, metadata.systemFromHeader))
        assertEquals("wii", GameSystems.forAssignedFile(metadata.innerName, "wii", metadata.system, metadata.systemFromHeader)?.id)

        val cue = GameArchives.probe("Saturn.zip", Bytes(zip("Disc.cue" to "FILE track.bin BINARY".toByteArray())))!!
        assertEquals("saturn", GameSystems.forAssignedFile(cue.innerName!!, "saturn", cue.system)?.id)
        assertNull(GameSystems.forAssignedFile(cue.innerName, "snes", cue.system))
    }

    @Test fun explicitRawBinArchiveIsRecognizedButCueTracksAreNeverStagedAlone() {
        val raw = zip("Sonic.bin" to ByteArray(512))
        assertNull(GameArchives.probe("Sonic.zip", Bytes(raw)))
        assertEquals("megadrive", GameArchives.probe("Sonic.zip", Bytes(raw), "megadrive")?.system?.id)
        assertNull(GameArchives.probe("Sonic.zip", Bytes(raw), "snes"))
        val folder = Files.createTempDirectory("ambient-disc-tracks").toFile()
        try {
            val tracks = zip("disc.cue" to "FILE track.bin BINARY".toByteArray(), "track.bin" to ByteArray(512))
            assertNull(GameArchives.stageSingle("Disc.zip", Bytes(tracks), folder,
                1024L * 1024, systemId = "psx") { })
            val staged = GameArchives.stageSingle("Sonic.zip", Bytes(raw), folder,
                1024L * 1024, systemId = "megadrive") { }
            assertEquals("Sonic.bin", staged?.name)
        } finally { folder.deleteRecursively() }
    }

    @Test fun mixedConsoleArchiveSelectsOnlyTheAssignedSystemsContent() {
        val archive = zip("a-first.gba" to gba("ADVANCE"), "z-second.nes" to ByteArray(512))
        assertEquals("a-first.gba", GameArchives.probe("Mixed.zip", Bytes(archive))?.innerName)
        assertEquals("z-second.nes", GameArchives.probe("Mixed.zip", Bytes(archive), "nes")?.innerName)
        assertNull(GameArchives.probe("Mixed.zip", Bytes(archive), "snes"))
    }
}
