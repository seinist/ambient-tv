package com.ambient.tv.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.ambient.tv.R
import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.ui.common.TvActionButton
import com.ambient.tv.ui.common.SettingsSingleAction
import com.ambient.tv.ui.player.HdrMedia3Hint
import com.ambient.tv.ui.player.ImageHint
import com.ambient.tv.ui.player.ImageStatus
import com.ambient.tv.ui.player.RuntimeCodecSupport
import com.ambient.tv.ui.player.mpvDecoderLabel
import com.ambient.tv.ui.player.backend.*
import com.ambient.tv.util.runBestEffort
import kotlinx.coroutines.launch

@Composable
internal fun SettingsVideoAcceleration(state: SettingsUiState, model: SettingsViewModel, backend: String) {
    val context = LocalContext.current
    val caps by VideoAccelerationRuntime.capabilities.collectAsState()
    val checking by VideoAccelerationRuntime.checking.collectAsState()
    val evidence by VideoAccelerationRuntime.playbackEvidence.collectAsState()
    val scope = rememberCoroutineScope()
    LaunchedEffect(backend) {
        if (backend in setOf("mpv", "vlc")) VideoAccelerationRuntime.refresh(context)
    }
    key(backend) {
        RendererVideoSettings(
            backend = backend,
            output = if (backend == "mpv") state.mpvVideoOutputModeKey else state.vlcVideoOutputModeKey,
            decoder = state.mpvVideoDecoderKey,
            caps = caps, checking = checking, evidence = evidence[backend] ?: VulkanPlaybackEvidence(),
            changeOutput = { if (backend == "mpv") model.onMpvVideoOutputModeChanged(it) else model.onVlcVideoOutputModeChanged(it) },
            changeDecoder = model::onMpvVideoDecoderChanged,
            hdrGpu = state.mpvHdrGpuEnabled,
            changeHdrGpu = model::onMpvHdrGpuChanged,
            checkAgain = { scope.launch { VideoAccelerationRuntime.refresh(context, force = true) } },
        )
        if (backend == "vlc" && com.ambient.tv.BuildConfig.VLC_AHB_EXPERIMENT) {
            VlcExperimentSettings(state.vlcExperimentalFeaturesEnabled, model::onVlcExperimentChanged)
            if (state.vlcExperimentalFeaturesEnabled) {
                com.ambient.tv.ui.common.TvSettingRow(
                    title = stringResource(R.string.settings_vlc_hdr_gpu),
                    body = stringResource(R.string.settings_vlc_hdr_gpu_hint),
                    checked = state.vlcHdrGpuEnabled,
                    onCheckedChange = model::onVlcHdrGpuChanged,
                )
                if (android.os.Build.VERSION.SDK_INT < 34 || (caps.checked && !caps.vlcVulkanOutput))
                    ImageStatus(com.ambient.tv.ui.common.StatusTone.WARNING, stringResource(R.string.settings_vlc_hdr_gpu_unavailable))
            }
        }
        if (backend in setOf("mpv", "vlc", "media3")) GpuOutputPreferenceSettings(backend, state, model)
        if (com.ambient.tv.ui.player.sparsamGpuOutputHeadsUp(backend == "mpv", state.mpvVideoOutputModeKey,
                com.ambient.tv.ui.performance.LocalPerformanceProfile.current.gateExpensiveVideoVisuals)) {
            com.ambient.tv.ui.common.StatusLine(androidx.compose.ui.res.stringResource(com.ambient.tv.R.string.player_output_sparsam_gpu), com.ambient.tv.ui.common.StatusTone.ERROR)
        }
    }
}

/** Device-local controls; actual playback remains subject to native capability and format checks. */
@Composable
internal fun VlcExperimentSettings(enabled: Boolean, change: (Boolean) -> Unit) {
    com.ambient.tv.ui.common.TvSettingRow(
        title = stringResource(R.string.vlc_experiment_title),
        body = stringResource(R.string.vlc_experiment_hint),
        checked = enabled,
        onCheckedChange = change,
    )
}

