package com.ambient.tv.games

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** Stage a raw library without reading or writing beyond the permitted size (except an EOF probe). */
internal fun copyRawCoreBinary(
    input: InputStream,
    output: OutputStream,
    maxBytes: Long,
    checkActive: () -> Unit = {},
) {
    checkActive()
    require(maxBytes > 0)
    val buffer = ByteArray(minOf(64L * 1024, maxBytes).toInt())
    var written = 0L
    while (true) {
        checkActive()
        val requested = if (written == maxBytes) 1 else minOf(buffer.size.toLong(), maxBytes - written).toInt()
        val count = input.read(buffer, 0, requested)
        checkActive()
        if (count == -1) break
        if (count !in 1..requested) throw IOException("Invalid or stalled core binary read")
        if (written == maxBytes) throw GameCoreIncompatibleException("Core binary exceeds size limit")
        output.write(buffer, 0, count)
        written += count
        checkActive()
    }
    checkActive()
    if (written == 0L) throw GameCoreIncompatibleException("Empty core binary")
}
