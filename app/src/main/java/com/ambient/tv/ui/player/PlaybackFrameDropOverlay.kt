@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ambient.tv.ui.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.text.drawText
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import com.ambient.tv.ui.display.UiResolutionPopup as Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import androidx.tv.material3.Text
import com.ambient.tv.R
import com.ambient.tv.ui.player.backend.MpvPlaybackController
import com.ambient.tv.ui.player.backend.VlcPlaybackController
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.ambient.tv.ui.performance.isCurrentRenderer
import java.text.NumberFormat
import java.util.Locale

internal fun readFrameDrops(handle: PlaybackHandle?): FrameDropReading {
    // VLC shares the watchdog's counter snapshot and avoids full audio/network metadata reads.
    if (handle is VlcPlaybackController) return handle.sampleFrameDropReading()
    if (handle is Media3PlaybackHandle) return handle.sampleUiFrameDrops()
    val status = handle?.status() ?: return FrameDropReading()
    val playing = status.playing && !status.ended && status.error == null
    val reading = when (handle) {
        is MpvPlaybackController -> {
            // Read the unit first: target and drops both follow running smoothing.
            val smoothing = handle.smoothingCountsVsyncs()
            FrameDropReading(
                dropped = handle.outputDropCount(),
                positionMs = status.positionMs,
                playing = playing && handle.frameDropSampleReady(),
                fps = handle.targetVideoFps(),
                estimated = true,
                speed = handle.currentSpeed().toDouble(),
                smoothing = smoothing,
            )
        }
        else -> FrameDropReading()
    }
    return reading.copy(realtimeMs = android.os.SystemClock.elapsedRealtime(), generation = handle.reopenGeneration())
}

/** Shared short-lived reading on the player looper, scoped to the player chrome. */
internal class SharedFrameDropSource {
    private var owner = java.lang.ref.WeakReference<PlaybackHandle>(null)
    private var sample: FrameDropReading? = null
    private var sampledAt = Long.MIN_VALUE
    private var sessionGeneration = Long.MIN_VALUE
    private val audio = PlaybackAudioSampleCache()
    var overlayVisible by mutableStateOf(false)
    var overlayBottomPx by mutableIntStateOf(0)
    var overlayBounds by mutableStateOf<IntRect?>(null)

    fun read(handle: PlaybackHandle?): FrameDropReading {
        val now = android.os.SystemClock.elapsedRealtime()
        val cached = sample
        val session = BackgroundPlaybackSession.snapshot.value.generation
        val generation = handle?.let(::diagnosticsGeneration)
        if (handle != null && owner.get() === handle && sessionGeneration == session &&
            cached != null && cached.generation == generation && now - sampledAt in 0L until 500L) return cached
        val fresh = readFrameDrops(handle)
        if (session != BackgroundPlaybackSession.snapshot.value.generation ||
            generation != handle?.let(::diagnosticsGeneration)) {
            sample = null
            return FrameDropReading()
        }
        owner = java.lang.ref.WeakReference<PlaybackHandle>(handle)
        sessionGeneration = session
        sample = fresh
        sampledAt = now
        return fresh
    }

    private fun diagnosticsGeneration(handle: PlaybackHandle): Int = when (handle) {
        is Media3PlaybackHandle -> handle.frameDropSampleGeneration()
        is VlcPlaybackController -> handle.frameDropSampleGeneration()
        else -> handle.reopenGeneration()
    }

