package com.ambient.tv.ui.player

import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class Media3PreparedComputeModelTest {
    private fun model(source: String) = Media3PreparedComputeModel(emptyList(), listOf(source))

    @Test fun retainsOnlyLastSuccessfulModelWithinSourceBudget() {
        val cache = Media3PreparedComputeCache(8)
        val first = model("12345678")
        val second = model("other")
        assertSame(first, cache.getOrLoad("a", 1) { first })
        assertSame(first, cache.getOrLoad("a", 1) { error("duplicate load") })
        assertNull(cache.getOrLoad("b", 1) { null })
        assertTrue(runCatching { cache.getOrLoad("b", 1) { error("injected") } }.isFailure)
        assertSame(first, cache.getOrLoad("a", 1) { error("lost previous entry") })
        assertSame(second, cache.getOrLoad("a", 2) { second })
        assertSame(first, cache.getOrLoad("b", 2) { first })
        assertNotSame(first, cache.getOrLoad("a", 2) { second })
        val large = model("123456789")
        repeat(2) { assertSame(large, cache.getOrLoad("large", 3) { large }) }
        assertNull(cache.getOrLoad("large", 3) { null })
        assertNull(cache.getOrLoad("a", 2) { null })
    }

    @Test fun concurrentFirstLoadPublishesOneCompleteModel() {
        val cache = Media3PreparedComputeCache(16)
        val pool = Executors.newFixedThreadPool(8)
        try {
            repeat(8) { key ->
                val calls = AtomicInteger()
                val start = CountDownLatch(1)
                val expected = model("model $key")
                val requests = List(32) {
                    pool.submit<Media3PreparedComputeModel?> {
                        start.await()
                        cache.getOrLoad("$key", key) { calls.incrementAndGet(); expected }
                    }
                }
                start.countDown()
                requests.forEach { assertSame(expected, it.get(5, TimeUnit.SECONDS)) }
                assertEquals(1, calls.get())
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test fun preparedPassMetadataAndShadersMatchBundledModels() {
        val files = requireNotNull(File("src/main/res/raw").listFiles()).filter { file ->
            file.extension == "glsl" && file.nameWithoutExtension.removePrefix("quality_")
                .substringBeforeLast("_") in MEDIA3_NEURAL_COMPUTE_SCALERS
        }
        assertEquals(MEDIA3_NEURAL_COMPUTE_SCALERS.size, files.size)
        for (file in files) {
            val key = file.nameWithoutExtension.removePrefix("quality_").substringBeforeLast("_")
            val original = requireNotNull(media3ComputePasses(key, file.readText()))
            val prepared = requireNotNull(media3PrepareComputeModel(original))
            val expectedShared = if (key in MEDIA3_ARTCNN_SCALERS) {
                listOf(1008L) + List(6) { if (key.startsWith("artcnn32")) 32256L else 16128L } + listOf(0L)
            } else {
                val planes = if (key.startsWith("cunny_fast_")) 3L else 2L
                val featureBytes = planes * 100 * if (key in MEDIA3_CUNNY_QUANTIZED_SCALERS) 4 else 16
                listOf(400L, featureBytes, featureBytes, if (key.contains("veryfast")) 1600L else 3200L)
            }
            assertEquals(expectedShared, prepared.passes.map { it.sharedMemoryBytes })
            assertEquals(original.mapIndexed { index, pass ->
                pass.copy(source = "", sharedMemoryBytes = expectedShared[index])
            }, prepared.passes)
            if (key in MEDIA3_ARTCNN_SCALERS) {
                val compact = requireNotNull(media3PrepareComputeModel(
                    requireNotNull(media3ArtCnnCompactPasses(original))))
                assertEquals(listOf(400L) + List(6) {
                    if (key.startsWith("artcnn32")) 12800L else 6400L
                } + listOf(0L), compact.passes.map { it.sharedMemoryBytes })
                val limits = Media3NeuralLimits(4096, 8, 1, 128, 128, 1, 192, 65535, 65535, 1, 16384)
                assertEquals(!key.startsWith("artcnn32"), media3NeuralModelFits(prepared.passes, limits))
                assertTrue(media3NeuralModelFits(compact.passes, limits))
                // The unchanged depth-to-space stage still needs 192 invocations.
                assertTrue(!media3NeuralModelFits(compact.passes, limits.copy(invocations = 128)))
            }
            assertEquals(original.map(::media3ComputeShader), prepared.sources)
            assertEquals(prepared.sources.sumOf { it.length.toLong() }, prepared.sourceChars)
            val expectedPlan = media3NeuralTargetPlan(original)
            val actualPlan = media3NeuralTargetPlan(prepared.passes)
            assertTrue(expectedPlan.slotByPass.contentEquals(actualPlan.slotByPass))
            assertEquals(expectedPlan.slotSizes, actualPlan.slotSizes)
        }
    }
}
