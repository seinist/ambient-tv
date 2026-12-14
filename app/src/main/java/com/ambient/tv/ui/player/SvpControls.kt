package com.ambient.tv.ui.player

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Animation
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.Tune
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.ambient.tv.R
import com.ambient.tv.data.local.SvpOptions
import com.ambient.tv.data.local.SvpProfile
import com.ambient.tv.data.local.applied
import com.ambient.tv.data.local.svpProfileMatches
import com.ambient.tv.data.local.uniqueSvpProfileName
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Save
import com.ambient.tv.data.local.withFrameTransport
import com.ambient.tv.ui.common.PlayerPanelAction
import com.ambient.tv.ui.common.PlayerPanelEntry
import com.ambient.tv.ui.player.backend.SvpInactiveReason
import com.ambient.tv.ui.player.backend.SvpState
import com.ambient.tv.ui.player.backend.svpRates
import com.ambient.tv.ui.player.backend.svpTransportLabel

/** Preset name for notifications and overviews. Stored "auto" was the light preset. */
internal fun svpModeLabelRes(mode: String): Int = when (mode) {
    "auto", "light" -> R.string.svp_mode_light
    "balanced" -> R.string.svp_mode_balanced
    "quality" -> R.string.svp_mode_smooth
    "adaptive" -> R.string.svp_mode_adaptive
    else -> R.string.player_off
}

/** Key shown by the preset selector: "custom" once analysis values deviate from the preset. */
internal fun svpPresetKey(mode: String, options: SvpOptions, profiles: List<SvpProfile> = emptyList()): String =
    if (mode == "off") "off"
    else options.profileId?.takeIf { id -> profiles.any { it.id == id } }?.let { SVP_PROFILE_CHOICE + it }
        ?: if (options.isCustom) "custom" else mode

/** Choice key prefix of an own profile in the mode selector. */
internal const val SVP_PROFILE_CHOICE = "profile:"

/**
 * Applies a preset choice. A preset clears analysis overrides; "custom" keeps them (and
 * turns SVP on with the lightest base when it was off). Returns the new mode and options.
 */
internal fun svpApplyPresetChoice(
    choice: String, mode: String, options: SvpOptions, profiles: List<SvpProfile> = emptyList(),
): Pair<String, SvpOptions> = when {
    choice.startsWith(SVP_PROFILE_CHOICE) ->
        profiles.firstOrNull { it.id == choice.removePrefix(SVP_PROFILE_CHOICE) }?.applied() ?: (mode to options)
    // A fixed preset (or off / custom) ends the link to an own profile.
    choice == "off" -> "off" to options.copy(profileId = null)
    choice == "custom" -> (if (mode == "off") com.ambient.tv.data.local.VideoImageCatalog.svpDefaultMode else mode) to options.copy(profileId = null)
    else -> choice to options.withoutAnalysisOverrides().copy(profileId = null)
}

/**
 * Availability known from the UI alone: the engine/output and the performance mode.
 * Everything that depends on the playing source comes from the engine's [SvpState].
 */
internal fun svpUiUnavailable(engineSupportsSvp: Boolean, maximumPerformance: Boolean): SvpInactiveReason? = when {
    !engineSupportsSvp -> SvpInactiveReason.ENGINE
    !maximumPerformance -> SvpInactiveReason.PERFORMANCE_MODE
    else -> null
}

@Composable
internal fun svpModeLabel(mode: String, custom: Boolean): String {
    val base = stringResource(svpModeLabelRes(mode))
    return if (mode != "off" && custom) stringResource(R.string.svp_mode_custom_of, base) else base
}

private fun resolutionLabel(maxHeight: Int) = when (maxHeight) { 720 -> "720p"; 2160 -> "4K"; else -> "1080p" }

