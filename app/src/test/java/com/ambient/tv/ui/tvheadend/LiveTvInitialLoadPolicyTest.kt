package com.ambient.tv.ui.tvheadend

import com.ambient.tv.livetv.LiveTvChannel
import com.ambient.tv.livetv.LiveTvDashboard
import com.ambient.tv.livetv.LiveTvHbbtvApp
import com.ambient.tv.livetv.LiveTvServerInfo
import com.ambient.tv.livetv.LiveTvRecording
import com.ambient.tv.notifications.OperationFeedback
import org.junit.Assert.assertSame
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveTvInitialLoadPolicyTest {
    private val empty = LiveTvDashboard(
        serverInfo = LiveTvServerInfo("TV", null, null),
        channels = emptyList(),
        events = emptyList(),
        upcoming = emptyList(),
        recordings = emptyList(),
    )
    private val channel = LiveTvChannel("one", "One", 1, null)

    @Test fun emptyCachedDashboardDoesNotProveRemoteTabsAreEmptyBeforeRefresh() {
        for (tab in TvheadendTab.entries) {
            val initial = TvheadendUiState(dashboard = empty, tab = tab)
            assertTrue("tab: $tab", initial.awaitingInitialContent())
            assertFalse("tab: $tab", initial.copy(initialDashboardSettled = true).awaitingInitialContent())
            assertTrue("tab: $tab", initial.copy(initialDashboardSettled = true, refreshing = true).awaitingInitialContent())
        }
    }

    @Test fun progressiveChannelsKeepLiveAndGuideVisibleButOptionalTabsLoading() {
        val dashboard = empty.copy(channels = listOf(channel))
        val live = TvheadendUiState(dashboard = dashboard, tab = TvheadendTab.LIVE, refreshing = true)
        assertTrue(live.tabHasContent())
        assertFalse(live.awaitingInitialContent())
        assertFalse(live.copy(tab = TvheadendTab.GUIDE).awaitingInitialContent())
        assertTrue(live.copy(tab = TvheadendTab.RECORDINGS).awaitingInitialContent())
        assertTrue(live.copy(tab = TvheadendTab.TIMERS).awaitingInitialContent())
    }

    @Test fun guideProgressSettlesIndependentlyOfRecordingsAndTimers() {
        val loading = TvheadendUiState(dashboard = empty.copy(channels = listOf(channel)), refreshing = true)
        assertTrue(loading.programmeLoading())
        val preview = loading.copy(guideReadComplete = true, guidePreview = true)
        assertFalse(preview.programmeLoading())
        assertTrue(preview.connectionRequired)
        assertFalse(preview.programmeUnavailable())
        assertFalse(preview.showSavedSourceStatus())
        assertTrue(preview.copy(offline = true).programmeUnavailable())
        assertTrue(preview.copy(offline = true).showSavedSourceStatus())
        assertTrue(preview.copy(refreshing = false, initialDashboardSettled = true).showSavedSourceStatus())
        assertTrue(preview.copy(tab = TvheadendTab.TIMERS).awaitingInitialContent())
        assertTrue(preview.copy(guideReadComplete = false, guidePreview = false).programmeLoading())
        assertFalse(preview.copy(refreshing = false, initialDashboardSettled = true).programmeLoading())
    }

    @Test fun cachedScheduleUsesCurrentTimeWithoutGrantingServerAccess() {
        fun event(id: String, start: Long, stop: Long) = com.ambient.tv.livetv.LiveTvProgramme(
            eventId = id, channelUuid = channel.uuid, channelName = channel.name,
            title = id, startEpochSeconds = start, stopEpochSeconds = stop,
        )
        val old = event("old", 100, 200)
        val current = event("current", 200, 300)
        val next = event("next", 300, 400)
        val events = listOf(old, current, next)
        val state = TvheadendUiState(dashboard = empty.copy(channels = listOf(channel), events = events),
            savedView = true, refreshing = true, offline = true)
        assertSame(current, browseProgrammePair(events, 250).first)
        assertSame(next, browseProgrammePair(events, 250).second)
        assertSame(next, browseProgrammePair(events, 300).first)
        assertTrue(browseProgrammePair(events, 400).first == null)
        assertTrue(browseProgrammePair(events, 400).second == null)
        assertTrue(browseProgrammePair(events, 99).first == null)
        assertSame(old, browseProgrammePair(events, 99).second)
        assertTrue(state.connectionRequired)
        assertTrue(state.programmeLoading())
        assertFalse(state.copy(refreshing = false, initialDashboardSettled = true).programmeLoading())
    }

    @Test fun smallNowCacheOnlyFillsMissingCurrentProgrammesInSavedGuide() {
        fun event(id: String, channelId: String, start: Long, stop: Long) =
            com.ambient.tv.livetv.LiveTvProgramme(eventId = id, channelUuid = channelId, channelName = channelId,
                title = id, startEpochSeconds = start, stopEpochSeconds = stop)
        val current = event("current", "a", 100, 200)
        val future = event("future", "b", 200, 300)
        val alternate = event("alternate", "a", 100, 200)
        val missing = event("missing", "b", 100, 200)
        val expired = event("expired", "c", 50, 100)
        val guide = listOf(current, future)
        val now = listOf(alternate, missing, expired, missing)
        val result = mergeCachedNowProgrammes(guide, now, 150)
        assertTrue(result == listOf(current, future, missing))
        assertSame(guide, mergeCachedNowProgrammes(guide, now, 200))
        assertSame(guide, mergeCachedNowProgrammes(guide, emptyList(), 150))
        // A complete, recent guide can confirm that a channel has no current programme.
        assertSame(guide, restoreCachedProgrammes(guide, now, 150, completeCurrentWindow = true))
        assertTrue(restoreCachedProgrammes(emptyList(), now, 150, completeCurrentWindow = true).isEmpty())
        assertTrue(restoreCachedProgrammes(guide, now, 150, completeCurrentWindow = false) == result)
        assertSame(missing, browseProgrammePair(result.filter { it.channelUuid == "b" }.sortedBy { it.startEpochSeconds }, 150).first)
    }

    @Test fun pagePreviewIsPrivateToAnUnconfirmedEmptyGuide() {
        val cached = TvheadendUiState(dashboard = empty.copy(channels = listOf(channel)), savedView = true)
        val event = com.ambient.tv.livetv.LiveTvProgramme("event", channel.uuid, channel.name, "Programme",
            startEpochSeconds = 100L, stopEpochSeconds = 200L)
        assertTrue(cached.canStartEpgPagePreview())
        assertFalse(cached.copy(savedView = false, initialDashboardSettled = true).canStartEpgPagePreview())
        assertFalse(cached.copy(dashboard = cached.dashboard?.copy(events = listOf(event))).canStartEpgPagePreview())
        val page = cached.copy(dashboard = cached.dashboard?.copy(events = listOf(event)),
            selectedEvent = event, epgPagePreview = true, refreshing = true)
        assertTrue(page.connectionRequired)
        assertTrue(page.programmeLoading())
        assertFalse(page.canStartEpgPagePreview())
        val retired = page.withoutEpgPagePreview()
        assertTrue(retired.dashboard?.events.isNullOrEmpty())
        assertSame(page.dashboard?.channels, retired.dashboard?.channels)
        assertTrue(retired.selectedEvent == null)
        assertFalse(retired.epgPagePreview)
        assertTrue(retired.canStartEpgPagePreview())
        assertSame(retired, retired.withoutEpgPagePreview())
        val confirmed = page.copy(epgPagePreview = false, guideReadComplete = true)
        assertSame(confirmed, confirmed.withoutEpgPagePreview())
    }

    @Test fun failedGuideDoesNotConfirmEmptyDataOnAHealthySource() {
        val settled = TvheadendUiState(dashboard = empty, savedView = false, initialDashboardSettled = true)
        assertFalse(settled.programmeUnavailable())
        val failed = settled.copy(dashboard = empty.copy(warnings = listOf("EPG: timeout")))
        assertTrue(failed.programmeUnavailable())
        assertFalse(failed.programmeLoading())
        assertFalse(failed.copy(refreshing = true, guideReadComplete = true, guidePreview = true).programmeUnavailable())
        assertFalse(settled.copy(dashboard = empty.copy(warnings = listOf("Recordings: timeout"))).programmeUnavailable())
        assertTrue(settled.copy(offline = true).programmeUnavailable())
    }

    @Test fun offlineEmptyTabsAreUnknownUntilAFreshReadConfirmsThem() {
        for (tab in TvheadendTab.entries) {
            val cached = TvheadendUiState(dashboard = empty, tab = tab, initialDashboardSettled = true, savedView = true)
            assertTrue(cached.emptyContentUnconfirmed())
            assertFalse(cached.copy(savedView = false).emptyContentUnconfirmed())
            assertTrue(cached.copy(savedView = false, offline = true).emptyContentUnconfirmed())
        }
    }

    @Test fun aSavedChannelListRemainsBrowsableWithoutAnEpgSnapshot() {
        val saved = TvheadendUiState(dashboard = empty.copy(channels = listOf(channel)),
            savedView = true, offline = true, initialDashboardSettled = true)
        assertTrue(saved.tabHasContent())
        assertFalse(saved.awaitingInitialContent())
        assertFalse(saved.emptyContentUnconfirmed())
        assertTrue(saved.connectionRequired)
    }

    @Test fun anOpenDashboardLocksAfterAServiceFailureEvenWhileItsHostStaysOnline() {
        val loaded = TvheadendUiState(dashboard = empty.copy(channels = listOf(channel)),
            savedView = false, offline = false, initialDashboardSettled = true)
        assertFalse(loaded.connectionRequired)
        val failed = loaded.copy(serviceUnconfirmed = true)
        assertTrue(failed.connectionRequired)
        assertTrue(failed.tabHasContent())
        assertSame(loaded.dashboard, failed.dashboard)
        assertTrue(failed.copy(tab = TvheadendTab.RECORDINGS).emptyContentUnconfirmed())
    }

    @Test fun anUnconfirmedWriteKeepsItsRecordingAndEditorUntilTheServerIsReadAgain() {
        val entry = LiveTvRecording("recording", "one", "One", "Programme", startEpochSeconds = 10,
            stopEpochSeconds = 20, status = null, scheduleStatus = "scheduled", url = null,
            imageUrl = null, fanartUrl = null, fileSizeBytes = null)
        val dashboard = empty.copy(channels = listOf(channel), upcoming = listOf(entry))
        val editor = LiveTvEditTarget.Timer(entry)
        val loaded = TvheadendUiState(dashboard = dashboard, savedView = false,
            actionInProgress = true, selectedRecording = entry, editing = editor, tab = TvheadendTab.TIMERS)
        val feedback = OperationFeedback("write", "edit", 1)
        val failed = loaded.afterUnconfirmedRecordingAction(feedback)
        assertFalse(failed.actionInProgress)
        assertTrue(failed.connectionRequired)
        assertSame(dashboard, failed.dashboard)
        assertSame(entry, failed.selectedRecording)
        assertSame(editor, failed.editing)
        assertSame(feedback, failed.actionFeedback)
    }

    @Test fun hbbtvIsOnlyRenderedWhenMenuApplicationsWereActuallyDiscovered() {
        val before = TvheadendUiState(dashboard = empty.copy(channels = listOf(channel)), tab = TvheadendTab.HBBTV)
        assertTrue(before.awaitingInitialContent())
        assertFalse(before.copy(initialDashboardSettled = true).awaitingInitialContent())
        val withApps = before.copy(dashboard = empty.copy(channels = listOf(
            channel.copy(hbbtvApps = listOf(LiveTvHbbtvApp("https://example.test/hbbtv", visibility = "apps")))))
        )
        assertTrue(withApps.tabHasContent())
        assertFalse(withApps.awaitingInitialContent())
    }
}
