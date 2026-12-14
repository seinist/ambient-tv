package com.ambient.tv.ui.performance

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class ArtworkCacheOwnersTest {
    private data class Cache(var chosen: Int)

    @Test fun lazyOwnersDoNotConstructAndFutureCacheGetsLatestChoice() {
        val owners = ArtworkCacheOwners<Cache>()
        assertEquals(null to null, owners.snapshot())
        owners.resizeExisting(128) { _, _ -> error("unused cache resized") }
        val card = owners.create(false, { error("choice already set") }, ::Cache)
        assertSame(card, owners.snapshot().first)
        assertNull(owners.snapshot().second)
        owners.resizeExisting(192) { cache, backdrop ->
            assertFalse(backdrop)
            cache.chosen = 192
        }
        val backdrop = owners.create(true, { error("choice already set") }, ::Cache)
        assertEquals(192, card.chosen)
        assertEquals(192, backdrop.chosen)
        assertSame(backdrop, owners.snapshot().second)
    }

    @Test fun resizeCannotBeLostDuringFirstConstruction() {
        val owners = ArtworkCacheOwners<Cache>()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val first = pool.submit<Cache> {
                owners.create(false, { 64 }) { value ->
                    entered.countDown()
                    check(release.await(5, TimeUnit.SECONDS))
                    Cache(value)
                }
            }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val resize = pool.submit { owners.resizeExisting(96) { cache, _ -> cache.chosen = 96 } }
            release.countDown()
            val cache = first.get(5, TimeUnit.SECONDS)
            resize.get(5, TimeUnit.SECONDS)
            assertEquals(96, cache.chosen)
            assertNull(owners.snapshot().second)
            assertEquals(96, owners.create(true, { 64 }, ::Cache).chosen)
        } finally {
            release.countDown()
            pool.shutdownNow()
        }
    }
}
