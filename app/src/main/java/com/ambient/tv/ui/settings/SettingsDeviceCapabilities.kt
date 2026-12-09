package com.ambient.tv.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.ambient.tv.R
import com.ambient.tv.diagnostics.CapabilityLevel
import com.ambient.tv.diagnostics.DecoderCapability
import com.ambient.tv.diagnostics.DeviceCapabilities
import com.ambient.tv.diagnostics.DeviceCapabilityProfile
import com.ambient.tv.ui.common.SettingsActionRow
import com.ambient.tv.ui.common.SettingsGroupHeader
import com.ambient.tv.ui.common.TvActionButton
import com.ambient.tv.ui.player.backend.VideoAccelerationRuntime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Einstellungen › Diagnose: what this device can do for video and games, in plain words. */
@Composable
internal fun DeviceCapabilitiesGroup() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var round by remember { mutableIntStateOf(0) }
    val profile by produceState<DeviceCapabilityProfile?>(null, round) {
        value = withContext(Dispatchers.IO) { DeviceCapabilities.profile(context) }
    }
    val caps by VideoAccelerationRuntime.capabilities.collectAsState()
    SettingsGroup(subtitle = stringResource(R.string.device_caps_hint)) {
        val p = profile
        if (p == null) {
            CapabilityLine(stringResource(R.string.device_caps_checking), CapabilityLevel.LIMITED)
        } else {
            SettingsGroupHeader(stringResource(R.string.device_caps_video))
            p.decoders.forEach { CapabilityLine(decoderLine(it), decoderLevel(it)) }
            CapabilityLine(stringResource(R.string.device_caps_dolby_vision,
                stringResource(if (p.dolbyVisionDecoder) R.string.device_caps_yes else R.string.device_caps_no)),
                if (p.dolbyVisionDecoder) CapabilityLevel.SUPPORTED else CapabilityLevel.UNSUPPORTED)
            CapabilityLine(stringResource(R.string.device_caps_display, hdrLabel(p.hdrTypes),
                "%.0f".format(p.maxRefreshHz)), if (p.hdrTypes.isEmpty()) CapabilityLevel.LIMITED else CapabilityLevel.SUPPORTED)
            if (caps.checked) {
                CapabilityLine(stringResource(R.string.device_caps_vulkan_output,
                    stringResource(if (caps.mpvVulkanOutput) R.string.device_caps_available else R.string.device_caps_unavailable)),
                    if (caps.mpvVulkanOutput) CapabilityLevel.SUPPORTED else CapabilityLevel.UNSUPPORTED)
                // Say why (e.g. the Shield's driver lacks timeline semaphores) instead of only "unavailable".
                if (!caps.mpvVulkanOutput) vulkanOutputProblem("mpv", caps)?.let {
                    CapabilityLine(stringResource(it), CapabilityLevel.UNSUPPORTED)
                }
                CapabilityLine(stringResource(if (caps.mpvVulkanDecode) R.string.device_caps_vulkan_decode_yes
                    else R.string.device_caps_vulkan_decode_no),
                    if (caps.mpvVulkanDecode) CapabilityLevel.SUPPORTED else CapabilityLevel.UNSUPPORTED)
                // Without Vulkan only OpenGL can take frames directly, and SVP or CPU filters need copies.
                if (caps.mpvVulkanOutput) CapabilityLine(stringResource(
                    if (caps.device.androidInteropPrerequisites) R.string.device_caps_zero_copy_yes else R.string.device_caps_zero_copy_no),
                    if (caps.device.androidInteropPrerequisites) CapabilityLevel.SUPPORTED else CapabilityLevel.LIMITED)
                else CapabilityLine(stringResource(R.string.device_caps_zero_copy_gl_only), CapabilityLevel.LIMITED)
            } else CapabilityLine(stringResource(R.string.device_caps_vulkan_checking), CapabilityLevel.LIMITED)

            SettingsGroupHeader(stringResource(R.string.device_caps_audio))
            CapabilityLine(stringResource(R.string.device_caps_audio_live), CapabilityLevel.SUPPORTED)

            SettingsGroupHeader(stringResource(R.string.device_caps_games))
            CapabilityLine(stringResource(if (p.abi64) R.string.device_caps_abi64 else R.string.device_caps_abi32),
                if (p.abi64) CapabilityLevel.SUPPORTED else CapabilityLevel.LIMITED)
            CapabilityLine(stringResource(R.string.device_caps_gles, "${p.glEs / 10}.${p.glEs % 10}"), p.gameGles)
            CapabilityLine(
                if (p.gameVulkan == CapabilityLevel.SUPPORTED)
                    stringResource(R.string.device_caps_game_vulkan_yes, "${p.vulkanMajor}.${p.vulkanMinor}")
                else stringResource(R.string.device_caps_game_vulkan_no),
                p.gameVulkan)
        }
        SettingsActionRow {
            TvActionButton(
                text = stringResource(R.string.device_caps_check_again),
                onClick = {
                    DeviceCapabilities.invalidate()
                    scope.launch { VideoAccelerationRuntime.refresh(context, force = true) }
                    round++
                },
            )
        }
    }
}

@Composable
private fun CapabilityLine(text: String, level: CapabilityLevel) {
    Text(
        text,
        style = MaterialTheme.typography.bodyMedium,
        color = if (level == CapabilityLevel.SUPPORTED) MaterialTheme.colorScheme.onSurface
            else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

internal fun decoderLevel(d: DecoderCapability): CapabilityLevel = when {
    !d.hardware -> CapabilityLevel.UNSUPPORTED
    d.uhd && !d.uhd60 -> CapabilityLevel.LIMITED
    else -> CapabilityLevel.SUPPORTED
}

@Composable
private fun decoderLine(d: DecoderCapability): String {
    val name = when (d.codec) {
        "h264" -> "H.264"
        "hevc" -> "HEVC"
        "vp9" -> "VP9"
        "av1" -> "AV1"
        else -> d.codec.uppercase()
    }
    if (!d.hardware) return stringResource(R.string.device_caps_decoder_software, name)
    val size = stringResource(when {
        d.uhd60 -> R.string.device_caps_decoder_4k60
        d.uhd -> R.string.device_caps_decoder_4k
        else -> R.string.device_caps_decoder_below_4k
    })
    return if (d.tenBit) stringResource(R.string.device_caps_decoder_hw_10bit, name, size)
    else stringResource(R.string.device_caps_decoder_hw, name, size)
}

@Composable
private fun hdrLabel(types: List<Int>): String {
    if (types.isEmpty()) return stringResource(R.string.device_caps_no_hdr)
    return types.distinct().sorted().mapNotNull { type ->
        when (type) {
            android.view.Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION -> "Dolby Vision"
            android.view.Display.HdrCapabilities.HDR_TYPE_HDR10 -> "HDR10"
            android.view.Display.HdrCapabilities.HDR_TYPE_HLG -> "HLG"
            android.view.Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS -> "HDR10+"
            else -> null
        }
    }.joinToString(" · ").ifBlank { stringResource(R.string.device_caps_no_hdr) }
}
