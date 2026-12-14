package com.ambient.tv.games.metadata

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Test

class GameMetadataCandidateLimitTest {
    @Test fun buildsOnlyReturnedCandidatesInLegacyOrder() {
        val random = Random(594)
        repeat(1000) {
            val names = List(random.nextInt(0, 40)) { random.nextInt(35) }
            val platforms = List(random.nextInt(0, 8)) { random.nextInt(8) }
            val limit = random.nextInt(0, 140)
            var calls = 0
            val result = boundedGameMetadataCandidates(names, platforms, limit) { n, p ->
                calls++
                n to p
            }
            val expected = names.flatMap { n -> platforms.map { p -> n to p } }.take(limit)
            assertEquals(expected, result)
            assertEquals(expected.size, calls)
        }
    }
}
