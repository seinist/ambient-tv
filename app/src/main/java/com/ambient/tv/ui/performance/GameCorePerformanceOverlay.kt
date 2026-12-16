package com.ambient.tv.ui.performance

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Speed
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import com.ambient.tv.R
import com.ambient.tv.ui.games.GameFrameTransportTelemetry
import com.ambient.tv.ui.common.PlayerDropUpSelector
import com.ambient.tv.ui.player.PlaybackFrameDropHistory
import com.ambient.tv.ui.player.videoImagePreferences
import com.ambient.tv.ui.player.statisticsCardSurface
import com.ambient.tv.ui.player.StatisticsCardKind
import com.ambient.tv.ui.player.rememberStatisticsCardPlacement
import com.ambient.tv.ui.player.statisticsCardSelection
import com.ambient.tv.ui.player.StatisticsCardTitle
import com.ambient.tv.ui.player.StatisticsPagedColumn
import com.ambient.tv.ui.player.StatisticsGraphValue
import com.ambient.tv.ui.player.rememberStatisticsGraphSeries
import com.ambient.tv.ui.player.StatisticsAdditionalGraphs
import com.ambient.tv.ui.player.StatisticsGraphControls
import com.ambient.tv.ui.player.statisticsGameGraphOptions
import com.ambient.tv.ui.player.selectedStatisticsGraphs
import com.ambient.tv.util.runBestEffort
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.util.Locale

internal data class GameCoreCounter(val timeMs: Long, val frames: Long, val workNs: Long, val target: Double,
    val intervalCount: Long? = null, val intervalSumNs: Long? = null,
    val glesDraws: Long? = null, val wsiAccepted: Long? = null, val wsiRejected: Long? = null,
    val wsiAcquireUnavailable: Long? = null,
    val pacingChecks: Long? = null, val pacingLateChecks: Long? = null, val pacingElapsedDeadlines: Long? = null)
internal data class GameCoreSample(val fps: Double, val target: Double, val workMs: Double?,
    val intervalMs: Double? = null, val glesDrawsPerSecond: Double? = null,
    val wsiAcceptedPerSecond: Double? = null, val wsiRejected: Long? = null, val wsiAcquireUnavailable: Long? = null,
    val wsiAttemptCount: Long? = null, val pacingChecks: Long? = null,
    val pacingLateChecks: Long? = null, val pacingElapsedDeadlines: Long? = null) {
    val deficit get() = ((target - fps) * 100.0 / target).coerceIn(0.0, 100.0)
    val emulationSpeedPercent get() = fps * 100.0 / target
    val pacingLatePercent get() = wsiSubmissionFailurePercent(pacingChecks, pacingLateChecks)
    val wsiFailurePercent: Double? get() {
        val rejected = wsiRejected ?: return null
        return wsiSubmissionFailurePercent(wsiAttemptCount, rejected)
    }
}
/** One diagnostics line with the measured core cadence and the frame transport. */
internal fun gamePerformanceLogLine(sample: GameCoreSample, transport: com.ambient.tv.ui.games.GameFrameTransportSnapshot): String {
    fun f(value: Double?) = value?.let { String.format(java.util.Locale.ROOT, "%.1f", it) } ?: "-"
    return "Game performance fps=${f(sample.fps)} target=${f(sample.target)} speed=${f(sample.emulationSpeedPercent)}%" +
        " core_ms=${f(sample.workMs)} interval_ms=${f(sample.intervalMs)} gles_draws_s=${f(sample.glesDrawsPerSecond)}" +
        " wsi_fail=${f(sample.wsiFailurePercent)}% pacing_late=${f(sample.pacingLatePercent)}%" +
        " vulkan_copies=${transport.vulkanBridgeCopies ?: "-"} direct_native=${transport.directNativeSource} software_path=${transport.softwarePath}"
}

