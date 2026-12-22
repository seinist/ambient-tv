package com.ambient.tv.games

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GameCoreCompatibilityTest {
    @Test fun melonDsDrawsWithOpenGlEsAndSoftwareStaysAChoice() {
        val core = GameSystems.byId("nds")!!.core("melondsds")!!
        assertTrue(core.hardware)
        assertFalse(core.supportsVulkan)
        // Nothing pins the option, so the panels offer it.
        assertTrue(core.glOptions.isEmpty() && core.vulkanOptions.isEmpty())
        fun mode(settings: GameSettingsState, game: String? = null) =
            settings.effectiveCoreOptions(core, game)["melonds_render_mode"]
        assertEquals("opengl", mode(GameSettingsState()))
        assertEquals("software", mode(GameSettingsState().withCoreOption(core, "melonds_render_mode", "software")))
        assertEquals("software", mode(GameSettingsState().withGameCoreOption(core, "game", "melonds_render_mode", "software"), "game"))
    }

    /** The core's own default is a real choice when the app starts the core with another value. */
    @Test fun coreOptionsCountFromTheValueTheAppStartsWith() {
        val plain = GameCoreOption.parse("mode", "Mode; software|opengl", null, "opengl")!!
        assertEquals("opengl" to "opengl", plain.value to plain.default)
        assertEquals("software", GameCoreOption.parse("mode", "Mode; software|opengl", "software", "opengl")!!.value)
        val meta = """{"title":"Mode","default":"software","values":[{"value":"software"},{"value":"opengl"}]}"""
        val option = GameCoreOption.parse("mode", meta, null, "opengl")!!
        assertEquals("opengl" to "opengl", option.value to option.default)
        assertEquals("software", GameCoreOption.parse("mode", meta, null)!!.default)
        // A value this core version does not know leaves the core's default alone.
        assertEquals("software", GameCoreOption.parse("mode", meta, null, "vulkan")!!.default)
        assertEquals("software", GameCoreOption.parse("mode", "Mode; software|opengl", null, "vulkan")!!.default)
    }

    @Test fun presentationPreferenceIsIndependentOfCoreAndTransport() {
        val ds = GameSystems.byId("nds")!!.core("noods")!!
        val n64 = GameSystems.byId("n64")!!.core("mupen64plus_next_gles3")!!
        val compatible = GameSettingsState().withFrameTransportMode("0")
        assertFalse(compatible.softwareNativePresentation(ds, true))
        val native = compatible.withPresentationRenderer(ds, GamePresentationRenderer.VULKAN)
        assertEquals(GamePresentationRenderer.VULKAN, native.presentationRenderer(ds))
        assertEquals(GamePresentationRenderer.AUTO, native.presentationRenderer(n64))
        assertFalse(native.vulkan(ds))
        assertFalse(native.softwareFramebufferEnabled)
        assertEquals(true, native.softwareNativePresentation(ds, true))
        assertFalse(native.softwareNativePresentation(ds, false))
        val gles = native.withFrameTransportMode("1").withPresentationRenderer(ds, GamePresentationRenderer.GLES)
        assertFalse(gles.softwareNativePresentation(ds, true))
        val independent = native.withVulkan(n64, true).withPresentationRenderer(n64, GamePresentationRenderer.GLES)
        assertEquals(true, independent.vulkan(n64))
        assertEquals(GamePresentationRenderer.GLES, independent.presentationRenderer(n64))
        assertFalse(independent.glesNativePresentation(n64, false, true))
        val glesToVulkan = compatible.withPresentationRenderer(n64, GamePresentationRenderer.VULKAN)
        assertFalse(glesToVulkan.vulkan(n64))
        assertEquals(true, glesToVulkan.glesNativePresentation(n64, false, true))
        assertFalse(glesToVulkan.glesNativePresentation(n64, true, true))
        assertFalse(glesToVulkan.glesNativePresentation(n64, false, false))
        for (core in GameSystems.all.flatMap { it.cores }.distinctBy { it.id }) {
            val choice = compatible.withPresentationRenderer(core, GamePresentationRenderer.VULKAN)
            if (core.hardware) {
                assertEquals(core.id, true, choice.glesNativePresentation(core, false, true))
            } else {
                assertEquals(core.id, true, choice.softwareNativePresentation(core, true))
            }
        }
        assertEquals(GameHdrToneMap.PQ, native.withHdrToneMap(ds, GameHdrToneMap.PQ).hdrToneMap(ds))
        assertEquals(GameHdrToneMap.OFF, gles.withHdrToneMap(ds, GameHdrToneMap.PQ).hdrToneMap(ds))
        assertEquals(GameHdrToneMap.HLG, native.withHdrToneMap(ds, GameHdrToneMap.HLG).hdrToneMap(ds))
        assertEquals(GameHdrToneMap.OFF, gles.withHdrToneMap(ds, GameHdrToneMap.HLG).hdrToneMap(ds))
        assertEquals(GamePresentationRenderer.AUTO,
            native.withPresentationRenderer(ds, GamePresentationRenderer.AUTO).presentationRenderer(ds))
    }

    @Test fun automaticTransportSharesSoftwareFramebuffersWithoutSwitchingPresentation() {
        val ds = GameSystems.byId("nds")!!.core("noods")!!
        val auto = GameSettingsState()
        assertEquals("auto", auto.frameTransportMode)
        assertTrue(auto.softwareFramebufferEnabled)
        assertTrue(auto.directBridge)
        // Native Vulkan presentation for software cores stays an explicit "Direkt bevorzugen".
        assertFalse(auto.softwareNativePresentation(ds, true))
        val prefer = auto.withFrameTransportMode("1")
        assertTrue(prefer.softwareFramebufferEnabled)
        assertTrue(prefer.softwareNativePresentation(ds, true))
        val compatible = auto.withFrameTransportMode("0")
        assertFalse(compatible.softwareFramebufferEnabled)
        assertFalse(compatible.directBridge)
    }
}
