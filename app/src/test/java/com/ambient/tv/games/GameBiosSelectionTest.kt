package com.ambient.tv.games

import org.junit.Assert.*
import org.junit.Test

class GameBiosSelectionTest {
    private val system = requireNotNull(GameSystems.byId("odyssey2"))
    private fun statuses(vararg installed: String) = system.bios.map { bios ->
        GameBiosStatus(system, bios, if (bios.file in installed) GameBiosState.PRESENT else GameBiosState.MISSING)
    }

    @Test fun o2emRequiresTheSelectedFirmwareNotAnyCompatibleDump() {
        for (bios in system.bios) {
            val options = mapOf("o2em_bios" to bios.file)
            assertNull(missingGameFirmware(system, "bin", system.core, statuses(bios.file), options))
            val others = system.bios.filterNot { it == bios }.map { it.file }.toTypedArray()
            assertEquals(bios, missingGameFirmware(system, "bin", system.core, statuses(*others), options))
        }
    }

    @Test fun unknownAndMissingOptionsFollowTheActualCoreDefault() {
        for (options in listOf(emptyMap(), mapOf("o2em_bios" to "invalid.bin"))) {
            assertEquals("o2rom.bin", missingGameFirmware(system, "bin", system.core, statuses("g7400.bin"), options)?.file)
            assertNull(missingGameFirmware(system, "bin", system.core, statuses("o2rom.bin"), options))
        }
    }

    @Test fun checksumMismatchDoesNotSatisfyTheSelectedFirmware() {
        val wrong = system.bios.map { GameBiosStatus(system, it, GameBiosState.OTHER_VERSION) }
        assertEquals("g7400.bin", missingGameFirmware(system, "bin", system.core, wrong,
            mapOf("o2em_bios" to "g7400.bin"))?.file)
    }

    @Test fun cartridgeConsoleStillRequiresItsOwnFirmware() {
        val coleco = requireNotNull(GameSystems.byId("colecovision"))
        val bios = coleco.bios.single()
        assertEquals(bios, missingGameFirmware(coleco, "cv", coleco.core, emptyList(), emptyMap()))
        assertNull(missingGameFirmware(coleco, "cv", coleco.core,
            listOf(GameBiosStatus(coleco, bios, GameBiosState.PRESENT)), emptyMap()))
    }
}
