package com.ambient.tv.ui.player

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class Media3ShaderLutCacheTest {
    @Test fun failedLoadsCanRetryAndSuccessfulLoadsAreShared() {
        val cache = Media3ShaderResourceCache<String, Any>()
        var attempts = 0
        assertNull(cache.getOrLoad("shader") { attempts++; null })
        assertTrue(runCatching { cache.getOrLoad("shader") { attempts++; error("injected") } }.isFailure)
        val marker = Any()
        assertSame(marker, cache.getOrLoad("shader") { attempts++; marker })
        repeat(100) { assertSame(marker, cache.getOrLoad("shader") { error("duplicate load") }) }
        assertEquals(3, attempts)
    }

    @Test fun concurrentLoadsPublishExactlyOneSuccessfulResource() {
        val cache = Media3ShaderResourceCache<Int, Any>()
        val pool = Executors.newFixedThreadPool(8)
        try {
            repeat(8) { key ->
                val calls = AtomicInteger()
                val start = CountDownLatch(1)
                val marker = Any()
                val requests = List(32) {
                    pool.submit<Any?> {
                        start.await()
                        cache.getOrLoad(key) { calls.incrementAndGet(); marker }
                    }
                }
                start.countDown()
                for (request in requests) assertSame(marker, request.get(5, TimeUnit.SECONDS))
                assertEquals(1, calls.get())
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test fun criticalTrimDoesNotWaitForLoadOrRepublishOldGeneration() {
        val registry = com.ambient.tv.ui.performance.MemoryReclaimRegistry { 0L }
        val cache = Media3ShaderResourceCache<String, Any>(registry)
        val pool = Executors.newSingleThreadExecutor()
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val old = Any()
        try {
            val load = pool.submit<Any?> {
                cache.getOrLoad("shader") {
                    entered.countDown()
                    check(release.await(5, TimeUnit.SECONDS))
                    old
                }
            }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            // Trim must complete even though parsing is blocked. Required parsing
            // remains serialized to avoid two large simultaneous CPU allocations.
            registry.onTrim(80)
            release.countDown()
            assertSame(old, load.get(5, TimeUnit.SECONDS))
            val fresh = Any()
            assertSame(fresh, cache.getOrLoad("shader") { fresh })
            assertSame(fresh, cache.getOrLoad("shader") { error("old generation republished") })
            registry.onTrim(80)
            assertSame(fresh, cache.getOrLoad("shader") { error("duplicate warning evicted active data") })
        } finally {
            release.countDown()
            pool.shutdownNow()
        }
    }

    @Test fun catalogKernelPackedLutsAreByteIdenticalAndReused() {
        for (kernel in MEDIA3_KERNELS.values) {
            val reference = media3RavuLutPlanes(media3KernelLut(kernel))
            val expected = ByteArray(MEDIA3_KERNEL_LUT_SIZE * 4) { i ->
                when (i % 4) { 0 -> reference.high[i / 4]; 1 -> reference.low[i / 4]; else -> 0 }
            }
            val packed = kernel.packedLut
            assertSame(packed, kernel.packedLut)
            assertTrue(expected.contentEquals(packed.rgba))
            assertEquals(reference.min.toRawBits(), packed.min.toRawBits())
            assertEquals(reference.range.toRawBits(), packed.range.toRawBits())
        }
    }

    @Test fun directRgPackingMatchesSeparatePlanesAcrossFloatInputs() {
        fun compare(values: FloatArray) {
            val reference = media3RavuLutPlanes(values)
            val actual = media3PackRgLut(values)
            // NaN payload bits are unspecified by min/max; signed zero remains distinct.
            assertEquals(reference.min.toBits(), actual.min.toBits())
            assertEquals(reference.range.toRawBits(), actual.range.toRawBits())
            val expected = ByteArray(values.size * 4)
            for (i in values.indices) {
                expected[i * 4] = reference.high[i]
                expected[i * 4 + 1] = reference.low[i]
            }
            assertTrue(expected.contentEquals(actual.rgba))
        }
        val special = floatArrayOf(0f, -0f, Float.NaN, Float.fromBits(0x7fc00001),
            Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.MIN_VALUE,
            -Float.MIN_VALUE, Float.MAX_VALUE, -Float.MAX_VALUE, 1f, -1f)
        for (a in special) for (b in special) for (c in special) compare(floatArrayOf(a, b, c))
        val random = kotlin.random.Random(613)
        repeat(128) { trial ->
            compare(FloatArray(1 + random.nextInt(2048)) {
                if (trial % 3 == 0) Float.fromBits(random.nextInt()) else random.nextFloat() * 2f - 1f
            })
        }
        val empty = floatArrayOf()
        assertTrue(runCatching { media3PackRgLut(empty) }.exceptionOrNull() is NoSuchElementException)
    }
}
