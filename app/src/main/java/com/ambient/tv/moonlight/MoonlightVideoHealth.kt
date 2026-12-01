package com.ambient.tv.moonlight

/** Session-local stall detection. A callback is decoder evidence, never physical scanout. */
internal class MoonlightVideoHealth {
    data class Reading(val outputFps: Double? = null, val callbackFps: Double? = null,
                       val recover: Boolean = false, val stalled: Boolean = false)

    private var previous: MoonlightVideoMetrics? = null
    private var previousTime = 0L
    private var outputStallSince: Long? = null
    private var callbackStallSince: Long? = null
    private var backlogSince: Long? = null
    private var recoveryRequested = false
    private var waitingForFirstOutput = true

    fun sample(now: Long, startedAt: Long, video: MoonlightVideoMetrics,
               pendingFrames: Int, backlogThreshold: Int): Reading {
        val old = previous
        val oldTime = previousTime
        previous = video
        previousTime = now
        if (now < startedAt || (old != null && now <= oldTime)) {
            outputStallSince = null; callbackStallSince = null; backlogSince = null
            return Reading()
        }
        val generationChanged = old != null && old.decoderGeneration != video.decoderGeneration
        if (generationChanged) {
            outputStallSince = now; callbackStallSince = null; backlogSince = null
            waitingForFirstOutput = true
        }
        val released = old?.let { video.rendered - it.rendered }
        val received = old?.let { video.received - it.received }
        val callbacks = old?.let { video.presentationCallbacksInGeneration - it.presentationCallbacksInGeneration }
        val valid = old != null && !generationChanged && video.decoderGeneration > 0 &&
            !video.hdrTransitionPending && !old.hdrTransitionPending &&
            released != null && released >= 0 && callbacks != null && callbacks >= 0 &&
            now - oldTime in 500_000_000L..2_500_000_000L
        val outputFps = if (valid) released!! * 1e9 / (now - oldTime) else null
        val callbackFps = if (valid && old!!.presentationCallbacksInGeneration > 0)
            callbacks!! * 1e9 / (now - oldTime) else null

        // Once an output stall starts, missing IDR/packets must not cancel the deadline.
        // On startup a static/empty stream still needs to produce its first picture.
        if (!generationChanged && (released != null && released > 0 || old == null && video.rendered > 0)) {
            outputStallSince = null
            waitingForFirstOutput = false
        } else if (waitingForFirstOutput || received != null && received > 0 || outputStallSince != null) {
            outputStallSince = outputStallSince ?: if (old == null) startedAt else oldTime
        }
        // Only a decoder with established callbacks can be diagnosed as a callback stall.
        if (valid && old!!.presentationCallbacksInGeneration > 0 && callbacks == 0L && released!! > 0)
            callbackStallSince = callbackStallSince ?: oldTime
        else callbackStallSince = null
        backlogSince = if (backlogThreshold > 0 && pendingFrames >= backlogThreshold)
            backlogSince ?: now else null
        val age = listOfNotNull(outputStallSince, callbackStallSince, backlogSince)
            .maxOfOrNull { (now - it).coerceAtLeast(0L) } ?: 0L
        val recover = age >= 3_000_000_000L && !recoveryRequested
        if (recover) recoveryRequested = true
        return Reading(outputFps, callbackFps, recover, age >= 7_000_000_000L)
    }
}
