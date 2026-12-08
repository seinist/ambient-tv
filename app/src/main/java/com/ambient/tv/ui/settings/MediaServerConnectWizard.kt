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

/** The steps of connecting a Jellyfin or Emby server. */
internal enum class MediaServerStep { SERVER, LOGIN, DONE }

/** Sign-in with a code (Jellyfin Quick Connect, Emby Connect PIN) or with user name and password. */
internal enum class MediaServerLogin { CODE, PASSWORD }

/** Next needs a server address; signing in with a password needs a user name. */
internal fun mediaServerStepReady(step: MediaServerStep, host: String, login: MediaServerLogin, username: String) = when (step) {
    MediaServerStep.SERVER -> host.isNotBlank()
    MediaServerStep.LOGIN -> login == MediaServerLogin.PASSWORD && username.isNotBlank()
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
    val host: String, val port: String, val basePath: String, val https: Boolean,
    val username: String, val password: String,
    val configured: Boolean, val auth: MediaServerAuthLiveState, val discovering: Boolean, val found: List<FoundServer>,
    val onHost: (String) -> Unit, val onPort: (String) -> Unit, val onBasePath: (String) -> Unit, val onHttps: (Boolean) -> Unit,
    val onUsername: (String) -> Unit, val onPassword: (String) -> Unit,
    val discover: () -> Unit, val signIn: () -> Unit, val startCode: () -> Unit, val cancelCode: () -> Unit,
    val basePathLabel: Int, val httpsLabel: Int, val httpsHint: Int, val usernameLabel: Int, val passwordLabel: Int,
    val codeLabel: Int, val codeHint: Int, val configuredLabel: Int,
)

private fun binding(system: String, ui: SettingsUiState, vm: SettingsViewModel): MediaServerBinding = when (system) {
    "emby" -> MediaServerBinding(
        "Emby", ui.embyHost, ui.embyPort, ui.embyBasePath, ui.embyUseHttps, ui.embyUsername, ui.embyPassword,
        ui.embyConfigured, ui.embyAuth, ui.isDiscoveringEmby,
        ui.discoveredEmbyServers.map { s ->
            FoundServer("emby-${s.serverId ?: "${s.host}:${s.port}"}", s.name,
                "${if (s.useHttps) "https" else "http"}://${s.host}:${s.port}${s.basePath}", s.host) { vm.selectDiscoveredEmbyServer(s) }
        },
        vm::onEmbyHostChanged, vm::onEmbyPortChanged, vm::onEmbyBasePathChanged, vm::onEmbyHttpsChanged,
        vm::onEmbyUsernameChanged, vm::onEmbyPasswordChanged,
        vm::discoverEmbyServers, vm::signInEmby, vm::startEmbyConnect, vm::cancelEmbyConnect,
        R.string.settings_emby_base_path, R.string.settings_emby_https, R.string.settings_emby_https_hint,
        R.string.settings_emby_username, R.string.settings_emby_password,
        R.string.settings_emby_connect_pin, R.string.settings_emby_connect_pin_hint, R.string.settings_emby_configured,
    )
    else -> MediaServerBinding(
        "Jellyfin", ui.jellyfinHost, ui.jellyfinPort, ui.jellyfinBasePath, ui.jellyfinUseHttps, ui.jellyfinUsername, ui.jellyfinPassword,
        ui.jellyfinConfigured, ui.jellyfinAuth, ui.isDiscoveringJellyfin,
        ui.discoveredJellyfinServers.map { s ->
            FoundServer("jellyfin-${s.serverId ?: "${s.host}:${s.port}"}", s.name,
                "${if (s.useHttps) "https" else "http"}://${s.host}:${s.port}${s.basePath}", s.host) { vm.selectDiscoveredJellyfinServer(s) }
        },
        vm::onJellyfinHostChanged, vm::onJellyfinPortChanged, vm::onJellyfinBasePathChanged, vm::onJellyfinHttpsChanged,
        vm::onJellyfinUsernameChanged, vm::onJellyfinPasswordChanged,
        vm::discoverJellyfinServers, vm::signInJellyfin, vm::startJellyfinQuickConnect, vm::cancelJellyfinQuickConnect,
        R.string.settings_jellyfin_base_path, R.string.settings_jellyfin_https, R.string.settings_jellyfin_https_hint,
        R.string.settings_jellyfin_username, R.string.settings_jellyfin_password,
        R.string.settings_jellyfin_quick_connect, R.string.settings_jellyfin_quick_connect_hint, R.string.settings_jellyfin_configured,
    )
}

