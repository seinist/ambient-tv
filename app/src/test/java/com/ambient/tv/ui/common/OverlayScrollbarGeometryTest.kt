package com.ambient.tv.ui.common

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class OverlayScrollbarGeometryTest {
    @Test fun packedGeometryRetainsBothIntsAndDistinguishesAbsence() {
        for (scroll in listOf(0, 1, 100, Int.MAX_VALUE)) {
            for (max in listOf(0, 1, 100, Int.MAX_VALUE)) {
                val packed = packScrollGeometry(scroll, max)
                assertEquals(scroll, scrollPosition(packed))
                assertEquals(max, scrollRange(packed))
                assertNotEquals(NO_SCROLL_GEOMETRY, packed)
            }
        }
    }

    @Test fun listAndGridRetainOriginalPixelEstimates() {
        val random = Random(642)
        repeat(10_000) {
            val total = random.nextInt(1, 100_000)
            val index = random.nextInt(total)
            val count = random.nextInt(1, minOf(100, total - index) + 1)
            val firstOffset = random.nextInt(-500, 500)
            val lastOffset = firstOffset + random.nextInt(0, 5_000)
            val lastSize = random.nextInt(0, 2_000)
            val viewport = random.nextInt(1, 4_000)
            val average = (lastOffset + lastSize - firstOffset).coerceAtLeast(1).toFloat() / count
            val listMax = (average * total - viewport).coerceAtLeast(1f)
            val listScroll = (index * average - firstOffset).coerceIn(0f, listMax)
            val list = estimateListScrollGeometry(index, firstOffset, lastOffset, lastSize, count, total, viewport)
            assertEquals(listScroll.toInt(), scrollPosition(list))
            assertEquals(listMax.toInt(), scrollRange(list))

            val columns = random.nextInt(1, 20)
            val firstRow = index / columns
            val lastIndex = index + count - 1
            val lastRow = lastIndex / columns
            val bottom = lastOffset + lastSize
            val lines = (lastRow - firstRow + 1).coerceAtLeast(1)
            val lineAverage = (bottom - firstOffset).coerceAtLeast(1).toFloat() / lines
            val totalLines = lastRow + 1 + (total - 1 - lastIndex + columns - 1) / columns
            val gridMax = (lineAverage * totalLines - viewport).coerceAtLeast(1f)
            val gridScroll = (firstRow * lineAverage - firstOffset).coerceIn(0f, gridMax)
            val grid = estimateGridScrollGeometry(firstRow, firstOffset, lastRow, lastIndex, columns, bottom, total, viewport)
            assertEquals(gridScroll.toInt(), scrollPosition(grid))
            assertEquals(gridMax.toInt(), scrollRange(grid))
        }
    }
}
