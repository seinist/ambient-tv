package com.ambient.tv.games

import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.channels.ClosedByInterruptException
import java.nio.channels.FileChannel
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption.READ
import java.util.Locale

private const val MAX_CACHE_MANIFEST_BYTES = 8 * 1024 * 1024
private const val MAX_CACHE_MANIFEST_PATH_BYTES = 4096

private fun cacheManifestRoot(root: File): File {
    val parent = root.absoluteFile.parentFile?.canonicalFile ?: throw IOException("Missing game cache parent")
    val expected = File(parent, root.name)
    if (!expected.isDirectory || expected.canonicalFile != expected) throw IOException("Unsafe game cache root")
    return expected
}

private fun manifestFile(root: File, path: String): File {
    if (GameRomPreparer.safeRelativePath(path) != path || path.toByteArray(Charsets.UTF_8).size > MAX_CACHE_MANIFEST_PATH_BYTES)
        throw IOException("Unsafe game cache path: $path")
    val file = File(root, path)
    if (!file.isFile || file.canonicalFile != file) throw IOException("Missing or unsafe cached game file: $path")
    return file
}

private fun checkCacheMarkerInterrupt() {
    if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
}

private fun readCacheMarker(marker: GameCacheManifestMarker, maxBytes: Int): String {
    checkCacheMarkerInterrupt()
    marker.verify()
    try {
        val text = FileChannel.open(marker.path, READ, NOFOLLOW_LINKS).use { channel ->
            val length = channel.size()
            checkCacheMarkerInterrupt()
            if (length !in 1L..maxBytes.toLong() || length != marker.length) throw IOException("Invalid game cache marker")
            val bytes = ByteBuffer.allocate(length.toInt())
            while (bytes.hasRemaining()) {
                checkCacheMarkerInterrupt()
                val count = channel.read(bytes)
                checkCacheMarkerInterrupt()
                if (count <= 0) throw IOException("Game cache marker changed")
            }
            checkCacheMarkerInterrupt()
            val eof = channel.read(ByteBuffer.allocate(1))
            checkCacheMarkerInterrupt()
            val finalLength = channel.size()
            checkCacheMarkerInterrupt()
            if (eof != -1 || finalLength != length)
                throw IOException("Game cache marker changed")
            checkCacheMarkerInterrupt()
            bytes.flip()
            val result = Charsets.UTF_8.newDecoder().decode(bytes).toString()
            checkCacheMarkerInterrupt()
            result
        }
        marker.verify()
        return text
    } catch (error: ClosedByInterruptException) {
        throw InterruptedIOException().apply { initCause(error) }
    }
}

/** A completion record is trusted only if every recorded file still has its exact byte count. */
internal fun readGameCacheManifest(marker: File, root: File, stamp: String, maxEntries: Int): List<File>? =
    readGameCacheManifestRecord(marker, root, maxEntries) { it == stamp }?.files

internal data class GameCacheManifestRecord(val stamp: String, val files: List<File>)

/** Read and validate a versioned marker once, rejecting stale identities before inspecting files. */
internal fun readGameCacheManifestRecord(
    marker: File, root: File, maxEntries: Int, acceptStamp: (String) -> Boolean,
): GameCacheManifestRecord? = try {
    checkCacheMarkerInterrupt()
    val directory = GameCacheManifestDirectory(root)
    val canonical = directory.real.toFile()
    val observed = GameCacheManifestMarker(marker)
    val lines = readCacheMarker(observed, MAX_CACHE_MANIFEST_BYTES).lineSequence().iterator()
    val stamp = if (lines.hasNext()) lines.next() else throw IOException("Missing game cache stamp")
    if (!acceptStamp(stamp)) throw IOException("Stale game cache marker")
    checkCacheMarkerInterrupt()
    directory.verify()
    observed.verify()
    val paths = GameArchivePathIndex()
    val files = ArrayList<File>()
    val identities = ArrayList<GameCacheManifestFile>()
    while (lines.hasNext()) {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
        if (files.size >= maxEntries) throw IOException("Too many cached game files")
        val fields = lines.next().split('\t', limit = 2)
        if (fields.size != 2) throw IOException("Invalid game cache record")
        paths.add(fields[0])
        val file = manifestFile(canonical, fields[0])
        val identity = GameCacheManifestFile(file.toPath(), requireCanonical = true)
        val expected = fields[1].toLongOrNull()
        if (expected == null || expected < 0L || expected != identity.length) throw IOException("Cached game length changed")
        identities.add(identity)
        files.add(File(root, fields[0]))
    }
    for (identity in identities) identity.verify()
    directory.verify()
    observed.verify()
    checkCacheMarkerInterrupt()
    if (files.isEmpty()) null else GameCacheManifestRecord(stamp, files)
} catch (error: InterruptedIOException) {
    throw error
} catch (_: IOException) {
    checkCacheMarkerInterrupt()
    null
} catch (_: SecurityException) {
    checkCacheMarkerInterrupt()
    null
}

