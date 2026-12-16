package com.ambient.tv.ui.performance

import android.app.ActivityManager
import android.content.Context
import android.os.Debug
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.font.FontFamily
import com.ambient.tv.ui.player.BackgroundPlaybackSession
import com.ambient.tv.ui.player.playbackProfileAudio
import com.ambient.tv.ui.player.statisticsCardSurface
import com.ambient.tv.ui.player.StatisticsOverlayLayout
import com.ambient.tv.ui.player.StatisticsCardKind
import com.ambient.tv.ui.player.rememberStatisticsCardPlacement
import com.ambient.tv.ui.player.statisticsPositionOptions
import com.ambient.tv.ui.player.statisticsCardSelection
import com.ambient.tv.ui.player.StatisticsCardDetailControl
import com.ambient.tv.ui.player.StatisticsCardTitle
import com.ambient.tv.ui.player.rememberStatisticsPage
import com.ambient.tv.ui.player.StatisticsPagedColumn
import com.ambient.tv.ui.player.StatisticsGraphValue
import com.ambient.tv.ui.player.rememberStatisticsGraphSeries
import com.ambient.tv.ui.player.StatisticsAdditionalGraphs
import com.ambient.tv.ui.player.StatisticsGraphModeControl
import com.ambient.tv.ui.player.StatisticsCombinedControl
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.ambient.tv.ui.player.FrameDropHistoryPoint
import com.ambient.tv.ui.player.PlaybackFrameDropHistory
import com.ambient.tv.ui.player.appendBoundedFrameHistory
import androidx.tv.material3.Text
import com.ambient.tv.R
import com.ambient.tv.ui.common.PlayerIconButton
import com.ambient.tv.ui.common.PlayerPanelEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.util.Locale

internal data class PerformanceCpuReading(val elapsedMs: Long, val cpuMs: Long)
internal fun processCpuPercent(previous: PerformanceCpuReading?, current: PerformanceCpuReading, cores: Int): Double? {
    if (previous == null || cores <= 0) return null
    val elapsed = current.elapsedMs - previous.elapsedMs
    val cpu = current.cpuMs - previous.cpuMs
    if (elapsed <= 0 || cpu < 0) return null
    return (100.0 * cpu / elapsed / cores).coerceIn(0.0, 100.0)
}

internal val LocalPerformanceShowNow = compositionLocalOf<(() -> Unit)?> { null }
/** Dedicated player activities may supply their own session and right-drawer state. */
internal val LocalPerformanceSession = compositionLocalOf<PerformanceOsdSession?> { null }
internal val LocalPerformanceDrawerOpen = compositionLocalOf { false }
/** Persistent playback can retain its composition while minimized; never sample there. */
internal val LocalPerformanceOsdAllowed = compositionLocalOf { true }

/** Overrides belong to the fullscreen navigation owner, not to the renderer or saved settings. */
internal class PerformanceOsdSession {
    internal val statisticsLayout = StatisticsOverlayLayout()
    private var identity: Any? = null
    private var initialized = false
    private var overrideVisible by mutableStateOf<Boolean?>(null)

    /** Decoder replacement keeps the logical item; a new title/station/track does not. */
    fun observeItem(item: Any?) {
        if (initialized && identity != item) reset()
        identity = item
        initialized = true
    }
    private var overrideMode by mutableIntStateOf(-1)
    private var overrideRevision by mutableIntStateOf(-1)

    fun visible(mode: Int, revision: Int = 0): Boolean = mode != 0 &&
        (overrideVisible.takeIf { overrideMode == mode && overrideRevision == revision } ?: (mode == 2))

    fun setVisible(mode: Int, visible: Boolean, revision: Int = 0) {
        overrideMode = mode
        overrideRevision = revision
        overrideVisible = if (mode == 0) null else visible
    }

    fun reset() {
        overrideMode = -1
        overrideRevision = -1
        overrideVisible = null
    }
}

@Composable
internal fun performanceOsdSession(): PerformanceOsdSession? =
    LocalPerformanceSession.current ?: com.ambient.tv.ui.common.LocalPlayerPanelNavigation.current?.performanceSession
        ?: com.ambient.tv.ui.player.LocalPlayerChromeState.current?.panels?.performanceSession

@Composable
internal fun performanceOsdVisible(prefs: com.ambient.tv.data.local.AppPreferences): Boolean =
    performanceOsdSession()?.visible(prefs.performanceOsdMode, prefs.performanceActivationRevision) ?: (prefs.performanceOsdMode == 2)

