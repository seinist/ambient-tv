package com.ambient.tv.youtube

import org.junit.Assert.*
import org.junit.Test

class YouTubeResumeTest {
    private fun stream(live: Boolean = false, id: String = "video") = YouTubePlayback(id, "SmartTube", uri = "https://fixture.invalid/video.mpd", isLive = live)
    private fun metadata(id: String = "video") = YouTubeMetadata(id, "Title", durationMs = 120_000, percentWatched = 25)

    @Test fun partlyWatchedResumes() {
        assertEquals(30_000L, youtubeResumeMs(120_000, 25, isLive = false))
        assertEquals(112_800L, youtubeResumeMs(120_000, 94, isLive = false))
    }

    @Test fun finishedVideosStartFromTheBeginning() {
        assertEquals(0L, youtubeResumeMs(120_000, 95, isLive = false))
        assertEquals(0L, youtubeResumeMs(120_000, 100, isLive = false))
    }

    @Test fun staleEndPositionIsDroppedBeforeRewindCanMakeItLookPartial() {
        val finished = stream().copy(durationMs = 120_000L, resumeMs = 120_000L, resumeResolved = true)
        val next = prepareYouTubeSavedResume(finished, 30)
        assertEquals(0L, next.resumeMs)
        assertTrue(next.resumeResolved)
    }

    @Test fun liveAndUnknownStartAtZero() {
        assertEquals(0L, youtubeResumeMs(120_000, 50, isLive = true))
        assertEquals(0L, youtubeResumeMs(120_000, null, isLive = false))
    }

    @Test fun cardProgressResolvesBeforeOptionalMetadataAndCannotBeOverwrittenDuringStartup() {
        val id = "resume-card-before-watch-next"
        YouTubeLocalProgress.observeRemote(id, 40)
        val loaded = applyYouTubePlaybackMetadata(stream(id = id).copy(durationMs = 120_000), null)
        assertEquals(48_000L, loaded.resumeMs)
        assertTrue(loaded.resumeResolved)

        // A startup report or another request may update history while watch-next is pending.
        // This launch already captured its start, so enrichment must never recalculate it.
        YouTubeLocalProgress.record(id, positionMs = 0, durationMs = 120_000)
        val enriched = applyYouTubePlaybackMetadata(loaded, metadata(id).copy(percentWatched = 80))
        assertEquals(48_000L, enriched.resumeMs)
        assertTrue(enriched.resumeResolved)
    }

    @Test fun currentCardProgressIncludingZeroOverridesOldPositiveMetadata() {
        for (percent in listOf(40, 0)) {
            val id = "resume-current-card-$percent"
            YouTubeLocalProgress.observeRemote(id, percent)
            val loaded = applyYouTubePlaybackMetadata(stream(id = id), metadata(id).copy(percentWatched = 80))
            assertEquals(120_000L * percent / 100, loaded.resumeMs)
            assertTrue(loaded.resumeResolved)
        }
    }

    @Test fun exactLocalPositionAndDurationResolveWithoutWatchNextOrStreamLength() {
        val id = "resume-exact-local-duration"
        YouTubeLocalProgress.record(id, positionMs = 60_005, durationMs = 120_000)
        val loaded = applyYouTubePlaybackMetadata(stream(id = id), null)
        assertEquals(120_000L, loaded.durationMs)
        assertEquals(60_005L, loaded.resumeMs)
        assertTrue(loaded.resumeResolved)
    }

    @Test fun exactLocalResumeRewindsOnceAndSurvivesLaterMetadata() {
        val id = "resume-exact-local-rewind"
        YouTubeLocalProgress.observeRemote(id, 20)
        YouTubeLocalProgress.record(id, positionMs = 60_005, durationMs = 120_000)
        val loaded = applyYouTubePlaybackMetadata(stream(id = id), null)
        val resumed = prepareYouTubeSavedResume(loaded, 10)
        assertEquals(50_005L, resumed.resumeMs)
        assertTrue(resumed.resumeResolved)
        assertEquals(50_005L,
            applyYouTubePlaybackMetadata(resumed, metadata(id).copy(percentWatched = 80)).resumeMs)
    }

