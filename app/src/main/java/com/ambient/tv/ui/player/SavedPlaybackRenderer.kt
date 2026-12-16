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
    val requested = savedPlaybackRenderer(
        globalDefault,
        TitleVideoSettingsStore.load(context, metadata),
        widthProfile,
        mpvAvailable = true,
    )
    return com.ambient.tv.ui.player.backend.PlaybackBackendResolver.resolve(requested).key
}
