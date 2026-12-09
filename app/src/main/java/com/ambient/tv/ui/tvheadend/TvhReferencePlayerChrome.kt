package com.ambient.tv.ui.tvheadend

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.collectAsState
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import com.ambient.tv.R
import com.ambient.tv.tvheadend.domain.TvhChannel
import com.ambient.tv.tvheadend.domain.TvhEpgEvent
import com.ambient.tv.tvheadend.domain.TvhPlaybackSource
import com.ambient.tv.ui.common.MetaBadge
import com.ambient.tv.ui.player.PlayerTechBadgeRow
import com.ambient.tv.ui.common.PlayerControlBar
import com.ambient.tv.ui.common.PlayerExitButton
import com.ambient.tv.ui.common.PlayerIconButton
import com.ambient.tv.ui.common.PlayerSleepTimerButton
import com.ambient.tv.ui.player.ReferencePlayerBottomContent
import com.ambient.tv.ui.player.ReferencePlayerClock
import com.ambient.tv.ui.player.ReferencePlayerHeader
import com.ambient.tv.ui.player.ReferencePlayerOverlayBackground
import com.ambient.tv.ui.player.TvPlayerSeekBar
import com.ambient.tv.ui.player.PlayerTimelineSlot
import com.ambient.tv.ui.player.PlayerOsdProgressTrack
import com.ambient.tv.ui.player.rememberPlayerTimelineDuration
import com.ambient.tv.util.runBestEffort

