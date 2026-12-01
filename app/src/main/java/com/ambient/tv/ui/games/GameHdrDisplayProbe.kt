package com.ambient.tv.ui.games

import android.content.Context
import android.os.Build
import android.view.Display
import androidx.core.content.ContextCompat

/**
 * Reads the HDR formats advertised by the physical Android display associated with
 * this UI context. This is not a Vulkan swapchain/surface query and it never enables HDR.
 * An unknown or detached display is treated as SDR/unknown.
 */
internal object GameHdrDisplayProbe {
    fun capture(context: Context): GameHdrDisplayCapabilities {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return GameHdrDisplayCapabilities()
        return runCatching {
            val display = ContextCompat.getDisplayOrDefault(context)
            if (!display.isValid) return GameHdrDisplayCapabilities()
            @Suppress("DEPRECATION")
            val hdr = display.hdrCapabilities ?: return GameHdrDisplayCapabilities()
            // HdrCapabilities respects disabled HDR types and force-SDR. Since API 34
            // the active mode can additionally restrict those enabled formats.
            val types = gameEnabledHdrTypes(
                hdr.supportedHdrTypes,
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
                    display.mode.supportedHdrTypes else null,
            )

            GameHdrDisplayCapabilities(
                hdr10 = Display.HdrCapabilities.HDR_TYPE_HDR10 in types,
                hlg = Display.HdrCapabilities.HDR_TYPE_HLG in types,
                hdr10Plus = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                    Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS in types,
                dolbyVision = Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION in types,
                peakNits = hdr.desiredMaxLuminance.takeIf { it.isFinite() && it > 0f },
                averageNits = hdr.desiredMaxAverageLuminance.takeIf { it.isFinite() && it > 0f },
                minimumNits = hdr.desiredMinLuminance.takeIf { it.isFinite() && it >= 0f },
            )
        }.getOrDefault(GameHdrDisplayCapabilities())
    }
}

/** Null mode types represent pre-34 APIs; an empty known mode never advertises HDR. */
internal fun gameEnabledHdrTypes(enabled: IntArray, mode: IntArray?): Set<Int> =
    if (mode == null) enabled.toSet() else enabled.toSet().intersect(mode.toSet())
