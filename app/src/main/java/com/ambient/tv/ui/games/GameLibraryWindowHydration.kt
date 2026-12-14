package com.ambient.tv.ui.games

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.key
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.ambient.tv.domain.model.GameBrowseItem
import com.ambient.tv.games.library.GameLibraryBrowseIndexEntry
import com.ambient.tv.games.library.GameLibraryBrowseWindow
import com.ambient.tv.ui.common.isActiveNavigationDestination

internal val LocalGameLibraryBrowseWindow = compositionLocalOf<GameLibraryBrowseWindow?> { null }

/** Local large-library cards alone acquire bounded hydration leases. RoMM/Moonlight and
 * small libraries keep their existing presentation path and do not subscribe. */
@Composable
internal fun rememberWindowedGame(game: GameBrowseItem): GameBrowseItem {
    val window = LocalGameLibraryBrowseWindow.current
    if (game !is GameLibraryBrowseIndexEntry || window == null) return game
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val active = isActiveNavigationDestination() && lifecycle.isAtLeast(Lifecycle.State.STARTED)
    // produceState/collectAsState otherwise retains its old initial state across a flow
    // change. Key the small hydration subtree, not the tile or its focus requester.
    return key(window, game.fileId) {
        val flow = remember(window, game.fileId) { window.observe(game.fileId) }
        val card by flow.collectAsState(initial = window.current(game.fileId))
        DisposableEffect(active) {
            val lease = if (active) window.acquire(game.fileId) else null
            onDispose { lease?.close() }
        }
        card?.takeIf(game::matches) ?: game
    }
}
