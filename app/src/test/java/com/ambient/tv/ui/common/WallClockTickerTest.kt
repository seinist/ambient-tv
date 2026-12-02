package com.ambient.tv.ui.common

import java.time.LocalDateTime
import java.time.ZoneOffset
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Test

class WallClockTickerTest {
    private class Fixture(scope: CoroutineScope) {
        var wall = 123_456L
        var zone = ZoneOffset.UTC
        var elapsed = 0L
        var registrations = 0
        var removals = 0
        var reads = 0
        var timeChanged: (() -> Unit)? = null
        private class Alarm(val due: Long, val ready: CompletableDeferred<Unit>)
        private val alarms = mutableListOf<Alarm>()
        val pending get() = alarms.map { it.due }.sorted()
        fun current(): LocalDateTime = LocalDateTime.ofEpochSecond(wall / 1_000, (wall % 1_000).toInt() * 1_000_000, zone)
        val ticker = WallClockTicker(scope, { wall }, { reads++; current() }, { changed ->
            check(timeChanged == null)
            registrations++
            timeChanged = changed
            val remove: () -> Unit = { removals++; timeChanged = null }
            remove
        }, { ms ->
            val alarm = Alarm(elapsed + ms, CompletableDeferred())
            alarms.add(alarm)
            try { alarm.ready.await() } finally { alarms.remove(alarm) }
        })
        suspend fun advance(ms: Long) {
            elapsed += ms
            wall += ms
            alarms.filter { it.due <= elapsed }.forEach { it.ready.complete(Unit) }
            yield()
        }
    }

    @Test fun sharingCadencesDoesNotChangeTheExistingWallBoundaries() = runBlocking {
        val f = Fixture(this)
        val seconds = List(48) { mutableListOf<LocalDateTime>() }
        val minutes = List(32) { mutableListOf<LocalDateTime>() }
        val releases = seconds.map { values -> f.ticker.subscribe(true) { values.add(it) } } +
            minutes.map { values -> f.ticker.subscribe(false) { values.add(it) } }
        yield()
        check(f.registrations == 1 && f.pending == listOf(544L, 56_544L))
        check(f.reads == 80)
        check((seconds + minutes).all { it == listOf(f.current()) })
        f.advance(543)
        check(seconds.all { it.size == 1 } && minutes.all { it.size == 1 })
        f.advance(1)
        check(seconds.all { it.size == 2 && it.last() == f.current() })
        check(minutes.all { it.size == 1 } && f.reads == 81)
        f.advance(56_000)
        check(seconds.all { it.size == 3 && it.last() == f.current() })
        check(minutes.all { it.size == 2 && it.last() == f.current() })
        check(f.reads == 83 && f.pending == listOf(57_544L, 116_544L))
        releases.forEach { it() }
        yield()
        check(f.pending.isEmpty() && f.removals == 1 && f.timeChanged == null)
    }

    @Test fun joinLeaveClockCorrectionZoneChangeAndCadenceSwitch() = runBlocking {
        val f = Fixture(this)
        val a = mutableListOf<LocalDateTime>()
        val b = mutableListOf<LocalDateTime>()
        val closeA = f.ticker.subscribe(false) { a.add(it) }
        yield()
        f.advance(200)
        val closeB = f.ticker.subscribe(true) { b.add(it) }
        yield()
        check(b.single() == f.current() && b.single() != a.single())
        check(f.registrations == 1 && f.pending == listOf(544L, 56_544L))
        f.wall = 61_250L
        f.zone = ZoneOffset.ofHours(-5)
        f.timeChanged!!()
        yield()
        check(a.last() == f.current() && b.last() == f.current())
        check(f.pending == listOf(950L, 58_950L))
        f.advance(344)
        check(a.size == 2 && b.size == 2)
        f.advance(406)
        check(a.size == 2 && b.size == 3)
        closeA(); closeA()
        yield()
        check(f.pending == listOf(1_950L) && f.removals == 0)
        closeB()
        yield()
        check(f.pending.isEmpty() && f.removals == 1)
        repeat(100) {
            f.advance(37)
            val expected = f.current()
            val close = f.ticker.subscribe(it % 2 == 0) { check(it == expected) }
            yield()
            check(f.pending.size == 1)
            close()
            yield()
            check(f.pending.isEmpty() && f.timeChanged == null)
        }
        check(f.registrations == 101 && f.removals == 101)
    }
    @Test fun timeChangeOnlyObserversShareReceiverWithoutPeriodicWork() = runBlocking {
        val f = Fixture(this)
        var changes = 0
        val releaseA = f.ticker.observeTimeChanges { changes++ }
        val releaseB = f.ticker.observeTimeChanges { changes += 10 }
        yield()
        check(f.registrations == 1 && f.pending.isEmpty() && f.reads == 0)
        f.advance(120_000L)
        check(changes == 0 && f.reads == 0)
        f.timeChanged!!()
        check(changes == 11 && f.reads == 0)
        val releaseClock = f.ticker.subscribe(true) { }
        yield()
        check(f.registrations == 1 && f.pending.size == 1 && f.reads == 1)
        f.timeChanged!!()
        yield()
        check(changes == 22 && f.pending.size == 1 && f.reads == 2)
        releaseClock()
        yield()
        check(f.pending.isEmpty() && f.removals == 0)
        releaseA(); releaseA()
        f.timeChanged!!()
        check(changes == 32 && f.reads == 2)
        releaseB()
        check(f.removals == 1 && f.timeChanged == null)
    }

}
