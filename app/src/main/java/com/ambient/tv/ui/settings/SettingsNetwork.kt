package com.ambient.tv.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.ambient.tv.notifications.AppNotifications
import com.ambient.tv.notifications.NoticeKind
import com.ambient.tv.notifications.NoticePhase
import com.ambient.tv.ui.home.UnreachableServerViewModel
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.ambient.tv.R
import com.ambient.tv.ui.common.MediaSystem
import com.ambient.tv.ui.common.SettingsActionRow
import com.ambient.tv.ui.common.SettingsNavigationRow
import com.ambient.tv.ui.common.TvActionButton
import com.ambient.tv.ui.common.SettingsSingleAction
import com.ambient.tv.ui.common.TvSettingRow
import com.ambient.tv.ui.common.TvTextField
import com.ambient.tv.ui.common.rememberPendingAction
import com.ambient.tv.ui.common.systemName
import com.ambient.tv.ui.common.systemString
import com.ambient.tv.util.runBestEffort

/** Cross-category links open a target page without adding the caller page to Back history. */
internal val LocalOpenSettingsPage = androidx.compose.runtime.staticCompositionLocalOf<(SettingsCategory, String) -> Unit> { { _, _ -> } }
/** Register the MAC field of a lazily composed Wake-on-LAN group for deep links. */
internal val LocalSettingsWakeFieldFocus = androidx.compose.runtime.staticCompositionLocalOf<MutableMap<String, FocusRequester>> { mutableMapOf() }

@Composable
internal fun SettingsPageLink(target: SettingsCategory, id: String, label: Int = target.titleRes) {
    val open = LocalOpenSettingsPage.current
    SettingsNavigationRow(stringResource(label), modifier = Modifier, onClick = { open(target, id) })
}

internal fun LazyListScope.networkReceiverItems(viewModel: SettingsViewModel) {
    item(key = "receiver-configuration") {
        val running by viewModel.dlnaRendererRunning.collectAsState()
        val receivedTitle by viewModel.dlnaRendererReceivedTitle.collectAsState()
        var name by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(viewModel.dlnaRendererName()) }
        var enabled by remember { mutableStateOf(viewModel.dlnaRendererEnabled()) }
        var ask by remember { mutableStateOf(viewModel.dlnaRendererAsk()) }
        val receiverFocus = remember { FocusRequester() }
        var trusted by remember(enabled) { mutableIntStateOf(viewModel.dlnaRendererTrustedCount()) }
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SettingsSubheader(stringResource(R.string.settings_system_receiver_identity))
            SettingsGroup(subtitle = stringResource(R.string.renderer_settings_hint), card = true) {
                Text(stringResource(if (running) R.string.settings_network_receiver_running else R.string.settings_network_receiver_stopped))
                receivedTitle?.let { Text(stringResource(R.string.settings_network_receiving, it)) }
                TvTextField(name, { name = it.take(80) }, stringResource(R.string.settings_network_receiver_name), requireExplicitEditing = true, modifier = Modifier.fillMaxWidth())
                SettingsActionRow {
                    TvActionButton(stringResource(R.string.files_save), { viewModel.saveDlnaRendererName(name) }, enabled = name.isNotBlank())
                }
                TvSettingRow(
                    title = stringResource(R.string.renderer_enabled),
                    body = stringResource(R.string.renderer_enabled_hint),
                    checked = enabled,
                    modifier = Modifier.focusRequester(receiverFocus),
                    onCheckedChange = { enabled = it; viewModel.setDlnaRendererEnabled(it) },
                )
            }
            SettingsSubheader(stringResource(R.string.settings_system_receiver_access))
            // Android 17+: without local network access the renderer cannot start; say so here.
            if (enabled) com.ambient.tv.ui.common.LocalNetworkPermissionSetting(onGranted = viewModel::refreshDlnaRenderer)
            TvSettingRow(
                title = stringResource(R.string.renderer_ask),
                body = stringResource(R.string.renderer_ask_hint),
                checked = ask,
                onCheckedChange = { ask = it; viewModel.setDlnaRendererAsk(it) },
                enabled = enabled,
            )
            if (enabled) {
                SettingsSingleAction(
                    stringResource(R.string.renderer_forget_senders, trusted),
                    { receiverFocus.requestFocus(); viewModel.forgetDlnaRendererSenders(); trusted = 0 },
                    enabled = trusted > 0,
                )
            }
        }
    }
}

