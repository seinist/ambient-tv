package com.ambient.tv.games.metadata

/** Quota identity belongs to the account, not to the current password or the redirect host. */
internal fun gameProviderCredentialScope(provider: String, keys: GameMetadataCredentials): String = when (provider) {
    GameMetadataProviderIds.SCREENSCRAPER -> gameMetadataTupleDigest("provider-quota:v1", provider,
        keys.screenScraperDevId.orEmpty(), keys.screenScraperUser.orEmpty())
    GameMetadataProviderIds.THEGAMESDB -> gameMetadataTupleDigest("provider-quota:v1", provider,
        keys.theGamesDbApiKey.orEmpty())
    else -> gameMetadataTupleDigest("provider-quota:v1", provider)
}

internal sealed interface GameProviderReservation {
    data object Granted : GameProviderReservation
    data class Wait(val millis: Long) : GameProviderReservation
    data class Blocked(val millis: Long) : GameProviderReservation
}

private fun providerMonotonicClock(): () -> Long {
    val origin = System.nanoTime()
    return { (System.nanoTime() - origin) / 1_000_000L }
}

/** Atomic per-account pacing. A caller must reserve again after every delay. */
internal class GameProviderThrottle(private val now: () -> Long = providerMonotonicClock()) {
    private data class State(var interval: Long = 250, var next: Long = 0, var cooldown: Long = 0)
    private val states = mutableMapOf<String, State>()

    private fun deadline(time: Long, duration: Long): Long =
        if (time > Long.MAX_VALUE - duration) Long.MAX_VALUE else time + duration

    @Synchronized
    fun reserve(scope: String): GameProviderReservation {
        val time = now()
        val state = states.getOrPut(scope) { State() }
        if (state.cooldown > time) return GameProviderReservation.Blocked(state.cooldown - time)
        if (state.next > time) return GameProviderReservation.Wait(state.next - time)
        state.next = deadline(time, state.interval)
        return GameProviderReservation.Granted
    }

    @Synchronized
    fun cooldownRemaining(scope: String): Long {
        val time = now()
        val cooldown = states[scope]?.cooldown ?: return 0L
        return if (cooldown > time) cooldown - time else 0L
    }

    @Synchronized
    fun recordInterval(scope: String, millis: Long) {
        require(millis in 250..60_000)
        val state = states.getOrPut(scope) { State() }
        state.interval = millis
        state.next = maxOf(state.next, deadline(now(), millis))
    }

    @Synchronized
    fun recordCooldown(scope: String, millis: Long) {
        require(millis > 0)
        val state = states.getOrPut(scope) { State() }
        state.cooldown = maxOf(state.cooldown, deadline(now(), millis))
    }
}
