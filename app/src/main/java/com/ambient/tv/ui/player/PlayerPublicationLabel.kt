package com.ambient.tv.ui.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import com.ambient.tv.ui.common.relativePublishedLabel
import com.ambient.tv.ui.common.publicationLabelNeedsPeriodicRefresh
import com.ambient.tv.ui.common.rememberWallTimeChanges
import kotlinx.coroutines.delay

/** A relative post/video date changes at age/date boundaries, not at every playback tick. */
@Composable
internal fun rememberPlayerPublicationLabel(epochMs: Long): String {
    val configuration = LocalConfiguration.current
    val timeChange by rememberWallTimeChanges()
    var label by remember(epochMs, configuration, timeChange) { mutableStateOf(relativePublishedLabel(epochMs)) }
    LaunchedEffect(epochMs, configuration, timeChange) {
        while (true) {
            val now = System.currentTimeMillis()
            label = relativePublishedLabel(epochMs, now)
            if (!publicationLabelNeedsPeriodicRefresh(epochMs, now)) return@LaunchedEffect
            delay(playerPublicationRefreshDelayMs(epochMs, now))
        }
    }
    return label
}

internal fun playerPublicationRefreshDelayMs(epochMs: Long, nowMs: Long): Long {
    // Relative age and local date transitions can occur at different minute boundaries.
    val ageBoundary = 60_000L - Math.floorMod(nowMs - epochMs, 60_000L)
    val wallBoundary = 60_000L - Math.floorMod(nowMs, 60_000L)
    return minOf(ageBoundary, wallBoundary)
}
