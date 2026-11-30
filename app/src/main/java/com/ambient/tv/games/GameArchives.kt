package com.ambient.tv.games

import com.ambient.tv.data.files.SeekableMedia
import com.ambient.tv.games.library.GameRomTitles
import com.ambient.tv.games.library.GameRomChecksums
import com.github.junrar.Archive
import com.github.junrar.RarFormat
import com.github.junrar.exception.UnsupportedRarVersionException
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipFile
import org.apache.commons.compress.archivers.zip.ZipMethod
import java.io.File
import java.io.IOException
import java.io.FilterOutputStream
import java.io.OutputStream
import java.io.InputStream
import java.util.Locale
import java.nio.ByteBuffer
import java.nio.channels.NonWritableChannelException
import java.nio.channels.SeekableByteChannel
import java.util.zip.GZIPInputStream
import java.util.zip.CRC32

class GameArchiveException(message: String) : IOException(message)

/**
 * Packed games: ZIP, 7z, RAR (version 4; RAR5 is not readable) and GZ. An archive is unpacked
 * completely (a disc is CUE/M3U plus tracks), flat into one folder, and the file to start is picked
 * from what is inside. ZIP and 7z can also be looked into remotely (central directory / header at
 * the end of the file), so the file browser can name the system without copying the archive.
 */
object GameArchives {
    val extensions = setOf("zip", "7z", "rar", "gz")

    /** A bounded ZIP directory probe, not a trust decision. The store verifies every byte before installation. */
    fun looksLikeShaderPack(media: SeekableMedia): Boolean {
        if (media.size !in 1L..GameShaderPackArchive.MAX_ADVANCED_ARCHIVE_BYTES.toLong()) return false
        return ZipFile.builder().setSeekableByteChannel(MediaChannel(media)).get().use { zip ->
            val entries = boundedProbeEntries(zip.entries.asSequence()) ?: return@use false
            shaderPackNames(entries.filterNot { it.isDirectory }.map { it.name })
        }
    }

    private fun shaderPackNames(names: List<String>): Boolean =
        "manifest.json" in names && names.any { it.startsWith("shaders/") }

    /** Metadata discovery needs no archive copy. CRC comes from ZIP central-directory entries. */
    data class Metadata(val innerName: String?, val system: GameSystem?,
                        val internalTitle: String? = null, val crc32: String? = null,
                        val systemFromHeader: Boolean = false, val datCrc32: String? = null,
                        val shaderPack: Boolean = false)

    /** Bound both decompressed header reads and the number of archive entries inspected. */
    internal const val MAX_PROBE_HEADER = 72 * 1024
    internal const val MAX_PROBE_ENTRIES = 5_000
    private const val SEVEN_ZIP_PROBE_MEMORY_LIMIT_KIB = 48 * 1024
    private const val MAX_SEVEN_ZIP_PROBE_HASH_BYTES = 128L * 1024 * 1024

    // Metadata probing is best-effort, but cancellation must never be treated as missing metadata.
    private inline fun <T> probeOrNull(block: () -> T): T? = try {
        block()
    } catch (cancelled: java.util.concurrent.CancellationException) {
        throw cancelled
    } catch (interrupted: java.io.InterruptedIOException) {
        if (interrupted is java.net.SocketTimeoutException && !Thread.currentThread().isInterrupted) null
        else throw interrupted
    } catch (interrupted: InterruptedException) {
        Thread.currentThread().interrupt()
        throw interrupted
    } catch (_: Exception) {
        if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
        null
    }

    /** Read a small fixed-width field from media that may return fewer bytes per request. */
    internal fun readExactField(media: SeekableMedia, position: Long, length: Int): ByteArray? {
        require(position >= 0L && length in 1..64)
        if (position > media.size || length.toLong() > media.size - position) return null
        val result = ByteArray(length)
        val scratch = ByteArray(length)
        var filled = 0
        while (filled < length) {
            if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
            val remaining = length - filled
            val count = media.read(position + filled, scratch, remaining)
            if (count !in 1..remaining) return null
            scratch.copyInto(result, filled, 0, count)
            filled += count
        }
        return result
    }

