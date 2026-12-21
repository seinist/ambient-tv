package com.ambient.tv.modules

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.ambient.tv.R
import com.ambient.tv.ui.common.AppDialog
import com.ambient.tv.ui.common.TvActionButton
import com.ambient.tv.ui.common.dialogFooterStart
import com.ambient.tv.data.files.TextFileImporter
import com.ambient.tv.util.runBestEffort
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@EntryPoint
@InstallIn(SingletonComponent::class)
interface SystemModuleFileEntryPoint {
    fun textFileImporter(): TextFileImporter
}

/** Where a module bundle comes from; device files are read in place, others are copied first. */
private sealed interface ModuleBundleInput {
    data class Device(val path: String) : ModuleBundleInput
    data class Remote(val source: com.ambient.tv.data.files.FileSource, val path: String) : ModuleBundleInput
    data class Document(val uri: android.net.Uri) : ModuleBundleInput
}

private fun isModuleBundle(entry: com.ambient.tv.data.files.FileEntry): Boolean =
    entry.name.startsWith("ambient-tv-modules-") && entry.name.endsWith(".zip", ignoreCase = true) &&
        entry.size in 0..SystemModuleLocalBundle.MAX_BUNDLE_BYTES

/**
 * Install, update, roll back or remove system libraries. With [only] the dialog handles that one
 * library, e.g. from "Add system" for a system whose engine is missing ([forSystem] names it).
 */
