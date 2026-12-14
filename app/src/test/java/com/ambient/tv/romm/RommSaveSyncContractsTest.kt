package com.ambient.tv.romm

import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class RommSaveSyncContractsTest {
    private fun asset(id: Long, rom: Long = 7) = RommAsset(id, rom, "game-$id.state", 1, updatedAt = "2026-01-01T00:00:00Z")
    private fun page(vararg assets: RommAsset, total: Long? = null, unpaged: Boolean = false) =
        RommSaveAssetListing.Page(assets.toList(), total, unpaged)
    private fun invalidListing(load: suspend (Int) -> RommSaveAssetListing.Page) {
        assertThrows(IOException::class.java) { runBlocking { RommSaveAssetListing.collect(7, load) } }
    }

    @Test fun paginationCountsAllRecordsButKeepsOnlyMatchingGame() {
        runBlocking {
            val offsets = mutableListOf<Int>()
            val result = RommSaveAssetListing.collect(7) { offset ->
                offsets.add(offset)
                when (offset) {
                    0 -> page(asset(1, 8), asset(2), total = 5)
                    2 -> page(asset(3, 0), asset(4, 9), total = 5)
                    4 -> page(asset(5), total = 5)
                    else -> error("Unexpected offset")
                }
            }
            assertEquals(listOf(0, 2, 4), offsets)
            assertTrue(result.complete)
            assertEquals(listOf(2L, 3L, 5L), result.assets.map { it.id })
        }
    }

    @Test fun unknownTotalIsNotAbsenceEvidenceButLegacyArraysAreComplete() {
        runBlocking {
            assertFalse(RommSaveAssetListing.collect(7) { page() }.complete)
            assertFalse(RommSaveAssetListing.collect(7) { page(asset(1)) }.complete)
            assertTrue(RommSaveAssetListing.collect(7) { page(unpaged = true) }.complete)
            assertTrue(RommSaveAssetListing.collect(7) { page(total = 0) }.complete)
            assertTrue(RommSaveAssetListing.collect(7) { page(asset(1), unpaged = true) }.complete)
        }
    }

    @Test fun malformedOrChangingPagesCannotAuthorizeDeletion() {
        invalidListing { page(asset(1), asset(1), total = 2) }
        invalidListing { offset -> if (offset == 0) page(asset(1), total = 2) else page(asset(1), total = 2) }
        invalidListing { offset -> if (offset == 0) page(asset(1), total = 2) else page(asset(2), total = 3) }
        invalidListing { offset -> if (offset == 0) page(asset(1), total = 2) else page(total = 2) }
        invalidListing { offset -> if (offset == 0) page(asset(1), total = 2) else page(asset(2), unpaged = true) }
        invalidListing { page(asset(1), total = 0) }
        invalidListing { page(asset(1), total = 2, unpaged = true) }
        invalidListing { page(asset(-1), unpaged = true) }
        invalidListing { page(asset(1).copy(fileName = ""), unpaged = true) }
        invalidListing { page(asset(1).copy(sizeBytes = -1), unpaged = true) }
        invalidListing { page(total = 16385) }
    }

    @Test fun listingRetainedBudgetAndCancellationAreEnforced() {
        invalidListing { page(asset(1).copy(downloadPath = "x".repeat(4097)), unpaged = true) }
        val text = "x".repeat(4096)
        invalidListing {
            RommSaveAssetListing.Page((1L..2049L).map { asset(it).copy(fileName = text) }, unpaged = true)
        }
        val cancelled = CancellationException("cancelled")
        assertTrue(assertThrows(CancellationException::class.java) {
            runBlocking { RommSaveAssetListing.collect(7) { throw cancelled } }
        } === cancelled)
    }

    @Test fun deletionProofRequiresCompleteInventoryAndUnchangedServerIdentity() {
        val known = RommMirrorEntry(1, "game-1.state", "2026-01-01T00:00:00Z", "1:2")
        val remote = asset(1)
        val matched = mapOf(1L to remote)
        val retirement = RommSaveAssetListing::retirement
        assertEquals(RommSaveAssetListing.Retirement.MATCHED, retirement(true, matched, known))
        assertEquals(RommSaveAssetListing.Retirement.ABSENT, retirement(true, emptyMap(), known))
        assertEquals(RommSaveAssetListing.Retirement.UNCONFIRMED, retirement(false, matched, known))
        assertEquals(RommSaveAssetListing.Retirement.UNCONFIRMED, retirement(false, emptyMap(), known))
        assertEquals(RommSaveAssetListing.Retirement.UNCONFIRMED,
            retirement(true, mapOf(1L to remote.copy(fileName = "changed.state")), known))
        assertEquals(RommSaveAssetListing.Retirement.UNCONFIRMED,
            retirement(true, mapOf(1L to remote.copy(updatedAt = "later")), known))
    }

    @Test fun boundedTransfersPreserveExactBytesAcrossShortReadsAndChunkBoundaries() {
        val random = Random(594)
        for (size in listOf(1, 2, 63, 65535, 65536, 65537, 131073)) {
            val data = random.nextBytes(size)
            for (known in listOf(-1L, size.toLong())) for (chunk in listOf(1, 17, 65536)) {
                val input = object : ByteArrayInputStream(data) {
                    override fun read(b: ByteArray, off: Int, len: Int): Int = super.read(b, off, minOf(len, chunk))
                }
                assertArrayEquals(data, readRommAssetBytes(input, known, size.toLong() + 1))
            }
        }
    }

    @Test fun shortLongEmptyAndInvalidTransfersAreRejected() {
        fun invalid(data: ByteArray, declared: Long, limit: Long) {
            assertThrows(IOException::class.java) { readRommAssetBytes(ByteArrayInputStream(data), declared, limit) }
        }
        invalid(byteArrayOf(1), 2, 2)
        invalid(byteArrayOf(1, 2), 1, 2)
        invalid(byteArrayOf(1, 2), -1, 1)
        invalid(byteArrayOf(), -1, 1)
        invalid(byteArrayOf(), 0, 1)
        invalid(byteArrayOf(1), -2, 1)
        invalid(byteArrayOf(1), 2, 1)
        for (count in listOf(0, -2, 3)) {
            val input = object : InputStream() {
                override fun read(): Int = count
                override fun read(b: ByteArray, off: Int, len: Int): Int = count
            }
            assertThrows(IOException::class.java) { readRommAssetBytes(input, 2, 2) }
        }
    }

    @Test fun transferCancellationAtEveryCallbackDoesNotPublishPayload() {
        val data = ByteArray(65537) { 7 }
        var checkpoints = 0
        readRommAssetBytes(ByteArrayInputStream(data), data.size.toLong(), data.size.toLong()) { checkpoints++ }
        for (stop in 1..checkpoints) {
            var count = 0
            assertThrows(CancellationException::class.java) {
                readRommAssetBytes(ByteArrayInputStream(data), data.size.toLong(), data.size.toLong()) {
                    if (++count == stop) throw CancellationException("cancelled")
                }
            }
        }
    }

    @Test fun jsonRejectsDuplicateDecodedKeysMalformedTokensAndSurrogates() {
        validateRommSaveJson("""{"items":[{"id":1,"name":"\uD83D\uDE00"}],"total":1,"future":-1.25e+2}""")
        for (invalid in listOf(
            """{"total":1,"\u0074otal":2}""",
            """{"items":[{"id":1,"id":2}]}""",
            """{"a":"\uD800"}""", """{"a":"\uDC00"}""",
            """{"a":01}""", """{"a":1.}""", """{"a":1e}""", """{"a":true,}""",
            """{"a":[1,]}""", """{"a":NaN}""", """{"a":1} []""", "",
        )) assertThrows(IOException::class.java) { validateRommSaveJson(invalid) }
    }

    @Test fun jsonStructureAndCancellationBudgetsAreCheckedBeforeDeserialization() {
        assertThrows(IOException::class.java) { validateRommSaveJson("[".repeat(65) + "0" + "]".repeat(65)) }
        assertThrows(IOException::class.java) { validateRommSaveJson(List(16385) { "0" }.joinToString(",", "[", "]")) }
        assertThrows(IOException::class.java) { validateRommSaveJson("{\"" + "a".repeat(1025) + "\":0}") }
        var checks = 0
        assertThrows(CancellationException::class.java) {
            validateRommSaveJson("\"" + "a".repeat(10000) + "\"") {
                if (++checks == 2) throw CancellationException("cancelled")
            }
        }
    }

    @Test fun persistedMirrorRequiresValidUniqueLocalAndRemoteIdentities() {
        val known = RommMirrorEntry(1, "game.state", "date", "1:2")
        validateRommSaveMirror(RommMirror(mapOf("auto" to known, "m1" to known.copy(serverId = 2)), known))
        for (bad in listOf(
            RommMirror(mapOf("../auto" to known)),
            RommMirror(mapOf("auto" to known, "undo" to known)),
            RommMirror(mapOf("auto" to known.copy(serverId = 0))),
            RommMirror(mapOf("auto" to known.copy(local = ""))),
            RommMirror(sram = known.copy(fileName = "")),
            RommMirror(sram = known.copy(local = "x".repeat(4097))),
        )) assertThrows(IOException::class.java) { validateRommSaveMirror(bad) }
    }
}
