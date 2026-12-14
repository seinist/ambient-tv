package com.ambient.tv.ui.player.backend

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class MpvRgbShaderAdapterTest {
    private fun raw(shader: MpvShaderAsset): String =
        File("src/main/res/raw/${shader.resourceName ?: shader.fileName.substringBefore('.')}.${if (shader.nnedi3Preset != null) "hook" else "glsl"}")
            .takeIf { it.isFile }?.readText() ?: File("src/main/res/raw/${shader.fileName}").readText()

    private fun rgbPart(original: String, adapted: String): String {
        assertTrue("original passes stay first and byte-identical", adapted.startsWith(original))
        return adapted.removePrefix(original)
    }

    @Test fun everyLumaShaderGetsAnRgbTwinAndNoChromaOrRgbShaderDoes() {
        val twins = MPV_IMAGE_SHADERS.mapValues { (_, shader) -> mpvRgbTwin(shader, mpvCasTransferProfile("bt.1886")) }
        assertEquals(setOf("krig", "cfl", "cfl_lite"), MPV_IMAGE_SHADERS.filter { (key, shader) ->
            shader.requiresCopyBack && twins.getValue(key) == MpvRgbTwin.NONE }.keys)
        assertEquals(MpvRgbTwin.CAS, twins.getValue("cas"))
        assertEquals(MpvRgbTwin.CAS, twins.getValue("cas_light"))
        assertEquals(MpvRgbTwin.CAS_HDR, mpvRgbTwin(MPV_IMAGE_SHADERS.getValue("cas_medium"), mpvCasTransferProfile("pq")))
        assertEquals(MpvRgbTwin.GRAIN, twins.getValue("filmgrain_strong"))
        assertEquals(MpvRgbTwin.NONE, twins.getValue("filmgrain_light_output"))
        assertEquals(MpvRgbTwin.NONE, twins.getValue("anime4k"))
        assertEquals(MpvRgbTwin.NONE, twins.getValue("denoise_medium"))
        for (key in listOf("ravu_lite_r2", "ravu_zoom_r3", "nnedi3_nns16", "fsrcnnx16", "artcnn32_ds", "cunny_fast_soft_q", "nis", "fsr"))
            assertEquals(key, MpvRgbTwin.LUMA_WRAPPER, twins.getValue(key))
    }

    @Test fun wrappedNetworksRunUnchangedOnTheRgbStage() {
        val wrapped = MPV_IMAGE_SHADERS.filterValues { mpvRgbTwin(it, null) == MpvRgbTwin.LUMA_WRAPPER }
        assertEquals(28, wrapped.size)
        for ((key, shader) in wrapped) {
            val original = raw(shader)
            val adapted = mpvRgbTwinSource(shader, original, null)
            val rgb = rgbPart(original, adapted)
            val originalPasses = Regex("^//!HOOK LUMA$", RegexOption.MULTILINE).findAll(original).count()
            // source + luma + one twin per network pass + combine; textures are not duplicated.
            assertEquals(key, originalPasses + 3, Regex("^//!HOOK RGB$", RegexOption.MULTILINE).findAll(rgb).count())
            assertFalse(key, Regex("^//!HOOK LUMA$", RegexOption.MULTILINE).containsMatchIn(rgb))
            assertFalse(key, Regex("(?<![A-Za-z0-9_])LUMA(?![A-Za-z0-9])").containsMatchIn(rgb))
            assertFalse(key, rgb.contains("//!TEXTURE"))
            assertEquals(key, originalPasses + 3, Regex(Regex.escape(MPV_RGB_DESC_SUFFIX)).findAll(rgb).count())
            // Idempotent: a materialised file is never wrapped twice.
            assertEquals(key, adapted, mpvRgbTwinSource(shader, adapted, null))
        }
    }

    @Test fun noRgbHookWritesMoreComponentsThanTheRgbPlaneHas() {
        // mpv rejects such a hook ("overwrite RGB COMPONENTS ... max supported: 3") and skips it;
        // a skipped combine pass left only the luma in red on MediaTek TVs.
        for ((key, shader) in MPV_IMAGE_SHADERS) {
            if (mpvRgbTwin(shader, null) == MpvRgbTwin.NONE) continue
            val original = raw(shader)
            val rgb = rgbPart(original, mpvRgbTwinSource(shader, original, null))
            for (pass in rgb.split(Regex("(?m)^(?=//!HOOK )")).filter { it.startsWith("//!HOOK RGB") }) {
                if (pass.contains("//!SAVE ")) continue
                val components = Regex("(?m)^//!COMPONENTS (\\d+)$").find(pass)?.groupValues?.get(1)?.toInt() ?: continue
                assertTrue("$key: $components components on RGB", components <= 3)
            }
        }
    }

    @Test fun inactiveNetworkShrinksTheSaveAndSkipsTheRest() {
        val ravu = MPV_IMAGE_SHADERS.getValue("ravu_lite_r2")
        val rgb = rgbPart(raw(ravu), mpvRgbTwinSource(ravu, raw(ravu), null))
        // RAVU: both passes share one condition; it is evaluated once on the untouched source.
        val active = "HOOKED.w OUTPUT.w / 0.707106 < HOOKED.h OUTPUT.h / 0.707106 < * 0 >"
        assertTrue(rgb.contains("//!WIDTH HOOKED.w $active * 1 $active ! * +"))
        assertTrue(rgb.contains("//!WHEN $active"))
        assertTrue(rgb.contains("//!WHEN AMBIENT_RGB_QUALITY_RAVU_LITE_R2_CBBABE0A.w 1 >"))
        // NNEDI3 doubles each axis under its own condition: the adapter runs if either does.
        val nnedi = MPV_IMAGE_SHADERS.getValue("nnedi3_nns16")
        val nnediRgb = rgbPart(raw(nnedi), mpvRgbTwinSource(nnedi, raw(nnedi), null))
        assertTrue(nnediRgb.contains("//!WHEN HOOKED.h OUTPUT.h / 0.707106 < HOOKED.w OUTPUT.w / 0.707106 < + 0 >"))
    }

    @Test fun casTwinsSharpenLumaAndAddTheDifferenceToRgb() {
        val cas = MPV_IMAGE_SHADERS.getValue("cas_medium")
        val sdrProfile = mpvCasTransferProfile("bt.1886")!!
        val sdr = mpvShaderSourceFor(cas, File("src/main/res/raw/${cas.fileName}").readText(), sdrProfile, openGl = false)
        val sdrRgb = sdr.substringAfter("//!HOOK RGB")
        assertEquals(2, Regex("^//!HOOK RGB$", RegexOption.MULTILINE).findAll(sdr).count())
        assertTrue(sdr.contains("//!SAVE AMBIENT_CAS_LIN") && sdr.contains("//!BIND AMBIENT_CAS_LIN"))
        assertTrue(sdrRgb.contains("AMBIENT_CAS_LIN_texOff(") && sdrRgb.contains("ambient_rgb.rgb += vec3(pix.r - dot(ambient_rgb.rgb, $MPV_RGB_LUMA_709));"))
        // The blend and transfer of the LUMA pass carry over into the twin.
        assertEquals(2, Regex("#define CAS_BLEND $MPV_CAS_MEDIUM_BLEND").findAll(sdr).count())
        assertTrue(mpvCasSourceValid(sdr, sdrProfile, cas.casBlend))
        assertEquals(sdr, mpvRgbCasSource(sdr))

        val pq = mpvCasTransferProfile("pq")!!
        val hdr = mpvShaderSourceFor(cas, File("src/main/res/raw/$MPV_CAS_HDR_FILE").readText(), pq, openGl = false)
        val hdrRgb = hdr.substringAfter("//!HOOK RGB")
        assertEquals(1, Regex("^//!HOOK RGB$", RegexOption.MULTILINE).findAll(hdr).count())
        assertEquals(1, Regex("//!TEXTURE ").findAll(hdr).count())
        assertTrue(hdrRgb.contains("//!BIND CAS_HDR_PQ_LUT"))
        assertTrue(hdrRgb.contains("ambientCode(HOOKED_texOff(vec2(x, y)).rgb)") && hdrRgb.contains(MPV_RGB_LUMA_2020))
        assertTrue(hdrRgb.contains("pix.rgb += vec3((fromLinear(outL) - ec) / (compressRange(1.0) - compressRange(0.0)));"))
        assertTrue(mpvCasSourceValid(hdr, pq, cas.casBlend))
        // OpenGL zero-copy is one RGB plane as well: the same twins are appended there.
        assertEquals(hdr, mpvShaderSourceFor(cas, File("src/main/res/raw/$MPV_CAS_HDR_FILE").readText(), pq, openGl = true))
    }

    @Test fun lumaGrainTwinAddsTheSameNoiseToAllChannels() {
        val grain = MPV_IMAGE_SHADERS.getValue("filmgrain_medium")
        val source = File("src/main/res/raw/${grain.fileName}").readText()
        val rgb = rgbPart(source, mpvShaderSourceFor(grain, source, null, openGl = false))
        assertTrue(rgb.contains("//!HOOK RGB") && rgb.contains("color.rgb += vec3(INTENSITY * 2.0 * g * (255.0 / 219.0));"))
        assertFalse(rgb.contains("color.x +="))
    }

    @Test fun chromaShadersStayUntouched() {
        for (key in listOf("krig", "cfl", "cfl_lite")) {
            val shader = MPV_IMAGE_SHADERS.getValue(key)
            val source = File("src/main/res/raw/${shader.fileName}").readText()
            assertFalse(key, mpvShaderSourceFor(shader, source, null, openGl = false).contains("//!HOOK RGB"))
        }
    }
}
