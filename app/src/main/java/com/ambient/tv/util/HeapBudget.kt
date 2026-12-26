package com.ambient.tv.util

import java.io.IOException
import okhttp3.ResponseBody

/**
 * Limits derived from the Java heap of this process. Bitmaps and video buffers live in native
 * memory; what can exhaust the heap are large lists, texts and byte arrays. A 32-bit Google TV
 * has 192 MB, many TVs 256–512 MB. Limits keep the fixed values of large heaps and shrink
 * proportionally on small ones, so a huge library or file degrades (truncated list, cache miss,
 * error message) instead of ending in OutOfMemoryError.
 */
object HeapBudget {
    private const val KIB = 1024L
    private const val MIB = 1024L * 1024L

    val maxHeapBytes: Long get() = Runtime.getRuntime().maxMemory().takeIf { it in 1 until Long.MAX_VALUE } ?: 512 * MIB

    /** Small heaps: 32-bit devices and low-RAM TVs. */
    fun small(maxHeap: Long = maxHeapBytes): Boolean = maxHeap <= 256 * MIB

    /**
     * Titles of one library held in memory (about 4 KB each with their artwork URLs and texts,
     * plus the page being converted): 16k on a 192 MB heap, the former 50k from 600 MB on.
     */
    fun libraryItemLimit(maxHeap: Long = maxHeapBytes): Int = (maxHeap / (12 * KIB)).coerceIn(8_000, 50_000).toInt()

    /** All cached library lists together, about a sixth of the heap. */
    fun cachedLibraryItemBudget(maxHeap: Long = maxHeapBytes): Int = (maxHeap / (24 * KIB)).coerceIn(8_000, 120_000).toInt()

    /**
     * Saved display snapshots read back in one restore at start (UTF-8 bytes on disk). Decoded
     * they take several times that, in addition to raw UTF-16 strings and SQLite parts.
     * Reserve playback headroom: 4 MiB on a 192 MiB heap, 48 MiB on large devices.
     */
    fun restoredSnapshotBytes(maxHeap: Long = maxHeapBytes): Long =
        if (small(maxHeap)) (maxHeap / 48).coerceIn(MIB, 4 * MIB)
        else (maxHeap / 24).coerceIn(4 * MIB, 48 * MIB)

    /** One original image read for decoding (photo viewer, Files thumbnails). */
    fun imageReadLimit(maxHeap: Long = maxHeapBytes): Int = (maxHeap / 6).coerceIn(16 * MIB, 40 * MIB).toInt()

    /** Images decoded at the same time from full-size originals. */
    fun parallelImageReads(maxHeap: Long = maxHeapBytes): Int = if (small(maxHeap)) 1 else 3

    /** Text bodies of services whose size the server decides (guides, catalogues, playlists). */
    fun largeTextLimit(maxHeap: Long = maxHeapBytes): Long = (maxHeap / 12).coerceIn(8 * MIB, 32 * MIB)
}

/** A response or file exceeded the size the app reads into memory. */
class TooLargeException(what: String, limit: Long) : IOException("$what larger than ${limit / 1024} KB")

/**
 * Reads the body as text without holding more than [maxBytes]: a declared or actual larger body
 * fails with [TooLargeException] before it is buffered completely. Decodes like OkHttp's
 * [ResponseBody.string] (BOM, then the declared charset, then UTF-8).
 */
fun ResponseBody.boundedString(maxBytes: Long, what: String = "Response"): String = boundedBytes(maxBytes, what).let { bytes ->
    val bom = when {
        bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte() -> Charsets.UTF_8 to 3
        bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() -> Charsets.UTF_16BE to 2
        bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() -> Charsets.UTF_16LE to 2
        else -> null
    }
    val charset = bom?.first ?: runCatching { contentType()?.charset() }.getOrNull() ?: Charsets.UTF_8
    String(bytes, bom?.second ?: 0, bytes.size - (bom?.second ?: 0), charset)
}

fun ResponseBody.boundedBytes(maxBytes: Long, what: String = "Response"): ByteArray = use {
    require(maxBytes in 0..Int.MAX_VALUE.toLong())
    if (contentLength() > maxBytes) throw TooLargeException(what, maxBytes)
    val source = source()
    // request() buffers at most maxBytes + 1; true means the body is larger than allowed.
    if (source.request(maxBytes + 1)) throw TooLargeException(what, maxBytes)
    source.buffer.readByteArray()
}
