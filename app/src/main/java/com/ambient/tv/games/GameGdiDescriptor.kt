package com.ambient.tv.games

import com.ambient.tv.data.files.SeekableMedia
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.ByteBuffer

private val gdiTrackPattern = Regex("""^\s*\d+\s+\d+\s+\d+\s+\d+\s+("[^"]+"|\S+)\s+\d+\s*$""")

private fun gdiTrackName(line: String): String? =
    gdiTrackPattern.matchEntire(line.trim())?.groupValues?.get(1)?.trim('"')?.takeIf(String::isNotBlank)

/** Retain the historical permissive helper for callers that only need names. */
internal fun legacyGdiTrackNames(text: String): List<String> =
    text.lineSequence().drop(1).mapNotNull(::gdiTrackName).toList()

/** Reject incomplete track tables in one bounded pass, using one compiled pattern. */
internal fun parseGdiTrackNames(text: String, maxTracks: Int = GameDiscCompanionTraversal.MAX_FILES): List<String> {
    if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
    val lines = text.lineSequence().iterator()
    val count = if (lines.hasNext()) lines.next().trim().toIntOrNull() else null
    if (count == null || count !in 1..minOf(maxTracks, GameDiscCompanionTraversal.MAX_FILES))
        throw IOException("Invalid GDI track count")
    val tracks = ArrayList<String>(count)
    while (lines.hasNext()) {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
        val line = lines.next()
        if (line.isBlank()) continue
        if (tracks.size == count || '\u0000' in line) throw IOException("Malformed GDI track list")
        val token = gdiTrackPattern.matchEntire(line.trim())?.groupValues?.get(1)
            ?: throw IOException("Malformed GDI track list")
        val name = if (token.length >= 2 && token.startsWith('"') && token.endsWith('"'))
            token.substring(1, token.length - 1) else token
        if (name.isBlank() || '"' in name || name.any { it.code < 32 || it.code == 127 })
            throw IOException("Malformed GDI track filename")
        tracks.add(name)
    }
    if (tracks.size != count) throw IOException("Incomplete GDI track list")
    return tracks
}

/** Read the complete descriptor snapshot before mounting any native VFS handles. */
internal fun readDirectGdiNames(
    media: SeekableMedia, expectedSize: Long, descriptor: String, maxTracks: Int,
    checkActive: () -> Unit = {},
): List<String> {
    if (media.size != expectedSize || expectedSize !in 1L..GameDiscCompanionTraversal.MAX_DESCRIPTOR_BYTES.toLong())
        throw IOException("Invalid or changed GDI descriptor size")
    val bytes = ByteArray(expectedSize.toInt())
    val scratch = ByteArray(minOf(bytes.size, 8192))
    var position = 0
    while (position < bytes.size) {
        checkActive()
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
        val wanted = minOf(scratch.size, bytes.size - position)
        val count = media.read(position.toLong(), scratch, wanted)
        if (count !in 1..wanted) throw IOException("Incomplete GDI descriptor")
        scratch.copyInto(bytes, position, 0, count)
        position += count
    }
    checkActive()
    if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
    val text = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
    val tracks = parseGdiTrackNames(text, maxTracks)
    val names = listOf(descriptor) + tracks
    // Validate every name before the caller opens any native VFS handles.
    // The shared path graph also rejects malformed UTF-16 and overlong UTF-8 paths.
    val paths = GameArchivePathIndex()
    for (name in names) {
        checkActive()
        if ('/' in name || '\\' in name || paths.add(name) != name)
            throw IOException("Unsafe direct GDI filename: $name")
    }
    checkActive()
    if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
    if (media.size != expectedSize) throw IOException("Changed GDI descriptor size")
    return names
}
