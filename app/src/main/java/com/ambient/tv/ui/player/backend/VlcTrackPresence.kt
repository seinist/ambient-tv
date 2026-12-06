package com.ambient.tv.ui.player.backend

import com.ambient.tv.ui.player.playbackPanelHasVideo

internal data class VlcTrackPresence(val hasVideo: Boolean, val hasAudio: Boolean)

/** One observation per track type, shared by both panel decisions. No native access during retirement. */
internal inline fun vlcTrackPresence(
    previousVideo: Boolean,
    previousAudio: Boolean,
    audioOnly: Boolean,
    nativeCommandsAllowed: Boolean,
    videoCount: () -> Int,
    audioCount: () -> Int,
): VlcTrackPresence {
    if (!nativeCommandsAllowed) return VlcTrackPresence(previousVideo, previousAudio)
    val video = runCatching(videoCount).getOrNull()
    val audio = runCatching(audioCount).getOrNull()
    // Retain the existing opening policy: two empty lists are not evidence of an audio-only title.
    // If either read fails, keep the previous video decision; audio remains independently observable.
    return VlcTrackPresence(
        hasVideo = if (video != null && audio != null) playbackPanelHasVideo(video, audio, audioOnly) else previousVideo,
        hasAudio = audio?.let { it > 0 } ?: previousAudio,
    )
}
