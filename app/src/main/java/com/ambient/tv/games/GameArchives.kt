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
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import java.io.File
import java.io.IOException
import java.io.FilterOutputStream
import java.io.OutputStream
import java.io.InputStream
import java.util.Locale
import java.nio.ByteBuffer
import java.nio.channels.NonWritableChannelException
import java.nio.channels.SeekableByteChannel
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
    fun looksLikeShaderPack(media: SeekableMedia): Boolean = withArchiveMediaSnapshot(media) { source ->
        if (source.checkedSize() !in 1L..GameShaderPackArchive.MAX_ADVANCED_ARCHIVE_BYTES.toLong())
            return@withArchiveMediaSnapshot false
        ZipFile.builder().setSeekableByteChannel(MediaChannel(source)).get().use { zip ->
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
    private inline fun <T> probeOrNull(block: () -> T): T? = gameArchiveProbeOrNull(block)

    /** Read a small fixed-width field from media that may return fewer bytes per request. */
    internal fun readExactField(media: SeekableMedia, position: Long, length: Int): ByteArray? {
        require(position >= 0L && length in 1..64)
        val source = GameArchiveMediaSnapshot(media)
        val size = source.checkedSize()
        if (position > size || length.toLong() > size - position) return null
        val result = ByteArray(length)
        val scratch = ByteArray(length)
        var filled = 0
        while (filled < length) {
            if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
            val remaining = length - filled
            val count = source.read(position + filled, scratch, remaining, allowShortFailure = true)
            if (count !in 1..remaining) return null
            scratch.copyInto(result, filled, 0, count)
            filled += count
        }
        source.checkedSize()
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
        checkArchiveReadInterrupted()
        return result
    }

    // Commons Compress delegates these ZIP methods to the optional zstd-jni runtime.
    private fun ZipArchiveEntry.usesZstandard(): Boolean =
        method == ZipMethod.ZSTD.code || method == ZipMethod.ZSTD_DEPRECATED.code

    private fun ZipFile.canReadGameEntry(entry: ZipArchiveEntry): Boolean =
        !entry.isUnixSymlink && !entry.usesZstandard() && canReadEntryData(entry)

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
            checkArchiveReadInterrupted()
            if (got == -1) break
            if (got !in 1..buffer.size - total) throw GameArchiveException("Invalid or stalled archive prefix read")
            total += got
        }
        checkArchiveReadInterrupted()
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
              checksumSystems: Set<String> = emptySet(), originalPath: String = fileName): Metadata? =
        archiveContentMetadata(fileName, originalPath, systemId) ?: probeEntries(fileName, media, systemId, checksumSystems, originalPath)

    /**
     * An arcade ROM set or DOSBox installation is the archive itself (see [GameSystem.archiveContent]):
     * named by its file name, nothing inside is read.
     */
    fun archiveContentMetadata(fileName: String, originalPath: String, systemId: String? = null): Metadata? {
        val system = GameSystems.archiveContentSystem(fileName, originalPath, systemId) ?: return null
        val key = com.ambient.tv.games.metadata.GameNameDatabases.setKey(fileName)
            ?.takeIf { com.ambient.tv.games.metadata.GameNameDatabases.keysBySetName(system.id) }
        return Metadata(fileName.substringAfterLast('/').substringAfterLast('\\'), system, datCrc32 = key)
    }

    private fun probeEntries(fileName: String, media: SeekableMedia, systemId: String?,
                             checksumSystems: Set<String>, originalPath: String): Metadata? = when (GameSystems.extension(fileName)) {
        "zip" -> withArchiveMediaSnapshot(media) { source ->
            ZipFile.builder().setSeekableByteChannel(MediaChannel(source)).get().use { zip ->
                val candidates = boundedProbeEntries(zip.entries.asSequence())?.filterNot { it.isDirectory }
                    ?: return@use null
                if (source.checkedSize() <= GameShaderPackArchive.MAX_ADVANCED_ARCHIVE_BYTES &&
                    shaderPackNames(candidates.map { it.name }))
                    return@use Metadata(null, null, shaderPack = true)
                if (candidates.any { it.isUnixSymlink } ||
                    probeOrNull { validateArchivePaths(candidates) { it.name }; true } != true) return@use null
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
        }
        "7z" -> withArchiveMediaSnapshot(media) { source ->
            SevenZFile.builder().setSeekableByteChannel(MediaChannel(source))
                .setMaxMemoryLimitKiB(SEVEN_ZIP_PROBE_MEMORY_LIMIT_KIB).get().use { seven ->
                val candidates = boundedProbeEntries(seven.entries.asSequence()) ?: return@use null
                val regular = candidates.filterNot { it.isDirectory || it.isAntiItem }
                if (probeOrNull { validateArchivePaths(regular) { it.name }; true } != true) return@use null
                val entry = choose(regular, systemId, originalPath) { it.name } ?: return@use null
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
                            checkArchiveReadInterrupted()
                            if (n == -1) break
                            if (n !in 1..buffer.size - count) throw GameArchiveException("Invalid or stalled archive prefix read")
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
                        val wanted = minOf(buffer.size.toLong(), entry.size - read).toInt()
                        val count = seven.read(buffer, 0, wanted)
                        checkArchiveReadInterrupted()
                        if (count !in 1..wanted) throw GameArchiveException("ROM checksum read truncated or invalid")
                        checksum.update(buffer, 0, count)
                        read += count
                    }
                    checkArchiveReadInterrupted()
                    crc = GameRomChecksums.hex(checksum.value)
                }
                Metadata(entry.name, system, title, crc,
                    systemFromHeader = GameSystems.forDiscHeader(entry.name, prefix) != null,
                    datCrc32 = GameRomChecksums.forRom(system?.id.orEmpty(), entry.size, prefix, crc).datCrc32)
            }
        }
        "gz" -> withArchiveMediaSnapshot(media) { source ->
            val name = fileName.substringBeforeLast('.')
            val byName = GameSystems.forAssignedFile(name, systemId, GameSystems.forSourceFile(name, archiveEntryPath(originalPath, name)))
            val length = prefixLength(byName, name)
            // The final RFC 1952 footer belongs only to the last member, not the
            // entire ROM. Ordinary browsing verifies small streams only. Local DAT
            // scans may request a larger bounded pass, without staging a cache copy.
            val hashable = GameRomChecksums.canHash(name, 1)
            val requestedHash = hashable && byName?.id in checksumSystems
            val hashLimit = if (!hashable) 0L else if (requestedHash) 128L * 1024 * 1024 else 256L * 1024
            val compressedLimit = if (requestedHash) 128L * 1024 * 1024 else 2L * 1024 * 1024
            val decoded = if (source.checkedSize() >= 18 && (length > 0 || hashLimit > 0L)) probeOrNull {
                gzipStream(BoundedMediaInput(source, compressedLimit).buffered(64 * 1024)).use {
                        readGzipMetadata(it, length, hashLimit)
                    }
            } else null
            val prefix = decoded?.prefix
            val system = GameSystems.forDiscHeader(name, prefix) ?: byName
            val title = prefix?.let { titleFromPrefix(system, name, it) }
            val crc = decoded?.crc?.takeIf { GameRomChecksums.canHash(name, decoded.size) }?.let(GameRomChecksums::hex)
            Metadata(name, system, title, crc,
                systemFromHeader = GameSystems.forDiscHeader(name, prefix) != null,
                datCrc32 = GameRomChecksums.forRom(system?.id.orEmpty(), decoded?.size ?: 0L, prefix, crc).datCrc32)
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
    private class MediaScratch(private val source: GameArchiveMediaSnapshot) {
        private var buffer = ByteArray(0)
        fun size(): Long = source.checkedSize()
        fun read(position: Long, count: Int, consume: (ByteArray, Int) -> Unit): Int {
            if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
            require(position >= 0L && count in 1..MEDIA_CHUNK)
            if (buffer.size < count) buffer = ByteArray(maxOf(8192, count))
            val read = source.read(position, buffer, count)
            consume(buffer, read)
            return read
        }
        fun clear() { buffer = ByteArray(0) }
    }

    /** Sequential GZIP input, with a strict cap on compressed bytes read over the network. */
    internal class BoundedMediaInput(source: GameArchiveMediaSnapshot, private val cap: Long) : InputStream() {
        constructor(media: SeekableMedia, cap: Long) : this(GameArchiveMediaSnapshot(media), cap)
        private var position = 0L
        private val scratch = MediaScratch(source)
        private val one = ByteArray(1)
        init { require(cap >= 0L) }
        override fun read(): Int =
            if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 255
        override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
            if (offset < 0 || length < 0 || offset > bytes.size - length) throw IndexOutOfBoundsException()
            if (length == 0) return 0
            val size = scratch.size()
            if (position >= size) return -1
            if (position >= cap) throw GameArchiveException("GZIP metadata probe exceeded compressed limit")
            val allowed = minOf(length.toLong(), cap - position, size - position, MEDIA_CHUNK.toLong()).toInt()
            val got = scratch.read(position, allowed) { buffer, count -> buffer.copyInto(bytes, offset, 0, count) }
            position += got
            return got
        }
        // Some Android/JVM gzip decoders consult available() at a member boundary.
        // Report unread compressed data even when the probe cap is exhausted: the
        // next read must fail with the limit error, not masquerade as a clean EOF.
        override fun available(): Int = if (position < scratch.size()) 1 else 0
        // The caller owns the source handle.
        override fun close() { scratch.clear() }
    }

    /** Unpacked size a game archive may have. */
    const val MAX_BYTES = 8L * 1024 * 1024 * 1024

    /** Limit directory-only and zero-byte entries independently from the decompression budget. */
    internal const val MAX_EXTRACT_ENTRIES = 16_384

    // Invalidate materializations produced before the full integrity/entry-count policy.
    internal fun fullExtractionCacheStamp(archiveBytes: Long, archiveName: String = ""): String =
        if (GameSystems.extension(archiveName) == "gz") "full-gz-v3:$archiveBytes" else "full-v2:$archiveBytes"

    private fun gzipStream(input: InputStream): GzipCompressorInputStream =
        GzipCompressorInputStream.builder().setInputStream(input).setDecompressConcatenated(true).get()

    /** Unpacks [archive] into [folder] (safe relative paths) and returns the unpacked files. */
    fun extract(archive: File, folder: File, maxOutputBytes: Long = MAX_BYTES): List<File> = gameMediaIo {
        require(maxOutputBytes in 1..MAX_BYTES)
        if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
        folder.mkdirs()
        val budget = GameArchiveExtractionBudget(maxOutputBytes)
        val buffer by lazy { ByteArray(minOf(256L * 1024, maxOutputBytes).toInt()) }
        var entries = 0
        val outputPaths = GameArchivePaths(folder)
        val files = mutableListOf<File>()
        fun checkInterrupted() {
            if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
        }
        fun visitEntry() {
            checkInterrupted()
            if (++entries > MAX_EXTRACT_ENTRIES)
                throw GameArchiveException("${archive.name}: too many archive entries")
        }
        fun target(name: String): File = outputPaths.file(name).also(files::add)
        fun copyChecked(out: OutputStream, read: (ByteArray) -> Int) {
            copyGameArchiveDecodedEntry(archive.name, buffer, read) { bytes, count ->
                budget.write(out, bytes, 0, count)
            }
        }
        when (GameSystems.extension(archive.name)) {
            "zip" -> ZipFile.builder().setFile(archive).get().use { zip ->
                // Preflight the complete directory, including non-file entries, before creating files.
                val directory = zip.entries.asSequence().take(MAX_EXTRACT_ENTRIES + 1).toList()
                if (directory.size > MAX_EXTRACT_ENTRIES)
                    throw GameArchiveException("${archive.name}: too many archive entries")
                val preflight = GameArchivePreflight(MAX_EXTRACT_ENTRIES, maxOutputBytes)
                directory.forEach { entry ->
                    preflight.entry(entry.name, entry.size, !entry.isDirectory)
                    if (!entry.isDirectory && !zip.canReadGameEntry(entry))
                        throw GameArchiveException("${archive.name}: unsupported or unsafe ZIP entry: ${entry.name}")
                }
                directory.forEach { entry ->
                    visitEntry()
                    if (entry.isDirectory) return@forEach
                    budget.beginEntry(entry.name, entry.size, entry.crc.takeIf { it in 0..0xffffffffL })
                    val out = target(entry.name)
                    zip.getInputStream(entry).use { input -> out.outputStream().use { copyChecked(it, input::read) } }
                    budget.finishEntry()
                }
            }
            "7z" -> SevenZFile.builder().setFile(archive)
                .setMaxMemoryLimitKiB(128 * 1024).get().use { seven ->
                val preflight = GameArchivePreflight(MAX_EXTRACT_ENTRIES, maxOutputBytes)
                for (entry in seven.entries)
                    preflight.entry(entry.name, entry.size, !entry.isDirectory && !entry.isAntiItem)
                while (true) {
                    checkInterrupted()
                    val entry = seven.nextEntry ?: break
                    visitEntry()
                    if (entry.isDirectory || entry.isAntiItem) continue
                    budget.beginEntry(entry.name, entry.size,
                        if (entry.hasCrc) entry.crcValue.takeIf { it in 0..0xffffffffL } else null)
                    val out = target(entry.name)
                    out.outputStream().buffered(256 * 1024).use { stream ->
                        if (entry.hasStream()) copyChecked(stream, seven::read)
                    }
                    budget.finishEntry()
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
                    } catch (error: java.io.EOFException) {
                        rethrowDirectGameCancellation(error)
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
                    val preflight = GameArchivePreflight(MAX_EXTRACT_ENTRIES, maxOutputBytes)
                    for (header in rar.fileHeaders)
                        preflight.entry(header.fileName, header.fullUnpackSize, !header.isDirectory)
                    rar.fileHeaders.forEach { header ->
                        visitEntry()
                        if (header.isDirectory) return@forEach
                        budget.beginEntry(header.fileName, header.fullUnpackSize, null)
                        val out = target(header.fileName.replace('\\', '/'))
                        out.outputStream().buffered(256 * 1024).use { stream ->
                            val capped = object : FilterOutputStream(stream) {
                                override fun write(value: Int) {
                                    budget.writeByte(stream, value)
                                }
                                override fun write(b: ByteArray, off: Int, len: Int) {
                                    budget.write(stream, b, off, len)
                                }
                            }
                            rar.extractFile(header, capped)
                        }
                        budget.finishEntry()
                    }
                }
            } catch (error: UnsupportedRarVersionException) {
                rethrowDirectGameCancellation(error)
                throw GameArchiveException("${archive.name}: unsupported RAR version")
            }
            "gz" -> {
                visitEntry()
                val name = archive.name.substringBeforeLast('.')
                budget.beginEntry(name, -1L, null)
                val out = target(name)
                archive.inputStream().buffered(256 * 1024).use { raw ->
                    gzipStream(raw).use { input ->
                        out.outputStream().use { stream -> copyChecked(stream, input::read) }
                    }
                }
                budget.finishEntry()
            }
            else -> throw GameArchiveException(archive.name)
        }
        checkInterrupted()
        files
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
        val format = GameSystems.extension(archiveName)
        if (format != "zip" && format != "7z" && format != "gz") return null
        val archiveSource = GameArchiveMediaSnapshot(media)
        return withGameRomStage(verifySource = { archiveSource.checkedSize() }) { transaction ->
            fun write(name: String, expectedSize: Long, input: InputStream, expectedCrc: Long? = null) {
                transaction.prepare(input, { GameArchivePaths(content).file(name) },
                    expectedSize, maxOutputBytes, expectedCrc, onProgress)
            }
            val fullExtractionFormats = setOf("cue", "gdi", "m3u", "iso", "wad", "iwad", "pwad", "pk3", "ipk3", "pak", "pk4")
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
            when (format) {
                "zip" -> ZipFile.builder().setSeekableByteChannel(MediaChannel(archiveSource)).get().use { zip ->
                    val files = boundedProbeEntries(zip.entries.asSequence())?.filterNot { it.isDirectory }
                        ?: return@use
                    if (files.any { it.isUnixSymlink }) throw GameArchiveException("Symbolic link in game archive")
                    validateArchivePaths(files) { it.name }
                    if (files.any { requiresFullExtraction(it.name) }) return@use
                    val rom = singleLaunchCandidate(files, systemId, originalPath) { it.name }
                        ?.takeIf { eligible(it.name) } ?: return@use
                    if (!zip.canReadGameEntry(rom)) return@use
                    write(rom.name, rom.size, zip.getInputStream(rom),
                        rom.crc.takeIf { it in 0..0xffffffffL })
                }
                "7z" -> SevenZFile.builder().setSeekableByteChannel(MediaChannel(archiveSource))
                    .setMaxMemoryLimitKiB(SEVEN_ZIP_PROBE_MEMORY_LIMIT_KIB).get().use { seven ->
                    val files = boundedProbeEntries(seven.entries.asSequence()) ?: return@use
                    val regular = files.filterNot { it.isDirectory || it.isAntiItem }
                    validateArchivePaths(regular) { it.name }
                    if (regular.any { requiresFullExtraction(it.name) }) return@use
                    val rom = singleLaunchCandidate(regular, systemId, originalPath) { it.name }
                        ?.takeIf { eligible(it.name) } ?: return@use
                    var first = seven.nextEntry
                    // Empty directory/file records have no compressed stream. Never
                    // advance past a preceding data stream in a solid archive.
                    while (first != null && !first.hasStream()) {
                        if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
                        first = seven.nextEntry
                    }
                    if (first == null || first.name != rom.name || first.isDirectory)
                        return@use
                    val source = object : InputStream() {
                        override fun read(): Int {
                            val byte = ByteArray(1)
                            return if (read(byte, 0, 1) < 0) -1 else byte[0].toInt() and 255
                        }
                        override fun read(bytes: ByteArray, off: Int, len: Int): Int =
                            seven.read(bytes, off, len)
                    }
                    write(rom.name, rom.size, source,
                        if (rom.hasCrc) rom.crcValue.takeIf { it in 0..0xffffffffL } else null)
                }
                "gz" -> {
                    val name = archiveName.substringBeforeLast('.')
                    if (eligible(name)) BoundedMediaInput(archiveSource, archiveSource.checkedSize()).buffered(128 * 1024).use { raw ->
                        write(name, -1L, gzipStream(raw), null)
                    }
                }
                else -> Unit
            }
            archiveSource.checkedSize()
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
    internal fun singleStageCacheStamp(stamp: String, systemId: String?, archiveName: String = ""): String {
        // Only gzip stages need invalidating after strict concatenated-stream verification.
        val version = if (GameSystems.extension(archiveName) == "gz") "single-gz-v4" else "single-v2"
        return "$version:$stamp:${systemId?.takeUnless { it.isBlank() || it == "auto" } ?: "auto"}"
    }

    internal fun <T> choose(items: List<T>, systemId: String?, originalPath: String?, name: (T) -> String): T? = items
        .filter { isLaunchCandidate(name(it), systemId, originalPath) }
        .minWithOrNull(compareBy({ rank(name(it)) },
            { name(it).count { c -> c == '/' || c == '\\' } },
            { name(it).replace('\\', '/').lowercase(Locale.ROOT) }))

    private fun rank(name: String): Int = when (GameSystems.extension(name)) {
        "m3u" -> 0
        "cue", "gdi" -> 1
        "chd", "pbp" -> 2
        "pk4" -> if (name.replace('\\', '/').substringAfterLast('/').lowercase(Locale.ROOT) in
            setOf("pak000.pk4", "demo00.pk4")) 3 else 4
        "pak" -> if (name.substringAfterLast('/').substringAfterLast('\\').equals("pak0.pak", true)) 3 else 4
        else -> 3
    }

    /** Lightweight listing of archive entry names; bounded to avoid giant untrusted indices. */
    fun names(fileName: String, media: SeekableMedia): List<String>? = when (GameSystems.extension(fileName)) {
        "zip" -> withArchiveMediaSnapshot(media) { source ->
            ZipFile.builder().setSeekableByteChannel(MediaChannel(source)).get().use { zip ->
                boundedProbeEntries(zip.entries.asSequence())?.filterNot { it.isDirectory }?.map { it.name }
            }
        }
        "7z" -> withArchiveMediaSnapshot(media) { source ->
            SevenZFile.builder().setSeekableByteChannel(MediaChannel(source))
                .setMaxMemoryLimitKiB(SEVEN_ZIP_PROBE_MEMORY_LIMIT_KIB).get().use { seven ->
                boundedProbeEntries(seven.entries.asSequence())?.filterNot { it.isDirectory || it.isAntiItem }?.map { it.name }
            }
        }
        "gz", "rar" -> listOf(fileName.substringBeforeLast('.'))
        else -> null
    }

    fun system(fileName: String, media: SeekableMedia): GameSystem? =
        probeOrNull { probe(fileName, media)?.system }

    /** A read-only channel over any source's file (device, USB, NAS). */
    internal class MediaChannel(source: GameArchiveMediaSnapshot) : SeekableByteChannel {
        constructor(media: SeekableMedia) : this(GameArchiveMediaSnapshot(media))
        private var position = 0L
        private var open = true
        private val scratch = MediaScratch(source)

        private fun checkOpen() {
            if (!open) throw java.nio.channels.ClosedChannelException()
        }
        override fun read(dst: ByteBuffer): Int {
            checkOpen()
            if (!dst.hasRemaining()) return 0
            if (dst.isReadOnly) throw java.nio.ReadOnlyBufferException()
            val size = scratch.size()
            if (position >= size) return -1
            val count = minOf(dst.remaining().toLong(), size - position, MEDIA_CHUNK.toLong()).toInt()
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
        override fun size(): Long { checkOpen(); return scratch.size() }
        override fun truncate(size: Long): SeekableByteChannel { checkOpen(); throw NonWritableChannelException() }
        override fun isOpen(): Boolean = open
        override fun close() {
            open = false
            scratch.clear()
        }
    }
}
