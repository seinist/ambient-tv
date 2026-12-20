@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ambient.tv.ui.player

import androidx.compose.material.icons.filled.Animation
import com.ambient.tv.ui.common.describesSetting
import androidx.compose.material.icons.filled.AspectRatio
import androidx.compose.material.icons.filled.BlurLinear
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Tv
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.media3.exoplayer.ExoPlayer
import com.ambient.tv.R
import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.data.local.MpvImageOptions
import com.ambient.tv.data.local.VideoImageCatalog
import com.ambient.tv.data.local.VlcImageOptions
import com.ambient.tv.ui.common.GroupedPlayerDropUpSelector
import com.ambient.tv.ui.common.PlayerDropUpSection
import com.ambient.tv.ui.common.PlayerDropUpSelector
import com.ambient.tv.ui.common.SettingsHint
import com.ambient.tv.ui.common.SettingsSectionHeader
import com.ambient.tv.ui.performance.LocalPerformanceProfile
import com.ambient.tv.ui.player.backend.MpvBackendAvailability
import com.ambient.tv.ui.player.backend.MpvPlaybackController
import com.ambient.tv.ui.player.backend.VlcPlaybackController

/**
 * Bumped when the playback panel writes [AppPreferences.preferredDisplayModeKey]
 * so the existing display-mode request recomposes and applies the choice.
 *
 * [sessionFixedFor] keeps a manually chosen resolution for the current playback. Refresh rate still
 * follows the video: double rate (30→60, 50→100, 60→120) and 3:2 pulldown outrank the video's own frame rate.
 */
internal object PlaybackDisplayModeRevision {
    var tick by mutableIntStateOf(0)
        private set

    private var sessionFixedModeKey by mutableStateOf<String?>(null)
    private var sessionPlaybackKey by mutableStateOf<String?>(null)

    fun sessionFixedFor(playbackKey: String): String? =
        sessionFixedModeKey.takeIf { sessionPlaybackKey == playbackKey }

    fun bump(sessionFixedKey: String?, playbackKey: String) {
        sessionFixedModeKey = sessionFixedKey
        sessionPlaybackKey = playbackKey
        tick++
    }

    fun clearSessionFixed() {
        if (sessionFixedModeKey == null && sessionPlaybackKey == null) return
        sessionFixedModeKey = null
        sessionPlaybackKey = null
        tick++
    }

    fun clearSessionFixedFor(playbackKey: String) {
        if (sessionPlaybackKey == playbackKey) clearSessionFixed()
    }
}

/**
 * One video section. Groups appear only for options the current renderer applies.
 * Changing the renderer (engine or MPV/VLC output) recomposes the groups.
 */
