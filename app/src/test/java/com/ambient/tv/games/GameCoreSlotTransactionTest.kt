package com.ambient.tv.games

import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.Test

class GameCoreSlotTransactionTest {
    private val id = "fixture"
    private val names = listOf("${id}_libretro_android.so", "${id}_libretro_android.previous.so", "$id.json", "$id.previous.json")
    private class AbruptExit : Error()

    private fun fixture(mask: Int, block: (File) -> Unit) {
        val root = Files.createTempDirectory("core-slot-transaction").toFile()
        try {
            for (i in names.indices) if (mask and (1 shl i) != 0) File(root, names[i]).writeText("old-$i")
            block(root)
        } finally { root.deleteRecursively() }
    }

    private fun state(root: File) = names.map { name -> File(root, name).takeIf { it.isFile }?.readText() }
    private fun stages(root: File) = File(root, "new.so").apply { writeText("new-binary") } to
        File(root, "new.json").apply { writeText("new-origin") }
    private fun assertClean(root: File) = check(root.listFiles()!!.none { it.name.startsWith(".core-") })

    @Test fun installationRecoversAtEveryMutationCheckpoint() {
        for (mask in 0..15) for (rotate in listOf(false, true)) {
            if (rotate && mask and 1 == 0) continue
            var checks = 0
            fixture(mask) { root ->
                val before = state(root)
                val (binary, info) = stages(root)
                GameCoreSlotTransaction(root, id) { checks++ }.install(binary, info, rotate)
                check(state(root) == listOf("new-binary", if (rotate) before[0] else before[1],
                    "new-origin", if (rotate) before[2] else before[3]))
                assertClean(root)
            }
            for (point in 1..checks) for (abrupt in listOf(false, true)) fixture(mask) { root ->
                val before = state(root)
                val (binary, info) = stages(root)
                var visited = 0
                val failure = if (abrupt) AbruptExit() else IOException("injected")
                val result = runCatching { GameCoreSlotTransaction(root, id) {
                    if (++visited == point) throw failure
                }.install(binary, info, rotate) }
                check(result.exceptionOrNull() === failure)
                GameCoreSlotTransaction(root, id).recover()
                check(state(root) == before)
                GameCoreSlotTransaction(root, id).recover()
                check(state(root) == before)
                assertClean(root)
            }
        }
    }

    @Test fun rollbackRestoresEverySlotOnFailureAndConsumesOnlyPreviousOnSuccess() {
        for (mask in 0..15) {
            if (mask and 2 == 0) continue
            var checks = 0
            fixture(mask) { root ->
                val before = state(root)
                GameCoreSlotTransaction(root, id) { checks++ }.rollback()
                check(state(root) == listOf(before[1], null, before[3], null))
                assertClean(root)
            }
            for (point in 1..checks) for (abrupt in listOf(false, true)) fixture(mask) { root ->
                val before = state(root)
                var visited = 0
                val failure = if (abrupt) AbruptExit() else IOException("injected")
                check(runCatching { GameCoreSlotTransaction(root, id) {
                    if (++visited == point) throw failure
                }.rollback() }.exceptionOrNull() === failure)
                GameCoreSlotTransaction(root, id).recover()
                check(state(root) == before)
                assertClean(root)
            }
        }
    }

    @Test fun obstructedSlotsAndIncompleteJournalFailClosed() = fixture(15) { root ->
        val before = state(root)
        val external = File(root, "external").apply { writeText("external") }
        val info = File(root, names[2])
        check(info.delete())
        Files.createSymbolicLink(info.toPath(), external.toPath())
        val (binary, metadata) = stages(root)
        check(runCatching { GameCoreSlotTransaction(root, id).install(binary, metadata, true) }.exceptionOrNull() is IOException)
        check(external.readText() == "external")
        check(info.delete())
        info.writeText(before[2]!!)
        check(state(root) == before)
        assertClean(root)
        val journal = File(root, ".core-$id.pending").apply { mkdir() }
        File(journal, "mask").writeBytes(byteArrayOf(15))
        check(runCatching { GameCoreSlotTransaction(root, id).recover() }.exceptionOrNull() is IOException)
        check(state(root) == before)
        check(journal.isDirectory)
    }

    @Test fun legacyMigrationRestoresBothDestinationPairsAtEveryCheckpoint() {
        for (mask in 0..15) for (previous in listOf(false, true)) {
            var checks = 0
            fixture(mask) { root ->
                val before = state(root).toMutableList()
                val (binary, info) = stages(root)
                GameCoreSlotTransaction(root, id) { checks++ }.importLegacy(binary, info, previous)
                before[if (previous) 1 else 0] = "new-binary"
                before[if (previous) 3 else 2] = "new-origin"
                check(state(root) == before)
                assertClean(root)
            }
            for (point in 1..checks) for (abrupt in listOf(false, true)) fixture(mask) { root ->
                val before = state(root)
                val (binary, info) = stages(root)
                val legacy = File(root, "legacy").apply { writeText("untouched") }
                var visited = 0
                val failure = if (abrupt) AbruptExit() else IOException("injected")
                check(runCatching { GameCoreSlotTransaction(root, id) {
                    if (++visited == point) throw failure
                }.importLegacy(binary, info, previous) }.exceptionOrNull() === failure)
                GameCoreSlotTransaction(root, id).recover()
                check(state(root) == before)
                check(legacy.readText() == "untouched")
                assertClean(root)
            }
        }
    }

