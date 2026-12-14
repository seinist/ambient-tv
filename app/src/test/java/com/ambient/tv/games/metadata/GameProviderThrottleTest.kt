package com.ambient.tv.games.metadata

import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random
import org.junit.Test

class GameProviderThrottleTest {
    @Test fun concurrentReservationsAndCooldownExtension() {
        val clock = AtomicLong()
        val throttle = GameProviderThrottle(clock::get)
        val pool = Executors.newFixedThreadPool(8)
        try {
            repeat(100) {
                val results = (1..64).map {
                    pool.submit<GameProviderReservation> { throttle.reserve("a") }
                }.map { it.get() }
                check(results.count { it == GameProviderReservation.Granted } == 1)
                check(results.count { it == GameProviderReservation.Wait(250) } == 63)
                clock.addAndGet(250)
            }
        } finally { pool.shutdownNow() }
        check(throttle.reserve("b") == GameProviderReservation.Granted)
        throttle.recordCooldown("a",10_000); throttle.recordCooldown("a",500)
        check(throttle.reserve("a") == GameProviderReservation.Blocked(10_000))
        check(throttle.reserve("b") == GameProviderReservation.Wait(250))
        clock.addAndGet(5000); check(throttle.reserve("a") == GameProviderReservation.Blocked(5000))
        clock.addAndGet(5000); check(throttle.reserve("a") == GameProviderReservation.Granted)
        throttle.recordInterval("a",60_000); check(throttle.reserve("a") == GameProviderReservation.Wait(60_000))
        throttle.recordInterval("a",250); check(throttle.reserve("a") == GameProviderReservation.Wait(60_000))
        clock.addAndGet(60_000); check(throttle.reserve("a") == GameProviderReservation.Granted)
        check(throttle.reserve("a") == GameProviderReservation.Wait(250))
    }

    @Test fun randomizedIndependentAccountReservations() {
        val rand = Random(594)
        val time = AtomicLong()
        val model = GameProviderThrottle(time::get)
        data class State(var interval: Long = 250, var next: Long = 0, var cooldown: Long = 0)
        val states = Array(8) { State() }
        repeat(100000) {
            time.addAndGet(rand.nextLong(0,2000))
            val id = rand.nextInt(states.size)
            val s = states[id]; val now = time.get(); val scope = id.toString()
            when (rand.nextInt(3)) {
                0 -> {
                    val expected = when {
                        s.cooldown > now -> GameProviderReservation.Blocked(s.cooldown-now)
                        s.next > now -> GameProviderReservation.Wait(s.next-now)
                        else -> { s.next = now+s.interval; GameProviderReservation.Granted }
                    }
                    check(model.reserve(scope) == expected)
                }
                1 -> {
                    val duration = rand.nextLong(250,60001)
                    model.recordInterval(scope,duration)
                    s.interval = duration; s.next = maxOf(s.next,now+duration)
                    check(model.reserve(scope) == if (s.cooldown > now)
                        GameProviderReservation.Blocked(s.cooldown-now) else GameProviderReservation.Wait(s.next-now))
                }
                else -> {
                    val duration = rand.nextLong(1,100000)
                    model.recordCooldown(scope,duration)
                    s.cooldown = maxOf(s.cooldown,now+duration)
                    check(model.reserve(scope) == GameProviderReservation.Blocked(s.cooldown-now))
                }
            }
        }
    }

    @Test fun credentialScopeIsAccountBoundAndPasswordIndependent() {
        val ss = GameMetadataProviderIds.SCREENSCRAPER
        val db = GameMetadataProviderIds.THEGAMESDB
        val keys = GameMetadataCredentials("dev","pass","account","old","key")
        val a = gameProviderCredentialScope(ss,keys); val b = gameProviderCredentialScope(db,keys)
        check(a != b)
        check(a == gameProviderCredentialScope(ss,keys.copy(screenScraperPassword="new")))
        check(a != gameProviderCredentialScope(ss,keys.copy(screenScraperUser="other")))
        check(b != gameProviderCredentialScope(db,keys.copy(theGamesDbApiKey="other")))
        check(gameProviderCredentialScope(ss,keys.copy(screenScraperDevId="a\u0000b",screenScraperUser="c")) !=
            gameProviderCredentialScope(ss,keys.copy(screenScraperDevId="a",screenScraperUser="b\u0000c")))
    }
}
