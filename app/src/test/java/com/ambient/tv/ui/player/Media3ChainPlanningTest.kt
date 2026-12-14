package com.ambient.tv.ui.player

import com.ambient.tv.data.local.Media3ImageOptions
import org.junit.Assert.*
import org.junit.Test

class Media3ChainPlanningTest {
    private val source = Media3PlanningSource(1920, 1080, 1f, 0, 24f, 3)
    private val base = Media3ChainPlanningInput(
        Media3ImageOptions(enabled = true, sharpening = "cas"), source, 3840, 2160)

    @Test fun identicalInputsReuseOneCpuPlanAndOnlyTheLastEntryIsRetained() {
        var builds = 0
        val cache = Media3ChainPlanningCache {
            builds++
            Media3ChainPlan.EMPTY.copy(workloadSignature = builds.toString())
        }
        val first = cache.get(base)
        repeat(1000) {
            assertSame(first, cache.get(base.copy(options = base.options.copy(), source = source.copy())))
        }
        assertEquals(1, builds)
        val second = cache.get(base.copy(outputWidth = 1920))
        assertNotSame(first, second)
        assertNotSame(first, cache.get(base))
        assertEquals(3, builds)
        cache.clear()
        cache.get(base)
        assertEquals(4, builds)
    }

    @Test fun eachPlannerInputInvalidatesIndependentlyAndNanIsStable() {
        val variants = listOf(
            base.copy(options = base.options.copy(gamma = 5)),
            base.copy(source = null),
            base.copy(source = source.copy(width = 1280)),
            base.copy(source = source.copy(height = 720)),
            base.copy(source = source.copy(pixelWidthHeightRatio = 1.25f)),
            base.copy(source = source.copy(rotationDegrees = 90)),
            base.copy(source = source.copy(frameRate = 60f)),
            base.copy(source = source.copy(colorTransfer = 1)),
            base.copy(source = source.copy(colorTransfer = null)),
            base.copy(outputWidth = 1920),
            base.copy(outputHeight = 1080),
        )
        for (variant in variants) {
            var builds = 0
            val cache = Media3ChainPlanningCache {
                builds++
                Media3ChainPlan.EMPTY.copy(workloadSignature = builds.toString())
            }
            val first = cache.get(base)
            val second = cache.get(variant)
            assertNotSame(first, second)
            assertSame(second, cache.get(variant.copy()))
            assertEquals(2, builds)
        }
        val nan = base.copy(source = source.copy(frameRate = Float.NaN))
        val cache = Media3ChainPlanningCache { Media3ChainPlan.EMPTY.copy() }
        assertSame(cache.get(nan), cache.get(nan.copy(source = source.copy(frameRate = Float.NaN))))
    }

    @Test fun failedPlanningDoesNotReplacePreviousEntryAndCanRetry() {
        var fail = true
        var builds = 0
        val next = base.copy(outputWidth = 1280)
        val cache = Media3ChainPlanningCache {
            builds++
            if (it == next && fail) error("test failure")
            Media3ChainPlan.EMPTY.copy()
        }
        val first = cache.get(base)
        try {
            cache.get(next)
            fail("Expected the injected planning failure")
        } catch (_: IllegalStateException) {
            // Expected.
        }
        assertSame(first, cache.get(base))
        fail = false
        assertNotSame(first, cache.get(next))
        assertEquals(3, builds)
    }

    @Test fun realPlannerPreservesBudgetFusionAndWorkloadSignature() {
        val input = base.copy(options = base.options.copy(gamma = 5, deblock = "light"),
            source = source.copy(width = 3840, height = 2160, frameRate = 60f))
        val plan = media3PlanChain(input)
        val stages = listOf(Media3Stage.Sharpen("cas"), Media3Stage.Gamma(5))
        assertEquals(stages, plan.stages)
        assertEquals(listOf(Media3FusedStage(Media3Stage.Sharpen("cas"), 5)), plan.fused)
        assertEquals(listOf(Media3Stage.Deblock("light")), plan.exclusions.map { it.stage })
        assertEquals(listOf(Media3EffectReduction(Media3Stage.Deblock("light"), null)), plan.reductions)
        assertEquals(media3RenderWorkloadSignature(stages, 3840, 2160, 3840, 2160, 60f, 3),
            plan.workloadSignature)
        val next = media3PlanChain(input.copy(source = input.source!!.copy(frameRate = 59f)))
        assertEquals(plan.stages, next.stages)
        assertNotEquals(plan.workloadSignature, next.workloadSignature)
    }

    @Test fun disabledAndEmptyPlansNeverRequestAWorkloadSample() {
        assertSame(Media3ChainPlan.EMPTY, media3PlanChain(base.copy(options = Media3ImageOptions())))
        val empty = media3PlanChain(base.copy(options = Media3ImageOptions(enabled = true)))
        assertTrue(empty.stages.isEmpty())
        assertTrue(empty.fused.isEmpty())
        assertNull(empty.workloadSignature)
    }
}
