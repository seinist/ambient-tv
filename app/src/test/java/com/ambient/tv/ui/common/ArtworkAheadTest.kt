package com.ambient.tv.ui.common

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlinx.coroutines.async

class ArtworkAheadTest {
    @Test fun rowsAndListsWarmTheNextItemsInTheDirectionOfMovement() {
        assertEquals(listOf(5, 6), artworkAheadIndices(first = 1, last = 4, total = 20, direction = 1, steps = 2, span = 1))
        assertEquals(listOf(0), artworkAheadIndices(first = 1, last = 4, total = 20, direction = -1, steps = 2, span = 1))
        assertEquals(listOf(7, 6), artworkAheadIndices(first = 8, last = 11, total = 20, direction = -1, steps = 2, span = 1))
        // End of the row: nothing past the last item.
        assertEquals(listOf(19), artworkAheadIndices(first = 15, last = 18, total = 20, direction = 1, steps = 2, span = 1))
        assertEquals(emptyList<Int>(), artworkAheadIndices(first = 16, last = 19, total = 20, direction = 1, steps = 2, span = 1))
    }

    @Test fun gridsWarmWholeLines() {
        // Two lines of a four-column grid below the last visible card.
        assertEquals((12..19).toList(), artworkAheadIndices(first = 0, last = 11, total = 40, direction = 1, steps = 2, span = 4))
        assertEquals((7 downTo 0).toList(), artworkAheadIndices(first = 8, last = 19, total = 40, direction = -1, steps = 2, span = 4))
        // Low-RAM devices: one line.
        assertEquals((12..15).toList(), artworkAheadIndices(first = 0, last = 11, total = 40, direction = 1, steps = 1, span = 4))
    }

    @Test fun emptyOrInvalidRangesWarmNothing() {
        assertEquals(emptyList<Int>(), artworkAheadIndices(first = -1, last = -1, total = 0, direction = 1, steps = 2, span = 1))
        assertEquals(emptyList<Int>(), artworkAheadIndices(first = 0, last = 3, total = 10, direction = 1, steps = 0, span = 1))
    }

    @Test fun aNewViewportReplacesQueuedTargetsNearestFirst() = kotlinx.coroutines.runBlocking {
        val targets = AheadTargets()
        fun target(id: Int) = AheadTarget { id }
        targets.replace(listOf(target(1), target(2), target(3)))
        assertEquals(1, targets.next().model())
        // The viewport moved on: what was still queued is dropped, the new range comes first.
        targets.replace(listOf(target(7), target(8)))
        assertEquals(7, targets.next().model())
        assertEquals(8, targets.next().model())
        val waiting = async { targets.next().model() }
        kotlinx.coroutines.yield()
        targets.replace(listOf(target(9)))
        assertEquals(9, waiting.await())
    }

    @Test fun aTargetIsTakenAfterTheWaitSoAMovedViewportWins() = kotlinx.coroutines.runBlocking {
        val targets = AheadTargets()
        fun target(id: Int) = AheadTarget { id }
        targets.replace(listOf(target(1), target(2)))
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val served = async { targets.nextWhen { gate.await() }.model() }
        kotlinx.coroutines.yield()
        // Navigation went on during the quiet wait: the old range is not what gets loaded.
        targets.replace(listOf(target(5)))
        gate.complete(Unit)
        assertEquals(5, served.await())
    }

    @Test fun anEmptiedQueueWaitsForTheNextViewport() = kotlinx.coroutines.runBlocking {
        val targets = AheadTargets()
        fun target(id: Int) = AheadTarget { id }
        targets.replace(listOf(target(1)))
        var waits = 0
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val served = async { targets.nextWhen { if (waits++ == 0) gate.await() }.model() }
        kotlinx.coroutines.yield()
        // The row started scrolling: its queue is cleared, nothing is served from it.
        targets.replace(emptyList())
        gate.complete(Unit)
        kotlinx.coroutines.yield()
        targets.replace(listOf(target(8)))
        assertEquals(8, served.await())
    }
}
