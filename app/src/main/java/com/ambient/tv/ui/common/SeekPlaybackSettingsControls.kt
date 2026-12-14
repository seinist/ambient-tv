package com.ambient.tv.ui.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Timer
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.ambient.tv.R
import com.ambient.tv.data.local.PAUSE_REWIND_MIN_PAUSE_SECONDS
import com.ambient.tv.data.local.PAUSE_REWIND_SECONDS
import com.ambient.tv.data.local.RESUME_REWIND_SECONDS
import com.ambient.tv.data.local.SEEK_JUMP_SECONDS
import com.ambient.tv.data.local.WATCHED_THRESHOLD_PERCENT
import com.ambient.tv.data.local.RESUME_IGNORE_END_PERCENT
import com.ambient.tv.data.local.SeekPlaybackSettings
import com.ambient.tv.ui.settings.SettingsGroup
import com.ambient.tv.ui.settings.SettingsSelect
import com.ambient.tv.ui.settings.SettingsSelectOption

/** The settings page and playback panel edit the same global preferences and use the same copy. */
@Composable
internal fun SeekPlaybackSettingsControls(
    settings: SeekPlaybackSettings,
    onSeekJumpChanged: (Int) -> Unit,
    onPauseRewindChanged: (Int) -> Unit,
    onMinPauseChanged: (Int) -> Unit,
    onResumeRewindChanged: (Int) -> Unit,
    onWatchedThresholdChanged: (Int) -> Unit = {},
    onResumeIgnoreEndChanged: (Int) -> Unit = {},
    playbackPanel: Boolean = false,
    showPauseRewind: Boolean = true,
    showSavedResumeRewind: Boolean = true,
) {
    Column(verticalArrangement = Arrangement.spacedBy(if (playbackPanel) 10.dp else 14.dp)) {
        SettingsHint(stringResource(R.string.settings_playback_scope_global))
        SettingsGroup(title = stringResource(R.string.settings_playback_section_seek)) {
            SeekPlaybackOption(
                title = stringResource(R.string.settings_seek_jump),
                description = stringResource(R.string.settings_seek_jump_hint),
                value = settings.bigSeekJumpSeconds,
                options = SEEK_JUMP_SECONDS,
                icon = Icons.Filled.SwapHoriz,
                onChanged = onSeekJumpChanged,
            )
        }
        if (showPauseRewind) {
            SettingsGroup(title = stringResource(R.string.settings_playback_section_pause)) {
                SeekPlaybackOption(
                    title = stringResource(R.string.settings_pause_rewind),
                    description = pauseRewindDescription(settings),
                    value = settings.pauseRewindSeconds,
                    options = PAUSE_REWIND_SECONDS,
                    icon = Icons.Filled.Replay,
                    onChanged = onPauseRewindChanged,
                )
                if (settings.pauseRewindSeconds > 0) SettingLevelGate(settingRowLevel("seek:min-pause")) {
                    SeekPlaybackOption(
                        title = stringResource(R.string.settings_pause_rewind_min_pause),
                        description = stringResource(R.string.settings_pause_rewind_min_pause_hint),
                        value = settings.pauseRewindMinPauseSeconds,
                        options = PAUSE_REWIND_MIN_PAUSE_SECONDS,
                        icon = Icons.Filled.Timer,
                        minimumPause = true,
                        onChanged = onMinPauseChanged,
                    )
                }
            }
        }
        if (showSavedResumeRewind) {
            SettingsGroup(title = stringResource(R.string.settings_playback_section_resume)) {
                SeekPlaybackOption(
                    title = stringResource(R.string.settings_resume_rewind),
                    description = if (settings.resumeRewindSeconds == 0) stringResource(R.string.settings_resume_rewind_hint)
                        else stringResource(R.string.settings_resume_rewind_active_hint, settings.resumeRewindSeconds),
                    value = settings.resumeRewindSeconds,
                    options = RESUME_REWIND_SECONDS,
                    icon = Icons.Filled.Replay,
                    onChanged = onResumeRewindChanged,
                )
                SettingLevelGate(settingRowLevel("seek:watched-threshold")) { PercentPlaybackOption(
                    title = stringResource(R.string.settings_watched_threshold),
                    description = stringResource(R.string.settings_watched_threshold_hint),
                    value = settings.watchedThresholdPercent,
                    options = WATCHED_THRESHOLD_PERCENT,
                    onChanged = onWatchedThresholdChanged,
                ) }
                SettingLevelGate(settingRowLevel("seek:ignore-end")) { PercentPlaybackOption(
                    title = stringResource(R.string.settings_resume_ignore_end),
                    description = stringResource(R.string.settings_resume_ignore_end_hint),
                    value = settings.resumeIgnoreEndPercent,
                    options = RESUME_IGNORE_END_PERCENT,
                    zeroLabel = stringResource(R.string.player_off),
                    onChanged = onResumeIgnoreEndChanged,
                ) }
            }
        }
    }
}

@Composable
internal fun seekPlaybackSettingsSummary(
    settings: SeekPlaybackSettings,
    showPauseRewind: Boolean = true,
    showSavedResumeRewind: Boolean = true,
): String = buildList {
    add(stringResource(R.string.settings_seek_jump_summary, settings.bigSeekJumpSeconds))
    if (showPauseRewind && settings.pauseRewindSeconds > 0) add(stringResource(R.string.settings_pause_rewind_summary, settings.pauseRewindSeconds))
    if (showSavedResumeRewind && settings.resumeRewindSeconds > 0) add(stringResource(R.string.settings_resume_rewind_summary, settings.resumeRewindSeconds))
}.joinToString(" · ")

@Composable
private fun pauseRewindDescription(settings: SeekPlaybackSettings): String = when {
    settings.pauseRewindSeconds == 0 -> stringResource(R.string.settings_pause_rewind_hint)
    settings.pauseRewindMinPauseSeconds == 0 -> stringResource(R.string.settings_pause_rewind_always_hint, settings.pauseRewindSeconds)
    else -> stringResource(R.string.settings_pause_rewind_active_hint, settings.pauseRewindSeconds, settings.pauseRewindMinPauseSeconds)
}

@Composable
private fun seekOptionValue(seconds: Int, minimumPause: Boolean): String = when {
    seconds == 0 -> stringResource(if (minimumPause) R.string.settings_pause_rewind_always else R.string.player_off)
    minimumPause && seconds == 60 -> stringResource(R.string.settings_pause_rewind_minute)
    else -> stringResource(R.string.settings_rewind_seconds, seconds)
}

@Composable
private fun SeekPlaybackOption(
    title: String,
    description: String,
    value: Int,
    options: List<Int>,
    icon: ImageVector,
    minimumPause: Boolean = false,
    onChanged: (Int) -> Unit,
) {
    val labels = options.map { seconds -> seconds to seekOptionValue(seconds, minimumPause) }
    SettingsSelect(
        label = title,
        description = description,
        icon = icon,
        options = labels.map { (seconds, label) ->
            SettingsSelectOption(label, seconds == value, onClick = { onChanged(seconds) })
        },
    )
}


@Composable
private fun PercentPlaybackOption(
    title: String,
    description: String,
    value: Int,
    options: List<Int>,
    zeroLabel: String? = null,
    onChanged: (Int) -> Unit,
) {
    SettingsSelect(
        label = title,
        description = description,
        options = options.map { percent ->
            SettingsSelectOption(
                text = if (percent == 0 && zeroLabel != null) zeroLabel else "$percent %",
                selected = percent == value,
                onClick = { onChanged(percent) },
            )
        },
    )
}
