package com.ambient.tv.games

import com.ambient.tv.data.files.FileEntry
import com.ambient.tv.data.files.FileListing
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class GameEngineDestinationCollisionTest {
    private fun entry(path: String, directory: Boolean = false) =
        FileEntry("nas", path, path.substringAfterLast('/'), directory, if (directory) 0 else 1, 1)
    private fun page(vararg entries: FileEntry) = FileListing(entries.toList(), false)

    @Test fun caseAliasedDirectoriesAreRejectedEvenWithDifferentFiles() = runBlocking {
        val selected = entry("id1/pak0.pak")
        for (alias in listOf("SOUND", "Sound", "sound")) {
            val pages = mapOf(
                "id1" to page(selected, entry("id1/sound", true),
                    entry("id1/$alias", true).copy(path = "opaque-alias")),
                "id1/sound" to page(entry("id1/sound/one.wav")),
                "opaque-alias" to page(entry("opaque-alias/two.wav")),
            )
            val calls = mutableListOf<String>()
            val failure = runCatching {
                collectEngineContent(selected, "quake", 10) { path, _ ->
                    calls += path
                    pages.getValue(path)
                }
            }.exceptionOrNull()
            assertTrue(failure is IOException)
            assertTrue(failure!!.message!!.contains("Colliding engine content path"))
            assertFalse(calls.contains("opaque-alias"))
        }
    }

    @Test fun fileDirectoryCollisionFailsInEitherListingOrder() = runBlocking {
        val selected = entry("id1/pak0.pak")
        val file = entry("id1/sound/pak1.pak")
        val directory = entry("id1/sound/PAK1.PAK", true)
        for (children in listOf(page(file, directory), page(directory, file))) {
            val pages = mapOf(
                "id1" to page(selected, entry("id1/sound", true)),
                "id1/sound" to children,
                directory.path to page(entry("id1/sound/PAK1.PAK/one.wav")),
            )
            val failure = runCatching {
                collectEngineContent(selected, "quake", 10) { path, _ -> pages.getValue(path) }
            }.exceptionOrNull()
            assertTrue(failure is IOException)
            assertTrue(failure!!.message!!.contains("Colliding engine content path"))
        }
    }

    @Test fun identicalBasenamesInDifferentDirectoriesAreAllowed() = runBlocking {
        val selected = entry("id1/pak0.pak")
        val pages = mapOf(
            "id1" to page(selected, entry("id1/sound", true), entry("id1/music", true)),
            "id1/sound" to page(entry("id1/sound/one.wav")),
            "id1/music" to page(entry("id1/music/ONE.wav")),
        )
        val result = collectEngineContent(selected, "quake", 3) { path, _ -> pages.getValue(path) }
        assertEquals(setOf("id1/pak0.pak", "id1/sound/one.wav", "id1/music/ONE.wav"), result.assets.keys)
        assertEquals(3L, result.totalBytes)
    }
}