    // Count directory records as well as files before filtering either archive format.
    internal fun <T> boundedProbeEntries(entries: Sequence<T>): List<T>? {
        val result = ArrayList<T>()
        for (entry in entries) {
            if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
            if (result.size >= MAX_PROBE_ENTRIES) return null
            result.add(entry)
        }
        return result
    }

    // Commons Compress delegates these ZIP methods to the optional zstd-jni runtime.
    private fun ZipArchiveEntry.usesZstandard(): Boolean =
        method == ZipMethod.ZSTD.code || method == ZipMethod.ZSTD_DEPRECATED.code

    private fun ZipFile.canReadGameEntry(entry: ZipArchiveEntry): Boolean =
        !entry.usesZstandard() && canReadEntryData(entry)

    private fun prefixLength(system: GameSystem?, name: String): Int = when {
        // Disc signatures must also constrain explicit assignments of packed ISO files.
        GameSystems.requiresHeaderProbe(name) -> 512
        system == null -> 0
        system.id == "snes" -> MAX_PROBE_HEADER
        system.id == "psp" && GameSystems.extension(name) == "pbp" -> MAX_PROBE_HEADER
        system.id in setOf("gb", "gba", "nds", "megadrive", "n64", "gamecube", "wii") -> 512
        else -> 0
    }

    /** Reads only a small *uncompressed* prefix, even for multi-gigabyte ROM entries. */
    private fun readPrefix(input: InputStream, size: Int): ByteArray {
        if (size <= 0) return byteArrayOf()
        val buffer = ByteArray(size.coerceAtMost(MAX_PROBE_HEADER))
        var total = 0
        while (total < buffer.size) {
            if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
            val got = input.read(buffer, total, buffer.size - total)
            if (got < 0) break
            if (got == 0) throw GameArchiveException("Archive prefix read made no progress")
            total += got
        }
        return buffer.copyOf(total)
    }

    private fun titleFromPrefix(system: GameSystem?, name: String, bytes: ByteArray): String? =
        system?.let { selected ->
            GameRomTitles.extract(selected.id, name) { offset, count ->
                if (offset < 0L || count < 0 || offset + count > bytes.size) null
                else bytes.copyOfRange(offset.toInt(), offset.toInt() + count)
            }
        }

