package com.ambient.tv.ui.display

import android.os.Build
import android.view.Window
import timber.log.Timber

/**
 * Game mode of the display (Window.setPreferMinimalPostProcessing, API 30): over HDMI the device
 * sends ALLM and the game content type, a built-in TV panel switches to its own low-latency mode,
 * and set-top boxes use the signal to turn off their on-device processing. The TV typically turns
 * off motion interpolation and picture enhancers while it is set, so it is only requested while a
 * game or a game stream is on screen, never for films. Switching can show a short blank on some TVs.
 */
internal object LowLatencyDisplayRequest {
    fun set(window: Window?, enabled: Boolean, owner: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || window == null) return
        if (window.attributes.preferMinimalPostProcessing == enabled) return
        runCatching { window.setPreferMinimalPostProcessing(enabled) }
            .onFailure { Timber.w(it, "Display game mode %s failed (%s)", if (enabled) "request" else "release", owner) }
            .onSuccess {
                val supported = runCatching { window.decorView.display?.isMinimalPostProcessingSupported }.getOrNull()
                Timber.i("Display game mode %s for %s (display supports it: %s)",
                    if (enabled) "requested" else "released", owner, supported?.toString() ?: "unknown")
            }
    }
}
