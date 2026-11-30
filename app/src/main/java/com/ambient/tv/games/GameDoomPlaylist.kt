package com.ambient.tv.games

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.Locale
import java.util.zip.ZipFile

private const val DOOM_MAX_ENTRIES = 32
private const val DOOM_MAX_LUMPS = 262_144
private val doomPlaylistExtensions = setOf("wad", "iwad", "pwad", "pk3", "zip", "deh", "bex")

/** The pinned PrBoom parser consumes a flat list of at most 32 entries. */
internal fun doomPlaylistReferences(file: File): List<String> {
    if (file.length() !in 1L..GameDiscCompanionTraversal.MAX_DESCRIPTOR_BYTES.toLong())
        throw IOException("Invalid Doom playlist size")
    val names = file.readText().lineSequence().map { it.trim(' ', '\t', '\r', '\n') }
        .filter { it.isNotEmpty() && !it.startsWith('#') }.toList()
    if (names.size !in 1..DOOM_MAX_ENTRIES) throw IOException("Doom playlists require 1 to 32 entries")
    for (name in names) {
        if (GameRomPreparer.safeRelativePath(name) != name || name.toByteArray(Charsets.UTF_8).size > 1024 ||
            name.substringAfterLast('.', "").lowercase(Locale.ROOT) !in doomPlaylistExtensions)
            throw IOException("Unsupported Doom playlist entry: $name")
    }
    return names
}

/** Match PrBoom's IWAD / PWAD-with-PLAYPAL classification, with bounded directory reads. */
private fun doomPlaylistEntryIsBase(file: File): Boolean {
    if (!file.isFile || file.length() <= 0L) throw IOException("Missing Doom playlist entry: ${file.name}")
    val ext = file.extension.lowercase(Locale.ROOT)
    if (ext in setOf("deh", "bex")) return false
    RandomAccessFile(file, "r").use { input ->
        if (input.length() < 4) throw IOException("Truncated Doom playlist entry: ${file.name}")
        val magic = ByteArray(4).also(input::readFully)
        if (ext in setOf("pk3", "zip")) {
            if (!magic.contentEquals(byteArrayOf(0x50, 0x4b, 3, 4))) throw IOException("Invalid Doom archive add-on")
            ZipFile(file).use { zip ->
                if (zip.size() !in 1..16_384 || !zip.entries().asSequence().any { !it.isDirectory })
                    throw IOException("Invalid Doom archive directory")
            }
            return false
        }
        val type = String(magic, Charsets.US_ASCII)
        if (type !in setOf("IWAD", "PWAD") || input.length() < 12) throw IOException("Invalid Doom WAD header")
        val count = Integer.reverseBytes(input.readInt())
        val offset = Integer.reverseBytes(input.readInt()).toLong()
        if (count !in 1..DOOM_MAX_LUMPS || offset < 12 || offset > input.length() ||
            count.toLong() * 16 > input.length() - offset) throw IOException("Invalid Doom WAD directory")
        input.seek(offset)
        val record = ByteArray(16)
        var base = type == "IWAD"
        repeat(count) {
            if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
            input.readFully(record)
            val bounds = java.nio.ByteBuffer.wrap(record).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            val start = bounds.int.toLong()
            val size = bounds.int.toLong()
            // Zero-length marker lumps can have no meaningful offset.
            if (size < 0 || (size > 0 && (start < 12 || start > input.length() || size > input.length() - start)))
                throw IOException("Invalid Doom WAD lump bounds")
            if (String(record, 8, 7, Charsets.US_ASCII) == "PLAYPAL") base = true
        }
        return base
    }
}

internal fun requireDoomPlaylist(file: File) {
    val root = file.absoluteFile.parentFile?.canonicalFile ?: throw IOException("Missing Doom directory")
    var base = false
    for (name in doomPlaylistReferences(file)) {
        val entry = File(root, name)
        if (entry.canonicalFile != entry) throw IOException("Unsafe Doom playlist entry: $name")
        // Evaluate every entry even after finding the primary IWAD.
        if (doomPlaylistEntryIsBase(entry)) base = true
    }
    if (!base) throw IOException("Doom playlist requires an IWAD or PWAD with PLAYPAL")
}
