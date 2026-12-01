package com.ambient.tv.games

import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

class GameStateSlotTransactionTest {
    private class AbruptExit : Error()
    private val extensions = listOf("state", "jpg", "json")
    private val state = ByteArray(65537) { 7 }
    private val preview = byteArrayOf(8, 9)
    private val metadata = "new metadata".toByteArray()

    private fun fixture(mask: Int, block: (File, List<ByteArray?>) -> Unit) {
        val root = Files.createTempDirectory("game-state-slot").toFile()
        try {
            val old = extensions.mapIndexed { index, extension ->
                if (mask and (1 shl index) == 0) null
                else byteArrayOf(index.toByte(), 42).also { File(root, "auto.$extension").writeBytes(it) }
            }
            block(root, old)
        } finally { root.deleteRecursively() }
    }

    private fun verify(root: File, expected: List<ByteArray?>) {
        for ((index, extension) in extensions.withIndex()) {
            val file = File(root, "auto.$extension")
            val bytes = expected[index]
            if (bytes == null) assertFalse(file.exists()) else assertArrayEquals(bytes, file.readBytes())
        }
        assertFalse(root.listFiles()!!.any { it.name.startsWith(".state-txn-") })
    }

    @Test fun replacementAndDeletionPreserveFlatSlotContractForEveryOldFileCombination() {
        for (mask in 0..7) for (image in listOf(null, preview)) fixture(mask) { root, _ ->
            val transaction = GameStateSlotTransaction(root, "auto")
            transaction.replace(state, image, metadata)
            verify(root, listOf(state, image, metadata))
            transaction.delete()
            verify(root, listOf(null, null, null))
        }
    }

    @Test fun everyPrecommitCheckpointCanFailOrAbortAndRecoverTheCompleteOldSlot() {
        for (mask in 0..7) for (deleting in listOf(false, true)) {
            var checkpoints = 0
            fun operation(transaction: GameStateSlotTransaction) {
                if (deleting) transaction.delete() else transaction.replace(state, preview, metadata)
            }
            fixture(mask) { root, _ ->
                operation(GameStateSlotTransaction(root, "auto") { checkpoints++ })
            }
            for (stop in 1..checkpoints) for (abrupt in listOf(false, true)) fixture(mask) { root, old ->
                var called = 0
                val result = runCatching {
                    operation(GameStateSlotTransaction(root, "auto") {
                        if (++called == stop) {
                            if (abrupt) throw AbruptExit()
                            throw IOException("injected failure")
                        }
                    })
                }
                assertTrue(if (abrupt) result.exceptionOrNull() is AbruptExit else result.exceptionOrNull() is IOException)
                // A new instance represents the next process accessing this game.
                GameStateSlotTransaction.recoverAll(root)
                verify(root, old)
                GameStateSlotTransaction.recoverAll(root)
                verify(root, old)
            }
        }
    }

    @Test fun malformedPendingSnapshotDoesNotModifyVisibleFiles() = fixture(7) { root, old ->
        val journal = File(root, ".state-txn-auto.pending").apply { mkdir() }
        File(journal, "mask").writeBytes(byteArrayOf(7))
        File(journal, "old-0").writeBytes(byteArrayOf(1))
        assertThrows(IOException::class.java) { GameStateSlotTransaction.recoverAll(root) }
        for ((index, extension) in extensions.withIndex())
            assertArrayEquals(old[index], File(root, "auto.$extension").readBytes())
        assertTrue(journal.isDirectory)
    }

    @Test fun invalidSlotIdsAndLinkedJournalAreRejectedWithoutFollowingTargets() {
        fixture(7) { root, old ->
            for (id in listOf("", "../auto", "m-1", "m9999999999999999999", "m" + Long.MAX_VALUE + "0"))
                assertThrows(IllegalArgumentException::class.java) { GameStateSlotTransaction(root, id) }
            val outside = File(root, "outside").apply { mkdir() }
            val marker = File(outside, "mask").apply { writeText("keep") }
            val link = File(root, ".state-txn-auto.preparing")
            Files.createSymbolicLink(link.toPath(), outside.toPath())
            try {
                assertThrows(IOException::class.java) { GameStateSlotTransaction.recoverAll(root) }
                assertEquals("keep", marker.readText())
                for ((index, extension) in extensions.withIndex())
                    assertArrayEquals(old[index], File(root, "auto.$extension").readBytes())
            } finally { link.delete() }
        }
    }
}