@Composable
internal fun PlayerVideoSettingsGroups(
    /** One area (the panel's VIDEO_SECTION level); otherwise the list of areas. */
    sectionView: Boolean = false,
    /** Opens the area chosen in the list; [VideoPanelState.section] already names it. */
    onOpenSection: (() -> Unit)? = null,
    /** Playback speed for the Motion row when it differs from 1×; the speed control lives in the host. */
    motionSummary: String? = null,
    isLive: Boolean,
    rendererKey: String?,
    onRendererSelected: ((String, Boolean) -> Unit)?,
    showRenderer: Boolean,
    onDeinterlaceChanged: ((String, String) -> Unit)?,
    hasPresentationControls: Boolean = false,
    hasPlaybackControls: Boolean = false,
    presentationControls: @Composable () -> Unit = {},
    playbackControls: @Composable () -> Unit = {},
    hasOutputExtras: Boolean = false,
    outputExtras: @Composable () -> Unit = {},
    /** "svp", "svp_advanced" or "svp_experimental": the SVP sub-levels below Motion, each its own panel level. */
    subPage: String? = null,
    onOpenSubPage: ((String) -> Unit)? = null,
) {
    val handle = BackgroundPlaybackSession.activeHandle()
    val scale = rememberPlaybackScaleRelation()
    val context = LocalContext.current
    val media3Processing = (handle as? Media3PlaybackHandle)?.let { Media3ImageProcessing.get(context, it.player) }
    val media3FiltersUnavailable = media3Processing?.let {
        media3FiltersUnavailableReason(it.gpuEffectsSupported, it.sdrEffectsAllowed,
            LocalPerformanceProfile.current.gateExpensiveVideoVisuals)
    }
    val visible = when (handle) {
        is MpvPlaybackController -> playerPanelVideoVisibility("mpv", handle.supportsGpuFilters,
            handle.sdrImageProcessing, false, scale = scale, hdrInput = handle.hdrImageTransfer,
            hdrOutput = handle.uiHdrStandard() != null, hdrGpuPassthrough = handle.hdrPassthroughRunning,
            globalSvp = svpGloballyOffered(context))
        is VlcPlaybackController -> playerPanelVideoVisibility("vlc", false, false, false,
            globalSvp = svpGloballyOffered(context),
            vlcSoftware = handle.imageOptions.softwareProcessing,
            vlcSvp = com.ambient.tv.BuildConfig.VLC_SVP, scale = scale,
            hdrInput = LocalPlaybackMetadata.current?.handheldHdrStandard != null,
            vlcScalerApplies = !com.ambient.tv.ui.player.backend.vlcSurfaceBypassesSwscale(
                handle.usesAndroidSurfaceOutput, handle.imageOptions.softwareProcessing))
        is Media3PlaybackHandle -> playerPanelVideoVisibility("media3", false, false,
            media3Processing?.gpuEffectsSupported == true && media3Processing.sdrEffectsAllowed,
            media3SdrAllowed = media3Processing?.gpuEffectsSupported == true && media3Processing.sdrEffectsAllowed,
            scale = media3Processing?.scaleRelation ?: scale)
        else -> null
    }?.sparsam(LocalPerformanceProfile.current.gateExpensiveVideoVisuals, media3 = handle is Media3PlaybackHandle,
        mpv = handle is MpvPlaybackController)
    // SVP shows only where the active output can run it at all (MPV with GPU output, VLC with SVP),
    // like mpv picture smoothing; other reasons (performance mode, HDR, live state) stay visible.
    val svpEntryVisible = handle != null && svpGloballyOffered(context) && svpOutputCapable(handle)
    val hdrFacts = com.ambient.tv.ui.settings.rememberHdrControlFacts(videoImagePreferences(context).uiHdrModeKey)
    val hasSdrToHdrControl = com.ambient.tv.ui.display.sdrToHdrPlaybackControlVisible(hdrFacts)
    // Only areas with something to choose: HDR hints alone do not keep "Output" in the list.
    val hasOutputControls = rememberAvailableDisplayModes(context).size > 1 ||
        (handle is MpvPlaybackController && handle.supportsGpuFilters) ||
        (handle is VlcPlaybackController && (com.ambient.tv.BuildConfig.VLC_AHB_EXPERIMENT || com.ambient.tv.BuildConfig.VLC_SVP)) ||
        handle is Media3PlaybackHandle || hasOutputExtras || hasSdrToHdrControl ||
        com.ambient.tv.ui.display.LocalUiHdrState.current?.conversionExperiment?.available == true
    val settingsLevel = com.ambient.tv.ui.common.rememberSettingsLevel()
    // Simple shows picture format and speed only: no scalers, no SVP.
    val engineRows = settingsLevel.shows(com.ambient.tv.ui.common.SettingsLevel.ADVANCED)
    val available = buildList {
        if (showRenderer && onRendererSelected != null && rendererKey != null) add("renderer" to R.string.player_renderer)
        if (hasPresentationControls || (handle is MpvPlaybackController && handle.supportsGpuFilters) ||
            visible?.upscaler == true || visible?.downscaler == true ||
            visible?.media3Processing == true) add("scaling" to R.string.image_scaling)
        if (visible?.hasFilterSection(media3 = handle is Media3PlaybackHandle) == true) add("filters" to R.string.image_filters)
        if (hasPlaybackControls || svpEntryVisible) add("motion" to R.string.image_motion)
        if (visible?.picture == true) add("color" to R.string.image_color)
        if (hasOutputControls) add("output" to R.string.image_output)
    }.filter { (key, _) ->
        settingsLevel.shows(com.ambient.tv.ui.common.videoSectionLevel(key)) && when (key) {
            // Without the engine's rows these two areas need their own controls to be worth listing.
            "scaling" -> engineRows || hasPresentationControls
            "motion" -> hasPlaybackControls || (svpEntryVisible && engineRows)
            else -> true
        }
    }
    val videoState = com.ambient.tv.ui.common.LocalPlayerPanelNavigation.current?.videoState
        ?: remember { com.ambient.tv.ui.common.VideoPanelState() }
    var section by videoState::section
    val sections = available.map { it.first to stringResource(it.second) }
    // Right after a renderer/output switch the new engine has not reported what it supports yet:
    // keep the open area instead of falling back to the first one (which looked like a jump).
    val capabilitiesConfirmed = when (handle) {
        is MpvPlaybackController -> handle.engineConfirmed
        null -> false
        else -> true
    }
    val resolvedSection = resolveVideoSection(section, available.map { it.first }, capabilitiesConfirmed)
    val navigation = com.ambient.tv.ui.common.LocalPlayerPanelNavigation.current
    if (sectionView && subPage == null && resolvedSection == null && navigation != null) {
        // The area really is gone for this renderer: back to the list of areas.
        androidx.compose.runtime.LaunchedEffect(navigation, section) {
            navigation.back(com.ambient.tv.ui.common.UnifiedPlayerPanel.VIDEO_SECTION)
        }
    }
    val sectionPending = sectionView && subPage == null && !capabilitiesConfirmed && available.none { it.first == section }
    val activeSection = subPage ?: resolvedSection ?: sections.firstOrNull()?.first ?: return
    if (!sectionView && onOpenSection != null) {
        // The list: one row per area with what is set there; OK opens the area as its own level.
        PlaybackScopeHint(playbackProfileScopeSummary())
        if (hasSdrToHdrControl) {
            PlaybackScopeHint(stringResource(R.string.settings_playback_scope_defaults))
            PlayerSdrToHdrControl()
            SettingsSectionHeader(stringResource(R.string.image_category))
        }
        // Which saved profile the shown values come from, once for the panel (nothing for the default).
        ActivePlaybackProfileBadge()
        available.forEach { (key, title) ->
            com.ambient.tv.ui.common.PlayerPanelEntry(
                icon = videoSectionIcon(key),
                title = stringResource(title),
                value = videoSectionSummary(key, handle, rendererKey, media3Processing?.options,
                    upscalerApplies = visible?.upscaler == true ||
                        (handle is MpvPlaybackController && handle.supportsGpuFilters),
                    downscalerApplies = visible?.downscaler == true,
                    motionSummary = motionSummary, media3FiltersUnavailable = media3FiltersUnavailable != null),
                onClick = { section = key; onOpenSection() },
            )
        }
        return
    }
    androidx.compose.runtime.CompositionLocalProvider(com.ambient.tv.ui.common.LocalVideoPanelState provides videoState) {
        if (sectionPending) ImageStatus(com.ambient.tv.ui.common.StatusTone.INFO, stringResource(R.string.player_panel_switching_hint))
        // Inside an area: the same badge, for this area's values only.
        ActivePlaybackProfileBadge(activeSection)
        if (activeSection !in setOf("motion", "output")) PlaybackScopeHint(playbackProfileScopeSummary())
        if (activeSection == "renderer" && showRenderer && onRendererSelected != null && rendererKey != null) {
            PlayerRendererSelector(rendererKey, onRendererSelected)
            val backend = BackgroundPlaybackSession.activeHandle()?.let { handle ->
                when (handle) {
                    is MpvPlaybackController -> "mpv"
                    is VlcPlaybackController -> "vlc"
                    is Media3PlaybackHandle -> "media3"
                    else -> null
                }
            }
            backend?.let { PlayerVideoOutputControls(it) }
        }
        val openSvpAdvanced = { onOpenSubPage?.invoke("svp_advanced"); Unit }
        val openSvpExperimental = { onOpenSubPage?.invoke("svp_experimental"); Unit }
        if (engineRows) when (handle) {
            is MpvPlaybackController -> if (activeSection != "renderer") MpvVideoGroups(handle, onDeinterlaceChanged, activeSection, scale, openSvpAdvanced, openSvpExperimental)
            is VlcPlaybackController -> if (activeSection != "renderer") VlcVideoGroups(handle, isLive, onDeinterlaceChanged, activeSection, scale, openSvpAdvanced, openSvpExperimental)
            is Media3PlaybackHandle -> if (activeSection != "renderer") Media3VideoGroups(handle.player, activeSection)
        }
        // Media3 and other engines: the SVP level only explains why it is not available.
        if (activeSection == "svp" && handle !is MpvPlaybackController && handle !is VlcPlaybackController) {
            SvpMainPage("off", com.ambient.tv.data.local.SvpOptions(), { _, _ -> }, com.ambient.tv.ui.player.backend.SvpInactiveReason.ENGINE, onOpenAdvanced = {})
        }
        if (activeSection == "smoothing" && handle is MpvPlaybackController) {
            // The output may have changed while the level was open (e.g. to direct): say so.
            if (handle.supportsGpuFilters) {
                PlaybackScopeHint(playbackProfileScopeSummary())
                MpvSmoothingRow(handle)
            } else ImageStatus(com.ambient.tv.ui.common.StatusTone.INFO, stringResource(R.string.mpv_direct_no_gpu))
        }
        if (activeSection == "scaling") {
            if (hasPresentationControls) {
                PlaybackScopeHint(stringResource(R.string.settings_playback_scope_current))
            }
            presentationControls()
        }
        if (activeSection == "motion") {
            // SVP gets its own level; playback speed stays directly under Motion.
            if (svpEntryVisible && engineRows) {
                PlaybackScopeHint(playbackProfileScopeSummary())
                SvpPanelEntry(handle) { onOpenSubPage?.invoke("svp") }
            }
            // Picture smoothing: its own level beside SVP (MPV with GPU output only).
            if (engineRows && handle is MpvPlaybackController && handle.supportsGpuFilters)
                SmoothingPanelEntry(handle) { onOpenSubPage?.invoke("smoothing") }
            if (hasPlaybackControls) {
                PlaybackScopeHint(stringResource(R.string.settings_playback_scope_current))
            }
            playbackControls()
        }
        if (activeSection == "output" && (handle !is MpvPlaybackController || !handle.supportsGpuFilters)) PlayerDisplayModeGroup()
        if (activeSection == "output") {
            PlayerHdrDiagnostics()
            if (hasSdrToHdrControl) {
                PlaybackScopeHint(stringResource(R.string.settings_playback_scope_defaults))
                PlayerSdrToHdrControl()
            }
            outputExtras()
        }
    }
}

/** Renderer choice alone; audio-only playback shows nothing else in its video panel. */
@Composable
internal fun PlayerRendererSelector(rendererKey: String, onRendererSelected: (String, Boolean) -> Unit) {
    val context = LocalContext.current
    val metadata = LocalPlaybackMetadata.current
    val availability = rememberPlayerRendererAvailability(metadata)
    // Its level is titled "Player" (video area and audio-only panel alike).
    PlayerDropUpSelector(
        label = stringResource(R.string.player_renderer_current),
        value = rendererLabel(rendererKey),
        options = rendererOptions(),
        selectedKey = rendererKey,
        disabledKeys = availability.disabledKeys,
        onSelected = {
            selectAvailablePlayerRenderer(context, metadata, it, onRendererSelected)
        }, modifier = androidx.compose.ui.Modifier.describesSetting(stringResource(R.string.about_player_renderer_current)))
    if (availability.dolbyVision && !availability.nativeDolbyVisionAllowed) {
        ImageStatus(com.ambient.tv.ui.common.StatusTone.WARNING, stringResource(R.string.player_renderer_dolby_vision_only_media3))
    }
    metadata?.liveRendererOrigin?.takeUnless { availability.dolbyVision }?.let { origin ->
        val reason = when (origin) {
            com.ambient.tv.ui.tvheadend.LiveRendererOrigin.DEFAULT -> R.string.channel_renderer_default
            com.ambient.tv.ui.tvheadend.LiveRendererOrigin.CHANNEL -> R.string.channel_renderer_saved
            com.ambient.tv.ui.tvheadend.LiveRendererOrigin.LIVE_PRESET -> R.string.channel_renderer_live_preset
            com.ambient.tv.ui.tvheadend.LiveRendererOrigin.VIDEO_PRESET -> R.string.channel_renderer_video_preset
            com.ambient.tv.ui.tvheadend.LiveRendererOrigin.MANUAL -> R.string.channel_renderer_manual
            com.ambient.tv.ui.tvheadend.LiveRendererOrigin.RECOVERY -> R.string.channel_renderer_recovery
            com.ambient.tv.ui.tvheadend.LiveRendererOrigin.DOLBY_VISION -> R.string.channel_renderer_dv
            com.ambient.tv.ui.tvheadend.LiveRendererOrigin.UNAVAILABLE -> R.string.channel_renderer_unavailable
        }
        ImageStatus(com.ambient.tv.ui.common.StatusTone.WARNING, stringResource(reason, rendererLabel(if (rendererKey == "auto") "media3" else rendererKey)))
    }
    if (!MpvBackendAvailability.isAvailable) {
        ImageStatus(com.ambient.tv.ui.common.StatusTone.WARNING, stringResource(R.string.player_mpv_unavailable_device))
    }
}

