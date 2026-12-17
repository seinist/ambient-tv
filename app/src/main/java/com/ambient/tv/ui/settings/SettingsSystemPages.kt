package com.ambient.tv.ui.settings

import com.ambient.tv.youtube.preferenceKey
import com.ambient.tv.ui.common.dialogFooterStart

import com.ambient.tv.ui.mobile.DeviceActionRow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import com.ambient.tv.R
import com.ambient.tv.data.local.HomeRowDefinition
import com.ambient.tv.data.local.SourceNextUpSettings
import com.ambient.tv.data.local.systemHomeRowTypes
import com.ambient.tv.domain.model.DiscoveredPlexServer
import com.ambient.tv.domain.model.EmbyServerProfile
import com.ambient.tv.domain.model.JellyfinServerProfile
import com.ambient.tv.domain.model.ServerProfile
import com.ambient.tv.ui.common.MediaSystem
import com.ambient.tv.ui.common.SettingsNavigationRow
import com.ambient.tv.ui.common.SettingsActionRow
import com.ambient.tv.ui.common.SettingsGroupHeader
import com.ambient.tv.ui.common.SettingsItemIcon
import com.ambient.tv.ui.common.SystemLogo
import com.ambient.tv.ui.common.librarySectionIcon
import com.ambient.tv.ui.common.liveTvMenuIcon
import com.ambient.tv.ui.common.spotifyMenuIcon
import com.ambient.tv.ui.common.youtubeFeedIcon
import com.ambient.tv.ui.common.TvActionButton
import com.ambient.tv.ui.common.SettingsSingleAction
import com.ambient.tv.ui.common.TvSettingRow
import com.ambient.tv.ui.common.TvTextField
import com.ambient.tv.ui.common.activateOnTvKey
import com.ambient.tv.ui.common.noSurfaceScale
import com.ambient.tv.ui.common.rememberPendingAction
import com.ambient.tv.ui.common.systemHomeRowTypeTitle
import com.ambient.tv.ui.common.systemName
import com.ambient.tv.ui.common.systemString
import com.ambient.tv.ui.common.transparentSurfaceColors
import com.ambient.tv.ui.player.ImageChoice
import com.ambient.tv.ui.player.ImageHint
import com.ambient.tv.vpn.WireGuardProfile
import com.ambient.tv.vpn.WireGuardRouteState
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import com.ambient.tv.ui.common.AppDialog
import com.ambient.tv.ui.common.TvChip
import com.ambient.tv.ui.theme.appControlSurface
import com.ambient.tv.util.runBestEffort
import kotlinx.coroutines.delay

