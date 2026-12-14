package com.ambient.tv.wol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WolSendLogTest {
    private var now = 1_000L
    private val log = WolSendLog { now }

    @Test fun onlyFailedAttemptsSinceTheWakeStartMeanNothingWasSent() {
        assertFalse(log.nothingSentSince("aabbccddeeff", 0L))
        log.record("aabbccddeeff", sent = false)
        assertTrue(log.nothingSentSince("aabbccddeeff", 500L))
        now = 2_000L
        log.record("aabbccddeeff", sent = true)
        assertFalse(log.nothingSentSince("aabbccddeeff", 500L))
        // A later wake whose bursts all fail is reported as not sent again.
        now = 5_000L
        log.record("aabbccddeeff", sent = false)
        assertTrue(log.nothingSentSince("aabbccddeeff", 4_000L))
        assertFalse(log.nothingSentSince("aabbccddeeff", 6_000L))
    }

    @Test fun machineKeysWithoutMacNeverClaimNotSent() {
        log.record("aabbccddeeff", sent = false)
        assertTrue(log.machineNothingSentRecently("mac:aabbccddeeff"))
        assertFalse(log.machineNothingSentRecently("host:192.168.1.2"))
        assertEquals("aabbccddeeff", WolSendLog.macOfMachine("mac:aabbccddeeff"))
        assertNull(WolSendLog.macOfMachine("system:plex"))
        now += WolSendLog.RECENT_WAKE_WINDOW_MS + 1
        assertFalse(log.machineNothingSentRecently("mac:aabbccddeeff"))
    }
}