internal fun LazyListScope.wireGuardSystemItems(uiState: SettingsUiState, viewModel: SettingsViewModel) {
    if (uiState.wireGuardSummary.isBlank()) return
    item(key = "wireguard-routes-section") { SettingsSubheader(stringResource(R.string.settings_network_routes)) }
    item(key = "wireguard-route-plex") { WireGuardSystemSwitch(systemString(MediaSystem.PLEX, R.string.wg_use_plex), uiState.wireGuardPlexEnabled, viewModel::setWireGuardPlexEnabled, viewModel) }
    item(key = "wireguard-route-jellyfin") { WireGuardSystemSwitch(systemString(MediaSystem.JELLYFIN, R.string.wg_use_jellyfin), uiState.wireGuardJellyfinEnabled, viewModel::setWireGuardJellyfinEnabled, viewModel) }
    item(key = "wireguard-route-emby") { WireGuardSystemSwitch(systemString(MediaSystem.EMBY, R.string.wg_use_emby), uiState.wireGuardEmbyEnabled, viewModel::setWireGuardEmbyEnabled, viewModel) }
    item(key = "wireguard-route-tvheadend") { WireGuardSystemSwitch(systemString(MediaSystem.TVHEADEND, R.string.wg_use_tvheadend), uiState.wireGuardTvheadendEnabled, viewModel::setWireGuardTvheadendEnabled, viewModel) }
    item(key = "wireguard-related-section") { SettingsSubheader(stringResource(R.string.settings_system_sources_devices)) }
    item(key = "wireguard-servers-link") { SettingsPageLink(SettingsCategory.WAKE, "wireguard-servers", R.string.settings_network_wake) }
    item(key = "wireguard-devices-link") { SettingsPageLink(SettingsCategory.COMPANION, "wireguard-devices", R.string.settings_network_devices) }
}

internal fun LazyListScope.networkWakeItems(
    uiState: SettingsUiState,
    viewModel: SettingsViewModel,
    groups: List<WakeHostGroup>,
    requestExit: (() -> Unit) -> Unit,
) {
    // Cross-page links resolve the semantic target key against the current lazy item keys.
    item(key = "wake-intro") { Text(stringResource(R.string.settings_network_wake_hint)) }
    item(key = "network-icon") { NetworkIconSetting(viewModel) }
    if (hasWakeProfilePicker(uiState)) item(key = "wake-profiles") { WakeProfilePicker(uiState, viewModel, requestExit) }
    item(key = "wake-hosts-section") { SettingsSubheader(stringResource(R.string.settings_system_wake_servers)) }
    groups.forEach { group ->
        item(key = "wake-group:" + group.key) { WakeGroupCard(group, viewModel, uiState) }
    }
    item(key = "wake-sources") {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (groups.isEmpty()) Text(stringResource(R.string.settings_wake_empty))
            SettingsSubheader(stringResource(R.string.settings_system_sources_network))
            Text(stringResource(R.string.settings_network_dlna_hint))
            SettingsPageLink(SettingsCategory.FILES, "wake-files", R.string.files_manage)
            SettingsPageLink(SettingsCategory.DLNA, "wake-dlna", R.string.dlna_servers)
        }
    }
    item(key = "wake-behaviour-section") { SettingsSubheader(stringResource(R.string.settings_system_wake_behaviour)) }
    item(key = "wake-retries") { WolRetrySetting(uiState.wolRetryCount, viewModel::onWolRetryCountChanged) }
    item(key = "wake-wireguard-link") { SettingsPageLink(SettingsCategory.WIREGUARD, "wake-wireguard") }
}

