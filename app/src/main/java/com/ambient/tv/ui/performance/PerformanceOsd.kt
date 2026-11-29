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

private data class OsdConfig(val enabled: Boolean, val button: Boolean, val level: Int, val interval: Long)
private object PerformanceOsdSettings {
    private var state by mutableStateOf<OsdConfig?>(null)
    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("performance_osd", Context.MODE_PRIVATE)
    fun read(context: Context): OsdConfig = state ?: prefs(context).let {
        OsdConfig(it.getBoolean("enabled", false), it.getBoolean("button", false),
            it.getInt("level", 1).coerceIn(0, 2), it.getLong("interval", 1000L).coerceIn(500L, 5000L))
    }
    fun set(context: Context, config: OsdConfig) {
        state = config
        prefs(context).edit().putBoolean("enabled", config.enabled).putBoolean("button", config.button)
            .putInt("level", config.level).putLong("interval", config.interval).apply()
    }
}

@Composable
internal fun PerformanceOsdButton() {
    val context = LocalContext.current
    val config = PerformanceOsdSettings.read(context)
    if (!config.button) return
    PlayerIconButton(Icons.Filled.Speed, stringResource(R.string.performance_osd_title),
        { PerformanceOsdSettings.set(context, config.copy(enabled = !config.enabled)) }, selected = config.enabled)
}

@Composable
internal fun PerformanceOsdControls() {
    val context = LocalContext.current
    val config = PerformanceOsdSettings.read(context)
    val on = stringResource(R.string.player_on)
    val off = stringResource(R.string.player_off)
    PlayerPanelEntry(Icons.Filled.Speed, stringResource(R.string.performance_osd_title),
        if (config.enabled) on else off, { PerformanceOsdSettings.set(context, config.copy(enabled = !config.enabled)) })
    PlayerPanelEntry(Icons.Filled.Speed, stringResource(R.string.performance_osd_button),
        if (config.button) on else off, { PerformanceOsdSettings.set(context, config.copy(button = !config.button)) })
    PlayerPanelEntry(Icons.Filled.Speed, stringResource(R.string.performance_osd_mode),
        stringResource(listOf(R.string.performance_osd_compact, R.string.performance_osd_normal, R.string.performance_osd_detailed)[config.level]),
        { PerformanceOsdSettings.set(context, config.copy(level = (config.level + 1) % 3)) })
    val intervals = listOf(500L, 1000L, 2000L, 5000L)
    PlayerPanelEntry(Icons.Filled.Speed, stringResource(R.string.performance_osd_interval),
        stringResource(R.string.performance_osd_interval_value, config.interval / 1000.0),
        { PerformanceOsdSettings.set(context, config.copy(interval = intervals[(intervals.indexOf(config.interval) + 1) % intervals.size])) })
}

private data class HardwareSample(val appCpu: Double?, val totalRam: Long, val availableRam: Long,
    val pssKb: Long?, val thermal: Int?, val coreClocks: List<Pair<Int, Long>>)

private fun coreClocks(cores: Int): List<Pair<Int, Long>> = (0 until cores).mapNotNull { core ->
    val khz = runCatching { java.io.File("/sys/devices/system/cpu/cpu$core/cpufreq/scaling_cur_freq").readText().trim().toLong() }.getOrNull()
    khz?.takeIf { it > 0 }?.let { core to it }
}

@Composable
internal fun BoxScope.PerformanceOsd() {
    val context = LocalContext.current
    val config = PerformanceOsdSettings.read(context)
    if (!config.enabled) return
    var sample by remember { mutableStateOf<HardwareSample?>(null) }
    LaunchedEffect(config.interval, config.level, context) {
        val app = context.applicationContext
        val am = app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val power = app.getSystemService(Context.POWER_SERVICE) as PowerManager
        val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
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
                    if (config.level == 2) coreClocks(cores) else emptyList())
            }
            sample = result
            delay(config.interval)
        }
    }
    val current = sample ?: return
    val cpu = current.appCpu?.let { String.format(Locale.getDefault(), "%.0f %%", it) } ?: "–"
    val pss = current.pssKb?.let { String.format(Locale.getDefault(), "%.0f MiB", it / 1024.0) } ?: "–"
    Column(Modifier.align(Alignment.TopEnd).padding(24.dp).background(Color.Black.copy(alpha = 0.72f),
        RoundedCornerShape(6.dp)).padding(8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        PerformanceLine(stringResource(R.string.performance_osd_app_cpu), cpu)
        PerformanceLine(stringResource(R.string.performance_osd_app_ram), pss)
        if (config.level >= 1) {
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
        if (config.level == 2) current.coreClocks.forEach { (core, khz) ->
            PerformanceLine("CPU $core", String.format(Locale.getDefault(), "%.2f GHz", khz / 1000000.0))
        }
    }
}
@Composable
private fun PerformanceLine(label: String, value: String) {
    Text("$label  $value", color = Color.White, fontSize = 11.sp, lineHeight = 14.sp)
}
