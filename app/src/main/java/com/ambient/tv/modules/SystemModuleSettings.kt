package com.ambient.tv.modules

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.ambient.tv.R
import com.ambient.tv.ui.common.SettingsNavigationRow
import com.ambient.tv.ui.common.AppDialog
import com.ambient.tv.ui.common.TvActionButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun SystemModuleSettingsCard() {
    // No engine of this build can be updated from a package: nothing to show.
    if (SystemModuleHost.supported.isEmpty()) return
    var open by remember { mutableStateOf(false) }
    SettingsNavigationRow(title = stringResource(R.string.module_settings_title), onClick = { open = true })
    if (open) ModuleDialog { open = false }
}

/**
 * "Add system" for a system whose engine is not on this device yet: the same dialog, opened on
 * that engine. After the installation and an app restart the system is set up as usual.
 */
@Composable
internal fun SystemModuleInstallDialog(module: SystemModule, dismiss: () -> Unit) = ModuleDialog(module, dismiss)

/**
 * The engine [system] cannot work without, that is absent right now and that this build can
 * install; null otherwise. Never non-null in the Full build.
 */
internal fun missingEngine(system: com.ambient.tv.ui.common.MediaSystem): SystemModule? =
    engineOf(system)?.takeIf { SystemModuleHost.offered(it) && !SystemModuleAvailability.present(it) }

/** Engines whose absence hides a whole system. Extended with each migrated engine. */
internal fun engineOf(system: com.ambient.tv.ui.common.MediaSystem): SystemModule? = when (system) {
    com.ambient.tv.ui.common.MediaSystem.SPOTIFY -> SystemModule.SPOTIFY
    com.ambient.tv.ui.common.MediaSystem.MOONLIGHT -> SystemModule.MOONLIGHT
    com.ambient.tv.ui.common.MediaSystem.ROMM -> SystemModule.LIBRETRODROID
    com.ambient.tv.ui.common.MediaSystem.TELEGRAM -> SystemModule.MONOGRAM
    com.ambient.tv.ui.common.MediaSystem.YOUTUBE, com.ambient.tv.ui.common.MediaSystem.TRAILERS -> SystemModule.SMARTTUBE
    else -> null
}

