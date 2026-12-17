package com.ambient.tv.ui.player

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Tune
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.ambient.tv.R
import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.ui.common.PlayerDropUpSelector
import com.ambient.tv.ui.common.PlayerPanelEntry
import com.ambient.tv.ui.common.TvSettingRow
import com.ambient.tv.ui.settings.SettingsSelect
import com.ambient.tv.ui.settings.SettingsSelectOption

internal data class StatisticsMetric(val id: String, @StringRes val title: Int, val minimum: Int)
private fun buildStatisticsMetrics(kind: StatisticsCardKind): List<StatisticsMetric> = when (kind) {
    StatisticsCardKind.MOONLIGHT -> listOf(
        StatisticsMetric("callback", R.string.statistics_stream_callback, 0),
        StatisticsMetric("released", R.string.statistics_stream_released, 0),
        StatisticsMetric("rtt", R.string.statistics_stream_rtt, 0),
        StatisticsMetric("target", R.string.statistics_stream_target, 1),
        StatisticsMetric("received", R.string.statistics_stream_received, 1),
        StatisticsMetric("networkGap", R.string.statistics_stream_networkgap, 1),
        StatisticsMetric("inputRejected", R.string.statistics_stream_inputrejected, 1),
        StatisticsMetric("discarded", R.string.statistics_stream_discarded, 1),
        StatisticsMetric("discardRatio", R.string.statistics_stream_discardratio, 1),
        StatisticsMetric("rttVariance", R.string.statistics_stream_rttvariance, 1),
        StatisticsMetric("underruns", R.string.statistics_stream_underruns, 1),
        StatisticsMetric("cadenceDeficit", R.string.statistics_stream_cadencedeficit, 1),
        StatisticsMetric("decoder", R.string.statistics_stream_decoder, 2),
        StatisticsMetric("inputPath", R.string.statistics_stream_inputpath, 2),
        StatisticsMetric("assembly", R.string.statistics_stream_assembly, 2),
        StatisticsMetric("release", R.string.statistics_stream_release, 2),
        StatisticsMetric("presentation", R.string.statistics_stream_presentation, 2),
        StatisticsMetric("dispatch", R.string.statistics_stream_dispatch, 2),
        StatisticsMetric("videoQueue", R.string.statistics_stream_videoqueue, 2),
        StatisticsMetric("inputQueue", R.string.statistics_stream_inputqueue, 2),
        StatisticsMetric("audioQueue", R.string.statistics_stream_audioqueue, 2),
    )
    StatisticsCardKind.FPS -> listOf(
        StatisticsMetric("output", R.string.performance_media_output_fps, 0),
        StatisticsMetric("refresh", R.string.player_nerd_display_refresh, 0),
        StatisticsMetric("video", R.string.statistics_video_resolution, 1),
        StatisticsMetric("display", R.string.statistics_display_resolution, 1),
        StatisticsMetric("source", R.string.performance_media_source_fps, 1),
        StatisticsMetric("cadence", R.string.player_cadence, 2),
        StatisticsMetric("svp", R.string.player_nerd_frame_interpolation, 2),
    )
    StatisticsCardKind.NERDS -> listOf(
        StatisticsMetric("video", R.string.player_nerd_section_video, 0),
        StatisticsMetric("audio", R.string.player_nerd_section_audio, 0),
        StatisticsMetric("backend", R.string.player_nerd_backend, 0),
        StatisticsMetric("hdr", R.string.player_nerd_hdr, 0),
        StatisticsMetric("streamMode", R.string.player_stream_mode, 1),
        StatisticsMetric("videoBitrate", R.string.player_nerd_video_bitrate, 1),
        StatisticsMetric("audioBitrate", R.string.player_nerd_audio_bitrate, 1),
        StatisticsMetric("fps", R.string.player_nerd_fps, 1),
        StatisticsMetric("hardwareDecode", R.string.player_nerd_hardware_decode, 1),
        StatisticsMetric("audioOutput", R.string.player_info_audio_output, 1),
        StatisticsMetric("bitstream", R.string.player_nerd_bitstream, 1),
        StatisticsMetric("bufferHealth", R.string.player_nerd_buffer_health, 1),
        StatisticsMetric("displayRefresh", R.string.player_nerd_display_refresh, 1),
        StatisticsMetric("cadence", R.string.player_cadence, 2),
        StatisticsMetric("videoDecoder", R.string.player_nerd_video_decoder, 2),
        StatisticsMetric("audioDecoder", R.string.player_nerd_audio_decoder, 2),
        StatisticsMetric("surface", R.string.player_nerd_surface, 2),
        StatisticsMetric("ao", R.string.player_nerd_ao, 2),
        StatisticsMetric("vo", R.string.player_nerd_vo, 2),
        StatisticsMetric("avSync", R.string.player_nerd_av_sync, 2),
        StatisticsMetric("networkThroughput", R.string.player_nerd_network_throughput, 2),
        StatisticsMetric("cacheSpeed", R.string.player_nerd_cache_speed, 2),
        StatisticsMetric("inputRead", R.string.player_nerd_input_read, 2),
        StatisticsMetric("videoFilters", R.string.player_nerd_video_filters, 2),
        StatisticsMetric("deinterlacer", R.string.player_nerd_deinterlacer, 2),
        StatisticsMetric("upscaler", R.string.player_nerd_upscaler, 2),
        StatisticsMetric("frameInterpolation", R.string.player_nerd_frame_interpolation, 2),
        StatisticsMetric("picture", R.string.player_scaling_mode, 2),
        StatisticsMetric("speed", R.string.player_speed, 2),
        StatisticsMetric("profile", R.string.audio_profile, 2),
        StatisticsMetric("delay", R.string.audio_delay, 2),
        StatisticsMetric("sound", R.string.player_nerd_sound_processing, 2),
        StatisticsMetric("audioRoute", R.string.audio_route_output, 2),
        StatisticsMetric("audioConversion", R.string.audio_conversion_location, 2),
        StatisticsMetric("renderedFrames", R.string.player_nerd_rendered_frames, 3),
        StatisticsMetric("droppedFrames", R.string.player_nerd_dropped_frames, 3),
        StatisticsMetric("skippedFrames", R.string.player_nerd_skipped_frames, 3),
        StatisticsMetric("lostFrames", R.string.player_nerd_lost_frames, 3),
        StatisticsMetric("displayedFrames", R.string.player_nerd_displayed_frames, 3),
        StatisticsMetric("decoderDrops", R.string.player_nerd_decoder_drops, 3),
        StatisticsMetric("audioUnderruns", R.string.player_nerd_audio_underruns, 3),
        StatisticsMetric("lostAudioBuffers", R.string.player_nerd_lost_audio_buffers, 3),
        StatisticsMetric("playedAudioBuffers", R.string.player_nerd_played_audio_buffers, 3),
        StatisticsMetric("fallback", R.string.statistics_fallback, 3),
        StatisticsMetric("decoderStatus", R.string.statistics_decoder_status, 3),
    )
    StatisticsCardKind.DROPS -> listOf(
        StatisticsMetric("summary", R.string.player_frame_drop_overlay, 0),
        StatisticsMetric("output", R.string.performance_media_output_fps, 1),
        StatisticsMetric("target", R.string.performance_media_target_fps, 1),
        StatisticsMetric("deficit", R.string.statistics_frame_deficit, 1),
        StatisticsMetric("counter", R.string.statistics_counter_drops, 2),
        StatisticsMetric("droppedRate", R.string.statistics_dropped_rate, 2),
        StatisticsMetric("dropped", R.string.player_nerd_dropped_frames, 3),
        StatisticsMetric("rendered", R.string.player_nerd_rendered_frames, 3),
        // Optional (full detail or custom): the processing chain and its changes in the graph.
        StatisticsMetric("processing", R.string.statistics_active_processing, 3),
        StatisticsMetric("markers", R.string.statistics_graph_markers, 3),
    )
    StatisticsCardKind.GAME -> listOf(
        StatisticsMetric("fps", R.string.statistics_core_fps, 0),
        StatisticsMetric("deficit", R.string.statistics_frame_deficit, 0),
        StatisticsMetric("speed", R.string.statistics_emulation_speed, 1),
        StatisticsMetric("work", R.string.statistics_core_work, 1),
        StatisticsMetric("interval", R.string.statistics_frame_interval, 2),
        StatisticsMetric("low", R.string.statistics_low_fps, 2),
        StatisticsMetric("p99", R.string.statistics_p99, 3),
        StatisticsMetric("audioFormat", R.string.game_audio_format_metric, 2),
        StatisticsMetric("audioQueue", R.string.game_audio_queue_metric, 2),
        StatisticsMetric("audioDrops", R.string.game_audio_drops_metric, 3),
        StatisticsMetric("audioTiming", R.string.game_audio_timing_metric, 3),
    )
    StatisticsCardKind.PACING -> listOf(
        StatisticsMetric("accepted", R.string.statistics_wsi_accepted, 1),
        StatisticsMetric("rejected", R.string.statistics_wsi_rejected, 3),
        StatisticsMetric("acquire", R.string.statistics_wsi_acquire, 3),
        StatisticsMetric("late", R.string.statistics_pacing_late, 0),
        StatisticsMetric("deadlines", R.string.statistics_pacing_deadlines, 3),
    )
    StatisticsCardKind.TRANSPORT -> listOf(
        StatisticsMetric("transport", R.string.statistics_transport, 0),
        StatisticsMetric("bridge", R.string.statistics_bridge_copies, 1),
        StatisticsMetric("gles", R.string.statistics_gles_draws, 3),
    )
    StatisticsCardKind.HARDWARE -> listOf(
        StatisticsMetric("appCpu", R.string.performance_osd_app_cpu, 0),
        StatisticsMetric("appRam", R.string.performance_osd_app_ram, 0),
        StatisticsMetric("systemCpu", R.string.performance_osd_system_cpu, 1),
        StatisticsMetric("gpu", R.string.statistics_gpu_usage, 1),
        StatisticsMetric("ram", R.string.performance_osd_system_ram, 1),
        StatisticsMetric("thermal", R.string.performance_osd_thermal, 1),
        StatisticsMetric("gpuClock", R.string.performance_osd_gpu_clock, 2),
        StatisticsMetric("output", R.string.performance_media_output_fps, 0),
        StatisticsMetric("target", R.string.performance_media_target_fps, 1),
        StatisticsMetric("dropped", R.string.performance_media_dropped, 1),
        StatisticsMetric("buffer", R.string.performance_media_buffer, 1),
        StatisticsMetric("svp", R.string.performance_media_svp, 1),
        StatisticsMetric("renderGpu", R.string.performance_media_render_gpu, 1),
        StatisticsMetric("audioCodec", R.string.player_audio, 2),
        StatisticsMetric("audioBitrate", R.string.player_nerd_audio_bitrate, 2),
        StatisticsMetric("decoder", R.string.performance_media_decoder, 2),
        StatisticsMetric("source", R.string.performance_media_source_fps, 2),
        StatisticsMetric("bandwidth", R.string.performance_media_bandwidth, 2),
        StatisticsMetric("cache", R.string.performance_media_cache_rate, 2),
        StatisticsMetric("underruns", R.string.performance_media_audio_underruns, 3),
        StatisticsMetric("lostAudio", R.string.performance_media_lost_audio, 3),
        StatisticsMetric("avSync", R.string.performance_media_av_sync, 2),
        StatisticsMetric("processing", R.string.performance_media_processing_offset, 3),
    )
    StatisticsCardKind.THREADS -> listOf(
        StatisticsMetric("threads", R.string.performance_osd_threads, 0),
    )
    StatisticsCardKind.CORES -> listOf(
        StatisticsMetric("coreUsage", R.string.statistics_core_usage, 0),
        StatisticsMetric("coreClock", R.string.statistics_core_clock, 1),
        StatisticsMetric("coreMax", R.string.statistics_core_max, 2),
    )
}

