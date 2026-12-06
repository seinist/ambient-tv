package com.ambient.tv.notifications

import com.ambient.tv.ui.common.downIntoBrowseContent
import androidx.compose.foundation.background
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Lan
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.NetworkCell
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.VpnKey
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.ambient.tv.R
import com.ambient.tv.data.local.ClockSettings
import com.ambient.tv.connectivity.ConnectivityOverview
import com.ambient.tv.connectivity.NetworkAttention
import com.ambient.tv.connectivity.NetworkOverview
import com.ambient.tv.connectivity.NetworkTransport
import com.ambient.tv.connectivity.ServerPhase
import com.ambient.tv.connectivity.ServerStatus
import com.ambient.tv.connectivity.VpnPhase
import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.ui.common.MediaSystem
import com.ambient.tv.ui.common.RightPanelDivider
import com.ambient.tv.ui.common.RightPanelOverlay
import com.ambient.tv.ui.common.RightSidePanel
import com.ambient.tv.ui.common.SystemLogo
import com.ambient.tv.ui.common.TvActionButton
import com.ambient.tv.ui.common.systemName
import com.ambient.tv.ui.performance.LocalPerformanceProfile
import com.ambient.tv.util.runBestEffort

/** The shell's connection status state; the header icon opens its network panel. */
val LocalConnectionStatusUi = staticCompositionLocalOf<ConnectionStatusUiState?> { null }

/** Orange for "needs your action", the same in the icon, the panel and the menu dots. */
internal val NetworkProblemColor = Color(0xFFFFB74D)

/** The saved network icon setting, following changes made in Settings at once. */
@Composable
fun rememberNetworkIconMode(): String {
    val context = LocalContext.current
    val preferences = remember(context) {
        context.getSharedPreferences("ambient_settings", android.content.Context.MODE_PRIVATE)
    }
    fun read() = preferences.getString(AppPreferences.KEY_NETWORK_ICON_MODE, AppPreferences.NETWORK_ICON_ALWAYS)
        ?.takeIf { it in AppPreferences.NETWORK_ICON_MODES } ?: AppPreferences.NETWORK_ICON_ALWAYS
    var mode by remember(preferences) { mutableStateOf(read()) }
    DisposableEffect(preferences) {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, changed ->
            if (changed == AppPreferences.KEY_NETWORK_ICON_MODE) mode = read()
        }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        onDispose { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }
    return mode
}

/** Whether the header shows the icon right now (setting and current state). */
@Composable
fun rememberNetworkIconVisible(): Boolean {
    if (LocalConnectionStatusUi.current == null) return false
    val mode = rememberNetworkIconMode()
    if (mode == AppPreferences.NETWORK_ICON_OFF) return false
    val overview by NetworkOverview.state.collectAsState()
    return mode == AppPreferences.NETWORK_ICON_ALWAYS || overview.attention != NetworkAttention.NONE
}

/**
 * A LAN socket seen from the front (Material has no such icon): a rounded body with the jack
 * opening, its latch notch at the bottom and five contacts at the top (even-odd fill).
 */
internal val EthernetPortIcon: ImageVector by lazy {
    ImageVector.Builder("EthernetPort", 24.dp, 24.dp, 24f, 24f).apply {
        addPath(
            androidx.compose.ui.graphics.vector.PathParser().parsePathString(
                // Body (rounded square).
                "M5,2.5h14a2.5,2.5 0 0 1 2.5,2.5v14a2.5,2.5 0 0 1 -2.5,2.5h-14a2.5,2.5 0 0 1 -2.5,-2.5v-14a2.5,2.5 0 0 1 2.5,-2.5z" +
                    // Jack opening with the latch notch.
                    "M6,7h12v8.5h-3v3h-6v-3h-3z" +
                    // Contacts inside the opening.
                    "M7.5,7h1v3h-1z M9.5,7h1v3h-1z M11.5,7h1v3h-1z M13.5,7h1v3h-1z M15.5,7h1v3h-1z",
            ).toNodes(),
            pathFillType = androidx.compose.ui.graphics.PathFillType.EvenOdd,
            fill = androidx.compose.ui.graphics.SolidColor(Color.Black),
        )
    }.build()
}