/** Choosing a saved profile switches the active server; unrelated to waking, so kept apart. */
@Composable
private fun WakeProfilePicker(uiState: SettingsUiState, viewModel: SettingsViewModel, requestExit: (() -> Unit) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SettingsSubheader(stringResource(R.string.settings_wake_profiles))
        if (uiState.savedServers.size > 1) {
            SettingsSelect(label = systemName(MediaSystem.PLEX), options = uiState.savedServers.map { server ->
                SettingsSelectOption(text = server.name + " · " + server.host, selected = server.id == uiState.activeServerId,
                    onClick = { requestExit { viewModel.selectSavedServer(server) } })
            })
        }
        if (uiState.savedJellyfinServers.size > 1) {
            SettingsSelect(label = systemName(MediaSystem.JELLYFIN), options = uiState.savedJellyfinServers.map { server ->
                SettingsSelectOption(text = server.name + " · " + server.host, selected = server.id == uiState.activeJellyfinServerId,
                    onClick = { requestExit { viewModel.selectJellyfinServer(server) } })
            })
        }
        if (uiState.savedEmbyServers.size > 1) {
            SettingsSelect(label = systemName(MediaSystem.EMBY), options = uiState.savedEmbyServers.map { server ->
                SettingsSelectOption(text = server.name + " · " + server.host, selected = server.id == uiState.activeEmbyServerId,
                    onClick = { requestExit { viewModel.selectEmbyServer(server) } })
            })
        }
    }
}

@Composable
private fun wakeMemberLabel(member: WakeMember): String = when (member.kind) {
    WakeMemberKind.PLEX -> systemName(MediaSystem.PLEX)
    WakeMemberKind.JELLYFIN -> systemName(MediaSystem.JELLYFIN)
    WakeMemberKind.EMBY -> systemName(MediaSystem.EMBY)
    WakeMemberKind.TVHEADEND -> systemName(MediaSystem.TVHEADEND)
    WakeMemberKind.FILES -> member.label + " (SMB/NFS)"
    WakeMemberKind.DLNA -> member.label + " (DLNA)"
}

/**
 * One server (machine): its name, one MAC for all its services, one wake rule, one VPN switch
 * and one wake button. A wake started by any of its services is shared by all of them.
 */
