package com.ambient.tv.ui.common

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The fallback card keeps the size limits and positions of its former Box + Column layout. */
class ArtworkFallbackLayoutTest {
    @Test fun compactLabelBelow96By64() {
        assertTrue(artworkFallbackCompact(95.dp, 200.dp))
        assertTrue(artworkFallbackCompact(200.dp, 63.dp))
        assertFalse(artworkFallbackCompact(96.dp, 64.dp))
    }

    @Test fun titleUnderTheEmblemFrom88By112() {
        assertTrue(artworkFallbackShowsTitle(true, 88.dp, 112.dp))
        assertFalse(artworkFallbackShowsTitle(true, 87.dp, 112.dp))
        assertFalse(artworkFallbackShowsTitle(true, 88.dp, 111.dp))
        assertFalse(artworkFallbackShowsTitle(false, 300.dp, 300.dp))
    }

    @Test fun threeTitleLinesFrom170() {
        assertEquals(2, artworkFallbackTitleLines(169.dp))
        assertEquals(3, artworkFallbackTitleLines(170.dp))
    }

    @Test fun emblemAloneIsCentered() {
        assertArrayEquals(intArrayOf(30), artworkFallbackColumnPositions(100, intArrayOf(40), 10))
        // Half pixels round like Alignment.CenterVertically: 2.5 becomes 3.
        assertArrayEquals(intArrayOf(3), artworkFallbackColumnPositions(45, intArrayOf(40), 10))
    }

    @Test fun emblemAndTitleAreStackedWithSpacingAndCenteredAsAGroup() {
        // 40 + 10 + 20 = 70 of 100: the group starts at 15.
        assertArrayEquals(intArrayOf(15, 65), artworkFallbackColumnPositions(100, intArrayOf(40, 20), 10))
    }

    @Test fun aFullColumnKeepsItsContentInside() {
        // No room for the spacing: the title sits directly below the emblem, nothing is pushed out.
        assertArrayEquals(intArrayOf(0, 40), artworkFallbackColumnPositions(60, intArrayOf(40, 20), 10))
        assertArrayEquals(intArrayOf(0, 45), artworkFallbackColumnPositions(65, intArrayOf(40, 20), 10))
    }
}