private val activationLabels = listOf(R.string.player_off, R.string.performance_activation_manual, R.string.performance_activation_always)

@Composable
internal fun PerformanceOsdButton(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val prefs = remember(context) { com.ambient.tv.ui.player.videoImagePreferences(context) }
    val session = performanceOsdSession()
    val mode = prefs.performanceOsdMode
    if (mode == 0 || session == null) return
    val revision = prefs.performanceActivationRevision
    val visible = session.visible(mode, revision)
    val showNow = LocalPerformanceShowNow.current
    PlayerIconButton(Icons.Filled.Analytics, stringResource(R.string.performance_osd_title),
        {
            session.setVisible(mode, !visible, revision)
            if (!visible) showNow?.invoke()
        },
        modifier = modifier, selected = visible, osd = com.ambient.tv.ui.player.OsdButton.PERFORMANCE)
}

@Composable
internal fun PerformanceOsdPanelEntry(onOpen: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember(context) { com.ambient.tv.ui.player.videoImagePreferences(context) }
    PlayerPanelEntry(Icons.Filled.Analytics, stringResource(R.string.performance_osd_title),
        stringResource(activationLabels[prefs.performanceOsdMode]), onOpen)
}

/** The global settings and every playback panel share the same rows and visibility rules. */
@Composable
internal fun PerformanceOsdControls(
    extraGraphMetrics: List<Pair<String, String>> = emptyList(),
    inSettings: Boolean = false,
    onShowNow: (() -> Unit)? = null,
    onOpenMetrics: (() -> Unit)? = null,
    onOpenGraphs: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val prefs = remember(context) { com.ambient.tv.ui.player.videoImagePreferences(context) }
    val session = performanceOsdSession()
    val mode = prefs.performanceOsdMode
    val on = stringResource(R.string.player_on)
    val off = stringResource(R.string.player_off)
    PerformanceSelect(inSettings, stringResource(R.string.performance_activation), mode.toString(),
        activationLabels.mapIndexed { i, label -> i.toString() to stringResource(label) }) { key ->
        key.toIntOrNull()?.let { next ->
            if (next != mode) {
                session?.reset()
                prefs.performanceOsdMode = next
            }
        }
    }
    if (extraGraphMetrics.any { it.first.startsWith("stream:") }) {
        com.ambient.tv.ui.player.StatisticsAuxiliaryCardControls(prefs, StatisticsCardKind.MOONLIGHT, inSettings)
        val streamChoices = extraGraphMetrics.filter { it.first.startsWith("stream:") }
        if (prefs.statisticsCardEnabled("moonlight", mode != 0))
        com.ambient.tv.ui.player.StatisticsGraphControls(prefs, StatisticsCardKind.MOONLIGHT, streamChoices,
            setOf(prefs.performanceGraphMetric.takeIf { key -> streamChoices.any { it.first == key } } ?: streamChoices.first().first),
            inSettings, fallback = if (prefs.performanceGraphCpu) 1 else 0)
    }
    if (mode == 0) return

    val player = if (inSettings) com.ambient.tv.ui.player.OsdPlayer.MEDIA
        else com.ambient.tv.ui.player.activeOsdPlayer ?: com.ambient.tv.ui.player.OsdPlayer.MEDIA
    val button = com.ambient.tv.ui.player.OsdButton.PERFORMANCE
    val hidden = com.ambient.tv.ui.player.osdHiddenButtons()
    val buttonVisible = com.ambient.tv.ui.player.osdButtonVisible(button, player, hidden)
    PerformanceToggle(inSettings, stringResource(R.string.performance_osd_button), buttonVisible, on, off) {
        com.ambient.tv.ui.player.setOsdButtonVisible(prefs, player, button, !buttonVisible)
    }
    if (!inSettings && session != null && onShowNow != null) {
        val revision = prefs.performanceActivationRevision
        val visible = session.visible(mode, revision)
        com.ambient.tv.ui.common.PlayerPanelAction(Icons.Filled.Analytics,
            stringResource(if (visible) R.string.performance_hide_now else R.string.performance_show_now),
            onClick = {
                session.setVisible(mode, !visible, revision)
                if (!visible) onShowNow()
            })
    }
    StatisticsCardDetailControl(prefs, StatisticsCardKind.HARDWARE, inSettings, onOpenMetrics = onOpenMetrics)
    com.ambient.tv.ui.player.StatisticsCardPositionControl(prefs, StatisticsCardKind.HARDWARE, inSettings)
    if (onOpenGraphs == null) {
        StatisticsOpacityControl(prefs, inSettings)
        StatisticsCombinedControl(prefs, inSettings)
        if (!inSettings) com.ambient.tv.ui.player.StatisticsProfileControls(prefs)
    }
    val intervals = listOf(500L, 1000L, 2000L, 5000L)
    PerformanceSelect(inSettings, stringResource(R.string.performance_osd_interval), prefs.performanceOsdInterval.toString(),
        intervals.map { it.toString() to stringResource(R.string.performance_osd_interval_value, it / 1000.0) }) {
        it.toLongOrNull()?.let { interval -> prefs.performanceOsdInterval = interval }
    }
    if (onOpenGraphs != null) {
        com.ambient.tv.ui.player.StatisticsNavigationEntry(
            stringResource(R.string.statistics_graphs_title), "", inSettings, onOpenGraphs,
        )
    } else HardwareStatisticsGraphControls(prefs, inSettings)
}

