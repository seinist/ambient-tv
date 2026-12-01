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
        // The HDR conversion owns the sole GLES prefix; an inactive stored
        // effect must not prevent the native HDR filter from being selected.
        assertNull(GameShaderPackPicturePolicy.effectiveEffect(null, effect, hdrInput = true))
        assertNull(GameShaderPackPicturePolicy.effectiveEffect("ambient-extras/native-scalefx", effect, hdrInput = true))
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

    @Test fun manualDiagnosticCanStopWhilePreparationIsPendingButCannotStart() {
        assertTrue(GameShaderPackPicturePolicy.diagnosticChangeReady(false, false))
        assertTrue(GameShaderPackPicturePolicy.diagnosticChangeReady(false, true))
        assertTrue(GameShaderPackPicturePolicy.diagnosticChangeReady(true, false))
        assertFalse(GameShaderPackPicturePolicy.diagnosticChangeReady(true, true))
    }

    @Test fun softwareNativePreparationWaitsForNormalizerAndPresetInEitherOrder() {
        for (selectionPending in listOf(false, true))
            for (nativeRequested in listOf(false, true))
                for (presetReady in listOf(false, true))
                    for (normalizerRequested in listOf(false, true))
                        for (normalizerReady in listOf(false, true)) {
                            val expected = selectionPending || (nativeRequested &&
                                (!presetReady || (normalizerRequested && !normalizerReady)))
                            assertEquals(expected, GameShaderPackPicturePolicy.pending(
                                selectionPending, nativeRequested, presetReady,
                                normalizerRequested, normalizerReady))
                        }
        // A hardware Vulkan graph, or no native graph, never waits for software IO.
        assertFalse(GameShaderPackPicturePolicy.pending(false, true, true, false, false))
        assertFalse(GameShaderPackPicturePolicy.pending(false, false, false, true, false))
        // Completed preparation includes a known missing normalizer, not just success.
        assertFalse(GameShaderPackPicturePolicy.pending(false, true, true, true, true))
    }
}
