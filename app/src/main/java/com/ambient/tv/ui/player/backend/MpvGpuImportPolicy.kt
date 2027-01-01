package com.ambient.tv.ui.player.backend

/**
 * The Philips TA1 32-bit Android 14 firmware can wedge inside the MediaCodec
 * GPU-import path. Do not start it on this firmware, even for an explicitly
 * selected GPU renderer: copy-back can still use hardware decoding and the
 * configured effects. Direct MediaCodec and native Vulkan decoding do not
 * depend on this import.
 *
 * On other devices, honor the remembered format before opening the stream.
 * If the incoming format is not known (live, adaptive, transcoded), conservatively
 * avoid the import when there is a known hang; never first load the unsafe route.
 */
internal fun mpvMediaCodecGpuImportAllowed(
    affectedFirmware: Boolean,
    knownVideoCodec: String?,
    hangFormats: Set<String>,
): Boolean {
    if (affectedFirmware) return false
    if (hangFormats.isEmpty()) return true
    val normalized = knownVideoCodec?.trim()?.lowercase()
    val codec = when (normalized) {
        "h264", "avc", "avc1" -> "h264"
        "hevc", "h265", "hvc1", "hev1" -> "hevc"
        "vp8", "vp9", "av1", "mpeg4", "mpeg2video" -> normalized
        else -> null
    }
    return codec != null && codec !in hangFormats
}
