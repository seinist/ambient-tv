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
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.font.FontFamily
import com.ambient.tv.ui.player.BackgroundPlaybackSession
import com.ambient.tv.ui.player.playbackProfileAudio
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.ambient.tv.ui.player.FrameDropHistoryPoint
import com.ambient.tv.ui.player.PlaybackFrameDropHistory
import com.ambient.tv.ui.player.FRAME_DROP_HISTORY_MAX_WINDOW_MS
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

internal val LocalPerformancePanelOpen = compositionLocalOf<(() -> Unit)?> { null }

@Composable
internal fun PerformanceOsdButton() {
    val context = LocalContext.current
    val prefs = remember(context) { com.ambient.tv.ui.player.videoImagePreferences(context) }
    val nav = com.ambient.tv.ui.common.LocalPlayerPanelNavigation.current
    val open = LocalPerformancePanelOpen.current ?: nav?.let { { it.open(com.ambient.tv.ui.common.UnifiedPlayerPanel.PERFORMANCE) } }
    PlayerIconButton(Icons.Filled.Speed, stringResource(R.string.performance_osd_title),
        { prefs.performanceOsdEnabled = !prefs.performanceOsdEnabled },
        selected = prefs.performanceOsdEnabled, osd = com.ambient.tv.ui.player.OsdButton.PERFORMANCE,
        onLongClick = open)
}

@Composable
internal fun PerformanceOsdPanelEntry(onOpen: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember(context) { com.ambient.tv.ui.player.videoImagePreferences(context) }
    PlayerPanelEntry(Icons.Filled.Speed, stringResource(R.string.performance_osd_title),
        stringResource(if (prefs.performanceOsdEnabled) R.string.player_on else R.string.player_off), onOpen)
}

@Composable
internal fun PerformanceOsdControls() {
    val context = LocalContext.current
    val prefs = remember(context) { com.ambient.tv.ui.player.videoImagePreferences(context) }
    val on = stringResource(R.string.player_on)
    val off = stringResource(R.string.player_off)
    PlayerPanelEntry(Icons.Filled.Speed, stringResource(R.string.performance_osd_title),
        if (prefs.performanceOsdEnabled) on else off, { prefs.performanceOsdEnabled = !prefs.performanceOsdEnabled })
    val levels = listOf(R.string.performance_osd_compact, R.string.performance_osd_normal, R.string.performance_osd_detailed)
    com.ambient.tv.ui.common.PlayerDropUpSelector(
        icon = Icons.Filled.Speed, label = stringResource(R.string.performance_osd_mode),
        value = stringResource(levels[prefs.performanceOsdLevel]),
        options = levels.mapIndexed { i, label -> i.toString() to stringResource(label) },
        selectedKey = prefs.performanceOsdLevel.toString(),
        onSelected = { it.toIntOrNull()?.let { level -> prefs.performanceOsdLevel = level } })
    val positions = listOf(R.string.performance_osd_top_left, R.string.performance_osd_top_right,
        R.string.performance_osd_bottom_left, R.string.performance_osd_bottom_right)
    com.ambient.tv.ui.common.PlayerDropUpSelector(icon = Icons.Filled.Speed,
        label = stringResource(R.string.performance_osd_position), value = stringResource(positions[prefs.performanceOsdPosition]),
        options = positions.mapIndexed { i, label -> i.toString() to stringResource(label) },
        selectedKey = prefs.performanceOsdPosition.toString(),
        onSelected = { it.toIntOrNull()?.let { pos -> prefs.performanceOsdPosition = pos } })
    val opacities = (0..100 step 10).toList()
    com.ambient.tv.ui.common.PlayerDropUpSelector(icon = Icons.Filled.Speed,
        label = stringResource(R.string.performance_osd_opacity), value = "${prefs.performanceOsdOpacity} %",
        options = opacities.map { it.toString() to "$it %" }, selectedKey = prefs.performanceOsdOpacity.toString(),
        onSelected = { it.toIntOrNull()?.let { value -> prefs.performanceOsdOpacity = value } })
    val windows = listOf(15, 30, 60, 120)
    com.ambient.tv.ui.common.PlayerDropUpSelector(icon = Icons.Filled.Speed,
        label = stringResource(R.string.performance_graph_window), value = "${prefs.performanceGraphWindowSeconds} s",
        options = windows.map { it.toString() to "$it s" }, selectedKey = prefs.performanceGraphWindowSeconds.toString(),
        onSelected = { it.toIntOrNull()?.let { value -> prefs.performanceGraphWindowSeconds = value } })
    PlayerPanelEntry(Icons.Filled.Speed, stringResource(R.string.performance_graph_smooth),
        if (prefs.performanceGraphSmooth) on else off, { prefs.performanceGraphSmooth = !prefs.performanceGraphSmooth })
    PlayerPanelEntry(Icons.Filled.Speed, stringResource(R.string.performance_graph_auto_scale),
        if (prefs.performanceGraphAutoScale) on else off, { prefs.performanceGraphAutoScale = !prefs.performanceGraphAutoScale })
    PlayerPanelEntry(Icons.Filled.Speed, stringResource(R.string.performance_graph_cpu),
        if (prefs.performanceGraphCpu) on else off, { prefs.performanceGraphCpu = !prefs.performanceGraphCpu })
    val intervals = listOf(500L, 1000L, 2000L, 5000L)
    com.ambient.tv.ui.common.PlayerDropUpSelector(
        icon = Icons.Filled.Speed, label = stringResource(R.string.performance_osd_interval),
        value = stringResource(R.string.performance_osd_interval_value, prefs.performanceOsdInterval / 1000.0),
        options = intervals.map { it.toString() to stringResource(R.string.performance_osd_interval_value, it / 1000.0) },
        selectedKey = prefs.performanceOsdInterval.toString(),
        onSelected = { it.toLongOrNull()?.let { interval -> prefs.performanceOsdInterval = interval } })
}