@Composable
internal fun svpReasonText(reason: SvpInactiveReason, options: SvpOptions): String {
    val detail = when (reason) {
        SvpInactiveReason.ENGINE -> stringResource(R.string.svp_reason_engine)
        SvpInactiveReason.PERFORMANCE_MODE -> stringResource(R.string.svp_reason_performance)
        SvpInactiveReason.LIBRARY -> stringResource(R.string.svp_reason_library)
        SvpInactiveReason.HDR -> stringResource(R.string.svp_reason_hdr)
        SvpInactiveReason.RESOLUTION -> stringResource(R.string.svp_reason_resolution, resolutionLabel(options.normalized().maxHeight))
        SvpInactiveReason.SOURCE_RATE_LIMIT -> stringResource(R.string.svp_reason_source_limit)
        SvpInactiveReason.SOURCE_RATE_UNKNOWN -> stringResource(R.string.svp_reason_source_unknown)
        SvpInactiveReason.DISPLAY_RATE_UNKNOWN -> stringResource(R.string.svp_reason_display_unknown)
        SvpInactiveReason.NOT_NEEDED -> stringResource(R.string.svp_reason_not_needed)
        SvpInactiveReason.FORMAT -> stringResource(R.string.svp_reason_format)
        SvpInactiveReason.TIMING -> stringResource(R.string.svp_reason_timing)
        SvpInactiveReason.PASSTHROUGH -> stringResource(R.string.svp_reason_passthrough)
        SvpInactiveReason.STARTING -> stringResource(R.string.svp_reason_starting)
        SvpInactiveReason.OVERLOAD -> stringResource(R.string.svp_reason_overload)
    }
    return stringResource(if (reason.unavailable) R.string.svp_unavailable else R.string.svp_inactive, detail)
}

/**
 * One line for the entry row and the status: "Ausgewogen · 23.976 → 60 fps",
 * "Nicht verfügbar: HDR", "Inaktiv: Quelle über 30 fps" or "Aus".
 */
@Composable
internal fun svpSummary(mode: String, options: SvpOptions, state: SvpState?, unavailable: SvpInactiveReason?): String {
    if (mode == "off") return stringResource(R.string.player_off)
    val reason = unavailable ?: state?.reason
    if (reason != null) return svpReasonText(reason, options)
    val label = svpModeLabel(mode, options.isCustom)
    val backend = when (state?.backend) { 1 -> "CPU"; 2 -> "Vulkan"; else -> null }
    return listOfNotNull(label, svpRates(state?.sourceFps, state?.targetFps), backend, svpTransportLabel(state?.transport)).joinToString(" · ")
}

/**
 * How a mode selector shows SVP that is switched on but not interpolating: the chosen mode with
 * the same state as [svpSummary], e.g. "Ausgewogen (inaktiv)", "Ausgewogen (startet)". Every SVP
 * selector in the panels uses it, so the quick area, the SVP page and the summary rows agree.
 */
internal enum class SvpSelectorMark { NONE, STARTING, INACTIVE, UNAVAILABLE }

internal fun svpSelectorMark(mode: String, state: SvpState?, unavailable: SvpInactiveReason?): SvpSelectorMark {
    if (mode == "off") return SvpSelectorMark.NONE
    val reason = unavailable ?: state?.reason ?: return SvpSelectorMark.NONE
    return when {
        reason.unavailable -> SvpSelectorMark.UNAVAILABLE
        reason == SvpInactiveReason.STARTING -> SvpSelectorMark.STARTING
        else -> SvpSelectorMark.INACTIVE
    }
}

@Composable
internal fun svpSelectorValue(label: String, mode: String, state: SvpState?, unavailable: SvpInactiveReason?): String =
    when (svpSelectorMark(mode, state, unavailable)) {
        SvpSelectorMark.NONE -> label
        SvpSelectorMark.STARTING -> stringResource(R.string.svp_value_starting, label)
        SvpSelectorMark.INACTIVE -> stringResource(R.string.svp_value_inactive, label)
        SvpSelectorMark.UNAVAILABLE -> stringResource(R.string.svp_value_unavailable, label)
    }

/** Status tone: a warning while SVP is switched on but does not interpolate (warming up is not). */
internal fun svpStatusWarning(mode: String, state: SvpState?, unavailable: SvpInactiveReason?): Boolean =
    svpSelectorMark(mode, state, unavailable).let { it == SvpSelectorMark.INACTIVE || it == SvpSelectorMark.UNAVAILABLE }

/** Live state, refreshed once per second while shown. */
@Composable
internal fun rememberSvpState(key: Any?, state: (() -> SvpState?)?): SvpState? {
    var live by remember(key) { mutableStateOf(state?.invoke()) }
    val latest by androidx.compose.runtime.rememberUpdatedState(state)
    LaunchedEffect(key) {
        while (true) { live = latest?.invoke(); kotlinx.coroutines.delay(1_000) }
    }
    return live
}

