package com.ambient.tv.wol

import com.ambient.tv.server.RECENT_WAKE_MS
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

/** A wake sent just before the app restarted itself still explains a service that is starting. */
class LastWakeRestoreTest {
    private val saved = WolManager.lastWakeBurstAtMs

    @After fun restore() { WolManager.lastWakeBurstAtMs = saved }

    @Test fun `a recent wake of the previous process is restored`() {
        WolManager.lastWakeBurstAtMs = 0L
        WolManager.restoreLastWakeBurst(storedAtMs = 1_000_000L, nowMs = 1_045_000L)
        assertEquals(1_000_000L, WolManager.lastWakeBurstAtMs)
    }

    @Test fun `an old, future or missing wake is ignored and a newer one is kept`() {
        WolManager.lastWakeBurstAtMs = 0L
        WolManager.restoreLastWakeBurst(storedAtMs = 1_000_000L, nowMs = 1_000_000L + RECENT_WAKE_MS)
        WolManager.restoreLastWakeBurst(storedAtMs = 2_000_000L, nowMs = 1_000_000L)
        WolManager.restoreLastWakeBurst(storedAtMs = 0L, nowMs = 1_000_000L)
        assertEquals(0L, WolManager.lastWakeBurstAtMs)
        WolManager.lastWakeBurstAtMs = 1_050_000L
        WolManager.restoreLastWakeBurst(storedAtMs = 1_000_000L, nowMs = 1_060_000L)
        assertEquals(1_050_000L, WolManager.lastWakeBurstAtMs)
    }
}
