package com.ambient.tv.data.local

import kotlinx.serialization.Serializable

/** Presentation and confirmation options shared by the independent source settings. */
@Serializable
data class SourceNextUpSettings(
    val enabled: Boolean = true,
    val overlayEnabled: Boolean = true,
    val minimalEnabled: Boolean = false,
    val leadSeconds: Int = 30,
    val confirmationTimeoutSeconds: Int = 60,
) {
    fun normalized() = copy(
        leadSeconds = leadSeconds.takeIf { it in AppPreferences.NEXT_UP_LEAD_SECONDS } ?: 30,
        confirmationTimeoutSeconds = confirmationTimeoutSeconds.takeIf { it in AppPreferences.NEXT_UP_CONFIRMATION_TIMEOUT_VALUES } ?: 60,
    )

    /** Merge only fields edited locally, preserving unrelated incoming TV sync edits. */
    fun mergeEdits(baseline: SourceNextUpSettings, stored: SourceNextUpSettings) = SourceNextUpSettings(
        enabled = if (enabled != baseline.enabled) enabled else stored.enabled,
        overlayEnabled = if (overlayEnabled != baseline.overlayEnabled) overlayEnabled else stored.overlayEnabled,
        minimalEnabled = if (minimalEnabled != baseline.minimalEnabled) minimalEnabled else stored.minimalEnabled,
        leadSeconds = if (leadSeconds != baseline.leadSeconds) leadSeconds else stored.leadSeconds,
        confirmationTimeoutSeconds = if (confirmationTimeoutSeconds != baseline.confirmationTimeoutSeconds) confirmationTimeoutSeconds else stored.confirmationTimeoutSeconds,
    )
}

@Serializable
data class MonogramNextUpSettings(
    val presentation: SourceNextUpSettings = SourceNextUpSettings(),
    val autoplay: Boolean = false,
    val stillWatchingEvery: Int = 3,
) {
    fun normalized() = copy(
        presentation = presentation.normalized(),
        stillWatchingEvery = stillWatchingEvery.takeIf { it in AppPreferences.NEXT_UP_STILL_WATCHING_VALUES } ?: 3,
    )

    fun mergeEdits(baseline: MonogramNextUpSettings, stored: MonogramNextUpSettings) = MonogramNextUpSettings(
        presentation = presentation.mergeEdits(baseline.presentation, stored.presentation),
        autoplay = if (autoplay != baseline.autoplay) autoplay else stored.autoplay,
        stillWatchingEvery = if (stillWatchingEvery != baseline.stillWatchingEvery) stillWatchingEvery else stored.stillWatchingEvery,
    )
}

/**
 * The Next Up options offered in the player panel for the source that is playing. They are the
 * same stored values as in Settings; [creditsDelaySeconds] exists for library playback only.
 */
data class NextUpPanelSettings(
    val overlayEnabled: Boolean,
    val minimalEnabled: Boolean,
    val leadSeconds: Int,
    val creditsDelaySeconds: Int? = null,
)

