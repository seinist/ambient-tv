package com.ambient.tv.ui.player

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test

class Media3ShaderSourceCacheTest {
    @Test fun kernelVariantsKeepIdenticalSourceAndCanonicalIdentity() {
        for (kernel in MEDIA3_KERNELS.values) {
            for (downscaling in listOf(false, true)) {
                for (antiring in listOf(Int.MIN_VALUE, -1, 0, 1, 25, 100, Int.MAX_VALUE)) {
                    val source = media3KernelShader(kernel, downscaling, antiring)
                    assertEquals(generateMedia3KernelShader(kernel, downscaling, antiring), source)
                    assertSame(source, media3KernelShader(kernel, downscaling, antiring))
                }
            }
            val up = media3KernelShader(kernel)
            val anti = media3KernelShader(kernel, antiring = 100)
            val down = media3KernelShader(kernel, downscaling = true)
            if (kernel.polar && !media3ReusePolarCenter(kernel, false, 100)) assertSame(up, anti)
            else assertNotSame(up, anti)
            if (kernel.polar) {
                val reference = media3KernelShader(kernel, antiring = 100, referencePolar = true)
                assertSame(reference, media3KernelShader(kernel, referencePolar = true))
                if (media3UsePrunedPolarSupport(kernel, false)) assertNotSame(up, reference)
                else assertSame(up, reference)
            }
            assertNotSame(up, down)
            assertSame(down, media3KernelShader(kernel, downscaling = true, antiring = 100))
        }
    }

    @Test fun concurrentFirstUseSharesEachCanonicalVariant() {
        val kernel = Media3Kernel(2.0, false, media3CubicBc(1.0 / 3.0, 1.0 / 3.0))
        val pool = Executors.newFixedThreadPool(8)
        try {
            for ((down, anti) in listOf(false to 0, false to 100, true to 0)) {
                val start = CountDownLatch(1)
                val requests = List(32) {
                    pool.submit<String> { start.await(); media3KernelShader(kernel, down, anti) }
                }
                start.countDown()
                val source = requests.first().get(5, TimeUnit.SECONDS)
                for (request in requests) assertSame(source, request.get(5, TimeUnit.SECONDS))
                assertEquals(generateMedia3KernelShader(kernel, down, anti), source)
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test fun defaultNisSourceMatchesTheGenerator() {
        val source = media3NisDefaultShader
        assertEquals(media3NisFragmentShader(media3NisConstants()), source)
        assertSame(source, media3NisDefaultShader)
    }
}
