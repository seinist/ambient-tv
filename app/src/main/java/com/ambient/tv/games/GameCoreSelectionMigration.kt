package com.ambient.tv.games

/** Lazily copy once, even when restoring thousands of old per-game profile selections. */
internal fun migrateGameCoreSourceSelections(
    values: Map<String, String>,
    replacements: Map<String, String>,
): Map<String, String> {
    var migrated: MutableMap<String, String>? = null
    for ((key, value) in values) {
        val exactKey = when {
            key == "core_source" -> null
            key.startsWith("syscoresource.") -> "syscoreexact." + key.removePrefix("syscoresource.")
            key.startsWith("gamecoresource.") -> "gamecoreexact." + key.removePrefix("gamecoresource.")
            else -> continue
        }
        val replacement = replacements[value] ?: continue
        if (replacement == value) continue
        val target = migrated ?: values.toMutableMap().also { migrated = it }
        target[key] = replacement
        if (exactKey != null) target.remove(exactKey)
    }
    return migrated ?: values
}