@Composable
private fun WakeGroupCard(group: WakeHostGroup, viewModel: SettingsViewModel, uiState: SettingsUiState) {
    val macFocus = remember(group.key) { FocusRequester() }
    val registry = LocalSettingsWakeFieldFocus.current
    androidx.compose.runtime.DisposableEffect(group.key, macFocus, registry) {
        registry[group.key] = macFocus
        onDispose { if (registry[group.key] === macFocus) registry.remove(group.key) }
    }
    val busy by viewModel.wakeGroupBusy.collectAsState()
    val wakeOnOpen by viewModel.wakeOnOpenSystems.collectAsState()
    val resolved by viewModel.wakeMacResolved.collectAsState()
    val overview by com.ambient.tv.connectivity.NetworkOverview.state.collectAsState()
    val resolving = group.key in busy
    var pending by rememberPendingAction(resolving)
    var mac by remember(group.key) { mutableStateOf(group.mac) }
    LaunchedEffect(resolved) { resolved?.takeIf { it.groupKey == group.key }?.let { mac = it.mac } }
    val labels = group.members.map { wakeMemberLabel(it) }
    val wakeVm: UnreachableServerViewModel = hiltViewModel()
    val notifications by AppNotifications.store.state.collectAsState()
    val machineKey = viewModel.wakeMachineKey(group)
    val waking = com.ambient.tv.wol.MachineWakeSessions.isWaking(machineKey) ||
        overview.servers.any { it.machine == machineKey && it.wake != null } ||
        notifications.pending.any {
            it.notice.key == "wake:$machineKey" &&
                it.notice.kind == NoticeKind.WAKE && it.notice.phase == NoticePhase.WORKING
        }
    var name by remember(group.key) { mutableStateOf(viewModel.serverName(group)) }
    val reportedName = overview.servers.firstOrNull { it.machine == machineKey }?.name
    SettingsGroup(
        title = name.ifBlank { reportedName ?: group.hosts.joinToString(" · ").ifBlank { labels.first() } },
        subtitle = stringResource(R.string.settings_wake_group_services, labels.joinToString(", ")),
        card = true,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            TvTextField(requireExplicitEditing = true, value = name,
                onValueChange = { name = it; viewModel.setServerName(group, it) },
                label = stringResource(R.string.settings_server_name),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), modifier = Modifier.fillMaxWidth())
            Text(stringResource(R.string.settings_server_name_hint), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            TvTextField(requireExplicitEditing = true, value = mac,
                onValueChange = { mac = it; viewModel.setGroupWakeMac(group, mac) },
                inputFormatter = { com.ambient.tv.wol.formatMacAddressInput(it) },
                label = stringResource(R.string.settings_mac_label), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), modifier = Modifier.focusRequester(macFocus).fillMaxWidth())
            if (mac.isNotBlank() && !isUsableWakeMac(mac)) {
                Text(stringResource(R.string.settings_status_mac_invalid), color = MaterialTheme.colorScheme.error)
            }
            if (group.macConflict) {
                Text(stringResource(R.string.settings_wake_mac_conflict, group.macs.joinToString(", ")))
                SettingsSingleAction(stringResource(R.string.settings_wake_apply_mac, group.mac),
                    { mac = group.mac; viewModel.setGroupWakeMac(group, group.mac) })
            }
            SettingsActionRow {
                TvActionButton(text = stringResource(R.string.settings_resolve_mac), onClick = { pending = "resolve"; viewModel.lookupGroupMac(group, verify = false) },
                    enabled = !resolving && group.probe != null, loading = resolving && pending == "resolve")
                TvActionButton(text = stringResource(R.string.settings_verify_mac), onClick = { pending = "verify"; viewModel.lookupGroupMac(group, verify = true) },
                    enabled = !resolving && isUsableWakeMac(group.mac), loading = resolving && pending == "verify")
            }
            val macValid = isUsableWakeMac(group.mac)
            val rule = serverWakeRule(group, wakeOnOpen)
            SettingsSelect(
                label = stringResource(R.string.settings_server_wake_rule),
                description = stringResource(if (macValid) R.string.settings_server_wake_rule_hint else R.string.settings_server_wake_needs_mac),
                options = ServerWakeRule.entries.map { option ->
                    SettingsSelectOption(
                        text = stringResource(when (option) {
                            ServerWakeRule.START -> R.string.settings_server_wake_start
                            ServerWakeRule.OPEN -> R.string.settings_server_wake_open
                            ServerWakeRule.MANUAL -> R.string.settings_server_wake_manual
                        }),
                        selected = (if (macValid) rule else ServerWakeRule.MANUAL) == option,
                        enabled = macValid || option == ServerWakeRule.MANUAL,
                        onClick = { viewModel.setServerWakeRule(group, option) },
                    )
                },
            )
            val waits by viewModel.serverWolRetries.collectAsState()
            val ownWait = waits[machineKey]
            SettingsSelect(
                label = stringResource(R.string.settings_wol_wait),
                description = stringResource(R.string.settings_server_wait_hint),
                options = listOf<Int?>(null).plus(com.ambient.tv.wol.WOL_RETRY_COUNTS).map { count ->
                    SettingsSelectOption(
                        text = if (count == null) stringResource(R.string.settings_server_wait_default,
                            (com.ambient.tv.wol.wakeBudgetMs(uiState.wolRetryCount, SERVICE_WAKE_WINDOW_MS) / 1000).toInt())
                        else stringResource(R.string.settings_wol_wait_value,
                            (com.ambient.tv.wol.wakeBudgetMs(count, SERVICE_WAKE_WINDOW_MS) / 1000).toInt()),
                        selected = ownWait == count,
                        onClick = { viewModel.setServerWakeWait(group, count) },
                    )
                },
            )
            val vpnMembers = group.members.filter { it.kind.isMediaServer }
            if (uiState.wireGuardSummary.isNotBlank() && vpnMembers.isNotEmpty()) {
                WireGuardSystemSwitch(
                    stringResource(R.string.settings_server_vpn),
                    vpnMembers.all { it.wireGuard },
                    { enabled -> viewModel.setServerVpn(group, enabled) },
                    viewModel,
                )
            }
            SettingsActionRow {
                if (group.members.any { it.kind.isMediaServer }) {
                    TvActionButton(stringResource(R.string.settings_test_connection), { viewModel.testGroup(group) })
                }
                TvActionButton(
                    text = stringResource(if (waking) R.string.home_cancel_wake else R.string.settings_network_wake_now),
                    onClick = {
                        if (waking) wakeVm.cancelWake(machineKey)
                        else viewModel.wakeGroup(group)
                    },
                    enabled = waking || isUsableWakeMac(group.mac),
                )
            }
            NasWakeDetails(group, viewModel)
        }
    }
}

