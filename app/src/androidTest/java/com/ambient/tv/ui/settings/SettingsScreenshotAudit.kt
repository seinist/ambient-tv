package com.ambient.tv.ui.settings

import android.app.Instrumentation
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.tv.material3.MaterialTheme
import com.ambient.tv.ui.catalog.UiCatalogActivity
import com.ambient.tv.ui.theme.AmbientTvTheme

/**
 * Renders the real settings screens (TV or phone layout) and stores them as PNG files, so the
 * screens can be compared with the design mockups. Reads stored settings only; changes nothing.
 */
internal class SettingsScreenshotAudit(private val instrumentation: Instrumentation, private val log: (String) -> Unit) {
    private fun main(action: () -> Unit) {
        var error: Throwable? = null
        instrumentation.runOnMainSync { runCatching(action).onFailure { error = it } }
        error?.let { throw it }
    }

    // Never waitForIdleSync: the clock and focus animations keep the main thread busy for good.
    private fun settle(ms: Long = 2500) { Thread.sleep(ms); main { } }

    private fun shot(name: String) {
        val dir = checkNotNull(instrumentation.targetContext.getExternalFilesDir("settings-screens"))
        val image = checkNotNull(instrumentation.uiAutomation.takeScreenshot()) { "No screenshot for $name" }
        try {
            java.io.File(dir, "$name.png").outputStream().use { image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            log("saved $name.png ${image.width}x${image.height}")
        } finally { image.recycle() }
    }

    private fun key(code: Int) {
        val now = android.os.SystemClock.uptimeMillis()
        instrumentation.uiAutomation.injectInputEvent(android.view.KeyEvent(now, now, android.view.KeyEvent.ACTION_DOWN, code, 0), false)
        instrumentation.uiAutomation.injectInputEvent(android.view.KeyEvent(now, now + 20, android.view.KeyEvent.ACTION_UP, code, 0), false)
        settle(700)
    }

    fun run(activity: UiCatalogActivity, handheld: Boolean, pages: List<String>) {
        val mode = if (handheld) "phone" else "tv"
        val target = mutableStateOf<String?>(null)
        // A few sources without accounts, so the source list and a source page have something to show.
        lateinit var viewModel: SettingsViewModel
        main {
            viewModel = androidx.lifecycle.ViewModelProvider(activity)[SettingsViewModel::class.java]
            viewModel.onYoutubeEnabledChanged(true)
            viewModel.onRadioEnabledChanged(true)
            viewModel.onTvheadendEnabledChanged(true)
            viewModel.onTvheadendHostChanged("192.168.1.30")
            viewModel.onPlexEnabledChanged(true)
            viewModel.onHostChanged("192.168.1.20")
        }
        main {
            activity.setContent {
                AmbientTvTheme {
                    CompositionLocalProvider(
                        androidx.tv.material3.LocalContentColor provides MaterialTheme.colorScheme.onSurface,
                        com.ambient.tv.ui.mobile.LocalHandheldUi provides handheld,
                    ) {
                        key(target.value) {
                            SettingsScreen(onBack = {}, onDone = {}, initialCategoryKey = target.value, viewModel = viewModel)
                        }
                    }
                }
            }
        }
        settle(4000)
        shot("$mode-overview")
        // TV: the area list with each area's pages (Down moves through the areas).
        if (!handheld) {
            // Left from the page list lands on the selected area in the area list.
            key(android.view.KeyEvent.KEYCODE_DPAD_LEFT)
            repeat(SettingsArea.entries.size - 1) { index ->
                key(android.view.KeyEvent.KEYCODE_DPAD_DOWN)
                shot("$mode-area-${index + 1}")
            }
        }
        for (page in pages) {
            main { target.value = page }
            settle()
            shot("$mode-page-$page")
        }
    }
}
