package com.ambient.tv.ui.player.teletext

import com.ambient.tv.livetv.teletext.TeletextCell
import com.ambient.tv.livetv.teletext.TeletextPage
import com.ambient.tv.livetv.teletext.TeletextRow
import com.ambient.tv.livetv.teletext.layoutTeletextRow

/**
 * Single visible-page cache. The decoder returns a new copy even when the page is unchanged.
 * Compare exact raw bytes and national option before decoding each row again. Hidden rows
 * must still follow the preceding row's double-height state; published lists never mutate.
 */
internal class TeletextViewerLayout {
    private val codes = arrayOfNulls<ByteArray>(25)
    private val national = IntArray(25)
    private val decoded = arrayOfNulls<TeletextRow>(25)
    private val empty = TeletextRow(List(40) { TeletextCell() }, false, false)
    private val hidden = empty.copy(hidden = true)
    private var header: ByteArray? = null
    private var headerNumber = 0
    private var headerCodes: ByteArray? = null
    private var published: List<TeletextRow>? = null

    fun layout(page: TeletextPage, shownNumber: Int): List<TeletextRow> {
        val oldHeader = header
        if (oldHeader == null || headerNumber != shownNumber || !oldHeader.contentEquals(page.header)) {
            headerCodes = page.headerRow(shownNumber)
            header = page.header.copyOf()
            headerNumber = shownNumber
        }
        val previous = published
        val rows = ArrayList<TeletextRow>(25)
        var skipNext = false
        var changed = previous == null
        for (index in 0 until 25) {
            val row = if (skipNext) {
                skipNext = false
                hidden
            } else {
                val source = if (index == 0) headerCodes else page.rows[index]
                if (source == null) empty else decode(index, source, page.nationalOption)
            }
            if (row.doubleHeight) skipNext = true
            rows.add(row)
            if (previous?.get(index) !== row) changed = true
        }
        if (!changed) return checkNotNull(previous)
        return rows.also { published = it }
    }

    private fun decode(index: Int, source: ByteArray, option: Int): TeletextRow {
        val old = codes[index]
        if (old != null && national[index] == option && old.contentEquals(source)) {
            return checkNotNull(decoded[index])
        }
        val row = layoutTeletextRow(source, option, allowDoubleHeight = index in 1..22)
        codes[index] = source.copyOf()
        national[index] = option
        decoded[index] = row
        return row
    }
}

/** Invisible flashing cells do not need a draw invalidation. Backgrounds never flash. */
internal fun teletextViewerHasVisibleFlash(rows: List<TeletextRow>): Boolean =
    rows.any { row ->
        !row.hidden && row.cells.any { cell ->
            cell.flash && !cell.conceal &&
                (if (cell.mosaic >= 0) cell.mosaic and 0x3f != 0 else cell.char != ' ')
        }
    }
