package com.ambient.tv.ui.common

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.HourglassEmpty
import androidx.compose.material.icons.filled.Info
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.ambient.tv.R
import com.ambient.tv.connectivity.ConnectivityOverview
import com.ambient.tv.connectivity.NetworkOverview
import com.ambient.tv.connectivity.ServerPhase
import com.ambient.tv.connectivity.ServerStatus
import kotlinx.coroutines.delay

/**
 * A wake (or the service start after it) of the server behind a source, as the network panel
 * sees it. Views use it to say what is happening instead of only "unavailable".
 */
@Immutable
data class SourceWakeStatus(
    val server: ServerStatus,
    /** The service key that matched (plex, jellyfin, files:<id> ...). */
    val system: String,
    /** The machine is awake, the service itself is still starting. */
    val starting: Boolean,
    /** Magic-packet burst sent so far and at most; 0 when not reported. */
    val attempt: Int = 0,
    val attempts: Int = 0,
    /** Seconds the wake may still take at most; null when no budget is known. */
    val remainingSeconds: Int? = null,
)

/** The wake of the first of [systems] whose server wakes or whose service starts; null otherwise. */
internal fun sourceWakeStatus(overview: ConnectivityOverview, systems: Collection<String>, nowMs: Long): SourceWakeStatus? {
    if (systems.isEmpty()) return null
    val keys = systems.map { it.lowercase() }.toSet()
    for (server in overview.servers) {
        val service = server.services.firstOrNull { it.system.lowercase() in keys } ?: continue
        val waking = server.phase == ServerPhase.WAKING || service.phase == ServerPhase.WAKING
        val starting = !waking && (service.phase == ServerPhase.STARTING ||
            server.phase == ServerPhase.STARTING && service.phase != ServerPhase.READY)
        if (!waking && !starting) continue
        val wake = server.wake
        val remaining = if (!waking) null else wake?.takeIf { it.budgetMs > 0 }?.let {
            ((it.startedAtMs + it.budgetMs - nowMs + 999) / 1000).coerceAtLeast(0L).toInt()
        } ?: server.wakeRemainingSeconds
        // An elapsed budget says nothing useful ("at most 0 s"): show the plain text instead.
        return SourceWakeStatus(
            server = server, system = service.system, starting = starting,
            attempt = if (waking) wake?.packetsSent ?: 0 else 0,
            attempts = if (waking) wake?.packets ?: 0 else 0,
            remainingSeconds = remaining?.takeIf { it > 0 },
        )
    }
    return null
}

/** Why a source's last connect failed, in the user's words; null when none is known. */
internal fun sourceProblem(overview: ConnectivityOverview, systems: Collection<String>): String? {
    val keys = systems.map { it.lowercase() }.toSet()
    return overview.servers.firstNotNullOfOrNull { server ->
        server.services.firstOrNull { it.system.lowercase() in keys }?.problem?.takeIf(String::isNotBlank)
    }
}

/**
 * Live [SourceWakeStatus]; ticks once a second while a wake with a known budget runs.
 * The overview changes often (every probe, every service state); the caller only recomposes
 * when the derived wake status of [systems] changes – null for a page whose server is not
 * being woken. Pages with large grids read this, so that matters while navigating.
 */
@Composable
fun rememberSourceWakeStatus(systems: Collection<String>): SourceWakeStatus? {
    val overview = NetworkOverview.state.collectAsState()
    val now = remember { mutableLongStateOf(System.currentTimeMillis()) }
    val currentSystems by androidx.compose.runtime.rememberUpdatedState(systems)
    val status by remember {
        androidx.compose.runtime.derivedStateOf { sourceWakeStatus(overview.value, currentSystems, now.longValue) }
    }
    val current = status
    val tickingMachine = current?.takeIf { it.server.wake != null && !it.starting }?.server?.machine
    if (tickingMachine != null) LaunchedEffect(tickingMachine) {
        while (true) {
            delay(1_000L)
            now.longValue = System.currentTimeMillis()
        }
    }
    return current
}

/** The service's own name where there is one (Plex), otherwise the server's (NAS). */
@Composable
private fun wakeSubject(status: SourceWakeStatus): String =
    MediaSystem.fromKey(status.system)?.let { systemName(it) }
        ?: status.server.name.ifBlank { status.server.host }

@Composable
internal fun sourceWakeTitle(status: SourceWakeStatus): String =
    if (status.starting) stringResource(R.string.source_wake_starting_title, wakeSubject(status))
    else stringResource(R.string.source_wake_title, status.server.name.ifBlank { wakeSubject(status) })

@Composable
internal fun sourceWakeBody(status: SourceWakeStatus): String {
    val remaining = status.remainingSeconds
    return when {
        status.starting -> stringResource(R.string.source_wake_starting_body)
        status.attempts > 1 && status.attempt > 0 && remaining != null ->
            stringResource(R.string.source_wake_body_attempt, status.attempt, status.attempts, remaining)
        remaining != null -> stringResource(R.string.source_wake_body_remaining, remaining)
        else -> stringResource(R.string.source_wake_body)
    }
}

/** Header wording: "Plex · wird geweckt (noch 40 s)" / "Plex · startet". */
@Composable
internal fun sourceWakeHeader(names: String, status: SourceWakeStatus): String {
    val remaining = status.remainingSeconds
    return when {
        status.starting -> stringResource(R.string.source_wake_header_starting, names)
        remaining != null -> stringResource(R.string.source_wake_header_remaining, names, remaining)
        else -> stringResource(R.string.source_wake_header, names)
    }
}

/**
 * The views' info panel for content that is not available because a source is offline. While
 * the source's server wakes (or its service starts) it says so, with progress and a cancel
 * action; the view reloads on its own once the source answers. Otherwise it is the ordinary
 * panel, with the last connect's reason as its text when one is known.
 */
@Composable
fun OfflineBrowsePanel(
    systems: Collection<String>,
    title: String,
    body: String?,
    actionLabel: String?,
    onAction: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val wake = rememberSourceWakeStatus(systems)
    val overview by NetworkOverview.state.collectAsState()
    val problem = remember(overview, systems) { sourceProblem(overview, systems) }
    val cancelWake = wake != null && !wake.starting
    val controls: com.ambient.tv.notifications.NetworkPanelViewModel? = if (cancelWake) hiltViewModel() else null
    // One panel for every state, so its button keeps focus while the text and action change
    // (cancel while waking, the view's own retry otherwise; a starting service cannot be cancelled).
    StatePanel(
        title = wake?.let { sourceWakeTitle(it) } ?: title,
        body = wake?.let { sourceWakeBody(it) } ?: problem ?: body,
        actionLabel = if (cancelWake) stringResource(R.string.home_cancel_wake) else actionLabel,
        onAction = if (cancelWake && controls != null) ({ controls.cancel(wake.server) }) else onAction,
        modifier = modifier,
        icon = if (wake != null) Icons.Filled.HourglassEmpty else Icons.Default.Info,
        centered = true,
    )
}
