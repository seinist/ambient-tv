package com.ambient.tv.ui.navigation

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable

/**
 * Hardware Back on a detail destination goes up one level, like the on-screen Back chip: from an
 * episode to its season, from a season to the series, from there to the list it was opened from.
 * The app menu opens with Back only on a system's top level (and with Left at the left edge anywhere).
 * Compose it before the screen: a dialog, panel or editor inside the screen registers later and
 * therefore still closes first. Phones keep the system's own Back.
 */
@Composable
fun DetailBackHandler(onBack: () -> Unit) {
    if (com.ambient.tv.ui.mobile.LocalHandheldUi.current) return
    BackHandler(onBack = onBack)
}
