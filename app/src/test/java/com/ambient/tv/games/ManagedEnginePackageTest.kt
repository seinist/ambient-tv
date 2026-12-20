package com.ambient.tv.games

import com.ambient.tv.data.files.FileEntry
import com.ambient.tv.data.files.FileListing
import com.ambient.tv.data.files.ManagedGameContentSource
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException

class ManagedEnginePackageTest {
    private val source = ManagedGameContentSource.ID
    private fun entry(path: String, directory: Boolean, size: Long = 0L) =
        FileEntry(source, path, path.substringAfterLast('/'), directory, size, 1L)

    @Test fun everyBundledEnginePackageStagesAllDeclaredMembersAtTheirOriginalPaths() = runBlocking {
        val catalogue = listOf(File("src/main/assets/libretro-content.json"),
            File("app/src/main/assets/libretro-content.json")).first { it.isFile }
        val packages = GameContentPolicy.decode(catalogue.readBytes()).packages.filter {
            it.kind == "playable" && GameSystems.byId(it.system)?.directoryContent == true
        }
        assertTrue(packages.size >= 7)
        for (p in packages) {
            val root = "${p.system}/${p.id}"
            val pages = linkedMapOf<String, MutableMap<String, FileEntry>>()
            for (file in p.files) {
                val parts = file.path.split('/')
                var parent = root
                for ((i, part) in parts.withIndex()) {
                    val path = "$parent/$part"
                    val directory = i < parts.lastIndex
                    pages.getOrPut(parent) { linkedMapOf() }[path] = entry(path, directory, if (directory) 0 else file.bytes)
                    parent = path
                }
            }
            // Install metadata must not become core content.
            pages.getValue(root)["$root/.ambient-launch"] = entry("$root/.ambient-launch", false, 32)
            val launch = requireNotNull(p.launch)
            val selected = entry("$root/$launch", false, p.files.single { it.path == launch }.bytes)
            val plan = collectEngineContent(selected, p.system, GameRomPreparer.CACHE_LIMIT_BYTES) { path, _ ->
                assertTrue(path == root || path.startsWith("$root/"))
                FileListing(pages.getValue(path).values.toList(), false)
            }
            assertEquals(p.id, launch, plan.selected)
            assertEquals(p.id, p.files.map { it.path }.toSet(), plan.assets.keys)
            assertEquals(p.id, p.files.sumOf { it.bytes }, plan.totalBytes)
        }
    }

    @Test fun managedPackageCannotFollowForeignSiblingOrFakeListing() = runBlocking {
        val root = "quake/expansion"
        val selected = entry("$root/hipnotic/pak0.pak", false, 1)
        val directory = entry("$root/hipnotic", true)
        val missingBase = runCatching {
            collectEngineContent(selected, "quake", 10) { path, _ ->
                assertTrue(path == root || path.startsWith("$root/"))
                FileListing(if (path == root) listOf(directory) else listOf(selected), false)
            }
        }
        assertTrue(missingBase.exceptionOrNull() is IOException)
        val foreign = entry("quake/other/id1", true)
        val unsafe = runCatching {
            collectEngineContent(selected, "quake", 10) { _, _ -> FileListing(listOf(foreign, directory), false) }
        }
        assertTrue(unsafe.exceptionOrNull() is IOException)
    }
}
