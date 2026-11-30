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
}
