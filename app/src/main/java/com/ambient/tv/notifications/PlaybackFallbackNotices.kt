package com.ambient.tv.notifications

import com.ambient.tv.R

/**
 * A setting that could not run and was replaced by a working route. Each one is told once
 * per title (or once per device where the cause is the device), short enough for a notice card.
 */
enum class PlaybackFallback(val title: Int, val message: Int) {
    AUDIO_BITSTREAM(R.string.fallback_audio_bitstream_title, R.string.fallback_audio_bitstream),
    AUDIO_AC3(R.string.fallback_audio_ac3_title, R.string.fallback_audio_ac3),
    AUDIO_STEREO(R.string.fallback_audio_stereo_title, R.string.fallback_audio_stereo),
    AUDIO_CHANNELS(R.string.fallback_audio_channels_title, R.string.fallback_audio_channels),
    AUDIO_UNAVAILABLE(R.string.fallback_audio_unavailable_title, R.string.fallback_audio_unavailable),
    VIDEO_ROUTE(R.string.fallback_video_route_title, R.string.fallback_video_route),
    VIDEO_VULKAN_DECODE(R.string.fallback_vulkan_decode_title, R.string.fallback_vulkan_decode),
    HDR_ADJUSTED(R.string.fallback_hdr_title, R.string.fallback_hdr),
    SVP_PAUSED(R.string.fallback_svp_paused_title, R.string.fallback_svp_paused),
    GAME_TRANSPORT(R.string.fallback_game_transport_title, R.string.fallback_game_transport),
    GAME_VULKAN(R.string.fallback_game_vulkan_title, R.string.fallback_game_vulkan),
}

/** Remembers which fallback was already told for which scope (a title, a game or the device). */
internal class FallbackNoticeGate(private val capacity: Int = 256) {
    private val shown = LinkedHashSet<String>()

    @Synchronized
    fun firstTime(fallback: PlaybackFallback, scope: String?): Boolean {
        val key = fallback.name + "|" + scope.orEmpty()
        if (!shown.add(key)) return false
        if (shown.size > capacity) shown.remove(shown.first())
        return true
    }
}

object PlaybackFallbackNotices {
    /** Scope for causes that belong to the device rather than one title. */
    const val DEVICE = "device"

    private val gate = FallbackNoticeGate()

    /** [scope]: the title (stream URL, game key) or [DEVICE]; repeated calls for it stay silent. */
    fun post(fallback: PlaybackFallback, scope: String?) {
        if (!gate.firstTime(fallback, scope)) return
        val _ = runCatching {
            AppNotifications.post(AppNotice(
                key = "playback:fallback:" + fallback.name.lowercase(),
                message = fallback.message,
                kind = NoticeKind.PLAYBACK,
                phase = NoticePhase.INFO,
                interruptPlayback = true,
                title = fallback.title,
            ))
        }
    }
}
