package com.ambient.tv.ui.games

/**
 * Evidence of the source transfer, independent of the user's manual PQ/HLG request.
 *
 * A Vulkan VkFormat proves packing only. The opt-in Beetle PSX HW color-format
 * setting declares PQ/Rec.2020, but we accept it only when the core has
 * negotiated the HDR10 pixel format, the renderer is Vulkan and the *observed*
 * core image is packed 10-bit UNORM or Beetle's documented PQ-encoded FP16 fallback. This does not verify a TV HDR signal or
 * supply authored mastering metadata, MaxCLL or MaxFALL.
 *
 * scRGB requires the explicit experimental Vulkan FP16 handshake and the
 * observed FP16 image. Unknown/older cores are never inferred from bit depth.
 */
internal data class GameVulkanHdrSourceContract(
    val transfer: GameVulkanTransferMode? = null,
    val origin: String? = null,
    val primariesH273: Int = 0,
    val transferH273: Int = 0,
    val masteringMaxNits: Float? = null,
    val masteringMinNits: Float? = null,
    val maxCll: Float? = null,
    val maxFall: Float? = null,
) {
    fun supports(output: GameVulkanTransferMode): Boolean =
        output == GameVulkanTransferMode.SDR || transfer == output
}

internal object GameVulkanHdrSourceEvidence {
    /** Core option (key to value) that makes a core output HDR; only these cores offer HDR. */
    private val hdrOptions = mapOf("mednafen_psx_hw" to ("beetle_psx_hw_color_format" to "30bit_hdr"))

    fun hdrOption(coreId: String): Pair<String, String>? = hdrOptions[coreId]

    /**
     * Software cores negotiate an explicit signed RGBA16F CPU framebuffer ABI.
     * This permits trying scRGB output, not hiding GLES: each mapped AHB and
     * successful native WSI frame are separately checked before promotion.
     */
    fun observeSoftwareNegotiation(handshake: GameCoreHdrPixelHandshake): GameVulkanHdrSourceContract = when {
        handshake.scrgbAccepted && !handshake.hdr10Accepted && !handshake.hlgAccepted -> GameVulkanHdrSourceContract(
            transfer = GameVulkanTransferMode.SCRGB_LINEAR,
            origin = "Negotiated software RGBA16F framebuffer",
            primariesH273 = 1,
            transferH273 = 8,
        )
        handshake.hdr10Accepted && !handshake.scrgbAccepted && !handshake.hlgAccepted -> GameVulkanHdrSourceContract(
            transfer = GameVulkanTransferMode.PQ_BT2020,
            origin = "Negotiated software packed XRGB2101010 PQ framebuffer",
            primariesH273 = 9,
            transferH273 = 16,
        )
        handshake.hlgAccepted && !handshake.hdr10Accepted && !handshake.scrgbAccepted -> GameVulkanHdrSourceContract(
            transfer = GameVulkanTransferMode.HLG_BT2020,
            origin = "Negotiated software packed XRGB2101010 HLG framebuffer",
            primariesH273 = 9,
            transferH273 = 18,
        )
        else -> GameVulkanHdrSourceContract()
    }

    /** Only pinned *known* core option semantics; not a guess from bit depth. */
    fun observe(
        coreId: String,
        vulkan: Boolean,
        effectiveOptions: Map<String, String>,
        observedFormat: GameVulkanCoreSourceFormat,
        handshake: GameCoreHdrPixelHandshake = GameCoreHdrPixelHandshake(),
    ): GameVulkanHdrSourceContract {
        // Reject inconsistent acceptance bits before interpreting any image format.
        // Rejected requests may coexist with the one accepted format.
        if (listOf(handshake.hdr10Accepted, handshake.scrgbAccepted, handshake.hlgAccepted).count { it } > 1)
            return GameVulkanHdrSourceContract()
        if (vulkan && observedFormat.code == 97 && handshake.scrgbAccepted)
            return GameVulkanHdrSourceContract(
                transfer = GameVulkanTransferMode.SCRGB_LINEAR,
                origin = "Negotiated linear scRGB Vulkan FP16 source",
                primariesH273 = 1,
                transferH273 = 8,
            )
        // The core must explicitly request HDR10 via libretro and receive an
        // affirmative reply from the frontend. Format packing and a menu
        // option are only corroborating evidence, never the whole contract.
        if (!vulkan || !(observedFormat.tenBitPacked || observedFormat.code == 97) || !handshake.hdr10Accepted)
            return GameVulkanHdrSourceContract()
        if (coreId == "mednafen_psx_hw" &&
            effectiveOptions["beetle_psx_hw_renderer"] == "hardware_vk" &&
            effectiveOptions["beetle_psx_hw_color_format"] == "30bit_hdr"
        ) return GameVulkanHdrSourceContract(
            transfer = GameVulkanTransferMode.PQ_BT2020,
            origin = "Beetle PSX HW: negotiated HDR10 + 30bit_hdr option + observed packed/FP16 PQ source",
            primariesH273 = 9, // BT.2020, per core's explicit color-format contract
            transferH273 = 16, // SMPTE ST 2084, per core's explicit color-format contract
            // Authored source mastering values are not supplied by libretro: leave unknown.
        )
        return GameVulkanHdrSourceContract()
    }
}
