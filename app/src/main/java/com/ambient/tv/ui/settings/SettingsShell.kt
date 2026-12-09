package com.ambient.tv.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.text
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import com.ambient.tv.ui.common.AppStatusColors
import com.ambient.tv.ui.common.MediaSystem
import com.ambient.tv.ui.common.StatusTone
import com.ambient.tv.ui.common.SystemLogo
import com.ambient.tv.ui.common.activateOnTvKey
import com.ambient.tv.ui.common.noSurfaceScale
import com.ambient.tv.ui.common.transparentSurfaceColors
import com.ambient.tv.ui.sound.LocalUiSoundPlayer
import com.ambient.tv.ui.theme.LocalUiTokens
import com.ambient.tv.ui.theme.animatedFocusSurface

/*
 * The settings shell: one visual language for the area rail, the overview, the source list and the
 * heads of the pages. Colours come from the theme (accent, surfaces), so every accent style and
 * frame variant applies here as well.
 */

/** Width of the area rail on a television. */
internal val SettingsRailWidth = 196.dp

/** Resting fill of a card or row of the shell. */
@Composable
internal fun settingsShellCardColor(): Color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)

/** Hairline around a resting card. */
@Composable
internal fun settingsShellHairline(): Color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)

/**
 * One focusable surface of the shell. [filled] draws the selected state as a solid accent fill with
 * dark content (the chosen area, the chosen tab); otherwise selection is the usual accent outline.
 */
@Composable
internal fun SettingsShellSurface(
    onClick: () -> Unit,
    shape: Shape,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    filled: Boolean = false,
    /** Fill of a selected [filled] surface; the accent, or the content colour for neutral pills. */
    fill: Color = MaterialTheme.colorScheme.primary,
    onFill: Color = MaterialTheme.colorScheme.onPrimary,
    resting: Color = settingsShellCardColor(),
    restingBorder: Color = Color.Transparent,
    content: @Composable (focused: Boolean) -> Unit,
) {
    val uiSounds = LocalUiSoundPlayer.current
    val activate = com.ambient.tv.ui.sound.rememberUiSoundAction(onClick = onClick)
    var focused by remember { mutableStateOf(false) }
    val solid = filled && selected
    val scheme = MaterialTheme.colorScheme
    Surface(
        onClick = activate, colors = transparentSurfaceColors(), scale = noSurfaceScale(),
        shape = ClickableSurfaceDefaults.shape(shape),
        modifier = modifier.semantics { this.selected = selected }.activateOnTvKey(onClick = activate)
            .onFocusChanged { focused = it.isFocused; if (it.isFocused) uiSounds?.playFocus() },
    ) {
        // Min constraints reach the content, so cards of one row can share a height.
        Box(
            propagateMinConstraints = true,
            modifier = Modifier.animatedFocusSurface(
                focused = focused, shape = shape,
                focusedBackground = if (solid) fill else scheme.primary.copy(alpha = 0.17f),
                unfocusedBackground = if (solid) fill else resting,
                focusedBorder = if (solid) scheme.onSurface else scheme.primary,
                unfocusedBorder = when {
                    solid -> Color.Transparent
                    selected -> scheme.primary.copy(alpha = 0.56f)
                    else -> restingBorder
                },
                borderWidth = 2.dp,
                focusBorderMaterial = true,
                selected = selected && !solid,
            ),
        ) {
            CompositionLocalProvider(LocalContentColor provides if (solid) onFill else scheme.onSurface) { content(focused) }
        }
    }
}

/** One area of the settings in the rail; the open one is filled with the accent colour. */
@Composable
internal fun SettingsRailItem(title: String, icon: ImageVector, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    SettingsShellSurface(onClick, RoundedCornerShape(LocalUiTokens.current.cardRadius), modifier.fillMaxWidth(),
        selected = selected, filled = true, resting = Color.Transparent) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(18.dp))
            Text(title, style = MaterialTheme.typography.titleSmall,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Small caps label: the rail's heading and the group headings of the shell. */
@Composable
internal fun SettingsShellLabel(text: String, modifier: Modifier = Modifier) {
    Text(text.uppercase(), modifier.clearAndSetSemantics { heading(); this.text = androidx.compose.ui.text.AnnotatedString(text) }, style = MaterialTheme.typography.labelSmall.copy(letterSpacing = 0.9.sp),
        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f), maxLines = 1, overflow = TextOverflow.Ellipsis)
}

