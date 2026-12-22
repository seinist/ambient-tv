package com.ambient.tv.games

import com.ambient.tv.data.files.FileEntry
import com.ambient.tv.data.files.FileListing
import com.ambient.tv.data.files.ManagedGameContentSource
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class QuakePakContentTest {
    private fun pak(file: File, entry: String = "maps/base1.bsp", version: Int = 38, badOffset: Boolean = false): File {
        file.parentFile.mkdirs()
        val data = ByteBuffer.allocate(12 + 8 + 64).order(ByteOrder.LITTLE_ENDIAN)
        data.put("PACK".toByteArray()).putInt(20).putInt(64)
        data.put("IBSP".toByteArray()).putInt(version)
        data.put(entry.toByteArray()).position(20 + 56)
        data.putInt(if (badOffset) -1 else 12).putInt(8)
        file.writeBytes(data.array())
        return file
    }

    @Test fun demoAndFullPaksCanUseMapsFromAnyNumberedPack() {
        val root = kotlin.io.path.createTempDirectory().toFile()
        try {
            val main = pak(File(root, "baseq2/pak0.pak"))
            requireQuake2Content(main)
            assertEquals("base1 \"base1\"\r\n", File(main.parentFile, "maps.lst").readText())
            pak(main, "pics/colormap.pcx")
            val extra = pak(File(root, "baseq2/pak1.pak"))
            requireQuake2Content(main)
            requireQuake2Content(extra)
            pak(extra, badOffset = true)
            assertTrue(runCatching { requireQuake2Content(main) }.exceptionOrNull() is IOException)
        } finally { root.deleteRecursively() }
    }

    @Test fun missingWrongEditionAndCorruptMapsFailBeforeNativeStart() {
        val root = kotlin.io.path.createTempDirectory().toFile()
        try {
            val main = pak(File(root, "baseq2/pak0.pak"), version = 29)
            assertTrue(runCatching { requireQuake2Content(main) }.exceptionOrNull()?.message.orEmpty().contains("no maps"))
            pak(main, "textures/wall.wal")
            assertTrue(runCatching { requireQuake2Content(main) }.exceptionOrNull() is IOException)
            main.writeBytes("PACK".toByteArray())
            assertTrue(runCatching { requireQuake2Content(main) }.exceptionOrNull() is IOException)
            main.delete()
            assertTrue(runCatching { requireQuake2Content(main) }.exceptionOrNull()?.message.orEmpty().contains("pak0.pak is missing"))
        } finally { root.deleteRecursively() }
    }

    @Test fun missionPacksNeedTheirOwnMapsAndBaseGame() {
        val root = kotlin.io.path.createTempDirectory().toFile()
        try {
            val expansion = pak(File(root, "rogue/pak0.pak"))
            assertTrue(runCatching { requireQuake2Content(expansion) }.exceptionOrNull()?.message.orEmpty().contains("baseq2"))
            pak(File(root, "baseq2/pak0.pak"))
            requireQuake2Content(expansion)
            pak(expansion, "pics/test.pcx")
            assertTrue(runCatching { requireQuake2Content(expansion) }.exceptionOrNull()?.message.orEmpty().contains("rogue"))
        } finally { root.deleteRecursively() }
    }

    @Test fun archivesNormalizeFlatAndUppercaseLayoutsWithoutCopyingContents() {
        for (prefix in listOf("", "Quake II/BASEQ2/")) {
            val root = kotlin.io.path.createTempDirectory().toFile()
            try {
                val main = pak(File(root, "${prefix}PAK0.PAK"))
                val audio = File(root, "${prefix}music/track02.ogg").apply { parentFile.mkdirs(); writeText("test") }
                val normalized = normalizeQuakeArchiveLayout(root, listOf(main, audio), main, "quake2")
                val expected = if (prefix.isEmpty()) "baseq2" else "Quake II/baseq2"
                assertEquals(listOf("$expected/pak0.pak", "$expected/music/track02.ogg"), normalized.map { it.relativeTo(root).invariantSeparatorsPath })
                assertFalse(main.exists())
                assertEquals("test", normalized[1].readText())
                requireQuake2Content(normalized[0])
                assertEquals(normalized, normalizeQuakeArchiveLayout(root, normalized, normalized[0], "quake2"))
            } finally { root.deleteRecursively() }
        }
    }

    @Test fun nasAndManagedPackagesStageCanonicalPakNames() = runBlocking {
        for (source in listOf("nas", ManagedGameContentSource.ID)) {
            val parent = if (source == "nas") "games" else "quake2/package"
            val directory = FileEntry(source, "$parent/BASEQ2", "BASEQ2", true)
            val main = FileEntry(source, "${directory.path}/PAK0.PAK", "PAK0.PAK", false, 1, 1)
            val mapList = FileEntry(source, "${directory.path}/MAPS.LST", "MAPS.LST", false, 1, 1)
            val result = collectEngineContent(main, "quake2", 100) { path, _ ->
                FileListing(if (path == parent) listOf(directory) else listOf(main, mapList), false)
            }
            assertEquals("baseq2/pak0.pak", result.selected)
            assertEquals(main, result.assets[result.selected])
            assertEquals(mapList, result.assets["baseq2/maps.lst"])
        }
    }
}
