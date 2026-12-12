package com.ambient.tv.ui.moonlight

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.ambient.tv.R
import com.ambient.tv.moonlight.MoonlightStreamProfile
import com.ambient.tv.ui.common.SettingsActionRow
import com.ambient.tv.ui.common.PlayerDropUpSelector
import com.ambient.tv.ui.common.TvActionButton
import com.ambient.tv.ui.common.TvTextField
import com.ambient.tv.ui.settings.SettingsGroup
import com.ambient.tv.ui.settings.SettingsSubheader

/** Shared TV and phone controls; codecs are hardware-validated again at session start. */
@Composable
fun MoonlightStreamSettingsSection(
    profile: MoonlightStreamProfile,
    update: (MoonlightStreamProfile) -> Unit,
    includeDisplay: Boolean = true,
) {
    var bitrate by rememberSaveable(profile.bitrateKbps) {
        mutableStateOf(profile.bitrateKbps.toString())
    }
    SettingsSubheader(stringResource(R.string.moonlight_quality_title))
    SettingsGroup(card = true) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val resolution = "${profile.width}×${profile.height}"
            val resolutions = (listOf("1280×720", "1920×1080", "2560×1440", "3840×2160") + resolution).distinct()
            PlayerDropUpSelector(label = stringResource(R.string.moonlight_quality_resolution),
                value = resolution, options = resolutions.map { it to it }, selectedKey = resolution,
                dropUp = false, selectorKey = "moonlight-resolution", onSelected = { value ->
                    val parts = value.split('×')
                    update(profile.copy(width = parts[0].toInt(), height = parts[1].toInt()))
                })
            val fps = (listOf(30, 60, 90, 120) + profile.fps).distinct().sorted().map { it.toString() to "$it FPS" }
            PlayerDropUpSelector(label = stringResource(R.string.moonlight_quality_fps),
                value = "${profile.fps} FPS", options = fps, selectedKey = profile.fps.toString(),
                dropUp = false, selectorKey = "moonlight-fps", onSelected = { update(profile.copy(fps = it.toInt())) })
            val codecs = listOf("auto", "h264", "hevc", "av1").map {
                it to if (it == "auto") stringResource(R.string.moonlight_quality_auto) else it.uppercase()
            }
            PlayerDropUpSelector(label = stringResource(R.string.moonlight_quality_codec),
                value = codecs.firstOrNull { it.first == profile.codec }?.second ?: profile.codec,
                options = codecs, selectedKey = profile.codec, dropUp = false,
                selectorKey = "moonlight-codec", onSelected = { update(profile.copy(codec = it)) })
            val hdr = listOf("auto", "on", "off").map {
                it to stringResource(when (it) {
                    "on" -> R.string.moonlight_quality_hdr_on
                    "off" -> R.string.moonlight_quality_hdr_off
                    else -> R.string.moonlight_quality_auto
                })
            }
            PlayerDropUpSelector(label = stringResource(R.string.moonlight_quality_hdr),
                value = hdr.firstOrNull { it.first == profile.hdrMode }?.second ?: profile.hdrMode,
                options = hdr, selectedKey = profile.hdrMode, dropUp = false,
                selectorKey = "moonlight-hdr", onSelected = { update(profile.copy(hdrMode = it)) })
            Text(stringResource(R.string.moonlight_quality_hdr_hint),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val pacing = listOf("latency" to stringResource(R.string.moonlight_pacing_latency),
                "balanced" to stringResource(R.string.moonlight_pacing_balanced),
                "smooth" to stringResource(R.string.moonlight_pacing_smooth))
            PlayerDropUpSelector(label = stringResource(R.string.moonlight_pacing_title),
                value = pacing.firstOrNull { it.first == profile.pacing }?.second ?: profile.pacing,
                options = pacing, selectedKey = profile.pacing, dropUp = false,
                selectorKey = "moonlight-pacing", onSelected = { update(profile.copy(pacing = it)) })
            Text(stringResource(R.string.moonlight_pacing_hint),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                val blockOptions = listOf("off" to stringResource(R.string.moonlight_input_standard),
                    "on" to stringResource(R.string.moonlight_input_linear_block))
                val blockKey = if (profile.experimentalLinearBlock) "on" else "off"
                PlayerDropUpSelector(label = stringResource(R.string.moonlight_input_title),
                    value = blockOptions.first { it.first == blockKey }.second,
                    options = blockOptions, selectedKey = blockKey, dropUp = false,
                    selectorKey = "moonlight-input-path", onSelected = { update(profile.copy(experimentalLinearBlock = it == "on")) })
                Text(stringResource(R.string.moonlight_input_hint),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            // Plain on/off (the HDR labels "SDR only"/"HDR10 (required)" were reused here before).
            val adaptOptions = listOf("off" to stringResource(R.string.moonlight_display_off),
                "on" to stringResource(R.string.moonlight_display_on))
            val adaptKey = if (profile.adaptiveQuality) "on" else "off"
            PlayerDropUpSelector(label = stringResource(R.string.moonlight_adaptive_quality),
                value = adaptOptions.first { it.first == adaptKey }.second,
                options = adaptOptions, selectedKey = adaptKey, dropUp = false,
                selectorKey = "moonlight-adaptive-quality", onSelected = { update(profile.copy(adaptiveQuality = it == "on")) })
            Text(stringResource(R.string.moonlight_adaptive_quality_hint),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val lowLatencyKey = if (profile.lowLatencyDisplay) "on" else "off"
            PlayerDropUpSelector(label = stringResource(R.string.moonlight_low_latency_display),
                value = adaptOptions.first { it.first == lowLatencyKey }.second,
                options = adaptOptions, selectedKey = lowLatencyKey, dropUp = false,
                selectorKey = "moonlight-low-latency-display", onSelected = { update(profile.copy(lowLatencyDisplay = it == "on")) })
            Text(stringResource(R.string.moonlight_low_latency_display_hint),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (com.ambient.tv.ui.mobile.LocalHandheldUi.current) {
                val touch = moonlightTouchOptions()
                PlayerDropUpSelector(label = stringResource(R.string.moonlight_touch_title),
                    value = touch.firstOrNull { it.first == profile.touchMode }?.second ?: profile.touchMode,
                    options = touch, selectedKey = profile.touchMode, dropUp = false,
                    selectorKey = "moonlight-touch", onSelected = { update(profile.copy(touchMode = it)) })
                Text(stringResource(R.string.moonlight_touch_hint),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            val audio = listOf("2" to "Stereo", "6" to "5.1", "8" to "7.1")
            val audioKey = profile.audioChannels.toString()
            PlayerDropUpSelector(label = stringResource(R.string.moonlight_quality_audio),
                value = audio.firstOrNull { it.first == audioKey }?.second ?: audioKey,
                options = audio, selectedKey = audioKey, dropUp = false,
                selectorKey = "moonlight-audio", onSelected = { update(profile.copy(audioChannels = it.toInt())) })
            TvTextField(
                bitrate,
                { bitrate = it.filter(Char::isDigit).take(6) },
                stringResource(R.string.moonlight_quality_bitrate),
                modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
            SettingsActionRow {
                TvActionButton(stringResource(R.string.moonlight_quality_save_bitrate), {
                    bitrate.toIntOrNull()?.let { update(profile.copy(bitrateKbps = it)) }
                }, enabled = (bitrate.toIntOrNull() ?: 0) in 1000..150_000)
            }
            Text(stringResource(R.string.moonlight_quality_bitrate_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (includeDisplay) MoonlightDisplaySettingsSection(profile, update)
}

/** Phone touch modes with their labels, mouse first as the default. */
@Composable
internal fun moonlightTouchOptions(): List<Pair<String, String>> = listOf(
    MoonlightStreamProfile.TOUCH_MOUSE to stringResource(R.string.moonlight_touch_mouse),
    MoonlightStreamProfile.TOUCH_TRACKPAD to stringResource(R.string.moonlight_touch_trackpad),
    MoonlightStreamProfile.TOUCH_NATIVE to stringResource(R.string.moonlight_touch_native),
)
