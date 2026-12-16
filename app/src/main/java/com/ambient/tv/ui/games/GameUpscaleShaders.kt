package com.ambient.tv.ui.games

import com.ambient.tv.games.GameShader
import com.ambient.tv.games.GameShaderPackMigration
import com.ambient.tv.games.RetroShaderConfig as ShaderConfig

/** Legacy keys stay valid, but the original advanced algorithms now live in the
 * signed optional package. The default here is only the explicit missing-pack
 * fallback. GamePlayer resolves the real chain before creating the renderer. */
internal object GameUpscaleShaders {
    fun supports(shader: GameShader): Boolean = GameShaderPackMigration.isExternal(shader)

    private val fallback = ShaderConfig.Custom(listOf(ShaderConfig.Custom.ShaderPass(
        vertex = "#version 100\n#define VERTEX\n" + GameUpscaleShaderSources.STOCK,
        fragment = "#version 100\n#define FRAGMENT\n" + GameUpscaleShaderSources.STOCK,
        linear = false,
    )))

    fun config(shader: GameShader): ShaderConfig.Custom {
        require(supports(shader))
        return fallback
    }
}