    /**
     * Probe a packed game without staging the archive locally. ZIP exposes CRC32 from its
     * central directory; ZIP/7z only decompress at most a bounded ROM-header prefix.
     * 7z solid folders may still require extra decoder work, so only probe the first
     * selected entry. Only an explicit DAT scan may request a missing 7z CRC for one of
     * [checksumSystems]: its first selected ROM is streamed with a 128 MiB bound, never copied.
     * RAR4/RAR5 remain filename/folder hints, not arbitrary remote extraction.
     */
    fun probe(fileName: String, media: SeekableMedia, systemId: String? = null,
              checksumSystems: Set<String> = emptySet(), originalPath: String = fileName): Metadata? = when (GameSystems.extension(fileName)) {
        "zip" -> ZipFile.builder().setSeekableByteChannel(MediaChannel(media)).get().use { zip ->
            val candidates = boundedProbeEntries(zip.entries.asSequence())?.filterNot { it.isDirectory }
                ?: return@use null
            if (media.size <= GameShaderPackArchive.MAX_ADVANCED_ARCHIVE_BYTES &&
                shaderPackNames(candidates.map { it.name }))
                return@use Metadata(null, null, shaderPack = true)
            val readable = candidates.filter { zip.canReadGameEntry(it) }
            val entry = choose(readable, systemId, originalPath) { it.name } ?: return@use null
            val byName = GameSystems.forAssignedFile(entry.name, systemId,
                GameSystems.forSourceFile(entry.name, archiveEntryPath(originalPath, entry.name)))
            val length = prefixLength(byName, entry.name)
            val prefix = if (length > 0 && entry.size >= 0) probeOrNull {
                zip.getInputStream(entry).use { readPrefix(it, length) }
            } else null
            val system = GameSystems.forDiscHeader(entry.name, prefix) ?: byName
            val title = prefix?.let { titleFromPrefix(system, entry.name, it) }
            val crc = entry.crc.takeIf { it in 0..0xffffffffL }
                ?.toString(16)?.uppercase(Locale.ROOT)?.padStart(8, '0')
            Metadata(entry.name, system, title, crc,
                systemFromHeader = GameSystems.forDiscHeader(entry.name, prefix) != null,
                datCrc32 = GameRomChecksums.forRom(system?.id.orEmpty(), entry.size, prefix, crc).datCrc32)
        }
        "7z" -> SevenZFile.builder().setSeekableByteChannel(MediaChannel(media))
            .setMaxMemoryLimitKiB(SEVEN_ZIP_PROBE_MEMORY_LIMIT_KIB).get().use { seven ->
            val candidates = boundedProbeEntries(seven.entries.asSequence()) ?: return@use null
            val entry = choose(candidates.filterNot { it.isDirectory }, systemId, originalPath) { it.name } ?: return@use null
            val byName = GameSystems.forAssignedFile(entry.name, systemId,
                GameSystems.forSourceFile(entry.name, archiveEntryPath(originalPath, entry.name)))
            // Advancing to later entries of a solid 7z could decompress gigabytes.
            var first = seven.nextEntry
            while (first != null && !first.hasStream()) {
                if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
                first = seven.nextEntry
            }
            val prefixLimit = prefixLength(byName, entry.name).takeIf { it > 0 }
                ?: if (byName?.id in checksumSystems && GameRomChecksums.canHash(entry.name, entry.size)) 512 else 0
            val prefix = if (first?.name == entry.name && !first.isDirectory &&
                first.hasStream() && prefixLimit > 0) {
                val buffer = ByteArray(prefixLimit)
                var count = 0
                probeOrNull {
                    while (count < buffer.size) {
                        if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
                        val n = seven.read(buffer, count, buffer.size - count)
                        if (n < 0) break
                        if (n == 0) throw GameArchiveException("Archive prefix read made no progress")
                        count += n
                    }
                    buffer.copyOf(count)
                }
            } else null
            val system = GameSystems.forDiscHeader(entry.name, prefix) ?: byName
            val title = prefix?.let { titleFromPrefix(system, entry.name, it) }
            var crc = if (entry.hasCrc) entry.crcValue.takeIf { it in 0..0xffffffffL }
                ?.toString(16)?.uppercase(Locale.ROOT)?.padStart(8, '0') else null
            // Some 7z archives expose only a folder CRC, not an entry CRC. A complete
            // prefix is free; a larger first ROM is hashed only for an explicit DAT scan.
            if (crc == null && prefix != null && first?.name == entry.name &&
                entry.size <= MAX_SEVEN_ZIP_PROBE_HASH_BYTES &&
                GameRomChecksums.canHash(entry.name, entry.size) &&
                (prefix.size.toLong() == entry.size || system?.id in checksumSystems)) {
                val checksum = CRC32().apply { update(prefix) }
                var read = prefix.size.toLong()
                val buffer = ByteArray(128 * 1024)
                while (read < entry.size) {
                    if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
                    val count = seven.read(buffer, 0, minOf(buffer.size.toLong(), entry.size - read).toInt())
                    if (count <= 0) throw GameArchiveException("ROM checksum read truncated")
                    checksum.update(buffer, 0, count)
                    read += count
                }
                crc = GameRomChecksums.hex(checksum.value)
            }
            Metadata(entry.name, system, title, crc,
                systemFromHeader = GameSystems.forDiscHeader(entry.name, prefix) != null,
                datCrc32 = GameRomChecksums.forRom(system?.id.orEmpty(), entry.size, prefix, crc).datCrc32)
        }
        "gz" -> {
            val name = fileName.substringBeforeLast('.')
            val byName = GameSystems.forAssignedFile(name, systemId, GameSystems.forSourceFile(name, archiveEntryPath(originalPath, name)))
            val length = prefixLength(byName, name)
            val header = if (media.size >= 18) probeOrNull { readExactField(media, 0L, 10) } else null
            // A suffix alone is not proof of a gzip member; do not treat arbitrary trailing
            // bytes of a renamed file as a ROM checksum.
            val validHeader = header != null && header[0] == 0x1f.toByte() &&
                header[1] == 0x8b.toByte() && header[2] == 8.toByte() &&
                (header[3].toInt() and 0xe0) == 0
            val prefix = if (length > 0 && validHeader) probeOrNull {
                GZIPInputStream(BoundedMediaInput(media, 2L * 1024 * 1024)).use {
                    readPrefix(it, length)
                }
            } else null
            val system = GameSystems.forDiscHeader(name, prefix) ?: byName
            val title = prefix?.let { titleFromPrefix(system, name, it) }
            // RFC 1952 footer stores the CRC32 of the *uncompressed* ROM,
            // so a DAT match does not require reading or decompressing the whole file.
            val footer = if (validHeader) probeOrNull { readExactField(media, media.size - 8, 8) } else null
            val crc = if (footer != null)
                java.lang.Long.toHexString(
                    (footer[0].toLong() and 255) or
                        ((footer[1].toLong() and 255) shl 8) or
                        ((footer[2].toLong() and 255) shl 16) or
                        ((footer[3].toLong() and 255) shl 24)
                ).uppercase(Locale.ROOT).padStart(8, '0') else null
            val size = if (footer != null) ByteBuffer.wrap(footer, 4, 4)
                .order(java.nio.ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xffffffffL else 0L
            Metadata(name, system, title, crc,
                systemFromHeader = GameSystems.forDiscHeader(name, prefix) != null,
                datCrc32 = GameRomChecksums.forRom(system?.id.orEmpty(), size, prefix, crc).datCrc32)
        }
        "rar" -> {
            // A RAR archive's original filename may already include a known ROM extension.
            val name = fileName.substringBeforeLast('.')
            Metadata(name, GameSystems.forAssignedFile(name, systemId,
                GameSystems.forSourceFile(name, archiveEntryPath(originalPath, name))))
        }
        else -> null
    }

    private const val MEDIA_CHUNK = 1 shl 20

    // The SeekableMedia interface writes at array index zero. Reuse a bounded buffer
    // per reader; never expose stale bytes after a short read or an early EOF.
    private class MediaScratch(private val media: SeekableMedia) {
        private var buffer = ByteArray(0)
        fun read(position: Long, count: Int, consume: (ByteArray, Int) -> Unit): Int {
            if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
            require(position >= 0L && count in 1..MEDIA_CHUNK)
            if (buffer.size < count) buffer = ByteArray(maxOf(8192, count))
            val read = media.read(position, buffer, count)
            if (read <= 0 || read > count)
                throw GameArchiveException("Archive source ended early or returned an invalid read length")
            consume(buffer, read)
            return read
        }
        fun clear() { buffer = ByteArray(0) }
    }

    /** Sequential GZIP input, with a strict cap on compressed bytes read over the network. */
    internal class BoundedMediaInput(private val media: SeekableMedia, private val cap: Long) : InputStream() {
        private var position = 0L
        private val scratch = MediaScratch(media)
        private val one = ByteArray(1)
        init { require(cap >= 0L) }
        override fun read(): Int =
            if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 255
        override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
            if (offset < 0 || length < 0 || offset > bytes.size - length) throw IndexOutOfBoundsException()
            if (length == 0) return 0
            if (position >= media.size) return -1
            if (position >= cap) throw GameArchiveException("GZIP metadata probe exceeded compressed limit")
            val allowed = minOf(length.toLong(), cap - position, media.size - position, MEDIA_CHUNK.toLong()).toInt()
            val got = scratch.read(position, allowed) { buffer, count -> buffer.copyInto(bytes, offset, 0, count) }
            position += got
            return got
        }
        // The caller owns the source handle.
        override fun close() { scratch.clear() }
    }

