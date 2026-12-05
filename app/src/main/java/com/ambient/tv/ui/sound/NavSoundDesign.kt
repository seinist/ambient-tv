package com.ambient.tv.ui.sound

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

/**
 * One navigation sound. The first fifteen fields are the original engine; every later field
 * defaults to a neutral value, so stored and exported sets from before the extended engine
 * render exactly as they did (see LegacyNavSoundRenderer in the tests).
 */
@Serializable
data class NavSoundDesign(
    val enabled: Boolean = true,
    val voice: String = "sine",
    val pitchHz: Int = 440,
    val lengthMs: Int = 140,
    val attackMs: Int = 15,
    val releaseMs: Int = 100,
    val warmth: Int = 65,
    val detune: Int = 8,
    val reverb: Int = 20,
    val room: Int = 50,
    val tailMs: Int = 800,
    val echo: Int = 0,
    val echoMs: Int = 180,
    val feedback: Int = 25,
    val volume: Int = 70,
    /** Envelope: fall to [sustain] % over this time after the attack; 0 holds the level. */
    val decayMs: Int = 0,
    val sustain: Int = 100,
    /** FM voice: modulator ratio in hundredths and modulation index in tenths. */
    val fmRatio: Int = 200,
    val fmIndex: Int = 30,
    /** Breath/air layer, 0–100 %. */
    val noise: Int = 0,
    /** Pitch glide in cents over the note, or [GLIDE_EVENT] for the event's own glide. */
    val glide: Int = GLIDE_EVENT,
    /** Vibrato depth in cents and rate in tenths of a hertz. */
    val vibrato: Int = 0,
    val vibratoRate: Int = 55,
    /** Second note in semitones (0 none), or [INTERVAL_EVENT] for the original success chord. */
    val interval: Int = INTERVAL_EVENT,
    val intervalDelayMs: Int = 0,
    val intervalLevel: Int = 60,
    /** Resonant low-pass on the voice: 0 off, 1–100 ≈ 150 Hz–12 kHz; envelope in % of 4 octaves. */
    val filter: Int = 0,
    val resonance: Int = 0,
    val filterEnv: Int = 0,
    val filterEnvMs: Int = 250,
    /** One-pole high-pass, 0–100 ≈ 0–1.2 kHz. */
    val highpass: Int = 0,
    val predelayMs: Int = 0,
    /** Reverb damping, or [DAMPING_WARMTH] to follow [warmth] as the original engine did. */
    val damping: Int = DAMPING_WARMTH,
    /** Stereo width of the reverb and the detuned voice; ping-pong alternates echo repeats. */
    val width: Int = 0,
    val pingPong: Boolean = false,
    /** Soft saturation before the limiter. */
    val drive: Int = 0,
) {
    fun normalized() = copy(
        voice = voice.takeIf { it in VOICES } ?: "sine",
        pitchHz = pitchHz.coerceIn(110, 880), lengthMs = lengthMs.coerceIn(30, 1500),
        attackMs = attackMs.coerceIn(5, 300), releaseMs = releaseMs.coerceIn(10, 1000),
        warmth = warmth.coerceIn(0, 100), detune = detune.coerceIn(0, 30),
        reverb = reverb.coerceIn(0, 70), room = room.coerceIn(0, 100), tailMs = tailMs.coerceIn(100, 4000),
        echo = echo.coerceIn(0, 60), echoMs = echoMs.coerceIn(40, 600),
        feedback = feedback.coerceIn(0, 60), volume = volume.coerceIn(0, 100),
        decayMs = decayMs.coerceIn(0, 2000), sustain = sustain.coerceIn(0, 100),
        fmRatio = fmRatio.coerceIn(50, 800), fmIndex = fmIndex.coerceIn(0, 100),
        noise = noise.coerceIn(0, 100),
        glide = if (glide == GLIDE_EVENT) GLIDE_EVENT else glide.coerceIn(-1200, 1200),
        vibrato = vibrato.coerceIn(0, 100), vibratoRate = vibratoRate.coerceIn(10, 120),
        interval = if (interval == INTERVAL_EVENT) INTERVAL_EVENT else interval.coerceIn(-12, 24),
        intervalDelayMs = intervalDelayMs.coerceIn(0, 300), intervalLevel = intervalLevel.coerceIn(0, 100),
        filter = filter.coerceIn(0, 100), resonance = resonance.coerceIn(0, 100),
        filterEnv = filterEnv.coerceIn(-100, 100), filterEnvMs = filterEnvMs.coerceIn(20, 2000),
        highpass = highpass.coerceIn(0, 100), predelayMs = predelayMs.coerceIn(0, 120),
        damping = if (damping == DAMPING_WARMTH) DAMPING_WARMTH else damping.coerceIn(0, 100),
        width = width.coerceIn(0, 100), drive = drive.coerceIn(0, 100),
    )

    /** The explicit second note, if any (the original success chord is not one). */
    internal val secondNote: SecondNote?
        get() = if (interval == INTERVAL_EVENT || interval == 0) null
            else SecondNote(interval, intervalDelayMs, intervalLevel / 100.0)

    /**
     * How long this sound is audible: the dry tone(s) plus the effect tail. Echo repeats below
     * 2 % of the dry level no longer count, so a test sequence does not wait for silence.
     */
    fun audibleMs(): Int {
        val d = normalized()
        var taps = 0
        if (d.echo > 0) for (tap in 1..8) {
            if (d.echo / 100.0 * (d.feedback / 100.0).pow(tap - 1) >= .02) taps = tap
        }
        val dry = d.lengthMs + d.releaseMs + (d.secondNote?.delayMs ?: 0)
        return dry + max(if (d.reverb > 0) d.predelayMs + d.tailMs else 0, d.echoMs * taps)
    }

    companion object {
        const val GLIDE_EVENT = -10_000
        const val INTERVAL_EVENT = -100
        const val DAMPING_WARMTH = -1
        val VOICES = listOf("sine", "bell", "pad", "pluck", "felt", "marimba", "tick", "fm")

        /** The pack a new or reset bank uses. */
        const val DEFAULT_PRESET = "warm"
        val presetNames get() = PRESETS.keys.toList()

        /**
         * Each preset is a base sound plus its own rules for the events: focus and value stay
         * short, back and off fall, on rises, success answers with a two-note interval and an
         * error falls by a soft second.
         */
        fun preset(name: String, event: UiSound): NavSoundDesign {
            val (base, rules) = PRESETS[name] ?: PRESETS.getValue(DEFAULT_PRESET)
            return when (event) {
                UiSound.FOCUS -> base.copy(lengthMs = min(base.lengthMs, rules.focusMs), attackMs = min(base.attackMs, 8),
                    releaseMs = min(base.releaseMs, rules.focusMs), volume = rules.focusVolume, interval = 0)
                UiSound.BACK, UiSound.TOGGLE_OFF -> base.copy(pitchHz = base.pitchHz * 3 / 4)
                UiSound.TOGGLE_ON -> base.copy(pitchHz = base.pitchHz * 5 / 4)
                UiSound.SUCCESS -> base.copy(interval = rules.successInterval,
                    intervalDelayMs = rules.successDelayMs, intervalLevel = 70)
                UiSound.VALUE -> base.copy(lengthMs = min(base.lengthMs, rules.valueMs),
                    releaseMs = min(base.releaseMs, rules.valueMs), volume = rules.valueVolume, interval = 0)
                UiSound.ERROR -> base.copy(pitchHz = max(110, base.pitchHz * 2 / 3), warmth = min(100, base.warmth + 20),
                    glide = 0, interval = -2, intervalDelayMs = rules.errorDelayMs, intervalLevel = 80)
                else -> base
            }.normalized()
        }

        private val PRESETS: Map<String, Pair<NavSoundDesign, PresetRules>> = linkedMapOf(
            "warm" to (NavSoundDesign(width = 30) to PresetRules()),
            "glass" to (NavSoundDesign(voice = "bell", warmth = 45, reverb = 30, tailMs = 1200, predelayMs = 12,
                width = 45) to PresetRules(successInterval = 12)),
            "deep" to (NavSoundDesign(voice = "pad", pitchHz = 220, lengthMs = 300, attackMs = 60,
                releaseMs = 250, warmth = 85, reverb = 40, tailMs = 2000, echo = 15, predelayMs = 25,
                width = 55) to PresetRules(successInterval = 5, successDelayMs = 110, errorDelayMs = 160)),
            "minimal" to (NavSoundDesign(pitchHz = 520, lengthMs = 40, attackMs = 5,
                releaseMs = 35, warmth = 40, detune = 0, reverb = 0, volume = 55, highpass = 15)
                to PresetRules(successInterval = 12, successDelayMs = 50, errorDelayMs = 70)),
            "wood" to (NavSoundDesign(voice = "marimba", pitchHz = 330, lengthMs = 60,
                attackMs = 5, releaseMs = 110, warmth = 85, detune = 0, reverb = 8, room = 15, tailMs = 250,
                width = 15) to PresetRules(successInterval = 4, successDelayMs = 60, errorDelayMs = 80)),
            "crystal" to (NavSoundDesign(voice = "bell", pitchHz = 660, lengthMs = 110,
                attackMs = 10, releaseMs = 220, warmth = 15, detune = 3, reverb = 35, room = 70, tailMs = 1400,
                width = 50) to PresetRules(successInterval = 12)),
            "sonar" to (NavSoundDesign(pitchHz = 580, lengthMs = 100, attackMs = 15,
                releaseMs = 180, warmth = 35, detune = 0, reverb = 12, tailMs = 600,
                echo = 35, echoMs = 240, feedback = 35, width = 20, pingPong = true) to PresetRules()),
            "airy" to (NavSoundDesign(voice = "pad", pitchHz = 550, lengthMs = 400,
                attackMs = 100, releaseMs = 450, warmth = 30, detune = 20,
                reverb = 50, room = 90, tailMs = 2600, volume = 55, noise = 12, predelayMs = 20,
                width = 70) to PresetRules(successInterval = 5, successDelayMs = 120, errorDelayMs = 160)),
            "tape" to (NavSoundDesign(voice = "pad", pitchHz = 280, lengthMs = 180,
                attackMs = 25, releaseMs = 200, warmth = 90, detune = 16,
                reverb = 15, room = 35, tailMs = 900, echo = 40, echoMs = 160, feedback = 45,
                vibrato = 8, vibratoRate = 10, drive = 25) to PresetRules(successInterval = 4, successDelayMs = 90)),
            // Extended engine: plucked, hammered, mechanical, FM and filtered voices.
            "felt" to (NavSoundDesign(voice = "felt", pitchHz = 392, lengthMs = 220, attackMs = 5,
                releaseMs = 260, warmth = 75, detune = 0, reverb = 22, room = 40, tailMs = 1100, volume = 72,
                noise = 8, width = 25) to PresetRules(successInterval = 4, successDelayMs = 80)),
            "clockwork" to (NavSoundDesign(voice = "tick", pitchHz = 880, lengthMs = 30, attackMs = 5,
                releaseMs = 25, warmth = 20, detune = 0, reverb = 6, room = 10, tailMs = 250, volume = 62,
                highpass = 25, width = 10) to PresetRules(focusMs = 30, valueMs = 30, successInterval = 12,
                successDelayMs = 45, errorDelayMs = 70)),
            "kalimba" to (NavSoundDesign(voice = "pluck", pitchHz = 520, lengthMs = 400, attackMs = 5,
                releaseMs = 300, warmth = 55, detune = 0, reverb = 18, room = 45, tailMs = 1200,
                width = 35) to PresetRules(successInterval = 5, successDelayMs = 75)),
            "smoke" to (NavSoundDesign(voice = "bell", pitchHz = 220, lengthMs = 260, attackMs = 20,
                decayMs = 400, sustain = 40, releaseMs = 400, warmth = 92, detune = 4, filter = 45, resonance = 15,
                filterEnv = -30, filterEnvMs = 400, reverb = 45, room = 85, tailMs = 2600, predelayMs = 30,
                damping = 80, width = 60, volume = 66) to PresetRules(successInterval = 5, successDelayMs = 120,
                errorDelayMs = 160)),
            "celesta" to (NavSoundDesign(voice = "fm", pitchHz = 784, fmRatio = 350, fmIndex = 25, lengthMs = 120,
                attackMs = 5, decayMs = 250, sustain = 30, releaseMs = 300, warmth = 30, detune = 0,
                reverb = 32, room = 70, tailMs = 1600, vibrato = 4, vibratoRate = 55, width = 50)
                to PresetRules(successInterval = 12, successDelayMs = 65)),
            "alu" to (NavSoundDesign(voice = "fm", pitchHz = 660, fmRatio = 141, fmIndex = 45, lengthMs = 35,
                attackMs = 5, releaseMs = 40, warmth = 25, detune = 0, highpass = 30, reverb = 8, room = 20,
                tailMs = 300, drive = 20, volume = 58, width = 15) to PresetRules(focusMs = 35, valueMs = 30,
                successInterval = 7, successDelayMs = 50, errorDelayMs = 75)),
        )
    }
}

