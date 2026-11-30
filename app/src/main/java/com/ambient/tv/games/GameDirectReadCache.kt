package com.ambient.tv.games

import com.ambient.tv.data.files.SeekableMedia
import java.io.IOException
import java.io.InterruptedIOException
import java.util.LinkedHashMap

/** Shared, bounded LRU for all remote files in one direct ROM mount. */
internal class GameDirectReadCache(
    private val blockBytes: Int = 256 * 1024,
    private val maxBlocks: Int = 4,
) {
    init { require(blockBytes in 4096..(1024 * 1024) && maxBlocks in 1..16) }
    private data class Key(val owner: Any, val offset: Long)
    private class Block(val bytes: ByteArray, var length: Int = 0)
    private val blocks = LinkedHashMap<Key, Block>(maxBlocks + 1, .75f, true)
    private var scratch: ByteArray? = null

    private fun checkInterrupted() {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
    }

    @Synchronized
    fun read(owner: Any, media: SeekableMedia, size: Long, offset: Long, into: ByteArray, requested: Int): Int {
        require(size >= 0 && offset >= 0 && requested in 0..into.size)
        checkInterrupted()
        if (requested == 0 || offset >= size) return 0
        var done = 0
        val count = minOf(requested.toLong(), size - offset).toInt()
        while (done < count) {
            checkInterrupted()
            val at = offset + done
            val start = at - at % blockBytes
            val key = Key(owner, start)
            val block = blocks[key] ?: load(media, size, start).also { blocks[key] = it }
            val inside = (at - start).toInt()
            if (inside >= block.length) throw IOException("Unexpected end of ROM at byte $at")
            val part = minOf(count - done, block.length - inside)
            block.bytes.copyInto(into, done, inside, inside + part)
            done += part
        }
        checkInterrupted()
        return done
    }

    private fun load(media: SeekableMedia, size: Long, start: Long): Block {
        val block = if (blocks.size == maxBlocks) {
            val iterator = blocks.entries.iterator()
            val eldest = iterator.next().value
            iterator.remove()
            eldest
        } else Block(ByteArray(blockBytes))
        block.length = 0
        val expected = minOf(blockBytes.toLong(), size - start).toInt()
        var done = 0
        while (done < expected) {
            checkInterrupted()
            val remaining = expected - done
            val target = if (done == 0) block.bytes else scratch ?: ByteArray(blockBytes).also { scratch = it }
            val n = media.read(start + done, target, remaining)
            checkInterrupted()
            if (n <= 0) throw IOException("Unexpected end or stalled ROM read at byte ${start + done}")
            if (n > remaining) throw IOException("Invalid ROM read length: $n > $remaining")
            if (done != 0) target.copyInto(block.bytes, done, 0, n)
            done += n
        }
        checkInterrupted()
        block.length = done
        return block
    }

    @Synchronized
    fun release(owner: Any) {
        blocks.keys.removeAll { it.owner === owner }
        if (blocks.isEmpty()) scratch = null
    }
}
