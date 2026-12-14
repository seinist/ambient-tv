package com.ambient.tv.ui.performance

import android.system.Os
import android.system.OsConstants
import java.io.File

/** Same trimming and ASCII whitespace separators as the former trim().split(Regex("\\s+")),
 * but scan only the fields needed by the counter, without building a token list. */
private class CounterFields(private val text: String, from: Int = 0) {
    private var cursor = from
    private var limit = text.length
    private var start = from
    private var end = from

    init {
        while (cursor < limit && text[cursor].isWhitespace()) cursor++
        while (limit > cursor && text[limit - 1].isWhitespace()) limit--
    }

    private fun separator(c: Char): Boolean = c == ' ' || c in '\t'..'\r'

    fun next(): Boolean {
        while (cursor < limit && separator(text[cursor])) cursor++
        if (cursor >= limit) return false
        start = cursor
        while (cursor < limit && !separator(text[cursor])) cursor++
        end = cursor
        return true
    }

    fun token(): String = text.substring(start, end)
    fun long(): Long? = token().toLongOrNull()
}

/** /proc/stat counts guest time inside user/nice; never add guest twice. */
internal data class CpuTicks(val total: Long, val idle: Long)
internal fun parseCpuTicks(text: String): Map<String, CpuTicks> {
    val result = LinkedHashMap<String, CpuTicks>()
    for (line in text.lineSequence()) {
        val fields = CounterFields(line)
        if (!fields.next()) continue
        val name = fields.token()
        if (!name.startsWith("cpu") || (3 until name.length).any { name[it] !in '0'..'9' }) continue
        var count = 0
        var total = 0L
        var idle = 0L
        var valid = true
        while (count < 8 && fields.next()) {
            val value = fields.long()
            if (value == null || value < 0L) { valid = false; break }
            total += value
            if (count == 3 || count == 4) idle += value
            count++
        }
        if (valid && count >= 4) result[name] = CpuTicks(total, idle)
    }
    return result
}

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
    val fields = CounterFields(text, close + 1)
    var user = 0L
    var kernel = 0L
    var start = 0L
    for (index in 0..19) {
        if (!fields.next()) return null
        if (index == 11 || index == 12 || index == 19) {
            val value = fields.long() ?: return null
            if (value < 0L) return null
            when (index) {
                11 -> user = value
                12 -> kernel = value
                19 -> start = value
            }
        }
    }
    return ThreadTicks(id, text.substring(open + 1, close), user + kernel, start)
}
internal fun threadCpuPercent(previous: ThreadTicks?, current: ThreadTicks, elapsedMs: Long, ticksPerSecond: Long): Double? {
    if (previous == null || previous.id != current.id || previous.start != current.start ||
        elapsedMs <= 0 || ticksPerSecond <= 0 || current.ticks < previous.ticks) return null
    return (100_000.0 * (current.ticks - previous.ticks) / ticksPerSecond / elapsedMs).coerceIn(0.0, 100.0)
}

internal data class CoreMetric(val id: Int, val busy: Double?, val khz: Long?, val maximumKhz: Long?)
internal data class ThreadMetric(val name: String, val busy: Double, val id: Int = 0, val start: Long = 0)
internal fun rankThreadMetrics(
    current: Collection<ThreadTicks>, previous: Map<Int, ThreadTicks>, elapsedMs: Long,
    ticksPerSecond: Long, allThreads: Boolean,
): List<ThreadMetric> {
    if (allThreads) return current.mapNotNull { thread ->
        threadCpuPercent(previous[thread.id], thread, elapsedMs, ticksPerSecond)
            ?.let { ThreadMetric(thread.name, it, thread.id, thread.start) }
    }.sortedByDescending { it.busy }

    val top = ArrayList<ThreadMetric>(6)
    for (thread in current) {
        val busy = threadCpuPercent(previous[thread.id], thread, elapsedMs, ticksPerSecond) ?: continue
        // Strict comparison preserves the old stable sort's order for equal utilization.
        if (top.size == 6 && busy.compareTo(top[5].busy) <= 0) continue
        var insertion = top.size
        while (insertion > 0 && busy.compareTo(top[insertion - 1].busy) > 0) insertion--
        if (top.size == 6) top.removeAt(5)
        top.add(insertion, ThreadMetric(thread.name, busy, thread.id, thread.start))
    }
    return top
}

internal data class DeviceCounters(val systemCpu: Double?, val cores: List<CoreMetric>, val threads: List<ThreadMetric>,
    val gpuBusy: Double?, val gpuKhz: Long?, val threadCount: Int? = null)
private fun readText(path: String): String? = runCatching { File(path).readText() }.getOrNull()
private fun positiveLong(path: String): Long? = readText(path)?.trim()?.toLongOrNull()?.takeIf { it > 0 }

internal fun parseKgslBusy(text: String?): Double? {
    val fields = CounterFields(text ?: return null)
    if (!fields.next()) return null
    val busy = fields.long() ?: return null
    if (!fields.next()) return null
    val total = fields.long() ?: return null
    return if (total > 0 && busy in 0L..total) 100.0 * busy / total else null
}

// NVIDIA nvgpu sysfs load is per mille, not percent. Never apply this conversion to another GPU driver.
internal fun parseTegraLoad(text: String?): Double? =
    text?.trim()?.toIntOrNull()?.takeIf { it in 0..1000 }?.div(10.0)

