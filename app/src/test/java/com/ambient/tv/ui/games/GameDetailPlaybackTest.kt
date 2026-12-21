package com.ambient.tv.ui.games

import com.ambient.tv.games.library.LibraryGame
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class GameDetailPlaybackTest {
    private val game = LibraryGame("id", "folder", "source", "id1/pak0.pak", "pak0.pak",
        "quake", "Quake", null, 1024, 0, false, 0)

    @Test fun providerWorkAndErrorsDoNotDisablePlay() {
        val state = GameDetailUiState(loading = false, game = game, busy = true, searching = true)
        assertTrue(state.canPlay)
        assertTrue(state.copy(error = "Rate limit").canPlay)
        assertFalse(state.copy(changingSystem = true).canPlay)
        assertFalse(state.copy(game = null).canPlay)
    }

    @Test fun optionalMetadataFailureDoesNotSwallowCancellation() = runBlocking {
        assertNull(optionalGameDetail("test") { throw java.io.IOException("Unavailable") })
        assertEquals("cached title", optionalGameDetail("test") { "cached title" })
        val cancelled = CancellationException("cancelled")
        assertSame(cancelled, runCatching { optionalGameDetail("test") { throw cancelled } }.exceptionOrNull())
    }
}
