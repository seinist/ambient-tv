package com.ambient.tv.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalContext
import com.ambient.tv.modules.SystemModule
import com.ambient.tv.modules.SystemModuleAvailability
import com.ambient.tv.ui.player.backend.VlcBackendAvailability
import com.ambient.tv.ui.player.backend.SvpNative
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
private fun rememberAvailableRenderers(): List<Pair<String, String>> {
    val context = LocalContext.current.applicationContext
    val modules by SystemModuleAvailability.states.collectAsState()
    LaunchedEffect(context) {
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            MpvBackendAvailability.probe()
            VlcBackendAvailability.probe(context)
            SvpNative.probe()
        }
    }
    return buildList {
        add("media3" to "Media3")
        if (modules.getValue(SystemModule.VLC).usable) add("vlc" to "VLC")
        if (modules.getValue(SystemModule.MPV).usable) add("mpv" to "MPV")
    }
}

/** Renderer output and acceleration only; picture filters are set per playback in the player's settings panel. */
@Composable
internal fun SettingsImageDefaults(state: SettingsUiState, model: SettingsViewModel) {
    var renderer by rememberSaveable(state.playbackBackendKey) {
        mutableStateOf(profileRendererKey(state.playbackBackendKey))
    }
    val renderers = rememberAvailableRenderers()
    val effectiveRenderer = renderer.takeIf { key -> renderers.any { it.first == key } } ?: "media3"
    Column(verticalArrangement = Arrangement.spacedBy(LocalUiTokens.current.compactGap)) {
        SettingsSectionHeader(
            stringResource(R.string.settings_playback_section_renderer),
            description = stringResource(R.string.settings_playback_scope_defaults),
        )
        ImageHint(stringResource(R.string.settings_image_filters_in_player))
        ImageChoice(
            R.string.settings_defaults_renderer, effectiveRenderer,
            renderers,
        ) { renderer = it }
        ImageHint(stringResource(R.string.settings_defaults_renderer_hint))
        if (renderer == "mpv" && !MpvBackendAvailability.isAvailable) ImageHint(stringResource(R.string.player_backend_mpv_unavailable))
        SettingsVideoAcceleration(state, model, effectiveRenderer)
        val modules by SystemModuleAvailability.states.collectAsState()
        if (modules.getValue(SystemModule.SVP).usable) {
        SettingsSectionHeader(stringResource(R.string.image_motion))
        TvSettingRow(
            title = stringResource(R.string.settings_svp_available),
            body = stringResource(R.string.settings_svp_available_hint),
            checked = state.svpAvailable,
            onCheckedChange = model::onSvpAvailableChanged,
        )
        }
    }
}

@Composable
internal fun SettingsAudioDefaults(state: SettingsUiState, model: SettingsViewModel) {
    var renderer by rememberSaveable {
        mutableStateOf(profileRendererKey(state.playbackBackendKey))
    }
    // Cached per process and queried off the main thread; no audio session during composition.
    val vlcNightAvailable by produceState(initialValue = false) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { VlcNightProcessing.deviceSupported }
    }
    val renderers = rememberAvailableRenderers()
    val effectiveRenderer = renderer.takeIf { key -> renderers.any { it.first == key } } ?: "media3"
    Column(verticalArrangement = Arrangement.spacedBy(LocalUiTokens.current.compactGap)) {
        SettingsHint(stringResource(R.string.settings_playback_scope_defaults) + " · " + stringResource(R.string.settings_defaults_hint))
        ImageChoice(
            R.string.settings_defaults_renderer,
            effectiveRenderer,
            renderers,
        ) { renderer = it }
        ImageHint(stringResource(R.string.settings_audio_shared))
        // Passthrough is chosen per audio profile ("Audio-Ausgabe"); the former global switch
        // only remains as the meaning of untouched "source" profiles.
        if (effectiveRenderer == "vlc") ImageHint(stringResource(R.string.settings_audio_vlc_night))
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