    /** The codec badge and Hardware card reuse only the fields they actually requested. */
    fun readAudio(handle: PlaybackHandle, codec: Boolean, bitrate: Boolean): PlaybackAudioSample {
        val session = BackgroundPlaybackSession.snapshot.value.generation
        val generation = diagnosticsGeneration(handle)
        val result = audio.read(handle, session, generation, android.os.SystemClock.elapsedRealtime(), codec, bitrate) { needCodec, needBitrate ->
            when (handle) {
                is Media3PlaybackHandle -> handle.player.audioFormat.let { format ->
                    PlaybackAudioSample(if (needCodec) format?.sampleMimeType else null,
                        if (needBitrate) format?.bitrate?.toLong()?.takeIf { it > 0L } else null)
                }
                is MpvPlaybackController -> PlaybackAudioSample(
                    if (needCodec) handle.audioCodec() else null,
                    if (needBitrate) handle.audioBitrateBitsPerSecond() else null)
                is VlcPlaybackController -> handle.performanceStats(audioCodec = needCodec, audioBitrate = needBitrate).let {
                    PlaybackAudioSample(it?.audioCodec, it?.audioBitrateBitsPerSecond)
                }
                else -> PlaybackAudioSample()
            }
        }
        if (session != BackgroundPlaybackSession.snapshot.value.generation ||
            generation != diagnosticsGeneration(handle)) {
            audio.clear()
            return PlaybackAudioSample()
        }
        return result
    }
}

@Composable
internal fun rememberSharedFrameDropSource(): SharedFrameDropSource =
    LocalPlayerChromeState.current?.frameDropSource ?: remember { SharedFrameDropSource() }

private val frameDropColorStops = listOf(
    0.0 to com.ambient.tv.ui.common.AppStatusColors.ok,
    0.5 to Color(0xFFA5D66B),
    2.0 to com.ambient.tv.ui.common.AppStatusColors.warning,
    FRAME_DROP_WATCHDOG_PERCENT to com.ambient.tv.ui.common.AppStatusColors.error,
)

/** Green while (almost) every frame is shown, through amber to red at the watchdog threshold. */
internal fun frameDropBarColor(dropPercent: Double?): Color {
    val value = dropPercent ?: return Color(0xFF90A4AE)
    for (index in 1 until frameDropColorStops.size) {
        val to = frameDropColorStops[index]
        if (value <= to.first) {
            val from = frameDropColorStops[index - 1]
            return lerp(from.second, to.second, ((value - from.first) / (to.first - from.first)).coerceIn(0.0, 1.0).toFloat())
        }
    }
    return frameDropColorStops.last().second
}

/**
 * Window overlay shown in video panels or for the playback when enabled in OSD & Info.
 * Fades in and out and never takes focus or handles Back.
 * Shows a smoothed FPS deviation when the intended output rate is known. Otherwise real
 * renderer counters still provide output FPS and the observed proportion of dropped frames.
 * Hosted by [PlayerPanelVisibility] so it outlives the panel long enough to fade out.
 */
