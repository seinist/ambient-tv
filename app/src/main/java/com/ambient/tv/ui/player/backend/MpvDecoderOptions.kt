package com.ambient.tv.ui.player.backend

import com.ambient.tv.ui.player.HdrStandard

/**
 * Lowest coded height that keeps MPEG-2 and MPEG-4 Part 2 on MediaCodec (Kodi decodes SD
 * MPEG-2/MPEG-4 in software). H.263 has no MediaCodec decoder in FFmpeg and is always software.
 */
internal const val MPV_SD_SOFTWARE_MAX_HEIGHT = 720

/** Mirrors the native MediaCodec SD policy; unknown coded height is not evidence of SD. */
internal fun mpvSdSoftwareIntended(format: String?, codedHeight: Int,
    features: Set<String> = MpvNativeFeatures.current): Boolean =
    MpvNativeFeatures.SD_SOFTWARE in features && codedHeight in 1 until MPV_SD_SOFTWARE_MAX_HEIGHT &&
        format?.trim()?.lowercase() in setOf("mpeg2video", "mpeg4")

/**
 * `vd-lavc-o` for the project's FFmpeg MediaCodec options (native/ambientmpv/patches), only
 * for options the loaded libavcodec really has ([MpvNativeFeatures]):
 *
 * - direct surface: `dolbyvision=1` on a Dolby Vision display (profile 5/7/8 and AV1 profile 10 go
 *   to a vendor DV decoder that advertises the profile), `dolbyvision=2` otherwise (profiles with
 *   an HDR10/HLG/SDR base layer decode it as HEVC/AV1; only profile 5 keeps the DV decoder).
 *   Without the routing patch the option is a 0..1 bool: always `dolbyvision=1` as before.
 * - GPU outputs: `hw_min_height` so SD MPEG-2/MPEG-4 fall back to libavcodec. The direct
 *   mediacodec_embed surface cannot show software frames, so it keeps them in hardware.
 *   Without the SD-software patch nothing is set (empty result).
 */
internal fun mpvLavcDecoderOptions(directSurface: Boolean, display: Set<HdrStandard>,
    features: Set<String> = MpvNativeFeatures.current, softwareDecoder: Boolean = false): String = when {
    softwareDecoder -> ""
    directSurface -> "dolbyvision=${if (HdrStandard.DOLBY_VISION in display || MpvNativeFeatures.DV_ROUTING !in features) 1 else 2}"
    MpvNativeFeatures.SD_SOFTWARE in features -> "hw_min_height=$MPV_SD_SOFTWARE_MAX_HEIGHT"
    else -> ""
}

/**
 * Colour of a stream known only from its codec string (YouTube's `vp09.02.…16…`): the WebM it
 * comes in may carry no transfer, and FFmpeg's MediaCodec decoder then takes the decoder's own
 * guess (SDR) from the output format. MPV showed such HDR10 as SDR (washed out, wrong colours)
 * and the direct surface got an SDR dataspace.
 *
 * The generic `color_trc` codec option does not help: mpv copies the stream parameters over the
 * context after applying `vd-lavc-o`. The project's MediaCodec options (source-colour patch) fill
 * only what the stream leaves unspecified, right before the colour-info patch hands the keys to
 * MediaCodec at configure; the decoder then tags its output and every frame. Values are FFmpeg's
 * AVColorPrimaries/AVColorTransferCharacteristic/AVColorSpace numbers. Empty without the patch.
 */
internal fun mpvDeclaredColourOptions(declared: HdrStandard?,
    features: Set<String> = MpvNativeFeatures.current): String = when {
    MpvNativeFeatures.SOURCE_COLOUR !in features -> ""
    // BT.2020 primaries 9, BT.2020 non-constant matrix 9; PQ (SMPTE ST 2084) 16, HLG 18.
    declared == HdrStandard.HDR10 -> "source_primaries=9,source_trc=16,source_colorspace=9"
    declared == HdrStandard.HLG -> "source_primaries=9,source_trc=18,source_colorspace=9"
    else -> ""
}
