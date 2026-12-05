package com.ambient.tv.ui.common

import androidx.compose.ui.graphics.colorspace.ColorSpaces
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtworkLoadingColorTest {
    @Test fun everyPulseFrameIsOpaqueAndDarkSdr() {
        for (ms in 0L..3600L step 10L) {
            val color = artworkLoadingColor(SkeletonPulseCurve.alpha(ms))
            assertEquals(1f, color.alpha, 0f)
            assertEquals(ColorSpaces.Srgb, color.colorSpace)
            assertTrue(color.red in 0.06f..0.11f)
            assertEquals(color.red, color.green, 0f)
            assertEquals(color.red, color.blue, 0f)
        }
    }

    @Test fun staticAndAnimatedStatesMeetWithoutABrightnessJump() {
        assertEquals(artworkLoadingColor(), artworkLoadingColor(SkeletonPulseCurve.alpha(0L)))
        assertTrue(artworkLoadingColor(0.28f).red < artworkLoadingColor(0.62f).red)
        assertEquals(artworkLoadingColor(0f), artworkLoadingColor(-1f))
        assertEquals(artworkLoadingColor(1f), artworkLoadingColor(2f))
    }
}