private fun transportIcon(transport: NetworkTransport): ImageVector = when (transport) {
    // An RJ45 socket; Material's "settings ethernet" glyph read as a double arrow <···>.
    NetworkTransport.ETHERNET -> EthernetPortIcon
    NetworkTransport.WIFI -> Icons.Filled.Wifi
    NetworkTransport.CELLULAR -> Icons.Filled.NetworkCell
    NetworkTransport.OTHER -> Icons.Filled.Public
    NetworkTransport.NONE -> Icons.Filled.WifiOff
}

/** Whether the icon draws at [slot]: the clock settings' side, or "before" where no clock is shown. */
internal fun networkIconSlotActive(clock: ClockSettings, slot: String, clockShown: Boolean): Boolean =
    slot == if (clockShown) clock.networkIcon else ClockSettings.NETWORK_ICON_BEFORE

/** The clock's look carried over to the network glyph: size, colour, opacity and shadow. */
internal data class NetworkGlyphStyle(val size: androidx.compose.ui.unit.Dp, val color: Color, val shadow: Color?)

@Composable
internal fun networkGlyphStyle(clock: ClockSettings): NetworkGlyphStyle {
    val opacity = clock.opacityPercent / 100f
    val color = when (clock.color) {
        ClockSettings.COLOR_ACCENT -> MaterialTheme.colorScheme.primary
        ClockSettings.COLOR_DIM -> Color.White.copy(alpha = 0.7f)
        else -> Color.White
    }.let { it.copy(alpha = it.alpha * opacity) }
    val size = when (clock.size) {
        ClockSettings.SIZE_SMALL -> 18.dp
        ClockSettings.SIZE_LARGE -> 26.dp
        else -> 21.dp
    }
    val shadow = when (clock.shadow) {
        ClockSettings.SHADOW_OFF -> null
        ClockSettings.SHADOW_STRONG -> Color.Black.copy(alpha = 0.7f * opacity)
        else -> Color.Black.copy(alpha = 0.45f * opacity)
    }
    return NetworkGlyphStyle(size, color, shadow)
}

/** A quiet glyph in the clock's style, no frame (also the clock settings preview). */
@Composable
internal fun NetworkGlyph(icon: ImageVector, style: NetworkGlyphStyle, highlighted: Boolean = false) {
    Box(contentAlignment = Alignment.Center) {
        // Same soft drop shadow as the clock digits, so the glyph reads on bright backdrops.
        style.shadow?.let { Icon(icon, null, Modifier.size(style.size).offset(y = 1.5.dp), tint = it) }
        Icon(icon, null, Modifier.size(style.size), tint = if (highlighted) Color.White else style.color)
    }
}

/**
 * Network state beside clock and weather: the connection type, a lock while the VPN carries
 * servers, and one dot when something is off (grey: a server sleeps or is offline, orange:
 * something needs an action, pulsing accent: a server wakes or the VPN connects). It opens the
 * network panel and never moves other content.
 */
