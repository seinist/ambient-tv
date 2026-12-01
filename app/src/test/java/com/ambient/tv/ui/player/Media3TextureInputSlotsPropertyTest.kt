package com.ambient.tv.ui.player

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Media3TextureInputSlotsPropertyTest {
    @Test fun resolvesRepeatedWritesAndExternalInputsAcrossFrames() {
        val random = Random(613)
        var reads = 0
        repeat(2000) {
            val known = mutableListOf("EXT")
            val passes = List(random.nextInt(2, 24)) { index ->
                val inputs = known.shuffled(random).take(random.nextInt(1, known.size + 1))
                val output = if (index > 0 && random.nextBoolean())
                    known.drop(1).random(random) else "p$index"
                if (output !in known) known += output
                Media3TexturePass(inputs, output)
            } + Media3TexturePass(known.shuffled(random).take(3), null)
            val plan = media3TextureSlotPlan(passes)
            val inputSlots = media3TextureInputSlots(passes, plan, "EXT")
            repeat(2) {
                val logical = mutableMapOf<String, Int>()
                val physical = IntArray(plan.slotCount) { -1 }
                passes.forEachIndexed { index, pass ->
                    pass.inputs.forEachIndexed { unit, name ->
                        val slot = inputSlots[index][unit]
                        val producer = logical[name]
                        if (producer == null) {
                            assertEquals("EXT", name)
                            assertEquals(-1, slot)
                        } else {
                            assertTrue(slot in physical.indices)
                            assertEquals(producer, physical[slot])
                            assertTrue(slot != plan.slotByPass[index])
                        }
                        reads++
                    }
                    pass.output?.let { name ->
                        physical[plan.slotByPass[index]] = index
                        logical[name] = index
                    }
                }
            }
        }
        assertTrue(reads > 100_000)
    }

    @Test fun rejectsUnknownInputAndOutputFeedback() {
        val missing = listOf(Media3TexturePass(listOf("missing"), null))
        assertTrue(runCatching {
            media3TextureInputSlots(missing, media3TextureSlotPlan(missing), "EXT")
        }.isFailure)
        val feedback = listOf(Media3TexturePass(listOf("EXT"), "A"),
            Media3TexturePass(listOf("A"), "B"))
        assertTrue(runCatching {
            media3TextureInputSlots(feedback, Media3TextureSlotPlan(intArrayOf(0, 0), 1), "EXT")
        }.isFailure)
    }
}