@Composable
internal fun StatisticsOpacityControl(prefs: com.ambient.tv.data.local.AppPreferences, inSettings: Boolean = false) {
    val opacities = ((0..100 step 10).toList() + prefs.performanceOsdOpacity).distinct().sorted()
    PerformanceSelect(inSettings, stringResource(R.string.performance_osd_opacity), prefs.performanceOsdOpacity.toString(),
        opacities.map { it.toString() to "$it %" }) {
        it.toIntOrNull()?.let { value -> prefs.performanceOsdOpacity = value }
    }
}

@Composable
internal fun HardwareStatisticsGraphControls(prefs: com.ambient.tv.data.local.AppPreferences, inSettings: Boolean = false) {
    val capabilities by produceState<List<String>?>(initialValue = null) {
        value = withContext(Dispatchers.IO) { performanceGraphCapabilities() }
    }
    capabilities?.let { available ->
        val hardwareChoices = available.map { it to performanceMetricLabel(it) }
        com.ambient.tv.ui.player.StatisticsGraphControls(prefs, StatisticsCardKind.HARDWARE, hardwareChoices,
            setOf(performanceGraphSelection(prefs.performanceGraphMetric, available)), inSettings,
            fallback = if (prefs.performanceGraphCpu) 1 else 0)
    }

}

/** Shared with independently enabled frame-drop graphs. */
@Composable
internal fun PerformanceHistoryControls(prefs: com.ambient.tv.data.local.AppPreferences, inSettings: Boolean = false, card: StatisticsCardKind = StatisticsCardKind.HARDWARE) {
    val on = stringResource(R.string.player_on)
    val off = stringResource(R.string.player_off)
        PerformanceSelect(inSettings, stringResource(R.string.performance_graph_window), prefs.statisticsGraphWindow(card.key).toString(),
            listOf(15, 30, 60, 120).map { it.toString() to "$it s" }) {
            it.toIntOrNull()?.let { value -> prefs.setStatisticsCardOption(card.key, "window", value) }
        }
        com.ambient.tv.ui.player.StatisticsOptionSelect(inSettings, stringResource(R.string.statistics_graph_height), prefs.statisticsGraphHeight(card.key).toString(),
            listOf(48, 76, 104).map { it.toString() to "$it dp" }) { key -> key.toIntOrNull()?.let { prefs.setStatisticsCardOption(card.key, "graphHeight", it) } }
        // Reduced devices scroll smoothly at a lower redraw rate, so the choice stays available.
        PerformanceToggle(inSettings, stringResource(R.string.performance_graph_smooth), prefs.statisticsGraphSmooth(card.key), on, off) {
            prefs.setStatisticsCardOption(card.key, "smooth", if (prefs.statisticsGraphSmooth(card.key)) 0 else 1)
        }
        PerformanceToggle(inSettings, stringResource(R.string.performance_graph_calm), prefs.statisticsGraphCalm(card.key), on, off) {
            prefs.setStatisticsCardOption(card.key, "calm", if (prefs.statisticsGraphCalm(card.key)) 0 else 1)
        }
        PerformanceToggle(inSettings, stringResource(R.string.performance_graph_auto_scale), prefs.statisticsGraphAutoScale(card.key), on, off) {
            prefs.setStatisticsCardOption(card.key, "scale", if (prefs.statisticsGraphAutoScale(card.key)) 0 else 1)
        }
}

