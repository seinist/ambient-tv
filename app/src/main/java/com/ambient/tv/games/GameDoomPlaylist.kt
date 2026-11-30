package com.ambient.tv.games

import com.ambient.tv.data.files.SeekableMedia
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import java.util.zip.ZipFile

private const val DOOM_MAX_ENTRIES = 32
private const val DOOM_MAX_LUMPS = 262_144
private val doomWadExtensions = setOf("wad", "iwad", "pwad")
private val doomPlaylistExtensions = doomWadExtensions + setOf("pk3", "zip", "deh", "bex")

internal class DoomPlaylistFormatException(message: String, cause: Throwable? = null) : IOException(message, cause)

private fun checkDoomPlaylistInterrupt() {
    if (Thread.currentThread().isInterrupted) throw InterruptedIOException("Doom playlist validation interrupted")
}

private fun doomPlaylistSize(size: Long): Int {
    if (size !in 1L..GameDiscCompanionTraversal.MAX_DESCRIPTOR_BYTES.toLong())
        throw DoomPlaylistFormatException("Invalid Doom playlist size")
    return size.toInt()
}

/** Scan the same raw UTF-8 bytes that the native core will receive, not decoded config text. */
internal fun readDoomPlaylistReferences(media: SeekableMedia): List<String> {
    checkDoomPlaylistInterrupt()
    val observed = media.size
    checkDoomPlaylistInterrupt()
    val size = doomPlaylistSize(observed)
    val bytes = ByteArray(size)
    val scratch = ByteArray(minOf(size, 8192))
    var position = 0
    while (position < size) {
        checkDoomPlaylistInterrupt()
        val wanted = minOf(scratch.size, size - position)
        val count = media.read(position.toLong(), scratch, wanted)
        checkDoomPlaylistInterrupt()
        if (count !in 1..wanted) throw IOException("Incomplete Doom playlist read")
        scratch.copyInto(bytes, position, 0, count)
        position += count
    }
    val observedSize = media.size
    checkDoomPlaylistInterrupt()
    if (observedSize != size.toLong()) throw IOException("Doom playlist changed while reading")
    val names = doomPlaylistReferences(bytes)
    checkDoomPlaylistInterrupt()
    return names
}

/** The pinned PrBoom parser consumes a flat list of at most 32 entries. */
internal fun doomPlaylistReferences(file: File): List<String> {
    checkDoomPlaylistInterrupt()
    val observed = file.length()
    checkDoomPlaylistInterrupt()
    val size = doomPlaylistSize(observed)
    val bytes = ByteArray(size)
    java.io.DataInputStream(file.inputStream().buffered()).use { input ->
        checkDoomPlaylistInterrupt()
        input.readFully(bytes)
        checkDoomPlaylistInterrupt()
        val extra = input.read()
        checkDoomPlaylistInterrupt()
        if (extra != -1) throw IOException("Doom playlist changed while reading")
    }
    checkDoomPlaylistInterrupt()
    return doomPlaylistReferences(bytes)
}

internal fun doomPlaylistReferences(bytes: ByteArray): List<String> {
    // Match rfgets/strlen in the pinned core: LF delimits records, CR is only
    // allowed as a CRLF terminator. Reject truncated lines (including comments),
    // NUL and malformed UTF-8 rather than validating a different path from PrBoom.
    checkDoomPlaylistInterrupt()
    doomPlaylistSize(bytes.size.toLong())
    val text = try {
        Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
    } catch (error: java.nio.charset.CharacterCodingException) {
        throw DoomPlaylistFormatException("Invalid Doom playlist UTF-8", error)
    }
    checkDoomPlaylistInterrupt()
    val names = text.split('\n').map { line ->
        checkDoomPlaylistInterrupt()
        val raw = line.removeSuffix("\r")
        if (raw.any { it == '\u0000' || it == '\r' } ||
            raw.toByteArray(Charsets.UTF_8).size > 1024 || raw.startsWith('\uFEFF'))
            throw DoomPlaylistFormatException("Invalid Doom playlist line")
        raw.trim(' ', '\t')
    }.filter { it.isNotEmpty() && !it.startsWith('#') }
    if (names.size !in 1..DOOM_MAX_ENTRIES) throw DoomPlaylistFormatException("Doom playlists require 1 to 32 entries")
    for (name in names) {
        checkDoomPlaylistInterrupt()
        if (GameRomPreparer.safeRelativePath(name) != name || name.toByteArray(Charsets.UTF_8).size > 1024 ||
            name.substringAfterLast('.', "").lowercase(Locale.ROOT) !in doomPlaylistExtensions)
            throw DoomPlaylistFormatException("Unsupported Doom playlist entry: $name")
    }
    if (names.none { it.substringAfterLast('.', "").lowercase(Locale.ROOT) in doomWadExtensions })
        throw DoomPlaylistFormatException("Doom playlist requires a WAD entry")
    checkDoomPlaylistInterrupt()
    return names
}

