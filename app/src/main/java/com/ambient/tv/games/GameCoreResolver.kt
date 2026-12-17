package com.ambient.tv.games

/** User intent, independent of the build publisher or compiler profile. */
enum class GameCoreStrategy(val key: String) {
    BALANCED("balanced"), COMPATIBILITY("compatibility"), PERFORMANCE("performance"), ACCURACY("accuracy");

    companion object {
        fun fromKey(key: String?) = entries.firstOrNull { it.key == key } ?: BALANCED
    }
}

/** Conservative recommendations. Missing measurements never imply that a variant is faster. */
object GameCoreResolver {
    fun cores(system: GameSystem, strategy: GameCoreStrategy, extension: String): List<GameCore> {
        // Only prefer alternatives for known common cartridge formats, not ambiguous archives/discs.
        val preferred = when {
            strategy == GameCoreStrategy.PERFORMANCE && system.id == "snes" && extension in setOf("sfc", "smc") -> "snes9x2010"
            strategy == GameCoreStrategy.ACCURACY && system.id == "snes" && extension in setOf("sfc", "smc") -> "bsnes"
            strategy == GameCoreStrategy.ACCURACY && system.id == "nes" && extension == "nes" -> "mesen"
            strategy == GameCoreStrategy.ACCURACY && system.id in setOf("gb", "gbc") && extension in setOf("gb", "gbc") -> "sameboy"
            strategy == GameCoreStrategy.ACCURACY && system.id == "a2600" && extension == "a26" -> "stella"
            else -> system.core.id
        }
        // Keep the registered default as fallback; don't assume every alternate supports every format.
        return listOfNotNull(system.core(preferred)?.takeIf { it.opens(extension) }, system.core).distinctBy { it.id }
    }

    fun builds(core: GameCore, abi: String, strategy: GameCoreStrategy, cortexA57: Boolean): List<GameCoreSource> {
        // Only the three signed Ambient TV performance profiles are automatic
        // candidates. Buildbot is an origin, retained as an explicit/installed
        // fallback; archived diagnostic profiles are never selected automatically.
        val standard = GameCoreSource.publicVariants
        val performance = standard.asReversed()
        return (if (strategy == GameCoreStrategy.PERFORMANCE) performance else standard)
            .filter { it.supportsCore(core, abi) && (it != GameCoreSource.OPTIMIZED_A57 || cortexA57) } +
            listOf(GameCoreSource.BUILDBOT).filter { it.supportsCore(core, abi) }
    }
}
