package com.ambient.tv.ui.player

/**
 * Driver workarounds, not a generic low-end/32-bit restriction. NVIDIA Shield
 * Android 11's effect sink can wedge NVIDIA GL (RenderThread waits in libnvglsi). TPV PH1M_WW_9972
 * Android 14 32-bit: enabling the effect sink during SDR playback was followed by
 * no progress and both surface-detach and release timeouts (build 710). Keep the
 * configured effects intact and use MediaCodec's direct output until this
 * firmware is validated with the GPU sink. Other models/OS/64-bit stay eligible.
 */
internal fun media3GpuEffectsSupported(
    manufacturer: String,
    sdk: Int,
    device: String = "",
    is64Bit: Boolean = true,
): Boolean =
    !(manufacturer.equals("NVIDIA", ignoreCase = true) && sdk <= 30) &&
        !philipsTa1AffectedGpuFirmware(manufacturer, sdk, device, is64Bit)

internal fun philipsTa1AffectedGpuFirmware(
    manufacturer: String, sdk: Int, device: String, is64Bit: Boolean,
): Boolean = manufacturer.equals("TPV", ignoreCase = true) && sdk == 34 &&
    device.equals("PH1M_WW_9972", ignoreCase = true) && !is64Bit

/** Media3 reports this distinct stuck-playing timeout, not a network or release timeout. */
internal fun media3NoProgressTimeout(error: Throwable?): Boolean =
    generateSequence(error) { it.cause }.any {
        it.message?.let { message ->
            message.startsWith("Player stuck playing with no progress for ") && message.endsWith(" ms")
        } == true
    }
