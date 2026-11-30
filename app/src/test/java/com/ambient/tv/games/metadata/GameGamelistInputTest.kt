package com.ambient.tv.games.metadata

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import org.junit.Assert.*
import org.junit.Test

class GameGamelistInputTest {
    @Test fun byteBudgetIncludesSingleReadsBulkReadsAndSkips() {
        val source = GameGamelistInput(ByteArrayInputStream(byteArrayOf(1, 2, 3, 4)), 4) {}
        assertEquals(1, source.read())
        assertEquals(2L, source.skip(2))
        val buffer = ByteArray(3)
        assertEquals(1, source.read(buffer, 1, 1))
        assertEquals(4.toByte(), buffer[1])
        assertEquals(-1, source.read())
        assertEquals(0, source.read(buffer, 0, 0))
        val oversized = GameGamelistInput(ByteArrayInputStream(ByteArray(5)), 4) {}
        assertThrows(IOException::class.java) { oversized.skip(5) }
    }

    @Test fun invalidReadResultsAndCancellationAfterBlockingReadFailClosed() {
        for (result in listOf(0, -2, 9)) {
            val stream = object : InputStream() {
                override fun read(): Int = result
                override fun read(b: ByteArray, off: Int, len: Int) = result
            }
            assertThrows(IOException::class.java) { GameGamelistInput(stream, 8) {}.read(ByteArray(8)) }
        }
        val job = Job()
        val stream = object : InputStream() {
            override fun read(): Int { job.cancel(); return 1 }
        }
        assertThrows(kotlinx.coroutines.CancellationException::class.java) {
            GameGamelistInput(stream, 8) { job.ensureActive() }.read()
        }
    }
}