@Composable
internal fun rememberPlaybackScaleRelation(): VideoScaleRelation {
    val context = LocalContext.current
    val metadata = LocalPlaybackMetadata.current
    // Read the display revision so a mode change also re-evaluates the physical output size.
    PlaybackDisplayModeRevision.tick
    val activity = context.findActivity()
    val modeId = DisplayRefreshRateMatcher.currentModeId(activity)
    val mode = DisplayRefreshRateMatcher.supportedModes(context).firstOrNull { it.modeId == modeId }
    return videoScaleRelation(metadata?.sourceWidth, metadata?.sourceHeight, mode?.width, mode?.height)
}


@Composable
private fun rendererOptions(): List<Pair<String, String>> = buildList {
    add("auto" to stringResource(R.string.player_automatic))
    add("media3" to "Media3")
    if (com.ambient.tv.ui.player.backend.VlcBackendAvailability.isAvailable) add("vlc" to "VLC")
    if (MpvBackendAvailability.isAvailable) add("mpv" to "MPV")
}

@Composable
internal fun rendererLabel(key: String): String = when (key) {
    "media3" -> "Media3"
    "vlc" -> "VLC"
    "mpv" -> "MPV"
    else -> stringResource(R.string.player_automatic)
}

@Composable
private fun MpvVideoGroups(
    controller: MpvPlaybackController,
    onDeinterlaceChanged: ((String, String) -> Unit)?,
    section: String,
    scale: VideoScaleRelation,
    onOpenSvpAdvanced: () -> Unit = {},
    onOpenSvpExperimental: () -> Unit = {},
) {
    val visibility = playerPanelVideoVisibility(
        engine = "mpv",
        gpuFilters = controller.supportsGpuFilters,
        shadersApply = controller.sdrImageProcessing,
        media3ScalerApplies = false,
        scale = scale,
        hdrInput = controller.hdrImageTransfer,
        hdrOutput = controller.uiHdrStandard() != null,
        hdrGpuPassthrough = controller.hdrPassthroughRunning,
        globalSvp = svpGloballyOffered(LocalContext.current),
    ).sparsam(LocalPerformanceProfile.current.gateExpensiveVideoVisuals, mpv = true)
    val context = LocalContext.current
    val preferences = remember(context) { videoImagePreferences(context) }
    val options = controller.imageOptions
    if (section == "filters" || section == "scaling") ProcessingGuardControls(controller.processingGuard, controller::retryProcessingGuard)
    if (section in setOf("scaling", "filters", "svp", "output")) {
        controller.shieldSoftwareStatus?.let { ImageStatus(com.ambient.tv.ui.common.StatusTone.INFO, it) }
    }
    fun change(next: MpvImageOptions) {
        controller.updateImageOptions(next)
        if (controller.saveImageDefaults) preferences.mpvImageOptions = controller.imageOptions
    }
    if (section == "scaling" && controller.supportsGpuFilters) {
        // Sparsam or a low-end device: untouched defaults run cheap (bilinear, no sigmoid); a chosen value applies.
        if (mpvCheapDefaultsActive()) MpvSparsamLockedRows(options, setOf(MpvSparsamField.UPSCALER, MpvSparsamField.CHROMA,
            MpvSparsamField.DOWNSCALER, MpvSparsamField.SIGMOID))
        // A pick here is deliberate, also of the default value: it no longer runs cheap.
        MpvScalingRows(options, visibility.shaderUpscalers, visibility.upscaler, visibility.downscaler,
            { markMpvImageExplicitChoice(preferences); change(it) },
            hdr = visibility.hdrShaders)
        if (controller.rgbPlaneRoute()) ImageStatus(com.ambient.tv.ui.common.StatusTone.INFO, stringResource(R.string.frame_transport_rgb_chroma_idle))
        upscalerNotNeededHint(scale)?.let { ImageStatus(com.ambient.tv.ui.common.StatusTone.INFO, stringResource(it)) }
    }
    val showFilters = visibility.deinterlace || visibility.deband || visibility.shaders
    if (section == "filters" && showFilters) {
        if (visibility.deinterlace) {
            PanelDeinterlaceRows(
                backend = "mpv",
                mode = controller.deinterlaceModeKey,
                filter = controller.deinterlaceFilterKey,
                failed = controller.deinterlaceFailed,
                onMode = { mode ->
                    controller.setDeinterlace(mode != "off", controller.deinterlaceFilterKey, mode == "auto")
                    onDeinterlaceChanged?.invoke(mode, controller.deinterlaceFilterKey)
                },
                onFilter = { filter ->
                    val mode = controller.deinterlaceModeKey
                    controller.setDeinterlace(mode != "off", filter, mode == "auto")
                    onDeinterlaceChanged?.invoke(mode, filter)
                },
            )
        }
        if (mpvCheapDefaultsActive()) MpvSparsamLockedRows(options, setOf(MpvSparsamField.DEBAND))
        if (visibility.deband) {
            ImageChoice(R.string.player_deband, options.deband, imageStrengths(), about = stringResource(R.string.about_player_deband)) {
                markMpvImageExplicitChoice(preferences)
                change(options.copy(deband = it))
            }
        }
        if (visibility.shaders) {
            if (options.scaler !in setOf("fsr", "nis")) {
                GroupedImageChoice(R.string.image_sharpen, options.sharpening, about = stringResource(R.string.about_image_sharpen), sections = listOf(
                    PlayerDropUpSection(stringResource(R.string.image_sharpen_builtin), imageStrengths()),
                    PlayerDropUpSection(stringResource(R.string.image_sharpen_shader), listOf("cas" to "AMD CAS", "adaptive" to "Adaptive Sharpen")),
                )) { change(options.copy(sharpening = it)) }
            } else ImageStatus(com.ambient.tv.ui.common.StatusTone.INFO, stringResource(if (options.scaler == "nis") R.string.image_nis_integrated_sharpen else R.string.image_fsr_integrated_sharpen))
            // SDR-only cleanup: MPV prefers the GPU luma hook; lavfi is a fallback.
            if (visibility.denoise) {
                ImageChoice(if (options.frameTransport == "resident") R.string.frame_transport_gpu_denoise else R.string.image_denoise, options.denoise, imageStrengths(), about = stringResource(R.string.about_image_denoise)) { change(options.copy(denoise = it)) }
                ImageChoice(R.string.image_deblock, options.deblock, imageStrengths(), about = stringResource(R.string.about_image_deblock)) { change(options.copy(deblock = it)) }
            }
            // PQ output (HDR über GPU): grain is not loaded, see mpvImageShaderKeys(pqOutput).
            if (!visibility.hdrPassthrough) {
                ImageChoice(R.string.image_film_grain, options.filmGrain, imageStrengths(), about = stringResource(R.string.about_image_film_grain)) { change(options.copy(filmGrain = it)) }
            }
            if (visibility.hdrShaders) ImageStatus(com.ambient.tv.ui.common.StatusTone.INFO, stringResource(
                if (visibility.hdrPassthrough) R.string.image_mpv_hdr_passthrough else R.string.image_mpv_hdr_limited))
            // SSimSuperRes is only loaded while upscaling and never on top of FSR/NIS.
            if (!visibility.hdrShaders && mpvSuperResRowVisible(options.scaler, scale)) {
                ImageChoice(R.string.image_superres, if (options.superResolution) "on" else "off", imageOnOff(), about = stringResource(R.string.about_image_superres)) {
                    change(options.copy(superResolution = it == "on"))
                }
            }
        }
    }
    if (section == "svp" || section == "svp_advanced" || section == "svp_experimental") {
        // SVP and smoothing are either/or: switching SVP on switches smoothing off.
        val changeSvp: (String, com.ambient.tv.data.local.SvpOptions) -> Unit = { mode, svp ->
            change(options.copy(svpMode = mode, svp = svp, smoothing = options.smoothing && mode == "off"))
        }
        if (section == "svp" && controller.supportsGpuFilters) SparsamOverrideNotice(forSvp = true)
        if (section != "svp_advanced") SvpMainPage(options.svpMode, options.svp, changeSvp,
            svpUiUnavailable(controller.supportsGpuFilters, LocalPerformanceProfile.current.allowSvpInterpolation),
            controller::svpState, options.frameTransport, autoResident = true,
            seamlessAvailable = com.ambient.tv.ui.player.backend.MpvNativeFeatures.SVP_SEAMLESS in
                com.ambient.tv.ui.player.backend.MpvNativeFeatures.current,
            seamlessWarmAvailable = com.ambient.tv.ui.player.backend.MpvNativeFeatures.SVP_SEAMLESS_WARM in
                com.ambient.tv.ui.player.backend.MpvNativeFeatures.current,
            priorityAvailable = true,
            parallelAvailable = com.ambient.tv.ui.player.backend.MpvNativeFeatures.SVP_PARALLEL in
                com.ambient.tv.ui.player.backend.MpvNativeFeatures.current,
            codecVectorsAvailable = com.ambient.tv.ui.player.backend.MpvNativeFeatures.SVP_CODEC_VECTORS in
                com.ambient.tv.ui.player.backend.MpvNativeFeatures.current,
            gpuMotionAvailable = com.ambient.tv.ui.player.backend.MpvNativeFeatures.SVP_GPU_MOTION in
                com.ambient.tv.ui.player.backend.MpvNativeFeatures.current,
            frameModeAvailable = com.ambient.tv.ui.player.backend.MpvNativeFeatures.SVP_FRAME_MODE in
                com.ambient.tv.ui.player.backend.MpvNativeFeatures.current,
            sourceTargetAvailable = true,
            frameModeResidentAvailable = com.ambient.tv.ui.player.backend.MpvNativeFeatures.SVP_FRAME_MODE_RESIDENT in
                com.ambient.tv.ui.player.backend.MpvNativeFeatures.current,
            onOpenAdvanced = onOpenSvpAdvanced,
            experimentalPage = section == "svp_experimental", onOpenExperimental = onOpenSvpExperimental)
        else SvpAdvancedPage(options.svpMode, options.svp, changeSvp)
    }
    if (section == "color" && visibility.picture) {
        ImageLevel(R.string.image_brightness, options.brightness) { change(options.copy(brightness = it)) }
        ImageLevel(R.string.image_contrast, options.contrast) { change(options.copy(contrast = it)) }
        ImageLevel(R.string.image_saturation, options.saturation) { change(options.copy(saturation = it)) }
        if (visibility.pictureGamma) {
            ImageLevel(R.string.image_gamma, options.gamma) { change(options.copy(gamma = it)) }
        }
    }
    if (section == "output" && controller.supportsGpuFilters) {
        PlaybackScopeHint(playbackProfileScopeSummary())
        MpvFrameTransportChoice(options.frameTransport) { change(options.copy(frameTransport = it)) }
        val activeTransport = when (controller.frameTransportEvidence()) {
            "vulkan", "ahb-planes", "ahb-rgb" -> R.string.frame_transport_active_resident
            "copy" -> R.string.frame_transport_active_copy
            else -> null
        }
        activeTransport?.let { ImageStatus(com.ambient.tv.ui.common.StatusTone.INFO, stringResource(it)) }
        if (visibility.toneMapping) {
            ImageChoice(R.string.image_tonemap, options.toneMapping, toneMappingChoices(), about = stringResource(R.string.about_image_tonemap)) {
                change(options.copy(toneMapping = it))
            }
        }
        ImageChoice(R.string.image_dither, options.ditherDepth, listOf(
            "auto" to stringResource(R.string.player_automatic),
            "no" to stringResource(R.string.player_off),
            "8" to "8-bit",
            "10" to "10-bit",
        ), about = stringResource(R.string.about_image_dither)) { change(options.copy(ditherDepth = it)) }
        // The matrix shaders are SDR-only (MpvImageShaders): an HDR source never loads them.
        if (controller.sdrImageProcessing) ImageChoice(R.string.image_color_matrix, options.colorMatrix, listOf(
            "auto" to stringResource(R.string.player_off),
            "601_to_709" to stringResource(R.string.image_color_matrix_601_to_709),
            "709_to_601" to stringResource(R.string.image_color_matrix_709_to_601),
        ), about = stringResource(R.string.about_image_color_matrix)) { change(options.copy(colorMatrix = it)) }
        PlayerDisplayModeRows()
        if (!controller.sdrImageProcessing && controller.supportsGpuFilters) {
            ImageStatus(com.ambient.tv.ui.common.StatusTone.INFO, stringResource(R.string.image_sdr_only))
        }
    }
}

