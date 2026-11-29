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
