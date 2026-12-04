package com.ambient.tv.ui.player

import androidx.compose.foundation.background
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupProperties
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.ambient.tv.R
import com.ambient.tv.ui.display.UiResolutionPopup as Popup
import kotlinx.coroutines.delay

/** How long the "motion smoothing active" confirmation stays after SVP settled. */
internal const val SVP_READY_NOTICE_MS = 2_500L

/** Longest the SVP pre-roll cover may stay, beyond the player's own deadlines. */
internal const val SVP_PREPARE_COVER_MAX_MS = 20_000L

/**
 * Shown while SVP settles after it starts, then briefly confirms that it is active once the
 * first check passed. Playback continues underneath and keeps focus.
 */
@Composable
internal fun SvpWarmupHint(warmingUp: Boolean, readyCount: Int) {
    // The count already reached when this player appeared is not announced again.
    val initialReady = remember { readyCount }
    var readyShown by remember { mutableStateOf(false) }
    LaunchedEffect(readyCount) {
        if (readyCount == initialReady) return@LaunchedEffect
        readyShown = true
        delay(SVP_READY_NOTICE_MS)
        readyShown = false
    }
    val ready = readyShown && !warmingUp
    if (!warmingUp && !ready) return
    val shape = RoundedCornerShape(12.dp)
    Popup(alignment = Alignment.TopCenter, offset = IntOffset(0, 48),
        properties = PopupProperties(focusable = false)) {
        Row(
            Modifier
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.92f), shape)
                .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.34f), shape)
                .padding(horizontal = 20.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (ready) androidx.compose.material3.Icon(
                Icons.Filled.CheckCircle, contentDescription = null,
                modifier = Modifier.size(18.dp), tint = MaterialTheme.colorScheme.primary,
            ) else CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                strokeWidth = 2.dp,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(stringResource(if (ready) R.string.player_svp_ready else R.string.player_svp_warmup),
                style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurface)
        }
    }
}

/**
 * Covers the picture during the SVP pre-roll: SVP runs muted underneath and playback returns
 * to its start position once SVP settled. Not focusable, so remote keys still reach the player.
 */
@Composable
internal fun SvpPrepareCover(visible: Boolean) {
    // Safety net: the pre-roll ends within seconds; never hide the picture for longer.
    var expired by remember(visible) { mutableStateOf(false) }
    LaunchedEffect(visible) {
        if (!visible) return@LaunchedEffect
        delay(SVP_PREPARE_COVER_MAX_MS)
        expired = true
    }
    if (!visible || expired) return
    Popup(alignment = Alignment.Center, properties = PopupProperties(focusable = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                CircularProgressIndicator(modifier = Modifier.size(40.dp), strokeWidth = 3.dp,
                    color = MaterialTheme.colorScheme.primary)
                Text(stringResource(R.string.player_svp_warmup),
                    style = MaterialTheme.typography.bodyLarge, color = Color.White)
            }
        }
    }
}
