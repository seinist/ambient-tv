package com.ambient.tv.ui.player.teletext

import com.ambient.tv.livetv.teletext.LiveTeletext
import com.ambient.tv.ui.player.BackgroundPlaybackSession
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** Only service availability and the announced application determine the action rows. */
internal fun sameTeletextServiceAvailability(previous: LiveTeletext.Status, next: LiveTeletext.Status): Boolean =
    previous.hasTeletext == next.hasTeletext && previous.hbbtv == next.hbbtv

internal fun Flow<LiveTeletext.Status>.teletextServiceChanges(): Flow<LiveTeletext.Status> =
    distinctUntilChanged(::sameTeletextServiceAvailability)

internal fun Flow<LiveTeletext.Status>.teletextAvailabilityChanges(): Flow<Boolean> =
    map { it.hasTeletext }.distinctUntilChanged()

/** Native subtitle policy depends on availability, manual choice and current playback. */
internal fun teletextNeedsNativeSubtitleDisable(hasTeletext: Boolean, choice: String, isLive: Boolean): Boolean =
    hasTeletext && choice != "off" && isLive

/** Hidden overlays should not observe decoder output; the StateFlow retains the latest lines. */
internal fun teletextSubtitleOverlayVisible(choice: String, viewerOpen: Boolean): Boolean =
    choice != "off" && !viewerOpen

/** A same-live renderer handoff changes generation without changing the live Boolean. */
internal data class TeletextPlaybackOwner(
    val generation: Long,
    val isLive: Boolean,
    val replacingSource: Boolean,
)

internal fun BackgroundPlaybackSession.Snapshot.teletextPlaybackOwner(): TeletextPlaybackOwner =
    TeletextPlaybackOwner(generation, metadata?.isLive == true, replacingSource)

internal fun Flow<BackgroundPlaybackSession.Snapshot>.teletextPlaybackOwnerChanges(): Flow<TeletextPlaybackOwner> =
    distinctUntilChanged { previous, next ->
        previous.generation == next.generation && previous.replacingSource == next.replacingSource &&
            (previous.metadata?.isLive == true) == (next.metadata?.isLive == true)
    }.map { it.teletextPlaybackOwner() }
