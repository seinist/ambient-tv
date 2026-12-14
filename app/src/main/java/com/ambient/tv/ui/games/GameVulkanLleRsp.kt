package com.ambient.tv.ui.games

/** N64 cores whose Vulkan renderer (ParaLLEl-RDP) requires the low-level RSP. */
internal val GAME_VULKAN_LLE_RSP_CORES = setOf("mupen64plus_next_gles3", "parallel_n64")

/**
 * ParaLLEl-RDP renders raw RDP command lists, which only a low-level (LLE) RSP produces; an HLE
 * RSP cannot feed it. Without a 64-bit process the RSP runs without its fast recompiler: on a
 * 32-bit Philips TA1 (Mali-G57) an N64 game then reached ~20 fps at 127 % CPU, against 60 fps at
 * ~70 % with GLideN64 (HLE, OpenGL ES). Such devices start these cores on OpenGL ES even when
 * Vulkan is selected; the saved choice is kept for 64-bit devices.
 */
internal fun gameVulkanNeedsLleRsp(coreId: String, process64Bit: Boolean): Boolean =
    !process64Bit && coreId in GAME_VULKAN_LLE_RSP_CORES
