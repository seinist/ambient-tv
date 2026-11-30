package com.ambient.tv.ui.games

/**
 * Atomic Libretro SET_PIXEL_FORMAT outcome from the pinned native frontend.
 *
 * A core option or 10-bit VkImage is insufficient evidence by itself. An HDR10
 * source is accepted only when the *core itself* requested the packed PQ format
 * and the frontend acknowledged that request. This says nothing about whether
 * the TV currently receives an HDR signal; that is separately checked by WSI.
 */
internal data class GameCoreHdrPixelHandshake(val bits: Int = 0) {
    val hdr10Requested: Boolean get() = bits and 1 != 0
    val hdr10Accepted: Boolean get() = bits and 3 == 3
    val scrgbRequested: Boolean get() = bits and 4 != 0
    val scrgbAccepted: Boolean get() = bits and 12 == 12
    val hlgRequested: Boolean get() = bits and 16 != 0
    val hlgAccepted: Boolean get() = bits and 48 == 48

    // Match the native per-frame contract: even an orphan acceptance bit
    // invalidates another format's otherwise complete request/acceptance pair.
    val acceptedTransfer: GameVulkanTransferMode? get() = when (bits and 42) {
        2 -> GameVulkanTransferMode.PQ_BT2020.takeIf { hdr10Accepted }
        8 -> GameVulkanTransferMode.SCRGB_LINEAR.takeIf { scrgbAccepted }
        32 -> GameVulkanTransferMode.HLG_BT2020.takeIf { hlgAccepted }
        else -> null
    }
    val invalidAcceptance: Boolean get() = bits and 42 != 0 && acceptedTransfer == null

    val description: String get() = when {
        invalidAcceptance -> "Inconsistent core HDR pixel-format handshake"
        acceptedTransfer == GameVulkanTransferMode.SCRGB_LINEAR -> "scRGB FP16 core pixel format accepted"
        acceptedTransfer == GameVulkanTransferMode.HLG_BT2020 -> "HLG packed software core pixel format accepted"
        acceptedTransfer == GameVulkanTransferMode.PQ_BT2020 -> "HDR10/PQ core pixel format accepted"
        hdr10Requested -> "HDR10/PQ core pixel format rejected"
        scrgbRequested -> "scRGB FP16 core pixel format rejected"
        hlgRequested -> "HLG packed software core pixel format rejected"
        else -> "No verified core HDR pixel-format handshake"
    }
}
