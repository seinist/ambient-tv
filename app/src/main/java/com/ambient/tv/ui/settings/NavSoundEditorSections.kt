package com.ambient.tv.ui.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.ambient.tv.R
import com.ambient.tv.ui.common.RightPanelValueSlider
import com.ambient.tv.ui.common.TvActionButton
import com.ambient.tv.ui.common.TvSettingRow
import com.ambient.tv.ui.sound.NavSoundDesign
import java.text.Collator
import java.util.Locale

/** Editor groups, in the order a sound is built: source, envelope, pitch, filter, room, echo, output. */
internal val NAV_SOUND_SECTIONS = listOf("voice", "envelope", "pitch", "filter", "space", "echo", "output")

@StringRes
internal fun navSoundPresetLabel(name: String): Int = when (name) {
    "glass" -> R.string.nav_editor_glass
    "deep" -> R.string.nav_editor_deep
    "minimal" -> R.string.nav_editor_minimal
    "wood" -> R.string.nav_editor_wood
    "crystal" -> R.string.nav_editor_crystal
    "sonar" -> R.string.nav_editor_sonar
    "airy" -> R.string.nav_editor_airy
    "tape" -> R.string.nav_editor_tape
    "felt" -> R.string.nav_editor_preset_felt
    "clockwork" -> R.string.nav_editor_preset_clockwork
    "kalimba" -> R.string.nav_editor_preset_kalimba
    "smoke" -> R.string.nav_editor_preset_smoke
    "celesta" -> R.string.nav_editor_preset_celesta
    "alu" -> R.string.nav_editor_preset_alu
    else -> R.string.nav_editor_warm
}

@StringRes
private fun navSoundVoiceLabel(voice: String): Int = when (voice) {
    "bell" -> R.string.nav_editor_bell
    "pad" -> R.string.nav_editor_pad
    "pluck" -> R.string.nav_editor_voice_pluck
    "felt" -> R.string.nav_editor_voice_felt
    "marimba" -> R.string.nav_editor_voice_marimba
    "tick" -> R.string.nav_editor_voice_tick
    "fm" -> R.string.nav_editor_voice_fm
    else -> R.string.nav_editor_sine
}

@StringRes
private fun navSoundSectionLabel(section: String): Int = when (section) {
    "envelope" -> R.string.nav_editor_section_envelope
    "pitch" -> R.string.nav_editor_section_pitch
    "filter" -> R.string.nav_editor_section_filter
    "space" -> R.string.nav_editor_space
    "echo" -> R.string.nav_editor_echo_section
    "output" -> R.string.nav_editor_section_output
    else -> R.string.nav_editor_section_voice
}

@StringRes
internal fun navSoundSectionHint(section: String): Int = when (section) {
    "envelope" -> R.string.nav_editor_section_envelope_hint
    "pitch" -> R.string.nav_editor_section_pitch_hint
    "filter" -> R.string.nav_editor_section_filter_hint
    "space" -> R.string.nav_editor_space_hint
    "echo" -> R.string.nav_editor_echo_hint
    "output" -> R.string.nav_editor_section_output_hint
    else -> R.string.nav_editor_section_voice_hint
}

/** Musical second notes offered by name; any other stored interval stays selectable as itself. */
private val NAMED_INTERVALS = listOf(
    NavSoundDesign.INTERVAL_EVENT to R.string.nav_editor_interval_event,
    0 to R.string.nav_editor_interval_none,
    -2 to R.string.nav_editor_interval_second_down,
    3 to R.string.nav_editor_interval_minor_third,
    4 to R.string.nav_editor_interval_major_third,
    5 to R.string.nav_editor_interval_fourth,
    7 to R.string.nav_editor_interval_fifth,
    12 to R.string.nav_editor_interval_octave,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NavSoundSectionTabs(section: String, onSelect: (String) -> Unit) {
    val current = section.takeIf { it in NAV_SOUND_SECTIONS } ?: "voice"
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        NAV_SOUND_SECTIONS.forEach { key ->
            TvActionButton(stringResource(navSoundSectionLabel(key)), selected = current == key, onClick = { onSelect(key) })
        }
    }
}