internal class StatisticsCardSelection(
    val level: Int,
    metrics: List<StatisticsMetric>,
    custom: Set<String>?,
) {
    private val visibility = HashMap<String, Boolean>(metrics.size)
    val collectionLevel: Int
    val hasMetrics: Boolean

    init {
        var maximum: Int? = null
        for (spec in metrics) {
            // Preserve first-spec precedence even for duplicate IDs, and compute the
            // collection level using every matching spec, just as the old filter did.
            val shown = visibility.getOrPut(spec.id) {
                if (level == 4) custom?.contains(spec.id) ?: (spec.minimum <= 1)
                else spec.minimum <= level
            }
            if (shown) {
                val minimum = spec.minimum.coerceAtMost(2)
                maximum = maximum?.let { maxOf(it, minimum) } ?: minimum
            }
        }
        collectionLevel = maximum ?: 0
        hasMetrics = maximum != null
    }

    fun shows(id: String): Boolean = visibility[id] ?: (level == 3)
}

private class StatisticsCatalog(kind: StatisticsCardKind) {
    val metrics: List<StatisticsMetric> = java.util.Collections.unmodifiableList(buildStatisticsMetrics(kind))
    private val presets = Array(5) { level -> lazy { StatisticsCardSelection(level, metrics, null) } }
    @Volatile private var lastCustom: Pair<Set<String>, StatisticsCardSelection>? = null

