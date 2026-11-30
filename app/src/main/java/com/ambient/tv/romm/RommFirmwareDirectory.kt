package com.ambient.tv.romm

import com.ambient.tv.games.sameFirmwareFileSnapshot
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.NoSuchFileException
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.WRITE
import java.nio.file.attribute.BasicFileAttributes

/** Bind a suspended firmware transaction to the observed directory and file identities.
 * These are rechecks, not a filesystem-wide lock or a race-free unlink primitive. */
internal class RommFirmwareDirectory(private val directory: File) {
    private val initial = directoryAttributes()

    private fun directoryAttributes(): BasicFileAttributes =
        Files.readAttributes(directory.toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS).also {
            if (!it.isDirectory) throw IOException("Unsafe firmware directory")
        }

    fun check() {
        val current = directoryAttributes()
        val key = initial.fileKey()
        if (key != current.fileKey() || (key == null && initial.creationTime() != current.creationTime()))
            throw IOException("Firmware directory changed during transaction")
    }

    fun snapshot(file: File): BasicFileAttributes? {
        check()
        if (file.absoluteFile.parentFile != directory.absoluteFile)
            throw IOException("Firmware path is outside transaction directory")
        val result = try {
            Files.readAttributes(file.toPath(), BasicFileAttributes::class.java, NOFOLLOW_LINKS).also {
                if (!it.isRegularFile) throw IOException("Unsafe firmware file")
            }
        } catch (_: NoSuchFileException) {
            null
        }
        check()
        return result
    }

    fun checkFile(file: File, before: BasicFileAttributes?) {
        val after = snapshot(file)
        if (before == null && after == null) return
        if (before == null || after == null || !sameFirmwareFileSnapshot(before, after))
            throw IOException("Firmware file changed during transaction")
    }

    /** Never unlink a path in a directory observed to have been replaced. */
    fun cleanup(stage: File) {
        try {
            check()
        } catch (_: IOException) {
            return
        }
        Files.deleteIfExists(stage.toPath())
    }

    fun writeManifest(file: File, before: BasicFileAttributes?, bytes: ByteArray, checkActive: () -> Unit,
                      beforePublish: () -> Unit = {}) {
        if (bytes.isEmpty() || bytes.size > MAX_ROMM_CORE_RECORD_BYTES)
            throw IOException("Firmware manifest exceeds budget")
        checkActive()
        checkFile(file, before)
        val stage = Files.createTempFile(directory.toPath(), ".romm-firmware-manifest-", ".partial").toFile()
        var failure: Throwable? = null
        var published = false
        try {
            FileChannel.open(stage.toPath(), WRITE, NOFOLLOW_LINKS).use { channel ->
                val buffer = ByteBuffer.wrap(bytes)
                while (buffer.hasRemaining()) {
                    checkActive()
                    if (channel.write(buffer) <= 0) throw IOException("Cannot write firmware manifest")
                }
                channel.force(true)
            }
            val staged = snapshot(stage) ?: throw IOException("Missing firmware manifest stage")
            beforePublish()
            checkActive()
            checkFile(file, before)
            checkFile(stage, staged)
            if (staged.size() != bytes.size.toLong()) throw IOException("Firmware manifest stage size changed")
            // Compare the staged content after all external callbacks, using bounded scratch.
            Files.newInputStream(stage.toPath(), NOFOLLOW_LINKS).use { input ->
                val buffer = ByteArray(minOf(bytes.size, 8192))
                var offset = 0
                while (offset < bytes.size) {
                    checkActive()
                    val count = input.read(buffer, 0, minOf(buffer.size, bytes.size - offset))
                    if (count <= 0 || (0 until count).any { buffer[it] != bytes[offset + it] })
                        throw IOException("Firmware manifest stage content changed")
                    offset += count
                }
                if (input.read() != -1) throw IOException("Firmware manifest stage grew")
            }
            checkActive()
            checkFile(file, before)
            checkFile(stage, staged)
            Files.move(stage.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            published = true
        } catch (error: Throwable) {
            failure = error
            throw error
        } finally {
            try { if (!published) cleanup(stage) } catch (error: IOException) {
                if (failure == null) throw error else failure.addSuppressed(error)
            }
        }
    }
}
