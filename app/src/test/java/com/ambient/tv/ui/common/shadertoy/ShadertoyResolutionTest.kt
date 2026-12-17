package com.ambient.tv.ui.common.shadertoy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShadertoyResolutionTest {
    @Test
    fun `choices follow the display and the performance profile`() {
        assertEquals(listOf("auto", "360", "540", "720", "1080"), ShadertoyResolution.options(1080))
        assertEquals(listOf("auto", "360", "540", "720", "1080", "1440", "2160"), ShadertoyResolution.options(2160))
        assertEquals("1080", ShadertoyResolution.displayedKey("2160", 1080))
        assertEquals(720, ShadertoyResolution.maxLines("720", 2160, false))
        assertEquals(540, ShadertoyResolution.maxLines("1080", 2160, true))
        assertEquals(1080, ShadertoyResolution.maxLines("auto", 2160, false))
        assertEquals(1280 to 720, ShadertoyResolution.bufferSize(720, 1920, 1080, 1920, 1080))
        assertNull(ShadertoyResolution.bufferSize(720, 0, 0, 1920, 1080))
    }

    @Test
    fun `auto starts at 540, drops under load and does not climb back into a slow size`() {
        val memory = mutableMapOf<String, Int>()
        val auto = ShadertoyAdaptiveResolution(memory)
        assertEquals(540, auto.start("a", 1080))
        var now = 1_000L
        fun run(seconds: Int, period: Long): List<Int> {
            val changes = mutableListOf<Int>()
            repeat((seconds * 1_000_000_000L / period).toInt()) {
                now += period
                auto.observe(now, 60)?.let(changes::add)
            }
            return changes
        }
        // Smooth: climbs one step every four seconds.
        assertEquals(listOf(720), run(5, 16_666_667))
        // Too slow right after climbing: back down, and 540 becomes this shader's ceiling.
        val drops = run(2, 40_000_000)
        assertEquals(540, drops.first())
        val after = run(30, 16_666_667)
        assertEquals(true, (drops + after).all { it <= 540 })
        assertEquals(540, auto.lines)
        assertEquals(540, memory["a"])
        // The same shader starts where it settled.
        assertEquals(540, ShadertoyAdaptiveResolution(memory).start("a", 1080))
        assertEquals(360, ShadertoyAdaptiveResolution(memory).start("b", 360))
        // Unmeasured presets start by their cost class.
        assertEquals(720, ShadertoyAdaptiveResolution(memory).start("light", 1080, load = 1))
        assertEquals(360, ShadertoyAdaptiveResolution(memory).start("heavy", 1080, load = 4))
    }

    @Test
    fun `auto ignores a single pause but recovers from sustained sub four fps`() {
        val auto = ShadertoyAdaptiveResolution(mutableMapOf())
        assertEquals(540, auto.start("slow", 1080))
        var now = 1L
        assertNull(auto.observe(now, 60))
        fun frame(period: Long): Int? {
            now += period
            return auto.observe(now, 60)
        }
        assertNull(frame(5_000_000_000))
        repeat(30) { assertNull(frame(16_666_667)) }
        assertNull(frame(350_000_000))
        assertNull(frame(350_000_000))
        assertEquals(450, frame(350_000_000))
        repeat(3) { frame(350_000_000) }
        assertEquals(360, auto.lines)
    }
}