/** "SVP-Bewegungsglättung" row with its live summary; opens the sub-level. */
@Composable
internal fun SvpEntryRow(summary: String, onOpen: () -> Unit) {
    PlayerPanelEntry(icon = Icons.Filled.Animation, title = stringResource(R.string.svp_title), value = summary, onClick = onOpen)
}

@Composable
private fun SvpChoice(label: Int, value: Int, values: List<Pair<Int, String>>, description: String? = null,
    about: String? = null, set: (Int) -> Unit) {
    ImageChoice(label, value.toString(), values.map { it.first.toString() to it.second }, description, about = about) { set(it.toInt()) }
}

/**
 * The SVP sub-level: preset, output, limits and the most useful quality settings; analysis
 * details live one level deeper ([SvpAdvancedPage]).
 */
/** SVP mode options: presets, "custom" and the saved profiles (SVP page and quick area). */
@Composable
internal fun svpModeChoices(mode: String, o: SvpOptions, profiles: List<SvpProfile>): List<Pair<String, String>> {
    val base = stringResource(svpModeLabelRes(if (mode == "off") com.ambient.tv.data.local.VideoImageCatalog.svpDefaultMode else mode))
    val linked = o.profileId?.let { id -> profiles.firstOrNull { it.id == id } }?.takeIf { mode != "off" }
    val modified = linked != null && !svpProfileMatches(mode, o, linked)
    val modifiedLabel = linked?.let { stringResource(R.string.svp_profile_modified, it.name) }
    return listOf(
        "off" to stringResource(R.string.player_off),
        "light" to stringResource(R.string.svp_mode_light),
        "balanced" to stringResource(R.string.svp_mode_balanced),
        "quality" to stringResource(R.string.svp_mode_smooth),
        "adaptive" to stringResource(R.string.svp_mode_adaptive),
        "custom" to if (o.isCustom) stringResource(R.string.svp_mode_custom_of, base) else stringResource(R.string.svp_mode_custom),
    ) + profiles.sortedBy { it.name.lowercase() }.map { profile ->
        (SVP_PROFILE_CHOICE + profile.id) to if (profile.id == linked?.id && modified) modifiedLabel!! else profile.name
    }
}

/** Applies one pick of [svpModeChoices]; "custom" continues on the advanced SVP page. */
internal fun applySvpModeChoice(
    context: android.content.Context,
    choice: String,
    mode: String,
    o: SvpOptions,
    profiles: List<SvpProfile>,
    change: (String, SvpOptions) -> Unit,
    onOpenAdvanced: () -> Unit,
) {
    val (nextMode, nextOptions) = svpApplyPresetChoice(choice, mode, o, profiles)
    // Under playback mode Auto only this explicit pick lets SVP run ([svpModeAllowsInterpolation]).
    videoImagePreferences(context).svpExplicitChoice = nextMode != "off"
    change(nextMode, nextOptions)
    if (choice == "custom") onOpenAdvanced()
}

