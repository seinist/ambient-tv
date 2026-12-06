package com.ambient.tv.ui.player

import android.os.SystemClock
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.ambient.tv.R
import com.ambient.tv.data.local.AppPreferences
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.util.Locale

/** Values are native numeric observations, never parsed from translated labels. */
internal data class StatisticsGraphValue(
    val id: String,
    val group: String = id,
    val title: String,
    val unit: String,
    val value: Double?,
    val issue: Boolean = false,
    val estimated: Boolean = false,
)
internal data class StatisticsGraphSeries(val value: StatisticsGraphValue, val points: List<FrameDropHistoryPoint>)

internal fun appendStatisticsGraphSamples(
    old: Map<String, StatisticsGraphSeries>,
    values: List<StatisticsGraphValue>,
    now: Long,
): Map<String, StatisticsGraphSeries> {
    val current = values.associateBy { it.id }
    // Old identities age out, and unavailable observations are gaps rather than zeroes.
    return (current.keys + old.keys).take(256).mapNotNull { id ->
        val value = current[id] ?: old[id]?.value?.copy(value = null, issue = false) ?: return@mapNotNull null
        val earlier = old[id]?.takeIf { it.value.unit == value.unit && it.value.title == value.title }
            ?.points.orEmpty()
        val point = FrameDropHistoryPoint(now, value.value?.takeIf { it.isFinite() && it >= 0.0 }, value.estimated)
        val points = appendBoundedFrameHistory(earlier, point, replaceAtSameTime = true)
        if (id !in current && points.none { it.percent != null }) null else id to StatisticsGraphSeries(value, points)
    }.toMap()
}

@Composable
internal fun rememberStatisticsGraphSeries(
    prefs: AppPreferences, kind: StatisticsCardKind, owner: Any?,
    active: Boolean = true,
    values: @Composable () -> List<StatisticsGraphValue>,
): List<StatisticsGraphSeries> {
    val mode = prefs.statisticsGraphMode(kind.key, 0)
    // A disabled graph needs neither numeric projections nor a lifecycle observer/job.
    // Leaving this branch disposes its old history and collector.
    if (mode == 0) return emptyList()
    val interval = prefs.statisticsCardInterval(kind.key, 1000L)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateFlow.collectAsState()
    val eligible = values().filter { mode >= 3 || prefs.statisticsGraphSelected(kind.key, it.group, it.group == statisticsAdditionalGraphDefault(kind)) }
        .let { candidates -> if (mode == 1) candidates.filter { it.value?.let { v -> v.isFinite() && v >= 0.0 } == true }.take(1) else candidates }
    val observed by rememberUpdatedState(eligible)
    var history by remember(owner, kind, mode, interval) { mutableStateOf<Map<String, StatisticsGraphSeries>>(emptyMap()) }
    LaunchedEffect(owner, kind, mode, interval, active, lifecycleState) {
        if (!active || !lifecycleState.isAtLeast(Lifecycle.State.RESUMED)) {
            // Retain the last real sample during a paused game drawer; insert a gap on resume.
            if (active) history = appendStatisticsGraphSamples(history, emptyList(), SystemClock.elapsedRealtime())
            return@LaunchedEffect
        }
        while (isActive) {
            history = appendStatisticsGraphSamples(history, observed, SystemClock.elapsedRealtime())
            delay(interval)
        }
    }
    val available = history.values.filter { series ->
        series.value.value?.let { it.isFinite() && it >= 0.0 } == true && series.points.any { it.percent != null } &&
            (mode >= 3 || prefs.statisticsGraphSelected(kind.key, series.value.group, series.value.group == statisticsAdditionalGraphDefault(kind)))
    }
    val shown = when (mode) {
        1 -> available.filter { it.value.id == eligible.firstOrNull()?.id }.take(1)
        2, 3 -> available
        4 -> available.filter { it.value.issue }
        else -> emptyList()
    }
    return shown
}

@Composable
internal fun StatisticsAdditionalGraphs(series: List<StatisticsGraphSeries>, kind: StatisticsCardKind, placement: StatisticsCardPlacement) {
    for (graph in series) key(graph.value.id) {
        StatisticsGraphPageBox(Modifier.width(minOf(240.dp, placement.maxWidth))) {
            PlaybackFrameDropHistory(graph.points, Locale.getDefault(), graph.value.title,
                utilization = graph.value.unit == "%", card = kind,
                numericUnit = graph.value.unit.takeUnless { it == "%" })
        }
    }
}

internal fun statisticsAdditionalGraphDefault(kind: StatisticsCardKind): String = when (kind) {
    StatisticsCardKind.FPS -> "output"
    StatisticsCardKind.NERDS -> "videoBitrate"
    StatisticsCardKind.TRANSPORT -> "bridge"
    StatisticsCardKind.CORES -> "coreUsage"
    StatisticsCardKind.THREADS -> "threadUsage"
    else -> ""
}

@Composable
internal fun StatisticsAdditionalGraphControls(prefs: AppPreferences, kind: StatisticsCardKind, inSettings: Boolean = false) {
    val choices = when (kind) {
        StatisticsCardKind.FPS -> listOf("output" to R.string.statistics_graph_reported_fps, "source" to R.string.performance_media_source_fps,
            "refresh" to R.string.player_nerd_display_refresh, "svp" to R.string.statistics_graph_svp_fps)
        StatisticsCardKind.NERDS -> listOf("videoBitrate" to R.string.player_nerd_video_bitrate, "audioBitrate" to R.string.player_nerd_audio_bitrate,
            "networkThroughput" to R.string.player_nerd_network_throughput, "cacheSpeed" to R.string.player_nerd_cache_speed,
            "inputRead" to R.string.statistics_graph_input_total, "bufferHealth" to R.string.player_nerd_buffer_health,
            "avSync" to R.string.statistics_graph_av_offset)
        StatisticsCardKind.TRANSPORT -> listOf("bridge" to R.string.statistics_graph_bridge_frame, "gles" to R.string.statistics_gles_draws)
        StatisticsCardKind.CORES -> listOf("coreUsage" to R.string.statistics_core_usage, "coreClock" to R.string.statistics_core_clock)
        StatisticsCardKind.THREADS -> listOf("threadUsage" to R.string.statistics_graph_thread_usage, "threadCount" to R.string.statistics_graph_thread_count)
        else -> emptyList()
    }
    if (choices.isEmpty()) return
    StatisticsIntervalControl(prefs, kind, inSettings, fallback = 1000L)
    StatisticsGraphControls(prefs, kind, choices.map { (id, label) -> id to stringResource(label) },
        setOf(statisticsAdditionalGraphDefault(kind)), inSettings)
}
