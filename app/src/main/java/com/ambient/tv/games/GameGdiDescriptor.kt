package com.ambient.tv.games

import com.ambient.tv.data.files.SeekableMedia
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.ByteBuffer
import java.util.Locale

/** Reject incomplete track tables consistently for direct and cached games. */
internal fun parseGdiTrackNames(text: String): List<String> {
    val tracks = GameRomPreparer.gdiFiles(text)
    val count = text.lineSequence().firstOrNull()?.trim()?.toIntOrNull()
    if (count != tracks.size || tracks.isEmpty() ||
        text.lineSequence().count { it.isNotBlank() } != tracks.size + 1)
        throw IOException("Malformed GDI track list")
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
    val tracks = parseGdiTrackNames(text)
    if (tracks.size > maxTracks) throw IOException("Too many direct GDI tracks")
    val names = listOf(descriptor) + tracks
    val seen = HashSet<String>()
    for (name in names) {
        if (GameRomPreparer.safeRelativePath(name) != name || '/' in name ||
            !seen.add(name.lowercase(Locale.ROOT)))
            throw IOException("Unsafe or colliding direct GDI filename: $name")
    }
    return names
}
