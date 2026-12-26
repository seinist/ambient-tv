package com.ambient.tv.data.browse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowsePayloadPartsTest {
    @Test
    fun joinsPartsInOrderPerKey() {
        val parts = BrowsePayloadParts(limit = 100)
        parts.add("a", "12"); parts.add("b", "x"); parts.add("a", "34"); parts.add("a", "5")
        assertEquals(mapOf("a" to "12345", "b" to "x"), parts.assemble())
        assertTrue(parts.keys.isEmpty())
    }

    @Test
    fun dropsKeysAboveTheLimitButRemembersThem() {
        val parts = BrowsePayloadParts(limit = 4)
        parts.add("big", "123"); parts.add("big", "45"); parts.add("big", "6")
        parts.add("small", "1234")
        assertTrue("big" in parts.keys)
        val result = parts.assemble()
        assertFalse("big" in result)
        assertEquals("1234", result["small"])
    }

    @Test
    fun limitFollowsTheHeap() {
        assertEquals(4 * 1024 * 1024, browsePayloadCharLimit(192L * 1024 * 1024))
        assertEquals(1 shl 20, browsePayloadCharLimit(16L * 1024 * 1024))
        assertEquals(16 * 1024 * 1024, browsePayloadCharLimit(4L * 1024 * 1024 * 1024))
    }

    @Test fun aggregateLimitDropsWholeKeysAndReclaimsTheirParts() {
        val parts = BrowsePayloadParts(limit = 6, totalLimit = 8)
        parts.add("new", "123456")
        parts.add("oversize", "ab")
        parts.add("oversize", "c")
        parts.add("small", "xy")
        assertEquals(mapOf("new" to "123456", "small" to "xy"), parts.assemble())
        parts.add("next", "123456")
        assertEquals(mapOf("next" to "123456"), parts.assemble())
    }
}
