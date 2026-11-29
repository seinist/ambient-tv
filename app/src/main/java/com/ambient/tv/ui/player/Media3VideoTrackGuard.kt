@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ambient.tv.ui.player

import android.os.Handler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.ExoPlayer

internal fun media3HasUnsupportedVideo(tracks: Tracks, videoDisabled: Boolean, expectVideo: Boolean = false): Boolean {
    if (videoDisabled) return false
    val video = tracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }
    return media3HasUnsupportedVideo(video.map { group -> (0 until group.length).any(group::isTrackSupported) },
        videoDisabled, expectVideo, tracks.groups.any { it.type == C.TRACK_TYPE_AUDIO })
}

internal fun media3HasUnsupportedVideo(videoGroupsSupported: List<Boolean>, videoDisabled: Boolean,
    expectVideo: Boolean = false, hasAudio: Boolean = false): Boolean =
    !videoDisabled && (if (videoGroupsSupported.isEmpty()) expectVideo && hasAudio else videoGroupsSupported.none { it })

/** Unsupported video can be omitted without onPlayerError while audio reaches READY. */
@Composable
internal fun Media3VideoTrackGuard(player: ExoPlayer, expectVideo: Boolean = false, onUnsupported: () -> Unit) {
    val callback by rememberUpdatedState(onUnsupported)
    val expectedVideo by rememberUpdatedState(expectVideo)
    DisposableEffect(player) {
        val handler = Handler(player.applicationLooper)
        var reported = false
        val check = object : Runnable {
            override fun run() {
                val handle = BackgroundPlaybackSession.activeHandle() as? Media3PlaybackHandle
                if (!reported && handle != null && handle.player === player &&
                    ((expectedVideo && handle.expectedVideoFailed) || (player.playbackState == Player.STATE_READY &&
                        player.videoFormat == null && media3HasUnsupportedVideo(player.currentTracks,
                            C.TRACK_TYPE_VIDEO in player.trackSelectionParameters.disabledTrackTypes, expectedVideo)))) {
                    reported = true
                    callback()
                }
                if (!reported && expectedVideo) handler.postDelayed(this, 1_000L)
            }
        }
        fun schedule() { handler.removeCallbacks(check); handler.postDelayed(check, 800) }
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                if (events.contains(Player.EVENT_TRACKS_CHANGED) || events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED)) schedule()
            }
        }
        player.addListener(listener)
        schedule()
        onDispose { handler.removeCallbacks(check); player.removeListener(listener) }
    }
}

/**
 * A missing picture must persist during ordinary, advancing playback, not merely during a seek,
 * a decoder/surface replacement, or pause. Each renderer supplies its own reliable evidence.
 * Null evidence (old native statistics unavailable) is deliberately not treated as failure.
 */
internal class MissingVideoProgress(private val timeoutMs: Long = 8_000L) {
    private var generation: Long? = null
    private var sinceMs = 0L
    private var startPosition = 0L
    private var lastPosition = 0L
    private var lastSampleMs = 0L

    fun reset() { generation = null }

    fun observe(nowMs: Long, positionMs: Long, epoch: Long, missing: Boolean?): Boolean {
        if (missing != true) { reset(); return false }
        if (generation != epoch || nowMs < lastSampleMs || nowMs - lastSampleMs > 3_000L ||
            positionMs < lastPosition || positionMs - lastPosition > 5_000L) {
            generation = epoch
            sinceMs = nowMs
            startPosition = positionMs
        }
        lastPosition = positionMs
        lastSampleMs = nowMs
        return nowMs - sinceMs >= timeoutMs && positionMs - startPosition >= 1_000L
    }
}
