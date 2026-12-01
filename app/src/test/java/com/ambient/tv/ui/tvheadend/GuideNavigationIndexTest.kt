package com.ambient.tv.ui.tvheadend

import com.ambient.tv.livetv.LiveTvChannel
import com.ambient.tv.livetv.guideIndexLetter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.random.Random

class GuideNavigationIndexTest {
    private fun channel(id: String, name: String) =
        LiveTvChannel(uuid = id, name = name, number = 1, iconUrl = null, sourceId = "server")

    @Test fun firstLetterJumpAndLastDuplicateIdMatchPreviousNavigation() {
        val channels = listOf(channel("same", "Ärzte"), channel("n", "3sat"),
            channel("same", "ZDF"), channel("b", "ARD"), channel("c", "  "))
        val index = GuideAlphabetIndex(channels)
        assertEquals(listOf('A', '#', 'Z'), index.letters)
        assertEquals(0, index.firstIndex('A'))
        assertEquals(1, index.firstIndex('#'))
        assertEquals(2, index.firstIndex('Z'))
        assertEquals(-1, index.firstIndex(null))
        assertEquals(-1, index.firstIndex('Q'))
        assertEquals('Z', index.letterForId("same"))
        assertNull(index.letterForId(null))
        assertNull(index.letterForId("missing"))
        assertNull(index.letterAt(-1))
        assertNull(index.letterAt(channels.size))
    }

    @Test fun randomOrderingFilteringAndDuplicatesMatchLinearReference() {
        val random = Random(642)
        val names = listOf("Ärzte", " BBC", "3sat", "", "  ", "ZDF", "Écho", "Ö1", "Ω", "abc")
        repeat(1_000) {
            val channels = List(random.nextInt(0, 100)) {
                channel("id-${random.nextInt(20)}", names.random(random))
            }
            val index = GuideAlphabetIndex(channels)
            assertEquals(channels.map { guideIndexLetter(it.name) }.distinct(), index.letters)
            for (letter in ('A'..'Z').toList() + listOf('#', null)) {
                assertEquals(channels.indexOfFirst { guideIndexLetter(it.name) == letter }, index.firstIndex(letter))
            }
            for (position in -1..channels.size) {
                assertEquals(channels.getOrNull(position)?.let { guideIndexLetter(it.name) }, index.letterAt(position))
            }
            val byId = channels.associate { it.uuid to guideIndexLetter(it.name) }
            repeat(22) { assertEquals(byId["id-$it"], index.letterForId("id-$it")) }
        }
    }
}
