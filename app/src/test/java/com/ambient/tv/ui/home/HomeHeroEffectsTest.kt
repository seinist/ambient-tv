package com.ambient.tv.ui.home

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeHeroEffectsTest {
    @Test fun prismBackgroundBeamTapersAtScreenEdges() {
        assertEquals(0f, homePrismBeamEnvelope(0f), 0.0001f)
        assertEquals(1f, homePrismBeamEnvelope(0.5f), 0.0001f)
        assertEquals(0f, homePrismBeamEnvelope(1f), 0.0001f)
        assertEquals(homePrismBeamEnvelope(0.2f), homePrismBeamEnvelope(0.8f), 0.0001f)
        assertTrue(homePrismBeamEnvelope(0.1f) < homePrismBeamEnvelope(0.25f))
    }

    @Test fun angularProfileIsCenteredFeatheredAndIncreasing() {
        val colors = listOf(Color.Red, Color.Green, Color.Blue)
        val (tints, stops) = homeAngularStops(0.03f, 0.02f, colors)
        assertEquals(tints.size, stops.size)
        assertEquals(listOf(0f, 0.45f, 0.47f, 0.5f, 0.53f, 0.55f, 1f), stops.map { Math.round(it * 100f) / 100f })
        assertTrue(stops.zipWithNext().all { (a, b) -> b > a })
        // Transparent outside the cone, the given colors inside.
        assertEquals(listOf(Color.Transparent, Color.Transparent), tints.take(2))
        assertEquals(colors, tints.subList(2, 5))
        assertEquals(listOf(Color.Transparent, Color.Transparent), tints.takeLast(2))
    }

    @Test fun prismSpectrumRunsRedToVioletTowardsTheArtwork() {
        val spectrum = homePrismSpectrum(Color.Black)
        assertEquals(6, spectrum.size)
        assertTrue(spectrum.first().red > spectrum.first().blue)
        assertTrue(spectrum.last().blue > spectrum.last().green)
    }
}
