package com.ambient.tv.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.ambient.tv.R
import com.ambient.tv.connectivity.UnreachableServerGateState
import com.ambient.tv.ui.common.MediaSystem
import com.ambient.tv.ui.common.SystemLogo
import com.ambient.tv.ui.common.TvActionButton
import com.ambient.tv.ui.common.browseFocusTarget
import com.ambient.tv.ui.common.systemName
import com.ambient.tv.ui.mobile.DeviceActionRow
import com.ambient.tv.util.runBestEffort

/** Always verify the selected service before deciding whether its machine still needs WOL. */
@Composable
fun offlineActionLabel(state: UnreachableServerGateState): String =
    stringResource(if (state.retrying) R.string.unreachable_retrying else R.string.home_retry)

/** A source guard keeps its saved browse tree alive. Only playback/detail actions are gated. */
@Composable
fun OfflineSystemGuard(system: String, onOpenSettings: (String) -> Unit, content: @Composable () -> Unit) {
    val vm: UnreachableServerViewModel = hiltViewModel()
    val state by vm.state.collectAsState()
    val offline = system in state.offline
    var openedWakeAttempted by remember(system) { mutableStateOf(false) }
    LaunchedEffect(system, offline) {
        if (offline && !openedWakeAttempted) {
            openedWakeAttempted = true
            vm.onOpenSystem(system)
        }
    }
    content()
}

/** Configured services whose saved state is shown because the source is offline or unconfirmed. */
@Composable
fun rememberOfflineSources(systems: Set<String>? = null): List<String> {
    val vm: UnreachableServerViewModel = hiltViewModel()
    val state by vm.state.collectAsState()
    val sourceRevision by vm.availability.changes.collectAsState()
    return remember(state.offline, systems, sourceRevision) {
        val failedServices = systems.orEmpty().filter {
            it in setOf("plex", "jellyfin", "emby", "tvheadend") && vm.availability.browseShowsOffline(it)
        }
        (state.offline + failedServices).filter { systems == null || it in systems }.distinct()
    }
}

/** Home-wide offline markers for hero badges and row titles; recomposes on availability changes. */
@Composable
fun rememberOfflineMarkers(failedLiveSources: Set<String> = emptySet()): com.ambient.tv.ui.common.OfflineMarkers {
    val vm: UnreachableServerViewModel = hiltViewModel()
    val state by vm.state.collectAsState()
    val sourceRevision by vm.availability.changes.collectAsState()
    return remember(state.offline, failedLiveSources, sourceRevision) {
        com.ambient.tv.ui.common.OfflineMarkers(state.offline + failedLiveSources, vm.availability, sourceRevision)
    }
}

/** Page-header text for [com.ambient.tv.ui.common.LocalPageOfflineStatus]; null when nothing is offline. */
@Composable
fun offlineSourcesStatus(sources: List<String>): com.ambient.tv.ui.common.PageSourceStatus? {
    // Always composed (also for an empty list) so the wake state keeps its place in composition.
    val wake = com.ambient.tv.ui.common.rememberSourceWakeStatus(sources)
    if (sources.isEmpty()) return null
    // map is inline, so the composable systemName() may run in it (joinToString's transform may not).
    val names = sources.distinct().map { source ->
        MediaSystem.fromKey(source)?.let { systemName(it) } ?: source
    }.joinToString(", ")
    return if (wake != null) com.ambient.tv.ui.common.PageSourceStatus(com.ambient.tv.ui.common.sourceWakeHeader(names, wake), waking = true)
        else com.ambient.tv.ui.common.PageSourceStatus(com.ambient.tv.ui.common.offlineTitle(names))
}