@Composable
fun NetworkStatusIcon(
    modifier: Modifier = Modifier,
    /**
     * TV pages without header actions (Home): Up from the top row lands here. Pages whose header
     * has actions left of the icon keep their own chain (Up into the actions, then Right).
     */
    upTargetForRows: Boolean = false,
    /** This call's side of the clock; only the side chosen in the clock settings draws. */
    slot: String = ClockSettings.NETWORK_ICON_BEFORE,
    /** Whether this surface shows clock or weather beside it; without them it always sits "before". */
    clockShown: Boolean = true,
) {
    val statusUi = LocalConnectionStatusUi.current ?: return
    if (!networkIconSlotActive(com.ambient.tv.ui.common.LocalClockSettings.current, slot, clockShown)) return
    if (!rememberNetworkIconVisible()) return
    val overview by NetworkOverview.state.collectAsState()
    val focus = remember { FocusRequester() }
    if (upTargetForRows) com.ambient.tv.ui.common.RegisterScrollListActions(focus)
    val description = stringResource(R.string.network_icon_description)
    val colors = MaterialTheme.colorScheme
    val reduced = LocalPerformanceProfile.current.reducedEffects
    val attention = overview.attention
    val clock = com.ambient.tv.ui.common.LocalClockSettings.current
    val style = networkGlyphStyle(clock)
    val glyphColor = style.color
    val glyphSize = style.size
    val handheld = com.ambient.tv.ui.mobile.LocalHandheldUi.current
    val icon = transportIcon(overview.network.transport)
    // TV: the glyph sits in a slot as tall as the header chips, centred like them. Every TV
    // surface (list headers, detail rails, Settings, Home) then puts it at the same height,
    // whether chips stand beside it or not, and on either side of the clock.
    val slotModifier = if (handheld) modifier
        else modifier.heightIn(min = com.ambient.tv.ui.common.TvChipTargetHeight * com.ambient.tv.ui.common.rememberUhdScale())
    Box(slotModifier, contentAlignment = Alignment.Center) {
        Box {
            // Plain clickable (touch on phones, Enter/D-pad centre on TV); the TV Surface ignores taps.
            val interactions = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
            val focused by interactions.collectIsFocusedAsState()
            val pressed by interactions.collectIsPressedAsState()
            val open = com.ambient.tv.ui.sound.rememberUiSoundAction(enabled = true) {
                statusUi.openDetails { runBestEffort { focus.requestFocus() } }
            }
            val uiSounds = com.ambient.tv.ui.sound.LocalUiSoundPlayer.current
            Box(
                // Close around the glyph so it lines up with the clock digits; phones keep a finger-sized target.
                Modifier.size(glyphSize + if (handheld) 20.dp else 10.dp)
                    .graphicsLayer { val s = if (focused) 1.08f else 1f; scaleX = s; scaleY = s }
                    .background(when {
                        pressed -> Color.White.copy(alpha = 0.24f)
                        focused -> Color.White.copy(alpha = 0.16f)
                        else -> Color.Transparent
                    }, CircleShape)
                    .focusRequester(focus)
                    // Up from the first row lands here; Down must lead back into the rows.
                    .then(if (upTargetForRows) Modifier.downIntoBrowseContent() else Modifier)
                    .onFocusChanged { if (it.isFocused) uiSounds?.playFocus() }
                    .clickable(interactionSource = interactions, indication = null, onClick = open)
                    .testTag("network-status-icon")
                    .semantics { contentDescription = description },
                contentAlignment = Alignment.Center,
            ) {
                NetworkGlyph(icon, style, highlighted = focused || pressed)
            }
            if (overview.vpn.used && overview.vpn.phase == VpnPhase.UP) {
                Icon(Icons.Filled.Lock, null,
                    Modifier.align(Alignment.BottomEnd).padding(end = if (handheld) 6.dp else 1.dp, bottom = if (handheld) 6.dp else 1.dp).size(10.dp),
                    tint = glyphColor)
            }
            val dot = when (attention) {
                NetworkAttention.OFFLINE -> colors.onSurfaceVariant
                NetworkAttention.PROBLEM -> NetworkProblemColor
                NetworkAttention.BUSY -> colors.primary
                NetworkAttention.NONE, NetworkAttention.NO_NETWORK -> null
            }
            if (dot != null) {
                // Waking pulses with the app's one shared pulse (no own animation clock); static when reduced.
                val pulse = if (attention == NetworkAttention.BUSY && !reduced)
                    com.ambient.tv.ui.common.rememberSkeletonPulseOrNull() else null
                Box(Modifier.align(Alignment.TopEnd).padding(top = if (handheld) 6.dp else 1.dp, end = if (handheld) 6.dp else 1.dp).size(7.dp)
                    .then(if (pulse != null) Modifier.graphicsLayer { alpha = pulse.value.coerceIn(.35f, 1f) } else Modifier)
                    .background(dot, CircleShape))
            }
        }
    }
}

@Composable
private fun phaseText(server: ServerStatus): String = when (server.phase) {
    ServerPhase.READY -> stringResource(R.string.network_server_ready)
    ServerPhase.CHECKING -> stringResource(R.string.network_server_checking)
    ServerPhase.WAKING -> server.wakeRemainingSeconds?.let { stringResource(R.string.network_server_waking_remaining, it) }
        ?: stringResource(R.string.network_server_waking)
    ServerPhase.STARTING -> stringResource(R.string.network_server_starting)
    ServerPhase.ASLEEP -> stringResource(R.string.network_server_asleep)
    ServerPhase.OFFLINE -> stringResource(R.string.network_server_offline)
    ServerPhase.HOME_ONLY -> stringResource(R.string.network_server_home_only)
    ServerPhase.WAITING_VPN -> stringResource(R.string.network_server_waiting_vpn)
    ServerPhase.PROBLEM -> stringResource(R.string.network_server_problem)
    ServerPhase.UNKNOWN -> stringResource(R.string.network_server_unknown)
}

