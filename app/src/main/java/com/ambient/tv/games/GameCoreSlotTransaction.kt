package com.ambient.tv.games

import com.ambient.tv.util.runBestEffort
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.COPY_ATTRIBUTES
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/** Recoverable four-file transaction in an app-private core slot, serialized by GameCoreManager. */
internal class GameCoreSlotTransaction(
    directory: File,
    coreId: String,
    private val checkActive: () -> Unit = {},
) {
    private val root = directory.toPath().toAbsolutePath().normalize()
    init { require(coreId.matches(Regex("[a-z0-9_]{1,128}"))) }
    private val active = root.resolve("${coreId}_libretro_android.so")
    private val info = root.resolve("$coreId.json")
    private val previous = root.resolve("${coreId}_libretro_android.previous.so")
    private val previousInfo = root.resolve("$coreId.previous.json")
    private val slots = listOf(active, previous, info, previousInfo)
    private val preparing = root.resolve(".core-$coreId.preparing")
    private val pending = root.resolve(".core-$coreId.pending")
    private val committed = root.resolve(".core-$coreId.committed")

    private fun directoryExists(path: Path): Boolean {
        if (Files.notExists(path, NOFOLLOW_LINKS)) return false
        if (!Files.isDirectory(path, NOFOLLOW_LINKS)) throw IOException("Invalid core transaction directory: $path")
        return true
    }

    private fun regularExists(path: Path): Boolean {
        if (Files.notExists(path, NOFOLLOW_LINKS)) return false
        if (!Files.isRegularFile(path, NOFOLLOW_LINKS)) throw IOException("Invalid core transaction file: $path")
        return true
    }

    private fun unlink(path: Path) { if (regularExists(path)) Files.delete(path) }
    private fun move(from: Path, to: Path) { Files.move(from, to, ATOMIC_MOVE, REPLACE_EXISTING) }
    private fun backup(dir: Path, index: Int) = dir.resolve("slot-$index")

    /** Reject obstructed/unknown journal entries before changing slots or discarding evidence. */
    private fun validateJournalContents(dir: Path) {
        val allowed = slots.indices.map { "slot-$it" }.toSet() + setOf("mask", "transfer")
        Files.newDirectoryStream(dir).use { entries ->
            for (entry in entries) {
                if (entry.fileName.toString() !in allowed || !regularExists(entry))
                    throw IOException("Invalid core transaction journal entry: $entry")
            }
        }
    }

    private fun clean(dir: Path) {
        if (!directoryExists(dir)) return
        validateJournalContents(dir)
        for (index in slots.indices) unlink(backup(dir, index))
        unlink(dir.resolve("mask"))
        unlink(dir.resolve("transfer"))
        Files.delete(dir)
    }

    /** Immutable old binaries are normally retained by link, without copying a large SO. */
    private fun retain(from: Path, to: Path) {
        try {
            Files.createLink(to, from)
        } catch (_: UnsupportedOperationException) {
            Files.copy(from, to, COPY_ATTRIBUTES, NOFOLLOW_LINKS)
        } catch (_: IOException) {
            Files.copy(from, to, COPY_ATTRIBUTES, NOFOLLOW_LINKS)
        }
        if (!regularExists(to)) throw IOException("Missing core transaction snapshot")
    }

    private fun publishCopy(from: Path, to: Path) {
        val transfer = pending.resolve("transfer")
        unlink(transfer)
        retain(from, transfer)
        move(transfer, to)
    }

    private fun prepare() {
        Files.createDirectory(preparing)
        var mask = 0
        for ((index, slot) in slots.withIndex()) {
            checkActive()
            if (regularExists(slot)) {
                retain(slot, backup(preparing, index))
                mask = mask or (1 shl index)
            }
        }
        Files.write(preparing.resolve("mask"), byteArrayOf(mask.toByte()))
        checkActive()
        move(preparing, pending)
    }

    /** Restore all original slots; keep the journal until every restore operation succeeds. */
    fun recover() {
        if (!directoryExists(root)) return
        clean(committed)
        clean(preparing)
        if (!directoryExists(pending)) return
        validateJournalContents(pending)
        val maskFile = pending.resolve("mask")
        if (!regularExists(maskFile)) throw IOException("Missing core transaction mask")
        val mask = Files.newInputStream(maskFile, NOFOLLOW_LINKS).use { input ->
            val value = input.read()
            if (value !in 0..15 || input.read() != -1) throw IOException("Invalid core transaction mask")
            value
        }
        // Validate the entire recovery set before touching any installed path.
        for (index in slots.indices) {
            if (regularExists(backup(pending, index)) != (mask and (1 shl index) != 0))
                throw IOException("Incomplete core transaction snapshot")
            regularExists(slots[index])
        }
        // Origins must never outlive a binary replacement during recovery.
        unlink(info)
        unlink(previousInfo)
        for (index in slots.indices) {
            if (mask and (1 shl index) != 0) publishCopy(backup(pending, index), slots[index])
            else unlink(slots[index])
        }
        move(pending, committed)
        clean(committed)
    }

    private fun mutate(block: () -> Unit) {
        recover()
        checkActive()
        try {
            prepare()
            block()
            checkActive()
            // Commit is one rename. A leftover committed directory never rolls back a successful update.
            move(pending, committed)
        } catch (failure: Exception) {
            try { recover() } catch (recovery: Exception) { failure.addSuppressed(recovery) }
            throw failure
        }
        // Cleanup is not part of commit. A later access retries it if needed.
        runBestEffort { clean(committed) }
    }

    private fun stagedPair(partial: File, stagedInfo: File): Pair<Path, Path> {
        val binary = partial.toPath().toAbsolutePath().normalize()
        val metadata = stagedInfo.toPath().toAbsolutePath().normalize()
        require(binary.parent == root && metadata.parent == root && binary != metadata &&
            binary !in slots && metadata !in slots)
        if (!regularExists(binary) || !regularExists(metadata)) throw IOException("Missing staged core installation")
        return binary to metadata
    }

    private fun replacePair(binary: Path, metadata: Path, target: Path, targetInfo: Path) {
        unlink(targetInfo)
        checkActive()
        move(binary, target)
        checkActive()
        move(metadata, targetInfo)
        checkActive()
    }

    fun install(partial: File, stagedInfo: File, backupActive: Boolean) {
        val (binary, metadata) = stagedPair(partial, stagedInfo)
        mutate {
            if (backupActive) {
                if (!regularExists(active)) throw IOException("Missing previous active core")
                unlink(previousInfo)
                checkActive()
                publishCopy(active, previous)
                checkActive()
                if (regularExists(info)) publishCopy(info, previousInfo)
                checkActive()
            }
            replacePair(binary, metadata, active, info)
        }
    }

    /** Migration owns staged copies; its legacy source remains intact until this commits. */
    fun importLegacy(partial: File, stagedInfo: File, previousSlot: Boolean) {
        val (binary, metadata) = stagedPair(partial, stagedInfo)
        mutate {
            if (previousSlot) replacePair(binary, metadata, previous, previousInfo)
            else replacePair(binary, metadata, active, info)
        }
    }

    /** Remove complete selected pairs under the same journal as install and rollback. */
    fun remove(activeSlot: Boolean, previousSlot: Boolean) {
        recover()
        if (!directoryExists(root) || (!activeSlot && !previousSlot)) return
        val selected = buildList {
            if (activeSlot) add(info to active)
            if (previousSlot) add(previousInfo to previous)
        }
        // Validate both selected pairs before deciding whether a journal is necessary.
        var present = false
        for ((metadata, binary) in selected) {
            if (regularExists(metadata)) present = true
            if (regularExists(binary)) present = true
        }
        if (!present) return
        mutate {
            for ((metadata, binary) in selected) {
                // Remove the origin before its binary, so an interrupted mutation cannot
                // advertise a file under stale metadata. Recovery restores both together.
                checkActive()
                unlink(metadata)
                checkActive()
                unlink(binary)
                checkActive()
            }
        }
    }

    fun rollback() {
        mutate {
            if (!regularExists(previous)) throw IOException("Missing rollback core")
            unlink(info)
            checkActive()
            move(previous, active)
            // POSIX rename can be a no-op when both names already refer to the same inode.
            unlink(previous)
            checkActive()
            if (regularExists(previousInfo)) move(previousInfo, info)
            unlink(previousInfo)
            checkActive()
        }
    }
}
