package com.ambient.tv.ui.settings

import android.content.ClipData
import com.ambient.tv.ui.common.dialogFooterStart
import androidx.compose.foundation.focusable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.ambient.tv.R
import com.ambient.tv.diagnostics.DiagnosticLevel
import com.ambient.tv.diagnostics.DiagnosticLog
import com.ambient.tv.diagnostics.DiagnosticViewerEntry
import com.ambient.tv.diagnostics.DiagnosticViewerSnapshot
import com.ambient.tv.ui.common.AppDialog
import com.ambient.tv.ui.common.TvActionButton
import com.ambient.tv.ui.common.TvChip
import com.ambient.tv.ui.common.TvTextField
import com.ambient.tv.ui.common.TvLazyColumn
import com.ambient.tv.ui.common.overlayLazyScrollbar
import com.ambient.tv.ui.mobile.LocalHandheldUi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class LogViewerSeverity {
    ALL, ERRORS, WARNINGS, INFORMATION;

    fun includes(priority: Int): Boolean = when (this) {
        ALL -> true
        ERRORS -> priority >= DiagnosticLevel.ERROR
        WARNINGS -> priority == DiagnosticLevel.WARN
        INFORMATION -> priority < DiagnosticLevel.WARN
    }
}

/**
 * TV/phone diagnostic viewer. No new logger or persistent state is created here.
 * File access and parsing run only while the viewer is open and always on Dispatchers.IO.
 */