/** A preset's own event rules (see [NavSoundDesign.preset]). */
private data class PresetRules(
    val focusMs: Int = 60,
    val focusVolume: Int = 45,
    val valueMs: Int = 40,
    val valueVolume: Int = 40,
    val successInterval: Int = 7,
    val successDelayMs: Int = 70,
    val errorDelayMs: Int = 110,
)

internal data class SecondNote(val semitones: Int, val delayMs: Int, val level: Double)

@Serializable
data class NavSoundBank(val version: Int = 1, val sounds: Map<String, NavSoundDesign> = emptyMap(),
    val format: String = "ambient-navigation-sounds") {
    fun design(kind: UiSound) = (sounds[kind.name] ?: NavSoundDesign.preset(NavSoundDesign.DEFAULT_PRESET, kind)).normalized()
    fun with(kind: UiSound, design: NavSoundDesign) = copy(sounds = sounds + (kind.name to design.normalized()))
    fun encode(): String = codec.encodeToString(copy(version = 1, sounds = UiSound.entries.associate { it.name to design(it) }))
    companion object {
        private val codec = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        fun import(value: String): NavSoundBank {
            require(value.length <= 32768)
            val document = codec.parseToJsonElement(value) as? kotlinx.serialization.json.JsonObject ?: error("Expected object")
            require(document["format"] == kotlinx.serialization.json.JsonPrimitive("ambient-navigation-sounds"))
            require(document["version"] == kotlinx.serialization.json.JsonPrimitive(1))
            val bank = codec.decodeFromString<NavSoundBank>(value)
            require(bank.sounds.isNotEmpty() && bank.sounds.keys.all { name -> UiSound.entries.any { it.name == name } })
            require(bank.sounds.values.all { it == it.normalized() })
            return bank
        }
        fun decode(value: String): NavSoundBank = runCatching {
            require(value.length <= 32768)
            codec.decodeFromString<NavSoundBank>(value).also { require(it.version == 1) }
        }.getOrDefault(NavSoundBank())
    }
}

