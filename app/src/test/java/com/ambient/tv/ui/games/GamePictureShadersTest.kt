package com.ambient.tv.ui.games

import com.ambient.tv.games.GameShader
import com.ambient.tv.games.RetroShaderConfig as ShaderConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GamePictureShadersTest {
    @Test fun presetsUseTheLibretroDroidChain() {
        assertTrue(GameShader.CUT2.config() is ShaderConfig.CUT2)
        assertTrue(GameShader.SMOOTH.config() is ShaderConfig.CUT3)
        assertTrue(GameShader.BICUBIC.config() is ShaderConfig.Custom)
        assertTrue(GameShader.ADAPTIVE.config() is ShaderConfig.Custom)
    }

    @Test fun customEffectsSampleFromTheActualInputTexture() {
        val bicubic = (GamePictureShaders.bicubic() as ShaderConfig.Custom).passes.single()
        val sharpen = (GamePictureShaders.adaptiveSharpen() as ShaderConfig.Custom).passes.single()
        assertEquals(false, bicubic.linear)
        assertEquals(false, sharpen.linear)
        assertTrue(bicubic.fragment.contains("textureSize"))
        assertTrue(bicubic.fragment.contains("cubic("))
        assertTrue(sharpen.fragment.contains("textureSize"))
        assertTrue(sharpen.fragment.contains("smoothstep"))
    }

    @Test fun bicubicWeightReuseIsTheProductionDefault() {
        val normal = (GameShader.BICUBIC.config() as ShaderConfig.Custom).passes.single()
        val reference = (GamePictureShaders.bicubic(precomputeWeights = false) as ShaderConfig.Custom).passes.single()
        val candidate = (GamePictureShaders.bicubic(precomputeWeights = true) as ShaderConfig.Custom).passes.single()
        assertEquals(candidate.fragment, normal.fragment)
        assertEquals(GamePictureShaders.BICUBIC, normal.fragment)
        assertEquals(candidate.fragment.replace("#define AMBIENT_GAME_BICUBIC_WEIGHTS 1",
            "#define AMBIENT_GAME_BICUBIC_WEIGHTS 0"), reference.fragment)
        assertTrue(candidate.fragment.contains("#define AMBIENT_GAME_BICUBIC_WEIGHTS 1"))
        assertTrue(reference.fragment.contains("#define AMBIENT_GAME_BICUBIC_WEIGHTS 0"))
        assertEquals(reference.vertex, candidate.vertex)
        assertEquals(false, candidate.linear)
        assertTrue(reference.fragment.contains("float weight = cubic(float(i) - fraction.x) * cubic(float(j) - fraction.y);"))
        assertTrue(candidate.fragment.contains("float weight = wx[i + 1] * wy;"))
        assertTrue(candidate.fragment.contains("sum += texture2D(texture, clamp(uv, vec2(0.0), vec2(1.0))) * weight;"))
    }
}
