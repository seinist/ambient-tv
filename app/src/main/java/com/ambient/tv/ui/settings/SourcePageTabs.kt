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
    /** The switch that takes the source out of the app again. */
    REMOVE(R.string.settings_source_tab_remove),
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
    // Rows before the first section: the source's switch gets the last tab, the rest (its name)
    // opens the first one. The tabs come first on the page, directly below its head.
    val leading = entries.filter { it.tab == null }
    val allTabs = if (leading.isEmpty()) tabs else tabs + SourceTab.REMOVE
    val shown = selected?.takeIf { it in allTabs } ?: allTabs.first()
    index.setTabs(entries.filter { it.tab != null }.flatMap { entry -> entry.keys.map { it to entry.tab!! } }.toMap(), onSelect)
    delegate.item(key = "source-tabs") { SourceTabRow(allTabs, shown, onSelect) }
    if (shown == SourceTab.REMOVE) leading.take(1).forEach { it.emit(delegate) }
    if (shown == tabs.first()) leading.drop(1).forEach { it.emit(delegate) }
    entries.filter { it.tab == shown }.forEach { it.emit(delegate) }
}

@Composable
private fun SourceTabRow(tabs: List<SourceTab>, selected: SourceTab, onSelect: (SourceTab) -> Unit) {
    SettingsSegmentedTabs(tabs.map { stringResource(it.titleRes) }, tabs.indexOf(selected)) { onSelect(tabs[it]) }
}
