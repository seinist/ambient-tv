package com.ambient.tv.ui.player

import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class Media3HookBlockTest {
    @Test fun scannerMatchesOriginalLineOperations() {
        val random = Random(613)
        val lines = listOf("", " ", "//!", "//!DESC ", "//!DESC sample\u2003", "//!BIND X ",
            "//!SAVE y", "//!COMPUTE", "//!COMPUTE x", "//!BIND", " //!SAVE z",
            "vec4 hook() {", "\treturn vec4(1.0);", "}", "// comment", "αβ\u00a0",
            "//!BINDING x", "//!DESC\tq")
        repeat(2_000) {
            val source = buildString {
                repeat(random.nextInt(0, 40)) {
                    append(lines.random(random))
                    append(listOf("\n", "\r", "\r\n", "").random(random))
                }
            }
            val start = random.nextInt(source.length + 1)
            val end = random.nextInt(start, source.length + 1)
            val original = source.substring(start, end).lines()
            for (raw in listOf(false, true)) {
                val block = media3HookBlock(source, start, end, raw)
                assertEquals(original.first(), block.firstLine)
                assertEquals(original.firstOrNull { it.startsWith("//!DESC ") }
                    ?.removePrefix("//!DESC ")?.trim(), block.description)
                assertEquals(original.filter { it.startsWith("//!BIND ") }
                    .map { it.removePrefix("//!BIND ").trim() }, block.bindings)
                assertEquals(original.filter { it.startsWith("//!SAVE ") }
                    .map { if (raw) it else it.removePrefix("//!SAVE ").trim() }, block.saves)
                assertEquals(original.filterNot { it.startsWith("//!") }.joinToString("\n").trim(), block.body)
                assertEquals("//!COMPUTE" in original, block.hasCompute)
            }
        }
    }
}
