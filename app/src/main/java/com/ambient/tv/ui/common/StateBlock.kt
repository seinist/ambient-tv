package com.ambient.tv.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import androidx.compose.ui.graphics.lerp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text

/**
 * One block for "nothing here", "offline" and "failed": a symbol, what is the case in a few words,
 * one sentence on what helps, and at most one action. Views do not build their own variants.
 */
@Composable
fun StateBlock(
    icon: ImageVector,
    title: String,
    modifier: Modifier = Modifier,
    text: String? = null,
    /** Colours the symbol for a problem; null for a plain empty state. */
    tone: StatusTone? = null,
    actionLabel: String? = null,
    actionLoading: Boolean = false,
    onAction: (() -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    val mark = tone?.let { AppStatusColors.of(it) } ?: scheme.onSurfaceVariant
    Column(
        modifier.fillMaxWidth().padding(vertical = 24.dp).testTag("state-block"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.size(52.dp).background(lerp(scheme.surfaceVariant, mark, 0.14f), CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(26.dp), tint = mark)
        }
        Text(title, Modifier.semantics { heading() }.padding(top = 4.dp), style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        text?.takeIf { it.isNotBlank() }?.let {
            Text(it, Modifier.widthIn(max = 420.dp), style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
                textAlign = TextAlign.Center)
        }
        if (actionLabel != null && onAction != null) {
            TvActionButton(actionLabel, onAction, Modifier.padding(top = 6.dp), loading = actionLoading)
        }
    }
}
