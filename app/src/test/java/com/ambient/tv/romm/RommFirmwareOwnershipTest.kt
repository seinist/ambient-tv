package com.ambient.tv.romm

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.FileTime
import java.security.MessageDigest
import java.util.Locale
import org.junit.Assert.*
import org.junit.Test

class RommFirmwareOwnershipTest {
    @Test fun sharedNamesRequireOneConsistentChecksum() {
        val a = "a".repeat(32)
        val b = "b".repeat(32)
        for (i in 0 until 500) {
            val name = "bios$i.bin"
            val owner = mapOf(name to "4:100:$a")
            assertEquals(a, RommFirmwareOwnership.constraints(listOf(name to a.uppercase(Locale.ROOT)), listOf(owner))[name])
            assertEquals(a, RommFirmwareOwnership.constraints(listOf(name to null), listOf(owner))[name])
            assertEquals(a, RommFirmwareOwnership.constraints(listOf(name to a), listOf(owner, owner))[name])
            assertTrue(RommFirmwareOwnership.constraints(listOf("unrelated" to b), listOf(owner)).isEmpty())
            assertThrows(IOException::class.java) { RommFirmwareOwnership.constraints(listOf(name to b), listOf(owner)) }
            assertThrows(IOException::class.java) {
                RommFirmwareOwnership.constraints(listOf(name to null), listOf(owner, mapOf(name to "4:100:$b")))
            }
            assertThrows(IOException::class.java) {
                RommFirmwareOwnership.constraints(listOf(name.uppercase(Locale.ROOT) to a), listOf(owner))
            }
            assertThrows(IOException::class.java) {
                RommFirmwareOwnership.constraints(listOf(name to null), listOf(mapOf(name to "bad record")))
            }
        }
    }

    @Test fun atomicReplacementDuringHashIsNotAValidCacheHitEvenWithSameSizeAndDate() {
        val dir = Files.createTempDirectory("firmware-identity").toFile()
        fun md5(f: File) = MessageDigest.getInstance("MD5").digest(f.readBytes()).joinToString("") { "%02x".format(it) }
        try {
            val f = File(dir, "bios.bin")
            repeat(100) { i ->
                f.writeText("old%04d".format(i))
                val time = FileTime.fromMillis(1700000000000L)
                Files.setLastModifiedTime(f.toPath(), time)
                val digest = md5(f)
                val record = "${f.length()}:${f.lastModified()}:$digest"
                assertEquals(digest, RommFirmwareRecord.matchingDigest(f, record, 7, null, ::md5))
                assertEquals(digest, RommFirmwareRecord.matchingDigest(f, null, 7, digest.uppercase(), ::md5))
                assertNull(RommFirmwareRecord.matchingDigest(f, null, 8, digest, ::md5))
                assertNull(RommFirmwareRecord.matchingDigest(f, record, 7, null) {
                    val old = md5(it)
                    val replacement = File(dir, "stage").apply { writeText("new%04d".format(i)) }
                    Files.setLastModifiedTime(replacement.toPath(), time)
                    Files.move(replacement.toPath(), f.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                    old
                })
                assertNull(RommFirmwareRecord.matchingDigest(f, record, 7, null, ::md5))
                val symlink = File(dir, "symlink")
                Files.createSymbolicLink(symlink.toPath(), f.toPath())
                assertNull(RommFirmwareRecord.matchingDigest(symlink, null, 7, md5(f)) { error("followed symlink") })
                Files.delete(symlink.toPath())
            }
        } finally { dir.deleteRecursively() }
    }
}
