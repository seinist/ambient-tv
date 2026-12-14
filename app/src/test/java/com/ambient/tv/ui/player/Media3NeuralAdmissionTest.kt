package com.ambient.tv.ui.player

import org.junit.Assert.*
import org.junit.Test

class Media3NeuralAdmissionTest {
    private val passes = listOf(
        Media3ComputePass("first", listOf("LUMA"), "A", 8, 8, 4, 4, 2, 1, ""),
        Media3ComputePass("second", listOf("A"), "B", 8, 8, 4, 4, 1, 2, ""),
        Media3ComputePass("third", listOf("B"), "C", 8, 8, 4, 4, 2, 1, ""),
        Media3ComputePass("final", listOf("C", "LUMA"), null, 8, 8, 4, 4, 2, 2, ""),
    )
    private val limits = Media3NeuralLimits(4096, 2, 1, 4, 4, 1, 16, 5, 5, 1, 32768)
    private val plan = media3NeuralTargetPlan(passes)

    @Test fun physicalSlotsAndFinalImageDeterminePeakPayload() {
        val allocation = checkNotNull(media3NeuralAllocation(passes, plan, 17, 19, limits))
        assertEquals(2, allocation.slots.size)
        assertEquals(listOf(34 to 19, 17 to 38), allocation.slots)
        assertEquals(34, allocation.finalWidth)
        assertEquals(38, allocation.finalHeight)
        assertEquals(17L * 19 * (1 + 2 + 2 + 4) * 8, allocation.rgba16fPayloadBytes)
    }

    @Test fun eachComputeLimitAndRoundedDispatchExtentIsIndependent() {
        assertTrue(media3NeuralModelFits(passes, limits))
        for (invalid in listOf(limits.copy(samplerUnits = 1), limits.copy(imageUniforms = 0),
            limits.copy(localX = 3), limits.copy(localY = 3), limits.copy(localZ = 0),
            limits.copy(invocations = 15), limits.copy(groupsZ = 0), limits.copy(sharedMemoryBytes = 0))) {
            assertFalse(media3NeuralModelFits(passes, invalid))
            assertNull(media3NeuralAllocation(passes, plan, 17, 19, invalid))
        }
        for (invalid in listOf(limits.copy(groupsX = 4), limits.copy(groupsY = 4),
            limits.copy(textureSize = 37))) {
            assertNull(media3NeuralAllocation(passes, plan, 17, 19, invalid))
        }
        assertNotNull(media3NeuralAllocation(passes, plan, 20, 20, limits))
        assertNull(media3NeuralAllocation(passes, plan, 21, 20, limits))
        assertNull(media3NeuralAllocation(passes, plan, 20, 21, limits))
    }

    @Test fun sharedWorkgroupStorageIsAnIndependentAdmissionLimit() {
        val heavy = passes.mapIndexed { index, pass ->
            pass.copy(sharedMemoryBytes = if (index == 1) 32256L else 400L)
        }
        assertTrue(media3NeuralModelFits(heavy, limits.copy(sharedMemoryBytes = 32256)))
        assertFalse(media3NeuralModelFits(heavy, limits.copy(sharedMemoryBytes = 32255)))
        assertNull(media3NeuralAllocation(heavy, plan, 17, 19, limits.copy(sharedMemoryBytes = 16384)))
        assertNotNull(media3NeuralAllocation(heavy, plan, 17, 19, limits.copy(sharedMemoryBytes = 32256)))
        assertFalse(media3NeuralModelFits(listOf(passes.first().copy(sharedMemoryBytes = -1)), limits))
    }

    @Test fun rejectsInvalidGeometryAndOverflowBeforeAllocation() {
        for ((w, h) in listOf(0 to 1, 1 to 0, -1 to 1, 1 to -1, Int.MAX_VALUE to 1))
            assertNull(media3NeuralAllocation(passes, plan, w, h, limits))
        val large = limits.copy(textureSize = Int.MAX_VALUE, groupsX = Int.MAX_VALUE, groupsY = Int.MAX_VALUE)
        assertNull(media3NeuralAllocation(passes, plan, Int.MAX_VALUE / 2, Int.MAX_VALUE / 2, large))
        val malformed = Media3NeuralTargetPlan(intArrayOf(0, 0, 0, -1), listOf(2 to 1))
        assertNull(media3NeuralAllocation(passes, malformed, 17, 19, limits))
    }
}