    @Test fun completedLocalPlaybackCannotBeResurrectedByOldMetadata() {
        val id = "resume-completed-local"
        YouTubeLocalProgress.observeRemote(id, 60)
        // EOF can precede the advertised length; completion is explicit, not a leftover clock.
        YouTubeLocalProgress.record(id, positionMs = 71_999, durationMs = 120_000, completed = true)
        val loaded = applyYouTubePlaybackMetadata(stream(id = id), metadata(id).copy(percentWatched = 60))
        assertEquals(100, YouTubeLocalProgress.percent(id, 60))
        assertEquals(0L, loaded.resumeMs)
        assertTrue(loaded.resumeResolved)
        assertEquals(0L,
            applyYouTubePlaybackMetadata(loaded, metadata(id).copy(percentWatched = 80)).resumeMs)
    }

    @Test fun finishedCardLocksStartAtZeroBeforeOptionalMetadata() {
        val id = "resume-finished-card"
        YouTubeLocalProgress.observeRemote(id, 95)
        val loaded = applyYouTubePlaybackMetadata(stream(id = id).copy(durationMs = 120_000), null)
        assertEquals(0L, loaded.resumeMs)
        assertTrue(loaded.resumeResolved)
        assertEquals(0L,
            applyYouTubePlaybackMetadata(loaded, metadata(id).copy(percentWatched = 40)).resumeMs)
    }

    @Test fun knownStreamLengthWithoutAnyProgressStillWaitsForMetadata() {
        val id = "resume-unknown-progress"
        val loaded = applyYouTubePlaybackMetadata(stream(id = id).copy(durationMs = 120_000), null)
        assertFalse(loaded.resumeResolved)
        val waiting = prepareYouTubeSavedResume(loaded, 10)
        val resolved = applyYouTubePlaybackMetadata(waiting, metadata(id))
        assertEquals(20_000L, resolved.resumeMs)
        assertTrue(resolved.resumeResolved)
        assertEquals(20_000L, applyYouTubePlaybackMetadata(resolved, metadata(id)).resumeMs)
    }

    @Test fun lateMetadataIgnoresThisPlaybacksFirstPositiveReport() {
        for (rewind in listOf(0, 10)) {
            val id = "resume-late-after-startup-report-$rewind"
            val loaded = applyYouTubePlaybackMetadata(stream(id = id).copy(durationMs = 120_000), null)
            assertFalse(loaded.resumeResolved)
            val waiting = prepareYouTubeSavedResume(loaded, rewind)
            YouTubeLocalProgress.record(id, positionMs = 1_000, durationMs = 120_000)

            val resolved = applyYouTubePlaybackMetadata(waiting, metadata(id), useCurrentProgress = false)
            assertEquals(30_000L - rewind * 1_000L, resolved.resumeMs)
            assertTrue(resolved.resumeResolved)
            assertEquals(resolved.resumeMs,
                applyYouTubePlaybackMetadata(resolved, metadata(id), useCurrentProgress = false).resumeMs)
        }
    }

    @Test fun lateMetadataCannotOverrideTheCardStartEvenWhenCurrentProgressIsIgnored() {
        val id = "resume-card-locked-before-late-enrichment"
        YouTubeLocalProgress.observeRemote(id, 40)
        val loaded = applyYouTubePlaybackMetadata(stream(id = id).copy(durationMs = 120_000), null)
        val enriched = applyYouTubePlaybackMetadata(loaded, metadata(id).copy(percentWatched = 80),
            useCurrentProgress = false)
        assertEquals(48_000L, enriched.resumeMs)
        assertTrue(enriched.resumeResolved)
    }

