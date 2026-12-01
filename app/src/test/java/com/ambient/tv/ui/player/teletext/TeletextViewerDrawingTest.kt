package com.ambient.tv.ui.player.teletext

import com.ambient.tv.livetv.teletext.TeletextCell
import com.ambient.tv.livetv.teletext.TeletextPage
import com.ambient.tv.livetv.teletext.TeletextRow
import com.ambient.tv.livetv.teletext.layoutTeletextPage
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class TeletextViewerDrawingTest {
    @Test fun changingHeaderDoesNotDecodeUnchangedBodyAndPublishedRowsAreImmutable() {
        val page = TeletextPage(0x100, 0, 0, false, false, ByteArray(32) { 0x20 },
            arrayOfNulls<ByteArray>(25).apply { this[1] = ByteArray(40) { 'A'.code.toByte() } })
        val cache = TeletextViewerLayout()
        val first = cache.layout(page, 0x100)
        assertSame(first, cache.layout(page.copy(), 0x100))
        val expected = layoutTeletextPage(page, 0x100)
        page.header[20] = 'Z'.code.toByte()
        val next = cache.layout(page, 0x100)
        assertNotSame(first[0], next[0])
        for (index in 1 until 25) assertSame(first[index], next[index])
        assertEquals(expected, first)
        assertEquals(layoutTeletextPage(page, 0x100), next)
        page.rows[1]!![0] = 0x0d
        val doubled = cache.layout(page, 0x100)
        assertTrue(doubled[1].doubleHeight)
        assertTrue(doubled[2].hidden)
        assertFalse(next[2].hidden)
        page.rows[1]!![0] = 'A'.code.toByte()
        val restored = cache.layout(page, 0x100)
        assertFalse(restored[2].hidden)
        assertEquals(layoutTeletextPage(page, 0x100), restored)
    }

    @Test fun cachedLayoutMatchesOriginalAcrossPageSwitchesAndMutablePacketInputs() {
        val random = Random(642)
        val cache = TeletextViewerLayout()
        var page = TeletextPage(0x100, 0, 0, false, false, ByteArray(32) { 0x20 })
        var shown = 0x100
        repeat(4000) { step ->
            when (step % 8) {
                0 -> page = TeletextPage(0x100 + random.nextInt(0x700), step, random.nextInt(8),
                    false, false, ByteArray(32) { random.nextInt(128).toByte() },
                    Array(25) { if (random.nextBoolean()) null else ByteArray(random.nextInt(0, 42)) { random.nextInt(256).toByte() } })
                1 -> page.header[random.nextInt(32)] = random.nextInt(128).toByte()
                2 -> page.rows[random.nextInt(1, 25)] = ByteArray(40) { random.nextInt(128).toByte() }
                3 -> page.rows[random.nextInt(1, 25)] = null
                4 -> shown = 0x100 + random.nextInt(0x700)
                5 -> page = page.copy()
                6 -> page.links = IntArray(6) { random.nextInt(0x100, 0x8ff) }
            }
            val actual = cache.layout(page, shown)
            assertEquals(layoutTeletextPage(page, shown), actual)
            assertSame(actual, cache.layout(page.copy(), shown))
        }
    }

    @Test fun flashOnlyInvalidatesWhenForegroundCanActuallyChange() {
        fun row(cell: TeletextCell, hidden: Boolean = false) = TeletextRow(listOf(cell), false, hidden)
        assertFalse(teletextViewerHasVisibleFlash(listOf(row(TeletextCell(flash = true)))))
        assertFalse(teletextViewerHasVisibleFlash(listOf(row(TeletextCell(mosaic = 0, flash = true)))))
        assertFalse(teletextViewerHasVisibleFlash(listOf(row(TeletextCell(char = 'A', flash = true, conceal = true)))))
        assertFalse(teletextViewerHasVisibleFlash(listOf(row(TeletextCell(char = 'A', flash = true), hidden = true))))
        assertTrue(teletextViewerHasVisibleFlash(listOf(row(TeletextCell(char = 'A', flash = true)))))
        assertTrue(teletextViewerHasVisibleFlash(listOf(row(TeletextCell(mosaic = 32, flash = true)))))
    }
}
