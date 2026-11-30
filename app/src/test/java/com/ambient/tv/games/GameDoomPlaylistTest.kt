package com.ambient.tv.games

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files

class GameDoomPlaylistTest {
    @Test fun rejectsLinesThatNativeParserWouldInterpretDifferently() {
        val root = Files.createTempDirectory("ambient-doom-lines").toFile()
        try {
            val file = File(root, "game.m3u")
            for (bad in listOf("#" + "x".repeat(1024) + "\nbase.wad",
                "base.wad\u0000\nmod.wad", "\uFEFFbase.wad", "base.wad\rmod.wad",
                "base.wad\n#" + "ä".repeat(512))) {
                file.writeText(bad)
                assertThrows(IOException::class.java) { doomPlaylistReferences(file) }
            }
            file.writeBytes(byteArrayOf(0xc3.toByte(), 0x28))
            assertThrows(IOException::class.java) { doomPlaylistReferences(file) }
            file.writeText("#" + "x".repeat(1023) + "\r\n base.wad\t\r\nmod.wad")
            assertEquals(listOf("base.wad", "mod.wad"), doomPlaylistReferences(file))
        } finally { root.deleteRecursively() }
    }

    @Test fun validatesLumpsAcrossBlockBoundariesIncludingAfterPlaypal() {
        val root = Files.createTempDirectory("ambient-doom-blocks").toFile()
        try {
            val file = File(root, "base.wad")
            val playlist = File(root, "game.m3u").apply { writeText("base.wad\nbase.wad") }
            for (count in listOf(1, 4095, 4096, 4097, 8193)) {
                val data = ByteBuffer.allocate(12 + count * 16).order(ByteOrder.LITTLE_ENDIAN)
                data.put("PWAD".toByteArray()).putInt(count).putInt(12)
                for (i in 0 until count) {
                    data.putInt(0).putInt(0).put((if (i == count - 1) "PLAYPAL" else "MAP01").toByteArray().copyOf(8))
                }
                file.writeBytes(data.array())
                requireDoomPlaylist(playlist)
                data.putInt(12 + (count - 1) * 16 + 4, -1)
                file.writeBytes(data.array())
                assertThrows(IOException::class.java) { requireDoomPlaylist(playlist) }
            }
        } finally { root.deleteRecursively() }
    }

    @Test fun validatesPinnedPrBoomPlaylistContract() {
        val root = Files.createTempDirectory("ambient-doom-playlist").toFile()
        try {
            fun wad(name: String, type: String, lump: String) {
                File(root, name).writeBytes(ByteBuffer.allocate(28).order(ByteOrder.LITTLE_ENDIAN)
                    .put(type.toByteArray()).putInt(1).putInt(12).putInt(0).putInt(0)
                    .put(lump.toByteArray().copyOf(8)).array())
            }
            wad("base.wad", "IWAD", "MAP01")
            wad("mod.wad", "PWAD", "MAP01")
            wad("free.wad", "PWAD", "PLAYPAL")
            java.util.zip.ZipOutputStream(File(root, "mod.pk3").outputStream()).use {
                it.putNextEntry(java.util.zip.ZipEntry("mod.txt"))
                it.write(1)
                it.closeEntry()
            }
            File(root, "patch.deh").writeText("patch")
            val playlist = File(root, "game.m3u")
            for (base in listOf("base.wad", "free.wad")) for (n in 1..32) {
                playlist.writeText((listOf(base) + List(n - 1) { "mod.wad" }).joinToString("\n"))
                requireDoomPlaylist(playlist)
                assertEquals(n, doomPlaylistReferences(playlist).size)
            }
            playlist.writeText("# comment\r\n base.wad \r\nmod.pk3\npatch.deh\n")
            requireDoomPlaylist(playlist)
            assertEquals(listOf("base.wad", "mod.pk3", "patch.deh"), doomPlaylistReferences(playlist))
            for (bad in listOf("../mod.wad", "/mod.wad", "C:/mod.wad", "x\\mod.wad", "x.m3u",
                "mod.ipk3", "game.exe", ".hidden.wad", "x//mod.wad", "missing.wad")) {
                playlist.writeText("base.wad\n$bad")
                assertThrows(IOException::class.java) { requireDoomPlaylist(playlist) }
            }
            for (bad in listOf("mod.wad", "mod.pk3\npatch.deh", "# empty",
                List(33) { "base.wad" }.joinToString("\n"))) {
                playlist.writeText(bad)
                assertThrows(IOException::class.java) { requireDoomPlaylist(playlist) }
            }
            File(root, "bad.wad").writeBytes("IWAD".toByteArray())
            playlist.writeText("base.wad\nbad.wad")
            assertThrows(IOException::class.java) { requireDoomPlaylist(playlist) }
            File(root, "bad.wad").writeBytes(ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN)
                .put("PWAD".toByteArray()).putInt(Int.MAX_VALUE).putInt(12).array())
            assertThrows(IOException::class.java) { requireDoomPlaylist(playlist) }
            File(root, "bad.pk3").writeText("not a zip")
            playlist.writeText("base.wad\nbad.pk3")
            assertThrows(IOException::class.java) { requireDoomPlaylist(playlist) }
            File(root, "bad.pk3").writeBytes(byteArrayOf(0x50, 0x4b, 3, 4))
            assertThrows(IOException::class.java) { requireDoomPlaylist(playlist) }
            val badWad = ByteBuffer.allocate(28).order(ByteOrder.LITTLE_ENDIAN)
                .put("IWAD".toByteArray()).putInt(1).putInt(12).putInt(100).putInt(1)
                .put("MAP01".toByteArray().copyOf(8)).array()
            File(root, "bad.wad").writeBytes(badWad)
            playlist.writeText("base.wad\nbad.wad")
            assertThrows(IOException::class.java) { requireDoomPlaylist(playlist) }
            ByteBuffer.wrap(badWad).order(ByteOrder.LITTLE_ENDIAN).putInt(12, 12).putInt(16, -1)
            File(root, "bad.wad").writeBytes(badWad)
            assertThrows(IOException::class.java) { requireDoomPlaylist(playlist) }
        } finally { root.deleteRecursively() }
    }
}