private data class HardwareSample(val appCpu: Double?, val totalRam: Long, val availableRam: Long,
    val pssKb: Long?, val thermal: Int?, val counters: DeviceCounters)

@Composable
internal fun BoxScope.PerformanceOsd(gaming: Boolean = false) {
    val context = LocalContext.current
    val prefs = remember(context) { com.ambient.tv.ui.player.videoImagePreferences(context) }
    if (!prefs.performanceOsdEnabled) return
    val level = prefs.performanceOsdLevel
    val playback by BackgroundPlaybackSession.snapshot.collectAsState()
    val handle = if (!gaming && playback.active && !playback.replacingSource) BackgroundPlaybackSession.activeHandle() else null
    val session = playbackProfileAudio(handle)
    val media = rememberMediaPerformance(handle, level == 2)
    val interval = prefs.performanceOsdInterval
    var sample by remember { mutableStateOf<HardwareSample?>(null) }
    var history by remember { mutableStateOf<List<FrameDropHistoryPoint>>(emptyList()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(interval, level, context, lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
        sample = null
        history = emptyList()
        val app = context.applicationContext
        val am = app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val power = app.getSystemService(Context.POWER_SERVICE) as PowerManager
        val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
        val counters = HardwarePerformanceCounters()
        var previous: PerformanceCpuReading? = null
        var lastPss = Long.MIN_VALUE
        var pss: Long? = null
        while (isActive) {
            val result = withContext(Dispatchers.IO) {
                val now = SystemClock.elapsedRealtime()
                val reading = PerformanceCpuReading(now, Process.getElapsedCpuTime())
                val cpu = processCpuPercent(previous, reading, cores)
                previous = reading
                val memory = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
                if (lastPss == Long.MIN_VALUE || now - lastPss >= 5000) {
                    pss = runCatching { Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }.totalPss.toLong() }.getOrNull()
                    lastPss = now
                }
                HardwareSample(cpu, memory.totalMem, memory.availMem, pss,
                    if (android.os.Build.VERSION.SDK_INT >= 29) power.currentThermalStatus else null,
                    counters.sample(now, level == 2))
            }
            sample = result
            val now = SystemClock.elapsedRealtime()
            history = (history + FrameDropHistoryPoint(now, result.appCpu, false))
                .filter { it.realtimeMs >= now - FRAME_DROP_HISTORY_MAX_WINDOW_MS }.takeLast(241)
            delay(interval)
        }
        }
    }
    val current = sample ?: return
    val cpu = current.appCpu?.let { String.format(Locale.getDefault(), "%.0f %%", it) } ?: "–"
    val pss = current.pssKb?.let { String.format(Locale.getDefault(), "%.0f MiB", it / 1024.0) } ?: "–"
    val occupied = !gaming && (session?.performanceHint == true || session?.showFpsOverlay == true || session?.showFrameDropOverlay == true)
    val position = hardwareOverlayPosition(prefs.performanceOsdPosition, occupied)
    val alignment = listOf(Alignment.TopStart, Alignment.TopEnd, Alignment.BottomStart, Alignment.BottomEnd)[position]
    Column(Modifier.align(alignment).padding(24.dp).widthIn(max = 300.dp).background(Color.Black.copy(alpha = prefs.performanceOsdOpacity / 100f),
        RoundedCornerShape(6.dp)).padding(8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        PerformanceLine(stringResource(R.string.performance_osd_app_cpu), cpu)
        PerformanceLine(stringResource(R.string.performance_osd_app_ram), pss)
        MediaPerformanceLines(media, level, showFps = session?.showFpsOverlay != true && session?.performanceHint != true)
        current.counters.systemCpu?.let { PerformanceLine(stringResource(R.string.performance_osd_system_cpu), percent(it)) }
        current.counters.gpuBusy?.let { PerformanceLine("GPU", percent(it)) }
        if (level >= 1) {
            if (current.totalRam > 0) PerformanceLine(stringResource(R.string.performance_osd_system_ram),
                String.format(Locale.getDefault(), "%.1f / %.1f GiB",
                    (current.totalRam - current.availableRam).coerceAtLeast(0) / 1073741824.0, current.totalRam / 1073741824.0))
            current.thermal?.let { status ->
                PerformanceLine(stringResource(R.string.performance_osd_thermal),
                    stringResource(when (status) {
                        0 -> R.string.performance_osd_thermal_normal
                        1, 2 -> R.string.performance_osd_thermal_warm
                        else -> R.string.performance_osd_thermal_hot
                    }))
            }
        }
        if (prefs.performanceGraphCpu) {
            Box(Modifier.width(240.dp)) {
                PlaybackFrameDropHistory(history, Locale.getDefault(), stringResource(R.string.performance_graph_cpu), utilization = true)
            }
        }
        if (level == 2) {
            current.counters.gpuKhz?.let { PerformanceLine(stringResource(R.string.performance_osd_gpu_clock), frequency(it)) }
            current.counters.cores.take(16).forEach { core ->
                val details = listOfNotNull(core.busy?.let(::percent), core.khz?.let(::frequency),
                    core.maximumKhz?.let { " / " + frequency(it) }).joinToString("  ")
                PerformanceLine("CPU ${core.id}", details)
                core.busy?.let { PerformanceLoadBar(it) }
            }
            if (current.counters.threads.isNotEmpty()) {
                Text(stringResource(R.string.performance_osd_threads), color = Color.White, fontSize = 11.sp)
                current.counters.threads.forEach { PerformanceLine(it.name.take(28), percent(it.busy)) }
            }
        }
    }
}
private fun percent(value: Double) = String.format(Locale.getDefault(), "%.0f %%", value)
private fun frequency(khz: Long) = String.format(Locale.getDefault(), "%.2f GHz", khz / 1000000.0)

@Composable
internal fun PerformanceLine(label: String, value: String) {
    Text("$label  $value", color = Color.White, fontSize = 11.sp, lineHeight = 14.sp, fontFamily = FontFamily.Monospace, maxLines = 1)
}

@Composable
private fun PerformanceLoadBar(value: Double) {
    Canvas(Modifier.width(100.dp).height(3.dp)) {
        drawRect(Color.White.copy(alpha = 0.18f))
        drawRect(if (value >= 90) Color(0xFFEF5350) else if (value >= 60) Color(0xFFFFB74D) else Color(0xFF81C995),
            size = Size(size.width * (value / 100).coerceIn(0.0, 1.0).toFloat(), size.height))
    }
}
