package com.ambient.tv.games

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Validate loadable ELF segments before a downloaded or existing core is selected. */
internal fun validateCoreElf(file: File, pageSize: Long, expectedAbi: String?) {
    require(pageSize > 0 && (pageSize and (pageSize - 1)) == 0L)
    fun invalid(message: String): Nothing = throw GameCoreIncompatibleException(message)
    RandomAccessFile(file, "r").use { elf ->
        val length = elf.length()
        if (length < 16) invalid("Truncated ELF identification")
        val ident = ByteArray(64)
        elf.readFully(ident, 0, 16)
        if (ident[0] != 0x7f.toByte() || ident[1] != 'E'.code.toByte() ||
            ident[2] != 'L'.code.toByte() || ident[3] != 'F'.code.toByte()) invalid("Not an ELF library")
        if (ident[4].toInt() !in 1..2 || ident[5].toInt() !in 1..2 || ident[6].toInt() != 1)
            invalid("Invalid ELF identification")
        val is64 = ident[4].toInt() == 2
        val order = if (ident[5].toInt() == 1) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN
        val headerSize = if (is64) 64 else 52
        if (length < headerSize) invalid("Truncated ELF header")
        elf.readFully(ident, 16, headerSize - 16)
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
        val phBytes = ByteArray(if (is64) 56 else 32)
        if (phCount == 0L || phCount == 0xffffL || phEntrySize < phBytes.size ||
            phOffset < headerSize || phOffset > length || phCount * phEntrySize > length - phOffset)
            invalid("Invalid ELF program headers")
        val ph = ByteBuffer.wrap(phBytes).order(order)
        // PT_LOAD's end is rounded up to a device page by the loader. The widened
        // Kotlin Long must not hide an ELF32 address wrap (nor a rounded ELF64 overflow).
        val maxPageEnd = (if (is64) Long.MAX_VALUE else 0xffff_ffffL) and -pageSize
        var foundLoad = false
        for (index in 0L until phCount) {
            // Read only the fixed ELF header prefix, honoring a larger declared entry stride.
            elf.seek(phOffset + index * phEntrySize)
            elf.readFully(phBytes)
            if (ph.getInt(0) != 1) continue // PT_LOAD
            val offset = ph.word(if (is64) 0x08 else 0x04)
            val vaddr = ph.word(if (is64) 0x10 else 0x08)
            val filesz = ph.word(if (is64) 0x20 else 0x10)
            val memsz = ph.word(if (is64) 0x28 else 0x14)
            val align = ph.word(if (is64) 0x30 else 0x1c)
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
        if (!foundLoad) invalid("ELF has no loadable segments")
    }
}
