package com.ambient.tv.ui.common

import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class ScreensaverArtworkRegistryTest {
    @Test fun frontmostOfferDoesNotModifyTheList() {
        val values = arrayListOf("a", "b")
        val iterator = values.iterator()
        offerScreensaverArtwork(values, " a ")
        // Structural changes would invalidate the iterator even if the final values matched.
        assertEquals("a", iterator.next())
        assertEquals("b", iterator.next())
        offerScreensaverArtwork(values, null)
        offerScreensaverArtwork(values, "   ")
        assertEquals(listOf("a", "b"), values)
        offerScreensaverArtwork(values, " b ")
        assertEquals(listOf("b", "a"), values)
    }

    @Test fun registryPreservesOriginalOrderingAndCapacityAcrossBatches() {
        val actual = ScreensaverArtworkRegistry.urls
        actual.clear()
        val expected = arrayListOf<String>()
        val random = Random(642)
        fun reference(candidates: List<String?>) {
            candidates.filterNotNull().map(String::trim).filter(String::isNotEmpty).forEach {
                expected.remove(it)
                expected.add(0, it)
            }
            while (expected.size > 24) expected.removeAt(expected.lastIndex)
        }
        try {
            repeat(2_000) {
                val candidates = List(random.nextInt(20)) {
                    when (random.nextInt(5)) {
                        0 -> null
                        1 -> " "
                        else -> " url-${random.nextInt(64)} "
                    }
                }
                if (random.nextBoolean()) {
                    ScreensaverArtworkRegistry.offer(*candidates.toTypedArray())
                    reference(candidates)
                } else {
                    ScreensaverArtworkRegistry.offerAll(candidates)
                    candidates.forEach { reference(listOf(it)) }
                }
                assertEquals(expected, actual.toList())
            }
        } finally {
            actual.clear()
        }
    }
}
