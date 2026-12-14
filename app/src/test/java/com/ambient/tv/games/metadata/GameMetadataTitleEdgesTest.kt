package com.ambient.tv.games.metadata

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

class GameMetadataTitleEdgesTest {
    private val ds = Regex("""^((?:(?:\([^()\[\]]*\)|\[[^()\[\]]*\])\s*[-_.]?\s*)*)\d{4,5}\s*[-_.]\s*(?=\S)""")
    private val leading = Regex("""^(?:(?:\([^()\[\]]*\)|\[[^()\[\]]*\])\s*[-_.]?\s*)+""")
    private val prefix = Regex("""^(?:\([^()\[\]]*\)|\[[^()\[\]]*\])\s*[-_.]?\s*""")
    private val suffix = Regex("""\s*(?:\([^()\[\]]*\)|\[[^()\[\]]*\])$""")

    private fun legacySearch(value: String): String {
        var name = value.trim()
        while (true) {
            val next = name.replace(prefix, "").replace(suffix, "").trim()
            if (next == name) break
            name = next
        }
        return name.ifBlank { value.trim() }
    }

    @Test fun legacySemanticsForMixedReleaseTagsAndMalformedNames() {
        val random = Random(594)
        val parts = listOf("[!]", "(EU)", "[x(y)]", "[", "]", "(", ")", "a",
            "1234", "12345", "123456", "-", "_", ".", " ", "\t", "\n", "\r",
            "\u00a0", "\u2003", "Game", "", "( )", "[ ]")
        repeat(25000) {
            val value = buildString { repeat(random.nextInt(1, 20)) { append(parts.random(random)) } }
            assertEquals(value, value.replace(ds, "$1"), GameMetadataTitleEdges.stripDsNumber(value))
            assertEquals(value, value.replace(leading, ""), GameMetadataTitleEdges.stripLeading(value))
            assertEquals(value, legacySearch(value), GameMetadataTitleEdges.searchName(value))
            assertEquals(value, legacySearch(value), gameMetadataSearchName(value))
        }
    }

    @Test fun largeImportedNamesDoNotRecurseOrCopyEveryIntermediatePrefix() {
        val tags = "[!] ".repeat(100000)
        assertEquals("Game", GameMetadataTitleEdges.stripLeading(tags + "Game"))
        assertEquals(tags + "Game", GameMetadataTitleEdges.stripDsNumber(tags + "1234 - Game"))
        assertEquals("Game", gameMetadataSearchName(tags + "Game" + " (Rev 1)".repeat(100000)))
        assertEquals("Game", gameMetadataLookupTitle("nds", tags + "1234 - Game", false))
        assertEquals(tags.trim(), gameMetadataSearchName(tags))
    }
}
