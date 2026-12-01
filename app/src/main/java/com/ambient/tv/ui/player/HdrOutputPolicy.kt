package com.ambient.tv.ui.player

enum class HdrStandard(val label: String) {
    HDR10("HDR10"),
    HLG("HLG"),
    HDR10_PLUS("HDR10+"),
    DOLBY_VISION("Dolby Vision"),
}

/**
 * Classify an explicitly tagged Android video buffer format. A producer dataspace
 * is evidence of its configured transfer, not proof of a displayed frame or HDMI mode.
 * PQ cannot distinguish HDR10+, HDR10 and Dolby Vision; return only the transfer class.
 * Reject unknown, SDR, unqualified color primaries and unspecified/extended ranges.
 */
internal fun hdrSurfaceTransferStandard(dataSpace: Int): HdrStandard? {
    val standard = (dataSpace ushr 16) and 63
    val transfer = (dataSpace ushr 22) and 31
    val range = (dataSpace ushr 27) and 7
    if (standard != 6 && standard != 7 || range != 1 && range != 2) return null
    return when (transfer) {
        7 -> HdrStandard.HDR10 // ST 2084/PQ
        8 -> HdrStandard.HLG
        else -> null
    }
}

/**
 * PQ and HLG are transfer evidence, not proof of dynamic metadata or vendor DV.
 * Require agreement with a known HDR input/target when available; DV may use a
 * compatible PQ or HLG base layer. Never upgrade PQ to HDR10+ or Dolby Vision.
 */
internal fun compatibleHdrTransfer(expected: HdrStandard?, tagged: HdrStandard?): HdrStandard? =
    when (expected) {
        HdrStandard.HDR10, HdrStandard.HDR10_PLUS -> tagged.takeIf { it == HdrStandard.HDR10 }
        HdrStandard.HLG -> tagged.takeIf { it == HdrStandard.HLG }
        HdrStandard.DOLBY_VISION -> tagged.takeIf { it == HdrStandard.HDR10 || it == HdrStandard.HLG }
        null -> null
    }

/** Dolby Vision profile from an RFC 6381 codec string such as `dvhe.08.06` or `dav1.10.09`. */
internal fun dolbyVisionProfile(codecs: String?): Int? =
    codecs.orEmpty().split(',').map(String::trim).firstNotNullOfOrNull { codec ->
        val parts = codec.split('.')
        if (parts.size >= 2 && parts[0].lowercase() in setOf("dvhe", "dvh1", "dvav", "dva1", "dav1")) parts[1].toIntOrNull()
        else null
    }

/**
 * Base layer named in a server label such as "Dolby Vision/HDR10" or "DoVi/HLG", or implied by
 * Plex's profile label ("Dolby Vision P8.1" = HDR10, "P8.4" = HLG, "P7" = HDR10).
 */
internal fun dolbyVisionBaseLayer(dynamicRange: String?): HdrStandard? {
    val value = dynamicRange.orEmpty().lowercase()
    return when {
        value.contains("hlg") || Regex("""\bp(?:8|10)\.4\b""").containsMatchIn(value) -> HdrStandard.HLG
        value.contains("hdr10") || Regex("""\bp(?:7|8\.1|10\.1)\b""").containsMatchIn(value) -> HdrStandard.HDR10
        else -> null
    }
}

/**
 * The HDR format the display actually receives. A source missing from [display] is not lost:
 * HDR10+ plays as its HDR10 base, Dolby Vision 7/8 as its HDR10 (8.1) or HLG (8.4) base layer.
 * Profile 5 has no compatible base layer and needs a Dolby Vision display. Null means the
 * renderer has to tone-map to SDR (or the picture looks washed out).
 */
internal fun hdrOutputStandard(
    source: HdrStandard?,
    dolbyVisionProfile: Int?,
    baseLayer: HdrStandard?,
    display: Set<HdrStandard>,
): HdrStandard? {
    if (source == null) return null
    if (source in display) return source
    val fallback = when (source) {
        HdrStandard.HDR10_PLUS -> HdrStandard.HDR10
        HdrStandard.DOLBY_VISION -> when (dolbyVisionProfile) {
            5 -> null
            // 7 and 8.1 carry HDR10, 8.4 HLG. Without a profile only a named base layer counts,
            // since a bare "Dolby Vision" label is typically profile 5.
            7, 8 -> baseLayer ?: HdrStandard.HDR10
            else -> baseLayer
        }
        else -> null
    }
    return fallback?.takeIf { it in display }
}

/** A compatible HDR display should receive the original decoder surface, not an SDR GPU copy. */
internal fun nativeHdrSurfacePreferred(source: HdrStandard?, display: Set<HdrStandard>, baseLayer: HdrStandard? = null): Boolean =
    source != null && hdrOutputStandard(source, null, baseLayer, display) != null

/** A dav1 codec suffix is a level, not a base compatibility ID. Only a provider profile label
 * with an explicit compatibility suffix (or Dolby's supplemental brand) proves a P10 base. */
internal fun isDolbyVisionProfile10(codec: String?, range: String?, profile: String? = null): Boolean =
    dolbyVisionProfile(codec) == 10 || dolbyVisionProfile(profile) == 10 ||
        Regex("""(?i)\b(?:p|profile\s*)10(?:\b|\.)""").containsMatchIn(listOfNotNull(range, profile).joinToString(" "))

internal fun dolbyVision10CompatibleBase(codec: String?, range: String?, profile: String? = null): HdrStandard? {
    if (!isDolbyVisionProfile10(codec, range, profile)) return null
    val label = listOfNotNull(range, profile).joinToString(" ")
    return when {
        Regex("""(?i)\b(?:p|profile\s*)10\.1\b""").containsMatchIn(label) -> HdrStandard.HDR10
        Regex("""(?i)\b(?:p|profile\s*)10\.4\b""").containsMatchIn(label) -> HdrStandard.HLG
        listOfNotNull(codec, profile).any { it.contains("/db1p", ignoreCase = true) } -> HdrStandard.HDR10
        listOfNotNull(codec, profile).any { it.contains("/db4h", ignoreCase = true) } -> HdrStandard.HLG
        else -> null
    }
}
