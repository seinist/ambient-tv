package com.ambient.tv.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.ambient.tv.R
import com.ambient.tv.games.GameContentManifest
import com.ambient.tv.games.GameContentPackage
import com.ambient.tv.games.GameContentPolicy
import com.ambient.tv.games.GameSystems
import com.ambient.tv.ui.common.*
import com.ambient.tv.ui.mobile.LocalHandheldUi
import com.ambient.tv.ui.theme.LocalUiTokens
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Catalogue metadata is authenticated before rows or downloads are exposed. */
@Composable
internal fun GameContentSettings(modifier: Modifier, breadcrumb: List<String>, focusContent: () -> Unit) {
    val installer = gamesEntryPoint().contentInstaller()
    val scope = rememberCoroutineScope()
    var manifest by remember { mutableStateOf<GameContentManifest?>(null) }
    var installed by remember { mutableStateOf(emptySet<String>()) }
    var query by rememberSaveable { mutableStateOf("") }
    var pending by remember { mutableStateOf<GameContentPackage?>(null) }
    var removing by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var operation by remember { mutableStateOf<Job?>(null) }
    var progress by remember { mutableStateOf<Float?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    val handheld = LocalHandheldUi.current
    suspend fun reload(refresh: Boolean) {
        val result = installer.catalogue(refresh)
        installed = withContext(Dispatchers.IO) { result.packages.filter(installer::installed).map { it.id }.toSet() }
        manifest = result
    }
    fun perform(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        progress = null
        error = null
        operation = scope.launch {
            try { action() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.localizedMessage ?: e.javaClass.simpleName }
            finally {
                // A cancelled package may already have published a dependency.
                withContext(NonCancellable) {
                    manifest?.let { current ->
                        installed = withContext(Dispatchers.IO) { current.packages.filter(installer::installed).map { it.id }.toSet() }
                    }
                }
                busy = false
                progress = null
            }
        }
    }
    LaunchedEffect(Unit) {
        try { reload(false) }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { error = e.localizedMessage ?: e.javaClass.simpleName }
        finally { loading = false }
        if (!handheld) { withFrameNanos { }; focusContent() }
    }
    val current = manifest
    pending?.let { p ->
        val dependencies = current?.let { GameContentPolicy.ordered(it, p.id) }.orEmpty()
        val downloadBytes = dependencies.filterNot { it.id in installed }.sumOf { it.bytes }
        AppDialog(
            onDismiss = { pending = null },
            title = p.title,
            hint = if (removing) stringResource(R.string.games_content_remove_hint)
                else stringResource(R.string.games_content_confirm, downloadBytes / (1024.0 * 1024.0)),
            captureInitialFocus = false,
            footer = {
                if (removing && p.kind == "playable") TvActionButton(stringResource(R.string.games_content_remove), onClick = {
                    pending = null
                    perform { installer.uninstall(p); reload(false) }
                })
                TvActionButton(stringResource(if (p.id in installed) R.string.games_content_repair else R.string.games_content_install),
                    enabled = installer.compatible(p), onClick = {
                    pending = null
                    perform {
                        if (current != null) installer.install(current, p.id) { progress = it }
                        reload(false)
                    }
                })
                TvActionButton(stringResource(R.string.files_cancel), onClick = { pending = null },
                    modifier = Modifier.initialDialogFocus().dialogFooterStart())
            },
            content = if (removing) null else ({
                dependencies.forEach { item ->
                    SettingsSubheader(item.title)
                    SettingsHint(item.license)
                    SettingsHint(item.licenseUrl)
                }
                SettingsHint(stringResource(R.string.games_content_upstream))
            }),
        )
    }
    TvLazyColumn(
        modifier = modifier.fillMaxSize(),
        allowUpExit = true,
        verticalArrangement = Arrangement.spacedBy(LocalUiTokens.current.compactGap),
    ) {
        item(key = "catalogue-heading") {
            SettingsSubheader(breadcrumb.lastOrNull() ?: stringResource(R.string.games_content_title), firstInContent = true)
            SettingsHint(stringResource(R.string.games_content_hint))
            SettingsHint(stringResource(R.string.games_content_upstream))
            TvTextField(query, { query = it }, stringResource(R.string.games_content_search))
            SettingsActionRow {
                TvActionButton(stringResource(R.string.games_content_refresh), enabled = !busy && !loading,
                    loading = busy && progress == null, onClick = { perform { reload(true) } })
                if (busy) {
                    TvActionButton(stringResource(R.string.files_cancel), onClick = { operation?.cancel() })
                }
            }
            if (loading || busy) SettingsHint(progress?.let {
                stringResource(R.string.games_content_progress, (it.coerceIn(0f, 1f) * 100).toInt())
            } ?: stringResource(R.string.games_content_working))
            error?.let { StatusLine(tone = StatusTone.ERROR, text = it) }
        }
        val visible = current?.packages.orEmpty().filter {
            query.isBlank() || it.title.contains(query, true) || it.system.contains(query, true) ||
                GameSystems.byId(it.system)?.name?.contains(query, true) == true || it.cores.any { core -> core.contains(query, true) }
        }.sortedWith(compareBy<GameContentPackage> { it.kind != "playable" }.thenBy { it.title.lowercase() })
        if (!loading && visible.isEmpty()) item(key = "catalogue-empty") { SettingsHint(stringResource(R.string.games_content_empty)) }
        items(visible, key = { it.id }) { p ->
            val isInstalled = p.id in installed
            SettingsNavigationRow(
                title = p.title,
                summary = listOf(GameSystems.byId(p.system)?.name ?: p.system,
                    stringResource(if (p.kind == "support") R.string.games_content_support else R.string.games_content_playable),
                    stringResource(R.string.games_content_size, p.bytes / (1024.0 * 1024.0))).joinToString(" · "),
                value = stringResource(if (isInstalled) R.string.games_content_installed else R.string.games_content_install),
                enabled = !busy && !loading && (installer.compatible(p) || (isInstalled && p.kind == "playable")),
                onClick = { removing = isInstalled && p.kind == "playable"; pending = p },
            )
        }
    }
}