    fun selection(level: Int, custom: Set<String>?): StatisticsCardSelection {
        if (level != 4 || custom == null) {
            return presets.getOrNull(level)?.value ?: StatisticsCardSelection(level, metrics, null)
        }
        // At most one immutable custom selection per card. Never retain oversized or
        // externally supplied mutable sets in the process-wide cache.
        lastCustom?.let { (ids, selection) -> if (ids == custom) return selection }
        if (custom.size > metrics.size) return StatisticsCardSelection(level, metrics, custom)
        val ids = custom.toSet()
        val selection = StatisticsCardSelection(level, metrics, ids)
        lastCustom = ids to selection
        return selection
    }
}

private val statisticsCatalogs = StatisticsCardKind.entries.map { kind -> lazy { StatisticsCatalog(kind) } }
internal fun statisticsMetrics(kind: StatisticsCardKind): List<StatisticsMetric> = statisticsCatalogs[kind.ordinal].value.metrics
internal fun statisticsCardSelection(kind: StatisticsCardKind, level: Int, custom: Set<String>? = null): StatisticsCardSelection =
    statisticsCatalogs[kind.ordinal].value.selection(level, custom)

internal fun statisticsCardSelection(prefs: AppPreferences, kind: StatisticsCardKind): StatisticsCardSelection {
    val level = prefs.statisticsCardLevel(kind.key)
    return statisticsCardSelection(kind, level, if (level == 4) prefs.statisticsCardMetricIds(kind.key) else null)
}

