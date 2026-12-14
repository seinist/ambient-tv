package com.ambient.tv.ui.player

import androidx.compose.runtime.*
import com.ambient.tv.ui.common.describesSetting
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.ambient.tv.R
import com.ambient.tv.ui.common.PlayerDropUpSelector
import com.ambient.tv.ui.common.SettingsHint
import com.ambient.tv.ui.player.backend.VideoAccelerationRuntime
import com.ambient.tv.ui.player.backend.effectiveMpvDecoder
import com.ambient.tv.ui.player.backend.mpvDecoderChoices

/** Shared by the renderer and video panels for library playback and live TV. */
@Composable
internal fun PlayerVideoOutputControls(backend: String) {
    if (backend !in setOf("mpv", "vlc")) return
    val metadata = LocalPlaybackMetadata.current ?: return
    val context = LocalContext.current
    val preferences = remember(context) { videoImagePreferences(context) }
    val title = TitleVideoSettingsStore.load(context, metadata)
    val resolution = ResolutionVideoProfileStore.load(context, metadata)
    val settings = BackgroundPlaybackSession.videoSettings(metadata, PlayerVideoSettings.from(preferences)
        .withResolution(resolution).withTitle(title))
    val caps by VideoAccelerationRuntime.capabilities.collectAsState()
    LaunchedEffect(Unit) { VideoAccelerationRuntime.refresh(context) }
    val mpv = backend == "mpv"
    val ready = metadata.resumeState as? PlayerUiState.Ready
    val softwareDvAv1 = mpv && ready?.let {
        (it.forceMpvSoftware || !it.hardwareVideoDecoder) && RendererCapabilityPolicy.nativeDolbyVisionAllowed(
            it.videoCodec, it.videoDynamicRange, it.videoProfile, it.runtimeHdrStandard == HdrStandard.DOLBY_VISION,
            it.playbackMode == com.ambient.tv.domain.playback.PlaybackMode.TRANSCODE)
    } == true
    // Same inputs as the player's own decision (MpvPlaybackView): same playback only, title key,
    // configured title/resolution options with global SVP, Dolby Vision from the track list.
    val activeMpv = if (mpv) (BackgroundPlaybackSession.activeHandle() as? com.ambient.tv.ui.player.backend.MpvPlaybackController)
        ?.takeIf { sameVideoSettingsPlayback(metadata, BackgroundPlaybackSession.snapshot.value.metadata) } else null
    val mediaKey = com.ambient.tv.ui.player.backend.mpvHdrGpuMediaKey(metadata, activeMpv?.url)
    val runtimeHdr = if (activeMpv?.dolbyVisionDetected == true) HdrStandard.DOLBY_VISION else activeMpv?.sourceHdrStandard
    val mpvSource = if (mpv) com.ambient.tv.ui.player.backend.mpvHdrGpuSourceStandard(metadata.handheldHdrStandard,
        com.ambient.tv.ui.player.backend.MpvHdrGpuSession.detectedHdr(mediaKey) ?: runtimeHdr,
        dolbyVisionRuntime = activeMpv?.dolbyVisionDetected == true) else null
    val display = HdrSupport.displayStandards(context)
    val passthroughRunning = activeMpv?.hdrPassthroughRunning == true
    val passthroughConfirmed = activeMpv?.hdrPassthroughConfirmed == true
    val failure = com.ambient.tv.ui.player.backend.MpvHdrGpuSession.failure(mediaKey,
        com.ambient.tv.ui.player.backend.mpvHdrGpuResolutionKey(metadata),
        com.ambient.tv.ui.player.backend.mpvHdrGpuDisplayKey(context, display))
    val explicitDirect = com.ambient.tv.ui.player.backend.mpvHdrGpuExplicitDirect(
        BackgroundPlaybackSession.videoSettingsOverride(metadata)?.mpvOutput, title?.mpvOutput, resolution?.mpvOutput,
        preferences.mpvVideoOutputModeKey)
    val effectsActive = com.ambient.tv.ui.player.backend.mpvHdrGpuEffectsActiveFor(context, metadata,
        activeMpv?.imageOptions ?: com.ambient.tv.ui.player.backend.mpvHdrGpuConfiguredImageOptions(preferences, title, resolution),
        passthroughRunning)
    val tvDevice = remember(context) { com.ambient.tv.ui.player.backend.mpvHdrGpuTvDevice(context) }
    fun hdrGpuFor(output: String, explicit: Boolean) = if (!mpv) com.ambient.tv.ui.player.backend.MpvHdrGpuDecision.NOT_APPLICABLE
        else com.ambient.tv.ui.player.backend.mpvHdrGpuDecision(preferences.mpvHdrGpuEnabled, output, mpvSource, display,
            caps, reducedVideoEffects(context), failure, explicitDirect = explicit, effectsActive = effectsActive, tvDevice = tvDevice)
    val hdrGpu = hdrGpuFor(settings.mpvOutput, explicitDirect)
    // With "Direkt" chosen the passthrough must stay selectable again.
    val hdrGpuProbe = hdrGpuFor("vulkan", explicit = false)
    val hdrGpuAvailable = hdrGpuProbe.gpu
    val nativeHdr = !softwareDvAv1 && playerVideoOutputNativeHdr(backend, metadata.handheldHdrStandard, metadata.hdrBaseLayer,
        mpvSource, display, hdrGpu.gpu)
    val output = if (softwareDvAv1) {
        when (activeMpv?.configuredVideoOutput()) {
            "gpu-next / Vulkan" -> "vulkan"
            "gpu", "gpu-next / OpenGL" -> "gpu"
            else -> if (settings.mpvOutput != "gpu" && caps.mpvVulkanOutput &&
                activeMpv?.accelerationFallback?.contains("OpenGL") != true) "vulkan" else "gpu"
        }
    } else if (mpv) settings.mpvOutput else settings.vlcOutput
    // Unlike native passthrough, the opt-in VLC route renders supported
    // HDR sources into a characterized PQ or HLG swapchain.
    val vlcHdrTargetAvailable = !mpv && metadata.hasVideo != false &&
        com.ambient.tv.ui.player.backend.vlcHdrPlusDisplayTarget(context, metadata.handheldHdrStandard) != null
    val disabledOutputs = disabledPlayerVideoOutputs(backend, caps, nativeHdr && !hdrGpuAvailable,
        hdrGpuAvailable && !hdrGpuProbe.openGl, vlcHdrTargetAvailable = vlcHdrTargetAvailable) +
        if (softwareDvAv1) setOf("direct") else emptySet()
    val outputs = buildList {
        add("auto" to stringResource(R.string.player_automatic))
        if (mpv) {
            add("direct" to stringResource(R.string.renderer_output_direct))
            add("gpu" to stringResource(R.string.renderer_output_opengl))
        } else add("android" to stringResource(R.string.renderer_output_android))
        if ("vulkan" !in disabledOutputs) add("vulkan" to stringResource(R.string.renderer_output_vulkan))
    }
    val shownOutput = output.takeIf { selected -> outputs.any { it.first == selected } } ?: "auto"
    PlayerDropUpSelector(
        label = stringResource(if (mpv) R.string.vulkan_mpv_output else R.string.vulkan_vlc_output),
        value = outputs.first { it.first == shownOutput }.second,
        options = outputs, selectedKey = shownOutput,
        disabledKeys = disabledOutputs,
        onSelected = { next ->
            if (next !in disabledOutputs) {
                BackgroundPlaybackSession.setVideoSettings(metadata,
                    if (mpv) settings.withMpvOutput(next) else settings.copy(vlcOutput = next))
            }
        }, modifier = androidx.compose.ui.Modifier.describesSetting(stringResource(R.string.about_vulkan_mpv_output)))
    if (mpv) {
        val hardware = if (softwareDvAv1) false else ready?.hardwareVideoDecoder ?: RuntimeCodecSupport.hasHardwareVideoDecoder
        val disabledDecoders = disabledPlayerVideoDecoders(output, caps, nativeHdr) +
            if (softwareDvAv1) setOf("auto", "mediacodec", "vulkan") else emptySet()
        val decoders = mpvDecoderChoices(hardware)
            .filter { it != "vulkan" || it !in disabledDecoders }
            .map { it to mpvDecoderLabel(it) }
        val decoder = (if (softwareDvAv1) "software" else effectiveMpvDecoder(settings.mpvDecoder, hardware))
            .takeIf { selected -> decoders.any { it.first == selected } } ?: "auto"
        PlayerDropUpSelector(
            label = stringResource(R.string.vulkan_decoder),
            value = decoders.first { it.first == decoder }.second,
            options = decoders, selectedKey = decoder,
            disabledKeys = disabledDecoders,
            onSelected = { next ->
                if (next !in disabledDecoders && !softwareDvAv1) {
                    BackgroundPlaybackSession.setVideoSettings(metadata, settings.copy(mpvDecoder = next))
                }
            }, modifier = androidx.compose.ui.Modifier.describesSetting(stringResource(R.string.about_vulkan_decoder)))
    }
    // "Automatisch" without anything that needs the GPU also runs direct (planMpvAcceleration).
    val autoRunsDirect = mpv && !softwareDvAv1 && output == "auto" &&
        !mpvOutputHasGpuStage(output, activeMpv?.takeIf { it.engineConfirmed }?.supportsGpuFilters)
    if (autoRunsDirect) ImageStatus(com.ambient.tv.ui.common.StatusTone.INFO, stringResource(R.string.mpv_auto_direct_no_gpu))
    if (mpv && output == "direct") {
        // Direct output has no GPU stage: say why upscalers, filters, SVP and smoothing are missing,
        // and where the choice comes from when a saved width profile sets it.
        val fromWidth = resolution?.mpvOutput == "direct" && title?.mpvOutput == null &&
            BackgroundPlaybackSession.videoSettingsOverride(metadata)?.mpvOutput == null
        ImageStatus(com.ambient.tv.ui.common.StatusTone.INFO, if (fromWidth) stringResource(R.string.mpv_direct_no_gpu_width,
            com.ambient.tv.data.local.VideoResolutionClass.label(ResolutionVideoProfileStore.matchedKey(context, metadata).orEmpty()))
            else stringResource(R.string.mpv_direct_no_gpu))
    }
    // The SDR curve is a GPU output setting (target-trc): nothing to set while MPV runs direct.
    if (mpv && !autoRunsDirect && output != "direct") {
        // Live A/B: re-applying the image options re-sends target-trc and re-tags the surface.
        SettingsHint(stringResource(R.string.settings_playback_scope_defaults))
        var curve by remember { mutableStateOf(preferences.mpvSdrCurveKey) }
        val curves = com.ambient.tv.ui.settings.sdrCurveChoices()
        PlayerDropUpSelector(
            label = stringResource(R.string.renderer_sdr_curve),
            value = curves.first { it.first == curve }.second,
            options = curves, selectedKey = curve,
            onSelected = { next ->
                curve = next
                preferences.mpvSdrCurveKey = next
                activeMpv?.let { it.updateImageOptions(it.imageOptions) }
            }, modifier = androidx.compose.ui.Modifier.describesSetting(stringResource(R.string.about_renderer_sdr_curve)))
    }
    ImageHint(stringResource(if (metadata.isLive) R.string.player_output_restart_live else R.string.player_output_restart))
    // An explicit GPU output under Sparsam still renders bilinear without shaders or SVP.
    if (sparsamGpuOutputHeadsUp(mpv, output, com.ambient.tv.ui.performance.LocalPerformanceProfile.current.gateExpensiveVideoVisuals)) {
        ImageStatus(com.ambient.tv.ui.common.StatusTone.WARNING, stringResource(R.string.player_output_sparsam_gpu))
        SparsamOverrideNotice(showText = false)
    }
    if (nativeHdr && !(vlcHdrTargetAvailable && output in setOf("auto", "vulkan") && "vulkan" !in disabledOutputs))
        ImageStatus(com.ambient.tv.ui.common.StatusTone.INFO, stringResource(R.string.player_output_hdr_direct))
    // "Als HDR markiert" once mpv and Android tagged the output PQ; the TV's mode only if Android reports it.
    if (passthroughRunning) ImageStatus(com.ambient.tv.ui.common.StatusTone.INFO, stringResource(mpvHdrPassthroughStatusRes(passthroughConfirmed, activeMpv.hdrDisplaySwitched)))
    hdrGpu.reason?.takeUnless { passthroughRunning || softwareDvAv1 }?.let { ImageStatus(com.ambient.tv.ui.common.StatusTone.WARNING, stringResource(mpvHdrGpuReasonRes(it))) }

}

