package com.ambient.tv.moonlight

import org.junit.Assert.*
import org.junit.Test

class MoonlightDiscoveryQueueTest {
    @Test fun duplicateAnnouncementsDoNotStarveOtherServices() {
        val queue = MoonlightDiscoveryQueue<String, Int>(2)
        assertTrue(queue.offer("first", 1))
        val first = requireNotNull(queue.take())
        repeat(1000) { assertFalse(queue.offer("first", it)) }
        assertTrue(queue.offer("second", 2))
        repeat(1000) { assertFalse(queue.offer("second", it)) }
        assertTrue(queue.offer("third", 3))
        assertFalse(queue.offer("fourth", 4))
        assertNull(queue.take())
        assertTrue(queue.complete(first))
        val second = requireNotNull(queue.take())
        assertEquals("second", second.key)
        assertEquals(999, second.value)
        assertTrue(queue.complete(second))
        assertEquals("third", queue.take()?.key)
    }

    @Test fun lostAndRediscoveredServiceNeverPublishesOldResolve() {
        val queue = MoonlightDiscoveryQueue<String, Int>(2)
        queue.offer("first", 1)
        val old = requireNotNull(queue.take())
        queue.offer("lost", 2)
        queue.lost("lost")
        queue.lost("first")
        assertTrue(queue.offer("first", 3))
        assertNull(queue.take())
        assertTrue(queue.complete(old) { error("lost service published") })
        val current = requireNotNull(queue.take())
        assertEquals(3, current.value)
        assertFalse(queue.complete(old) { error("obsolete callback published") })
        var published = false
        assertTrue(queue.complete(current) { published = true })
        assertTrue(published)
        assertNull(queue.take())
    }

    @Test fun closeDiscardsQueuedAndLateCallbacks() {
        val queue = MoonlightDiscoveryQueue<String, Int>(2)
        queue.offer("first", 1)
        val first = requireNotNull(queue.take())
        queue.offer("second", 2)
        queue.close()
        assertFalse(queue.complete(first) { error("closed callback published") })
        assertFalse(queue.offer("third", 3))
        assertNull(queue.take())
    }

    @Test fun sameNameOnDifferentNetworksRemainsDistinct() {
        val queue = MoonlightDiscoveryQueue<Pair<String, Int>, Int>(2)
        assertTrue(queue.offer("PC" to 1, 1))
        assertTrue(queue.offer("PC" to 2, 2))
        val first = requireNotNull(queue.take())
        queue.complete(first)
        assertEquals("PC" to 2, queue.take()?.key)
    }
}
