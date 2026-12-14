package com.ambient.tv.ui.player

import java.io.File
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Media3NeuralTargetPlanTest {
    private fun pass(inputs: List<String>, output: String?, w: Int, h: Int) =
        Media3ComputePass("test", inputs, output, 8, 8, 8, 8, w, h, "")

    @Test fun crossExtentReadersKeepValuesLiveAndLastReaderCannotAliasItsOutput() {
        val passes = listOf(
            pass(listOf("LUMA"), "A", 2, 1),
            pass(listOf("A"), "B", 1, 2),
            pass(listOf("B"), "C", 2, 1),
            pass(listOf("C", "A"), "D", 1, 2),
            pass(listOf("D"), "E", 2, 1),
            pass(listOf("E"), null, 2, 2),
        )
        val plan = assertSafeAndMinimal(passes)
        assertTrue(plan.slotByPass[0] != plan.slotByPass[2])
        assertEquals(plan.slotByPass[0], plan.slotByPass[4])
        assertEquals(plan.slotByPass[1], plan.slotByPass[3])
        assertEquals(-1, plan.slotByPass.last())
    }

    @Test fun seededAcyclicGraphsPreserveEveryInputWithMinimumCompatibleSlots() {
        val random = Random(613)
        repeat(4096) {
            val count = random.nextInt(2, 10)
            val passes = List(count) { i ->
                val inputs = (listOf("LUMA") + (0 until i).map { "p" + it })
                    .filter { random.nextBoolean() }.ifEmpty { listOf("LUMA") }
                pass(inputs, if (i == count - 1) null else "p" + i,
                    random.nextInt(1, 5), random.nextInt(1, 3))
            }
            assertSafeAndMinimal(passes)
        }
    }

    @Test fun allBundledModelsReuseOnlyCompatibleDeadTargets() {
        val files = File("src/main/res/raw").listFiles()!!.filter {
            it.name.startsWith("quality_artcnn") || it.name.startsWith("quality_cunny_")
        }
        assertEquals(MEDIA3_NEURAL_COMPUTE_SCALERS.size, files.size)
        val seen = mutableSetOf<String>()
        for (file in files) {
            val key = file.nameWithoutExtension.removePrefix("quality_").substringBeforeLast("_")
            val passes = requireNotNull(media3ComputePasses(key, file.readText()))
            assertTrue(seen.add(key))
            val plan = assertSafeAndMinimal(passes)
            val expected = when {
                key in MEDIA3_ARTCNN_SCALERS -> 4
                key.startsWith("cunny_faster_") -> 2
                else -> 3
            }
            assertEquals(key, expected, plan.slotSizes.size)
            val oldPixels = passes.sumOf { it.widthMultiplier * it.heightMultiplier } + 1
            val last = passes.last()
            val newPixels = plan.slotSizes.sumOf { (w, h) -> w * h } +
                last.widthMultiplier * last.heightMultiplier + 1
            assertTrue(key, newPixels <= oldPixels)
            if (key in MEDIA3_ARTCNN_SCALERS || key.startsWith("cunny_faster_")) {
                assertTrue(key, newPixels < oldPixels)
            }
        }
        assertEquals(MEDIA3_NEURAL_COMPUTE_SCALERS, seen)
    }

    /** Independent interval bound and simulated physical writes, not another greedy planner. */
    private fun assertSafeAndMinimal(passes: List<Media3ComputePass>): Media3NeuralTargetPlan {
        val plan = media3NeuralTargetPlan(passes)
        val produced = mutableMapOf<String, Int>()
        val contents = arrayOfNulls<String>(plan.slotSizes.size)
        // Re-run the same allocation plan across frames without assuming cleared slots.
        repeat(3) {
            produced.clear()
            passes.forEachIndexed { index, p ->
                val slot = plan.slotByPass[index]
                p.bindings.filter { it != "LUMA" }.forEach { input ->
                    val from = produced.getValue(input)
                    assertTrue(slot != from)
                    assertEquals(input, contents[from])
                }
                val save = p.save
                if (save == null) {
                    assertEquals(-1, slot)
                } else {
                    assertEquals(p.widthMultiplier to p.heightMultiplier, plan.slotSizes[slot])
                    contents[slot] = save
                    produced[save] = slot
                }
            }
        }
        // An output must coexist with every live input at the same pass.
        val intervals = passes.mapIndexedNotNull { i, p ->
            p.save?.let { name ->
                val lastRead = (i + 1 until passes.size).lastOrNull { name in passes[it].bindings } ?: i
                (p.widthMultiplier to p.heightMultiplier) to (i..lastRead)
            }
        }
        val minimum = intervals.groupBy({ it.first }, { it.second }).values.sumOf { group ->
            passes.indices.maxOf { i -> group.count { i in it } }
        }
        assertEquals(minimum, plan.slotSizes.size)
        return plan
    }
}
