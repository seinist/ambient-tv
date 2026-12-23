package com.ambient.tv.games

import org.junit.Assert.assertEquals
import org.junit.Test

class EnginePackSummaryTest {
    @Test
    fun `summary names each data directory with its packs`() {
        val summary = enginePackSummary(listOf(
            "baseq3/pak2.pk3", "baseq3/pak1.pk3", "baseq3/default.cfg", "missionpack/pak0.pk3",
            "baseq3/maps/extra.pk3",
        ))
        assertEquals("baseq3[pak1 pak2],missionpack[pak0]", summary)
    }

    @Test
    fun `summary is bounded and says when nothing was found`() {
        assertEquals("none", enginePackSummary(listOf("baseq2/maps.lst")))
        val many = (0 until 20).map { "id1/pak$it.pak" }
        val summary = enginePackSummary(many)
        assert(summary.endsWith("+8]")) { summary }
    }
}
