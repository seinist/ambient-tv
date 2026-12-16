package com.ambient.tv.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.stringResource
import com.ambient.tv.R
import com.ambient.tv.data.local.*
import com.ambient.tv.ui.common.TvSettingRow
import com.ambient.tv.ui.common.SettingsSectionHeader
import com.ambient.tv.ui.common.SettingsHint
import com.ambient.tv.ui.theme.LocalUiTokens
import com.ambient.tv.ui.player.*
import com.ambient.tv.ui.player.backend.MpvBackendAvailability
import com.ambient.tv.ui.player.backend.VlcNightProcessing

private fun profileRendererKey(playbackBackendKey: String): String = selectedRendererSettingsKey(playbackBackendKey)

@Composable
private fun rememberMpvAvailable(): Boolean {
    val states by com.ambient.tv.modules.SystemModuleAvailability.states.collectAsState()
    LaunchedEffect(Unit) {
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { MpvBackendAvailability.isAvailable }
    }
    return states.getValue(com.ambient.tv.modules.SystemModule.MPV).usable
}

/** Renderer output and acceleration only; picture filters are set per playback in the player's settings panel. */
@Composable
internal fun SettingsImageDefaults(state: SettingsUiState, model: SettingsViewModel) {
    var renderer by rememberSaveable(state.playbackBackendKey) {
        mutableStateOf(profileRendererKey(state.playbackBackendKey))
    }
    val mpvAvailable = rememberMpvAvailable()
    val moduleStates by com.ambient.tv.modules.SystemModuleAvailability.states.collectAsState()
    val vlcAvailable = moduleStates.getValue(com.ambient.tv.modules.SystemModule.VLC).usable
    val effectiveRenderer = if ((renderer == "mpv" && !mpvAvailable) || (renderer == "vlc" && !vlcAvailable)) "media3" else renderer
    Column(verticalArrangement = Arrangement.spacedBy(LocalUiTokens.current.compactGap)) {
        SettingsSectionHeader(stringResource(R.string.settings_playback_section_renderer))
        // What the choice means stands in the description field while it has focus, not as loose lines.
        ImageChoice(
            R.string.settings_defaults_renderer, effectiveRenderer,
            listOf("media3" to "Media3", "vlc" to "VLC", "mpv" to "MPV").filter { (it.first != "mpv" || mpvAvailable) && (it.first != "vlc" || vlcAvailable) },
            description = stringResource(R.string.settings_defaults_renderer_hint) + " " +
                stringResource(R.string.settings_image_filters_in_player),
        ) { renderer = it }
        if (renderer == "mpv" && !mpvAvailable) com.ambient.tv.ui.common.StatusLine(stringResource(R.string.player_backend_mpv_unavailable), com.ambient.tv.ui.common.StatusTone.WARNING)
        SettingsVideoAcceleration(state, model, effectiveRenderer)
        LaunchedEffect(Unit) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                com.ambient.tv.ui.player.backend.SvpNative.probe()
            }
        }
        if (moduleStates.getValue(com.ambient.tv.modules.SystemModule.SVP).usable) {
            SettingsSectionHeader(stringResource(R.string.image_motion))
            TvSettingRow(
                title = stringResource(R.string.settings_svp_available),
                body = stringResource(R.string.settings_svp_available_hint),
                checked = state.svpAvailable,
                onCheckedChange = model::onSvpAvailableChanged,
            )
        } else if (moduleStates.isNotEmpty() && com.ambient.tv.modules.SystemModuleRequirements.installable(com.ambient.tv.modules.SystemModule.SVP)) {
            // SVP is switched on here; without its library the same place offers to install it.
            val installModule = com.ambient.tv.modules.rememberSystemModuleInstaller()
            SettingsSectionHeader(stringResource(R.string.image_motion))
            com.ambient.tv.modules.SystemModuleInstallRow(com.ambient.tv.modules.SystemModule.SVP,
                stringResource(R.string.settings_svp_available_hint), installModule)
        }
    }
}

@Composable
internal fun SettingsAudioDefaults(state: SettingsUiState, model: SettingsViewModel) {
    var renderer by rememberSaveable {
        mutableStateOf(profileRendererKey(state.playbackBackendKey))
    }
    val mpvAvailable = rememberMpvAvailable()
    val moduleStates by com.ambient.tv.modules.SystemModuleAvailability.states.collectAsState()
    val vlcAvailable = moduleStates.getValue(com.ambient.tv.modules.SystemModule.VLC).usable
    val effectiveRenderer = if ((renderer == "mpv" && !mpvAvailable) || (renderer == "vlc" && !vlcAvailable)) "media3" else renderer
    // Cached per process and queried off the main thread; no audio session during composition.
    val vlcNightAvailable by produceState(initialValue = false) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { VlcNightProcessing.deviceSupported }
    }
    Column(verticalArrangement = Arrangement.spacedBy(LocalUiTokens.current.compactGap)) {
        ImageChoice(
            R.string.settings_defaults_renderer,
            effectiveRenderer,
            listOf("media3" to "Media3", "vlc" to "VLC", "mpv" to "MPV").filter { (it.first != "mpv" || mpvAvailable) && (it.first != "vlc" || vlcAvailable) },
            description = stringResource(R.string.settings_defaults_hint) + " " + stringResource(R.string.settings_audio_shared),
        ) { renderer = it }
        // Passthrough is chosen per audio profile ("Audio-Ausgabe"); the former global switch
        // only remains as the meaning of untouched "source" profiles.
        if (effectiveRenderer == "vlc") com.ambient.tv.ui.common.StatusLine(stringResource(R.string.settings_audio_vlc_night), com.ambient.tv.ui.common.StatusTone.INFO)
        val route = rememberAudioRoute()
        AudioProfileEditor(
            settings = state.audioSettings,
            backend = effectiveRenderer,
            // Untouched "source" profiles still follow the stored former global switch.
            sourcePassthrough = state.mediaAudioPassthroughEnabled,
            supportsNight = audioEditorSupportsNight(effectiveRenderer, vlcNightAvailable),
            selectProfile = { model.onAudioSettingsChanged(state.audioSettings.copy(selectedProfile = it)) },
            change = { model.onAudioSettingsChanged(state.audioSettings.updateForRoute(it, route.profile)) },
            trackPreference = { model.onAudioSettingsChanged(state.audioSettings.copy(tracks = it)) },
            route = route,
        )
    }
}
