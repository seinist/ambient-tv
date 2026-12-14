package com.ambient.tv.ui.home

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HomeColdStartRevealTest {
    @Test fun independentRowsWaitForAMediaReadAndThenRevealTogether() = runTest {
        val reveal = HomeColdStartReveal { testScheduler.currentTime }
        reveal.begin(mediaConfigured = true)
        val ready = async { reveal.awaitReady() }
        reveal.published()
        advanceTimeBy(3_000)
        assertFalse(ready.isCompleted)
        reveal.mediaCacheRestored()
        advanceTimeBy(HomeColdStartReveal.QUIET_MS)
        runCurrent()
        assertTrue(ready.await())
        assertEquals("saved shelves together", reveal.reason)
    }

    @Test fun furtherPublicationsMoveTheQuietDeadline() = runTest {
        val reveal = HomeColdStartReveal { testScheduler.currentTime }
        reveal.begin(mediaConfigured = false)
        val ready = async { reveal.awaitReady() }
        reveal.published()
        advanceTimeBy(200)
        reveal.published()
        advanceTimeBy(249)
        assertFalse(ready.isCompleted)
        advanceTimeBy(1)
        runCurrent()
        assertTrue(ready.await())
    }

    @Test fun aStuckReadHasABoundedFallback() = runTest {
        val reveal = HomeColdStartReveal { testScheduler.currentTime }
        reveal.begin(mediaConfigured = true)
        val ready = async { reveal.awaitReady() }
        advanceTimeBy(HomeColdStartReveal.MEDIA_CAP_MS)
        runCurrent()
        assertTrue(ready.await())
        assertEquals("media cache not read within cap", reveal.reason)
    }

    @Test fun noConfiguredMediaAndNoRowsUsesShortCap() = runTest {
        val reveal = HomeColdStartReveal { testScheduler.currentTime }
        reveal.begin(mediaConfigured = false)
        val ready = async { reveal.awaitReady() }
        advanceTimeBy(HomeColdStartReveal.CAP_MS)
        runCurrent()
        assertTrue(ready.await())
        assertEquals("cap", reveal.reason)
    }

    @Test fun endUnblocksTheOldWaitWithoutRevealing() = runTest {
        val reveal = HomeColdStartReveal { testScheduler.currentTime }
        reveal.begin(mediaConfigured = true)
        val ready = async { reveal.awaitReady() }
        runCurrent()
        reveal.end()
        assertFalse(ready.await())
    }
}
