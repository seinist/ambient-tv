package com.ambient.tv.ui.player

import java.lang.ref.WeakReference

internal data class PlaybackAudioSample(val codec: String? = null, val bitrate: Long? = null)

/** Player-looper-confined, short-lived optional UI cache. The handle is never retained.
 * Separate freshness for codec and bitrate keeps narrow badge reads narrow, and a
 * later broader consumer does not reread a fresh field. No watchdog uses this cache. */
internal class PlaybackAudioSampleCache {
    private var owner = WeakReference<Any>(null)
    private var session = Long.MIN_VALUE
    private var generation = Int.MIN_VALUE
    private var codecAt: Long? = null
    private var bitrateAt: Long? = null
    private var codecValue: String? = null
    private var bitrateValue: Long? = null

    fun clear() {
        owner.clear()
        codecAt = null
        bitrateAt = null
        codecValue = null
        bitrateValue = null
    }

    fun read(
        handle: Any,
        sessionGeneration: Long,
        rendererGeneration: Int,
        now: Long,
        codec: Boolean,
        bitrate: Boolean,
        load: (Boolean, Boolean) -> PlaybackAudioSample,
    ): PlaybackAudioSample {
        if (!codec && !bitrate) return PlaybackAudioSample()
        if (owner.get() !== handle || session != sessionGeneration || generation != rendererGeneration) {
            clear()
            owner = WeakReference(handle)
            session = sessionGeneration
            generation = rendererGeneration
        }
        fun fresh(at: Long?) = at != null && now - at in 0L until 500L
        val needCodec = codec && !fresh(codecAt)
        val needBitrate = bitrate && !fresh(bitrateAt)
        if (needCodec || needBitrate) {
            val sample = load(needCodec, needBitrate)
            if (needCodec) { codecValue = sample.codec; codecAt = now }
            if (needBitrate) { bitrateValue = sample.bitrate?.takeIf { it > 0L }; bitrateAt = now }
        }
        return PlaybackAudioSample(if (codec) codecValue else null, if (bitrate) bitrateValue else null)
    }
}
