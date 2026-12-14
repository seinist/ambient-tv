package com.ambient.tv.ui.player

/** Last valid VOD duration, scoped to one media item/version rather than its decoder. */
internal data class PlayerTimelineDuration(
    val sourceIdentity: String? = null,
    val durationMs: Long = 0L,
) {
    fun update(
        sourceIdentity: String,
        durationMs: Long,
        retainDuration: Boolean = true,
        fallbackDurationMs: Long = 0L,
    ): PlayerTimelineDuration {
        val nextDuration = when {
            durationMs > 0L -> durationMs
            retainDuration && this.sourceIdentity == sourceIdentity && this.durationMs > 0L -> this.durationMs
            retainDuration && fallbackDurationMs > 0L -> fallbackDurationMs
            else -> 0L
        }
        // Normal position ticks do not change the retained timeline identity.
        if (this.sourceIdentity == sourceIdentity && this.durationMs == nextDuration) return this
        return PlayerTimelineDuration(sourceIdentity, nextDuration)
    }
}