/** TVHeadend OSD rendered with the same chrome hierarchy and controls as the Plex/Jellyfin player. */
@Composable
fun BoxScope.TvhReferencePlayerChrome(
    source: TvhPlaybackSource,
    channel: TvhChannel?,
    imageHeaders: Map<String, String>,
    artworkUrl: String?,
    artworkFallbackUrls: List<String>,
    nowEvent: TvhEpgEvent?,
    nextEvent: TvhEpgEvent?,
    positionMs: Long,
    durationMs: Long,
    playing: Boolean,
    loading: Boolean,
    paused: Boolean = false,
    backendLabel: String,
    mediaBadges: List<String>,
    seekJumpMs: Long,
    /** Own slot: [mediaBadges] keeps only four extras, which would drop an SVP chip. */
    svpState: com.ambient.tv.ui.player.backend.SvpState? = null,
    /** Own slot as well: "Passthrough", "DTS-HD 7.1 → DTS 5.1", "→ PCM". */
    audioBadge: String? = null,
    seekFocusRequester: FocusRequester,
    playFocusRequester: FocusRequester,
    onTogglePlayback: () -> Unit,
    onSeekBy: (Long) -> Unit,
    /** Available only for a video recording with an absolute beginning. */
    onPlayFromStart: (() -> Unit)? = null,
    onZap: (Int) -> Unit,
    canZap: Boolean = true,
    onStop: () -> Unit,
    onBack: () -> Unit,
    onOpenAudio: () -> Unit,
    onOpenSubtitles: () -> Unit,
    onOpenRenderer: () -> Unit,
    /** Audio-only (radio): replaces the video button with the MilkDrop panel. */
    onOpenVisualizer: (() -> Unit)? = null,
    onOpenSleep: () -> Unit,
    onOpenSettings: () -> Unit,
    audioSelected: Boolean = false,
    subtitlesSelected: Boolean = false,
    rendererSelected: Boolean = false,
    visualizerSelected: Boolean = false,
    sleepSelected: Boolean = false,
    settingsSelected: Boolean = false,
    positionState: State<Long>? = null,
) {
    val osd = com.ambient.tv.ui.player.rememberPlayerOsdController()
    val title = nowEvent?.title ?: source.title
    val subtitle = nowEvent?.subtitle?.takeIf { it.isNotBlank() }
        ?: source.subtitle?.takeIf { it.isNotBlank() }
    val contextLine = buildList {
        channel?.name?.takeIf { it.isNotBlank() }?.let(::add)
        if (source.isLive) add(stringResource(if (com.ambient.tv.livetv.LiveTimeshift.current?.recordingId != null) R.string.live_recording_playback else R.string.tvh_live).uppercase())
        source.streamProfile?.takeIf { it.isNotBlank() }?.let(::add)
    }.joinToString("  •  ")
    val primaryArtwork = artworkUrl ?: nowEvent?.imageUrl ?: channel?.iconUrl
    val context = androidx.compose.ui.platform.LocalContext.current
    val resolvedArtwork = androidx.compose.runtime.remember(primaryArtwork, context) {
        com.ambient.tv.ui.common.preferCachedTmdbCardVariant(context, primaryArtwork)
    }
    val fallbacks = remember(primaryArtwork, artworkFallbackUrls, nowEvent?.imageUrl, channel?.iconUrl, resolvedArtwork) {
        (listOfNotNull(primaryArtwork) + artworkFallbackUrls + listOfNotNull(nowEvent?.imageUrl, channel?.iconUrl))
            .filter { it.isNotBlank() && it != resolvedArtwork }
            .distinct()
    }

    ReferencePlayerOverlayBackground()
    ReferencePlayerClock(
        liveLabel = if (source.isLive) stringResource(if (com.ambient.tv.livetv.LiveTimeshift.current?.recordingId != null) R.string.live_recording_playback else R.string.tvh_live).uppercase() else null,
        modifier = Modifier.align(Alignment.TopEnd).padding(top = 34.dp, end = 48.dp),
    )
    ReferencePlayerBottomContent(onTogglePlayback = onTogglePlayback) {
        ReferencePlayerHeader(
            // Keep the header geometry while programme artwork and subtitles load after a zap.
            modifier = if (source.isLive)
                Modifier.heightIn(min = com.ambient.tv.ui.mobile.deviceDp(104.dp, 56.dp))
            else Modifier,
            title = title,
            artworkUrl = resolvedArtwork,
            artworkFallbackUrls = fallbacks,
            artworkHeaders = imageHeaders,
            contextLine = contextLine,
            subtitle = subtitle,
            artworkAspectRatio = 16f / 9f,
            artworkContentScale = if (resolvedArtwork == channel?.iconUrl && nowEvent?.imageUrl.isNullOrBlank()) ContentScale.Fit else ContentScale.Crop,
        )

        // The same controls serve local Timeshift and the growing server recording.
        val livePositionMs = if (source.isLive) positionState?.value ?: positionMs else 0L
        val timeshiftAnchor = if (source.isLive) com.ambient.tv.livetv.LiveTimeshift.anchor.collectAsState().value else null
        // The visible live timeline must advance even when the decoder reports the same
        // position (pause, buffering, or a stream with no meaningful transport clock).
        val liveClock = if (source.isLive && (nowEvent != null || timeshiftAnchor != null))
            rememberTvhLiveClock(source.url, timeshiftAnchor).value else null
        // The timer triggers recomposition; actual transport ticks still use the precise wall time.
        val nowMs = System.currentTimeMillis()
        val nowSeconds = nowMs / 1000L
        val liveEventDurationMs = nowEvent?.durationSeconds?.times(1000L) ?: 0L
        val liveEventPositionMs = nowEvent?.let {
            ((nowSeconds - it.startEpochSeconds).coerceAtLeast(0L) * 1000L)
        } ?: 0L
        val timeshiftSeek = if (source.isLive) com.ambient.tv.livetv.LiveTimeshift.seekHandler else null
        val shiftable = source.isLive && timeshiftAnchor != null && timeshiftSeek != null
        val changingChannel = com.ambient.tv.ui.player.LocalPlayerChangingItem.current
        val hadTimeshift = remember { mutableStateOf(shiftable) }
        SideEffect { if (!changingChannel) hadTimeshift.value = shiftable }
        // Restarting the buffer clears its anchor. Retain the timeline during that handoff,
        // but only enable seeking once the new buffer is available.
        val showTimeshift = shiftable || (source.isLive && changingChannel && hadTimeshift.value)
        // A player that reports stream timestamps instead of time since start would put the picture
        // in the future: the position is bounded by the time since the stream was opened.
        val sinceAnchor = (nowMs - (timeshiftAnchor ?: 0L)).coerceAtLeast(0L)
        val watchedWallMs = (timeshiftAnchor ?: 0L) + livePositionMs.coerceIn(0L, sinceAnchor)
        val seekBuffer = com.ambient.tv.livetv.LiveTimeshift.current
        val recordingPlayback = seekBuffer?.recordingId != null
        val behindMs = if (shiftable) ((seekBuffer?.liveWallMs ?: nowMs) - watchedWallMs).coerceAtLeast(0L) else 0L
        val shifted = behindMs > TIMESHIFT_LIVE_TOLERANCE_MS
        // Ticks with the buffer, so the button turns active while playback is paused.
        val liveJumpAvailable = canJumpToLive(source.isLive, timeshiftAnchor, livePositionMs,
            liveClock?.edgeMs, timeshiftSeek != null, liveClock?.finished == true)
        val liveJumpActive = shiftable && liveJumpAvailable && !changingChannel
        // For recordings, the buttons depend only on crossing a timeline endpoint.
        val recordingSeek = if (!source.isLive) {
            rememberRecordingSeekAvailability(positionState, positionMs, durationMs).value
        } else RecordingSeekAvailability.NONE
        val canSeekBack = if (source.isLive) shiftable && !changingChannel &&
            watchedWallMs > (seekBuffer?.oldestWallMs ?: watchedWallMs) else recordingSeek.back
        val canSeekForward = if (source.isLive) shiftable && !changingChannel &&
            watchedWallMs < (seekBuffer?.liveWallMs ?: watchedWallMs) else recordingSeek.forward
        PlayerTimelineSlot {
            Column(verticalArrangement = Arrangement.spacedBy(com.ambient.tv.ui.mobile.deviceDp(13.dp, 6.dp))) {
                if (source.isLive) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            if (nowEvent != null && liveEventDurationMs > 0L)
                                "${formatTvhChromeClock(nowEvent.startEpochSeconds)} – ${formatTvhChromeClock(nowEvent.stopEpochSeconds)}"
                            else "",
                            color = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.82f),
                            fontSize = 13.sp,
                        )
                        // EPG gives the broadcast end; delayed playback finishes later by its live offset.
                        if (nowEvent != null && nowEvent.stopEpochSeconds > nowSeconds) {
                            Text(
                                stringResource(
                                    R.string.player_ends_at,
                                    formatTvhChromeClock(nowEvent.stopEpochSeconds + behindMs / 1000L),
                                ),
                                color = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.64f),
                                fontSize = 13.sp,
                            )
                        }
                    }
                    if (!showTimeshift) PlayerOsdProgressTrack(
                        progress = if (liveEventDurationMs > 0L)
                            (liveEventPositionMs.toFloat() / liveEventDurationMs.toFloat()).coerceIn(0f, 1f)
                            else 0f,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    // EPG is fetched separately from the stream. Empty text retains the line height
                    // without briefly showing programme information from the previous channel.
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            nextEvent?.let {
                                stringResource(R.string.tvh_next_program, formatTvhChromeClock(it.startEpochSeconds), it.title)
                            } ?: "",
                            color = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.62f),
                            fontSize = 12.sp,
                            maxLines = 1,
                            modifier = Modifier.weight(1f),
                        )
                        // Without timeshift there is no seekbar. Reuse the reserved next-programme line.
                        if (!showTimeshift) com.ambient.tv.ui.player.PlayerPausedIndicator(paused, showLabel = true, leadingSpacing = 8.dp)
                    }
                } else {
                    TvPlayerSeekBar(
                        positionMs = positionState?.value ?: positionMs,
                        durationMs = durationMs,
                        onSeekBy = onSeekBy,
                        onInteraction = osd::interact,
                        onTogglePlayback = onTogglePlayback,
                        onPlay = { if (!playing) onTogglePlayback() },
                        paused = paused,
                        modifier = Modifier.focusRequester(seekFocusRequester),
                    )
                }

                if (showTimeshift) {
                    val buffer = com.ambient.tv.livetv.LiveTimeshift.current
                    val oldest = buffer?.oldestWallMs ?: watchedWallMs
                    val edge = maxOf(oldest, buffer?.liveWallMs ?: watchedWallMs)
                    TvPlayerSeekBar(
                        positionMs = watchedWallMs.coerceIn(oldest, edge) - oldest,
                        durationMs = (edge - oldest).coerceAtLeast(0L),
                        interactive = shiftable,
                        onSeekBy = { delta -> if (shiftable) seekLiveTimeshiftBy(positionState?.value ?: positionMs, delta) },
                        onInteraction = osd::interact,
                        onTogglePlayback = onTogglePlayback,
                        onPlay = { if (!playing) onTogglePlayback() },
                        paused = paused,
                        modifier = Modifier.focusRequester(seekFocusRequester),
                        showEndTime = false,
                        timelineContext = { previewPosition ->
                            if (nowEvent != null && liveEventDurationMs > 0L) {
                                val previewWallMs = oldest + previewPosition
                                val programmeMs = programmePositionMs(previewWallMs, nowEvent.startEpochSeconds, nowEvent.stopEpochSeconds)
                                val beforeProgramme = previewWallMs < nowEvent.startEpochSeconds * 1000L
                                Text(
                                    if (beforeProgramme) stringResource(R.string.timeshift_before_programme, formatTvhChromeClock(previewWallMs / 1000L))
                                    else stringResource(R.string.timeshift_programme_position,
                                        formatTvhChromeDuration(programmeMs),
                                        formatTvhChromeDuration(liveEventDurationMs),
                                        formatTvhChromeClock(previewWallMs / 1000L)),
                                    color = androidx.tv.material3.MaterialTheme.colorScheme.primary,
                                    fontSize = 12.sp,
                                )
                                PlayerOsdProgressTrack(
                                    progress = (programmeMs.toDouble() / liveEventDurationMs).toFloat().coerceIn(0f, 1f),
                                    modifier = Modifier.fillMaxWidth(),
                                    height = 3.dp,
                                )
                            } else {
                                Text("", fontSize = 12.sp)
                                PlayerOsdProgressTrack(
                                    progress = 0f,
                                    modifier = Modifier.fillMaxWidth(),
                                    height = 3.dp,
                                )
                            }
                        },

                    )
                }
            }
        }

        PlayerTechBadgeRow {
            MetaBadge(backendLabel, emphasized = true)
            if (source.isLive && recordingPlayback) MetaBadge(stringResource(R.string.live_recording_playback), emphasized = true)
            if (source.isLive && shifted) MetaBadge(stringResource(R.string.timeshift_behind, formatTvhChromeDuration(behindMs)), emphasized = true)
            else if (source.isLive && !recordingPlayback) MetaBadge(stringResource(R.string.tvh_live).uppercase(), emphasized = true)
            com.ambient.tv.ui.player.PlayerStreamBadges(mediaBadges, hasVideo = onOpenVisualizer == null, svp = svpState)
            audioBadge?.let { MetaBadge(it) }
        }

        PlayerControlBar(
            player = com.ambient.tv.ui.player.OsdPlayer.LIVE_TV,
            leftContent = {
                val seekJumpSeconds = (com.ambient.tv.ui.player.BackgroundPlaybackSession.seekJumpMs(seekJumpMs) / 1000L).toInt().coerceAtLeast(1)
                if (source.isLive) {
                    PlayerIconButton(Icons.Filled.SkipPrevious, stringResource(R.string.tvh_previous_channel), { onZap(-1) }, enabled = canZap && !changingChannel, osd = com.ambient.tv.ui.player.OsdButton.ZAP)
                    if (showTimeshift) PlayerIconButton(Icons.Filled.FastRewind, stringResource(R.string.player_seek_back, seekJumpSeconds), {
                        if (canSeekBack) seekLiveTimeshiftBy(positionState?.value ?: positionMs, -com.ambient.tv.ui.player.BackgroundPlaybackSession.seekJumpMs(seekJumpMs))
                    }, enabled = canSeekBack, osd = com.ambient.tv.ui.player.OsdButton.SEEK)
                } else {
                    PlayerIconButton(Icons.Filled.FastRewind, stringResource(R.string.player_seek_back, seekJumpSeconds), { if (canSeekBack) onSeekBy(-com.ambient.tv.ui.player.BackgroundPlaybackSession.seekJumpMs(seekJumpMs)) }, enabled = canSeekBack, osd = com.ambient.tv.ui.player.OsdButton.SEEK)
                }
                PlayerIconButton(
                    if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    stringResource(if (playing) R.string.player_pause else R.string.player_play),
                    onTogglePlayback,
                    modifier = Modifier.focusRequester(playFocusRequester),
                    primary = true,
                    loading = loading,
                )
                if (!source.isLive) onPlayFromStart?.let { restart ->
                    com.ambient.tv.ui.common.PlayerPlayFromStartButton(onClick = restart, enabled = canSeekBack)
                }
                PlayerIconButton(Icons.Filled.Stop, stringResource(R.string.player_stop), onStop, osd = com.ambient.tv.ui.player.OsdButton.STOP)
                val recording = LocalLiveRecordingControl.current
                if (source.isLive && recording.available) {
                    PlayerIconButton(
                        if (recording.scheduled) Icons.Filled.Stop else Icons.Filled.FiberManualRecord,
                        stringResource(if (recording.scheduled) R.string.player_record_stop else R.string.tvh_record),
                        recording.record,
                        selected = recording.isRecordingConfirmed,
                        loading = recording.busy,
                        osd = com.ambient.tv.ui.player.OsdButton.RECORD,
                    )
                }

                if (source.isLive) {
                    if (showTimeshift) {
                        PlayerIconButton(Icons.Filled.FastForward, stringResource(R.string.player_seek_forward, seekJumpSeconds), {
                            if (canSeekForward) seekLiveTimeshiftBy(positionState?.value ?: positionMs, com.ambient.tv.ui.player.BackgroundPlaybackSession.seekJumpMs(seekJumpMs))
                        }, enabled = canSeekForward, osd = com.ambient.tv.ui.player.OsdButton.SEEK)
                        // Stays in place while live (dimmed), so the row does not shift and focus is kept.
                        PlayerIconButton(
                            Icons.Filled.LiveTv,
                            stringResource(R.string.timeshift_go_live),
                            {
                                com.ambient.tv.ui.player.BackgroundPlaybackSession.userSeek()
                                com.ambient.tv.livetv.LiveTimeshift.seekHandler?.invoke(null)
                                // The player restarts at the live edge; continue from play/pause.
                                runBestEffort { playFocusRequester.requestFocus() }
                            },
                            enabled = liveJumpActive,
                            osd = com.ambient.tv.ui.player.OsdButton.GO_LIVE,
                        )
                    }
                    PlayerIconButton(Icons.Filled.SkipNext, stringResource(R.string.tvh_next_channel), { onZap(1) }, enabled = canZap && !changingChannel, osd = com.ambient.tv.ui.player.OsdButton.ZAP)
                } else {
                    PlayerIconButton(Icons.Filled.FastForward, stringResource(R.string.player_seek_forward, seekJumpSeconds), { if (canSeekForward) onSeekBy(com.ambient.tv.ui.player.BackgroundPlaybackSession.seekJumpMs(seekJumpMs)) }, enabled = canSeekForward, osd = com.ambient.tv.ui.player.OsdButton.SEEK)
                }
            },
            rightContent = {
                PlayerExitButton(onBack)
                PlayerIconButton(Icons.AutoMirrored.Filled.VolumeUp, stringResource(R.string.player_audio), onOpenAudio, selected = audioSelected, osd = com.ambient.tv.ui.player.OsdButton.AUDIO)
                PlayerIconButton(Icons.Filled.Subtitles, stringResource(R.string.player_subtitles), onOpenSubtitles, selected = subtitlesSelected, osd = com.ambient.tv.ui.player.OsdButton.SUBTITLES)
                if (onOpenVisualizer != null) {
                    PlayerIconButton(Icons.Filled.GraphicEq, stringResource(R.string.player_visualizer), onOpenVisualizer, selected = visualizerSelected, osd = com.ambient.tv.ui.player.OsdButton.VISUALIZER)
                } else {
                    PlayerIconButton(Icons.Filled.Movie, stringResource(R.string.player_video), onOpenRenderer, selected = rendererSelected, osd = com.ambient.tv.ui.player.OsdButton.VIDEO)
                }
                PlayerSleepTimerButton(onOpenSleep, selected = sleepSelected)
                com.ambient.tv.ui.player.teletext.TeletextOsdButtons()
                com.ambient.tv.ui.player.PlayerDetailsButton()
                com.ambient.tv.ui.common.PlayerDiagnosticsButtons()
                com.ambient.tv.ui.common.PlayerToolButtons()
                PlayerIconButton(Icons.Filled.Settings, stringResource(R.string.player_playback_settings), onOpenSettings, selected = settingsSelected)
            },
        )
    }
}

