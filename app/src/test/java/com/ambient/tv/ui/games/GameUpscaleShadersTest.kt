package com.ambient.tv.ui.games

import com.ambient.tv.games.GameHdrToneMap
import com.ambient.tv.games.GameShader
import com.ambient.tv.games.GameShaderPackMigration
import com.ambient.tv.games.RetroShaderConfig as ShaderConfig
import org.junit.Assert.*
import org.junit.Test

class GameUpscaleShadersTest {
    @Test fun migratedFiltersHaveOnlyTheStockFallbackInDex() {
        val filters = GameShader.entries.filter(GameUpscaleShaders::supports)
        assertEquals(8, filters.size)
        filters.forEach { shader ->
            assertNotNull(GameShaderPackMigration.selection(shader.key))
            val fallback = GameUpscaleShaders.config(shader)
            assertEquals(1, fallback.passes.size)
            assertEquals(1f, fallback.passes.single().scale, 0f)
            assertFalse(fallback.passes.single().linear)
            assertFalse(fallback.passes.single().floatFramebuffer)
            assertSame(fallback, shader.config(1.5f))
        }
    }

    @Test fun missingPackFallbackStillRetainsHdrAndEffectHandling() {
        val filter = GameUpscaleShaders.config(GameShader.SCALEFX)
        val effect = GamePictureEffect.apply(filter, GameShader.COLOR_BOOST) as ShaderConfig.Custom
        assertEquals(filter.passes, effect.passes.drop(1))
        for (input in listOf(GameHdrToneMap.PQ, GameHdrToneMap.HLG)) {
            val result = GameHdrToneMapShader.forGame(GameShader.SCALEFX, input, true) as ShaderConfig.PrependPass
            assertSame(filter, result.filter)
            assertFalse(result.pass.linear)
        }
    }
}