private fun cacheStampBytes(stamp: String): Int {
    if (stamp.length > MAX_CACHE_MANIFEST_BYTES || '\n' in stamp || '\r' in stamp)
        throw IOException("Invalid game cache manifest stamp")
    val bytes = Charsets.UTF_8.newEncoder().encode(CharBuffer.wrap(stamp)).remaining()
    if (bytes > MAX_CACHE_MANIFEST_BYTES) throw IOException("Game cache manifest exceeds size limit")
    return bytes
}

/** Publish the marker only after validating all output files; a failed write leaves no partial record. */
internal fun writeGameCacheManifest(marker: File, root: File, stamp: String, files: List<File>, maxEntries: Int) =
    writeGameCacheManifestRecord(marker, root, stamp, files, maxEntries)

private fun writeGameCacheManifestRecord(
    marker: File, root: File, stamp: String, files: List<File>, maxEntries: Int,
    observedMarker: GameCacheManifestMarker? = null,
    observedDirectory: GameCacheManifestDirectory? = null,
    expectedLengths: Map<String, Long>? = null,
) {
    checkCacheMarkerInterrupt()
    if (files.size !in 1..maxEntries) throw IOException("Invalid game cache manifest")
    var bytes = cacheStampBytes(stamp).toLong()
    checkCacheMarkerInterrupt()
    val directory = observedDirectory ?: GameCacheManifestDirectory(root)
    directory.verify()
    val canonical = directory.real.toFile()
    val publication = observedMarker ?: GameCacheManifestMarker(marker, writable = true)
    publication.verify()
    val paths = GameArchivePathIndex()
    val identities = ArrayList<GameCacheManifestFile>()
    val text = StringBuilder(stamp)
    for (file in files) {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
        val relative = file.absoluteFile.toRelativeString(root.absoluteFile).replace(File.separatorChar, '/')
        if (identities.size >= maxEntries) throw IOException("Too many cached game files")
        paths.add(relative)
        val verified = manifestFile(canonical, relative)
        val identity = GameCacheManifestFile(verified.toPath(), requireCanonical = true)
        if (expectedLengths != null && expectedLengths[relative] != identity.length)
            throw IOException("Cached game length changed")
        identities.add(identity)
        val line = "\n$relative\t${identity.length}"
        bytes += line.toByteArray(Charsets.UTF_8).size
        if (bytes > MAX_CACHE_MANIFEST_BYTES) throw IOException("Game cache manifest exceeds size limit")
        text.append(line)
    }
    if (identities.isEmpty() || (expectedLengths != null && identities.size != expectedLengths.size))
        throw IOException("Invalid game cache manifest")
    publication.publish(text.toString().toByteArray(Charsets.UTF_8)) {
        directory.verify()
        for (identity in identities) identity.verify()
        directory.verify()
    }
}

/** Both the old three-line marker and the new manifest must point inside content/. */
internal fun readSingleStageCacheRecord(marker: File, content: File, stamp: String): File? = try {
    checkCacheMarkerInterrupt()
    val directory = GameCacheManifestDirectory(content)
    val canonical = directory.real.toFile()
    val observed = GameCacheManifestMarker(marker)
    val lines = readCacheMarker(observed, 16 * 1024).lines()
    if (lines.firstOrNull() != stamp) throw IOException("Stale single game cache")
    val (relative, sizeText) = when (lines.size) {
        2 -> {
            val fields = lines[1].split('\t', limit = 2)
            if (fields.size != 2) throw IOException("Invalid single game cache")
            fields[0] to fields[1]
        }
        3 -> {
            if (!lines[1].startsWith("content/")) throw IOException("Invalid legacy single game cache path")
            lines[1].removePrefix("content/") to lines[2]
        }
        else -> throw IOException("Invalid single game cache")
    }
    val file = manifestFile(canonical, relative)
    val identity = GameCacheManifestFile(file.toPath(), requireCanonical = true)
    if (identity.length <= 0L || sizeText.toLongOrNull() != identity.length)
        throw IOException("Invalid single game cache length")
    identity.verify()
    directory.verify()
    observed.verify()
    checkCacheMarkerInterrupt()
    File(content, relative)
} catch (error: InterruptedIOException) {
    throw error
} catch (_: IOException) {
    checkCacheMarkerInterrupt()
    null
} catch (_: SecurityException) {
    checkCacheMarkerInterrupt()
    null
}

internal data class EngineCacheAsset(val path: String, val size: Long, val modified: Long)

