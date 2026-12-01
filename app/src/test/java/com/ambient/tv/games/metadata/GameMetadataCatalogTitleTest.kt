package com.ambient.tv.games.metadata

import com.ambient.tv.games.library.gameDisplayTitle
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

class GameMetadataCatalogTitleTest {
    private val technical = Regex("""(?i)^(?:rev(?:ision)?[ ._-]*[\w.-]+|v(?:er(?:sion)?)?[ ._-]*\d[\w.-]*|(?:disc|disk|side|tape|part)[ ._-]*[0-9]+(?:\s+of\s+\d+)?|beta(?:\s+\d+)?|proto(?:type)?(?:\s+\d+)?|demo|sample|unl|pirate|hack|[!]|[abhot]\d+)$""")
    private val suffix = Regex("""\s*(?:\(([^()\[\]]*)\)|\[([^()\[\]]*)\])$""")

    private fun legacy(value: String): String {
        var name = gameDisplayTitle(value).trim()
        while (true) {
            val match = suffix.find(name) ?: break
            val tag = match.groupValues[1].ifBlank { match.groupValues[2] }.trim()
            if (!technical.matches(tag)) break
            val next = gameDisplayTitle(name.substring(0, match.range.first).trim())
            if (next.isBlank()) break
            name = next
        }
        return name.ifBlank { value.trim() }
    }

    @Test fun preservesCanonicalIdentityAcrossMixedAndMalformedReleaseAnnotations() {
        val rng = Random(594)
        val parts = listOf("Game", "[!]", "(EU)", "[USA]", "(En, Ja)", "(Rev 1)", "[v1.2]",
            "(Disc 2 of 3)", "(Beta 1)", "(The Lost Levels)", "(II)", "[x(y)]", "[", "]", "(", ")",
            "a", " ", "\t", "\n", "\r", "\u00a0", "\u2003", "", "( )", "[ ]", "(u)", "[a1]",
            "[rev]", "[REVISION 2]", "[v_2]", "[hack]", "[proto 2]", "\u2028")
        repeat(200000) {
            val value = buildString { repeat(rng.nextInt(1, 25)) { append(parts.random(rng)) } }
            assertEquals(legacy(value), gameMetadataCatalogBase(value))
        }
    }

    @Test fun longImportedCatalogTitlesRetainMeaningfulAndNonblankNames() {
        val tags = " (Rev 1) (USA) [v2]".repeat(50000)
        assertEquals("Game", gameMetadataCatalogBase("Game" + tags))
        assertEquals("(Rev 1)", gameMetadataCatalogBase("(Rev 1)" + tags))
        assertEquals("Game (The Lost Levels)", gameMetadataCatalogBase("Game (The Lost Levels)" + tags))
    }
}
