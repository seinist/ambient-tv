package com.ambient.tv.games

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** A launch plan contains the actual emulator and source, not a speculative preference. */
internal sealed interface GameCoreLaunchResolution {
    val core: GameCore

    data class Ready(override val core: GameCore, val source: GameCoreSource) : GameCoreLaunchResolution
    data class Consent(override val core: GameCore, val reason: String) : GameCoreLaunchResolution
}

/**
 * Try compatible, firmware-ready candidates in strategy order. Only an explicit
 * "no signed build, consent required" result permits trying another emulator.
 * Integrity, transport and cancellation failures must not be hidden by fallback.
 * A pinned emulator is represented by a one-element list.
 */
internal suspend fun resolveGameCoreLaunch(
    candidates: List<GameCore>,
    resolve: suspend (GameCore) -> GameCoreSource,
): GameCoreLaunchResolution {
    val context = currentCoroutineContext()
    context.ensureActive()
    require(candidates.isNotEmpty())
    var consent: GameCoreLaunchResolution.Consent? = null
    for (core in candidates) {
        context.ensureActive()
        try {
            val source = resolve(core)
            context.ensureActive()
            return GameCoreLaunchResolution.Ready(core, source)
        } catch (error: GameCoreBuildbotConsentRequired) {
            context.ensureActive()
            if (consent == null) consent = GameCoreLaunchResolution.Consent(core, error.message.orEmpty())
        }
    }
    context.ensureActive()
    return checkNotNull(consent)
}