/** Stable source identity; validate the entire path graph before touching the old cache. */
internal class EngineCacheSnapshot(assets: List<EngineCacheAsset>) {
    val entries = assets.sortedBy { it.path }
    val legacyStamp: String
    val stamp: String
    init {
        if (entries.size !in 1..4096) throw IOException("Invalid engine cache entry count")
        val paths = GameArchivePathIndex()
        val text = StringBuilder()
        var bytes = 0L
        for (asset in entries) {
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
            if (asset.size < 0 || GameRomPreparer.safeRelativePath(asset.path) != asset.path)
                throw IOException("Invalid engine asset path or size: ${asset.path}")
            paths.add(asset.path)
            val line = "${asset.path}\t${asset.size}\t${asset.modified}"
            bytes += line.toByteArray(Charsets.UTF_8).size + if (text.isEmpty()) 0 else 1
            if (bytes > MAX_CACHE_MANIFEST_BYTES) throw IOException("Engine cache manifest exceeds size limit")
            if (text.isNotEmpty()) text.append('\n')
            text.append(line)
        }
        legacyStamp = text.toString()
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(legacyStamp.toByteArray(Charsets.UTF_8))
        stamp = "engine-v2:" + digest.joinToString("") { "%02x".format(Locale.ROOT, it) }
    }

    /** Ignore unrecorded core-created config files, but require every source asset exactly once. */
    fun matches(marker: File, content: File): Boolean {
        val recorded = readGameCacheManifest(marker, content, stamp, 4096)
        if (recorded != null) {
            val expected = entries.associate { it.path to it.size }
            return recorded.size == expected.size && recorded.all {
                expected[it.relativeTo(content).invariantSeparatorsPath] == it.length()
            }
        }
        // Existing caches use the literal sorted source metadata as their marker.
        val legacy = try {
            val directory = GameCacheManifestDirectory(content)
            val observed = GameCacheManifestMarker(marker, writable = true)
            if (readCacheMarker(observed, MAX_CACHE_MANIFEST_BYTES) != legacyStamp) return false
            val files = verifiedFiles(content)
            directory.verify()
            observed.verify()
            Triple(files, observed, directory)
        } catch (error: InterruptedIOException) {
            throw error
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        } ?: return false
        writeGameCacheManifestRecord(marker, content, stamp, legacy.first, 4096,
            legacy.second, legacy.third, entries.associate { it.path to it.size })
        return true
    }

    private fun verifiedFiles(content: File): List<File> {
        val root = cacheManifestRoot(content)
        return entries.map { asset ->
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
            val file = manifestFile(root, asset.path)
            if (file.length() != asset.size) throw IOException("Engine asset size changed: ${asset.path}")
            File(content, asset.path)
        }
    }

    fun publish(marker: File, content: File) {
        checkCacheMarkerInterrupt()
        val directory = GameCacheManifestDirectory(content)
        writeGameCacheManifestRecord(marker, content, stamp, verifiedFiles(content), 4096,
            observedDirectory = directory, expectedLengths = entries.associate { it.path to it.size })
    }
}

/** A normal ROM/archive copy records its actual local size, even if the source cannot report it. */
internal fun copiedGameCacheMatches(marker: File, main: File, sourceStamp: String, expectedSize: Long): Boolean {
    val root = main.absoluteFile.parentFile ?: return false
    val stamp = "copy-v1:$sourceStamp"
    val recorded = readGameCacheManifest(marker, root, stamp, 1)
    if (recorded != null) {
        return recorded.singleOrNull() == main.absoluteFile && main.length() > 0L &&
            (expectedSize <= 0L || main.length() == expectedSize)
    }
    // Legacy records contain only source metadata, so a known size is required to migrate safely.
    if (expectedSize <= 0L) return false
    val legacy = try {
        val directory = GameCacheManifestDirectory(root)
        val observed = GameCacheManifestMarker(marker, writable = true)
        if (readCacheMarker(observed, 256) != sourceStamp ||
            manifestFile(directory.real.toFile(), main.name).length() != expectedSize) return false
        directory.verify()
        observed.verify()
        observed to directory
    } catch (error: InterruptedIOException) {
        throw error
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    } ?: return false
    writeGameCacheManifestRecord(marker, root, stamp, listOf(main.absoluteFile), 1,
        legacy.first, legacy.second, mapOf(main.name to expectedSize))
    return true
}

internal fun publishCopiedGameCache(marker: File, main: File, sourceStamp: String) {
    checkCacheMarkerInterrupt()
    val root = main.absoluteFile.parentFile ?: throw IOException("Missing game cache directory")
    if (main.length() <= 0L) throw IOException("Empty cached game")
    writeGameCacheManifest(marker, root, "copy-v1:$sourceStamp", listOf(main.absoluteFile), 1)
}
