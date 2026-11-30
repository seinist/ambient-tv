package com.ambient.tv.games.metadata

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

class GameArtworkMediaOrderTest {
    private data class Entry(val region: String, val url: String, val variant: Int)
    @Test fun regionalOrderAndDuplicateFallbackMatchLegacySelection() {
        val random = Random(594)
        val regions = listOf("wor", "us", "jp", "", "de", "eu", "ss", "unknown")
        repeat(500) {
            val entries = List(random.nextInt(0, 513)) {
                Entry(regions.random(random), "url${random.nextInt(20)}", random.nextInt(3))
            }
            val preferred = regions.random(random)
            val expected = (listOf(preferred, "wor", "us", "jp", "")
                .flatMap { region -> entries.filter { it.region == region } } + entries).distinct()
            var calls = 0
            val actual = orderedGameArtworkEntries(entries, preferred) { calls++; it.region }.toList()
            assertEquals(expected, actual)
            assertEquals(entries.size, calls)
            for (limit in listOf(0, 1, 5, 20, 600)) {
                assertEquals(expected.map { it.url }.distinct().take(limit),
                    orderedGameArtworkEntries(entries, preferred) { it.region }.map { it.url }.distinct().take(limit).toList())
            }
        }
    }
}
