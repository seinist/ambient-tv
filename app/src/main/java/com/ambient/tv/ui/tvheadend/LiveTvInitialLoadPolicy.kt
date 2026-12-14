package com.ambient.tv.ui.tvheadend

import com.ambient.tv.livetv.LiveTvProgramme

/**
 * A dashboard can be a cached or progressive CHANNELS-only snapshot. Empty EPG, DVR, timers and
 * HbbTV entries must not be presented as confirmed emptiness before this entry's read settles.
 */
internal fun TvheadendUiState.tabHasContent(): Boolean {
    val current = dashboard ?: return false
    return when (tab) {
        TvheadendTab.LIVE, TvheadendTab.GUIDE -> current.channels.isNotEmpty()
        TvheadendTab.RECORDINGS -> current.recordings.isNotEmpty() || current.failedRecordings.isNotEmpty()
        TvheadendTab.TIMERS -> current.upcoming.isNotEmpty() || current.autoRecs.isNotEmpty()
        TvheadendTab.HBBTV -> tvheadendHbbtvEntries(current.channels).isNotEmpty()
    }
}

internal fun TvheadendUiState.awaitingInitialContent(): Boolean =
    !tabHasContent() && (loading || refreshing || !initialDashboardSettled || (tab == TvheadendTab.HBBTV && hbbtvPending))

internal fun TvheadendUiState.emptyContentHasError(): Boolean =
    !tabHasContent() && error != null && !loading && !refreshing

/** An offline/cached empty tab is unknown, never proof that there are no recordings or timers. */
internal fun TvheadendUiState.emptyContentUnconfirmed(): Boolean =
    !tabHasContent() && !loading && !refreshing &&
        (connectionRequired || dashboard?.warnings?.isNotEmpty() == true)

internal val TvheadendUiState.connectionRequired: Boolean get() = offline || savedView || serviceUnconfirmed

/** A failed write is not a confirmed deletion, nor permission to replay that write later. */
internal fun TvheadendUiState.afterUnconfirmedRecordingAction(feedback: com.ambient.tv.notifications.OperationFeedback): TvheadendUiState =
    copy(savedView = true, actionInProgress = false, actionFeedback = feedback)

/** A full dashboard refresh can still be active after its EPG read has settled. */
internal fun TvheadendUiState.programmeLoading(): Boolean =
    !guideReadComplete && (loading || refreshing || !initialDashboardSettled)

/** A failed EPG endpoint is unknown data, even when channel access is healthy. */
internal fun TvheadendUiState.programmeUnavailable(): Boolean = offline || serviceUnconfirmed ||
    (!guidePreview && (savedView || dashboard?.warnings?.any { it.substringBefore(':') == "EPG" } == true))

/** Revalidating a saved snapshot does not itself mean the machine or service is offline. */
internal fun TvheadendUiState.showSavedSourceStatus(): Boolean =
    offline || serviceUnconfirmed || (savedView && !loading && !refreshing && !waking)

/** Read-only schedule selection uses the wall clock, not the freshness/access state. */
internal fun browseProgrammePair(events: List<LiveTvProgramme>, now: Long): Pair<LiveTvProgramme?, LiveTvProgramme?> {
    val current = events.firstOrNull { it.isLive(now) }
    val next = events.firstOrNull { it.startEpochSeconds >= (current?.stopEpochSeconds ?: now) && it.stopEpochSeconds > it.startEpochSeconds }
    return current to next
}

/** Supplement a saved guide only; never override a known current programme or merge into a fresh response. */
internal fun mergeCachedNowProgrammes(guide: List<LiveTvProgramme>, cachedNow: List<LiveTvProgramme>, now: Long): List<LiveTvProgramme> {
    if (cachedNow.isEmpty()) return guide
    val covered = guide.asSequence().filter { it.isLive(now) }.mapTo(hashSetOf()) { it.channelUuid }
    val ids = guide.mapTo(hashSetOf()) { it.eventId }
    val missing = cachedNow.filter { it.isLive(now) && it.channelUuid !in covered && ids.add(it.eventId) && covered.add(it.channelUuid) }
    return if (missing.isEmpty()) guide else guide + missing
}

/** A complete, fresh rolling guide wins even when there are no events in its current window. */
internal fun restoreCachedProgrammes(guide: List<LiveTvProgramme>, cachedNow: List<LiveTvProgramme>, now: Long, completeCurrentWindow: Boolean): List<LiveTvProgramme> =
    if (completeCurrentWindow) guide else mergeCachedNowProgrammes(guide, cachedNow, now)

/** A cancelled or failed page sequence cannot become the next load's cached baseline. */
internal fun TvheadendUiState.withoutEpgPagePreview(): TvheadendUiState =
    if (!epgPagePreview) this else copy(dashboard = dashboard?.copy(events = emptyList()),
        selectedEvent = null, epgPagePreview = false)

/** Keep an already confirmed empty guide authoritative until its replacement has completed. */
internal fun TvheadendUiState.canStartEpgPagePreview(): Boolean =
    savedView && dashboard?.events.isNullOrEmpty() && !epgPagePreview
