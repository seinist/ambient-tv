package com.ambient.tv.moonlight

import org.junit.Assert.*
import org.junit.Test

class MoonlightPictureScratchTest {
    private val limit = 4 * 1024 * 1024

    @Test fun lazyFirstAllocationAndReuse() {
        assertEquals(12345, moonlightPictureScratchCapacity(0, 12345, limit))
        assertEquals(12345, moonlightPictureScratchCapacity(12345, 1, limit))
        assertEquals(12345, moonlightPictureScratchCapacity(12345, 12345, limit))
    }

    @Test fun growthReducesAllocationChurnWithoutExceedingExistingLimit() {
        var capacity = 0
        var allocations = 0
        for (required in 32768..limit step 4096) {
            val next = moonlightPictureScratchCapacity(capacity, required, limit)
            assertTrue(next in required..limit)
            assertTrue(next >= capacity)
            if (next != capacity) allocations++
            capacity = next
        }
        assertTrue(allocations < 20)
        assertEquals(limit, moonlightPictureScratchCapacity(capacity, limit, limit))
    }

    @Test fun largeGrowthCannotOverflowOrExceedTheCap() {
        assertEquals(limit, moonlightPictureScratchCapacity(limit - 1, limit, limit))
        assertEquals(Int.MAX_VALUE, moonlightPictureScratchCapacity(Int.MAX_VALUE - 1, Int.MAX_VALUE, Int.MAX_VALUE))
        for (invalid in listOf(0, -1, limit + 1)) {
            assertTrue(runCatching { moonlightPictureScratchCapacity(0, invalid, limit) }.isFailure)
        }
    }
}
