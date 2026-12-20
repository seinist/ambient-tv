package com.ambient.tv.ui.moonlight

import androidx.compose.foundation.layout.Arrangement
import com.ambient.tv.ui.common.dialogFooterStart
import com.ambient.tv.ui.common.initialDialogFocus
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.DisposableEffect
import com.ambient.tv.ui.common.PlayerDropUpSelector
import com.ambient.tv.ui.common.SettingsNavigationRow
import com.ambient.tv.ui.settings.LocalSettingsNestedBack
import com.ambient.tv.moonlight.MoonlightStreamProfile
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import com.ambient.tv.moonlight.MoonlightHost
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import com.ambient.tv.ui.common.AppDialog
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.ambient.tv.R
import com.ambient.tv.ui.common.SettingsActionRow
import com.ambient.tv.ui.common.TvActionButton
import com.ambient.tv.ui.common.TvSettingRow
import com.ambient.tv.ui.common.TvTextField
import com.ambient.tv.ui.settings.SettingsGroup
import com.ambient.tv.ui.settings.SettingsSubheader

/** Feature-gated host setup; pairing and catalogs require native protocol, never a fake Play. */
@Composable
fun MoonlightSettingsSection(
    nameField: @Composable () -> Unit,
    model: MoonlightSettingsViewModel = hiltViewModel(),
) {
    val state by model.state.collectAsState()
    var page by rememberSaveable { mutableStateOf("root") }
    var profileHostId by rememberSaveable { mutableStateOf("") }
    val parentBack = LocalSettingsNestedBack.current
    val rowReturn = com.ambient.tv.ui.settings.LocalSettingsRowReturn.current
    var opener by rememberSaveable { mutableStateOf<String?>(null) }
    var restoring by rememberSaveable { mutableStateOf(false) }
    fun open(target: String) { opener = rowReturn?.takeActivation()?.key; page = target }
    fun back() { page = "root"; restoring = true }
    val path = when (page) {
        "hosts" -> listOf(stringResource(R.string.moonlight_hosts))
        "quality" -> listOf(stringResource(R.string.moonlight_quality_title))
        "display" -> listOf(stringResource(R.string.moonlight_display_title))
        else -> emptyList()
    }
    com.ambient.tv.ui.settings.RegisterSettingsNestedRoute(parentBack, path, active = state.enabled && page != "root", back = ::back)
    val handheld = com.ambient.tv.ui.mobile.LocalHandheldUi.current
    androidx.compose.runtime.LaunchedEffect(page, restoring) {
        if (page == "root" && restoring) {
            if (!handheld) rowReturn?.restore(opener)
            restoring = false
        }
    }
    var forgetHost by remember { mutableStateOf<MoonlightHost?>(null) }
    var confirmReset by rememberSaveable { mutableStateOf(false) }
    var hostname by rememberSaveable { mutableStateOf("") }
    var port by rememberSaveable { mutableStateOf("47989") }
    var name by rememberSaveable { mutableStateOf("") }
    var mac by rememberSaveable { mutableStateOf("") }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (page == "root" || !state.enabled) {
            TvSettingRow(stringResource(R.string.moonlight_enable), stringResource(R.string.moonlight_settings_hint),
                state.enabled, model::setEnabled)
            if (!state.enabled) return@Column
            nameField()
            com.ambient.tv.ui.common.LocalNetworkPermissionSetting()
            Text(stringResource(if (state.nativeAvailable) R.string.moonlight_native_notice else R.string.moonlight_experimental_notice),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            SettingsNavigationRow(title = stringResource(R.string.moonlight_hosts), returnKey = "moonlight:hosts", onClick = { open("hosts") })
            SettingsNavigationRow(title = stringResource(R.string.moonlight_quality_title), returnKey = "moonlight:quality", onClick = { open("quality") })
            SettingsNavigationRow(title = stringResource(R.string.moonlight_display_title), returnKey = "moonlight:display", onClick = { open("display") })
            return@Column
        }
        TvActionButton(stringResource(R.string.back), { back() })
        if (page == "quality" || page == "display") {
            val selectedHost = state.hosts.firstOrNull { it.id == profileHostId }
            val selected = selectedHost?.id.orEmpty()
            val options = listOf("" to stringResource(R.string.moonlight_profile_global)) +
                state.hosts.map { it.id to it.name.ifBlank { it.host } }
            PlayerDropUpSelector(label = stringResource(R.string.moonlight_profile_scope),
                value = options.first { it.first == selected }.second, options = options, selectedKey = selected,
                dropUp = false, selectorKey = "moonlight-profile-scope", onSelected = { profileHostId = it })
            val overridden = selected in state.hostProfiles
            if (selected.isNotEmpty()) TvSettingRow(
                stringResource(R.string.moonlight_profile_override), stringResource(R.string.moonlight_profile_override_hint),
                overridden, { enabled -> selectedHost?.let { model.updateHostProfile(it, if (enabled) state.streamProfile else null) } })
            if (selected.isEmpty() || overridden) {
                val profile = state.hostProfiles[selected] ?: state.streamProfile
                val update: (MoonlightStreamProfile) -> Unit = {
                    if (selectedHost == null) model.updateProfile(it) else model.updateHostProfile(selectedHost, it)
                }
                if (page == "quality") MoonlightStreamSettingsSection(profile, update, includeDisplay = false)
                else MoonlightDisplaySettingsSection(profile, update)
            }
            state.error?.let { com.ambient.tv.ui.common.StatusLine(it, com.ambient.tv.ui.common.StatusTone.ERROR) }
            return@Column
        }
        SettingsSubheader(stringResource(R.string.moonlight_hosts))
        state.hosts.forEach { host ->
            SettingsGroup(card = true) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(host.name.ifBlank { host.host }, style = MaterialTheme.typography.titleMedium)
                    Text(com.ambient.tv.moonlight.MoonlightHostAddress.displayHost(host.host) + ":" + host.port,
                        style = MaterialTheme.typography.bodySmall)
                    state.status[host.id]?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
                    if (state.nativeAvailable) {
                        val paired = host.id in state.pairedIds
                        Text(stringResource(if (paired) R.string.moonlight_paired_local else R.string.moonlight_not_paired),
                            style = MaterialTheme.typography.bodySmall)
                        if (state.pairingHostId == host.id && state.pairingPin != null) {
                            Text(stringResource(R.string.moonlight_pair_pin, state.pairingPin!!),
                                style = MaterialTheme.typography.titleLarge)
                            Text(stringResource(R.string.moonlight_pair_help),
                                style = MaterialTheme.typography.bodySmall)
                            if (state.pairingBusy) Text(stringResource(R.string.moonlight_pair_waiting),
                                style = MaterialTheme.typography.bodySmall)
                            TvActionButton(stringResource(R.string.files_cancel), model::cancelPairing)
                        }
                        if (paired) {
                            state.appLists[host.id]?.let { apps ->
                                Text(stringResource(R.string.moonlight_app_count, apps.size),
                                    style = MaterialTheme.typography.bodyMedium)
                                Text(stringResource(R.string.moonlight_catalog_preview),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    SettingsActionRow {
                        TvActionButton(stringResource(R.string.moonlight_check), { model.checkHost(host) },
                            loading = state.checkingId == host.id,
                            enabled = state.checkingId == null && !state.pairingBusy && !state.resetBusy)
                        if (state.nativeAvailable) {
                            if (host.id !in state.pairedIds) {
                                TvActionButton(stringResource(R.string.moonlight_pair), { model.startPairing(host) },
                                    enabled = !state.pairingBusy, loading = state.pairingHostId == host.id)
                            } else {
                                TvActionButton(stringResource(R.string.moonlight_fetch_apps), { model.loadApplications(host) },
                                    loading = state.loadingAppsId == host.id,
                                    enabled = state.loadingAppsId == null && !state.pairingBusy && !state.resetBusy)
                                TvActionButton(stringResource(R.string.moonlight_forget_pairing), { forgetHost = host },
                                    enabled = !state.pairingBusy && !state.resetBusy && state.loadingAppsId == null)
                            }
                        }
                        TvActionButton(stringResource(R.string.moonlight_remove), { model.removeHost(host) },
                            enabled = !state.pairingBusy && !state.resetBusy)
                    }
                }
            }
        }

        SettingsGroup(card = true) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TvTextField(hostname, { hostname = it }, stringResource(R.string.moonlight_address),
                    modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next))
                TvTextField(port, { port = it }, stringResource(R.string.moonlight_port),
                    modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next))
                TvTextField(name, { name = it }, stringResource(R.string.moonlight_name),
                    modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next))
                TvTextField(mac, { mac = it }, stringResource(R.string.moonlight_mac),
                    modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done))
                TvActionButton(stringResource(R.string.moonlight_add), {
                    val count = state.hosts.size
                    model.addHost(hostname, port, name, mac)
                    // The ViewModel reports validation errors without clearing the form.
                    if (model.state.value.hosts.size > count) {
                        hostname = ""; port = "47989"; name = ""; mac = ""
                    }
                }, enabled = hostname.isNotBlank())
            }
        }

        SettingsActionRow {
            TvActionButton(stringResource(R.string.moonlight_scan), model::discover, loading = state.scanning)
        }
        // A PC that is already in the list is still shown as found, so the search never looks empty.
        val (known, fresh) = state.discovered.partition { candidate ->
            state.hosts.any { it.host.equals(candidate.host, ignoreCase = true) && it.port == candidate.port }
        }
        fresh.forEach { found ->
            TvActionButton(found.name.ifBlank { found.host } + " · " + found.host, {
                model.addHost(found.host, found.port.toString(), found.name)
            })
        }
        known.forEach { found ->
            Text(stringResource(R.string.moonlight_discovery_known, found.name.ifBlank { found.host }, found.host),
                style = MaterialTheme.typography.bodySmall)
        }
        if (state.nativeAvailable) {
            TvActionButton(stringResource(R.string.moonlight_reset_identity), { confirmReset = true },
                enabled = !state.pairingBusy && !state.resetBusy && state.loadingAppsId == null, loading = state.resetBusy)
        }
        state.error?.let {
            com.ambient.tv.ui.common.StatusLine(it, com.ambient.tv.ui.common.StatusTone.ERROR)
        }
    }
    forgetHost?.let { host ->
        AppDialog(onDismiss = { forgetHost = null },
            title = stringResource(R.string.moonlight_forget_pairing),
            hint = stringResource(R.string.moonlight_forget_hint),
            captureInitialFocus = false,
            footer = {
                TvActionButton(stringResource(R.string.moonlight_forget_pairing), {
                    forgetHost = null; model.forgetPairing(host)
                })
                TvActionButton(stringResource(R.string.files_cancel), { forgetHost = null }, modifier = Modifier.initialDialogFocus().dialogFooterStart())
            }, content = null)
    }
    if (confirmReset) AppDialog(onDismiss = { confirmReset = false },
        title = stringResource(R.string.moonlight_reset_identity),
        hint = stringResource(R.string.moonlight_reset_hint),
        captureInitialFocus = false,
        footer = {
            TvActionButton(stringResource(R.string.moonlight_reset_identity), {
                confirmReset = false; model.resetClientIdentity()
            })
            TvActionButton(stringResource(R.string.files_cancel), { confirmReset = false }, modifier = Modifier.initialDialogFocus().dialogFooterStart())
        }, content = null)
}