@Composable
internal fun SvpMainPage(
    mode: String,
    options: SvpOptions,
    change: (String, SvpOptions) -> Unit,
    unavailable: SvpInactiveReason?,
    state: (() -> SvpState?)? = null,
    frameTransport: String = "auto",
    /** MPV: automatic transport means zero-copy unless "Standard" is picked here. */
    autoResident: Boolean = false,
    /** MPV with a native filter that knows the seamless start ([SvpOptions.seamless]). */
    seamlessAvailable: Boolean = false,
    /** The filter also offers the warm-up behind originals ([SvpOptions.seamless] 3). */
    seamlessWarmAvailable: Boolean = false,
    /** MPV: "SVP priority" skips the picture extras while SVP runs ([SvpOptions.priority]). */
    priorityAvailable: Boolean = false,
    /** MPV with a native filter that knows parallel computing ([SvpOptions.parallel]). */
    parallelAvailable: Boolean = false,
    /** MPV with native libraries that know codec vectors ([SvpOptions.codecVectors]). */
    codecVectorsAvailable: Boolean = false,
    /** A filter that knows the GPU motion search ([SvpOptions.gpuMotion]). */
    gpuMotionAvailable: Boolean = false,
    /** VLC: "SVP priority" concerns its CPU extras, for as long as SVP is switched on. */
    vlcPriority: Boolean = false,
    /** The native filter knows [SvpOptions.frameMode] / [SvpOptions.sceneBlend] on the copying route. */
    frameModeAvailable: Boolean = false,
    /** The player moves the display to the source's cadence for target 5 ("to the source"). */
    sourceTargetAvailable: Boolean = false,
    /** It can also time the GPU-resident route ([SvpOptions.frameModeResident], experimental). */
    frameModeResidentAvailable: Boolean = false,
    onOpenAdvanced: () -> Unit,
    /** Show the experimental level ([SvpExperimentalRows]) instead of the main page. */
    experimentalPage: Boolean = false,
    onOpenExperimental: () -> Unit = {},
) {
    if (unavailable == SvpInactiveReason.ENGINE) {
        ImageStatus(com.ambient.tv.ui.common.StatusTone.WARNING, svpReasonText(unavailable, options))
        return
    }
    val experimental = SvpExperimentalFeatures(
        hdrTwoPass = options.normalized().withFrameTransport(frameTransport, autoResident).hardwareResident,
        seamless = seamlessAvailable, seamlessWarm = seamlessWarmAvailable,
        gpuMotion = gpuMotionAvailable, parallel = parallelAvailable, codecVectors = codecVectorsAvailable,
        frameModeResident = frameModeAvailable && frameModeResidentAvailable,
    )
    if (experimentalPage) {
        val o = options.normalized()
        ImageHint(stringResource(R.string.svp_experimental_hint))
        // Their effect needs a running SVP: with SVP off they wait here unchanged.
        if (mode == "off") ImageStatus(com.ambient.tv.ui.common.StatusTone.INFO, stringResource(R.string.svp_experimental_off))
        else SvpExperimentalRows(mode, o, change, experimental)
        return
    }
    if (unavailable == SvpInactiveReason.PERFORMANCE_MODE) ImageStatus(com.ambient.tv.ui.common.StatusTone.WARNING, stringResource(R.string.image_svp_locked))
    val o = options.normalized()
    val context = androidx.compose.ui.platform.LocalContext.current
    var profileRevision by remember { mutableStateOf(0) }
    val profiles = remember(profileRevision) { videoImagePreferences(context).svpProfiles }
    val base = stringResource(svpModeLabelRes(if (mode == "off") com.ambient.tv.data.local.VideoImageCatalog.svpDefaultMode else mode))
    val linked = o.profileId?.let { id -> profiles.firstOrNull { it.id == id } }?.takeIf { mode != "off" }
    val modified = linked != null && !svpProfileMatches(mode, o, linked)
    // One live sample for the mode row and the status line below: both show the same state.
    val live = if (state != null && mode != "off") rememberSvpState(mode to o, state) else null
    val modeChoices = svpModeChoices(mode, o, profiles)
    val modeKey = svpPresetKey(mode, o, profiles)
    ImageChoice(R.string.svp_mode, modeKey, modeChoices,
        description = if (mode == "adaptive") stringResource(R.string.svp_adaptive_hint) else null,
        value = svpSelectorValue(modeChoices.firstOrNull { it.first == modeKey }?.second ?: modeKey, mode, live, unavailable)) { choice ->
        applySvpModeChoice(context, choice, mode, o, profiles, change, onOpenAdvanced)
    }
    // Transport is configurable before enabling SVP, including in the shared
    // handheld player panel. Selecting it must not implicitly start SVP.
    val resident = o.withFrameTransport(frameTransport, autoResident).hardwareResident
    val transportHint = if (resident) stringResource(R.string.svp_transport_hint) else null
    if (frameTransport == "auto") ImageChoice(R.string.svp_transport,
        if (o.withFrameTransport("auto", autoResident).hardwareResident) "resident" else "standard", listOf(
        "standard" to stringResource(R.string.svp_transport_standard),
        "resident" to stringResource(R.string.svp_transport_resident),
    ), transportHint) { change(mode, o.copy(hardwareResident = it == "resident", copyBackChosen = it == "standard")) }
    else {
        ImageStatus(com.ambient.tv.ui.common.StatusTone.INFO, stringResource(R.string.frame_transport_svp_override))
        transportHint?.let { ImageHint(it) }
    }
    if (mode != "off") {
        if (priorityAvailable) {
            ImageChoice(R.string.svp_priority, if (o.priority) "on" else "off", listOf(
                "off" to stringResource(R.string.player_off),
                "on" to stringResource(R.string.svp_priority_on),
            ), stringResource(when {
                !o.priority -> R.string.svp_priority_off_hint
                vlcPriority -> R.string.svp_priority_on_hint_vlc
                else -> R.string.svp_priority_on_hint
            })) {
                change(mode, o.copy(priority = it == "on"))
            }
        }
        SvpChoice(R.string.svp_target, o.rateDivisor, buildList {
            add(1 to stringResource(R.string.svp_display_rate))
            // Listed while chosen, so a saved value is never shown as something else.
            if (sourceTargetAvailable || o.rateDivisor == 5) add(5 to stringResource(R.string.svp_source_rate))
            add(2 to stringResource(R.string.svp_half_rate))
            add(3 to stringResource(R.string.svp_max_60))
            add(4 to stringResource(R.string.svp_max_30))
        }, when (o.rateDivisor) {
            4 -> stringResource(R.string.svp_max_30_hint)
            5 -> stringResource(if (sourceTargetAvailable) R.string.svp_source_rate_hint else R.string.svp_source_rate_unavailable)
            else -> null
        }) { change(mode, o.copy(rateDivisor = it)) }
        SvpChoice(R.string.svp_max_resolution, o.maxHeight, listOf(720 to "720p", 1080 to "1080p", 2160 to "4K"), about = stringResource(R.string.about_svp_max_resolution)) {
            change(mode, o.copy(maxHeight = it))
        }
        ImageChoice(R.string.svp_sources, if (o.filmOnly) "film" else "all", listOf(
            "film" to stringResource(R.string.svp_sources_film),
            "all" to stringResource(R.string.svp_sources_all),
        ), about = stringResource(R.string.about_svp_sources)) { change(mode, o.copy(filmOnly = it == "film")) }
        SvpChoice(R.string.svp_artifacts, o.artifacts, listOf(
            0 to stringResource(R.string.player_off), 2 to stringResource(R.string.image_medium),
            3 to stringResource(R.string.image_strong),
        ), about = stringResource(R.string.about_svp_artifacts)) { change(mode, o.copy(artifacts = it)) }
        SvpChoice(R.string.svp_scene, o.scene, listOf(
            1 to stringResource(R.string.svp_sensitive), 2 to stringResource(R.string.svp_normal),
            3 to stringResource(R.string.svp_relaxed),
        ), about = stringResource(R.string.about_svp_scene)) { change(mode, o.copy(scene = it)) }
        if (frameModeAvailable) SvpFrameModeRows(mode, o, change, resident,
            residentTiming = frameModeResidentAvailable && o.frameModeResident,
            residentSwitch = frameModeResidentAvailable)
        PlayerPanelEntry(
            icon = Icons.Filled.Tune,
            title = stringResource(R.string.svp_advanced_title),
            value = stringResource(if (o.isCustom) R.string.svp_mode_custom else R.string.svp_preset_value),
            onClick = onOpenAdvanced,
        )
        if (experimental.any) PlayerPanelEntry(
            icon = Icons.Filled.Science,
            title = stringResource(R.string.svp_experimental_title),
            value = svpExperimentalActiveCount(o, experimental).let { count ->
                if (count == 0) stringResource(R.string.player_off) else stringResource(R.string.svp_experimental_active, count)
            },
            onClick = onOpenExperimental,
        )
        // A button, not a selector; it stays in place so TV focus remains on it after resetting.
        PlayerPanelAction(Icons.Filled.RestartAlt, stringResource(R.string.svp_reset), onClick = { change(mode, SvpOptions(profileId = o.profileId)) })
        SvpProfileActions(mode, o, base, profiles, linked, modified, change) { profileRevision++ }
    }
    if (state != null && mode != "off") {
        ImageStatus(if (svpStatusWarning(mode, live, unavailable)) com.ambient.tv.ui.common.StatusTone.WARNING
            else com.ambient.tv.ui.common.StatusTone.INFO, "SVP: " + svpSummary(mode, o, live, unavailable))
    }
}

