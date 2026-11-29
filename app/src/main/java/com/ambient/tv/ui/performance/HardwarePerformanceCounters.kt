package com.ambient.tv.ui.performance

import android.system.Os
import android.system.OsConstants
import java.io.File

/** /proc/stat counts guest time inside user/nice; never add guest twice. */
internal data class CpuTicks(val total: Long, val idle: Long)
internal fun parseCpuTicks(text: String): Map<String, CpuTicks> = text.lineSequence().mapNotNull { line ->
    val fields = line.trim().split(Regex("\\s+"))
    val name = fields.firstOrNull() ?: return@mapNotNull null
    if (!name.matches(Regex("cpu[0-9]*")) || fields.size < 5) return@mapNotNull null
    val values = fields.drop(1).take(8).map { it.toLongOrNull() ?: return@mapNotNull null }
    if (values.any { it < 0 }) return@mapNotNull null
    name to CpuTicks(values.sum(), values[3] + (values.getOrNull(4) ?: 0))
}.toMap()

internal fun cpuTickPercent(previous: CpuTicks?, current: CpuTicks): Double? {
    previous ?: return null
    val total = current.total - previous.total
    val idle = current.idle - previous.idle
    if (total <= 0 || idle < 0 || idle > total) return null
    return (total - idle) * 100.0 / total
}

/** Linux thread stat: comm can contain spaces and closing parentheses. Start time protects TID reuse. */
internal data class ThreadTicks(val id: Int, val name: String, val ticks: Long, val start: Long)
internal fun parseThreadTicks(text: String): ThreadTicks? {
    val open = text.indexOf('(')
    val close = text.lastIndexOf(')')
    if (open <= 0 || close <= open) return null
    val id = text.substring(0, open).trim().toIntOrNull() ?: return null
    val fields = text.substring(close + 1).trim().split(Regex("\\s+"))
    val user = fields.getOrNull(11)?.toLongOrNull() ?: return null
    val kernel = fields.getOrNull(12)?.toLongOrNull() ?: return null
    val start = fields.getOrNull(19)?.toLongOrNull() ?: return null
    if (user < 0 || kernel < 0 || start < 0) return null
    return ThreadTicks(id, text.substring(open + 1, close), user + kernel, start)
}
internal fun threadCpuPercent(previous: ThreadTicks?, current: ThreadTicks, elapsedMs: Long, ticksPerSecond: Long): Double? {
    if (previous == null || previous.id != current.id || previous.start != current.start ||
        elapsedMs <= 0 || ticksPerSecond <= 0 || current.ticks < previous.ticks) return null
    return (100_000.0 * (current.ticks - previous.ticks) / ticksPerSecond / elapsedMs).coerceIn(0.0, 100.0)
}

internal data class CoreMetric(val id: Int, val busy: Double?, val khz: Long?, val maximumKhz: Long?)
internal data class ThreadMetric(val name: String, val busy: Double)
internal data class DeviceCounters(val systemCpu: Double?, val cores: List<CoreMetric>, val threads: List<ThreadMetric>,
    val gpuBusy: Double?, val gpuKhz: Long?)
private fun readText(path: String): String? = runCatching { File(path).readText() }.getOrNull()
private fun positiveLong(path: String): Long? = readText(path)?.trim()?.toLongOrNull()?.takeIf { it > 0 }

/** All reads are optional, local, and called on an IO dispatcher only while diagnostics are visible. */
internal class HardwarePerformanceCounters {
    private var previousCpu = emptyMap<String, CpuTicks>()
    private var previousThreads = emptyMap<Int, ThreadTicks>()
    private var previousThreadTime: Long? = null
    private val ticksPerSecond by lazy { runCatching { Os.sysconf(OsConstants._SC_CLK_TCK) }.getOrDefault(-1L) }
    private val cpuIds by lazy {
        runCatching { File("/sys/devices/system/cpu").list().orEmpty().mapNotNull {
            it.takeIf { name -> name.matches(Regex("cpu[0-9]+")) }?.removePrefix("cpu")?.toIntOrNull()
        }.sorted() }.getOrDefault(emptyList())
    }
    private val maximumClocks by lazy { cpuIds.associateWith {
        positiveLong("/sys/devices/system/cpu/cpu$it/cpufreq/cpuinfo_max_freq")
    } }

    fun sample(nowMs: Long, detailed: Boolean): DeviceCounters {
        val cpu = readText("/proc/stat")?.let(::parseCpuTicks).orEmpty()
        val utilization = cpu.mapNotNull { (name, ticks) ->
            cpuTickPercent(previousCpu[name], ticks)?.let { name to it }
        }.toMap()
        previousCpu = cpu
        val cores = if (detailed) (cpuIds + cpu.keys.mapNotNull { it.removePrefix("cpu").toIntOrNull() }).distinct().sorted().mapNotNull { id ->
            val busy = utilization["cpu$id"]
            val clock = positiveLong("/sys/devices/system/cpu/cpu$id/cpufreq/scaling_cur_freq")
            val maximum = maximumClocks[id]
            if (busy == null && clock == null && maximum == null) null else CoreMetric(id, busy, clock, maximum)
        } else emptyList()
        val threads = if (detailed && ticksPerSecond > 0) {
            val current = runCatching {
                File("/proc/self/task").list().orEmpty().mapNotNull { id ->
                    if (id.toIntOrNull() == null) null else readText("/proc/self/task/$id/stat")?.let(::parseThreadTicks)
                }.associateBy { it.id }
            }.getOrDefault(emptyMap())
            val elapsed = previousThreadTime?.let { nowMs - it } ?: 0L
            val result = current.values.mapNotNull { thread ->
                threadCpuPercent(previousThreads[thread.id], thread, elapsed, ticksPerSecond)
                    ?.let { ThreadMetric(thread.name, it) }
            }.sortedByDescending { it.busy }.take(6)
            previousThreads = current
            previousThreadTime = nowMs
            result
        } else {
            previousThreads = emptyMap()
            previousThreadTime = null
            emptyList()
        }
        // Qualcomm KGSL reports busy/total in matching units; unsupported vendors simply omit.
        val busy = readText("/sys/class/kgsl/kgsl-3d0/gpubusy")?.trim()?.split(Regex("\\s+"))
        val numerator = busy?.getOrNull(0)?.toLongOrNull()
        val denominator = busy?.getOrNull(1)?.toLongOrNull()
        val gpu = if (numerator != null && denominator != null && denominator > 0 && numerator in 0L..denominator)
            100.0 * numerator / denominator else null
        val gpuKhz = if (detailed) positiveLong("/sys/class/kgsl/kgsl-3d0/gpuclk")?.div(1000L) else null
        return DeviceCounters(utilization["cpu"], cores, threads, gpu, gpuKhz)
    }
}
