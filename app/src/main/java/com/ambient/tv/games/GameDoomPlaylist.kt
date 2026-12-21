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
    val observed = observeDiscDescriptorSize(media)
    fun verify() {
        if (observeDiscDescriptorSize(media) != observed) throw IOException("Doom playlist source size changed")
    }
    val size = try { doomPlaylistSize(observed) } catch (failure: DoomPlaylistFormatException) {
        parseObservedDiscSnapshot(::verify) { throw failure }
    }
    val bytes = readSeekableDiscSnapshot(media, size)
    verify()
    return parseObservedDiscSnapshot(::verify) { doomPlaylistReferences(bytes) }
}

/** The pinned PrBoom parser consumes a flat list of at most 32 entries. */
internal fun doomPlaylistReferences(file: File): List<String> =
    readLocalDiscSnapshot(file, ::doomPlaylistSize, ::doomPlaylistReferences)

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
    val names = ArrayList<String>(DOOM_MAX_ENTRIES)
    for (line in text.splitToSequence('\n')) {
        checkDoomPlaylistInterrupt()
        val raw = line.removeSuffix("\r")
        if (raw.any { it == '\u0000' || it == '\r' } ||
            raw.length > 1024 || raw.toByteArray(Charsets.UTF_8).size > 1024 || raw.startsWith('\uFEFF'))
            throw DoomPlaylistFormatException("Invalid Doom playlist line")
        val name = raw.trim(' ', '\t')
        if (name.isEmpty() || name.startsWith('#')) continue
        if (names.size == DOOM_MAX_ENTRIES) throw DoomPlaylistFormatException("Doom playlists require 1 to 32 entries")
        names.add(name)
    }
    checkDoomPlaylistInterrupt()
    if (names.isEmpty()) throw DoomPlaylistFormatException("Doom playlists require 1 to 32 entries")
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
private fun doomPlaylistEntryIsBase(file: File, stamp: LocalDiscStamp): Boolean {
    checkDoomPlaylistInterrupt()
    val length = stamp.size
    if (length <= 0L) throw IOException("Missing Doom playlist entry: ${file.name}")
    val ext = file.extension.lowercase(Locale.ROOT)
    checkDoomPlaylistInterrupt()
    if (ext == "deh" || ext == "bex") return false
    return discDescriptorIo { RandomAccessFile(file, "r").use { input ->
        if (input.length() != length || length < 4) throw IOException("Truncated or changed Doom playlist entry: ${file.name}")
        val magic = ByteArray(4).also(input::readFully)
        checkDoomPlaylistInterrupt()
        if (ext == "pk3" || ext == "zip") {
            if (!magic.contentEquals(byteArrayOf(0x50, 0x4b, 3, 4))) throw IOException("Invalid Doom archive add-on")
            if (localDiscStamp(file) != stamp) throw IOException("Doom archive changed before validation")
            ZipFile(file).use { zip ->
                checkDoomPlaylistInterrupt()
                if (zip.size() !in 1..16_384 || !zip.entries().asSequence().any {
                        checkDoomPlaylistInterrupt()
                        !it.isDirectory
                    }) throw IOException("Invalid Doom archive directory")
            }
            checkDoomPlaylistInterrupt()
            return@use false
        }
        val type = String(magic, Charsets.US_ASCII)
        if ((type != "IWAD" && type != "PWAD") || length < 12) throw IOException("Invalid Doom WAD header")
        val count = Integer.reverseBytes(input.readInt())
        val offset = Integer.reverseBytes(input.readInt()).toLong()
        checkDoomPlaylistInterrupt()
        if (count !in 1..DOOM_MAX_LUMPS || offset < 12 || offset > length ||
            count.toLong() * 16 > length - offset) throw IOException("Invalid Doom WAD directory")
        input.seek(offset)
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
        if (input.length() != length) throw IOException("Doom WAD changed during validation")
        base
    } }
}

internal fun requireDoomPlaylist(file: File) {
    checkDoomPlaylistInterrupt()
    val parent = file.absoluteFile.parentFile ?: throw IOException("Missing Doom directory")
    val root = discDescriptorIo { parent.canonicalFile }
    val playlistStamp = localDiscStamp(file)
    val entries = LinkedHashMap<File, LocalDiscStamp>()
    fun verify() {
        if (discDescriptorIo { parent.canonicalFile } != root || localDiscStamp(file) != playlistStamp)
            throw IOException("Doom playlist changed during validation")
        for ((entry, stamp) in entries) {
            if (discDescriptorIo { entry.canonicalFile } != entry || localDiscStamp(entry) != stamp)
                throw IOException("Doom playlist entry changed during validation: ${entry.name}")
        }
    }
    parseObservedDiscSnapshot(::verify) {
        var base = false
        // Validate shared WADs only once, without changing the original load order.
        for (name in doomPlaylistReferences(file).distinct()) {
            checkDoomPlaylistInterrupt()
            val entry = File(root, name)
            if (discDescriptorIo { entry.canonicalFile } != entry) throw IOException("Unsafe Doom playlist entry: $name")
            val stamp = localDiscStamp(entry)
            entries[entry] = stamp
            // Evaluate every entry even after finding the primary IWAD.
            if (doomPlaylistEntryIsBase(entry, stamp)) base = true
            if (localDiscStamp(entry) != stamp) throw IOException("Doom playlist entry changed: $name")
        }
        checkDoomPlaylistInterrupt()
        if (!base) throw IOException("Doom playlist requires an IWAD or PWAD with PLAYPAL")
    }
}

/** Single WAD/PK3 launches use the same bounds checks as playlists. Do not
 * require an IWAD beside an add-on: PrBoom can resolve it from its system
 * directory, and some complete games deliberately use PWAD magic. */
internal fun requireDoomContent(file: File) {
    val extension = GameSystems.extension(file.name)
    if (extension == "m3u") return requireDoomPlaylist(file)
    if (extension !in doomWadExtensions && extension != "pk3") return
    val stamp = localDiscStamp(file)
    parseObservedDiscSnapshot({
        if (localDiscStamp(file) != stamp) throw IOException("Doom content changed during validation")
    }) { doomPlaylistEntryIsBase(file, stamp) }
}
