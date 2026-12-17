package com.ambient.tv.ui.mymedia

import androidx.compose.runtime.Composable
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.ambient.tv.ui.home.HomeScreen
import com.ambient.tv.ui.home.HomeViewModel

/**
 * My Media's overview: the same page the media servers get (hero, header, overview options,
 * rows, focus and back behaviour), filled from the local library.
 */
@Composable
fun MyMediaLibraryScreen(
    onItemClick: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenAppHome: () -> Unit = {},
    onBack: (() -> Unit)? = null,
    viewModel: HomeViewModel = hiltViewModel(),
    onOpenRelevantSettings: (String) -> Unit = { onOpenSettings() },
) {
    HomeScreen(
        focusStateKey = "mymedia:home",
        onOpenSettings = onOpenSettings,
        onOpenRelevantSettings = onOpenRelevantSettings,
        onOpenAppHome = onOpenAppHome,
        onBack = onBack,
        onItemClick = onItemClick,
        myMediaOnly = true,
        viewModel = viewModel,
    )
}