    /** Unpacked size a game archive may have. */
    const val MAX_BYTES = 8L * 1024 * 1024 * 1024

    /** Limit directory-only and zero-byte entries independently from the decompression budget. */
    internal const val MAX_EXTRACT_ENTRIES = 16_384

    // Invalidate materializations produced before the full integrity/entry-count policy.
    internal fun fullExtractionCacheStamp(archiveBytes: Long): String = "full-v2:$archiveBytes"

    /** Unpacks [archive] into [folder] (safe relative paths) and returns the unpacked files. */
    fun extract(archive: File, folder: File, maxOutputBytes: Long = MAX_BYTES): List<File> {
        require(maxOutputBytes in 1..MAX_BYTES)
        folder.mkdirs()
        var total = 0L
        var entries = 0
        val names = mutableSetOf<String>()
        val files = mutableListOf<File>()
        fun checkInterrupted() {
            if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
        }
        fun visitEntry() {
            checkInterrupted()
            if (++entries > MAX_EXTRACT_ENTRIES)
                throw GameArchiveException("${archive.name}: too many archive entries")
        }
        fun verifySize(name: String, expected: Long, actual: Long) {
            if (expected >= 0L && actual != expected)
                throw GameArchiveException("${archive.name}: incorrect extracted size for $name")
        }
        fun target(name: String, size: Long): File? {
            // Keep safe relative paths: a CUE in Game/disc.cue must find its tracks
            // in Game/tracks/, without flattening unrelated names onto each other.
            val relative = GameRomPreparer.safeRelativePath(name)
                ?: throw GameArchiveException("${archive.name}: unsafe extracted path $name")
            if (!names.add(relative.lowercase(java.util.Locale.ROOT))) {
                throw GameArchiveException("${archive.name}: duplicate extracted file $relative")
            }
            if (size >= 0 && size > maxOutputBytes - total) {
                throw GameArchiveException("${archive.name}: extracted data too large")
            }
            val out = File(folder, relative)
            if (out.parentFile?.mkdirs() == false && out.parentFile?.isDirectory != true) {
                throw GameArchiveException("${archive.name}: cannot prepare extracted folder")
            }
            return out.also(files::add)
        }
        fun checkedWrite(out: OutputStream, bytes: ByteArray, off: Int, length: Int) {
            checkInterrupted()
            if (length < 0 || length.toLong() > maxOutputBytes - total) {
                throw GameArchiveException("${archive.name}: extracted data exceeds limit")
            }
            out.write(bytes, off, length)
            total += length
        }
        fun copyChecked(input: InputStream, out: OutputStream, crc: CRC32? = null) {
            val buffer = ByteArray(256 * 1024)
            while (true) {
                checkInterrupted()
                val count = input.read(buffer)
                if (count < 0) break
                if (count == 0) throw GameArchiveException("${archive.name}: archive read made no progress")
                checkedWrite(out, buffer, 0, count)
                crc?.update(buffer, 0, count)
            }
        }
        when (GameSystems.extension(archive.name)) {
            "zip" -> ZipFile.builder().setFile(archive).get().use { zip ->
                // Preflight the complete directory, including non-file entries, before creating files.
                val directory = zip.entries.asSequence().take(MAX_EXTRACT_ENTRIES + 1).toList()
                if (directory.size > MAX_EXTRACT_ENTRIES)
                    throw GameArchiveException("${archive.name}: too many archive entries")
                directory.forEach { entry ->
                    visitEntry()
                    if (entry.isDirectory) return@forEach
                    if (entry.usesZstandard()) {
                        throw GameArchiveException("${archive.name}: Zstandard ZIP entry is not supported: ${entry.name}")
                    }
                    val out = target(entry.name, entry.size) ?: return@forEach
                    val start = total
                    val crc = CRC32()
                    zip.getInputStream(entry).use { input -> out.outputStream().use { copyChecked(input, it, crc) } }
                    verifySize(entry.name, entry.size, total - start)
                    if (entry.crc in 0..0xffffffffL && crc.value != entry.crc)
                        throw GameArchiveException("${archive.name}: ZIP checksum mismatch for ${entry.name}")
                }
            }
            "7z" -> SevenZFile.builder().setFile(archive)
                .setMaxMemoryLimitKiB(128 * 1024).get().use { seven ->
                while (true) {
                    checkInterrupted()
                    val entry = seven.nextEntry ?: break
                    visitEntry()
                    if (entry.isDirectory || !entry.hasStream()) continue
                    val out = target(entry.name, entry.size) ?: continue
                    val start = total
                    out.outputStream().buffered(256 * 1024).use { stream ->
                        val buffer = ByteArray(256 * 1024)
                        while (true) {
                            checkInterrupted()
                            val count = seven.read(buffer)
                            if (count < 0) break
                            if (count == 0) throw GameArchiveException("${archive.name}: archive read made no progress")
                            checkedWrite(stream, buffer, 0, count)
                        }
                    }
                    verifySize(entry.name, entry.size, total - start)
                }
            }
            "rar" -> try {
                // Dependency migration only: preserve the previous RAR5 rejection.
                val rar5Signature = byteArrayOf(0x52, 0x61, 0x72, 0x21, 0x1a, 0x07, 0x01, 0x00)
                val signature = ByteArray(rar5Signature.size)
                val hasRar5Signature = archive.inputStream().use { input ->
                    try {
                        java.io.DataInputStream(input).readFully(signature)
                        signature.contentEquals(rar5Signature)
                    } catch (_: java.io.EOFException) {
                        false
                    }
                }
                if (hasRar5Signature) {
                    throw GameArchiveException("${archive.name}: RAR5 is not supported")
                }
                Archive(archive).use { rar ->
                    if (rar.format == RarFormat.RAR50) {
                        throw GameArchiveException("${archive.name}: RAR5 is not supported")
                    }
                    if (rar.fileHeaders.size > MAX_EXTRACT_ENTRIES)
                        throw GameArchiveException("${archive.name}: too many archive entries")
                    rar.fileHeaders.forEach { header ->
                        visitEntry()
                        if (header.isDirectory) return@forEach
                        val out = target(header.fileName.replace('\\', '/'), header.fullUnpackSize) ?: return@forEach
                        val start = total
                        out.outputStream().buffered(256 * 1024).use { stream ->
                            val capped = object : FilterOutputStream(stream) {
                                override fun write(value: Int) {
                                    checkedWrite(stream, byteArrayOf(value.toByte()), 0, 1)
                                }
                                override fun write(b: ByteArray, off: Int, len: Int) {
                                    checkedWrite(stream, b, off, len)
                                }
                            }
                            rar.extractFile(header, capped)
                        }
                        verifySize(header.fileName, header.fullUnpackSize, total - start)
                    }
                }
            } catch (error: UnsupportedRarVersionException) {
                throw GameArchiveException("${archive.name}: unsupported RAR version")
            }
            "gz" -> {
                visitEntry()
                val out = target(archive.name.substringBeforeLast('.'), 0) ?: throw GameArchiveException(archive.name)
                GZIPInputStream(archive.inputStream().buffered(256 * 1024)).use { input ->
                    out.outputStream().use { stream -> copyChecked(input, stream) }
                }
            }
            else -> throw GameArchiveException(archive.name)
        }
        return files
    }

