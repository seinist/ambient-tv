package com.ambient.tv.ui.player

import com.ambient.tv.data.local.AudioCatalog
import com.ambient.tv.data.local.AudioOptions

/** What the current Android route actually confirmed. Unconfirmed formats are absent. */
data class AudioRouteCapabilities(
    val passthrough: Set<String> = emptySet(),
    val pcmChannels: Int = 2,
    val mpvAvailable: Boolean = false,
    val profile: String = "tv",
    /** AudioDeviceInfo types behind this route, routed device first; display and logs only. */
    val outputTypes: List<Int> = emptyList(),
    /** Runtime port IDs of the selected devices, not persisted and not logged. */
    val outputDeviceIds: Set<Int> = emptySet(),
)

/** Bitstream formats "Passthrough erzwingen" may try without the output confirming them. Lossless
 * formats (TrueHD, DTS-HD MA) are excluded: they need HDMI bandwidth a forced guess cannot assume. */
internal val FORCED_BITSTREAM_CODECS = setOf("ac3", "eac3", "dts")

/**
 * The route as the user's forcing settings see it: PCM channels 5.1/7.1 raise the reported PCM
 * width, "Passthrough erzwingen" adds the common Dolby/DTS formats. Otherwise unchanged.
 */
fun AudioRouteCapabilities.forcedBy(options: AudioOptions): AudioRouteCapabilities {
    val forcedPassthrough = if (options.forcesPassthrough()) FORCED_BITSTREAM_CODECS.filter { it in options.allowedCodecs } else emptyList()
    val channels = options.forcedChannels(pcmChannels)
    if (forcedPassthrough.all { it in passthrough } && channels == pcmChannels) return this
    return copy(pcmChannels = channels, passthrough = passthrough + forcedPassthrough.filterNot { it in passthrough })
}

/** MPV uses IEC 61937, unlike Media3's direct compressed AudioTrack. Keep
 * server target selection and the local planner on the same transport constraint. */
internal fun rendererAudioRoute(route: AudioRouteCapabilities, backend: String, options: AudioOptions): AudioRouteCapabilities =
    if (backend == "mpv" && !options.forcesPassthrough() &&
        route.outputTypes.isNotEmpty() && route.outputTypes.all { it == android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }) {
        route.copy(passthrough = emptySet())
    } else route

/** With a forced layout, "auto" becomes an explicit layout so MPV's auto-safe cannot fall back
 * to the reported stereo. Never invents channels the source does not have. */
internal fun forcedPcmLayout(sourceChannels: Int?, channels: Int): String = when {
    (sourceChannels ?: 0) >= 7 && channels >= 8 -> "7.1"
    (sourceChannels ?: 0) > 2 && channels >= 6 -> "5.1"
    else -> "auto"
}

enum class AudioOutputMode {
    PASSTHROUGH,
    DTS_CORE,
    LOCAL_AC3,
    PCM,
}

data class AudioOutputPlan(
    val mode: AudioOutputMode,
    val spdifCodecs: List<String> = emptyList(),
    val encoded: Boolean = false,
    val needsMpv: Boolean = false,
    val channels: String = "auto",
    val applyDsp: Boolean = true,
    val heavyAudio: Boolean = false,
    val pcmLimitFallback: Boolean = false,
)

/**
 * Maps container codec names onto the five bitstream keys the route probe understands.
 * Includes VLC's FourCCs ("a52 ", "eac3", "dts ", "trhd", "mlp ") and its descriptions
 * ("A52 Audio (aka AC3)", "A/52 B Audio (aka E-AC3)", "DTS Audio", "TrueHD Audio").
 */
fun normalizeSourceCodec(codec: String?): String? {
    val raw = codec?.trim()?.lowercase()?.replace('_', '-') ?: return null
    val value = vlcCodecAlias(raw) ?: raw
    // Atmos alone identifies immersive metadata, not its TrueHD or E-AC3 carrier.
    return when {
        value in setOf("truehd", "mlp") || value.contains("truehd") -> "truehd"
        value in setOf("dts-hd", "dtshd", "dca-ma", "dts-hra") || value.startsWith("dts-hd") -> "dts-hd"
        value in setOf("dts", "dca") -> "dts"
        value.contains("eac3") || value.contains("e-ac3") || value.contains("e-ac-3") || value in setOf("ec3", "ec-3") || value.contains("joc") -> "eac3"
        value in setOf("ac3", "ac-3") -> "ac3"
        else -> null
    }
}

