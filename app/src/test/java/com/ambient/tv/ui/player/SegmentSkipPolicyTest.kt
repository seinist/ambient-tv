package com.ambient.tv.ui.player

import com.ambient.tv.domain.model.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random
import com.ambient.tv.youtube.YouTubeSponsorSegment
import com.ambient.tv.youtube.SponsorBlockCategories

class SegmentSkipPolicyTest {
    private val intro = PlaybackSegment("intro", 10_000, 40_000)
    private val credits = PlaybackSegment("credits", 80_000, 90_000)
    @Test fun boundariesExcludeTheEndAndPreservePostCreditScenes() {
        val policy = SegmentSkipPolicy()
        val segments = listOf(intro, credits)
        assertNull(policy.active(segments, 9_999))
        assertEquals(intro, policy.active(segments, 10_000))
        assertNull(policy.active(segments, 40_000))
        assertEquals(credits, policy.active(segments, 89_999))
        assertNull(policy.active(segments, 90_000))
    }
    @Test fun pausedPlaybackDoesNotConsumeTheAutomaticAction() {
        val policy = SegmentSkipPolicy()
        assertNull(policy.automaticTarget(listOf(intro), 20_000, false))
        assertEquals(intro, policy.automaticTarget(listOf(intro), 20_000, true))
        assertNull(policy.automaticTarget(listOf(intro), 20_500, true))
    }
    @Test fun RewindingIntoAnIntroNeverTriggersAnAutomaticSkip() {
        val policy = SegmentSkipPolicy()
        policy.automaticTarget(listOf(intro), 60_000, true)
        assertNull(policy.automaticTarget(listOf(intro), 15_000, true))
        assertEquals(intro, policy.active(listOf(intro), 15_000))
    }
    @Test fun rewindingBeforeIntroAlsoSuppressesAutomaticSkip() {
        val policy = SegmentSkipPolicy()
        policy.automaticTarget(listOf(intro), 60_000, true)
        policy.automaticTarget(listOf(intro), 0, true)
        assertNull(policy.automaticTarget(listOf(intro), 10_000, true))
    }
    @Test fun introAndCreditsAreHandledIndependently() {
        val policy = SegmentSkipPolicy()
        val segments = listOf(intro, credits)
        assertEquals(intro, policy.automaticTarget(segments, 15_000, true))
        assertEquals(credits, policy.automaticTarget(segments, 81_000, true))
        assertNull(policy.automaticTarget(segments, 81_500, true))
    }
    @Test fun invalidAndOutOfRangeMarkersAreNotActionable() {
        val invalid = listOf(intro.copy(startMs = -1), intro.copy(endMs = 10_000),
            intro.copy(endMs = 200_000), intro.copy(type = "commercial"), intro.copy(endMs = -1))
        assertEquals(listOf(intro, credits), normalizePlaybackSegments(invalid + credits + intro + intro, 100_000))
    }
    @Test fun lastSegmentNeverSeeksToTheExactEndOrBackwards() {
        assertEquals(98_500L, safeSegmentSkipTarget(100_000L, 80_000L, 100_000L))
        assertEquals(99_000L, safeSegmentSkipTarget(99_000L, 80_000L, 100_000L))
        assertNull(safeSegmentSkipTarget(100_000L, 99_300L, 100_000L))
        assertNull(safeSegmentSkipTarget(-1L, 90_000L, 100_000L))
        assertEquals(40_000L, safeSegmentSkipTarget(40_000L, 12_000L, 100_000L))
    }

    @Test fun sponsorSegmentsAreAutoHandledOncePerPlayback() {
        val sponsor = PlaybackSegment("sponsor", 80_000L, 100_000L)
        val policy = SegmentSkipPolicy()
        assertNull(policy.automaticTarget(listOf(sponsor), 80_500L, false))
        assertEquals(sponsor, policy.automaticTarget(listOf(sponsor), 80_500L, true))
        assertNull(policy.automaticTarget(listOf(sponsor), 81_000L, true))
        assertEquals(listOf(sponsor), normalizePlaybackSegments(listOf(sponsor), 100_000L))
    }

