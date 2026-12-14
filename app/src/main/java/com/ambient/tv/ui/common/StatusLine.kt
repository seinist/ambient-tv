package com.ambient.tv.ui.common

import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text

/** What a status line reports: a neutral fact, something to watch, a failure, or a confirmation. */
enum class StatusTone { INFO, WARNING, ERROR, OK }

/** The app's semantic colours for states, shared by status lines, the network panel and overlays. */
object AppStatusColors {
    val info = Color(0xFF7FB2E5)
    val warning = Color(0xFFFFB74D)
    val ok = Color(0xFF63C174)
    /** Failure colour where no theme is at hand (graphs drawn on the picture). */
    val error = Color(0xFFEF5350)

    @Composable
    fun of(tone: StatusTone): Color = when (tone) {
        StatusTone.INFO -> info
        StatusTone.WARNING -> warning
        StatusTone.ERROR -> MaterialTheme.colorScheme.error
        StatusTone.OK -> ok
    }
}

/**
 * A state of the surface, not an explanation of a setting: "Off in power saving", "Inactive: …",
 * "Not available on this device". It stays visible with a symbol and a tone, while explanations of
 * a setting go to the description field (or under the row on phones). Not focusable.
 */
@Composable
fun StatusLine(text: String, tone: StatusTone = StatusTone.INFO, modifier: Modifier = Modifier, title: String? = null) {
    if (text.isBlank()) return
    val color = AppStatusColors.of(tone)
    val icon = when (tone) {
        StatusTone.INFO -> Icons.Outlined.Info
        StatusTone.WARNING -> Icons.Outlined.WarningAmber
        StatusTone.ERROR -> Icons.Outlined.ErrorOutline
        StatusTone.OK -> Icons.Outlined.CheckCircle
    }
    Row(
        modifier
            .fillMaxWidth()
            .background(color.copy(alpha = .12f), RoundedCornerShape(com.ambient.tv.ui.theme.LocalUiTokens.current.controlRadius))
            .padding(horizontal = 12.dp, vertical = 9.dp)
            .testTag("status-line"),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(18.dp))
        if (title == null) Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
        else androidx.compose.foundation.layout.Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface)
            Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}


/** One surface for everything laid over the picture: next title, preset names, statistics cards. */
object AppOverlayColors {
    val surface = Color(0xF216181B)
}

/** Corner radius of every passive overlay over a picture. */
val PlayerOverlayRadius = 12.dp

/**
 * The one overlay surface over a running picture: next title, statistics, frame drops,
 * performance OSD, preset name. Same colour, edge and rounding; callers own padding and size.
 * [opacity] is the user's OSD opacity where one applies; [flush] joins cards into one block.
 */
fun Modifier.playerOverlaySurface(opacity: Float = 0.95f, flush: Boolean = false): Modifier {
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(if (flush) 0.dp else PlayerOverlayRadius)
    return this
        .background(AppOverlayColors.surface.copy(alpha = opacity.coerceIn(0f, 1f)), shape)
        .then(if (flush) Modifier else Modifier.border(1.dp, Color.White.copy(alpha = 0.14f), shape))
}
