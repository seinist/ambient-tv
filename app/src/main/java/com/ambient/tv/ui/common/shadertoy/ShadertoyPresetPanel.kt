package com.ambient.tv.ui.common.shadertoy

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.ambient.tv.R
import com.ambient.tv.ui.common.LocalRightPanelScrollbarFocus
import com.ambient.tv.ui.common.PlayerIconButton
import com.ambient.tv.ui.common.RightPanelChoice
import com.ambient.tv.ui.common.RightPanelSectionTitle
import com.ambient.tv.ui.common.RightSideLazyPanel
import com.ambient.tv.ui.common.TvChip
import com.ambient.tv.ui.common.TvTextField
import com.ambient.tv.ui.common.playerPanelFocusKey
import com.ambient.tv.ui.common.rightPanelScrollbarReturn

/** Which page of the Shadertoy panel is open. */
enum class ShadertoyPanelView { PRESETS, SETTINGS, SEARCH }

/** The player's Shadertoy panel: built like projectM's, plus the Shadertoy.com search. */
@Composable
fun ShadertoyPresetPanel(
    browser: ShadertoyBrowser,
    view: ShadertoyPanelView,
    onBack: () -> Unit,
    onOpen: (ShadertoyPanelView) -> Unit,
    modifier: Modifier = Modifier,
) {
    val navigation = com.ambient.tv.ui.common.LocalPlayerPanelNavigation.current
    val requestInitialFocus = remember(view) { navigation?.restoreKey == null }
    val displayLines = LocalView.current.display?.mode?.let { minOf(it.physicalWidth, it.physicalHeight) } ?: 0
    RightSideLazyPanel(
        title = stringResource(when (view) {
            ShadertoyPanelView.PRESETS -> R.string.player_visualizer
            ShadertoyPanelView.SETTINGS -> R.string.projectm_display_settings
            ShadertoyPanelView.SEARCH -> R.string.shadertoy_search
        }),
        subtitle = "Shadertoy",
        onBack = onBack,
        modifier = modifier,
        closeInsteadOfBack = false,
        requestHeaderFocus = requestInitialFocus || navigation?.restoreFailed == true,
        onOutsideTap = navigation?.let { nav -> { nav.close() } } ?: onBack,
    ) {
        when (view) {
            ShadertoyPanelView.PRESETS -> presetsView(browser, onOpen)
            ShadertoyPanelView.SETTINGS -> settingsView(browser, displayLines)
            ShadertoyPanelView.SEARCH -> searchView(browser)
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.presetsView(
    browser: ShadertoyBrowser,
    onOpen: (ShadertoyPanelView) -> Unit,
) {
    item("current") {
        val current = browser.preset(browser.currentKey)
        Column(
            modifier = Modifier.fillMaxWidth()
                .background(
                    Brush.linearGradient(listOf(
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
                        MaterialTheme.colorScheme.surface.copy(alpha = 0.5f),
                    )),
                    RoundedCornerShape(18.dp),
                )
                .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.22f), RoundedCornerShape(18.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                stringResource(R.string.projectm_current_preset),
                color = MaterialTheme.colorScheme.primary,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                current?.name ?: stringResource(R.string.player_visualizer),
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 20.sp,
                lineHeight = 26.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            current?.let { Text(presetCredit(it), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp) }
            if (current != null && browser.failedKey == current.key) {
                Text(stringResource(R.string.shadertoy_compile_failed, current.name), color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
            }
            com.ambient.tv.ui.common.VisualizerPresetSkipRow(
                focusPrefix = "shadertoy",
                enabled = browser.presets().size > 1,
                onPrevious = { browser.skipPrevious() },
                onNext = { browser.skipNext() },
                itemModifier = { Modifier.shadertoyScrollbarTarget() },
            )
            TvChip(
                text = stringResource(if (browser.locked) R.string.projectm_unlock else R.string.projectm_lock),
                icon = if (browser.locked) Icons.Filled.Lock else Icons.Filled.LockOpen,
                selected = browser.locked,
                onClick = { browser.locked = !browser.locked },
                modifier = Modifier.shadertoyScrollbarTarget().playerPanelFocusKey("shadertoy:lock"),
            )
        }
    }
    item("settings_toggle") {
        com.ambient.tv.ui.common.PlayerPanelEntry(
            title = stringResource(R.string.projectm_display_settings),
            value = "${browser.intervalSeconds} s · ${shadertoyResolutionLabel(browser.resolutionKey, browser.renderLines)} · " +
                stringResource(R.string.shadertoy_fps_value, browser.fps),
            icon = Icons.Filled.GraphicEq,
            onClick = { onOpen(ShadertoyPanelView.SETTINGS) },
            modifier = Modifier.shadertoyScrollbarTarget(),
        )
    }
    item("search_toggle") {
        com.ambient.tv.ui.common.PlayerPanelEntry(
            title = stringResource(R.string.shadertoy_search),
            value = stringResource(R.string.shadertoy_search_summary),
            icon = Icons.Filled.Search,
            onClick = { onOpen(ShadertoyPanelView.SEARCH) },
            modifier = Modifier.shadertoyScrollbarTarget(),
        )
    }
    val presets = browser.presets()
    item("presets_heading") {
        Row(
            Modifier.fillMaxWidth().padding(top = 12.dp, start = 4.dp, end = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RightPanelSectionTitle(stringResource(R.string.shadertoy_presets))
            Text(presets.size.toString(), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
        }
    }
    item("filters") {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TvChip(
                text = stringResource(R.string.settings_projectm_all_presets),
                selected = browser.filter == ShadertoySettings.FILTER_ALL,
                onClick = { browser.applyFilter(ShadertoySettings.FILTER_ALL) },
                modifier = Modifier.playerPanelFocusKey("shadertoy:filter_all"),
            )
            TvChip(
                text = stringResource(R.string.settings_projectm_favorites_only),
                icon = Icons.Filled.FavoriteBorder,
                selected = browser.filter == ShadertoySettings.FILTER_FAVORITES,
                onClick = { browser.applyFilter(ShadertoySettings.FILTER_FAVORITES) },
                modifier = Modifier.playerPanelFocusKey("shadertoy:filter_favorites"),
            )
            TvChip(
                text = stringResource(R.string.shadertoy_filter_downloaded),
                icon = Icons.Filled.DownloadDone,
                selected = browser.filter == ShadertoySettings.FILTER_DOWNLOADED,
                onClick = { browser.applyFilter(ShadertoySettings.FILTER_DOWNLOADED) },
                modifier = Modifier.shadertoyScrollbarTarget().playerPanelFocusKey("shadertoy:filter_downloaded"),
            )
        }
    }
    if (presets.isEmpty()) {
        item("empty") {
            Text(
                stringResource(if (browser.hasBuiltIns || browser.filter != ShadertoySettings.FILTER_ALL) R.string.shadertoy_no_presets
                    else R.string.shadertoy_no_builtin_presets),
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 14.sp,
            )
        }
    } else {
        items(presets, key = { it.key }) { preset ->
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RightPanelChoice(
                    text = preset.name,
                    icon = if (preset.key == browser.currentKey) Icons.Filled.GraphicEq else null,
                    subtitle = presetCredit(preset),
                    selected = preset.key == browser.currentKey,
                    onClick = { browser.select(preset) },
                    modifier = Modifier.weight(1f).playerPanelFocusKey("shadertoy:preset:${preset.key}"),
                )
                if (preset.downloaded) {
                    PlayerIconButton(
                        icon = Icons.Filled.Delete,
                        label = stringResource(R.string.shadertoy_delete),
                        onClick = { browser.delete(preset) },
                        modifier = Modifier.playerPanelFocusKey("shadertoy:delete:${preset.key}"),
                    )
                }
                PlayerIconButton(
                    icon = if (browser.isFavorite(preset.key)) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                    label = stringResource(if (browser.isFavorite(preset.key)) R.string.projectm_remove_favorite else R.string.projectm_favorite),
                    onClick = { browser.toggleFavorite(preset.key) },
                    selected = browser.isFavorite(preset.key),
                    modifier = Modifier.shadertoyScrollbarTarget().playerPanelFocusKey("shadertoy:favorite:${preset.key}"),
                )
            }
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.settingsView(browser: ShadertoyBrowser, displayLines: Int) {
    item("preset_name") {
        ShadertoyOptionRow(
            stringResource(R.string.settings_projectm_show_preset_name),
            stringResource(R.string.settings_projectm_show_preset_name_hint),
        ) {
            TvChip(text = stringResource(R.string.player_off), selected = !browser.showPresetName, onClick = { browser.showPresetName = false })
            TvChip(text = stringResource(R.string.player_on), selected = browser.showPresetName, onClick = { browser.showPresetName = true })
        }
    }
    item("order") {
        ShadertoyOptionRow(stringResource(R.string.settings_projectm_order)) {
            TvChip(text = stringResource(R.string.settings_projectm_order_list), selected = !browser.shuffle, onClick = { browser.shuffle = false })
            TvChip(text = stringResource(R.string.settings_projectm_order_shuffle), selected = browser.shuffle, onClick = { browser.shuffle = true })
        }
    }
    item("interval") {
        ShadertoyOptionRow(stringResource(R.string.settings_projectm_interval)) {
            SHADERTOY_INTERVALS.forEach { seconds ->
                TvChip(
                    text = stringResource(R.string.settings_projectm_seconds, seconds),
                    selected = browser.intervalSeconds == seconds,
                    onClick = { browser.setInterval(seconds) },
                )
            }
        }
    }
    item("resolution") {
        ShadertoyOptionRow(stringResource(R.string.settings_projectm_resolution), stringResource(R.string.shadertoy_resolution_hint)) {
            ShadertoyResolution.options(displayLines).forEach { key ->
                TvChip(
                    text = shadertoyResolutionLabel(key, if (key == ShadertoyResolution.AUTO) browser.renderLines else 0),
                    selected = ShadertoyResolution.displayedKey(browser.resolutionKey, displayLines) == key,
                    onClick = { browser.setResolution(key) },
                )
            }
        }
    }
    item("fps") {
        ShadertoyOptionRow(stringResource(R.string.shadertoy_fps), stringResource(R.string.shadertoy_fps_hint)) {
            listOf(30, 60).forEach { fps ->
                TvChip(
                    text = stringResource(R.string.shadertoy_fps_value, fps),
                    selected = browser.fps == fps,
                    onClick = { browser.fps = fps },
                    modifier = if (fps == 60) Modifier.shadertoyScrollbarTarget() else Modifier,
                )
            }
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.searchView(browser: ShadertoyBrowser) {
    item("query") {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            TvTextField(
                value = browser.query,
                onValueChange = { browser.query = it },
                label = stringResource(R.string.shadertoy_search_query),
                modifier = Modifier.fillMaxWidth().shadertoyScrollbarTarget().playerPanelFocusKey("shadertoy:query"),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { browser.search() }),
            )
            TvChip(
                text = stringResource(R.string.shadertoy_search_action),
                icon = Icons.Filled.Search,
                loading = browser.searching && browser.hits.isEmpty(),
                onClick = { browser.search() },
                modifier = Modifier.shadertoyScrollbarTarget().playerPanelFocusKey("shadertoy:search"),
            )
        }
    }
    item("sort") {
        ShadertoyOptionRow(stringResource(R.string.shadertoy_sort)) {
            ShadertoyApi.Sort.entries.forEach { sort ->
                TvChip(
                    text = stringResource(when (sort) {
                        ShadertoyApi.Sort.POPULAR -> R.string.shadertoy_sort_popular
                        ShadertoyApi.Sort.LOVE -> R.string.shadertoy_sort_love
                        ShadertoyApi.Sort.HOT -> R.string.shadertoy_sort_hot
                        ShadertoyApi.Sort.NEWEST -> R.string.shadertoy_sort_newest
                    }),
                    selected = browser.sort == sort,
                    onClick = { browser.sort = sort; if (browser.searched || browser.searching) browser.search() },
                )
            }
        }
    }
    item("source") {
        ShadertoyOptionRow(stringResource(R.string.shadertoy_source), stringResource(R.string.shadertoy_source_hint)) {
            ShadertoyApi.Filter.entries.forEach { filter ->
                TvChip(
                    text = stringResource(when (filter) {
                        ShadertoyApi.Filter.AUDIO -> R.string.shadertoy_source_music
                        ShadertoyApi.Filter.MICROPHONE -> R.string.shadertoy_source_microphone
                        ShadertoyApi.Filter.ALL -> R.string.settings_projectm_all_presets
                    }),
                    selected = browser.searchFilter == filter,
                    onClick = { browser.searchFilter = filter; if (browser.searched || browser.searching) browser.search() },
                )
            }
        }
    }
    browser.searchError?.let { error ->
        item("error") {
            Text(
                stringResource(when (error) {
                    ShadertoyBrowser.SearchError.NO_KEY -> R.string.shadertoy_no_key
                    ShadertoyBrowser.SearchError.KEY_REJECTED -> R.string.shadertoy_key_rejected
                    ShadertoyBrowser.SearchError.NETWORK -> R.string.shadertoy_network_error
                }),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                color = MaterialTheme.colorScheme.error,
                fontSize = 13.sp,
            )
        }
    }
    if (browser.searched) {
        item("results_heading") {
            Row(
                Modifier.fillMaxWidth().padding(top = 12.dp, start = 4.dp, end = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RightPanelSectionTitle(stringResource(R.string.shadertoy_results))
                Text(browser.total.toString(), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
            }
        }
        if (browser.hits.isEmpty() && !browser.searching) {
            item("no_results") {
                Text(
                    stringResource(R.string.shadertoy_no_results),
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 14.sp,
                )
            }
        }
    }
    items(browser.hits, key = { "hit:" + it.id }) { hit ->
        val preset = hit.preset
        val downloaded = browser.isDownloaded(hit)
        val busy = hit.id in browser.downloading
        val key = ShadertoyPreset.DOWNLOADED_PREFIX + hit.id
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RightPanelChoice(
                text = preset?.name ?: hit.id,
                icon = if (key == browser.currentKey) Icons.Filled.GraphicEq else null,
                subtitle = preset?.let { presetCredit(it, downloaded) } ?: unsupportedText(hit.unsupported),
                selected = key == browser.currentKey,
                enabled = preset != null,
                onClick = {
                    if (downloaded) browser.preset(key)?.let(browser::select) else browser.download(hit)
                },
                modifier = Modifier.weight(1f).playerPanelFocusKey("shadertoy:hit:${hit.id}"),
            )
            if (preset != null) {
                PlayerIconButton(
                    icon = if (downloaded) Icons.Filled.DownloadDone else Icons.Filled.CloudDownload,
                    label = stringResource(if (downloaded) R.string.shadertoy_downloaded else R.string.shadertoy_download),
                    onClick = { if (!downloaded) browser.download(hit, play = false) },
                    selected = downloaded,
                    loading = busy,
                    modifier = Modifier.shadertoyScrollbarTarget().playerPanelFocusKey("shadertoy:download:${hit.id}"),
                )
            }
        }
    }
    if (browser.hits.isNotEmpty() && browser.hits.size < browser.total) {
        item("more") {
            com.ambient.tv.ui.common.PlayerPanelEntry(
                title = stringResource(R.string.shadertoy_load_more),
                value = "${browser.hits.size} / ${browser.total}",
                icon = Icons.Filled.ExpandMore,
                onClick = { browser.search(more = true) },
                modifier = Modifier.shadertoyScrollbarTarget(),
            )
        }
    }
    item("credit") {
        Text(
            stringResource(R.string.shadertoy_api_credit),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 12.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 12.sp,
        )
    }
}

@Composable
private fun presetCredit(preset: ShadertoyPreset, downloaded: Boolean = preset.downloaded): String = listOfNotNull(
    preset.author.takeIf(String::isNotBlank),
    preset.license,
    stringResource(R.string.shadertoy_filter_downloaded).takeIf { downloaded },
).joinToString(" · ")

@Composable
private fun unsupportedText(reason: ShadertoyUnsupportedException.Reason?): String = stringResource(when (reason) {
    ShadertoyUnsupportedException.Reason.CUBEMAP, ShadertoyUnsupportedException.Reason.VOLUME -> R.string.shadertoy_unsupported_3d
    ShadertoyUnsupportedException.Reason.CAMERA_OR_VIDEO -> R.string.shadertoy_unsupported_camera
    else -> R.string.shadertoy_unsupported
})

/** Resolution choice label; Auto shows the size it currently renders at. */
@Composable
fun shadertoyResolutionLabel(key: String, currentLines: Int = 0): String = when (key) {
    ShadertoyResolution.AUTO -> if (currentLines > 0) stringResource(R.string.shadertoy_resolution_auto_current, currentLines)
        else stringResource(R.string.settings_projectm_resolution_auto)
    "2160" -> "4K"
    else -> "${key}p"
}

internal val SHADERTOY_INTERVALS = listOf(15, 30, 60, 120, 300)

/** Resolve this inside the lazy item, where the owning panel provides its scrollbar. */
@Composable
private fun Modifier.shadertoyScrollbarTarget(): Modifier {
    val scrollbar = LocalRightPanelScrollbarFocus.current
    return focusProperties { right = scrollbar ?: FocusRequester.Default }
        .rightPanelScrollbarReturn()
}

@Composable
private fun ShadertoyOptionRow(
    title: String,
    description: String? = null,
    chips: @Composable () -> Unit,
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        RightPanelSectionTitle(title, description)
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            content = { chips() },
        )
    }
}
