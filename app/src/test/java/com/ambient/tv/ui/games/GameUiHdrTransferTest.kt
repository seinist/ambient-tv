package com.ambient.tv.ui.games

import com.ambient.tv.ui.display.NativeUiHdrTransfer
import org.junit.Assert.*
import org.junit.Test

class GameUiHdrTransferTest {
    @Test fun fullscreenObservationCannotCrossSurfaceOrPresetGeneration() {
        val key = GameVulkanPresentationEvidence.Key(1, 2, 3)
        assertFalse(isCurrentGameHdrObservation(null, null))
        assertFalse(isCurrentGameHdrObservation(null, key))
        assertFalse(isCurrentGameHdrObservation(key, null))
        assertTrue(isCurrentGameHdrObservation(key, key.copy()))
        assertFalse(isCurrentGameHdrObservation(key, key.copy(generation = 2)))
        assertFalse(isCurrentGameHdrObservation(key, key.copy(surface = 3)))
        assertFalse(isCurrentGameHdrObservation(key, key.copy(preset = 4)))
    }

    @Test fun onlyConfirmedOutputCanEnableUiHdr() {
        assertNull(gameUiHdrTransfer(null, false))
        assertEquals(NativeUiHdrTransfer.PQ, gameUiHdrTransfer(null, true))
        for (gles in listOf(false, true)) {
            assertNull(gameUiHdrTransfer(GameVulkanTransferMode.SDR, gles))
            assertEquals(NativeUiHdrTransfer.PQ, gameUiHdrTransfer(GameVulkanTransferMode.PQ_BT2020, gles))
            assertEquals(NativeUiHdrTransfer.HLG, gameUiHdrTransfer(GameVulkanTransferMode.HLG_BT2020, gles))
            assertEquals(NativeUiHdrTransfer.SCRGB, gameUiHdrTransfer(GameVulkanTransferMode.SCRGB_LINEAR, gles))
        }
    }
}
