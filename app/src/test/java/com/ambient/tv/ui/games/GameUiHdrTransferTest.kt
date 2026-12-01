package com.ambient.tv.ui.games

import com.ambient.tv.ui.display.NativeUiHdrTransfer
import org.junit.Assert.*
import org.junit.Test

class GameUiHdrTransferTest {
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
