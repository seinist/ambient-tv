package com.ambient.tv.games

/** Resolve legacy global, system and game IDs without rewriting stored backups or sync data.
 * Explicit pack IDs remain unchanged, and uninstall never erases a user's choice. */
object GameShaderPackMigration {
    private val byKey = mapOf(
        "scalefx" to "native-scalefx",
        "sabr" to "native-sabr",
        "xbr-lv2" to "native-xbr-lv2",
        "xbrz-freescale" to "native-xbrz-freescale",
        "2xsal" to "native-xsal-2x",
        "super-2xsai" to "native-super-2xsai",
        "super-eagle" to "native-super-eagle",
        "scalehq2x" to "native-scalehq-2x",
    )
    fun selection(value: String?): String? =
        if (value?.startsWith("pack:") == true) value.removePrefix("pack:")
        else byKey[value]?.let { "ambient-extras/" + it }

    fun isExternal(shader: GameShader): Boolean = shader.key in byKey

    fun legacyKey(selection: String?): String? =
        byKey.entries.firstOrNull { "ambient-extras/" + it.value == selection }?.key
}

/** Functional groups, independent of upstream author/license. Unknown future
 * presets retain the broad signed category instead of guessing from titles. */
enum class GameShaderPackFamily {
    PIXEL_ACCURATE, PIXEL_ART, GENERAL, NEURAL, INTERPOLATION, CLASSIC, CRT, HANDHELD, SIGNAL, EFFECTS;

    companion object {
        fun of(preset: InstalledGameShaderPreset): GameShaderPackFamily {
            val id = preset.selection.substringAfter('/')
            return when (preset.category) {
                "crt" -> CRT
                "handheld" -> HANDHELD
                "signal" -> SIGNAL
                "effects" -> EFFECTS
                else -> when {
                    id in setOf("sharp-shimmerless","bandlimit-pixel") -> PIXEL_ACCURATE
                    id.startsWith("artcnn-") || id.startsWith("cunny-") || id.startsWith("nnedi3-") -> NEURAL
                    id in setOf("fsr-easu","fsr1","nis","adaptive-deblur") -> GENERAL
                    id in setOf("jinc2","ddt") -> INTERPOLATION
                    id in setOf("scale2x","scale3x","native-xsal-2x","native-super-2xsai","native-super-eagle","native-scalehq-2x") -> CLASSIC
                    else -> PIXEL_ART
                }
            }
        }
    }
}
