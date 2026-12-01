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

    @Test fun preservesEndianAndExtendedProgramHeaderStride() {
        for (is64 in listOf(false, true)) for (little in listOf(false, true)) {
            val header = if (is64) 64 else 52
            val stride = if (is64) 64 else 40
            val buffer = ByteBuffer.allocate(512).order(if (little) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN)
            buffer.put(byteArrayOf(127, 69, 76, 70, if (is64) 2 else 1, if (little) 1 else 2, 1))
            buffer.putShort(16, 3)
            buffer.putShort(18, if (is64) 183 else 40)
            if (is64) {
                buffer.putLong(32, header.toLong())
                buffer.putShort(54, stride.toShort())
                buffer.putShort(56, 2)
            } else {
                buffer.putInt(28, header)
                buffer.putShort(42, stride.toShort())
                buffer.putShort(44, 2)
            }
            buffer.putInt(header, 2) // Ignore non-PT_LOAD.
            val segment = header + stride
            buffer.putInt(segment, 1)
            if (is64) {
                buffer.putLong(segment + 32, 128)
                buffer.putLong(segment + 40, 128)
                buffer.putLong(segment + 48, 16384)
            } else {
                buffer.putInt(segment + 16, 128)
                buffer.putInt(segment + 20, 128)
                buffer.putInt(segment + 28, 16384)
            }
            verify(buffer.array(), null, true)
            verify(buffer.array(), if (is64) "arm64-v8a" else "armeabi-v7a", little)
            if (is64) buffer.putLong(segment + 8, 1) else buffer.putInt(segment + 4, 1)
            verify(buffer.array(), null, false)
        }
    }

    @Test fun rejectsTruncatedAndOutOfBoundsHeaders() {
        verify(fixture(true).copyOf(32), "arm64-v8a", false)
        verify(fixture(true) { it.putLong(32, Long.MAX_VALUE) }, "arm64-v8a", false)
    }

    @Test fun rejectsEmptyLoadImagesAndExtendedCounts() {
        for (is64 in listOf(false, true)) {
            val abi = if (is64) "arm64-v8a" else "armeabi-v7a"
            val empty = fixture(is64) {
                if (is64) { it.putLong(96, 0); it.putLong(104, 0) }
                else { it.putInt(68, 0); it.putInt(72, 0) }
            }
            verify(empty, abi, false)
            // Pure BSS with a valid in-file offset is not an empty image.
            verify(fixture(is64) {
                if (is64) it.putLong(96, 0) else it.putInt(68, 0)
            }, abi, true)
            verify(fixture(is64) {
                if (is64) {
                    it.putLong(72, 16384); it.putLong(96, 0)
                } else {
                    it.putInt(56, 16384); it.putInt(68, 0)
                }
            }, abi, false)
            // A complete, large enough program-header table cannot make
            // PN_XNUM a normal count. Section-header decoding is unsupported.
            val extended = fixture(is64).copyOf(64 + 56 * 65535)
            ByteBuffer.wrap(extended).order(ByteOrder.LITTLE_ENDIAN)
                .putShort(if (is64) 56 else 44, (-1).toShort())
            verify(extended, abi, false)
        }
    }

    @Test fun rejectsAddressWrapAndPageRoundedEndOverflowForAllAndroidAbis() {
        for (page in listOf(4096L, 16384L)) {
            for ((abi, machine) in listOf("armeabi-v7a" to 40, "x86" to 3)) {
                val maxEnd = 0xffff_ffffL and -page
                fun segment(vaddr: Long, memsz: Long) = fixture(false) {
                    it.putShort(18, machine.toShort())
                    it.putInt(60, vaddr.toInt())
                    it.putInt(68, 0)
                    it.putInt(72, memsz.toInt())
                }
                // The address is aligned for the ELF's 16 KiB PT_LOAD alignment.
                val start = maxEnd and -16384L
                verify(segment(start - 16384, maxEnd - start + 16384), abi, true, page)
                verify(segment(start, maxEnd - start + 1), abi, false, page)
                verify(segment(start, 0xffff_ffffL), abi, false, page)
                verify(fixture(false) { it.putShort(18, machine.toShort()) }, abi, true, page)
            }
            for ((abi, machine) in listOf("arm64-v8a" to 183, "x86_64" to 62)) {
                val maxEnd = Long.MAX_VALUE and -page
                val start = (maxEnd and -16384L) - 16384L
                fun segment(memsz: Long) = fixture(true) {
                    it.putShort(18, machine.toShort())
                    it.putLong(80, start)
                    it.putLong(96, 0)
                    it.putLong(104, memsz)
                }
                verify(segment(maxEnd - start), abi, true, page)
                verify(segment(maxEnd - start + 1), abi, false, page)
                verify(fixture(true) { it.putShort(18, machine.toShort()) }, abi, true, page)
            }
        }
    }

    private fun table(is64: Boolean, stride: Int, count: Int, order: ByteOrder): ByteArray {
        val header = if (is64) 64 else 52
        val buffer = ByteBuffer.allocate(maxOf(128, header + stride * count)).order(order)
        buffer.put(fixture(is64).copyOf(header))
        buffer.put(5, if (order == ByteOrder.LITTLE_ENDIAN) 1 else 2)
        buffer.putShort(16, 3)
        buffer.putShort(18, if (is64) 183 else 40)
        if (is64) {
            buffer.putLong(32, header.toLong())
            buffer.putShort(54, stride.toShort())
            buffer.putShort(56, count.toShort())
        } else {
            buffer.putInt(28, header)
            buffer.putShort(42, stride.toShort())
            buffer.putShort(44, count.toShort())
        }
        val last = header + stride * (count - 1)
        buffer.putInt(last, 1)
        if (is64) {
            buffer.putLong(last + 32, 128)
            buffer.putLong(last + 40, 128)
            buffer.putLong(last + 48, 16384)
        } else {
            buffer.putInt(last + 16, 128)
            buffer.putInt(last + 20, 128)
            buffer.putInt(last + 28, 16384)
        }
        return buffer.array()
    }

    @Test fun batchedHeadersPreserveBothEndianModesAndExtendedStrides() {
        for (is64 in listOf(false, true)) for (order in listOf(ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN)) {
            val prefix = if (is64) 56 else 32
            for (stride in listOf(prefix, prefix + 7, 256, 257, 4096, 65535)) {
                val batch = if (stride <= 256) 16384 / stride else 1
                for (count in setOf(1, batch, batch + 1, batch * 2 + 3)) {
                    val bytes = table(is64, stride, count, order)
                    verify(bytes, null, true)
                    val header = if (is64) 64 else 52
                    val last = header + stride * (count - 1)
                    // Add an early valid load, then make the final load invalid. A
                    // successful first header cannot short-circuit later batches.
                    if (count > 1) bytes.copyInto(bytes, header, last, last + prefix)
                    val corrupt = ByteBuffer.wrap(bytes).order(order)
                    if (is64) corrupt.putLong(last + 48, 4096) else corrupt.putInt(last + 28, 4096)
                    verify(bytes, null, false)
                }
            }
        }
    }

    @Test fun cancellationAndObservedFileMutationsRejectBeforeSuccessfulValidation() {
        val root = java.nio.file.Files.createTempDirectory("elf-snapshot").toFile()
        val file = File(root, "core.so")
        val bytes = table(true, 56, 600, ByteOrder.LITTLE_ENDIAN)
        try {
            file.writeBytes(bytes)
            var checks = 0
            validateCoreElf(file, 16384, "arm64-v8a") { checks++ }
            for (point in setOf(1, 2, 5, checks / 2, checks - 1, checks)) {
                var visited = 0
                val failure = java.util.concurrent.CancellationException("injected")
                check(runCatching {
                    validateCoreElf(file, 16384, "arm64-v8a") {
                        if (++visited == point) throw failure
                    }
                }.exceptionOrNull() === failure)
            }
            for (kind in 0..2) {
                file.writeBytes(bytes)
                var visited = 0
                val result = runCatching {
                    validateCoreElf(file, 16384, "arm64-v8a") {
                        if (++visited == checks) when (kind) {
                            0 -> file.appendBytes(byteArrayOf(0))
                            1 -> check(file.setLastModified(file.lastModified() - 10000))
                            else -> {
                                val replacement = File(root, "replacement").apply { writeBytes(bytes) }
                                check(replacement.setLastModified(file.lastModified()))
                                java.nio.file.Files.move(replacement.toPath(), file.toPath(),
                                    java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                            }
                        }
                    }
                }
                check(result.exceptionOrNull() is GameCoreIncompatibleException)
            }
            file.writeBytes(bytes)
            val alias = File(root, "alias.so")
            java.nio.file.Files.createSymbolicLink(alias.toPath(), file.toPath())
            check(runCatching { validateCoreElf(alias, 16384, "arm64-v8a") }.exceptionOrNull() is GameCoreIncompatibleException)
            check(runCatching { validateCoreElf(root, 16384, "arm64-v8a") }.exceptionOrNull() is GameCoreIncompatibleException)
            Thread.currentThread().interrupt()
            try {
                check(runCatching { validateCoreElf(file, 16384, "arm64-v8a") }.exceptionOrNull() is java.io.InterruptedIOException)
                check(Thread.currentThread().isInterrupted)
            } finally { Thread.interrupted() }
        } finally { root.deleteRecursively() }
    }
}
