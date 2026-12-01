package com.ambient.tv.ui.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.runtime.remember
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState

/** Poll interval while the app is hidden (music in the background, screen off on a phone). */
internal const val BACKGROUND_POLL_MS = 1_000L

/** Picks [visibleMs] while the app is on screen and [BACKGROUND_POLL_MS] otherwise. */
internal fun playbackPollInterval(visibleMs: Long, appVisible: Boolean): Long =
    if (appVisible) visibleMs else maxOf(visibleMs, BACKGROUND_POLL_MS)

/**
 * True while the hosting Activity is at least STARTED. Player loops read it to slow down in the
 * background instead of polling at UI speed for a picture nobody sees.
 */
@Composable
internal fun rememberAppVisible(): State<Boolean> {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val lifecycleState = lifecycle.currentStateAsState()
    // A replacement lifecycle must not leave the polling gate bound to its old owner.
    // STARTED <-> RESUMED is not a visibility change and should not invalidate consumers.
    return remember(lifecycle, lifecycleState) {
        derivedStateOf(structuralEqualityPolicy()) {
            lifecycleState.value.isAtLeast(Lifecycle.State.STARTED)
        }
    }
}