    @Test fun failedLateMetadataDoesNotTurnCurrentPlaybackIntoAHistoricalSeek() {
        val id = "resume-failed-late-metadata"
        val loaded = applyYouTubePlaybackMetadata(stream(id = id).copy(durationMs = 120_000), null)
        YouTubeLocalProgress.record(id, positionMs = 1_000, durationMs = 120_000)
        val unchanged = applyYouTubePlaybackMetadata(loaded, null, useCurrentProgress = false)
        assertEquals(0L, unchanged.resumeMs)
        assertFalse(unchanged.resumeResolved)
        // Reporting continues normally even if optional details never arrive.
        YouTubeLocalProgress.record(id, positionMs = 5_000, durationMs = 120_000)
        assertEquals(5_000L, YouTubeLocalProgress.resumePositionMs(id, 120_000))
    }

    @Test fun localSavedProgressNeverCreatesAHistoricalSeekForLivePlayback() {
        val id = "resume-exact-local-live"
        YouTubeLocalProgress.record(id, positionMs = 60_005, durationMs = 120_000)
        val loaded = applyYouTubePlaybackMetadata(stream(live = true, id = id), null)
        assertEquals(0L, loaded.resumeMs)
        assertEquals(0L, loaded.durationMs)
        assertTrue(loaded.resumeResolved)
    }

    @Test fun knownSavedResumeRewindsOnceAndMetadataCannotApplyItAgain() {
        val loaded = applyYouTubePlaybackMetadata(stream(), metadata())
        val resumed = prepareYouTubeSavedResume(loaded, 10)
        assertEquals(20_000L, resumed.resumeMs)
        assertTrue(resumed.resumeResolved)
        val enriched = applyYouTubePlaybackMetadata(resumed, metadata().copy(percentWatched = 50))
        assertEquals(20_000L, enriched.resumeMs)
        assertTrue(enriched.resumeResolved)
    }
    @Test fun lateSavedProgressUsesTheCapturedRewindAndThenLocksTheStart() {
        val waiting = prepareYouTubeSavedResume(stream(), 10)
        assertFalse(waiting.resumeResolved)
        val resolved = applyYouTubePlaybackMetadata(waiting, metadata())
        assertEquals(20_000L, resolved.resumeMs)
        assertTrue(resolved.resumeResolved)
        assertEquals(20_000L, applyYouTubePlaybackMetadata(resolved, metadata()).resumeMs)
    }
    @Test fun savedResumeClampedToZeroStillRejectsLaterHistoricalPositions() {
        val loaded = applyYouTubePlaybackMetadata(stream(), metadata().copy(percentWatched = 5))
        val resumed = prepareYouTubeSavedResume(loaded, 10)
        assertEquals(0L, resumed.resumeMs)
        assertTrue(resumed.resumeResolved)
        val later = applyYouTubePlaybackMetadata(resumed, metadata().copy(percentWatched = 50))
        assertEquals(0L, later.resumeMs)
        assertNull(lateYouTubeResumeTarget(false, 0, 60_000, false, resumeAlreadyApplied = true))
    }
    @Test fun explicitChapterAndRunningSessionPositionsSurviveMetadataEnrichment() {
        for (position in listOf(0L, 45_000L)) {
            val explicit = stream().copy(resumeMs = position, resumeResolved = true)
            assertEquals(position, applyYouTubePlaybackMetadata(explicit, metadata()).resumeMs)
        }
    }
    @Test fun liveHistoryAndInFlightMetadataCannotTurnAnOldClockIntoASeek() {
        val stale = stream(live = true).copy(
            durationMs = 7_200_000, resumeMs = 3_600_000,
            resumeResolved = true, resumeRewindSeconds = 10,
        )
        val immediate = youtubeAtLiveEdge(stale)
        assertEquals(0L, immediate.resumeMs)
        assertEquals(0L, immediate.durationMs)
        assertTrue(immediate.resumeResolved)
        assertEquals(0, immediate.resumeRewindSeconds)
        val enriched = applyYouTubePlaybackMetadata(stale,
            metadata().copy(durationMs = 5_400_000, percentWatched = 72))
        assertEquals(0L, enriched.resumeMs)
        assertEquals(0L, enriched.durationMs)
        assertTrue(enriched.resumeResolved)
        assertEquals(0, enriched.resumeRewindSeconds)
        assertTrue(enriched.timeline.chapters.isEmpty())
    }