@Composable
fun OfflineSystemPage(
    system: String,
    state: UnreachableServerGateState,
    onReconnect: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val media = MediaSystem.entries.firstOrNull { it.key == system }
    val name = media?.let { systemName(it) } ?: system
    val reconnectFocus = remember { FocusRequester() }
    val settingsFocus = remember { FocusRequester() }
    var lastFocusedAction by rememberSaveable(system) { mutableStateOf("reconnect") }

    // Save the chosen action across Settings navigation, including when NavHost recreates
    // this destination. BrowseFocusReturnScope handles focus while the entry stays composed.
    LaunchedEffect(system) {
        withFrameNanos { }
        runBestEffort {
            (if (lastFocusedAction == "settings") settingsFocus else reconnectFocus).requestFocus()
        }
    }

    Box(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.widthIn(max = 560.dp).padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            media?.let { SystemLogo(it, size = 48.dp) }
            // While its server wakes (or the service starts) the page says so instead of "offline".
            val wake = com.ambient.tv.ui.common.rememberSourceWakeStatus(listOf(system))
            val cancelWake = wake != null && !wake.starting
            val panel: com.ambient.tv.notifications.NetworkPanelViewModel? = if (cancelWake) hiltViewModel() else null
            Text(
                wake?.let { com.ambient.tv.ui.common.sourceWakeTitle(it) } ?: stringResource(R.string.offline_library_title, name),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            Text(
                wake?.let { com.ambient.tv.ui.common.sourceWakeBody(it) } ?: stringResource(R.string.offline_browse_no_cache_body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            DeviceActionRow(
                modifier = Modifier.padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                TvActionButton(
                    text = if (cancelWake) stringResource(R.string.home_cancel_wake) else offlineActionLabel(state),
                    onClick = { if (cancelWake && wake != null && panel != null) panel.cancel(wake.server) else onReconnect() },
                    loading = state.retrying && !cancelWake,
                    modifier = Modifier
                        .focusRequester(reconnectFocus)
                        .browseFocusTarget("offline:" + system + ":reconnect", content = false)
                        .onFocusChanged { if (it.isFocused) lastFocusedAction = "reconnect" },
                )
                TvActionButton(
                    text = stringResource(R.string.offline_wake_settings),
                    onClick = onOpenSettings,
                    modifier = Modifier
                        .focusRequester(settingsFocus)
                        .browseFocusTarget("offline:" + system + ":settings", content = false)
                        .onFocusChanged { if (it.isFocused) lastFocusedAction = "settings" },
                )
            }
        }
    }
}

/**
 * A NAS share or DLNA server is offline when its server (machine) is: every service on the
 * same machine shares that state, exactly like Plex, Jellyfin, Emby and TVHeadend.
 */
@Composable
fun rememberHostOffline(system: String?): Boolean {
    if (system == null) return false
    val vm: UnreachableServerViewModel = hiltViewModel()
    val hostStates by vm.hosts.states.collectAsState()
    return remember(system, hostStates) {
        vm.hosts.health(system) == com.ambient.tv.connectivity.HostHealth.OFFLINE
    }
}

/** Failed connection rows of this session (every affected service, each with its cause). */
@Composable
internal fun rememberConnectionProblemRows(): List<com.ambient.tv.notifications.ConnectivityRow> {
    val snapshot by com.ambient.tv.notifications.AppNotifications.store.state.collectAsState()
    return remember(snapshot.connectivity.rows) {
        snapshot.connectivity.rows.filter { it.notice.phase == com.ambient.tv.notifications.NoticePhase.ERROR }
    }
}

/**
 * Home without any shelf because services failed: lists every failed service with its cause
 * and the action that can actually help (sign-in settings, VPN setup, retry/wake), the same
 * rows as the connection status panel, instead of one "retry" for the first offline system.
 */
@Composable
internal fun ConnectionProblemsPage(
    rows: List<com.ambient.tv.notifications.ConnectivityRow>,
    onOpenSettings: (String) -> Unit,
) {
    val vm: UnreachableServerViewModel = hiltViewModel()
    val firstAction = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        withFrameNanos { }
        runBestEffort { firstAction.requestFocus() }
    }
    Box(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.widthIn(max = 640.dp).padding(24.dp)
                .verticalScroll(androidx.compose.foundation.rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                stringResource(R.string.home_connection_problems_title),
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            rows.forEachIndexed { index, row ->
                androidx.compose.runtime.key(row.key) {
                    Box(if (index == 0) Modifier.focusRequester(firstAction).focusGroup() else Modifier) {
                        com.ambient.tv.notifications.ConnectionStatusDetailRow(
                            row, reduced = false,
                            onCancel = vm::cancelConnection,
                            onRetry = vm::retryConnection,
                            canRetry = vm::canRetryConnection,
                            onOpenVpnSettings = { onOpenSettings("wireguard") },
                            onOpenSystemSettings = onOpenSettings,
                        )
                    }
                }
            }
        }
    }
}
