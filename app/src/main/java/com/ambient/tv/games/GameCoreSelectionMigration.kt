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

/** One immutable settings publication for a scoped emulator/profile selection. */
internal fun updateGameCoreSelection(
    values: Map<String, String>,
    changes: Map<String, String?>,
): Map<String, String> {
    if (changes.all { (key, value) -> values[key] == value }) return values
    return values.toMutableMap().apply {
        for ((key, value) in changes) {
            if (value == null) remove(key) else put(key, value)
        }
    }
}

/** Flags are subordinate to their selected emulator and concrete public source. */
internal fun isExactCoreSelection(
    marker: String?,
    hasValidCore: Boolean,
    rawSource: String?,
    concretePublicSources: Set<String>,
): Boolean = marker == "1" && hasValidCore && rawSource in concretePublicSources

/** A restored orphaned AUTO flag must not discard a valid inherited emulator. */
internal fun isExplicitAutomaticCoreSelection(marker: String?, rawSource: String?, autoKey: String): Boolean =
    marker == "1" && rawSource == autoKey