    @Test fun sponsorSkipKeepsTheDecoderAwayFromEofAndSkipsOnlyOnce() {
        val policy = BackgroundSponsorSkipPolicy()
        val segments = listOf(com.ambient.tv.youtube.YouTubeSponsorSegment(80_000L, 100_000L, "sponsor"))
        assertNull(policy.nextSeek(7, segments, 80_500L, 100_000L, playing = false))
        assertEquals(98_500L, policy.nextSeek(7, segments, 80_500L, 100_000L, playing = true))
        assertNull(policy.nextSeek(7, segments, 81_000L, 100_000L, playing = true))
        // A late SponsorBlock refresh may adjust an endpoint but must not skip twice.
        assertNull(policy.nextSeek(7, listOf(com.ambient.tv.youtube.YouTubeSponsorSegment(80_000L, 101_000L, "sponsor")), 81_000L, 100_000L, playing = true))
    }

    @Test fun terminalSponsorTooShortToSeekAndNewSessionCanSkipAgain() {
        val policy = BackgroundSponsorSkipPolicy()
        val terminal = listOf(com.ambient.tv.youtube.YouTubeSponsorSegment(99_000L, 100_000L, "sponsor"))
        assertNull(policy.nextSeek(7, terminal, 99_300L, 100_000L, playing = true))
        assertNull(policy.nextSeek(7, terminal, 99_400L, 100_000L, playing = true))
        assertEquals(98_500L, policy.nextSeek(8, listOf(com.ambient.tv.youtube.YouTubeSponsorSegment(80_000L, 100_000L, "sponsor")),
            80_500L, 100_000L, playing = true))
    }

    @Test fun sponsorSegmentsArrivingAfterPlaybackStartsBecomeSkippable() {
        val policy = BackgroundSponsorSkipPolicy()
        assertNull(policy.nextSeek(3, emptyList(), 20_000L, 60_000L, playing = true))
        assertNull(policy.nextSeek(3, listOf(com.ambient.tv.youtube.YouTubeSponsorSegment(15_000L, 30_000L, "sponsor")), 20_000L, 0L, playing = true))
        assertEquals(30_000L, policy.nextSeek(3, listOf(com.ambient.tv.youtube.YouTubeSponsorSegment(15_000L, 30_000L, "sponsor")),
            20_000L, 60_000L, playing = true))
        assertNull(policy.nextSeek(3, listOf(com.ambient.tv.youtube.YouTubeSponsorSegment(-1L, 30_000L, "sponsor")), 20_000L,
            60_000L, playing = true))
    }

    @Test fun nearEofSponsorSkipCannotBeRearmedByDecoderKeyframeJitter() {
        val policy = BackgroundSponsorSkipPolicy()
        val finalAd = listOf(com.ambient.tv.youtube.YouTubeSponsorSegment(95_000L, 98_000L, "sponsor"))
        assertEquals(98_000L, policy.nextSeek(10L, finalAd, 95_500L, 100_000L, playing = true))
        // A native seek first reports the desired position outside the ad, then decodes
        // again from a previous keyframe inside it. It must not jump forward repeatedly.
        assertNull(policy.nextSeek(10L, finalAd, 98_100L, 100_000L, playing = true))
        assertNull(policy.nextSeek(10L, finalAd, 98_600L, 100_000L, playing = true))
        assertNull(policy.nextSeek(10L, finalAd, 96_000L, 100_000L, playing = true))
        // SponsorBlock's asynchronous endpoint updates must not rearm the same ad.
        val extended = listOf(com.ambient.tv.youtube.YouTubeSponsorSegment(95_000L, 100_000L, "sponsor"))
        assertNull(policy.nextSeek(10L, extended, 96_500L, 100_000L, playing = true))
        // A new item/generation gets a fresh auto-skip.
        assertEquals(98_500L, policy.nextSeek(11L, extended, 96_500L, 100_000L, playing = true))
    }