@Composable
private fun PhaseIcon(phase: ServerPhase, reduced: Boolean) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
        when (phase) {
            ServerPhase.WAKING, ServerPhase.STARTING, ServerPhase.CHECKING ->
                if (reduced) Icon(Icons.Filled.PowerSettingsNew, null, Modifier.size(20.dp), tint = colors.primary)
                else CircularProgressIndicator(Modifier.size(18.dp), color = colors.primary, strokeWidth = 2.dp)
            ServerPhase.READY -> Icon(Icons.Filled.CheckCircle, null, Modifier.size(20.dp), tint = colors.primary)
            ServerPhase.PROBLEM, ServerPhase.WAITING_VPN -> Icon(Icons.Filled.Error, null, Modifier.size(20.dp), tint = NetworkProblemColor)
            else -> Box(Modifier.size(10.dp).background(colors.onSurfaceVariant, CircleShape))
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 4.dp))
}

@Composable
private fun StatusLine(icon: ImageVector, title: String, detail: String?, problem: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(22.dp), tint = if (problem) NetworkProblemColor else colors.onSurface)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = colors.onSurface)
            detail?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium,
                    color = if (problem) NetworkProblemColor else colors.onSurfaceVariant)
            }
        }
    }
}

/**
 * The network panel: what is true right now (network, VPN, every server with its services,
 * Internet), with the one action that helps beside each problem. The session's connection
 * events stay available below as history.
 */
