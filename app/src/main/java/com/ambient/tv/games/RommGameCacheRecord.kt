package com.ambient.tv.games

import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.channels.ClosedByInterruptException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest

private const val ROMM_RECORD_VERSION = "romm-v2"
private const val ROMM_RECORD_MAX_BYTES = 16 * 1024
private val rommDigestPattern = Regex("[0-9a-f]{64}")

private fun checkRommInterrupted() {
    if (Thread.currentThread().isInterrupted) throw InterruptedIOException("RomM cache operation interrupted")
}

private fun rommRecordStamp(stamp: String): String {
    // The default UTF-8 conversion replaces malformed UTF-16 with '?', which
    // would alias distinct source identities. Reject rather than hash a replacement.
    val bytes = Charsets.UTF_8.newEncoder().encode(CharBuffer.wrap(stamp))
    val digest = MessageDigest.getInstance("SHA-256")
    digest.update(bytes)
    return digest.digest().joinToString("") { "%02x".format(it) }
}

private fun safeRommCacheName(name: String): Boolean =
    name.length <= ROMM_RECORD_MAX_BYTES && Charsets.UTF_8.newEncoder().canEncode(name) &&
        GameRomPreparer.safeRelativePath(name) == name && '/' !in name

private fun rommAttributes(file: File): BasicFileAttributes =
    Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS)

private fun optionalRommAttributes(file: File): BasicFileAttributes? = try {
    rommAttributes(file)
} catch (_: NoSuchFileException) {
    null
}

/** Observed path identity, not an atomic filesystem snapshot. Ignore access time. */
internal fun sameRommCacheSnapshot(before: BasicFileAttributes, after: BasicFileAttributes): Boolean =
    before.isRegularFile == after.isRegularFile && before.isDirectory == after.isDirectory &&
        before.isSymbolicLink == after.isSymbolicLink && before.isOther == after.isOther &&
        before.fileKey() == after.fileKey() && before.creationTime() == after.creationTime() &&
        before.lastModifiedTime() == after.lastModifiedTime() && before.size() == after.size()

private fun sameRommDirectoryIdentity(before: BasicFileAttributes, after: BasicFileAttributes): Boolean =
    // Creating the stage changes directory mtime; providers without birth time may
    // report that mtime as creationTime(). Only compare the observed directory key.
    before.isDirectory && after.isDirectory && before.fileKey() == after.fileKey()

private fun rommPayloadAttributes(main: File): BasicFileAttributes {
    if (!safeRommCacheName(main.name)) throw IOException("Invalid RomM cache name")
    val attrs = rommAttributes(main)
    if (!attrs.isRegularFile || attrs.size() !in 1L..GameRomPreparer.CACHE_LIMIT_BYTES)
        throw IOException("Invalid RomM cache record")
    return attrs
}

private fun encodeRommRecord(stamp: String, main: File, attrs: BasicFileAttributes): String =
    "$ROMM_RECORD_VERSION\n${rommRecordStamp(stamp)}\n${main.name}\n${attrs.size()}"

internal fun encodeRommGameCacheRecord(stamp: String, main: File): String {
    checkRommInterrupted()
    val attrs = rommPayloadAttributes(main)
    val record = encodeRommRecord(stamp, main, attrs)
    if (!sameRommCacheSnapshot(attrs, rommAttributes(main))) throw IOException("RomM cache payload changed")
    checkRommInterrupted()
    return record
}

private data class RommMarkerSnapshot(val lines: List<String>, val attrs: BasicFileAttributes)

private fun readRommMarker(marker: File): RommMarkerSnapshot? {
    checkRommInterrupted()
    return try {
        val path = marker.toPath()
        val before = rommAttributes(marker)
        if (!before.isRegularFile || before.size() !in 1L..ROMM_RECORD_MAX_BYTES.toLong()) return null
        val text = FileChannel.open(path, READ, NOFOLLOW_LINKS).use { channel ->
            val size = before.size()
            if (channel.size() != size) return null
            val bytes = ByteBuffer.allocate(size.toInt())
            while (bytes.hasRemaining()) {
                checkRommInterrupted()
                if (channel.read(bytes) <= 0) return null
            }
            checkRommInterrupted()
            if (channel.read(ByteBuffer.allocate(1)) != -1 || channel.size() != size) return null
            bytes.flip()
            Charsets.UTF_8.newDecoder().decode(bytes).toString()
        }
        checkRommInterrupted()
        if (!sameRommCacheSnapshot(before, rommAttributes(marker))) return null
        RommMarkerSnapshot(text.reader().buffered().use { it.readLines() }, before)
    } catch (error: ClosedByInterruptException) {
        Thread.currentThread().interrupt()
        throw InterruptedIOException("RomM cache read interrupted").apply { initCause(error) }
    } catch (error: InterruptedIOException) {
        throw error
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    } finally {
        checkRommInterrupted()
    }
}

