package com.ambient.tv.ui.player

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.ambient.tv.R
import com.ambient.tv.data.local.*
import com.ambient.tv.ui.common.GroupedPlayerDropUpSelector
import com.ambient.tv.ui.common.PlayerDropUpSection
import com.ambient.tv.ui.common.PlayerValueSlider
import com.ambient.tv.ui.common.PlayerDropUpSelector
import com.ambient.tv.ui.common.describesSetting
import com.ambient.tv.ui.common.formatSignedIntLabel
import com.ambient.tv.ui.player.backend.MpvPlaybackController
import com.ambient.tv.ui.player.backend.VlcPlaybackController

@Composable
internal fun ImageChoice(label: Int, key: String, choices: List<Pair<String, String>>, description: String? = null,
    value: String? = null, about: String? = null, changed: (String) -> Unit) {
    ImageChoice(label, key, choices, enabled = true, description = description, value = value, about = about, changed = changed)
}

@Composable
internal fun ImageChoice(
    label: Int,
    key: String,
    choices: List<Pair<String, String>>,
    enabled: Boolean,
    description: String? = null,
    /** Shown instead of the selected choice's label, e.g. with a state ("Ausgewogen (inaktiv)"). */
    value: String? = null,
    /**
     * What the setting does, for the description field only (TV panels): no extra line under
     * the row elsewhere. [description] wins where both are given.
     */
    about: String? = null,
    changed: (String) -> Unit,
) {
    PlayerDropUpSelector(
        stringResource(label),
        value ?: choices.firstOrNull { it.first == key }?.second ?: key,
        choices,
        key,
        disabledKeys = if (enabled) emptySet() else choices.map { it.first }.toSet(),
        modifier = androidx.compose.ui.Modifier.describesSetting(description ?: about),
        onSelected = changed,
    )
    // With a description field (TV) the explanation shows while this row is focused.
    if (description != null && !com.ambient.tv.ui.common.settingDescriptionHosted()) ImageHint(description)
}

/**
 * A choice with its explanation. On a surface with a description field (TV panels and settings
 * pages) the text appears there while the row is focused; elsewhere it stays under the row.
 */
