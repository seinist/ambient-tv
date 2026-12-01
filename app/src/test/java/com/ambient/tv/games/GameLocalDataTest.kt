package com.ambient.tv.games

import androidx.test.core.app.ApplicationProvider
import com.ambient.tv.data.files.FileEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class GameLocalDataTest {
    private val storage = GameStorage(ApplicationProvider.getApplicationContext())
    private val states = GameStateStore(storage)
    private val snes = GameSystems.byId("snes")!!
    private val game = PreparedGame(
        fileId = "files:src:x", title = "Test", file = File("test.sfc"), system = snes, saveKey = "key-${System.nanoTime()}",
        sourceName = "NAS", entry = FileEntry("src", "test.sfc", "test.sfc", false),
    )

    @Test fun coreProfilesShareSramAndStateDirectory() {
        val optimized = game.copy(experimentalProfile = "optimized")
        val a57 = game.copy(experimentalProfile = "optimized-a57")
        try {
            assertEquals(storage.savesDirectory(game), storage.savesDirectory(optimized))
            assertEquals(storage.statesDirectory(game), storage.statesDirectory(a57))
            storage.write(storage.sramFile(game), byteArrayOf(1))
            assertEquals(1, storage.read(storage.sramFile(optimized))!!.single().toInt())
            storage.write(storage.sramFile(a57), byteArrayOf(2))
            assertEquals(2, storage.read(storage.sramFile(game))!!.single().toInt())
            val entry = states.save(game, GameStateKind.MANUAL, byteArrayOf(3), null, "stable", now = 1)
            assertEquals(entry, states.list(optimized).single())
            assertEquals(3, states.read(a57, entry)!!.single().toInt())
            assertTrue(GameStateStore.compatible(entry, entry.coreId))
            assertTrue(GameStateStore.compatible(entry.copy(coreStamp = "different"), entry.coreId))
        } finally {
            storage.statesDirectory(game).deleteRecursively()
            storage.sramFile(game).delete()
        }
    }

    @Test fun incompatibleAutomaticCheckpointIsPreservedBeforeReplacement() {
        try {
            states.save(game, GameStateKind.AUTO, byteArrayOf(1), null, "stable", now = 1)
            states.save(game.copy(experimentalProfile = "optimized"), GameStateKind.AUTO,
                byteArrayOf(2), null, "optimized", now = 2)
            val archived = states.list(game).single { it.kind == GameStateKind.MANUAL }
            assertEquals("stable", archived.coreStamp)
            assertEquals(1, states.read(game, archived)!!.single().toInt())
            assertEquals("optimized", states.entry(game, GameStateKind.AUTO)!!.coreStamp)
        } finally {
            storage.statesDirectory(game).deleteRecursively()
        }
    }

    @Test fun biosFilesAreKnownByNameAndNotOfferedAsGames() {
        assertTrue(GameSystems.isBios("SCPH5501.BIN"))
        assertEquals("psx", GameSystems.bios("scph5501.bin").single().first.id)
        // bios.gg has a Game Gear extension, but it is firmware.
        assertTrue(FileEntry("s", "bios.gg", "bios.gg", false).bios)
        assertFalse(FileEntry("s", "bios.gg", "bios.gg", false).game)
        assertTrue(FileEntry("s", "Sonic.gg", "Sonic.gg", false).game)
    }

    @Test fun requiredBiosDependsOnTheGameFile() {
        val nes = GameSystems.byId("nes")!!.bios.single()
        assertTrue(nes.requiredFor("fds"))
        assertFalse(nes.requiredFor("nes"))
        assertTrue(GameSystems.byId("lynx")!!.bios.single().requiredFor("lnx"))
        assertFalse(GameSystems.byId("psx")!!.bios.first().requiredFor("cue"))
        // Every catalogue checksum is a lower-case MD5.
        GameSystems.all.flatMap { it.bios }.forEach { assertTrue(it.file, it.md5.matches(Regex("[0-9a-f]{32}"))) }
    }

    @Test fun md5OfAFile() {
        val file = File.createTempFile("bios", ".bin").apply { writeText("abc") }
        assertEquals("900150983cd24fb0d6963f7d28e17f72", GameBiosManager.md5(file))
    }

    @Test fun manualStatesAreNumberedAndAutoReplacesItself() {
        states.save(game, GameStateKind.AUTO, byteArrayOf(1), null, "core-a", now = 1)
        states.save(game, GameStateKind.AUTO, byteArrayOf(2), null, "core-a", now = 2)
        val first = states.save(game, GameStateKind.MANUAL, byteArrayOf(3), null, "core-a", now = 3)
        val second = states.save(game, GameStateKind.MANUAL, byteArrayOf(4), null, "core-b", now = 4)
        states.save(game, GameStateKind.UNDO, byteArrayOf(5), null, "core-a", now = 5)
        val list = states.list(game)
        assertEquals(listOf(GameStateKind.AUTO, GameStateKind.UNDO, GameStateKind.MANUAL, GameStateKind.MANUAL), list.map { it.kind })
        assertEquals(listOf(2, 1), list.filter { it.kind == GameStateKind.MANUAL }.map { it.number })
        assertEquals(2, states.read(game, states.entry(game, GameStateKind.AUTO)!!)!!.single().toInt())
        assertEquals(second, states.latestManual(game))
        assertNull(states.screenshot(game, first))
        states.delete(game, second)
        assertEquals(first, states.latestManual(game))
        assertNotNull(states.read(game, first))
    }

    @Test fun manualStatesAreCapped() {
        repeat(GameStateStore.MAX_MANUAL + 3) { index ->
            states.save(game, GameStateKind.MANUAL, byteArrayOf(index.toByte()), null, "c", now = 100L + index)
        }
        val manual = states.list(game).filter { it.kind == GameStateKind.MANUAL }
        assertEquals(GameStateStore.MAX_MANUAL, manual.size)
        assertEquals(GameStateStore.MAX_MANUAL + 3, manual.first().number)
    }

    @Test fun savesInTheSameMillisecondRemainDistinctAndNewestUsesItsSequence() {
        val first = states.save(game, GameStateKind.MANUAL, byteArrayOf(1), null, "c", now = 100)
        val second = states.save(game, GameStateKind.MANUAL, byteArrayOf(2), null, "c", now = 100)
        assertFalse(first.id == second.id)
        assertEquals(2, states.list(game).size)
        assertEquals(second, states.latestManual(game))
        assertEquals(1, states.read(game, first)!!.single().toInt())
        assertEquals(2, states.read(game, second)!!.single().toInt())
    }

    @Test fun labelsSurviveReopenWithoutChangingStateCompatibilityOrBytes() {
        val original = states.save(game, GameStateKind.MANUAL, byteArrayOf(3, 4, 5), null, "build", now = 50)
        val renamed = states.rename(game, original, "  Before the boss  ")
        assertEquals("Before the boss", renamed.label)
        assertEquals(original.copy(label = "Before the boss"), renamed)
        val reopened = GameStateStore(storage)
        assertEquals(renamed, reopened.latestManual(game))
        assertTrue(reopened.read(game, renamed)!!.contentEquals(byteArrayOf(3, 4, 5)))
        assertTrue(GameStateStore.compatible(renamed, game.system.core.id))
        assertNull(reopened.rename(game, renamed, "  ").label)
    }

    @Test fun rejectedAutoCheckpointRemainsRecoverableAfterNewProgress() {
        val bytes = byteArrayOf(1, 2, 3)
        val original = states.save(game, GameStateKind.AUTO, bytes, null, "same-build", now = 100)
        assertFalse(states.archiveAutomatic(game, byteArrayOf(9)))
        assertEquals(original, states.entry(game, GameStateKind.AUTO))
        assertTrue(states.archiveAutomatic(game, bytes))
        val archived = states.latestManual(game)!!
        assertEquals(original.coreId, archived.coreId)
        assertEquals(original.coreStamp, archived.coreStamp)
        assertEquals(original.createdAt, archived.createdAt)
        states.save(game, GameStateKind.AUTO, byteArrayOf(4), null, "same-build", now = 200)
        assertTrue(states.read(game, archived)!!.contentEquals(bytes))
    }

    @Test fun automaticAndUndoLabelsDoNotModifyBytesOrRenameAReplacement() {
        for (kind in listOf(GameStateKind.AUTO, GameStateKind.UNDO)) {
            val original = states.save(game, kind, byteArrayOf(1), null, "build", now = 100)
            val named = states.rename(game, original, "Checkpoint")
            assertEquals(original.copy(label = "Checkpoint"), named)
            assertEquals(1, states.read(game, named)!!.single().toInt())
            val replacement = states.save(game, kind, byteArrayOf(2), null, "build", now = 200)
            org.junit.Assert.assertThrows(java.io.FileNotFoundException::class.java) {
                states.rename(game, named, "Stale")
            }
            assertNull(states.read(game, named))
            states.delete(game, named)
            assertEquals(replacement, states.entry(game, kind))
            assertEquals(2, states.read(game, replacement)!!.single().toInt())
        }
    }

    @Test fun staleRenameCannotResurrectADeletedSave() {
        val entry = states.save(game, GameStateKind.MANUAL, byteArrayOf(1), null, "c", now = 100)
        states.delete(game, entry)
        org.junit.Assert.assertThrows(java.io.FileNotFoundException::class.java) { states.rename(game, entry, "Lost") }
        assertTrue(states.list(game).isEmpty())
    }

    @Test fun invalidLabelsAreRejectedWithoutChangingMetadata() {
        val entry = states.save(game, GameStateKind.MANUAL, byteArrayOf(1), null, "c", now = 100)
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { states.rename(game, entry, "x".repeat(GameStateStore.MAX_LABEL + 1)) }
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { states.rename(game, entry, "line\nbreak") }
        assertEquals(entry, states.latestManual(game))
    }
    @Test fun coreFingerprintIgnoresMtimeAndRejectsOtherCores() {
        val file = File.createTempFile("retro-core-", ".so")
        try {
            file.writeBytes(byteArrayOf(1, 2, 3, 4))
            val sha = GameStateStore.coreStamp(file)
            val old = GameStateStore.legacyCoreStamp(file)
            assertTrue(sha.startsWith("sha256:"))
            file.setLastModified(file.lastModified() - 30_000L)
            assertEquals(sha, GameStateStore.coreStamp(file))
            assertFalse(old == GameStateStore.legacyCoreStamp(file))
            val entry = GameStateEntry("auto", GameStateKind.AUTO, 1L, "snes9x", sha)
            assertTrue(GameStateStore.compatible(entry, "snes9x"))
            assertFalse(GameStateStore.compatible(entry.copy(coreId = "bsnes"), "snes9x"))
            assertTrue(GameStateStore.compatible(entry.copy(coreStamp = "other"), "snes9x"))
            assertTrue(GameStateStore.compatible(entry.copy(coreStamp = old), "snes9x"))
        } finally { file.delete() }
    }


    @Test fun stateListingRejectsMalformedMetadataAndMismatchedSlotKinds() {
        val valid = states.save(game, GameStateKind.MANUAL, byteArrayOf(1), null, "build", now = 1)
        val directory = storage.statesDirectory(game)
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
        fun candidate(id: String, metadata: ByteArray) {
            File(directory, "$id.state").writeBytes(byteArrayOf(2))
            File(directory, "$id.json").writeBytes(metadata)
        }
        candidate("m2", json.encodeToString(GameStateEntry.serializer(),
            valid.copy(id = "m2", kind = GameStateKind.AUTO)).toByteArray())
        candidate("m3", ByteArray(64 * 1024 + 1) { 32 })
        candidate("m4", byteArrayOf(0xFF.toByte()))
        candidate("m9999999999999999999", json.encodeToString(GameStateEntry.serializer(),
            valid.copy(id = "m9999999999999999999")).toByteArray())
        assertEquals(listOf(valid), states.list(game))
        val foreign = File(directory.parentFile, "foreign-" + System.nanoTime() + ".jpg").apply { writeText("keep") }
        val link = File(directory, valid.id + ".jpg")
        try {
            java.nio.file.Files.createSymbolicLink(link.toPath(), foreign.toPath())
            assertNull(states.screenshot(game, valid))
            assertNull(states.screenshot(game, valid.copy(id = "../" + foreign.nameWithoutExtension)))
            assertEquals("keep", foreign.readText())
        } finally {
            link.delete()
            foreign.delete()
            directory.deleteRecursively()
        }
    }

    @Test fun invalidSlotTargetsAndOversizedMetadataDoNotReplaceAnExistingStateBinary() {
        val original = states.save(game, GameStateKind.AUTO, byteArrayOf(1), null, "build", now = 1)
        val directory = storage.statesDirectory(game)
        val binary = File(directory, "auto.state")
        val metadata = File(directory, "auto.json")
        val foreign = File(directory.parentFile, "foreign-" + System.nanoTime() + ".json").apply { writeText("keep") }
        try {
            org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
                states.put(game, original.copy(coreStamp = "x".repeat(64 * 1024 + 1)), byteArrayOf(2), null)
            }
            org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
                states.put(game, original.copy(kind = GameStateKind.MANUAL), byteArrayOf(2), null)
            }
            assertTrue(binary.readBytes().contentEquals(byteArrayOf(1)))
            assertTrue(metadata.delete())
            java.nio.file.Files.createSymbolicLink(metadata.toPath(), foreign.toPath())
            org.junit.Assert.assertThrows(java.io.IOException::class.java) {
                states.put(game, original, byteArrayOf(2), null)
            }
            assertTrue(binary.readBytes().contentEquals(byteArrayOf(1)))
            assertEquals("keep", foreign.readText())
        } finally {
            metadata.delete()
            foreign.delete()
            directory.deleteRecursively()
        }
    }

    @Test fun manualIdsNeverOverwriteOrphanedSlotsAndSaveKeysCannotEscapeOwnedDirectories() {
        val directory = storage.statesDirectory(game)
        try {
            File(directory, "m100.json").writeText("orphaned metadata")
            File(directory, "m101.jpg").writeText("orphaned preview")
            val entry = states.save(game, GameStateKind.MANUAL, byteArrayOf(3), null, "build", now = 100)
            assertEquals("m102", entry.id)
            assertEquals("orphaned metadata", File(directory, "m100.json").readText())
            assertEquals("orphaned preview", File(directory, "m101.jpg").readText())
            val last = File(directory, "m" + Long.MAX_VALUE + ".state").apply { writeText("existing") }
            org.junit.Assert.assertThrows(java.io.IOException::class.java) {
                states.save(game, GameStateKind.MANUAL, byteArrayOf(4), null, "build", now = Long.MAX_VALUE)
            }
            assertEquals("existing", last.readText())
            for (key in listOf("", "..", "../foreign", "sub/file", "sub\\file")) {
                org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { storage.statesDirectory(game.copy(saveKey = key)) }
                org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { storage.sramFile(game.copy(saveKey = key)) }
            }
        } finally { directory.deleteRecursively() }
    }


    @Test fun stateStoreReadsRecoverTheOldCompleteSlotAfterAnAbortedReplacement() {
        val original = states.save(game, GameStateKind.AUTO, byteArrayOf(1), null, "build", now = 1)
        val directory = storage.statesDirectory(game)
        val binary = File(directory, "auto.state")
        val metadata = File(directory, "auto.json")
        val pending = File(directory, ".state-txn-auto.pending")
        val oldMetadata = metadata.readBytes()
        try {
            for (reader in listOf("list", "screenshot", "stamp")) {
                val transaction = GameStateSlotTransaction(directory, "auto") {
                    if (pending.isDirectory && binary.isFile && binary.readBytes().contentEquals(byteArrayOf(2)))
                        throw AssertionError("simulated process abort after state replacement")
                }
                org.junit.Assert.assertThrows(AssertionError::class.java) {
                    transaction.replace(byteArrayOf(2), byteArrayOf(3), "uncommitted metadata".toByteArray())
                }
                assertTrue(pending.isDirectory)
                val reopened = GameStateStore(storage)
                when (reader) {
                    "list" -> assertEquals(listOf(original), reopened.list(game))
                    "screenshot" -> assertNull(reopened.screenshot(game, original))
                    else -> assertTrue(reopened.stamp(game, original).startsWith("1:"))
                }
                assertFalse(pending.exists())
                assertTrue(oldMetadata.contentEquals(metadata.readBytes()))
                assertTrue(reopened.read(game, original)!!.contentEquals(byteArrayOf(1)))
            }
        } finally { directory.deleteRecursively() }
    }


    @Test fun exactSlotOperationsDoNotTraverseUnrelatedDamagedJournals() {
        val original = states.save(game, GameStateKind.AUTO, byteArrayOf(1), null, "build", now = 1)
        val manual = states.save(game, GameStateKind.MANUAL, byteArrayOf(2), null, "build", now = 2)
        val directory = storage.statesDirectory(game)
        val unrelated = File(directory, ".state-txn-m999.pending").apply { mkdir() }
        try {
            org.junit.Assert.assertThrows(java.io.IOException::class.java) { states.list(game) }
            assertEquals(original, states.entry(game, GameStateKind.AUTO))
            assertTrue(states.read(game, manual)!!.contentEquals(byteArrayOf(2)))
            val renamed = states.rename(game, manual, "Keep")
            assertEquals("Keep", renamed.label)
            val replacement = states.save(game, GameStateKind.AUTO, byteArrayOf(3), null, "build", now = 3)
            assertEquals(replacement, states.entry(game, GameStateKind.AUTO))
            assertNull(states.read(game, original))
            states.delete(game, renamed)
            assertNull(states.read(game, renamed))
            assertTrue(unrelated.isDirectory)
            // Archiving a different binary still requires a trustworthy manual inventory.
            org.junit.Assert.assertThrows(java.io.IOException::class.java) {
                states.save(game, GameStateKind.AUTO, byteArrayOf(4), null, "another", now = 4)
            }
            assertEquals(replacement, states.entry(game, GameStateKind.AUTO))
        } finally { directory.deleteRecursively() }
    }

    @Test fun previewLookupRejectsReplacedOrDeletedStateButAllowsRenaming() {
        val old = states.save(game, GameStateKind.AUTO, byteArrayOf(1), null, "build", now = 1)
        val directory = storage.statesDirectory(game)
        try {
            states.put(game, old, byteArrayOf(1), byteArrayOf(7))
            assertNotNull(states.screenshot(game, old))
            val renamed = states.rename(game, old, "Keep")
            assertEquals(states.screenshot(game, old), states.screenshot(game, renamed))
            val newer = states.save(game, GameStateKind.AUTO, byteArrayOf(2), null, "build", now = 2)
            states.put(game, newer, byteArrayOf(2), byteArrayOf(8))
            assertNull(states.screenshot(game, old))
            assertTrue(states.screenshot(game, newer)!!.readBytes().contentEquals(byteArrayOf(8)))
            states.delete(game, newer)
            assertNull(states.screenshot(game, newer))
        } finally { directory.deleteRecursively() }
    }

    @Test fun directSlotLookupStillRecoversItsOwnPendingTransaction() {
        val original = states.save(game, GameStateKind.UNDO, byteArrayOf(1), null, "build", now = 1)
        val directory = storage.statesDirectory(game)
        val binary = File(directory, "undo.state")
        val pending = File(directory, ".state-txn-undo.pending")
        try {
            val transaction = GameStateSlotTransaction(directory, "undo") {
                if (pending.isDirectory && binary.isFile && binary.readBytes().contentEquals(byteArrayOf(2)))
                    throw AssertionError("simulated process abort")
            }
            org.junit.Assert.assertThrows(AssertionError::class.java) {
                transaction.replace(byteArrayOf(2), null, "uncommitted".toByteArray())
            }
            assertTrue(pending.isDirectory)
            assertEquals(original, GameStateStore(storage).entry(game, GameStateKind.UNDO))
            assertFalse(pending.exists())
            assertTrue(states.read(game, original)!!.contentEquals(byteArrayOf(1)))
        } finally { directory.deleteRecursively() }
    }

    @Test fun sameMillisecondReplacementAndReusedManualIdInvalidateOldHandles() {
        val directory = storage.statesDirectory(game)
        try {
            for (kind in GameStateKind.entries) {
                val old = states.save(game, kind, byteArrayOf(1), null, "build", now = 100)
                states.put(game, old, byteArrayOf(1), byteArrayOf(7))
                if (kind == GameStateKind.MANUAL) states.delete(game, old)
                val newer = states.save(game, kind, byteArrayOf(2), null, "build", now = 100)
                states.put(game, newer, byteArrayOf(2), byteArrayOf(8))
                assertEquals(old.id, newer.id)
                assertEquals(old.createdAt, newer.createdAt)
                assertFalse(old.sameSlotRevision(newer))
                assertNotNull(newer.localRevision)
                assertNull(states.read(game, old))
                assertNull(states.screenshot(game, old))
                org.junit.Assert.assertThrows(java.io.FileNotFoundException::class.java) {
                    states.rename(game, old, "Stale")
                }
                states.delete(game, old)
                val renamed = states.rename(game, newer, "New")
                assertTrue(renamed.sameSlotRevision(newer))
                val reopened = GameStateStore(storage)
                assertTrue(reopened.read(game, renamed)!!.contentEquals(byteArrayOf(2)))
                assertTrue(reopened.screenshot(game, renamed)!!.readBytes().contentEquals(byteArrayOf(8)))
            }
        } finally { directory.deleteRecursively() }
    }

    @Test fun importedStateGetsNewLocalRevisionAndLegacyMetadataRemainsReadable() {
        val directory = storage.statesDirectory(game)
        try {
            val portable = GameStateEntry("auto", GameStateKind.AUTO, 100, "snes9x", "build")
            states.put(game, portable, byteArrayOf(1), null)
            assertEquals(portable, states.entry(game, GameStateKind.AUTO))
            assertTrue(states.read(game, portable)!!.contentEquals(byteArrayOf(1)))
            val first = states.putImported(game, portable, byteArrayOf(2), null)
            val firstStamp = states.stamp(game, first)
            val second = states.putImported(game, portable, byteArrayOf(3), null)
            assertEquals(portable, second.copy(localRevision = null))
            assertFalse(first.sameSlotRevision(second))
            assertFalse(firstStamp == states.stamp(game, second))
            assertNull(states.read(game, portable))
            assertNull(states.read(game, first))
            assertTrue(states.read(game, second)!!.contentEquals(byteArrayOf(3)))
            assertEquals(second, GameStateStore(storage).entry(game, GameStateKind.AUTO))
            org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
                states.put(game, second.copy(localRevision = "invalid"), byteArrayOf(4), null)
            }
            assertTrue(states.read(game, second)!!.contentEquals(byteArrayOf(3)))
        } finally { directory.deleteRecursively() }
    }

    @Test fun incompatibleArchiveAllocatesIdOnlyAfterRecoveringManualInventory() {
        val manual = states.save(game, GameStateKind.MANUAL, byteArrayOf(1), null, "old", now = 100)
        val auto = states.save(game, GameStateKind.AUTO, byteArrayOf(2), null, "old", now = 100)
        val directory = storage.statesDirectory(game)
        val pending = File(directory, ".state-txn-${manual.id}.pending")
        val binary = File(directory, "${manual.id}.state")
        val metadata = File(directory, "${manual.id}.json")
        try {
            val transaction = GameStateSlotTransaction(directory, manual.id) {
                if (pending.isDirectory && !binary.exists() && !metadata.exists())
                    throw AssertionError("simulated process abort during manual deletion")
            }
            org.junit.Assert.assertThrows(AssertionError::class.java) { transaction.delete() }
            assertTrue(pending.isDirectory)
            assertFalse(binary.exists())
            assertFalse(metadata.exists())
            states.save(game, GameStateKind.AUTO, byteArrayOf(3), null, "new", now = 101)
            val archived = states.list(game).filter { it.kind == GameStateKind.MANUAL }
            assertEquals(2, archived.size)
            assertTrue(states.read(game, manual)!!.contentEquals(byteArrayOf(1)))
            val preserved = archived.single { it.id != manual.id }
            assertEquals(auto.createdAt, preserved.createdAt)
            assertTrue(states.read(game, preserved)!!.contentEquals(byteArrayOf(2)))
        } finally { directory.deleteRecursively() }
    }

    @Test fun remoteImportAndDeleteCannotOverwriteOrRemoveAChangedLocalVersion() {
        val directory = storage.statesDirectory(game)
        try {
            val original = states.save(game, GameStateKind.AUTO, byteArrayOf(1), null, "build", now = 100)
            val version = states.syncVersion(game, original.id)!!
            val remote = original.copy(localRevision = null)
            val replaced = states.save(game, GameStateKind.AUTO, byteArrayOf(2), null, "build", now = 100)
            assertNull(states.importIfUnchanged(game, version, remote, byteArrayOf(9), null))
            assertFalse(states.deleteIfUnchanged(game, version))
            assertNull(states.syncPayload(game, version))
            assertTrue(states.read(game, replaced)!!.contentEquals(byteArrayOf(2)))
            val current = states.syncVersion(game, replaced.id)!!
            states.rename(game, replaced, "changed")
            assertNull(states.importIfUnchanged(game, current, remote, byteArrayOf(9), null))
            assertFalse(states.deleteIfUnchanged(game, current))
            val renamed = states.syncVersion(game, replaced.id)!!
            assertFalse(current.stamp == renamed.stamp)
            assertTrue(states.deleteIfUnchanged(game, renamed))
            assertNull(states.syncVersion(game, replaced.id))
            val imported = states.importIfUnchanged(game, null, remote, byteArrayOf(3), byteArrayOf(8))!!
            assertEquals(imported, states.syncVersion(game, original.id))
            val payload = states.syncPayload(game, imported)!!
            assertEquals(imported, payload.version)
            assertTrue(payload.bytes.contentEquals(byteArrayOf(3)))
            assertTrue(payload.preview!!.contentEquals(byteArrayOf(8)))
            assertNull(states.importIfUnchanged(game, null, remote, byteArrayOf(4), null))
        } finally { directory.deleteRecursively() }
    }

    @Test fun corruptedLocalSlotIsNotReportedAsAnAbsentMirrorState() {
        val directory = storage.statesDirectory(game)
        try {
            val original = states.save(game, GameStateKind.AUTO, byteArrayOf(1), null, "build", now = 100)
            val metadata = File(directory, "auto.json")
            metadata.writeText("not JSON")
            org.junit.Assert.assertThrows(java.io.IOException::class.java) {
                states.syncVersion(game, original.id)
            }
            org.junit.Assert.assertThrows(java.io.IOException::class.java) {
                states.importIfUnchanged(game, null, original, byteArrayOf(2), null)
            }
            assertTrue(File(directory, "auto.state").readBytes().contentEquals(byteArrayOf(1)))
        } finally { directory.deleteRecursively() }
    }

    @Test fun sameLengthRenameWithRestoredMtimeStillChangesRevisionAwareMirrorStamp() {
        val directory = storage.statesDirectory(game)
        try {
            val original = states.save(game, GameStateKind.AUTO, byteArrayOf(1), null, "build", now = 100)
            val named = states.rename(game, original, "One")
            val metadata = File(directory, "auto.json")
            val stamp = states.stamp(game, named)
            val mtime = metadata.lastModified()
            val renamed = states.rename(game, named, "Two")
            assertTrue(metadata.setLastModified(mtime))
            assertTrue(named.sameSlotRevision(renamed))
            assertFalse(stamp == states.stamp(game, renamed))
        } finally { directory.deleteRecursively() }
    }

    @Test fun freshStartPreservesUndoAndRetiresOnlyCompatibleAutomaticCheckpoint() {
        try {
            val original = states.save(game, GameStateKind.AUTO, byteArrayOf(1, 2, 3), null, "original")
            states.prepareFreshStart(game, "other-core")
            assertEquals(original, states.entry(game, GameStateKind.AUTO))
            assertNull(states.entry(game, GameStateKind.UNDO))
            states.prepareFreshStart(game, original.coreId)
            assertNull(states.entry(game, GameStateKind.AUTO))
            val undo = states.entry(game, GameStateKind.UNDO)!!
            assertEquals(original.coreId, undo.coreId)
            assertEquals(original.coreStamp, undo.coreStamp)
            assertTrue(states.read(game, undo)!!.contentEquals(byteArrayOf(1, 2, 3)))
            states.prepareFreshStart(game, original.coreId)
            assertEquals(undo, states.entry(game, GameStateKind.UNDO))
        } finally { storage.statesDirectory(game).deleteRecursively() }
    }

    @Test fun cancelledFreshStartKeepsAutoEvenAfterUndoWasPublished() {
        try {
            val original = states.save(game, GameStateKind.AUTO, byteArrayOf(4, 5), null, "original")
            val cancelled = java.util.concurrent.CancellationException("cancelled")
            var checks = 0
            val error = runCatching {
                states.prepareFreshStart(game, original.coreId) {
                    if (++checks == 3) throw cancelled
                }
            }.exceptionOrNull()
            assertTrue(error === cancelled)
            assertEquals(original, states.entry(game, GameStateKind.AUTO))
            val undo = states.entry(game, GameStateKind.UNDO)!!
            assertTrue(states.read(game, undo)!!.contentEquals(byteArrayOf(4, 5)))
            states.prepareFreshStart(game, original.coreId)
            assertNull(states.entry(game, GameStateKind.AUTO))
        } finally { storage.statesDirectory(game).deleteRecursively() }
    }

    @Test fun malformedAutoSlotDoesNotAuthorizeFreshStartDeletion() {
        try {
            val file = File(storage.statesDirectory(game), "auto.state")
            file.writeBytes(byteArrayOf(9))
            assertTrue(runCatching { states.prepareFreshStart(game, game.system.core.id) }.isFailure)
            assertTrue(file.readBytes().contentEquals(byteArrayOf(9)))
            assertNull(states.entry(game, GameStateKind.UNDO))
        } finally { storage.statesDirectory(game).deleteRecursively() }
    }
}