@Composable
internal fun PlaybackFrameDropOverlay(visible: Boolean) {
    val playback = com.ambient.tv.ui.performance.rememberPlaybackDiagnosticsScope()
    val handle = BackgroundPlaybackSession.activeHandle()
    val session = playbackProfileAudio(handle)
    val visibility = remember { MutableTransitionState(false) }
    val supported = playback.canSample && playback.hasVideo && session?.audioOnly != true &&
        (handle is MpvPlaybackController || handle is VlcPlaybackController || handle is Media3PlaybackHandle)
    // The host also exists without a playback session. Do not initialize diagnostics (or
    // resolve application preferences) in that case; retain only an already-running fade.
    if (!supported && !visibility.currentState && !visibility.targetState) return
    val context = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember(context) { videoImagePreferences(context) }
    val selection = statisticsCardSelection(prefs, StatisticsCardKind.DROPS)
    val graphMode = prefs.statisticsGraphMode("drops", if (session?.showFrameDropHistory == true) 1 else 0)
    val graphRequested = graphMode != 0
    visibility.targetState = supported && (selection.hasMetrics || graphRequested) &&
        (visible || session?.showFrameDropOverlay == true)
    if (!visibility.currentState && !visibility.targetState) return
    val frameSource = rememberSharedFrameDropSource()
    DisposableEffect(frameSource) {
        frameSource.overlayVisible = true
        onDispose { frameSource.overlayVisible = false; frameSource.overlayBottomPx = 0; frameSource.overlayBounds = null }
    }
    var targetFps by remember(handle, playback.generation) { mutableStateOf<Double?>(null) }
    var targetBySmoothing by remember(handle, playback.generation) { mutableStateOf(false) }
    var lastReading by remember(handle, playback.generation) { mutableStateOf<FrameDropReading?>(null) }
    var smoothed by remember(handle, playback.generation) { mutableStateOf<FrameDropSample?>(null) }
    val interval = prefs.statisticsCardInterval("drops", 1000L)
    val history = remember(handle, playback.generation, frameSource, interval) { FrameDropHistory(FRAME_DROP_HISTORY_MAX_WINDOW_MS, interval) }
    var historyVersion by remember(history) { mutableIntStateOf(0) }
    // What the renderer actually does (Stats for Nerds sources) and when it changed.
    val showProcessing = selection.shows("processing")
    val showMarkers = selection.shows("markers") && graphRequested
    val sampleProcessing = showProcessing || showMarkers
    val processing = remember(history) { PlaybackProcessingTrack(FRAME_DROP_HISTORY_MAX_WINDOW_MS) }
    var processingVersion by remember(processing) { mutableIntStateOf(0) }
    val sparsam by rememberUpdatedState(com.ambient.tv.ui.performance.LocalPerformanceProfile.current.gateExpensiveVideoVisuals)
    val offFormat by rememberUpdatedState(stringResource(R.string.statistics_marker_off))
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(history, visibility.targetState, playback, lifecycle, sampleProcessing) {
        if (!visibility.targetState) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            // Do not infer a rate across a hidden or background interval. Keep the graph's
            // bounded historical samples, but start a new measurement window on resume.
            history.breakWindow()
            val resumedAt = android.os.SystemClock.elapsedRealtime()
            smoothed = null
            lastReading = null
            targetFps = null
            processing.breakTrack()
            // Fixed cadence: the next sample is due one interval after the previous due time,
            // not after the read, so samples stay evenly spaced on the graph.
            var due = android.os.SystemClock.elapsedRealtime()
            var processingDue = due
            while (isActive && playback.isCurrentRenderer(handle)) {
                val current = frameSource.read(handle)
                if (!playback.isCurrentRenderer(handle)) break
                if (current.realtimeMs >= resumedAt) {
                    lastReading = current
                    smoothed = smoothFrameDrop(smoothed, history.record(current))
                    historyVersion++
                    targetFps = current.targetFps
                    targetBySmoothing = current.smoothing
                }
                val now = android.os.SystemClock.elapsedRealtime()
                if (sampleProcessing && now >= processingDue) {
                    // The chain changes rarely; at most once a second like Stats for Nerds.
                    processingDue = now + maxOf(interval, PROCESSING_SAMPLE_MS)
                    if (processing.record(now, sampleProcessingChips(handle, sparsam)) { name -> String.format(offFormat, name) }) processingVersion++
                }
                due += interval
                if (now - due > interval) due = now + interval
                delay((due - now).coerceAtLeast(0L))
            }
        }
    }
    // Retain the same raw bounded history even with graphs off, so enabling a graph
    // restores its preceding samples. Only graph consumers need independent list copies.
    val historyPoints = if (graphRequested) remember(history, historyVersion) { history.points } else emptyList()
    val deficitPoints = if (graphRequested) remember(history, historyVersion) { history.deficitPoints } else emptyList()
    val locale = LocalConfiguration.current.locales[0] ?: Locale.getDefault()
    // An explicitly selected graph remains visible during warm-up or missing decoder counters,
    // showing gaps rather than zero. Automatic/issue modes still use measured availability.
    val graphs = if (!graphRequested) emptyList() else {
        val availableGraphs = if (graphMode == 1 || graphMode == 2) listOf("drops", "deficit")
            else listOfNotNull("drops".takeIf { historyPoints.any { it.percent != null } },
                "deficit".takeIf { deficitPoints.any { it.percent != null } })
        selectedStatisticsGraphs(graphMode, availableGraphs,
            availableGraphs.filter { prefs.statisticsGraphSelected("drops", it, it == "drops") }.toSet(),
            availableGraphs.toSet(), setOfNotNull("drops".takeIf { (smoothed?.counterDropPercent ?: 0.0) >= 1.0 },
                "deficit".takeIf { (smoothed?.deficitPercent ?: 0.0) >= 5.0 }))
    }
    val showHistory = graphs.isNotEmpty()
    if (!selection.hasMetrics && !showHistory) return
    val placement = rememberStatisticsCardPlacement(StatisticsCardKind.DROPS, prefs.statisticsCardPosition("drops"))
    val graphWidth = minOf(320.dp, placement.maxWidth)
    val sourceDensity = LocalDensity.current.density
    val position = remember(placement) { object : PopupPositionProvider {
        override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize) =
            placement.positionFor(popupContentSize) ?: IntOffset.Zero
    } }
    Popup(popupPositionProvider = position, properties = PopupProperties(focusable = false, dismissOnBackPress = false, dismissOnClickOutside = false)) {
        val popupDensity = LocalDensity.current.density
        AnimatedVisibility(visibility, enter = fadeIn(tween(220)), exit = fadeOut(tween(180))) {
            StatisticsPagedColumn(
                maxHeight = placement.maxHeight, visible = placement.position != null,
                modifier = Modifier
                    .then(if (placement.combined) Modifier.width(placement.maxWidth) else Modifier.widthIn(max = placement.maxWidth))
                    .onSizeChanged { size ->
                        val scale = sourceDensity / popupDensity
                        placement.recordSize(IntSize(kotlin.math.round(size.width * scale).toInt(),
                            kotlin.math.round(size.height * scale).toInt()))
                    }
                    .then(if (showHistory) Modifier.width(graphWidth) else Modifier)
                    .graphicsLayer { alpha = if (placement.position == null) 0f else placement.cardAlpha }
                    .statisticsCardSurface(prefs.performanceOsdOpacity, placement.combined),
            ) {
                StatisticsCardTitle(StatisticsCardKind.DROPS)
                if (selection.shows("summary")) Row(verticalAlignment = Alignment.CenterVertically) {
                    // A graph-only/other-metrics card has no animated summary bar.
                    val fill by animateFloatAsState(frameDropBarFill(smoothed?.deficitPercent), tween(900, easing = FastOutSlowInEasing), label = "frameDropFill")
                    val color by animateColorAsState(frameDropBarColor(smoothed?.deficitPercent), tween(900), label = "frameDropColor")
                    val label = if (targetFps == null && handle !is MpvPlaybackController) {
                        stringResource(
                            R.string.player_frame_drop_measured_fps,
                            formatFrameOutputFps(smoothed?.actualFps, locale),
                            formatFramePercent(smoothed?.counterDropPercent, locale),
                        )
                    } else {
                        val deviation = (if (smoothed?.estimated == true) "≈" else "") + formatFrameFpsDeviation(smoothed?.deviationFps, locale)
                        stringResource(R.string.player_frame_drop_fps_deviation, deviation, formatFrameTargetFps(targetFps, locale))
                    }
                    Canvas(Modifier.size(width = 96.dp, height = 4.dp)) {
                        val radius = CornerRadius(size.height / 2)
                        drawRoundRect(Color.White.copy(alpha = 0.14f), cornerRadius = radius)
                        drawRoundRect(color, size = Size(size.width * fill, size.height), cornerRadius = radius)
                        // Watchdog threshold sits at the middle of the scale.
                        drawLine(Color.White.copy(alpha = 0.35f), Offset(size.width / 2, -1.dp.toPx()), Offset(size.width / 2, size.height + 1.dp.toPx()), strokeWidth = 1.dp.toPx())
                    }
                    Text(
                        text = label,
                        color = Color.White.copy(alpha = 0.7f),
                        fontSize = 11.sp,
                        lineHeight = 14.sp,
                        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(start = 6.dp),
                    )
                }
                if (selection.shows("output")) com.ambient.tv.ui.performance.PerformanceLine(stringResource(R.string.performance_media_output_fps), formatFrameOutputFps(smoothed?.actualFps, locale))
                if (selection.shows("target")) com.ambient.tv.ui.performance.PerformanceLine(stringResource(R.string.performance_media_target_fps),
                    frameTargetLabel(formatFrameTargetFps(targetFps, locale), targetBySmoothing && targetFps != null, stringResource(R.string.mpv_smoothing)))
                if (selection.shows("deficit")) com.ambient.tv.ui.performance.PerformanceLine(stringResource(R.string.statistics_frame_deficit), formatFramePercent(smoothed?.deficitPercent, locale))
                if (selection.shows("counter")) com.ambient.tv.ui.performance.PerformanceLine(stringResource(R.string.statistics_counter_drops), formatFramePercent(smoothed?.counterDropPercent, locale))
                if (selection.shows("droppedRate")) com.ambient.tv.ui.performance.PerformanceLine(stringResource(R.string.statistics_dropped_rate), formatFrameOutputFps(smoothed?.droppedFps, locale))
                if (selection.shows("dropped")) lastReading?.dropped?.let { com.ambient.tv.ui.performance.PerformanceLine(stringResource(R.string.player_nerd_dropped_frames), it.toString()) }
                if (selection.shows("rendered")) lastReading?.rendered?.let { com.ambient.tv.ui.performance.PerformanceLine(stringResource(R.string.player_nerd_rendered_frames), it.toString()) }
                val markers = if (showMarkers) remember(processing, processingVersion) { processing.markers } else emptyList()
                for (graph in graphs) key(graph) {
                    // The watchdog judges the deficit; its threshold is drawn there.
                    if (graph == "deficit") PlaybackFrameDropHistory(deficitPoints, locale, stringResource(R.string.statistics_frame_deficit), card = StatisticsCardKind.DROPS,
                        thresholdPercent = FRAME_DROP_WATCHDOG_PERCENT, markers = markers)
                    else PlaybackFrameDropHistory(historyPoints, locale, card = StatisticsCardKind.DROPS, markers = markers)
                }
                if (showProcessing) {
                    val chips = remember(processing, processingVersion) { processing.current }
                    PlaybackProcessingChips(chips)
                }
            }
        }
    }
}