@Composable
internal fun NetworkPanel(
    history: ConnectivitySnapshot,
    reduced: Boolean,
    onClose: () -> Unit,
    onCancel: (AppNotice) -> Unit,
    onRetry: (AppNotice) -> Unit,
    canRetry: (AppNotice) -> Boolean,
    onOpenVpnSettings: (() -> Unit)? = null,
    onOpenSystemSettings: ((String) -> Unit)? = null,
    onOpenServerSettings: ((String) -> Unit)? = null,
) {
    val viewModel: NetworkPanelViewModel = hiltViewModel()
    val overview by NetworkOverview.state.collectAsState()
    var historyOpen by remember { mutableStateOf(false) }
    RightPanelOverlay(onOutsideTap = onClose) {
        RightSidePanel(
            title = stringResource(R.string.network_panel_title),
            onBack = onClose,
            closeInsteadOfBack = true,
            modifier = Modifier.align(Alignment.TopEnd).testTag("connection-status-panel"),
        ) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                ConnectionSection(overview, viewModel, onOpenVpnSettings)
                RightPanelDivider()
                SectionTitle(stringResource(R.string.network_section_servers))
                if (overview.servers.isEmpty()) {
                    Text(stringResource(R.string.network_servers_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                overview.servers.forEachIndexed { index, server ->
                    key(server.machine) {
                        if (index > 0) RightPanelDivider()
                        ServerRow(server, overview, reduced, viewModel, onOpenVpnSettings, onOpenSystemSettings, onOpenServerSettings)
                    }
                }
                RightPanelDivider()
                SectionTitle(stringResource(R.string.network_section_internet))
                StatusLine(
                    Icons.Filled.Public,
                    stringResource(if (overview.network.internet) R.string.network_internet_ok else R.string.network_internet_missing),
                    null,
                    problem = !overview.network.internet && overview.network.transport != NetworkTransport.NONE,
                )
                RightPanelDivider()
                TvActionButton(stringResource(R.string.network_action_check_all), viewModel::checkAll,
                    icon = Icons.Filled.Refresh, fillWidth = true, modifier = Modifier.testTag("network-check-all"))
                onOpenServerSettings?.let { open ->
                    TvActionButton(stringResource(R.string.network_action_settings), { open("") },
                        icon = Icons.Filled.Settings, fillWidth = true, modifier = Modifier.testTag("network-settings"))
                }
                TvActionButton(
                    stringResource(R.string.network_history),
                    { historyOpen = !historyOpen },
                    icon = if (historyOpen) Icons.Filled.ExpandLess else Icons.Filled.History,
                    fillWidth = true,
                    modifier = Modifier.testTag("network-history"),
                )
                if (historyOpen) {
                    if (history.rows.isEmpty()) {
                        Text(stringResource(R.string.start_status_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else history.rows.forEachIndexed { index, row ->
                        key(row.key) {
                            if (index > 0) RightPanelDivider()
                            ConnectionStatusDetailRow(row, reduced, onCancel, onRetry, canRetry, onOpenVpnSettings, onOpenSystemSettings)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ConnectionSection(
    overview: ConnectivityOverview,
    viewModel: NetworkPanelViewModel,
    onOpenVpnSettings: (() -> Unit)?,
) {
    SectionTitle(stringResource(R.string.network_section_connection))
    val network = overview.network
    StatusLine(
        transportIcon(network.transport),
        stringResource(when (network.transport) {
            NetworkTransport.ETHERNET -> R.string.network_transport_ethernet
            NetworkTransport.WIFI -> R.string.network_transport_wifi
            NetworkTransport.CELLULAR -> R.string.network_transport_cellular
            NetworkTransport.OTHER -> R.string.network_transport_other
            NetworkTransport.NONE -> R.string.network_transport_none
        }),
        null,
        problem = network.transport == NetworkTransport.NONE,
    )
    val vpn = overview.vpn
    if (!vpn.used && vpn.phase == VpnPhase.OFF) return
    val failed = vpn.phase == VpnPhase.FAILED || vpn.phase == VpnPhase.NOT_SET_UP
    StatusLine(
        Icons.Filled.VpnKey,
        stringResource(R.string.network_vpn_label),
        when (vpn.phase) {
            VpnPhase.UP -> stringResource(R.string.network_vpn_up)
            VpnPhase.CONNECTING -> stringResource(R.string.network_vpn_connecting)
            VpnPhase.OFF -> stringResource(R.string.network_vpn_off)
            VpnPhase.NOT_SET_UP -> stringResource(R.string.network_vpn_not_set_up)
            VpnPhase.FAILED -> vpn.message?.let { stringResource(R.string.network_vpn_failed_reason, sanitizeFailureDetail(it)) }
                ?: stringResource(R.string.network_vpn_failed)
        },
        problem = failed && vpn.used,
    )
    when (vpn.phase) {
        VpnPhase.UP -> TvActionButton(stringResource(R.string.network_vpn_disconnect), viewModel::disconnectVpn,
            fillWidth = true, modifier = Modifier.testTag("network-vpn-disconnect"))
        VpnPhase.OFF, VpnPhase.FAILED -> if (vpn.used) TvActionButton(stringResource(R.string.network_vpn_connect),
            viewModel::connectVpn, icon = Icons.Filled.VpnKey, fillWidth = true, modifier = Modifier.testTag("network-vpn-connect"))
        else -> Unit
    }
    if (failed && onOpenVpnSettings != null) {
        TvActionButton(stringResource(R.string.start_status_vpn_settings), onOpenVpnSettings,
            icon = Icons.Filled.Settings, fillWidth = true, modifier = Modifier.testTag("network-vpn-settings"))
    }
}

@Composable
private fun ServerRow(
    server: ServerStatus,
    overview: ConnectivityOverview,
    reduced: Boolean,
    viewModel: NetworkPanelViewModel,
    onOpenVpnSettings: (() -> Unit)?,
    onOpenSystemSettings: ((String) -> Unit)?,
    onOpenServerSettings: ((String) -> Unit)?,
) {
    val colors = MaterialTheme.colorScheme
    var technical by remember(server.machine) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().testTag("network-server:" + server.machine), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
            PhaseIcon(server.phase, reduced)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(server.name, style = MaterialTheme.typography.titleSmall, color = colors.onSurface)
                Text(phaseText(server), style = MaterialTheme.typography.bodyMedium,
                    color = if (server.phase == ServerPhase.PROBLEM) NetworkProblemColor else colors.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    server.services.mapNotNull { MediaSystem.fromKey(it.system.substringBefore(':')) }.distinct().forEach { system ->
                        SystemLogo(system, size = 18.dp)
                    }
                }
            }
        }
        // A service whose state differs from its server says why (a rejected sign-in, an error).
        server.services.filter { it.loginRejected || (it.problem != null && it.phase != server.phase) }.forEach { service ->
            val name = MediaSystem.fromKey(service.system.substringBefore(':'))?.let { systemName(it) } ?: service.system
            Text(
                stringResource(R.string.network_service_state, name,
                    if (service.loginRejected) stringResource(R.string.network_service_login_rejected) else service.problem.orEmpty()),
                style = MaterialTheme.typography.bodySmall, color = NetworkProblemColor,
                modifier = Modifier.padding(start = 34.dp),
            )
        }
        when (server.phase) {
            ServerPhase.WAKING, ServerPhase.STARTING -> TvActionButton(stringResource(R.string.home_cancel_wake),
                { viewModel.cancel(server) }, icon = Icons.Filled.PowerSettingsNew, fillWidth = true,
                modifier = Modifier.testTag("network-cancel:" + server.machine))
            ServerPhase.ASLEEP -> TvActionButton(stringResource(R.string.offline_wake), { viewModel.wake(server) },
                icon = Icons.Filled.PowerSettingsNew, fillWidth = true, modifier = Modifier.testTag("network-wake:" + server.machine))
            ServerPhase.WAITING_VPN, ServerPhase.HOME_ONLY -> {
                if (overview.vpn.used && server.viaVpn && overview.vpn.phase != VpnPhase.NOT_SET_UP &&
                    overview.vpn.phase != VpnPhase.UP && overview.vpn.phase != VpnPhase.CONNECTING) {
                    TvActionButton(stringResource(R.string.network_vpn_connect), viewModel::connectVpn,
                        icon = Icons.Filled.VpnKey, fillWidth = true)
                }
                onOpenVpnSettings?.let {
                    TvActionButton(stringResource(R.string.start_status_vpn_settings), it, icon = Icons.Filled.Settings, fillWidth = true)
                }
            }
            ServerPhase.OFFLINE, ServerPhase.UNKNOWN -> TvActionButton(stringResource(R.string.network_action_check),
                { viewModel.check(server) }, icon = Icons.Filled.Refresh, fillWidth = true,
                modifier = Modifier.testTag("network-check:" + server.machine))
            ServerPhase.PROBLEM -> if (server.services.any { it.phase == ServerPhase.PROBLEM && !it.loginRejected }) {
                TvActionButton(stringResource(R.string.start_status_retry), { viewModel.check(server) },
                    icon = Icons.Filled.Refresh, fillWidth = true, modifier = Modifier.testTag("network-check:" + server.machine))
            }
            ServerPhase.READY, ServerPhase.CHECKING -> Unit
        }
        if (onOpenSystemSettings != null) server.loginSystems.forEach { system ->
            val name = MediaSystem.fromKey(system)?.let { systemName(it) } ?: system
            TvActionButton(stringResource(R.string.start_status_login_settings, name), { onOpenSystemSettings(system) },
                icon = Icons.Filled.Settings, fillWidth = true, modifier = Modifier.testTag("network-login:" + system))
        }
        onOpenServerSettings?.let { open ->
            TvActionButton(stringResource(R.string.network_action_server_settings),
                { open(server.services.firstOrNull()?.system?.substringBefore(':').orEmpty()) },
                icon = Icons.Filled.Storage, fillWidth = true)
        }
        TvActionButton(
            stringResource(if (technical) R.string.start_status_hide_technical_details else R.string.start_status_technical_details),
            { technical = !technical },
            icon = if (technical) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
            fillWidth = true,
        )
        if (technical) {
            Column(Modifier.fillMaxWidth().padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                val detail = MaterialTheme.typography.bodySmall
                Text(stringResource(R.string.network_detail_address, server.host), style = detail, color = colors.onSurfaceVariant)
                server.mac?.let { Text(stringResource(R.string.network_detail_mac, it), style = detail, color = colors.onSurfaceVariant) }
                Text(stringResource(if (server.viaVpn) R.string.network_detail_route_vpn else R.string.network_detail_route_direct),
                    style = detail, color = colors.onSurfaceVariant)
                val names = server.services.map { service ->
                    MediaSystem.fromKey(service.system.substringBefore(':'))?.let { systemName(it) } ?: service.system
                }.distinct().joinToString(", ")
                Text(stringResource(R.string.network_detail_services, names), style = detail, color = colors.onSurfaceVariant)
                server.wake?.takeIf { it.packets > 0 }?.let { wake ->
                    Text(stringResource(R.string.start_status_packets, wake.packetsSent, wake.packets), style = detail, color = colors.onSurfaceVariant)
                }
            }
        }
    }
}
