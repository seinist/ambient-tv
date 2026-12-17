package com.ambient.tv.data.mymedia.kodi

import com.ambient.tv.data.files.SeekableMedia
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Kodi paths, cache names, ZIP backups, savestates and the game core table (reference parts A–C). */
class KodiImportParsingTest {
    @Test fun crcIsKodisMpeg2Variant() {
        assertEquals("0376e6e7", KodiCrc.hex(KodiCrc.compute("123456789".toByteArray())))
    }

    @Test fun cacheKeysUnwrapImageUrlsExceptVideoFrames() {
        assertEquals("smb://nas/a/poster.jpg", KodiCrc.cacheKey("smb://nas/a/poster.jpg"))
        assertEquals("smb://nas/poster.jpg", KodiCrc.cacheKey("image://smb%3a%2f%2fnas%2fposter.jpg/"))
        assertEquals("image://video@smb%3a%2f%2fnas%2fm.mkv/", KodiCrc.cacheKey("image://video@smb%3a%2f%2fnas%2fm.mkv/"))
    }

    @Test fun parsesSmbUrlsWithCredentialsAndOptions() {
        val url = KodiPaths.parse("smb://WORKGROUP;user:p%40ss@NAS:445/Movies/A/b.mkv|ua=x")
        assertNotNull(url)
        url!!
        assertEquals(listOf("smb", "NAS", 445, "Movies/A/b.mkv", "user", "p@ss", "WORKGROUP", "Movies"),
            listOf(url.scheme, url.host, url.port, url.path, url.user, url.password, url.domain, url.share))
        assertEquals("smb://nas/Movies", url.passwordKey)
    }

    @Test fun splitsStacksAndMultipaths() {
        assertEquals(listOf("smb://nas/m/a cd1.avi", "smb://nas/m/a, b cd2.avi"),
            KodiPaths.stackParts("stack://smb://nas/m/a cd1.avi , smb://nas/m/a,, b cd2.avi"))
        assertEquals(listOf("smb://nas/a/", "nfs://h/x/"), KodiPaths.multipathMembers("multipath://smb%3a%2f%2fnas%2fa%2f/nfs%3a%2f%2fh%2fx%2f/"))
    }

    @Test fun substitutesAndBuildsPaths() {
        assertEquals("smb://new/share/x.mkv", KodiPaths.substitute("smb://old/share/x.mkv", listOf("smb://old/share/" to "smb://new/share/")))
        assertEquals("smb://nas/m/a.mkv", KodiPaths.construct("smb://nas/m/", "a.mkv"))
        assertEquals("1234-ABCD" to "Movies/x", KodiPaths.androidVolume("/storage/1234-ABCD/Movies/x"))
        assertEquals("primary" to "Movies", KodiPaths.androidVolume("/sdcard/Movies"))
        assertEquals("userdata/Database/", KodiPaths.specialRelative("special://home/userdata/Database/"))
    }

