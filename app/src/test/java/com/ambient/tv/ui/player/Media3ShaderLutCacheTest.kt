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
}
