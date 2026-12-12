package com.ambient.tv.ui.player

import android.content.Context
import com.ambient.tv.util.runBestEffort

/**
 * A bitstream that did not start on an output stays avoided on that output for this long. A TV
 * whose HDMI-ARC never opens mpv's IEC61937 track (Philips TA1) fails the same way every time;
 * waiting for that failure on each playback is what made the player look hung.
 */
internal const val AUDIO_OUTPUT_FAILURE_TTL_MS = 14L * 24 * 60 * 60 * 1000

/**
 * Identity of an audio output as the app sees it: the device types behind the route and what
 * it currently announces. A soundbar that is switched on, or a receiver that announces other
 * formats, is a different output and starts fresh.
 */
internal fun audioOutputSignature(route: AudioRouteCapabilities): String =
    route.outputTypes.distinct().sorted().joinToString(",") + "|" + route.passthrough.sorted().joinToString(",") + "|" + route.pcmChannels

/**
 * Same output, same signature: Android lists the devices behind a route in no fixed order (the
 * routed one first, which can swap between HDMI and HDMI-ARC), so the types are a set. Records
 * written before (in listing order) are read the same way.
 */
internal fun normalizedAudioOutputSignature(signature: String): String {
    val parts = signature.split('|')
    if (parts.size != 3) return signature
    val types = parts[0].split(',').filter { it.isNotBlank() }.map { it.toIntOrNull() ?: return signature }
    return types.distinct().sorted().joinToString(",") + "|" + parts[1] + "|" + parts[2]
}

/**
 * Bitstream codecs that failed on an output (no AudioTrack, no start), per output and only for
 * [ttlMs]. The next playback on the same output plans PCM straight away instead of waiting for
 * the failure again. Times are wall-clock milliseconds so the record survives a reboot.
 */
internal class AudioOutputFailures(private val ttlMs: Long = AUDIO_OUTPUT_FAILURE_TTL_MS) {
    private val failures = LinkedHashMap<Pair<String, String>, Long>()

    @Synchronized
    fun record(signature: String, codec: String, nowMs: Long) {
        val key = normalizedAudioOutputSignature(signature) to codec
        failures.remove(key)
        failures[key] = nowMs
        while (failures.size > MAX_ENTRIES) failures.remove(failures.keys.first())
    }

    @Synchronized
    fun failed(signature: String, codec: String, nowMs: Long): Boolean {
        val key = normalizedAudioOutputSignature(signature) to codec
        val at = failures[key] ?: return false
        // A clock set backwards keeps the record; it still ends ttlMs after its time.
        if (nowMs - at < ttlMs) return true
        failures.remove(key)
        return false
    }

    /** One line per failure: signature, codec and time, tab separated. Expired ones are dropped. */
    @Synchronized
    fun encode(nowMs: Long): String = failures.entries
        .filter { nowMs - it.value < ttlMs }
        .joinToString("\n") { (key, at) -> "${key.first}\t${key.second}\t$at" }

    /** Adds the failures of [encoded] that are still current; malformed lines are ignored. */
    @Synchronized
    fun restore(encoded: String?, nowMs: Long) {
        encoded?.lineSequence()?.forEach { line ->
            val parts = line.split('\t')
            val at = parts.getOrNull(2)?.toLongOrNull() ?: return@forEach
            if (parts.size != 3 || parts[0].isEmpty() || parts[1].isEmpty() || nowMs - at >= ttlMs) return@forEach
            val key = normalizedAudioOutputSignature(parts[0]) to parts[1]
            if ((failures[key] ?: Long.MIN_VALUE) < at) failures[key] = at
        }
        while (failures.size > MAX_ENTRIES) failures.remove(failures.keys.first())
    }

    private companion object { const val MAX_ENTRIES = 64 }
}

/**
 * How a bitstream leaves the app. mpv and VLC wrap it as IEC 61937, Media3 hands Android the
 * native E-AC3/AC3 track. A route can take one and refuse the other, so each is remembered apart.
 */
internal enum class AudioBitstreamTransport(val suffix: String) { IEC61937(""), NATIVE("@native") }

internal object AudioOutputFailureMemory {
    private const val PREFS = "audio_output_failures"
    private const val KEY = "failures_v1"
    private val failures = AudioOutputFailures()
    @Volatile private var loaded = false

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Reads the stored failures now, so a later lookup on a playback thread does no disk read. */
    fun preload(context: Context) = ensureLoaded(context)

    private fun ensureLoaded(context: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            runBestEffort { failures.restore(prefs(context).getString(KEY, null), System.currentTimeMillis()) }
            loaded = true
        }
    }

    fun record(context: Context, route: AudioRouteCapabilities, codec: String?,
               transport: AudioBitstreamTransport = AudioBitstreamTransport.IEC61937) {
        val key = normalizeSourceCodec(codec) ?: return
        ensureLoaded(context)
        val now = System.currentTimeMillis()
        failures.record(audioOutputSignature(route), key + transport.suffix, now)
        runBestEffort { prefs(context).edit().putString(KEY, failures.encode(now)).apply() }
    }

    fun failed(context: Context, route: AudioRouteCapabilities, codec: String?,
               transport: AudioBitstreamTransport = AudioBitstreamTransport.IEC61937): Boolean {
        val key = normalizeSourceCodec(codec) ?: return false
        ensureLoaded(context)
        return failures.failed(audioOutputSignature(route), key + transport.suffix, System.currentTimeMillis())
    }
}