@Composable
private fun MpvScalingRows(
    options: MpvImageOptions,
    shaderUpscalers: Boolean,
    upscaling: Boolean,
    downscaling: Boolean,
    change: (MpvImageOptions) -> Unit,
    /** HDR source on the GPU VO: only HDR-safe upscalers, and no chroma / SSim shaders. */
    hdr: Boolean = false,
) {
    // Chroma shaders and SSimDownscaler stay SDR-only.
    val shadersApply = shaderUpscalers && !hdr
    val hdrUpscalers = com.ambient.tv.ui.player.backend.MPV_HDR_UPSCALERS
    if (upscaling) {
        val stored = options.scaler
        val selected = panelUpscalerKey(stored, VideoImageCatalog.mpvShaders.keys, shadersApply,
            stillRunning = if (hdr && shaderUpscalers) hdrUpscalers else emptySet())
        val sections = buildList {
            add(PlayerDropUpSection(stringResource(R.string.image_scaler_builtin), VideoImageCatalog.mpvBuiltins.toList()))
            if (shaderUpscalers) {
                add(PlayerDropUpSection(
                    stringResource(if (hdr) R.string.image_scaler_shader_hdr else R.string.image_scaler_shader),
                    panelShaderUpscalers(VideoImageCatalog.mpvShaders, hdr, hdrUpscalers).toList(),
                ))
            }
        }
        val choices = sections.flatMap { it.options }
        GroupedPlayerDropUpSelector(
            label = stringResource(R.string.player_upscaler),
            value = choices.firstOrNull { it.first == selected }?.second ?: VideoImageCatalog.mpvScalers[selected] ?: selected,
            sections = sections,
            selectedKey = selected,
            onSelected = { key -> if (key != options.scaler) change(options.copy(scaler = key)) }, modifier = androidx.compose.ui.Modifier.describesSetting(stringResource(R.string.about_player_upscaler)))
    }
    val chroma = VideoImageCatalog.chromaScalers.filterKeys { shadersApply || it !in VideoImageCatalog.chromaShaders }.toList()
    val chromaKey = if (!shadersApply && options.chromaScaler in VideoImageCatalog.chromaShaders) "lanczos" else options.chromaScaler
    ImageChoice(R.string.image_chroma, chromaKey, chroma, about = stringResource(R.string.about_image_chroma)) { change(options.copy(chromaScaler = it)) }
    if (downscaling) {
        val down = VideoImageCatalog.downscalers.filterKeys { shadersApply || it != "ssim_down" }.toList()
        val downKey = if (!shadersApply && options.downscaler == "ssim_down") "mitchell" else options.downscaler
        ImageChoice(R.string.image_downscaler, downKey, down, about = stringResource(R.string.about_image_downscaler)) { change(options.copy(downscaler = it)) }
    }
    if (upscaling || downscaling) {
        ImageLevelSlider(R.string.image_antiring, options.antiring, range = 0..100, step = 1, valueLabel = "${options.antiring} %", about = stringResource(R.string.about_image_antiring)) {
            change(options.copy(antiring = it))
        }
        if (upscaling) ImageChoice(R.string.image_sigmoid, if (options.sigmoid) "on" else "off", imageOnOff(), about = stringResource(R.string.about_image_sigmoid)) {
            change(options.copy(sigmoid = it == "on"))
        }
    }
}

