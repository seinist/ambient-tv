package com.ambient.tv.ui.games

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GameLaunchProgressTest {
    @Test fun obsoleteCallbacksCannotReplaceNewPhaseOrTerminalState() {
        val values = mutableListOf<String>()
        val progress = GameLaunchProgress<String> { values.add(it) }
        val preparation = progress.begin("preparing")
        preparation.update("scanning")
        val download = progress.begin("downloading")
        preparation.update("obsolete")
        preparation.close()
        download.update("50%")
        download.close()
        values.add("ready")
        download.update("100%")
        assertEquals(listOf("preparing", "scanning", "downloading", "50%", "ready"), values)
    }

    @Test fun invalidatedPhaseCannotPublishAfterViewModelClear() {
        val values = mutableListOf<Int>()
        val progress = GameLaunchProgress<Int> { values.add(it) }
        val old = progress.begin(0)
        progress.invalidate()
        old.update(1)
        old.close()
        val next = progress.begin(2)
        old.update(3)
        next.update(4)
        assertEquals(listOf(0, 2, 4), values)
    }

    @Test fun newPhasePublicationCannotBeOvertakenByInFlightCallback() {
        val values = mutableListOf<String>()
        val callbackEntered = CountDownLatch(1)
        val unblock = CountDownLatch(1)
        val switched = CountDownLatch(1)
        val progress = GameLaunchProgress<String> {
            if (it == "old-progress") {
                callbackEntered.countDown()
                check(unblock.await(2, TimeUnit.SECONDS))
            }
            values.add(it)
        }
        val old = progress.begin("old")
        val worker = thread { old.update("old-progress") }
        var switching: Thread? = null
        try {
            assertTrue(callbackEntered.await(2, TimeUnit.SECONDS))
            switching = thread {
                progress.begin("new").update("new-progress")
                switched.countDown()
            }
            assertFalse(switched.await(30, TimeUnit.MILLISECONDS))
            unblock.countDown()
            assertTrue(switched.await(2, TimeUnit.SECONDS))
            worker.join(2000)
            switching.join(2000)
            assertFalse(worker.isAlive)
            assertFalse(switching.isAlive)
            old.update("late")
            assertEquals(listOf("old", "old-progress", "new", "new-progress"), values)
        } finally {
            unblock.countDown()
            worker.join(2000)
            switching?.join(2000)
        }
    }

    @Test fun manyReplacementsRetainOnlyTheCurrentPhase() {
        var published = -1
        val progress = GameLaunchProgress<Int> { published = it }
        val phases = List(5000) { progress.begin(it) }
        for (index in phases.indices.reversed()) {
            phases[index].update(index)
            phases[index].close()
        }
        assertEquals(4999, published)
        progress.begin(5000).update(5001)
        assertEquals(5001, published)
    }
}