/** VLC names the Dolby/DTS formats differently from FFmpeg and the media servers. */
private fun vlcCodecAlias(value: String): String? = when {
    value == "trhd" || value.startsWith("truehd audio") -> "truehd"
    value == "mlp" || value.startsWith("mlp audio") -> "mlp"
    value.contains("aka e-ac3") || value.startsWith("a/52 b") || value.startsWith("a52 b") -> "eac3"
    value == "a52" || value == "a/52" || value.contains("aka ac3") || value.startsWith("a52 audio") ||
        value.startsWith("a/52 audio") -> "ac3"
    value == "dts audio" -> "dts"
    else -> null
}

fun clipChannelMode(requested: String, pcmChannels: Int): String {
    val limit = pcmChannels.coerceAtLeast(2)
    return when (requested) {
        "7.1" -> when {
            limit >= 8 -> "7.1"
            limit >= 6 -> "5.1"
            else -> "stereo"
        }
        "5.1" -> if (limit >= 6) "5.1" else "stereo"
        "auto" -> if (limit < 6) "stereo" else "auto"
        "mono", "left", "right", "stereo" -> requested
        else -> "auto"
    }
}

/** PCM channel mode for Media3's local FFmpeg decode path, clipped to the route. */
fun localDecodePcmChannelMode(requested: String, pcmChannels: Int): String = clipChannelMode(requested, pcmChannels)

/**
 * Picks one local output. Passthrough, DTS core and local AC3 are exclusive.
 * Codecs missing from [route] are neither selected nor left in the SPDIF list.
 * The media URL is not involved.
 */