@Composable
private fun VlcVideoGroups(
    controller: VlcPlaybackController,
    isLive: Boolean,
    onDeinterlaceChanged: ((String, String) -> Unit)?,
    section: String,
    scale: VideoScaleRelation,
    onOpenSvpAdvanced: () -> Unit = {},
    onOpenSvpExperimental: () -> Unit = {},
) {
    val options = controller.imageOptions
    val visibility = playerPanelVideoVisibility(
        engine = "vlc",
        gpuFilters = false,
        shadersApply = false,
        media3ScalerApplies = false,
        vlcSoftware = options.softwareProcessing,
        vlcSvp = com.ambient.tv.BuildConfig.VLC_SVP,
        scale = scale,
        hdrInput = LocalPlaybackMetadata.current?.handheldHdrStandard != null,
        vlcScalerApplies = !com.ambient.tv.ui.player.backend.vlcSurfaceBypassesSwscale(
            controller.usesAndroidSurfaceOutput, options.softwareProcessing),
        globalSvp = svpGloballyOffered(LocalContext.current),
    ).sparsam(LocalPerformanceProfile.current.gateExpensiveVideoVisuals)
    val context = LocalContext.current
    val preferences = remember(context) { videoImagePreferences(context) }
    fun change(next: VlcImageOptions) {
        controller.updateImageOptions(next, preservePosition = !isLive)
        if (controller.saveImageDefaults) preferences.vlcImageOptions = controller.imageOptions
    }
    if (section == "scaling" && visibility.upscaler) {
        ImageChoice(R.string.player_upscaler, options.scaler, VideoImageCatalog.vlcScalers.toList(), description = stringResource(R.string.image_vlc_scaler_hint),) {
            change(options.copy(scaler = it))
        }
    }
    if (section == "filters") {
        PanelDeinterlaceRows(
            backend = "vlc",
            mode = controller.deinterlaceMode,
            filter = controller.deinterlaceFilter,
            failed = false,
            onMode = { mode ->
                controller.setDeinterlace(mode, controller.deinterlaceFilter, preservePosition = !isLive)
                onDeinterlaceChanged?.invoke(mode, controller.deinterlaceFilter)
            },
            onFilter = { filter ->
                controller.setDeinterlace(controller.deinterlaceMode, filter, preservePosition = !isLive)
                onDeinterlaceChanged?.invoke(controller.deinterlaceMode, filter)
            },
        )
        // Sparsam forces hardware processing; the CPU filter rows would have no effect.
        if (LocalPerformanceProfile.current.gateExpensiveVideoVisuals) {
            ImageStatus(com.ambient.tv.ui.common.StatusTone.WARNING, stringResource(R.string.image_filters_sparsam_hint))
            SparsamOverrideNotice(showText = false)
        } else ImageChoice(R.string.image_processing, if (options.softwareProcessing) "software" else "hardware", listOf(
            "hardware" to stringResource(R.string.image_vlc_hardware),
            "software" to stringResource(R.string.image_vlc_software),
        ), about = stringResource(R.string.about_image_processing)) { change(options.copy(softwareProcessing = it == "software")) }
        if (visibility.denoise) {
            ImageStatus(com.ambient.tv.ui.common.StatusTone.WARNING, stringResource(R.string.image_vlc_cpu_hint))
            ImageChoice(R.string.player_deband, options.deband, imageStrengths(), about = stringResource(R.string.about_player_deband)) { change(options.copy(deband = it)) }
            ImageChoice(R.string.image_denoise, options.denoise, imageStrengths(), about = stringResource(R.string.about_image_denoise)) { change(options.copy(denoise = it)) }
        }
    }
    if (section == "svp" || section == "svp_advanced" || section == "svp_experimental") {
        val changeSvp: (String, com.ambient.tv.data.local.SvpOptions) -> Unit = { mode, svp -> change(options.copy(svpMode = mode, svp = svp)) }
        if (section != "svp_advanced") SvpMainPage(options.svpMode, options.svp, changeSvp,
            svpUiUnavailable(com.ambient.tv.BuildConfig.VLC_SVP, LocalPerformanceProfile.current.allowSvpInterpolation),
            controller::svpState, options.frameTransport,
            // The app's own VLC build carries the filter with these engine modes (an older filter
            // ignores them). Priority there concerns VLC's CPU extras.
            priorityAvailable = true, parallelAvailable = true, gpuMotionAvailable = true, vlcPriority = true,
            // The app's own VLC filter knows frames/sceneblend; an older one ignores them.
            frameModeAvailable = true, frameModeResidentAvailable = true,
            onOpenAdvanced = onOpenSvpAdvanced,
            experimentalPage = section == "svp_experimental", onOpenExperimental = onOpenSvpExperimental)
        else SvpAdvancedPage(options.svpMode, options.svp, changeSvp)
    }
    if (section == "color" && visibility.picture) {
        ImageLevel(R.string.image_brightness, options.brightness) { change(options.copy(brightness = it)) }
        ImageLevel(R.string.image_contrast, options.contrast) { change(options.copy(contrast = it)) }
        ImageLevel(R.string.image_saturation, options.saturation) { change(options.copy(saturation = it)) }
        ImageLevel(R.string.image_gamma, options.gamma) { change(options.copy(gamma = it)) }
    }
    if (section == "output" && (com.ambient.tv.BuildConfig.VLC_AHB_EXPERIMENT || com.ambient.tv.BuildConfig.VLC_SVP)) {
        PlaybackScopeHint(playbackProfileScopeSummary())
        MpvFrameTransportChoice(options.frameTransport, vlc = true) { change(options.copy(frameTransport = it)) }
    }
    if (section in setOf("filters", "scaling") && controller.imageProcessingFallback) {
        ImageStatus(com.ambient.tv.ui.common.StatusTone.ERROR, stringResource(R.string.image_vlc_fallback))
        com.ambient.tv.ui.common.TvActionButton(stringResource(R.string.processing_retry), controller::retryProcessingFallback)
    }
}

/**
 * The "Glättung" level below Motion, beside SVP: method (off by default), target rate and the
 * expert near-equal-rate switch; saved like the image options.
 * Target rate always; the further time filters and "also at nearly equal rates" at Expert level.
 */
