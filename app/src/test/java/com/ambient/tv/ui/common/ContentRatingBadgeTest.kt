package com.ambient.tv.ui.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ContentRatingBadgeTest {
    @Test
    fun parsesGermanFskRatings() {
        assertEquals(0, parseGermanFskAge("DE/0"))
        assertEquals(6, parseGermanFskAge("de-6"))
        assertEquals(12, parseGermanFskAge("FSK 12"))
        assertEquals(16, parseGermanFskAge("FSK ab 16"))
        assertEquals(18, parseGermanFskAge("18"))
    }

    @Test
    fun leavesNonGermanRatingsUntouched() {
        assertNull(parseGermanFskAge("PG-13"))
        assertNull(parseGermanFskAge("TV-MA"))
        assertNull(parseGermanFskAge("DE/15"))
    }
    @Test
    fun parsesExplicitInternationalAgesWithoutGuessingAmbiguousRatings() {
        assertEquals(13, parseContentAge("PG-13"))
        assertEquals(14, parseContentAge("TV-14"))
        assertEquals(15, parseContentAge("15"))
        assertEquals(18, parseContentAge("PEGI 18"))
        assertNull(parseContentAge("PG"))
        assertNull(parseContentAge("R"))
        assertNull(parseContentAge("TV-MA"))
    }

    @Test
    fun ratingParserPreservesPrefixesSeparatorsAndAmbiguousRatings() {
        val germanCases = mapOf(
            " FSK\tab-12 Jahre+ " to 12, "de/_-16" to 16,
            "FSK 6 Jahr" to 6, "DE/3" to null, "PEGI 12" to null,
            "12+" to null, "00" to null, "١٢" to null,
        )
        for ((label, expected) in germanCases) {
            assertEquals(label, expected, parseGermanFskAge(label))
        }
        val internationalCases = mapOf(
            " 12a " to 12, "TV-Y7" to 7, "NC-17" to 17,
            "FSK\tab-12 Jahre+" to 12, "USK/_-7" to 7, "PEGI 3" to 3,
            "DE/15" to null, "12+" to null, "TV-MA" to null, "PG" to null,
            "PEGI\t12" to null, "18 Jahre" to null, "１２" to null,
        )
        for ((label, expected) in internationalCases) {
            assertEquals(label, expected, parseContentAge(label))
        }
    }

    @Test
    fun sparseRatingLabelsMatchOriginalParserAcrossMixedInput() {
        val germanPrefix = Regex("(?i)^(?:de|fsk(?:\\s*ab)?)[\\/ _-]*(0|6|12|16|18)(?:\\s*(?:jahre?)?\\+?)?$")
        val germanBare = Regex("^(0|6|12|16|18)$")
        val internationalPrefix = Regex("(?i)^(?:DE[\\/_ -]*|FSK(?:\\s*AB)?[\\/_ -]*|PEGI[\\/_ -]*|USK[\\/_ -]*)(0|3|6|7|12|16|18)(?:\\s*(?:JAHRE?)?\\+?)?$")
        val internationalBare = Regex("^(0|3|6|7|12|15|16|18)$")
        val otherBare = Regex("^(12A|12|15|18)$")
        val prefixes = listOf("", "DE", "fsk", "FSK ab", "fsk\tab", "PEGI", "USK", "TV-", "PG-", "NC-")
        val separators = listOf("", " ", "/", "_", "-", "\t", "\u00a0")
        val ages = listOf("0", "3", "6", "7", "12", "12a", "13", "14", "15", "16", "17", "18", "Y7", "MA", "00", "١٢")
        val suffixes = listOf("", "+", " Jahre", "\t+", "\n", " Jahren")
        for (prefix in prefixes) for (separator in separators) for (age in ages) for (suffix in suffixes) {
            val label = "$prefix$separator$age$suffix"
            val value = label.trim()
            val normalized = value.uppercase()
            val expectedGerman = germanPrefix.matchEntire(value)?.groupValues?.getOrNull(1)?.toIntOrNull()
                ?: germanBare.matchEntire(value)?.value?.toIntOrNull()
            val expectedInternational = internationalPrefix.matchEntire(value)?.groupValues?.getOrNull(1)?.toIntOrNull()
                ?: internationalBare.matchEntire(normalized)?.value?.toIntOrNull()
                ?: otherBare.matchEntire(normalized)?.value?.removeSuffix("A")?.toIntOrNull()
                ?: when (normalized) {
                    "PG-13" -> 13
                    "NC-17" -> 17
                    "TV-Y7" -> 7
                    "TV-14" -> 14
                    else -> null
                }
            assertEquals(label, expectedGerman, parseGermanFskAge(label))
            assertEquals(label, expectedInternational, parseContentAge(label))
        }
    }

    @Test
    fun normalizesScoresToFiveStars() {
        assertEquals(4.0, normalizeRatingToFive(8.0, 10.0)!!, 0.0001)
        assertEquals(4.5, normalizeRatingToFive(90.0, 100.0)!!, 0.0001)
        assertEquals(5.0, normalizeRatingToFive(15.0, 10.0)!!, 0.0001)
        assertNull(normalizeRatingToFive(Double.NaN, 10.0))
    }

}
