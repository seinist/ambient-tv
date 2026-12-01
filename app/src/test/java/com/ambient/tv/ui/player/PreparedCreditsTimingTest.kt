package com.ambient.tv.ui.player

import com.ambient.tv.domain.model.PlaybackSegment
import com.ambient.tv.domain.model.normalizePlaybackSegments
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class PreparedCreditsTimingTest {
    private fun originalFinal(position: Long, duration: Long, segments: List<PlaybackSegment>): PlaybackSegment? {
        if (duration <= 0L || position < 0L) return null
        val last = normalizePlaybackSegments(segments, duration).filter { it.type == "credits" }.lastOrNull()
            ?: return null
        return last.takeIf { position >= it.startMs && (it.endMs == -1L || it.endMs >= duration) && position <= duration }
    }

    private fun originalTiming(position: Long, duration: Long, segments: List<PlaybackSegment>, useCredits: Boolean, lead: Int): NextUpTiming {
        val remaining = (duration - position).coerceAtLeast(0)
        val credits = if (useCredits) segments.filter { it.type == "credits" } else emptyList()
        val active = credits.firstOrNull { position >= it.startMs && (it.endMs < 0L || position < it.endMs) }
        val offer = active != null || (credits.isEmpty() && remaining <= lead.coerceAtLeast(1) * 1_000L)
        val window = active?.let { ((duration - it.startMs).coerceAtLeast(1) + 999) / 1_000 }
            ?.coerceAtMost(Int.MAX_VALUE.toLong())?.toInt() ?: lead.coerceAtLeast(1)
        return NextUpTiming(remaining, active, offer, window)
    }

    @Test fun preparedInputsPreserveOrderingDuplicatesCapsAndCountdown() {
        val random = Random(642)
        val types = listOf("credits", "intro", "sponsor", "sponsor:outro", "unrelated")
        repeat(250) { batch ->
            val duration = when (batch % 20) {
                0 -> 0L
                1 -> -1L
                2 -> Long.MAX_VALUE
                else -> random.nextLong(1_000L, 180_001L)
            }
            val raw = buildList {
                repeat(random.nextInt(0, 170)) {
                    val start = random.nextLong(-1_000L, 180_001L)
                    val end = when (random.nextInt(6)) {
                        0 -> -1L
                        1 -> duration
                        2 -> start
                        else -> start + random.nextLong(-2_000L, 50_000L)
                    }
                    add(PlaybackSegment(types[random.nextInt(types.size)], start, end))
                    if (random.nextInt(10) == 0) add(last())
                }
            }
            val useCredits = random.nextBoolean()
            val lead = random.nextInt(-3, 80)
            val credits = if (useCredits) raw.filter { it.type == "credits" } else emptyList()
            val final = finalCreditsMarker(duration, raw)
            val originalCountdown = CreditsCountdown()
            val preparedCountdown = CreditsCountdown()
            repeat(40) { i ->
                val position = when (i) {
                    0 -> -1L
                    1 -> 0L
                    2 -> duration
                    3 -> duration - 1L
                    4 -> Long.MAX_VALUE
                    else -> random.nextLong(-1_000L, 190_001L)
                }
                val expected = originalFinal(position, duration, raw)
                val actual = activeFinalCreditsAt(position, duration, final)
                assertEquals(expected, actual)
                assertEquals(expected, finalCreditsAt(position, duration, raw))
                val timing = originalTiming(position, duration, raw, useCredits, lead)
                assertEquals(timing, nextUpTimingForCredits(position, duration, credits, lead))
                assertEquals(timing, nextUpTiming(position, duration, raw, useCredits, lead))
                val playing = random.nextBoolean()
                val delay = random.nextInt(0, 12)
                assertEquals(originalCountdown.update(expected, position, playing, delay),
                    preparedCountdown.update(actual, position, playing, delay))
            }
        }
    }

    @Test fun earlierNonCreditsCountTowardTheNormalizationCapAndLastTieWins() {
        val cap = List(100) { PlaybackSegment("intro", it.toLong(), it.toLong() + 1L) } +
            PlaybackSegment("credits", 100L, -1L)
        assertNull(finalCreditsMarker(1000L, cap))
        val ties = listOf(PlaybackSegment("credits", 100L, -1L), PlaybackSegment("credits", 100L, 200L))
        assertNull(finalCreditsMarker(1000L, ties))
        assertEquals(ties.first(), finalCreditsMarker(1000L, ties.reversed()))
    }
}