/**
 * MPV renders through a GPU stage: OpenGL/Vulkan always, "Automatisch" only once the running
 * player reports it ([gpuActive] null = not known yet, keep the GPU rows).
 */
internal fun mpvOutputHasGpuStage(output: String, gpuActive: Boolean?): Boolean = when (output) {
    "direct" -> false
    "auto" -> gpuActive != false
    else -> true
}

/** Passthrough status: being marked, marked (display unknown), display in HDR, or display still SDR. */
internal fun mpvHdrPassthroughStatusRes(marked: Boolean, displaySwitched: Boolean?): Int = when {
    !marked -> R.string.player_output_hdr_gpu_checking
    displaySwitched == true -> R.string.player_output_hdr_gpu_display_switched
    displaySwitched == false -> R.string.player_output_hdr_gpu_display_waiting
    // Android does not report the TV's mode here: the TV's own HDR indicator tells.
    else -> R.string.player_output_hdr_gpu_active
}

internal fun sparsamGpuOutputHeadsUp(mpv: Boolean, output: String, reduced: Boolean): Boolean =
    mpv && reduced && output in setOf("vulkan", "gpu")

/** Why "HDR über GPU verarbeiten" left this HDR title on its usual route. */
internal fun mpvHdrGpuReasonRes(reason: com.ambient.tv.ui.player.backend.MpvHdrGpuReason): Int = when (reason) {
    com.ambient.tv.ui.player.backend.MpvHdrGpuReason.OUTPUT_DIRECT -> R.string.player_output_hdr_gpu_output_direct
    com.ambient.tv.ui.player.backend.MpvHdrGpuReason.DOLBY_VISION -> R.string.player_output_hdr_gpu_dolby_vision
    com.ambient.tv.ui.player.backend.MpvHdrGpuReason.NOT_HDR10 -> R.string.player_output_hdr_gpu_not_hdr10
    com.ambient.tv.ui.player.backend.MpvHdrGpuReason.SWAPCHAIN_NO_HDR10 -> R.string.player_output_hdr_gpu_swapchain
    com.ambient.tv.ui.player.backend.MpvHdrGpuReason.REDUCED_EFFECTS -> R.string.player_output_hdr_gpu_reduced
    com.ambient.tv.ui.player.backend.MpvHdrGpuReason.NO_EFFECTS -> R.string.player_output_hdr_gpu_no_effects
    com.ambient.tv.ui.player.backend.MpvHdrGpuReason.NOT_CONFIRMED -> R.string.player_output_hdr_gpu_not_confirmed
    com.ambient.tv.ui.player.backend.MpvHdrGpuReason.DISPLAY_NOT_SWITCHED -> R.string.player_output_hdr_gpu_display_not_switched
    com.ambient.tv.ui.player.backend.MpvHdrGpuReason.VULKAN_FALLBACK -> R.string.player_output_hdr_gpu_vulkan_fallback
    com.ambient.tv.ui.player.backend.MpvHdrGpuReason.OPENGL_FALLBACK -> R.string.player_output_hdr_gpu_opengl_fallback
    com.ambient.tv.ui.player.backend.MpvHdrGpuReason.OVERLOAD -> R.string.player_output_hdr_gpu_overload
    com.ambient.tv.ui.player.backend.MpvHdrGpuReason.SURFACE_UNVERIFIABLE -> R.string.player_output_hdr_gpu_surface_unverifiable
}

@Composable
internal fun mpvDecoderLabel(key: String): String = stringResource(when (key) {
    "mediacodec" -> R.string.renderer_decoder_mediacodec
    "vulkan" -> R.string.renderer_decoder_vulkan
    "software" -> R.string.vulkan_software
    else -> R.string.vulkan_decoder_auto
})
