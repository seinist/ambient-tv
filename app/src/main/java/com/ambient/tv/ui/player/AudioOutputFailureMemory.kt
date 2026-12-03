package com.ambient.tv.ui.player

/** A bitstream that did not start on an output stays avoided on that output for this long. */
internal const val AUDIO_OUTPUT_FAILURE_TTL_MS = 4L * 60 * 60 * 1000

/**
 * Identity of an audio output as the app sees it: the device types behind the route and what
 * it currently announces. A soundbar that is switched on, or a receiver that announces other
 * formats, is a different output and starts fresh.
 */
internal fun audioOutputSignature(route: AudioRouteCapabilities): String =
    route.outputTypes.joinToString(",") + "|" + route.passthrough.sorted().joinToString(",") + "|" + route.pcmChannels

/**
 * Bitstream codecs that failed on an output (no AudioTrack, no start). Not a device fact:
 * kept only in memory, per output, and only for [ttlMs]. The next playback on the same output
 * plans PCM straight away instead of waiting for the failure again.
 */
internal class AudioOutputFailures(private val ttlMs: Long = AUDIO_OUTPUT_FAILURE_TTL_MS) {
    private val failures = HashMap<Pair<String, String>, Long>()

    @Synchronized
    fun record(signature: String, codec: String, nowMs: Long) {
        failures[signature to codec] = nowMs
        if (failures.size > 64) failures.entries.minByOrNull { it.value }?.let { failures.remove(it.key) }
    }

    @Synchronized
    fun failed(signature: String, codec: String, nowMs: Long): Boolean {
        val at = failures[signature to codec] ?: return false
        if (nowMs - at < ttlMs) return true
        failures.remove(signature to codec)
        return false
    }
}

internal object AudioOutputFailureMemory {
    private val failures = AudioOutputFailures()

    fun record(route: AudioRouteCapabilities, codec: String?) {
        val key = normalizeSourceCodec(codec) ?: return
        failures.record(audioOutputSignature(route), key, android.os.SystemClock.elapsedRealtime())
    }

    fun failed(route: AudioRouteCapabilities, codec: String?): Boolean {
        val key = normalizeSourceCodec(codec) ?: return false
        return failures.failed(audioOutputSignature(route), key, android.os.SystemClock.elapsedRealtime())
    }
}
