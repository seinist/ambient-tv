package com.ambient.tv.ui.common

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.ambient.tv.R
import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.ui.common.projectm.ProjectMAvailability
import com.ambient.tv.ui.common.shadertoy.SHADERTOY_MODE
import com.ambient.tv.ui.common.shadertoy.ShadertoyAvailability
import com.ambient.tv.ui.player.VideoImagePreferencesEntryPoint
import dagger.hilt.android.EntryPointAccessors

/** The visualizer of an audio player ([mode]), switchable from its playback panel. */
@Immutable
class AudioVisualizerModeChoice(
    val mode: String,
    val modes: List<String>,
    val onSelect: (String) -> Unit,
)

/**
 * Modes this device can show: projectM only with its engine installed, Shadertoy only where
 * the GPU supports it. [withCover] adds the artwork mode of players that have one (Spotify).
 */
@Composable
internal fun availableAudioVisualizerModes(withCover: Boolean = false): List<String> {
    val context = LocalContext.current
    val shadertoy = remember(context) { ShadertoyAvailability.isSupported(context) }
    return audioVisualizerModes(ProjectMAvailability.isAvailable, shadertoy, withCover)
}

internal fun audioVisualizerModes(projectM: Boolean, shadertoy: Boolean, withCover: Boolean): List<String> = buildList {
    if (withCover) add("cover")
    if (projectM) add("projectm")
    if (shadertoy) add(SHADERTOY_MODE)
    add("spectrum")
    add("off")
}

@Composable
private fun rememberAppPreferences(): AppPreferences {
    val context = LocalContext.current
    return remember(context) {
        EntryPointAccessors.fromApplication(context.applicationContext, VideoImagePreferencesEntryPoint::class.java).preferences()
    }
}

/**
 * The shared audio visualizer setting as it is now: [initial] (the value the player loaded)
 * until the setting changes, e.g. from the playback panel or the settings, then the new value.
 */
@Composable
fun rememberLiveAudioVisualizerMode(initial: String): String {
    val preferences = rememberAppPreferences()
    val mode by produceState(initial, preferences, initial) {
        preferences.keyChanges().collect { key ->
            if (key == null || key == AppPreferences.KEY_AUDIO_VISUALIZER_MODE) value = preferences.audioVisualizerModeKey
        }
    }
    return mode
}

/**
 * The shared audio visualizer setting as a panel choice; a selection applies to every player at
 * once. Without [spectrum] (an engine that cannot draw it, mpv) that mode is not offered.
 */
@Composable
internal fun rememberSharedAudioVisualizerModeChoice(spectrum: Boolean = true): AudioVisualizerModeChoice {
    val preferences = rememberAppPreferences()
    val mode = rememberLiveAudioVisualizerMode(preferences.audioVisualizerModeKey)
    val modes = availableAudioVisualizerModes().filter { spectrum || it != "spectrum" }
    return remember(mode, modes, preferences) {
        AudioVisualizerModeChoice(mode, modes) { preferences.audioVisualizerModeKey = it }
    }
}

@Composable
internal fun audioVisualizerModeLabel(mode: String): String = when (mode) {
    "projectm" -> stringResource(R.string.settings_audio_visualizer_projectm)
    SHADERTOY_MODE -> stringResource(R.string.settings_audio_visualizer_shadertoy)
    "spectrum" -> stringResource(R.string.settings_audio_visualizer_spectrum)
    "cover" -> stringResource(R.string.settings_spotify_visual_cover)
    else -> stringResource(R.string.settings_audio_visualizer_off)
}

/** Drop-up of the playback panel: which visualizer the audio player shows. */
@Composable
internal fun AudioVisualizerModeSelector(choice: AudioVisualizerModeChoice, modifier: Modifier = Modifier) {
    val modes = if (choice.mode in choice.modes) choice.modes else choice.modes + choice.mode
    PlayerDropUpSelector(
        icon = Icons.Filled.GraphicEq,
        label = stringResource(R.string.settings_audio_visualizer),
        value = audioVisualizerModeLabel(choice.mode),
        options = modes.map { it to audioVisualizerModeLabel(it) },
        selectedKey = choice.mode,
        selectorKey = "audio_visualizer_mode",
        modifier = modifier,
        onSelected = { if (it != choice.mode) choice.onSelect(it) },
    )
}
