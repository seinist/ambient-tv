package com.ambient.tv.ui.player.backend

/** Active waiting time after FILE_LOADED before a bitstream start counts as stalled. */
internal const val MPV_BITSTREAM_START_TIMEOUT_MS = 10_000L

/** Longest time a pending (resume) seek may pause the bitstream start watch. */
internal const val MPV_BITSTREAM_SEEK_BLOCK_MS = 15_000L

/** How often a stalled-looking bitstream start writes a diagnostic snapshot. */
internal const val MPV_BITSTREAM_START_PROBE_MS = 2_000L

/**
 * Watches an mpv open whose audio goes out as a bitstream (passthrough or local AC3).
 *
 * On some HDMI/ARC routes mpv opens the file and the video decoder but never opens its
 * AudioTrack output and never reports PLAYBACK_RESTART; the player then loads forever. No AO
 * error is raised, so the AO-init recovery does not run. This watch only counts time in which
 * playback should be progressing (not paused, not buffering, not seeking, not in an output
 * transition), so a slow network start is never mistaken for a stalled output.
 */
internal class MpvBitstreamStartWatch(
    private val timeoutMs: Long = MPV_BITSTREAM_START_TIMEOUT_MS,
    private val probeEveryMs: Long = MPV_BITSTREAM_START_PROBE_MS,
) {
    enum class Action { NONE, PROBE, EXPIRED }

    var armed = false
        private set
    /** Counted (unblocked) waiting time since [arm]. */
    var waitedMs = 0L
        private set
    private var lastObservedAt = 0L
    private var nextProbeAtWaited = 0L

    fun arm(nowMs: Long) {
        armed = true
        waitedMs = 0L
        lastObservedAt = nowMs
        nextProbeAtWaited = probeEveryMs
    }

    /** Ends the watch; returns the counted waiting time, or null when it was not armed. */
    fun disarm(): Long? {
        if (!armed) return null
        armed = false
        return waitedMs
    }

    fun observe(nowMs: Long, blocked: Boolean): Action {
        if (!armed) return Action.NONE
        val step = (nowMs - lastObservedAt).coerceAtLeast(0L)
        lastObservedAt = nowMs
        if (blocked) return Action.NONE
        waitedMs += step
        if (waitedMs >= timeoutMs) {
            armed = false
            return Action.EXPIRED
        }
        if (waitedMs >= nextProbeAtWaited) {
            nextProbeAtWaited = waitedMs + probeEveryMs
            return Action.PROBE
        }
        return Action.NONE
    }
}

/** Properties that show where an mpv start is stuck: clock, cache, decoders and outputs. */
internal val MPV_START_PROBE_PROPERTIES = listOf(
    "pause", "core-idle", "paused-for-cache", "seeking", "cache-buffering-state",
    "demuxer-cache-duration", "demuxer-cache-idle", "time-pos", "audio-pts",
    "aid", "audio-codec", "audio-codec-name", "current-tracks/audio/decoder-desc",
    "current-tracks/audio/demux-samplerate", "current-tracks/audio/demux-channel-count",
    "audio-params/format", "audio-params/samplerate", "audio-params/channel-count",
    "current-ao", "audio-device", "audio-spdif", "audio-channels",
    "audio-out-params/format", "audio-out-params/samplerate", "audio-out-params/channel-count",
    "video-sync", "current-vo", "vo-configured", "hwdec-current",
    "decoder-frame-drop-count", "frame-drop-count",
)

internal fun mpvStartProbeLine(stage: String, waitedMs: Long, read: (String) -> String?): String =
    "MPV bitstream start $stage waited_ms=$waitedMs " + MPV_START_PROBE_PROPERTIES.joinToString(" ") { name ->
        "$name=${read(name)?.takeIf { it.isNotBlank() }?.replace(' ', '_') ?: "?"}"
    }