/**
 * The "Connect" entry of a Jellyfin or Emby page while no account is signed in, and its stepped
 * dialog: server (found in the home network, a known server or an address) → sign-in (code or
 * password) → result. It uses the page's own fields and actions, so nothing is stored twice; the
 * page keeps its full form for a server that is already connected.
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
    var showMore by rememberSaveable(system) { mutableStateOf(b.basePath.isNotBlank()) }
    val step = MediaServerStep.entries[stepIndex]
    val login = MediaServerLogin.valueOf(loginName)
    val codeActive = b.auth.code != null
    LaunchedEffect(b.configured) { stepIndex = mediaServerStepAfterSignIn(step, b.configured).ordinal }
    // Leaving the dialog or the sign-in step ends a waiting code, as the page's Cancel did.
    val close = { if (codeActive) b.cancelCode(); onDismiss() }
    val back = { if (codeActive) b.cancelCode(); stepIndex = (stepIndex - 1).coerceAtLeast(0) }
    val labels = listOf(stringResource(R.string.media_step_server), stringResource(R.string.media_step_login),
        stringResource(R.string.media_step_done))
    AppDialog(
        onDismiss = close,
        onDismissRequest = { if (step == MediaServerStep.LOGIN) back() else close() },
        title = stringResource(R.string.media_connect_title, b.name),
        fillHeight = true,
        widthFraction = com.ambient.tv.ui.common.stepDialogWidthFraction(),
        maxWidth = com.ambient.tv.ui.common.StepDialogMaxWidth,
        contentPageKey = stepIndex,
        footer = {
            val ready = mediaServerStepReady(step, b.host, login, b.username)
            when (step) {
                MediaServerStep.SERVER -> TvActionButton(stringResource(R.string.wizard_next), { stepIndex = MediaServerStep.LOGIN.ordinal },
                    enabled = ready, selected = ready)
                MediaServerStep.LOGIN -> if (login == MediaServerLogin.PASSWORD) {
                    TvActionButton(stringResource(if (b.auth.busy) R.string.action_signing_in else R.string.action_sign_in), b.signIn,
                        enabled = ready && !codeActive, loading = b.auth.busy && !codeActive, selected = ready)
                }
                MediaServerStep.DONE -> TvActionButton(stringResource(R.string.media_done), onDismiss, selected = true)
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
                    TvActionButton(stringResource(R.string.detail_more_actions), { showMore = !showMore }, selected = showMore)
                    if (showMore) TvTextField(value = b.basePath, onValueChange = b.onBasePath, label = stringResource(b.basePathLabel),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done), modifier = Modifier.fillMaxWidth())
                    if (b.host.isBlank()) StatusLine(stringResource(R.string.files_step_address_needed))
                }
                MediaServerStep.LOGIN -> {
                    com.ambient.tv.ui.common.SettingsSectionHeader(stringResource(R.string.media_login_how))
                    com.ambient.tv.ui.common.RightPanelChoice(text = stringResource(b.codeLabel), selected = login == MediaServerLogin.CODE,
                        onClick = { loginName = MediaServerLogin.CODE.name }, description = stringResource(b.codeHint),
                        modifier = Modifier.fillMaxWidth())
                    com.ambient.tv.ui.common.RightPanelChoice(text = stringResource(R.string.media_login_password),
                        selected = login == MediaServerLogin.PASSWORD,
                        onClick = { if (codeActive) b.cancelCode(); loginName = MediaServerLogin.PASSWORD.name },
                        modifier = Modifier.fillMaxWidth())
                    if (login == MediaServerLogin.PASSWORD) {
                        TvTextField(value = b.username, onValueChange = b.onUsername, label = stringResource(b.usernameLabel),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next), modifier = Modifier.fillMaxWidth())
                        TvTextField(value = b.password, onValueChange = b.onPassword, label = stringResource(b.passwordLabel),
                            visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            modifier = Modifier.fillMaxWidth())
                    } else {
                        val code = b.auth.code
                        if (code == null) {
                            TvActionButton(stringResource(R.string.media_code_request), b.startCode, loading = b.auth.busy, fillWidth = true)
                        } else {
                            if (system != "emby") {
                                // Jellyfin: the code is confirmed in another signed-in app, so it stays in the step.
                                Text(stringResource(b.codeHint), style = MaterialTheme.typography.bodyMedium)
                                Text(code, style = MaterialTheme.typography.displaySmall, color = MaterialTheme.colorScheme.primary)
                            }
                            StatusLine(stringResource(R.string.media_code_waiting))
                            TvActionButton(stringResource(R.string.settings_link_cancel), b.cancelCode, fillWidth = true)
                        }
                    }
                    uiState.statusMessage?.let { StatusLine(it, StatusTone.WARNING) }
                }
                MediaServerStep.DONE -> {
                    StatusLine(stringResource(b.configuredLabel, b.username), StatusTone.OK)
                    StepSummaryRow(stringResource(R.string.media_step_server), mediaServerAddress(b.host, b.port, b.basePath, b.https), null)
                    if (b.username.isNotBlank()) StepSummaryRow(stringResource(R.string.media_step_login), b.username, null)
                }
            }
        }
    }
    // Emby Connect: the PIN is entered at emby.media/pin, so the large QR dialog stays as it was.
    val embyCode = b.auth.code
    if (system == "emby" && embyCode != null) {
        com.ambient.tv.ui.common.QrCodeDialog(
            title = stringResource(R.string.settings_emby_connect_pin),
            hint = stringResource(R.string.settings_emby_connect_pin_hint),
            payload = "https://emby.media/pin",
            code = embyCode,
            onDismiss = b.cancelCode,
            footer = {
                TvActionButton(text = stringResource(R.string.settings_link_cancel), onClick = b.cancelCode, modifier = Modifier.dialogFooterStart())
            },
        )
    }
}