    @Test fun hardlinkedPreviousIsConsumedAndCommittedJournalIsOnlyCleaned() = fixture(5) { root ->
        Files.createLink(File(root, names[1]).toPath(), File(root, names[0]).toPath())
        Files.createLink(File(root, names[3]).toPath(), File(root, names[2]).toPath())
        GameCoreSlotTransaction(root, id).rollback()
        check(state(root) == listOf("old-0", null, "old-2", null))
        val journal = File(root, ".core-$id.committed").apply { mkdir() }
        File(journal, "mask").writeBytes(byteArrayOf(1))
        File(journal, "slot-0").writeText("discarded")
        GameCoreSlotTransaction(root, id).recover()
        check(state(root) == listOf("old-0", null, "old-2", null))
        assertClean(root)
    }


    @Test fun removalRecoversAtEveryCheckpointAndPreservesUnselectedPairs() {
        for (mask in 0..15) for (removeActive in listOf(false, true)) for (removePrevious in listOf(false, true)) {
            var checks = 0
            fixture(mask) { root ->
                val before = state(root)
                GameCoreSlotTransaction(root, id) { checks++ }.remove(removeActive, removePrevious)
                check(state(root) == listOf(
                    if (removeActive) null else before[0], if (removePrevious) null else before[1],
                    if (removeActive) null else before[2], if (removePrevious) null else before[3],
                ))
                assertClean(root)
            }
            for (point in 1..checks) for (abrupt in listOf(false, true)) fixture(mask) { root ->
                val before = state(root)
                var visited = 0
                val failure = if (abrupt) AbruptExit() else IOException("injected removal")
                check(runCatching { GameCoreSlotTransaction(root, id) {
                    if (++visited == point) throw failure
                }.remove(removeActive, removePrevious) }.exceptionOrNull() === failure)
                GameCoreSlotTransaction(root, id).recover()
                check(state(root) == before)
                GameCoreSlotTransaction(root, id).recover()
                check(state(root) == before)
                assertClean(root)
            }
        }
    }

    @Test fun removingMissingPairsDoesNotCreateJournalOrSlotDirectory() = fixture(10) { root ->
        val missing = File(root, "absent")
        GameCoreSlotTransaction(missing, id) { error("unexpected mutation") }.remove(true, true)
        check(!missing.exists())
        GameCoreSlotTransaction(root, id) { error("unexpected mutation") }.remove(true, false)
        check(state(root) == listOf(null, "old-1", null, "old-3"))
        GameCoreSlotTransaction(root, id) { error("unexpected mutation") }.remove(false, false)
        assertClean(root)
    }

    @Test fun removalNeverFollowsSymlinksOrTouchesAnotherSlot() = fixture(15) { root ->
        val other = File(root, "other-origin").apply { mkdir() }
        val external = File(other, names[0]).apply { writeText("other binary") }
        val origin = File(other, names[2]).apply { writeText("other origin") }
        val binary = File(root, names[0])
        check(binary.delete())
        Files.createSymbolicLink(binary.toPath(), external.toPath())
        val before = state(root)
        check(runCatching { GameCoreSlotTransaction(root, id).remove(true, true) }.exceptionOrNull() is IOException)
        check(Files.isSymbolicLink(binary.toPath()))
        check(state(root) == before)
        check(external.readText() == "other binary" && origin.readText() == "other origin")
        assertClean(root)
    }

    @Test fun hardlinkedRemovalDoesNotChangeRetainedBinaryOrOrigin() = fixture(5) { root ->
        Files.createLink(File(root, names[1]).toPath(), File(root, names[0]).toPath())
        Files.createLink(File(root, names[3]).toPath(), File(root, names[2]).toPath())
        GameCoreSlotTransaction(root, id).remove(true, false)
        check(state(root) == listOf(null, "old-0", null, "old-2"))
        GameCoreSlotTransaction(root, id).rollback()
        check(state(root) == listOf("old-0", null, "old-2", null))
        assertClean(root)
    }

    @Test fun invalidJournalContentsAreRejectedBeforeAnySlotOrEvidenceIsRemoved() {
        for (phase in listOf("preparing", "pending", "committed")) for (badEntry in listOf("unexpected", "transfer", "slot-3")) fixture(15) { root ->
            val before = state(root)
            val journal = File(root, ".core-$id.$phase").apply { mkdir() }
            File(journal, "mask").writeBytes(byteArrayOf(15))
            for (index in names.indices) File(journal, "slot-$index").writeText("snapshot-$index")
            val obstruction = File(journal, badEntry)
            if (obstruction.exists()) check(obstruction.delete())
            if (badEntry == "unexpected") check(obstruction.mkdir())
            else Files.createSymbolicLink(obstruction.toPath(), File(root, names[0]).toPath())
            val evidence = journal.list()!!.toSet()
            check(runCatching { GameCoreSlotTransaction(root, id).recover() }.exceptionOrNull() is IOException)
            check(state(root) == before)
            check(journal.list()!!.toSet() == evidence)
            check(File(journal, "slot-0").readText() == "snapshot-0")
            check(obstruction.delete())
            if (badEntry == "slot-3") File(journal, badEntry).writeText("snapshot-3")
            GameCoreSlotTransaction(root, id).recover()
            check(state(root) == if (phase == "pending") names.indices.map { "snapshot-$it" } else before)
            assertClean(root)
        }
    }
}
