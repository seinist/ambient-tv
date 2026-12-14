package com.ambient.tv.ui.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.text
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.ambient.tv.ui.theme.LocalUiTokens

/** The content hierarchy is independent of whether it is shown on a page or in a player panel. */
internal enum class SettingsHeadingLevel { SECTION, GROUP }

@Composable
internal fun SettingsHeading(
    title: String,
    level: SettingsHeadingLevel,
    modifier: Modifier = Modifier,
    description: String? = null,
    firstInContent: Boolean = false,
) {
    val tokens = LocalUiTokens.current
    val section = level == SettingsHeadingLevel.SECTION
    // The surrounding list already contributes its row gap. Add only the remaining
    // separation between sections; a group's title stays attached to its own controls.
    val rowGap = if (LocalSettingsPresentation.current == SettingsPresentation.Page) tokens.compactGap else tokens.itemGap
    val top = if (section && !firstInContent) (tokens.sectionGap - rowGap).coerceAtLeast(0.dp) else 0.dp
    Column(
        modifier = modifier.fillMaxWidth().padding(top = top),
        verticalArrangement = Arrangement.spacedBy(tokens.compactGap),
    ) {
        // A section is a quiet small-caps label; a group inside it keeps a normal title.
        if (section) Text(
            title.uppercase(),
            // Small caps are a matter of drawing: readers and tests keep the title as written.
            modifier = Modifier.clearAndSetSemantics { heading(); text = androidx.compose.ui.text.AnnotatedString(title) }.padding(start = 4.dp),
            style = MaterialTheme.typography.labelMedium.copy(letterSpacing = 0.9.sp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        ) else Text(
            title,
            modifier = Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
        description?.takeIf(String::isNotBlank)?.let { SettingsHint(it) }
    }
}

/** An optional label inside a section or card, without a second section accent. */
@Composable
internal fun SettingsGroupHeader(title: String, modifier: Modifier = Modifier) =
    SettingsHeading(title, SettingsHeadingLevel.GROUP, modifier)

/** The shell owns this title: embedded controls must not repeat the same page title. */
@Composable
internal fun SettingsPageTitle(title: String, modifier: Modifier = Modifier, maxLines: Int = 2) {
    // Same title mark as dialogs and side panels.
    OverlayTitle(title, modifier.semantics { heading() }, MaterialTheme.typography.headlineSmall, maxLines)
}
