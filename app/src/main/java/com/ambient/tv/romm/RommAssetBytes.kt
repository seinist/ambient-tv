package com.ambient.tv.romm

import java.io.IOException
import java.io.InputStream

/** Exact bounded transfer: no geometric buffer growth and no success on short/partial responses. */
internal fun readRommAssetBytes(
    input: InputStream,
    declaredLength: Long,
    maxBytes: Long,
    checkActive: () -> Unit = {},
): ByteArray {
    require(maxBytes in 1..Int.MAX_VALUE.toLong())
    checkActive()
    if (declaredLength < -1 || declaredLength > maxBytes) throw IOException("Invalid asset length")
    // Small known-length assets can be read directly into their final array.
    // Keep chunked growth for large/untrusted lengths so a truncated response
    // cannot force a large up-front allocation solely through its header.
    if (declaredLength in 1L..(1024L * 1024)) {
        val result = ByteArray(declaredLength.toInt())
        var offset = 0
        while (offset < result.size) {
            checkActive()
            val requested = minOf(64 * 1024, result.size - offset)
            val count = input.read(result, offset, requested)
            checkActive()
            if (count == -1) throw IOException("Incomplete asset response")
            if (count !in 1..requested) throw IOException("Invalid asset stream read")
            offset += count
        }
        checkActive()
        val extra = input.read(ByteArray(1), 0, 1)
        checkActive()
        if (extra != -1) throw IOException("Asset exceeds declared length or size limit")
        return result
    }
    val limit = if (declaredLength >= 0) declaredLength else maxBytes
    val chunks = ArrayList<ByteArray>()
    var total = 0
    var eof = false
    while (total.toLong() < limit) {
        checkActive()
        val block = ByteArray(minOf(64L * 1024, limit - total).toInt())
        var offset = 0
        while (offset < block.size) {
            checkActive()
            val requested = block.size - offset
            val count = input.read(block, offset, requested)
            checkActive()
            if (count == -1) { eof = true; break }
            if (count !in 1..requested) throw IOException("Invalid asset stream read")
            offset += count
        }
        if (offset > 0) {
            chunks.add(if (offset == block.size) block else block.copyOf(offset))
            total += offset
        }
        if (eof) break
    }
    if (!eof) {
        checkActive()
        val extra = input.read(ByteArray(1), 0, 1)
        checkActive()
        if (extra != -1) throw IOException("Asset exceeds declared length or size limit")
    }
    if (declaredLength >= 0 && total.toLong() != declaredLength)
        throw IOException("Incomplete asset response")
    if (total == 0) throw IOException("Empty asset response")
    if (chunks.size == 1) return chunks.single().also { checkActive() }
    val result = ByteArray(total)
    var offset = 0
    for (block in chunks) {
        checkActive()
        block.copyInto(result, offset)
        offset += block.size
    }
    checkActive()
    return result
}