@Composable
internal fun DescribedImageChoice(
    label: Int,
    key: String,
    choices: List<Pair<String, String>>,
    description: String,
    changed: (String) -> Unit,
) {
    PlayerDropUpSelector(
        stringResource(label),
        choices.firstOrNull { it.first == key }?.second ?: key,
        choices,
        key,
        modifier = androidx.compose.ui.Modifier.describesSetting(description),
        onSelected = changed,
    )
    if (!com.ambient.tv.ui.common.settingDescriptionHosted()) ImageHint(description)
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
internal fun ImageHint(text: String) = com.ambient.tv.ui.common.SettingsHint(text)

/** A state of the picture or sound path (not an explanation): a status line with symbol and tone. */
@Composable
internal fun ImageStatus(tone: com.ambient.tv.ui.common.StatusTone, text: String) =
    com.ambient.tv.ui.common.StatusLine(text, tone)

@Composable
internal fun HdrMedia3Hint() = ImageHint(stringResource(R.string.hdr_plays_through_media3))

@Composable
internal fun imageOnOff() = listOf("off" to stringResource(R.string.player_off), "on" to stringResource(R.string.player_on))

@Composable
private fun imageStrengths() = listOf(
    "off" to stringResource(R.string.player_off), "light" to stringResource(R.string.image_light), "medium" to stringResource(R.string.image_medium),
    "strong" to stringResource(R.string.image_strong),
)


@Composable
internal fun ImageLevel(label: Int, value: Int, changed: (Int) -> Unit) {
    val about = when (label) {
        R.string.image_brightness -> R.string.about_image_brightness
        R.string.image_contrast -> R.string.about_image_contrast
        R.string.image_saturation -> R.string.about_image_saturation
        R.string.image_gamma -> R.string.about_image_gamma
        else -> null
    }
    ImageLevelSlider(label, value, about = about?.let { stringResource(it) }, changed = changed)
}

@Composable
internal fun ImageLevelSlider(
    label: Int,
    value: Int,
    range: IntRange = -20..20,
    step: Int = 1,
    valueLabel: String = formatSignedIntLabel(value),
    /** What the setting does, for the description field (TV panels). */
    about: String? = null,
    changed: (Int) -> Unit,
) {
    PlayerValueSlider(
        modifier = androidx.compose.ui.Modifier.describesSetting(about),
        label = stringResource(label),
        value = value,
        valueRange = range,
        step = step,
        valueLabel = valueLabel,
        onValueChange = changed,
    )
}


/** Chroma choices for the MPV editor; an HDR source drops the chroma shaders (SDR-only). */
internal fun mpvEditorChromaScalers(hdr: Boolean): List<Pair<String, String>> =
    VideoImageCatalog.chromaScalers.filterKeys { !hdr || it !in VideoImageCatalog.chromaShaders }.toList()

/** Downscaler choices for the MPV editor; an HDR source drops SSimDownscaler (SDR-only). */
internal fun mpvEditorDownscalers(hdr: Boolean): List<Pair<String, String>> =
    VideoImageCatalog.downscalers.filterKeys { !hdr || it != "ssim_down" }.toList()

/**
 * Media3 deband and sharpening, with MPV's labels. FSR brings RCAS, so its sharpening row is
 * replaced by the same hint MPV shows instead of stacking a second sharpening pass.
 */
@Composable
internal fun Media3FilterRows(
    o: Media3ImageOptions,
    fsrSharpens: Boolean,
    deband: Boolean = true,
    sharpen: Boolean = true,
    superResolutionVisible: Boolean = false,
    integratedSharpening: String? = o.scaler.takeIf { fsrSharpens },
    change: (Media3ImageOptions) -> Unit,
) {
    // Match MPV filter order: deband → sharpening → denoise/deblock → film grain.
    // Deblock and denoise share the source-pixel budget, sharpening/grain the output budget.
    if (deband) {
        ImageChoice(R.string.player_deband, o.deband, imageStrengths(), about = stringResource(R.string.about_player_deband)) { change(o.copy(deband = it)) }
    }
    if (sharpen) {
        if (integratedSharpening == "fsr" || integratedSharpening == "nis") ImageStatus(com.ambient.tv.ui.common.StatusTone.INFO, stringResource(
            if (integratedSharpening == "nis") R.string.image_nis_integrated_sharpen else R.string.image_fsr_integrated_sharpen))
        else GroupedImageChoice(R.string.image_sharpen, o.sharpening, about = stringResource(R.string.about_image_sharpen), sections = listOf(
            PlayerDropUpSection(stringResource(R.string.image_sharpen_builtin), imageStrengths()),
            PlayerDropUpSection(stringResource(R.string.image_sharpen_shader), listOf("cas" to "AMD CAS", "adaptive" to "Adaptive Sharpen")),
        )) { change(o.copy(sharpening = it)) }
    }
    if (deband) {
        ImageChoice(R.string.image_media3_denoise, o.denoise, imageStrengths(), about = stringResource(R.string.about_image_denoise)) { change(o.copy(denoise = it)) }
        ImageChoice(R.string.image_deblock, o.deblock, imageStrengths(), about = stringResource(R.string.about_image_deblock)) { change(o.copy(deblock = it)) }
    }
    if (sharpen) {
        ImageChoice(R.string.image_film_grain, o.filmGrain, imageStrengths(), about = stringResource(R.string.about_image_film_grain)) { change(o.copy(filmGrain = it)) }
        if (superResolutionVisible) {
            ImageChoice(R.string.image_superres, if (o.superResolution) "on" else "off", imageOnOff(), about = stringResource(R.string.about_image_superres)) {
                change(o.copy(superResolution = it == "on"))
            }
        }
    }
    ImageHint(stringResource(R.string.image_media3_filter_hint))
}

/** Shown after the controller paused playback because loaded shaders/filters drop frames. */
@Composable
internal fun MpvRenderOverloadDialog(
    controller: MpvPlaybackController,
    panelNavigation: com.ambient.tv.ui.common.PlayerPanelNavigation? = null,
    onAdjust: (() -> Unit)? = null,
) {
    var dismissedStall by remember(controller) { mutableStateOf(false) }
    LaunchedEffect(controller.backendUnresponsive) {
        if (!controller.backendUnresponsive) dismissedStall = false
    }
    PreviousPlayerClosingHint(controller.waitingForPreviousPlayer)
    val stallShown = controller.backendUnresponsive && !dismissedStall
    // "Warten", Back or the end of the stall puts focus back on the panel row used before.
    val focusReturn = com.ambient.tv.ui.common.rememberDialogFocusReturn(
        panelNavigation ?: com.ambient.tv.ui.common.LocalPlayerPanelNavigation.current,
        stallShown || controller.renderOverloaded)
    if (stallShown) {
        com.ambient.tv.ui.common.AppDialog(
            onDismiss = { dismissedStall = true },
            title = stringResource(R.string.mpv_unresponsive_title),
            hint = stringResource(R.string.mpv_unresponsive_body),
            footer = {
                com.ambient.tv.ui.common.TvActionButton(stringResource(R.string.mpv_unresponsive_wait), {
                    dismissedStall = true
                })
                com.ambient.tv.ui.common.TvActionButton(stringResource(R.string.player_stop), {
                    focusReturn.forget()
                    dismissedStall = true
                    if (BackgroundPlaybackSession.owns(controller)) BackgroundPlaybackSession.stop()
                    else controller.release()
                })
            },
        )
        return
    }
    if (!controller.renderOverloaded) return
    val context = LocalContext.current
    val metadata = LocalPlaybackMetadata.current
    // Back/outside keeps the current settings, like "keep watching anyway".
    fun resume() {
        controller.continueDespiteOverload()
        TitleVideoSettingsStore.rememberOverloadContinue(
            context, metadata, "mpv", controller.overloadContinueSignature,
        )
    }
    com.ambient.tv.ui.common.AppDialog(
        onDismiss = ::resume,
        title = stringResource(R.string.player_render_overload_title),
        hint = stringResource(R.string.player_render_overload_body) + "\n\n" +
            stringResource(R.string.player_frame_drop_sample_percent, formatFramePercent(controller.overloadDropPercent)),
        footer = {
            onAdjust?.let { adjust ->
                com.ambient.tv.ui.common.TvActionButton(stringResource(R.string.player_render_overload_adjust), {
                    controller.dismissRenderOverload(); adjust()
                })
            }
            if (controller.canReduceAfterOverload) {
                com.ambient.tv.ui.common.TvActionButton(stringResource(R.string.player_render_overload_reduce), controller::reduceAfterOverload)
            }
            com.ambient.tv.ui.common.TvActionButton(stringResource(R.string.player_render_overload_continue), ::resume, prominent = true)
        },
    )
}

/** VLC's equivalent guard uses LibVLC's lost-picture counter after a media reopen. */
@Composable
internal fun VlcRenderOverloadDialog(
    controller: VlcPlaybackController,
    panelNavigation: com.ambient.tv.ui.common.PlayerPanelNavigation? = null,
    onAdjust: (() -> Unit)? = null,
) {
    PreviousPlayerClosingHint(controller.waitingForPreviousPlayer)
    com.ambient.tv.ui.common.rememberDialogFocusReturn(
        panelNavigation ?: com.ambient.tv.ui.common.LocalPlayerPanelNavigation.current, controller.renderOverloaded)
    if (!controller.renderOverloaded) return
    val context = LocalContext.current
    val metadata = LocalPlaybackMetadata.current
    fun resume() {
        controller.continueDespiteOverload()
        TitleVideoSettingsStore.rememberOverloadContinue(
            context, metadata, "vlc", controller.overloadContinueSignature,
        )
    }
    com.ambient.tv.ui.common.AppDialog(
        onDismiss = ::resume,
        title = stringResource(R.string.player_render_overload_title),
        hint = stringResource(R.string.player_render_overload_body) + "\n\n" +
            stringResource(R.string.player_frame_drop_sample_percent, formatFramePercent(controller.overloadDropPercent)),
        footer = {
            onAdjust?.let { adjust ->
                com.ambient.tv.ui.common.TvActionButton(stringResource(R.string.player_render_overload_adjust), {
                    controller.dismissRenderOverload(); adjust()
                })
            }
            if (controller.canReduceAfterOverload) {
                com.ambient.tv.ui.common.TvActionButton(stringResource(R.string.player_render_overload_reduce), controller::reduceAfterOverload)
            }
            com.ambient.tv.ui.common.TvActionButton(stringResource(R.string.player_render_overload_continue), ::resume, prominent = true)
        },
    )
}

/** Media3's guard counts dropped output buffers while the GPU effect chain runs. */
@Composable
internal fun Media3RenderOverloadDialog(
    player: androidx.media3.exoplayer.ExoPlayer,
    panelNavigation: com.ambient.tv.ui.common.PlayerPanelNavigation? = null,
    onAdjust: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val processing = remember(player) { Media3ImageProcessing.get(context, player) }
    com.ambient.tv.ui.common.rememberDialogFocusReturn(
        panelNavigation ?: com.ambient.tv.ui.common.LocalPlayerPanelNavigation.current, processing.renderOverloaded)
    if (!processing.renderOverloaded) return
    val metadata = LocalPlaybackMetadata.current
    fun resume() {
        processing.continueDespiteOverload()
        TitleVideoSettingsStore.rememberOverloadContinue(context, metadata, "media3", processing.overloadContinueSignature)
    }
    com.ambient.tv.ui.common.AppDialog(
        onDismiss = ::resume,
        title = stringResource(R.string.player_render_overload_title),
        hint = stringResource(R.string.player_render_overload_body) + "\n\n" +
            stringResource(R.string.player_frame_drop_sample_percent, formatFramePercent(processing.overloadDropPercent)),
        footer = {
            onAdjust?.let { adjust ->
                com.ambient.tv.ui.common.TvActionButton(stringResource(R.string.player_render_overload_adjust), {
                    processing.dismissRenderOverload(); adjust()
                })
            }
            if (processing.canReduceAfterOverload) {
                com.ambient.tv.ui.common.TvActionButton(stringResource(R.string.player_render_overload_reduce), processing::reduceAfterOverload)
            }
            com.ambient.tv.ui.common.TvActionButton(stringResource(R.string.player_render_overload_continue), ::resume, prominent = true)
        },
    )
}

/** Readable names for mpv's tone-mapping curves instead of the raw option keys. */
@Composable
internal fun MpvFrameTransportChoice(value: String, vlc: Boolean = false, changed: (String) -> Unit) {
    // Frame handoff is fine tuning: Expert only; the stored value keeps applying.
    com.ambient.tv.ui.common.SettingLevelGate(com.ambient.tv.ui.common.settingRowLevel("video:frame-handoff")) {
        DescribedImageChoice(R.string.svp_transport, value, listOf(
            "auto" to stringResource(R.string.player_automatic),
            "resident" to stringResource(R.string.frame_transport_prefer_resident),
            "copy" to stringResource(R.string.svp_transport_standard),
        ), stringResource(if (vlc) R.string.frame_transport_vlc_hint else R.string.frame_transport_hint), changed)
    }
}

@Composable
internal fun toneMappingChoices(): List<Pair<String, String>> = VideoImageCatalog.toneMapping.map { key ->
    key to when (key) {
        "auto" -> stringResource(R.string.image_tonemap_auto)
        "bt.2390" -> stringResource(R.string.image_tonemap_bt_2390)
        "reinhard" -> stringResource(R.string.image_tonemap_reinhard)
        "hable" -> stringResource(R.string.image_tonemap_hable)
        "mobius" -> stringResource(R.string.image_tonemap_mobius)
        "clip" -> stringResource(R.string.image_tonemap_clip)
        else -> key
    }
}

/** Protection feedback is tied to the running engine, not a stored profile. */
@Composable
internal fun ProcessingGuardControls(guard: PlaybackProcessingGuard.Session, onRetry: () -> Unit) {
    val status by guard.status.collectAsState()
    status?.let { record ->
        ImageStatus(com.ambient.tv.ui.common.StatusTone.WARNING,
            stringResource(R.string.notice_processing_bypassed, record.names))
        com.ambient.tv.ui.common.TvActionButton(stringResource(R.string.processing_retry), onRetry)
    }
}
