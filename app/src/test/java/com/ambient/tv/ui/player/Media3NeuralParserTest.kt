package com.ambient.tv.ui.player

import org.junit.Assert.*
import org.junit.Test

class Media3NeuralParserTest {
    private fun model(key: String, separator: String): String = buildString {
        val count = if (key in MEDIA3_ARTCNN_SCALERS) 8 else 4
        for (i in 0 until count) {
            fun line(value: String) { append(value); append(separator) }
            line("//!DESC pass $i")
            line("//!HOOK LUMA")
            line("//!BIND ${if (i == 0) "LUMA" else "T${i - 1}"}")
            if (i != count - 1) line("//!SAVE T$i")
            line("//!COMPUTE 8 8 4 4")
            line("//!WIDTH LUMA.w 2.0 *")
            line("//!HEIGHT LUMA.h 2 *")
            if (key in MEDIA3_CUNNY_QUANTIZED_SCALERS) {
                line("#extension GL_EXT_spirv_intrinsics : require")
                line("spirv_instruction")
            }
            line("void hook() {")
            line("    // body $i")
            line("}")
        }
    }

    @Test fun allSupportedKeysPreserveMetadataAndBodyAcrossLineEndings() {
        for (key in MEDIA3_NEURAL_COMPUTE_SCALERS) for (separator in listOf("\n", "\r\n", "\r")) {
            val source = model(key, separator)
            val passes = checkNotNull(media3ComputePasses(key, source))
            assertEquals(if (key in MEDIA3_ARTCNN_SCALERS) 8 else 4, passes.size)
            passes.forEachIndexed { i, pass ->
                assertEquals("pass $i", pass.description)
                assertEquals(listOf(if (i == 0) "LUMA" else "T${i - 1}"), pass.bindings)
                assertEquals(if (i == passes.lastIndex) null else "T$i", pass.save)
                assertEquals(listOf(8, 8, 4, 4, 2, 2), listOf(pass.tileWidth, pass.tileHeight,
                    pass.localWidth, pass.localHeight, pass.widthMultiplier, pass.heightMultiplier))
                val prefix = if (key in MEDIA3_CUNNY_QUANTIZED_SCALERS)
                    "#extension GL_EXT_spirv_intrinsics : require\nspirv_instruction\n" else ""
                assertEquals(prefix + "void hook() {\n    // body $i\n}", pass.source)
            }
        }
    }

    @Test fun computeMetadataIsOptInAndFirstDirectiveWinsEvenWhenEmpty() {
        val text = "//!DESC first\r\n//!COMPUTE \n//!COMPUTE 8 8 4 4\r//!WIDTH \n//!WIDTH LUMA.w\n" +
            "//!HEIGHT LUMA.h 2 *\n//!HEIGHT LUMA.h\n//!HOOK LUMA \n//!COMPUTE\nvoid hook() {}"
        val plain = media3HookBlock(text, 0, text.length)
        val enhanced = media3HookBlock(text, 0, text.length, readComputeMetadata = true)
        assertNull(plain.computeMetadata)
        assertEquals(plain.body, enhanced.body)
        assertTrue(enhanced.hasCompute)
        val metadata = checkNotNull(enhanced.computeMetadata)
        assertEquals("", metadata.compute)
        assertEquals("", metadata.width)
        assertEquals("LUMA.h 2 *", metadata.height)
        assertFalse(metadata.hasLumaHook)
    }

    @Test fun malformedMetadataRetainsPriorAdmissionAndFirstMatchSemantics() {
        val key = "artcnn16"
        val original = model(key, "\n")
        val expected = checkNotNull(media3ComputePasses(key, original))
        for ((from, to) in listOf(
            "//!COMPUTE 8 8 4 4" to "//!COMPUTE \n//!COMPUTE 8 8 4 4",
            "//!COMPUTE 8 8 4 4" to "//!COMPUTE 8 8 64 64",
            "//!WIDTH LUMA.w 2.0 *" to "//!WIDTH \n//!WIDTH LUMA.w 2 *",
            "//!HEIGHT LUMA.h 2 *" to "//!HEIGHT LUMA.h 3 *",
            "//!HOOK LUMA" to "//!HOOK LUMA ",
            "//!BIND LUMA" to "//!BIND UNKNOWN",
            "void hook() {" to "#version 310 es\nvoid hook() {",
        )) assertNull(media3ComputePasses(key, original.replaceFirst(from, to)))
        assertEquals(expected, media3ComputePasses(key, original.replaceFirst(
            "//!COMPUTE 8 8 4 4", "//!COMPUTE 8 ignored 8 4 4\n//!COMPUTE 0 0 0 0")))
        assertEquals(expected, media3ComputePasses(key, original.replaceFirst(
            "//!WIDTH LUMA.w 2.0 *", "//!WIDTH LUMA.w 2.0 *\n//!WIDTH invalid")))
        assertNull(media3ComputePasses("unknown", original))
        assertNull(media3ComputePasses("cunny_fast_soft_q", model("cunny_fast_soft", "\n")))
    }
}