    /**
     * Optimized first launch for a ZIP/7z/GZ that contains exactly one playable independent
     * ROM. Stream only the *selected decompressed entry* from the NAS into the bounded
     * local core cache: never download and store the complete compressed archive first.
     *
     * Multi-game and multi-track archives still use the legacy safe materialization path,
     * because the core may need the other referenced files or an interactive game picker.
     * A null return means "not eligible", not a partial or successful extraction.
     */
    fun stageSingle(
        archiveName: String,
        media: SeekableMedia,
        content: File,
        maxOutputBytes: Long,
        systemId: String? = null,
        originalPath: String = archiveName,
        onProgress: (Float?) -> Unit,
    ): File? {
        require(maxOutputBytes in 1..MAX_BYTES)
        fun write(name: String, expectedSize: Long, input: InputStream, expectedCrc: Long? = null): File {
            val relative = GameRomPreparer.safeRelativePath(name)
                ?: throw GameArchiveException("Unsafe ROM filename in compressed archive")
            if (expectedSize > maxOutputBytes) throw GameArchiveException("Unpacked ROM exceeds cache budget")
            val target = File(content, relative)
            if (target.parentFile?.mkdirs() == false && target.parentFile?.isDirectory != true)
                throw GameArchiveException("Cannot prepare ROM cache directory")
            val partial = File(target.parentFile, target.name + ".partial")
            partial.delete()
            var total = 0L
            val digest = java.util.zip.CRC32()
            try {
                input.use { source ->
                    partial.outputStream().buffered(256 * 1024).use { output ->
                        val buffer = ByteArray(128 * 1024)
                        while (true) {
                            if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
                            val n = source.read(buffer)
                            if (n < 0) break
                            if (n == 0) continue
                            if (total + n > maxOutputBytes) throw GameArchiveException("Unpacked ROM exceeds cache budget")
                            output.write(buffer, 0, n)
                            digest.update(buffer, 0, n)
                            total += n
                            onProgress(if (expectedSize > 0) (total.toFloat() / expectedSize)
                                .coerceIn(0f, 1f) else null)
                        }
                    }
                }
                if (total == 0L || (expectedSize >= 0L && total != expectedSize))
                    throw GameArchiveException("Truncated or empty ROM in archive")
                if (expectedCrc != null && expectedCrc != digest.value)
                    throw GameArchiveException("ZIP ROM checksum mismatch")
                if (!partial.renameTo(target)) throw GameArchiveException("Cannot complete extracted ROM")
                return target
            } finally {
                partial.delete()
            }
        }
        val fullExtractionFormats = setOf("cue", "gdi", "m3u", "iso", "wad", "iwad", "pwad", "pk3", "ipk3", "pak")
        fun requiresFullExtraction(name: String): Boolean = GameSystems.extension(name) in fullExtractionFormats
        fun eligible(name: String): Boolean {
            if (requiresFullExtraction(name)) return false
            if (GameSystems.forAssignedFile(name, systemId) != null) return true
            // Only independent raw cartridges from the new cohort gain automatic
            // folder-based staging. Ambiguous disc/engine data retain full extraction.
            val detected = GameSystems.forSourceFile(name, archiveEntryPath(originalPath, name))
            return detected?.id in setOf("vectrex", "odyssey2", "colecovision") &&
                GameSystems.forAssignedFile(name, systemId, detected) != null
        }
        return when (GameSystems.extension(archiveName)) {
            "zip" -> ZipFile.builder().setSeekableByteChannel(MediaChannel(media)).get().use { zip ->
                val files = boundedProbeEntries(zip.entries.asSequence())?.filterNot { it.isDirectory }
                    ?: return@use null
                if (files.any { requiresFullExtraction(it.name) }) return@use null
                val rom = singleLaunchCandidate(files, systemId, originalPath) { it.name }
                    ?.takeIf { eligible(it.name) } ?: return@use null
                if (!zip.canReadGameEntry(rom)) return@use null
                write(rom.name, rom.size, zip.getInputStream(rom),
                    rom.crc.takeIf { it in 0..0xffffffffL })
            }
            "7z" -> SevenZFile.builder().setSeekableByteChannel(MediaChannel(media))
                .setMaxMemoryLimitKiB(SEVEN_ZIP_PROBE_MEMORY_LIMIT_KIB).get().use { seven ->
                val files = boundedProbeEntries(seven.entries.asSequence()) ?: return@use null
                if (files.any { !it.isDirectory && requiresFullExtraction(it.name) }) return@use null
                val rom = singleLaunchCandidate(files.filterNot { it.isDirectory }, systemId, originalPath) { it.name }
                    ?.takeIf { eligible(it.name) } ?: return@use null
                val first = seven.nextEntry ?: return@use null
                if (first.name != rom.name || first.isDirectory || !first.hasStream())
                    return@use null // avoid scanning huge solid predecessors
                val source = object : InputStream() {
                    override fun read(): Int {
                        val byte = ByteArray(1)
                        return if (read(byte, 0, 1) < 0) -1 else byte[0].toInt() and 255
                    }
                    override fun read(bytes: ByteArray, off: Int, len: Int): Int =
                        seven.read(bytes, off, len)
                }
                write(rom.name, rom.size, source)
            }
            "gz" -> {
                val name = archiveName.substringBeforeLast('.')
                if (!eligible(name)) null
                else write(name, -1L, GZIPInputStream(BoundedMediaInput(media, media.size)
                    .buffered(128 * 1024)), null)
            }
            else -> null
        }
    }