@Composable
internal fun DiagnosticLogViewer(
    loggingEnabled: Boolean,
    onExport: () -> Unit,
    onDismiss: () -> Unit,
    /** The full log ZIP on the home network (QR code), as in the diagnostics settings. */
    onShareNetwork: (() -> Unit)? = null,
    readSnapshot: (String?) -> DiagnosticViewerSnapshot? = DiagnosticLog::viewerSnapshot,
) {
    var entries by remember { mutableStateOf<List<DiagnosticViewerEntry>>(emptyList()) }
    var pendingEntries by remember { mutableStateOf<List<DiagnosticViewerEntry>?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var severity by remember { mutableStateOf(LogViewerSeverity.ALL) }
    var sourceTag by remember { mutableStateOf<String?>(null) }
    var openedEntry by remember { mutableStateOf<DiagnosticViewerEntry?>(null) }
    var returnToEntryKey by remember { mutableStateOf<String?>(null) }
    val returnToEntryFocus = remember { FocusRequester() }
    val detailFocus = remember { FocusRequester() }
    val detailScroll = rememberScrollState()
    val clipboard = LocalClipboard.current
    var focusedEntryKey by remember { mutableStateOf<String?>(null) }
    var refreshGeneration by remember { mutableIntStateOf(0) }
    val scroll = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val handheld = LocalHandheldUi.current

    // Version checks are metadata-only; up to 3 MiB are parsed only when the files change.
    // Freeze an actively browsed list to avoid new events pushing away DPAD focus.
    LaunchedEffect(refreshGeneration) {
        var lastRevision: String? = null
        var firstRead = true
        while (isActive) {
            val snapshot = withContext(Dispatchers.IO) { readSnapshot(lastRevision) }
            if (snapshot != null) {
                lastRevision = snapshot.revision
                if (firstRead || entries.isEmpty() ||
                    (scroll.firstVisibleItemIndex == 0 && scroll.firstVisibleItemScrollOffset == 0 &&
                        focusedEntryKey == null && openedEntry == null)
                ) {
                    entries = snapshot.entries
                    pendingEntries = null
                } else {
                    pendingEntries = snapshot.entries
                }
            }
            firstRead = false
            loaded = true
            delay(2_500)
        }
    }

    val tags = remember(entries) { entries.map { it.tag }.distinct().sorted() }
    val filtered = remember(entries, query, severity, sourceTag) {
        val needle = query.trim()
        entries.filter { entry ->
            severity.includes(entry.priority) &&
                (sourceTag == null || sourceTag == entry.tag) &&
                (needle.isEmpty() ||
                    entry.tag.contains(needle, ignoreCase = true) ||
                    entry.thread.contains(needle, ignoreCase = true) ||
                    entry.message.contains(needle, ignoreCase = true) ||
                    entry.timestamp.contains(needle, ignoreCase = true))
        }
    }


    // Filters are regular list stages rather than permanent headers. On a landscape phone the
    // keyboard and dialog footer would otherwise leave no room for log entries. The same
    // TV-aware lazy list handles vertical navigation, wrapping and its optional scrollbar.
    LaunchedEffect(tags) {
        if (sourceTag != null && sourceTag !in tags) sourceTag = null
    }
    // Content swaps within one AppDialog: no second Android window and no focus handoff race.
    LaunchedEffect(openedEntry, returnToEntryKey) {
        val requester = if (openedEntry != null) detailFocus
            else if (returnToEntryKey != null) returnToEntryFocus
            else null
        if (requester != null) {
            repeat(10) {
                withFrameNanos { }
                if (runCatching { requester.requestFocus() }.getOrDefault(false)) {
                    // Keep the stable FocusRequester attached to the restored row: removing it
                    // immediately can itself trigger a new focus handoff during recomposition.
                    return@LaunchedEffect
                }
            }
        }
    }
    LaunchedEffect(openedEntry?.key) {
        detailScroll.scrollTo(0)
    }


    AppDialog(
        onDismiss = { if (openedEntry != null) openedEntry = null else onDismiss() },
        title = openedEntry?.let { "${it.levelLetter} · ${it.tag}" }
            ?: stringResource(R.string.diagnostics_viewer_title),
        hint = openedEntry?.let { "${it.timestamp} · ${it.thread}" }
            ?: stringResource(if (loggingEnabled) R.string.diagnostics_viewer_hint else R.string.diagnostics_viewer_disabled),
        fillHeight = true,
        scrollable = false,
        widthFraction = if (handheld) null else 0.84f,
        maxWidth = 1120.dp,
        maxHeightFraction = 0.94f,
        header = {
            // Compact counter is always visible even when LazyColumn virtualizes its children.
            if (openedEntry == null) Text(
                stringResource(R.string.diagnostics_viewer_count, filtered.size, entries.size),
                modifier = Modifier.testTag("diagnostics-count"),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        footer = {
            if (openedEntry != null) {
                val entry = checkNotNull(openedEntry)
                TvActionButton(
                    text = stringResource(R.string.diagnostics_viewer_copy),
                    modifier = Modifier.testTag("diagnostics-copy"),
                    onClick = {
                        scope.launch {
                            runCatching {
                                clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(null, entry.copyText())))
                            }.onFailure { if (it is CancellationException) throw it }
                                .onSuccess {
                                    com.ambient.tv.notifications.AppNotifications.post(com.ambient.tv.notifications.AppNotice(
                                        key = "diagnostics-copied", message = R.string.diagnostics_viewer_copied,
                                        phase = com.ambient.tv.notifications.NoticePhase.SUCCESS, kind = com.ambient.tv.notifications.NoticeKind.SETTINGS,
                                    ))
                                }
                        }
                    },
                )
                TvActionButton(text = stringResource(R.string.back), modifier = (Modifier.testTag("diagnostics-detail-back")).dialogFooterStart(), onClick = { openedEntry = null })
            } else {
                TvActionButton(
                    text = stringResource(R.string.diagnostics_viewer_refresh),
                    modifier = Modifier.testTag("diagnostics-refresh"),
                    onClick = {
                        pendingEntries?.let { entries = it }
                        pendingEntries = null
                        refreshGeneration++
                        scope.launch { scroll.scrollToItem(0) }
                    },
                )
                if (!handheld) TvActionButton(text = stringResource(R.string.diagnostics_viewer_export), onClick = onExport)
                if (!handheld && onShareNetwork != null) TvActionButton(text = stringResource(R.string.diagnostics_share_network), onClick = onShareNetwork)
                TvActionButton(text = stringResource(R.string.back), modifier = (Modifier.testTag("diagnostics-close")).dialogFooterStart(), onClick = onDismiss)
            }
        },
    ) {
        if (openedEntry == null) {
            TvLazyColumn(
                modifier = Modifier.fillMaxSize().testTag("diagnostics-list").overlayLazyScrollbar(scroll),
                state = scroll,
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(bottom = 12.dp),
            ) {
                item(key = "diagnostics-search") {
                    TvTextField(
                        value = query,
                        onValueChange = { query = it.take(120) },
                        label = stringResource(R.string.diagnostics_viewer_search),
                        modifier = Modifier.fillMaxWidth().testTag("diagnostics-search"),
                    )
                }
                item(key = "diagnostics-severity") {
                    LazyRow(
                        modifier = Modifier.fillMaxWidth().testTag("diagnostics-severity").focusGroup(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(LogViewerSeverity.entries, key = { it.name }) { option ->
                            val title = stringResource(when (option) {
                                LogViewerSeverity.ALL -> R.string.diagnostics_viewer_all
                                LogViewerSeverity.ERRORS -> R.string.diagnostics_viewer_errors
                                LogViewerSeverity.WARNINGS -> R.string.diagnostics_viewer_warnings
                                LogViewerSeverity.INFORMATION -> R.string.diagnostics_viewer_info
                            })
                            TvChip(
                                text = title,
                                modifier = Modifier.testTag("diagnostics-severity-${option.name}"),
                                selected = severity == option,
                                onClick = { severity = option },
                            )
                        }
                    }
                }
                if (tags.isNotEmpty()) item(key = "diagnostics-sources") {
                    LazyRow(
                        modifier = Modifier.fillMaxWidth().testTag("diagnostics-sources").focusGroup(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        item(key = "all-tags") {
                            TvChip(
                                text = stringResource(R.string.diagnostics_viewer_all_sources),
                                selected = sourceTag == null,
                                onClick = { sourceTag = null },
                            )
                        }
                        items(tags, key = { it }) { tag ->
                            TvChip(
                                text = tag,
                                modifier = Modifier.testTag("diagnostics-source-$tag"),
                                selected = sourceTag == tag,
                                onClick = { sourceTag = tag },
                            )
                        }
                    }
                }
                if (pendingEntries != null) item(key = "diagnostics-pending") {
                    Text(
                        stringResource(R.string.diagnostics_viewer_updates_pending),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                if (handheld) item(key = "diagnostics-export") {
                    TvActionButton(
                        text = stringResource(R.string.diagnostics_viewer_export),
                        onClick = onExport,
                        fillWidth = true,
                    )
                }
                if (handheld && onShareNetwork != null) item(key = "diagnostics-share-network") {
                    TvActionButton(
                        text = stringResource(R.string.diagnostics_share_network),
                        onClick = onShareNetwork,
                        fillWidth = true,
                    )
                }
                when {
                    !loaded -> item(key = "diagnostics-loading") {
                        Text(stringResource(R.string.diagnostics_viewer_loading))
                    }
                    filtered.isEmpty() -> item(key = "diagnostics-empty") {
                        Text(
                            stringResource(if (entries.isEmpty()) R.string.diagnostics_viewer_empty else R.string.diagnostics_viewer_no_matches),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    else -> items(filtered, key = { it.key }) { entry ->
                        TvActionButton(
                            text = "${entry.timestamp.substringAfter(' ')}  ${entry.levelLetter}  ${entry.tag} · ${entry.headline.take(110)}",
                            fillWidth = true,
                            modifier = Modifier
                                .then(if (entry.key == returnToEntryKey) Modifier.focusRequester(returnToEntryFocus) else Modifier)
                                .testTag("diagnostics-entry:${entry.key}")
                                .onFocusChanged { focus ->
                                    if (focus.isFocused) focusedEntryKey = entry.key
                                    else if (focusedEntryKey == entry.key) focusedEntryKey = null
                                },
                            onClick = {
                                returnToEntryKey = entry.key
                                openedEntry = entry
                            },
                        )
                    }
                }
            }
        } else {
            val entry = checkNotNull(openedEntry)
            // A long stack trace must be scrollable with DPAD as well as touch. At its boundaries
            // the direction key is free to move focus to the dialog's regular controls.
            Column(
                Modifier.fillMaxSize().focusRequester(detailFocus)
                    .onPreviewKeyEvent { event ->
                        if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        val destination = when (event.key) {
                            Key.DirectionDown -> (detailScroll.value + 180).coerceAtMost(detailScroll.maxValue)
                            Key.DirectionUp -> (detailScroll.value - 180).coerceAtLeast(0)
                            else -> return@onPreviewKeyEvent false
                        }
                        if (destination == detailScroll.value) return@onPreviewKeyEvent false
                        scope.launch { detailScroll.animateScrollTo(destination) }
                        true
                    }
                    .focusable()
                    .verticalScroll(detailScroll),
            ) {
                Text(
                    text = entry.message,
                    modifier = Modifier.fillMaxWidth(),
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                )
            }
        }
    }
}
