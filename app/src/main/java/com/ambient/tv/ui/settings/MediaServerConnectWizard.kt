package com.ambient.tv.ui.settings

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.ambient.tv.R
import com.ambient.tv.ui.common.AppDialog
import com.ambient.tv.ui.common.StatusLine
import com.ambient.tv.ui.common.StatusTone
import com.ambient.tv.ui.common.StepScaffold
import com.ambient.tv.ui.common.StepSummaryRow
import com.ambient.tv.ui.common.TvActionButton
import com.ambient.tv.ui.common.TvSettingRow
import com.ambient.tv.ui.common.TvTextField
import com.ambient.tv.ui.common.dialogFooterStart

/** The steps of connecting a Plex, Jellyfin or Emby server. */
internal enum class MediaServerStep { SERVER, LOGIN, DONE }

/** Sign-in with a code (Plex link, Jellyfin Quick Connect, Emby Connect PIN) or with password / Plex token. */
internal enum class MediaServerLogin { CODE, PASSWORD }

/**
 * Next needs a server address; the second way in needs its key field (user name for Jellyfin and
 * Emby). Plex differs: its account finds the servers, so the address is optional for a code
 * sign-in, and a server without account needs only the address (the token is optional). A code
 * sign-in finishes on its own once confirmed.
 */
internal fun mediaServerStepReady(
    step: MediaServerStep, host: String, login: MediaServerLogin, credential: String,
    hostRequired: Boolean = true, credentialRequired: Boolean = true,
) = when (step) {
    MediaServerStep.SERVER -> !hostRequired || host.isNotBlank()
    MediaServerStep.LOGIN -> login == MediaServerLogin.PASSWORD &&
        (if (credentialRequired) credential.isNotBlank() else host.isNotBlank())
    MediaServerStep.DONE -> true
}

/** Once the server reports a signed-in account, the wizard shows the result. */
internal fun mediaServerStepAfterSignIn(step: MediaServerStep, configured: Boolean) =
    if (configured && step == MediaServerStep.LOGIN) MediaServerStep.DONE else step

/** Server address as shown in the review step. */
internal fun mediaServerAddress(host: String, port: String, basePath: String, https: Boolean): String =
    (if (https) "https://" else "http://") + host.trim() + (port.trim().takeIf { it.isNotEmpty() }?.let { ":$it" } ?: "") +
        basePath.trim().let { if (it.isEmpty() || it.startsWith("/")) it else "/$it" }

/** One discovered server, whichever system found it. */
private class FoundServer(val key: String, val name: String, val address: String, val host: String, val select: () -> Unit)

/** What the wizard reads and calls for one system; the settings page's own state and actions. */
private class MediaServerBinding(
    val name: String,
    val host: String, val port: String, val basePath: String?, val https: Boolean,
    val configured: Boolean, val discovering: Boolean, val found: List<FoundServer>,
    val onHost: (String) -> Unit, val onPort: (String) -> Unit, val onBasePath: (String) -> Unit, val onHttps: (Boolean) -> Unit,
    val discover: () -> Unit,
    val httpsLabel: Int, val httpsHint: Int, val basePathLabel: Int,
    /** Sign-in with a code: Jellyfin Quick Connect, Emby Connect PIN, Plex account link. */
    val code: String?, val codeActive: Boolean, val codeBusy: Boolean, val startCode: () -> Unit, val cancelCode: () -> Unit,
    val codeLabel: Int, val codeHint: Int,
    /** Large QR dialog for the code (Emby PIN, Plex link); null shows the code in the step (Jellyfin). */
    val qrPayload: String?,
    /** The second way in: user name + password (Jellyfin, Emby) or a server token (Plex). */
    val secretChoiceLabel: Int,
    val username: String?, val onUsername: (String) -> Unit, val usernameLabel: Int,
    val secret: String, val onSecret: (String) -> Unit, val secretLabel: Int,
    val signIn: () -> Unit, val signInBusy: Boolean, val signInLabel: Int,
    val doneText: Int, val doneArg: String,
    /** Plex can use a server without a token; Jellyfin and Emby need a user name. */
    val credentialRequired: Boolean = true,
    /** Plex token: the page's Reconnect saves and tests the server and reports the result itself. */
    val closeAfterSignIn: Boolean = false,
    /** A Plex account finds its servers itself, so the address may stay empty for a code sign-in. */
    val hostRequired: Boolean = true,
)

