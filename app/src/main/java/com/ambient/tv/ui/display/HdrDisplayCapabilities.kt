package com.ambient.tv.ui.display

import android.os.Build
import android.view.Display
import androidx.annotation.RequiresApi

/** Null means the older platform has no active-mode HDR API; empty means no enabled format. */
internal fun enabledHdrTypesForMode(enabled: IntArray, mode: IntArray?): Set<Int> =
    if (mode == null) enabled.toSet() else enabled.toSet().intersect(mode.toSet())

/**
 * System user format restrictions and force-SDR are authoritative; API34+ can further restrict
 * them in the current mode. On a vendor read failure never fall back to a broader mode union.
 * This is display eligibility, not evidence of HDR pixels or HDMI output.
 */
@RequiresApi(24)
internal fun enabledHdrTypesForDisplay(display: Display, capabilities: Display.HdrCapabilities?): Set<Int> {
    if (!display.isValid || capabilities == null) return emptySet()
    return runCatching {
        // The capability list reflects user-disabled HDR formats.
        @Suppress("DEPRECATION")
        val enabledTypes = capabilities.supportedHdrTypes
        enabledHdrTypesForMode(enabledTypes,
            if (Build.VERSION.SDK_INT >= 34) display.mode.supportedHdrTypes else null)
    }.getOrDefault(emptySet())
}
