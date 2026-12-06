package com.ambient.tv.ui.games

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.ambient.tv.domain.model.GameBrowseItem
import com.ambient.tv.games.library.GameLibraryBrowseIndexEntry
import com.ambient.tv.games.library.GameLibraryBrowseWindow
import com.ambient.tv.ui.common.isActiveNavigationDestination

internal val LocalGameLibraryBrowseWindow = staticCompositionLocalOf<GameLibraryBrowseWindow?> { null }

/** Local large-library cards alone acquire bounded hydration leases. RoMM/Moonlight and
 * small libraries keep their existing presentation path and do not subscribe. */
@Composable
internal fun rememberWindowedGame(game: GameBrowseItem): GameBrowseItem {
    val window = LocalGameLibraryBrowseWindow.current
    if (game !is GameLibraryBrowseIndexEntry || window == null) return game
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val active = isActiveNavigationDestination() && lifecycle.isAtLeast(Lifecycle.State.STARTED)
    val flow = remember(window, game.fileId) { window.observe(game.fileId) }
    val card by flow.collectAsState(initial = window.current(game.fileId))
    DisposableEffect(window, game.fileId, active) {
        val lease = if (active) window.acquire(game.fileId) else null
        onDispose { lease?.close() }
    }
    return card ?: game
}
