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
}
