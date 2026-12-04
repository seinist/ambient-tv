package com.ambient.tv.ui.sound

import kotlin.math.*

/**
 * A frozen copy of the original mono renderer. Designs that use none of the extended
 * parameters must keep sounding exactly like this, on both channels.
 */
internal object LegacyNavSoundRenderer {
    const val RATE = 24000
    fun pcm(design: NavSoundDesign, kind: UiSound): ShortArray {
        val d = design.normalized()
        val dryMs = d.lengthMs + d.releaseMs
        val tail = max(if (d.reverb > 0) d.tailMs else 0, if (d.echo > 0) d.echoMs * 8 else 0)
        val samples = FloatArray((dryMs + tail) * RATE / 1000)
        val dryCount = dryMs * RATE / 1000
        var phase = 0.0
        for (i in 0 until dryCount) {
            val ms = i * 1000.0 / RATE
            val attack = min(1.0, ms / d.attackMs)
            val release = if (ms <= d.lengthMs) 1.0 else ((dryMs - ms) / d.releaseMs).coerceIn(0.0, 1.0).pow(2)
            val glide = when (kind) {
                UiSound.SELECT, UiSound.TOGGLE_ON -> 1.0 + .08 * ms / dryMs
                UiSound.BACK, UiSound.TOGGLE_OFF -> 1.0 - .12 * ms / dryMs
                else -> 1.0
            }
            phase += 2 * PI * d.pitchHz * glide / RATE
            val detuned = sin(phase * 2.0.pow(d.detune / 1200.0))
            val voice = when (d.voice) {
                "bell" -> .75 * sin(phase) + .25 * sin(phase * 2.01) * exp(-ms / 100)
                "pad" -> .6 * sin(phase) + .25 * detuned + .15 * sin(phase / 2)
                else -> .85 * sin(phase) + .15 * detuned
            }
            val chord = if (kind == UiSound.SUCCESS) .7 * voice + .3 * sin(phase * 1.5) else voice
            samples[i] = (chord * attack * release * .45).toFloat()
        }
        val dry = samples.copyOf(dryCount)
        if (d.echo > 0) for (tap in 1..8) {
            val offset = d.echoMs * RATE / 1000 * tap
            val gain = d.echo / 100f * (d.feedback / 100f).pow(tap - 1)
            for (i in dry.indices) if (i + offset < samples.size) samples[i + offset] += dry[i] * gain
        }
        if (d.reverb > 0) {
            // Four damped feedback delays produce a diffuse tail instead of a second click.
            for (delayMs in listOf(29, 37, 43, 53)) {
                val offset = ((delayMs + d.room * .45) * RATE / 1000).toInt()
                val buffer = FloatArray(offset)
                val decay = .001.pow(offset.toDouble() / (d.tailMs * RATE / 1000)).toFloat()
                var damp = 0f
                for (i in samples.indices) {
                    val position = i % offset
                    damp += (buffer[position] - damp) * (1f - d.warmth * .006f)
                    buffer[position] = (if (i < dry.size) dry[i] else 0f) + damp * decay
                    samples[i] += damp * d.reverb / 400f
                }
            }
        }
        var filtered = 0f
        val alpha = (1 - exp(-2 * PI * (8000 - d.warmth * 65) / RATE)).toFloat()
        return ShortArray(samples.size) { i ->
            filtered += alpha * (samples[i] - filtered)
            val fade = min(1f, (samples.size - 1 - i) / (RATE * .02f))
            (tanh(filtered.toDouble()) * fade * d.volume / 100 * 32767).roundToInt().coerceIn(-32767, 32767).toShort()
        }
    }

}
