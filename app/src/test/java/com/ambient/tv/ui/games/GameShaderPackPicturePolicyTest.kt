package com.ambient.tv.ui.games

import com.ambient.tv.games.GameShader
import org.junit.Assert.*
import org.junit.Test

class GameShaderPackPicturePolicyTest {
    @Test fun inactiveEffectsDoNotBlockNativePacks() {
        val effect = GameShader.COLOR_BOOST
        assertEquals(effect, GameShaderPackPicturePolicy.effectiveEffect(null, effect))
        assertEquals(effect, GameShaderPackPicturePolicy.effectiveEffect("ambient-extras/native-scalefx", effect))
        assertNull(GameShaderPackPicturePolicy.effectiveEffect("ambient-extras/fsr1", effect))
        assertNull(GameShaderPackPicturePolicy.effectiveEffect("ambient-extras/artcnn-c4f16", effect))
    }

    @Test fun missingPackUsesPixelInsteadOfInheritedShader() {
        assertEquals(GameShader.PIXEL, GameShaderPackPicturePolicy.fallbackShader("ambient-extras/fsr1", GameShader.CRT))
        assertEquals(GameShader.CRT, GameShaderPackPicturePolicy.fallbackShader(null, GameShader.CRT))
    }

    @Test fun preparationRemainsPendingUntilBothStagesFinish() {
        assertTrue(GameShaderPackPicturePolicy.pending(true, false, false))
        assertTrue(GameShaderPackPicturePolicy.pending(false, true, false))
        assertFalse(GameShaderPackPicturePolicy.pending(false, true, true))
        assertFalse(GameShaderPackPicturePolicy.pending(false, false, false))
    }
}