/**
 * Picture timing ("Zwischenbilder") and scene-cut handling. Only shown where the route that runs
 * applies them: the copying route; the GPU-resident route says why they are missing.
 */
@Composable
private fun SvpFrameModeRows(mode: String, o: SvpOptions, change: (String, SvpOptions) -> Unit, resident: Boolean,
    /** The experimental switch lets the GPU-resident route take the picture timing (not the scene cuts). */
    residentTiming: Boolean = false,
    /** The experimental switch exists for this player: the hint names it. */
    residentSwitch: Boolean = false) {
    if (resident && !residentTiming) {
        ImageHint(stringResource(if (residentSwitch) R.string.svp_frame_mode_resident_switch_off_hint
            else R.string.svp_frame_mode_resident_hint))
        return
    }
    SvpChoice(R.string.svp_frame_mode, o.frameMode, listOf(
        0 to stringResource(R.string.svp_frame_mode_uniform),
        1 to stringResource(R.string.svp_frame_mode_1m),
        2 to stringResource(R.string.svp_frame_mode_2m),
    ), stringResource(if (o.frameMode == 0) R.string.svp_frame_mode_uniform_hint else R.string.svp_frame_mode_fewer_hint)) {
        change(mode, o.copy(frameMode = it))
    }
    if (resident) return
    ImageChoice(R.string.svp_scene_cut, if (o.sceneBlend) "blend" else "repeat", listOf(
        "repeat" to stringResource(R.string.svp_scene_cut_repeat),
        "blend" to stringResource(R.string.svp_scene_cut_blend),
    ), about = stringResource(R.string.about_svp_scene_cut)) { change(mode, o.copy(sceneBlend = it == "blend")) }
}