    @Test fun completedBroadcastThatIsNowVodCanStillResume() {
        val archived = stream(live = false).copy(durationMs = 3_600_000)
        val enriched = applyYouTubePlaybackMetadata(archived,
            metadata().copy(durationMs = 3_600_000, percentWatched = 50))
        assertFalse(enriched.isLive)
        assertEquals(1_800_000L, enriched.resumeMs)
        assertEquals(1_800_000L, youtubeAtLiveEdge(enriched).resumeMs)
    }

    @Test fun publicationDateFromWatchNextEnrichesPlaybackWithoutChangingResumeOrSource() {
        val original = stream().copy(publishedDate = "vor 2 Tagen")
        val updated = applyYouTubePlaybackMetadata(original, metadata().copy(
            publishedDate = "  12.10.2026  ",
        ))
        assertEquals("12.10.2026", updated.publishedDate)
        assertEquals(original.uri, updated.uri)
        assertEquals(30_000L, updated.resumeMs)
        // Incomplete watch-next data may arrive later; it must not erase a valid early label.
        val blank = applyYouTubePlaybackMetadata(updated, metadata().copy(publishedDate = "  "))
        assertEquals("12.10.2026", blank.publishedDate)
    }

    @Test fun earlyPublicationLabelRemainsAvailableWhenWatchNextMetadataIsMissing() {
        val original = stream().copy(publishedDate = "vor 3 Tagen")
        assertEquals(original.publishedDate, applyYouTubePlaybackMetadata(original, null).publishedDate)
        assertEquals(original.publishedDate, applyYouTubePlaybackMetadata(original, metadata()).publishedDate)
        assertNull(applyYouTubePlaybackMetadata(stream(), metadata()).publishedDate)
    }

    @Test fun providerPublicationTimesHandleSecondsMillisAndRejectUntrustedNumbers() {
        assertEquals(1_700_000_000_000L, youtubePublicationEpochMs(1_700_000_000L))
        assertEquals(1_700_000_000_000L, youtubePublicationEpochMs(1_700_000_000_000L))
        assertNull(youtubePublicationEpochMs(0L))
        assertNull(youtubePublicationEpochMs(999_999_999_999_999L))
        assertEquals("vor 3 Tagen", youtubePublicationText("  vor 3 Tagen  "))
        assertEquals("2026-10-18", youtubePublicationText("2026-10-18"))
        assertEquals("2020", youtubePublicationText("2020")) // Year-only is not an epoch.
        assertNull(youtubePublicationText("1700000000000"))
        assertNull(youtubePublicationText("0"))
        assertNull(youtubePublicationText("unknown"))
    }

    @Test fun lateAbsoluteDateIsKeptWithoutCreatingAStringFromAnEpochNumber() {
        val instant = 1_700_000_000_000L
        // Older on-disk cache entries contain an epoch formatted as a String instead
        // of publishedAtMs; migrate them without ever showing the raw digits.
        val loaded = applyYouTubePlaybackMetadata(stream(), metadata().copy(
            publishedDate = "1700000000000",
        ))
        assertNull(loaded.publishedDate)
        assertEquals(instant, loaded.publishedAtMs)
        val unchanged = applyYouTubePlaybackMetadata(loaded, metadata())
        assertEquals(instant, unchanged.publishedAtMs)
    }

    @Test fun disabledRewindAndLivePlaybackKeepTheirExistingStarts() {
        val vod = prepareYouTubeSavedResume(applyYouTubePlaybackMetadata(stream(), metadata()), 0)
        assertEquals(30_000L, vod.resumeMs)
        val live = prepareYouTubeSavedResume(stream(live = true).copy(resumeMs = 30_000), 10)
        assertEquals(0L, live.resumeMs)
        assertTrue(live.resumeResolved)
    }
}
