package com.ambient.tv.ui.player.backend

import com.ambient.tv.ui.player.AudioPassthroughPolicy
import com.ambient.tv.ui.player.AudioOutputPlan
import com.ambient.tv.ui.player.AudioOutputMode
import kotlin.math.log10

internal fun vlcEncodedDevice(codecs: Collection<String>): String {
    val mask = codecs.mapNotNull { AudioPassthroughPolicy.encodingForCodec(it) }
        .fold(0L) { mask, encoding -> mask or (1L shl encoding) }
    return "encoded:$mask"
}

/** The LibVLC device name is a requested transport, not evidence of an active AudioTrack. */
internal fun vlcRequestedAudioDevice(plan: AudioOutputPlan, pcmChannels: Int): String =
    if (plan.mode == AudioOutputMode.PASSTHROUGH) vlcEncodedDevice(plan.spdifCodecs)
    else if (plan.channels in setOf("stereo", "mono", "left", "right") || pcmChannels < 6) "stereo"
    else "pcm"

/** After a refusal, try a strictly narrower transport. Stereo is terminal. */
internal enum class VlcAudioDeviceFallback { PCM, STEREO, NONE }

internal fun vlcAudioDeviceFallback(rejectedDevice: String, fallbackEnabled: Boolean): VlcAudioDeviceFallback =
    when {
        !fallbackEnabled -> VlcAudioDeviceFallback.NONE
        rejectedDevice.startsWith("encoded:") -> VlcAudioDeviceFallback.PCM
        rejectedDevice == "pcm" -> VlcAudioDeviceFallback.STEREO
        else -> VlcAudioDeviceFallback.NONE
    }

/** Acknowledgement uses the selected ID, not the native setter's return value alone. */
internal fun vlcAudioTrackSelectionSettled(requested: Int, actual: Int, checks: Int): Boolean =
    requested == actual || checks >= 20

/** Worst coherent peak of VLC simple.c's unnormalised channel matrices. */
internal fun vlcDownmixHeadroomDb(channels: Int?): Float {
    val peak = when (channels) {
        1, 2 -> 1.0
        3 -> 1.5
        4 -> 2.5
        5, 6 -> 1.0 + 2.0 * 0.707107
        8 -> 1.5 + 0.707107
        else -> 2.0 + 2.0 * 0.707107
    }
    return (20.0 * log10(peak)).toFloat()
}