    /**
     * The file to start among [names]: a playlist before a cue sheet before a disc image before a
     * cartridge; files of a system before unknown ones. Null when none plays.
     */
    fun <T> choose(items: List<T>, systemId: String? = null, name: (T) -> String): T? =
        choose(items, systemId, null, name)

    private fun archiveEntryPath(originalPath: String?, entry: String): String {
        val parent = originalPath?.replace('\\', '/')?.substringBeforeLast('/', "").orEmpty()
        return if (parent.isEmpty()) entry else "$parent/$entry"
    }

    /** Keep the same inner-over-outer directory precedence used by the archive probe. */
    internal fun preparedSourcePath(originalPath: String, content: File, file: File): String {
        val relative = file.relativeToOrNull(content)?.invariantSeparatorsPath
            ?.let(GameRomPreparer::safeRelativePath) ?: return originalPath
        return archiveEntryPath(originalPath, relative)
    }

    private fun isLaunchCandidate(name: String, systemId: String?, originalPath: String?): Boolean {
        val filename = name.substringAfterLast('/').substringAfterLast('\\')
        return if (systemId != null && systemId != "auto") GameSystems.forAssignedFile(filename, systemId) != null
        else GameSystems.isGame(filename, archiveEntryPath(originalPath, name)) && GameSystems.extension(filename) !in extensions
    }