/** A recording's button availability changes only at an endpoint, not on normal ticks. */
internal enum class RecordingSeekAvailability(val back: Boolean, val forward: Boolean) {
    NONE(false, false), BACK(true, false), FORWARD(false, true), BOTH(true, true),
}

internal fun recordingSeekAvailability(positionMs: Long, durationMs: Long): RecordingSeekAvailability =
    when {
        durationMs <= 0L -> RecordingSeekAvailability.NONE
        positionMs <= 0L -> RecordingSeekAvailability.FORWARD
        positionMs >= durationMs -> RecordingSeekAvailability.BACK
        else -> RecordingSeekAvailability.BOTH
    }

@Composable
internal fun rememberRecordingSeekAvailability(
    positionState: State<Long>?,
    positionMs: Long,
    durationMs: Long,
): State<RecordingSeekAvailability> = remember(positionState, positionMs, durationMs) {
    derivedStateOf(structuralEqualityPolicy()) {
        recordingSeekAvailability(positionState?.value ?: positionMs, durationMs)
    }
}

private fun formatTvhChromeClock(epochSeconds: Long): String =
    java.time.Instant.ofEpochSecond(epochSeconds)
        .atZone(java.time.ZoneId.systemDefault())
        .format(java.time.format.DateTimeFormatter.ofPattern("HH:mm"))

