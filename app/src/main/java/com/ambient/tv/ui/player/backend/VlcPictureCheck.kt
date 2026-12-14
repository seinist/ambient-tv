package com.ambient.tv.ui.player.backend

/** One sample of VLC's media statistics used to judge whether video still reaches the screen. */
internal data class VlcPictureCounters(
    val displayed: Int?,
    val decodedVideo: Int?,
    val decodedAudio: Int?,
    val playedAudio: Int?,
)

private fun advanced(now: Int?, before: Int?): Boolean =
    now != null && now > 0 && (before == null || now > before)

/**
 * Whether the expected picture is missing: true = missing, false = video progresses,
 * null = cannot be judged from VLC's statistics.
 *
 * Some devices (Philips TA1/MediaTek, VLC MediaCodec direct rendering) never advance
 * `displayedPictures` while the picture plays. A decoded-video counter that advances is
 * then the evidence instead. When neither video nor audio counters ever move, the
 * statistics themselves are unavailable and must not be read as a decoder failure.
 */
internal fun vlcPictureMissing(hasVideoTrack: Boolean, now: VlcPictureCounters?, before: VlcPictureCounters?): Boolean? {
    if (!hasVideoTrack) return true
    now ?: return null
    if (advanced(now.displayed, before?.displayed) || advanced(now.decodedVideo, before?.decodedVideo)) return false
    val audioCounted = (now.decodedAudio ?: 0) > 0 || (now.playedAudio ?: 0) > 0
    val videoCounted = (now.displayed ?: 0) > 0 || (now.decodedVideo ?: 0) > 0
    // Neither stream is counted at all: VLC is not reporting statistics here.
    if (!audioCounted && !videoCounted) return null
    return true
}
