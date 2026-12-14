package com.ambient.tv.ui.player

import com.ambient.tv.data.local.AudioOptions
import com.ambient.tv.data.local.AudioSettings

/** Immutable user intent, independent of the released player's decoder and error state. */
internal data class AudioConversionRestart(
    val settings: AudioSettings,
    val titleDelayMs: Int?,
    val streamId: Long?,
    val absolutePositionMs: Long,
    val wasServerConverted: Boolean,
    val performanceHint: Boolean,
    val showFpsOverlay: Boolean,
    val showFrameDropOverlay: Boolean,
    val showFrameDropHistory: Boolean,
) {
    fun restore(session: AudioSession) {
        session.restoreProfile(settings)
        session.restoreTitleDelay(titleDelayMs)
        session.performanceHint = performanceHint
        session.showFpsOverlay = showFpsOverlay
        session.showFrameDropOverlay = showFrameDropOverlay
        session.showFrameDropHistory = showFrameDropHistory
    }
}

internal fun AudioSession.conversionRestart(
    streamId: Long?, positionMs: Long, timelineOffsetMs: Long, wasServerConverted: Boolean,
): AudioConversionRestart = AudioConversionRestart(settings, titleDelayMs, streamId,
    (positionMs + timelineOffsetMs).coerceAtLeast(0L), wasServerConverted, performanceHint, showFpsOverlay,
    showFrameDropOverlay, showFrameDropHistory)

/** Main-thread request ownership: cancellation/late completion must never clear a newer request. */
internal class ServerAudioRequestOwner {
    private var generation = 0L
    private var active: Long? = null
    val inFlight: Boolean get() = active != null

    fun begin(): Long? {
        if (inFlight) return null
        return (++generation).also { active = it }
    }

    fun current(ticket: Long): Boolean = active == ticket

    fun finish(ticket: Long): Boolean {
        if (!current(ticket)) return false
        active = null
        return true
    }

    fun invalidate() { active = null }
}

/** Only transport edits need a new server URL; DSP/delay edits remain local. */
internal fun audioConversionRequiresReload(old: AudioOptions, next: AudioOptions): Boolean =
    old.conversionLocation != next.conversionLocation ||
        ((old.conversionLocation == "server" || next.conversionLocation == "server") &&
            (old.localAc3 != next.localAc3 || old.pcmChannelLimit != next.pcmChannelLimit || old.forceChannels != next.forceChannels ||
                old.output != next.output || old.channels != next.channels ||
                old.allowedCodecs != next.allowedCodecs || old.localFallback != next.localFallback))

/** Android MediaCodec is not authoritative for native renderers. Defer unknown
 * native decode support to runtime recovery rather than preemptively re-encoding. */
internal fun serverAudioPreflightSupported(backend: String, platformSupported: Boolean, localDecoderAvailable: Boolean): Boolean =
    backend in setOf("mpv", "vlc") || platformSupported || localDecoderAvailable

/** Server conversion is an explicit fallback preference, not a request to re-encode
 * audio that the selected renderer can already play at the requested channel width. */
internal fun shouldConvertAudioOnServer(
    options: AudioOptions, sourceCodec: String?, sourceChannels: Int?,
    route: AudioRouteCapabilities, sourceSupported: Boolean, sourcePassthrough: Boolean = false,
    rejectedCodecs: Set<String> = emptySet(),
): Boolean {
    val requested = options.normalized()
    if (requested.conversionLocation != "server" || requested.localFallback == "off") return false
    val codec = normalizeSourceCodec(sourceCodec)
    val forced = route.forcedBy(requested)
    val rejects = rejectedCodecs
    if (requested.permitsBitstream(sourcePassthrough) && codec != null &&
        codec in forced.passthrough && codec in requested.allowedCodecs && codec !in rejects) return false
    // A missing PCM decoder does not rule out a confirmed bitstream transport.
    if (!sourceSupported) return true
    val source = sourceChannels ?: return false
    if (source <= 2 || requested.channels in STEREO_MIXES) return false
    // A supported decoder can mix to PCM locally; a lossy server AAC encode cannot improve
    // that. Only convert a supported source when encoded output preserves additional channels.
    val pcm = requested.pcmChannels(route.pcmChannels)
    val target = serverAudioTargetForSnapshot(requested, route, source, sourcePassthrough, rejects)
    return pcm < minOf(source, 6) && serverAudioTargetIsEncoded(target) && target != codec
}