@Composable
internal fun StatisticsCardDetailControl(
    prefs: AppPreferences, kind: StatisticsCardKind, inSettings: Boolean = false,
    onOpenMetrics: (() -> Unit)? = null, metricsOnly: Boolean = false,
) {
    val level = prefs.statisticsCardLevel(kind.key)
    val levels = listOf(R.string.performance_osd_compact, R.string.performance_osd_normal,
        R.string.performance_osd_detailed, R.string.statistics_detail_full, R.string.statistics_detail_custom)
    val options = levels.mapIndexed { i, label -> i.toString() to stringResource(label) }
    val label = stringResource(R.string.statistics_detail_for, stringResource(kind.title))
    val change: (String) -> Unit = { key -> key.toIntOrNull()?.let { prefs.setStatisticsCardLevel(kind.key, it) } }
    if (!metricsOnly) {
        if (inSettings) SettingsSelect(label = label, icon = Icons.Filled.Tune,
            options = options.map { (key, text) -> SettingsSelectOption(text, key == level.toString(), { change(key) }) })
        else PlayerDropUpSelector(icon = Icons.Filled.Tune, label = label,
            value = options.first { it.first == level.toString() }.second, options = options,
            selectedKey = level.toString(), onSelected = change)
    }
    if (level != 4) return
    if (!metricsOnly && onOpenMetrics != null) {
        StatisticsNavigationEntry(stringResource(R.string.statistics_metrics_title), "", inSettings, onOpenMetrics)
        return
    }
    val selection = statisticsCardSelection(prefs, kind)
    val specs = statisticsMetrics(kind)
    val selected = specs.filter { selection.shows(it.id) }.map { it.id }.toSet()
    for (spec in specs) {
        val checked = spec.id in selected
        val title = stringResource(spec.title)
        val toggle = { prefs.setStatisticsCardMetricIds(kind.key,
            if (checked) selected - spec.id else selected + spec.id) }
        if (inSettings) TvSettingRow(title = title, body = "", checked = checked, onCheckedChange = { toggle() })
        else PlayerPanelEntry(Icons.Filled.Tune, title,
            stringResource(if (checked) R.string.player_on else R.string.player_off), toggle)
    }
}