private fun formatTvhChromeDuration(ms: Long): String = com.ambient.tv.ui.common.formatPlaybackClock(ms)

/**
 * The live-TV and recording OSD of Media3, VLC and MPV: the active engine supplies its values and
 * actions, PersistentPlayerOverlays draws it above the engine. Fields keep each engine's details.
 */
/**
 * While a new channel tunes, a visible OSD stays on screen: it keeps its layout and controls
 * but shows only the target channel (name, logo). Programme, position and badges of the
 * previous channel are dropped. Null when [previous] already describes [target].
 */
internal fun liveOsdHandover(
    previous: com.ambient.tv.ui.player.PlayerOsdSpec?,
    target: TvhChannel?,
    programme: Pair<TvhEpgEvent?, TvhEpgEvent?>? = null,
    art: com.ambient.tv.livetv.LiveTvArt? = null,
): LiveOsdModel? {
    val live = previous as? LiveOsdModel ?: return null
    if (target == null || live.channel?.uuid == target.uuid) return null
    return live.copy(
        source = live.source.copy(title = target.name, subtitle = null, description = null),
        channel = target,
        artworkUrl = art?.url,
        artworkFallbackUrls = if (art == null && programme == null) emptyList() else listOfNotNull(programme?.first?.imageUrl, target.iconUrl).filter { it != art?.url }.distinct(),
        nowEvent = programme?.first,
        nextEvent = programme?.second,
        positionMs = 0L,
        positionState = null,
        durationMs = 0L,
        playing = false,
        loading = true,
        paused = false,
        mediaBadges = emptyList(),
        svpState = null,
        audioBadge = null,
        message = null,
    )
}

