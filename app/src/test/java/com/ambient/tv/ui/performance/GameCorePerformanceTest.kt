package com.ambient.tv.ui.performance
import org.junit.Assert.*
import org.junit.Test
class GameCorePerformanceTest {
    @Test fun gamingAudioReportsActualFormatAndSeparatesQueueFromSinkBuffer() {
        val raw = longArrayOf(3, 1, 44100, 48000, 2, 192, 1, 7, 4410, 441, 480, 2, 31, 17, 192)
        val audio = gameAudioSample(raw)!!
        assertEquals(10.0, audio.queueMs, 0.0001)
        assertEquals(10.0, audio.sinkBufferMs!!, 0.0001)
        assertEquals(31L, audio.missingFrames)
        assertEquals(17L, audio.droppedFrames)
        assertEquals(2L, audio.xruns!!)
        assertEquals(7, audio.deviceId!!)
        val unknown = gameAudioSample(raw.clone().apply { this[5]=0; this[7]=0; this[10]=-1; this[11]=-1; this[14]=0 })!!
        assertNull(unknown.burstFrames); assertNull(unknown.deviceId)
        assertNull(unknown.sinkBufferMs); assertNull(unknown.xruns); assertNull(unknown.callbackFrames)
        assertNull(gameAudioSample(raw.copyOf(14)))
        assertNull(gameAudioSample(raw.clone().apply { this[1]=0 }))
        assertNull(gameAudioSample(raw.clone().apply { this[2]=0 }))
        assertNull(gameAudioSample(raw.clone().apply { this[9]=this[8]+1 }))
    }
    @Test fun gamingAudioTimingUsesHistogramBoundsAndUnknownDelay() {
        val raw = longArrayOf(3, 1, 44100, 48000, 2, 192, 1, 7, 4410, 441, 480, 2, 31, 17, 192,
            2500, 918750, 0, 0, 0, 95, 4, 0, 0, 0, 0, 0, 0, 1)
        val audio = gameAudioSample(raw)!!
        assertEquals(2.5, audio.estimatedSinkDelayMs!!, 0.0001)
        assertEquals(0.91875, audio.resampleRatio!!, 0.0001)
        val timing = audio.callbackTiming!!
        assertEquals(100L, timing.count)
        assertEquals(1.0, timing.upperBoundMs(timing.p95Bucket)!!, 0.0001)
        assertEquals(2.0, timing.upperBoundMs(timing.p99Bucket)!!, 0.0001)
        val overflow = gameAudioCallbackTiming(LongArray(12).apply { this[11] = 100 })!!
        assertNull(overflow.upperBoundMs(overflow.p99Bucket))
        assertNull(gameAudioCallbackTiming(LongArray(12)))
        assertNull(gameAudioCallbackTiming(LongArray(12).apply { this[0] = -1 }))
        assertNull(gameAudioSample(raw.clone().apply { this[15] = -1 })!!.estimatedSinkDelayMs)
    }
    @Test fun measuredCoreRateAndWork() {
        val p = GameCoreCounter(1000, 10, 10000000, 60.0)
        val c = GameCoreCounter(2000, 64, 118000000, 60.0)
        val s = gameCoreSample(p, c)!!
        assertEquals(54.0, s.fps, 0.01)
        assertEquals(10.0, s.deficit, 0.01)
        assertEquals(2.0, s.workMs!!, 0.01)
    }
    @Test fun distinguishesCoreCadenceFromRendererSubmission() {
        val p = GameCoreCounter(1000, 10, 10000000, 60.0, 10, 160000000, 20, 10, 1, 2)
        val c = GameCoreCounter(2000, 70, 130000000, 60.0, 70, 1160000000, 50, 40, 3, 5)
        val s = gameCoreSample(p, c)!!
        assertEquals(60.0, s.fps, 0.01)
        assertEquals(16.6667, s.intervalMs!!, 0.01)
        assertEquals(30.0, s.glesDrawsPerSecond!!, 0.01)
        assertEquals(30.0, s.wsiAcceptedPerSecond!!, 0.01)
        assertEquals(2L, s.wsiRejected!!)
        assertEquals(3L, s.wsiAcquireUnavailable!!)
        assertEquals(6.25, s.wsiFailurePercent!!, 0.0001)
        assertEquals(100.0, s.emulationSpeedPercent, 0.001)
    }
    @Test fun rendererFailureRateDoesNotCountUnavailableImagesAsDrops() {
        assertNull(wsiSubmissionFailurePercent(0, 0))
        assertNull(wsiSubmissionFailurePercent(2, 3))
        assertEquals(0.0, wsiSubmissionFailurePercent(30, 0)!!, 0.001)
        assertEquals(10.0, wsiSubmissionFailurePercent(10, 1)!!, 0.001)
    }
    @Test fun latePacingChecksAreSeparateFromCoreAndWsiDrops() {
        val p = GameCoreCounter(1000, 100, 10000000, 60.0,
            pacingChecks = 50, pacingLateChecks = 4, pacingElapsedDeadlines = 5)
        val c = p.copy(timeMs = 2000, frames = 160, workNs = 120000000,
            pacingChecks = 100, pacingLateChecks = 9, pacingElapsedDeadlines = 13)
        val s = gameCoreSample(p, c)!!
        assertEquals(0.0, s.deficit, 0.001)
        assertEquals(10.0, s.pacingLatePercent!!, 0.001)
        assertEquals(8L, s.pacingElapsedDeadlines!!)
        assertNull(s.wsiFailurePercent)
        assertNull(gameCoreSample(p, c.copy(pacingLateChecks = 0))!!.pacingLatePercent)
    }
    @Test fun rejectsResetAndChangedTarget() {
        val p = GameCoreCounter(1000, 10, 10000000, 60.0)
        assertNull(gameCoreSample(p, p.copy(timeMs = 2000, frames = 2)))
        assertNull(gameCoreSample(p, p.copy(timeMs = 2000, target = 50.0)))
        assertNull(gameCoreSample(p, p.copy(timeMs = 4000)))
    }
}