@Composable
private fun ModuleDialog(initial: SystemModule? = null, dismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val states by SystemModuleAvailability.states.collectAsState()
    val modules = remember { SystemModuleHost.supported.sortedBy { it.id } }
    var selected by remember { mutableStateOf(initial?.takeIf { it in modules } ?: modules.first()) }
    var installed by remember { mutableStateOf<SystemModuleBuild?>(null) }
    var busy by remember { mutableStateOf(true) }
    var notice by remember { mutableStateOf<Int?>(null) }
    var transfer by remember { mutableStateOf<SystemModuleDownload?>(null) }
    val idle = remember { kotlinx.coroutines.flow.MutableStateFlow(SystemModuleDownload.SEARCHING) }
    val progress by (transfer?.progress ?: idle).collectAsState()
    DisposableEffect(transfer) {
        val active = transfer
        onDispose { active?.cancel() }
    }

    LaunchedEffect(selected) {
        busy = true
        installed = null
        notice = null
        try {
            installed = withContext(Dispatchers.IO) { SystemModuleHost.selected(selected) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            notice = R.string.module_settings_error
        } finally {
            busy = false
        }
    }

    fun action(download: SystemModuleDownload? = null, block: (SystemModule) -> Boolean) {
        if (busy) return
        val module = selected
        transfer = download
        busy = true
        notice = null
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) { block(module) }
                SystemModuleHost.logAction(module, "settings action", changed = result)
                installed = withContext(Dispatchers.IO) { SystemModuleHost.selected(module) }
                notice = when {
                    !result -> R.string.module_settings_no_candidate
                    SystemModuleAvailability.state(module).restartRequired -> R.string.module_settings_restart
                    else -> R.string.module_settings_unchanged
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                SystemModuleHost.logAction(module, "settings action", error = e)
                notice = if (download?.wasCancelled() == true) R.string.module_settings_cancelled else R.string.module_settings_error
            } finally {
                transfer = null
                busy = false
            }
        }
    }

    AppDialog(onDismiss = { if (!busy) dismiss() else transfer?.cancel() }, title = stringResource(R.string.module_settings_title), content = {
        Text(stringResource(R.string.module_settings_description))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            modules.forEach { module ->
                val label = when (module) {
                    SystemModule.SHADERS -> stringResource(R.string.module_settings_shaders)
                    SystemModule.PROJECTM -> "ProjectM"
                    SystemModule.MPV -> "MPV"
                    SystemModule.VLC -> "VLC"
                    SystemModule.SPOTIFY -> "Spotify (Rusty)"
                    SystemModule.MOONLIGHT -> "Moonlight"
                    SystemModule.LIBRETRODROID -> "LibretroDroid"
                    SystemModule.FFMPEG -> "FFmpeg"
                    SystemModule.SMARTTUBE -> "YouTube (J2V8)"
                    SystemModule.MONOGRAM -> "Monogram"
                    else -> module.id
                }
                TvActionButton(
                    text = if (module == selected) "✓ $label" else label,
                    onClick = { selected = module }, enabled = !busy,
                )
            }
        }
        Text(installed?.let { stringResource(R.string.module_settings_installed, it.version) }
            ?: stringResource(R.string.module_settings_no_override))
        val status = states.getValue(selected)
        val stateLabel = when (status.runtime) {
            ModuleRuntimeState.MISSING -> R.string.module_state_missing
            ModuleRuntimeState.BUNDLED_UNVERIFIED -> R.string.module_state_bundled
            ModuleRuntimeState.EXTERNAL_UNVERIFIED -> R.string.module_state_external
            ModuleRuntimeState.ACTIVE_BUNDLED -> R.string.module_state_active_bundled
            ModuleRuntimeState.ACTIVE_EXTERNAL -> R.string.module_state_active_external
            ModuleRuntimeState.FAILED -> R.string.module_state_failed
        }
        Text(stringResource(stateLabel), style = MaterialTheme.typography.bodyMedium)
        if (status.restartRequired) Text(stringResource(R.string.module_settings_restart))
        if (status.selectionError) Text(stringResource(R.string.module_settings_error))
        if (status.incompatibleSelection) Text(stringResource(R.string.module_settings_incompatible_selection), style = MaterialTheme.typography.bodySmall)
        if (selected == SystemModule.SPOTIFY) Text(stringResource(R.string.module_settings_spotify_experimental), style = MaterialTheme.typography.bodySmall)
        if (!SystemModuleHost.downloadsEnabled) Text(stringResource(R.string.module_settings_no_key))
        if (SystemModuleHost.localInstall) Text(stringResource(R.string.module_settings_local), style = MaterialTheme.typography.bodySmall)
        notice?.let { Text(stringResource(it), style = MaterialTheme.typography.bodySmall) }
        TvActionButton(text = stringResource(R.string.module_settings_install),
            enabled = !busy && SystemModuleHost.downloadsEnabled, loading = busy,
            onClick = {
                if (SystemModuleHost.localInstall) action { SystemModuleHost.installLocal(it) != null }
                else {
                    val download = SystemModuleDownload()
                    action(download) { SystemModuleHost.installLatest(it, download) != null }
                }
            })
        if (transfer != null) {
            Text(when (progress) {
                SystemModuleDownload.SEARCHING -> stringResource(R.string.module_settings_searching)
                SystemModuleDownload.VERIFYING -> stringResource(R.string.module_settings_verifying)
                SystemModuleDownload.COMMITTING -> stringResource(R.string.module_settings_committing)
                SystemModuleDownload.CANCELLING -> stringResource(R.string.module_settings_cancelling)
                else -> stringResource(R.string.module_settings_progress, progress)
            }, style = MaterialTheme.typography.bodyMedium)
            TvActionButton(text = stringResource(R.string.module_settings_cancel),
                enabled = progress != SystemModuleDownload.COMMITTING && progress != SystemModuleDownload.CANCELLING,
                onClick = { transfer?.cancel() })
        }
        TvActionButton(text = stringResource(R.string.module_settings_rollback), enabled = !busy && SystemModuleHost.downloadsEnabled,
            onClick = { action { SystemModuleHost.rollback(it) != null } })
        TvActionButton(text = stringResource(R.string.module_settings_remove), enabled = !busy && SystemModuleHost.downloadsEnabled && (installed != null || status.selectionError || status.runtime == ModuleRuntimeState.FAILED),
            onClick = {
                action { module ->
                    SystemModuleHost.remove(module)
                    true
                }
            })
    })
}
