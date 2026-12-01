package com.ambient.tv.ui.player.teletext

import com.ambient.tv.livetv.teletext.LiveTeletext

/** Only service availability and the announced application determine the action rows. */
internal fun sameTeletextServiceAvailability(previous: LiveTeletext.Status, next: LiveTeletext.Status): Boolean =
    previous.hasTeletext == next.hasTeletext && previous.hbbtv == next.hbbtv

/** Native subtitle policy depends on availability, manual choice and current playback. */
internal fun teletextNeedsNativeSubtitleDisable(hasTeletext: Boolean, choice: String, isLive: Boolean): Boolean =
    hasTeletext && choice != "off" && isLive

/** Hidden overlays should not observe decoder output; the StateFlow retains the latest lines. */
internal fun teletextSubtitleOverlayVisible(choice: String, viewerOpen: Boolean): Boolean =
    choice != "off" && !viewerOpen
