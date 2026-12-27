package com.ambient.tv.ui.player.backend

import org.junit.Assert.assertEquals
import org.junit.Test

class MpvPackedEventTest {
    @Test fun propertyHeaderRoundTripsWithoutAliasing() {
        for (id in listOf(0, 1, 25, Int.MAX_VALUE)) {
            for (format in listOf(0, 1, 3, 5, 0xffff)) {
                val word = (id.toLong() shl 32) or (format.toLong() shl 16) or 22L
                assertEquals(22, mpvPackedEventType(word))
                assertEquals(id, mpvPackedPropertyId(word))
                assertEquals(format, mpvPackedPropertyFormat(word))
            }
        }
    }

    @Test fun flagsDoNotAliasEventOrObserverId() {
        for (id in listOf(1, 25, Int.MAX_VALUE)) {
            for (flag in listOf(false, true)) {
                val word = (id.toLong() shl 32) or (3L shl 16) or 22L or (if (flag) 0x8000L else 0L)
                assertEquals(22, mpvPackedEventType(word))
                assertEquals(id, mpvPackedPropertyId(word))
                assertEquals(3, mpvPackedPropertyFormat(word))
                assertEquals(flag, mpvPackedPropertyFlag(word))
            }
        }
    }

    @Test fun ahbRejectionIsOnlyAFlagOnLogEvents() {
        assertEquals(true, mpvPackedHardAhbRejection(0x8002L))
        assertEquals(2, mpvPackedEventType(0x8002L))
        assertEquals(false, mpvPackedHardAhbRejection(2L)) // previous native runtime
        assertEquals(false, mpvPackedHardAhbRejection(-1L)) // legacy poll path
        assertEquals(false, mpvPackedHardAhbRejection(0x8016L)) // property flag
    }

    @Test fun nonPropertyEventsCarryNoHeader() {
        for (event in listOf(0, 1, 6, 7, 8, 17, 18)) {
            assertEquals(event, mpvPackedEventType(event.toLong()))
            assertEquals(0, mpvPackedPropertyId(event.toLong()))
            assertEquals(0, mpvPackedPropertyFormat(event.toLong()))
            assertEquals(false, mpvPackedPropertyFlag(event.toLong()))
        }
    }
}