    @Test fun sponsorCoveringEofSkipsOnlyOnceEvenAfterAFalseOutsideWindow() {
        val policy = BackgroundSponsorSkipPolicy()
        val finalAd = listOf(com.ambient.tv.youtube.YouTubeSponsorSegment(94_000L, 100_000L, "sponsor"))
        assertEquals(98_500L, policy.nextSeek(3L, finalAd, 94_200L, 100_000L, playing = true))
        assertNull(policy.nextSeek(3L, finalAd, 100_000L, 100_000L, playing = true))
        assertNull(policy.nextSeek(3L, finalAd, 100_200L, 100_000L, playing = true))
        assertNull(policy.nextSeek(3L, finalAd, 95_000L, 100_000L, playing = true))
        assertNull(policy.nextSeek(3L, finalAd, 98_600L, 100_000L, playing = true))
    }

    @Test fun hiddenNextUpCanAdvanceAtTerminalAutoSponsorButNeverBypassConfirmation() {
        val finalAd = listOf(com.ambient.tv.youtube.YouTubeSponsorSegment(95_000L, 100_000L, "sponsor"))
        val modes = com.ambient.tv.youtube.SponsorBlockCategories.DEFAULTS
        fun due(
            range: List<com.ambient.tv.youtube.YouTubeSponsorSegment> = finalAd,
            mode: Map<String, String> = modes,
            position: Long = 96_000L,
            duration: Long = 100_000L,
            autoplay: Boolean = true,
            overlay: Boolean = false,
            confirm: Boolean = false,
        ) = terminalSponsorAutoAdvance(position, duration, range, mode, autoplay, overlay, confirm)

        assertTrue(due())
        assertTrue(due(position = 98_500L)) // the safe 1.5-second end tail
        assertFalse(due(autoplay = false))
        assertFalse(due(overlay = true))
        assertFalse(due(confirm = true)) // still-watching must appear at actual EOF
        assertFalse(due(mode = modes + ("sponsor" to "button")))
        assertFalse(due(mode = modes + ("sponsor" to "mark")))
        assertFalse(due(mode = modes + ("sponsor" to "off")))
        assertFalse(due(range = emptyList()))
        assertFalse(due(position = 94_000L))
        assertFalse(due(position = 100_000L))
        assertFalse(due(duration = 0L))
        // A 2-5 second gap can contain a real ending: keep playback, despite the
        // near-EOF re-arm guard preventing another automatic skip.
        assertFalse(due(range = listOf(finalAd.single().copy(endMs = 97_000L))))
        assertTrue(due(range = listOf(finalAd.single().copy(endMs = 99_500L))))
    }

    @Test fun manualSponsorSeekUsesTheOriginalMediaClockAndRespectsCategoryModes() {
        val ranges = listOf(
            com.ambient.tv.youtube.YouTubeSponsorSegment(20_000L, 40_000L, "sponsor"),
            com.ambient.tv.youtube.YouTubeSponsorSegment(60_000L, 80_000L, "intro"),
            com.ambient.tv.youtube.YouTubeSponsorSegment(85_000L, 95_000L, "preview"),
        )
        val modes = com.ambient.tv.youtube.SponsorBlockCategories.DEFAULTS
        assertEquals(40_000L, sponsorBlockSeekTarget(30_000L, ranges, 100_000L, modes))
        assertEquals(19_000L, sponsorBlockSeekTarget(30_000L, ranges, 100_000L, modes, backward = true))
        assertEquals(40_000L, sponsorBlockSeekTarget(20_000L, ranges, 100_000L, modes)) // start is included
        assertEquals(40_000L, sponsorBlockSeekTarget(40_000L, ranges, 100_000L, modes))
        assertEquals(70_000L, sponsorBlockSeekTarget(70_000L, ranges, 100_000L, modes)) // button
        assertEquals(90_000L, sponsorBlockSeekTarget(90_000L, ranges, 100_000L, modes)) // mark
        assertEquals(10_000L, sponsorBlockSeekTarget(10_000L, ranges, 100_000L, modes))
        assertEquals(40_000L, sponsorBlockSeekTarget(30_000L, ranges, 100_000L,
            modes + ("sponsor" to "auto")))
        assertEquals(30_000L, sponsorBlockSeekTarget(30_000L, ranges, 100_000L,
            modes + ("sponsor" to "off")))
    }

