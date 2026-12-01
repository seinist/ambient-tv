package com.ambient.tv.games

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** A launch plan contains the actual emulator and source, not a speculative preference. */
internal sealed interface GameCoreLaunchResolution {
    val core: GameCore

    data class Ready(override val core: GameCore, val source: GameCoreSource) : GameCoreLaunchResolution
    data class Consent(override val core: GameCore, val reason: String) : GameCoreLaunchResolution
    data class NoAbi(override val core: GameCore) : GameCoreLaunchResolution
    data class Incompatible(override val core: GameCore) : GameCoreLaunchResolution
    data class MissingFirmware(override val core: GameCore, val file: String) : GameCoreLaunchResolution
}

/**
 * Try ABI-compatible, firmware-ready candidates in strategy order. Only an explicit
 * "no signed build, consent required" result permits trying another eligible emulator.
 * Integrity, transport and cancellation failures must not be hidden by fallback.
 * A pinned emulator is represented by a one-element list. An exact origin is never
 * resolved through the automatic network policy.
 */
internal suspend fun resolveGameCoreLaunch(
    candidates: List<GameCore>,
    abi: String,
    exactSource: GameCoreSource? = null,
    missingFirmware: suspend (GameCore) -> String? = { null },
    resolve: suspend (GameCore) -> GameCoreSource,
): GameCoreLaunchResolution {
    val context = currentCoroutineContext()
    context.ensureActive()
    require(candidates.isNotEmpty())
    val compatible = candidates.filter { GameCoreSource.AUTO.supportsCore(it, abi) }
    if (compatible.isEmpty()) return GameCoreLaunchResolution.NoAbi(candidates.first())
    val eligible = if (exactSource == null) compatible else compatible.filter { exactSource.supportsCore(it, abi) }
    if (eligible.isEmpty()) return GameCoreLaunchResolution.Incompatible(compatible.first())
    var missing: GameCoreLaunchResolution.MissingFirmware? = null
    var consent: GameCoreLaunchResolution.Consent? = null
    for (core in eligible) {
        context.ensureActive()
        val firmware = missingFirmware(core)
        context.ensureActive()
        if (firmware != null) {
            if (missing == null) missing = GameCoreLaunchResolution.MissingFirmware(core, firmware)
            continue
        }
        try {
            val source = exactSource ?: resolve(core)
            context.ensureActive()
            return GameCoreLaunchResolution.Ready(core, source)
        } catch (error: GameCoreBuildbotConsentRequired) {
            context.ensureActive()
            if (consent == null) consent = GameCoreLaunchResolution.Consent(core, error.message.orEmpty())
        }
    }
    context.ensureActive()
    return consent ?: checkNotNull(missing)
}
