package com.ambient.tv.ui.player

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ShowChart
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.ViewWeek
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.ambient.tv.R
import com.ambient.tv.ui.mobile.LocalHandheldUi
import com.ambient.tv.ui.common.PlayerDropUpSelector
import com.ambient.tv.ui.common.PlayerOsdTimeout
import com.ambient.tv.ui.common.PlayerPanelEntry
import com.ambient.tv.ui.common.RightPanelSectionTitle

private enum class OsdInfoEntry(@StringRes val summary: Int, @StringRes val section: Int) {
    BUTTONS(R.string.player_osd_info_buttons_summary, R.string.player_osd_info_controls),
    DURATION(R.string.player_osd_info_duration, R.string.player_osd_info_controls),
    NAVIGATION_MODE(R.string.player_osd_navigation_indicator, R.string.player_osd_info_controls),
    CODECS(R.string.player_osd_info_codecs_summary, R.string.player_osd_info_information),
    FPS(R.string.player_osd_info_fps_summary, R.string.player_osd_info_information),
    FRAME_DROPS(R.string.player_osd_info_frame_drops_summary, R.string.player_osd_info_information),
    STATS(R.string.player_osd_info_stats_summary, R.string.player_osd_info_information),
    PERFORMANCE(R.string.performance_osd_title, R.string.player_osd_info_information),
}

/** The description and the submenu use the same entries for the current player. */
private fun osdInfoEntries(audioSession: AudioSession?, hasVideo: Boolean, tvRemote: Boolean): List<OsdInfoEntry> = buildList {
    if (activeOsdPlayer?.offeredButtons()?.let { filterVideoOnlyOsdButtons(it, hasVideo).isNotEmpty() } == true) add(OsdInfoEntry.BUTTONS)
    add(OsdInfoEntry.DURATION)
    if (tvRemote) add(OsdInfoEntry.NAVIGATION_MODE)
    add(OsdInfoEntry.CODECS)
    if (hasVideo && audioSession?.audioOnly == false) {
        add(OsdInfoEntry.FPS)
        add(OsdInfoEntry.FRAME_DROPS)
        add(OsdInfoEntry.STATS)
    }
    add(OsdInfoEntry.PERFORMANCE)
}

@Composable
internal fun PlayerOsdInfoPanelEntry(audioSession: AudioSession?, hasVideo: Boolean, onOpen: () -> Unit) {
    PlayerPanelEntry(
        icon = Icons.Filled.Tune,
        title = stringResource(R.string.player_osd_info),
        value = osdInfoEntries(audioSession, hasVideo, tvRemote = !LocalHandheldUi.current).map { stringResource(it.summary) }.joinToString(" · "),
        onClick = onOpen,
    )
}