    @Test fun manualSponsorSeekHandlesOverlapsAndFinalTailSafely() {
        val modes = com.ambient.tv.youtube.SponsorBlockCategories.DEFAULTS
        val overlapping = listOf(
            com.ambient.tv.youtube.YouTubeSponsorSegment(10_000L, 35_000L, "sponsor"),
            com.ambient.tv.youtube.YouTubeSponsorSegment(30_000L, 50_000L, "selfpromo"),
        )
        assertEquals(50_000L, sponsorBlockSeekTarget(20_000L, overlapping, 100_000L, modes))
        assertEquals(9_000L, sponsorBlockSeekTarget(32_000L, overlapping, 100_000L, modes, backward = true))
        assertEquals(20_000L, sponsorBlockSeekTarget(20_000L, overlapping, 0L, modes))
        val final = listOf(com.ambient.tv.youtube.YouTubeSponsorSegment(70_000L, 100_000L, "sponsor"))
        assertEquals(98_500L, sponsorBlockSeekTarget(80_000L, final, 100_000L, modes))
        // The final 1.5-second safety tail must play naturally, never seek backwards.
        assertEquals(99_300L, sponsorBlockSeekTarget(99_300L, final, 100_000L, modes))
    }

    @Test fun backgroundSponsorSkipRearmsOnlyAfterAConfirmedExit() {
        val policy = BackgroundSponsorSkipPolicy()
        val segments = listOf(com.ambient.tv.youtube.YouTubeSponsorSegment(20_000L, 40_000L, "sponsor"))
        assertEquals(40_000L, policy.nextSeek(7L, segments, 25_000L, 100_000L, playing = true))
        assertNull(policy.nextSeek(7L, segments, 26_000L, 100_000L, playing = true))
        assertNull(policy.nextSeek(7L, segments, 40_000L, 100_000L, playing = true))
        // One optimistic outside report is not enough; native decoders can report a prior keyframe.
        assertNull(policy.nextSeek(7L, segments, 26_000L, 100_000L, playing = true))
        assertNull(policy.nextSeek(7L, segments, 45_000L, 100_000L, playing = true))
        assertNull(policy.nextSeek(7L, segments, 46_000L, 100_000L, playing = true))
        assertEquals(40_000L, policy.nextSeek(7L, segments, 25_000L, 100_000L, playing = true))
    }

    @Test fun backgroundSponsorSkipDoesNotSkipButtonOrMarkSegments() {
        val policy = BackgroundSponsorSkipPolicy()
        val modes = com.ambient.tv.youtube.SponsorBlockCategories.DEFAULTS
        val segments = listOf(
            com.ambient.tv.youtube.YouTubeSponsorSegment(10_000L, 20_000L, "intro"),
            com.ambient.tv.youtube.YouTubeSponsorSegment(30_000L, 40_000L, "preview"),
        )
        assertNull(policy.nextSeek(1L, segments, 12_000L, 100_000L, playing = true, modes = modes))
        assertNull(policy.nextSeek(1L, segments, 35_000L, 100_000L, playing = true, modes = modes))
        assertEquals(20_000L, policy.nextSeek(1L, segments, 12_000L, 100_000L,
            playing = true, modes = modes + ("intro" to "auto")))
    }

