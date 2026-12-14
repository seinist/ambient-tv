package com.ambient.tv.ui.player

import org.junit.Assert.*
import org.junit.Test

class Media3ReleaseEvidenceTest {
    @Test fun normalReleaseIsConfirmed() {
        assertNull(releaseMedia3WithEvidence({}, {}))
    }

    @Test fun synchronousTimeoutWithNormalReturnIsUncertain() {
        val timeout = IllegalStateException("release timeout")
        lateinit var report: (Throwable) -> Unit
        assertSame(timeout, releaseMedia3WithEvidence({ report = it }, { report(timeout) }))
    }

    @Test fun listenerFailureStillAttemptsReleaseAndFailsClosed() {
        val failure = IllegalStateException("listener unavailable")
        var released = false
        assertSame(failure, releaseMedia3WithEvidence({ throw failure }, { released = true }))
        assertTrue(released)
    }

    @Test fun thrownReleaseErrorRemainsUncertain() {
        val failure = IllegalStateException("release failed")
        assertSame(failure, releaseMedia3WithEvidence({}, { throw failure }))
    }
}