/** Production content also used by the account-free debug UI test. */
@Composable
internal fun RendererVideoSettings(
    backend: String,
    output: String,
    decoder: String,
    caps: VideoAccelerationCapabilities,
    checking: Boolean,
    evidence: VulkanPlaybackEvidence,
    changeOutput: (String) -> Unit,
    changeDecoder: (String) -> Unit,
    checkAgain: () -> Unit,
    hdrGpu: Boolean = false,
    /** Null hides "HDR über GPU verarbeiten" (profile editors, catalog). */
    changeHdrGpu: ((Boolean) -> Unit)? = null,
) {
    val renderer = selectedRendererSettingsKey(backend)
    if (renderer == "media3") {
        ImageStatus(com.ambient.tv.ui.common.StatusTone.INFO, stringResource(R.string.renderer_media3_hint))
        HdrMedia3Hint()
        return
    }
    val mpv = renderer == "mpv"
    val outputAvailable = if (mpv) caps.mpvVulkanOutput else caps.vlcVulkanOutput
    val built = if (mpv) caps.mpvOutputBuilt else caps.vlcOutputBuilt
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(stringResource(if (mpv) R.string.vulkan_mpv_output else R.string.vulkan_vlc_output),
            style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
        val choices = if (mpv) listOf(
            "auto" to stringResource(R.string.player_backend_auto),
            "direct" to stringResource(R.string.renderer_output_direct),
            "gpu" to stringResource(R.string.renderer_output_opengl),
            "vulkan" to stringResource(R.string.renderer_output_vulkan),
        ) else listOf(
            "auto" to stringResource(R.string.player_backend_auto),
            "android" to stringResource(R.string.renderer_output_android),
            "vulkan" to stringResource(R.string.renderer_output_vulkan),
        )
        val visibleOutputs = choices.filter { it.first != "vulkan" || outputAvailable }
        val shownOutput = output.takeIf { selected -> visibleOutputs.any { it.first == selected } } ?: "auto"
        SettingsSelect(description = stringResource(when (shownOutput) {
            "direct" -> R.string.renderer_output_direct_hint
            "gpu" -> R.string.renderer_output_opengl_hint
            "vulkan" -> R.string.renderer_output_vulkan_hint
            "android" -> R.string.renderer_output_android_hint
            else -> if (mpv) R.string.renderer_mpv_output_auto_hint else R.string.renderer_vlc_output_auto_hint
        }), options = buildList {
            visibleOutputs.forEach { (value, label) ->
                add(SettingsSelectOption(text = label, selected = value == shownOutput,
                    onClick = { changeOutput(value) }))
            }
        })
        HdrMedia3Hint()
        if (mpv) {
            Text(stringResource(R.string.vulkan_decoder), style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface)
            val hardware = RuntimeCodecSupport.hasHardwareVideoDecoder
            val vulkanDecoderAvailable = caps.mpvVulkanDecode && output in setOf("auto", "vulkan")
            val visible = mpvDecoderChoices(hardware).filter { it != "vulkan" || vulkanDecoderAvailable }
            val shownDecoder = effectiveMpvDecoder(decoder, hardware).takeIf { it in visible } ?: "auto"
            SettingsSelect(description = if (vulkanDecoderAvailable) stringResource(R.string.vulkan_decoder_hint) else null, options = buildList {
                visible.forEach { value ->
                    add(SettingsSelectOption(text = mpvDecoderLabel(value), selected = value == shownDecoder,
                        onClick = { changeDecoder(value) }))
                }
            })
            // TV feature only ([mpvHdrGpuTvDevice]); phones keep the direct surface for HDR.
            val context = LocalContext.current
            val tvDevice = remember(context) { mpvHdrGpuTvDevice(context) }
            val hdrDisplay = remember(context) { com.ambient.tv.ui.player.HdrSupport.displayStandards(context) }
            if (changeHdrGpu != null && com.ambient.tv.ui.player.backend.mpvHdrGpuOptionAvailable(tvDevice, caps, hdrDisplay)) {
                com.ambient.tv.ui.common.TvSettingRow(
                    title = stringResource(R.string.settings_mpv_hdr_gpu),
                    body = stringResource(R.string.settings_mpv_hdr_gpu_hint),
                    checked = hdrGpu,
                    onCheckedChange = changeHdrGpu,
                )
                // Device-level reason; per-title reasons (Dolby Vision, output, failures) show in the player.
                if (hdrGpu) mpvHdrGpuDeviceReason(caps, hdrDisplay)
                    ?.let { ImageStatus(com.ambient.tv.ui.common.StatusTone.WARNING, stringResource(com.ambient.tv.ui.player.mpvHdrGpuReasonRes(it))) }
                // The factory output "Direkt" does not block HDR über GPU; say so where both meet.
                if (hdrGpu && output == "direct") ImageHint(stringResource(R.string.settings_mpv_hdr_gpu_direct_hint))
            }
        }
        if (outputAvailable) SettingsGroup(title = stringResource(R.string.renderer_test_title)) {
            if (checking || !caps.checked) ImageStatus(com.ambient.tv.ui.common.StatusTone.INFO, stringResource(R.string.vulkan_checking))
            if (caps.device.device.isNotBlank()) {
                ImageStatus(com.ambient.tv.ui.common.StatusTone.INFO, stringResource(R.string.renderer_device_result, caps.device.device, vulkanApiLabel(caps.device.version)))
            }
            TestResultLine(R.string.renderer_test_modules, stringResource(when {
                !caps.checked -> R.string.renderer_not_checked
                built -> R.string.renderer_modules_present
                else -> R.string.renderer_modules_missing
            }), failed = caps.checked && !built)
            val problem = vulkanOutputProblem(backend, caps)
            TestResultLine(R.string.renderer_test_output, stringResource(problem ?: R.string.renderer_preflight_pass),
                failed = caps.checked && problem != null)
            // Only a failed preflight explains the requirement; after a pass it read as a contradiction.
            if (caps.checked && problem != null)
                ImageStatus(com.ambient.tv.ui.common.StatusTone.WARNING, stringResource(if (mpv) R.string.renderer_mpv_requirements else R.string.renderer_vlc_requirements))
            if (mpv) {
                TestResultLine(R.string.renderer_test_decode, stringResource(when {
                    !caps.checked -> R.string.renderer_not_checked
                    !caps.mpvDecodeBuilt -> R.string.renderer_decoder_module_missing
                    caps.device.profiles.isEmpty() -> R.string.vulkan_decode_unavailable
                    !caps.mpvVulkanOutput -> R.string.renderer_decoder_needs_output
                    else -> R.string.renderer_decode_profiles_present
                }))
                if (caps.mpvVulkanDecode) ImageStatus(com.ambient.tv.ui.common.StatusTone.INFO, caps.device.profiles.joinToString(" · ") {
                    "${it.codec.uppercase()} ${it.bits}-bit ≤ ${it.width}×${it.height}"
                })
            } else ImageStatus(com.ambient.tv.ui.common.StatusTone.INFO, stringResource(R.string.renderer_vlc_decoder_hint))
            TestResultLine(R.string.renderer_test_playback, stringResource(when (evidence.stage) {
                VulkanPlaybackStage.NOT_TESTED -> R.string.renderer_playback_untested
                VulkanPlaybackStage.SURFACE_READY -> R.string.renderer_playback_surface
                VulkanPlaybackStage.OUTPUT_INITIALIZED -> R.string.renderer_playback_initialized
                VulkanPlaybackStage.FRAMES_REPORTED -> R.string.renderer_playback_frames
                VulkanPlaybackStage.FAILED -> R.string.renderer_playback_failed
            }), failed = evidence.stage == VulkanPlaybackStage.FAILED)
            if (evidence.stage == VulkanPlaybackStage.FAILED) ImageStatus(com.ambient.tv.ui.common.StatusTone.ERROR, stringResource(when (evidence.reason) {
                "surface" -> R.string.vulkan_surface_unavailable
                "no_video_frames" -> R.string.renderer_no_frames
                else -> R.string.renderer_runtime_error
            }))
            // Keep this D-pad target focusable during the asynchronous probe.
            // Disabling it moves focus back to the first output chip on TV.
            SettingsSingleAction(stringResource(if (checking) R.string.renderer_test_running else R.string.renderer_test_again),
                onClick = { if (!checking) checkAgain() })
        }
        if (outputAvailable) ImageHint(stringResource(R.string.renderer_svp_compute_hint))
    }
}

