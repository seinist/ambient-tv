package com.ambient.tv.games

import java.io.File
import java.io.RandomAccessFile

/** Validate loadable ELF segments before a downloaded or existing core is selected. */
internal fun validateCoreElf(file: File, pageSize: Long, expectedAbi: String?) {
    require(pageSize > 0 && (pageSize and (pageSize - 1)) == 0L)
    fun invalid(message: String): Nothing = throw GameCoreIncompatibleException(message)
    RandomAccessFile(file, "r").use { elf ->
        val length = elf.length()
        if (length < 16) invalid("Truncated ELF identification")
        val ident = ByteArray(16).also(elf::readFully)
        if (ident[0] != 0x7f.toByte() || ident[1] != 'E'.code.toByte() ||
            ident[2] != 'L'.code.toByte() || ident[3] != 'F'.code.toByte()) invalid("Not an ELF library")
        if (ident[4].toInt() !in 1..2 || ident[5].toInt() !in 1..2 || ident[6].toInt() != 1)
            invalid("Invalid ELF identification")
        val is64 = ident[4].toInt() == 2
        val little = ident[5].toInt() == 1
        val headerSize = if (is64) 64L else 52L
        if (length < headerSize) invalid("Truncated ELF header")
        fun readUnsigned(at: Long, bytes: Int): Long {
            elf.seek(at)
            var value = 0L
            for (i in 0 until bytes) {
                val shift = 8 * if (little) i else bytes - 1 - i
                value = value or (elf.readUnsignedByte().toLong() shl shift)
            }
            return value
        }
        fun word(at: Long): Long = readUnsigned(at, if (is64) 8 else 4)
        if (readUnsigned(0x10, 2) != 3L) invalid("ELF is not a shared library")
        val expected = when (expectedAbi) {
            "arm64-v8a" -> 183L to true
            "armeabi-v7a" -> 40L to false
            "x86_64" -> 62L to true
            "x86" -> 3L to false
            null -> null
            else -> invalid("Unsupported core ABI: $expectedAbi")
        }
        if (expected != null && (readUnsigned(0x12, 2) != expected.first || is64 != expected.second || !little))
            invalid("Core ELF architecture does not match $expectedAbi")
        val phOffset = word(if (is64) 0x20 else 0x1c)
        val phEntrySize = readUnsigned(if (is64) 0x36 else 0x2a, 2)
        val phCount = readUnsigned(if (is64) 0x38 else 0x2c, 2)
        if (phCount == 0L || phEntrySize < (if (is64) 56 else 32) ||
            phOffset < headerSize || phOffset > length || phCount * phEntrySize > length - phOffset)
            invalid("Invalid ELF program headers")
        var foundLoad = false
        for (index in 0L until phCount) {
            val header = phOffset + index * phEntrySize
            if (readUnsigned(header, 4) != 1L) continue // PT_LOAD
            foundLoad = true
            val offset = word(header + if (is64) 0x08 else 0x04)
            val vaddr = word(header + if (is64) 0x10 else 0x08)
            val filesz = word(header + if (is64) 0x20 else 0x10)
            val memsz = word(header + if (is64) 0x28 else 0x14)
            val align = word(header + if (is64) 0x30 else 0x1c)
            if (align < pageSize || (align and (align - 1)) != 0L)
                invalid("Core has invalid alignment $align for device pages of $pageSize bytes")
            if (offset < 0 || offset > length || filesz < 0 || filesz > length - offset ||
                memsz < filesz || vaddr < 0 || memsz > Long.MAX_VALUE - vaddr)
                invalid("Invalid ELF load segment bounds")
            if ((offset and (align - 1)) != (vaddr and (align - 1)))
                invalid("ELF load segment offset and address are not congruent")
        }
        if (!foundLoad) invalid("ELF has no loadable segments")
    }
}
