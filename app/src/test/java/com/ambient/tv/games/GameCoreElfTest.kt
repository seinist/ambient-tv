package com.ambient.tv.games

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class GameCoreElfTest {
    private fun fixture(is64: Boolean, change: (ByteBuffer) -> Unit = {}): ByteArray =
        ByteBuffer.allocate(256).order(ByteOrder.LITTLE_ENDIAN).run {
            put(byteArrayOf(127, 69, 76, 70, if (is64) 2 else 1, 1, 1))
            putShort(16, 3)
            putShort(18, if (is64) 183 else 40)
            if (is64) {
                putLong(32, 64); putShort(54, 56); putShort(56, 1); putInt(64, 1)
                putLong(96, 128); putLong(104, 128); putLong(112, 16384)
            } else {
                putInt(28, 52); putShort(42, 32); putShort(44, 1); putInt(52, 1)
                putInt(68, 128); putInt(72, 128); putInt(80, 16384)
            }
            change(this)
            array()
        }

    private fun verify(bytes: ByteArray, abi: String?, accepted: Boolean, page: Long = 16384) {
        val file = File.createTempFile("elf-audit-", ".so")
        try {
            file.writeBytes(bytes)
            val result = runCatching { GameCoreManager.checkElf(file, page, abi) }
            if (accepted) result.getOrThrow()
            else assertTrue(result.exceptionOrNull() is GameCoreIncompatibleException)
        } finally { file.delete() }
    }

    @Test fun validatesAbiAndPageSize() {
        verify(fixture(true), "arm64-v8a", true)
        verify(fixture(false), "armeabi-v7a", true)
        verify(fixture(true), "armeabi-v7a", false)
        verify(fixture(false), "arm64-v8a", false)
        verify(fixture(true) { it.putLong(112, 4096) }, "arm64-v8a", false)
        verify(fixture(true) { it.putLong(112, 4096) }, "arm64-v8a", true, 4096)
    }

    @Test fun rejectsMalformedLoadSegments() {
        verify(fixture(true) { it.putLong(112, 24576) }, "arm64-v8a", false)
        verify(fixture(true) { it.putLong(80, 4096) }, "arm64-v8a", false)
        verify(fixture(true) { it.putLong(96, 257); it.putLong(104, 257) }, "arm64-v8a", false)
        verify(fixture(true) { it.putLong(104, 127) }, "arm64-v8a", false)
        verify(fixture(true) { it.putLong(72, -1) }, "arm64-v8a", false)
        verify(fixture(false) { it.putInt(60, 4096) }, "armeabi-v7a", false)
        verify(fixture(true) { it.putLong(104, Long.MAX_VALUE); it.putLong(80, 16384) }, "arm64-v8a", false)
        verify(fixture(true) { it.putInt(64, 2) }, "arm64-v8a", false)
    }

    @Test fun rejectsTruncatedAndOutOfBoundsHeaders() {
        verify(fixture(true).copyOf(32), "arm64-v8a", false)
        verify(fixture(true) { it.putLong(32, Long.MAX_VALUE) }, "arm64-v8a", false)
    }
}
