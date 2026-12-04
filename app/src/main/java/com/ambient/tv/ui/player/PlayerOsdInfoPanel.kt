package com.ambient.tv.ui.player

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Title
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
    HEADER(R.string.player_osd_header, R.string.player_osd_info_information),
    CODECS(R.string.player_osd_info_codecs_summary, R.string.player_osd_info_information),
    STATISTICS(R.string.statistics_overlays_title, R.string.player_osd_info_information),
}

/** The description and the submenu use the same entries for the current player. */
private fun osdInfoEntries(hasVideo: Boolean, tvRemote: Boolean): List<OsdInfoEntry> = buildList {
    if (activeOsdPlayer?.offeredButtons()?.let { filterVideoOnlyOsdButtons(it, hasVideo).isNotEmpty() } == true) add(OsdInfoEntry.BUTTONS)
    add(OsdInfoEntry.DURATION)
    if (tvRemote) add(OsdInfoEntry.NAVIGATION_MODE)
    add(OsdInfoEntry.HEADER)
    add(OsdInfoEntry.CODECS)
    add(OsdInfoEntry.STATISTICS)
}

@Composable
internal fun PlayerOsdInfoPanelEntry(audioSession: AudioSession?, hasVideo: Boolean, onOpen: () -> Unit) {
    PlayerPanelEntry(
        icon = Icons.Filled.Tune,
        title = stringResource(R.string.player_osd_info),
        value = osdInfoEntries(hasVideo && audioSession?.audioOnly != true, tvRemote = !LocalHandheldUi.current).map { stringResource(it.summary) }.joinToString(" · "),
        onClick = onOpen,
    )
}

@Composable
internal fun PlayerOsdInfoPanelControls(audioSession: AudioSession?, hasVideo: Boolean, onOpenButtons: () -> Unit, onOpenStatistics: () -> Unit) {
    val context = LocalContext.current
    val preferences = remember(context) { videoImagePreferences(context) }
    val entries = osdInfoEntries(hasVideo, tvRemote = !LocalHandheldUi.current)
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
            OsdInfoEntry.HEADER -> {
                val visible = preferences.playerOsdHeaderVisible
                PlayerPanelEntry(
                    icon = Icons.Filled.Title,
                    title = stringResource(R.string.player_osd_header),
                    value = stringResource(if (visible) R.string.player_on else R.string.player_off),
                    onClick = { preferences.playerOsdHeaderVisible = !visible },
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
            OsdInfoEntry.STATISTICS -> StatisticsPanelEntry(
                preferences, audioSession, hasVideo, game = false, onOpen = onOpenStatistics,
            )
        }
    }
}
