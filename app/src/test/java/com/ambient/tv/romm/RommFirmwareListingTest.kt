package com.ambient.tv.romm

import kotlinx.coroutines.runBlocking
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class RommFirmwareListingTest {
    private fun file(i: Int) = RommFirmware(
        i.toLong() + 1, if (i % 3 == 0) 99L else 7L, "bios$i.bin", i.toLong(), "a".repeat(32),
    )

    @Test fun allPagesAreCollectedBeforeRemovalsCanBeAuthorized() = runBlocking {
        for (count in 0..250) {
            val records = (0 until count).map(::file)
            val expected = records.filter { it.platformId == 7L }
            val single = RommFirmwareListing.collect(7) { offset ->
                assertEquals(0, offset)
                RommFirmwareListing.Page(records, unpaged = true)
            }
            assertTrue(single.complete)
            assertEquals(expected, single.files)
            val partial = RommFirmwareListing.collect(7) { offset ->
                assertEquals(0, offset)
                RommFirmwareListing.Page(records)
            }
            assertFalse(partial.complete)
            assertEquals(expected, partial.files)
            for (pageSize in listOf(1, 2, 7, 50, 200, 1000)) {
                var next = 0
                val complete = RommFirmwareListing.collect(7) { offset ->
                    assertEquals(next, offset)
                    val page = records.drop(offset).take(pageSize)
                    next += page.size
                    RommFirmwareListing.Page(page, total = count.toLong())
                }
                assertTrue(complete.complete)
                assertEquals(expected, complete.files)
            }
        }
    }

    @Test fun unpagedSnapshotsWithExplicitTotalMustBeConsistent() = runBlocking {
        for (count in 0..64) {
            val files = (0 until count).map(::file)
            for (total in 0L..65L) {
                try {
                    val snapshot = RommFirmwareListing.collect(7) {
                        RommFirmwareListing.Page(files, total = total, unpaged = true)
                    }
                    assertEquals(count.toLong(), total)
                    assertTrue(snapshot.complete)
                    assertEquals(files.filter { it.platformId == 7L }, snapshot.files)
                } catch (_: IOException) {
                    assertNotEquals(count.toLong(), total)
                }
            }
        }
    }

    @Test fun cancelledListingsNeverReturnAnAuthoritativeSnapshot() = runBlocking {
        for (count in 0..32) {
            for (unpaged in listOf(false, true)) {
                val job = kotlinx.coroutines.Job()
                var returned = false
                try {
                    kotlinx.coroutines.withContext(job) {
                        RommFirmwareListing.collect(7) {
                            job.cancel()
                            RommFirmwareListing.Page((0 until count).map(::file), count.toLong(), unpaged)
                        }
                        returned = true
                    }
                    fail("Cancelled firmware listing returned")
                } catch (_: java.util.concurrent.CancellationException) {
                    assertFalse(returned)
                }
            }
        }
        for (count in 1..16) {
            for (cancelAt in 0 until count) {
                val job = kotlinx.coroutines.Job()
                val files = object : AbstractList<RommFirmware>() {
                    override val size = count
                    override fun get(index: Int): RommFirmware {
                        if (index == cancelAt) job.cancel()
                        return file(index)
                    }
                }
                var returned = false
                try {
                    kotlinx.coroutines.withContext(job) {
                        RommFirmwareListing.collect(7) {
                            RommFirmwareListing.Page(files, count.toLong(), unpaged = true)
                        }
                        returned = true
                    }
                    fail("Cancelled firmware listing returned")
                } catch (_: java.util.concurrent.CancellationException) {
                    assertFalse(returned)
                }
            }
        }
    }

    @Test fun inconsistentPagesAndMalformedRecordsFailRatherThanReturnPartialSuccess() = runBlocking {
        suspend fun rejects(block: suspend () -> Unit) {
            try { block(); fail("Invalid firmware listing accepted") } catch (_: IOException) { }
        }
        val a = file(0)
        val b = file(1)
        for (invalid in listOf(a.copy(id = 0), a.copy(id = -1), a.copy(platformId = -1),
            a.copy(fileName = ""), a.copy(fileName = " "), a.copy(sizeBytes = -1),
            a.copy(md5 = ""), a.copy(md5 = "z".repeat(32)))) {
            rejects { RommFirmwareListing.collect(7) { RommFirmwareListing.Page(listOf(invalid), unpaged = true) } }
        }
        rejects { RommFirmwareListing.collect(7) { RommFirmwareListing.Page(listOf(a, a), unpaged = true) } }
        rejects { RommFirmwareListing.collect(7) { RommFirmwareListing.Page(listOf(a, b), total = 1) } }
        rejects { RommFirmwareListing.collect(7) { RommFirmwareListing.Page(emptyList(), total = -1) } }
        rejects { RommFirmwareListing.collect(7) { RommFirmwareListing.Page(emptyList(), total = 16385) } }
        rejects { RommFirmwareListing.collect(7) { RommFirmwareListing.Page((0..16384).map(::file), unpaged = true) } }
        for (second in listOf(
            RommFirmwareListing.Page(listOf(a), total = 2),
            RommFirmwareListing.Page(emptyList(), total = 2),
            RommFirmwareListing.Page(listOf(b), total = 3),
            RommFirmwareListing.Page(listOf(b)),
            RommFirmwareListing.Page(listOf(b), unpaged = true),
        )) {
            rejects {
                RommFirmwareListing.collect(7) { offset ->
                    if (offset == 0) RommFirmwareListing.Page(listOf(a), total = 2) else second
                }
            }
        }
        val max = RommFirmwareListing.collect(7) { offset ->
            RommFirmwareListing.Page((offset until minOf(offset + 200, 16384)).map(::file), total = 16384)
        }
        assertTrue(max.complete)
        assertEquals(10922, max.files.size)
    }
}
