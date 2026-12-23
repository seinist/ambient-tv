package com.ambient.tv.ui.player.backend

/** Active waiting time after FILE_LOADED before a bitstream start counts as stalled. */
internal const val MPV_BITSTREAM_START_TIMEOUT_MS = 10_000L

/** Longest time a pending (resume) seek may pause the bitstream start watch. */
internal const val MPV_BITSTREAM_SEEK_BLOCK_MS = 15_000L

/**
 * Unblocked time with clear evidence of a dead output (all data read, no audio output opened)
 * after which the start counts as stalled without waiting for the full [MPV_BITSTREAM_START_TIMEOUT_MS].
 */
internal const val MPV_BITSTREAM_OUTPUT_STALL_MS = 2_000L

/**
 * Shorter limits for a start that Android already doubted (it refused to open a test IEC 61937
 * track for this output): mpv's real attempt still decides, it is only given up sooner.
 */
internal const val MPV_BITSTREAM_SUSPECT_STALL_MS = 1_500L
internal const val MPV_BITSTREAM_SUSPECT_TIMEOUT_MS = 4_000L

/** Buffered audio-visual time after which a missing audio output is not explained by the network. */
internal const val MPV_BITSTREAM_BUFFERED_S = 2.0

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
    private val outputStallMs: Long = MPV_BITSTREAM_OUTPUT_STALL_MS,
) {
    enum class Action { NONE, PROBE, EXPIRED }

    var armed = false
        private set
    /** Counted (unblocked) waiting time since [arm]. */
    var waitedMs = 0L
        private set
    /** Continuous unblocked time with [observe]'s `outputStalled` evidence. */
    var stalledMs = 0L
        private set
    private var lastObservedAt = 0L
    private var nextProbeAtWaited = 0L
    private var activeTimeoutMs = timeoutMs
    private var activeOutputStallMs = outputStallMs

    /** [suspect]: the output refused a test track; the limits shrink for this start only. */
    fun arm(nowMs: Long, suspect: Boolean = false) {
        activeTimeoutMs = if (suspect) minOf(timeoutMs, MPV_BITSTREAM_SUSPECT_TIMEOUT_MS) else timeoutMs
        activeOutputStallMs = if (suspect) minOf(outputStallMs, MPV_BITSTREAM_SUSPECT_STALL_MS) else outputStallMs
        armed = true
        waitedMs = 0L
        stalledMs = 0L
        lastObservedAt = nowMs
        nextProbeAtWaited = probeEveryMs
    }

    /** Ends the watch; returns the counted waiting time, or null when it was not armed. */
    fun disarm(): Long? {
        if (!armed) return null
        armed = false
        return waitedMs
    }

    /**
     * [outputStalled]: mpv has read all it needs (demuxer idle, not waiting for the cache) but has
     * not opened an audio output. Then no network or decoder delay explains the wait, and a
     * shorter continuous [outputStallMs] is enough.
     */
    fun observe(nowMs: Long, blocked: Boolean, outputStalled: Boolean = false): Action {
        if (!armed) return Action.NONE
        val step = (nowMs - lastObservedAt).coerceAtLeast(0L)
        lastObservedAt = nowMs
        if (blocked) {
            stalledMs = 0L
            return Action.NONE
        }
        waitedMs += step
        stalledMs = if (outputStalled) stalledMs + step else 0L
        if (waitedMs >= activeTimeoutMs || stalledMs >= activeOutputStallMs) {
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
/**
 * mpv has what it needs to play but no audio output: no cache wait, and either the demuxer is
 * idle or [MPV_BITSTREAM_BUFFERED_S] is buffered (a network stream keeps reading ahead, so
 * "idle" alone would wait for the full timeout there).
 */
internal fun mpvAudioOutputStalled(waitingForCache: Boolean, cacheIdle: Boolean, bufferedSeconds: Double?, currentAo: String?): Boolean =
    !waitingForCache && currentAo.isNullOrBlank() && (cacheIdle || (bufferedSeconds ?: 0.0) >= MPV_BITSTREAM_BUFFERED_S)

internal val MPV_START_PROBE_PROPERTIES = listOf(
    "pause", "core-idle", "paused-for-cache", "seeking", "cache-buffering-state",
    "demuxer-cache-duration", "demuxer-cache-idle", "time-pos", "audio-pts",
    "aid", "audio-codec", "audio-codec-name", "current-tracks/audio/decoder-desc",
    "current-tracks/audio/demux-samplerate", "current-tracks/audio/demux-channel-count",
    "audio-params/format", "audio-params/samplerate", "audio-params/channel-count",
    "current-ao", "audio-device", "audio-spdif", "audio-channels",
    "audio-out-params/format", "audio-out-params/samplerate", "audio-out-params/channel-count",
    // force-window configures the VO (960 wide) before any picture: "vo-configured" alone proves
    // nothing, video-out-params/w turns to the source width with the first real frame.
    "video-sync", "current-vo", "vo-configured", "video-out-params/w", "hwdec-current",
    "decoder-frame-drop-count", "frame-drop-count",
)

internal fun mpvStartProbeLine(stage: String, waitedMs: Long, read: (String) -> String?): String =
    "MPV bitstream start $stage waited_ms=$waitedMs " + MPV_START_PROBE_PROPERTIES.joinToString(" ") { name ->
        "$name=${read(name)?.takeIf { it.isNotBlank() }?.replace(' ', '_') ?: "?"}"
    }
