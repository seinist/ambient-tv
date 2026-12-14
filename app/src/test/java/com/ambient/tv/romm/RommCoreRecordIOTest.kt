package com.ambient.tv.romm

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.CancellationException

class RommCoreRecordIOTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun missingRecordIsDistinctFromCorruptOversizedOrLinkedRecord() {
        val root = temporary.newFolder()
        val file = File(root, "session.json")
        assertNull(readRommCoreRecord(file, 32))
        for (invalid in listOf(byteArrayOf(), byteArrayOf(0xc3.toByte(), 0x28), ByteArray(33))) {
            file.writeBytes(invalid)
            assertThrows(IOException::class.java) { readRommCoreRecord(file, 32) }
        }
        file.writeText("valid ä 🎮")
        assertEquals("valid ä 🎮", readRommCoreRecord(file, 32))
        val alias = File(root, "alias.json")
        Files.createSymbolicLink(alias.toPath(), file.toPath())
        assertThrows(IOException::class.java) { readRommCoreRecord(alias) }
        assertThrows(IOException::class.java) { writeRommCoreRecord(alias, "other".toByteArray()) }
        assertEquals("valid ä 🎮", file.readText())
        val missing = File(root, "missing-link")
        Files.createSymbolicLink(missing.toPath(), File(root, "not-present").toPath())
        assertThrows(IOException::class.java) { readRommCoreRecord(missing) }
    }

    @Test fun cancelledAtomicRecordWritePreservesOldBytesAndRemovesStage() {
        val root = temporary.newFolder()
        val file = File(root, "session.json")
        val previous = """{"old":1}"""
        writeRommCoreRecord(file, previous.toByteArray())
        var checks = 0
        assertThrows(CancellationException::class.java) {
            writeRommCoreRecord(file, ByteArray(100_000)) {
                if (++checks == 3) throw CancellationException("test")
            }
        }
        assertEquals(previous, readRommCoreRecord(file))
        assertEquals(setOf("session.json"), root.list().orEmpty().toSet())
        writeRommCoreRecord(file, """{"new":2}""".toByteArray())
        assertEquals("""{"new":2}""", readRommCoreRecord(file))
    }

    @Test fun onlyCanonicalSaveKeysCanSelectOwnershipFiles() {
        val key = "0123456789abcdef".repeat(2) + "01234567"
        assertEquals(key, rommCoreSaveKey(key))
        for (invalid in listOf("", "../session", key.uppercase(), key.dropLast(1), key + "a",
            key.dropLast(1) + "/", key.dropLast(1) + "\u0000")) {
            assertThrows(IOException::class.java) { rommCoreSaveKey(invalid) }
        }
    }
}
