package com.ambient.tv.ui.games

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue

/** Copy only at save/restore, never on a D-pad event. The saved map types remain unchanged. */
private fun <V> gameBrowseMapSaver(): Saver<HashMap<String, V>, HashMap<String, V>> =
    Saver(save = { HashMap(it) }, restore = { HashMap(it) })

internal val gameBrowseFocusIdsSaver = gameBrowseMapSaver<String>()
internal val gameBrowseFocusPositionsSaver = gameBrowseMapSaver<Int>()

internal data class GameBrowseFocusSelection(val id: String?, val index: Int?)

/** Shared, composition-thread-owned focus memory for Games and RomM. */
internal class GameBrowseFocusMemory(
    private val ids: HashMap<String, String>,
    private val positions: HashMap<String, Int>,
) {
    private var revision by mutableIntStateOf(0)

    @Composable
    fun selection(section: String): GameBrowseFocusSelection =
        remember(this, section, revision) { GameBrowseFocusSelection(ids[section], positions[section]) }

    fun record(section: String, id: String, index: Int) {
        if (ids[section] == id && positions[section] == index) return
        ids[section] = id
        positions[section] = index
        revision++
    }
}
