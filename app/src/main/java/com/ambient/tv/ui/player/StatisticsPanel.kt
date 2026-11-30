package com.ambient.tv.ui.player

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ShowChart
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Tune
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import com.ambient.tv.ui.common.RightPanelSectionTitle
import com.ambient.tv.ui.common.SettingsSectionHeader
import androidx.compose.ui.res.stringResource
import com.ambient.tv.R
import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.ui.common.PlayerDropUpSelector
import com.ambient.tv.ui.common.PlayerPanelEntry
import com.ambient.tv.ui.common.SettingsNavigationRow
import com.ambient.tv.ui.performance.GameCorePerformanceControls
import com.ambient.tv.ui.performance.HardwareStatisticsGraphControls
import com.ambient.tv.ui.performance.PerformanceOsdControls

internal enum class StatisticsPanelSection { OVERVIEW, PROFILE, LAYOUT, CARD, GRAPHS, METRICS }

@Immutable
internal data class StatisticsPanelDestination(
    val section: StatisticsPanelSection = StatisticsPanelSection.OVERVIEW,
    val kind: StatisticsCardKind? = null,
) {
    fun child(section: StatisticsPanelSection) = copy(section = section)
}

/** The list reflects actual player capabilities, not the current activation flags. */
internal fun statisticsPanelCards(video: Boolean, game: Boolean, inSettings: Boolean = false): List<StatisticsCardKind> =
    buildList {
        if (!game && (video || inSettings)) addAll(listOf(StatisticsCardKind.FPS, StatisticsCardKind.DROPS, StatisticsCardKind.NERDS))
        if (game || inSettings) addAll(listOf(StatisticsCardKind.GAME, StatisticsCardKind.PACING, StatisticsCardKind.TRANSPORT))
        addAll(listOf(StatisticsCardKind.HARDWARE, StatisticsCardKind.CORES, StatisticsCardKind.THREADS))
    }

@Composable
internal fun statisticsPanelTitle(page: StatisticsPanelDestination): String = when (page.section) {
    StatisticsPanelSection.OVERVIEW -> stringResource(R.string.statistics_overlays_title)
    StatisticsPanelSection.PROFILE -> stringResource(R.string.statistics_profile_slot)
    StatisticsPanelSection.LAYOUT -> stringResource(R.string.statistics_layout_title)
    StatisticsPanelSection.CARD -> stringResource(requireNotNull(page.kind).title)
    StatisticsPanelSection.GRAPHS -> stringResource(R.string.statistics_graph_for, stringResource(requireNotNull(page.kind).title))
    StatisticsPanelSection.METRICS -> stringResource(R.string.statistics_metrics_for, stringResource(requireNotNull(page.kind).title))
}

@Composable
internal fun statisticsPanelEntryTitle(page: StatisticsPanelDestination): String = when (page.section) {
    StatisticsPanelSection.GRAPHS -> stringResource(R.string.statistics_graphs_title)
    StatisticsPanelSection.METRICS -> stringResource(R.string.statistics_metrics_title)
    else -> statisticsPanelTitle(page)
}

internal val LocalStatisticsSettingsFocus = staticCompositionLocalOf<Pair<String, FocusRequester>?> { null }

@Composable
internal fun StatisticsNavigationEntry(title: String, status: String, inSettings: Boolean, onOpen: () -> Unit) {
    if (inSettings) {
        val restore = LocalStatisticsSettingsFocus.current?.takeIf { it.first == title }?.second
        SettingsNavigationRow(title, summary = status.takeIf { it.isNotBlank() },
            modifier = if (restore == null) Modifier else Modifier.focusRequester(restore), onClick = onOpen)
    } else PlayerPanelEntry(Icons.Filled.Tune, title, status, onOpen, trailingIcon = Icons.Filled.ChevronRight)
}

private val hardwareActivation = listOf(R.string.player_off, R.string.performance_activation_manual, R.string.performance_activation_always)
private val gameActivation = listOf(R.string.player_off, R.string.game_frame_auto, R.string.game_frame_always, R.string.game_frame_counter)

private fun statisticsCardConfigured(prefs: AppPreferences, session: AudioSession?, kind: StatisticsCardKind, inSettings: Boolean = false): Boolean =
    when (kind) {
        StatisticsCardKind.FPS -> session?.showFpsOverlay ?: inSettings
        StatisticsCardKind.NERDS -> session?.performanceHint ?: inSettings
        StatisticsCardKind.DROPS -> true
        StatisticsCardKind.HARDWARE -> prefs.performanceOsdMode != 0
        StatisticsCardKind.GAME -> prefs.statisticsCardEnabled(kind.key, prefs.gameFrameDiagnosticsMode != 0 || prefs.performanceOsdMode != 0)
        else -> statisticsAuxiliaryEnabled(prefs, kind)
    }

