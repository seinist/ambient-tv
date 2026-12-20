package com.ambient.tv.games

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.Log
import com.ambient.tv.data.files.FileAccess
import com.ambient.tv.data.files.FileSource
import com.ambient.tv.data.files.ManagedGameContentSource
import com.ambient.tv.util.runBestEffort
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.Closeable
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/** Host-owned FD descriptor. The frontend receives the same PFD at handoff;
 * this model never detaches, duplicates or reads the underlying file.
 */
data class GameVirtualFile(val path: String, val fileDescriptor: ParcelFileDescriptor)

/**
 * One open, read-only libretro content mount. No full ROM copy is made in storage or RAM.
 * FDs are owned by LibretroDroid after it detaches them; until then this
 * object closes them on cancellation. Each proxy's onRelease closes its remote connection.
 */
class GameDirectContent internal constructor(
    val virtualFiles: List<GameVirtualFile>,
    val bytes: Long,
) : Closeable {
    constructor(virtualFile: GameVirtualFile, bytes: Long) : this(listOf(virtualFile), bytes)

    override fun close() {
        // GLRetroView detaches descriptors when its native VFS takes ownership.
        // Closing detached PFDs is harmless; native VFSFile objects close the original FDs.
        virtualFiles.forEach { runBestEffort { it.fileDescriptor.close() } }
    }
}

internal data class GameDirectRequest(val path: String, val virtualPath: String, val expectedBytes: Long? = null)

@Singleton
class GameDirectAccess @Inject constructor(
    @ApplicationContext private val context: Context,
    private val files: FileAccess,
) {
    fun open(source: FileSource, path: String, virtualPath: String): GameDirectContent =
        openAll(source, listOf(GameDirectRequest(path, virtualPath)))

    /** All tracks in a disc share one worker and at most four cached blocks plus one scratch block. */
    internal fun openAll(
        source: FileSource,
        requests: List<GameDirectRequest>,
        checkActive: () -> Unit = {},
    ): GameDirectContent {
        fun active() = checkGameDirectOpenActive(checkActive)
        active()
        require(requests.isNotEmpty() && requests.size <= 9)
        require(requests.map { it.virtualPath }.distinct().size == requests.size)
        val parts = ArrayList<GameDirectContent>(requests.size)
        val worker = if (source.kind == "local" || ManagedGameContentSource.owns(source)) null else HandlerThread("game-rom-reads")
        val lifetime = worker?.let { thread -> GameDirectMountLifetime { thread.quitSafely() } }
        try {
            worker?.start()
            active()
            val handler = worker?.let { Handler(it.looper) }
            active()
            val cache = GameDirectReadCache()
            var bytes = 0L
            for (request in requests) {
                active()
                val part = if (handler == null) openLocal(source, request, ::active) else
                    openRemote(source, request, handler, cache, checkNotNull(lifetime), ::active)
                parts += part
                active()
                if (request.expectedBytes != null && part.bytes != request.expectedBytes)
                    throw IOException("Game source size changed during direct launch")
                if (part.bytes > Long.MAX_VALUE - bytes) throw IOException("Direct ROM size overflow")
                bytes += part.bytes
            }
            active()
            return GameDirectContent(parts.flatMap { it.virtualFiles }, bytes)
        } catch (error: Throwable) {
            cleanupGameDirectPreservingInterrupt {
                parts.forEach { part -> runBestEffort { part.close() } }
            }
            throw error
        } finally {
            cleanupGameDirectPreservingInterrupt { lifetime?.close() }
        }
    }

    private fun openLocal(
        source: FileSource, request: GameDirectRequest, active: () -> Unit,
    ): GameDirectContent {
        var descriptor: ParcelFileDescriptor? = null
        try {
            active()
            val opened = if (ManagedGameContentSource.owns(source)) {
                // The installer and preparer hold storageLock during handoff. The read-only
                // open descriptor keeps its inode alive even if a later repair replaces it.
                val file = ManagedGameContentSource.resolve(context, request.path)
                if (!file.isFile || file.name.startsWith(".")) throw IOException("Invalid managed game file")
                active()
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            } else {
                val uri = files.uri(source, request.path)
                active()
                context.contentResolver.openFileDescriptor(uri, "r")
            }
            descriptor = opened
            active()
            if (opened == null) throw IOException("Document provider did not return a descriptor")
            Os.lseek(opened.fileDescriptor, 0L, OsConstants.SEEK_CUR)
            active()
            val length = Os.fstat(opened.fileDescriptor).st_size
            active()
            if (length <= 0L) throw IOException("Document has no seekable length")
            return GameDirectContent(GameVirtualFile(request.virtualPath, opened), length)
        } catch (error: Throwable) {
            cleanupGameDirectPreservingInterrupt { runBestEffort { descriptor?.close() } }
            throwGameDirectOpenFailure("Original document is not seekable", error)
        }
    }

    private fun openRemote(
        source: FileSource, request: GameDirectRequest, handler: Handler,
        cache: GameDirectReadCache, lifetime: GameDirectMountLifetime, active: () -> Unit,
    ): GameDirectContent {
        active()
        val media = try { files.open(source, request.path) } catch (error: Throwable) {
            throwGameDirectOpenFailure("Cannot open a seekable ROM source", error)
        }
        var lease: Closeable? = null
        var release: Closeable? = null
        var descriptor: ParcelFileDescriptor? = null
        try {
            active()
            lease = lifetime.retain()
            val reader = GameReadWindows(media, cache)
            active()
            if (reader.size <= 0L) throw IOException("Remote ROM has no known size")
            val ownedLease = lease
            val ownedRelease = GameDirectCloseOnce {
                try { reader.close() } finally {
                    try { media.close() } finally { ownedLease.close() }
                }
            }
            release = ownedRelease
            val callback = object : ProxyFileDescriptorCallback() {
                override fun onGetSize(): Long = reader.size
                override fun onRead(offset: Long, size: Int, data: ByteArray): Int = try {
                    reader.read(offset, data, size)
                } catch (error: Exception) {
                    throw ErrnoException("Game ROM read", OsConstants.EIO).apply { initCause(error) }
                }
                override fun onWrite(offset: Long, size: Int, data: ByteArray): Int =
                    throw ErrnoException("Game ROM is read-only", OsConstants.EROFS)
                override fun onRelease() {
                    // A failed remote close must not kill the worker shared by other tracks.
                    try { ownedRelease.close() } catch (error: Exception) {
                        Log.w("GameDirectAccess", "Remote ROM proxy close failed", error)
                    }
                }
            }
            active()
            val storage = context.getSystemService(StorageManager::class.java)
            active()
            if (storage == null) throw IOException("StorageManager unavailable")
            val opened = storage.openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY, callback, handler)
            descriptor = opened
            active()
            return GameDirectContent(GameVirtualFile(request.virtualPath, opened), reader.size)
        } catch (error: Throwable) {
            cleanupGameDirectPreservingInterrupt {
                runBestEffort { descriptor?.close() }
                if (release != null) runBestEffort { release.close() }
                else {
                    runBestEffort { media.close() }
                    runBestEffort { lease?.close() }
                }
            }
            throwGameDirectOpenFailure("Cannot open a seekable ROM proxy", error)
        }
    }
}
