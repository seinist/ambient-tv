package com.ambient.tv.ui.common

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

/**
 * The description of the focused setting, shown once below the list (as in Kodi) instead of
 * under every row. A settings page or a side panel provides the state; rows report their
 * description while they hold focus. Without a provider (handheld layouts, standalone rows) a row
 * keeps showing its description itself, so no text is ever lost.
 */
@Stable
class SettingDescriptionState {
    /** Description of the focused row, or null when the focused control has none. */
    var text by mutableStateOf<String?>(null)
        private set
    /** True once any row offered a description: the field then keeps its place, so the list does not jump. */
    var used by mutableStateOf(false)
        private set
    private var owner: Any? = null
    /** What the page as a whole is for; shown while the focused row has no description of its own. */
    var intro by mutableStateOf<String?>(null)
        private set
    /** What the section holding the focus is for; shown before the page's sentence. */
    var section by mutableStateOf<String?>(null)
        private set
    // Sections nest (a group inside a section) and a page can carry more than one sentence: the
    // newest speaks, and when it leaves, the one before it speaks again.
    private val sections = ArrayList<Pair<Any, String>>()
    private val intros = ArrayList<Pair<Any, String>>()

    private fun ArrayList<Pair<Any, String>>.put(owner: Any, text: String): String {
        removeAll { it.first === owner }
        add(owner to text)
        return text
    }

    private fun ArrayList<Pair<Any, String>>.drop(owner: Any): String? {
        removeAll { it.first === owner }
        return lastOrNull()?.second
    }

    fun showSection(owner: Any, text: String) {
        section = sections.put(owner, text)
        used = true
    }

    fun clearSection(owner: Any) {
        section = sections.drop(owner)
    }

    fun showIntro(owner: Any, text: String) {
        intro = intros.put(owner, text)
        used = true
    }

    fun clearIntro(owner: Any) {
        intro = intros.drop(owner)
    }

    fun show(owner: Any, text: String) {
        this.owner = owner
        this.text = text
        used = true
    }

    /** Only the row that set the text clears it: focus arrives at the next row before it leaves the old one. */
    fun clear(owner: Any) {
        if (this.owner === owner) {
            this.owner = null
            text = null
        }
    }

    /** A row with a description exists on this surface (reserves the field before the first focus). */
    fun announce() {
        if (!used) used = true
    }
}

val LocalSettingDescription = compositionLocalOf<SettingDescriptionState?> { null }

/**
 * Reports [description] to the surface's description field while this row (or a child) has focus.
 * No-op without a field or without text.
 */
fun Modifier.describesSetting(description: String?): Modifier = composed {
    val state = LocalSettingDescription.current
    val text = description?.takeIf { it.isNotBlank() }
    if (state == null || text == null) return@composed this
    val owner = remember { Any() }
    androidx.compose.runtime.SideEffect { state.announce() }
    androidx.compose.runtime.DisposableEffect(state) { onDispose { state.clear(owner) } }
    // The text of a focused row can change with its value (a hint per option).
    val focused = remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(text, focused.value) { if (focused.value) state.show(owner, text) }
    onFocusChanged {
        focused.value = it.hasFocus
        if (it.hasFocus) state.show(owner, text) else state.clear(owner)
    }
}

/** True when a description field takes this row's description: the row then does not repeat it. */
@Composable
fun settingDescriptionHosted(): Boolean = LocalSettingDescription.current != null

/**
 * The field itself: a fixed minimum height while the surface has descriptions, and as many lines
 * as the text needs. A description is never cut off: the list above scrolls and gives way.
 */
@Composable
fun SettingDescriptionField(state: SettingDescriptionState, modifier: Modifier = Modifier) {
    if (!state.used) return
    Box(
        modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 14.dp, vertical = 6.dp)
            .testTag("setting-description"),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(
            (state.text ?: state.section ?: state.intro).orEmpty(),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * Kodi-style level of one setting: [content] is composed only when the chosen settings level
 * shows [required]. A hidden setting keeps its value and keeps working.
 */
@Composable
inline fun SettingLevelGate(required: SettingsLevel, content: @Composable () -> Unit) {
    if (required == SettingsLevel.SIMPLE || rememberSettingsLevel().shows(required)) content()
}

/**
 * What a section is for: on a surface with a description field the sentence shows there while the
 * focus is inside the section and the focused row has nothing of its own to say. Put the modifier on
 * the section's container and [SettingsSectionIntro] where the line stood: without a field
 * (phones, panels without one) the line stays where it was.
 */
fun Modifier.describesSection(description: String?): Modifier = composed {
    val state = LocalSettingDescription.current
    val text = description?.takeIf { it.isNotBlank() }
    if (state == null || text == null) return@composed this
    val owner = remember { Any() }
    androidx.compose.runtime.SideEffect { state.announce() }
    androidx.compose.runtime.DisposableEffect(state) { onDispose { state.clearSection(owner) } }
    val focused = remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(text, focused.value) { if (focused.value) state.showSection(owner, text) }
    onFocusChanged {
        focused.value = it.hasFocus
        if (it.hasFocus) state.showSection(owner, text) else state.clearSection(owner)
    }
}

/** The section's sentence as a line, only where no description field takes it (see [describesSection]). */
@Composable
fun SettingsSectionIntro(text: String?) {
    if (LocalSettingDescription.current == null && !text.isNullOrBlank()) SettingsHint(text)
}

/**
 * What a page is for, in a sentence: one per page. On a surface with a description field the
 * sentence lives there (shown whenever the focused row has nothing of its own to say), so the
 * list starts with its first setting; elsewhere it stays a line above the list.
 */
@Composable
fun SettingsPageIntro(text: String) {
    val state = LocalSettingDescription.current
    if (state == null) {
        SettingsHint(text)
        return
    }
    val owner = remember { Any() }
    androidx.compose.runtime.DisposableEffect(state, text) {
        state.showIntro(owner, text)
        onDispose { state.clearIntro(owner) }
    }
}
