package com.ambient.tv.ui.player

import org.junit.Assert.*
import org.junit.Test

class Media3FrameTimelineTest {
    @Test fun variableFrameDurationsUseRealAdjacentPts() {
        val history = Media3FrameTimeline()
        history.presented(0)
        history.presented(20_000)
        history.presented(95_000)
        history.pending(130_000)
        assertEquals(95_000L, history.anchor(100_000))
        assertEquals(20_000L, history.neighbor(95_000, false))
        assertEquals(130_000L, history.neighbor(95_000, true))
        assertEquals(95_000L, history.neighbor(20_000, true))
    }

    @Test fun droppedDecodedFrameIsKnownButDoesNotBecomeDisplayAnchor() {
        val history = Media3FrameTimeline()
        history.presented(20_000)
        history.decoded(37_000)
        history.presented(95_000)
        history.decoded(130_000)
        assertEquals(95_000L, history.anchor(100_000))
        assertEquals(37_000L, history.neighbor(95_000, false))
        assertEquals(130_000L, history.neighbor(95_000, true))
    }

    @Test fun clearedOrDistantHistoryDoesNotSupplyAFalseNeighbor() {
        val history = Media3FrameTimeline()
        history.presented(100_000)
        assertEquals(10_000_000L, history.anchor(10_000_000))
        assertNull(history.neighbor(10_000_000, false))
        history.clear()
        assertNull(history.neighbor(100_000, false))
        assertNull(history.neighbor(0, true))
    }

    @Test fun oldFramesBeforeActualRendererResetAreExcluded() {
        val history = Media3FrameTimeline()
        history.presented(20_000)
        history.expectRendererReset(retainHistory = false)
        val stale = history.beginOutput()
        history.presentedFromOutput(95_000)
        history.decoded(100_000, stale)
        history.endOutput()
        assertNull(history.neighbor(20_000, true))
        history.rendererReset(retainHistory = true)
        val fresh = history.beginOutput()
        history.presentedFromOutput(100_000)
        history.decoded(120_000, fresh)
        history.endOutput()
        assertEquals(120_000L, history.neighbor(100_000, true))
    }

    @Test fun staleOutputCannotRepopulateHistoryAfterDiscontinuity() {
        val history = Media3FrameTimeline()
        val old = history.beginOutput()
        history.clear()
        history.presentedFromOutput(95_000)
        history.decoded(100_000, old)
        history.pending(130_000, old)
        history.endOutput()
        assertEquals(20_000L, history.anchor(20_000))
        assertNull(history.neighbor(20_000, true))
        val current = history.beginOutput()
        history.presentedFromOutput(20_000)
        history.decoded(30_000, current)
        history.invalidatePending()
        history.pending(50_000, current)
        history.endOutput()
        assertEquals(30_000L, history.neighbor(20_000, true))
        assertNull(history.neighbor(30_000, true))
    }

    @Test fun historyEvictsOldFramesAndPendingIsInvalidated() {
        val history = Media3FrameTimeline(capacity = 2)
        history.presented(0)
        history.presented(100_000)
        history.presented(300_000)
        assertNull(history.neighbor(100_000, false))
        assertEquals(100_000L, history.neighbor(300_000, false))
        history.pending(350_000)
        assertEquals(350_000L, history.neighbor(300_000, true))
        history.pending(-1L)
        assertNull(history.neighbor(300_000, true))
    }

    @Test fun subMillisecondNeighborsDoNotCauseRepeatedIdenticalSeeks() {
        val history = Media3FrameTimeline()
        history.presented(20_100)
        history.presented(20_800)
        history.presented(40_200)
        history.pending(40_900)
        assertEquals(40_200L, history.neighbor(20_100, true))
        assertEquals(20_800L, history.neighbor(40_200, false))
        assertNull(history.neighbor(40_200, true))
    }

    @Test fun frameStepNeverTargetsLogicalVodEnd() {
        assertEquals(Media3FrameStepPlan(999L, 999_000L),
            media3FrameStepPlan(980_000L, null, 1000L, true, 25f, false))
        assertEquals(1000L, media3FrameStepPlan(980_000L, null, 1000L, true, 25f, true).targetMs)
        assertEquals(0L, media3FrameStepPlan(10_000L, null, 1000L, false, 25f, false).targetMs)
    }

    @Test fun nominalFractionalCadenceDoesNotAccumulateMillisecondRounding() {
        var cursor = 0L
        repeat(24) {
            cursor = media3FrameStepPlan(cursor, null, 0L, true, 24f, false).cursorUs
        }
        assertEquals(999_984L, cursor)
        repeat(24) {
            cursor = media3FrameStepPlan(cursor, null, 0L, false, 24f, false).cursorUs
        }
        assertEquals(0L, cursor)
    }

    @Test fun realPtsOverridesNominalCadenceButNeverReversesDirection() {
        assertEquals(Media3FrameStepPlan(95L, 95_600L),
            media3FrameStepPlan(20_000L, 95_600L, 1000L, true, 25f, false))
        assertEquals(60L, media3FrameStepPlan(20_000L, 10_000L, 1000L, true, 25f, false).targetMs)
    }

    @Test fun outputScopeIsThreadConfinedAndCombinesDecodedAndPending() {
        val history = Media3FrameTimeline()
        val token = history.beginOutput()
        // Effect-pipeline callbacks arrive on another thread and must not become anchors.
        val other = Thread { history.presentedFromOutput(40_000) }
        other.start(); other.join()
        history.presentedFromOutput(20_000)
        history.outputResult(decodedUs = 60_000, pendingUs = 80_000, token = token)
        history.endOutput()
        history.presentedFromOutput(30_000) // outside the scope: ignored
        assertEquals(20_000L, history.anchor(25_000))
        assertEquals(60_000L, history.neighbor(20_000, true))
        assertEquals(80_000L, history.neighbor(60_000, true))
        // A stale token neither records the decoded picture nor replaces pending.
        history.clear()
        history.outputResult(decodedUs = 100_000, pendingUs = 120_000, token = token)
        assertNull(history.neighbor(90_000, true))
    }
}