@Composable
private fun MpvSmoothingRow(controller: MpvPlaybackController) {
    val context = LocalContext.current
    val preferences = remember(context) { videoImagePreferences(context) }
    val expert = com.ambient.tv.ui.common.rememberSettingsLevel().shows(com.ambient.tv.ui.common.SettingsLevel.EXPERT)
    val o = controller.imageOptions.normalized()
    fun change(next: com.ambient.tv.data.local.MpvImageOptions) {
        controller.updateImageOptions(next)
        if (controller.saveImageDefaults) preferences.mpvImageOptions = controller.imageOptions
    }
    val key = if (!o.smoothing) "off" else o.smoothingFilter
    // Live status first, so it is visible at a glance whether smoothing runs.
    if (o.smoothing) {
        val state = controller.smoothingState
        ImageStatus(if (state == com.ambient.tv.ui.player.backend.MpvSmoothingState.RUNNING) com.ambient.tv.ui.common.StatusTone.OK
            else com.ambient.tv.ui.common.StatusTone.INFO, smoothingStatusText(state, controller.smoothingRates))
    } else if (o.svpMode != "off") ImageHint(stringResource(R.string.smoothing_svp_exclusive_hint))
    val filters = buildList {
        add("off" to stringResource(R.string.player_off))
        add("oversample" to stringResource(R.string.mpv_smoothing_oversample))
        // Expert filters stay listed while chosen, so a saved value is never shown as something else.
        if (expert || key == "sphinx") add("sphinx" to stringResource(R.string.mpv_smoothing_sphinx))
        if (expert || key == "linear") add("linear" to stringResource(R.string.mpv_smoothing_linear))
        add("mitchell" to stringResource(R.string.mpv_smoothing_mitchell))
        if (expert || key == "catmull_rom") add("catmull_rom" to stringResource(R.string.mpv_smoothing_catmull_rom))
    }
    ImageChoice(R.string.mpv_smoothing_method, key, filters, stringResource(when (key) {
        "off" -> R.string.mpv_smoothing_off_hint
        "mitchell" -> R.string.mpv_smoothing_mitchell_hint
        "linear" -> R.string.mpv_smoothing_linear_hint
        "sphinx" -> R.string.mpv_smoothing_sphinx_hint
        "catmull_rom" -> R.string.mpv_smoothing_catmull_rom_hint
        else -> R.string.mpv_smoothing_on_hint
    })) {
        // Either/or with SVP: choosing a smoothing method switches SVP off.
        change(controller.imageOptions.copy(smoothing = it != "off",
            smoothingFilter = if (it == "off") o.smoothingFilter else it,
            svpMode = if (it != "off") "off" else controller.imageOptions.svpMode))
    }
    if (!o.smoothing) return
    // Target rate, as with SVP: display rate, at most 60 fps, or twice the source rate.
    ImageChoice(R.string.svp_target, o.smoothingTarget, listOf(
        "display" to stringResource(R.string.svp_display_rate),
        "max60" to stringResource(R.string.svp_max_60),
        "double" to stringResource(R.string.mpv_smoothing_target_double),
    ), stringResource(when (o.smoothingTarget) {
        "double" -> R.string.mpv_smoothing_target_double_hint
        "max60" -> R.string.mpv_smoothing_target_max60_hint
        else -> R.string.mpv_smoothing_target_display_hint
    })) {
        change(controller.imageOptions.copy(smoothingTarget = it))
    }
    if (expert || o.smoothingAlways) ImageChoice(R.string.mpv_smoothing_always, if (o.smoothingAlways) "on" else "off", listOf(
        "off" to stringResource(R.string.player_off), "on" to stringResource(R.string.player_on),
    ), stringResource(R.string.mpv_smoothing_always_hint)) {
        change(controller.imageOptions.copy(smoothingAlways = it == "on"))
    }
}

/** "Glättung" row under Motion: off, or filter · target. */
@Composable
private fun SmoothingPanelEntry(controller: MpvPlaybackController, onOpen: () -> Unit) {
    val o = controller.imageOptions.normalized()
    val state = controller.smoothingState
    val value = when {
        !o.smoothing -> stringResource(R.string.player_off)
        else -> stringResource(mpvSmoothingFilterLabel(o.smoothingFilter)) + " · " + smoothingStatusText(state, controller.smoothingRates)
    }
    com.ambient.tv.ui.common.PlayerPanelEntry(icon = androidx.compose.material.icons.Icons.Filled.BlurLinear,
        title = stringResource(R.string.mpv_smoothing), value = value, onClick = onOpen)
}

/** Live status of picture smoothing: running with its rates, or what holds it. */
@Composable
internal fun smoothingStatusText(state: com.ambient.tv.ui.player.backend.MpvSmoothingState, rates: Pair<Double, Double>?): String =
    when (state) {
        com.ambient.tv.ui.player.backend.MpvSmoothingState.RUNNING -> rates?.let {
            stringResource(R.string.smoothing_state_running_rates, smoothingFps(it.first), smoothingFps(it.second))
        } ?: stringResource(R.string.smoothing_state_running)
        com.ambient.tv.ui.player.backend.MpvSmoothingState.SVP_SELECTED -> stringResource(R.string.smoothing_state_svp)
        com.ambient.tv.ui.player.backend.MpvSmoothingState.NO_GPU -> stringResource(R.string.smoothing_state_no_gpu)
        com.ambient.tv.ui.player.backend.MpvSmoothingState.LIVE -> stringResource(R.string.smoothing_state_live)
        com.ambient.tv.ui.player.backend.MpvSmoothingState.PASSTHROUGH -> stringResource(R.string.smoothing_state_passthrough)
        com.ambient.tv.ui.player.backend.MpvSmoothingState.RATES_MATCH -> stringResource(R.string.smoothing_state_rates_match)
        com.ambient.tv.ui.player.backend.MpvSmoothingState.STARTING,
        com.ambient.tv.ui.player.backend.MpvSmoothingState.OFF -> stringResource(R.string.smoothing_state_starting)
    }

/** 23.976 → "23,98", 60.0 → "60" (locale decimal separator). */
internal fun smoothingFps(fps: Double): String =
    if (kotlin.math.abs(fps - kotlin.math.round(fps)) < 0.005) kotlin.math.round(fps).toInt().toString()
    else java.text.DecimalFormat("0.##").format(fps)

internal fun mpvSmoothingFilterLabel(filter: String): Int = when (filter) {
    "mitchell" -> R.string.mpv_smoothing_mitchell
    "linear" -> R.string.mpv_smoothing_linear
    "catmull_rom" -> R.string.mpv_smoothing_catmull_rom
    "sphinx" -> R.string.mpv_smoothing_sphinx
    else -> R.string.mpv_smoothing_oversample
}

internal fun mpvSmoothingTargetLabel(target: String): Int = when (target) {
    "double" -> R.string.mpv_smoothing_target_double
    "max60" -> R.string.svp_max_60
    else -> R.string.svp_display_rate
}

/** The active renderer and output can run SVP at all (direct MPV output and Media3 cannot). */
/** The user's SVP switch, and only while the SVP engine is installed (bundled or module). */
internal fun svpGloballyOffered(context: android.content.Context): Boolean =
    videoImagePreferences(context).svpAvailable && com.ambient.tv.modules.SystemModuleAvailability.svpOffered

internal fun svpOutputCapable(handle: Any?): Boolean = when (handle) {
    is MpvPlaybackController -> handle.supportsGpuFilters
    is VlcPlaybackController -> com.ambient.tv.BuildConfig.VLC_SVP
    else -> false
}

/** "SVP-Bewegungsglättung" row under Motion with the live summary of the current engine. */
@Composable
private fun SvpPanelEntry(handle: Any?, onOpen: () -> Unit) {
    val maximum = LocalPerformanceProfile.current.allowSvpInterpolation
    when (handle) {
        is MpvPlaybackController -> {
            val live = rememberSvpState(handle) { handle.svpState() }
            SvpEntryRow(svpSummary(handle.imageOptions.svpMode, handle.imageOptions.svp, live,
                svpUiUnavailable(handle.supportsGpuFilters, maximum)), onOpen)
        }
        is VlcPlaybackController -> {
            val live = rememberSvpState(handle) { handle.svpState() }
            SvpEntryRow(svpSummary(handle.imageOptions.svpMode, handle.imageOptions.svp, live,
                svpUiUnavailable(com.ambient.tv.BuildConfig.VLC_SVP, maximum)), onOpen)
        }
        else -> SvpEntryRow(svpReasonText(com.ambient.tv.ui.player.backend.SvpInactiveReason.ENGINE, com.ambient.tv.data.local.SvpOptions()), onOpen)
    }
}