/** Heading of a block on the overview ("Recently changed"). */
@Composable
internal fun SettingsShellBlockTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** The title of the open view with its path below ("Settings › Sources › Plex"). */
@Composable
internal fun SettingsShellTitle(title: String, path: String, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(path, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** The search field of the overview: looks like the field it opens. */
@Composable
internal fun SettingsSearchEntry(hint: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    SettingsShellSurface(onClick, RoundedCornerShape(LocalUiTokens.current.panelRadius), modifier.fillMaxWidth(),
        restingBorder = settingsShellHairline()) { focused ->
        Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Search, null, Modifier.size(18.dp),
                tint = if (focused) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            Text(hint, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** A coloured dot with a state in words; the words carry the meaning, the colour only supports it. */
@Composable
internal fun SettingsStatusNote(text: String, tone: StatusTone?, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        if (tone != null) Box(Modifier.size(7.dp).background(AppStatusColors.of(tone), CircleShape))
        Text(text, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
            color = if (tone == null || tone == StatusTone.INFO) MaterialTheme.colorScheme.onSurfaceVariant
            else lerpToContent(AppStatusColors.of(tone)))
    }
}

/** A status colour lightened towards the content colour, so small text stays readable on dark cards. */
@Composable
private fun lerpToContent(color: Color): Color =
    androidx.compose.ui.graphics.lerp(color, MaterialTheme.colorScheme.onSurface, 0.45f)

/** One of the four state tiles on the overview: what it is, its state in large type, one note. */
@Composable
internal fun SettingsStatusTile(label: String, value: String, note: String?, tone: StatusTone?, modifier: Modifier = Modifier,
    selected: Boolean = false, onClick: () -> Unit) {
    SettingsShellSurface(onClick, RoundedCornerShape(LocalUiTokens.current.panelRadius), modifier, selected = selected,
        restingBorder = settingsShellHairline()) {
        Column(Modifier.fillMaxWidth().heightIn(min = 84.dp).padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
            Text(value, style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp), fontWeight = FontWeight.Bold, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
            note?.takeIf { it.isNotBlank() }?.let { SettingsStatusNote(it, tone) }
        }
    }
}

/** A row that names a page, its present value and where it belongs. */
@Composable
internal fun SettingsValueRow(title: String, value: String?, note: String?, modifier: Modifier = Modifier,
    selected: Boolean = false, chevron: Boolean = false, onClick: () -> Unit) {
    SettingsShellSurface(onClick, RoundedCornerShape(LocalUiTokens.current.cardRadius), modifier.fillMaxWidth(), selected = selected) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 11.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            value?.takeIf { it.isNotBlank() }?.let {
                Text(it, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            note?.takeIf { it.isNotBlank() }?.let {
                Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                    maxLines = 1)
            }
            if (chevron) Icon(Icons.Filled.ChevronRight, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** A pill: a shortcut, or a filter that is filled in the content colour while chosen. */
@Composable
internal fun SettingsPill(text: String, modifier: Modifier = Modifier, selected: Boolean = false, icon: ImageVector? = null,
    onClick: () -> Unit) {
    SettingsShellSurface(onClick, RoundedCornerShape(LocalUiTokens.current.pillRadius), modifier, selected = selected, filled = true,
        fill = MaterialTheme.colorScheme.onSurface, onFill = MaterialTheme.colorScheme.surface,
        resting = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.9f)) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) Icon(icon, null, Modifier.size(16.dp))
            Text(text, style = MaterialTheme.typography.labelLarge, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1)
        }
    }
}

/** The main action of a view in its header ("Add system"): filled with the accent colour. */
@Composable
internal fun SettingsPrimaryAction(text: String, icon: ImageVector?, modifier: Modifier = Modifier, onClick: () -> Unit) {
    SettingsShellSurface(onClick, RoundedCornerShape(LocalUiTokens.current.cardRadius), modifier, selected = true, filled = true) {
        Row(Modifier.heightIn(min = 36.dp).padding(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) Icon(icon, null, Modifier.size(16.dp))
            Text(text, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, maxLines = 1)
        }
    }
}

/**
 * Tabs of a page as one segmented control: a tray with the chosen tab filled in the content colour.
 * [modifierFor] lets the caller attach a focus requester to a tab.
 */
@Composable
internal fun SettingsSegmentedTabs(labels: List<String>, selectedIndex: Int, modifier: Modifier = Modifier,
    modifierFor: (Int) -> Modifier = { Modifier }, onSelect: (Int) -> Unit) {
    val tray = RoundedCornerShape(LocalUiTokens.current.cardRadius + 2.dp)
    val requesters = remember(labels.size) { List(labels.size) { FocusRequester() } }
    val redirect = remember { TabEntryRedirect() }
    Box(modifier.fillMaxWidth()) {
        Row(Modifier.horizontalScroll(rememberScrollState()).background(settingsShellCardColor(), tray).padding(4.dp)
            // Entering the tabs lands on the open one, not on the first.
            .focusProperties {
                onEnter = {
                    // The request below enters the tabs again; that second entry keeps its own target.
                    if (!redirect.active) {
                        redirect.active = true
                        try { requesters.getOrNull(selectedIndex)?.let { runCatching { it.requestFocus() } } }
                        finally { redirect.active = false }
                    }
                }
            }
            .focusGroup(),
            horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            labels.forEachIndexed { index, label ->
                SettingsShellSurface({ onSelect(index) }, RoundedCornerShape(LocalUiTokens.current.controlRadius),
                    modifierFor(index).focusRequester(requesters[index]),
                    selected = index == selectedIndex, filled = true, fill = MaterialTheme.colorScheme.onSurface,
                    onFill = MaterialTheme.colorScheme.surface, resting = Color.Transparent) {
                    Text(label, Modifier.padding(horizontal = 14.dp, vertical = 8.dp), style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (index == selectedIndex) FontWeight.SemiBold else FontWeight.Medium, maxLines = 1)
                }
            }
        }
    }
}

/** Guards the tab row against redirecting its own focus request. */
private class TabEntryRedirect { var active = false }

/** The square mark of a source: its logo on a raised tile. */
@Composable
internal fun SettingsSourceMark(system: MediaSystem?, size: Dp = 36.dp) {
    Box(Modifier.size(size).background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(LocalUiTokens.current.controlRadius)),
        contentAlignment = Alignment.Center) {
        if (system != null) SystemLogo(system, size = size * 0.56f)
    }
}

/** One set-up source in the source grid: mark, name, kind and detail, and its state in words. */
@Composable
internal fun SettingsSourceCard(system: MediaSystem?, title: String, detail: String?, status: String?, tone: StatusTone?,
    modifier: Modifier = Modifier, selected: Boolean = false, onClick: () -> Unit) {
    SettingsShellSurface(onClick, RoundedCornerShape(LocalUiTokens.current.panelRadius), modifier, selected = selected,
        restingBorder = settingsShellHairline()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 62.dp).padding(12.dp), horizontalArrangement = Arrangement.spacedBy(11.dp),
            verticalAlignment = Alignment.CenterVertically) {
            SettingsSourceMark(system)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
                detail?.takeIf { it.isNotBlank() }?.let {
                    Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                status?.takeIf { it.isNotBlank() }?.let { SettingsStatusNote(it, tone) }
            }
        }
    }
}

