package com.ambient.tv.ui.games

/**
 * Actual, atomically reported native Vulkan → GLES transport.
 *
 * Unlike the requested core graphics mode, this describes an established frame transport.
 * Native bits: Vulkan path=1, FP16=2, FP16 requested=4, RGBA8 fallback=8.
 * Bit 256 means both AHB allocations are absent while the native source is retained.
 * 0 is deliberately treated as unknown/SDR rather than claiming HDR.
 */
internal data class GameVulkanFrameStatus(val bits: Int = 0) {
    val active: Boolean get() = bits and 1 != 0
    val primaryBridgeDeferred: Boolean get() =
        active && bits and (16 or 128 or 256) == (16 or 128 or 256)
    val hasAllocatedBridge: Boolean get() = active && !primaryBridgeDeferred
    val fp16: Boolean get() = active && bits and 2 != 0
    val fp16Requested: Boolean get() = active && bits and 4 != 0
    val rgba8Fallback: Boolean get() = active && !fp16 && bits and 8 != 0

    // Only accepted bridge submissions are reported; allocation is not evidence.
    // Includes normalization/bridge writes, not shader passes or display writes.
    val bridgeCopies: Int? get() = if (!active || bits and 16 == 0) null
        else if (bits and 128 != 0) 0 else if (bits and 32 != 0) 1 else 2

    val directNativeSource: Boolean get() = bridgeCopies != null && bits and 64 != 0

    fun badge(requestedVulkan: Boolean): String = when {
        !requestedVulkan -> "OpenGL ES"
        !active -> "Vulkan → GLES · pending"
        primaryBridgeDeferred -> if (fp16) "Vulkan · FP16 · zero-copy" else "Vulkan · zero-copy"
        fp16 -> "Vulkan → GLES · FP16"
        rgba8Fallback -> "Vulkan → GLES · RGBA8 fallback"
        else -> "Vulkan → GLES · RGBA8"
    }
}

/** One diagnostics line for a change of the Vulkan core frame or its transport. */
internal fun gameVulkanVideoStatusLogLine(coreId: String, status: GameVulkanFrameStatus, source: GameVulkanCoreSourceFormat): String =
    "Game Vulkan video core=$coreId transport=${status.badge(requestedVulkan = true)} bits=${status.bits}" +
        " core_frame=${if (source.known) source.label else "none"}"
