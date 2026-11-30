package com.ambient.tv.games

import java.io.InterruptedIOException
import java.io.OutputStream
import java.util.zip.CRC32

/** A decoder must fit both its declared entry size and the remaining archive budget. */
internal class GameArchiveExtractionBudget(private val maximum: Long) {
    private var total = 0L
    private var entrySize = 0L
    private var expectedSize = -1L
    private var expectedCrc: Long? = null
    private var name: String? = null
    private val digest = CRC32()
    private var failedWrite = false

    init { require(maximum > 0L) }

    fun beginEntry(name: String, size: Long, crc: Long?) {
        check(this.name == null)
        checkInterrupted()
        if (size < -1L || size > maximum - total)
            throw GameArchiveException("Invalid or oversized archive entry: $name")
        if (crc != null && crc !in 0L..0xffffffffL)
            throw GameArchiveException("Invalid archive entry checksum: $name")
        this.name = name
        entrySize = 0L
        expectedSize = size
        expectedCrc = crc
        digest.reset()
    }

    private fun checkInterrupted() {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
    }

    private fun checkWrite(length: Int) {
        check(name != null)
        checkWriteState()
        checkInterrupted()
        if (length < 0 || length.toLong() > maximum - total ||
            (expectedSize >= 0L && length.toLong() > expectedSize - entrySize))
            throw GameArchiveException("Archive entry exceeds declared size or budget: $name")
    }

    private fun checkWriteState() {
        if (failedWrite) throw GameArchiveException("Archive output write failed: $name")
    }

    // A throwing stream may have emitted a partial write. Never reuse its accounting.
    // Leave the entry poisoned on any write failure or cancellation after output was touched.
    private inline fun commitWrite(write: () -> Unit) {
        failedWrite = true
        write()
        checkInterrupted()
        failedWrite = false
    }

    fun write(output: OutputStream, bytes: ByteArray, offset: Int, length: Int) {
        require(offset >= 0 && length >= 0 && offset <= bytes.size - length)
        checkWrite(length)
        commitWrite {
            output.write(bytes, offset, length)
            if (expectedCrc != null) digest.update(bytes, offset, length)
            entrySize += length
            total += length
        }
        checkInterrupted()
    }

    fun writeByte(output: OutputStream, value: Int) {
        checkWrite(1)
        commitWrite {
            output.write(value)
            if (expectedCrc != null) digest.update(value)
            entrySize++
            total++
        }
        checkInterrupted()
    }

    fun finishEntry() {
        check(name != null)
        checkWriteState()
        checkInterrupted()
        if (expectedSize >= 0L && entrySize != expectedSize)
            throw GameArchiveException("Incorrect extracted size: $name")
        if (expectedCrc != null && digest.value != expectedCrc)
            throw GameArchiveException("Archive checksum mismatch: $name")
        name = null
    }
}