/** A refused server URL must not be retried on every silent-audio callback. */
internal fun shouldAttemptServerAudioRecovery(
    options: AudioOptions, supported: Boolean, alreadyConverted: Boolean, rejected: Boolean,
): Boolean = options.conversionLocation == "server" && options.localFallback != "off" &&
    supported && !alreadyConverted && !rejected

/**
 * The options a server conversion has to respect in the current playback: after a rejected
 * forced 5.1/7.1 the output follows the route again, and after a failed multichannel or
 * bitstream output only stereo PCM is left. The saved profile is not changed.
 */
internal fun serverConversionOptions(options: AudioOptions, forceStereoPcm: Boolean, forcedChannelsFailed: Boolean): AudioOptions =
    when {
        forceStereoPcm -> options.copy(output = "pcm", forceChannels = 0, pcmChannelLimit = 2, localAc3 = false)
        // Forcing is a minimum capability override, not the independent PCM ceiling.
        // Match AudioSession.outputPlan(): a rejected override must not widen the user's cap.
        forcedChannelsFailed -> options.withoutForcing()
        else -> options
    }

internal fun serverAudioTarget(options: AudioOptions, route: AudioRouteCapabilities, sourceChannels: Int?,
                               sourcePassthrough: Boolean = false, rejectedCodecs: Set<String> = emptySet()): String {
    return serverAudioTargetForSnapshot(options.normalized(), route, sourceChannels, sourcePassthrough, rejectedCodecs)
}

/** A single immutable rejection snapshot governs both source and replacement decisions. */
private fun serverAudioTargetForSnapshot(
    requested: AudioOptions, route: AudioRouteCapabilities, sourceChannels: Int?,
    sourcePassthrough: Boolean, rejects: Set<String>,
): String {
    val forced = route.forcedBy(requested)
    fun confirmed(codec: String) = codec in forced.passthrough && codec in requested.allowedCodecs && codec !in rejects
    val source = sourceChannels ?: 0
    val pcm = requested.pcmChannels(route.pcmChannels)
    val surroundMix = requested.channels !in STEREO_MIXES
    val encodedAllowed = requested.localFallback == "auto" && requested.permitsBitstream(sourcePassthrough) && surroundMix
    // Multichannel source, only stereo PCM, but the output confirms AC3: the server sends
    // 5.1 AC3 instead of a stereo downmix (the server path needs no separate AC3 switch).
    if (encodedAllowed && source > 2 && pcm <= 2 && confirmed("ac3")) return "ac3"
    // Multichannel source, PCM output narrower than the source, but the receiver confirms E-AC3:
    // let the server send 5.1 E-AC3 instead of a downmix.
    if (encodedAllowed && source > 2 && pcm < minOf(source, 6) && confirmed("eac3")) return "eac3"
    // AC3 also preserves surround on intermediate-width PCM routes (e.g. quad).
    if (encodedAllowed && source > 2 && pcm < minOf(source, 6) && confirmed("ac3")) return "ac3"
    return "aac"
}

private val STEREO_MIXES = setOf("stereo", "mono", "left", "right")

/** Codecs from [serverAudioTarget] that leave the device as bitstream. */
internal fun serverAudioTargetIsEncoded(codec: String?): Boolean = codec == "ac3" || codec == "eac3"

/**
 * Channel ceiling sent with a server conversion: the output's PCM width (raised by "Kanäle
 * erzwingen", lowered by the PCM limit), never more than the source. AC3/E-AC3 always ask for 5.1.
 */
internal fun serverAudioChannels(options: AudioOptions, route: AudioRouteCapabilities, sourceChannels: Int?, codec: String): Int {
    val requested = options.normalized()
    if (serverAudioTargetIsEncoded(codec)) return 6
    if (requested.channels in STEREO_MIXES) return 2
    val pcm = requested.pcmChannels(route.pcmChannels).coerceIn(2, 8)
    val source = sourceChannels?.takeIf { it > 0 } ?: return pcm
    return minOf(pcm, source).coerceAtLeast(2)
}

/**
 * Audio channels for the full H.264/AAC video fallback: the same width as an audio-only server
 * conversion, so a 5.1/7.1 output keeps surround instead of a forced stereo mix.
 */
internal fun videoFallbackAudioChannels(options: AudioOptions, route: AudioRouteCapabilities, sourceChannels: Int?): Int =
    serverAudioChannels(options, route, sourceChannels, "aac")
