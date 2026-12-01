package com.ambient.tv.ui.player

import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Media3ComputeDispatchTest {
    @Test fun linkedUniformLocationsAreResolvedOnceAndKeepOptimizedOutValues() {
        val queried = mutableListOf<String>()
        val locations = mapOf("uLUMA" to 4, "uFEATURE" to 7,
            "uSize_LUMA" to -1, "uSize_FEATURE" to 9, "uOutputSize" to -1)
        val uniforms = Media3ComputeUniformLocations(listOf("LUMA", "FEATURE")) { name ->
            queried += name
            locations.getValue(name)
        }
        repeat(3) {
            assertArrayEquals(intArrayOf(4, 7), uniforms.samplers)
            assertArrayEquals(intArrayOf(-1, 9), uniforms.inputSizes)
            assertEquals(-1, uniforms.outputSize)
        }
        assertEquals(locations.keys, queried.toSet())
        assertEquals(locations.size, queried.size)
    }

    @Test fun allPinnedModelsResolveFreshTexturesAndExactDispatchesAcrossOddResize() {
        val files = File("src/main/res/raw").listFiles()!!.filter {
            it.name.startsWith("quality_artcnn") || it.name.startsWith("quality_cunny_")
        }
        assertEquals(MEDIA3_NEURAL_COMPUTE_SCALERS.size, files.size)
        for (file in files) {
            val key = file.nameWithoutExtension.removePrefix("quality_").substringBeforeLast("_")
            val passes = requireNotNull(media3ComputePasses(key, file.readText()))
            val previousTextures = mutableSetOf<Int>()
            val snapshots = mutableListOf<Pair<Array<Media3ComputeDispatch>, List<List<Int>>>>()
            for ((generation, dimensions) in listOf(16 to 12, 19 to 13, 16 to 12).withIndex()) {
                val (width, height) = dimensions
                var nextTexture = generation * 1000 + 1
                val textures = mutableMapOf("LUMA" to Media3ComputeTexture(nextTexture++, width, height))
                var final: Media3ComputeTexture? = null
                for (pass in passes) {
                    val texture = Media3ComputeTexture(nextTexture++,
                        width * pass.widthMultiplier, height * pass.heightMultiplier)
                    if (pass.save != null) textures[pass.save] = texture else final = texture
                }
                val finalTexture = requireNotNull(final)
                val dispatches = media3ComputeDispatches(passes, textures, finalTexture)
                assertEquals(file.name, passes.size, dispatches.size)
                // Replay the production bind plan from unknown GL state for
                // two frames, including a fresh texture generation after resize.
                repeat(2) {
                    val bound = mutableMapOf<Int, Int>()
                    dispatches.forEach { dispatch ->
                        dispatch.bindUnits.forEach { unit ->
                            assertTrue(file.name, bound[unit] != dispatch.inputs[unit].texture)
                            bound[unit] = dispatch.inputs[unit].texture
                        }
                        dispatch.inputs.forEachIndexed { unit, texture ->
                            assertEquals(file.name, texture.texture, bound[unit])
                        }
                    }
                }
                dispatches.forEachIndexed { index, dispatch ->
                    val pass = passes[index]
                    assertEquals(file.name, pass.bindings.map(textures::getValue), dispatch.inputs.toList())
                    assertEquals(file.name, pass.save?.let(textures::getValue) ?: finalTexture, dispatch.output)
                    val outWidth = width * pass.widthMultiplier
                    val outHeight = height * pass.heightMultiplier
                    assertEquals(outWidth, dispatch.output.width)
                    assertEquals(outHeight, dispatch.output.height)
                    assertEquals((outWidth + pass.tileWidth - 1) / pass.tileWidth, dispatch.groupsX)
                    assertEquals((outHeight + pass.tileHeight - 1) / pass.tileHeight, dispatch.groupsY)
                    assertTrue(file.name, dispatch.inputs.none { it.texture in previousTextures })
                    assertTrue(file.name, dispatch.output.texture !in previousTextures)
                }
                previousTextures += textures.values.map { it.texture }
                previousTextures += finalTexture.texture
                // The frame plan must keep resolved IDs, independent of the setup map's lifetime.
                val snapshot = textureIds(dispatches)
                snapshots += dispatches to snapshot
                textures.clear()
                snapshots.forEach { (plan, ids) -> assertEquals(ids, textureIds(plan)) }
            }
        }
    }

    @Test fun bindPlanRetainsUnusedUnitsAndRebindsOnlyChangedInputs() {
        fun pass(bindings: List<String>, save: String?) =
            Media3ComputePass("fixture", bindings, save, 8, 8, 8, 8, 1, 1, "")
        val passes = listOf(
            pass(listOf("LUMA", "A", "B"), "C"),
            pass(listOf("LUMA"), "D"),
            pass(listOf("LUMA", "A", "C"), "E"),
            pass(listOf("D", "A", "C"), null),
        )
        val textures = listOf("LUMA", "A", "B", "C", "D", "E")
            .mapIndexed { index, name -> name to Media3ComputeTexture(index + 1, 16, 16) }
            .toMap()
        val dispatches = media3ComputeDispatches(passes, textures, Media3ComputeTexture(7, 16, 16))
        assertArrayEquals(intArrayOf(0, 1, 2), dispatches[0].bindUnits)
        assertArrayEquals(intArrayOf(), dispatches[1].bindUnits)
        assertArrayEquals(intArrayOf(2), dispatches[2].bindUnits)
        assertArrayEquals(intArrayOf(0), dispatches[3].bindUnits)
    }

    @Test fun pooledDispatchesRetainBindingsAndPreserveLogicalValues() {
        val random = kotlin.random.Random(613)
        repeat(1024) {
            val count = random.nextInt(2, 20)
            val passes = List(count) { index ->
                val available = listOf("LUMA") + (0 until index).map { "p" + it }
                val inputs = available.filter { random.nextBoolean() }.ifEmpty { listOf("LUMA") }
                Media3ComputePass("pooled", inputs, if (index == count - 1) null else "p" + index,
                    8, 8, 8, 8, random.nextInt(1, 4), random.nextInt(1, 3), "")
            }
            val plan = media3NeuralTargetPlan(passes)
            val textures = mutableMapOf("LUMA" to Media3ComputeTexture(1, 19, 13))
            passes.forEachIndexed { index, pass ->
                pass.save?.let { name ->
                    textures[name] = Media3ComputeTexture(plan.slotByPass[index] + 2,
                        19 * pass.widthMultiplier, 13 * pass.heightMultiplier)
                }
            }
            val last = passes.last()
            val final = Media3ComputeTexture(plan.slotSizes.size + 2,
                19 * last.widthMultiplier, 13 * last.heightMultiplier)
            val dispatches = media3ComputeDispatches(passes, textures, final)
            val contents = mutableMapOf<Int, String>()
            repeat(3) {
                val bound = mutableMapOf<Int, Int>()
                contents[1] = "LUMA"
                dispatches.forEachIndexed { index, dispatch ->
                    val pass = passes[index]
                    dispatch.bindUnits.forEach { unit ->
                        val id = dispatch.inputs[unit].texture
                        assertTrue(bound[unit] != id)
                        bound[unit] = id
                    }
                    dispatch.inputs.forEachIndexed { unit, texture ->
                        assertEquals(texture.texture, bound[unit])
                        assertEquals(pass.bindings[unit], contents[texture.texture])
                        assertTrue(texture.texture != dispatch.output.texture)
                    }
                    contents[dispatch.output.texture] = pass.save ?: "FINAL"
                }
                assertEquals("FINAL", contents[final.texture])
            }
        }
    }

    private fun textureIds(dispatches: Array<Media3ComputeDispatch>): List<List<Int>> =
        dispatches.map { it.inputs.map(Media3ComputeTexture::texture) + it.output.texture }
}
