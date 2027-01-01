package com.ambient.tv.tvheadend.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class TvheadendIdentityProbeTest {
    @Test fun metadataPermissionDoesNotRejectAuthenticatedChannelAccess() = runBlocking {
        var access = 0
        var denied = 0
        assertEquals("channel", tvheadendIdentityProbe(false,
            primary = { throw TvheadendHttpException(401, "metadata denied") },
            access = { "channel" },
            accessConfirmed = { access++ }, accessDenied = {}, bothDenied = { denied++ }))
        assertEquals(1, access)
        assertEquals(0, denied)
    }

    @Test fun verifiedAlternativeAvoidsRepeatedMetadataRequestDuringCooldown() = runBlocking {
        var primary = 0
        var now = 0L
        val gate = TvheadendBackgroundProbeGate { now }
        gate.record("account", 401)
        gate.recordAccess("account", true)
        assertTrue(gate.allows("account"))
        assertTrue(gate.preferAccess("account"))
        assertEquals("channel", tvheadendIdentityProbe(gate.preferAccess("account"),
            primary = { primary++; "metadata" },
            access = { "channel" }, accessConfirmed = {}, accessDenied = {}, bothDenied = {}))
        assertEquals(0, primary)
        now += 120_000L
        assertTrue(gate.preferAccess("account"))
        gate.recordAccess("account", true) // does not extend an existing cooldown
        now += 480_000L
        assertFalse(gate.preferAccess("account"))
        assertFalse(gate.preferAccess("new-account"))
    }

    @Test fun bothDeniedIsReportedOnceAndAlternativeIsNotRetriedTwice() = runBlocking {
        var access = 0
        var denied = 0
        try {
            tvheadendIdentityProbe<String>(true,
                primary = { throw TvheadendHttpException(401, "metadata denied") },
                access = { access++; throw TvheadendHttpException(403, "access denied") },
                accessConfirmed = {}, accessDenied = {}, bothDenied = { denied++ })
            fail("Expected auth rejection")
        } catch (error: TvheadendHttpException) {
            assertEquals(401, error.code)
        }
        assertEquals(1, access)
        assertEquals(1, denied)
    }

    @Test fun channelTransportFailureDoesNotProveBadLogin() = runBlocking {
        var denied = 0
        try {
            tvheadendIdentityProbe<String>(false,
                primary = { throw TvheadendHttpException(401, "metadata denied") },
                access = { throw java.net.SocketTimeoutException() },
                accessConfirmed = {}, accessDenied = {}, bothDenied = { denied++ })
            fail("Expected timeout")
        } catch (_: java.net.SocketTimeoutException) { }
        assertEquals(0, denied)
    }
}
