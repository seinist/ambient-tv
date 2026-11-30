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
}