@Composable
private fun statisticsCardStatus(prefs: AppPreferences, session: AudioSession?, kind: StatisticsCardKind): String {
    val label = when (kind) {
        StatisticsCardKind.FPS -> session?.let { if (it.showFpsOverlay) R.string.player_on else R.string.player_off }
        StatisticsCardKind.NERDS -> session?.let { if (it.performanceHint) R.string.player_on else R.string.player_off }
        StatisticsCardKind.DROPS -> session?.let { if (it.showFrameDropOverlay) R.string.player_frame_drop_overlay_always else R.string.player_frame_drop_overlay_auto }
        StatisticsCardKind.HARDWARE -> hardwareActivation[prefs.performanceOsdMode]
        StatisticsCardKind.GAME -> when {
            !statisticsCardConfigured(prefs, session, kind) -> R.string.player_off
            prefs.gameFrameDiagnosticsMode == 0 -> R.string.statistics_inherited_hardware
            else -> gameActivation[prefs.gameFrameDiagnosticsMode]
        }
        else -> if (statisticsAuxiliaryEnabled(prefs, kind)) R.string.player_on else R.string.player_off
    }
    return label?.let { stringResource(it) }.orEmpty()
}

@Composable
internal fun StatisticsPanelEntry(
    prefs: AppPreferences, session: AudioSession?, hasVideo: Boolean, game: Boolean,
    onOpen: () -> Unit,
) {
    val kinds = statisticsPanelCards(hasVideo && session?.audioOnly == false, game)
    StatisticsNavigationEntry(
        stringResource(R.string.statistics_overlays_title),
        stringResource(R.string.statistics_configured_count, kinds.count { statisticsCardConfigured(prefs, session, it) }, kinds.size),
        false, onOpen,
    )
}

@Composable
internal fun StatisticsPanelControls(
    prefs: AppPreferences,
    page: StatisticsPanelDestination,
    session: AudioSession?,
    hasVideo: Boolean,
    game: Boolean = false,
    inSettings: Boolean = false,
    onOpen: (StatisticsPanelDestination) -> Unit,
    onShowNow: (() -> Unit)? = null,
    onUnavailable: (() -> Unit)? = null,
) {
    val kinds = statisticsPanelCards(hasVideo && session?.audioOnly == false, game, inSettings)
    when (page.section) {
        StatisticsPanelSection.OVERVIEW -> {
            StatisticsNavigationEntry(stringResource(R.string.statistics_profile_slot), "", inSettings) {
                onOpen(StatisticsPanelDestination(StatisticsPanelSection.PROFILE))
            }
            StatisticsNavigationEntry(stringResource(R.string.statistics_layout_title), "", inSettings) {
                onOpen(StatisticsPanelDestination(StatisticsPanelSection.LAYOUT))
            }
            val groups = listOf(
                R.string.statistics_group_playback to setOf(StatisticsCardKind.FPS, StatisticsCardKind.DROPS, StatisticsCardKind.NERDS),
                R.string.statistics_group_game to setOf(StatisticsCardKind.GAME, StatisticsCardKind.PACING, StatisticsCardKind.TRANSPORT),
                R.string.statistics_group_system to setOf(StatisticsCardKind.HARDWARE, StatisticsCardKind.CORES, StatisticsCardKind.THREADS),
            )
            for ((label, group) in groups) {
                val visible = kinds.filter { it in group }
                if (visible.isEmpty()) continue
                if (inSettings) SettingsSectionHeader(stringResource(label))
                else RightPanelSectionTitle(stringResource(label))
                for (kind in visible) {
                    StatisticsNavigationEntry(stringResource(kind.title), statisticsCardStatus(prefs, session, kind), inSettings) {
                        onOpen(StatisticsPanelDestination(StatisticsPanelSection.CARD, kind))
                    }
                }
            }
        }
        StatisticsPanelSection.PROFILE -> StatisticsProfileControls(prefs, inSettings)
        StatisticsPanelSection.LAYOUT -> {
            StatisticsCombinedControl(prefs, inSettings)
            com.ambient.tv.ui.performance.StatisticsOpacityControl(prefs, inSettings)
        }
        StatisticsPanelSection.CARD, StatisticsPanelSection.GRAPHS, StatisticsPanelSection.METRICS -> {
            val kind = page.kind ?: return
            if (kind !in kinds) return
            val subpage = page.section != StatisticsPanelSection.CARD
            val configured = statisticsCardConfigured(prefs, session, kind, inSettings)
            val canShow = !subpage || (configured &&
                (page.section != StatisticsPanelSection.METRICS || prefs.statisticsCardLevel(kind.key) == 4))
            if (!canShow) {
                LaunchedEffect(page) { onUnavailable?.invoke() }
                return
            }
            if (page.section == StatisticsPanelSection.GRAPHS) {
                StatisticsCardGraphs(prefs, session, kind, inSettings)
                return
            }
            if (page.section == StatisticsPanelSection.METRICS) {
                StatisticsCardDetailControl(prefs, kind, inSettings, metricsOnly = true)
                return
            }
            val openMetrics = { onOpen(page.child(StatisticsPanelSection.METRICS)) }
            val openGraphs = { onOpen(page.child(StatisticsPanelSection.GRAPHS)) }
            if (kind == StatisticsCardKind.HARDWARE) {
                PerformanceOsdControls(inSettings = inSettings, onShowNow = onShowNow,
                    onOpenMetrics = openMetrics, onOpenGraphs = openGraphs)
                return
            }
            val enabled = when (kind) {
                StatisticsCardKind.FPS -> session?.let {
                    PlayerPanelEntry(Icons.Filled.Speed, stringResource(R.string.statistics_activation_title),
                        statisticsCardStatus(prefs, it, kind), { it.showFpsOverlay = !it.showFpsOverlay })
                    it.showFpsOverlay
                } ?: inSettings
                StatisticsCardKind.NERDS -> session?.let {
                    PlayerPanelEntry(Icons.Filled.Info, stringResource(R.string.statistics_activation_title),
                        statisticsCardStatus(prefs, it, kind), { it.performanceHint = !it.performanceHint })
                    it.performanceHint
                } ?: inSettings
                StatisticsCardKind.DROPS -> {
                    session?.let {
                        PlayerPanelEntry(Icons.AutoMirrored.Filled.ShowChart, stringResource(R.string.statistics_activation_title),
                            statisticsCardStatus(prefs, it, kind), { it.showFrameDropOverlay = !it.showFrameDropOverlay })
                    }
                    true // Automatic is an active, independently configurable mode.
                }
                StatisticsCardKind.GAME -> {
                    GameCorePerformanceControls(activationOnly = true, inSettings = inSettings)
                    prefs.statisticsCardEnabled(kind.key, prefs.gameFrameDiagnosticsMode != 0 || prefs.performanceOsdMode != 0)
                }
                else -> {
                    StatisticsAuxiliaryCardControls(prefs, kind, inSettings, activationOnly = true)
                    statisticsAuxiliaryEnabled(prefs, kind)
                }
            }
            if (enabled) {
                StatisticsCardPositionControl(prefs, kind, inSettings)
                StatisticsCardDetailControl(prefs, kind, inSettings, onOpenMetrics = openMetrics)
                if (kind != StatisticsCardKind.MOONLIGHT) {
                    StatisticsNavigationEntry(stringResource(R.string.statistics_graphs_title), "", inSettings, openGraphs)
                }
            }
        }
    }
}

