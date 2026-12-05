package com.ambient.tv.ui.common

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.graphics.compositeOver
import com.ambient.tv.ui.theme.AppBackground
import com.ambient.tv.ui.theme.AppSurfaceRaised
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtworkLoadingColorTest {
    private val palettes = listOf(
        AppBackground to AppSurfaceRaised,
        Color.Black to Color(0xFF151515),
        Color(0xFF111318) to Color(0xFF252930),
    )

    @Test fun everyPulseFrameMatchesGridSkeletonOverDarkPageAndIsOpaque() {
        for ((base, raised) in palettes) {
            for (ms in 0L..3600L step 10L) {
                val pulse = SkeletonPulseCurve.alpha(ms)
                val color = artworkLoadingColor(base, raised, pulse)
                assertEquals(1f, color.alpha, 0f)
                assertEquals(ColorSpaces.Srgb, color.colorSpace)
                assertEquals(raised.copy(alpha = pulse).compositeOver(base), color)
                assertTrue(maxOf(color.red, color.green, color.blue) <= 40f / 255f)
            }
        }
    }

    @Test fun staticAndAnimatedStatesMeetWithoutABrightnessJump() {
        for ((base, raised) in palettes) {
            fun frame(pulse: Float) = artworkLoadingColor(base, raised, pulse)
            assertEquals(artworkLoadingColor(base, raised), frame(SkeletonPulseCurve.alpha(0L)))
            assertTrue(frame(0.28f).red < frame(0.62f).red)
            assertEquals(frame(0f), frame(-1f))
            assertEquals(frame(1f), frame(2f))
        }
    }
}
