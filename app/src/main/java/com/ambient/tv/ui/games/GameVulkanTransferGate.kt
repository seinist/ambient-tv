package com.ambient.tv.ui.games

import com.ambient.tv.games.GameHdrToneMap

/**
 * Transfer encoding of the *core's Vulkan image*. This is a manual declaration,
 * NOT automatic detection from a 10-bit Vulkan VkFormat, which tells us nothing
 * about PQ/HLG vs ordinary SDR. Wrong manual input must not be labeled verified.
 */
internal enum class GameVulkanTransferMode(val nativeCode: Int) {
    SDR(0),
    PQ_BT2020(1),
    HLG_BT2020(2),
    SCRGB_LINEAR(3);

    companion object {
        fun forInput(input: GameHdrToneMap): GameVulkanTransferMode = when (input) {
            GameHdrToneMap.OFF -> SDR
            GameHdrToneMap.PQ -> PQ_BT2020
            GameHdrToneMap.HLG -> HLG_BT2020
            GameHdrToneMap.SCRGB -> SCRGB_LINEAR
        }
    }
}

/** Prerequisites for even showing the experimental native output diagnostic. */
internal object GameVulkanTransferGate {
    /** Hardware core images require the independent UI provenance contract.
     * Software/GLES frontend Vulkan verifies the actual callback natively.
     * A delayed UI observation must not overwrite that per-frame evidence.
     */
    fun probeCoreSourceTransfer(
        vulkanCore: Boolean,
        confirmed: GameVulkanTransferMode?,
    ): Int? = if (vulkanCore) confirmed?.nativeCode ?: 0 else null

    enum class SourceTransition { NONE, REPROBE, RESET_PRESENTATION, DISABLE_DIAGNOSTIC }

    /** Source evidence changes can invalidate the hardware-core color contract
     * even if the requested output stays SDR. Software/GLES source validation
     * is native and per-frame, so do not reset WSI for those UI observations. */
    fun sourceTransition(
        diagnostic: Boolean,
        output: GameVulkanTransferMode,
        vulkanCore: Boolean,
        previous: GameVulkanTransferMode?,
        next: GameVulkanTransferMode?,
    ): SourceTransition = when {
        previous == next || !diagnostic -> SourceTransition.NONE
        output != GameVulkanTransferMode.SDR && next != output -> SourceTransition.DISABLE_DIAGNOSTIC
        probeCoreSourceTransfer(vulkanCore, previous) != probeCoreSourceTransfer(vulkanCore, next) ->
            SourceTransition.RESET_PRESENTATION
        else -> SourceTransition.REPROBE
    }

    /** Resolve at core initialization and keep this mode for its lifetime.
     * A live transport toggle cannot revoke a previously negotiated pixel ABI.
     * Software PQ/HLG need the native shader build and session output path;
     * software scRGB can also be converted by GLES without native output.
     */
    fun sessionInputMode(
        input: GameHdrToneMap,
        vulkanCore: Boolean,
        softwareCore: Boolean,
        softwareNativeOutput: Boolean,
    ): GameHdrToneMap = when {
        vulkanCore -> input
        softwareCore && (softwareNativeOutput || input == GameHdrToneMap.SCRGB) -> input
        else -> GameHdrToneMap.OFF
    }

    /** Keep the active input visible, but only offer changes that can be
     * negotiated on the next core start with the current settings.
     */
    fun softwareInputChoiceAvailable(
        choice: GameHdrToneMap,
        active: GameHdrToneMap,
        nextNativeOutput: Boolean,
        display: GameHdrDisplayCapabilities,
    ): Boolean = when (choice) {
        active, GameHdrToneMap.OFF, GameHdrToneMap.SCRGB -> true
        GameHdrToneMap.PQ -> nextNativeOutput && display.hdr10
        GameHdrToneMap.HLG -> nextNativeOutput && display.hlg
    }

    /**
     * Libretro cores can query a configured HDR presenter during retro_init, before
     * the Vulkan device/surface can be probed. This is NOT an active HDR signal
     * The native frontend checks the actual GLES version before accepting software FP16.
     * The v1 contract uses 1 for PQ and 2 for linear scRGB, not the native
     * WSI transfer codes. Internal mode 3 enables the experimental software HLG source (not a v1 output_mode). A configured mode is not proof of actual presentation.
     */
    fun configuredCoreOutputMode(
        input: GameHdrToneMap,
        display: GameHdrDisplayCapabilities,
        vulkanCore: Boolean,
        softwareCore: Boolean = false,
        softwareNativeOutput: Boolean = false,
    ): Int = when {
        input == GameHdrToneMap.SCRGB && (vulkanCore || softwareCore) -> 2
        (vulkanCore || (softwareCore && softwareNativeOutput)) && input == GameHdrToneMap.PQ && display.hdr10 -> 1
        softwareCore && !vulkanCore && softwareNativeOutput && input == GameHdrToneMap.HLG && display.hlg -> 3
        else -> 0
    }

    fun supported(
        transfer: GameVulkanTransferMode,
        display: GameHdrDisplayCapabilities,
        surface: GameVulkanSurfaceFormats,
    ): Boolean = when (transfer) {
        GameVulkanTransferMode.SDR -> surface.presentable && surface.sdr
        GameVulkanTransferMode.PQ_BT2020 ->
            display.hdr10 && surface.presentable && surface.hdr10Pq
        GameVulkanTransferMode.HLG_BT2020 ->
            display.hlg && surface.presentable && surface.hlg
        GameVulkanTransferMode.SCRGB_LINEAR ->
            (display.hdr10 || display.hlg) && surface.presentable && surface.scrgbFp16
    }

    fun frameConfirmed(
        transfer: GameVulkanTransferMode,
        native: GameVulkanSdrStatus,
    ): Boolean = native.phase == GameVulkanSdrStatus.Phase.PRESENTING &&
        native.presentingTransfer == transfer
}
