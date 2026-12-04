package com.ambient.tv.romm

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class RommCoreDataTest {
    @get:Rule val temporary = TemporaryFolder()
    private val json = Json { ignoreUnknownKeys = true }

    private fun File.put(path: String, text: String, modified: Long): File =
        File(this, path).also { it.parentFile?.mkdirs(); it.writeText(text); it.setLastModified(modified) }

    @Test fun onlyTheCoresOwnDataIsTracked() {
        assertTrue(RommCoreData.tracked("PSP/SAVEDATA/ULUS10041DATA00/DATA.BIN"))
        assertTrue(RommCoreData.tracked("User/GC/USA/Card A/01-GALE-MarioSunshine.gci"))
        assertTrue(RommCoreData.tracked("Sonic Adventure.A1.bin"))
        // The player's in-game saves sync on their own.
        assertFalse(RommCoreData.tracked("0123456789abcdef0123456789abcdef01234567.srm"))
        assertFalse(RommCoreData.tracked("0123456789abcdef0123456789abcdef01234567.srm.before-server"))
        // Caches, logs, settings, hidden and unsafe paths stay on the device.
        assertFalse(RommCoreData.tracked("User/ShaderCache/GALE01.uidcache"))
        assertFalse(RommCoreData.tracked("User/Config/Dolphin.ini"))
        assertFalse(RommCoreData.tracked("PSP/SYSTEM/CACHE/x.bin"))
        assertFalse(RommCoreData.tracked("dolphin.log"))
        assertFalse(RommCoreData.tracked(".hidden/x"))
        assertFalse(RommCoreData.tracked("../escape.bin"))
        assertFalse(RommCoreData.tracked("/absolute.bin"))
        assertFalse(RommCoreData.tracked("a\\b.bin"))
        assertFalse(RommCoreData.tracked("card.bin.partial"))
        assertTrue(RommCoreData.isBundle(RommCoreData.FILE_NAME))
        assertFalse(RommCoreData.isBundle("game.srm"))
    }

    @Test fun whatAGameWritesIsFoundByComparingTheFolder() {
        val root = temporary.newFolder("saves")
        root.put("shared.mcd", "a", 1_000L)
        root.put("User/Cache/skip.bin", "x", 1_000L)
        val before = RommCoreData.scan(root)
        assertEquals(setOf("shared.mcd"), before.keys)
        root.put("shared.mcd", "ab", 2_000L)
        root.put("PSP/SAVEDATA/GAME/DATA.BIN", "save", 2_000L)
        root.put("User/Cache/skip.bin", "xy", 2_000L)
        assertEquals(setOf("shared.mcd", "PSP/SAVEDATA/GAME/DATA.BIN"),
            RommCoreData.changed(before, RommCoreData.scan(root)))
    }

    @Test fun theArchiveCarriesDatesAndANewerCopyIsKept() {
        val device = temporary.newFolder("device")
        device.put("card.mcd", "device A", 5_000L)
        device.put("PSP/SAVEDATA/GAME/DATA.BIN", "progress", 7_000L)
        val paths = setOf("card.mcd", "PSP/SAVEDATA/GAME/DATA.BIN")
        val digest = RommCoreData.digest(device, paths)
        val archive = RommCoreData.pack(device, paths, json)!!

        val other = temporary.newFolder("other")
        other.put("card.mcd", "newer on B", 9_000L)
        val unpacked = RommCoreData.unpack(archive, other, json)
        assertEquals(paths, unpacked.paths)
        assertTrue(unpacked.keptNewer)
        assertEquals("newer on B", File(other, "card.mcd").readText())
        val written = File(other, "PSP/SAVEDATA/GAME/DATA.BIN")
        assertEquals("progress", written.readText())
        assertEquals(7_000L, written.lastModified())

        val fresh = temporary.newFolder("fresh")
        val again = RommCoreData.unpack(archive, fresh, json)
        assertFalse(again.keptNewer)
        // Same files with the same dates: nothing to send back.
        assertEquals(digest, RommCoreData.digest(fresh, paths))
        File(fresh, "card.mcd").setLastModified(6_000L)
        assertNotEquals(digest, RommCoreData.digest(fresh, paths))
    }

    @Test fun anArchiveCannotWriteOutsideTheSaveFolder() {
        val bytes = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                listOf("../outside.bin", "0123456789abcdef0123456789abcdef01234567.srm", "ok.bin").forEach { name ->
                    zip.putNextEntry(ZipEntry(name).apply { time = 4_000L })
                    zip.write(name.toByteArray())
                    zip.closeEntry()
                }
            }
        }.toByteArray()
        val root = temporary.newFolder("root")
        val unpacked = RommCoreData.unpack(bytes, root, json)
        assertEquals(setOf("ok.bin"), unpacked.paths)
        assertFalse(File(root.parentFile, "outside.bin").exists())
        assertFalse(File(root, "0123456789abcdef0123456789abcdef01234567.srm").exists())
    }

    @Test fun nothingToPackGivesNoArchive() {
        assertNull(RommCoreData.pack(temporary.newFolder("empty"), setOf("missing.bin"), json))
    }

    private fun archive(vararg entries: Pair<String, ByteArray>): ByteArray =
        ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { zip ->
                for ((name, bytes) in entries) {
                    zip.putNextEntry(ZipEntry(name).apply {
                        time = 8_000L
                        method = ZipEntry.STORED
                        size = bytes.size.toLong()
                        compressedSize = size
                        crc = java.util.zip.CRC32().apply { update(bytes) }.value
                    })
                    zip.write(bytes)
                    zip.closeEntry()
                }
            }
        }.toByteArray()

    @Test fun malformedLaterEntryDoesNotReplaceAnyLiveSave() {
        val root = temporary.newFolder("staged")
        val existing = root.put("card.mcd", "original", 1_000L)
        val valid = archive("card.mcd" to "new".toByteArray(), "later.bin" to "later-data".toByteArray())
        val broken = valid.copyOf()
        val needle = "later-data".toByteArray()
        val offset = (0..broken.size - needle.size).first { i ->
            needle.indices.all { j -> broken[i + j] == needle[j] }
        }
        broken[offset] = (broken[offset].toInt() xor 1).toByte()
        for (invalid in listOf(broken, valid.copyOf(valid.size - 22),
            archive("card.mcd" to "new".toByteArray(), "card.mcd/child" to byteArrayOf(1)),
            archive("card.mcd" to "new".toByteArray(), ".ambient-data.json" to "{".toByteArray()),
            archive("card.mcd" to "new".toByteArray(), ".ambient-data.json" to
                """{"version":1,"files":{"other.bin":8000}}""".toByteArray()))) {
            org.junit.Assert.assertThrows(java.io.IOException::class.java) {
                RommCoreData.unpack(invalid, root, json)
            }
            assertEquals("original", existing.readText())
            assertEquals(setOf("card.mcd"), root.list().orEmpty().toSet())
        }
    }

    @Test fun symlinkAliasesAreNeverUsedForMirrorPackOrRestore() {
        val root = temporary.newFolder("links")
        val owned = root.put("real/card.mcd", "owned", 1_000L)
        java.nio.file.Files.createSymbolicLink(File(root, "alias").toPath(), owned.parentFile!!.toPath())
        java.nio.file.Files.createSymbolicLink(File(root, "linked.bin").toPath(), owned.toPath())
        assertEquals(setOf("real/card.mcd"), RommCoreData.scan(root).keys)
        for (path in listOf("alias/card.mcd", "linked.bin")) {
            org.junit.Assert.assertThrows(java.io.IOException::class.java) {
                RommCoreData.pack(root, setOf(path), json)
            }
            org.junit.Assert.assertThrows(java.io.IOException::class.java) {
                RommCoreData.digest(root, setOf(path))
            }
            org.junit.Assert.assertThrows(java.io.IOException::class.java) {
                RommCoreData.unpack(archive("new.bin" to byteArrayOf(1), path to byteArrayOf(2)), root, json)
            }
            assertFalse(File(root, "new.bin").exists())
            assertEquals("owned", owned.readText())
            assertFalse(root.list().orEmpty().any { it.startsWith(".romm-stage-") })
        }
    }

    @Test fun scanAndArchiveBudgetsFailRatherThanReturnPartialInventory() {
        val root = temporary.newFolder("budgets")
        root.put("a.bin", "a", 1_000L)
        root.put("b.bin", "b", 1_000L)
        assertEquals(2, scanRommData(root, 2, 2, { true }, { true }).size)
        org.junit.Assert.assertThrows(java.io.IOException::class.java) {
            scanRommData(root, 1, 2, { true }, { true })
        }
        org.junit.Assert.assertThrows(java.io.IOException::class.java) {
            scanRommData(root, 2, 1, { true }, { true })
        }
        val payload = archive("ignored.log" to ByteArray(9), "valid.bin" to ByteArray(2))
        StagedRommData.create(root.toPath()).use { stage ->
            org.junit.Assert.assertThrows(java.io.IOException::class.java) {
                stage.read(payload, 4096, 10, 4, 10, ".manifest", { it.endsWith(".bin") })
            }
        }
        StagedRommData.create(root.toPath()).use { stage ->
            stage.read(payload, 4096, 11, 4, 2, ".manifest", { it.endsWith(".bin") })
            assertEquals(setOf("valid.bin"), stage.members.keys)
        }
        assertEquals(setOf("a.bin", "b.bin"), root.list().orEmpty().toSet())
    }

    @Test fun cooperativeCancellationBeforePublicationLeavesExistingSaveUntouched() {
        val root = temporary.newFolder("cancel")
        val existing = root.put("card.mcd", "original", 1_000L)
        val payload = archive("card.mcd" to "new".toByteArray(), "other.bin" to ByteArray(100_000))
        var checks = 0
        org.junit.Assert.assertThrows(java.util.concurrent.CancellationException::class.java) {
            RommCoreData.unpack(payload, root, json) {
                if (++checks == 8) throw java.util.concurrent.CancellationException("test")
            }
        }
        assertEquals("original", existing.readText())
        assertEquals(setOf("card.mcd"), root.list().orEmpty().toSet())
    }


    @Test fun impossibleDestinationsAndOwnershipOverflowAreRejectedBeforeFirstMove() {
        val root = temporary.newFolder("preflight")
        val existing = root.put("card.mcd", "original", 1_000L)
        for (invalid in listOf("x".repeat(256), "界".repeat(86), List(66) { "d" }.joinToString("/"))) {
            org.junit.Assert.assertThrows(java.io.IOException::class.java) {
                RommCoreData.unpack(archive("card.mcd" to "new".toByteArray(), invalid to byteArrayOf(1)), root, json)
            }
            assertEquals("original", existing.readText())
        }
        val owned = (0 until RommCoreData.MAX_FILES).mapTo(hashSetOf()) { "owned-$it.bin" }
        org.junit.Assert.assertThrows(java.io.IOException::class.java) {
            RommCoreData.unpack(archive("card.mcd" to "new".toByteArray()), root, json, existingPaths = owned)
        }
        assertEquals("original", existing.readText())
        assertEquals(setOf("card.mcd"), root.list().orEmpty().toSet())
    }

    @Test fun uploadRejectsExpandedOversizeBeforeReadingSparsePayload() {
        val root = temporary.newFolder("oversized")
        val file = File(root, "large.bin")
        java.io.RandomAccessFile(file, "rw").use { it.setLength(256L * 1024 * 1024 + 1) }
        assertNull(RommCoreData.pack(root, setOf("large.bin"), json))
    }

}
