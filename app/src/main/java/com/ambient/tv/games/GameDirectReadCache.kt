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
    private class Key(val owner: Any, val offset: Long) {
        override fun equals(other: Any?): Boolean = other is Key && owner === other.owner && offset == other.offset
        override fun hashCode(): Int = 31 * System.identityHashCode(owner) + offset.hashCode()
    }
    private class Block(val bytes: ByteArray, var length: Int = 0)
    private val blocks = LinkedHashMap<Key, Block>(maxBlocks + 1, .75f, true)
    // Free blocks have no owner and no readable bytes. Active + recycled never exceeds maxBlocks.
    private val recycled = ArrayDeque<Block>()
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
            val block = blocks[key] ?: try {
                load(media, size, start).also { blocks[key] = it }
            } catch (error: Throwable) {
                // A failed backend read can precede a reconnect. Never combine surviving
                // cached blocks of this track with a later retry. Other tracks follow normal LRU eviction.
                discardOwner(owner, recycle = true)
                throw error
            }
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
        } else recycled.removeFirstOrNull() ?: Block(ByteArray(blockBytes))
        block.length = 0
        try {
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
        } catch (error: Throwable) {
            block.length = 0
            recycled.addLast(block)
            throw error
        }
    }

    private fun discardOwner(owner: Any, recycle: Boolean) {
        val iterator = blocks.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (entry.key.owner === owner) {
                val block = entry.value
                iterator.remove()
                if (recycle) {
                    block.length = 0
                    recycled.addLast(block)
                }
            }
        }
    }

    @Synchronized
    fun release(owner: Any) {
        discardOwner(owner, recycle = false)
        if (blocks.isEmpty()) {
            recycled.clear()
            scratch = null
        }
    }
}
