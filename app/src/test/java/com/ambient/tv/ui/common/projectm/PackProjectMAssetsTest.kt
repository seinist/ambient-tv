package com.ambient.tv.ui.common.projectm

import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PackProjectMAssetsTest {
    @get:Rule val temp = TemporaryFolder()

    private fun pack(vararg entries: Pair<String, String>): File = temp.newFile().also { file ->
        ZipOutputStream(file.outputStream()).use { zip ->
            entries.forEach { (name, text) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
        }
    }

    @Test fun readsPresetsByTheirOriginalNames() {
        val odd = "presets/Aderrasi - Airhandler (Menagerie Mix), v2 & 'more' [x]!.milk"
        val source = PackProjectMAssets(pack("index.txt" to "a.milk\n", odd to "preset"))
        assertEquals("a.milk\n", source.open("index.txt").bufferedReader().readText())
        assertEquals("preset", source.open(odd).bufferedReader().readText())
        assertThrows(IOException::class.java) { source.open("presets/missing.milk") }
    }

    @Test fun copiesOnlyTheRequestedTreeIntoTheTarget() {
        val source = PackProjectMAssets(pack(
            "textures/noise.png" to "n", "textures/sub/clouds.jpg" to "c", "presets/x.milk" to "p"))
        val target = temp.newFolder("textures")
        source.copyTree("textures", target)
        assertEquals("n", File(target, "noise.png").readText())
        assertEquals("c", File(target, "sub/clouds.jpg").readText())
        assertFalse(File(target, "x.milk").exists())
        assertFalse(File(target.parentFile, "presets").exists())
    }

    @Test fun neverWritesOutsideTheTarget() {
        val outside = File(temp.root, "escaped.txt")
        for (name in listOf("textures/../escaped.txt", "textures//escaped.txt", "textures/./a", "textures/a\\..\\b")) {
            val target = temp.newFolder()
            assertThrows(name, IOException::class.java) { PackProjectMAssets(pack(name to "x")).copyTree("textures", target) }
        }
        assertFalse(outside.exists())
        assertTrue(PackProjectMAssets.safeRelativePath("sub/clouds.jpg"))
        listOf("", "/abs", "a/../b", "..", "a//b", "a\\b").forEach { assertFalse(it, PackProjectMAssets.safeRelativePath(it)) }
    }
}
