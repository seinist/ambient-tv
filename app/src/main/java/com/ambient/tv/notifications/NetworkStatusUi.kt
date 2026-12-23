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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Lan
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.NetworkCell
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.VpnKey
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import com.ambient.tv.connectivity.serverSummary
import com.ambient.tv.connectivity.labelRes
import com.ambient.tv.connectivity.NetworkAttention
import com.ambient.tv.connectivity.NetworkOverview
import com.ambient.tv.connectivity.NetworkTransport
import com.ambient.tv.connectivity.ServerPhase
import com.ambient.tv.connectivity.ServerStatus
import com.ambient.tv.connectivity.VpnPhase
import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.ui.common.MediaSystem
import com.ambient.tv.ui.common.RightPanelDivider
import com.ambient.tv.ui.common.RightPanelInfoRow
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
internal val NetworkProblemColor get() = com.ambient.tv.ui.common.AppStatusColors.warning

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
    // TV: the glyph sits in a slot exactly as tall as the header chips, centred like them. Every
    // TV surface (list headers, detail rails, Settings, Home) then puts it at the same height,
    // whether chips stand beside it or not, and on either side of the clock.
    val slot: @Composable (@Composable () -> Unit) -> Unit = { inner ->
        if (handheld) Box(modifier) { inner() }
        else com.ambient.tv.ui.common.TvChipLineSlot(modifier) { inner() }
    }
    slot {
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
            val updates by com.ambient.tv.updates.PackageUpdateStatus.state.collectAsState()
            val dot = when (attention) {
                NetworkAttention.OFFLINE -> colors.onSurfaceVariant
                NetworkAttention.PROBLEM -> NetworkProblemColor
                NetworkAttention.BUSY -> colors.primary
                // Nothing wrong with the network: a still accent dot says updates are waiting.
                NetworkAttention.NONE, NetworkAttention.NO_NETWORK -> colors.primary.takeIf { updates.items.isNotEmpty() }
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
    ServerPhase.WAKING -> server.wakeRemainingSeconds?.let { stringResource(R.string.network_server_waking_remaining, it) }
        ?: stringResource(R.string.network_server_waking)
    else -> stringResource(server.phase.labelRes())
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
private fun SectionTitle(text: String) = com.ambient.tv.ui.common.SettingsSectionHeader(text)

/** The actions the panel offers; the view model implements them, tests use a fake. */
interface NetworkPanelControls {
    fun wake(server: ServerStatus)
    fun cancel(server: ServerStatus)
    fun check(server: ServerStatus)
    fun checkAll()
    fun connectVpn()
    fun disconnectVpn()
}

/** Where the panel stands: the overview, one server's details, or the session's events. */
internal sealed interface NetworkPanelPage {
    data object Overview : NetworkPanelPage
    data object History : NetworkPanelPage
    /** Pending updates of libraries, cores, shaders, language packs and the app. */
    data object Updates : NetworkPanelPage
    data class Server(val machine: String) : NetworkPanelPage
}

/** The single action a server row offers beside its state; the detail page offers the rest. */
internal enum class ServerRowAction { CANCEL, WAKE, CHECK, SIGN_IN }

internal fun serverRowAction(server: ServerStatus, canOpenLogin: Boolean): ServerRowAction? = when (server.phase) {
    ServerPhase.WAKING, ServerPhase.STARTING -> ServerRowAction.CANCEL
    ServerPhase.ASLEEP -> ServerRowAction.WAKE
    ServerPhase.OFFLINE, ServerPhase.UNKNOWN -> ServerRowAction.CHECK
    ServerPhase.PROBLEM -> when {
        canOpenLogin && server.loginSystems.isNotEmpty() -> ServerRowAction.SIGN_IN
        server.services.any { it.phase == ServerPhase.PROBLEM && !it.loginRejected } -> ServerRowAction.CHECK
        else -> null
    }
    // The VPN chip above carries the one Connect action; Ready and Checking need none.
    ServerPhase.WAITING_VPN, ServerPhase.HOME_ONLY, ServerPhase.READY, ServerPhase.CHECKING -> null
}

/** History rows that belong to one server (its wake and its services' connects). */
internal fun serverHistoryRows(history: ConnectivitySnapshot, machine: String): List<ConnectivityRow> =
    history.rows.filter { it.key == "machine:$machine" }

/**
 * The network panel: one status line (network, Internet, VPN), one row per server with its state
 * and at most one action, and a bar with Check all, History and Settings. A server's technical
 * details, its other actions and its recent events open as a page inside the same drawer, so
 * nothing in the overview repeats.
 */
@Composable
internal fun NetworkPanel(
    history: ConnectivitySnapshot,
    reduced: Boolean,
    onClose: () -> Unit,
    onOpenVpnSettings: (() -> Unit)? = null,
    onOpenSystemSettings: ((String) -> Unit)? = null,
    onOpenServerSettings: ((String) -> Unit)? = null,
    /** "updates" opens the panel on its Updates page (from Settings). */
    initialPage: String? = null,
) {
    val viewModel: NetworkPanelViewModel = hiltViewModel()
    val updates: com.ambient.tv.updates.PackageUpdatesViewModel = hiltViewModel()
    val updatesState by com.ambient.tv.updates.PackageUpdateStatus.state.collectAsState()
    val overview by NetworkOverview.state.collectAsState()
    NetworkPanelContent(overview, history, reduced, viewModel, onClose, onOpenVpnSettings, onOpenSystemSettings, onOpenServerSettings,
        updates = updates, updatesState = updatesState, initialPage = initialPage)
}

@Composable
internal fun NetworkPanelContent(
    overview: ConnectivityOverview,
    history: ConnectivitySnapshot,
    reduced: Boolean,
    controls: NetworkPanelControls,
    onClose: () -> Unit,
    onOpenVpnSettings: (() -> Unit)? = null,
    onOpenSystemSettings: ((String) -> Unit)? = null,
    onOpenServerSettings: ((String) -> Unit)? = null,
    updates: com.ambient.tv.updates.PackageUpdateControls? = null,
    updatesState: com.ambient.tv.updates.PackageUpdatesState = com.ambient.tv.updates.PackageUpdatesState(),
    initialPage: String? = null,
) {
    var page by remember {
        mutableStateOf(if (initialPage == "updates" && updates != null) NetworkPanelPage.Updates else NetworkPanelPage.Overview)
    }
    // The overview names how many updates wait; the daily check alone missed a release for a day.
    LaunchedEffect(updates) { updates?.checkIfStale() }
    // The control a sub-page was opened from; Back returns focus to it.
    var returnTo by remember { mutableStateOf<String?>(null) }
    val returnFocus = remember { mutableMapOf<String, FocusRequester>() }
    fun requesterFor(key: String) = returnFocus.getOrPut(key) { FocusRequester() }
    val server = (page as? NetworkPanelPage.Server)?.let { open -> overview.servers.firstOrNull { it.machine == open.machine } }
    // A server removed while its page is open (settings changed elsewhere) leaves the page.
    if (page is NetworkPanelPage.Server && server == null) {
        androidx.compose.runtime.SideEffect { page = NetworkPanelPage.Overview }
    }
    val back = { page = NetworkPanelPage.Overview }
    RightPanelOverlay(onOutsideTap = onClose) {
        RightSidePanel(
            title = when (page) {
                NetworkPanelPage.Overview -> stringResource(R.string.network_panel_title)
                NetworkPanelPage.History -> stringResource(R.string.network_history)
                NetworkPanelPage.Updates -> stringResource(R.string.updates_title)
                is NetworkPanelPage.Server -> server?.name.orEmpty()
            },
            subtitle = if (page == NetworkPanelPage.Overview) overview.serverSummary()?.let { (ready, total) ->
                if (ready == total) stringResource(R.string.network_summary_all)
                else stringResource(R.string.network_summary_some, ready, total)
            } else null,
            onBack = if (page == NetworkPanelPage.Overview) onClose else back,
            onOutsideTap = onClose,
            closeInsteadOfBack = page == NetworkPanelPage.Overview,
            backWithinPanel = page != NetworkPanelPage.Overview,
            // The actions for everything stay in the foot of the panel, whatever the list scrolls to.
            footerStart = if (page == NetworkPanelPage.Overview) ({
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    TvActionButton(stringResource(R.string.network_action_check_all), controls::checkAll,
                        icon = Icons.Filled.Refresh, modifier = Modifier.testTag("network-check-all"))
                    val historyLabel = stringResource(R.string.network_history)
                    TvActionButton("", { returnTo = "history"; page = NetworkPanelPage.History }, icon = Icons.Filled.History,
                        modifier = Modifier.focusRequester(requesterFor("history")).testTag("network-history")
                            .semantics { contentDescription = historyLabel })
                    onOpenServerSettings?.let { openSettings ->
                        val settingsLabel = stringResource(R.string.network_action_settings_short)
                        TvActionButton("", { openSettings("") }, icon = Icons.Filled.Settings,
                            modifier = Modifier.testTag("network-settings").semantics { contentDescription = settingsLabel })
                    }
                }
            }) else if (page == NetworkPanelPage.Updates && updates != null) ({
                // Like the overview: the actions for everything stay in the foot of the page.
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    TvActionButton(stringResource(R.string.updates_check_now), updates::checkNow,
                        icon = Icons.Filled.Refresh, loading = updatesState.checking, enabled = !updatesState.checking,
                        modifier = Modifier.testTag("updates-check"))
                    if (updatesState.items.isNotEmpty()) TvActionButton(stringResource(R.string.updates_apply_all), updates::applyAll,
                        icon = Icons.Filled.SystemUpdate, enabled = updatesState.applying.isEmpty(),
                        modifier = Modifier.testTag("updates-apply-all"))
                }
            }) else null,
            modifier = Modifier.align(Alignment.TopEnd).testTag("connection-status-panel"),
        ) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                when (page) {
                    NetworkPanelPage.Overview -> NetworkOverviewPage(
                        overview, reduced, controls, onOpenVpnSettings, onOpenSystemSettings, onOpenServerSettings,
                        requester = ::requesterFor,
                        open = { target, from -> returnTo = from; page = target },
                        updatesState = updatesState.takeIf { updates != null },
                    )
                    NetworkPanelPage.History -> NetworkHistoryPage(history, reduced)
                    NetworkPanelPage.Updates -> updates?.let { com.ambient.tv.updates.PackageUpdatesPage(updatesState, it) }
                    is NetworkPanelPage.Server -> server?.let {
                        NetworkServerPage(it, overview, history, reduced, controls, onOpenVpnSettings, onOpenSystemSettings, onOpenServerSettings)
                    }
                }
            }
        }
    }
    // Back from a sub-page lands on the row or button that opened it, not on the first control.
    LaunchedEffect(page) {
        val target = returnTo?.takeIf { page == NetworkPanelPage.Overview }?.let(returnFocus::get) ?: return@LaunchedEffect
        returnTo = null
        repeat(4) {
            androidx.compose.runtime.withFrameNanos { }
            if (runCatching { target.requestFocus() }.isSuccess) return@LaunchedEffect
        }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun NetworkOverviewPage(
    overview: ConnectivityOverview,
    reduced: Boolean,
    controls: NetworkPanelControls,
    onOpenVpnSettings: (() -> Unit)?,
    onOpenSystemSettings: ((String) -> Unit)?,
    onOpenServerSettings: ((String) -> Unit)?,
    requester: (String) -> FocusRequester,
    open: (NetworkPanelPage, String) -> Unit,
    updatesState: com.ambient.tv.updates.PackageUpdatesState? = null,
) {
    ConnectionStatusChips(overview)
    VpnActions(overview, controls, onOpenVpnSettings)
    RightPanelDivider()
    SectionTitle(stringResource(R.string.network_section_servers))
    if (overview.servers.isEmpty()) {
        Text(stringResource(R.string.network_servers_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    overview.servers.forEach { server ->
        key(server.machine) {
            val focusKey = "server:" + server.machine
            ServerRow(server, reduced, controls, onOpenSystemSettings,
                modifier = Modifier.focusRequester(requester(focusKey)),
                onOpen = { open(NetworkPanelPage.Server(server.machine), focusKey) })
        }
    }
    // Updates live one level down, in the same panel: the row says how many wait.
    if (updatesState != null) {
        RightPanelDivider()
        com.ambient.tv.ui.common.RightPanelChoice(
            text = stringResource(R.string.updates_title),
            subtitle = com.ambient.tv.updates.packageUpdatesSummary(updatesState),
            selected = false,
            icon = Icons.Filled.SystemUpdate,
            trailingIcon = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            modifier = Modifier.focusRequester(requester("updates")).testTag("network-updates"),
            onClick = { open(NetworkPanelPage.Updates, "updates") },
        )
    }
}

/** Network, Internet and VPN side by side: what is true now, without a section per line. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun ConnectionStatusChips(overview: ConnectivityOverview) {
    val network = overview.network
    val vpn = overview.vpn
    val noInternet = !network.internet && network.transport != NetworkTransport.NONE
    val vpnFailed = vpn.used && (vpn.phase == VpnPhase.FAILED || vpn.phase == VpnPhase.NOT_SET_UP)
    androidx.compose.foundation.layout.FlowRow(
        Modifier.fillMaxWidth().testTag("network-status-chips"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        StatusChip(transportIcon(network.transport), stringResource(when (network.transport) {
            NetworkTransport.ETHERNET -> R.string.network_transport_ethernet
            NetworkTransport.WIFI -> R.string.network_transport_wifi
            NetworkTransport.CELLULAR -> R.string.network_transport_cellular
            NetworkTransport.OTHER -> R.string.network_transport_other
            NetworkTransport.NONE -> R.string.network_transport_none
        }), problem = network.transport == NetworkTransport.NONE)
        if (network.transport != NetworkTransport.NONE) {
            StatusChip(Icons.Filled.Public, stringResource(R.string.network_chip_internet), problem = noInternet)
        }
        if (vpn.used || vpn.phase != VpnPhase.OFF) {
            StatusChip(Icons.Filled.VpnKey, stringResource(R.string.network_chip_vpn, stringResource(when (vpn.phase) {
                VpnPhase.UP -> R.string.network_vpn_up
                VpnPhase.CONNECTING -> R.string.network_vpn_connecting
                VpnPhase.OFF -> R.string.network_vpn_off
                VpnPhase.NOT_SET_UP -> R.string.network_vpn_not_set_up
                VpnPhase.FAILED -> R.string.network_vpn_failed
            })), problem = vpnFailed)
        }
    }
    // A chip only names the state; a problem's consequence or reason gets one line below.
    if (noInternet) ProblemLine(stringResource(R.string.network_internet_missing))
    if (vpnFailed) vpn.message?.let { ProblemLine(stringResource(R.string.network_vpn_failed_reason, sanitizeFailureDetail(it))) }
}

@Composable
private fun StatusChip(icon: ImageVector, text: String, problem: Boolean) {
    val colors = MaterialTheme.colorScheme
    val tint = if (problem) NetworkProblemColor else colors.onSurface
    Row(
        Modifier.background(colors.onSurface.copy(alpha = .08f), androidx.compose.foundation.shape.RoundedCornerShape(50))
            .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(18.dp), tint = tint)
        Text(text, style = MaterialTheme.typography.bodyMedium, color = tint, maxLines = 1)
    }
}

@Composable
private fun ProblemLine(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = NetworkProblemColor)
}

/** The one VPN action of the panel: Connect or Disconnect, and its settings only when it failed. */
@Composable
private fun VpnActions(overview: ConnectivityOverview, controls: NetworkPanelControls, onOpenVpnSettings: (() -> Unit)?) {
    val vpn = overview.vpn
    val failed = vpn.phase == VpnPhase.FAILED || vpn.phase == VpnPhase.NOT_SET_UP
    val connect = vpn.used && (vpn.phase == VpnPhase.OFF || vpn.phase == VpnPhase.FAILED)
    val settings = failed && vpn.used && onOpenVpnSettings != null
    if (vpn.phase != VpnPhase.UP && !connect && !settings) return
    // One row: the tunnel and its state on the left, its one action on the right.
    Row(
        Modifier.fillMaxWidth()
            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = .05f), androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
            .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text("WireGuard", style = MaterialTheme.typography.titleSmall)
            Text(stringResource(when (vpn.phase) {
                VpnPhase.UP -> R.string.network_vpn_up
                VpnPhase.CONNECTING -> R.string.network_vpn_connecting
                VpnPhase.OFF -> R.string.network_vpn_off
                VpnPhase.NOT_SET_UP -> R.string.network_vpn_not_set_up
                VpnPhase.FAILED -> R.string.network_vpn_failed
            }), style = MaterialTheme.typography.bodySmall,
                color = if (failed && vpn.used) NetworkProblemColor else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        when {
            vpn.phase == VpnPhase.UP -> TvActionButton(stringResource(R.string.network_vpn_disconnect), controls::disconnectVpn,
                modifier = Modifier.testTag("network-vpn-disconnect"))
            connect -> TvActionButton(stringResource(R.string.network_vpn_connect), controls::connectVpn,
                modifier = Modifier.testTag("network-vpn-connect"))
        }
        if (settings) {
            val label = stringResource(R.string.start_status_vpn_settings)
            TvActionButton("", onOpenVpnSettings, icon = Icons.Filled.Settings,
                modifier = Modifier.testTag("network-vpn-settings").semantics { contentDescription = label })
        }
    }
}

/**
 * Services that state their own reason (a rejected sign-in, an error), as "Moonlight: …". A
 * server in Problem names its reason even when it has only one service: "Problem" alone says
 * nothing about what to fix.
 */
@Composable
private fun serviceProblems(server: ServerStatus): List<String> =
    server.services.filter {
        it.loginRejected || (it.problem != null && (it.phase != server.phase || server.phase == ServerPhase.PROBLEM))
    }.map { service ->
        val name = MediaSystem.fromKey(service.system.substringBefore(':'))?.let { systemName(it) } ?: service.system
        stringResource(R.string.network_service_state, name,
            if (service.loginRejected) stringResource(R.string.network_service_login_rejected) else service.problem.orEmpty())
    }

@Composable
private fun ServiceLogos(server: ServerStatus) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        server.services.mapNotNull { MediaSystem.fromKey(it.system.substringBefore(':')) }.distinct().forEach { system ->
            SystemLogo(system, size = 18.dp)
        }
    }
}

/** One line per server: state, services, the reason of a problem, and at most one action. */
@Composable
private fun ServerRow(
    server: ServerStatus,
    reduced: Boolean,
    controls: NetworkPanelControls,
    onOpenSystemSettings: ((String) -> Unit)?,
    modifier: Modifier,
    onOpen: () -> Unit,
) {
    val problems = serviceProblems(server)
    // The action sits under the server, not beside it: beside it, the panel's narrow width
    // squeezed name, state and service logos (phone and TV alike).
    Column(
        Modifier.fillMaxWidth().testTag("network-server:" + server.machine),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        horizontalAlignment = Alignment.End,
    ) {
        com.ambient.tv.ui.common.RightPanelChoice(
            text = server.name,
            subtitle = phaseText(server),
            selected = false,
            onClick = onOpen,
            modifier = modifier.fillMaxWidth().testTag("network-server-open:" + server.machine),
            leading = { PhaseIcon(server.phase, reduced) },
            details = {
                ServiceLogos(server)
                problems.forEach { ProblemLine(it) }
            },
        )
        serverRowAction(server, onOpenSystemSettings != null)?.let { action ->
            ServerActionButton(action, server, controls, onOpenSystemSettings, fillWidth = false)
        }
    }
}

@Composable
private fun ServerActionButton(
    action: ServerRowAction,
    server: ServerStatus,
    controls: NetworkPanelControls,
    onOpenSystemSettings: ((String) -> Unit)?,
    fillWidth: Boolean,
) {
    val tag = when (action) {
        ServerRowAction.CANCEL -> "network-cancel:"
        ServerRowAction.WAKE -> "network-wake:"
        ServerRowAction.CHECK -> "network-check:"
        ServerRowAction.SIGN_IN -> "network-login:"
    } + server.machine
    when (action) {
        ServerRowAction.CANCEL -> TvActionButton(stringResource(R.string.network_action_cancel), { controls.cancel(server) },
            icon = Icons.Filled.PowerSettingsNew, fillWidth = fillWidth, modifier = Modifier.testTag(tag))
        ServerRowAction.WAKE -> TvActionButton(stringResource(R.string.offline_wake), { controls.wake(server) },
            icon = Icons.Filled.PowerSettingsNew, fillWidth = fillWidth, modifier = Modifier.testTag(tag))
        ServerRowAction.CHECK -> TvActionButton(stringResource(R.string.network_action_check_short), { controls.check(server) },
            icon = Icons.Filled.Refresh, fillWidth = fillWidth, modifier = Modifier.testTag(tag))
        ServerRowAction.SIGN_IN -> server.loginSystems.firstOrNull()?.let { system ->
            TvActionButton(stringResource(R.string.network_action_sign_in), { onOpenSystemSettings?.invoke(system) },
                icon = Icons.Filled.Settings, fillWidth = fillWidth, modifier = Modifier.testTag(tag))
        }
    }
}

/** One server: its state, every action that helps it, the technical facts and its own events. */
@Composable
private fun NetworkServerPage(
    server: ServerStatus,
    overview: ConnectivityOverview,
    history: ConnectivitySnapshot,
    reduced: Boolean,
    controls: NetworkPanelControls,
    onOpenVpnSettings: (() -> Unit)?,
    onOpenSystemSettings: ((String) -> Unit)?,
    onOpenServerSettings: ((String) -> Unit)?,
) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().testTag("network-server-page:" + server.machine),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
        PhaseIcon(server.phase, reduced)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(phaseText(server), style = MaterialTheme.typography.titleSmall,
                color = if (server.phase == ServerPhase.PROBLEM) NetworkProblemColor else colors.onSurface)
            ServiceLogos(server)
            serviceProblems(server).forEach { ProblemLine(it) }
        }
    }
    // The row's action first, then what only this page offers. Sign-in has one button per
    // service below; a server with both a rejected sign-in and another failure can still be checked.
    val rowAction = serverRowAction(server, onOpenSystemSettings != null)
    val pageAction = if (rowAction == ServerRowAction.SIGN_IN) {
        ServerRowAction.CHECK.takeIf { server.services.any { it.phase == ServerPhase.PROBLEM && !it.loginRejected } }
    } else rowAction
    pageAction?.let { ServerActionButton(it, server, controls, onOpenSystemSettings, fillWidth = true) }
    if (onOpenSystemSettings != null) server.loginSystems.forEach { system ->
        val name = MediaSystem.fromKey(system)?.let { systemName(it) } ?: system
        TvActionButton(stringResource(R.string.start_status_login_settings, name), { onOpenSystemSettings(system) },
            icon = Icons.Filled.Settings, fillWidth = true, modifier = Modifier.testTag("network-login-settings:" + system))
    }
    // Waiting for the VPN: Connect stays on the overview; its settings help when it cannot connect.
    if ((server.phase == ServerPhase.WAITING_VPN || server.phase == ServerPhase.HOME_ONLY) && onOpenVpnSettings != null &&
        overview.vpn.phase != VpnPhase.UP && overview.vpn.phase != VpnPhase.CONNECTING) {
        TvActionButton(stringResource(R.string.start_status_vpn_settings), onOpenVpnSettings,
            icon = Icons.Filled.Settings, fillWidth = true, modifier = Modifier.testTag("network-server-vpn-settings:" + server.machine))
    }
    onOpenServerSettings?.let { open ->
        TvActionButton(stringResource(R.string.network_action_server_settings),
            { open(server.services.firstOrNull()?.system?.substringBefore(':').orEmpty()) },
            icon = Icons.Filled.Storage, fillWidth = true, modifier = Modifier.testTag("network-server-settings:" + server.machine))
    }
    RightPanelDivider()
    SectionTitle(stringResource(R.string.network_section_details))
    RightPanelInfoRow(stringResource(R.string.network_detail_address, server.host))
    server.mac?.let { RightPanelInfoRow(stringResource(R.string.network_detail_mac, it)) }
    RightPanelInfoRow(stringResource(if (server.viaVpn) R.string.network_detail_route_vpn else R.string.network_detail_route_direct))
    val names = server.services.map { service ->
        MediaSystem.fromKey(service.system.substringBefore(':'))?.let { systemName(it) } ?: service.system
    }.distinct().joinToString(", ")
    RightPanelInfoRow(stringResource(R.string.network_detail_services, names))
    server.wake?.takeIf { it.packets > 0 }?.let { wake ->
        RightPanelInfoRow(stringResource(R.string.start_status_packets, wake.packetsSent, wake.packets))
    }
    RightPanelDivider()
    SectionTitle(stringResource(R.string.network_section_events))
    val events = serverHistoryRows(history, server.machine)
    if (events.isEmpty()) RightPanelInfoRow(stringResource(R.string.network_server_events_empty))
    else events.forEach { row ->
        key(row.key) { ConnectionStatusDetailRow(row, reduced, {}, {}, { false }, readOnly = true) }
    }
}

/** The session's connection events, read-only: the overview already offers each action once. */
@Composable
private fun NetworkHistoryPage(history: ConnectivitySnapshot, reduced: Boolean) {
    if (history.rows.isEmpty()) {
        RightPanelInfoRow(stringResource(R.string.start_status_empty))
    } else history.rows.forEachIndexed { index, row ->
        key(row.key) {
            if (index > 0) RightPanelDivider()
            ConnectionStatusDetailRow(row, reduced, {}, {}, { false }, readOnly = true)
        }
    }
}
