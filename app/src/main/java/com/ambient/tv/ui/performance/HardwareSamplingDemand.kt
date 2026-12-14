package com.ambient.tv.ui.performance

/** Explicit demand from visible hardware metrics and history series. A hidden hardware card
 * never requests counters merely because its saved detail level is high. Core/thread cards
 * retain their existing full sample contracts, independent of hardware card visibility. */
internal data class HardwareSamplingDemand(
    val appCpu: Boolean,
    val systemMemory: Boolean,
    val appMemory: Boolean,
    val thermal: Boolean,
    val cpu: Boolean,
    val gpu: Boolean,
    val gpuClock: Boolean,
    val cores: Boolean,
    val coreClocks: Boolean,
    val threads: Boolean,
)

internal fun hardwareSamplingDemand(
    hardwareVisible: Boolean,
    shows: (String) -> Boolean,
    graphs: List<String>,
    coreVisible: Boolean,
    threadVisible: Boolean,
): HardwareSamplingDemand {
    fun metric(id: String) = hardwareVisible && shows(id)
    val coreGraph = graphs.any { it.startsWith("core:") }
    return HardwareSamplingDemand(
        appCpu = metric("appCpu") || "app_cpu" in graphs,
        systemMemory = metric("ram") || "ram" in graphs || "app_ram" in graphs,
        appMemory = metric("appRam") || "app_ram" in graphs,
        thermal = metric("thermal"),
        cpu = metric("systemCpu") || "system_cpu" in graphs || coreVisible || coreGraph,
        gpu = metric("gpu") || "gpu" in graphs,
        gpuClock = metric("gpuClock"),
        cores = coreVisible || coreGraph,
        coreClocks = coreVisible,
        threads = threadVisible,
    )
}

/** IO-loop-owned five-second PSS cache. Re-enabling a metric after an idle sample
 * requires a fresh read, never a previously retained hidden-card value. */
internal class PssSampleCache {
    private var lastRead: Long? = null
    private var value: Long? = null

    inline fun sample(requested: Boolean, now: Long, read: () -> Long?): Long? {
        if (!requested) {
            lastRead = null
            value = null
            return null
        }
        val previous = lastRead
        if (previous == null || now - previous >= 5_000L) {
            value = read()
            lastRead = now
        }
        return value
    }
}

/** Native playback telemetry has separate demand from process/OS counters. */
private val mediaPerformanceMetricIds = listOf(
    "output", "target", "dropped", "buffer", "audioCodec", "audioBitrate", "decoder",
    "source", "bandwidth", "cache", "underruns", "lostAudio", "avSync", "processing", "svp", "renderGpu",
)

internal fun hardwareMediaMetricsRequested(hardwareVisible: Boolean, shows: (String) -> Boolean): Boolean =
    hardwareVisible && mediaPerformanceMetricIds.any(shows)

/** Match the exact rendering contract of MediaPerformanceLines, including FPS suppression
 * when the dedicated card owns it. CPU/core/thread graph cadence is independent. */
internal data class MediaPerformanceDemand(val metrics: Set<String>) {
    fun shows(id: String): Boolean = id in metrics
    val hasMetrics: Boolean get() = metrics.isNotEmpty()
    val frameCounters: Boolean get() = shows("output") || shows("target") || shows("dropped")
    val frameWindow: Boolean get() = shows("output") || shows("target")
    val media3Events: Boolean get() = shows("decoder") || shows("bandwidth") || shows("underruns")
}

internal fun mediaPerformanceDemand(
    level: Int,
    hasVideo: Boolean,
    showFps: Boolean,
    shows: (String) -> Boolean,
): MediaPerformanceDemand = MediaPerformanceDemand(buildSet {
    fun request(id: String, allowed: Boolean = true) {
        if (allowed && shows(id)) add(id)
    }
    request("output", hasVideo && showFps)
    request("target", hasVideo && showFps && level >= 1)
    if (level >= 1) {
        request("dropped", hasVideo)
        request("buffer")
        request("svp", hasVideo)
        request("renderGpu", hasVideo)
        request("audioCodec", !hasVideo || level >= 2)
        request("audioBitrate", !hasVideo || level >= 2)
    }
    if (level >= 2) {
        request("decoder")
        request("source", hasVideo)
        request("bandwidth")
        request("cache")
        request("underruns")
        request("lostAudio")
        request("avSync", hasVideo)
        request("processing", hasVideo)
    }
})
