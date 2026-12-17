package com.ambient.tv.ui.common.projectm

import kotlin.random.Random

/** A new visualizer follows the same order setting and filtered pool as later changes. */
internal fun initialProjectMPreset(
    presets: List<ProjectMPreset>,
    currentPath: String?,
    shuffle: Boolean,
    chooseIndex: (Int) -> Int = { Random.nextInt(it) },
): ProjectMPreset? {
    // Changing the filter or rebuilding a GL surface must not replace an active/manual preset.
    currentPath?.let { return ProjectMPreset(it) }
    if (presets.isEmpty()) return null
    return presets[if (shuffle) chooseIndex(presets.size) else 0]
}

/**
 * Sequential mode also starts at the first entry when the previous preset is outside the pool.
 * [avoid] (presets too heavy for this device right now) is skipped while anything else remains.
 */
internal fun nextProjectMPreset(
    presets: List<ProjectMPreset>,
    currentPath: String?,
    shuffle: Boolean,
    recent: Collection<String>,
    chooseIndex: (Int) -> Int = { Random.nextInt(it) },
    avoid: Set<String> = emptySet(),
): ProjectMPreset? {
    if (presets.isEmpty()) return null
    if (!shuffle || presets.size == 1) {
        val currentIndex = presets.indexOfFirst { it.assetPath == currentPath }
        // Never the current preset again: the following entries in order, then plain "next".
        val following = if (currentIndex < 0) presets.size else presets.size - 1
        return (1..following).asSequence().map { presets[(currentIndex + it) % presets.size] }
            .firstOrNull { it.assetPath !in avoid } ?: presets[(currentIndex + 1) % presets.size]
    }
    val alternatives = presets.filter { it.assetPath != currentPath }
    val pool = alternatives.filter { it.assetPath !in avoid }.ifEmpty { alternatives }
    val candidates = pool.filter { it.assetPath !in recent }
        .ifEmpty { pool }
        .ifEmpty { presets }
    return candidates[chooseIndex(candidates.size)]
}