@Composable
private fun PerformanceSelect(inSettings: Boolean, label: String, selected: String,
    options: List<Pair<String, String>>, onSelected: (String) -> Unit) {
    if (inSettings) {
        com.ambient.tv.ui.settings.SettingsSelect(label = label, icon = Icons.Filled.Analytics,
            options = options.map { (key, text) ->
                com.ambient.tv.ui.settings.SettingsSelectOption(text, key == selected, { onSelected(key) })
            })
    } else {
        com.ambient.tv.ui.common.PlayerDropUpSelector(icon = Icons.Filled.Analytics, label = label,
            value = options.firstOrNull { it.first == selected }?.second.orEmpty(),
            options = options, selectedKey = selected, onSelected = onSelected)
    }
}

@Composable
private fun PerformanceToggle(inSettings: Boolean, label: String, checked: Boolean,
    on: String, off: String, toggle: () -> Unit) {
    if (inSettings) com.ambient.tv.ui.common.TvSettingRow(title = label, body = "",
        checked = checked, onCheckedChange = { toggle() })
    else PlayerPanelEntry(Icons.Filled.Analytics, label, if (checked) on else off, toggle)
}

private data class HardwareSample(val appCpu: Double?, val totalRam: Long, val availableRam: Long,
    val pssKb: Long?, val thermal: Int?, val counters: DeviceCounters)