/** New cards can be enabled independently; missing settings follow the legacy overlay. */
internal fun statisticsAuxiliaryEnabled(prefs: AppPreferences, kind: StatisticsCardKind): Boolean {
    val legacy = when (kind) {
        StatisticsCardKind.MOONLIGHT -> prefs.performanceOsdMode != 0
        StatisticsCardKind.CORES -> prefs.performanceOsdMode != 0 && prefs.statisticsCardLevel("hardware") in 2..3
        StatisticsCardKind.THREADS -> prefs.performanceOsdMode != 0 && prefs.statisticsCardLevel("hardware") == 3
        StatisticsCardKind.PACING -> prefs.gameFrameDiagnosticsMode in 1..2 || prefs.performanceOsdMode != 0
        StatisticsCardKind.TRANSPORT -> prefs.performanceOsdMode != 0
        else -> false
    }
    return prefs.statisticsCardEnabled(kind.key, legacy)
}

@Composable
internal fun StatisticsAuxiliaryCardControls(
    prefs: AppPreferences, kind: StatisticsCardKind, inSettings: Boolean = false, activationOnly: Boolean = false,
) {
    val enabled = statisticsAuxiliaryEnabled(prefs, kind)
    val title = stringResource(if (activationOnly) R.string.statistics_activation_title else kind.title)
    val change = { prefs.setStatisticsCardEnabled(kind.key, !enabled) }
    if (inSettings) TvSettingRow(title = title, body = "", checked = enabled, onCheckedChange = { change() })
    else PlayerPanelEntry(Icons.Filled.Tune, title, stringResource(if (enabled) R.string.player_on else R.string.player_off), change)
    if (enabled && !activationOnly) {
        StatisticsCardPositionControl(prefs, kind, inSettings)
        StatisticsCardDetailControl(prefs, kind, inSettings)
        StatisticsAdditionalGraphControls(prefs, kind, inSettings)
        if (kind == StatisticsCardKind.PACING) StatisticsGraphControls(prefs, kind, statisticsGameGraphOptions(kind), setOf("late"), inSettings, if (prefs.gameFrameDiagnosticsMode == 2) 3 else if (prefs.gameFrameDiagnosticsMode == 1) 4 else 0)
    }
}

@Composable
internal fun StatisticsOptionSelect(inSettings: Boolean, label: String, selected: String,
    options: List<Pair<String, String>>, change: (String) -> Unit) {
    if (inSettings) SettingsSelect(label = label, icon = Icons.Filled.Tune,
        options = options.map { (key, title) -> SettingsSelectOption(title, key == selected, { change(key) }) })
    else PlayerDropUpSelector(icon = Icons.Filled.Tune, label = label,
        value = options.firstOrNull { it.first == selected }?.second ?: selected, options = options,
        selectedKey = selected, onSelected = change)
}

