package com.ambient.tv.games

import java.io.File
import java.io.InterruptedIOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption.READ
import java.nio.file.attribute.BasicFileAttributes

/** Validate loadable ELF segments before a downloaded or existing core is selected. */
internal fun validateCoreElf(file: File, pageSize: Long, expectedAbi: String?, checkActive: () -> Unit = {}) {
    fun active() {
        checkActive()
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException("Core ELF validation interrupted")
    }
    active()
    require(pageSize > 0 && (pageSize and (pageSize - 1)) == 0L)
    fun invalid(message: String): Nothing = throw GameCoreIncompatibleException(message)
    val path = file.toPath()
    fun stat(): BasicFileAttributes = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS).also {
        if (!it.isRegularFile) invalid("Core ELF is not a regular file")
    }
    val before = stat()
    FileChannel.open(path, READ, NOFOLLOW_LINKS).use { elf ->
        val length = elf.size()
        if (length != before.size()) invalid("Core ELF changed before validation")
        fun readFully(buffer: ByteBuffer, offset: Long) {
            var position = offset
            while (buffer.hasRemaining()) {
                active()
                val count = elf.read(buffer, position)
                active()
                if (count <= 0) invalid("Incomplete ELF header")
                position += count
            }
        }
        if (length < 16) invalid("Truncated ELF identification")
        val ident = ByteArray(64)
        readFully(ByteBuffer.wrap(ident, 0, 16), 0)
        if (ident[0] != 0x7f.toByte() || ident[1] != 'E'.code.toByte() ||
            ident[2] != 'L'.code.toByte() || ident[3] != 'F'.code.toByte()) invalid("Not an ELF library")
        if (ident[4].toInt() !in 1..2 || ident[5].toInt() !in 1..2 || ident[6].toInt() != 1)
            invalid("Invalid ELF identification")
        val is64 = ident[4].toInt() == 2
        val order = if (ident[5].toInt() == 1) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN
        val headerSize = if (is64) 64 else 52
        if (length < headerSize) invalid("Truncated ELF header")
        readFully(ByteBuffer.wrap(ident, 16, headerSize - 16), 16)
        val header = ByteBuffer.wrap(ident).order(order)
        fun ByteBuffer.ushort(at: Int): Long = getShort(at).toLong() and 0xffffL
        fun ByteBuffer.word(at: Int): Long = if (is64) getLong(at) else getInt(at).toLong() and 0xffffffffL
        if (header.ushort(0x10) != 3L) invalid("ELF is not a shared library")
        val expected = when (expectedAbi) {
            "arm64-v8a" -> 183L to true
            "armeabi-v7a" -> 40L to false
            "x86_64" -> 62L to true
            "x86" -> 3L to false
            null -> null
            else -> invalid("Unsupported core ABI: $expectedAbi")
        }
        if (expected != null && (header.ushort(0x12) != expected.first || is64 != expected.second || order != ByteOrder.LITTLE_ENDIAN))
            invalid("Core ELF architecture does not match $expectedAbi")
        val phOffset = header.word(if (is64) 0x20 else 0x1c)
        val phEntrySize = header.ushort(if (is64) 0x36 else 0x2a)
        val phCount = header.ushort(if (is64) 0x38 else 0x2c)
        val prefixSize = if (is64) 56 else 32
        if (phCount == 0L || phCount == 0xffffL || phEntrySize < prefixSize ||
            phOffset < headerSize || phOffset > length || phCount * phEntrySize > length - phOffset)
            invalid("Invalid ELF program headers")
        val stride = phEntrySize.toInt()
        // Batch ordinary contiguous headers in one positional read. For very large
        // declared strides, read only the fixed prefix rather than arbitrary padding.
        val batchCapacity = minOf(phCount.toInt(), if (stride <= 256) 16384 / stride else 1)
        val ph = ByteBuffer.allocate((batchCapacity - 1) * stride + prefixSize).order(order)
        // PT_LOAD's end is rounded up to a device page by the loader. The widened
        // Kotlin Long must not hide an ELF32 address wrap (nor a rounded ELF64 overflow).
        val maxPageEnd = (if (is64) Long.MAX_VALUE else 0xffff_ffffL) and -pageSize
        var foundLoad = false
        var index = 0L
        while (index < phCount) {
            val count = minOf(batchCapacity.toLong(), phCount - index).toInt()
            ph.clear()
            ph.limit((count - 1) * stride + prefixSize)
            readFully(ph, phOffset + index * phEntrySize)
            ph.flip()
            index += count
            for (entry in 0 until count) {
                active()
                val base = entry * stride
                if (ph.getInt(base) != 1) continue // PT_LOAD
                val offset = ph.word(base + if (is64) 0x08 else 0x04)
                val vaddr = ph.word(base + if (is64) 0x10 else 0x08)
                val filesz = ph.word(base + if (is64) 0x20 else 0x10)
                val memsz = ph.word(base + if (is64) 0x28 else 0x14)
                val align = ph.word(base + if (is64) 0x30 else 0x1c)
                if (align < pageSize || (align and (align - 1)) != 0L)
                    invalid("Core has invalid alignment $align for device pages of $pageSize bytes")
                if (offset < 0 || offset > length || filesz < 0 || filesz > length - offset ||
                    memsz < filesz || vaddr < 0 || vaddr > maxPageEnd || memsz > maxPageEnd - vaddr)
                    invalid("Invalid ELF load segment bounds")
                if ((offset and (align - 1)) != (vaddr and (align - 1)))
                    invalid("ELF load segment offset and address are not congruent")
                // Zero-sized entries may accompany a real load segment, but do
                // not establish a loadable image on their own.
                foundLoad = foundLoad || memsz > 0
            }
        }
        active()
        if (elf.size() != length) invalid("Core ELF changed during validation")
        if (!foundLoad) invalid("ELF has no loadable segments")
    }
    active()
    val after = stat()
    if (before.size() != after.size() || before.lastModifiedTime() != after.lastModifiedTime() ||
        (before.fileKey() != null && before.fileKey() != after.fileKey()))
        invalid("Core ELF changed during validation")
}