/** Match PrBoom's IWAD / PWAD-with-PLAYPAL classification, with bounded directory reads. */
private fun doomPlaylistEntryIsBase(file: File): Boolean {
    checkDoomPlaylistInterrupt()
    if (!file.isFile || file.length() <= 0L) throw IOException("Missing Doom playlist entry: ${file.name}")
    val ext = file.extension.lowercase(Locale.ROOT)
    checkDoomPlaylistInterrupt()
    if (ext in setOf("deh", "bex")) return false
    RandomAccessFile(file, "r").use { input ->
        if (input.length() < 4) throw IOException("Truncated Doom playlist entry: ${file.name}")
        val magic = ByteArray(4).also(input::readFully)
        checkDoomPlaylistInterrupt()
        if (ext in setOf("pk3", "zip")) {
            if (!magic.contentEquals(byteArrayOf(0x50, 0x4b, 3, 4))) throw IOException("Invalid Doom archive add-on")
            ZipFile(file).use { zip ->
                checkDoomPlaylistInterrupt()
                if (zip.size() !in 1..16_384 || !zip.entries().asSequence().any {
                        checkDoomPlaylistInterrupt()
                        !it.isDirectory
                    }) throw IOException("Invalid Doom archive directory")
            }
            checkDoomPlaylistInterrupt()
            return false
        }
        val type = String(magic, Charsets.US_ASCII)
        if (type !in setOf("IWAD", "PWAD") || input.length() < 12) throw IOException("Invalid Doom WAD header")
        val count = Integer.reverseBytes(input.readInt())
        val offset = Integer.reverseBytes(input.readInt()).toLong()
        checkDoomPlaylistInterrupt()
        if (count !in 1..DOOM_MAX_LUMPS || offset < 12 || offset > input.length() ||
            count.toLong() * 16 > input.length() - offset) throw IOException("Invalid Doom WAD directory")
        input.seek(offset)
        val length = input.length()
        val block = ByteArray(minOf(count, 4096) * 16)
        val bounds = ByteBuffer.wrap(block).order(ByteOrder.LITTLE_ENDIAN)
        val playpal = "PLAYPAL".toByteArray(Charsets.US_ASCII)
        var base = type == "IWAD"
        var remaining = count
        while (remaining > 0) {
            checkDoomPlaylistInterrupt()
            val entries = minOf(remaining, block.size / 16)
            input.readFully(block, 0, entries * 16)
            checkDoomPlaylistInterrupt()
            for (index in 0 until entries) {
                val pos = index * 16
                val start = bounds.getInt(pos).toLong()
                val size = bounds.getInt(pos + 4).toLong()
                // Zero-length marker lumps can have no meaningful offset.
                if (size < 0 || (size > 0 && (start < 12 || start > length || size > length - start)))
                    throw IOException("Invalid Doom WAD lump bounds")
                if (!base && playpal.indices.all { block[pos + 8 + it] == playpal[it] }) base = true
            }
            remaining -= entries
        }
        checkDoomPlaylistInterrupt()
        return base
    }
}

internal fun requireDoomPlaylist(file: File) {
    checkDoomPlaylistInterrupt()
    val root = file.absoluteFile.parentFile?.canonicalFile ?: throw IOException("Missing Doom directory")
    var base = false
    // Validate shared WADs only once, without changing the original load order.
    for (name in doomPlaylistReferences(file).distinct()) {
        checkDoomPlaylistInterrupt()
        val entry = File(root, name)
        if (entry.canonicalFile != entry) throw IOException("Unsafe Doom playlist entry: $name")
        // Evaluate every entry even after finding the primary IWAD.
        if (doomPlaylistEntryIsBase(entry)) base = true
    }
    checkDoomPlaylistInterrupt()
    if (!base) throw IOException("Doom playlist requires an IWAD or PWAD with PLAYPAL")
}
