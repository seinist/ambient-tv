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

    @Test fun underlyingReadsCannotExceedBudgetPlusOneProbeAndOverflowIsTerminal() {
        for (budget in 1..32) {
            for (size in 0..64) {
                for (chunk in listOf(1, 3, 7, 32, 100)) {
                    var position = 0
                    var calls = 0
                    val source = object : InputStream() {
                        override fun read(): Int {
                            calls++
                            return if (position == size) -1 else position++ and 255
                        }
                        override fun read(b: ByteArray, off: Int, len: Int): Int {
                            calls++
                            assertTrue(len <= budget - position + 1)
                            if (position == size) return -1
                            val n = minOf(len, chunk, size - position)
                            repeat(n) { b[off + it] = position++.toByte() }
                            return n
                        }
                    }
                    val input = GameGamelistInput(source, budget.toLong()) {}
                    val buffer = ByteArray(133)
                    if (size > budget) {
                        assertThrows(IOException::class.java) {
                            while (input.read(buffer, 3, 130) >= 0) Unit
                        }
                        assertEquals(budget + 1, position)
                        val before = calls
                        assertThrows(IOException::class.java) { input.read() }
                        assertThrows(IOException::class.java) { input.read(buffer) }
                        assertEquals(before, calls)
                    } else {
                        var total = 0
                        while (true) {
                            val n = input.read(buffer, 3, 130)
                            if (n == -1) break
                            repeat(n) { assertEquals((total + it).toByte(), buffer[3 + it]) }
                            total += n
                        }
                        assertEquals(size, total)
                    }
                }
            }
        }
        val exact = GameGamelistInput(ByteArrayInputStream(ByteArray(32)), Long.MAX_VALUE) {}
        assertEquals(32, exact.read(ByteArray(64)))
        assertEquals(-1, exact.read())
    }
}