    // Count all ordinary launch candidates before testing the narrower fast-path eligibility.
    private fun <T> singleLaunchCandidate(items: List<T>, systemId: String?, originalPath: String?, name: (T) -> String): T? =
        items.filter { isLaunchCandidate(name(it), systemId, originalPath) }.singleOrNull()

    // Old entries and entries staged under another assignment must be re-evaluated.
    internal fun singleStageCacheStamp(stamp: String, systemId: String?): String =
        "single-v2:$stamp:${systemId?.takeUnless { it.isBlank() || it == "auto" } ?: "auto"}"

    internal fun <T> choose(items: List<T>, systemId: String?, originalPath: String?, name: (T) -> String): T? = items
        .filter { isLaunchCandidate(name(it), systemId, originalPath) }
        .minWithOrNull(compareBy({ rank(name(it)) },
            { name(it).count { c -> c == '/' || c == '\\' } },
            { name(it).replace('\\', '/').lowercase(Locale.ROOT) }))

    private fun rank(name: String): Int = when (GameSystems.extension(name)) {
        "m3u" -> 0
        "cue" -> 1
        "chd", "pbp" -> 2
        "pak" -> if (name.substringAfterLast('/').substringAfterLast('\\').equals("pak0.pak", true)) 3 else 4
        else -> 3
    }