internal fun gpuDevfreqName(name: String): Boolean =
    name.matches(Regex("(?i)(gpu|gpu[.]0|[0-9a-f]+[.](gpu|gk20a|gm20b|gp10b|gv11b|ga10b)|kgsl-3d[0-9]+|mali[0-9]*)"))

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

    private val isTegra by lazy {
        android.os.Build.MANUFACTURER.equals("NVIDIA", true) ||
            android.os.Build.HARDWARE.contains("tegra", true)
    }
    private val gpuDevfreq by lazy {
        runCatching { File("/sys/class/devfreq").list().orEmpty().filter(::gpuDevfreqName).sorted()
            .map { "/sys/class/devfreq/$it" } }.getOrDefault(emptyList())
    }
    private val tegraLoads by lazy {
        if (!isTegra) emptyList() else (listOf("/sys/devices/platform/gpu.0/load",
            "/sys/devices/gpu.0/load", "/sys/devices/57000000.gpu/load",
            "/sys/devices/platform/host1x/57000000.gpu/load") +
            gpuDevfreq.map { "$it/device/load" }).distinct()
    }

    /** One-shot capability probe, on IO, only when graph settings/graphs are requested. */
    fun availableGraphMetrics(): List<String> = buildList {
        addAll(basePerformanceGraphMetrics())
        val cpu = readText("/proc/stat")?.let(::parseCpuTicks).orEmpty()
        if ("cpu" in cpu) add("system_cpu")
        cpu.keys.mapNotNull { it.removePrefix("cpu").toIntOrNull() }.filter { it in 0..255 }.sorted()
            .forEach { add("core:$it") }
        if (parseKgslBusy(readText("/sys/class/kgsl/kgsl-3d0/gpubusy")) != null ||
            tegraLoads.any { parseTegraLoad(readText(it)) != null }) add("gpu")
    }

    fun sample(nowMs: Long, detailed: Boolean, cpuRequested: Boolean = true,
        gpuRequested: Boolean = true, graphCore: Int? = null,
        coresRequested: Boolean = detailed, threadsRequested: Boolean = detailed, allThreads: Boolean = false,
        gpuClockRequested: Boolean = detailed, coreClocksRequested: Boolean = coresRequested): DeviceCounters {
        val cpu = if (cpuRequested || detailed || graphCore != null) readText("/proc/stat")?.let(::parseCpuTicks).orEmpty() else emptyMap()
        // Only calculate percentages consumed by this sample. Retain every CPU's raw
        // ticks for the next sample, including when a graph changes its selected core.
        val beforeCpu = previousCpu
        fun utilization(name: String): Double? =
            cpu[name]?.let { cpuTickPercent(beforeCpu[name], it) }
        val systemCpu = utilization("cpu")
        previousCpu = cpu
        val cores = if (coresRequested) (cpuIds + cpu.keys.mapNotNull { it.removePrefix("cpu").toIntOrNull() }).distinct().sorted().mapNotNull { id ->
            val busy = utilization("cpu$id")
            val clock = if (coreClocksRequested) positiveLong("/sys/devices/system/cpu/cpu$id/cpufreq/scaling_cur_freq") else null
            val maximum = if (coreClocksRequested) maximumClocks[id] else null
            if (busy == null && clock == null && maximum == null) null else CoreMetric(id, busy, clock, maximum)
        } else if (graphCore != null) listOfNotNull(utilization("cpu$graphCore")?.let { CoreMetric(graphCore, it, null, null) }) else emptyList()
        var threadCount: Int? = null
        val threads = if (threadsRequested && ticksPerSecond > 0) {
            val current = runCatching {
                val snapshot = LinkedHashMap<Int, ThreadTicks>()
                for (id in File("/proc/self/task").list().orEmpty()) {
                    if (id.toIntOrNull() == null) continue
                    val thread = readText("/proc/self/task/$id/stat")?.let(::parseThreadTicks) ?: continue
                    snapshot[thread.id] = thread
                }
                snapshot
            }.getOrDefault(emptyMap())
            threadCount = current.size.takeIf { it > 0 }
            val elapsed = previousThreadTime?.let { nowMs - it } ?: 0L
            val result = rankThreadMetrics(current.values, previousThreads, elapsed, ticksPerSecond, allThreads)
            previousThreads = current
            previousThreadTime = nowMs
            result
        } else {
            previousThreads = emptyMap()
            previousThreadTime = null
            emptyList()
        }
        val gpu = if (gpuRequested || detailed) (parseKgslBusy(readText("/sys/class/kgsl/kgsl-3d0/gpubusy"))
            ?: tegraLoads.firstNotNullOfOrNull { parseTegraLoad(readText(it)) }) else null
        val gpuKhz = if (gpuClockRequested) (positiveLong("/sys/class/kgsl/kgsl-3d0/gpuclk")
            ?: gpuDevfreq.firstNotNullOfOrNull { positiveLong("$it/cur_freq") })?.div(1000L) else null
        return DeviceCounters(systemCpu, cores, threads, gpu, gpuKhz, threadCount)
    }
}

internal fun basePerformanceGraphMetrics(): List<String> = listOf("app_cpu", "ram", "app_ram")

/** Capability list stays stable for the process; no repeated IO when opening multiple panels. */
private val cachedPerformanceGraphCapabilities by lazy { HardwarePerformanceCounters().availableGraphMetrics() }
internal fun performanceGraphCapabilities(): List<String> = cachedPerformanceGraphCapabilities
