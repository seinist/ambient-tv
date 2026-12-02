package com.ambient.tv.ui.player

private val supportedRendererKeys = setOf("auto", "media3", "vlc", "mpv")

/** The same restrictions govern playback routing and explicit choices in the player panel. */
internal data class RendererAvailability(val dolbyVision: Boolean, val mpvAvailable: Boolean, val nativeDolbyVisionAllowed: Boolean = false, val compatibleDvBase: Boolean = false) {
    val disabledKeys: Set<String> = buildSet {
        if (dolbyVision && !nativeDolbyVisionAllowed) add("mpv")
        if (dolbyVision && (!nativeDolbyVisionAllowed || !compatibleDvBase)) add("vlc")
        if (!mpvAvailable) add("mpv")
        // VLC not on this installation (Modular build). Never the case in the Full build.
        if (!com.ambient.tv.ui.player.backend.VlcEngine.present) add("vlc")
    }

    fun canSelect(key: String): Boolean = key in supportedRendererKeys && key !in disabledKeys
}

/**
 * Keeps a user-requested renderer from opening a stream it cannot present correctly.
 *
 * libmpv/libVLC can decode the HEVC base layer of a Dolby Vision file on SHIELD while never
 * engaging the vendor Dolby Vision path. That failure looks deceptively healthy (audio and the
 * playback clock continue) but the video plane stays black. Media3 advertises the Dolby Vision
 * MIME type to MediaCodec and remains the safe default for these streams. AV1 DV is
 * allowed to use the native GPU/software path instead.
 */
object RendererCapabilityPolicy {
    fun effectiveBackend(
        requested: String?,
        videoCodec: String?,
        dynamicRange: String?,
        videoProfile: String?,
        detectedDolbyVision: Boolean = false,
        videoTranscoded: Boolean = false,
    ): String {
        val normalized = requested?.takeIf(supportedRendererKeys::contains) ?: "auto"
        val dolbyVision = isDolbyVision(videoCodec, dynamicRange, videoProfile, detectedDolbyVision, videoTranscoded)
        val nativeAllowed = nativeDolbyVisionAllowed(videoCodec, dynamicRange, videoProfile, detectedDolbyVision, videoTranscoded)
        val availability = RendererAvailability(dolbyVision, true, nativeAllowed,
            dolbyVision10CompatibleBase(videoCodec, dynamicRange, videoProfile) != null)
        return if (availability.canSelect(normalized)) normalized else "media3"
    }

    /** AV1 Dolby Vision needs the native software/GPU path when the platform DV decoder
     * is unavailable. Keep the existing protection for HEVC/unknown DV profiles. */
    fun nativeDolbyVisionAllowed(
        videoCodec: String?, dynamicRange: String?, videoProfile: String?,
        detectedDolbyVision: Boolean = false, videoTranscoded: Boolean = false,
    ): Boolean = !videoTranscoded &&
        (isDolbyVisionProfile10(videoCodec, dynamicRange, videoProfile) ||
            (videoCodec?.trim()?.lowercase()?.let { it == "av1" || it.startsWith("av01.") } == true &&
                isDolbyVision(videoCodec, dynamicRange, videoProfile, detectedDolbyVision)))

    /**
     * HDR10/HLG on a display without HDR: Media3 hands the picture to the system unconverted
     * and has no tone mapping of its own, so colours come out wrong on many devices. MPV
     * converts to SDR with a selectable curve (Video › Output). A renderer the user picked in
     * the player panel is not routed through here and stays possible. Dolby Vision keeps
     * Media3 (see [effectiveBackend]); a server transcode already delivers SDR.
     */
    fun hdrOnSdrDisplayBackend(
        resolved: String,
        source: HdrStandard?,
        displayStandards: Set<HdrStandard>,
        mpvAvailable: Boolean,
        audioOnly: Boolean = false,
        videoTranscoded: Boolean = false,
    ): String =
        if (resolved in setOf("auto", "media3") && mpvAvailable && !audioOnly && !videoTranscoded &&
            source != null && source != HdrStandard.DOLBY_VISION && displayStandards.isEmpty()) "mpv" else resolved

    fun isDolbyVision(
        videoCodec: String?,
        dynamicRange: String?,
        videoProfile: String?,
        detectedDolbyVision: Boolean = false,
        videoTranscoded: Boolean = false,
    ): Boolean {
        // A full video transcode replaces the original video. Audio conversion/direct stream
        // still copies it; only confirmed video conversion may discard the source descriptors.
        if (detectedDolbyVision) return true
        if (videoTranscoded) return false
        val descriptor = listOfNotNull(videoCodec, dynamicRange, videoProfile)
            .joinToString(" ")
            .lowercase().replace('_', ' ').replace('-', ' ')
        return isDolbyVisionProfile10(videoCodec, dynamicRange, videoProfile) || descriptor.contains("dolby vision") ||
            descriptor.contains("dolbyvision") ||
            descriptor.contains("dovi") ||
            descriptor.contains("dvhe") || descriptor.contains("dvh1") ||
            descriptor.contains("dvav") || descriptor.contains("dva1") || descriptor.contains("dav1") ||
            dynamicRange?.trim()?.equals("dv", ignoreCase = true) == true
    }
}

/** A failed renderer is never retried automatically for the same source. */
internal fun nextDolbyVisionAv1Backend(attempted: Set<String>, mpvAvailable: Boolean, compatibleBase: Boolean): String? = when {
    mpvAvailable && "mpv" !in attempted -> "mpv"
    compatibleBase && "vlc" !in attempted && com.ambient.tv.ui.player.backend.VlcEngine.present -> "vlc"
    else -> null
}
