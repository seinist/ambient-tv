package com.ambient.tv.ui.player.backend

import org.junit.Assert.*
import org.junit.Test

class MpvTrackReaderTest {
    @Test fun entriesMatchLegacyIncludingMissingFieldsAndNumericEdgeCases() {
        val kinds = listOf(null, "", "video", "audio", "sub")
        val titles = listOf(null, "", "Forced", "a fOrCeD title", "普通")
        val flags = listOf(null, "", "no", "yes", "YES")
        val values = listOf(Double.NaN, Double.NEGATIVE_INFINITY, -2.0, -0.5, 0.0, 1.5, Double.MAX_VALUE)
        val fields = arrayOf("type", "title", "codec", "lang", "selected", "forced")
        val text = arrayOfNulls<String>(6)
        val numbers = DoubleArray(2)
        var attempts = 0
        var scratch: Array<String?>? = null
        val native = MpvTrackReader({ error("selection") }, { index, out, num ->
            assertEquals(17, index)
            if (scratch != null) assertSame(scratch, out)
            scratch = out
            text.copyInto(out); numbers.copyInto(num); true
        }, { error("legacy") }, { _, _ -> error("legacy") })
        val legacy = MpvTrackReader({ false }, { _, _, _ -> attempts++; throw UnsatisfiedLinkError("old") },
            { name -> text[fields.indexOf(name.substringAfterLast('/'))] },
            { name, _ -> if (name.endsWith("/id")) numbers[0] else numbers[1] })
        for (kind in kinds) for (title in titles) for (flag in flags) for (forced in flags) for (id in values) for (channels in values) {
            text[0] = kind; text[1] = title; text[2] = "hevc"; text[3] = null; text[4] = flag; text[5] = forced
            numbers[0] = id; numbers[1] = channels
            val expected = if (kind == null || id.toInt() < 0) null else MpvTrack(id.toInt(), kind, title, null, flag == "yes",
                forced == "yes" || title?.contains("forced", ignoreCase = true) == true, channels.toInt(), "hevc")
            assertEquals(expected, native.readEntry(17)); assertEquals(expected, legacy.readEntry(17))
        }
        assertEquals(1, attempts)
    }

    @Test fun selectionBatchReusesViewsButReadsEveryLiveSelectionAndRetriesFailure() {
        val cache = MpvTrackSnapshotCache(MPV_TRACK_SELECTION_PROPERTIES)
        val values = arrayOfNulls<String>(7)
        var batches = 0
        var loads = 0
        val legacyNames = mutableListOf<String>()
        val reader = MpvTrackReader({ out -> batches++; values.copyInto(out); batches != 2 }, { _, _, _ -> false },
            { name -> legacyNames += name; values[MPV_TRACK_SELECTION_PROPERTIES.indexOf(name)] }, { _, fallback -> fallback })
        fun refresh() = cache.refreshBatch(1, reader::readSelection) { loads++; listOf(MpvTrack(loads, "audio", null, null, false)) }
        val initial = refresh()
        assertSame(initial, refresh())
        assertEquals(MPV_TRACK_SELECTION_PROPERTIES.toList(), legacyNames)
        for (i in values.indices) {
            values[i] = "null"
            val next = refresh()
            assertNotSame(initial, next)
            assertSame(next, refresh())
        }
        cache.invalidate()
        assertEquals(9, refresh().tracks("audio").single().id)
        assertEquals(17, batches)
    }

    @Test fun partialNativeEntryFailureFallsBackInOriginalOrder() {
        val calls = mutableListOf<String>()
        val reader = MpvTrackReader({ false }, { _, text, numbers -> text.fill("stale"); numbers.fill(999.0); false },
            { name -> calls += name.substringAfterLast('/'); if (name.endsWith("/type")) "sub" else null },
            { name, fallback -> calls += name.substringAfterLast('/'); if (name.endsWith("/id")) 4.0 else fallback })
        assertEquals(MpvTrack(4, "sub", null, null, false), reader.readEntry(0))
        assertEquals(listOf("type", "id", "title", "demux-channel-count", "codec", "lang", "selected", "forced"), calls)
    }
}