/** Which experimental SVP engine options the active player offers. */
internal data class SvpExperimentalFeatures(
    /** HDR in two passes: only with hardware-resident frames. */
    val hdrTwoPass: Boolean = false,
    val seamless: Boolean = false,
    val seamlessWarm: Boolean = false,
    val gpuMotion: Boolean = false,
    val parallel: Boolean = false,
    val codecVectors: Boolean = false,
    /** Picture timing ([SvpOptions.frameMode]) also on the GPU-resident route. */
    val frameModeResident: Boolean = false,
) {
    val any: Boolean get() = hdrTwoPass || seamless || gpuMotion || parallel || codecVectors || frameModeResident
}

/** How many offered experimental options are switched on (summary of the entry row). */
internal fun svpExperimentalActiveCount(options: SvpOptions, available: SvpExperimentalFeatures): Int {
    val o = options.normalized()
    return listOf(
        available.hdrTwoPass && o.hdrTwoPass,
        available.seamless && o.seamless != 0,
        available.gpuMotion && o.gpuMotion,
        available.parallel && o.parallel,
        available.codecVectors && o.codecVectors,
        available.frameModeResident && o.frameModeResident,
    ).count { it }
}

/** New SVP engine options, on their own level below SVP: off unless chosen here. */
@Composable
private fun SvpExperimentalRows(mode: String, o: SvpOptions, change: (String, SvpOptions) -> Unit, available: SvpExperimentalFeatures) {
    if (available.hdrTwoPass) {
        ImageChoice(R.string.svp_hdr_two_pass, if (o.hdrTwoPass) "on" else "off", listOf(
            "off" to stringResource(R.string.player_off),
            "on" to stringResource(R.string.svp_hdr_two_pass_on),
        ), if (o.hdrTwoPass) stringResource(R.string.svp_hdr_two_pass_hint) else null) { change(mode, o.copy(hdrTwoPass = it == "on")) }
    }
    if (available.seamless) {
        SvpChoice(R.string.svp_seamless, o.seamless, listOf(
            0 to stringResource(R.string.player_off),
            1 to stringResource(R.string.svp_seamless_on),
            2 to stringResource(R.string.svp_seamless_buffered),
        ) + if (available.seamlessWarm) listOf(3 to stringResource(R.string.svp_seamless_warm)) else emptyList(),
        stringResource(when (o.seamless) {
            1 -> R.string.svp_seamless_on_hint
            2 -> R.string.svp_seamless_buffered_hint
            3 -> if (available.seamlessWarm) R.string.svp_seamless_warm_hint else R.string.svp_seamless_buffered_hint
            else -> R.string.svp_seamless_off_hint
        })) { change(mode, o.copy(seamless = it)) }
    }
    val gpuMotion = available.gpuMotion && o.gpuMotion
    if (available.gpuMotion) {
        ImageChoice(R.string.svp_gpu_motion, if (o.gpuMotion) "on" else "off", listOf(
            "off" to stringResource(R.string.player_off),
            "on" to stringResource(R.string.svp_gpu_motion_on),
        ), stringResource(if (o.gpuMotion) R.string.svp_gpu_motion_on_hint else R.string.svp_gpu_motion_off_hint)) {
            change(mode, o.copy(gpuMotion = it == "on"))
        }
    }
    if (available.parallel) {
        ImageChoice(R.string.svp_parallel, if (o.parallel) "on" else "off", listOf(
            "off" to stringResource(R.string.player_off),
            "on" to stringResource(R.string.svp_parallel_on),
        ), stringResource(when {
            o.parallel && gpuMotion -> R.string.svp_parallel_replaced_hint
            o.parallel -> R.string.svp_parallel_on_hint
            else -> R.string.svp_parallel_off_hint
        })) {
            change(mode, o.copy(parallel = it == "on"))
        }
    }
    if (available.frameModeResident) {
        ImageChoice(R.string.svp_frame_mode_resident, if (o.frameModeResident) "on" else "off", listOf(
            "off" to stringResource(R.string.player_off),
            "on" to stringResource(R.string.player_on),
        ), stringResource(R.string.svp_frame_mode_resident_switch_hint)) {
            change(mode, o.copy(frameModeResident = it == "on"))
        }
    }
    if (available.codecVectors) {
        ImageChoice(R.string.svp_codec_vectors, if (o.codecVectors) "on" else "off", listOf(
            "off" to stringResource(R.string.player_off),
            "on" to stringResource(R.string.svp_codec_vectors_on),
        ), stringResource(when {
            o.codecVectors && gpuMotion -> R.string.svp_parallel_replaced_hint
            o.codecVectors -> R.string.svp_codec_vectors_on_hint
            else -> R.string.svp_codec_vectors_off_hint
        })) {
            change(mode, o.copy(codecVectors = it == "on"))
        }
    }
}