internal data class LiveOsdModel(
    val source: TvhPlaybackSource,
    val channel: TvhChannel?,
    val imageHeaders: Map<String, String>,
    val artworkUrl: String?,
    val artworkFallbackUrls: List<String>,
    val nowEvent: TvhEpgEvent?,
    val nextEvent: TvhEpgEvent?,
    val positionMs: Long,
    val durationMs: Long,
    val playing: Boolean,
    val loading: Boolean,
    val paused: Boolean = false,
    val backendLabel: String,
    val mediaBadges: List<String>,
    val seekJumpMs: Long,
    /** SVP chip ("SVP 25 → 50", pulsing while it warms up); shown outside [mediaBadges]. */
    val svpState: com.ambient.tv.ui.player.backend.SvpState? = null,
    /** Audio output/conversion chip; shown outside [mediaBadges]. */
    val audioBadge: String? = null,
    val onTogglePlayback: () -> Unit,
    val onSeekBy: (Long) -> Unit,
    val onPlayFromStart: (() -> Unit)? = null,
    val onZap: (Int) -> Unit,
    val canZap: Boolean = true,
    val onStop: () -> Unit,
    val onBack: () -> Unit,
    val onOpenAudio: () -> Unit,
    val onOpenSubtitles: () -> Unit,
    val onOpenRenderer: () -> Unit,
    val onOpenVisualizer: (() -> Unit)? = null,
    val onOpenSleep: () -> Unit,
    val onOpenSettings: () -> Unit,
    val audioSelected: Boolean = false,
    val subtitlesSelected: Boolean = false,
    val rendererSelected: Boolean = false,
    val visualizerSelected: Boolean = false,
    val sleepSelected: Boolean = false,
    val settingsSelected: Boolean = false,
    /** VLC: a short note about a track change, shown at the top of the OSD. */
    val message: String? = null,
    /** A clock owned by this renderer/source; a pending channel handover clears it. */
    val positionState: State<Long>? = null,
) : com.ambient.tv.ui.player.PlayerOsdSpec {
    override val sourceIdentity: String? get() = channel?.uuid

    @Composable
    override fun Content(visible: Boolean, panel: com.ambient.tv.ui.common.UnifiedPlayerPanel) {
        val seekFocusRequester = com.ambient.tv.ui.player.rememberPlayerSeekFocus()
        val playFocusRequester = com.ambient.tv.ui.player.rememberPlayerPlayFocus()
        // Live buffers grow and reset independently; only a finite recording keeps its duration.
        val timelineDurationMs = rememberPlayerTimelineDuration(
            sourceIdentity = if (source.isLive) "live:${channel?.uuid ?: source.url}"
                else "recording:${source.url}",
            durationMs = durationMs,
            retainDuration = !source.isLive,
            fallbackDurationMs = if (source.isLive) 0L else source.durationMs ?: 0L,
        )
        com.ambient.tv.ui.player.PlayerOverlayVisibility(
            visible = visible,
        ) {
            TvhReferencePlayerChrome(
                source = source,
                channel = channel,
                imageHeaders = imageHeaders,
                artworkUrl = artworkUrl,
                artworkFallbackUrls = artworkFallbackUrls,
                nowEvent = nowEvent,
                nextEvent = nextEvent,
                positionMs = positionMs,
                positionState = positionState,
                durationMs = timelineDurationMs,
                playing = playing,
                loading = loading,
                paused = paused,
                backendLabel = backendLabel,
                mediaBadges = mediaBadges,
                seekJumpMs = seekJumpMs,
                svpState = svpState,
                audioBadge = audioBadge,
                seekFocusRequester = seekFocusRequester,
                playFocusRequester = playFocusRequester,
                onTogglePlayback = onTogglePlayback,
                onSeekBy = onSeekBy,
                onPlayFromStart = onPlayFromStart,
                onZap = onZap,
                canZap = canZap,
                onStop = onStop,
                onBack = onBack,
                onOpenAudio = onOpenAudio,
                onOpenSubtitles = onOpenSubtitles,
                onOpenRenderer = onOpenRenderer,
                onOpenVisualizer = onOpenVisualizer,
                onOpenSleep = onOpenSleep,
                onOpenSettings = onOpenSettings,
                audioSelected = audioSelected,
                subtitlesSelected = subtitlesSelected,
                rendererSelected = rendererSelected,
                visualizerSelected = visualizerSelected,
                sleepSelected = sleepSelected,
                settingsSelected = settingsSelected,
            )
            message?.let {
                Text(
                    it,
                    style = androidx.tv.material3.MaterialTheme.typography.bodySmall,
                    color = androidx.tv.material3.MaterialTheme.colorScheme.primary,
                    modifier = Modifier.align(Alignment.TopCenter).padding(top = 82.dp),
                )
            }
        }
    }
}
