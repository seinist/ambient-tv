package com.ambient.tv.ui.settings

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.ambient.tv.R

/** The tabs of a source page: how it connects, what it shows, how it plays. */
internal enum class SourceTab(val titleRes: Int) {
    CONNECTION(R.string.settings_source_tab_connection),
    CONTENT(R.string.settings_source_tab_content),
    PLAYBACK(R.string.settings_source_tab_playback),
}

/**
 * The tab a section heading starts, by its item key ("plex-library-section" …); null for an item
 * that is not a section heading. Everything after a heading belongs to its tab.
 */
internal fun sourceTabForSection(key: String): SourceTab? = when {
    !key.endsWith("-section") -> null
    key.endsWith("-playback-section") || key.endsWith("-quality-section") -> SourceTab.PLAYBACK
    key.endsWith("-library-section") || key.endsWith("-menu-section") || key.endsWith("-display-section") -> SourceTab.CONTENT
    else -> SourceTab.CONNECTION
}

/**
 * Shows a source page as tabs: the rows before the first section (switch, name) stay on every tab,
 * then a tab row, then only the sections of the chosen tab. A page with a single kind of section
 * keeps its plain list. [index] learns which tab holds each keyed row, so a search hit or link
 * opens the right tab.
 */
internal fun LazyListScope.sourcePageTabs(
    selected: SourceTab?,
    onSelect: (SourceTab) -> Unit,
    index: SettingsItemIndex,
    content: LazyListScope.() -> Unit,
) {
    val delegate = this
    class Entry(val tab: SourceTab?, val keys: List<String>, val emit: LazyListScope.() -> Unit)
    val entries = mutableListOf<Entry>()
    var current: SourceTab? = null
    val recorder = object : LazyListScope by delegate {
        override fun item(key: Any?, contentType: Any?, content: @Composable LazyItemScope.() -> Unit) {
            (key as? String)?.let(::sourceTabForSection)?.let { current = it }
            entries += Entry(current, listOfNotNull(key as? String)) { item(key, contentType, content) }
        }

        override fun items(
            count: Int,
            key: ((Int) -> Any)?,
            contentType: (Int) -> Any?,
            itemContent: @Composable LazyItemScope.(Int) -> Unit,
        ) {
            val keys = if (key == null) emptyList() else List(count) { key(it) as? String }.filterNotNull()
            entries += Entry(current, keys) { items(count, key, contentType, itemContent) }
        }
    }
    recorder.content()
    val tabs = entries.mapNotNull { it.tab }.distinct()
    if (tabs.size < 2) {
        index.setTabs(emptyMap(), null)
        entries.forEach { it.emit(delegate) }
        return
    }
    val shown = selected?.takeIf { it in tabs } ?: tabs.first()
    index.setTabs(entries.filter { it.tab != null }.flatMap { entry -> entry.keys.map { it to entry.tab!! } }.toMap(), onSelect)
    entries.filter { it.tab == null }.forEach { it.emit(delegate) }
    delegate.item(key = "source-tabs") { SourceTabRow(tabs, shown, onSelect) }
    entries.filter { it.tab == shown }.forEach { it.emit(delegate) }
}

@Composable
private fun SourceTabRow(tabs: List<SourceTab>, selected: SourceTab, onSelect: (SourceTab) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        tabs.forEach { tab ->
            com.ambient.tv.ui.common.TvActionButton(
                text = stringResource(tab.titleRes),
                onClick = { onSelect(tab) },
                selected = tab == selected,
            )
        }
    }
}
