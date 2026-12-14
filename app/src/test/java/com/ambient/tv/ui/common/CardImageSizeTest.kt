package com.ambient.tv.ui.common

import androidx.compose.ui.unit.Constraints
import coil3.size.Dimension
import coil3.size.Size
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class CardImageSizeTest {
    @Test fun fourKInterfaceDecodesCardsAtTheirSizeOnA1080pInterface() {
        // A 284 dp card at density 4 (4K UI) decodes as at density 2.
        assertEquals(Size(568, 320), cardImage1080Size(1136, 640, density = 4f))
        // At or below 1080p density nothing changes.
        assertEquals(Size(568, 320), cardImage1080Size(568, 320, density = 2f))
        assertEquals(Size(426, 240), cardImage1080Size(426, 240, density = 1.5f))
    }

    @Test fun unboundedSidesStayUndefined() {
        assertEquals(Size(Dimension(300), Dimension.Undefined), cardImage1080Size(600, Constraints.Infinity, density = 4f))
    }
    @Test fun repeatedMeasureConstraintsDoNotPublishOrAllocateAnotherProjection() {
        for (density in listOf(1f, 2f, 2.5f, 4f)) {
            val projection = CardImageSizeProjection(density)
            val constraints = listOf(Int.MIN_VALUE to Int.MIN_VALUE, 0 to 0, 568 to 320, 568 to 320,
                1136 to 640, Constraints.Infinity to 200, 300 to Constraints.Infinity,
                300 to Constraints.Infinity, 568 to 320)
            var previous: Pair<Int, Int>? = null
            for ((width, height) in constraints) {
                val actual = projection.update(width, height)
                if (previous == (width to height)) assertNull(actual)
                else assertEquals(cardImage1080Size(width, height, density), actual)
                previous = width to height
            }
        }
    }

    @Test fun resolverRetainsItsLayoutModifier() {
        val resolver = CardImage1080SizeResolver(4f)
        assertSame(resolver.modifier(), resolver.modifier())
    }
}