private fun binding(system: String, ui: SettingsUiState, vm: SettingsViewModel): MediaServerBinding = when (system) {
    "plex" -> MediaServerBinding(
        "Plex", ui.host, ui.port, null, ui.plexUseHttps,
        // A saved server (with or without account) counts as set up, as on the page.
        ui.plexSignedIn || ui.savedServers.isNotEmpty(), ui.isDiscoveringServers,
        ui.discoveredServers.map { s ->
            FoundServer("plex-${s.host}:${s.port}", s.name, "${s.host}:${s.port}" + (s.version?.let { " · $it" } ?: ""), s.host) {
                vm.selectDiscoveredServer(s)
            }
        },
        vm::onHostChanged, vm::onPortChanged, {}, vm::onPlexHttpsChanged,
        vm::discoverServers,
        R.string.settings_plex_https, R.string.settings_plex_https_hint, R.string.settings_jellyfin_base_path,
        ui.linkCode, ui.isLinkingAccount, ui.isLinkingAccount && ui.linkCode == null, vm::startAccountLinking, vm::cancelAccountLinking,
        R.string.media_login_plex_account, R.string.settings_link_instructions,
        ui.linkQrUrl,
        R.string.media_login_token,
        null, {}, R.string.settings_token_label,
        ui.token, vm::onTokenChanged, R.string.settings_token_label,
        vm::testConnection, ui.isTestingConnection, R.string.media_connect_action,
        R.string.media_plex_connected, ui.host,
        credentialRequired = false, closeAfterSignIn = true, hostRequired = false,
    )
    "emby" -> MediaServerBinding(
        "Emby", ui.embyHost, ui.embyPort, ui.embyBasePath, ui.embyUseHttps,
        ui.embyConfigured, ui.isDiscoveringEmby,
        ui.discoveredEmbyServers.map { s ->
            FoundServer("emby-${s.serverId ?: "${s.host}:${s.port}"}", s.name,
                "${if (s.useHttps) "https" else "http"}://${s.host}:${s.port}${s.basePath}", s.host) { vm.selectDiscoveredEmbyServer(s) }
        },
        vm::onEmbyHostChanged, vm::onEmbyPortChanged, vm::onEmbyBasePathChanged, vm::onEmbyHttpsChanged,
        vm::discoverEmbyServers,
        R.string.settings_emby_https, R.string.settings_emby_https_hint, R.string.settings_emby_base_path,
        ui.embyAuth.code, ui.embyAuth.code != null, ui.embyAuth.busy && ui.embyAuth.code == null, vm::startEmbyConnect, vm::cancelEmbyConnect,
        R.string.settings_emby_connect_pin, R.string.settings_emby_connect_pin_hint,
        "https://emby.media/pin",
        R.string.media_login_password,
        ui.embyUsername, vm::onEmbyUsernameChanged, R.string.settings_emby_username,
        ui.embyPassword, vm::onEmbyPasswordChanged, R.string.settings_emby_password,
        vm::signInEmby, ui.embyAuth.busy && ui.embyAuth.code == null, R.string.action_sign_in,
        R.string.settings_emby_configured, ui.embyUsername,
    )
    else -> MediaServerBinding(
        "Jellyfin", ui.jellyfinHost, ui.jellyfinPort, ui.jellyfinBasePath, ui.jellyfinUseHttps,
        ui.jellyfinConfigured, ui.isDiscoveringJellyfin,
        ui.discoveredJellyfinServers.map { s ->
            FoundServer("jellyfin-${s.serverId ?: "${s.host}:${s.port}"}", s.name,
                "${if (s.useHttps) "https" else "http"}://${s.host}:${s.port}${s.basePath}", s.host) { vm.selectDiscoveredJellyfinServer(s) }
        },
        vm::onJellyfinHostChanged, vm::onJellyfinPortChanged, vm::onJellyfinBasePathChanged, vm::onJellyfinHttpsChanged,
        vm::discoverJellyfinServers,
        R.string.settings_jellyfin_https, R.string.settings_jellyfin_https_hint, R.string.settings_jellyfin_base_path,
        ui.jellyfinAuth.code, ui.jellyfinAuth.code != null, ui.jellyfinAuth.busy && ui.jellyfinAuth.code == null,
        vm::startJellyfinQuickConnect, vm::cancelJellyfinQuickConnect,
        R.string.settings_jellyfin_quick_connect, R.string.settings_jellyfin_quick_connect_hint,
        null,
        R.string.media_login_password,
        ui.jellyfinUsername, vm::onJellyfinUsernameChanged, R.string.settings_jellyfin_username,
        ui.jellyfinPassword, vm::onJellyfinPasswordChanged, R.string.settings_jellyfin_password,
        vm::signInJellyfin, ui.jellyfinAuth.busy && ui.jellyfinAuth.code == null, R.string.action_sign_in,
        R.string.settings_jellyfin_configured, ui.jellyfinUsername,
    )
}

/**
 * The "Connect" entry of a Plex, Jellyfin or Emby page while no account is signed in, and its
 * stepped dialog: server (found in the home network, a known server or an address) → sign-in
 * (code: Plex link, Quick Connect, Emby Connect PIN; or password / Plex token) → result. It uses
 * the page's own fields and actions, so nothing is stored twice; the page keeps its full form for
 * a server that is already connected.
 */