@Composable
private fun StatisticsCardGraphs(prefs: AppPreferences, session: AudioSession?, kind: StatisticsCardKind, inSettings: Boolean) {
    when (kind) {
        StatisticsCardKind.HARDWARE -> HardwareStatisticsGraphControls(prefs, inSettings)
        StatisticsCardKind.DROPS -> {
            if (session != null) {
                PlayerDropUpSelector(
                    icon = Icons.AutoMirrored.Filled.ShowChart,
                    label = stringResource(R.string.player_frame_drop_presentation),
                    value = stringResource(if (session.showFrameDropHistory) R.string.player_frame_drop_with_history else R.string.player_frame_drop_compact),
                    options = listOf("compact" to stringResource(R.string.player_frame_drop_compact),
                        "history" to stringResource(R.string.player_frame_drop_with_history)),
                    selectedKey = if (session.showFrameDropHistory) "history" else "compact",
                    onSelected = { key -> session.showFrameDropHistory = key == "history" },
                )
            } else {
                StatisticsOptionSelect(inSettings, stringResource(R.string.player_frame_drop_presentation),
                    if (prefs.frameDropOverlayHistory) "history" else "compact",
                    listOf("compact" to stringResource(R.string.player_frame_drop_compact),
                        "history" to stringResource(R.string.player_frame_drop_with_history))) {
                    prefs.frameDropOverlayHistory = it == "history"
                }
            }
            StatisticsIntervalControl(prefs, kind, inSettings, fallback = 1000L)
            StatisticsGraphControls(prefs, kind, statisticsDropGraphOptions(), setOf("drops"), inSettings,
                fallback = if (session?.showFrameDropHistory ?: prefs.frameDropOverlayHistory) 1 else 0)
        }
        StatisticsCardKind.GAME, StatisticsCardKind.PACING -> {
            StatisticsIntervalControl(prefs, kind, inSettings)
            StatisticsGraphControls(prefs, kind, statisticsGameGraphOptions(kind),
                if (kind == StatisticsCardKind.GAME) setOf("deficit") else setOf("late"), inSettings,
                fallback = when (prefs.gameFrameDiagnosticsMode) { 1 -> 4; 2 -> 3; else -> 0 })
        }
        else -> StatisticsAdditionalGraphControls(prefs, kind, inSettings)
    }
}