/** Deterministic offline synthesis. 24 kHz interleaved stereo keeps even the longest design below 1 MB.
 * All voices have click-free envelopes; the shared low-pass also darkens the effect tails.
 * With width 0 and no ping-pong both channels are identical and match the original mono engine.
 */
internal object NavSoundRenderer {
    const val RATE = 24000
    const val CHANNELS = 2

    /** Interleaved left/right samples. */
    fun pcm(design: NavSoundDesign, kind: UiSound): ShortArray {
        val d = design.normalized()
        val noteMs = d.lengthMs + d.releaseMs
        val second = d.secondNote
        val dryMs = noteMs + (second?.delayMs ?: 0)
        val tail = max(if (d.reverb > 0) d.predelayMs + d.tailMs else 0, if (d.echo > 0) d.echoMs * 8 else 0)
        val frames = (dryMs + tail) * RATE / 1000
        val left = FloatArray(frames)
        val dryCount = dryMs * RATE / 1000
        val legacyChord = kind == UiSound.SUCCESS && d.interval == NavSoundDesign.INTERVAL_EVENT
        val main = NoteVoice(d, kind, d.pitchHz.toDouble(), 0x2545F491, legacyChord)
        val upper = second?.let { NoteVoice(d, kind, d.pitchHz * 2.0.pow(it.semitones / 12.0), 0x1B873593, false) }
        val side = if (d.width > 0) FloatArray(frames) else null
        for (i in 0 until dryCount) {
            val ms = i * 1000.0 / RATE
            val value = main.sample(ms)
            if (upper == null || second == null) {
                left[i] = value.toFloat()
                side?.set(i, main.side.toFloat())
            } else {
                val high = upper.sample(ms - second.delayMs)
                val norm = 1.0 + .5 * second.level
                left[i] = ((value + high * second.level) / norm).toFloat()
                side?.set(i, ((main.side + upper.side * second.level) / norm).toFloat())
            }
        }
        val dry = left.copyOf(dryCount)
        val right = left.copyOf()
        if (side != null) for (i in 0 until dryCount) { left[i] += side[i]; right[i] -= side[i] }
        if (d.echo > 0) for (tap in 1..8) {
            val offset = d.echoMs * RATE / 1000 * tap
            val gain = d.echo / 100f * (d.feedback / 100f).pow(tap - 1)
            if (!d.pingPong) {
                for (i in dry.indices) if (i + offset < frames) {
                    left[i + offset] += dry[i] * gain
                    right[i + offset] += dry[i] * gain
                }
            } else {
                // Repeats alternate sides, a little louder so the sum matches a centred echo.
                val target = if (tap % 2 == 1) left else right
                val sideGain = gain * 1.25f
                for (i in dry.indices) if (i + offset < frames) target[i + offset] += dry[i] * sideGain
            }
        }
        if (d.reverb > 0) {
            val pre = d.predelayMs * RATE / 1000
            val dampAmount = if (d.damping == NavSoundDesign.DAMPING_WARMTH) d.warmth else d.damping
            // Four damped feedback delays produce a diffuse tail instead of a second click.
            for ((index, delayMs) in listOf(29, 37, 43, 53).withIndex()) {
                val offset = ((delayMs + d.room * .45) * RATE / 1000).toInt()
                val buffer = FloatArray(offset)
                val decay = .001.pow(offset.toDouble() / (d.tailMs * RATE / 1000)).toFloat()
                // Width spreads the four delays alternately to the sides (decorrelated stereo tail).
                val pan = if (d.width > 0) (if (index % 2 == 0) 1f else -1f) * d.width / 100f * .6f else 0f
                var damp = 0f
                for (i in 0 until frames) {
                    val position = i % offset
                    damp += (buffer[position] - damp) * (1f - dampAmount * .006f)
                    val source = i - pre
                    buffer[position] = (if (source >= 0 && source < dry.size) dry[source] else 0f) + damp * decay
                    val wet = damp * d.reverb / 400f
                    if (pan == 0f) {
                        left[i] += wet
                        right[i] += wet
                    } else {
                        left[i] += wet * (1f - pan)
                        right[i] += wet * (1f + pan)
                    }
                }
            }
        }
        val out = ShortArray(frames * CHANNELS)
        val alpha = (1 - exp(-2 * PI * (8000 - d.warmth * 65) / RATE)).toFloat()
        val highpass = if (d.highpass > 0) exp(-2 * PI * d.highpass * 12.0 / RATE).toFloat() else 0f
        val driveGain = 1.0 + d.drive * .04
        val driveTrim = 1.0 - d.drive * .0025
        for ((channel, samples) in listOf(left, right).withIndex()) {
            var filtered = 0f
            var hpOut = 0f
            var hpIn = 0f
            for (i in 0 until frames) {
                filtered += alpha * (samples[i] - filtered)
                var shaped = filtered
                if (d.highpass > 0) {
                    hpOut = highpass * (hpOut + shaped - hpIn)
                    hpIn = shaped
                    shaped = hpOut
                }
                val fade = min(1f, (frames - 1 - i) / (RATE * .02f))
                val limited = if (d.drive > 0) tanh(shaped * driveGain) * driveTrim else tanh(shaped.toDouble())
                out[i * CHANNELS + channel] = (limited * fade * d.volume / 100 * 32767).roundToInt()
                    .coerceIn(-32767, 32767).toShort()
            }
        }
        return out
    }