/** Analysis and device details; "Wie Preset" follows the selected preset. */
@Composable
internal fun SvpAdvancedPage(mode: String, options: SvpOptions, change: (String, SvpOptions) -> Unit) {
    val o = options.normalized()
    // Editing details of an SVP that is off turns it on with the lightest base.
    val activeMode = if (mode == "off") com.ambient.tv.data.local.VideoImageCatalog.svpDefaultMode else mode
    val preset = 0 to stringResource(R.string.svp_preset_value)
    val automatic = stringResource(R.string.player_automatic)
    SvpChoice(R.string.svp_algorithm, o.algorithm, listOf(preset,
        13 to stringResource(R.string.svp_algo_pair), 21 to stringResource(R.string.svp_algo_cover),
        23 to stringResource(R.string.svp_algo_neighbors)), about = stringResource(R.string.about_svp_algorithm)) { change(activeMode, o.copy(algorithm = it)) }
    SvpChoice(R.string.svp_block, o.block, listOf(preset) + listOf(8, 16, 32).map { it to "$it×$it" }, about = stringResource(R.string.about_svp_block)) {
        change(activeMode, o.copy(block = it).normalized())
    }
    SvpChoice(R.string.svp_overlap, o.overlap, listOf(preset, 1 to "0 %", 2 to "12,5 %", 3 to "25 %", 4 to "50 %")
        .filter { o.block != 8 || it.first != 2 }, about = stringResource(R.string.about_svp_overlap)) { change(activeMode, o.copy(overlap = it)) }
    SvpChoice(R.string.svp_pel, o.pel, listOf(preset, 1 to "1 px", 2 to "½ px", 4 to "¼ px"), about = stringResource(R.string.about_svp_pel)) { change(activeMode, o.copy(pel = it)) }
    SvpChoice(R.string.svp_search, o.search, listOf(
        0 to stringResource(R.string.svp_search_standard), 1 to stringResource(R.string.image_light),
        2 to stringResource(R.string.image_medium), 3 to stringResource(R.string.image_strong),
    ), about = stringResource(R.string.about_svp_search)) { change(activeMode, o.copy(search = it)) }
    SvpChoice(R.string.svp_processing_scale, o.processingScale, listOf(0 to automatic,
        1 to stringResource(R.string.svp_processing_scale_full), 2 to stringResource(R.string.svp_processing_scale_half)),
        stringResource(R.string.svp_processing_scale_hint)) {
        change(activeMode, o.copy(processingScale = it))
    }
    SvpChoice(R.string.svp_backend, o.backend, listOf(0 to automatic, 1 to "CPU", 2 to "Vulkan"), about = stringResource(R.string.about_svp_backend)) { change(activeMode, o.copy(backend = it)) }
    SvpChoice(R.string.svp_threads, o.threads, listOf(0 to automatic) + (1..8).map { it to it.toString() }, about = stringResource(R.string.about_svp_threads)) { change(activeMode, o.copy(threads = it)) }
    ImageHint(stringResource(R.string.svp_advanced_hint))
}

