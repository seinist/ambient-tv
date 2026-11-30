package com.ambient.tv.romm

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

/** Known-length assets go straight into the returned buffer, without a second full-size copy. */
internal fun readRommAssetBody(input: InputStream, declared: Long, expected: Long?, maxBytes: Long,
                               checkActive: () -> Unit): ByteArray {
    require(maxBytes in 0L..Int.MAX_VALUE.toLong())
    checkActive()
    val total = rommTransferLength(declared, expected, maxBytes)
    if (total == null) {
        val out = ByteArrayOutputStream()
        copyRommDownload(input, out, null, maxBytes, checkActive, {})
        checkActive()
        return out.toByteArray()
    }
    val result = ByteArray(total.toInt())
    var offset = 0
    while (offset < result.size) {
        checkActive()
        val requested = minOf(result.size - offset, 64 * 1024)
        val count = input.read(result, offset, requested)
        checkActive()
        if (count !in 1..requested) throw IOException("Incomplete or stalled asset read")
        offset += count
    }
    checkActive()
    if (input.read() != -1) throw IOException("Asset exceeds declared size")
    checkActive()
    return result
}
