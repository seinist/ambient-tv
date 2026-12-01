package com.ambient.tv.ui.games

import com.ambient.tv.ui.display.NativeUiHdrTransfer

/** Only already-qualified producer transfers enter the UI HDR policy. */
internal fun gameUiHdrTransfer(
    fullscreen: GameVulkanTransferMode?,
    activeGlesPq: Boolean,
): NativeUiHdrTransfer? = when (fullscreen) {
    GameVulkanTransferMode.PQ_BT2020 -> NativeUiHdrTransfer.PQ
    GameVulkanTransferMode.HLG_BT2020 -> NativeUiHdrTransfer.HLG
    GameVulkanTransferMode.SCRGB_LINEAR -> NativeUiHdrTransfer.SCRGB
    GameVulkanTransferMode.SDR -> null
    null -> NativeUiHdrTransfer.PQ.takeIf { activeGlesPq }
}
