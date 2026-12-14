package com.ambient.tv.ui.player.backend

import com.ambient.tv.R
import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MpvImageShaderCacheTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun raw(resourceId: Int?, resourceName: String?): String {
        val name = when (resourceId) {
            R.raw.quality_cas_a945e104 -> "quality_cas_a945e104"
            R.raw.quality_cas_hdr -> "quality_cas_hdr"
            R.raw.quality_adaptive_44e81f12 -> "quality_adaptive_44e81f12"
            R.raw.quality_ravu_lite_r2_cbbabe0a -> "quality_ravu_lite_r2_cbbabe0a"
            R.raw.quality_filmgrain_light_4aee719a -> "quality_filmgrain_light_4aee719a"
            R.raw.quality_anime4k_4c53ec2e -> "quality_anime4k_4c53ec2e"
            R.raw.quality_anime4k_denoise_1a45ad3a -> "quality_anime4k_denoise_1a45ad3a"
            R.raw.quality_anime4k_m_9b8e956d -> "quality_anime4k_m_9b8e956d"
            R.raw.quality_anime4k_denoise_m_967804d7 -> "quality_anime4k_denoise_m_967804d7"
            R.raw.quality_fsrcnnx8_e800dbc5 -> "quality_fsrcnnx8_e800dbc5"
            R.raw.quality_fsrcnnx16_d5a24a27 -> "quality_fsrcnnx16_d5a24a27"
            R.raw.quality_artcnn16_03d0b3d3 -> "quality_artcnn16_03d0b3d3"
            R.raw.quality_artcnn32_f773bce6 -> "quality_artcnn32_f773bce6"
            R.raw.quality_artcnn16_ds_57df650f -> "quality_artcnn16_ds_57df650f"
            R.raw.quality_artcnn16_dn_047f33cd -> "quality_artcnn16_dn_047f33cd"
            R.raw.quality_artcnn32_ds_a04c9cba -> "quality_artcnn32_ds_a04c9cba"
            R.raw.quality_artcnn32_dn_6b51a6f7 -> "quality_artcnn32_dn_6b51a6f7"
            R.raw.quality_cunny_fast_ds_86681e39 -> "quality_cunny_fast_ds_86681e39"
            R.raw.quality_cunny_faster_ds_bdb1fc57 -> "quality_cunny_faster_ds_bdb1fc57"
            R.raw.quality_cunny_fast_soft_7f5077eb -> "quality_cunny_fast_soft_7f5077eb"
            R.raw.quality_cunny_faster_soft_6166d08a -> "quality_cunny_faster_soft_6166d08a"
            R.raw.quality_cunny_veryfast_soft_9c63e86e -> "quality_cunny_veryfast_soft_9c63e86e"
            R.raw.quality_nis_nvscaler_bac778ec -> "quality_nis_nvscaler_bac778ec"
            else -> requireNotNull(resourceName) { "Unknown test resource $resourceId" }
        }
        return File("src/main/res/raw/$name.glsl").readText()
    }

    private fun <T> onIo(work: () -> T): T {
        val executor = Executors.newSingleThreadExecutor { Thread(it, "mpv-shader-cache-test-io") }
        return try {
            executor.submit(Callable { work() }).get(10, TimeUnit.SECONDS)
        } finally {
            executor.shutdownNow()
        }
    }

    @Test fun capturedSdrAndHdrProfilesMaterializeAllCasStrengthsOnIo() {
        val ownerThread = Thread.currentThread()
        // Only this owner-side capture knows the source's transfer and range.
        val profiles = listOf(
            "bt.1886" to "limited", "gamma2.2" to "full",
            "pq" to "limited", "pq" to "full", "hlg" to "limited", "hlg" to "full",
        ).map { (transfer, range) -> requireNotNull(mpvCasTransferProfile(transfer, range)) }
        val requestedResources = mutableListOf<Int?>()
        val cache = MpvImageShaderCache(temporary.newFolder("shaders")) { resourceId, resourceName ->
            assertNotSame(ownerThread, Thread.currentThread())
            requestedResources += resourceId
            raw(resourceId, resourceName)
        }
        val files = onIo {
            profiles.flatMap { profile ->
                listOf("cas", "cas_light", "cas_medium").map { key ->
                    val shader = MPV_IMAGE_SHADERS.getValue(key)
                    val file = cache.materialize(shader, profile, gpuNextVulkan = true)
                    assertTrue(file.isFile)
                    // gpu-next files carry the RGB twin, kept apart from the OpenGL bytes.
                    assertEquals(shader.cacheFileName!!.removeSuffix(".glsl") + "_rgb_${profile.suffix}.glsl", file.name)
                    assertTrue(file.readText().contains("//!HOOK RGB"))
                    assertTrue("$key / ${profile.suffix}", mpvCasSourceValid(file.readText(), profile, shader.casBlend))
                    file
                }
            }
        }
        assertEquals(profiles.size * 3, files.toSet().size)
        assertEquals(profiles.flatMap { profile -> List(3) {
            if (profile.singlePassHdr) R.raw.quality_cas_hdr else R.raw.quality_cas_a945e104
        } }, requestedResources)
    }

    @Test fun ioUsesTheCapturedProfileWithoutReadingChangedPlayerMetadata() {
        val ownerThread = Thread.currentThread()
        var sourceTransfer = "pq"
        var sourceRange = "limited"
        var profileReads = 0
        fun readPlayerProfile(): MpvCasTransferProfile {
            check(Thread.currentThread() === ownerThread)
            profileReads++
            return requireNotNull(mpvCasTransferProfile(sourceTransfer, sourceRange))
        }
        val captured = readPlayerProfile()
        sourceTransfer = "hlg"
        sourceRange = "full"
        val cache = MpvImageShaderCache(temporary.newFolder("shaders"), ::raw)
        val shader = MPV_IMAGE_SHADERS.getValue("cas")
        val file = onIo { cache.materialize(shader, captured, gpuNextVulkan = false) }

        assertEquals(1, profileReads)
        assertTrue(mpvCasSourceValid(file.readText(), captured, null))
        assertFalse(mpvCasSourceValid(file.readText(), mpvCasTransferProfile(sourceTransfer, sourceRange)!!, null))
    }

    @Test fun missingOrUnknownTransferIsRejectedBeforeReadingResourceBytes() {
        val directory = temporary.newFolder("shaders")
        var resourceReads = 0
        val cache = MpvImageShaderCache(directory) { id, name -> resourceReads++; raw(id, name) }
        for (key in listOf("cas", "cas_light", "cas_medium")) {
            for (profile in listOf(null, mpvCasTransferProfile("unknown"))) {
                val error = assertThrows(IllegalArgumentException::class.java) {
                    cache.materialize(MPV_IMAGE_SHADERS.getValue(key), profile, gpuNextVulkan = false)
                }
                assertTrue(error.message!!.contains("captured transfer profile"))
            }
        }
        assertEquals(0, resourceReads)
        assertTrue(directory.listFiles()!!.isEmpty())
    }

    @Test fun adaptiveNeedsNoTransferProfileAndNeverUsesTheHdrCasSource() {
        val shader = MPV_IMAGE_SHADERS.getValue("adaptive")
        val cache = MpvImageShaderCache(temporary.newFolder("shaders")) { id, name ->
            assertEquals(R.raw.quality_adaptive_44e81f12, id)
            raw(id, name)
        }
        onIo {
            for (profile in listOf(null, mpvCasTransferProfile("pq", "full"))) {
                val file = cache.materialize(shader, profile, gpuNextVulkan = false)
                assertEquals(shader.fileName, file.name)
                assertEquals(raw(shader.resourceId, shader.resourceName), file.readText())
            }
        }
    }

    @Test fun aSharedHdrProfileOnlyAffectsTheCasShaderInAMixedChain() {
        val profile = mpvCasTransferProfile("pq", "full")!!
        val ravu = MPV_IMAGE_SHADERS.getValue("ravu_lite_r2")
        val cas = MPV_IMAGE_SHADERS.getValue("cas_medium")
        val grain = MPV_IMAGE_SHADERS.getValue("filmgrain_light_output")
        val requestedResources = mutableListOf<Int?>()
        val cache = MpvImageShaderCache(temporary.newFolder("shaders")) { id, name ->
            requestedResources += id
            raw(id, name)
        }
        val files = onIo {
            listOf(ravu, cas, grain).map { cache.materialize(it, profile, gpuNextVulkan = true) }
        }

        assertEquals(listOf(ravu.resourceId, R.raw.quality_cas_hdr, grain.resourceId), requestedResources)
        assertEquals(listOf("quality_ravu_lite_r2_cbbabe0a_rgb.glsl", "quality_cas_939ed74a_b80_rgb_pq1p_full.glsl", grain.cacheFileName), files.map { it.name })
        assertEquals(mpvRgbLumaWrappedSource(raw(ravu.resourceId, ravu.resourceName), ravu.fileName), files[0].readText())
        assertTrue(mpvCasSourceValid(files[1].readText(), profile, cas.casBlend))
        assertEquals(mpvOutputGrainSource(raw(grain.resourceId, grain.resourceName)), files[2].readText())
    }

    @Test fun cachedCasWithTheWrongRangeIsReplacedWithoutChangingItsPath() {
        val cache = MpvImageShaderCache(temporary.newFolder("shaders"), ::raw)
        val shader = MPV_IMAGE_SHADERS.getValue("cas_light")
        val limited = mpvCasTransferProfile("pq", "limited")!!
        val full = mpvCasTransferProfile("pq", "full")!!
        val file = cache.materialize(shader, limited, gpuNextVulkan = true)
        val correctSource = file.readText()
        file.writeText(cache.materialize(shader, full, gpuNextVulkan = true).readText())
        assertFalse(mpvCasSourceValid(file.readText(), limited, shader.casBlend))

        val repaired = cache.materialize(shader, limited, gpuNextVulkan = true)
        assertEquals(file, repaired)
        assertEquals(correctSource, repaired.readText())
        assertTrue(mpvCasSourceValid(repaired.readText(), limited, shader.casBlend))
    }

    @Test fun unchangedCacheIsKeptButAnUpdatedBundledShaderReplacesIt() {
        val shader = MPV_IMAGE_SHADERS.getValue("cas")
        val profile = mpvCasTransferProfile("bt.1886")!!
        var bundledSource = raw(shader.resourceId, shader.resourceName)
        val cache = MpvImageShaderCache(temporary.newFolder("shaders")) { _, _ -> bundledSource }
        val file = cache.materialize(shader, profile, gpuNextVulkan = false)
        val markerTime = 1_600_000_000_000L
        assertTrue(file.setLastModified(markerTime))
        assertEquals(file, cache.materialize(shader, profile, gpuNextVulkan = false))
        assertEquals(markerTime, file.lastModified())

        bundledSource += "\n// Updated bundled shader revision.\n"
        assertEquals(file, cache.materialize(shader, profile, gpuNextVulkan = false))
        // The original passes stay first and byte-identical; the RGB twin follows.
        assertTrue(file.readText().startsWith(bundledSource))
        assertTrue(file.readText().contains("//!HOOK RGB"))
    }

    @Test fun oldAnime4kCacheIsUpgradedForBothGpuModesWithoutChangingItsPath() {
        for (gpuNextVulkan in listOf(false, true)) {
            val directory = temporary.newFolder("anime-$gpuNextVulkan")
            val cache = MpvImageShaderCache(directory, ::raw)
            for (key in listOf("anime4k", "anime4k_denoise", "anime4k_m", "anime4k_denoise_m")) {
                val shader = MPV_IMAGE_SHADERS.getValue(key)
                val original = raw(shader.resourceId, shader.resourceName)
                val oldFile = File(directory, shader.fileName).apply { writeText(original) }

                val upgraded = cache.materialize(shader, null, gpuNextVulkan)
                assertEquals(oldFile, upgraded)
                assertNotEquals(original, upgraded.readText())
                assertEquals(anime4kGlesSource(original), upgraded.readText())
                val markerTime = 1_600_000_000_000L
                assertTrue(upgraded.setLastModified(markerTime))
                assertEquals(upgraded, cache.materialize(shader, null, gpuNextVulkan))
                assertEquals(markerTime, upgraded.lastModified())
            }
            assertFalse(directory.listFiles()!!.any { it.name.endsWith(".pending") })
        }
    }

    @Test fun fsrcnnxCacheUsesPortableAggregationInBothGpuModes() {
        for (gpuNextVulkan in listOf(false, true)) {
            val directory = temporary.newFolder("fsrcnnx-$gpuNextVulkan")
            val cache = MpvImageShaderCache(directory, ::raw)
            for (key in listOf("fsrcnnx8", "fsrcnnx16")) {
                val shader = MPV_IMAGE_SHADERS.getValue(key)
                val original = raw(shader.resourceId, shader.resourceName)
                val oldFile = File(directory, shader.fileName).apply { writeText(original) }
                val upgraded = cache.materialize(shader, null, gpuNextVulkan)
                assertNotEquals(original, upgraded.readText())
                // Both renderers get the portable hooks plus the RGB twin (OpenGL zero-copy is RGB too).
                assertNotEquals(oldFile, upgraded)
                assertEquals(shader.fileName.removeSuffix(".glsl") + "_rgb.glsl", upgraded.name)
                assertEquals(mpvRgbLumaWrappedSource(fsrcnnxGlesSource(original), shader.fileName), upgraded.readText())
            }
        }
    }

    @Test fun mismatchedBundledProfileIsRejectedAndItsStagingFileIsRemoved() {
        val directory = temporary.newFolder("shaders")
        val shader = MPV_IMAGE_SHADERS.getValue("cas")
        val cache = MpvImageShaderCache(directory) { id, name ->
            raw(id, name).replace("#define SOURCE_TRC 4", "#define SOURCE_TRC 99")
        }
        assertThrows(IllegalStateException::class.java) {
            cache.materialize(shader, mpvCasTransferProfile("bt.1886"), gpuNextVulkan = false)
        }
        assertTrue(directory.listFiles()!!.isEmpty())
    }

    @Test fun invalidBundledCasUpdateKeepsPreviouslyValidatedFile() {
        val shader = MPV_IMAGE_SHADERS.getValue("cas")
        val profile = mpvCasTransferProfile("bt.1886")!!
        var bundled = raw(shader.resourceId, shader.resourceName)
        val directory = temporary.newFolder("preserved")
        val cache = MpvImageShaderCache(directory) { _, _ -> bundled }
        val file = cache.materialize(shader, profile, gpuNextVulkan = false)
        val previous = file.readText()
        bundled = bundled.replace("#define SOURCE_TRC 4", "#define SOURCE_TRC 99")
        assertThrows(IllegalStateException::class.java) { cache.materialize(shader, profile, gpuNextVulkan = false) }
        assertEquals(previous, file.readText())
        assertFalse(directory.listFiles()!!.any { it.name.endsWith(".pending") })
    }

    @Test fun computeKernelsKeepSeparateRepairedOpenGlAndUnchangedVulkanFiles() {
        val directory = temporary.newFolder("compute-shaders")
        val cache = MpvImageShaderCache(directory, ::raw)
        val shaders = MPV_IMAGE_SHADERS.values.filter { mpvOpenGlShaderAdapter(it) != null }
        assertEquals(12, shaders.size)
        for (shader in shaders) {
            val original = raw(shader.resourceId, shader.resourceName)
            val vulkan = cache.materialize(shader, null, gpuNextVulkan = true)
            // gpu-next: the unchanged network plus its RGB twin (original LUMA passes first, byte-identical).
            val vulkanSource = mpvRgbLumaWrappedSource(original, shader.fileName)
            assertEquals(shader.fileName.removeSuffix(".glsl") + "_rgb.glsl", vulkan.name)
            assertEquals(vulkanSource, vulkan.readText())
            assertTrue(vulkanSource.startsWith(original))

            // An old/partly upgraded install may still contain unadapted code in this variant.
            val staleOpenGl = File(directory, shader.fileName.removeSuffix(".glsl") + "_opengl_rgb.glsl")
                .apply { writeText(original) }
            val openGl = cache.materialize(shader, null, gpuNextVulkan = false)
            assertEquals(staleOpenGl, openGl)
            assertNotEquals(vulkan, openGl)
            assertNotEquals(original, openGl.readText())
            // The OpenGL repair of the network, then its RGB twin for OpenGL zero-copy.
            val openGlSource = mpvRgbLumaWrappedSource(mpvOpenGlShaderAdapter(shader)!!(original), shader.fileName)
            assertTrue(openGlSource.startsWith(mpvOpenGlShaderAdapter(shader)!!(original)))
            assertEquals(openGlSource, openGl.readText())
            assertEquals(vulkanSource, vulkan.readText())

            val markerTime = 1_600_000_000_000L
            assertTrue(openGl.setLastModified(markerTime))
            assertEquals(openGl, cache.materialize(shader, null, gpuNextVulkan = false))
            assertEquals(markerTime, openGl.lastModified())
            assertEquals(vulkan, cache.materialize(shader, null, gpuNextVulkan = true))
            assertEquals(vulkanSource, vulkan.readText())
        }
        assertFalse(directory.listFiles()!!.any { it.name.endsWith(".pending") })
    }

    @Test fun everyBundledComputeKernelDeclaresItsRequirement() {
        for ((key, shader) in MPV_IMAGE_SHADERS) {
            val resource = File("src/main/res/raw/${shader.fileName}")
            if (!resource.isFile) continue
            val compute = resource.readLines().any { it.startsWith("//!COMPUTE ") }
            assertEquals(key, compute, shader.requiresCompute)
        }
    }
}
