package com.ambient.tv.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ambient.tv.R
import com.ambient.tv.games.GameContentManifest
import com.ambient.tv.games.GameContentOperationState
import com.ambient.tv.games.GameContentOutcome
import com.ambient.tv.games.GameContentStage
import com.ambient.tv.games.GameContentPackage
import com.ambient.tv.games.GameContentPolicy
import com.ambient.tv.games.GameSystems
import com.ambient.tv.ui.common.*
import com.ambient.tv.ui.mobile.LocalHandheldUi
import com.ambient.tv.ui.theme.LocalUiTokens
import com.ambient.tv.util.runBestEffort
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
    val operation by installer.operations.state.collectAsStateWithLifecycle()
    val running = operation as? GameContentOperationState.Running
    val finished = operation as? GameContentOperationState.Finished
    var refreshing by remember { mutableStateOf(false) }
    var refreshJob by remember { mutableStateOf<Job?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(true) }
    val handheld = LocalHandheldUi.current
    val busy = refreshing || running != null
    suspend fun reload(refresh: Boolean) {
        val result = installer.catalogue(refresh)
        installed = withContext(Dispatchers.IO) { result.packages.filter(installer::installed).map { it.id }.toSet() }
        manifest = result
    }
    fun refresh() {
        if (busy || loading) return
        refreshing = true
        error = null
        refreshJob = scope.launch {
            try { reload(true) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                timber.log.Timber.w(e, "Game content catalogue refresh failed")
                error = e.localizedMessage ?: e.javaClass.simpleName
            }
            finally { refreshing = false }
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
    // Operations survive navigation; refresh package receipts both on re-entry and completion.
    LaunchedEffect(running != null, current) {
        if (running == null && current != null) {
            installed = withContext(Dispatchers.IO) { current.packages.filter(installer::installed).map { it.id }.toSet() }
        }
    }
    pending?.let { p ->
        val dependencies = current?.let { GameContentPolicy.ordered(it, p.id) }.orEmpty()
        val downloadBytes = dependencies.sumOf { it.bytes }
        AppDialog(
            onDismiss = { pending = null },
            title = p.title,
            hint = if (removing) stringResource(R.string.games_content_remove_hint)
                else stringResource(R.string.games_content_confirm, downloadBytes / (1024.0 * 1024.0)),
            captureInitialFocus = false,
            footer = {
                if (removing && p.kind == "playable") TvActionButton(stringResource(R.string.games_content_remove), onClick = {
                    if (installer.startRemoval(p)) pending = null
                })
                TvActionButton(stringResource(if (p.id in installed) R.string.games_content_repair else R.string.games_content_install),
                    enabled = !busy && current != null && installer.compatible(p), onClick = {
                    if (current != null && installer.startInstall(current, p)) pending = null
                }, modifier = if (!removing) Modifier.initialDialogFocus() else Modifier, prominent = !removing)
                TvActionButton(stringResource(R.string.files_cancel), onClick = { pending = null },
                    modifier = (if (removing) Modifier.initialDialogFocus() else Modifier).dialogFooterStart())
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
    val visible = remember(current, query) {
        current?.packages.orEmpty().filter {
            query.isBlank() || it.title.contains(query, true) || it.system.contains(query, true) ||
                GameSystems.byId(it.system)?.name?.contains(query, true) == true || it.cores.any { core -> core.contains(query, true) }
        }.sortedWith(compareBy<GameContentPackage> { it.kind != "playable" }.thenBy { it.title.lowercase() })
    }
    Column(modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(LocalUiTokens.current.compactGap)) {
        TvLazyColumn(
            modifier = Modifier.weight(1f),
            allowUpExit = true,
            wrapVerticalFocus = false,
            verticalArrangement = Arrangement.spacedBy(LocalUiTokens.current.compactGap),
        ) {
            item(key = "catalogue-heading") {
                SettingsSubheader(breadcrumb.lastOrNull() ?: stringResource(R.string.games_content_title), firstInContent = true)
                SettingsHint(stringResource(R.string.games_content_hint))
                SettingsHint(stringResource(R.string.games_content_upstream))
                TvTextField(query, { query = it }, stringResource(R.string.games_content_search))
                SettingsActionRow {
                    TvActionButton(stringResource(R.string.games_content_refresh), enabled = !busy && !loading,
                        loading = refreshing, onClick = ::refresh)
                }
                if (loading) SettingsHint(stringResource(R.string.games_content_working))
            }
            if (!loading && visible.isEmpty()) item(key = "catalogue-empty") { SettingsHint(stringResource(R.string.games_content_empty)) }
            items(visible, key = { it.id }) { p ->
                val isInstalled = p.id in installed
                val compatible = installer.compatible(p)
                SettingsNavigationRow(
                    title = p.title,
                    summary = listOf(GameSystems.byId(p.system)?.name ?: p.system,
                        stringResource(if (p.kind == "support") R.string.games_content_support else R.string.games_content_playable),
                        stringResource(R.string.games_content_size, p.bytes / (1024.0 * 1024.0))).joinToString(" · "),
                    value = stringResource(when {
                        running?.id == p.id -> R.string.games_content_working
                        isInstalled -> R.string.games_content_installed
                        !compatible -> R.string.games_content_incompatible
                        else -> R.string.games_content_install
                    }),
                    enabled = !busy && !loading && (compatible || (isInstalled && p.kind == "playable")),
                    onClick = { removing = isInstalled && p.kind == "playable"; pending = p },
                )
            }
        }
        // A selected package may be hundreds of rows below the catalogue header.
        // Keep the active operation and terminal result visible outside the scrolling list.
        val cancelFocus = remember { FocusRequester() }
        LaunchedEffect(running?.id, finished?.id, refreshing) {
            if (!handheld && (running != null || finished != null || refreshing)) {
                withFrameNanos { }
                runBestEffort { cancelFocus.requestFocus() }
            }
        }
        if (running != null) {
            val step = running.progress
            val message = when (step.stage) {
                GameContentStage.CHECKING -> stringResource(R.string.games_content_checking)
                GameContentStage.DOWNLOADING -> stringResource(R.string.games_content_progress, step.percent ?: 0)
                GameContentStage.EXTRACTING -> stringResource(R.string.games_content_extracting)
                GameContentStage.INDEXING -> stringResource(R.string.games_content_indexing)
                GameContentStage.REMOVING -> stringResource(R.string.games_content_removing)
            }
            StatusLine(title = running.title, text = "${step.title} · $message", tone = StatusTone.INFO)
            SettingsActionRow {
                TvActionButton(stringResource(R.string.files_cancel), onClick = installer.operations::cancel,
                    modifier = Modifier.focusRequester(cancelFocus))
            }
        } else if (refreshing) {
            StatusLine(text = stringResource(R.string.games_content_working))
            SettingsActionRow {
                TvActionButton(stringResource(R.string.files_cancel), onClick = { refreshJob?.cancel() },
                    modifier = Modifier.focusRequester(cancelFocus))
            }
        } else if (finished != null) {
            val message = when (finished.outcome) {
                GameContentOutcome.SUCCESS -> stringResource(if (finished.removing) R.string.games_content_removed else R.string.games_content_completed)
                GameContentOutcome.CANCELLED -> stringResource(R.string.games_content_cancelled)
                GameContentOutcome.FAILED -> stringResource(R.string.games_content_failed, finished.error.orEmpty())
            }
            StatusLine(title = finished.title, text = message, tone = when (finished.outcome) {
                GameContentOutcome.SUCCESS -> StatusTone.OK
                GameContentOutcome.CANCELLED -> StatusTone.WARNING
                GameContentOutcome.FAILED -> StatusTone.ERROR
            })
            SettingsActionRow {
                TvActionButton(stringResource(R.string.games_content_dismiss), onClick = installer.operations::dismiss,
                    modifier = Modifier.focusRequester(cancelFocus))
            }
        }
        error?.let { StatusLine(tone = StatusTone.ERROR, text = it) }
    }
}
