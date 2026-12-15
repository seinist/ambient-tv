package com.ambient.tv.notifications

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.HourglassEmpty
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import com.ambient.tv.ui.theme.appControlSurface
import com.ambient.tv.ui.common.panelContentReturn
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.ambient.tv.R
import com.ambient.tv.ui.common.TvActionButton
import kotlinx.coroutines.delay

/**
 * The shell observes only availability and panel visibility. Packet/countdown updates stay in
 * the notification host, and minimizing remains presentation state owned by the shared store.
 */
@Stable
class ConnectionStatusUiState {
    var isDetailsOpen by mutableStateOf(false)
        private set
    var isAvailable by mutableStateOf(false)
        private set
    private var onClosed: (() -> Unit)? = null
    /** The page the panel opens on ("updates"), or null for its overview. */
    var initialPage by mutableStateOf<String?>(null)
        private set

    internal fun updateAvailability(available: Boolean) {
        isAvailable = available
    }

    fun openDetails(onClosed: (() -> Unit)? = null, page: String? = null) {
        if (isDetailsOpen) return
        this.onClosed = onClosed
        initialPage = page
        AppNotifications.store.restoreConnectivity()
        isDetailsOpen = true
    }

    fun closeDetails() {
        if (!isDetailsOpen) return
        isDetailsOpen = false
        val restore = onClosed
        onClosed = null
        restore?.invoke()
    }

    fun minimize() = AppNotifications.store.minimizeConnectivity()
    fun expand() = AppNotifications.store.restoreConnectivity()
}