@Composable
internal fun ColumnScope.NavSoundSectionControls(
    section: String,
    design: NavSoundDesign,
    collator: Collator,
    update: (NavSoundDesign) -> Unit,
) {
    val hint: @Composable (Int) -> Unit = { res ->
        Text(stringResource(res), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    val off = stringResource(R.string.nav_editor_off_value)
    when (section.takeIf { it in NAV_SOUND_SECTIONS } ?: "voice") {
        "envelope" -> {
            RightPanelValueSlider(stringResource(R.string.nav_editor_attack), design.attackMs, 5..300, { update(design.copy(attackMs = it)) }, step = 5, valueLabel = "${design.attackMs} ms")
            if (design.attackMs > design.lengthMs) hint(R.string.nav_editor_attack_hint)
            RightPanelValueSlider(stringResource(R.string.nav_editor_decay), design.decayMs, 0..2000, { update(design.copy(decayMs = it)) }, step = 20,
                valueLabel = if (design.decayMs == 0) off else "${design.decayMs} ms")
            if (design.decayMs > 0) RightPanelValueSlider(stringResource(R.string.nav_editor_sustain), design.sustain, 0..100,
                { update(design.copy(sustain = it)) }, step = 5, valueLabel = "${design.sustain} %")
            RightPanelValueSlider(stringResource(R.string.nav_editor_length), design.lengthMs, 30..1500, { update(design.copy(lengthMs = it)) }, step = 10, valueLabel = "${design.lengthMs} ms")
            RightPanelValueSlider(stringResource(R.string.nav_editor_release), design.releaseMs, 10..1000, { update(design.copy(releaseMs = it)) }, step = 10, valueLabel = "${design.releaseMs} ms")
        }
        "pitch" -> {
            RightPanelValueSlider(stringResource(R.string.nav_editor_pitch), design.pitchHz, 110..880, { update(design.copy(pitchHz = it)) }, step = 10, valueLabel = "${design.pitchHz} Hz")
            val eventGlide = design.glide == NavSoundDesign.GLIDE_EVENT
            TvSettingRow(stringResource(R.string.nav_editor_glide_event), body = stringResource(R.string.nav_editor_glide_event_hint),
                checked = eventGlide, onCheckedChange = { update(design.copy(glide = if (it) NavSoundDesign.GLIDE_EVENT else 0)) })
            if (!eventGlide) RightPanelValueSlider(stringResource(R.string.nav_editor_glide), design.glide, -1200..1200,
                { update(design.copy(glide = it)) }, step = 50, valueLabel = "${if (design.glide > 0) "+" else ""}${design.glide} ct")
            RightPanelValueSlider(stringResource(R.string.nav_editor_vibrato), design.vibrato, 0..100, { update(design.copy(vibrato = it)) }, step = 2,
                valueLabel = if (design.vibrato == 0) off else "${design.vibrato} ct")
            if (design.vibrato > 0) RightPanelValueSlider(stringResource(R.string.nav_editor_vibrato_rate), design.vibratoRate, 10..120,
                { update(design.copy(vibratoRate = it)) }, step = 5, valueLabel = String.format(Locale.ROOT, "%.1f Hz", design.vibratoRate / 10f))
            val named = NAMED_INTERVALS.map { (value, label) -> value to stringResource(label) }
            val custom = design.interval.takeIf { value -> named.none { it.first == value } }
            SettingsSelect(label = stringResource(R.string.nav_editor_interval), options = buildList {
                named.forEach { (value, label) -> add(SettingsSelectOption(label, design.interval == value, { update(design.copy(interval = value)) })) }
                if (custom != null) add(SettingsSelectOption(stringResource(R.string.nav_editor_interval_semitones, custom), true, {}))
            })
            if (design.secondNote != null) {
                RightPanelValueSlider(stringResource(R.string.nav_editor_interval_delay), design.intervalDelayMs, 0..300,
                    { update(design.copy(intervalDelayMs = it)) }, step = 10, valueLabel = "${design.intervalDelayMs} ms")
                RightPanelValueSlider(stringResource(R.string.nav_editor_interval_level), design.intervalLevel, 0..100,
                    { update(design.copy(intervalLevel = it)) }, step = 5, valueLabel = "${design.intervalLevel} %")
            }
        }
        "filter" -> {
            RightPanelValueSlider(stringResource(R.string.nav_editor_filter), design.filter, 0..100, { update(design.copy(filter = it)) }, step = 2,
                valueLabel = if (design.filter == 0) off else "${navSoundFilterHz(design.filter)} Hz")
            if (design.filter > 0) {
                RightPanelValueSlider(stringResource(R.string.nav_editor_resonance), design.resonance, 0..100, { update(design.copy(resonance = it)) }, step = 5, valueLabel = "${design.resonance} %")
                RightPanelValueSlider(stringResource(R.string.nav_editor_filter_env), design.filterEnv, -100..100, { update(design.copy(filterEnv = it)) }, step = 5,
                    valueLabel = "${if (design.filterEnv > 0) "+" else ""}${design.filterEnv} %")
                RightPanelValueSlider(stringResource(R.string.nav_editor_filter_env_time), design.filterEnvMs, 20..2000, { update(design.copy(filterEnvMs = it)) }, step = 20, valueLabel = "${design.filterEnvMs} ms")
            }
            RightPanelValueSlider(stringResource(R.string.nav_editor_highpass), design.highpass, 0..100, { update(design.copy(highpass = it)) }, step = 5,
                valueLabel = if (design.highpass == 0) off else "${design.highpass * 12} Hz")
            RightPanelValueSlider(stringResource(R.string.nav_editor_warmth), design.warmth, 0..100, { update(design.copy(warmth = it)) }, step = 5)
        }
        "space" -> {
            RightPanelValueSlider(stringResource(R.string.nav_editor_reverb), design.reverb, 0..70, { update(design.copy(reverb = it)) }, step = 5, valueLabel = "${design.reverb} %")
            RightPanelValueSlider(stringResource(R.string.nav_editor_room), design.room, 0..100, { update(design.copy(room = it)) }, step = 5)
            RightPanelValueSlider(stringResource(R.string.nav_editor_tail), design.tailMs, 100..4000, { update(design.copy(tailMs = it)) }, step = 100, valueLabel = "${design.tailMs} ms")
            RightPanelValueSlider(stringResource(R.string.nav_editor_predelay), design.predelayMs, 0..120, { update(design.copy(predelayMs = it)) }, step = 5, valueLabel = "${design.predelayMs} ms")
            val warmthDamping = design.damping == NavSoundDesign.DAMPING_WARMTH
            TvSettingRow(stringResource(R.string.nav_editor_damping_warmth), checked = warmthDamping,
                onCheckedChange = { update(design.copy(damping = if (it) NavSoundDesign.DAMPING_WARMTH else design.warmth)) })
            if (!warmthDamping) RightPanelValueSlider(stringResource(R.string.nav_editor_damping), design.damping, 0..100,
                { update(design.copy(damping = it)) }, step = 5, valueLabel = "${design.damping} %")
        }
        "echo" -> {
            RightPanelValueSlider(stringResource(R.string.nav_editor_echo), design.echo, 0..60, { update(design.copy(echo = it)) }, step = 5, valueLabel = "${design.echo} %")
            RightPanelValueSlider(stringResource(R.string.nav_editor_delay), design.echoMs, 40..600, { update(design.copy(echoMs = it)) }, step = 10, valueLabel = "${design.echoMs} ms")
            RightPanelValueSlider(stringResource(R.string.nav_editor_feedback), design.feedback, 0..60, { update(design.copy(feedback = it)) }, step = 5, valueLabel = "${design.feedback} %")
            TvSettingRow(stringResource(R.string.nav_editor_ping_pong), body = stringResource(R.string.nav_editor_ping_pong_hint),
                checked = design.pingPong, onCheckedChange = { update(design.copy(pingPong = it)) })
        }
        "output" -> {
            RightPanelValueSlider(stringResource(R.string.nav_editor_volume), design.volume, 0..100, { update(design.copy(volume = it)) }, step = 5, valueLabel = "${design.volume} %")
            RightPanelValueSlider(stringResource(R.string.nav_editor_width), design.width, 0..100, { update(design.copy(width = it)) }, step = 5,
                valueLabel = if (design.width == 0) stringResource(R.string.nav_editor_mono) else "${design.width} %")
            RightPanelValueSlider(stringResource(R.string.nav_editor_drive), design.drive, 0..100, { update(design.copy(drive = it)) }, step = 5,
                valueLabel = if (design.drive == 0) off else "${design.drive} %")
        }
        else -> {
            val voices = sortedByLabel(NavSoundDesign.VOICES.map { it to stringResource(navSoundVoiceLabel(it)) }, collator)
            SettingsSelect(voices.map { (voice, label) ->
                SettingsSelectOption(label, design.voice == voice, { update(design.copy(voice = voice)) })
            })
            if (design.voice == "pluck") hint(R.string.nav_editor_voice_pluck_hint)
            if (design.voice == "fm") {
                RightPanelValueSlider(stringResource(R.string.nav_editor_fm_ratio), design.fmRatio, 50..800, { update(design.copy(fmRatio = it)) }, step = 5,
                    valueLabel = String.format(Locale.ROOT, "%.2f×", design.fmRatio / 100f))
                RightPanelValueSlider(stringResource(R.string.nav_editor_fm_index), design.fmIndex, 0..100, { update(design.copy(fmIndex = it)) }, step = 5,
                    valueLabel = String.format(Locale.ROOT, "%.1f", design.fmIndex / 10f))
            }
            RightPanelValueSlider(stringResource(R.string.nav_editor_detune), design.detune, 0..30, { update(design.copy(detune = it)) }, valueLabel = "${design.detune} ct")
            RightPanelValueSlider(stringResource(R.string.nav_editor_noise), design.noise, 0..100, { update(design.copy(noise = it)) }, step = 5,
                valueLabel = if (design.noise == 0) off else "${design.noise} %")
        }
    }
}

/** The filter slider's cutoff, as NavSoundRenderer computes it (150 Hz … about 12 kHz). */
internal fun navSoundFilterHz(filter: Int): Int = (150.0 * Math.pow(2.0, filter / 100.0 * 6.3)).toInt()