/** Publish a complete marker atomically after the downloaded content has been validated. */
internal fun publishRommGameCacheRecord(folder: File, stamp: String, main: File) {
    checkRommInterrupted()
    val root = folder.absoluteFile
    val rootBefore = rommAttributes(root)
    if (!rootBefore.isDirectory || main.absoluteFile.parentFile != root)
        throw IOException("Unsafe RomM cache directory")
    val mainBefore = rommPayloadAttributes(main)
    val bytes = encodeRommRecord(stamp, main, mainBefore).toByteArray(Charsets.UTF_8)
    if (bytes.size > ROMM_RECORD_MAX_BYTES) throw IOException("RomM cache marker too large")
    val marker = File(root, ".complete")
    val markerBefore = optionalRommAttributes(marker)
    if (markerBefore != null && !markerBefore.isRegularFile) throw IOException("Unsafe RomM cache marker")
    val temporary = Files.createTempFile(root.toPath(), ".romm-record-", ".partial")
    try {
        val stageBefore = rommAttributes(temporary.toFile())
        if (!stageBefore.isRegularFile || stageBefore.size() != 0L) throw IOException("Unsafe RomM marker stage")
        FileChannel.open(temporary, WRITE, NOFOLLOW_LINKS).use { channel ->
            val buffer = ByteBuffer.wrap(bytes)
            while (buffer.hasRemaining()) {
                checkRommInterrupted()
                if (channel.write(buffer) <= 0) throw IOException("Incomplete RomM marker write")
            }
            channel.force(true)
        }
        val stageAfter = rommAttributes(temporary.toFile())
        if (!stageAfter.isRegularFile || stageBefore.fileKey() != stageAfter.fileKey() ||
            stageAfter.size() != bytes.size.toLong()) throw IOException("RomM marker stage changed")
        if (!sameRommDirectoryIdentity(rootBefore, rommAttributes(root)) ||
            !sameRommCacheSnapshot(mainBefore, rommAttributes(main)))
            throw IOException("RomM cache changed before publication")
        val markerAfter = optionalRommAttributes(marker)
        if (markerBefore == null && markerAfter != null ||
            markerBefore != null && (markerAfter == null || !sameRommCacheSnapshot(markerBefore, markerAfter)))
            throw IOException("RomM cache marker changed before publication")
        if (!sameRommCacheSnapshot(stageAfter, rommAttributes(temporary.toFile())))
            throw IOException("RomM marker stage changed before publication")
        checkRommInterrupted()
        Files.move(temporary, marker.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    } catch (error: ClosedByInterruptException) {
        Thread.currentThread().interrupt()
        throw InterruptedIOException("RomM cache write interrupted").apply { initCause(error) }
    } finally { Files.deleteIfExists(temporary) }
}

/** Keep old offline copies readable; new records bind the real downloaded byte count. */
internal fun readRommGameCacheRecord(folder: File, stamp: String, acceptCached: Boolean): File? {
    // Validate online identity before a cache miss can cause the caller to remove
    // an existing cache. Offline acceptance intentionally ignores the remote stamp.
    checkRommInterrupted()
    val expectedStamp = if (acceptCached) null else rommRecordStamp(stamp)
    return try {
        val rootBefore = rommAttributes(folder)
        if (!rootBefore.isDirectory) return null
        val marker = File(folder, ".complete")
        val snapshot = readRommMarker(marker) ?: return null
        val lines = snapshot.lines
        val versioned = lines.size == 4 && lines[0] == ROMM_RECORD_VERSION
        val legacy = lines.size == 2
        if (!versioned && !legacy) return null
        if (versioned) {
            if (!rommDigestPattern.matches(lines[1]) ||
                (expectedStamp != null && lines[1] != expectedStamp)) return null
        } else if (!acceptCached && lines[0] != stamp) return null
        val name = if (versioned) lines[2] else lines[1]
        if (!safeRommCacheName(name)) return null
        val main = File(folder, name)
        val before = rommPayloadAttributes(main)
        if (versioned && lines[3] != before.size().toString()) return null
        if (main.canonicalFile != File(folder.canonicalFile, name)) return null
        if (!sameRommCacheSnapshot(before, rommAttributes(main)) ||
            !sameRommCacheSnapshot(snapshot.attrs, rommAttributes(marker)) ||
            !sameRommCacheSnapshot(rootBefore, rommAttributes(folder))) return null
        main
    } catch (error: InterruptedIOException) {
        throw error
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    } finally {
        checkRommInterrupted()
    }
}
