package com.ambient.tv.livetv

import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.tvheadend.data.TvheadendRepository

class TvheadendLiveTvRepository(
    override val source: LiveTvSource,
    private val delegate: TvheadendRepository,
    private val preferences: AppPreferences,
    private val scope: String,
) : LiveTvRepository {
    private fun checkSource() = check(preferences.isTvheadendConfigured && preferences.tvheadendHistoryScope == scope) { "TV source configuration changed." }
    override val servingCachedData: Boolean get() = delegate.servingCachedData.value
    override val cacheFallbackMarker: Long get() = delegate.cacheFallbacks
    override fun servedCacheSince(marker: Long): Boolean = delegate.cacheFallbacks != marker
    override fun authHeaders(): Map<String, String> { checkSource(); return delegate.authHeaders() }

    internal val hbbtvChanges get() = delegate.hbbtvChanges
    internal fun hbbtvPending() = delegate.hbbtvPending()
    internal suspend fun restoreCachedHbbtv() { checkSource(); delegate.restoreCachedHbbtv() }
    internal fun enrichHbbtvChannels(channels: List<LiveTvChannel>) = delegate.enrichHbbtvChannels(channels)
    internal fun requestHbbtvRefresh(force: Boolean = false) { checkSource(); delegate.requestHbbtvRefresh(force) }
    override suspend fun cachedChannels(): List<LiveTvChannel>? {
        checkSource(); return delegate.cachedChannels()?.map { it.copy(sourceId = source.id) }
    }
    internal suspend fun cachedNowEvents(): List<LiveTvProgramme> {
        checkSource()
        val events = delegate.cachedNowEvents()
        checkSource()
        return events.map { it.copy(sourceId = source.id) }
    }
    internal suspend fun cachedBrowseGuide(start: Long, hours: Int, now: Long): Pair<List<LiveTvProgramme>?, Boolean> {
        checkSource()
        val (events, fresh) = delegate.cachedBrowseGuide(start, hours, now)
        val mapped = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            events?.map { it.copy(sourceId = source.id) }
        }
        checkSource()
        return mapped to fresh
    }
    override suspend fun cachedGuideEvents(start: Long, hours: Int): List<LiveTvProgramme>? {
        checkSource(); return delegate.cachedGuideEvents(start, hours)?.map { it.copy(sourceId = source.id) }
    }
    override suspend fun cachedChannelGuideEvents(channelId: String, start: Long, hours: Int): List<LiveTvProgramme>? {
        checkSource(); return delegate.cachedChannelGuideEvents(channelId, start, hours)?.map { it.copy(sourceId = source.id) }
    }
    override suspend fun capabilities(force: Boolean): LiveTvCapabilities {
        checkSource()
        delegate.serverInfo(force)
        return LiveTvCapabilities(true, true, true, true, true, true, true, editTimers = true)
    }
    override suspend fun channels(force: Boolean): List<LiveTvChannel> {
        checkSource(); return delegate.channels(force).map { it.copy(sourceId = source.id) }
    }
    override suspend fun verifyPlayback(kind: String, id: String): Boolean {
        checkSource()
        val allowed = delegate.probePlaybackAccess(kind, id).getOrThrow()
        checkSource()
        return allowed
    }
    override suspend fun epgEvents(startEpochSeconds: Long, windowHours: Int, force: Boolean): List<LiveTvProgramme> {
        checkSource(); return delegate.epgEvents(startEpochSeconds, windowHours, force).map { it.copy(sourceId = source.id) }
    }
    override suspend fun nowEvents(force: Boolean): List<LiveTvProgramme> {
        checkSource(); return delegate.nowEvents(force).map { it.copy(sourceId = source.id) }
    }
    override suspend fun channelEpgEvents(channelId: String, startEpochSeconds: Long, windowHours: Int): List<LiveTvProgramme> {
        checkSource(); return delegate.epgEvents(startEpochSeconds, windowHours, channelId = channelId).map { it.copy(sourceId = source.id) }
    }
    override suspend fun finishedRecordings(force: Boolean): List<LiveTvRecording> {
        checkSource(); return delegate.finishedRecordings(force).map { it.copy(sourceId = source.id) }
    }
    override suspend fun failedRecordings(force: Boolean): List<LiveTvRecording> {
        checkSource(); return delegate.failedRecordings(force).map { it.copy(sourceId = source.id) }
    }
    override suspend fun upcomingRecordings(force: Boolean): List<LiveTvRecording> {
        checkSource(); return delegate.upcomingRecordings(force).map { it.copy(sourceId = source.id) }
    }
    override suspend fun autoRecordings(force: Boolean): List<LiveTvSeriesTimer> { checkSource(); return delegate.autoRecordings(force) }
    override suspend fun scheduleRecording(eventId: String): Result<Unit> { checkSource(); return delegate.scheduleRecording(eventId) }
    override suspend fun recordCurrentProgramme(event: LiveTvProgramme): Result<Unit> {
        checkSource(); return delegate.recordCurrentProgramme(event)
    }
    override suspend fun scheduleSeries(eventId: String): Result<Unit> { checkSource(); return delegate.scheduleSeries(eventId) }
    override suspend fun cancelRecording(uuid: String): Result<Unit> { checkSource(); return delegate.cancelRecording(uuid) }
    override suspend fun deleteRecording(uuid: String): Result<Unit> { checkSource(); return delegate.deleteRecording(uuid) }
    override suspend fun deleteAutoRecording(uuid: String): Result<Unit> { checkSource(); return delegate.deleteAutoRecording(uuid) }
    override suspend fun updateTimer(uuid: String, edit: LiveTvTimerEdit): Result<Unit> { checkSource(); return delegate.updateTimer(uuid, edit) }
    override suspend fun updateSeriesTimer(uuid: String, edit: LiveTvTimerEdit): Result<Unit> { checkSource(); return delegate.updateAutoRecording(uuid, edit) }
    override suspend fun liveStream(channel: LiveTvChannel, profileOverride: String?): LiveTvPlaybackSource { checkSource(); return delegate.liveStream(channel, profileOverride) }
    override suspend fun recordingStream(entry: LiveTvRecording): LiveTvPlaybackSource { checkSource(); return delegate.recordingStream(entry) }
    override suspend fun streamProfiles(force: Boolean): List<LiveTvStreamProfile> { checkSource(); return delegate.streamProfiles(force) }
    override suspend fun invalidateAll() { checkSource(); delegate.invalidateAll() }
    override suspend fun dashboard(force: Boolean, prefetch: LiveTvDashboardPrefetch?): LiveTvDashboard =
        dashboardProgressively(force, prefetch)

    /** Browse content is published before unrelated DVR/timer requests finish. */
    internal suspend fun dashboardProgressively(
        force: Boolean,
        prefetch: LiveTvDashboardPrefetch?,
        onChannels: (suspend (List<LiveTvChannel>) -> Unit)? = null,
        onEvents: (suspend (List<LiveTvProgramme>) -> Unit)? = null,
        onChannelPreview: (suspend (List<LiveTvChannel>) -> Unit)? = null,
        onEventPreview: (suspend (List<LiveTvProgramme>) -> Unit)? = null,
    ): LiveTvDashboard {
        checkSource()
        fun channelsForSource(channels: List<LiveTvChannel>) =
            delegate.enrichHbbtvChannels(channels).map { it.copy(sourceId = source.id) }
        fun eventsForSource(events: List<LiveTvProgramme>) = events.map { it.copy(sourceId = source.id) }
        var previewEvents: List<LiveTvProgramme>? = null
        var rawPreviewEvents: List<LiveTvProgramme>? = null
        return delegate.dashboard(force, prefetch?.channels, infoPrepared = prefetch != null,
            onBrowseChannels = onChannels?.let { publish -> { channels -> checkSource(); publish(channelsForSource(channels)) } },
            onChannelPreview = onChannelPreview?.let { publish -> { channels -> checkSource(); publish(channelsForSource(channels)) } },
            onEventPreview = onEventPreview?.let { publish -> { events ->
                checkSource()
                val mapped = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { eventsForSource(events) }
                checkSource()
                rawPreviewEvents = events
                previewEvents = mapped
                publish(mapped)
            } },
            onBrowseEvents = onEvents?.let { publish -> { events ->
                checkSource()
                val mapped = previewEvents?.takeIf { rawPreviewEvents === events }
                    ?: kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { eventsForSource(events) }
                checkSource()
                rawPreviewEvents = events
                previewEvents = mapped
                publish(mapped)
            } },
        ).let { d ->
            checkSource()
            val mapped = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                d.copy(
                    channels = channelsForSource(d.channels),
                    events = previewEvents?.takeIf { rawPreviewEvents === d.events } ?: eventsForSource(d.events),
                    recordings = d.recordings.map { it.copy(sourceId = source.id) },
                    upcoming = d.upcoming.map { it.copy(sourceId = source.id) },
                    failedRecordings = d.failedRecordings.map { it.copy(sourceId = source.id) },
                )
            }
            checkSource()
            mapped
        }
    }
}
