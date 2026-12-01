package com.ambient.tv.ui.games

import com.ambient.tv.ui.gamepad.retro.RetroPadButton
import org.junit.Assert.assertEquals
import org.junit.Test

class GameTouchVariantSelectionTest {
    @Test fun fixedAndExplicitVariantsDoNotReadDescriptors() {
        val noScan = object : Map<RetroPadButton, String> by emptyMap() {
            override val values: Collection<String>
                get() = error("Unexpected descriptor scan")
        }
        for (system in listOf("pokemini", "intellivision", "quake2", "odyssey2", "snes", "unknown")) {
            assertEquals("auto", gameTouchVariant(system, "auto", "rom.zip", noScan))
            assertEquals("", gameTouchVariant(system, "", actions = noScan))
        }
        assertEquals("sms", gameTouchVariant("megadrive", "auto", "game.SMS", noScan))
        assertEquals("sms", gameTouchVariant("megadrive", "", "game.SG", noScan))
        assertEquals("gg", gameTouchVariant("megadrive", "auto", "game.GG", noScan))
        assertEquals("retropad", gameTouchVariant("doom", "retropad", actions = noScan))
        assertEquals("classic-alt", gameTouchVariant("quake", "classic-alt", actions = noScan))
        assertEquals("auto", gameTouchVariant(null, "auto", actions = noScan))
    }

    @Test fun slotSpecificSelectorsReadOnlyTheirRelevantButtons() {
        val slots = mapOf(RetroPadButton.R2 to "FiRe", RetroPadButton.B to "Look Down")
        val noScan = object : Map<RetroPadButton, String> by slots {
            override val values: Collection<String>
                get() = error("Unexpected descriptor scan")
        }
        assertEquals("flightstick", gameTouchVariant("3do", "auto", actions = noScan))
        assertEquals("classic-alt", gameTouchVariant("quake", "auto", actions = noScan))
    }

    @Test fun descriptorChangesAndFilenameChangesStillSelectFreshVariants() {
        val three = mapOf(RetroPadButton.B to "B")
        val six = three + (RetroPadButton.SELECT to "MoDe")
        assertEquals("md3", gameTouchVariant("megadrive", "auto", "game.md", three))
        assertEquals("md6", gameTouchVariant("megadrive", "auto", "game.md", six))
        assertEquals("gg", gameTouchVariant("megadrive", "auto", "game.gg", six))
        assertEquals("md3", gameTouchVariant("megadrive", "auto", "game.md", three))
        assertEquals("classicpro", gameTouchVariant("wii", "auto", actions =
            mapOf(RetroPadButton.L2 to "zl", RetroPadButton.R2 to "ZR")))
        assertEquals("classic", gameTouchVariant("wii", "auto", actions =
            mapOf(RetroPadButton.L to "zl", RetroPadButton.R to "ZR")))
    }
}
