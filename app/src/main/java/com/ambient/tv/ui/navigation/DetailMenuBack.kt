package com.ambient.tv.ui.navigation

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * TV: opens the sidebar from a detail page, like Back on every browse page. Null on handhelds,
 * where Back keeps leaving the page. The on-screen Back chip always returns to the previous page.
 */
val LocalDetailMenuBack = staticCompositionLocalOf<(() -> Unit)?> { null }

/**
 * Hardware Back on a detail destination. Compose it before the screen: a dialog, panel or
 * editor inside the screen registers later and therefore still closes first.
 */
@Composable
fun DetailMenuBackHandler() {
    val openMenu = LocalDetailMenuBack.current ?: return
    BackHandler(onBack = openMenu)
}
