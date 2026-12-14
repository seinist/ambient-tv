package com.ambient.tv.games

import com.ambient.tv.data.files.SeekableMedia
import java.io.Closeable
import java.io.IOException

/** One file's immutable advertised size and identity in the shared mount cache. */
internal class GameReadWindows(
    private val media: SeekableMedia,
    private val cache: GameDirectReadCache,
) : Closeable {
    constructor(media: SeekableMedia, blockBytes: Int = 256 * 1024, maxBlocks: Int = 4) :
        this(media, GameDirectReadCache(blockBytes, maxBlocks))

    val size: Long = media.size.also { require(it >= 0L) }
    private val owner = Any()
    private var closed = false

    @Synchronized
    fun read(offset: Long, into: ByteArray, requested: Int): Int {
        if (closed) throw IOException("ROM read window closed")
        return cache.read(owner, media, size, offset, into, requested)
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        cache.release(owner)
    }
}
