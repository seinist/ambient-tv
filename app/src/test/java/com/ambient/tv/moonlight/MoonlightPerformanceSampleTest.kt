package com.ambient.tv.moonlight

import org.junit.Assert.*
import org.junit.Test

class MoonlightPerformanceSampleTest {
    private val owner = Any()
    private fun state(t: Long, received: Long, missing: Long, released: Long, presented: Long,
                      rejected: Long = 0, discarded: Long = 0, generation: Long = 1): MoonlightStreamStatus =
        MoonlightStreamStatus(phase = MoonlightStreamPhase.STREAMING, owner = owner, generation = generation,
            metrics = MoonlightStreamMetrics(sampledAtNanos = t, measurementId = "session",
                video = MoonlightVideoMetrics(fps = 60, received = received, missing = missing,
                    rendered = released, presented = presented, presentationCallbacksInGeneration = presented, inputRejected = rejected,
                    outputDiscarded = discarded, decoderGeneration = 1, compressedInputPath = "codec_input_buffer")))

    @Test fun distinctCountersAndRatios() {
        val a = state(1_000_000_000, 100, 0, 90, 80)
        val b = state(2_000_000_000, 158, 2, 145, 130, 1, 2)
        val sample = requireNotNull(moonlightPerformanceSample(a, b, owner))
        assertEquals(58.0, sample.receivedFps, 0.001)
        assertEquals(55.0, sample.releasedFps, 0.001)
        assertEquals(50.0, sample.callbackFps!!, 0.001)
        assertEquals(100.0 * 2 / 60, sample.networkFrameGapPercent!!, 0.001)
        assertEquals(100.0 * 2 / 57, sample.outputDiscardPercent!!, 0.001)
        assertEquals(1L, sample.rejectedInput)
        assertEquals(2L, sample.discardedOutput)
    }

    @Test fun unknownVideoQueueStaysDistinctFromMeasuredZero() {
        val a = state(1_000_000_000, 100, 0, 90, 80)
        val b = state(2_000_000_000, 160, 0, 150, 140)
        assertEquals(-1, requireNotNull(moonlightPerformanceSample(a, b, owner)).pendingVideo)
        val measured = b.copy(metrics = b.metrics.copy(pendingVideoFrames = 0))
        assertEquals(0, requireNotNull(moonlightPerformanceSample(a, measured, owner)).pendingVideo)
    }

    @Test fun missingCallbackEvidenceIsNotZeroFps() {
        val a = state(1_000_000_000, 100, 0, 90, 0)
        val b = state(2_000_000_000, 160, 0, 150, 0)
        val sample = requireNotNull(moonlightPerformanceSample(a, b, owner))
        assertNull(sample.callbackFps)
        assertNull(sample.cadenceDeficitPercent)
    }

    @Test fun oldDecoderCallbacksDoNotCountAsCurrentEvidence() {
        val a = state(1_000_000_000, 100, 0, 90, 80)
        val b = state(2_000_000_000, 160, 0, 150, 80)
        fun newDecoder(s: MoonlightStreamStatus) = s.copy(metrics = s.metrics.copy(
            video = s.metrics.video.copy(decoderGeneration = 2, presentationCallbacksInGeneration = 0)))
        val sample = requireNotNull(moonlightPerformanceSample(newDecoder(a), newDecoder(b), owner))
        assertNull(sample.callbackFps)
    }

    @Test fun staleOrReplacedAudioDoesNotSupplyQueueOrUnderrunEvidence() {
        val a = state(1_000_000_000, 100, 0, 90, 80)
        val b = state(2_000_000_000, 160, 0, 150, 140)
        fun withAudio(s: MoonlightStreamStatus, t: Long, generation: Long, underruns: Int) =
            s.copy(metrics = s.metrics.copy(audio = MoonlightAudioMetrics(
                audioGeneration = generation, sampledAtNanos = t, underruns = underruns,
                estimatedQueuedMs = 20.0)))
        val first = withAudio(a, 900_000_000, 1, 1)
        val fresh = withAudio(b, 1_900_000_000, 1, 3)
        val good = requireNotNull(moonlightPerformanceSample(first, fresh, owner))
        assertEquals(2L, good.audioUnderruns)
        assertEquals(20.0, good.audio.estimatedQueuedMs!!, .01)
        val stale = requireNotNull(moonlightPerformanceSample(first,
            withAudio(b, 900_000_000, 1, 3), owner))
        assertNull(stale.audioUnderruns)
        assertNull(stale.audio.estimatedQueuedMs)
        val replacement = requireNotNull(moonlightPerformanceSample(first,
            withAudio(b, 1_900_000_000, 2, 0), owner))
        assertNull(replacement.audioUnderruns)
    }

    @Test fun invalidatesCrossSessionDecoderAndCounterResets() {
        val a = state(1_000_000_000, 100, 0, 90, 80)
        val b = state(2_000_000_000, 160, 0, 150, 140)
        assertNull(moonlightPerformanceSample(a, b, Any()))
        assertNull(moonlightPerformanceSample(a, b.copy(generation = 2), owner))
        assertNull(moonlightPerformanceSample(a, b.copy(phase = MoonlightStreamPhase.FAILED), owner))
        assertNull(moonlightPerformanceSample(a, b.copy(metrics = b.metrics.copy(video = b.metrics.video.copy(decoderGeneration = 2))), owner))
        assertNull(moonlightPerformanceSample(a, b.copy(metrics = b.metrics.copy(video = b.metrics.video.copy(received = 1))), owner))
        assertNull(moonlightPerformanceSample(a, b.copy(metrics = b.metrics.copy(sampledAtNanos = 5_000_000_000)), owner))
    }
}