    @Test fun embyMarkersPairWithoutRelyingOnChapterNames() {
        val segments = playbackSegmentsFromMarkers(listOf("IntroEnd" to 40_000L, "Chapter" to 0L,
            "IntroStart" to 10_000L, "CreditsStart" to 80_000L, "IntroStart" to 95_000L))
        assertEquals(listOf(intro, credits.copy(endMs = -1)), segments)
        assertEquals(segments, normalizePlaybackSegments(segments, 100_000))
    }
    @Test fun missingIntroStartDoesNotInventASegment() {
        assertTrue(playbackSegmentsFromMarkers(listOf("IntroEnd" to 40_000L)).isEmpty())
    }
    @Test fun openEndedCreditsRemainExplicitlyOpenEnded() {
        val open = credits.copy(endMs = -1)
        assertEquals(open, SegmentSkipPolicy().active(listOf(open), 99_000))
        assertEquals(-1L, normalizePlaybackSegments(listOf(open), 100_000).single().endMs)
    }
    @Test fun preparedRangesPreserveFullCapAndObserveInPlaceUpdates() {
        val prepared = PreparedAutomaticSponsorRanges()
        val ranges = MutableList(100) { YouTubeSponsorSegment(it * 100L, it * 100L + 50L, "intro") }
        ranges += YouTubeSponsorSegment(15_000L, 20_000L, "sponsor")
        val modes = SponsorBlockCategories.DEFAULTS.toMutableMap()
        val initial = prepared.get(ranges, 30_000L, modes)
        assertTrue(initial.isEmpty()) // The button segments count toward the normalization cap.
        assertSame(initial, prepared.get(ranges.toList(), 30_000L, modes.toMap()))
        modes["intro"] = "off"
        val enabled = prepared.get(ranges, 30_000L, modes)
        assertEquals(listOf(PlaybackSegment("sponsor:sponsor", 15_000L, 20_000L)), enabled)
        assertSame(enabled, prepared.get(ranges, 30_000L, modes))
        ranges[ranges.lastIndex] = ranges.last().copy(endMs = 25_000L)
        assertEquals(25_000L, prepared.get(ranges, 30_000L, modes).single().endMs)
        assertEquals(20_000L, enabled.single().endMs)
        assertEquals(18_000L, prepared.get(ranges, 18_000L, modes).single().endMs)
        modes["sponsor"] = "button"
        assertTrue(prepared.get(ranges, 30_000L, modes).isEmpty())
        modes["sponsor"] = "auto"
        val beforeClear = prepared.get(ranges, 30_000L, modes)
        prepared.clear()
        assertEquals(beforeClear, prepared.get(ranges, 30_000L, modes))
        assertNotSame(beforeClear, prepared.get(ranges, 30_000L, modes))
    }

    @Test fun releasingPreparationDoesNotRearmPreviouslySkippedRanges() {
        val policy = BackgroundSponsorSkipPolicy()
        val ranges = listOf(YouTubeSponsorSegment(95_000L, 100_000L, "sponsor"))
        assertEquals(98_500L, policy.nextSeek(1L, ranges, 95_000L, 100_000L, true))
        policy.releasePreparedRanges()
        assertNull(policy.nextSeek(1L, ranges, 96_000L, 100_000L, true))
        policy.releasePreparedRanges()
        assertNull(policy.nextSeek(1L, ranges, 100_000L, 100_000L, true))
        assertNull(policy.nextSeek(1L, ranges, 100_000L, 100_000L, true))
        assertNull(policy.nextSeek(1L, ranges, 95_000L, 100_000L, true))
        assertEquals(98_500L, policy.nextSeek(2L, ranges, 95_000L, 100_000L, true))
    }

