package com.ambient.tv.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioOutputFailuresTest {
    private val arc = AudioRouteCapabilities(passthrough = setOf("eac3", "ac3"), pcmChannels = 2, outputTypes = listOf(10))

    @Test fun aFailureIsRememberedForThatOutputOnly() {
        val failures = AudioOutputFailures(ttlMs = 1_000)
        val signature = audioOutputSignature(arc)
        failures.record(signature, "eac3", 0)
        assertTrue(failures.failed(signature, "eac3", 500))
        assertFalse(failures.failed(signature, "ac3", 500))
        // Speaker or a soundbar announcing other formats is another output.
        assertFalse(failures.failed(audioOutputSignature(arc.copy(outputTypes = listOf(2))), "eac3", 500))
        assertFalse(failures.failed(audioOutputSignature(arc.copy(passthrough = setOf("ac3", "eac3", "truehd"))), "eac3", 500))
    }

    @Test fun aFailureExpires() {
        val failures = AudioOutputFailures(ttlMs = 1_000)
        failures.record("x", "eac3", 0)
        assertTrue(failures.failed("x", "eac3", 999))
        assertFalse(failures.failed("x", "eac3", 1_000))
        assertFalse(failures.failed("x", "eac3", 1_001))
    }

    @Test fun signatureIgnoresFormatOrderButNotChannels() {
        assertEquals(audioOutputSignature(arc), audioOutputSignature(arc.copy(passthrough = setOf("ac3", "eac3"))))
        assertNotEquals(audioOutputSignature(arc), audioOutputSignature(arc.copy(pcmChannels = 6)))
        // Runtime port ids are not part of it (they change across reconnects).
        assertEquals(audioOutputSignature(arc), audioOutputSignature(arc.copy(outputDeviceIds = setOf(42))))
    }

    @Test fun deviceListingOrderIsTheSameOutput() {
        val failures = AudioOutputFailures(ttlMs = 1_000)
        val hdmiFirst = arc.copy(outputTypes = listOf(9, 10))
        failures.record(audioOutputSignature(hdmiFirst), "eac3", 0)
        assertTrue(failures.failed(audioOutputSignature(arc.copy(outputTypes = listOf(10, 9))), "eac3", 500))
        // A record written in listing order before the change is found as well.
        val restored = AudioOutputFailures(ttlMs = 1_000)
        restored.restore("10,9|ac3,eac3|2\teac3\t0", 500)
        assertTrue(restored.failed(audioOutputSignature(hdmiFirst), "eac3", 600))
        assertEquals("garbage", normalizedAudioOutputSignature("garbage"))
    }

    @Test fun failuresSurviveARestartThroughTheirEncoding() {
        val before = AudioOutputFailures(ttlMs = 1_000)
        val signature = audioOutputSignature(arc)
        before.record(signature, "eac3", 100)
        before.record("old", "ac3", -2_000)
        val after = AudioOutputFailures(ttlMs = 1_000)
        after.restore(before.encode(500), 600)
        assertTrue(after.failed(signature, "eac3", 600))
        // Expired records are neither written nor read back.
        assertFalse(after.failed("old", "ac3", 600))
        assertFalse(before.encode(500).contains("old"))
    }

    @Test fun restoreIgnoresMalformedAndExpiredLines() {
        val failures = AudioOutputFailures(ttlMs = 1_000)
        failures.restore("broken\nx\teac3\nx\teac3\tnot-a-time\ny\teac3\t0\nz\tdts\t900\n\t\t900", 1_500)
        assertFalse(failures.failed("x", "eac3", 1_500))
        assertFalse(failures.failed("y", "eac3", 1_500))
        assertTrue(failures.failed("z", "dts", 1_500))
        assertEquals("z\tdts\t900", failures.encode(1_500))
        failures.restore(null, 1_500)
        assertTrue(failures.failed("z", "dts", 1_500))
    }

    @Test fun theNewestRecordWinsAndTheStoreStaysBounded() {
        val failures = AudioOutputFailures(ttlMs = 10_000)
        failures.record("x", "eac3", 1_000)
        failures.restore("x\teac3\t500", 1_000)
        assertTrue(failures.encode(1_000).endsWith("\t1000"))
        repeat(80) { failures.record("s$it", "ac3", 2_000L + it) }
        assertEquals(64, failures.encode(3_000).lines().size)
        assertTrue(failures.failed("s79", "ac3", 3_000))
        assertFalse(failures.failed("s0", "ac3", 3_000))
    }
}