    @Test fun readsZipBackupsRandomAccess() {
        val big = ByteArray(300_000) { (it % 97).toByte() }
        val bytes = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                zip.putNextEntry(ZipEntry("202612160830/database/hello.txt")); zip.write("hello zip world\n".toByteArray()); zip.closeEntry()
                zip.putNextEntry(ZipEntry("202612160830/thumbnails/big.bin")); zip.write(big); zip.closeEntry()
            }
        }.toByteArray()
        val zip = SeekableZip.open(ByteMedia(bytes))
        assertEquals(2, zip.entries.size)
        assertEquals("hello zip world\n", zip.open(zip.entries.first { it.name.endsWith("hello.txt") }).readBytes().toString(Charsets.UTF_8))
        assertTrue(zip.open(zip.entries.first { it.name.endsWith("big.bin") }).readBytes().contentEquals(big))
    }

    @Test fun rejectsIncompleteOrCorruptZipData() {
        val bytes = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                zip.putNextEntry(ZipEntry("data")); zip.write("payload".toByteArray()); zip.closeEntry()
            }
        }.toByteArray()
        SeekableZip.open(ByteMedia(bytes)).use { zip ->
            val entry = zip.entries.single()
            for (bad in listOf(entry.copy(size = 6), entry.copy(size = 8), entry.copy(crc = 1))) {
                val failure = runCatching { zip.open(bad).use { it.readBytes() } }.exceptionOrNull()
                assertTrue(failure is java.io.IOException)
            }
        }
        assertTrue(!KodiPaths.safeRelative("profiles/../other"))
        assertTrue(KodiPaths.safeRelative("profiles/Family/"))
    }

    @Test fun readsSavestatesAndSkipsEverythingElse() {
        val memory = ByteArray(1000) { (it % 251).toByte() }
        val bytes = savestate(memory, "Mario.sfc", "game.libretro.snes9x", type = 2)
        val state = KodiSavestateReader.read(bytes)
        assertNotNull(state)
        state!!
        assertEquals(6, state.version)
        assertEquals("Mario.sfc", state.gameFileName)
        assertEquals("game.libretro.snes9x", state.emulatorAddonId)
        assertTrue(state.memory.contentEquals(memory))
        assertNull("compressed", KodiSavestateReader.read(savestate(memory, "a", "b", 1, compression = 1)))
        assertNull("truncated", KodiSavestateReader.read(bytes.copyOf(60)))
        assertNull("SRAM is no savestate", KodiSavestateReader.read(ByteArray(100)))
        assertEquals(1704164645000L, KodiSavestateReader.createdAt("20240102_030405.sav", state))
    }

    @Test fun mapsGameAddonsToAmbientCores() {
        val available = setOf("snes9x", "genesis_plus_gx", "mupen64plus_next_gles3", "mednafen_psx_hw", "mednafen_wswan")
        assertEquals("genesis_plus_gx", KodiGameClientMap.ambientCore("game.libretro.genplus", available))
        assertEquals("mupen64plus_next_gles3", KodiGameClientMap.ambientCore("game.libretro.mupen64plus-nx", available))
        assertEquals("mednafen_psx_hw", KodiGameClientMap.ambientCore("game.libretro.beetle-psx", available))
        assertEquals("mednafen_wswan", KodiGameClientMap.ambientCore("game.libretro.beetle-cygne", available))
        assertNull(KodiGameClientMap.ambientCore("game.libretro.dosbox-pure", available))
        assertNull(KodiGameClientMap.ambientCore("plugin.video.x", available))
    }

    @Test fun computesKodi22GameFolders() {
        // Kodi's own unit test: "/games/gb/Frogger (USA).gb" → "Frogger (USA).gb_b28ca3f0".
        assertEquals("Frogger (USA).gb_b28ca3f0", KodiGameClientMap.folderName("/games/gb/Frogger (USA).gb"))
        assertTrue(KodiGameClientMap.folderName("smb://nas/share/games/gb/Frogger (USA).gb").endsWith("_b28ca3f0"))
    }

    private class ByteMedia(private val bytes: ByteArray) : SeekableMedia {
        override val size: Long get() = bytes.size.toLong()
        override fun read(position: Long, buffer: ByteArray, count: Int): Int {
            if (position >= bytes.size) return -1
            val n = minOf(count, bytes.size - position.toInt())
            System.arraycopy(bytes, position.toInt(), buffer, 0, n)
            return n
        }
        override fun close() = Unit
    }

    /** A minimal savestate.fbs buffer (fields 0, 1, 5, 8, 10 and 25). */
    private fun savestate(memory: ByteArray, name: String, addon: String, type: Int, compression: Int = 0): ByteArray {
        val buffer = ByteBuffer.allocate(4096).order(ByteOrder.LITTLE_ENDIAN)
        val vtable = 8
        val vtableLength = 4 + 2 * 26
        var table = vtable + vtableLength
        while (table % 4 != 0) table++
        buffer.putInt(0, table)
        "SAV_".forEachIndexed { i, c -> buffer.put(4 + i, c.code.toByte()) }
        buffer.putShort(vtable, vtableLength.toShort()); buffer.putShort(vtable + 2, 24)
        fun slot(id: Int, offset: Int) = buffer.putShort(vtable + 4 + 2 * id, offset.toShort())
        buffer.putInt(table, table - vtable)
        buffer.put(table + 4, 6); slot(0, 4)
        buffer.put(table + 5, type.toByte()); slot(1, 5)
        buffer.put(table + 6, compression.toByte()); slot(25, 6)
        var data = table + 24
        fun vector(id: Int, at: Int, value: ByteArray) {
            while (data % 4 != 0) data++
            buffer.putInt(at, data - at); slot(id, at - table)
            buffer.putInt(data, value.size)
            value.forEachIndexed { i, b -> buffer.put(data + 4 + i, b) }
            data += 4 + value.size + 1
        }
        vector(5, table + 8, name.toByteArray()); vector(8, table + 12, addon.toByteArray()); vector(10, table + 16, memory)
        return buffer.array().copyOf(data + 4)
    }
}