@Composable
internal fun SystemModuleDialog(
    only: SystemModule? = null,
    forSystem: com.ambient.tv.ui.common.MediaSystem? = null,
    /** Installs a bundle file (all modules it holds): opens on the file choice, no single-module actions. */
    fileOnly: Boolean = false,
    dismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val states by SystemModuleAvailability.states.collectAsState()
    val modules = remember(only) { only?.let { listOf(it) } ?: SystemModuleHost.supported.sortedBy { it.id } }
    var selected by remember(only) { mutableStateOf(modules.first()) }
    var installed by remember { mutableStateOf<SystemModuleBuild?>(null) }
    var busy by remember { mutableStateOf(!fileOnly) }
    var notice by remember { mutableStateOf<Int?>(null) }
    var transfer by remember { mutableStateOf<SystemModuleDownload?>(null) }
    var installedLocal by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(fileOnly) }
    var fileSummary by remember { mutableStateOf<String?>(null) }
    // Names of the libraries just installed: asks right away to restart, which activates them.
    var restartPrompt by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val importer = remember(context) {
        EntryPointAccessors.fromApplication(context.applicationContext, SystemModuleFileEntryPoint::class.java).textFileImporter()
    }
    val idle = remember { kotlinx.coroutines.flow.MutableStateFlow(SystemModuleDownload.SEARCHING) }
    val progress by (transfer?.progress ?: idle).collectAsState()
    DisposableEffect(transfer) {
        val active = transfer
        onDispose { active?.cancel() }
    }

    LaunchedEffect(selected) {
        if (fileOnly) return@LaunchedEffect
        busy = true
        installed = null
        notice = null
        try {
            installed = withContext(Dispatchers.IO) { SystemModuleHost.storedSelection(selected) }
            installedLocal = withContext(Dispatchers.IO) { SystemModuleHost.selectedIsLocal(selected) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            notice = R.string.module_settings_error
        } finally {
            busy = false
        }
    }

    val shadersLabel = stringResource(R.string.module_settings_shaders)
    val moduleNames = SystemModule.entries.associateWith { it.displayName(shadersLabel) }

    fun action(download: SystemModuleDownload? = null, block: (SystemModule) -> Boolean) {
        if (busy) return
        val module = selected
        transfer = download
        busy = true
        notice = null
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) { block(module) }
                installed = withContext(Dispatchers.IO) { SystemModuleHost.storedSelection(module) }
                installedLocal = withContext(Dispatchers.IO) { SystemModuleHost.selectedIsLocal(module) }
                notice = when {
                    !result -> R.string.module_settings_no_candidate
                    SystemModuleAvailability.state(module).restartRequired -> R.string.module_settings_restart
                    else -> R.string.module_settings_unchanged
                }
                // A download that changed the selection; rollback and removal keep the inline button.
                if (result && download != null && SystemModuleRequirements.waitsForRestart(module))
                    restartPrompt = moduleNames.getValue(module)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                notice = if (download?.wasCancelled() == true) R.string.module_settings_cancelled else R.string.module_settings_error
            } finally {
                transfer = null
                busy = false
            }
        }
    }

    val fileInstalledText = stringResource(R.string.module_settings_file_installed)
    val fileFailedText = stringResource(R.string.module_settings_file_failed)
    val fileRestartText = stringResource(R.string.module_settings_restart)
    // One bundle installs every library of this app it contains (./build.sh modular-local).
    fun installBundle(input: ModuleBundleInput) {
        if (busy) return
        busy = true
        notice = R.string.module_settings_file_reading
        fileSummary = null
        scope.launch {
            val copy = File(context.cacheDir, "system-module-import/bundle.zip")
            try {
                val results = withContext(Dispatchers.IO) {
                    val bundle = when (input) {
                        is ModuleBundleInput.Device -> File(input.path)
                        is ModuleBundleInput.Remote -> {
                            copy.parentFile?.mkdirs()
                            importer.copyRemoteTo(input.source, input.path, copy, SystemModuleLocalBundle.MAX_BUNDLE_BYTES)
                            copy
                        }
                        is ModuleBundleInput.Document -> {
                            copy.parentFile?.mkdirs()
                            importer.copyUriTo(input.uri, copy, SystemModuleLocalBundle.MAX_BUNDLE_BYTES)
                            copy
                        }
                    }
                    SystemModuleHost.installLocalBundle(bundle)
                }
                installed = withContext(Dispatchers.IO) { SystemModuleHost.storedSelection(selected) }
                installedLocal = withContext(Dispatchers.IO) { SystemModuleHost.selectedIsLocal(selected) }
                val done = results.filter { !it.failed && it.build != null }.map { moduleNames[it.module] ?: it.module.id }
                val failed = results.filter { it.failed || it.build == null }.map { moduleNames[it.module] ?: it.module.id }
                notice = null
                fileSummary = buildList {
                    if (done.isNotEmpty()) add(fileInstalledText.format(done.joinToString(", ")))
                    if (failed.isNotEmpty()) add(fileFailedText.format(failed.joinToString(", ")))
                    if (results.any { SystemModuleAvailability.state(it.module).restartRequired }) add(fileRestartText)
                }.joinToString("\n")
                results.filter { !it.failed && it.build != null && SystemModuleRequirements.waitsForRestart(it.module) }
                    .takeIf { it.isNotEmpty() }
                    ?.let { installedNow -> restartPrompt = installedNow.joinToString(", ") { moduleNames[it.module] ?: it.module.id } }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                timber.log.Timber.w(e, "Module bundle not installed")
                notice = if (e is SystemModuleTrustException) R.string.module_settings_file_invalid else R.string.module_settings_error
            } finally {
                withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) { copy.delete() }
                busy = false
            }
        }
    }
    val documentPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) installBundle(ModuleBundleInput.Document(uri))
    }
    val hasDocumentPicker = remember {
        val intent = android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(android.content.Intent.CATEGORY_OPENABLE).setType("application/zip")
        // Android TV registers a stub that only shows "no app can do this"; it is not a picker.
        context.packageManager.queryIntentActivities(intent, 0)
            .any { it.activityInfo.packageName != "com.android.tv.frameworkpackagestubs" }
    }
    if (picking) {
        val source = remember {
            com.ambient.tv.ui.settings.TextFileImportSource(
                sources = importer.sources(),
                deviceRoots = importer.deviceRoots(),
                hasDeviceAccess = importer::hasDeviceAccess,
                root = importer::root,
                listDevice = { path -> importer.listDevice(path, ::isModuleBundle) },
                listRemote = { fileSource, path -> importer.listRemote(fileSource, path, ::isModuleBundle) },
                pickDevice = { picking = false; installBundle(ModuleBundleInput.Device(it)) },
                pickRemote = { fileSource, path -> picking = false; installBundle(ModuleBundleInput.Remote(fileSource, path)) },
            )
        }
        com.ambient.tv.ui.settings.TextFileImportDialog(
            source,
            stringResource(R.string.module_settings_file_title),
            stringResource(R.string.module_settings_file_empty),
            onSystemPicker = if (hasDocumentPicker) {
                {
                    picking = false
                    runBestEffort { documentPicker.launch(arrayOf("application/zip", "application/octet-stream")) }
                }
            } else null,
            // Leaving the file choice of a file-only dialog before anything happened closes it.
            onDismiss = { picking = false; if (fileOnly && fileSummary == null && notice == null && !busy) dismiss() },
        )
        return
    }

    restartPrompt?.let { names ->
        AppDialog(
            onDismiss = { restartPrompt = null },
            title = stringResource(R.string.module_restart_prompt_title),
            hint = stringResource(R.string.notice_module_installed, names),
            scrollable = false,
            footer = {
                TvActionButton(text = stringResource(R.string.module_restart_later), onClick = { restartPrompt = null },
                    modifier = Modifier.dialogFooterStart())
                TvActionButton(text = stringResource(R.string.module_settings_restart_now),
                    icon = Icons.Filled.RestartAlt,
                    onClick = { com.ambient.tv.data.local.RestartApp.now(context, "activate installed system libraries") })
            },
        )
    }
    if (fileOnly) {
        AppDialog(onDismiss = { if (!busy) dismiss() }, title = stringResource(R.string.module_settings_install_file), content = {
            Text(stringResource(R.string.module_settings_file_hint))
            notice?.let { Text(stringResource(it), style = MaterialTheme.typography.bodySmall) }
            fileSummary?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            if (states.values.any { it.restartRequired }) TvActionButton(text = stringResource(R.string.module_settings_restart_now),
                enabled = !busy, onClick = { com.ambient.tv.data.local.RestartApp.now(context, "apply system library changes") })
            TvActionButton(text = stringResource(R.string.module_settings_install_file), enabled = !busy, loading = busy,
                onClick = { picking = true })
        })
        return
    }
    AppDialog(onDismiss = { if (!busy) dismiss() else transfer?.cancel() }, title = stringResource(R.string.module_settings_title), content = {
        Text(forSystem?.let {
            stringResource(R.string.module_required_intro, com.ambient.tv.ui.common.systemName(it), moduleNames.getValue(selected))
        } ?: stringResource(R.string.module_settings_description))
        if (modules.size > 1) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            modules.forEach { module ->
                TvActionButton(
                    text = moduleNames[module] ?: module.id,
                    onClick = { selected = module }, enabled = !busy, selected = module == selected,
                )
            }
        }
        Text(installed?.let {
            stringResource(if (installedLocal) R.string.module_settings_installed_local else R.string.module_settings_installed, it.version) +
                (SystemModuleVersion.stampMillis(it.version)?.let { _ -> " · " + SystemModuleVersion.display(it.version) } ?: "")
        } ?: stringResource(R.string.module_settings_no_override))
        val status = states.getValue(selected)
        Text(stringResource(systemModuleStateLabel(selected, status)), style = MaterialTheme.typography.bodyMedium)
        if (status.restartRequired) Text(stringResource(R.string.module_settings_restart))
        // Closing the app is no restart while background playback keeps the process alive.
        if (states.values.any { it.restartRequired }) TvActionButton(text = stringResource(R.string.module_settings_restart_now),
            enabled = !busy, onClick = { com.ambient.tv.data.local.RestartApp.now(context, "apply system library changes") })
        if (status.selectionError) Text(stringResource(R.string.module_settings_error))
        if (status.incompatibleSelection) Text(stringResource(R.string.module_settings_incompatible_selection), style = MaterialTheme.typography.bodySmall)
        if (selected == SystemModule.SPOTIFY) Text(stringResource(R.string.module_settings_spotify_experimental), style = MaterialTheme.typography.bodySmall)
        if (!SystemModuleHost.downloadsEnabled) Text(stringResource(R.string.module_settings_no_key))
        notice?.let { Text(stringResource(it), style = MaterialTheme.typography.bodySmall) }
        fileSummary?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        TvActionButton(text = stringResource(R.string.module_settings_install),
            enabled = !busy && SystemModuleHost.downloadsEnabled, loading = busy,
            onClick = {
                val download = SystemModuleDownload()
                action(download) { SystemModuleHost.installLatest(it, download) != null }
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
        // Bundles from ./build.sh modular-local; signed with this APK's key, no download needed.
        TvActionButton(text = stringResource(R.string.module_settings_install_file), enabled = !busy,
            onClick = { picking = true })
        TvActionButton(text = stringResource(R.string.module_settings_rollback), enabled = !busy,
            onClick = { action { SystemModuleHost.rollback(it) != null } })
        TvActionButton(text = stringResource(R.string.module_settings_remove), enabled = !busy && (installed != null || status.selectionError || status.runtime == ModuleRuntimeState.FAILED),
            onClick = {
                action { module ->
                    SystemModuleHost.remove(module)
                    true
                }
            })
    })
}