/** A page of an area in the area's grid: its name and its present state. */
@Composable
internal fun SettingsPageCard(title: String, summary: String?, modifier: Modifier = Modifier, selected: Boolean = false,
    onClick: () -> Unit) {
    SettingsShellSurface(onClick, RoundedCornerShape(LocalUiTokens.current.panelRadius), modifier, selected = selected,
        restingBorder = settingsShellHairline()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 58.dp).padding(horizontal = 14.dp, vertical = 11.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
                summary?.takeIf { it.isNotBlank() }?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            Icon(Icons.Filled.ChevronRight, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** The head of a source page: its live state in words and the actions that concern the connection. */
@Composable
internal fun SettingsSourceHead(status: String, tone: StatusTone?, modifier: Modifier = Modifier,
    actions: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    val shape = RoundedCornerShape(LocalUiTokens.current.panelRadius)
    Row(modifier.fillMaxWidth().settingsShellFrame(settingsShellCardColor(), settingsShellHairline(), shape)
        .padding(horizontal = 14.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        if (tone != null) Box(Modifier.size(9.dp).background(AppStatusColors.of(tone), CircleShape))
        Text(status, Modifier.weight(1f).heightIn(min = 32.dp).padding(vertical = 7.dp), style = MaterialTheme.typography.bodyMedium,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        actions()
    }
}

/** A hairline frame around a block that is not focusable itself (the head of a source page). */
internal fun Modifier.settingsShellFrame(fill: Color, line: Color, shape: Shape): Modifier =
    background(fill, shape).border(1.dp, line, shape)
