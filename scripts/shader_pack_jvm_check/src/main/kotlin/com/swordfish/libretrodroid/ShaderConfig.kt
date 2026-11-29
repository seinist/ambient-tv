package com.swordfish.libretrodroid
sealed class ShaderConfig {
    data class Custom(val passes: List<ShaderPass>): ShaderConfig() {
        data class ShaderPass(val vertex: String, val fragment: String, val linear: Boolean = false,
                              val scale: Float = 1f, val floatFramebuffer: Boolean = false)
    }
}
