package com.ambient.tv.ui.player.backend

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.TimeoutException

class HdrAnalysisRetirementTest {
    @Test fun ordinaryStopErrorStillAllowsRelease() {
        val error = IllegalStateException("stop")
        var observed: Exception? = null
        var released = false
        retireHdrAnalysisCodec({ throw error }, { released = true }, { observed = it })
        assertSame(error, observed)
        assertTrue(released)
    }

    @Test fun timedOutStopDoesNotRaceRelease() {
        var released = false
        assertThrows(TimeoutException::class.java) {
            retireHdrAnalysisCodec({ throw TimeoutException() }, { released = true })
        }
        assertFalse(released)
    }

    @Test fun interruptedStopDoesNotRaceRelease() {
        var released = false
        assertThrows(InterruptedException::class.java) {
            retireHdrAnalysisCodec({ throw InterruptedException() }, { released = true })
        }
        assertFalse(released)
    }

    @Test fun unstartedCodecIsStillReleased() {
        var released = false
        retireHdrAnalysisCodec(null, { released = true })
        assertTrue(released)
    }

    @Test fun failedReleaseRemainsUncertainForNextRenderer() {
        val gate = AudioOutputReleaseGate()
        val lease = gate.beginRelease()
        val next = gate.snapshot()
        assertFalse(next.isDone)
        val failure = assertThrows(IllegalStateException::class.java) {
            retireHdrAnalysisCodec({}, { throw IllegalStateException("release") })
        }
        lease.completeExceptionally(NativeOutputReleaseUncertain(failure))
        assertTrue(next.blocked)
        assertTrue(gate.snapshot().blocked)
    }
}
