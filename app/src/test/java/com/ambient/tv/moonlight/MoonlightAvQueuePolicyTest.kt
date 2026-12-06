package com.ambient.tv.moonlight

import org.junit.Assert.*
import org.junit.Test

class MoonlightAvQueuePolicyTest {
    @Test fun timestampProjectionHandlesWrapAndRejectsOldClockSamples() {
        val now = 1_000_000_000L
        assertEquals(4800L, moonlightProjectAudioHead(4320L, now - 10_000_000L, 4800L, 6000L, 48000, now))
        val wrap = 0x1_0000_0000L
        assertEquals(wrap + 480L, moonlightProjectAudioHead(0, now - 10_000_000L, wrap + 480L,
            wrap + 600L, 48000, now))
        assertNull(moonlightProjectAudioHead(5000, now + 1, 5000, 6000, 48000, now))
        assertNull(moonlightProjectAudioHead(5000, now - 600_000_000L, 5000, 6000, 48000, now))
        assertNull(moonlightProjectAudioHead(10000, now, 0, 100, 48000, now))
    }

    @Test fun unsignedPlaybackHeadRejectsResetAndFramesNotWrittenByOwner() {
        val cycle = 0x1_0000_0000L
        assertEquals(480L, moonlightUnwrapAudioHead(480L, 240L, 0L, 960L))
        assertEquals(cycle + 20L, moonlightUnwrapAudioHead(20L, cycle - 10L, 0L, cycle + 100L))
        assertEquals(cycle + 40L, moonlightUnwrapAudioHead(40L, 20L, cycle, cycle + 100L))
        assertNull(moonlightUnwrapAudioHead(0L, 240L, 0L, 960L))
        assertNull(moonlightUnwrapAudioHead(500L, 240L, 0L, 480L))
        assertNull(moonlightUnwrapAudioHead(20L, cycle - 10L, 0L, cycle - 1L))
        assertNull(moonlightUnwrapAudioHead(-1L, 0L, 0L, 960L))
        // A newly opened or intentionally flushed owner restarts from zero.
        assertEquals(0L, moonlightUnwrapAudioHead(0L, 0L, 0L, 0L))
    }

    private fun audio(now: Long, delay: Double = 75.0, underruns: Int = 0, timestamp: Boolean = true) =
        MoonlightAudioMetrics(rate = 48000, estimatedQueuedMs = delay, nativeQueuedMs = 10,
            underruns = underruns, sampledAtNanos = now, timestampBacked = timestamp)
    private fun video(now: Long, delay: Double = 10.0) =
        MoonlightVideoMetrics(fps = 60, recentPresentationMs = delay, presentationSampleNanos = now)

    @Test fun stableAudioExcessReducesBudgetOnlyWithinBound() {
        val policy = MoonlightAvQueuePolicy()
        for (i in 1..30) {
            val now = i * 1_000_000_000L
            val result = policy.sample(now, audio(now), video(now), 0)
            assertEquals(75.0, result.differenceMs!!, .01)
            assertTrue(result.reductionMs in 0..20)
            if (i < 3) assertEquals(0, result.reductionMs)
            if (i >= 12) assertEquals(20, result.reductionMs)
        }
        val now = 31_000_000_000L
        assertEquals(0, policy.sample(now, audio(now, underruns = 1), video(now), 0).reductionMs)
        assertEquals(0, policy.sample(now + 1, audio(now + 1, underruns = 1), video(now + 1), 0).reductionMs)
    }

    @Test fun unknownNativeQueueClearsBalanceAndRequiresNewEvidence() {
        val policy = MoonlightAvQueuePolicy()
        for (i in 1L..3L) {
            val now = i * 1_000_000_000L
            policy.sample(now, audio(now), video(now), 0)
        }
        val now = 4_000_000_000L
        val unknown = policy.sample(now, audio(now).copy(nativeQueuedMs = -1), video(now), 0)
        assertNull(unknown.differenceMs)
        assertEquals(0, unknown.reductionMs)
        for (i in 5L..6L) {
            val time = i * 1_000_000_000L
            assertEquals(0, policy.sample(time, audio(time), video(time), 0).reductionMs)
        }
        val time = 7_000_000_000L
        assertEquals(5, policy.sample(time, audio(time), video(time), 0).reductionMs)
    }

    @Test fun unavailableVideoQueueCannotAuthorizeAudioReduction() {
        val policy = MoonlightAvQueuePolicy()
        for (i in 1L..3L) {
            val now = i * 1_000_000_000L
            val balance = policy.sample(now, audio(now), video(now), 0)
            if (i == 3L) assertEquals(5, balance.reductionMs)
        }
        val unavailable = 4_000_000_000L
        val reset = policy.sample(unavailable, audio(unavailable), video(unavailable), -1)
        assertNull(reset.differenceMs)
        assertEquals(0, reset.reductionMs)
        for (i in 5L..7L) {
            val now = i * 1_000_000_000L
            val balance = policy.sample(now, audio(now), video(now), 0)
            assertEquals(if (i == 7L) 5 else 0, balance.reductionMs)
        }
    }

