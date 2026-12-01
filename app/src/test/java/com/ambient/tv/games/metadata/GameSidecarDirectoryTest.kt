package com.ambient.tv.games.metadata

import org.junit.Assert.*
import org.junit.Test

class GameSidecarDirectoryTest {
    private data class Entry(val name: String, val id: Int)

    @Test fun ambiguousNamesStayAbsentRegardlessOfOrderOrMultiplicity() {
        val entries = listOf(Entry("cover.png", 1), Entry("cover.png", 2),
            Entry("cover.png", 3), Entry("other.png", 4), Entry("Cover.png", 5))
        repeat(100) { seed ->
            val result = uniqueGameSidecarEntries(entries.shuffled(kotlin.random.Random(seed))) { it.name }
            assertEquals(mapOf("other.png" to entries[3], "Cover.png" to entries[4]), result)
        }
    }

    @Test fun caseInsensitiveDiscoveryCanUseACanonicalKeyWithoutPickingAnArbitraryDocument() {
        val entries = listOf(Entry("GAMELIST.XML", 1), Entry("gamelist.xml", 2), Entry("Gamelist.xml", 3),
            Entry("images", 4))
        val result = uniqueGameSidecarEntries(entries) {
            if (it.name.equals("gamelist.xml", true)) "gamelist.xml" else it.name
        }
        assertEquals(mapOf("images" to entries.last()), result)
        assertTrue(uniqueGameSidecarEntries(emptyList<Entry>()) { it.name }.isEmpty())
    }

    @Test fun validatesActualNetworkChildrenAndRejectsForeignSourceOrEscapingPaths() {
        fun entry(path: String, name: String, source: String = "nas") =
            com.ambient.tv.data.files.FileEntry(source, path, name, false)
        val rows = listOf(entry("root/cover.png", "cover.png"), entry("other/x.png", "x.png"),
            entry("root/other.png", "alias.png"), entry("root/bad.png", "bad.png", "foreign"),
            entry("root/../escape.png", "escape.png"), entry("root/nested/y.png", "y.png"))
        repeat(100) {
            assertEquals(setOf("cover.png"), validatedGameSidecarEntries(
                rows.shuffled(kotlin.random.Random(it)), "nas", "root", false) {}.keys)
        }
    }

    @Test fun opaqueSafIdsAreAllowedButAliasesAndCyclesAreNot() = kotlinx.coroutines.runBlocking {
        fun entry(path: String, name: String, dir: Boolean = false) =
            com.ambient.tv.data.files.FileEntry("local", path, name, dir)
        val entries = listOf(entry("opaque:1", "cover.png"), entry("opaque:1", "alias.png"),
            entry("opaque:2", "images", true), entry("opaque:3", "other.png"))
        assertEquals(setOf("images", "other.png"),
            validatedGameSidecarEntries(entries, "local", "root", true) {}.keys)
        val graph = mapOf("root" to mapOf("images" to entry("opaque:2", "images", true)),
            "opaque:2" to mapOf("cover.png" to entry("opaque:4", "cover.png"),
                "cycle" to entry("root", "cycle", true)))
        assertEquals("opaque:4", resolveGameSidecarEntry("root", listOf("images", "cover.png")) {
            graph.getValue(it)
        }?.path)
        assertNull(resolveGameSidecarEntry("root", listOf("images", "cycle")) { graph.getValue(it) })
        assertNull(resolveGameSidecarEntry("root", List(65) { "images" }) { error("must not list") })
    }

    @Test fun directoryValidationPropagatesCancellation() {
        val entries = (1..100).map {
            com.ambient.tv.data.files.FileEntry("nas", "root/$it.png", "$it.png", false)
        }
        var checked = 0
        assertThrows(java.io.InterruptedIOException::class.java) {
            validatedGameSidecarEntries(entries, "nas", "root", false) {
                if (++checked == 7) throw java.io.InterruptedIOException()
            }
        }
        assertEquals(7, checked)
    }

}
