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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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

@Composable
internal fun PerformanceOsdButton() {
    val context = LocalContext.current
    val prefs = remember(context) { com.ambient.tv.ui.player.videoImagePreferences(context) }
    PlayerIconButton(Icons.Filled.Speed, stringResource(R.string.performance_osd_title),
        { prefs.performanceOsdEnabled = !prefs.performanceOsdEnabled },
        selected = prefs.performanceOsdEnabled, osd = com.ambient.tv.ui.player.OsdButton.PERFORMANCE)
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
internal fun BoxScope.PerformanceOsd() {
    val context = LocalContext.current
    val prefs = remember(context) { com.ambient.tv.ui.player.videoImagePreferences(context) }
    if (!prefs.performanceOsdEnabled) return
    val level = prefs.performanceOsdLevel
    val interval = prefs.performanceOsdInterval
    var sample by remember { mutableStateOf<HardwareSample?>(null) }
    LaunchedEffect(interval, level, context) {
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
            delay(interval)
        }
    }
    val current = sample ?: return
    val cpu = current.appCpu?.let { String.format(Locale.getDefault(), "%.0f %%", it) } ?: "–"
    val pss = current.pssKb?.let { String.format(Locale.getDefault(), "%.0f MiB", it / 1024.0) } ?: "–"
    Column(Modifier.align(Alignment.TopEnd).padding(24.dp).background(Color.Black.copy(alpha = 0.72f),
        RoundedCornerShape(6.dp)).padding(8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        PerformanceLine(stringResource(R.string.performance_osd_app_cpu), cpu)
        PerformanceLine(stringResource(R.string.performance_osd_app_ram), pss)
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
        if (level == 2) {
            current.counters.gpuKhz?.let { PerformanceLine(stringResource(R.string.performance_osd_gpu_clock), frequency(it)) }
            current.counters.cores.take(16).forEach { core ->
                val details = listOfNotNull(core.busy?.let(::percent), core.khz?.let(::frequency),
                    core.maximumKhz?.let { " / " + frequency(it) }).joinToString("  ")
                PerformanceLine("CPU ${core.id}", details)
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
private fun PerformanceLine(label: String, value: String) {
    Text("$label  $value", color = Color.White, fontSize = 11.sp, lineHeight = 14.sp)
}
