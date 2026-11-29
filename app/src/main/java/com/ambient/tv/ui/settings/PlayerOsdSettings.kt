package com.ambient.tv.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.ambient.tv.R
import com.ambient.tv.ui.common.PlayerOsdTimeout
import com.ambient.tv.ui.common.SettingsSectionHeader
import com.ambient.tv.ui.common.TvSettingRow

/** Settings › Playback: how long the player controls stay visible; applies right away. */
@Composable
internal fun PlayerOsdSettingsGroup(viewModel: LiveTvExtrasSettingsViewModel = androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel()) {
    var seconds by remember { mutableIntStateOf(viewModel.preferences.playerOsdSeconds) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SettingsSectionHeader(stringResource(R.string.settings_playback_section_controls))
        SettingsSelect(
            label = stringResource(R.string.player_osd_duration_title),
            description = stringResource(R.string.player_osd_duration_hint),
            options = PlayerOsdTimeout.SECONDS.map { value ->
                SettingsSelectOption(
                    text = stringResource(R.string.player_osd_duration_seconds, value),
                    selected = seconds == value,
                    onClick = { seconds = value; viewModel.preferences.playerOsdSeconds = value },
                )
            },
        )
        com.ambient.tv.ui.player.StatisticsCombinedControl(viewModel.preferences, inSettings = true)
        SettingsSectionHeader(stringResource(R.string.statistics_profile_slot))
        com.ambient.tv.ui.player.StatisticsProfileControls(viewModel.preferences, inSettings = true)
        SettingsSectionHeader(stringResource(R.string.statistics_card_positions))
        com.ambient.tv.ui.player.StatisticsCardKind.entries.filter { it !in setOf(com.ambient.tv.ui.player.StatisticsCardKind.HARDWARE, com.ambient.tv.ui.player.StatisticsCardKind.MOONLIGHT) }.forEach { kind ->
            if (kind.key in setOf("pacing", "transport", "cores", "threads", "moonlight"))
                com.ambient.tv.ui.player.StatisticsAuxiliaryCardControls(viewModel.preferences, kind, inSettings = true)
            else {
                com.ambient.tv.ui.player.StatisticsCardPositionControl(viewModel.preferences, kind, inSettings = true)
                com.ambient.tv.ui.player.StatisticsCardDetailControl(viewModel.preferences, kind, inSettings = true)
                com.ambient.tv.ui.player.StatisticsAdditionalGraphControls(viewModel.preferences, kind, inSettings = true)
                when (kind) {
                    com.ambient.tv.ui.player.StatisticsCardKind.DROPS -> {
                        com.ambient.tv.ui.player.StatisticsIntervalControl(viewModel.preferences, kind, inSettings = true, fallback = 1000L)
                        com.ambient.tv.ui.player.StatisticsGraphControls(viewModel.preferences, kind,
                            com.ambient.tv.ui.player.statisticsDropGraphOptions(), setOf("drops"), inSettings = true,
                            fallback = if (viewModel.preferences.frameDropOverlayHistory) 1 else 0)
                    }
                    com.ambient.tv.ui.player.StatisticsCardKind.GAME -> {
                        com.ambient.tv.ui.player.StatisticsIntervalControl(viewModel.preferences, kind, inSettings = true)
                        com.ambient.tv.ui.player.StatisticsGraphControls(viewModel.preferences, kind,
                            com.ambient.tv.ui.player.statisticsGameGraphOptions(kind), setOf("deficit"), inSettings = true,
                            fallback = when(viewModel.preferences.gameFrameDiagnosticsMode) { 1 -> 4; 2 -> 3; else -> 0 })
                    }
                    else -> Unit
                }
            }
        }
        SettingsSectionHeader(stringResource(R.string.performance_osd_title))
        com.ambient.tv.ui.performance.PerformanceOsdControls(inSettings = true)
    }
}

/** Settings › Playback: what Back does when leaving the player; applies right away. */
@Composable
internal fun PlayerBackSettingsGroup(viewModel: LiveTvExtrasSettingsViewModel = androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel()) {
    var minimize by remember { mutableStateOf(viewModel.preferences.playerBackMinimizes) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    TvSettingRow(
        title = stringResource(R.string.player_back_title),
        body = stringResource(R.string.player_back_hint),
        checked = minimize,
        onCheckedChange = { value ->
            minimize = value
            viewModel.preferences.playerBackMinimizes = value
        },
    )
    if (com.ambient.tv.ui.mobile.LocalHandheldUi.current) {
        SettingsSectionHeader(stringResource(R.string.handheld_video_zoom_title))
        var handheldVideoZoomGestures by remember { mutableStateOf(viewModel.preferences.handheldVideoZoomGestures) }
        TvSettingRow(title = stringResource(R.string.handheld_video_zoom_gestures), body = stringResource(R.string.handheld_video_zoom_gestures_hint),
            checked = handheldVideoZoomGestures, onCheckedChange = { value -> handheldVideoZoomGestures = value; viewModel.preferences.handheldVideoZoomGestures = value })
        var handheldVideoZoomSnap by remember { mutableStateOf(viewModel.preferences.handheldVideoZoomSnap) }
        TvSettingRow(title = stringResource(R.string.handheld_video_zoom_snap), body = stringResource(R.string.handheld_video_zoom_snap_hint),
            checked = handheldVideoZoomSnap, onCheckedChange = { value -> handheldVideoZoomSnap = value; viewModel.preferences.handheldVideoZoomSnap = value })
        var handheldVideoAutoFill by remember { mutableStateOf(viewModel.preferences.handheldVideoAutoFill) }
        TvSettingRow(title = stringResource(R.string.handheld_video_auto_fill), body = stringResource(R.string.handheld_video_auto_fill_hint),
            checked = handheldVideoAutoFill, onCheckedChange = { value -> handheldVideoAutoFill = value; viewModel.preferences.handheldVideoAutoFill = value })
        var handheldVideoKeepZoom by remember { mutableStateOf(viewModel.preferences.handheldVideoKeepZoom) }
        TvSettingRow(title = stringResource(R.string.handheld_video_keep_zoom), body = stringResource(R.string.handheld_video_keep_zoom_hint),
            checked = handheldVideoKeepZoom, onCheckedChange = { value -> handheldVideoKeepZoom = value; viewModel.preferences.handheldVideoKeepZoom = value })
    }
    }
}

/** Settings › Playback: network buffer for Media3, MPV and VLC; applies to the next playback. */
@Composable
internal fun NetworkBufferSettingsGroup(viewModel: LiveTvExtrasSettingsViewModel = androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel()) {
    var key by remember { mutableStateOf(viewModel.preferences.networkBufferKey) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SettingsSectionHeader(stringResource(R.string.settings_playback_section_streaming))
        SettingsSelect(
            label = stringResource(R.string.settings_network_buffer),
            description = stringResource(R.string.settings_network_buffer_hint),
            options = com.ambient.tv.ui.player.NETWORK_BUFFER_KEYS.map { value ->
                SettingsSelectOption(
                    text = stringResource(when (value) {
                        "low" -> R.string.settings_network_buffer_low
                        "high" -> R.string.settings_network_buffer_high
                        else -> R.string.settings_network_buffer_medium
                    }),
                    selected = key == value,
                    onClick = { key = value; viewModel.preferences.networkBufferKey = value },
                )
            },
        )
    }
}
