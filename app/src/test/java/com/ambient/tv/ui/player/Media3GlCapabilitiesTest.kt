package com.ambient.tv.ui.player

import org.junit.Assert.assertEquals
import org.junit.Test

class Media3GlCapabilitiesTest {
    @Test fun es3PoolAndCustomTargetSupportMatchActualExtensions() {
        for (version in listOf("OpenGL ES 3.0", "OpenGL ES 3.1 vendor", "OpenGL ES 3.2")) {
            for (extension in listOf("GL_EXT_color_buffer_half_float", "GL_EXT_color_buffer_float")) {
                assertEquals(Media3GlCapabilities(true, true, true),
                    media3GlCapabilities(version, "GL_EXT_other $extension GL_EXT_test"))
            }
            assertEquals(Media3GlCapabilities(true, false, false), media3GlCapabilities(version, ""))
        }
    }

    @Test fun es2RequiresBothHalfFloatTextureExtensionsAndRenderableColor() {
        val version = "OpenGL ES 2.0"
        val extensions = listOf("GL_EXT_color_buffer_half_float", "GL_OES_texture_half_float",
            "GL_OES_texture_half_float_linear")
        for (mask in 0 until 8) {
            val selected = extensions.filterIndexed { index, _ -> mask and (1 shl index) != 0 }
            assertEquals(Media3GlCapabilities(false, false, mask == 7),
                media3GlCapabilities(version, selected.joinToString(" ")))
        }
        assertEquals(Media3GlCapabilities(false, false, false),
            media3GlCapabilities(version, "GL_EXT_color_buffer_float GL_OES_texture_half_float GL_OES_texture_half_float_linear"))
    }

    @Test fun exactExtensionTokensAndIndependentContexts() {
        val version = "OpenGL ES 3.2"
        assertEquals(Media3GlCapabilities(true, true, true),
            media3GlCapabilities(version, "GL_EXT_color_buffer_float"))
        assertEquals(Media3GlCapabilities(true, false, false),
            media3GlCapabilities(version, "GL_EXT_color_buffer_float_invalid"))
        assertEquals(Media3GlCapabilities(false, false, false),
            media3GlCapabilities("", ""))
        assertEquals(Media3GlCapabilities(true, true, true),
            media3GlCapabilities(version, "GL_EXT_color_buffer_half_float"))
    }
}