internal fun wsiSubmissionFailurePercent(attempts: Long?, rejected: Long?): Double? =
    if (attempts == null || rejected == null || attempts <= 0 || rejected !in 0L..attempts) null
    else rejected * 100.0 / attempts

internal fun gameCoreSample(previous: GameCoreCounter?, current: GameCoreCounter, maxElapsedMs: Long = 2500L): GameCoreSample? {
    if (previous == null || !previous.target.isFinite() || !current.target.isFinite() || current.target !in 1.0..240.0 ||
        kotlin.math.abs(previous.target - current.target) > current.target * 0.005) return null
    val time = current.timeMs - previous.timeMs
    val frames = current.frames - previous.frames
    val work = current.workNs - previous.workNs
    if (time !in 500L..maxElapsedMs.coerceIn(2500L, 6000L) || frames < 0 || work < 0) return null
    fun delta(old: Long?, new: Long?): Long? = if (old != null && new != null && old >= 0 && new >= old) new - old else null
    val intervals = delta(previous.intervalCount, current.intervalCount)
    val sum = delta(previous.intervalSumNs, current.intervalSumNs)
    val interval = if (intervals != null && intervals > 0 && sum != null && sum > 0) sum.toDouble() / intervals / 1000000.0 else null
    val gles = delta(previous.glesDraws, current.glesDraws)
    val accepted = delta(previous.wsiAccepted, current.wsiAccepted)
    val rejected = delta(previous.wsiRejected, current.wsiRejected)
    val unavailable = delta(previous.wsiAcquireUnavailable, current.wsiAcquireUnavailable)
    val hasWsi = (accepted ?: 0L) + (rejected ?: 0L) + (unavailable ?: 0L) > 0
    return GameCoreSample(frames * 1000.0 / time, current.target,
        if (frames > 0) work / frames / 1000000.0 else null, interval,
        gles?.takeIf { it > 0 }?.let { it * 1000.0 / time },
        accepted?.takeIf { hasWsi }?.let { it * 1000.0 / time },
        rejected?.takeIf { hasWsi }, unavailable?.takeIf { hasWsi },
        if (accepted != null && rejected != null) accepted + rejected else null,
        delta(previous.pacingChecks, current.pacingChecks),
        delta(previous.pacingLateChecks, current.pacingLateChecks),
        delta(previous.pacingElapsedDeadlines, current.pacingElapsedDeadlines))
}

@Composable
internal fun GameCorePerformanceControls(activationOnly: Boolean = false, inSettings: Boolean = false) {
    val context = LocalContext.current
    val prefs = remember(context) { videoImagePreferences(context) }
    val labels = listOf(R.string.player_off, R.string.game_frame_auto, R.string.game_frame_always, R.string.game_frame_counter)
    com.ambient.tv.ui.player.StatisticsOptionSelect(inSettings, stringResource(R.string.game_frame_diagnostics),
        prefs.gameFrameDiagnosticsMode.toString(), labels.mapIndexed { i, label -> i.toString() to stringResource(label) }) {
        it.toIntOrNull()?.let { value -> prefs.gameFrameDiagnosticsMode = value; prefs.setStatisticsCardEnabled("game", value != 0) }
    }
    if (!activationOnly && prefs.gameFrameDiagnosticsMode != 0) StatisticsGraphControls(prefs, StatisticsCardKind.GAME,
        statisticsGameGraphOptions(StatisticsCardKind.GAME), setOf("deficit"), inSettings, fallback = when(prefs.gameFrameDiagnosticsMode) { 1 -> 4; 2 -> 3; else -> 0 })
    if (!activationOnly && prefs.gameFrameDiagnosticsMode != 0) com.ambient.tv.ui.player.StatisticsIntervalControl(prefs, StatisticsCardKind.GAME, inSettings)
}

