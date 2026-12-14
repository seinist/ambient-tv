package com.ambient.tv.games

import com.ambient.tv.data.files.FileEntry
import com.ambient.tv.data.files.FileListing
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class GameEngineTraversalTest {
    private fun file(path: String, size: Long = 1, source: String = "nas") =
        FileEntry(source, path, path.substringAfterLast('/'), false, size, 1)
    private fun dir(path: String, source: String = "nas") =
        FileEntry(source, path, path.substringAfterLast('/'), true)
    private class Tree(val pages: Map<String, FileListing>) {
        val calls = mutableListOf<String>()
        suspend fun list(path: String, limit: Int): FileListing {
            assertEquals(4096, limit)
            calls += path
            return pages[path] ?: error("Unexpected directory: $path")
        }
    }
    private fun page(vararg entries: FileEntry) = FileListing(entries.toList(), false)

    @Test fun genericFlatRootIsRejectedBeforeListingAnything() {
        runBlocking {
            val tree = Tree(mapOf("ROMs" to FileListing(List(5000) { file("ROMs/$it.nds") }, true)))
            for (system in listOf("quake", "quake2")) {
                val result = runCatching { collectEngineContent(file("ROMs/pak0.pak"), system, 100, tree::list) }
                assertTrue(result.exceptionOrNull() is IOException)
            }
            assertTrue(tree.calls.isEmpty())
        }
    }

    @Test fun expansionCollectsOnlyItsDataAndSiblingId1WithNestedAssets() {
        runBlocking {
            val selected = file("games/hipnotic/pak0.pak", 5)
            val tree = Tree(mapOf(
                "games/hipnotic" to page(selected, dir("games/hipnotic/sound"), dir("games/hipnotic/ROMs"), file("games/hipnotic/game.dll")),
                "games/hipnotic/sound" to page(dir("games/hipnotic/sound/weapons")),
                "games/hipnotic/sound/weapons" to page(file("games/hipnotic/sound/weapons/shot.wav", 3)),
                "games" to page(dir("games/id1"), dir("games/hipnotic"), dir("games/unrelated")),
                "games/id1" to page(file("games/id1/pak0.pak", 7), file("games/id1/foreign.nds")),
            ))
            val result = collectEngineContent(selected, "quake", 15, tree::list)
            assertEquals("hipnotic/pak0.pak", result.selected)
            assertEquals(15L, result.totalBytes)
            assertEquals(setOf("hipnotic/pak0.pak", "hipnotic/sound/weapons/shot.wav", "id1/pak0.pak"), result.assets.keys)
            assertEquals(listOf("games/hipnotic", "games/hipnotic/sound", "games/hipnotic/sound/weapons", "games", "games/id1"), tree.calls)
            assertTrue(runCatching { collectEngineContent(selected, "quake", 14, tree::list) }.exceptionOrNull() is IOException)
        }
    }

    @Test fun ambiguousOrChangedListingsAreRejected() {
        runBlocking {
            val selected = file("id1/pak0.pak", 3)
            val failures = listOf(
                mapOf("id1" to page(selected.copy(size = 4))),
                mapOf("id1" to page(selected.copy(modified = 2))),
                mapOf("id1" to page(selected.copy(name = "renamed.pak"))),
                mapOf("id1" to page(selected, selected.copy(name = "PAK0.PAK"))),
                mapOf("id1" to page(selected, selected.copy(name = "pak1.pak"))),
                mapOf("id1" to page(selected, file("id1/pak1.pak", -1))),
                mapOf("id1" to page(selected, file("id1/pak1.pak", 1, "other"))),
                mapOf("id1" to page(selected, dir("id1/sound").copy(path = "id1"))),
                mapOf("id1" to FileListing(listOf(selected), true)),
                mapOf("id1" to FileListing(List(4097) { file("id1/$it.pak") }, false)),
            )
            for (pages in failures) {
                val result = runCatching { collectEngineContent(selected, "quake", 100, Tree(pages)::list) }
                assertTrue(result.exceptionOrNull() is IOException)
            }
        }
    }

    @Test fun cancelledListingsTakePriorityOverMalformedOrMissingResults() {
        runBlocking {
            for (missionPack in listOf(false, true)) {
                for (oversized in listOf(false, true)) {
                    val selected = file(if (missionPack) "games/hipnotic/pak0.pak" else "games/id1/pak0.pak")
                    val job = kotlinx.coroutines.Job()
                    var calls = 0
                    try {
                        var observed: Throwable? = null
                        val _ = runCatching {
                            kotlinx.coroutines.withContext(job) {
                                observed = runCatching {
                                    collectEngineContent(selected, "quake", 100) { _, _ ->
                                        calls++
                                        if (missionPack && calls == 1) page(selected)
                                        else {
                                            job.cancel()
                                            FileListing(emptyList(), oversized)
                                        }
                                    }
                                }.exceptionOrNull()
                            }
                        }
                        // Inspect the failure inside withContext: its own cancellation
                        // must not mask an IOException thrown by the traversal.
                        assertTrue(observed is CancellationException)
                        assertEquals(if (missionPack) 2 else 1, calls)
                    } finally { job.cancel() }
                }
            }
        }
    }

    @Test fun depthAndCancellationRemainBounded() {
        runBlocking {
            val selected = file("id1/pak0.pak")
            val pages = linkedMapOf<String, FileListing>()
            var parent = "id1"
            repeat(9) { depth ->
                val child = "$parent/${if (depth == 0) "sound" else "nested"}"
                pages[parent] = if (depth == 0) page(selected, dir(child)) else page(dir(child))
                parent = child
            }
            val tree = Tree(pages)
            assertTrue(runCatching { collectEngineContent(selected, "quake", 100, tree::list) }.exceptionOrNull() is IOException)
            assertEquals(9, tree.calls.size)
            val cancelled = runCatching {
                collectEngineContent(selected, "quake", 100) { _, _ -> throw CancellationException("cancelled") }
            }
            assertTrue(cancelled.exceptionOrNull() is CancellationException)
        }
    }
}
