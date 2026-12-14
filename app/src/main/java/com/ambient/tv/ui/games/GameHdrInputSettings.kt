package com.ambient.tv.ui.games

import com.ambient.tv.games.GameCore
import com.ambient.tv.games.GameHdrToneMap
import com.ambient.tv.games.GameSettingsState

/** Keep the picture input choice and the effective core color format in agreement. */
internal object GameHdrInputSettings {
    fun select(state: GameSettingsState, core: GameCore, gameKey: String, input: GameHdrToneMap): GameSettingsState {
        val mode = state.withHdrToneMap(core, input)
        val (key, hdrValue) = GameVulkanHdrSourceEvidence.hdrOption(core.id) ?: return mode
        // The pinned Beetle PSX HW exposes distinct PQ and linear FP16 options.
        val scrgbValue = "64bit_scrgb"
        val hdrValues = setOf(hdrValue, scrgbValue)
        val requested = when (input) {
            GameHdrToneMap.PQ -> hdrValue
            GameHdrToneMap.SCRGB -> scrgbValue
            else -> null
        }
        val updated = when {
            requested != null -> mode.withCoreOption(core, key, requested)
            state.coreOptions(core)[key] in hdrValues -> mode.withCoreOption(core, key, null)
            else -> mode
        }
        // The game's own value wins over the global core option. An explicit
        // picture choice replaces this one conflict, preserving unrelated
        // per-game options and all other games' overrides.
        return if (requested != null || state.gameCoreOptions(core, gameKey)[key] in hdrValues)
            updated.withGameCoreOption(core, gameKey, key, null)
        else updated
    }
}
