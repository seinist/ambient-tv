package com.ambient.tv.games

import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class GameCoreVerifiedDownloadTest {
    private val data = ByteArray(600_000) { (it % 251).toByte() }
    private val hash = MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }

    @Test fun exactSignedBytesAndMonotonicProgress() {
        val out = ByteArrayOutputStream()
        val progress = mutableListOf<Float>()
        copyVerifiedCoreArchive(data.inputStream(), out, hash, data.size.toLong(), { progress.add(it) })
        assertArrayEquals(data, out.toByteArray())
        assertEquals(1f, progress.last(), 0f)
        assertTrue(progress.zipWithNext().all { it.first < it.second })
    }

    @Test fun signedSizeAndDigestAreMandatory() {
        fun failure(size: Long, sha: String = hash) = runCatching {
            copyVerifiedCoreArchive(data.inputStream(), ByteArrayOutputStream(), sha, size, {})
        }.exceptionOrNull()
        assertTrue(failure(data.size.toLong() - 1) is GameCoreSignatureException)
        assertTrue(failure(data.size.toLong() + 1) is GameCoreSignatureException)
        assertTrue(failure(data.size.toLong(), "0".repeat(64)) is GameCoreSignatureException)
    }

    @Test fun invalidSignedIntegrityDoesNotTouchStreamsOrProgress() {
        val untouched = object : java.io.InputStream() {
            override fun read(): Int = error("Unexpected read")
            override fun read(b: ByteArray, off: Int, len: Int): Int = error("Unexpected bulk read")
        }
        val output = object : java.io.OutputStream() {
            override fun write(b: Int) = error("Unexpected write")
        }
        for (sha in listOf("", hash.dropLast(1), hash + "0", "g".repeat(64),
            "０".repeat(64), "a".repeat(63) + "\n")) {
            assertThrows(GameCoreSignatureException::class.java) {
                copyVerifiedCoreArchive(untouched, output, sha, 1, { error("Unexpected progress") })
            }
        }
        for (size in listOf(Long.MIN_VALUE, -1L, 0L)) {
            assertThrows(GameCoreSignatureException::class.java) {
                copyVerifiedCoreArchive(untouched, output, hash, size, { error("Unexpected progress") })
            }
        }
    }

    @Test fun cancellationStopsBeforeWritingNextChunk() {
        val out = ByteArrayOutputStream()
        var checks = 0
        assertTrue(runCatching {
            copyVerifiedCoreArchive(data.inputStream(), out, hash, data.size.toLong(), {}, {
                if (++checks == 4) throw CancellationException()
            })
        }.exceptionOrNull() is CancellationException)
        assertEquals(256 * 1024, out.size())
    }
    @Test fun cancellationDuringWriteSuppressesProgress() {
        var cancelled = false
        var progress = 0
        val out = object : ByteArrayOutputStream() {
            override fun write(b: ByteArray, off: Int, len: Int) {
                super.write(b, off, len)
                cancelled = true
            }
        }
        assertThrows(CancellationException::class.java) {
            copyVerifiedCoreArchive(data.inputStream(), out, hash, data.size.toLong(), { progress++ }, {
                if (cancelled) throw CancellationException()
            })
        }
        assertEquals(256 * 1024, out.size())
        assertEquals(0, progress)
        val untouched = ByteArrayOutputStream()
        assertThrows(CancellationException::class.java) {
            copyVerifiedCoreArchive(data.inputStream(), untouched, hash, data.size.toLong(), { progress++ }, {
                throw CancellationException()
            })
        }
        assertEquals(0, untouched.size())
        assertEquals(0, progress)
    }

    @Test fun invalidReadsFailWithoutWritingOrSpinning() {
        for (invalid in listOf(0, -2, Int.MAX_VALUE)) {
            var reads = 0
            val input = object : java.io.InputStream() {
                override fun read(): Int = error("Expected bounded bulk read")
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    check(++reads == 1) { "Invalid read was retried" }
                    return invalid
                }
            }
            val out = ByteArrayOutputStream()
            assertThrows(GameCoreSignatureException::class.java) {
                copyVerifiedCoreArchive(input, out, hash, data.size.toLong(), {})
            }
            assertEquals(1, reads)
            assertEquals(0, out.size())
        }
    }

    @Test fun tinyAndShortReadsRespectSignedBoundary() {
        for (size in listOf(1, 7, 255, 262143, 262144, 262145)) {
            val bytes = data.copyOf(size)
            val sha = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            for (extra in listOf(false, true)) {
                val source = if (extra) bytes + byteArrayOf(1) else bytes
                var offset = 0
                val input = object : java.io.InputStream() {
                    override fun read(): Int = error("Expected bounded bulk read")
                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        assertTrue(len in 1..minOf(size, 256 * 1024))
                        assertTrue(len <= size - offset + 1)
                        if (offset >= source.size) return -1
                        val n = minOf(len, 257, source.size - offset)
                        source.copyInto(b, off, offset, offset + n)
                        offset += n
                        return n
                    }
                }
                val out = ByteArrayOutputStream()
                if (extra) {
                    assertThrows(GameCoreSignatureException::class.java) {
                        copyVerifiedCoreArchive(input, out, sha, size.toLong(), {})
                    }
                    assertTrue(out.size() <= size)
                } else {
                    copyVerifiedCoreArchive(input, out, sha.uppercase(), size.toLong(), {})
                    assertArrayEquals(bytes, out.toByteArray())
                }
            }
        }
    }

}
