package com.ambient.tv.moonlight

import org.junit.Assert.*
import org.junit.Test

class MoonlightClipboardConsentTest {
    @Test fun revocationIsImmediateAndStaleAckCannotReopen() {
        val consent = MoonlightClipboardConsent()
        val on = consent.request(true)
        assertFalse(consent.canReceive())
        assertTrue(consent.acknowledge(on, true))
        assertSame(on, consent.receivePermit())
        val off = consent.request(false)
        assertFalse(consent.canReceive())
        assertFalse(consent.acknowledge(on, true))
        assertTrue(consent.acknowledge(off, true))
        assertNull(consent.receivePermit())
    }

    @Test fun reenableRequiresFreshNativeAcknowledgement() {
        val consent = MoonlightClipboardConsent()
        val first = consent.request(true)
        consent.acknowledge(first, true)
        consent.request(false)
        val second = consent.request(true)
        assertFalse(consent.isCurrent(first))
        assertNull(consent.receivePermit())
        assertFalse(consent.acknowledge(first, true))
        assertTrue(consent.acknowledge(second, false))
        assertNull(consent.receivePermit())
        assertTrue(consent.acknowledge(second, true))
        assertSame(second, consent.receivePermit())
    }
}
