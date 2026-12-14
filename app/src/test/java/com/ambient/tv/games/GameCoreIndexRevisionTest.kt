package com.ambient.tv.games

import org.junit.Assert.*
import org.junit.Test

class GameCoreIndexRevisionTest {
    private val guard = CoreIndexRevisionGuard()
    private val earlier = "2026-11-30T10:00:00Z"
    private val later = "2026-11-30T11:00:00Z"
    private fun rejected(block: () -> Unit) =
        assertTrue(runCatching(block).exceptionOrNull() is GameCoreSignatureException)

    @Test fun exactRepetitionAllowedButStaleAndRewrittenRevisionsRejected() {
        guard.accept("baseline", "cores-1", earlier, "a")
        guard.accept("baseline", "cores-1", earlier, "a")
        rejected { guard.accept("baseline", "cores-1", earlier, "b") }
        rejected { guard.accept("baseline", "cores-1", later, "a") }
        rejected { guard.accept("baseline", "cores-2", earlier, "b") }
        guard.accept("baseline", "cores-2", later, "b")
        rejected { guard.accept("baseline", "cores-1", earlier, "a") }
    }

    @Test fun historicalTagCannotBeReusedWithNewerTimestamp() {
        guard.accept("baseline", "cores-1", earlier, "a")
        guard.accept("baseline", "cores-2", later, "b")
        val newest = "2026-11-30T12:00:00Z"
        rejected { guard.accept("baseline", "cores-1", newest, "a") }
        rejected { guard.accept("baseline", "cores-1", newest, "c") }
        guard.accept("baseline", "cores-2", later, "b")
        guard.accept("baseline", "cores-3", newest, "c")
        rejected { guard.accept("baseline", "cores-2", "2026-11-30T13:00:00Z", "d") }
    }

    @Test fun sessionHistoryLimitDoesNotEvictOldTagsOrBlockCurrentRevision() {
        val bounded = CoreIndexRevisionGuard(2)
        bounded.accept("baseline", "cores-1", earlier, "a")
        bounded.accept("baseline", "cores-2", later, "b")
        rejected { bounded.accept("baseline", "cores-3", "2026-11-30T12:00:00Z", "c") }
        rejected { bounded.accept("baseline", "cores-1", "2026-11-30T12:00:00Z", "c") }
        bounded.accept("baseline", "cores-2", later, "b")
        bounded.accept("optimized", "core-experiments-optimized--1", earlier, "a")
        bounded.accept("optimized", "core-experiments-optimized--2", later, "b")
    }

    @Test fun missingObservedIndexCannotTriggerHistoricalFallback() {
        guard.checkMissing("baseline")
        guard.accept("baseline", "cores-1", earlier, "a")
        rejected { guard.checkMissing("baseline") }
        guard.checkMissing("optimized")
        guard.accept("optimized", "core-experiments-optimized--1", earlier, "x")
    }

    @Test fun creationTimeMustMatchPublisherUtcFormat() {
        for (invalid in listOf("", "2026-02-30T00:00:00Z", "2026-11-30T10:00:00+00:00",
            "2026-11-30T10:00:00.0Z", "0000-01-01T00:00:00Z", "2016-12-31T23:59:60Z",
            "2026-11-30T24:00:00Z", "2026-11-30T00:60:00Z", "2025-02-29T00:00:00Z")) {
            rejected { guard.accept("baseline", "cores-1", invalid, "a") }
        }
        guard.checkMissing("baseline")
        guard.accept("baseline", "cores-1", earlier, "a")
    }
}
