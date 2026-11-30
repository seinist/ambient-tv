package com.ambient.tv.games

import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.ByteBuffer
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

private fun readCacheMarker(marker: File, maxBytes: Int): String {
    if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
    val markerPath = File(marker.absoluteFile.parentFile!!.canonicalFile, marker.name)
    val length = marker.length()
    if (!marker.isFile || marker.canonicalFile != markerPath || length !in 1L..maxBytes.toLong())
        throw IOException("Invalid game cache marker")
    val bytes = ByteArray(length.toInt())
    DataInputStream(marker.inputStream().buffered()).use { input ->
        input.readFully(bytes)
        if (input.read() != -1) throw IOException("Game cache marker changed")
    }
    return Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
}

/** A completion record is trusted only if every recorded file still has its exact byte count. */
internal fun readGameCacheManifest(marker: File, root: File, stamp: String, maxEntries: Int): List<File>? = try {
    val canonical = cacheManifestRoot(root)
    val lines = readCacheMarker(marker, MAX_CACHE_MANIFEST_BYTES).lineSequence().iterator()
    if (!lines.hasNext() || lines.next() != stamp) throw IOException("Stale game cache marker")
    val paths = HashSet<String>()
    val files = ArrayList<File>()
    while (lines.hasNext()) {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
        if (files.size >= maxEntries) throw IOException("Too many cached game files")
        val fields = lines.next().split('\t', limit = 2)
        if (fields.size != 2 || !paths.add(fields[0].lowercase(Locale.ROOT))) throw IOException("Invalid game cache record")
        val file = manifestFile(canonical, fields[0])
        val expected = fields[1].toLongOrNull()
        if (expected == null || expected < 0L || expected != file.length()) throw IOException("Cached game length changed")
        files.add(File(root, fields[0]))
    }
    files.takeIf { it.isNotEmpty() }
} catch (error: InterruptedIOException) {
    throw error
} catch (_: IOException) {
    null
} catch (_: SecurityException) {
    null
}

/** Publish the marker only after validating all output files; a failed write leaves no partial record. */
internal fun writeGameCacheManifest(marker: File, root: File, stamp: String, files: List<File>, maxEntries: Int) {
    if (files.size !in 1..maxEntries || stamp.contains('\n') || stamp.contains('\r')) throw IOException("Invalid game cache manifest")
    val canonical = cacheManifestRoot(root)
    val paths = HashSet<String>()
    val text = StringBuilder(stamp)
    var bytes = stamp.toByteArray(Charsets.UTF_8).size.toLong()
    for (file in files) {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
        val relative = file.absoluteFile.toRelativeString(root.absoluteFile).replace(File.separatorChar, '/')
        val verified = manifestFile(canonical, relative)
        if (!paths.add(relative.lowercase(Locale.ROOT))) throw IOException("Duplicate cached game file: $relative")
        val line = "\n$relative\t${verified.length()}"
        bytes += line.toByteArray(Charsets.UTF_8).size
        if (bytes > MAX_CACHE_MANIFEST_BYTES) throw IOException("Game cache manifest exceeds size limit")
        text.append(line)
    }
    val partial = File.createTempFile(".game-manifest-", ".tmp", marker.parentFile)
    try {
        partial.writeText(text.toString())
        if (!partial.renameTo(marker)) throw IOException("Cannot publish game cache manifest")
    } finally { partial.delete() }
}

/** Both the old three-line marker and the new manifest must point inside content/. */
internal fun readSingleStageCacheRecord(marker: File, content: File, stamp: String): File? = try {
    val canonical = cacheManifestRoot(content)
    val lines = readCacheMarker(marker, 16 * 1024).lines()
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
    val length = file.length()
    if (length <= 0L || sizeText.toLongOrNull() != length) throw IOException("Invalid single game cache length")
    File(content, relative)
} catch (error: InterruptedIOException) {
    throw error
} catch (_: IOException) {
    null
} catch (_: SecurityException) {
    null
}