@Composable
private fun Media3VideoGroups(player: ExoPlayer, section: String) {
    val context = LocalContext.current
    val processing = remember(player) { Media3ImageProcessing.get(context, player) }
    val preferences = remember(context) { videoImagePreferences(context) }
    // No master switch, as in MPV: every control is offered and a chosen setting runs.
    val options = processing.options.shown()
    if (section == "filters" || section == "scaling") ProcessingGuardControls(processing.processingGuard, processing::retryProcessingGuard)
    if (section == "output") {
        ImageStatus(com.ambient.tv.ui.common.StatusTone.INFO, stringResource(if (processing.gpuPipelineInitialized) R.string.frame_transport_media3_gpu else R.string.frame_transport_media3_auto))
    }
    val visibility = playerPanelVideoVisibility(
        engine = "media3",
        gpuFilters = false,
        shadersApply = false,
        // Shield Android 11 bypasses the GPU effect sink; its controls would do nothing there.
        media3ScalerApplies = processing.gpuEffectsSupported && processing.sdrEffectsAllowed,
        media3SdrAllowed = processing.gpuEffectsSupported && processing.sdrEffectsAllowed,
        scale = processing.scaleRelation,
    ).sparsam(LocalPerformanceProfile.current.gateExpensiveVideoVisuals, media3 = true)
    fun change(next: com.ambient.tv.data.local.Media3ImageOptions) {
        processing.updateOptions(next.withProcessingFromChoices())
        if (processing.saveDefaults) preferences.media3ImageOptions = processing.options
    }
    // Same place and choices as MPV's colour cast correction; runs in the SDR effect chain.
    if (section == "output" && visibility.picture) {
        ImageChoice(R.string.image_color_matrix, options.colorMatrix, listOf(
            "auto" to stringResource(R.string.player_off),
            "601_to_709" to stringResource(R.string.image_color_matrix_601_to_709),
            "709_to_601" to stringResource(R.string.image_color_matrix_709_to_601),
        ), about = stringResource(R.string.about_image_color_matrix)) { change(options.copy(colorMatrix = it)) }
    }
    if (section == "filters") {
        val blocked = media3FiltersUnavailableReason(processing.gpuEffectsSupported, processing.sdrEffectsAllowed,
            LocalPerformanceProfile.current.gateExpensiveVideoVisuals)
        if (blocked != null) {
            ImageStatus(com.ambient.tv.ui.common.StatusTone.WARNING, when (blocked) {
                Media3FiltersUnavailableReason.DEVICE -> stringResource(R.string.image_media3_device_bypass)
                Media3FiltersUnavailableReason.PERFORMANCE -> stringResource(R.string.image_filters_sparsam_hint)
                Media3FiltersUnavailableReason.SOURCE -> media3SourceRestrictionText(processing.sourceRestriction)
            })
            return
        }
        Media3FilterRows(options, fsrSharpens = processing.integratedSharpening != null,
            integratedSharpening = processing.integratedSharpening,
            deband = visibility.deband, sharpen = visibility.shaders,
            superResolutionVisible = media3SuperResRowVisible(options, visibility.upscaler),
            change = ::change)
        Media3ImageProcessingFeedback(processing)
        return
    }
    if (!visibility.media3Processing && !visibility.upscaler && !visibility.downscaler && !visibility.picture) return
    if (section == "scaling" && (visibility.media3Processing || visibility.upscaler || visibility.downscaler)) {
        // Same order as MPV: upscaler, downscaler, anti-ringing, sigmoid.
        Media3ScalingRows(options, visibility, ::change)
        if (!visibility.upscaler && !visibility.downscaler) {
            upscalerNotNeededHint(processing.scaleRelation)?.let { ImageStatus(com.ambient.tv.ui.common.StatusTone.INFO, stringResource(it)) }
        }
        Media3ImageProcessingFeedback(processing)
    }
    if (section == "color" && visibility.picture) {
        ImageLevel(R.string.image_brightness, options.brightness) { change(options.copy(brightness = it)) }
        ImageLevel(R.string.image_contrast, options.contrast) { change(options.copy(contrast = it)) }
        ImageLevel(R.string.image_saturation, options.saturation) { change(options.copy(saturation = it)) }
        if (visibility.pictureGamma) ImageLevel(R.string.image_gamma, options.gamma) { change(options.copy(gamma = it)) }
        Media3ImageProcessingFeedback(processing)
    }
}

/** Only actual Media3 shader capabilities are selectable; controls cannot be silently ignored. */
@Composable
private fun Media3ScalingRows(
    o: com.ambient.tv.data.local.Media3ImageOptions,
    visibility: PlayerPanelVideoVisibility,
    change: (com.ambient.tv.data.local.Media3ImageOptions) -> Unit,
) {
    if (visibility.upscaler) {
        GroupedImageChoice(R.string.player_upscaler, o.scaler, about = stringResource(R.string.about_player_upscaler), sections = listOf(
            PlayerDropUpSection(stringResource(R.string.image_scaler_builtin), media3BuiltinScalerChoices()),
            PlayerDropUpSection(stringResource(R.string.image_scaler_shader), media3ShaderScalerChoices()),
        )) { change(o.copy(scaler = it)) }
    }
    if (visibility.downscaler) {
        ImageChoice(R.string.image_downscaler, o.downscaler,
            com.ambient.tv.data.local.VideoImageCatalog.media3Downscalers.toList(), about = stringResource(R.string.about_image_downscaler)) {
            change(o.copy(downscaler = it))
        }
    }
    if (media3AntiRingRowVisible(o, visibility.upscaler, visibility.downscaler)) {
        ImageLevelSlider(R.string.image_antiring, o.antiring, range = 0..100,
            step = 1, valueLabel = "${o.antiring} %", about = stringResource(R.string.about_image_antiring)) { change(o.copy(antiring = it)) }
    }
    if (media3SigmoidRowVisible(o, visibility.upscaler)) {
        ImageChoice(R.string.image_sigmoid, if (o.sigmoid) "on" else "off", imageOnOff(), about = stringResource(R.string.about_image_sigmoid)) {
            change(o.copy(sigmoid = it == "on"))
        }
    }
}

@Composable
private fun PanelDeinterlaceRows(
    backend: String,
    mode: String,
    filter: String,
    failed: Boolean,
    onMode: (String) -> Unit,
    onFilter: (String) -> Unit,
) {
    val options = listOf(
        "off" to stringResource(R.string.player_off),
        "auto" to stringResource(R.string.tvh_deinterlace_auto),
        "on" to stringResource(R.string.player_on),
    )
    PlayerDropUpSelector(
        label = stringResource(R.string.tvh_deinterlace_state),
        value = options.firstOrNull { it.first == mode }?.second ?: mode,
        options = options,
        selectedKey = mode,
        onSelected = onMode, modifier = androidx.compose.ui.Modifier.describesSetting(stringResource(R.string.about_tvh_deinterlace_state)))
    if (mode != "off") DeinterlaceMethodChoice(backend = backend, key = filter, onSelected = onFilter, showHints = false)
    if (failed) ImageStatus(com.ambient.tv.ui.common.StatusTone.ERROR, stringResource(R.string.deint_failure))
}

/**
 * Resolution and refresh already live in settings as the preferred display mode.
 * The panel writes that same preference. There is no second mode switcher.
 */
@Composable
private fun PlayerDisplayModeGroup() {
    PlayerDisplayModeRows()
}

@Composable
private fun PlayerDisplayModeRows() {
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val playbackKey = LocalPlaybackMetadata.current?.route
    val modes = rememberAvailableDisplayModes(context)
    if (modes.size <= 1) return
    PlaybackScopeHint(stringResource(R.string.settings_playback_scope_defaults))
    val preferences = remember(context) { videoImagePreferences(context) }
    var selected by remember { mutableStateOf(preferences.preferredDisplayModeKey) }
    val options = listOf(
        AppPreferences.DISPLAY_MODE_AUTO_CONTENT to stringResource(R.string.settings_display_mode_auto_content),
        AppPreferences.DISPLAY_MODE_AUTO_DISPLAY to stringResource(R.string.settings_display_mode_auto_display),
        "system" to stringResource(R.string.settings_display_mode_system),
    ) +
        modes.map { it.key to it.label }
    PlayerDropUpSelector(
        label = stringResource(R.string.settings_display_mode_title),
        value = options.firstOrNull { it.first == selected }?.second ?: selected,
        options = options,
        selectedKey = selected,
        onSelected = { key ->
            if (key == selected) return@PlayerDropUpSelector
            selected = key
            preferences.preferredDisplayModeKey = key
            val automatic = key == AppPreferences.DISPLAY_MODE_AUTO_CONTENT || key == AppPreferences.DISPLAY_MODE_AUTO_DISPLAY
            if (automatic && preferences.displayRefreshAdjustmentKey == AppPreferences.DISPLAY_REFRESH_OFF) {
                preferences.displayRefreshAdjustmentKey = AppPreferences.DISPLAY_REFRESH_START_STOP
            }
            // System restores the desktop mode immediately. A fixed resolution is applied by the
            // playback hook, which still matches double rate and 3:2 pulldown at that size.
            if (key == "system") DisplayRefreshRateMatcher.restoreMode(activity, null)
            PlaybackDisplayModeRevision.bump(
                sessionFixedKey = key.takeUnless { automatic },
                playbackKey = playbackKey ?: "panel",
            )
        }, modifier = androidx.compose.ui.Modifier.describesSetting(stringResource(R.string.about_settings_display_mode_title)))
    if (selected == AppPreferences.DISPLAY_MODE_AUTO_CONTENT || selected == AppPreferences.DISPLAY_MODE_AUTO_DISPLAY) {
        ImageHint(stringResource(R.string.settings_display_mode_auto_hint))
    }
    if (displaySwitchPauseVisible(modes.size, preferences.displayRefreshAdjustmentKey, selected)) {
        var pauseMs by remember { mutableStateOf(preferences.displaySwitchPauseMs) }
        // Applies to the next mode request; the running title keeps its current output.
        DisplaySwitchPauseSlider(valueMs = pauseMs, onValueChange = { pauseMs = it; preferences.displaySwitchPauseMs = it })
    }
}