@Composable
internal fun StatisticsLayoutOptions(prefs: AppPreferences, kind: StatisticsCardKind, inSettings: Boolean) {
    val title = stringResource(kind.title)
    fun current(key: String, default: Int) = prefs.statisticsCardOption(kind.key, key, default).toString()
    StatisticsOptionSelect(inSettings, stringResource(R.string.statistics_offset_for, title), current("offset", 0),
        (-120..120 step 20).map { it.toString() to if (it == 0) "0 dp" else "%+d dp".format(it) }) {
        it.toIntOrNull()?.let { value -> prefs.setStatisticsCardOption(kind.key, "offset", value) }
    }
    StatisticsOptionSelect(inSettings, stringResource(R.string.statistics_priority_for, title), current("priority", kind.ordinal),
        (StatisticsCardKind.entries.indices).map { it.toString() to (it + 1).toString() }) {
        it.toIntOrNull()?.let { value -> prefs.setStatisticsCardOption(kind.key, "priority", value) }
    }
    val avoidance = listOf(R.string.statistics_avoid_auto, R.string.statistics_avoid_side)
    StatisticsOptionSelect(inSettings, stringResource(R.string.statistics_avoid_for, title), current("avoid", 0),
        avoidance.mapIndexed { i, label -> i.toString() to stringResource(label) }) {
        it.toIntOrNull()?.let { value -> prefs.setStatisticsCardOption(kind.key, "avoid", value) }
    }
    StatisticsOptionSelect(inSettings, stringResource(R.string.statistics_animation_for, title), current("animate", 1),
        listOf("0" to stringResource(R.string.player_off), "1" to stringResource(R.string.player_on))) {
        it.toIntOrNull()?.let { value -> prefs.setStatisticsCardOption(kind.key, "animate", value) }
    }
}

@Composable
internal fun StatisticsIntervalControl(prefs: AppPreferences, kind: StatisticsCardKind, inSettings: Boolean = false, fallback: Long = prefs.performanceOsdInterval) {
    StatisticsOptionSelect(inSettings, stringResource(R.string.statistics_interval_for, stringResource(kind.title)),
        prefs.statisticsCardInterval(kind.key, fallback).toString(),
        listOf(500L, 1000L, 2000L, 5000L).map { it.toString() to stringResource(R.string.performance_osd_interval_value, it / 1000.0) }) {
        it.toIntOrNull()?.let { value -> prefs.setStatisticsCardOption(kind.key, "interval", value) }
    }
}

@Composable
internal fun StatisticsProfileControls(prefs: AppPreferences, inSettings: Boolean = false) {
    val slotState = androidx.compose.runtime.remember { androidx.compose.runtime.mutableIntStateOf(1) }
    val slot = slotState.intValue
    StatisticsOptionSelect(inSettings, stringResource(R.string.statistics_profile_slot), slot.toString(),
        (1..3).map { it.toString() to stringResource(R.string.statistics_profile_number, it) }) { slotState.intValue = it.toIntOrNull() ?: 1 }
    val save = stringResource(R.string.statistics_profile_save)
    val load = stringResource(R.string.statistics_profile_load)
    if (inSettings) {
        SettingsSelect(label = stringResource(R.string.statistics_profile_action), icon = Icons.Filled.Tune,
            options = listOf(SettingsSelectOption(save, false, { prefs.saveStatisticsProfile(slot) })) +
                (if (prefs.hasStatisticsProfile(slot)) listOf(SettingsSelectOption(load, false, { prefs.loadStatisticsProfile(slot) })) else emptyList()))
    } else {
        com.ambient.tv.ui.common.PlayerPanelAction(Icons.Filled.Tune, save, onClick = { prefs.saveStatisticsProfile(slot) })
        if (prefs.hasStatisticsProfile(slot)) com.ambient.tv.ui.common.PlayerPanelAction(Icons.Filled.Tune, load, onClick = { prefs.loadStatisticsProfile(slot) })
    }
}

