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
            else -> system.core.id
        }
        // Keep the registered default as fallback; don't assume every alternate supports every format.
        return listOfNotNull(system.core(preferred), system.core).distinctBy { it.id }
    }

    fun builds(core: GameCore, abi: String, strategy: GameCoreStrategy, cortexA57: Boolean): List<GameCoreSource> {
        val standard = listOf(GameCoreSource.AMBIENT, GameCoreSource.OPTIMIZED,
            GameCoreSource.CITRA_ARM64_JIT, GameCoreSource.YABAUSE_ARM64_JIT, GameCoreSource.OPTIMIZED_A57)
        val performance = listOf(GameCoreSource.CITRA_ARM64_JIT, GameCoreSource.YABAUSE_ARM64_JIT,
            GameCoreSource.OPTIMIZED_A57, GameCoreSource.OPTIMIZED, GameCoreSource.AMBIENT)
        val compatibility = listOf(GameCoreSource.AMBIENT, GameCoreSource.OPTIMIZED,
            GameCoreSource.OPTIMIZED_A57, GameCoreSource.CITRA_ARM64_JIT, GameCoreSource.YABAUSE_ARM64_JIT)
        return (when (strategy) {
            GameCoreStrategy.PERFORMANCE -> performance
            GameCoreStrategy.COMPATIBILITY -> compatibility
            else -> standard
        })
            .filter { it.supportsCore(core, abi) && (it != GameCoreSource.OPTIMIZED_A57 || cortexA57) } +
            listOf(GameCoreSource.BUILDBOT).filter { it.supportsCore(core, abi) }
    }
}
