package com.ambient.tv.ui.player

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test

class StatisticsFrameTickerTest {
    @Test fun oneFrameRequestForManyConsumersAndLastReleaseStopsIt() = runBlocking {
        var clock = 0L
        var waiting = 0
        val frames = Channel<Unit>()
        val published = mutableListOf<Long>()
        val ticker = StatisticsFrameTicker(this, { clock }, {
            waiting++
            try { frames.receive() } finally { waiting-- }
        }, { published += it })
        val leases = List(64) { ticker.acquire() }
        yield()
        assertEquals(1, waiting)
        assertEquals(listOf(0L), published)
        repeat(30) {
            clock++
            frames.send(Unit)
            yield()
            assertEquals(1, waiting)
            assertEquals(clock, published.last())
        }
        leases.dropLast(1).forEach { it.close(); it.close() }
        assertEquals(1, waiting)
        leases.last().close()
        yield()
        assertEquals(0, waiting)
        val before = published.size
        val next = ticker.acquire()
        clock++
        yield()
        assertEquals(1, waiting)
        frames.send(Unit)
        yield()
        assertEquals(before + 2, published.size)
        assertEquals(clock, published.last())
        next.close()
        yield()
        assertEquals(0, waiting)
    }

    @Test fun minimumIntervalSkipsFramesAndSleepsInBetween() = runBlocking {
        var clock = 0L
        val frames = Channel<Unit>()
        val published = mutableListOf<Long>()
        val sleeps = mutableListOf<Long>()
        val ticker = StatisticsFrameTicker(this, { clock }, { frames.receive() }, { published += it },
            minIntervalMs = 33L, sleep = { sleeps += it; clock += it })
        val lease = ticker.acquire()
        yield()
        assertEquals(listOf(0L), published)
        // The ticker slept most of the interval (33 - 8 ms slack) before waiting for a frame.
        assertEquals(listOf(25L), sleeps)
        clock = 26L // a frame 1 ms after the sleep: still inside the slack window, published
        frames.send(Unit)
        yield()
        assertEquals(26L, published.last())
        lease.close()
        yield()
    }
}