    @Test fun noCorrectionForStaleUnreliableOrVideoBackloggedSamples() {
        val policy = MoonlightAvQueuePolicy()
        for (i in 1..10) {
            val now = i * 1_000_000_000L
            assertEquals(0, policy.sample(now, audio(now, timestamp = false), video(now), 0).reductionMs)
            assertEquals(0, policy.sample(now, audio(now), video(now), 8).reductionMs)
            assertNull(policy.sample(now, audio(now - 1_100_000_000L), video(now), 0).differenceMs)
        }
    }

    @Test fun generationChangesResetCorrectionAndRequireFreshStableSamples() {
        val policy = MoonlightAvQueuePolicy()
        for (i in 1L..12L) {
            val now = i * 1_000_000_000L
            policy.sample(now, audio(now).copy(audioGeneration = 1),
                video(now).copy(decoderGeneration = 1), 0)
        }
        val now = 13_000_000_000L
        val switched = policy.sample(now, audio(now).copy(audioGeneration = 2),
            video(now).copy(decoderGeneration = 1), 0)
        assertEquals(0, switched.reductionMs)
        for (i in 14L..17L) {
            val t = i * 1_000_000_000L
            assertEquals(0, policy.sample(t, audio(t).copy(audioGeneration = 2),
                video(t).copy(decoderGeneration = 1), 0).reductionMs)
        }
        val hdr = 18_000_000_000L
        assertNull(policy.sample(hdr, audio(hdr).copy(audioGeneration = 2),
            video(hdr).copy(decoderGeneration = 2, hdrTransitionPending = true), 0).differenceMs)
    }

    @Test fun underrunDuringInvalidSampleStillPreventsImmediateCorrection() {
        val policy = MoonlightAvQueuePolicy()
        val second = 1_000_000_000L
        policy.sample(second, audio(second), video(second), 0)
        val invalid = 2 * second
        policy.sample(invalid, audio(invalid, underruns = 1).copy(recovering = true), video(invalid), 0)
        for (i in 3L..6L) {
            val t = i * second
            assertEquals(0, policy.sample(t, audio(t, underruns = 1), video(t), 0).reductionMs)
        }
    }

    @Test fun lateAdviceCannotReduceReplacementAudioQueue() {
        val previous = MoonlightAudioQueueAdvice(1L, 15)
        assertEquals(15, previous.applied(1L, 10))
        // The worker may publish this old immutable recommendation after the
        // PCM owner resets its queue. Admission uses the owner's live generation.
        assertEquals(0, previous.applied(2L, 10))
        assertEquals(0, previous.applied(1L, -1))
        assertEquals(0, MoonlightAudioQueueAdvice().applied(2L, 10))
        val current = MoonlightAudioQueueAdvice(2L, 5)
        assertEquals(5, current.applied(2L, 0))
        assertEquals(20, MoonlightAudioQueueAdvice(2L, Int.MAX_VALUE).applied(2L, 0))
        assertEquals(0, MoonlightAudioQueueAdvice(2L, -5).applied(2L, 0))
    }

    @Test fun packetBoundsAndBudgetAfterTailWrite() {
        assertTrue(moonlightValidPcmPacket(960, 480, 2))
        assertTrue(moonlightValidPcmPacket(480, 480, 2))
        assertFalse(moonlightValidPcmPacket(961, 480, 2))
        assertFalse(moonlightValidPcmPacket(962, 480, 2))
        assertFalse(moonlightValidPcmPacket(-1, 480, 2))
        assertFalse(moonlightAudioBudgetExhausted(10, 34.0, 50.0))
        assertTrue(moonlightAudioBudgetExhausted(10, 40.0, 50.0))
        assertTrue(moonlightAudioBudgetExhausted(10, Double.NaN, 50.0))
        // Missing JNI telemetry must not silence an otherwise healthy local sink.
        assertFalse(moonlightAudioBudgetExhausted(-1, 34.0, 50.0))
        assertTrue(moonlightAudioBudgetExhausted(-1, 50.0, 50.0))
    }

    @org.junit.Test fun pcmWriteAlignmentAndConservativeQueueProjection() {
        org.junit.Assert.assertTrue(moonlightValidPcmWrite(12, 24, 6))
        org.junit.Assert.assertFalse(moonlightValidPcmWrite(13, 24, 6))
        org.junit.Assert.assertFalse(moonlightValidPcmWrite(30, 24, 6))
        org.junit.Assert.assertEquals(30.0, moonlightEstimateQueuedAudio(30.0, 10_000_000L, false), 0.0)
        org.junit.Assert.assertEquals(20.0, moonlightEstimateQueuedAudio(30.0, 10_000_000L, true), 0.0)
    }
    @org.junit.Test fun timestampCannotUnderestimateObservedQueue() {
        org.junit.Assert.assertEquals(20.0, moonlightConservativeAudioQueue(20.0, 960, 960, 48000), 0.0)
        org.junit.Assert.assertEquals(20.0, moonlightConservativeAudioQueue(10.0, 960, 0, 48000), 0.0)
    }
}
