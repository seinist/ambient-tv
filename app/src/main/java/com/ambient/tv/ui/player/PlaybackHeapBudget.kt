package com.ambient.tv.ui.player

private const val MIB = 1024L * 1024L

/**
 * Media3 compressed sample queues share ART's heap with browsing, Compose and metadata.
 * A 192 MiB TV can already hold 140 MiB before opening a remux. Budget against headroom,
 * not total RAM or only memoryClass. Keep a reserve for sample/extractor allocations and
 * the UI; the target is a soft load-control threshold, not a hard allocation limit.
 */
internal fun media3TargetBufferBytes(
    maxHeap: Long,
    usedHeap: Long,
    heapShare: Int,
    audioOnly: Boolean,
    defaultVideoBytes: Int,
): Int {
    val heap = maxHeap.takeIf { it > 0 } ?: 192 * MIB
    val small = heap <= 256 * MIB
    val share = heapShare.coerceAtLeast(1) * if (small) 2L else 1L
    val reserve = maxOf(24 * MIB, heap / 6)
    val available = (heap - usedHeap.coerceIn(0L, heap) - reserve).coerceAtLeast(0)
    val floor = if (audioOnly) MIB else 4 * MIB
    val ceiling = if (audioOnly) 8 * MIB else defaultVideoBytes.toLong()
    return minOf(heap / share, available, ceiling).coerceAtLeast(floor).toInt()
}

/** Media3 wraps loader OOMs inside its source exception. Do not retry as codec/network errors. */
internal fun isPlaybackHeapExhaustion(error: Throwable?): Boolean {
    var cause = error
    // A corrupt/self-referential cause chain must not hang the error handler.
    repeat(16) {
        if (cause == null) return false
        if (cause is OutOfMemoryError) return true
        cause = cause.cause
    }
    return false
}

/** Android 14 no longer delivers foreground running-low callbacks. Sample ART during playback.
 * On constrained processes, also consider native allocations (bitmap pixels, renderer buffers).
 * Native heap is an independent pressure signal, not part of ART's maximum or a PSS estimate.
 */
internal class PlaybackHeapPressure {
    private var lastReclaimMs: Long? = null

    fun shouldReclaim(
        nowMs: Long, usedHeap: Long, maxHeap: Long, force: Boolean = false,
        nativeHeap: Long = 0L, constrainedProcess: Boolean = false,
    ): Boolean {
        val javaPressure = maxHeap > 0 && usedHeap >= maxHeap - maxOf(24 * MIB, maxHeap / 5)
        val nativePressure = constrainedProcess && nativeHeap >= maxOf(192 * MIB, maxHeap)
        if (!force && !javaPressure && !nativePressure) return false
        if (!force && lastReclaimMs?.let { nowMs - it < 10_000L } == true) return false
        lastReclaimMs = nowMs
        return true
    }
}
