package com.ambient.tv.ui.player.backend

import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileLock

/** The root lock is held for the life of this process. A second process
 * falls back to one-pass rather than deleting another owner's private files. */
internal object HdrSceneStorage : HdrSceneStorageOwner()

internal open class HdrSceneStorageOwner(
    private val TOTAL_BYTES: Long = 64L * 1024 * 1024 * 1024,
    private val FREE_RESERVE: Long = 512L * 1024 * 1024,
) : AutoCloseable {
    private var root: File? = null
    private var lockFile: RandomAccessFile? = null
    private var owner: FileLock? = null
    private val reserved = linkedMapOf<File,Long>()

    @Synchronized fun initialize(directory: File): Boolean {
        val canonical = directory.canonicalFile
        if (root != null) return root == canonical && owner?.isValid == true
        if (!canonical.isDirectory && !canonical.mkdirs()) return false
        val file = RandomAccessFile(File(canonical,".owner"),"rw")
        val lock = try { file.channel.tryLock() } catch (_:Exception) { null }
        if (lock == null) { file.close();return false }
        root = canonical;lockFile = file;owner = lock
        canonical.listFiles().orEmpty().filter {
            it.isDirectory && it.name.startsWith("hdr-") && it.canonicalFile.parentFile == canonical &&
                !java.nio.file.Files.isSymbolicLink(it.toPath())
        }.forEach { stale ->
            if (!stale.deleteRecursively()) {
                // A failed cleanup counts against admission instead of
                // allowing unbounded snapshots on a full disk.
                reserved[stale] = TOTAL_BYTES
            }
        }
        return true
    }

    @Synchronized fun create(directory: File): File? {
        if (!initialize(directory)) return null
        val dir = java.nio.file.Files.createTempDirectory(root!!.toPath(),"hdr-").toFile()
        reserved[dir] = 0L
        return dir
    }

    @Synchronized fun reserve(run: File, bytes: Long): Boolean {
        val old = reserved[run] ?: return false
        if (old != 0L || bytes !in 1..TOTAL_BYTES) return false
        var available = TOTAL_BYTES
        var pendingDisk = 0L
        for ((dir,amount) in reserved) {
            if (amount > available) return false
            available -= amount
            pendingDisk += (amount-File(dir,"source.media").length()).coerceAtLeast(0L)
        }
        if (bytes > available || bytes > run.usableSpace-FREE_RESERVE-pendingDisk) return false
        reserved[run] = bytes
        return true
    }

    @Synchronized override fun close() {
        // Used by tests; production holds the root for process lifetime.
        check(reserved.isEmpty()) { "Active HDR storage owners" }
        owner?.release()
        lockFile?.close()
        owner=null;lockFile=null;root=null
    }

    @Synchronized fun discard(run: File) {
        val canonical = run.canonicalFile
        if (canonical.parentFile != root || !canonical.name.startsWith("hdr-")) return
        if (canonical.deleteRecursively()) reserved.remove(canonical)
        else reserved[canonical] = maxOf(reserved[canonical] ?: 0L,File(canonical,"source.media").length())
    }
}
