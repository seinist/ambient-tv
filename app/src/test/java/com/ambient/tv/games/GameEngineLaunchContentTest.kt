package com.ambient.tv.games

import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Test

class GameEngineLaunchContentTest {
    private fun pak(file: File, magic: Int = 29, entry: String = "maps/start.bsp"): File {
        file.parentFile.mkdirs()
        file.writeBytes(ByteBuffer.allocate(80).order(ByteOrder.LITTLE_ENDIAN)
            .put("PACK".toByteArray()).putInt(16).putInt(64).putInt(magic)
            .put(entry.toByteArray().copyOf(56)).putInt(12).putInt(4).array())
        return file
    }
    private fun pk3(file: File, name: String = "default.cfg"): File {
        file.parentFile.mkdirs()
        ZipOutputStream(file.outputStream()).use {
            it.putNextEntry(ZipEntry(name))
            it.write(1)
            it.closeEntry()
        }
        return file
    }
    @Test fun doomSingleWadsAndAddonsUseDirectoryValidationWithoutDemandingLocalIwad() {
        val root = kotlin.io.path.createTempDirectory().toFile()
        try {
            val wad = File(root, "doom.wad")
            for (type in listOf("IWAD", "PWAD")) {
                wad.writeBytes(ByteBuffer.allocate(28).order(ByteOrder.LITTLE_ENDIAN)
                    .put(type.toByteArray()).putInt(1).putInt(12).putInt(0).putInt(0)
                    .put("MAP01".toByteArray().copyOf(8)).array())
                requireEngineLaunchContent("doom", wad)
            }
            wad.writeBytes("IWAD".toByteArray())
            assertThrows(IOException::class.java) { requireEngineLaunchContent("doom", wad) }
            val mod = pk3(File(root, "mod.pk3"), "mod.txt")
            requireEngineLaunchContent("doom", mod)
            mod.writeText("broken")
            assertThrows(IOException::class.java) { requireEngineLaunchContent("doom", mod) }
        } finally { root.deleteRecursively() }
    }

    @Test fun tyrquakeRejectsMalformedPaksWrongEditionAndNumberingGaps() {
        val root = kotlin.io.path.createTempDirectory().toFile()
        try {
            val base = pak(File(root, "id1/pak0.pak"))
            requireEngineLaunchContent("quake", base)
            val expansion = pak(File(root, "rogue/pak0.pak"), entry = "progs.dat")
            requireEngineLaunchContent("quake", expansion)
            val missed = pak(File(root, "id1/pak2.pak"))
            assertThrows(IOException::class.java) { requireEngineLaunchContent("quake", missed) }
            pak(base, 38)
            assertThrows(IOException::class.java) { requireEngineLaunchContent("quake", expansion) }
            base.writeText("broken")
            assertThrows(IOException::class.java) { requireEngineLaunchContent("quake", base) }
        } finally { root.deleteRecursively() }
    }

    @Test fun quake3NormalizesArchivesAndChecksDefaultConfigAcrossPaks() {
        val root = kotlin.io.path.createTempDirectory().toFile()
        try {
            val base = pk3(File(root, "BASEQ3/PAK0.PK3"), "maps/test.bsp")
            val patch = pk3(File(root, "BASEQ3/PAK1.PK3"))
            val files = normalizeQuakeArchiveLayout(root, listOf(base, patch), base, "quake3")
            assertEquals(listOf("baseq3/pak0.pk3", "baseq3/pak1.pk3"), files.map { it.relativeTo(root).invariantSeparatorsPath })
            requireEngineLaunchContent("quake3", files.first())
            val mission = pk3(File(root, "missionpack/pak0.pk3"), "maps/test.bsp")
            requireEngineLaunchContent("quake3", mission)
            pk3(files.last(), "maps/test2.bsp")
            assertThrows(IOException::class.java) { requireEngineLaunchContent("quake3", mission) }
            files.last().writeText("broken")
            assertThrows(IOException::class.java) { requireEngineLaunchContent("quake3", files.first()) }
        } finally { root.deleteRecursively() }
    }
    @Test fun boom3NormalizesPk4AndRequiresBaseForExpansion() {
        val root = kotlin.io.path.createTempDirectory().toFile()
        try {
            val main = pk3(File(root, "BASE/PAK000.PK4"), "maps/test.map")
            val patch = pk3(File(root, "BASE/PAK001.PK4"))
            val files = normalizeQuakeArchiveLayout(root, listOf(main, patch), main, "doom3")
            assertEquals(listOf("base/pak000.pk4", "base/pak001.pk4"),
                files.map { it.relativeTo(root).invariantSeparatorsPath })
            requireEngineLaunchContent("doom3", files.first())
            val expansion = pk3(File(root, "d3xp/pak000.pk4"), "maps/test2.map")
            requireEngineLaunchContent("doom3", expansion)
            files.last().delete()
            assertThrows(IOException::class.java) { requireEngineLaunchContent("doom3", expansion) }
            files.first().delete()
            val demo = pk3(File(root, "base/demo00.pk4"), "maps/demo.map")
            pk3(File(root, "base/demo01.pk4"))
            requireEngineLaunchContent("doom3", demo)
            assertThrows(IOException::class.java) { requireEngineLaunchContent("doom3", expansion) }
            val noMaps = pk3(demo, "default.cfg")
            File(root, "base/maps").mkdir()
            assertThrows(IOException::class.java) { requireEngineLaunchContent("doom3", noMaps) }
            File(root, "base/maps/loose.map").writeText("fixture")
            requireEngineLaunchContent("doom3", noMaps)
            demo.writeText("broken")
            assertThrows(IOException::class.java) { requireEngineLaunchContent("doom3", demo) }
        } finally { root.deleteRecursively() }
    }
}