@Composable
internal fun StatisticsCombinedControl(prefs: AppPreferences, inSettings: Boolean) {
    StatisticsOptionSelect(inSettings, stringResource(R.string.statistics_card_display),
        if (prefs.statisticsCardsCombined) "1" else "0",
        listOf("0" to stringResource(R.string.statistics_cards_separate), "1" to stringResource(R.string.statistics_cards_combined))) {
        prefs.statisticsCardsCombined = it == "1"
    }
}

@Composable
internal fun StatisticsGraphModeControl(prefs: AppPreferences, kind: StatisticsCardKind, inSettings: Boolean = false, fallback: Int = 0,
    modes: List<Int> = listOf(0, 1, 2, 3, 4)) {
    val labels = listOf(R.string.player_off, R.string.statistics_graph_single, R.string.statistics_graph_multiple,
        R.string.statistics_position_auto, R.string.statistics_graph_issues)
    StatisticsOptionSelect(inSettings, stringResource(R.string.statistics_graph_for, stringResource(kind.title)),
        prefs.statisticsGraphMode(kind.key, fallback).toString(),
        modes.map { it.toString() to stringResource(labels[it]) }) {
        it.toIntOrNull()?.let { mode -> prefs.setStatisticsCardOption(kind.key, "graphMode", mode) }
    }
}

internal fun selectedStatisticsGraphs(mode: Int, available: List<String>, selected: Set<String>,
    automatic: Set<String>, issues: Set<String>): List<String> = when (mode) {
    0 -> emptyList()
    1 -> available.filter { it in selected }.take(1)
    2 -> available.filter { it in selected }
    3 -> available.filter { it in automatic }
    4 -> available.filter { it in issues }
    else -> emptyList()
}

@Composable
internal fun StatisticsGraphControls(prefs: AppPreferences, kind: StatisticsCardKind, options: List<Pair<String, String>>,
    defaults: Set<String>, inSettings: Boolean = false, fallback: Int = 0) {
    if (options.isEmpty()) return
    StatisticsGraphModeControl(prefs, kind, inSettings, fallback,
        modes = if (options.size == 1) listOf(0, 1, 4) else listOf(0, 1, 2, 3, 4))
    val mode = prefs.statisticsGraphMode(kind.key, fallback)
    val selected = options.filter { prefs.statisticsGraphSelected(kind.key, it.first, it.first in defaults) }.map { it.first }.toSet()
    if (mode == 1 && options.size > 1) {
        StatisticsOptionSelect(inSettings, stringResource(R.string.performance_graph_metric),
            options.firstOrNull { it.first in selected }?.first ?: options.first().first, options) { value ->
            options.forEach { (key, _) -> prefs.setStatisticsCardOption(kind.key, "graph_$key", if (key == value) 1 else 0) }
        }
    } else if (mode == 2) {
        for ((key, title) in options) {
            val checked = key in selected
            val toggle = { prefs.setStatisticsCardOption(kind.key, "graph_$key", if (checked) 0 else 1) }
            if (inSettings) TvSettingRow(title = title, body = "", checked = checked, onCheckedChange = { toggle() })
            else PlayerPanelEntry(Icons.Filled.Tune, title, stringResource(if (checked) R.string.player_on else R.string.player_off), toggle)
        }
    }
    if (mode != 0) com.ambient.tv.ui.performance.PerformanceHistoryControls(prefs, inSettings, kind)
}

@Composable
internal fun statisticsGameGraphOptions(kind: StatisticsCardKind): List<Pair<String, String>> = when (kind) {
    StatisticsCardKind.GAME -> listOf("deficit" to stringResource(R.string.statistics_frame_deficit),
        "interval" to stringResource(R.string.game_frame_interval_history))
    StatisticsCardKind.PACING -> listOf("late" to stringResource(R.string.game_frame_pacing_history),
        "wsi" to stringResource(R.string.game_frame_wsi_failure_history))
    else -> emptyList()
}

@Composable
internal fun statisticsDropGraphOptions(): List<Pair<String, String>> = listOf(
    "drops" to stringResource(R.string.statistics_counter_drops),
    "deficit" to stringResource(R.string.statistics_frame_deficit),
)
