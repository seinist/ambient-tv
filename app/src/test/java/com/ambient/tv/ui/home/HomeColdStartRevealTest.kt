package com.ambient.tv.ui.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeColdStartRevealTest {
    private fun HomeColdStartReveal.runUntilReady(maxMs: Long = 20_000L): Long {
        var elapsed = 0L
        while (elapsed < maxMs) {
            elapsed += HomeColdStartReveal.STEP_MS
            if (advance(HomeColdStartReveal.STEP_MS)) return elapsed
        }
        return -1L
    }

    @Test fun liveTvAloneDoesNotRevealBeforeTheMediaCacheWasRead() {
        val reveal = HomeColdStartReveal()
        reveal.begin(mediaConfigured = true)
        reveal.published() // Live TV is ready at once
        repeat(20) { assertFalse(reveal.advance(HomeColdStartReveal.STEP_MS)) } // 500 ms, cache still loading
        reveal.mediaCacheRestored()
        reveal.published()
        assertEquals(HomeColdStartReveal.QUIET_MS, reveal.runUntilReady())
    }

    @Test fun eachFurtherSourceRestartsTheQuietPeriod() {
        val reveal = HomeColdStartReveal()
        reveal.begin(mediaConfigured = false)
        reveal.published()
        repeat(8) { assertFalse(reveal.advance(HomeColdStartReveal.STEP_MS)) } // 200 ms
        reveal.published() // radio follows
        repeat(9) { assertFalse(reveal.advance(HomeColdStartReveal.STEP_MS)) } // 225 ms after it
        assertTrue(reveal.advance(HomeColdStartReveal.STEP_MS))
    }

    @Test fun aSlowCacheRevealsAllShelvesTogetherInsteadOfLiveTvAlone() {
        val reveal = HomeColdStartReveal()
        reveal.begin(mediaConfigured = true)
        reveal.published() // Live TV at once
        repeat(120) { assertFalse(reveal.advance(HomeColdStartReveal.STEP_MS)) } // 3 s of cache reading
        reveal.mediaCacheRestored()
        reveal.published()
        assertEquals(HomeColdStartReveal.QUIET_MS, reveal.runUntilReady())
    }

    @Test fun aStuckCacheNeverHoldsHomeBeyondTheMediaCap() {
        val reveal = HomeColdStartReveal()
        reveal.begin(mediaConfigured = true)
        reveal.published()
        assertEquals(HomeColdStartReveal.MEDIA_CAP_MS, reveal.runUntilReady())
    }

    @Test fun anEmptyCacheWithoutOtherSourcesEndsTheHoldRightAway() {
        val reveal = HomeColdStartReveal()
        reveal.begin(mediaConfigured = true)
        repeat(4) { reveal.advance(HomeColdStartReveal.STEP_MS) }
        reveal.mediaCacheRestored()
        assertEquals(HomeColdStartReveal.QUIET_MS, reveal.runUntilReady())
    }

    @Test fun nothingToShowKeepsLoadingUntilTheCapOnly() {
        val reveal = HomeColdStartReveal()
        reveal.begin(mediaConfigured = false)
        assertEquals(HomeColdStartReveal.CAP_MS, reveal.runUntilReady())
    }

    @Test fun anEmptyMediaCacheStillRevealsTheOtherSources() {
        val reveal = HomeColdStartReveal()
        reveal.begin(mediaConfigured = true)
        reveal.published()
        reveal.mediaCacheRestored() // read, nothing saved: no publication follows
        assertEquals(HomeColdStartReveal.QUIET_MS, reveal.runUntilReady())
    }

    @Test fun inactiveRevealNeverFiresAndIgnoresPublications() {
        val reveal = HomeColdStartReveal()
        reveal.published()
        assertFalse(reveal.advance(10_000L))
        reveal.begin(mediaConfigured = false)
        reveal.end()
        assertFalse(reveal.advance(10_000L))
    }
}