@Composable
private fun GroupedImageChoice(
    label: Int,
    key: String,
    sections: List<PlayerDropUpSection>,
    /** What the setting does, for the description field (TV panels). */
    about: String? = null,
    changed: (String) -> Unit,
) {
    val choices = sections.flatMap { it.options }
    GroupedPlayerDropUpSelector(
        label = stringResource(label),
        value = choices.firstOrNull { it.first == key }?.second ?: key,
        sections = sections,
        selectedKey = key,
        modifier = androidx.compose.ui.Modifier.describesSetting(about),
        onSelected = changed,
    )
}

@Composable
private fun imageStrengths() = listOf(
    "off" to stringResource(R.string.player_off),
    "light" to stringResource(R.string.image_light),
    "medium" to stringResource(R.string.image_medium),
    "strong" to stringResource(R.string.image_strong),
)

/** Why the upscaler row is absent on a GPU VO: the fitted output needs no enlargement. */
internal fun upscalerNotNeededHint(scale: VideoScaleRelation): Int? = when (scale) {
    VideoScaleRelation.NATIVE -> R.string.image_upscaler_not_needed_native
    VideoScaleRelation.DOWNSCALE -> R.string.image_upscaler_not_needed_downscale
    else -> null
}

internal fun mpvSuperResRowVisible(scaler: String, scale: VideoScaleRelation): Boolean =
    scaler !in setOf("fsr", "nis") && scale in setOf(VideoScaleRelation.UNKNOWN, VideoScaleRelation.UPSCALE)

/** Title of a video panel area, for its own level. */
internal fun videoSectionTitle(key: String): Int = when (key) {
    "renderer" -> R.string.player_renderer
    "scaling" -> R.string.image_scaling
    "filters" -> R.string.image_filters
    "motion" -> R.string.image_motion
    "color" -> R.string.image_color
    else -> R.string.image_output
}

private fun videoSectionIcon(key: String): androidx.compose.ui.graphics.vector.ImageVector = when (key) {
    "renderer" -> androidx.compose.material.icons.Icons.Filled.Memory
    "scaling" -> androidx.compose.material.icons.Icons.Filled.AspectRatio
    "filters" -> androidx.compose.material.icons.Icons.Filled.Tune
    "motion" -> androidx.compose.material.icons.Icons.Filled.Animation
    "color" -> androidx.compose.material.icons.Icons.Filled.Palette
    else -> androidx.compose.material.icons.Icons.Filled.Tv
}

/**
 * Settings of one area that differ from the defaults (0 = all default). Scaling is shown by its
 * upscaler instead; Player and Output have no single default.
 */
internal fun videoSectionChanges(key: String, mpv: MpvImageOptions?, vlc: VlcImageOptions?, media3: com.ambient.tv.data.local.Media3ImageOptions?): Int {
    val m = MpvImageOptions(); val v = VlcImageOptions(); val d = com.ambient.tv.data.local.Media3ImageOptions()
    return when (key) {
        "filters" -> mpv?.let { listOf(it.deband != m.deband, it.sharpening != m.sharpening, it.denoise != m.denoise,
            it.deblock != m.deblock, it.filmGrain != m.filmGrain, it.superResolution != m.superResolution).count { c -> c } }
            ?: vlc?.let { listOf(it.softwareProcessing != v.softwareProcessing, it.deband != v.deband, it.denoise != v.denoise).count { c -> c } }
            ?: media3?.let { listOf(it.deband != d.deband, it.sharpening != d.sharpening,
                it.filmGrain != d.filmGrain, it.denoise != d.denoise,
                it.deblock != d.deblock, it.superResolution != d.superResolution).count { c -> c } } ?: 0
        "motion" -> if ((mpv?.svpMode ?: vlc?.svpMode ?: "off") != "off") 1 else 0
        "color" -> mpv?.let { listOf(it.brightness, it.contrast, it.saturation, it.gamma).count { x -> x != 0 } }
            ?: vlc?.let { listOf(it.brightness, it.contrast, it.saturation, it.gamma).count { x -> x != 0 } }
            ?: media3?.let { listOf(it.brightness - d.brightness, it.contrast - d.contrast, it.saturation - d.saturation, it.gamma - d.gamma).count { x -> x != 0 } } ?: 0
        else -> 0
    }
}

@androidx.compose.runtime.Composable
private fun videoSectionSummary(
    key: String, handle: Any?, rendererKey: String?, media3: com.ambient.tv.data.local.Media3ImageOptions?,
    upscalerApplies: Boolean, downscalerApplies: Boolean,
    motionSummary: String?, media3FiltersUnavailable: Boolean,
): String {
    val mpv = (handle as? MpvPlaybackController)?.imageOptions
    val vlc = (handle as? VlcPlaybackController)?.imageOptions
    return when (key) {
        "renderer" -> rendererKey?.let { rendererLabel(it) }.orEmpty()
        // Without a scaler that applies, the area only holds fit/zoom: no misleading scaler name.
        "scaling" -> when {
            media3 != null && downscalerApplies && !upscalerApplies ->
                if (media3.enabled && media3.downscaler != "display")
                    VideoImageCatalog.media3Downscalers[media3.downscaler] ?: media3.downscaler
                else stringResource(R.string.video_section_default)
            !upscalerApplies -> ""
            mpv != null -> VideoImageCatalog.mpvScalers[mpv.scaler] ?: mpv.scaler
            vlc != null -> VideoImageCatalog.vlcScalers[vlc.scaler] ?: vlc.scaler
            media3 != null -> if (media3.enabled) media3ScalerLabel(media3.scaler) else stringResource(R.string.player_off)
            else -> ""
        }
        "output" -> stringResource(R.string.video_section_output_summary)
        "motion" -> listOfNotNull(motionSummary,
            stringResource(R.string.image_motion_svp_on).takeIf { videoSectionChanges(key, mpv, vlc, media3) > 0 })
            .joinToString(" · ").ifEmpty { stringResource(R.string.video_section_default) }
        else -> when {
            key == "filters" && media3 != null && media3FiltersUnavailable -> stringResource(R.string.image_media3_filters_unavailable)
            key == "filters" && media3?.enabled == false -> stringResource(R.string.player_off)
            else -> videoSectionChanges(key, mpv, vlc, media3).let { changed ->
                if (changed == 0) stringResource(R.string.video_section_default)
                else androidx.compose.ui.res.pluralStringResource(R.plurals.video_section_changed, changed, changed)
            }
        }
    }
}

/**
 * Where the values of a group are stored. The player panel says it once per group; a settings
 * page always edits the defaults, so the line would only repeat the page it stands on.
 */
@Composable
private fun PlaybackScopeHint(text: String) {
    if (com.ambient.tv.ui.common.LocalSettingsPresentation.current != com.ambient.tv.ui.common.SettingsPresentation.Page) {
        SettingsHint(text)
    }
}