@Composable
internal fun PlayerOsdInfoPanelControls(audioSession: AudioSession?, hasVideo: Boolean, onOpenButtons: () -> Unit, onOpenPerformance: () -> Unit = {}) {
    val context = LocalContext.current
    val preferences = remember(context) { videoImagePreferences(context) }
    val entries = osdInfoEntries(audioSession, hasVideo, tvRemote = !LocalHandheldUi.current)
    entries.forEachIndexed { index, entry ->
        if (index == 0 || entries[index - 1].section != entry.section) {
            RightPanelSectionTitle(stringResource(entry.section))
        }
        when (entry) {
            OsdInfoEntry.BUTTONS -> activeOsdPlayer?.let { player ->
                val hidden = osdHiddenButtons()
                val offered = filterVideoOnlyOsdButtons(player.offeredButtons(), hasVideo)
                    .filter { it != OsdButton.PERFORMANCE || preferences.performanceOsdMode != 0 }
                PlayerPanelEntry(
                    icon = Icons.Filled.ViewWeek,
                    title = stringResource(R.string.osd_buttons),
                    value = stringResource(R.string.osd_buttons_summary,
                        offered.count { osdButtonVisible(it, player, hidden) }, offered.size),
                    onClick = onOpenButtons,
                )
            }
            OsdInfoEntry.DURATION -> {
                val seconds = PlayerOsdTimeout.seconds
                PlayerDropUpSelector(
                    icon = Icons.Filled.Timer,
                    label = stringResource(R.string.player_osd_info_duration),
                    value = stringResource(R.string.player_osd_duration_seconds, seconds),
                    options = PlayerOsdTimeout.SECONDS.map {
                        it.toString() to stringResource(R.string.player_osd_duration_seconds, it)
                    },
                    selectedKey = seconds.toString(),
                    onSelected = { key ->
                        key.toIntOrNull()?.takeIf { it in PlayerOsdTimeout.SECONDS }?.let {
                            preferences.playerOsdSeconds = it
                        }
                    },
                )
            }
            OsdInfoEntry.NAVIGATION_MODE -> {
                val visible = preferences.playerOsdModeIconVisible
                PlayerPanelEntry(
                    icon = Icons.Filled.SwapHoriz,
                    title = stringResource(R.string.player_osd_navigation_indicator),
                    value = stringResource(if (visible) R.string.player_on else R.string.player_off),
                    onClick = { preferences.playerOsdModeIconVisible = !visible },
                )
            }
            OsdInfoEntry.CODECS -> {
                val visible = playerTechBadgesVisible()
                PlayerPanelEntry(
                    icon = Icons.Filled.Visibility,
                    title = stringResource(R.string.player_tech_badges),
                    value = stringResource(if (visible) R.string.player_on else R.string.player_off),
                    onClick = { setPlayerTechBadgesVisible(preferences, !visible) },
                )
            }
            OsdInfoEntry.FPS -> audioSession?.let { session ->
                PlayerPanelEntry(
                    icon = Icons.Filled.Speed,
                    title = stringResource(R.string.player_fps_overlay),
                    value = stringResource(if (session.showFpsOverlay) R.string.player_on else R.string.player_off),
                    onClick = { session.showFpsOverlay = !session.showFpsOverlay },
                )
                if (session.showFpsOverlay) {
                    StatisticsCardPositionControl(preferences, StatisticsCardKind.FPS)
                    StatisticsCardDetailControl(preferences, StatisticsCardKind.FPS)
                    StatisticsAdditionalGraphControls(preferences, StatisticsCardKind.FPS)
                }
            }
            OsdInfoEntry.FRAME_DROPS -> audioSession?.let { session ->
                PlayerPanelEntry(
                    icon = Icons.AutoMirrored.Filled.ShowChart,
                    title = stringResource(R.string.player_frame_drop_overlay),
                    value = stringResource(if (session.showFrameDropOverlay)
                        R.string.player_frame_drop_overlay_always else R.string.player_frame_drop_overlay_auto),
                    onClick = { session.showFrameDropOverlay = !session.showFrameDropOverlay },
                )
                PlayerDropUpSelector(
                    icon = Icons.AutoMirrored.Filled.ShowChart,
                    label = stringResource(R.string.player_frame_drop_presentation),
                    value = stringResource(if (session.showFrameDropHistory)
                        R.string.player_frame_drop_with_history else R.string.player_frame_drop_compact),
                    options = listOf(
                        "compact" to stringResource(R.string.player_frame_drop_compact),
                        "history" to stringResource(R.string.player_frame_drop_with_history),
                    ),
                    selectedKey = if (session.showFrameDropHistory) "history" else "compact",
                    onSelected = { session.showFrameDropHistory = it == "history" },
                )
                StatisticsCardPositionControl(preferences, StatisticsCardKind.DROPS)
                StatisticsCardDetailControl(preferences, StatisticsCardKind.DROPS)
                StatisticsIntervalControl(preferences, StatisticsCardKind.DROPS, fallback = 1000L)
                StatisticsGraphControls(preferences, StatisticsCardKind.DROPS,
                    statisticsDropGraphOptions(), setOf("drops"),
                    fallback = if (session.showFrameDropHistory) 1 else 0)
            }
            OsdInfoEntry.PERFORMANCE -> {
                com.ambient.tv.ui.performance.PerformanceOsdPanelEntry(onOpenPerformance)
                StatisticsAuxiliaryCardControls(preferences, StatisticsCardKind.CORES)
                StatisticsAuxiliaryCardControls(preferences, StatisticsCardKind.THREADS)
            }
            OsdInfoEntry.STATS -> audioSession?.let { session ->
                PlayerPanelEntry(
                    icon = Icons.Filled.Info,
                    title = stringResource(R.string.player_stats_for_nerds),
                    value = stringResource(if (session.performanceHint) R.string.player_on else R.string.player_off),
                    onClick = { session.performanceHint = !session.performanceHint },
                )
                if (session.performanceHint) {
                    StatisticsCardPositionControl(preferences, StatisticsCardKind.NERDS)
                    StatisticsCardDetailControl(preferences, StatisticsCardKind.NERDS)
                    StatisticsAdditionalGraphControls(preferences, StatisticsCardKind.NERDS)
                }
            }
        }
    }
}