/**
 * Save the current SVP setup as an own profile, or update / rename / delete the linked one.
 * Name entry opens inline in the same panel.
 */
@Composable
private fun SvpProfileActions(
    mode: String,
    options: SvpOptions,
    baseLabel: String,
    profiles: List<SvpProfile>,
    linked: SvpProfile?,
    modified: Boolean,
    change: (String, SvpOptions) -> Unit,
    onProfilesChanged: () -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val preferences = remember(context) { videoImagePreferences(context) }
    // null: no editor; "new": name for a new profile; "rename": new name of the linked one.
    var editing by remember { mutableStateOf<String?>(null) }
    var name by remember { mutableStateOf("") }
    fun store(next: List<SvpProfile>, relink: String? = null) {
        preferences.svpProfiles = next
        relink?.let(preferences::relinkSvpProfile)
        onProfilesChanged()
    }
    val full = profiles.size >= SvpProfile.MAX_PROFILES
    if (editing != null) {
        com.ambient.tv.ui.common.TvTextField(name, { name = it.take(SvpProfile.MAX_NAME) },
            stringResource(R.string.svp_profile_name))
        PlayerPanelAction(Icons.Filled.Save, stringResource(R.string.svp_profile_confirm), onClick = {
            val renaming = editing == "rename" && linked != null
            val clean = uniqueSvpProfileName(name, profiles, except = linked?.id?.takeIf { renaming })
            if (renaming) store(profiles.map { if (it.id == linked.id) it.copy(name = clean) else it })
            else if (!full) {
                val profile = SvpProfile(java.util.UUID.randomUUID().toString(), clean, mode, options).normalized()
                store(profiles + profile)
                val (nextMode, nextOptions) = profile.applied()
                change(nextMode, nextOptions)
            }
            editing = null
        })
        PlayerPanelAction(Icons.Filled.Close, stringResource(R.string.svp_profile_cancel), onClick = { editing = null })
        return
    }
    if (linked != null) {
        if (modified) PlayerPanelAction(Icons.Filled.Save, stringResource(R.string.svp_profile_update, linked.name), onClick = {
            store(profiles.map { if (it.id == linked.id) it.copy(mode = mode, svp = options).normalized() else it }, relink = linked.id)
        })
        PlayerPanelAction(Icons.Filled.Edit, stringResource(R.string.svp_profile_rename), onClick = {
            name = linked.name; editing = "rename"
        })
        PlayerPanelAction(Icons.Filled.Delete, stringResource(R.string.svp_profile_delete, linked.name), onClick = {
            // Every place linked to it falls back to the default preset, this player included.
            store(profiles.filterNot { it.id == linked.id }, relink = linked.id)
            // The target is an output choice of this player (MPV "to the source", VLC display rate): it stays.
            change(com.ambient.tv.data.local.VideoImageCatalog.svpDefaultMode, SvpOptions(rateDivisor = options.normalized().rateDivisor))
        })
    }
    if (full) ImageHint(stringResource(R.string.svp_profile_limit, SvpProfile.MAX_PROFILES))
    else PlayerPanelAction(Icons.Filled.Add, stringResource(R.string.svp_profile_save), onClick = {
        name = uniqueSvpProfileName(linked?.name ?: baseLabel, profiles); editing = "new"
    })
}