/** Broadcast address, WoL port, wait time and tunnel of a NAS source, editable here as before grouping. */
@Composable
private fun NasWakeDetails(
    group: WakeHostGroup,
    settings: SettingsViewModel,
    vm: com.ambient.tv.ui.files.FilesViewModel = androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel(key = "network-file-settings"),
) {
    val members = group.members.filter { it.kind == WakeMemberKind.FILES }
    if (members.isEmpty()) return
    val state by vm.state.collectAsState()
    var editor by remember { mutableStateOf<com.ambient.tv.data.files.FileSource?>(null) }
    var opener by remember { mutableStateOf<FocusRequester?>(null) }
    fun close() { vm.resetEditor(); editor = null; runBestEffort { opener?.requestFocus() } }
    LaunchedEffect(state.editorSaved) {
        val saved = editor
        if (state.editorSaved > 0 && saved != null) { settings.dropSourceWakeDraft(saved.id); close() }
    }
    members.forEach { member ->
        val source = state.sources.firstOrNull { it.id == member.id } ?: return@forEach
        androidx.compose.runtime.key(source.id) {
            val focus = remember { FocusRequester() }
            SettingsNavigationRow(stringResource(R.string.settings_wake_nas_details, source.name),
                modifier = Modifier.focusRequester(focus), onClick = { vm.resetEditor(); opener = focus; editor = source })
        }
    }
    editor?.let { source ->
        com.ambient.tv.ui.common.OperationFeedbackScope(vm.feedback, "editor:${source.id}")
        com.ambient.tv.ui.files.NetworkSourceDialog(source, state.saving, state.testing, state.editorFeedback, vm.wireGuardConfigured(),
            onDismiss = ::close, onTest = vm::testNetwork, onSave = vm::saveNetwork, networkOnly = true, keyChallenge = state.keyChallenge)
    }
}

/** The longest wait for a woken server: each extra wake cycle adds one 60 s window. */
@Composable
private fun WolRetrySetting(selected: Int, onSelect: (Int) -> Unit) {
    SettingsSelect(
        label = stringResource(R.string.settings_wol_wait_all),
        description = stringResource(R.string.settings_wol_wait_hint),
        options = com.ambient.tv.wol.WOL_RETRY_COUNTS.map { count ->
        SettingsSelectOption(
            text = stringResource(R.string.settings_wol_wait_value,
                (com.ambient.tv.wol.wakeBudgetMs(count, SERVICE_WAKE_WINDOW_MS) / 1000).toInt()),
            selected = selected == count,
            onClick = { onSelect(count) },
        )
    })
}

/** The wait after each wake burst of a service connect (see ServerConnectionManager). */
private const val SERVICE_WAKE_WINDOW_MS = 60_000L

/** Network icon beside clock and weather: always, only when something is off, or never. */
@Composable
private fun NetworkIconSetting(viewModel: SettingsViewModel) {
    val mode = com.ambient.tv.notifications.rememberNetworkIconMode()
    SettingsSelect(
        label = stringResource(R.string.settings_network_icon),
        description = stringResource(R.string.settings_network_icon_hint),
        options = com.ambient.tv.data.local.AppPreferences.NETWORK_ICON_MODES.map { option ->
            SettingsSelectOption(
                text = stringResource(when (option) {
                    com.ambient.tv.data.local.AppPreferences.NETWORK_ICON_ISSUES -> R.string.settings_network_icon_issues
                    com.ambient.tv.data.local.AppPreferences.NETWORK_ICON_OFF -> R.string.settings_network_icon_off
                    else -> R.string.settings_network_icon_always
                }),
                selected = mode == option,
                onClick = { viewModel.setNetworkIconMode(option) },
            )
        },
    )
}

/** One wake rule per server, written to every service on it. */
internal enum class ServerWakeRule { START, OPEN, MANUAL }

/** Mixed old per-service values read as the strongest rule any service had. */
internal fun serverWakeRule(group: WakeHostGroup, wakeOnOpen: Set<String>): ServerWakeRule = when {
    group.members.any { it.autoWake } -> ServerWakeRule.START
    group.members.any { it.kind.isMediaServer && it.kind.linkTarget in wakeOnOpen } -> ServerWakeRule.OPEN
    else -> ServerWakeRule.MANUAL
}