/** Counts completed core runs, not EGL swaps or display presents. Pause/seek/FF invalidate the window. */
@Composable
internal fun BoxScope.GameCorePerformanceOverlay(
    running: Boolean, sessionKey: Any, avoidBottom: Boolean = false, drawerOpen: Boolean = false,
    rateBadgeRequested: Boolean = false, onRateSample: (Double?) -> Unit = {},
) {
    val context = LocalContext.current
    val prefs = remember(context) { videoImagePreferences(context) }
    val mode = prefs.gameFrameDiagnosticsMode
    val performance = performanceOsdVisible(prefs)
    val selection = statisticsCardSelection(prefs, StatisticsCardKind.GAME)
    val pacingSelection = statisticsCardSelection(prefs, StatisticsCardKind.PACING)
    val transportSelection = statisticsCardSelection(prefs, StatisticsCardKind.TRANSPORT)
    val gameRequested = prefs.statisticsCardEnabled("game", mode != 0 || performance) && (selection.hasMetrics || mode in 1..2)
    val pacingRequested = prefs.statisticsCardEnabled("pacing", performance || mode in 1..2) &&
        (pacingSelection.hasMetrics || prefs.statisticsGraphMode("pacing", if (mode in 1..2) 3 else 0) != 0)
    val transportRequested = prefs.statisticsCardEnabled("transport", performance) && (transportSelection.hasMetrics || prefs.statisticsGraphMode("transport", 0) != 0)
    val diagnosticsRequested = (gameRequested || pacingRequested || transportRequested) && LocalPerformanceOsdAllowed.current
    if (!diagnosticsRequested && !rateBadgeRequested) return
    val reportRate by rememberUpdatedState(onRateSample)
    val reportRateEnabled by rememberUpdatedState(rateBadgeRequested)
    // Only the transport card consumes this telemetry. Other requested cards need no collector.
    val transport = if (diagnosticsRequested && transportRequested) GameFrameTransportTelemetry.snapshot.collectAsState().value
        else GameFrameTransportTelemetry.snapshot.value
    var sample by remember(sessionKey) { mutableStateOf<GameCoreSample?>(null) }
    var audioSample by remember(sessionKey) { mutableStateOf<GameAudioSample?>(null) }
    val collectAudio by rememberUpdatedState(diagnosticsRequested && gameRequested && listOf("audioFormat", "audioQueue", "audioDrops", "audioTiming").any { selection.shows(it) })
    val collectAudioTiming by rememberUpdatedState(diagnosticsRequested && gameRequested && selection.shows("audioTiming"))
    var timing by remember(sessionKey) { mutableStateOf<CoreFrameIntervalStats?>(null) }
    val history = remember(sessionKey) { GameCoreHistory() }
    var historyVersion by remember(history) { mutableIntStateOf(0) }
    var autoVisible by remember(sessionKey) { mutableStateOf(false) }
    val collectDetailedTiming by rememberUpdatedState(diagnosticsRequested && (selection.shows("low") || selection.shows("p99")))
    val interval by rememberUpdatedState(if (!diagnosticsRequested) 1000L else minOf(if (mode == 1) minOf(1000L, prefs.statisticsCardInterval("game")) else prefs.statisticsCardInterval("game"),
        if (transportRequested && prefs.statisticsGraphMode("transport", 0) != 0) prefs.statisticsCardInterval("transport", 1000L) else Long.MAX_VALUE))
    LaunchedEffect(sessionKey, running, drawerOpen, diagnosticsRequested, rateBadgeRequested) {
        // Game playback is paused by its settings menu. Keep the last valid measurement
        // across the pause before opening the drawer, without polling or inventing new FPS samples during pause.
        if (running) {
            if (reportRateEnabled) reportRate(null)
            sample = null
            audioSample = null
            timing = null
            autoVisible = false
        }
        if (!running) {
            val now = SystemClock.elapsedRealtime()
            history.record(now, null, null, null, null)
            historyVersion++
            return@LaunchedEffect
        }
        if (runCatching { com.ambient.tv.ui.games.RetroCoreRuntime.core.setCorePerformanceEnabled(true) }.isFailure) return@LaunchedEffect
        var previous: GameCoreCounter? = null
        var lastDiagnosticLogMs = 0L
        var bad = 0
        var good = 0
        var timingEnabled = false
        try {
            while (isActive) {
                if (timingEnabled != collectAudioTiming) {
                    timingEnabled = collectAudioTiming
                    runBestEffort { com.ambient.tv.ui.games.RetroCoreRuntime.core.setGameAudioTimingEnabled(timingEnabled) }
                }
                val now = SystemClock.elapsedRealtime()
                val counter = runCatching {
                    val raw = com.ambient.tv.ui.games.RetroCoreRuntime.core.getCorePerformanceCounters()
                    GameCoreCounter(now, raw[0], raw[1], com.ambient.tv.ui.games.RetroCoreRuntime.core.getContentFps(),
                        raw.getOrNull(2), raw.getOrNull(3), raw.getOrNull(4), raw.getOrNull(5), raw.getOrNull(6), raw.getOrNull(7),
                        raw.getOrNull(8), raw.getOrNull(9), raw.getOrNull(10))
                }.getOrNull()
                val prior = previous
                val rateChanged = prior != null && counter != null &&
                    prior.target.isFinite() && counter.target.isFinite() &&
                    kotlin.math.abs(prior.target - counter.target) > counter.target * 0.005
                if (rateChanged) {
                    // Low-FPS history must never mix two distinct nominal core cadences.
                    runBestEffort { com.ambient.tv.ui.games.RetroCoreRuntime.core.setCorePerformanceEnabled(true) }
                }
                val next = counter?.let { gameCoreSample(prior, it, maxOf(2500L, interval + 1000L)) }
                previous = if (rateChanged) null else counter
                sample = next
                if (reportRateEnabled) reportRate(next?.fps)
                if (!diagnosticsRequested) {
                    delay(interval)
                    continue
                }
                audioSample = if (collectAudio) runCatching {
                    gameAudioSample(com.ambient.tv.ui.games.RetroCoreRuntime.core.getGameAudioTelemetry())
                }.getOrNull() else null
                timing = if (next != null && collectDetailedTiming) {
                    val rawIntervals = runCatching { com.ambient.tv.ui.games.RetroCoreRuntime.core.getCoreFrameIntervals() }.getOrNull()
                    if (rawIntervals != null) withContext(Dispatchers.Default) { coreFrameIntervalStats(rawIntervals) } else null
                } else null
                history.record(now, next?.deficit, next?.intervalMs, next?.wsiFailurePercent, next?.pacingLatePercent)
                // Diagnostics only: the same numbers as the card, at most every 15 s.
                if (next != null && com.ambient.tv.diagnostics.DiagnosticLog.enabled && now - lastDiagnosticLogMs >= 15_000L) {
                    lastDiagnosticLogMs = now
                    com.ambient.tv.diagnostics.DiagnosticLog.log(com.ambient.tv.diagnostics.DiagnosticLevel.INFO, "games",
                        gamePerformanceLogLine(next, com.ambient.tv.ui.games.GameFrameTransportTelemetry.snapshot.value), deduplicate = false)
                }
                historyVersion++
                if (next != null && (next.deficit >= 5.0 || (next.wsiFailurePercent ?: 0.0) >= 1.0 || (next.pacingLatePercent ?: 0.0) >= 5.0)) {
                    bad++; good = 0
                    if (bad >= 2) autoVisible = true
                } else if (next != null) {
                    bad = 0; good++
                    if (good >= 3) autoVisible = false
                } else {
                    bad = 0; good = 0
                    autoVisible = false
                }
                delay(interval)
            }
        } finally {
            if (timingEnabled) runBestEffort { com.ambient.tv.ui.games.RetroCoreRuntime.core.setGameAudioTimingEnabled(false) }
            runBestEffort { com.ambient.tv.ui.games.RetroCoreRuntime.core.setCorePerformanceEnabled(false) }
        }
    }
    if (!diagnosticsRequested || (!running && !drawerOpen)) return
    val current = sample ?: return
    val legacyGraphMode = when(mode) { 1 -> 4; 2 -> 3; else -> 0 }
    val coreGraphMode = prefs.statisticsGraphMode("game", legacyGraphMode)
    val pacingGraphMode = prefs.statisticsGraphMode("pacing", legacyGraphMode)
    // Keep preceding samples even with graphs off, but don't enumerate series or
    // selected/issue sets when the card cannot show a graph.
    val coreGraphs = if (gameRequested && coreGraphMode != 0) {
        val available = remember(history, historyVersion) {
            listOf("deficit") + if (history.hasValues(GameCoreGraph.INTERVAL)) listOf("interval") else emptyList()
        }
        selectedStatisticsGraphs(coreGraphMode, available,
            available.filter { prefs.statisticsGraphSelected("game", it, it == "deficit") }.toSet(),
            available.toSet(), if (autoVisible) setOf("deficit", "interval") else emptySet())
    } else emptyList()
    val pacingGraphs = if (pacingRequested && pacingGraphMode != 0) {
        val available = remember(history, historyVersion) {
            listOfNotNull("late".takeIf { history.hasValues(GameCoreGraph.PACING) },
                "wsi".takeIf { history.hasValues(GameCoreGraph.WSI) })
        }
        val issues = if (autoVisible) remember(history, historyVersion, available) {
            available.filter { key ->
                history.hasIssue(if (key == "late") GameCoreGraph.PACING else GameCoreGraph.WSI)
            }.toSet()
        } else emptySet()
        selectedStatisticsGraphs(pacingGraphMode, available,
            available.filter { prefs.statisticsGraphSelected("pacing", it, it == "late") }.toSet(),
            available.toSet(), issues)
    } else emptyList()
    val showGraph = coreGraphs.isNotEmpty()
    val showCore = gameRequested && (performance || mode == 2 || mode == 3 || (mode == 1 && autoVisible) || showGraph)
    val pacingActive = pacingRequested && (performance || pacingGraphs.isNotEmpty() || prefs.statisticsCardEnabled("pacing", false))
    val locale = Locale.getDefault()
    val windowHeightDp = if (showGraph || pacingGraphs.isNotEmpty()) {
        val windowSize = LocalWindowInfo.current.containerSize
        with(LocalDensity.current) { windowSize.height.toDp().value.toInt() }
            .takeIf { it > 0 } ?: LocalConfiguration.current.screenHeightDp
    } else 0
    if (showCore) {
    val placement = rememberStatisticsCardPlacement(StatisticsCardKind.GAME, prefs.statisticsCardPosition("game"), avoidBottom = avoidBottom, drawerOpenOverride = drawerOpen)
    val cardWidth = minOf(280.dp, placement.maxWidth)
    StatisticsPagedColumn(Modifier.align(androidx.compose.ui.AbsoluteAlignment.TopLeft).then(placement.modifier())
        .widthIn(max = cardWidth)
        .then(if (showGraph) Modifier.width(cardWidth) else Modifier)
        .statisticsCardSurface(prefs.performanceOsdOpacity, placement.combined), placement.maxHeight, placement.position != null) {
        StatisticsCardTitle(StatisticsCardKind.GAME)
        if (!running) Text(stringResource(R.string.statistics_last_sample), color = Color.White.copy(alpha = 0.65f), fontSize = 10.sp)
        if (selection.shows("fps")) Text(stringResource(R.string.game_frame_core_fps, current.fps, current.target), color = Color.White, fontSize = 11.sp, lineHeight = 14.sp, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
        audioSample?.let { audio ->
            val unknown = stringResource(R.string.game_audio_unknown)
            if (selection.shows("audioFormat")) {
                val backend = when (audio.backend) { 1 -> "AAudio"; 2 -> "OpenSL ES"; else -> unknown }
                Text(stringResource(R.string.game_audio_format_line, backend, audio.sourceRate, audio.sinkRate, audio.channels),
                    color = Color.White, fontSize = 11.sp, lineHeight = 14.sp)
                Text(stringResource(R.string.game_audio_device_line, audio.deviceId?.toString() ?: unknown,
                    audio.burstFrames?.toString() ?: unknown, audio.callbackFrames?.toString() ?: unknown),
                    color = Color.White, fontSize = 11.sp, lineHeight = 14.sp)
            }
            if (selection.shows("audioQueue")) {
                Text(stringResource(R.string.game_audio_queue_line, audio.queueMs, audio.queueFrames, audio.capacityFrames),
                    color = Color.White, fontSize = 11.sp, lineHeight = 14.sp)
                audio.sinkBufferMs?.let { ms ->
                    Text(stringResource(R.string.game_audio_sink_buffer_line, ms), color = Color.White, fontSize = 11.sp, lineHeight = 14.sp)
                }
            }
            if (selection.shows("audioDrops")) {
                Text(stringResource(R.string.game_audio_drops_line, audio.missingFrames, audio.droppedFrames,
                    audio.xruns?.toString() ?: unknown), color = Color.White, fontSize = 11.sp, lineHeight = 14.sp)
            }
            if (selection.shows("audioTiming")) {
                val delay = audio.estimatedSinkDelayMs?.let { stringResource(R.string.game_audio_ms_value, it) } ?: unknown
                val ratio = audio.resampleRatio?.let { stringResource(R.string.game_audio_ratio_value, it) } ?: unknown
                Text(stringResource(R.string.game_audio_timing_line, delay, ratio), color = Color.White, fontSize = 11.sp, lineHeight = 14.sp)
                audio.callbackTiming?.let { timing ->
                    val p95 = timing.upperBoundMs(timing.p95Bucket)?.let { stringResource(R.string.game_audio_bound_value, it) }
                        ?: stringResource(R.string.game_audio_overflow_value)
                    val p99 = timing.upperBoundMs(timing.p99Bucket)?.let { stringResource(R.string.game_audio_bound_value, it) }
                        ?: stringResource(R.string.game_audio_overflow_value)
                    Text(stringResource(R.string.game_audio_callback_line, p95, p99, timing.count),
                        color = Color.White, fontSize = 11.sp, lineHeight = 14.sp)
                }
            }
        }
        if (selection.shows("speed")) Text(stringResource(R.string.game_frame_emulation_speed, current.emulationSpeedPercent), color = Color.White, fontSize = 11.sp, lineHeight = 14.sp, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
        if (selection.shows("work")) current.workMs?.let {
            Text(stringResource(R.string.game_frame_core_work, it), color = Color.White, fontSize = 11.sp, lineHeight = 14.sp, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
        }
        if (selection.collectionLevel >= 1) {
            if (selection.shows("low")) timing?.onePercentLowFps?.let { Text(stringResource(R.string.game_frame_one_percent_low, it), color = Color.White, fontSize = 11.sp, lineHeight = 14.sp, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace) }
            if (selection.shows("p99")) timing?.let {
                Text(stringResource(R.string.game_frame_p99_max, it.p99Ms, it.maxMs), color = Color.White, fontSize = 11.sp, lineHeight = 14.sp, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
            }
            if (selection.shows("interval")) current.intervalMs?.let { Text(stringResource(R.string.game_frame_core_interval, it), color = Color.White, fontSize = 11.sp, lineHeight = 14.sp, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace) }

        }
        if (showGraph) {
            val graphHeight = minOf(if (windowHeightDp < 540) 48.dp else 104.dp, prefs.statisticsGraphHeight("game").dp)
            for (graph in coreGraphs) key(graph) {
                com.ambient.tv.ui.player.StatisticsGraphPageBox(Modifier.width(cardWidth)) {
                    val series = remember(history, historyVersion, graph) {
                        history.points(if (graph == "deficit") GameCoreGraph.DEFICIT else GameCoreGraph.INTERVAL)
                    }
                    if (graph == "deficit") PlaybackFrameDropHistory(series, locale,
                        stringResource(R.string.game_frame_deficit_history, prefs.statisticsGraphWindow("game")),
                        graphHeight = graphHeight, card = StatisticsCardKind.GAME)
                    else PlaybackFrameDropHistory(series, locale, stringResource(R.string.game_frame_interval_history),
                        milliseconds = true, targetMs = 1000.0 / current.target, graphHeight = graphHeight, card = StatisticsCardKind.GAME)
                }
            }
        }
        if (selection.shows("deficit")) Text(stringResource(R.string.game_frame_deficit, current.deficit), color = Color.White, fontSize = 11.sp, lineHeight = 14.sp, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
    }
    }
    val transportSeries = if (transportRequested) rememberStatisticsGraphSeries(prefs, StatisticsCardKind.TRANSPORT, sessionKey, active = running) {
        listOf(StatisticsGraphValue("bridge", title = stringResource(R.string.statistics_graph_bridge_frame), unit = "", value = transport.vulkanBridgeCopies?.toDouble(), issue = (transport.vulkanBridgeCopies ?: 0) > 0),
            StatisticsGraphValue("gles", title = stringResource(R.string.statistics_gles_draws), unit = "1/s", value = current.glesDrawsPerSecond))
    } else emptyList()
    if (transportRequested && ((transportSelection.shows("bridge") && transport.vulkanBridgeCopies != null) ||
            (transportSelection.shows("transport") && (transport.directNativeSource || transport.softwarePath in 1..4)) ||
            (transportSelection.shows("gles") && current.glesDrawsPerSecond != null) || transportSeries.isNotEmpty())) {
        val placement = rememberStatisticsCardPlacement(StatisticsCardKind.TRANSPORT, prefs.statisticsCardPosition("transport"), avoidBottom = avoidBottom, drawerOpenOverride = drawerOpen)
        StatisticsPagedColumn(Modifier.align(androidx.compose.ui.AbsoluteAlignment.TopLeft).then(placement.modifier())
            .widthIn(max = 280.dp).statisticsCardSurface(prefs.performanceOsdOpacity, placement.combined), placement.maxHeight, placement.position != null) {
            StatisticsCardTitle(StatisticsCardKind.TRANSPORT)
            if (!running) Text(stringResource(R.string.statistics_last_sample), color = Color.White.copy(alpha = 0.65f), fontSize = 10.sp)
        if (transportSelection.shows("transport") || transportSelection.shows("bridge")) {
            if (transportSelection.shows("bridge")) transport.vulkanBridgeCopies?.let {
                Text(stringResource(R.string.performance_game_bridge_copies, it), color = Color.White, fontSize = 11.sp, lineHeight = 14.sp, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
            }
            if (transportSelection.shows("transport") && transport.directNativeSource) {
                Text(stringResource(R.string.performance_game_native_source), color = Color.White, fontSize = 11.sp, lineHeight = 14.sp, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
            }
            if (transportSelection.shows("transport")) when (transport.softwarePath) {
                1 -> Text(stringResource(R.string.performance_game_software_shared), color = Color.White, fontSize = 11.sp, lineHeight = 14.sp, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
                2 -> Text(stringResource(R.string.performance_game_software_upload), color = Color.White, fontSize = 11.sp, lineHeight = 14.sp, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
                3 -> Text(stringResource(R.string.game_transport_software_copy), color = Color.White, fontSize = 11.sp, lineHeight = 14.sp, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
                4 -> Text(stringResource(R.string.game_transport_gles_vulkan_copy), color = Color.White, fontSize = 11.sp, lineHeight = 14.sp, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
            }
        }

            if (transportSelection.shows("gles")) current.glesDrawsPerSecond?.let { Text(stringResource(R.string.game_frame_gles_draws, it), color = Color.White, fontSize = 11.sp, lineHeight = 14.sp, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace) }
            StatisticsAdditionalGraphs(transportSeries, StatisticsCardKind.TRANSPORT, placement)
        }
    }
    if (pacingActive && ((pacingSelection.shows("accepted") && current.wsiAcceptedPerSecond != null) ||
            (pacingSelection.shows("rejected") && current.wsiRejected != null) ||
            (pacingSelection.shows("acquire") && current.wsiAcquireUnavailable != null) ||
            (pacingSelection.shows("late") && current.pacingLatePercent != null) ||
            (pacingSelection.shows("deadlines") && current.pacingElapsedDeadlines != null && (current.pacingChecks ?: 0) > 0) ||
            pacingGraphs.isNotEmpty())) {
        val pacingGraph = pacingGraphs.isNotEmpty()
        val placement = rememberStatisticsCardPlacement(StatisticsCardKind.PACING, prefs.statisticsCardPosition("pacing"), avoidBottom = avoidBottom, drawerOpenOverride = drawerOpen)
        val width = minOf(280.dp, placement.maxWidth)
        StatisticsPagedColumn(Modifier.align(androidx.compose.ui.AbsoluteAlignment.TopLeft).then(placement.modifier())
            .widthIn(max = width).then(if (pacingGraph) Modifier.width(width) else Modifier)
            .statisticsCardSurface(prefs.performanceOsdOpacity, placement.combined), placement.maxHeight, placement.position != null) {
            StatisticsCardTitle(StatisticsCardKind.PACING)
            if (!running) Text(stringResource(R.string.statistics_last_sample), color = Color.White.copy(alpha = 0.65f), fontSize = 10.sp)
            if (pacingSelection.shows("accepted")) current.wsiAcceptedPerSecond?.let { Text(stringResource(R.string.game_frame_wsi_accepted, it), color = Color.White, fontSize = 11.sp, lineHeight = 14.sp, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace) }
            if (pacingSelection.shows("rejected")) current.wsiRejected?.let { Text(stringResource(R.string.game_frame_wsi_rejected, it), color = Color.White, fontSize = 11.sp, lineHeight = 14.sp, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace) }
            if (pacingSelection.shows("acquire")) current.wsiAcquireUnavailable?.let { Text(stringResource(R.string.game_frame_wsi_acquire, it), color = Color.White, fontSize = 11.sp, lineHeight = 14.sp, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace) }
            if (pacingSelection.shows("late")) current.pacingLatePercent?.let { Text(stringResource(R.string.game_frame_pacing_late, it), color = Color.White, fontSize = 11.sp, lineHeight = 14.sp, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace) }
            if (pacingSelection.shows("deadlines")) current.pacingElapsedDeadlines?.takeIf { current.pacingChecks != null && current.pacingChecks > 0 }?.let {
                Text(stringResource(R.string.game_frame_pacing_elapsed, it), color = Color.White, fontSize = 11.sp, lineHeight = 14.sp, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
            }
            if (pacingGraph) {
                val graphHeight = minOf(if (windowHeightDp < 540) 48.dp else 104.dp, prefs.statisticsGraphHeight("pacing").dp)
                for (graph in pacingGraphs) key(graph) {
                    com.ambient.tv.ui.player.StatisticsGraphPageBox(Modifier.width(width)) {
                        val series = remember(history, historyVersion, graph) {
                            history.points(if (graph == "late") GameCoreGraph.PACING else GameCoreGraph.WSI)
                        }
                        PlaybackFrameDropHistory(series, locale,
                            stringResource(if (graph == "late") R.string.game_frame_pacing_history else R.string.game_frame_wsi_failure_history),
                            graphHeight = graphHeight, card = StatisticsCardKind.PACING)
                    }
                }
            }
        }
    }
}
