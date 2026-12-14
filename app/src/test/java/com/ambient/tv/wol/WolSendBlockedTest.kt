package com.ambient.tv.wol

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WolSendBlockedTest {
    @Test fun epermFromSendtoIsASystemBlock() {
        assertTrue(wolSendBlockedBySystem(java.io.IOException("sendto failed: EPERM (Operation not permitted)")))
        assertTrue(wolSendBlockedBySystem(IllegalStateException("wrap", java.io.IOException("sendto failed: EPERM"))))
    }

    @Test fun otherFailuresStayWarnings() {
        assertFalse(wolSendBlockedBySystem(java.io.IOException("sendto failed: ENETUNREACH (Network is unreachable)")))
        assertFalse(wolSendBlockedBySystem(IllegalStateException("No WOL packet was sent")))
    }
}