@Composable
private fun TestResultLine(label: Int, result: String, failed: Boolean = false) {
    Text("${stringResource(label)}: $result", style = MaterialTheme.typography.bodyMedium,
        color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
}

/** 100/120 Hz doubling is a separate opt-in ([DisplayRefreshRateMatcher.highRateDoubling]). */
@Composable
internal fun HighRefreshDoublingRow(state: SettingsUiState, model: SettingsViewModel) {
    com.ambient.tv.ui.common.TvSettingRow(
        title = stringResource(R.string.settings_display_allow_high_double),
        body = stringResource(R.string.settings_display_allow_high_double_hint),
        checked = state.allowHighRefreshDoubling,
        onCheckedChange = model::onAllowHighRefreshDoublingChanged,
    )
    com.ambient.tv.ui.common.TvSettingRow(
        title = stringResource(R.string.settings_display_prefer_double),
        body = stringResource(R.string.settings_display_prefer_double_hint),
        checked = state.preferDoubleRefreshRate,
        onCheckedChange = model::onPreferDoubleRefreshRateChanged,
    )
}

/** Device-wide GPU output choices: render resolution (mpv, VLC, Media3 effect chain) and SDR curve (mpv), saved with Settings. */
@Composable
private fun GpuOutputPreferenceSettings(backend: String, state: SettingsUiState, model: SettingsViewModel) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(stringResource(R.string.renderer_render_resolution),
            style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
        val resolutionChoices = listOf(
            AppPreferences.GPU_RENDER_AUTO to R.string.renderer_render_resolution_auto,
            AppPreferences.GPU_RENDER_PANEL to R.string.renderer_render_resolution_panel,
            AppPreferences.GPU_RENDER_UI to R.string.renderer_render_resolution_ui,
            AppPreferences.GPU_RENDER_VIDEO to R.string.renderer_render_resolution_video,
        )
        val shownResolution = state.gpuRenderResolutionKey.takeIf { selected -> resolutionChoices.any { it.first == selected } }
            ?: AppPreferences.GPU_RENDER_AUTO
        SettingsSelect(description = stringResource(when (shownResolution) {
            AppPreferences.GPU_RENDER_PANEL -> R.string.renderer_render_resolution_panel_hint
            AppPreferences.GPU_RENDER_UI -> R.string.renderer_render_resolution_ui_hint
            AppPreferences.GPU_RENDER_VIDEO -> R.string.renderer_render_resolution_video_hint
            else -> when (backend) {
                "mpv", "vlc" -> R.string.renderer_render_resolution_auto_vulkan_hint
                else -> R.string.renderer_render_resolution_auto_hint
            }
        }), options = resolutionChoices.map { (key, label) ->
            SettingsSelectOption(text = stringResource(label), selected = key == shownResolution,
                onClick = { model.onGpuRenderResolutionChanged(key) })
        })
        ImageHint(stringResource(R.string.settings_defaults_hint))
        val testContext = androidx.compose.ui.platform.LocalContext.current
        TvActionButton(stringResource(R.string.pq_test_open), {
            runBestEffort {
                testContext.startActivity(android.content.Intent(testContext,
                    com.ambient.tv.ui.display.PictureProcessingTestActivity::class.java)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        })
        ImageHint(stringResource(R.string.pq_test_open_hint))
        if (backend == "mpv") {
            Text(stringResource(R.string.renderer_sdr_curve),
                style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
            val curves = sdrCurveChoices()
            val shownCurve = state.mpvSdrCurveKey.takeIf { selected -> curves.any { it.first == selected } }
                ?: AppPreferences.MPV_SDR_CURVE_AUTO
            SettingsSelect(description = stringResource(when (shownCurve) {
                AppPreferences.MPV_SDR_CURVE_GAMMA22 -> R.string.renderer_sdr_curve_gamma22_hint
                AppPreferences.MPV_SDR_CURVE_BT1886 -> R.string.renderer_sdr_curve_bt1886_hint
                else -> R.string.renderer_sdr_curve_auto_hint
            }), options = curves.map { (key, label) ->
                SettingsSelectOption(text = label, selected = key == shownCurve,
                    onClick = { model.onMpvSdrCurveChanged(key) })
            })
            // Below Android 14 there is no HDR/SDR ratio: Auto cannot see the TV's HDR mode and stays BT.1886.
            if (shownCurve == AppPreferences.MPV_SDR_CURVE_AUTO && android.os.Build.VERSION.SDK_INT < 34) {
                ImageHint(stringResource(R.string.renderer_sdr_curve_auto_legacy))
            }
            ZeroCopyLockRow(model)
            MaliFragmentFbosRow()
        }
    }
}

/** Expert: Mali keeps libplacebo's intermediate images compressed (AFBC). Shown only for a Mali Vulkan device. */
@Composable
private fun MaliFragmentFbosRow() {
    val caps by VideoAccelerationRuntime.capabilities.collectAsState()
    if (!mpvFragmentFbos(true, caps.device.device)) return
    val context = LocalContext.current
    val preferences = remember(context) { com.ambient.tv.ui.player.videoImagePreferences(context) }
    var enabled by remember { mutableStateOf(preferences.mpvFragmentFbos) }
    com.ambient.tv.ui.common.TvSettingRow(
        title = stringResource(R.string.settings_mpv_fragment_fbos),
        body = stringResource(R.string.settings_mpv_fragment_fbos_hint),
        checked = enabled,
        onCheckedChange = { on -> preferences.mpvFragmentFbos = on; enabled = on },
        level = com.ambient.tv.ui.common.SettingsLevel.EXPERT,
    )
}

/** A recorded zero-copy failure (this app version only) can be cleared to try zero-copy again. */
@Composable
private fun ZeroCopyLockRow(model: SettingsViewModel) {
    var locked by remember { mutableStateOf(model.mpvZeroCopyLocked()) }
    var reset by remember { mutableStateOf(false) }
    if (!locked && !reset) return
    ImageStatus(if (locked) com.ambient.tv.ui.common.StatusTone.WARNING else com.ambient.tv.ui.common.StatusTone.OK, stringResource(if (locked) R.string.settings_mpv_zero_copy_locked else R.string.settings_mpv_zero_copy_reset_done))
    // Stays visible after the reset so D-pad focus does not jump away.
    SettingsSingleAction(stringResource(R.string.settings_mpv_zero_copy_reset), onClick = {
        if (locked) {
            model.resetMpvZeroCopyLock()
            locked = false
            reset = true
        }
    })
}

@Composable
internal fun sdrCurveChoices(): List<Pair<String, String>> = listOf(
    com.ambient.tv.data.local.AppPreferences.MPV_SDR_CURVE_AUTO to stringResource(R.string.renderer_sdr_curve_auto),
    com.ambient.tv.data.local.AppPreferences.MPV_SDR_CURVE_GAMMA22 to stringResource(R.string.renderer_sdr_curve_gamma22),
    com.ambient.tv.data.local.AppPreferences.MPV_SDR_CURVE_BT1886 to stringResource(R.string.renderer_sdr_curve_bt1886),
)
