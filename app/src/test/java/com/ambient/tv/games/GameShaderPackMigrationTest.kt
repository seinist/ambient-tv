package com.ambient.tv.games

import org.junit.Assert.*
import org.junit.Test

class GameShaderPackMigrationTest {
    @Test fun legacyKeysRoundTripAndRespectScope() {
        val system = checkNotNull(GameSystems.byId("snes"))
        val state = GameSettingsState(mapOf("shader" to "scalefx", "shader.snes" to "2xsal",
            "shader.game.game" to "scalehq2x", "shader.intensity.snes" to "1.25"))
        assertEquals("ambient-extras/native-xsal-2x", state.packShader(system))
        assertEquals("ambient-extras/native-scalehq-2x", state.packShader(system, "game"))
        assertEquals("ambient-extras/native-scalefx", state.withShader(system, null).packShader(system))
        assertEquals("2xsal", state.withGamePicture(system, "other").values["shader.game.other"])
        assertEquals("scalehq2x", state.withPackShader(system, "game", "ambient-extras/native-scalehq-2x").values["shader.game.game"])
        assertNull(state.withGameShader("game", GameShader.PIXEL).packShader(system, "game"))
        assertEquals("other/other", state.withPackShader(system, "game", "other/other").packShader(system, "game"))
        assertEquals("1.25", state.values["shader.intensity.snes"])
    }
}