fun planAudioOutput(
    options: AudioOptions,
    sourceCodec: String?,
    route: AudioRouteCapabilities,
    backend: String,
    sourcePassthrough: Boolean,
    media3CanDecode: Boolean = true,
    rejectedCodecs: Set<String> = emptySet(),
    sourceChannels: Int? = null,
    /** The current DTS-HD stream has no core frame (lossless only); it cannot become DTS core. */
    dtsCoreMissing: Boolean = false,
    media3LocalAvailable: Boolean = false,
    media3LocalEncoderAvailable: Boolean = media3LocalAvailable,
): AudioOutputPlan {
    val requested = options.normalized()
    val blocked = rejectedCodecs.mapNotNull(::normalizeSourceCodec).toSet()
    val forcedRoute = route.forcedBy(requested)
    // MPV sends bitstreams as IEC 61937. A TV's own speakers accept Dolby only as a direct
    // E-AC3/AC3 track (Media3), so MPV's packets stall the output: picture frozen, no sound.
    val liveRoute = rendererAudioRoute(forcedRoute, backend, requested).let {
        it.copy(passthrough = it.passthrough - blocked)
    }
    val forcing = forcedRoute.pcmChannels > route.pcmChannels
    val permitted = requested.permitsBitstream(sourcePassthrough)
    val confirmed = AudioCatalog.codecs.filter { it in requested.allowedCodecs && it in liveRoute.passthrough }
    val source = normalizeSourceCodec(sourceCodec)
    val mpv = backend == "mpv" || liveRoute.mpvAvailable
    // Media3 sends the DTS core itself (LocalAudioRenderer strips the DTS-HD extension).
    val media3Core = backend in setOf("auto", "media3")
    val pcmMode = if (requested.channels == "auto") when (requested.pcmChannelLimit) {
        2 -> "stereo"
        6 -> "5.1"
        8 -> "7.1"
        else -> "auto"
    } else requested.channels
    val pcmWidth = requested.pcmChannels(liveRoute.pcmChannels)
    val clipped = clipChannelMode(pcmMode, pcmWidth)
    val channels = when {
        // Auto cannot hand an eight-channel PCM stream to a six-channel sink.
        clipped == "auto" && pcmWidth < 8 && (sourceChannels ?: 0) > pcmWidth -> "5.1"
        forcing && clipped == "auto" -> forcedPcmLayout(sourceChannels, pcmWidth)
        else -> clipped
    }

    if (permitted && source != null && source in confirmed) {
        return AudioOutputPlan(
            mode = AudioOutputMode.PASSTHROUGH,
            spdifCodecs = confirmed,
            encoded = true,
            channels = "auto",
            applyDsp = false,
        )
    }

    val localEnabled = requested.localFallback != "off"
    val corePossible = requested.localFallback == "auto" && permitted && source == "dts-hd" && !dtsCoreMissing &&
        "dts" in confirmed && "dts-hd" !in confirmed && (mpv || media3Core)
    if (corePossible) {
        return AudioOutputPlan(
            mode = AudioOutputMode.DTS_CORE,
            spdifCodecs = confirmed,
            encoded = true,
            needsMpv = backend != "mpv" && !media3Core,
            channels = "auto",
            applyDsp = false,
        )
    }

    // PCM preserves the decoded channels without another lossy encode. AC3 is useful for
    // routes such as ARC/SPDIF that accept compressed surround but only stereo PCM.
    val nativeAc3 = media3Core && media3LocalAvailable && media3LocalEncoderAvailable
    val encodePossible = (requested.transcodesAc3(sourcePassthrough, sourceChannels,
        liveRoute.pcmChannels, "ac3" in confirmed) && (mpv || nativeAc3)) ||
        (backend == "mpv" || nativeAc3) && bitstreamFailureKeepsSurround(requested, source, blocked,
            sourcePassthrough, sourceChannels, liveRoute.pcmChannels, "ac3" in confirmed)
    if (encodePossible) {
        return AudioOutputPlan(
            mode = AudioOutputMode.LOCAL_AC3,
            spdifCodecs = emptyList(),
            encoded = true,
            needsMpv = backend != "mpv" && !nativeAc3,
            channels = "5.1",
            applyDsp = !nativeAc3,
            heavyAudio = true,
        )
    }

    // VLC's Android sink offers only unrestricted PCM or stereo, not a 5.1 cap.
    // Honour an inherited cap safely instead of advertising a limit the sink ignores.
    val vlcPcmLimit = backend == "vlc" && channels == "5.1" && liveRoute.pcmChannels > 6
    val dsp = requested.eqEnabled || requested.dialogue > 0 || requested.night || requested.normalize || requested.upmix
    return AudioOutputPlan(
        mode = AudioOutputMode.PCM,
        channels = if (vlcPcmLimit) "stereo" else channels,
        pcmLimitFallback = vlcPcmLimit,
        applyDsp = true,
        needsMpv = localEnabled && backend in setOf("auto", "media3") && !media3CanDecode &&
            !media3LocalAvailable && liveRoute.mpvAvailable,
        heavyAudio = dsp,
    )
}

/**
 * The source's own bitstream failed on this output (this playback or remembered), the output
 * takes only stereo PCM but confirms AC3. Then the renderer's own encoder (mpv, or Media3's local
 * FFmpeg encoder) sends 5.1 AC3 instead of a stereo downmix, even with the AC3 switch off (E-AC3
 * over a TV's ARC to a soundbar is the usual case). Applies only after such a failure, so a
 * working passthrough or PCM plan never changes. A failed AC3 encode rejects "ac3" (mpv) or marks
 * the encoder failed (Media3) in turn, and the next plan is PCM. VLC has no encoder of its own.
 */
internal fun bitstreamFailureKeepsSurround(
    options: AudioOptions, source: String?, blocked: Set<String>, sourcePassthrough: Boolean,
    sourceChannels: Int?, routePcmChannels: Int, ac3Confirmed: Boolean,
): Boolean = source != null && source != "ac3" && source in blocked && ac3Confirmed &&
    options.localFallback == "auto" && options.permitsBitstream(sourcePassthrough) &&
    options.pcmChannels(routePcmChannels) <= 2 && (sourceChannels ?: 0) > 2

fun visibleBitstreamCodecs(route: AudioRouteCapabilities): List<String> =
    AudioCatalog.codecs.filter { it in route.passthrough }

/** Channel mix choices. 5.1/7.1 live in "PCM-Kanäle" only (one setting per purpose). */
@Suppress("UNUSED_PARAMETER")
fun visibleChannelModes(route: AudioRouteCapabilities): List<String> = listOf("auto", "stereo", "mono", "left", "right")