@Composable
internal fun BoxScope.PerformanceOsd(
    gaming: Boolean = false,
    // Optional telemetry supplied by a dedicated playback engine; no engine dependency here.
    externalContent: (@Composable (level: Int) -> Unit)? = null,
    externalTopLeftOccupied: Boolean = false,
    externalGraphMetrics: Set<String> = emptySet(),
    externalGraphContent: (@Composable (metric: String) -> Unit)? = null,
    mediaPlayback: Boolean = true,
    draw: Boolean = true,
    avoidBottom: Boolean = false,
) {
    val context = LocalContext.current
    val prefs = remember(context) { com.ambient.tv.ui.player.videoImagePreferences(context) }
    val hardwareVisible = performanceOsdVisible(prefs)
    val streaming = externalContent != null && externalGraphMetrics.any { it.startsWith("stream:") }
    val streamingVisible = streaming && prefs.statisticsCardEnabled("moonlight", hardwareVisible)
    val selection = statisticsCardSelection(prefs, StatisticsCardKind.HARDWARE)
    val coreSelection = statisticsCardSelection(prefs, StatisticsCardKind.CORES)
    val threadSelection = statisticsCardSelection(prefs, StatisticsCardKind.THREADS)
    val coreVisible = prefs.statisticsCardEnabled("cores", hardwareVisible && selection.level in 2..3) && (coreSelection.hasMetrics || prefs.statisticsGraphMode("cores", 0) != 0)
    val threadVisible = prefs.statisticsCardEnabled("threads", hardwareVisible && selection.level == 3) && (threadSelection.hasMetrics || prefs.statisticsGraphMode("threads", 0) != 0)
    if ((!hardwareVisible && !coreVisible && !threadVisible && !streamingVisible) || !LocalPerformanceOsdAllowed.current || !draw) return
    if (!coreVisible && !threadVisible && !selection.hasMetrics && prefs.statisticsGraphMode("hardware", if (prefs.performanceGraphCpu) 1 else 0) == 0 && externalContent == null) return
    val navigation = com.ambient.tv.ui.common.LocalPlayerPanelNavigation.current
        ?: com.ambient.tv.ui.player.LocalPlayerChromeState.current?.panels
    val panel = navigation?.panel
    if (panel == com.ambient.tv.ui.common.UnifiedPlayerPanel.DETAILS) return
    val drawerOpen = LocalPerformanceDrawerOpen.current || navigation?.externalPage != null ||
        (panel != null && panel != com.ambient.tv.ui.common.UnifiedPlayerPanel.NONE)
    val configuration = LocalConfiguration.current
    val windowDp = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp().value.toInt() }
        .takeIf { it > 0 } ?: configuration.screenWidthDp
    val panelWidth = if (drawerOpen) com.ambient.tv.ui.common.referenceRightPanelWidthDp(
        windowDp, com.ambient.tv.ui.mobile.LocalHandheldUi.current,
        configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
    ).toInt() else 0
    val availableWidth = performanceOverlayAvailableWidth(windowDp, panelWidth)
    // Portrait drawers can fill the window. Never collect data for an entirely covered overlay.
    if (drawerOpen && availableWidth < 96) return
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val lifecycleState by lifecycle.currentStateFlow.collectAsState()
    if (!lifecycleState.isAtLeast(Lifecycle.State.RESUMED)) return
    val requestedMetric = prefs.performanceGraphMetric
    val hardwareGraphMode = prefs.statisticsGraphMode("hardware", if (prefs.performanceGraphCpu) 1 else 0)
    val graphEnabled = hardwareVisible && hardwareGraphMode != 0
    val supported by produceState(initialValue = basePerformanceGraphMetrics(), key1 = graphEnabled) {
        if (graphEnabled) value = withContext(Dispatchers.IO) { performanceGraphCapabilities() }
    }
    val graphDefault = performanceGraphSelection(requestedMetric, supported)
    val selectedHardwareGraphs = supported.filter { prefs.statisticsGraphSelected("hardware", it, it == graphDefault) }.toSet()
    val collectGraphs = if (!graphEnabled) emptyList() else when (hardwareGraphMode) {
        1 -> supported.filter { it in selectedHardwareGraphs }.take(1)
        2 -> supported.filter { it in selectedHardwareGraphs }
        3 -> supported.filter { it in setOf("app_cpu", "system_cpu", "gpu", "ram") }
        else -> supported.filter { !it.startsWith("core:") }
    }
    if (streamingVisible) {
        val streamPlacement = rememberStatisticsCardPlacement(StatisticsCardKind.MOONLIGHT, prefs.statisticsCardPosition("moonlight"),
            avoidBottom = avoidBottom, drawerOpenOverride = drawerOpen, externalTopLeftOccupied = externalTopLeftOccupied)
        val streamSelection = statisticsCardSelection(prefs, StatisticsCardKind.MOONLIGHT)
        val streamMode = prefs.statisticsGraphMode("moonlight", if (prefs.performanceGraphCpu) 1 else 0)
        val streamKeys = externalGraphMetrics.sorted()
        val streamDefault = requestedMetric.takeIf { it in streamKeys } ?: streamKeys.first()
        val selectedKeys = com.ambient.tv.ui.player.selectedStatisticsGraphs(streamMode, streamKeys,
            streamKeys.filter { prefs.statisticsGraphSelected("moonlight", it, it == streamDefault) }.toSet(),
            streamKeys.filter { it in setOf("stream:rtt", "stream:network_gap", "stream:callback_deficit") }.toSet(),
            streamKeys.toSet())
        StatisticsPagedColumn(Modifier.align(androidx.compose.ui.AbsoluteAlignment.TopLeft).then(streamPlacement.modifier())
            .widthIn(max = 300.dp).statisticsCardSurface(prefs.performanceOsdOpacity, streamPlacement.combined),
            streamPlacement.maxHeight, streamPlacement.position != null) {
            StatisticsCardTitle(StatisticsCardKind.MOONLIGHT)
            CompositionLocalProvider(com.ambient.tv.ui.player.LocalStatisticsEngineMetricFilter provides (streamSelection::shows)) {
                if (streamSelection.hasMetrics) externalContent(streamSelection.collectionLevel)
            }
            CompositionLocalProvider(com.ambient.tv.ui.player.LocalStatisticsGraphCard provides StatisticsCardKind.MOONLIGHT,
                com.ambient.tv.ui.player.LocalStatisticsEngineIssuesOnly provides (streamMode == 4)) {
                selectedKeys.forEach { graph -> key(graph) {
                    com.ambient.tv.ui.player.StatisticsGraphPageBox(Modifier.width(minOf(240.dp, streamPlacement.maxWidth))) { externalGraphContent?.invoke(graph) }
                } }
            }
        }
    }
    if (!hardwareVisible && !coreVisible && !threadVisible) return
    val level = selection.collectionLevel
    val needsMedia = mediaPlayback && !gaming && externalContent == null &&
        hardwareMediaMetricsRequested(hardwareVisible, selection::shows)
    val playback = if (needsMedia) rememberPlaybackDiagnosticsScope() else null
    val handle = if (playback?.canSample == true) BackgroundPlaybackSession.activeHandle() else null
    val session = playbackProfileAudio(handle)
    val windowHeight = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp().value.toInt() }
        .takeIf { it > 0 } ?: configuration.screenHeightDp
    val heightBudget = performanceHeightBudget(windowHeight, avoidBottom)
    if (heightBudget < 80) return
    val hasVideo = session?.audioOnly != true && playback?.hasVideo == true
    val threadGraphsEnabled = threadVisible && prefs.statisticsGraphMode("threads", 0) != 0
    val interval = minOf(prefs.statisticsCardInterval("hardware"),
        if (coreVisible && prefs.statisticsGraphMode("cores", 0) != 0) prefs.statisticsCardInterval("cores", 1000L) else Long.MAX_VALUE,
        if (threadVisible && prefs.statisticsGraphMode("threads", 0) != 0) prefs.statisticsCardInterval("threads", 1000L) else Long.MAX_VALUE)
    val showMediaFps = hasVideo && session?.showFpsOverlay != true && session?.performanceHint != true
    val mediaDemand = mediaPerformanceDemand(level, hasVideo, showMediaFps, selection::shows)
    val media = rememberMediaPerformance(handle, level, hasVideo,
        prefs.statisticsCardInterval("hardware"), mediaDemand, playback)
    val demand = remember(hardwareVisible, selection, collectGraphs, coreVisible, threadVisible) {
        hardwareSamplingDemand(hardwareVisible, selection::shows, collectGraphs, coreVisible, threadVisible)
    }
    val currentDemand by rememberUpdatedState(demand)
    var sample by remember { mutableStateOf<HardwareSample?>(null) }
    var history by remember(collectGraphs) { mutableStateOf<Map<String, List<FrameDropHistoryPoint>>>(emptyMap()) }
    LaunchedEffect(interval, level, context, lifecycle, collectGraphs, coreVisible, threadVisible, threadSelection.level, threadGraphsEnabled) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
        sample = null
        history = emptyMap()
        val app = context.applicationContext
        val am = app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val power = app.getSystemService(Context.POWER_SERVICE) as PowerManager
        val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        val counters = HardwarePerformanceCounters()
        var previous: PerformanceCpuReading? = null
        val pssCache = PssSampleCache()
        while (isActive) {
            // Read the latest demand once per sample. Metric toggles do not reset
            // unrelated graph history or restart the existing lifecycle timer.
            val requested = currentDemand
            val result = withContext(Dispatchers.IO) {
                val now = SystemClock.elapsedRealtime()
                val reading = if (requested.appCpu) PerformanceCpuReading(now, Process.getElapsedCpuTime()) else null
                val cpu = reading?.let { processCpuPercent(previous, it, cores) }
                previous = reading
                val memory = if (requested.systemMemory) ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) } else null
                val pss = pssCache.sample(requested.appMemory, now) {
                    runCatching { Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss.toLong() }.getOrNull()
                }
                HardwareSample(cpu, memory?.totalMem ?: 0L, memory?.availMem ?: 0L, pss,
                    if (requested.thermal && android.os.Build.VERSION.SDK_INT >= 29) power.currentThermalStatus else null,
                    counters.sample(now, detailed = false,
                        coresRequested = requested.cores, threadsRequested = requested.threads,
                        allThreads = threadSelection.level in 3..4 || threadGraphsEnabled,
                        cpuRequested = requested.cpu, gpuRequested = requested.gpu,
                        gpuClockRequested = requested.gpuClock, coreClocksRequested = requested.coreClocks))
            }
            sample = result
            val now = SystemClock.elapsedRealtime()
            if (collectGraphs.isNotEmpty()) history = collectGraphs.associateWith { metric ->
                appendBoundedFrameHistory(history[metric].orEmpty(), FrameDropHistoryPoint(now, result.graphValue(metric), false))
            }
            delay(interval)
        }
        }
    }
    val current = sample ?: return
    val cpu = current.appCpu?.let { String.format(Locale.getDefault(), "%.0f %%", it) } ?: "–"
    val pss = current.pssKb?.let { String.format(Locale.getDefault(), "%.0f MiB", it / 1024.0) } ?: "–"
    if (hardwareVisible && (selection.hasMetrics || graphEnabled || (externalContent != null && !streaming))) {
    val placement = rememberStatisticsCardPlacement(StatisticsCardKind.HARDWARE, prefs.performanceOsdPosition,
        avoidBottom = avoidBottom, drawerOpenOverride = drawerOpen, externalTopLeftOccupied = externalTopLeftOccupied)
    StatisticsPagedColumn(Modifier.align(androidx.compose.ui.AbsoluteAlignment.TopLeft).then(placement.modifier()).widthIn(max = 300.dp)
        .statisticsCardSurface(prefs.performanceOsdOpacity, placement.combined), placement.maxHeight, placement.position != null) {
        StatisticsCardTitle(StatisticsCardKind.HARDWARE)
        if (selection.shows("appCpu")) PerformanceLine(stringResource(R.string.performance_osd_app_cpu), cpu)
        if (selection.shows("appRam")) PerformanceLine(stringResource(R.string.performance_osd_app_ram), pss)
        if (externalContent != null && !streaming) externalContent(level)
        else MediaPerformanceLines(media, level,
            showFps = showMediaFps,
            hasVideo = hasVideo, visible = selection::shows)
        if (level >= 1) {
            if (selection.shows("systemCpu")) current.counters.systemCpu?.let { PerformanceLine(stringResource(R.string.performance_osd_system_cpu), percent(it)) }
            if (selection.shows("gpu")) current.counters.gpuBusy?.let { PerformanceLine("GPU", percent(it)) }
            if (selection.shows("ram") && current.totalRam > 0) PerformanceLine(stringResource(R.string.performance_osd_system_ram),
                String.format(Locale.getDefault(), "%.1f / %.1f GiB",
                    (current.totalRam - current.availableRam).coerceAtLeast(0) / 1073741824.0, current.totalRam / 1073741824.0))
            if (selection.shows("thermal")) current.thermal?.let { status ->
                PerformanceLine(stringResource(R.string.performance_osd_thermal),
                    stringResource(when (status) {
                        0 -> R.string.performance_osd_thermal_normal
                        1, 2 -> R.string.performance_osd_thermal_warm
                        else -> R.string.performance_osd_thermal_hot
                    }))
            }
        }
        for (metric in collectGraphs) key(metric) {
            val points = history[metric].orEmpty()
            if (points.any { it.percent != null } &&
                (hardwareGraphMode != 4 || (points.lastOrNull()?.percent ?: 0.0) >= 90.0)) {
                com.ambient.tv.ui.player.StatisticsGraphPageBox(Modifier.width(minOf(240.dp, placement.maxWidth))) {
                    PlaybackFrameDropHistory(points, Locale.getDefault(), performanceMetricLabel(metric), utilization = true,
                        graphHeight = if (heightBudget < 300) 48.dp else 104.dp, card = StatisticsCardKind.HARDWARE)
                }
            }
        }
        if (level == 2) {
            if (selection.shows("gpuClock")) current.counters.gpuKhz?.let { PerformanceLine(stringResource(R.string.performance_osd_gpu_clock), frequency(it)) }
        }
    }
    }
    if (coreVisible) {
        val series = rememberStatisticsGraphSeries(prefs, StatisticsCardKind.CORES, context) {
            current.counters.cores.flatMap { core -> listOf(
                StatisticsGraphValue("usage:${core.id}", "coreUsage", "CPU ${core.id}", "%", core.busy, issue = (core.busy ?: 0.0) >= 90.0),
                StatisticsGraphValue("clock:${core.id}", "coreClock", "CPU ${core.id}", "GHz", core.khz?.div(1_000_000.0))) }
        }
        val visibleCores = current.counters.cores.filter { core ->
            (coreSelection.shows("coreUsage") && core.busy != null) ||
            (coreSelection.shows("coreClock") && core.khz != null) ||
            (coreSelection.shows("coreMax") && core.maximumKhz != null)
        }
        if (visibleCores.isNotEmpty() || series.isNotEmpty()) {
            val corePlacement = rememberStatisticsCardPlacement(StatisticsCardKind.CORES, prefs.statisticsCardPosition("cores"),
                avoidBottom = avoidBottom, drawerOpenOverride = drawerOpen, externalTopLeftOccupied = externalTopLeftOccupied)
            StatisticsPagedColumn(Modifier.align(androidx.compose.ui.AbsoluteAlignment.TopLeft).then(corePlacement.modifier())
                .widthIn(max = 300.dp).statisticsCardSurface(prefs.performanceOsdOpacity, corePlacement.combined),
                corePlacement.maxHeight, corePlacement.position != null) {
                StatisticsCardTitle(StatisticsCardKind.CORES)
                for (core in visibleCores) {
                    val details = listOfNotNull(core.busy?.takeIf { coreSelection.shows("coreUsage") }?.let(::percent),
                        core.khz?.takeIf { coreSelection.shows("coreClock") }?.let(::frequency),
                        core.maximumKhz?.takeIf { coreSelection.shows("coreMax") }?.let { " / " + frequency(it) }).joinToString("  ")
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        PerformanceLine("CPU ${core.id}", details)
                        if (coreSelection.shows("coreUsage")) core.busy?.let { PerformanceLoadBar(it, modifier = Modifier.width(36.dp)) }
                    }
                }
                StatisticsAdditionalGraphs(series, StatisticsCardKind.CORES, corePlacement)
            }
        }
    }
    if (threadVisible) {
        val series = rememberStatisticsGraphSeries(prefs, StatisticsCardKind.THREADS, context) {
            current.counters.threads.take(if (threadSelection.level in 3..4) 64 else 6).map { thread ->
                StatisticsGraphValue("thread:${thread.id}:${thread.start}", "threadUsage", "${thread.name} · ${thread.id}", "%", thread.busy, issue = thread.busy >= 90.0)
            } + StatisticsGraphValue("count", "threadCount", stringResource(R.string.statistics_graph_thread_count), "", current.counters.threadCount?.toDouble())
        }
        if (current.counters.threads.isNotEmpty() && threadSelection.hasMetrics || series.isNotEmpty()) {
        val threadPlacement = rememberStatisticsCardPlacement(StatisticsCardKind.THREADS, prefs.statisticsCardPosition("threads"),
            avoidBottom = avoidBottom, drawerOpenOverride = drawerOpen, externalTopLeftOccupied = externalTopLeftOccupied)
        StatisticsPagedColumn(Modifier.align(androidx.compose.ui.AbsoluteAlignment.TopLeft).then(threadPlacement.modifier())
            .widthIn(max = 300.dp).statisticsCardSurface(prefs.performanceOsdOpacity, threadPlacement.combined),
            threadPlacement.maxHeight, threadPlacement.position != null) {
            StatisticsCardTitle(StatisticsCardKind.THREADS)
            if (threadSelection.hasMetrics) current.counters.threads.take(if (threadSelection.level in 3..4) Int.MAX_VALUE else 6).forEach { PerformanceLine(it.name, percent(it.busy)) }
            StatisticsAdditionalGraphs(series, StatisticsCardKind.THREADS, threadPlacement)
        }
        }
    }
}
/** Collect only diagnostics ownership/format changes, never position or status ticks. */
@Composable
internal fun rememberPlaybackDiagnosticsScope(): PlaybackDiagnosticsScope {
    val source = BackgroundPlaybackSession.snapshot
    val scopes = remember(source) { source.diagnosticsScopes() }
    return scopes.collectAsState(initial = source.value.diagnosticsScope()).value
}

