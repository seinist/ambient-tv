package com.ambient.tv.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.ambient.tv.R
import com.ambient.tv.data.local.AppPreferences

/**
 * How much of the settings is shown, in Settings and in the player panel alike (as in Kodi).
 * A hidden setting keeps its value and keeps working; search and direct shortcuts still reach
 * every page. Declaration order is the order of growing detail.
 */
enum class SettingsLevel(val key: String, val labelRes: Int) {
    SIMPLE("simple", R.string.settings_level_simple),
    ADVANCED("advanced", R.string.settings_level_advanced),
    EXPERT("expert", R.string.settings_level_expert);

    /** True when something assigned to [required] is shown at this level. */
    fun shows(required: SettingsLevel): Boolean = ordinal >= required.ordinal

    companion object {
        fun fromKey(key: String?): SettingsLevel = entries.firstOrNull { it.key == key } ?: EXPERT
    }
}

/** One observable level for every open settings surface. */
object SettingsLevels {
    private var chosen by mutableStateOf<SettingsLevel?>(null)

    fun current(preferences: AppPreferences): SettingsLevel =
        chosen ?: SettingsLevel.fromKey(preferences.settingsLevelKey)

    fun set(preferences: AppPreferences, level: SettingsLevel) {
        preferences.settingsLevelKey = level.key
        refresh(preferences)
    }

    /** Apply an imported choice to settings surfaces that already observed the previous level. */
    fun refresh(preferences: AppPreferences) {
        chosen = SettingsLevel.fromKey(preferences.settingsLevelKey)
    }
}

@Composable
fun rememberSettingsLevel(): SettingsLevel {
    val context = LocalContext.current
    val preferences = remember(context) { com.ambient.tv.ui.player.videoImagePreferences(context) }
    return SettingsLevels.current(preferences)
}

/**
 * Rows of the "Standard-Player" settings page by level. Simple keeps the everyday choices (back
 * behaviour, performance mode, saved settings, refresh rate matching, OSD); Advanced adds the
 * player choice, its check and the display mode; Expert adds the fine tuning. Unknown rows are
 * Simple, so a row never disappears by accident.
 */
internal fun playbackRowLevel(row: String): SettingsLevel = when (row) {
    "check", "player", "overview", "display-notifications", "display-double", "display-mode", "network-buffer" ->
        SettingsLevel.ADVANCED
    "test-duration", "display-3-2", "display-sync", "display-pause", "display-modes-allowed" -> SettingsLevel.EXPERT
    else -> SettingsLevel.SIMPLE
}

/** Every row [playbackRowLevel] assigns above Simple; the test keeps them reachable. */
internal val playbackLeveledRows = listOf("check", "player", "overview", "display-notifications", "display-double",
    "display-mode", "network-buffer", "test-duration", "display-3-2", "display-sync", "display-pause", "display-modes-allowed")

/**
 * Rows above Simple on the other pages, as "page:row". Everyday choices stay Simple; Advanced adds
 * timing and thresholds; Expert adds rarely needed fine tuning. A row that is not listed is Simple.
 */
internal val settingRowLevels: Map<String, SettingsLevel> = mapOf(
    "next-up:minimal" to SettingsLevel.ADVANCED,
    "next-up:credits-delay" to SettingsLevel.ADVANCED,
    "next-up:lead-time" to SettingsLevel.ADVANCED,
    "next-up:still-watching" to SettingsLevel.ADVANCED,
    "next-up:confirmation-timeout" to SettingsLevel.EXPERT,
    "next-up:sleep-warning" to SettingsLevel.ADVANCED,
    "seek:min-pause" to SettingsLevel.ADVANCED,
    "seek:watched-threshold" to SettingsLevel.ADVANCED,
    "seek:ignore-end" to SettingsLevel.EXPERT,
    "live-tv:timeshift-size" to SettingsLevel.ADVANCED,
    // Audio profiles (settings page and player panel share the editor).
    "audio:pcm-channels" to SettingsLevel.ADVANCED,
    "audio:unsupported" to SettingsLevel.ADVANCED,
    "audio:mix-details" to SettingsLevel.ADVANCED,
    "audio:replaygain" to SettingsLevel.ADVANCED,
    "video:frame-handoff" to SettingsLevel.EXPERT,
)

internal fun settingRowLevel(id: String): SettingsLevel = settingRowLevels[id] ?: SettingsLevel.SIMPLE

/** Areas of the player's video panel: what a level shows. */
internal fun videoSectionLevel(key: String): SettingsLevel = when (key) {
    "scaling", "motion" -> SettingsLevel.SIMPLE
    // Output (display mode, HDR, frame handoff) joins the engine areas; its expert rows carry their own level.
    else -> SettingsLevel.ADVANCED
}