    /** Lightweight listing of archive entry names; bounded to avoid giant untrusted indices. */
    fun names(fileName: String, media: SeekableMedia): List<String>? = when (GameSystems.extension(fileName)) {
        "zip" -> ZipFile.builder().setSeekableByteChannel(MediaChannel(media)).get().use { zip ->
            boundedProbeEntries(zip.entries.asSequence())?.filterNot { it.isDirectory }?.map { it.name }
        }
        "7z" -> SevenZFile.builder().setSeekableByteChannel(MediaChannel(media))
            .setMaxMemoryLimitKiB(SEVEN_ZIP_PROBE_MEMORY_LIMIT_KIB).get().use { seven ->
            boundedProbeEntries(seven.entries.asSequence())?.filterNot { it.isDirectory }?.map { it.name }
        }
        "gz", "rar" -> listOf(fileName.substringBeforeLast('.'))
        else -> null
    }

    fun system(fileName: String, media: SeekableMedia): GameSystem? =
        probeOrNull { probe(fileName, media)?.system }

    /** A read-only channel over any source's file (device, USB, NAS). */
    internal class MediaChannel(private val media: SeekableMedia) : SeekableByteChannel {
        private var position = 0L
        private var open = true
        private val scratch = MediaScratch(media)

        private fun checkOpen() {
            if (!open) throw java.nio.channels.ClosedChannelException()
        }
        override fun read(dst: ByteBuffer): Int {
            checkOpen()
            if (!dst.hasRemaining()) return 0
            if (dst.isReadOnly) throw java.nio.ReadOnlyBufferException()
            if (position >= media.size) return -1
            val count = minOf(dst.remaining().toLong(), media.size - position, MEDIA_CHUNK.toLong()).toInt()
            val read = scratch.read(position, count) { buffer, length -> dst.put(buffer, 0, length) }
            position += read
            return read
        }

        override fun write(src: ByteBuffer): Int { checkOpen(); throw NonWritableChannelException() }
        override fun position(): Long { checkOpen(); return position }
        override fun position(newPosition: Long): SeekableByteChannel = apply {
            checkOpen()
            require(newPosition >= 0L)
            position = newPosition
        }
        override fun size(): Long { checkOpen(); return media.size }
        override fun truncate(size: Long): SeekableByteChannel { checkOpen(); throw NonWritableChannelException() }
        override fun isOpen(): Boolean = open
        override fun close() {
            open = false
            scratch.clear()
        }
    }
}
