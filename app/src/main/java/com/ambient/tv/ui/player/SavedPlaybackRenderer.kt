package com.ambient.tv.ui.player

import com.ambient.tv.data.local.ResolutionVideoProfile
import com.ambient.tv.data.local.TitleVideoSettings

/** Specific video beats its resolution class, which beats the global setting. */
internal fun savedPlaybackRenderer(
    default: String, title: TitleVideoSettings?, resolution: ResolutionVideoProfile?, mpvAvailable: Boolean, vlcAvailable: Boolean = true,
): String {
    val byResolution = resolution?.rendererOrDefault(default) ?: default
    val selected = title?.rendererOrDefault(byResolution) ?: byResolution
    return if ((selected == "mpv" && !mpvAvailable) || (selected == "vlc" && !vlcAvailable)) "media3" else selected
}

/**
 * SmartTube and Monogram use MPV for their source-local Auto choice. The historical
 * global "media3" default is treated as Auto for these two sources only, but a
 * saved per-title or per-resolution choice still wins. Explicit VLC and MPV global
 * preferences are not replaced. Trailers and every other source keep the normal
 * global/Media3 behavior.
 */
internal fun sourceAutoDefaultRenderer(source: String, globalDefault: String, isTrailer: Boolean = false): String =
    if (!isTrailer && source in setOf("youtube", "telegram") && globalDefault in setOf("media3", "auto")) "auto"
    else globalDefault

/** Resolve the source's Auto to a concrete backend before acquiring a playback engine. */
internal fun resolveSourceAutoRenderer(
    source: String, requested: String, mpvAvailable: Boolean, isTrailer: Boolean = false, vlcAvailable: Boolean = true,
): String = when {
    requested == "auto" && !isTrailer && source in setOf("youtube", "telegram") ->
        if (mpvAvailable) "mpv" else "media3"
    requested == "mpv" && !mpvAvailable -> "media3"
    requested == "vlc" && !vlcAvailable -> "media3"
    requested == "auto" -> "media3"
    else -> requested
}

/** Priority: title > actual width preset > source-local Auto; a global pseudo-profile is not a width preset. */
internal fun preferredSourcePlaybackRenderer(
    source: String,
    globalDefault: String,
    title: TitleVideoSettings?,
    resolution: ResolutionVideoProfile?,
    mpvAvailable: Boolean,
    isTrailer: Boolean = false,
    vlcAvailable: Boolean = true,
): String {
    if (source !in setOf("youtube", "telegram") || isTrailer) {
        return savedPlaybackRenderer(globalDefault, title, resolution, mpvAvailable, vlcAvailable)
    }
    val autoDefault = sourceAutoDefaultRenderer(source, globalDefault, isTrailer)
    val byResolution = resolution?.rendererOrDefault(autoDefault) ?: autoDefault
    val requested = title?.rendererOrDefault(byResolution) ?: byResolution
    return resolveSourceAutoRenderer(source, requested, mpvAvailable, isTrailer, vlcAvailable)
}

/** The stream resolver and the YouTube screen must agree on the same title/width/Auto policy. */
internal fun preferredYouTubePlaybackRenderer(
    context: android.content.Context,
    globalDefault: String,
    metadata: PlaybackMetadata,
): String {
    // Read one profile snapshot instead of matching a key, then loading preferences again.
    val widthProfile = if (metadata.isTrailer || !metadata.hasVideo) null else
        com.ambient.tv.data.local.resolutionProfileFor(
            videoImagePreferences(context).resolutionVideoProfiles,
            ResolutionVideoProfileStore.key(metadata)?.removePrefix("live:"),
            metadata.isLive,
        )
    val requested = preferredSourcePlaybackRenderer(
        source = "youtube",
        globalDefault = globalDefault,
        title = TitleVideoSettingsStore.load(context, metadata),
        resolution = widthProfile,
        // Resolve the intended key first. Explicit Media3/VLC does not need to load libmpv.
        mpvAvailable = true,
        isTrailer = metadata.isTrailer,
    )
    // Availability getters are process snapshots; neither engine is loaded here.
    return if ((requested == "mpv" && !com.ambient.tv.ui.player.backend.MpvBackendAvailability.isAvailable) ||
        (requested == "vlc" && !com.ambient.tv.ui.player.backend.VlcBackendAvailability.isAvailable))
        "media3" else requested
}
