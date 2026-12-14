package com.ambient.tv.ui.settings

import com.ambient.tv.games.GameCore
import org.junit.Assert.assertEquals
import org.junit.Test

class GameCoreOrderTest {
    private fun core(id: String, name: String) = GameCore(id = id, name = name, license = "GPL")

    @Test fun loadedCoresFirstThenByNameIgnoringCase() {
        val cores = listOf(core("c", "snes9x"), core("a", "Beetle PSX"), core("b", "mGBA"), core("d", "Genesis Plus GX"))
        val missing = setOf("a", "d")
        val ordered = orderGameCores(cores) { it.id in missing }
        assertEquals(listOf("b", "c", "a", "d"), ordered.map { it.id })
    }

    @Test fun sortKeyIsReadOncePerCoreNotPerComparison() {
        // The key reads installed slots from disk; a comparator must never repeat that work.
        val cores = (0 until 64).map { core("core$it", "Core ${63 - it}") }
        val reads = mutableMapOf<String, Int>()
        orderGameCores(cores) { reads.merge(it.id, 1, Int::plus); it.id.hashCode() % 2 == 0 }
        assertEquals(cores.size, reads.size)
        assertEquals(setOf(1), reads.values.toSet())
    }
}