@Composable
internal fun MediaServerConnectEntry(system: String, uiState: SettingsUiState, viewModel: SettingsViewModel) {
    val b = binding(system, uiState, viewModel)
    var open by rememberSaveable(system) { mutableStateOf(false) }
    if (!b.configured) {
        com.ambient.tv.ui.common.SettingsSingleAction(text = stringResource(R.string.media_connect_title, b.name), onClick = { open = true })
    }
    if (open) MediaServerConnectWizard(system, b, uiState, viewModel, onDismiss = { open = false })
}

@Composable
private fun MediaServerConnectWizard(
    system: String, b: MediaServerBinding, uiState: SettingsUiState, viewModel: SettingsViewModel, onDismiss: () -> Unit,
) {
    var stepIndex by rememberSaveable(system) { mutableIntStateOf(MediaServerStep.SERVER.ordinal) }
    var loginName by rememberSaveable(system) { mutableStateOf(MediaServerLogin.CODE.name) }
    var showMore by rememberSaveable(system) { mutableStateOf(!b.basePath.isNullOrBlank()) }
    val step = MediaServerStep.entries[stepIndex]
    val login = MediaServerLogin.valueOf(loginName)
    LaunchedEffect(b.configured) { stepIndex = mediaServerStepAfterSignIn(step, b.configured).ordinal }
    // Leaving the dialog or the sign-in step ends a waiting code, as the page's Cancel did.
    val close = { if (b.codeActive) b.cancelCode(); onDismiss() }
    val back = { if (b.codeActive) b.cancelCode(); stepIndex = (stepIndex - 1).coerceAtLeast(0) }
    val labels = listOf(stringResource(R.string.media_step_server), stringResource(R.string.media_step_login),
        stringResource(R.string.media_step_done))
    AppDialog(
        onDismiss = close,
        onDismissRequest = { if (step == MediaServerStep.LOGIN) back() else close() },
        title = stringResource(R.string.media_connect_title, b.name),
        fillHeight = true,
        widthFraction = com.ambient.tv.ui.common.stepDialogWidthFraction(),
        maxHeightFraction = com.ambient.tv.ui.common.StepDialogHeightFraction,
        maxWidth = com.ambient.tv.ui.common.StepDialogMaxWidth,
        contentPageKey = stepIndex,
        footer = {
            val ready = mediaServerStepReady(step, b.host, login, b.username ?: b.secret, b.hostRequired, b.credentialRequired)
            when (step) {
                MediaServerStep.SERVER -> TvActionButton(stringResource(R.string.wizard_next), { stepIndex = MediaServerStep.LOGIN.ordinal },
                    enabled = ready, prominent = ready)
                MediaServerStep.LOGIN -> if (login == MediaServerLogin.PASSWORD) {
                    TvActionButton(stringResource(if (b.signInBusy) R.string.action_signing_in else b.signInLabel),
                        { b.signIn(); if (b.closeAfterSignIn) onDismiss() },
                        enabled = ready && !b.codeActive, loading = b.signInBusy, prominent = ready)
                }
                MediaServerStep.DONE -> TvActionButton(stringResource(R.string.media_done), onDismiss, prominent = true)
            }
            when (step) {
                MediaServerStep.SERVER -> TvActionButton(stringResource(R.string.files_cancel), close, modifier = Modifier.dialogFooterStart())
                MediaServerStep.LOGIN -> TvActionButton(stringResource(R.string.back), back, modifier = Modifier.dialogFooterStart())
                MediaServerStep.DONE -> Unit
            }
        },
    ) {
        StepScaffold(labels, stepIndex) {
            when (step) {
                MediaServerStep.SERVER -> {
                    com.ambient.tv.ui.common.SettingsSingleAction(text = stringResource(R.string.action_server_search), onClick = b.discover,
                        loading = b.discovering)
                    if (b.found.isNotEmpty()) com.ambient.tv.ui.common.SettingsSectionHeader(stringResource(R.string.settings_discovered_servers))
                    // A search that finds servers moves focus to the first one, as on the page.
                    b.found.forEachIndexed { index, server ->
                        androidx.compose.runtime.key(server.key) {
                            ServerSurface(title = server.name, subtitle = server.address, selected = b.host.trim().equals(server.host, ignoreCase = true),
                                onClick = server.select, modifier = Modifier.fillMaxWidth().focusFirstDiscovered(index, system, uiState, viewModel))
                        }
                    }
                    KnownServerPicker(currentHost = b.host) { viewModel.useKnownServer(system, it) }
                    com.ambient.tv.ui.common.SettingsSectionHeader(stringResource(R.string.settings_manual_connection))
                    TvTextField(value = b.host, onValueChange = b.onHost, label = stringResource(R.string.settings_host_label),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next), modifier = Modifier.fillMaxWidth())
                    TvTextField(value = b.port, onValueChange = b.onPort, label = stringResource(R.string.settings_port_label),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next), modifier = Modifier.fillMaxWidth())
                    TvSettingRow(stringResource(b.httpsLabel), stringResource(b.httpsHint), b.https, b.onHttps)
                    // Rarely needed: a base path behind a reverse proxy (Jellyfin, Emby).
                    val basePath = b.basePath
                    if (basePath != null) {
                        TvActionButton(stringResource(R.string.detail_more_actions), { showMore = !showMore }, selected = showMore)
                        if (showMore) TvTextField(value = basePath, onValueChange = b.onBasePath, label = stringResource(b.basePathLabel),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), modifier = Modifier.fillMaxWidth())
                    }
                    if (b.host.isBlank()) StatusLine(stringResource(if (b.hostRequired) R.string.files_step_address_needed else R.string.media_plex_address_optional))
                }
                MediaServerStep.LOGIN -> {
                    com.ambient.tv.ui.common.SettingsSectionHeader(stringResource(R.string.media_login_how))
                    com.ambient.tv.ui.common.RightPanelChoice(text = stringResource(b.codeLabel), selected = login == MediaServerLogin.CODE,
                        onClick = { loginName = MediaServerLogin.CODE.name }, description = stringResource(b.codeHint),
                        modifier = Modifier.fillMaxWidth())
                    com.ambient.tv.ui.common.RightPanelChoice(text = stringResource(b.secretChoiceLabel),
                        selected = login == MediaServerLogin.PASSWORD,
                        onClick = { if (b.codeActive) b.cancelCode(); loginName = MediaServerLogin.PASSWORD.name },
                        modifier = Modifier.fillMaxWidth())
                    if (login == MediaServerLogin.PASSWORD) {
                        val username = b.username
                        if (username != null) TvTextField(value = username, onValueChange = b.onUsername, label = stringResource(b.usernameLabel),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next), modifier = Modifier.fillMaxWidth())
                        // TvTextField uses this mask to provide its TV password reveal control.
                        @Suppress("DEPRECATION")
                        val passwordMask = PasswordVisualTransformation()
                        TvTextField(value = b.secret, onValueChange = b.onSecret, label = stringResource(b.secretLabel),
                            visualTransformation = passwordMask, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            modifier = Modifier.fillMaxWidth())
                    } else if (!b.codeActive) {
                        TvActionButton(stringResource(R.string.media_code_request), b.startCode, loading = b.codeBusy, fillWidth = true)
                    } else {
                        val code = b.code
                        // Jellyfin: the code is confirmed in another signed-in app, so it stays in the step.
                        // Plex and Emby: their large QR dialog opens on top, as before.
                        if (b.qrPayload == null && code != null) {
                            Text(stringResource(b.codeHint), style = MaterialTheme.typography.bodyMedium)
                            Text(code, style = MaterialTheme.typography.displaySmall, color = MaterialTheme.colorScheme.primary)
                        }
                        StatusLine(stringResource(R.string.media_code_waiting))
                        TvActionButton(stringResource(R.string.settings_link_cancel), b.cancelCode, fillWidth = true)
                    }
                    uiState.statusMessage?.let { StatusLine(it, StatusTone.WARNING) }
                }
                MediaServerStep.DONE -> {
                    StatusLine(stringResource(b.doneText, b.doneArg), StatusTone.OK)
                    if (b.host.isNotBlank()) StepSummaryRow(stringResource(R.string.media_step_server),
                        mediaServerAddress(b.host, b.port, b.basePath.orEmpty(), b.https), null)
                    b.username?.takeIf { it.isNotBlank() }?.let { StepSummaryRow(stringResource(R.string.media_step_login), it, null) }
                }
            }
        }
    }
    // Plex link and Emby Connect: the code is entered on another device, so the large QR dialog
    // (QR about two thirds of the screen height on a TV, link and code on a phone) stays as it was.
    val qrPayload = b.qrPayload
    val code = b.code
    if (step == MediaServerStep.LOGIN && qrPayload != null && code != null) {
        var dismissedQr by androidx.compose.runtime.remember(qrPayload, code) { mutableStateOf(false) }
        if (!dismissedQr) com.ambient.tv.ui.common.QrCodeDialog(
            title = stringResource(b.codeLabel),
            hint = stringResource(b.codeHint),
            payload = qrPayload,
            code = code,
            onDismiss = { dismissedQr = true },
            footer = {
                TvActionButton(text = stringResource(R.string.settings_link_cancel), onClick = b.cancelCode, modifier = Modifier.dialogFooterStart())
                TvActionButton(text = stringResource(R.string.action_close), onClick = { dismissedQr = true })
            },
        )
    }
}