/** A single bounded summary. The same two lines also appear inside the intro. */
@Composable
internal fun ConnectionStatusSummary(
    status: ConnectivitySnapshot,
    reduced: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val primary = status.primary
    val allReady = status.rows.isNotEmpty() && status.rows.all { it.notice.phase == NoticePhase.SUCCESS }
    val title = when {
        status.hasErrors -> stringResource(
            if (primary?.kind == NoticeKind.VPN) R.string.start_status_vpn_unavailable
            else if (primary?.message == R.string.notice_network_lost) R.string.notice_network_lost
            else R.string.start_status_unavailable,
        )
        status.working && primary?.kind == NoticeKind.VPN ->
            stringResource(R.string.start_status_connecting_vpn)
        status.working && primary?.message == R.string.notice_service_starting ->
            stringResource(R.string.start_status_starting_services)
        status.working && primary?.kind == NoticeKind.WAKE ->
            stringResource(
                if (status.activeWakes.size > 1) R.string.start_status_waking_servers
                else R.string.start_status_waking_server,
            )
        status.working -> stringResource(R.string.start_status_connecting)
        allReady -> stringResource(R.string.start_status_ready)
        else -> stringResource(R.string.start_status_title)
    }
    val secondary = when {
        primary == null -> stringResource(R.string.start_status_empty)
        !status.working && !status.hasErrors -> noticeMessage(primary)
        status.readyCount > 0 -> stringResource(
            R.string.start_status_source_and_ready, noticeTitle(primary), status.readyCount,
        )
        else -> noticeTitle(primary)
    }
    Row(
        modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ConnectionPhaseIcon(
            phase = when {
                status.hasErrors -> NoticePhase.ERROR
                status.working -> NoticePhase.WORKING
                allReady -> NoticePhase.SUCCESS
                else -> NoticePhase.INFO
            },
            reduced = reduced,
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, color = colors.onSurface, style = MaterialTheme.typography.titleSmall,
                minLines = 1, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(secondary, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
                minLines = 1, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun ConnectionPhaseIcon(phase: NoticePhase, reduced: Boolean, modifier: Modifier = Modifier) {
    val color = if (phase == NoticePhase.ERROR) MaterialTheme.colorScheme.error
        else MaterialTheme.colorScheme.primary
    Box(modifier.size(24.dp), contentAlignment = Alignment.Center) {
        if (phase == NoticePhase.WORKING && !reduced) {
            CircularProgressIndicator(Modifier.size(20.dp), color = color, strokeWidth = 2.dp)
        } else {
            Icon(
                imageVector = when (phase) {
                    NoticePhase.WORKING -> Icons.Filled.HourglassEmpty
                    NoticePhase.SUCCESS -> Icons.Filled.CheckCircle
                    NoticePhase.ERROR -> Icons.Filled.Warning
                    NoticePhase.INFO -> Icons.Filled.Info
                },
                contentDescription = null,
                modifier = Modifier.size(22.dp),
                tint = color,
            )
        }
    }
}

@Composable
internal fun ConnectionStatusDetailRow(
    row: ConnectivityRow,
    reduced: Boolean,
    onCancel: (AppNotice) -> Unit,
    onRetry: (AppNotice) -> Unit,
    canRetry: (AppNotice) -> Boolean,
    onOpenVpnSettings: (() -> Unit)? = null,
    onOpenSystemSettings: ((String) -> Unit)? = null,
    /**
     * The network panel's history: what happened, without actions. The panel's live list already
     * offers the one action per server, so a second set here would only repeat it. The row still
     * takes focus so the D-pad can scroll a long history.
     */
    readOnly: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val notice = row.notice
    var technicalExpanded by remember(row.key) { mutableStateOf(false) }
    val technicalNotice = row.details.firstOrNull { it.kind == NoticeKind.WAKE && (it.packets > 0 || it.progressTotalMs > 0) }
        ?: notice
    var rowFocused by remember { mutableStateOf(false) }
    val rowShape = androidx.compose.foundation.shape.RoundedCornerShape(com.ambient.tv.ui.theme.LocalUiTokens.current.controlRadius)
    val readOnlyFocus = if (!readOnly) Modifier else Modifier
        .panelContentReturn()
        .onFocusChanged { rowFocused = it.isFocused }
        .appControlSurface(rowFocused, false, shape = rowShape)
        .focusable()
        .padding(horizontal = 10.dp, vertical = 2.dp)
    Column(Modifier.fillMaxWidth().then(readOnlyFocus).padding(vertical = 4.dp)
        .testTag("connection-history:" + row.key), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
            ConnectionPhaseIcon(notice.phase, reduced)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(noticeTitle(notice), color = colors.onSurface, style = MaterialTheme.typography.titleSmall)
                Text(noticeMessage(notice),
                    color = if (notice.phase == NoticePhase.ERROR) colors.error else colors.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium)
            }
        }
        // A machine can expose several services. Keep their results inspectable without
        // multiplying wake controls or pretending that all services share one countdown.
        val serviceCount = row.details.count { it.kind == NoticeKind.CONNECTION }
        val sourceDetails = row.details.filter {
            (it.kind == NoticeKind.CONNECTION && serviceCount > 1) ||
                (it.blockedBy != null && it.args.isNotEmpty())
        }
        if (sourceDetails.isNotEmpty()) {
            sourceDetails.forEach { service ->
                Text(
                    stringResource(R.string.start_status_service_detail, noticeTitle(service), noticeMessage(service)),
                    color = if (service.phase == NoticePhase.ERROR) colors.error else colors.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(start = 34.dp),
                )
            }
        }
        if (!readOnly) Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            row.cancelKey?.let { cancelKey ->
                val cancelNotice = row.details.firstOrNull { it.key == cancelKey && it.phase == NoticePhase.WORKING }
                    ?: notice.copy(key = cancelKey, phase = NoticePhase.WORKING, kind = NoticeKind.WAKE)
                TvActionButton(
                    text = stringResource(R.string.home_cancel_wake),
                    onClick = { onCancel(cancelNotice) },
                    icon = Icons.Filled.PowerSettingsNew,
                    fillWidth = true,
                    modifier = Modifier.testTag("connection-cancel:" + row.key),
                )
            }
            if (canRetry(notice)) {
                TvActionButton(
                    text = stringResource(R.string.start_status_retry),
                    onClick = { onRetry(notice) },
                    icon = Icons.Filled.Refresh,
                    fillWidth = true,
                    modifier = Modifier.testTag("connection-retry:" + row.key),
                )
            }
            // A rejected sign-in is fixed in that service's settings: one button per service.
            if (onOpenSystemSettings != null && notice.phase == NoticePhase.ERROR) {
                notice.loginSystems.forEach { system ->
                    val name = com.ambient.tv.ui.common.MediaSystem.fromKey(system)
                        ?.let { com.ambient.tv.ui.common.systemName(it) } ?: system
                    TvActionButton(
                        text = stringResource(R.string.start_status_login_settings, name),
                        onClick = { onOpenSystemSettings(system) },
                        icon = Icons.Filled.Settings,
                        fillWidth = true,
                        modifier = Modifier.testTag("connection-login:" + system),
                    )
                }
            }
            // A failed VPN is usually fixed in its settings (setup missing, switch, AllowedIPs).
            if (onOpenVpnSettings != null && notice.kind == NoticeKind.VPN && notice.phase == NoticePhase.ERROR) {
                TvActionButton(
                    text = stringResource(R.string.start_status_vpn_settings),
                    onClick = onOpenVpnSettings,
                    icon = Icons.Filled.Settings,
                    fillWidth = true,
                    modifier = Modifier.testTag("connection-vpn-settings:" + row.key),
                )
            }
        }
        if (!readOnly && (technicalNotice.packets > 0 || technicalNotice.progressTotalMs > 0)) {
            TvActionButton(
                text = stringResource(
                    if (technicalExpanded) R.string.start_status_hide_technical_details
                    else R.string.start_status_technical_details,
                ),
                onClick = { technicalExpanded = !technicalExpanded },
                icon = if (technicalExpanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                fillWidth = true,
                modifier = Modifier.testTag("connection-technical:" + row.key),
            )
            if (technicalExpanded) ConnectionTechnicalDetails(technicalNotice)
        }
    }
}

/** Only the expanded diagnostic section has a one-second clock. There is no boot percentage. */
@Composable
private fun ConnectionTechnicalDetails(notice: AppNotice) {
    val working = notice.phase == NoticePhase.WORKING
    val now by produceState(System.currentTimeMillis(), working, notice.progressStartedAt, notice.nextPacketAt) {
        while (working) {
            value = System.currentTimeMillis()
            delay(1_000)
        }
    }
    Column(Modifier.fillMaxWidth().padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        if (notice.packets > 0) {
            Text(
                stringResource(R.string.start_status_packets, notice.packetsSent, notice.packets),
                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
            )
        }
        if (working && notice.progressTotalMs > 0) {
            val remaining = ((notice.progressStartedAt + notice.progressTotalMs - now).coerceAtLeast(0) + 999) / 1_000
            Text(
                stringResource(R.string.start_status_wait_remaining, remaining),
                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
            )
        }
        if (working && notice.nextPacketAt > 0 && notice.packetsSent < notice.packets) {
            val remaining = ((notice.nextPacketAt - now).coerceAtLeast(0) + 999) / 1_000
            Text(
                stringResource(R.string.start_status_retry_in, remaining),
                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
            )
        }
        Text(
            stringResource(R.string.start_status_time_budget_hint),
            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
        )
    }
}
