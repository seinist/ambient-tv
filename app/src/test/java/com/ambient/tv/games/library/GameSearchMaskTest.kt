package com.ambient.tv.games.library

import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class GameSearchMaskTest {
    @Test fun everyLiteralSubstringPassesTheCandidateFilter() {
        val random = Random(769)
        val alphabet = listOf("a", "Z", "0", " ", "%", "_", "'", "Ä", "İ", "ς", "𐐨", "😀", "\n")
        repeat(2_000) {
            val text = List(random.nextInt(1, 100)) { alphabet.random(random) }.joinToString("")
            val key = gameSearchKey(text)
            val row = GameSearchMask.fromKeys("other title", key, "file.sfc")
            repeat(8) {
                val start = random.nextInt(key.length)
                val end = random.nextInt(start, key.length + 1)
                GameSearchMask.forSearch(key.substring(start, end))?.let { assertTrue(row.contains(it)) }
            }
        }
    }

    @Test fun unsafeAndShortKeysCannotCauseFalseNegatives() {
        for (key in listOf("", "a", "ab", "Σιγ", "𐐨𐐨", "a\u0000bc", "a\uD800bc", "abc\uFFFD", "x".repeat(16_385)))
            assertNull(GameSearchMask.forSearch(key))
        for (key in listOf("a\u0000bc", "a\uD800bc", "abc\uFFFD", "x".repeat(16_385)))
            assertEquals(GameSearchMask(-1L, -1L), GameSearchMask.fromKeys(key))
        assertTrue(GameSearchMask.fromKeys("abc", "xyz").contains(GameSearchMask.fromKeys("xyz")))
        assertFalse(GameSearchMask.forSearch("abc")!!.worthProbing)
        assertFalse(GameSearchMask.forSearch("aaaaaa")!!.worthProbing)
        assertTrue(GameSearchMask.forSearch("mario world")!!.worthProbing)
    }

    @Test fun candidateLimitAvoidsSmallAndBroadTemporarySets() {
        assertEquals(0, gameSearchCandidateLimit(2_047))
        assertEquals(682, gameSearchCandidateLimit(2_048))
        assertEquals(1_333, gameSearchCandidateLimit(4_000))
        assertEquals(8_192, gameSearchCandidateLimit(100_000))
        assertEquals(8_192, gameSearchCandidateLimit(Long.MAX_VALUE))
    }
}