/** Fixed, labelled percentage scale; gaps and clipped peaks stay visible as such. */
@Composable
internal fun PlaybackFrameDropHistory(points: List<FrameDropHistoryPoint>, locale: Locale, heading: String? = null, utilization: Boolean = false, milliseconds: Boolean = false, targetMs: Double? = null, graphHeight: Dp = 104.dp, card: StatisticsCardKind? = null, numericUnit: String? = null,
    thresholdPercent: Double? = null, markers: List<StatisticsGraphMarker> = emptyList()) {
    val latest = points.lastOrNull()
    val context = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember(context) { videoImagePreferences(context) }
    val graphCard = card ?: LocalStatisticsGraphCard.current
    val windowMs = prefs.statisticsGraphWindow(graphCard.key) * 1000L
    val profile = com.ambient.tv.ui.performance.LocalPerformanceProfile.current
    // Reduced devices keep the smooth scroll at a lower redraw rate instead of 1 s steps.
    val smoothScroll = LocalStatisticsGraphsVisible.current && prefs.statisticsGraphSmooth(graphCard.key)
    val reducedClock = profile.reducedEffects || profile.reducedPlayback
    val calm = prefs.statisticsGraphCalm(graphCard.key)
    val estimated = latest?.estimated == true
    val value = if (numericUnit != null) latest?.percent?.let { (if (estimated) "≈" else "") + String.format(locale, "%.2f %s", it, numericUnit) } ?: "—"
        else if (milliseconds) latest?.percent?.let { String.format(locale, "%.1f ms", it) } ?: "—"
        else (if (estimated && latest.percent != null) "≈" else "") + formatFramePercent(latest?.percent, locale)
    val inheritedPlacement = LocalStatisticsGraphPagePlacement.current
    val ownPlacement = remember { StatisticsGraphPagePlacement() }
    val pagePlacement = inheritedPlacement ?: ownPlacement
    BoxWithConstraints(modifier = if (inheritedPlacement == null) Modifier.then(ownPlacement) else Modifier) {
    if (maxHeight < 72.dp || maxWidth < 120.dp) {
        Text((heading ?: stringResource(R.string.player_frame_drop_history_title, (windowMs / 1000).toInt())) + " · " + value,
            color = Color.White, fontSize = 11.sp, lineHeight = 14.sp, maxLines = 2)
        return@BoxWithConstraints
    }
    val cutoff = (latest?.realtimeMs ?: 0L) - windowMs
    val peak = remember(points, cutoff) {
        points.asSequence().filter { it.realtimeMs >= cutoff }.mapNotNull { it.percent }.maxOrNull() ?: 0.0
    }
    val ceiling = if (numericUnit != null) {
        val maximum = maxOf(1.0, peak)
        val step = if (prefs.statisticsGraphAutoScale(graphCard.key)) Math.pow(10.0, kotlin.math.floor(kotlin.math.log10(maximum))) / 2.0 else Math.pow(10.0, kotlin.math.ceil(kotlin.math.log10(maximum)))
        (kotlin.math.ceil(maximum / step) * step).coerceAtLeast(1.0)
    } else if (milliseconds) {
        val minimum = (targetMs ?: 16.67) * 2
        val peakForScale = if (prefs.statisticsGraphAutoScale(graphCard.key)) peak else maxOf(peak, 100.0)
        (kotlin.math.ceil(maxOf(peakForScale, minimum) / 10.0) * 10.0).coerceAtLeast(10.0)
    } else performanceGraphCeiling(peak, utilization, prefs.statisticsGraphAutoScale(graphCard.key))
    val hasSamples = remember(points) { points.any { it.percent != null } }
    // All eligible graphs share one draw-time frame timestamp. Static/compact graphs
    // have no clock lease, and a paused consumer keeps its own last timestamp.
    val animated = smoothScroll && hasSamples && pagePlacement.placed.value
    val graphNow = rememberStatisticsGraphFrameTime(animated, reducedClock)
    val density = LocalDensity.current
    val dashed = remember(density) { with(density) { PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 3.dp.toPx())) } }
    // Colour follows the value, so one vertical gradient colours a continuous line the same
    // way the former per-segment colours did.
    val colorFor: (Double) -> Color = remember(utilization, milliseconds, targetMs, numericUnit) {
        { v -> if (numericUnit != null || utilization) com.ambient.tv.ui.common.AppStatusColors.ok
            else if (milliseconds) frameDropBarColor(((v - (targetMs ?: v)) / (targetMs ?: 1.0) * 100).coerceAtLeast(0.0))
            else frameDropBarColor(v) }
    }
    val drawnValues = remember(points, calm) {
        points.map { it.percent }.let { if (calm) calmedGraphValues(it) else it }
    }
    val lagMs = remember(points) { graphDisplayLagMs(points.takeLast(4).map { it.realtimeMs }) }
    val textMeasurer = androidx.compose.ui.text.rememberTextMeasurer()
    val markerStyle = remember { androidx.compose.ui.text.TextStyle(color = com.ambient.tv.ui.common.AppStatusColors.warning, fontSize = 10.sp) }
    val axisColor = Color.White.copy(alpha = 0.6f)
    val axisFormat = remember(locale, numericUnit) { NumberFormat.getNumberInstance(locale).apply { maximumFractionDigits = if (numericUnit != null) 2 else 0; isGroupingUsed = false } }
    val axisWidth = if (numericUnit != null) 58.dp else 42.dp
    val plotHeight = minOf(graphHeight, prefs.statisticsGraphHeight(graphCard.key).dp, (maxHeight - 52.dp).coerceAtLeast(12.dp))
    Column {
    val seconds = (windowMs / 1_000).toInt()
    Row(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(heading ?: stringResource(R.string.player_frame_drop_history_title, seconds), color = Color.White.copy(alpha = 0.85f),
            fontSize = 11.sp, lineHeight = 14.sp, maxLines = 1, modifier = Modifier.weight(1f))
        Text(value, color = Color.White, fontSize = 12.sp, lineHeight = 14.sp, fontWeight = FontWeight.Medium)
    }
    if (estimated) Text(stringResource(R.string.player_frame_drop_history_estimated), color = axisColor,
        fontSize = 10.sp, lineHeight = 12.sp, modifier = Modifier.padding(bottom = 2.dp))
    Row(Modifier.fillMaxWidth()) {
        Column(Modifier.width(axisWidth).height(plotHeight), verticalArrangement = Arrangement.SpaceBetween) {
            Text(if (numericUnit != null) "${axisFormat.format(ceiling)} $numericUnit" else if (milliseconds) "${axisFormat.format(ceiling)} ms" else stringResource(R.string.player_frame_drop_history_ceiling, ceiling.toInt()),
                color = axisColor, fontSize = 10.sp, lineHeight = 12.sp)
            Text("${axisFormat.format(ceiling / 2)} ${numericUnit ?: if (milliseconds) "ms" else "%"}",
                color = axisColor, fontSize = 10.sp, lineHeight = 12.sp)
            Text("${axisFormat.format(0)} ${numericUnit ?: if (milliseconds) "ms" else "%"}",
                color = axisColor, fontSize = 10.sp, lineHeight = 12.sp)
        }
        Canvas(Modifier.weight(1f).height(plotHeight)) {
            val top = 6.dp.toPx()
            val bottom = size.height - top
            val plotHeightPx = bottom - top
            for (i in 0..2) {
                val y = top + plotHeightPx * i / 2f
                drawLine(Color.White.copy(alpha = 0.15f), Offset(0f, y), Offset(size.width, y), 0.75.dp.toPx())
            }
            if (milliseconds && targetMs != null && targetMs in 0.0..ceiling) {
                val y = bottom - (targetMs / ceiling).toFloat() * plotHeightPx
                drawLine(com.ambient.tv.ui.common.AppStatusColors.ok.copy(alpha = 0.6f), Offset(0f, y), Offset(size.width, y), 1.dp.toPx(), pathEffect = dashed)
            }
            if (thresholdPercent != null && thresholdPercent in 0.0..ceiling) {
                val y = bottom - (thresholdPercent / ceiling).toFloat() * plotHeightPx
                drawLine(com.ambient.tv.ui.common.AppStatusColors.error.copy(alpha = 0.55f), Offset(0f, y), Offset(size.width, y), 1.dp.toPx(), pathEffect = dashed)
            }
            val latestTime = points.lastOrNull()?.realtimeMs ?: return@Canvas
            // Smooth scroll draws one interval behind: the newest sample slides in from the edge.
            val now = if (animated) maxOf(latestTime, graphNow.longValue) - lagMs else latestTime
            val start = now - windowMs
            fun xOf(time: Long) = ((time - start).toFloat() / windowMs) * size.width
            fun yOf(value: Double) = bottom - (value / ceiling).coerceIn(0.0, 1.0).toFloat() * plotHeightPx
            val brush = if (numericUnit != null || utilization) androidx.compose.ui.graphics.SolidColor(colorFor(0.0))
                else androidx.compose.ui.graphics.Brush.verticalGradient(
                    *Array(13) { i -> val f = i / 12f; f to colorFor(ceiling * (1f - f)) },
                    startY = top, endY = bottom)
            val stroke = androidx.compose.ui.graphics.drawscope.Stroke(1.75.dp.toPx(), cap = StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round)
            clipRect {
                // Runs between gaps; one point before the left and one after the right edge keep
                // the line continuous across both borders.
                val runPoints = ArrayList<Offset>()
                fun flush() {
                    if (runPoints.size == 1) drawCircle(brush, 1.5.dp.toPx(), runPoints[0])
                    else if (runPoints.size > 1) {
                        val line = androidx.compose.ui.graphics.Path().apply { addMonotoneRun(runPoints) }
                        val area = androidx.compose.ui.graphics.Path().apply {
                            addMonotoneRun(runPoints)
                            lineTo(runPoints.last().x, bottom)
                            lineTo(runPoints.first().x, bottom)
                            close()
                        }
                        drawPath(area, brush, alpha = 0.16f)
                        drawPath(line, brush, style = stroke)
                    }
                    runPoints.clear()
                }
                var pendingBefore: Offset? = null
                for ((index, point) in points.withIndex()) {
                    val value = drawnValues[index]
                    if (value == null) { flush(); pendingBefore = null; continue }
                    val position = Offset(xOf(point.realtimeMs), yOf(value))
                    if (position.x < 0f) { pendingBefore = position; continue }
                    pendingBefore?.let { runPoints += it; pendingBefore = null }
                    runPoints += position
                    if (position.x > size.width) break
                }
                flush()
                // The true percentage remains in the buffer/heading; only drawing is capped.
                for (point in points) {
                    val percent = point.percent ?: continue
                    if (percent <= ceiling) continue
                    val x = xOf(point.realtimeMs)
                    if (x !in 0f..size.width) continue
                    val marker = 3.dp.toPx()
                    val center = x.coerceIn(marker, (size.width - marker).coerceAtLeast(marker))
                    val color = colorFor(percent)
                    drawLine(color, Offset(center - marker, top + marker), Offset(center, top), 1.5.dp.toPx())
                    drawLine(color, Offset(center, top), Offset(center + marker, top + marker), 1.5.dp.toPx())
                }
                // Changes of the processing chain, newest label wins where labels would overlap.
                var labelLimit = Float.MAX_VALUE
                for (marker in markers.asReversed()) {
                    val x = xOf(marker.realtimeMs)
                    if (x < 0f || x > size.width) continue
                    drawLine(com.ambient.tv.ui.common.AppStatusColors.warning.copy(alpha = 0.8f), Offset(x, top), Offset(x, bottom), 1.dp.toPx())
                    val layout = textMeasurer.measure(marker.label, markerStyle, maxLines = 1)
                    val labelX = x + 3.dp.toPx()
                    if (labelX + layout.size.width <= labelLimit && labelX + layout.size.width <= size.width) {
                        drawText(layout, topLeft = Offset(labelX, top))
                        labelLimit = x - 2.dp.toPx()
                    }
                }
            }
        }
    }
    Row(Modifier.fillMaxWidth().padding(start = axisWidth), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(stringResource(R.string.player_frame_drop_history_age, seconds), color = axisColor, fontSize = 10.sp, lineHeight = 12.sp)
        Text(stringResource(R.string.player_frame_drop_history_age, seconds / 2), color = axisColor, fontSize = 10.sp, lineHeight = 12.sp)
        Text(stringResource(R.string.player_frame_drop_history_now), color = axisColor, fontSize = 10.sp, lineHeight = 12.sp)
    }
    }
    }
}

internal fun performanceGraphCeiling(peak: Double, utilization: Boolean, autoScale: Boolean): Double =
    if (autoScale) (kotlin.math.ceil(peak / 10.0) * 10.0).coerceIn(20.0, 100.0)
    else if (utilization) 100.0 else FRAME_DROP_HISTORY_MAX_PERCENT