/** System & account settings pages extracted from [SettingsScreen]. Shared chrome stays there. */
// Keep value-based password masking while the field uses the existing editing API.
@Suppress("DEPRECATION")
internal fun LazyListScope.settingsSystemCategoryItems(
    category: SettingsCategory,
    handheldUi: Boolean,
    uiState: SettingsUiState,
    viewModel: SettingsViewModel,
    focusContent: () -> Unit,
    requestExit: (() -> Unit) -> Unit,
    onOpenFiles: () -> Unit,
    onOpenDlna: () -> Unit,
    projectmAvailable: Boolean = com.ambient.tv.modules.SystemModuleAvailability.state(com.ambient.tv.modules.SystemModule.PROJECTM).usable,
    mpvAvailable: Boolean = com.ambient.tv.modules.SystemModuleAvailability.state(com.ambient.tv.modules.SystemModule.MPV).usable,
    vlcAvailable: Boolean = com.ambient.tv.modules.SystemModuleAvailability.state(com.ambient.tv.modules.SystemModule.VLC).usable,
) {
    when (category) {
        SettingsCategory.MOONLIGHT -> {
            item(key = "moonlight-settings") {
                com.ambient.tv.ui.moonlight.MoonlightSettingsSection(
                    nameField = { SystemNameField(MediaSystem.MOONLIGHT, uiState, viewModel) },
                )
            }
        }
        SettingsCategory.MY_MEDIA -> {
            item(key = "my-media-settings") {
                com.ambient.tv.ui.mymedia.MyMediaSettingsSection(
                    nameField = { SystemNameField(MediaSystem.MY_MEDIA, uiState, viewModel) },
                    // Same customization as the media servers: submenu entries and the overview's rows.
                    customization = { libraryRows ->
                        SettingsSubheader(stringResource(R.string.settings_system_library_display))
                        SystemCustomizationTabs(
                            showStartPageTab = true,
                            submenuContent = {
                                SettingsGroup(title = stringResource(R.string.settings_submenu_items), subtitle = stringResource(R.string.settings_submenu_items_hint), explains = true, collapsible = true) {
                                    libraryRows()
                                    SubmenuSettingsRow(MediaSystem.MY_MEDIA, uiState, viewModel::onSidebarSettingsShortcutChanged)
                                }
                            },
                            startPageContent = {
                                SystemHomeRowsGroup(HomeRowDefinition.SYSTEM_MY_MEDIA, uiState, viewModel::onSystemHomeRowChanged)
                            },
                        )
                    },
                )
            }
        }
        SettingsCategory.ROMM -> {
            item(key = "romm-settings") {
                com.ambient.tv.ui.romm.RommSettingsSection(
                    nameField = { SystemNameField(MediaSystem.ROMM, uiState, viewModel) },
                )
            }
        }
        SettingsCategory.DLNA -> {
            item { Text(stringResource(R.string.dlna_explanation), style = MaterialTheme.typography.bodyMedium) }
            item { SettingsNavigationRow(stringResource(R.string.dlna_servers), onClick = { requestExit(onOpenDlna) }) }
            if (!handheldUi) item { SettingsPageLink(SettingsCategory.RECEIVER, "dlna-receiver") }
        }
        SettingsCategory.FILES -> {
            item { TvSettingRow(stringResource(R.string.files_enabled), stringResource(R.string.files_enabled_hint), uiState.filesEnabled, viewModel::onFilesEnabledChanged) }
            if (uiState.filesEnabled) item { SystemNameField(MediaSystem.FILES, uiState, viewModel) }
            item(key = "files-sources-section") { SettingsSubheader(stringResource(R.string.settings_system_sources_network)) }
            item { SettingsNavigationRow(stringResource(R.string.files_manage), onClick = { requestExit { viewModel.enableFilesForManagement(); onOpenFiles() } }) }
            item { SettingsPageLink(SettingsCategory.WAKE, "files-network", R.string.settings_network_link) }
            item { Text(stringResource(R.string.files_backup_hint), style = MaterialTheme.typography.bodySmall) }
            if (uiState.filesEnabled) item {
                SettingsGroup(title = stringResource(R.string.settings_submenu_items), subtitle = stringResource(R.string.settings_submenu_items_hint), explains = true, collapsible = true) {
                    SubmenuSettingsRow(MediaSystem.FILES, uiState, viewModel::onSidebarSettingsShortcutChanged)
                }
            }
        }
        SettingsCategory.WIREGUARD -> {
            item(key = "wireguard-tunnel-section") {
                SettingsSubheader(stringResource(if (uiState.wireGuardSummary.isBlank()) R.string.settings_system_tunnel_import else R.string.settings_system_tunnel_status))
            }
            item(key = "wireguard-tunnel") { WireGuardRouteSection(uiState, viewModel) }
            wireGuardSystemItems(uiState, viewModel)
        }
        SettingsCategory.PLEX -> {
            item { TvSettingRow(systemString(MediaSystem.PLEX, R.string.settings_plex_enable), systemString(MediaSystem.PLEX, R.string.settings_plex_enable_hint), uiState.plexEnabled, viewModel::onPlexEnabledChanged) }
            if (uiState.plexEnabled) {
                item { SystemNameField(MediaSystem.PLEX, uiState, viewModel) }
                item(key = "plex-connection-section") { SettingsSubheader(stringResource(R.string.settings_system_server_account)) }
                if (uiState.savedServers.isNotEmpty()) {
                    item { ConnectionListCaption(stringResource(R.string.settings_saved_servers)) }
                    items(uiState.savedServers, key = { it.id }) { server ->
                        SavedServerRow(
                            server = server,
                            active = server.id == uiState.activeServerId,
                            onSelect = { viewModel.selectSavedServer(server) },
                            onRemove = {
                                // Move focus to a stable target before this keyed row disappears.
                                focusContent()
                                viewModel.removeSavedServer(server)
                            },
                        )
                    }
                }
                // Not signed in: one entry opens the stepped connect dialog. Signed in: the full form
                // (address, discovery, sign-out) as before.
                item(key = "plex-connect") { MediaServerConnectEntry("plex", uiState, viewModel) }
                if (uiState.plexSignedIn || uiState.savedServers.isNotEmpty()) {
                    item {
                        SettingsSingleAction(
                            text = stringResource(R.string.action_server_search),
                            onClick = viewModel::discoverServers,
                            loading = uiState.isDiscoveringServers,
                        )
                    }
                    if (uiState.discoveredServers.isNotEmpty()) {
                        item { ConnectionListCaption(stringResource(R.string.settings_discovered_servers)) }
                        itemsIndexed(uiState.discoveredServers, key = { _, it -> "${it.host}:${it.port}" }) { index, server ->
                            DiscoveredServerButton(
                                server = server,
                                onClick = { viewModel.selectDiscoveredServer(server) },
                                modifier = Modifier.focusFirstDiscovered(index, "plex", uiState, viewModel),
                            )
                        }
                    }
                    item(key = "plex-known-server") { KnownServerPicker(currentHost = uiState.host) { viewModel.useKnownServer("plex", it) } }
                    item {
                        SettingsGroup(title = stringResource(R.string.settings_manual_connection), card = true) {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                TvTextField(value = uiState.host, onValueChange = viewModel::onHostChanged, label = stringResource(R.string.settings_host_label), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next), modifier = Modifier.fillMaxWidth())
                                TvTextField(value = uiState.port, onValueChange = viewModel::onPortChanged, label = stringResource(R.string.settings_port_label), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next), modifier = Modifier.fillMaxWidth())
                                TvTextField(value = uiState.token, onValueChange = viewModel::onTokenChanged, label = stringResource(R.string.settings_token_label), visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next), modifier = Modifier.fillMaxWidth())
                            }
                        }
                    }
                    item {
                        SettingsGroup {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (uiState.isLinkingAccount) {
                                    Text(stringResource(R.string.settings_link_instructions))
                                    uiState.linkCode?.let { Text(it, style = MaterialTheme.typography.headlineMedium) }
                                        ?: CircularProgressIndicator(modifier = Modifier.size(24.dp))
                                    val qrUrl = uiState.linkQrUrl
                                    val linkCode = uiState.linkCode
                                    if (!qrUrl.isNullOrBlank() && !linkCode.isNullOrBlank()) {
                                        var dismissedQr by remember(qrUrl) { mutableStateOf(false) }
                                        if (!dismissedQr) {
                                            com.ambient.tv.ui.common.QrCodeDialog(
                                                title = stringResource(R.string.action_sign_in),
                                                hint = stringResource(R.string.settings_link_instructions),
                                                payload = qrUrl,
                                                code = linkCode,
                                                onDismiss = { dismissedQr = true },
                                                footer = {
                                                    TvActionButton(
                                                        text = stringResource(R.string.action_close),
                                                        onClick = { dismissedQr = true },
                                                    )
                                                },
                                            )
                                        }
                                    }
                                }
                                // Keep this action in the same composition slot when linking starts or
                                // stops. Replacing the entire subtree discarded DPAD focus.
                                SettingsSingleAction(
                                    text = stringResource(
                                        when {
                                            uiState.isLinkingAccount -> R.string.settings_link_cancel
                                            uiState.plexSignedIn -> R.string.action_sign_out
                                            else -> R.string.action_sign_in
                                        },
                                    ),
                                    onClick = when {
                                        uiState.isLinkingAccount -> viewModel::cancelAccountLinking
                                        uiState.plexSignedIn -> viewModel::signOutPlex
                                        else -> viewModel::startAccountLinking
                                    },
                                )
                            }
                        }
                    }
                }
                item(key = "plex-network-section") { SettingsSubheader(stringResource(R.string.settings_system_connection_start)) }
                item { TvSettingRow(stringResource(R.string.settings_plex_https), stringResource(R.string.settings_plex_https_hint), uiState.plexUseHttps, viewModel::onPlexHttpsChanged) }
                item { SettingsPageLink(SettingsCategory.WAKE, "plex-network", R.string.settings_network_link) }
                item { TvSettingRow(stringResource(R.string.settings_choose_server_startup), stringResource(R.string.settings_choose_server_startup_hint), uiState.chooseServerOnStartup, viewModel::onChooseServerOnStartupToggled) }
                uiState.plexDirectSuggestion?.let { suggestion ->
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = stringResource(R.string.settings_plex_direct_hint, suggestion.substringBeforeLast(':')),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            SettingsActionRow {
                                TvActionButton(text = stringResource(R.string.settings_plex_direct_use), onClick = viewModel::usePlexDirectSuggestion)
                                TvActionButton(text = stringResource(R.string.files_cancel), onClick = viewModel::dismissPlexDirectSuggestion)
                            }
                        }
                    }
                }
                item { TvSettingRow(stringResource(R.string.settings_local_only), stringResource(R.string.settings_local_only_hint), uiState.localNetworkOnly, viewModel::onLocalNetworkOnlyToggled) }
                if (!uiState.localNetworkOnly) {
                    item {
                        // A remote server without HTTPS is the case that actually leaks the token.
                        val remoteCleartext = !uiState.plexUseHttps && uiState.host.isNotBlank() &&
                            !com.ambient.tv.network.isHomeNetworkHost(uiState.host)
                        Text(
                            text = stringResource(
                                if (remoteCleartext) R.string.settings_plex_cleartext_remote_warning
                                else R.string.settings_local_only_cleartext_warning,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
                item(key = "plex-library-section") { SettingsSubheader(stringResource(R.string.settings_system_library_display)) }
                item {
                    SettingsSelect(
                        label = stringResource(R.string.settings_plex_refresh_interval),
                        description = systemString(MediaSystem.PLEX, R.string.settings_plex_refresh_hint),
                        options = listOf(0, 30, 60, 120).map { seconds ->
                            SettingsSelectOption(
                                text = if (seconds == 0) stringResource(R.string.settings_refresh_off) else stringResource(R.string.settings_refresh_seconds, seconds),
                                selected = uiState.plexAutoRefreshIntervalSeconds == seconds,
                                onClick = { viewModel.onPlexAutoRefreshIntervalChanged(seconds) },
                            )
                        },
                    )
                }
                item(key = "plex:customization") {
                    SystemCustomizationTabs(
                        showStartPageTab = uiState.plexConfigured,
                        submenuContent = {
                            SettingsGroup(title = stringResource(R.string.settings_submenu_items), subtitle = stringResource(R.string.settings_submenu_items_hint), explains = true, collapsible = true) {
                                uiState.plexLibrarySections.forEach { section ->
                                    TvSettingRow(
                                        title = section.title,
                                        checked = section.key !in uiState.plexHiddenSectionKeys,
                                        onCheckedChange = { visible -> viewModel.onPlexSectionVisibilityChanged(section.key, visible) },
                                        leadingContent = { SettingsItemIcon(librarySectionIcon(section.type)) },
                                    )
                                }
                                SubmenuSettingsRow(MediaSystem.PLEX, uiState, viewModel::onSidebarSettingsShortcutChanged)
                            }
                        },
                        startPageContent = {
                            SystemHomeRowsGroup(HomeRowDefinition.SYSTEM_PLEX, uiState, viewModel::onSystemHomeRowChanged)
                        },
                    )
                }
                item { TvSettingRow(stringResource(R.string.settings_theme_music), stringResource(R.string.settings_theme_music_hint), uiState.plexThemeMusicEnabled, viewModel::onPlexThemeMusicToggled) }
            }
        }

        SettingsCategory.JELLYFIN -> {
            item { TvSettingRow(systemString(MediaSystem.JELLYFIN, R.string.settings_jellyfin_enable), systemString(MediaSystem.JELLYFIN, R.string.settings_jellyfin_enable_hint), uiState.jellyfinEnabled, viewModel::onJellyfinEnabledChanged) }
            if (uiState.jellyfinEnabled) {
                item { SystemNameField(MediaSystem.JELLYFIN, uiState, viewModel) }
                item(key = "jellyfin-connection-section") { SettingsSubheader(stringResource(R.string.settings_system_server_account)) }
                if (uiState.savedJellyfinServers.isNotEmpty()) {
                    item { ConnectionListCaption(stringResource(R.string.settings_saved_servers)) }
                    items(uiState.savedJellyfinServers, key = { "jellyfin-${it.id}" }) { server ->
                        SavedJellyfinServerRow(
                            server = server,
                            active = server.id == uiState.activeJellyfinServerId,
                            onSelect = { viewModel.selectJellyfinServer(server) },
                            onRemove = {
                                focusContent()
                                viewModel.removeJellyfinServer(server)
                            },
                        )
                    }
                }
                if (uiState.jellyfinConfigured) {
                    item { Text(stringResource(R.string.settings_jellyfin_configured, uiState.jellyfinUsername), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
                // Not signed in: one entry opens the stepped connect dialog. Signed in: the full form
                // (address, discovery, sign-out, reconnect) as before.
                item(key = "jellyfin-connect") { MediaServerConnectEntry("jellyfin", uiState, viewModel) }
                if (uiState.jellyfinConfigured) {
                    item {
                        SettingsSingleAction(
                            text = stringResource(R.string.action_server_search),
                            onClick = viewModel::discoverJellyfinServers,
                            loading = uiState.isDiscoveringJellyfin,
                        )
                    }
                    if (uiState.discoveredJellyfinServers.isNotEmpty()) {
                        item { ConnectionListCaption(stringResource(R.string.settings_discovered_servers)) }
                        itemsIndexed(uiState.discoveredJellyfinServers, key = { _, it -> "discovered-jellyfin-${it.serverId ?: "${it.host}:${it.port}"}" }) { index, server ->
                            ServerSurface(
                                title = server.name,
                                subtitle = "${if (server.useHttps) "https" else "http"}://${server.host}:${server.port}${server.basePath}",
                                onClick = { viewModel.selectDiscoveredJellyfinServer(server) },
                                modifier = Modifier.fillMaxWidth().focusFirstDiscovered(index, "jellyfin", uiState, viewModel),
                            )
                        }
                    }
                    item(key = "jellyfin-known-server") { KnownServerPicker(currentHost = uiState.jellyfinHost) { viewModel.useKnownServer("jellyfin", it) } }
                    item {
                        SettingsGroup(title = stringResource(R.string.settings_manual_connection), card = true) {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                TvTextField(value = uiState.jellyfinHost, onValueChange = viewModel::onJellyfinHostChanged, label = stringResource(R.string.settings_host_label), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next), modifier = Modifier.fillMaxWidth())
                                TvTextField(value = uiState.jellyfinPort, onValueChange = viewModel::onJellyfinPortChanged, label = stringResource(R.string.settings_port_label), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next), modifier = Modifier.fillMaxWidth())
                                TvTextField(value = uiState.jellyfinBasePath, onValueChange = viewModel::onJellyfinBasePathChanged, label = stringResource(R.string.settings_jellyfin_base_path), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next), modifier = Modifier.fillMaxWidth())
                                TvSettingRow(stringResource(R.string.settings_jellyfin_https), stringResource(R.string.settings_jellyfin_https_hint), uiState.jellyfinUseHttps, viewModel::onJellyfinHttpsChanged)
                                TvTextField(value = uiState.jellyfinUsername, onValueChange = viewModel::onJellyfinUsernameChanged, label = stringResource(R.string.settings_jellyfin_username), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next), modifier = Modifier.fillMaxWidth())
                                TvTextField(value = uiState.jellyfinPassword, onValueChange = viewModel::onJellyfinPasswordChanged, label = stringResource(R.string.settings_jellyfin_password), visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), modifier = Modifier.fillMaxWidth())
                            }
                        }
                    }
                    item(key = "jellyfin-sign-in") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SettingsActionRow {
                                TvActionButton(
                                    text = when {
                                        uiState.jellyfinAuth.busy && uiState.jellyfinAuth.code == null -> stringResource(R.string.action_signing_in)
                                        uiState.jellyfinConfigured -> stringResource(R.string.action_sign_out)
                                        else -> stringResource(R.string.action_sign_in)
                                    },
                                    onClick = if (uiState.jellyfinConfigured) viewModel::signOutJellyfin else viewModel::signInJellyfin,
                                    enabled = uiState.jellyfinAuth.code == null,
                                    loading = uiState.jellyfinAuth.busy && uiState.jellyfinAuth.code == null,
                                )
                                if (!uiState.jellyfinConfigured) {
                                    TvActionButton(
                                        text = if (uiState.jellyfinAuth.code != null) {
                                            stringResource(R.string.settings_link_cancel)
                                        } else {
                                            stringResource(R.string.settings_jellyfin_quick_connect)
                                        },
                                        onClick = if (uiState.jellyfinAuth.code != null) {
                                            viewModel::cancelJellyfinQuickConnect
                                        } else {
                                            viewModel::startJellyfinQuickConnect
                                        },
                                        loading = uiState.jellyfinAuth.busy && uiState.jellyfinAuth.code == null,
                                    )
                                }
                            }
                            uiState.jellyfinAuth.code?.let { code ->
                                AppDialog(
                                    onDismiss = viewModel::cancelJellyfinQuickConnect,
                                    title = stringResource(R.string.settings_jellyfin_quick_connect),
                                    footer = {
                                        TvActionButton(
                                            text = stringResource(R.string.settings_link_cancel),
                                            onClick = viewModel::cancelJellyfinQuickConnect,
                                            modifier = Modifier.dialogFooterStart(),
                                        )
                                    },
                                ) {
                                    Text(
                                        stringResource(R.string.settings_jellyfin_quick_connect_hint),
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                    Text(
                                        code,
                                        style = MaterialTheme.typography.displaySmall,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                        }
                    }
                }
                item { SettingsPageLink(SettingsCategory.WAKE, "jellyfin-network", R.string.settings_network_link) }
                item(key = "jellyfin-library-section") { SettingsSubheader(stringResource(R.string.settings_system_library_display)) }
                item(key = "jellyfin:customization") {
                    SystemCustomizationTabs(
                        showStartPageTab = uiState.jellyfinConfigured,
                        submenuContent = {
                            SettingsGroup(title = stringResource(R.string.settings_submenu_items), subtitle = stringResource(R.string.settings_submenu_items_hint), explains = true, collapsible = true) {
                                uiState.jellyfinLibrarySections.forEach { section ->
                                    TvSettingRow(
                                        title = section.title,
                                        checked = section.key !in uiState.jellyfinHiddenSectionKeys,
                                        onCheckedChange = { visible -> viewModel.onJellyfinSectionVisibilityChanged(section.key, visible) },
                                        leadingContent = { SettingsItemIcon(librarySectionIcon(section.type)) },
                                    )
                                }
                                SubmenuSettingsRow(MediaSystem.JELLYFIN, uiState, viewModel::onSidebarSettingsShortcutChanged)
                            }
                        },
                        startPageContent = {
                            SystemHomeRowsGroup(HomeRowDefinition.SYSTEM_JELLYFIN, uiState, viewModel::onSystemHomeRowChanged)
                        },
                    )
                }
                item { TvSettingRow(stringResource(R.string.settings_theme_music), stringResource(R.string.settings_theme_music_hint), uiState.jellyfinThemeMusicEnabled, viewModel::onJellyfinThemeMusicToggled) }
            }
        }

        SettingsCategory.EMBY -> {
            item { TvSettingRow(systemString(MediaSystem.EMBY, R.string.settings_emby_enable), systemString(MediaSystem.EMBY, R.string.settings_emby_enable_hint), uiState.embyEnabled, viewModel::onEmbyEnabledChanged) }
            if (uiState.embyEnabled) {
                item { SystemNameField(MediaSystem.EMBY, uiState, viewModel) }
                item(key = "emby-connection-section") { SettingsSubheader(stringResource(R.string.settings_system_server_account)) }
                if (uiState.savedEmbyServers.isNotEmpty()) {
                    item { ConnectionListCaption(stringResource(R.string.settings_saved_servers)) }
                    items(uiState.savedEmbyServers, key = { "emby-${it.id}" }) { server ->
                        SavedEmbyServerRow(
                            server = server,
                            active = server.id == uiState.activeEmbyServerId,
                            onSelect = { viewModel.selectEmbyServer(server) },
                            onRemove = {
                                focusContent()
                                viewModel.removeEmbyServer(server)
                            },
                        )
                    }
                }
                if (uiState.embyConfigured) {
                    item { Text(stringResource(R.string.settings_emby_configured, uiState.embyUsername), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
                // Not signed in: one entry opens the stepped connect dialog. Signed in: the full form
                // (address, discovery, sign-out, reconnect) as before.
                item(key = "emby-connect") { MediaServerConnectEntry("emby", uiState, viewModel) }
                if (uiState.embyConfigured) {
                    item {
                        SettingsSingleAction(
                            text = stringResource(R.string.action_server_search),
                            onClick = viewModel::discoverEmbyServers,
                            loading = uiState.isDiscoveringEmby,
                        )
                    }
                    if (uiState.discoveredEmbyServers.isNotEmpty()) {
                        item { ConnectionListCaption(stringResource(R.string.settings_discovered_servers)) }
                        itemsIndexed(uiState.discoveredEmbyServers, key = { _, it -> "discovered-emby-${it.serverId ?: "${it.host}:${it.port}"}" }) { index, server ->
                            ServerSurface(
                                title = server.name,
                                subtitle = "${if (server.useHttps) "https" else "http"}://${server.host}:${server.port}${server.basePath}",
                                onClick = { viewModel.selectDiscoveredEmbyServer(server) },
                                modifier = Modifier.fillMaxWidth().focusFirstDiscovered(index, "emby", uiState, viewModel),
                            )
                        }
                    }
                    item(key = "emby-known-server") { KnownServerPicker(currentHost = uiState.embyHost) { viewModel.useKnownServer("emby", it) } }
                    item {
                        SettingsGroup(title = stringResource(R.string.settings_manual_connection), card = true) {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                TvTextField(value = uiState.embyHost, onValueChange = viewModel::onEmbyHostChanged, label = stringResource(R.string.settings_host_label), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next), modifier = Modifier.fillMaxWidth())
                                TvTextField(value = uiState.embyPort, onValueChange = viewModel::onEmbyPortChanged, label = stringResource(R.string.settings_port_label), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next), modifier = Modifier.fillMaxWidth())
                                TvTextField(value = uiState.embyBasePath, onValueChange = viewModel::onEmbyBasePathChanged, label = stringResource(R.string.settings_emby_base_path), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next), modifier = Modifier.fillMaxWidth())
                                TvSettingRow(stringResource(R.string.settings_emby_https), stringResource(R.string.settings_emby_https_hint), uiState.embyUseHttps, viewModel::onEmbyHttpsChanged)
                                TvTextField(value = uiState.embyUsername, onValueChange = viewModel::onEmbyUsernameChanged, label = stringResource(R.string.settings_emby_username), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next), modifier = Modifier.fillMaxWidth())
                                TvTextField(value = uiState.embyPassword, onValueChange = viewModel::onEmbyPasswordChanged, label = stringResource(R.string.settings_emby_password), visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), modifier = Modifier.fillMaxWidth())
                            }
                        }
                    }
                    item(key = "emby-sign-in") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            SettingsActionRow {
                                TvActionButton(
                                    text = when {
                                        uiState.embyAuth.busy && uiState.embyAuth.code == null -> stringResource(R.string.action_signing_in)
                                        uiState.embyConfigured -> stringResource(R.string.action_sign_out)
                                        else -> stringResource(R.string.action_sign_in)
                                    },
                                    onClick = if (uiState.embyConfigured) viewModel::signOutEmby else viewModel::signInEmby,
                                    enabled = uiState.embyAuth.code == null,
                                    loading = uiState.embyAuth.busy && uiState.embyAuth.code == null,
                                )
                                if (!uiState.embyConfigured) {
                                    TvActionButton(
                                        text = if (uiState.embyAuth.code != null) {
                                            stringResource(R.string.settings_link_cancel)
                                        } else {
                                            stringResource(R.string.settings_emby_connect_pin)
                                        },
                                        onClick = if (uiState.embyAuth.code != null) {
                                            viewModel::cancelEmbyConnect
                                        } else {
                                            viewModel::startEmbyConnect
                                        },
                                        loading = uiState.embyAuth.busy && uiState.embyAuth.code == null,
                                    )
                                }
                            }
                            uiState.embyAuth.code?.let { code ->
                                com.ambient.tv.ui.common.QrCodeDialog(
                                    title = stringResource(R.string.settings_emby_connect_pin),
                                    hint = stringResource(R.string.settings_emby_connect_pin_hint),
                                    payload = "https://emby.media/pin",
                                    code = code,
                                    onDismiss = viewModel::cancelEmbyConnect,
                                    footer = {
                                        TvActionButton(
                                            text = stringResource(R.string.settings_link_cancel),
                                            onClick = viewModel::cancelEmbyConnect,
                                            modifier = Modifier.dialogFooterStart(),
                                        )
                                    },
                                )
                            }
                        }
                    }
                }
                item { SettingsPageLink(SettingsCategory.WAKE, "emby-network", R.string.settings_network_link) }
                item(key = "emby-library-section") { SettingsSubheader(stringResource(R.string.settings_system_library_display)) }
                item(key = "emby:customization") {
                    SystemCustomizationTabs(
                        showStartPageTab = uiState.embyConfigured,
                        submenuContent = {
                            SettingsGroup(title = stringResource(R.string.settings_submenu_items), subtitle = stringResource(R.string.settings_submenu_items_hint), explains = true, collapsible = true) {
                                uiState.embyLibrarySections.forEach { section ->
                                    TvSettingRow(
                                        title = section.title,
                                        checked = section.key !in uiState.embyHiddenSectionKeys,
                                        onCheckedChange = { visible -> viewModel.onEmbySectionVisibilityChanged(section.key, visible) },
                                        leadingContent = { SettingsItemIcon(librarySectionIcon(section.type)) },
                                    )
                                }
                                SubmenuSettingsRow(MediaSystem.EMBY, uiState, viewModel::onSidebarSettingsShortcutChanged)
                            }
                        },
                        startPageContent = {
                            SystemHomeRowsGroup(HomeRowDefinition.SYSTEM_EMBY, uiState, viewModel::onSystemHomeRowChanged)
                        },
                    )
                }
                item { TvSettingRow(stringResource(R.string.settings_theme_music), stringResource(R.string.settings_theme_music_hint), uiState.embyThemeMusicEnabled, viewModel::onEmbyThemeMusicToggled) }
            }
        }

        SettingsCategory.TVHEADEND -> {
            item { TvSettingRow(systemString(MediaSystem.TVHEADEND, R.string.settings_tvh_enable), stringResource(R.string.settings_tvh_enable_hint), uiState.tvheadendEnabled, viewModel::onTvheadendEnabledChanged) }
            if (uiState.tvheadendEnabled) {
                item { SystemNameField(MediaSystem.TVHEADEND, uiState, viewModel) }
                item(key = "tvheadend-connection-section") { SettingsSubheader(stringResource(R.string.settings_system_server_access)) }
                item(key = "tvheadend-known-server") { KnownServerPicker(currentHost = uiState.tvheadendHost) { viewModel.useKnownServer("tvheadend", it) } }
                item {
                    SettingsGroup(card = true) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            TvTextField(value = uiState.tvheadendHost, onValueChange = viewModel::onTvheadendHostChanged, label = stringResource(R.string.settings_tvh_host), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next), modifier = Modifier.fillMaxWidth())
                            TvTextField(value = uiState.tvheadendPort, onValueChange = viewModel::onTvheadendPortChanged, label = stringResource(R.string.settings_tvh_port), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next), modifier = Modifier.fillMaxWidth())
                            TvTextField(value = uiState.tvheadendHtspPort, onValueChange = viewModel::onTvheadendHtspPortChanged, label = stringResource(R.string.settings_tvh_htsp_port), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next), modifier = Modifier.fillMaxWidth())
                            TvTextField(value = uiState.tvheadendUsername, onValueChange = viewModel::onTvheadendUsernameChanged, label = stringResource(R.string.settings_tvh_username), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next), modifier = Modifier.fillMaxWidth())
                            TvTextField(value = uiState.tvheadendPassword, onValueChange = viewModel::onTvheadendPasswordChanged, label = stringResource(R.string.settings_tvh_password), visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), modifier = Modifier.fillMaxWidth())
                            TvSettingRow(stringResource(R.string.settings_tvh_https), stringResource(R.string.settings_tvh_https_hint), uiState.tvheadendUseHttps, viewModel::onTvheadendHttpsChanged)
                        }
                    }
                }
                item { SettingsPageLink(SettingsCategory.WAKE, "tvheadend-network", R.string.settings_network_link) }
                item { Text(stringResource(R.string.settings_tvh_permissions_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                item(key = "tvheadend-menu-section") { SettingsSubheader(stringResource(R.string.settings_system_menu_home)) }
                item {
                    SettingsGroup(title = stringResource(R.string.settings_submenu_items), subtitle = stringResource(R.string.settings_submenu_items_hint), explains = true, collapsible = true) {
                        listOf(
                            "live" to stringResource(R.string.tvh_live),
                            "guide" to stringResource(R.string.tvh_guide),
                            "recordings" to stringResource(R.string.tvh_recordings),
                            "timers" to stringResource(R.string.tvh_timers),
                            "hbbtv" to stringResource(R.string.guide_hbbtv),
                        ).forEach { (key, label) ->
                            TvSettingRow(title = label, checked = key in uiState.tvheadendSubmenuKeys,
                                onCheckedChange = { enabled -> viewModel.onTvheadendSubmenuChanged(key, enabled) },
                                leadingContent = { SettingsItemIcon(liveTvMenuIcon(key)) })
                        }
                        SubmenuSettingsRow(MediaSystem.TVHEADEND, uiState, viewModel::onSidebarSettingsShortcutChanged)
                    }
                }
                item { TvSettingRow(stringResource(R.string.settings_tvh_home), stringResource(R.string.settings_tvh_home_hint), uiState.tvheadendShowOnHome, viewModel::onTvheadendShowOnHomeChanged) }
                item(key = "tvheadend-playback-section") { SettingsSubheader(stringResource(R.string.settings_system_live_playback)) }
                item {
                    TvTextField(value = uiState.tvheadendStreamProfile, onValueChange = viewModel::onTvheadendStreamProfileChanged, label = stringResource(R.string.settings_tvh_stream_profile), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), modifier = Modifier.fillMaxWidth())
                }
                item {
                    SettingsSelect(
                        label = systemString(MediaSystem.TVHEADEND, R.string.settings_tvh_playback_backend),
                        description = stringResource(R.string.settings_tvh_playback_backend_hint),
                        options = listOf("media3", "vlc", "mpv").filter { (it != "mpv" || mpvAvailable) && (it != "vlc" || vlcAvailable) }.map { backend ->
                            val mpvUnavailable = false
                            SettingsSelectOption(
                                text = when (backend) {
                                    "media3" -> stringResource(R.string.player_backend_media3)
                                    "vlc" -> stringResource(R.string.player_backend_vlc)
                                    "mpv" -> stringResource(R.string.player_backend_mpv)
                                    else -> stringResource(R.string.player_backend_auto)
                                },
                                selected = uiState.tvheadendPlaybackBackendKey == backend,
                                onClick = { if (!mpvUnavailable) viewModel.onTvheadendPlaybackBackendChanged(backend) },
                                enabled = !mpvUnavailable,
                            )
                        },
                    )
                }
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (uiState.tvheadendPlaybackBackendKey !in setOf("mpv", "vlc") ||
                            (uiState.tvheadendPlaybackBackendKey == "mpv" && !mpvAvailable) ||
                            (uiState.tvheadendPlaybackBackendKey == "vlc" && !vlcAvailable)) {
                            ConnectionListCaption(stringResource(R.string.tvh_deinterlace_state))
                            ImageHint(stringResource(R.string.tvh_deinterlace_media3_hint))
                        } else {
                            ImageChoice(R.string.tvh_deinterlace_state, uiState.tvheadendDeinterlaceModeKey, listOf(
                                "off" to stringResource(R.string.player_off), "auto" to stringResource(R.string.tvh_deinterlace_auto), "on" to stringResource(R.string.player_on),
                            ), changed = viewModel::onTvheadendDeinterlaceModeChanged)
                            com.ambient.tv.ui.player.DeinterlaceMethodChoice(
                                backend = uiState.tvheadendPlaybackBackendKey,
                                key = if (uiState.tvheadendPlaybackBackendKey == "mpv") uiState.tvheadendMpvDeinterlaceFilterKey else uiState.tvheadendDeinterlaceFilterKey,
                                onSelected = viewModel::onTvheadendDeinterlaceFilterChanged,
                            )
                        }
                    }
                }
                item { SettingsPageLink(SettingsCategory.LIVE_TV, "tvheadend-live-tv") }
                item { SettingsPageLink(SettingsCategory.IMAGE, "tvh-gpu-output", R.string.settings_gpu_output_link) }
            }
        }

        SettingsCategory.TELEGRAM -> {
            item {
                TvSettingRow(
                    systemString(MediaSystem.TELEGRAM, R.string.settings_telegram_enable),
                    stringResource(R.string.settings_page_telegram_hint),
                    uiState.telegramEnabled,
                    viewModel::onTelegramEnabledChanged,
                )
            }
            // Same account-setup header hierarchy as Spotify. Credentials can be entered
            // before enabling the source; account sign-in still requires the opt-in backend.
            item(key = "telegram-account-section") {
                SettingsSubheader(stringResource(R.string.settings_system_account_setup))
            }
            item(key = "telegram-account") {
                MonogramAccountSettings(allowSignIn = uiState.telegramEnabled)
            }
            if (uiState.telegramEnabled) {
                item { SystemNameField(MediaSystem.TELEGRAM, uiState, viewModel) }
                item(key = "telegram-next-up") {
                    SettingsGroup(title = stringResource(R.string.settings_section_general_next_title)) {
                        val options = uiState.nextUp.monogram
                        SourceNextUpRows(
                            options = options.presentation,
                            autoplay = options.autoplay,
                            stillWatching = options.stillWatchingEvery,
                            onOptionsChanged = { viewModel.onMonogramNextUpChanged(options.copy(presentation = it)) },
                            onAutoplayChanged = { viewModel.onMonogramNextUpChanged(options.copy(autoplay = it)) },
                            onStillWatchingChanged = { viewModel.onMonogramNextUpChanged(options.copy(stillWatchingEvery = it)) },
                        )
                    }
                }
                item(key = "telegram-submenu") {
                    SettingsGroup(title = stringResource(R.string.settings_submenu_items),
                        subtitle = stringResource(R.string.settings_submenu_items_hint), explains = true, collapsible = true) {
                        listOf(
                            "recent" to R.string.telegram_recent,
                            "channels" to R.string.telegram_channels,
                            "videos" to R.string.telegram_videos,
                            "youtube" to R.string.telegram_youtube,
                            "audio" to R.string.telegram_audio,
                        ).filter { (key, _) ->
                            // Offered only while SmartTube can play YouTube link posts.
                            key != "youtube" || (uiState.youtubeEnabled && uiState.youtubeAvailable)
                        }.forEach { (key, label) ->
                            TvSettingRow(title = stringResource(label),
                                checked = key in uiState.telegramSubmenuKeys,
                                onCheckedChange = { value -> viewModel.onTelegramSubmenuChanged(key, value) })
                        }
                        SubmenuSettingsRow(MediaSystem.TELEGRAM, uiState,
                            viewModel::onSidebarSettingsShortcutChanged)
                    }
                }
            }
        }

        SettingsCategory.X -> {
            item {
                TvSettingRow(
                    systemString(MediaSystem.X, R.string.settings_x_enable),
                    systemString(MediaSystem.X, R.string.settings_x_enable_hint),
                    uiState.xEnabled,
                    viewModel::onXEnabledChanged,
                )
            }
            item(key = "x-account-section") { SettingsSubheader(stringResource(R.string.settings_system_account_setup)) }
            item(key = "x-account") { XAccountSettings() }
            if (uiState.xEnabled) item { SystemNameField(MediaSystem.X, uiState, viewModel) }
        }

        SettingsCategory.RADIO -> {
            item {
                TvSettingRow(
                    systemString(MediaSystem.RADIO, R.string.settings_radio_enable),
                    systemString(MediaSystem.RADIO, R.string.settings_radio_enable_hint),
                    uiState.radioEnabled,
                    viewModel::onRadioEnabledChanged,
                )
            }
            if (uiState.radioEnabled) {
                item { SystemNameField(MediaSystem.RADIO, uiState, viewModel) }
                item(key = "radio-provider") {
                    Text(
                        stringResource(R.string.radio_provider_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                item(key = "radio-menu") {
                    SettingsGroup(
                        title = stringResource(R.string.settings_submenu_items),
                        subtitle = stringResource(R.string.settings_submenu_items_hint), explains = true,
                        collapsible = true,
                    ) {
                        listOf(
                            "popular" to stringResource(R.string.radio_popular),
                            "favorites" to stringResource(R.string.radio_favorites),
                            "recent" to stringResource(R.string.radio_recent),
                            "genres" to stringResource(R.string.radio_genres),
                            "countries" to stringResource(R.string.radio_countries),
                            "languages" to stringResource(R.string.radio_languages),
                        ).forEach { (key, label) ->
                            TvSettingRow(
                                title = label,
                                checked = key in uiState.radioSubmenuKeys,
                                onCheckedChange = { enabled -> viewModel.onRadioSubmenuChanged(key, enabled) },
                                leadingContent = { SettingsItemIcon(com.ambient.tv.ui.common.radioMenuIcon(key)) },
                            )
                        }
                        SubmenuSettingsRow(MediaSystem.RADIO, uiState, viewModel::onSidebarSettingsShortcutChanged)
                    }
                }
            }
        }

        SettingsCategory.SPOTIFY -> {
            item { TvSettingRow(systemString(MediaSystem.SPOTIFY, R.string.settings_spotify_enable), systemString(MediaSystem.SPOTIFY, R.string.settings_spotify_enable_hint), uiState.spotifyEnabled, viewModel::onSpotifyEnabledChanged) }

            if (uiState.spotifyEnabled) {
                item { SystemNameField(MediaSystem.SPOTIFY, uiState, viewModel) }
            }
            item(key = "spotify-account-section") { SettingsSubheader(stringResource(R.string.settings_system_account_setup)) }
            item(key = "spotify:account") {
                SettingsGroup(subtitle = stringResource(R.string.settings_spotify_web_subtitle), card = true) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            if (uiState.spotifyClientId.isNotBlank()) {
                                stringResource(R.string.settings_spotify_client_override_active)
                            } else {
                                stringResource(R.string.settings_spotify_client_missing_build)
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (uiState.spotifyClientId.isNotBlank()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                        )
                        Text(
                            when {
                                uiState.spotifyWebAuthorized -> stringResource(R.string.settings_spotify_status_signed_in, uiState.spotifyAccountName ?: "Spotify")
                                uiState.spotifyAuthBusy -> stringResource(R.string.settings_spotify_status_busy)
                                else -> stringResource(R.string.settings_spotify_status_signed_out)
                            },
                            color = if (uiState.spotifyWebAuthorized) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        // Required: no client ID is built in (see README "Spotify setup").
                        // Private builds carry their own keys; the inputs are then hidden.
                        if (com.ambient.tv.data.local.BuiltInKeys.spotifyClientId == null) {
                            TvTextField(
                                value = uiState.spotifyClientId,
                                onValueChange = viewModel::onSpotifyClientIdChanged,
                                label = stringResource(R.string.settings_spotify_client_id),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Text(stringResource(R.string.settings_spotify_client_override_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (com.ambient.tv.data.local.BuiltInKeys.fanartApiKey == null) {
                            TvTextField(
                                value = uiState.fanartApiKey,
                                onValueChange = viewModel::onFanartApiKeyChanged,
                                label = stringResource(R.string.settings_fanart_api_key),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Text(stringResource(R.string.settings_fanart_api_key_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text(stringResource(R.string.settings_spotify_redirect, com.ambient.tv.spotify.SpotifyAuthManager.REDIRECT_URI), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        com.ambient.tv.BuildConfig.SPOTIFY_QR_REDIRECT_URI.takeIf(String::isNotBlank)?.let { qrRedirect ->
                            Text(stringResource(R.string.settings_spotify_qr_redirect, qrRedirect), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        uiState.spotifyAuthError?.let { com.ambient.tv.ui.common.StatusLine(it, com.ambient.tv.ui.common.StatusTone.ERROR) }
                        SettingsActionRow {
                            TvActionButton(
                                text = if (uiState.spotifyWebAuthorized) stringResource(R.string.action_sign_out) else stringResource(R.string.action_sign_in),
                                onClick = if (uiState.spotifyWebAuthorized) viewModel::logoutSpotify else viewModel::loginSpotify,
                                loading = uiState.spotifyAuthBusy,
                            )
                        }
                    }
                }
            }
            item(key = "spotify-playback-section") { SettingsSubheader(stringResource(R.string.settings_system_device_playback)) }
            item { TvTextField(value = uiState.spotifyDeviceName, onValueChange = viewModel::onSpotifyDeviceNameChanged, label = stringResource(R.string.settings_spotify_device_name), modifier = Modifier.fillMaxWidth()) }
            item {
                if (!com.ambient.tv.ui.mobile.LocalHandheldUi.current) Text(
                    text = stringResource(R.string.settings_spotify_boot_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            item {
                SettingsSelect(
                    label = stringResource(R.string.settings_spotify_audio_quality),
                    description = stringResource(R.string.settings_spotify_audio_quality_subtitle),
                    options = listOf(96, 160, 320).map { bitrate ->
                        SettingsSelectOption(text = stringResource(R.string.unit_kbps, bitrate), selected = uiState.spotifyBitrateKbps == bitrate, onClick = { viewModel.onSpotifyBitrateChanged(bitrate) })
                    },
                )
            }
            item(key = "spotify-display-section") { SettingsSubheader(stringResource(R.string.settings_system_menu_display)) }
            if (uiState.spotifyEnabled) {
                item {
                    SettingsGroup(title = stringResource(R.string.settings_submenu_items), subtitle = stringResource(R.string.settings_submenu_items_hint), explains = true, collapsible = true) {
                        listOf(
                            "home" to stringResource(R.string.nav_spotify_home),
                            "liked" to stringResource(R.string.nav_spotify_liked),
                            "playlists" to stringResource(R.string.nav_spotify_playlists),
                            "albums" to stringResource(R.string.nav_spotify_albums),
                            "artists" to stringResource(R.string.nav_spotify_artists),
                            "now_playing" to stringResource(R.string.nav_spotify_now_playing),
                        ).forEach { (key, label) ->
                            TvSettingRow(title = label, checked = key in uiState.spotifySubmenuKeys,
                                onCheckedChange = { enabled -> viewModel.onSpotifySubmenuChanged(key, enabled) },
                                leadingContent = { SettingsItemIcon(spotifyMenuIcon(key)) })
                        }
                        SubmenuSettingsRow(MediaSystem.SPOTIFY, uiState, viewModel::onSidebarSettingsShortcutChanged)
                    }
                }
            }
            item {
                val shadertoyContext = androidx.compose.ui.platform.LocalContext.current
                val shadertoySupported = androidx.compose.runtime.remember { com.ambient.tv.ui.common.shadertoy.ShadertoyAvailability.isSupported(shadertoyContext) }
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SettingsSelect(
                        label = stringResource(R.string.settings_spotify_visualization),
                        description = stringResource(R.string.settings_spotify_visualization_subtitle),
                        options = listOf("cover", "spectrum", "projectm", com.ambient.tv.ui.common.shadertoy.SHADERTOY_MODE, "off").filter {
                            (it != "projectm" || projectmAvailable) && (it != com.ambient.tv.ui.common.shadertoy.SHADERTOY_MODE || shadertoySupported)
                        }.map { mode ->
                            val label = when (mode) {
                                "spectrum" -> stringResource(R.string.spotify_visual_spectrum)
                                "projectm" -> "projectM"
                                com.ambient.tv.ui.common.shadertoy.SHADERTOY_MODE -> stringResource(R.string.settings_audio_visualizer_shadertoy)
                                "off" -> stringResource(R.string.settings_spotify_visual_off)
                                else -> stringResource(R.string.settings_spotify_visual_cover)
                            }
                            SettingsSelectOption(
                                text = label,
                                selected = uiState.spotifyVisualizerModeKey == mode,
                                enabled = true,
                                onClick = { viewModel.onSpotifyVisualizerChanged(mode) },
                            )
                        },
                    )
                    if (projectmAvailable) {
                        Text(stringResource(R.string.settings_spotify_visualizer_link_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        SettingsPageLink(SettingsCategory.VISUALIZER, "spotify-visualizer")
                    }
                }
            }
            item { Text(stringResource(R.string.settings_spotify_native_note), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }

        SettingsCategory.YOUTUBE -> {
            item {
                TvSettingRow(
                    systemString(MediaSystem.YOUTUBE, R.string.settings_youtube_enable),
                    systemString(MediaSystem.YOUTUBE, R.string.settings_youtube_enable_hint),
                    uiState.youtubeEnabled,
                    viewModel::onYoutubeEnabledChanged,
                )
            }
            if (uiState.youtubeEnabled) item { SystemNameField(MediaSystem.YOUTUBE, uiState, viewModel) }
            if (uiState.youtubeEnabled) item(key = "youtube-programme-reminders") { ProgrammeReminderSettings(youtube = true) }
            item(key = "youtube-account-section") { SettingsSubheader(stringResource(R.string.settings_system_account_devices)) }
            item {
                SettingsGroup(
                    title = stringResource(R.string.setup_youtube_login),
                    subtitle = stringResource(R.string.settings_youtube_group_subtitle),
                ) {
                    // Successful sign-in used to replace the focused button with Text and leave
                    // Compose without a focus owner. Retain the action node in a disabled state.
                    SettingsSingleAction(
                        text = when {
                            uiState.youtubeSignedIn && uiState.youtubeAuthBusy -> stringResource(R.string.action_signing_out)
                            uiState.youtubeSignedIn -> stringResource(R.string.action_sign_out)
                            uiState.youtubeAuthBusy -> stringResource(R.string.action_signing_in)
                            else -> stringResource(R.string.action_sign_in)
                        },
                        onClick = if (uiState.youtubeSignedIn) viewModel::signOutYouTube else viewModel::requestYouTubeSignIn,
                        enabled = uiState.youtubeAvailable, loading = uiState.youtubeAuthBusy,
                    )
                    uiState.youtubeSignInCode?.let { code ->
                        // Keep the pending code visible after the modal is closed, but use the
                        // exact same QR/browser prompt as the SmartTube browse screen.
                        Text(
                            stringResource(
                                if (com.ambient.tv.ui.mobile.LocalHandheldUi.current) R.string.youtube_activate_handheld
                                else R.string.setup_youtube_code_instructions,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(code, style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.primary)
                        var dismissedQr by remember(code) { mutableStateOf(false) }
                        if (!dismissedQr) {
                            com.ambient.tv.ui.youtube.YouTubeSignInPrompt(
                                code = code,
                                onDismiss = { dismissedQr = true },
                            )
                        }
                    }
                    uiState.youtubeAuthErrorRes?.let { res ->
                        com.ambient.tv.ui.common.StatusLine(stringResource(res), com.ambient.tv.ui.common.StatusTone.ERROR)
                    }
                    uiState.youtubeAuthError?.let { error ->
                        com.ambient.tv.ui.common.StatusLine(error, com.ambient.tv.ui.common.StatusTone.ERROR)
                    }
                    if (!uiState.youtubeAvailable) {
                        com.ambient.tv.ui.common.StatusLine(stringResource(R.string.setup_youtube_unavailable), com.ambient.tv.ui.common.StatusTone.ERROR)
                    }
                }
            }
            if (!handheldUi && uiState.youtubeEnabled && uiState.youtubeAvailable) {
                item { YouTubeTvLinkSection(viewModel) }
            }
            if (uiState.youtubeEnabled) {
                item(key = "youtube-playback-section") { SettingsSubheader(stringResource(R.string.settings_system_playback)) }
                item(key = "youtube-playback-behaviour") {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        TvSettingRow(
                            title = stringResource(R.string.settings_youtube_sponsorblock_title),
                            body = stringResource(R.string.settings_youtube_sponsorblock_hint),
                            checked = uiState.youtubeSponsorBlockEnabled,
                            onCheckedChange = viewModel::onYoutubeSponsorBlockChanged,
                        )
                        if (uiState.youtubeSponsorBlockEnabled) SponsorBlockCategorySettings()
                        TvSettingRow(
                            title = stringResource(R.string.settings_youtube_subtitles),
                            body = stringResource(R.string.settings_youtube_subtitles_hint),
                            checked = uiState.youtubeSubtitlesEnabled,
                            onCheckedChange = viewModel::onYoutubeSubtitlesChanged,
                        )
                    }
                }
                item(key = "youtube-next-up") {
                    SettingsGroup(title = stringResource(R.string.settings_section_general_next_title)) {
                        SourceNextUpRows(
                            options = uiState.nextUp.smartTube,
                            autoplay = uiState.youtubeAutoplayNextEnabled,
                            stillWatching = uiState.nextUp.youtubeStillWatching,
                            onOptionsChanged = viewModel::onSmartTubeNextUpChanged,
                            onAutoplayChanged = viewModel::onYoutubeAutoplayNextChanged,
                            onStillWatchingChanged = viewModel::onYoutubeNextUpStillWatchingChanged,
                        )
                    }
                }
                item(key = "youtube-extra-settings") { YouTubeExtraSettings() }
                item(key = "youtube-menu-section") { SettingsSubheader(stringResource(R.string.settings_system_menu_start)) }
                item(key = "youtube-feeds") {
                    SettingsGroup(title = stringResource(R.string.settings_youtube_feeds), collapsible = true) {
                        val youtubeFeedLabels = listOf(
                            "home" to stringResource(R.string.nav_youtube_home),
                            "subscriptions" to stringResource(R.string.nav_youtube_subscriptions),
                            "channels" to stringResource(R.string.nav_youtube_channels),
                            "history" to stringResource(R.string.nav_youtube_history),
                            "playlists" to stringResource(R.string.nav_youtube_playlists),
                            "shorts" to stringResource(R.string.nav_youtube_shorts),
                            "music" to stringResource(R.string.nav_youtube_music),
                            "news" to stringResource(R.string.nav_youtube_news),
                            "gaming" to stringResource(R.string.nav_youtube_gaming),
                            "live" to stringResource(R.string.nav_youtube_live),
                            "kids" to stringResource(R.string.nav_youtube_kids),
                        )
                        youtubeFeedLabels.filter { (key, _) -> key in uiState.youtubeSupportedFeedKeys }.forEach { (key, label) ->
                            TvSettingRow(
                                title = label,
                                checked = key in uiState.youtubeFeedKeys,
                                onCheckedChange = { enabled -> viewModel.onYoutubeFeedChanged(key, enabled) },
                                leadingContent = { SettingsItemIcon(youtubeFeedIcon(key)) },
                            )
                        }
                        SettingsSelect(
                            label = stringResource(R.string.settings_youtube_start_feed),
                            options = youtubeFeedLabels
                                .filter { (key, _) -> key in uiState.youtubeFeedKeys && key in uiState.youtubeSupportedFeedKeys }
                                .map { (key, label) ->
                                    SettingsSelectOption(
                                        text = label,
                                        selected = uiState.youtubeStartFeedKey == key,
                                        onClick = { viewModel.onYoutubeStartFeedChanged(key) },
                                    )
                                },
                        )
                        SubmenuSettingsRow(MediaSystem.YOUTUBE, uiState, viewModel::onSidebarSettingsShortcutChanged)
                    }
                }
                item(key = "youtube-quality-section") { SettingsSubheader(stringResource(R.string.settings_system_video_quality)) }
                items(count = 5, key = { "youtube-quality-field-$it" }) { index ->
                    val profile = com.ambient.tv.youtube.youtubeDesiredQuality(uiState.youtubeVideoPreset)
                    val field = com.ambient.tv.ui.youtube.youtubeQualityFields(profile)[index]
                    SettingsSelect(
                        label = field.label,
                        description = if (index == 0) stringResource(R.string.youtube_quality_future_videos) else null,
                        options = field.options.map { (key, label) ->
                            SettingsSelectOption(
                                text = label,
                                selected = key == field.selected,
                                onClick = { viewModel.onYoutubeVideoPresetChanged(field.update(profile, key).preferenceKey()) },
                            )
                        },
                    )
                }
                item(key = "youtube-resolution") {
                    SettingsSelect(
                        label = stringResource(R.string.settings_youtube_max_resolution),
                        description = stringResource(R.string.settings_youtube_max_resolution_display_hint),
                        options = listOf(0, 720, 1080, 1440, 2160).map { height ->
                            SettingsSelectOption(
                                text = if (height == 0) stringResource(R.string.settings_youtube_max_resolution_display) else "${height}p",
                                selected = uiState.youtubeMaxVideoHeight == height,
                                onClick = { viewModel.onYoutubeMaxVideoHeightChanged(height) },
                            )
                        },
                    )
                }
                item(key = "youtube-network-section") { SettingsSubheader(stringResource(R.string.settings_system_network_buffer)) }
                item(key = "youtube-network-engine") {
                    SettingsSelect(
                        label = stringResource(R.string.settings_youtube_network_engine),
                        description = stringResource(R.string.settings_youtube_network_engine_hint),
                        options = com.ambient.tv.ui.player.MEDIA3_NETWORK_ENGINES.map { engine ->
                            SettingsSelectOption(
                                text = when (engine) {
                                    com.ambient.tv.ui.player.MEDIA3_NETWORK_CRONET -> stringResource(R.string.settings_youtube_network_engine_play)
                                    com.ambient.tv.ui.player.MEDIA3_NETWORK_DEFAULT -> stringResource(R.string.settings_youtube_network_engine_default)
                                    else -> stringResource(R.string.settings_youtube_network_engine_classic)
                                },
                                selected = uiState.youtubeNetworkEngine == engine,
                                onClick = { viewModel.onYoutubeNetworkEngineChanged(engine) },
                            )
                        },
                    )
                }
                item(key = "youtube-buffer") {
                    SettingsSelect(
                        label = stringResource(R.string.settings_youtube_buffer),
                        description = stringResource(R.string.settings_youtube_buffer_hint),
                        options = com.ambient.tv.ui.player.MEDIA3_BUFFER_KEYS.map { key ->
                            SettingsSelectOption(
                                text = stringResource(when (key) {
                                    "low" -> R.string.settings_youtube_buffer_low
                                    "high" -> R.string.settings_youtube_buffer_high
                                    else -> R.string.settings_youtube_buffer_medium
                                }),
                                selected = uiState.youtubeBufferKey == key,
                                onClick = { viewModel.onYoutubeBufferChanged(key) },
                            )
                        },
                    )
                }
            }
        }
        else -> Unit
    }
}



/** A list caption stays subordinate to the page's main section headers. */
@Composable
private fun ConnectionListCaption(title: String) {
    SettingsGroupHeader(title)
}

/** Renames a system throughout the app; an empty field restores the provider's own name. */
@Composable
internal fun SystemNameField(system: MediaSystem, uiState: SettingsUiState, viewModel: SettingsViewModel) {
    val provider = system.brand ?: stringResource(system.label)
    val hint = stringResource(R.string.settings_system_name_hint, provider)
    val current = uiState.systemNames[system.key].orEmpty()
    var editing by androidx.compose.runtime.saveable.rememberSaveable(system.key) { mutableStateOf(false) }
    // A row with the present name; the field only opens to change it.
    SettingsNavigationRow(
        title = stringResource(R.string.settings_system_name),
        value = current.ifBlank { provider },
        description = hint,
        onClick = { editing = true },
    )
    if (editing) {
        var draft by remember { mutableStateOf(current) }
        AppDialog(
            onDismiss = { editing = false },
            title = stringResource(R.string.settings_system_name),
            hint = hint,
            footer = {
                TvActionButton(stringResource(R.string.files_save), {
                    viewModel.onSystemNameChanged(system.key, draft.trim())
                    editing = false
                }, prominent = true)
                TvActionButton(stringResource(R.string.files_cancel), { editing = false }, modifier = Modifier.dialogFooterStart())
            },
        ) {
            TvTextField(
                value = draft,
                onValueChange = { draft = it },
                label = stringResource(R.string.settings_system_name_label, provider),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}


@Composable
internal fun WireGuardRouteSection(uiState: SettingsUiState, viewModel: SettingsViewModel) {
    var draft by remember { mutableStateOf("") }
    // Imported: drop the pasted text (it holds the private key) once the tunnel is stored.
    LaunchedEffect(uiState.wireGuardSummary) { if (uiState.wireGuardSummary.isNotBlank()) draft = "" }
    val importFocus = remember { FocusRequester() }
    val testFocus = remember { FocusRequester() }
    var previousImported by remember { mutableStateOf(uiState.wireGuardSummary.isNotBlank()) }
    LaunchedEffect(uiState.wireGuardSummary.isNotBlank()) {
        val imported = uiState.wireGuardSummary.isNotBlank()
        if (imported != previousImported) {
            previousImported = imported
            androidx.compose.runtime.withFrameNanos { }
            runBestEffort { (if (imported) testFocus else importFocus).requestFocus() }
        }
    }
    var filePicker by remember { mutableStateOf(false) }
    var qrScanner by remember { mutableStateOf(false) }
    var confirmRemove by remember { mutableStateOf(false) }
    if (confirmRemove) {
        // Focus starts on Cancel so a repeated OK press can't delete the tunnel by accident.
        val cancelFocus = remember { FocusRequester() }
        LaunchedEffect(Unit) { delay(80); runBestEffort { cancelFocus.requestFocus() } }
        AppDialog(
            onDismiss = { confirmRemove = false },
            title = stringResource(R.string.wg_remove_title),
            hint = MediaSystem.renamedAll(stringResource(R.string.wg_remove_hint)),
            captureInitialFocus = false,
            footer = {
                TvActionButton(stringResource(R.string.wg_remove), { confirmRemove = false; viewModel.removeWireGuardConfig() })
                TvActionButton(stringResource(R.string.files_cancel), { confirmRemove = false }, Modifier.focusRequester(cancelFocus).dialogFooterStart())
            },
        )
    }
    val context = androidx.compose.ui.platform.LocalContext.current
    val documentPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.importWireGuardUri(uri)
    }
    val hasDocumentPicker = remember {
        val intent = android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(android.content.Intent.CATEGORY_OPENABLE)
            .setType("*/*")
        // Android TV registers a stub that only shows "no app can do this"; it is not a picker.
        context.packageManager.queryIntentActivities(intent, 0)
            .any { it.activityInfo.packageName != "com.android.tv.frameworkpackagestubs" }
    }
    if (filePicker) {
        WireGuardFileDialog(
            viewModel = viewModel,
            onSystemPicker = if (hasDocumentPicker) {
                {
                    filePicker = false
                    // .conf has no registered MIME type, so the picker cannot filter reliably.
                    runBestEffort { documentPicker.launch(arrayOf("*/*")) }
                }
            } else null,
            onDismiss = { filePicker = false },
        )
    }
    val hasQrCamera = remember(context) {
        runCatching {
            context.getSystemService(android.hardware.camera2.CameraManager::class.java)
                ?.cameraIdList?.isNotEmpty() == true
        }.getOrDefault(false)
    }
    if (qrScanner) {
        AppDialog(
            onDismiss = { qrScanner = false },
            title = stringResource(R.string.wg_scan_qr),
            footer = {
                TvActionButton(
                    text = stringResource(R.string.action_close),
                    onClick = { qrScanner = false },
                )
            },
        ) {
            com.ambient.tv.companion.QrScanner(
                hint = stringResource(R.string.wg_scan_qr_hint),
                onDecoded = { config ->
                    qrScanner = false
                    viewModel.importWireGuardConfig(config)
                },
            )
        }
    }
    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) viewModel.startWireGuard() else viewModel.onWireGuardConsentDenied()
    }
    val status = when (val route = uiState.wireGuard.status) {
        WireGuardRouteState.Idle -> stringResource(R.string.wg_status_idle)
        WireGuardRouteState.Connecting -> stringResource(R.string.wg_status_connecting)
        WireGuardRouteState.Up -> stringResource(R.string.wg_status_up)
        is WireGuardRouteState.Failed -> stringResource(R.string.wg_status_failed, route.message)
    }
    SettingsGroup(subtitle = stringResource(R.string.wg_hint), explains = true, card = true) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (uiState.wireGuardSummary.isBlank()) {
                Text(
                    stringResource(R.string.wg_missing),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                // The tunnel from the loaded file: its endpoint and routes, instead of the input.
                val profile = remember(uiState.wireGuardSummary) { viewModel.wireGuardProfile() }
                profile?.let { WireGuardTunnelDetails(it) }
            }
            Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            // A stored tunnel without its key looks set up but can never connect: say so and
            // offer the import again right here.
            // Read on every recomposition: a re-import changes the stored key, not necessarily the summary.
            val keyMissing = viewModel.wireGuardPrivateKeyMissing()
            if (keyMissing) {
                com.ambient.tv.ui.common.StatusLine(stringResource(R.string.wg_key_missing), com.ambient.tv.ui.common.StatusTone.ERROR)
            }
            if (uiState.wireGuardSummary.isBlank() || keyMissing) {
                // Import: paste or load a file. Hidden once a complete tunnel is stored; remove it to import another.
                TvTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    label = stringResource(R.string.wg_paste),
                    singleLine = false,
                    requireExplicitEditing = true,
                    modifier = Modifier.focusRequester(importFocus).fillMaxWidth().heightIn(min = 96.dp, max = 180.dp),
                )
                SettingsActionRow {
                    TvActionButton(text = stringResource(R.string.wg_load_file), onClick = { filePicker = true })
                    if (hasQrCamera) {
                        TvActionButton(text = stringResource(R.string.wg_scan_qr), onClick = { qrScanner = true })
                    }
                    TvActionButton(
                        text = stringResource(R.string.wg_save),
                        // The pasted text stays until the import succeeds (the field hides then), so a
                        // rejected config can be corrected instead of pasted again.
                        onClick = { viewModel.importWireGuardConfig(draft) },
                        enabled = draft.isNotBlank(),
                    )
                }
            } else {
                SettingsSingleAction(
                    text = stringResource(if (uiState.wireGuard.testing) R.string.wg_testing else R.string.wg_test),
                    // A handshake test only: no VPN consent, no tunnel.
                    onClick = viewModel::testWireGuard,
                    loading = uiState.wireGuard.testing,
                    modifier = Modifier.focusRequester(testFocus),
                )
                uiState.wireGuard.testMessage?.let { message ->
                    Text(
                        message,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (uiState.wireGuard.testOk) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                    )
                }
                SettingsActionRow {
                    TvActionButton(
                        text = stringResource(R.string.wg_connect),
                        onClick = {
                            val intent = viewModel.wireGuardPrepareIntent()
                            if (intent != null) consent.launch(intent) else viewModel.startWireGuard()
                        },
                        enabled = viewModel.wireGuardInUse() &&
                            (uiState.wireGuard.status is WireGuardRouteState.Idle || uiState.wireGuard.status is WireGuardRouteState.Failed),
                    )
                    TvActionButton(text = stringResource(R.string.wg_disconnect), onClick = viewModel::stopWireGuard,
                        enabled = uiState.wireGuard.status is WireGuardRouteState.Up || uiState.wireGuard.status is WireGuardRouteState.Connecting,
                    )
                    TvActionButton(text = stringResource(R.string.wg_remove), onClick = { confirmRemove = true })
                }
            }
        }
    }
}


/** Endpoint, tunnel address, DNS and routes of the stored tunnel; no key material. */
@Composable
private fun WireGuardTunnelDetails(profile: WireGuardProfile) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(stringResource(R.string.wg_detail_endpoint), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(
            if (profile.endpointHost.contains(':')) "[${profile.endpointHost}]:${profile.endpointPort}" else "${profile.endpointHost}:${profile.endpointPort}",
            style = MaterialTheme.typography.titleMedium,
        )
        listOf(
            stringResource(R.string.wg_detail_address) to "${profile.address}/${profile.prefix}",
            stringResource(R.string.wg_detail_dns) to profile.dns.ifBlank { "–" },
            stringResource(R.string.wg_detail_allowed) to profile.allowedIps.joinToString(", "),
            stringResource(R.string.wg_detail_keepalive) to
                if (profile.keepaliveSeconds > 0) stringResource(R.string.wg_detail_seconds, profile.keepaliveSeconds) else stringResource(R.string.wg_detail_off),
            stringResource(R.string.wg_detail_mtu) to profile.mtu.toString(),
        ).forEach { (label, value) ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(0.38f))
                Text(value, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(0.62f))
            }
        }
    }
}

@Composable
internal fun WireGuardSystemSwitch(
    title: String,
    enabled: Boolean,
    onEnabled: (Boolean) -> Unit,
    viewModel: SettingsViewModel,
) {
    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) onEnabled(true) else viewModel.onWireGuardConsentDenied()
    }
    TvSettingRow(title, stringResource(R.string.wg_system_hint), enabled, onCheckedChange = { value ->
        if (!value) onEnabled(false)
        else {
            val intent = viewModel.wireGuardPrepareIntent()
            if (intent != null) consent.launch(intent) else onEnabled(true)
        }
    })
}


private enum class SystemCustomizationTab { Submenu, StartPage }

/**
 * Chip tabs for system customization: submenu entries vs this system's start page.
 * The start-page tab is only offered when the system is configured.
 * When that tab is hidden, the submenu content is shown without tab chrome.
 */
@Composable
internal fun SystemCustomizationTabs(
    showStartPageTab: Boolean,
    submenuContent: @Composable () -> Unit,
    startPageContent: @Composable () -> Unit,
) {
    val searchLanding = LocalSettingsSearchLanding.current
    var selected by remember {
        mutableStateOf(
            if (showStartPageTab && searchLanding != null && settingsSearchPrefersStartPageTab(searchLanding)) {
                SystemCustomizationTab.StartPage
            } else {
                SystemCustomizationTab.Submenu
            },
        )
    }
    LaunchedEffect(showStartPageTab, searchLanding) {
        if (!showStartPageTab) {
            selected = SystemCustomizationTab.Submenu
        } else if (searchLanding != null) {
            selected = if (settingsSearchPrefersStartPageTab(searchLanding)) {
                SystemCustomizationTab.StartPage
            } else {
                SystemCustomizationTab.Submenu
            }
        }
    }
    if (!showStartPageTab) {
        submenuContent()
        return
    }
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        LazyRow(
            contentPadding = PaddingValues(horizontal = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                TvChip(
                    text = stringResource(R.string.settings_submenu_items),
                    selected = selected == SystemCustomizationTab.Submenu,
                    onClick = { selected = SystemCustomizationTab.Submenu },
                )
            }
            item {
                TvChip(
                    text = stringResource(R.string.settings_system_home_title),
                    selected = selected == SystemCustomizationTab.StartPage,
                    onClick = { selected = SystemCustomizationTab.StartPage },
                )
            }
        }
        when (selected) {
            SystemCustomizationTab.Submenu -> submenuContent()
            SystemCustomizationTab.StartPage -> startPageContent()
        }
    }
}


/** Which rows a media server's own start page shows; Home itself is laid out in the Home editor. */
@Composable
internal fun SystemHomeRowsGroup(system: String, state: SettingsUiState, onChange: (String, String, Boolean) -> Unit) {
    val context = LocalContext.current
    val mediaSystem = MediaSystem.fromKey(system)
    SettingsGroup(title = stringResource(R.string.settings_system_home_title), subtitle = stringResource(R.string.settings_system_home_hint), explains = true) {
        systemHomeRowTypes(system).forEach { type ->
            TvSettingRow(
                title = systemHomeRowTypeTitle(context, type),
                body = if (type == HomeRowDefinition.CONTENT_TOP_GENRE) stringResource(R.string.settings_system_home_genres_hint) else null,
                checked = "$system.$type" !in state.systemHomeHiddenRows,
                onCheckedChange = { visible -> onChange(system, type, visible) },
                leadingContent = mediaSystem?.let { source -> { SystemLogo(source, size = 20.dp) } },
            )
        }
    }
}


/** The sidebar submenu's shortcut to this page, listed after the system's other submenu entries. */
@Composable
internal fun SubmenuSettingsRow(system: MediaSystem, state: SettingsUiState, onChange: (String, Boolean) -> Unit) {
    TvSettingRow(
        title = stringResource(R.string.nav_settings),
        body = stringResource(R.string.settings_submenu_settings_hint),
        checked = system.key !in state.sidebarSettingsShortcutHidden,
        onCheckedChange = { visible -> onChange(system.key, visible) },
        // The actual system submenu uses its provider mark for this shortcut too.
        leadingContent = { SystemLogo(system, size = 20.dp) },
    )
}


@Composable
internal fun SavedServerRow(server: ServerProfile, active: Boolean, onSelect: () -> Unit, onRemove: () -> Unit) {
    DeviceActionRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        ServerSurface(
            title = (if (active) "●  " else "") + server.name,
            subtitle = "${server.host}:${server.port}" + if (server.macAddress != null) "  ·  ${stringResource(R.string.server_wol_badge)}" else "",
            selected = active,
            onClick = onSelect,
            modifier = Modifier.weight(1f),
        )
        TvActionButton(text = stringResource(R.string.settings_remove_server), onClick = onRemove)
    }
}



/** Global theme-music volume; shown once, on the Audio page. */
internal fun LazyListScope.themeMusicVolumeItems(uiState: SettingsUiState, viewModel: SettingsViewModel) {
    item {
        SettingsSelect(
            label = stringResource(R.string.settings_theme_music_volume),
            description = stringResource(R.string.settings_theme_music_volume_hint),
            options = listOf(20, 40, 60, 80).map { percent ->
                SettingsSelectOption(
                    text = "$percent%",
                    selected = uiState.themeMusicVolumePercent == percent,
                    onClick = { viewModel.onThemeMusicVolumePercentChanged(percent) },
                )
            },
        )
    }
}


@Composable
internal fun SavedEmbyServerRow(server: EmbyServerProfile, active: Boolean, onSelect: () -> Unit, onRemove: () -> Unit) {
    DeviceActionRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        ServerSurface(
            title = (if (active) "●  " else "") + server.name,
            subtitle = "${if (server.useHttps) "https" else "http"}://${server.host}:${server.port}${server.basePath}" +
                if (server.macAddress != null) "  ·  ${stringResource(R.string.server_wol_badge)}" else "",
            selected = active,
            onClick = onSelect,
            modifier = Modifier.weight(1f),
        )
        TvActionButton(text = stringResource(R.string.settings_remove_server), onClick = onRemove)
    }
}


@Composable
internal fun SavedJellyfinServerRow(server: JellyfinServerProfile, active: Boolean, onSelect: () -> Unit, onRemove: () -> Unit) {
    DeviceActionRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        ServerSurface(
            title = (if (active) "●  " else "") + server.name,
            subtitle = "${if (server.useHttps) "https" else "http"}://${server.host}:${server.port}${server.basePath}" +
                if (server.macAddress != null) "  ·  ${stringResource(R.string.server_wol_badge)}" else "",
            selected = active,
            onClick = onSelect,
            modifier = Modifier.weight(1f),
        )
        TvActionButton(text = stringResource(R.string.settings_remove_server), onClick = onRemove)
    }
}


@Composable
internal fun DiscoveredServerButton(server: DiscoveredPlexServer, onClick: () -> Unit, modifier: Modifier = Modifier) {
    ServerSurface(
        title = server.name,
        subtitle = "${server.host}:${server.port}" + (server.version?.let { " · $it" } ?: ""),
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
    )
}

/** Moves DPAD focus onto the first result of a server search that just finished, once. */
@Composable
internal fun Modifier.focusFirstDiscovered(index: Int, system: String, uiState: SettingsUiState, viewModel: SettingsViewModel): Modifier {
    if (index != 0) return this
    val requester = remember { FocusRequester() }
    val pending = uiState.discoveredFocusSystem == system
    LaunchedEffect(pending) {
        if (!pending) return@LaunchedEffect
        withFrameNanos { }
        runBestEffort { requester.requestFocus() }
        viewModel.consumeDiscoveredFocus(system)
    }
    return focusRequester(requester)
}


@Composable
internal fun ServerSurface(
    title: String,
    subtitle: String,
    selected: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val uiSounds = com.ambient.tv.ui.sound.LocalUiSoundPlayer.current
    val activate = com.ambient.tv.ui.sound.rememberUiSoundAction(onClick = onClick)
    var focused by remember { mutableStateOf(false) }
    val serverShape = RoundedCornerShape(10.dp)
    Surface(
        onClick = activate,
        colors = transparentSurfaceColors(),
        scale = noSurfaceScale(),
        shape = ClickableSurfaceDefaults.shape(shape = serverShape),
        modifier = modifier.activateOnTvKey(onClick = activate).onFocusChanged { focused = it.isFocused; if (it.isFocused) uiSounds?.playFocus() },
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .appControlSurface(focused, selected, shape = serverShape)
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** YouTube "Watch on TV": switch, link code for the phone and unlinking. */
@Composable
private fun YouTubeTvLinkSection(viewModel: SettingsViewModel) {
    var enabled by remember { mutableStateOf(viewModel.youtubeTvLinkEnabled()) }
    var showCode by remember { mutableStateOf(false) }
    SettingsGroup(title = stringResource(R.string.youtube_link_title), subtitle = stringResource(R.string.youtube_link_hint), explains = true) {
        TvSettingRow(
            title = stringResource(R.string.youtube_link_enabled),
            body = stringResource(R.string.youtube_link_enabled_hint),
            checked = enabled,
            onCheckedChange = { enabled = it; viewModel.setYouTubeTvLinkEnabled(it) },
        )
        if (enabled) {
            SettingsSingleAction(stringResource(R.string.youtube_link_show_code), { showCode = true })
            SettingsSingleAction(stringResource(R.string.youtube_link_reset), viewModel::unlinkYouTubeDevices)
        }
    }
    if (showCode) {
        // null while loading, "" when no code could be fetched.
        var code by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(Unit) { code = viewModel.youtubeLinkCode().orEmpty() }
        AppDialog(
            onDismiss = { showCode = false },
            title = stringResource(R.string.youtube_link_code_title),
            footer = { TvActionButton(stringResource(R.string.settings_home_genre_done), { showCode = false }, prominent = true) },
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.youtube_link_code_instructions), style = MaterialTheme.typography.bodyLarge)
                when (val value = code) {
                    null -> Text(stringResource(R.string.youtube_link_code_loading), style = MaterialTheme.typography.bodyMedium)
                    "" -> com.ambient.tv.ui.common.StatusLine(stringResource(R.string.youtube_link_code_failed), com.ambient.tv.ui.common.StatusTone.ERROR)
                    else -> Text(value.replace('-', ' '), style = MaterialTheme.typography.displaySmall, color = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
}

/** What happens per SponsorBlock category; saved right away, read when a video starts. */
@Composable
private fun SponsorBlockCategorySettings() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember(context) { com.ambient.tv.ui.player.videoImagePreferences(context) }
    var modes by remember { mutableStateOf(prefs.youtubeSponsorBlockModes) }
    var showSegments by remember { mutableStateOf(prefs.youtubeSponsorBlockShowSegments) }
    TvSettingRow(
        title = stringResource(R.string.settings_youtube_sponsorblock_show),
        body = stringResource(R.string.settings_youtube_sponsorblock_show_hint),
        checked = showSegments,
        onCheckedChange = { showSegments = it; prefs.youtubeSponsorBlockShowSegments = it },
    )
    SettingsSubheader(stringResource(R.string.settings_youtube_sponsorblock_categories))
    com.ambient.tv.youtube.SponsorBlockCategories.ALL.forEach { category ->
        SettingsSelect(
            label = stringResource(sponsorCategoryLabel(category)),
            options = com.ambient.tv.youtube.SponsorBlockCategories.MODES.map { mode ->
                SettingsSelectOption(
                    text = stringResource(sponsorModeLabel(mode)),
                    selected = modes[category] == mode,
                    onClick = {
                        modes = modes + (category to mode)
                        prefs.youtubeSponsorBlockModes = modes
                    },
                )
            },
        )
    }
}

private fun sponsorCategoryLabel(category: String): Int = when (category) {
    "sponsor" -> R.string.sponsorblock_category_sponsor
    "selfpromo" -> R.string.sponsorblock_category_selfpromo
    "interaction" -> R.string.sponsorblock_category_interaction
    "intro" -> R.string.sponsorblock_category_intro
    "outro" -> R.string.sponsorblock_category_outro
    "preview" -> R.string.sponsorblock_category_preview
    "filler" -> R.string.sponsorblock_category_filler
    else -> R.string.sponsorblock_category_music_offtopic
}

private fun sponsorModeLabel(mode: String): Int = when (mode) {
    "auto" -> R.string.sponsorblock_mode_auto
    "button" -> R.string.sponsorblock_mode_button
    "mark" -> R.string.sponsorblock_mode_mark
    else -> R.string.sponsorblock_mode_off
}

/** Further SmartTube options; saved right away, read when a video or feed is loaded. */
@Composable
private fun YouTubeExtraSettings() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember(context) { com.ambient.tv.ui.player.videoImagePreferences(context) }
    var autoCaptions by remember { mutableStateOf(prefs.youtubeAutoCaptions) }
    var historyPaused by remember { mutableStateOf(prefs.youtubeHistoryPaused) }
    var hideShorts by remember { mutableStateOf(prefs.youtubeHideShorts) }
    var hideLive by remember { mutableStateOf(prefs.youtubeHideLiveInSubscriptions) }
    var deArrow by remember { mutableStateOf(prefs.youtubeDeArrow) }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        TvSettingRow(stringResource(R.string.settings_youtube_auto_captions), stringResource(R.string.settings_youtube_auto_captions_hint),
            autoCaptions, { autoCaptions = it; prefs.youtubeAutoCaptions = it })
        TvSettingRow(stringResource(R.string.settings_youtube_history_paused), stringResource(R.string.settings_youtube_history_paused_hint),
            historyPaused, { historyPaused = it; prefs.youtubeHistoryPaused = it })
        TvSettingRow(stringResource(R.string.settings_youtube_hide_shorts), stringResource(R.string.settings_youtube_hide_shorts_hint),
            hideShorts, { hideShorts = it; prefs.youtubeHideShorts = it })
        TvSettingRow(stringResource(R.string.settings_youtube_hide_live), stringResource(R.string.settings_youtube_hide_live_hint),
            hideLive, { hideLive = it; prefs.youtubeHideLiveInSubscriptions = it })
        TvSettingRow(stringResource(R.string.settings_youtube_dearrow), stringResource(R.string.settings_youtube_dearrow_hint),
            deArrow, { deArrow = it; prefs.youtubeDeArrow = it })
    }
}

/** Same controls in both source pages, but all values and writes belong to that source alone. */
@Composable
private fun SourceNextUpRows(
    options: SourceNextUpSettings,
    autoplay: Boolean,
    stillWatching: Int,
    onOptionsChanged: (SourceNextUpSettings) -> Unit,
    onAutoplayChanged: (Boolean) -> Unit,
    onStillWatchingChanged: (Int) -> Unit,
) {
    TvSettingRow(
        title = stringResource(R.string.settings_next_up_enabled),
        checked = options.enabled,
        onCheckedChange = { onOptionsChanged(options.copy(enabled = it)) },
    )
    if (!options.enabled) return
    TvSettingRow(
        title = stringResource(R.string.settings_next_up_overlay),
        body = stringResource(R.string.settings_next_up_overlay_hint),
        checked = options.overlayEnabled,
        onCheckedChange = { onOptionsChanged(options.copy(overlayEnabled = it)) },
    )
    if (options.overlayEnabled) {
        TvSettingRow(
            title = stringResource(R.string.settings_next_up_minimal),
            body = stringResource(R.string.settings_next_up_minimal_hint),
            checked = options.minimalEnabled,
            onCheckedChange = { onOptionsChanged(options.copy(minimalEnabled = it)) },
        )
        SettingsSelect(
            label = stringResource(R.string.settings_next_up_lead_time),
            options = listOf(10, 20, 30, 60).map { seconds ->
                SettingsSelectOption(
                    text = stringResource(R.string.settings_next_up_seconds, seconds),
                    selected = options.leadSeconds == seconds,
                    onClick = { onOptionsChanged(options.copy(leadSeconds = seconds)) },
                )
            },
        )
    }
    TvSettingRow(
        title = stringResource(R.string.settings_next_up_source_autoplay),
        checked = autoplay,
        onCheckedChange = onAutoplayChanged,
    )
    if (autoplay) {
        SettingsSelect(
            label = stringResource(R.string.settings_next_up_still_watching),
            options = listOf(0, 2, 3, 5).map { advances ->
                SettingsSelectOption(
                    text = if (advances == 0) stringResource(R.string.settings_next_up_off)
                        else stringResource(R.string.settings_next_up_advances, advances),
                    selected = stillWatching == advances,
                    onClick = { onStillWatchingChanged(advances) },
                )
            },
        )
        if (stillWatching > 0) {
            SettingsSelect(
                label = stringResource(R.string.settings_next_up_confirmation_timeout),
                options = listOf(10, 30, 60, 120, 0).map { seconds ->
                    SettingsSelectOption(
                        text = if (seconds == 0) stringResource(R.string.settings_next_up_confirmation_unlimited)
                            else stringResource(R.string.settings_next_up_confirmation_seconds, seconds),
                        selected = options.confirmationTimeoutSeconds == seconds,
                        onClick = { onOptionsChanged(options.copy(confirmationTimeoutSeconds = seconds)) },
                    )
                },
            )
        }
    }
}