/** Immutable snapshot: codec rejection and source facts must be read together. */
internal data class AudioCodecRejectSnapshot(
    val rejected: Set<String> = emptySet(),
    val dtsCoreMissing: Boolean = false,
    val version: Int = 0,
    val sourceKey: Any? = null,
    val dtsKey: Any? = null,
    val decoderToken: Any? = null,
    val retired: Boolean = false,
)

/** One playback owner, never process-global. Decoder callbacks carry their own token. */
internal class AudioCodecRejects {
    private val state = java.util.concurrent.atomic.AtomicReference(AudioCodecRejectSnapshot())

    val version: Int get() = state.get().version
    val dtsCoreMissing: Boolean get() = current().dtsCoreMissing

    internal fun current(sourceKey: Any? = null): AudioCodecRejectSnapshot {
        val snapshot = state.get()
        val key = sourceKey ?: snapshot.sourceKey
        val rejected = if (sourceKey == null || snapshot.sourceKey == null || snapshot.sourceKey == key)
            snapshot.rejected else emptySet()
        val missing = snapshot.dtsCoreMissing && snapshot.dtsKey == key
        return if (rejected == snapshot.rejected && missing == snapshot.dtsCoreMissing) snapshot
        else snapshot.copy(rejected = rejected, dtsCoreMissing = missing)
    }

    private inline fun change(transform: (AudioCodecRejectSnapshot) -> AudioCodecRejectSnapshot): Boolean {
        while (true) {
            val old = state.get()
            val next = transform(old)
            if (next == old) return false
            if (state.compareAndSet(old, next.copy(version = old.version + 1))) return true
        }
    }

    /** A selected stream change clears sink failures. A decoder may already have inspected
     * the incoming format before the UI receives onTracksChanged. Keep only matching facts. */
    fun selectStream(key: Any): Boolean {
        return change { old ->
            if (old.retired || old.sourceKey == key) old
            else old.copy(
                sourceKey = key,
                rejected = if (old.sourceKey == null) old.rejected else emptySet(),
                dtsCoreMissing = old.dtsCoreMissing && old.dtsKey == key,
                dtsKey = old.dtsKey.takeIf { it == key },
            )
        }
    }

    fun clear() { change { if (it.retired) it else AudioCodecRejectSnapshot(version = it.version) } }

    /** The output is back; missing DTS core remains a source fact. */
    fun clearOutputRejects() { change { if (it.retired) it else it.copy(rejected = emptySet()) } }

    fun beginDecoder(key: Any): Any {
        val token = Any()
        change { old ->
            if (old.retired) old else old.copy(
                decoderToken = token,
                dtsCoreMissing = old.dtsCoreMissing && old.dtsKey == key,
                dtsKey = key,
            )
        }
        return token
    }

    fun markDtsCoreMissing(key: Any? = null, token: Any? = null) {
        change { old ->
            if (old.retired || token != null && (old.decoderToken !== token || old.dtsKey != key)) old
            else old.copy(dtsCoreMissing = true, dtsKey = key ?: old.sourceKey)
        }
    }

    fun finishDecoder(token: Any) {
        change { if (it.decoderToken === token) it.copy(decoderToken = null) else it }
    }

    fun reject(codec: String?) {
        val key = normalizeSourceCodec(codec) ?: return
        change { if (it.retired) it else it.copy(rejected = it.rejected + key) }
    }

    /** Called before a released owner is handed off. Facts are frozen, never shared mutably. */
    fun retire() { change { it.copy(retired = true, decoderToken = null) } }

    fun restore(previous: AudioCodecRejects, retainOutput: Boolean) {
        val snapshot = previous.state.get()
        change { old ->
            if (old.retired) old else snapshot.copy(
                rejected = if (retainOutput) snapshot.rejected else emptySet(),
                decoderToken = null, retired = false, version = old.version,
            )
        }
    }

    fun snapshot(): Set<String> = current().rejected
}

/** One automatic MPV hand-off per stream, so a failed MPV init cannot bounce forever. */
internal class AudioEngineRedirectGuard {
    private var consumedKey: Any? = null

    fun reset() { consumedKey = null }

    fun once(key: Any): Boolean {
        if (consumedKey == key) return false
        consumedKey = key
        return true
    }
}