    @Test fun cachedBackgroundPolicyMatchesOriginalAcrossRangeModeDurationAndGenerationChanges() {
        val random = Random(642)
        repeat(150) {
            val original = OriginalBackgroundSponsorSkipPolicy()
            val candidate = BackgroundSponsorSkipPolicy()
            val categories = SponsorBlockCategories.ALL
            val modes = SponsorBlockCategories.DEFAULTS.toMutableMap()
            val ranges = mutableListOf<YouTubeSponsorSegment>()
            var generation = 1L
            var duration = 100_000L
            var position = 0L
            repeat(400) { tick ->
                if (tick % 37 == 0) {
                    ranges.clear()
                    repeat(random.nextInt(0, 130)) {
                        val start = random.nextLong(-1_000L, 100_001L)
                        ranges += YouTubeSponsorSegment(start, start + random.nextLong(-500L, 20_001L), categories.random(random))
                        if (random.nextInt(10) == 0) ranges += ranges.last()
                    }
                }
                if (tick % 23 == 0) modes[categories.random(random)] = SponsorBlockCategories.MODES.random(random)
                if (tick % 71 == 0) duration = listOf(0L, 70_000L, 100_000L, 120_000L, Long.MAX_VALUE).random(random)
                if (tick % 113 == 0) generation++
                if (tick % 13 == 0) position = random.nextLong(-500L, 120_001L)
                else position += random.nextLong(0L, 2_000L)
                val playing = random.nextBoolean()
                if (tick % 17 == 0) candidate.releasePreparedRanges()
                assertEquals(original.nextSeek(generation, ranges, position, duration, playing, modes),
                    candidate.nextSeek(generation, ranges, position, duration, playing, modes))
            }
        }
    }

}


private class OriginalBackgroundSponsorSkipPolicy {
    private var generation: Long? = null
    private val handledStarts = mutableSetOf<Long>()
    /** Terminal skips stay handled for the whole item, even after optimistic outside samples. */
    private val terminalHandledStarts = mutableSetOf<Long>()
    // A decoder may briefly report a seek target outside a range before falling back to its
    // preceding keyframe. Require two outside polls to re-arm, not a single optimistic sample.
    private val outsideSamples = mutableMapOf<Long, Int>()

    fun nextSeek(
        playbackGeneration: Long,
        ranges: List<com.ambient.tv.youtube.YouTubeSponsorSegment>,
        positionMs: Long,
        durationMs: Long,
        playing: Boolean,
        /** Only categories set to "auto" are skipped here; "button" belongs to the overlay. */
        modes: Map<String, String> = com.ambient.tv.youtube.SponsorBlockCategories.DEFAULTS,
    ): Long? {
        if (generation != playbackGeneration) {
            generation = playbackGeneration
            handledStarts.clear()
            terminalHandledStarts.clear()
            outsideSamples.clear()
        }
        // Without a known EOF, a segment's end may be the decoder's final timestamp.
        // Wait for playback duration rather than risking an exact-end seek.
        if (ranges.isEmpty() || durationMs <= 0L) return null
        val segments = com.ambient.tv.youtube.youtubeSponsorTimeline(
            com.ambient.tv.domain.model.PlaybackTimeline(), ranges, durationMs, modes,
        ).segments.filter { com.ambient.tv.youtube.sponsorCategoryOf(it.type)?.let(modes::get) == "auto" }
        // Previously skipped ranges must become actionable again after playback actually
        // leaves them. Otherwise a later user seek back into the same sponsor is never skipped.
        for (start in handledStarts.toList()) {
            // Near EOF, a seek may land on an older keyframe or temporarily report a
            // position past the segment; re-arming would skip the same final seconds forever.
            // Manual seeks are redirected separately by sponsorBlockSeekTarget.
            if (start in terminalHandledStarts) continue
            val stillInside = segments.any { it.startMs == start && positionMs >= it.startMs && positionMs < it.endMs }
            if (stillInside) {
                outsideSamples.remove(start)
            } else {
                val samples = (outsideSamples[start] ?: 0) + 1
                if (samples >= 2) {
                    handledStarts.remove(start)
                    outsideSamples.remove(start)
                } else outsideSamples[start] = samples
            }
        }
        if (!playing) return null
        val active = segments.firstOrNull {
            positionMs >= it.startMs && positionMs < it.endMs && it.startMs !in handledStarts
        } ?: return null
        handledStarts.add(active.startMs)
        if (active.endMs >= durationMs - 5_000L) {
            terminalHandledStarts.add(active.startMs)
        }
        return safeSegmentSkipTarget(active.endMs, positionMs, durationMs)
    }
}
