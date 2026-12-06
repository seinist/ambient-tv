package com.ambient.tv.ui.player

/** Immutable optional UI data; never exposes the mutable decoder counters. */
internal data class Media3UiVideoCounters(
    val rendered: Int,
    val dropped: Int,
    val skipped: Int,
    val maxConsecutiveDropped: Int,
    val decoderInitCount: Int,
    val processingOffsetUs: Long,
    val processingOffsetCount: Int,
) {
    val averageProcessingOffsetUs: Long?
        get() = if (processingOffsetCount > 0) processingOffsetUs / processingOffsetCount else null
}

internal data class Media3UiVideoCounterSample(
    val counters: Media3UiVideoCounters,
    val generation: Int,
    val sampledAtMs: Long,
)

/** One playback handle, application looper only. Short reuse is restricted to optional
 * UI readers; no safety watchdog or synchronization policy consumes this cache. */
internal class Media3UiVideoCounterCache {
    private var identity: Any? = null
    private var sample: Media3UiVideoCounterSample? = null

    fun clear() {
        identity = null
        sample = null
    }

    fun read(
        decoder: Any,
        generation: Int,
        now: () -> Long,
        allowReuse: Boolean = true,
        capture: () -> Media3UiVideoCounters,
    ): Media3UiVideoCounterSample {
        val time = now()
        val previous = sample
        if (allowReuse && identity === decoder && previous != null && previous.generation == generation &&
            time - previous.sampledAtMs in 0L..MAX_REUSE_MS) return previous
        clear()
        // Preserve the actual capture time rather than making reused samples appear newer.
        return Media3UiVideoCounterSample(capture(), generation, now()).also {
            identity = decoder
            sample = it
        }
    }

    companion object {
        const val MAX_REUSE_MS = 50L
    }
}
