package com.ambient.tv.ui.home

import com.ambient.tv.server.ServerConnectionState

/** Connection status controls programme claims and launcher entries, never saved channel rows. */
internal fun homeTvSourceReachable(sourceId: String, offlineSystems: Set<String>, tvheadendOnline: Boolean): Boolean {
    val system = sourceId.substringBefore(':')
    val source = if (system == "tvheadend") system else sourceId
    return source !in offlineSystems && (system != "tvheadend" || tvheadendOnline)
}

/** Publish an empty Android TV launcher channel only after all enabled sources are known down. */
internal fun allHomeTvSourcesOffline(
    systems: List<String>,
    offlineSystems: Set<String>,
    tvheadendFailed: Boolean,
): Boolean = systems.isNotEmpty() && systems.all { system ->
    system in offlineSystems || (system == "tvheadend" && tvheadendFailed)
}

/** A server known to sleep, wake or fail; checking and connecting usually end online. */
internal fun homeConnectionUnusable(state: ServerConnectionState): Boolean = when (state) {
    ServerConnectionState.SendingWakePacket, is ServerConnectionState.Waking,
    ServerConnectionState.WakeTimedOut, ServerConnectionState.Offline, is ServerConnectionState.Error -> true
    else -> false
}

/** A configured server whose first check has not ended yet (it may still turn out asleep). */
internal fun homeConnectionPending(state: ServerConnectionState): Boolean = when (state) {
    ServerConnectionState.NotConfigured, ServerConnectionState.Checking, ServerConnectionState.Connecting -> true
    else -> false
}
