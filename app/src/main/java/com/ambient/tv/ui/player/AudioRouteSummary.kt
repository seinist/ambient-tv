package com.ambient.tv.ui.player

import android.media.AudioDeviceInfo
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.ambient.tv.R
import com.ambient.tv.data.local.AudioOptions

/** What kind of output the sound currently leaves through, for the plain-language summary. */
internal enum class AudioOutputKind(@StringRes val label: Int) {
    HDMI_EARC(R.string.audio_output_kind_hdmi_earc),
    HDMI_ARC(R.string.audio_output_kind_hdmi_arc),
    HDMI(R.string.audio_output_kind_hdmi),
    OPTICAL(R.string.audio_output_kind_optical),
    USB(R.string.audio_output_kind_usb),
    BLUETOOTH(R.string.audio_output_kind_bluetooth),
    HEADPHONES(R.string.audio_output_kind_headphones),
    SPEAKER(R.string.audio_output_kind_speaker),
    OTHER(R.string.audio_output_kind_other),
}

private fun kindOf(type: Int): AudioOutputKind = when (type) {
    AudioDeviceInfo.TYPE_HDMI_EARC -> AudioOutputKind.HDMI_EARC
    AudioDeviceInfo.TYPE_HDMI_ARC -> AudioOutputKind.HDMI_ARC
    AudioDeviceInfo.TYPE_HDMI -> AudioOutputKind.HDMI
    AudioDeviceInfo.TYPE_LINE_DIGITAL -> AudioOutputKind.OPTICAL
    AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_ACCESSORY -> AudioOutputKind.USB
    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
    AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_HEARING_AID -> AudioOutputKind.BLUETOOTH
    AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_LINE_ANALOG -> AudioOutputKind.HEADPHONES
    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> AudioOutputKind.SPEAKER
    else -> AudioOutputKind.OTHER
}

/** The routed devices by priority: a digital link names the output even when the speaker is listed too. */
internal fun audioOutputKind(types: List<Int>): AudioOutputKind? =
    types.map(::kindOf).minByOrNull { it.ordinal }

/** Plain facts for "Lautsprecher 2ch · Bitstream aus"; kept free of resources so it can be tested. */
internal data class AudioRouteSummary(
    val kind: AudioOutputKind?,
    val channels: Int,
    val bitstream: Boolean,
    /** 6 or 8 when "Passthrough erzwingen"/the PCM channel setting raised the width above what the output reports. */
    val forcedChannels: Int = 0,
    /** Passthrough is off although the output confirms encoded formats and PCM stays below 5.1. */
    val stereoMixHint: Boolean = false,
    /** null for global defaults: there is no selected playback to plan. */
    val plannedMode: AudioOutputMode? = null,
)

internal fun audioRouteSummary(
    route: AudioRouteCapabilities,
    options: AudioOptions,
    bitstreamPermitted: Boolean,
    sourceChannels: Int?,
    forcedChannelsFailed: Boolean = false,
    rejectedCodecs: Set<String> = emptySet(),
    plan: AudioOutputPlan? = null,
    forceStereoPcm: Boolean = false,
): AudioRouteSummary {
    val effective = when {
        forceStereoPcm -> options.withoutForcing().copy(output = "pcm", channels = "stereo", pcmChannelLimit = 2)
        forcedChannelsFailed -> options.withoutForcing()
        else -> options
    }
    val forced = route.forcedBy(effective)
    val pcm = effective.pcmChannels(route.pcmChannels)
    val plannedPcm = when (plan?.channels) {
        "stereo", "mono", "left", "right" -> 2
        "5.1" -> minOf(6, pcm)
        "7.1" -> minOf(8, pcm)
        else -> pcm
    }
    val confirmed = route.passthrough.any { it !in rejectedCodecs }
    val bitstream = plan?.encoded ?: (bitstreamPermitted &&
        forced.passthrough.any { it in effective.allowedCodecs && it !in rejectedCodecs })
    return AudioRouteSummary(
        kind = audioOutputKind(route.outputTypes),
        channels = plannedPcm,
        bitstream = bitstream,
        forcedChannels = if (plannedPcm > route.pcmChannels && forced.pcmChannels > route.pcmChannels) forced.pcmChannels else 0,
        stereoMixHint = !bitstream && confirmed && plannedPcm < 6 &&
            (sourceChannels == null || sourceChannels > 2),
        plannedMode = plan?.mode,
    )
}

@Composable
internal fun audioRouteSummaryText(summary: AudioRouteSummary): String {
    val output = stringResource((summary.kind ?: AudioOutputKind.OTHER).label)
    val bitstream = stringResource(when {
        summary.plannedMode != null && summary.bitstream -> R.string.audio_route_bitstream_planned
        summary.plannedMode != null -> R.string.audio_route_pcm_planned
        summary.bitstream -> R.string.audio_route_bitstream_on
        else -> R.string.audio_route_bitstream_off
    })
    val forced = if (summary.forcedChannels > 0) " " + stringResource(R.string.audio_route_forced,
        if (summary.forcedChannels >= 8) "7.1" else "5.1") else ""
    val width = stringResource(R.string.audio_route_pcm_capacity, summary.channels)
    return "$output · $width$forced · $bitstream"
}

@Composable
internal fun audioRouteSummaryText(session: AudioSession): String = audioRouteSummaryText(sessionRouteSummary(session))

internal fun sessionRouteSummary(session: AudioSession): AudioRouteSummary = audioRouteSummary(
    route = session.effectiveRoute,
    options = session.options,
    bitstreamPermitted = session.options.permitsBitstream(session.sourcePassthrough),
    sourceChannels = session.sourceChannels,
    forcedChannelsFailed = session.forcedChannelsFailed,
    rejectedCodecs = session.codecRejects.snapshot(),
    plan = session.outputPlan(),
    forceStereoPcm = session.forceStereoPcm,
)
