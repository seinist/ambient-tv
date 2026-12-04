package com.ambient.tv.games

import com.ambient.tv.util.runBestEffort
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.COPY_ATTRIBUTES
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE

internal fun validGameStateSlotId(id: String): Boolean =
    id == "auto" || id == "undo" || (id.length in 2..20 && id[0] == 'm' &&
        id.substring(1).all { it in '0'..'9' } && id.substring(1).toLongOrNull() != null)

internal fun checkGameStateInterrupted() {
    if (Thread.currentThread().isInterrupted) throw InterruptedIOException("Save state interrupted")
}

/**
 * Recoverable replacement of the existing flat state/preview/metadata slot. GameStateStore
 * serializes its readers and writers. The directory is already validated by GameStorage.
 * This is a process-abort recovery contract, not a cross-process locking or power-loss guarantee.
 */
internal class GameStateSlotTransaction(
    directory: File,
    id: String,
    private val checkActive: () -> Unit = ::checkGameStateInterrupted,
) {
    private val root = directory.toPath().toAbsolutePath().normalize()
    init { require(validGameStateSlotId(id)) { "Invalid state slot id" } }
    private val slots = listOf("state", "jpg", "json").map { root.resolve("$id.$it") }
    private val preparing = root.resolve(".state-txn-$id.preparing")
    private val pending = root.resolve(".state-txn-$id.pending")
    private val committed = root.resolve(".state-txn-$id.committed")

    private fun directoryExists(path: Path): Boolean {
        if (Files.notExists(path, NOFOLLOW_LINKS)) return false
        if (!Files.isDirectory(path, NOFOLLOW_LINKS)) throw IOException("Unsafe state journal directory")
        return true
    }

    private fun regularExists(path: Path): Boolean {
        if (Files.notExists(path, NOFOLLOW_LINKS)) return false
        if (!Files.isRegularFile(path, NOFOLLOW_LINKS)) throw IOException("Unsafe state journal file")
        return true
    }

    private fun unlink(path: Path) { if (regularExists(path)) Files.delete(path) }
    private fun move(from: Path, to: Path) { Files.move(from, to, ATOMIC_MOVE, REPLACE_EXISTING) }
    private fun old(dir: Path, index: Int) = dir.resolve("old-$index")
    private fun fresh(dir: Path, index: Int) = dir.resolve("new-$index")

    private fun clean(dir: Path) {
        if (!directoryExists(dir)) return
        for (index in slots.indices) {
            unlink(old(dir, index))
            unlink(fresh(dir, index))
        }
        unlink(dir.resolve("mask"))
        unlink(dir.resolve("restore"))
        // Unexpected contents are not recursively removed.
        Files.delete(dir)
    }

    private fun retain(from: Path, to: Path) {
        if (!regularExists(from) || Files.size(from) > GameSaveFileIO.MAX_BYTES)
            throw IOException("Invalid state snapshot")
        try {
            Files.createLink(to, from)
        } catch (_: UnsupportedOperationException) {
            Files.copy(from, to, COPY_ATTRIBUTES, NOFOLLOW_LINKS)
        } catch (_: IOException) {
            Files.copy(from, to, COPY_ATTRIBUTES, NOFOLLOW_LINKS)
        }
        if (!regularExists(to)) throw IOException("Missing state snapshot")
    }

    private fun write(path: Path, bytes: ByteArray) {
        FileChannel.open(path, CREATE_NEW, WRITE, NOFOLLOW_LINKS).use { channel ->
            val buffer = ByteBuffer.wrap(bytes)
            while (buffer.position() < bytes.size) {
                checkActive()
                buffer.limit(minOf(bytes.size, buffer.position() + 64 * 1024))
                val count = channel.write(buffer)
                checkActive()
                if (count <= 0) throw IOException("Incomplete state stage")
            }
            checkActive()
            channel.force(true)
        }
        checkActive()
    }

    private fun prepare(payloads: List<ByteArray?>) {
        Files.createDirectory(preparing)
        var mask = 0
        for ((index, slot) in slots.withIndex()) {
            checkActive()
            if (regularExists(slot)) {
                retain(slot, old(preparing, index))
                mask = mask or (1 shl index)
            }
            payloads[index]?.let { write(fresh(preparing, index), it) }
        }
        write(preparing.resolve("mask"), byteArrayOf(mask.toByte()))
        checkActive()
        move(preparing, pending)
    }

    /** Restore the original set, leaving pending intact until all restore moves succeed. */
    fun recover() {
        if (!directoryExists(root)) return
        val present = listOf(preparing, pending, committed).count(::directoryExists)
        if (present > 1) throw IOException("Conflicting save state journals")
        clean(committed)
        clean(preparing)
        if (!directoryExists(pending)) return
        val maskPath = pending.resolve("mask")
        if (!regularExists(maskPath)) throw IOException("Missing state transaction mask")
        val mask = Files.newInputStream(maskPath, NOFOLLOW_LINKS).use { input ->
            val value = input.read()
            if (value !in 0..7 || input.read() != -1) throw IOException("Invalid state transaction mask")
            value
        }
        for (index in slots.indices) {
            val saved = old(pending, index)
            val exists = regularExists(saved)
            if (exists != (mask and (1 shl index) != 0) ||
                exists && Files.size(saved) > GameSaveFileIO.MAX_BYTES)
                throw IOException("Incomplete or oversized state transaction snapshot")
            regularExists(slots[index])
        }
        // Hide metadata until all original state bytes and preview have been restored.
        unlink(slots[2])
        val transfer = pending.resolve("restore")
        for (index in slots.indices) {
            if (mask and (1 shl index) != 0) {
                unlink(transfer)
                retain(old(pending, index), transfer)
                move(transfer, slots[index])
                // POSIX rename can be a no-op for two names of the same inode.
                unlink(transfer)
            } else unlink(slots[index])
        }
        move(pending, committed)
        clean(committed)
    }

    private fun mutate(payloads: List<ByteArray?>) {
        recover()
        if (!directoryExists(root)) throw IOException("Missing state directory")
        checkActive()
        try {
            prepare(payloads)
            unlink(slots[2])
            for (index in slots.indices) {
                checkActive()
                if (payloads[index] == null) unlink(slots[index])
                else move(fresh(pending, index), slots[index])
            }
            checkActive()
            move(pending, committed)
        } catch (failure: Exception) {
            try { recover() } catch (recovery: Exception) { failure.addSuppressed(recovery) }
            throw failure
        }
        // Cleanup is not part of commit. A later access retries it if needed.
        runBestEffort { clean(committed) }
    }

    fun replace(state: ByteArray, preview: ByteArray?, metadata: ByteArray) {
        require(state.isNotEmpty() && state.size.toLong() <= GameSaveFileIO.MAX_BYTES)
        require(preview == null || preview.size.toLong() <= GameSaveFileIO.MAX_BYTES)
        require(metadata.isNotEmpty() && metadata.size <= 64 * 1024)
        mutate(listOf(state, preview?.takeIf { it.isNotEmpty() }, metadata))
    }

    fun delete() = mutate(listOf(null, null, null))

    companion object {
        private const val PREFIX = ".state-txn-"
        private const val MAX_JOURNALS = 20_000

        fun recoverAll(directory: File) {
            val ids = linkedSetOf<String>()
            Files.newDirectoryStream(directory.toPath(), "$PREFIX*").use { stream ->
                for (path in stream) {
                    checkGameStateInterrupted()
                    val name = path.fileName.toString().removePrefix(PREFIX)
                    val id = name.substringBeforeLast('.', "")
                    val phase = name.substringAfterLast('.', "")
                    if (!validGameStateSlotId(id) || phase !in setOf("preparing", "pending", "committed"))
                        throw IOException("Invalid state journal name")
                    ids.add(id)
                    if (ids.size > MAX_JOURNALS) throw IOException("Too many state journals")
                }
            }
            for (id in ids) {
                checkGameStateInterrupted()
                GameStateSlotTransaction(directory, id).recover()
            }
        }
    }
}
