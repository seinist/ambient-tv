package com.ambient.tv.games

/** Check cancellation even when the decoder reports EOF or a malformed count. */
internal inline fun copyGameArchiveDecodedEntry(
    archiveName: String,
    buffer: ByteArray,
    read: (ByteArray) -> Int,
    write: (ByteArray, Int) -> Unit,
) {
    require(buffer.isNotEmpty())
    while (true) {
        val count = gameMediaIo { read(buffer) }
        if (count == -1) return
        if (count !in 1..buffer.size)
            throw GameArchiveException("$archiveName: invalid or stalled archive read")
        gameMediaIo { write(buffer, count) }
    }
}