/** Unsupported dedicated-engine choices fall back locally, without rewriting shared preferences. */
internal fun performanceGraphSelection(requested: String, supported: List<String>): String =
    requested.takeIf { it in supported } ?: "app_cpu"

private fun HardwareSample.graphValue(metric: String): Double? = when (metric) {
    "app_cpu" -> appCpu
    "system_cpu" -> counters.systemCpu
    "gpu" -> counters.gpuBusy
    "ram" -> if (totalRam > 0) ((totalRam - availableRam) * 100.0 / totalRam).coerceIn(0.0, 100.0) else null
    "app_ram" -> if (totalRam > 0) pssKb?.let { (it * 1024.0 * 100 / totalRam).coerceIn(0.0, 100.0) } else null
    else -> metric.substringAfter(':').toIntOrNull()?.let { id -> counters.cores.firstOrNull { it.id == id }?.busy }
}

@Composable
private fun performanceMetricLabel(metric: String): String = when (metric) {
    "app_cpu" -> stringResource(R.string.performance_osd_app_cpu)
    "system_cpu" -> stringResource(R.string.performance_osd_system_cpu)
    "gpu" -> "GPU"
    "ram" -> stringResource(R.string.performance_osd_system_ram)
    "app_ram" -> stringResource(R.string.performance_graph_app_ram_share)
    else -> "CPU ${metric.substringAfter(':')}"
}

private fun percent(value: Double) = String.format(Locale.getDefault(), "%.0f %%", value)
private fun frequency(khz: Long) = String.format(Locale.getDefault(), "%.2f GHz", khz / 1000000.0)

@Composable
internal fun PerformanceLine(label: String, value: String) {
    Text("$label  $value", color = Color.White, fontSize = 11.sp, lineHeight = 14.sp, fontFamily = FontFamily.Monospace, maxLines = 3)
}

@Composable
private fun PerformanceLoadBar(value: Double, modifier: Modifier = Modifier.width(100.dp)) {
    Canvas(modifier.height(3.dp)) {
        drawRect(Color.White.copy(alpha = 0.18f))
        drawRect(if (value >= 90) com.ambient.tv.ui.common.AppStatusColors.error else if (value >= 60) com.ambient.tv.ui.common.AppStatusColors.warning else com.ambient.tv.ui.common.AppStatusColors.ok,
            size = Size(size.width * (value / 100).coerceIn(0.0, 1.0).toFloat(), size.height))
    }
}
