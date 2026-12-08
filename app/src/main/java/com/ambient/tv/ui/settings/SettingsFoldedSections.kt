package com.ambient.tv.ui.settings

import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource

/** The string resource of a section heading keyed "fold:<id>"; null for any other item. */
internal fun foldedSectionTitle(key: Any?): Int? = (key as? String)?.takeIf { it.startsWith(FOLD_PREFIX) }
    ?.removePrefix(FOLD_PREFIX)?.toIntOrNull()

private const val FOLD_PREFIX = "fold:"

/**
 * Long playback pages: the first section ("the most important") stays open, every later section
 * shows only its heading row until it is opened. Section headings are items keyed "fold:<string id>";
 * a page with a single section keeps its plain list. Settings levels still decide which rows exist.
 * [index] learns which closed section holds each keyed row, so a search hit or link opens it.
 */
internal fun LazyListScope.foldedSettingsSections(
    open: Set<String>,
    onToggle: (String) -> Unit,
    index: SettingsItemIndex,
    /** The values of a closed section in one line, by its heading's string id; null shows none. */
    summary: @Composable (Int) -> String? = { null },
    content: LazyListScope.() -> Unit,
) {
    val delegate = this
    class Entry(val section: String?, val heading: Boolean, val keys: List<String>, val emit: LazyListScope.() -> Unit)
    val entries = mutableListOf<Entry>()
    var current: String? = null
    val recorder = object : LazyListScope by delegate {
        override fun item(key: Any?, contentType: Any?, content: @Composable LazyItemScope.() -> Unit) {
            val heading = foldedSectionTitle(key) != null
            if (heading) current = key as String
            // The page's closing note ("more rows at a higher level") belongs to no section.
            val section = if ((key as? String)?.startsWith("level:") == true) null else current
            entries += Entry(section, heading, listOfNotNull(key as? String)) { item(key, contentType, content) }
        }

        override fun items(
            count: Int,
            key: ((Int) -> Any)?,
            contentType: (Int) -> Any?,
            itemContent: @Composable LazyItemScope.(Int) -> Unit,
        ) {
            val keys = if (key == null) emptyList() else List(count) { key(it) as? String }.filterNotNull()
            entries += Entry(current, false, keys) { items(count, key, contentType, itemContent) }
        }
    }
    recorder.content()
    val sections = entries.mapNotNull { it.section }.distinct()
    if (sections.size < 2) {
        index.setFolded(emptyMap(), null)
        entries.forEach { it.emit(delegate) }
        return
    }
    val first = sections.first()
    // Rows inside closed sections: opening the section reveals them for a search hit or link.
    index.setFolded(entries.filter { it.section != null && it.section != first && it.section !in open }
        .flatMap { entry -> entry.keys.map { it to entry.section!! } }.toMap(), onToggle)
    entries.forEach { entry ->
        val section = entry.section
        when {
            section == null || section == first -> entry.emit(delegate)
            entry.heading -> {
                val expanded = section in open
                delegate.item(key = section) {
                    val title = checkNotNull(foldedSectionTitle(section))
                    com.ambient.tv.ui.common.SettingsNavigationRow(
                        title = stringResource(title),
                        summary = summary(title),
                        trailingIcon = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                        onClick = { onToggle(section) },
                    )
                }
            }
            section in open -> entry.emit(delegate)
        }
    }
}