    fun wav(design: NavSoundDesign, kind: UiSound): ByteArray {
        val pcm = pcm(design, kind)
        return ByteBuffer.allocate(44 + pcm.size * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt(36 + pcm.size * 2); put("WAVEfmt ".toByteArray())
            putInt(16); putShort(1); putShort(CHANNELS.toShort()); putInt(RATE); putInt(RATE * 2 * CHANNELS)
            putShort((2 * CHANNELS).toShort()); putShort(16); put("data".toByteArray()); putInt(pcm.size * 2)
            pcm.forEach { putShort(it) }
        }.array()
    }
}

/**
 * One note of a sound: voice, envelope, glide, vibrato and the optional resonant filter.
 * The sine, bell and pad voices and the envelope keep the original arithmetic exactly.
 */
private class NoteVoice(
    private val d: NavSoundDesign,
    private val kind: UiSound,
    private val pitch: Double,
    seed: Int,
    private val legacyChord: Boolean,
) {
    private val noteMs = d.lengthMs + d.releaseMs
    private var phase = 0.0
    private var random = seed
    private var lastNoise = 0.0
    private var softNoise = 0.0
    private var low1 = 0.0
    private var low2 = 0.0
    /** Stereo part of the detuned voice for this sample, already enveloped. */
    var side = 0.0
        private set
    private val string: FloatArray? = if (d.voice == "pluck") FloatArray(max(2, (NavSoundRenderer.RATE / pitch).roundToInt())).also { line ->
        var previous = 0f
        for (i in line.indices) {
            val value = noise().toFloat()
            line[i] = .5f * (value + previous)
            previous = value
        }
    } else null
    private var stringIndex = 0

    private fun noise(): Double {
        var x = random
        x = x xor (x shl 13)
        x = x xor (x ushr 17)
        x = x xor (x shl 5)
        random = x
        return x / 2147483648.0
    }

    fun sample(local: Double): Double {
        if (local < 0.0) { side = 0.0; return 0.0 }
        val attack = min(1.0, local / d.attackMs)
        val release = if (local <= d.lengthMs) 1.0 else ((noteMs - local) / d.releaseMs).coerceIn(0.0, 1.0).pow(2)
        val glide = if (d.glide == NavSoundDesign.GLIDE_EVENT) when (kind) {
            UiSound.SELECT, UiSound.TOGGLE_ON -> 1.0 + .08 * local / noteMs
            UiSound.BACK, UiSound.TOGGLE_OFF -> 1.0 - .12 * local / noteMs
            else -> 1.0
        } else 2.0.pow(d.glide / 1200.0 * local / noteMs)
        if (d.vibrato > 0) {
            val vibrato = 2.0.pow(d.vibrato * sin(2 * PI * d.vibratoRate / 10.0 * local / 1000.0) / 1200.0)
            phase += 2 * PI * pitch * glide * vibrato / NavSoundRenderer.RATE
        } else {
            phase += 2 * PI * pitch * glide / NavSoundRenderer.RATE
        }
        val detuned = sin(phase * 2.0.pow(d.detune / 1200.0))
        var voice = when (d.voice) {
            "bell" -> .75 * sin(phase) + .25 * sin(phase * 2.01) * exp(-local / 100)
            "pad" -> .6 * sin(phase) + .25 * detuned + .15 * sin(phase / 2)
            "pluck" -> pluck()
            "felt" -> felt(local)
            "marimba" -> marimba(local)
            "tick" -> tick(local)
            "fm" -> fm(local)
            else -> .85 * sin(phase) + .15 * detuned
        }
        if (d.noise > 0) voice += breath() * d.noise / 100.0 * .5 * (.35 + .65 * exp(-local / 25))
        if (legacyChord) voice = .7 * voice + .3 * sin(phase * 1.5)
        if (d.filter > 0) voice = filter(voice, local)
        val level = if (d.decayMs > 0) {
            val sustain = d.sustain / 100.0
            attack * (sustain + (1 - sustain) * exp(-3 * max(0.0, local - d.attackMs) / d.decayMs))
        } else attack
        val detunedShare = when (d.voice) { "pad" -> .25; "sine" -> .15; else -> 0.0 }
        side = if (d.width > 0 && detunedShare > 0) detuned * detunedShare * d.width / 100.0 * level * release * .45 else 0.0
        return voice * level * release * .45
    }

    /** Karplus–Strong: a noise-filled delay line, averaged and slightly damped every pass. */
    private fun pluck(): Double {
        val line = checkNotNull(string)
        val next = (stringIndex + 1) % line.size
        val output = line[stringIndex].toDouble()
        line[stringIndex] = .5f * (line[stringIndex] + line[next]) * .996f
        stringIndex = next
        return output * 1.6
    }

    /** A felt hammer on a slightly stiff string: soft, inharmonic partials that die faster up high. */
    private fun felt(local: Double): Double {
        var sum = 0.0
        for (n in 1..6) {
            val stretch = n * sqrt(1 + .0004 * n * n)
            sum += sin(phase * stretch) * exp(-(n - 1) * .55) * exp(-local * n / 900)
        }
        softNoise += (noise() - softNoise) * .08
        return sum * .62 + softNoise * exp(-local / 6) * .9
    }

    /** A wooden bar: the tuned fourth and tenth modes fade quickly, a short mallet click on top. */
    private fun marimba(local: Double): Double =
        (sin(phase) + .28 * sin(phase * 3.99) * exp(-local / 120) + .09 * sin(phase * 9.2) * exp(-local / 40)) *
            exp(-local / 700) * .85 + noise() * exp(-local / 1.5) * .12

    /** A mechanical tick: bright filtered noise and a short metallic ring at twice the pitch. */
    private fun tick(local: Double): Double {
        val value = noise()
        val bright = value - lastNoise
        lastNoise = value
        return bright * .5 * exp(-local / 2.5) + sin(phase * 2) * .6 * exp(-local / 7)
    }

    /** Two-operator FM; the index falls during the note, so the tone opens bright and settles. */
    private fun fm(local: Double): Double {
        val index = d.fmIndex / 10.0 * (.25 + .75 * exp(-local / (d.lengthMs * .6 + 20)))
        return sin(phase + index * sin(phase * d.fmRatio / 100.0)) * .9
    }

    private fun breath(): Double {
        softNoise += (noise() - softNoise) * .35
        return softNoise
    }

    /** Zero-delay-feedback state-variable low-pass (stable up to Nyquist), with a cutoff envelope. */
    private fun filter(input: Double, local: Double): Double {
        val base = 150.0 * 2.0.pow(d.filter / 100.0 * 6.3)
        val octaves = d.filterEnv / 100.0 * 4 * exp(-local / d.filterEnvMs)
        val cutoff = (base * 2.0.pow(octaves)).coerceIn(30.0, NavSoundRenderer.RATE * .45)
        val g = tan(PI * cutoff / NavSoundRenderer.RATE)
        val k = 2 - 1.9 * d.resonance / 100.0
        val a1 = 1 / (1 + g * (g + k))
        val a2 = g * a1
        val a3 = g * a2
        val v3 = input - low2
        val v1 = a1 * low1 + a2 * v3
        val v2 = low2 + a2 * low1 + a3 * v3
        low1 = 2 * v1 - low1
        low2 = 2 * v2 - low2
        return v2
    }
}
