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
import com.ambient.tv.data.files.SeekableMedia
import com.swordfish.libretrodroid.VirtualFile
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.Closeable
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * One open, read-only libretro content mount. No full ROM copy is made in storage or RAM.
 * FDs are owned by LibretroDroid after it detaches them; until then this
 * object closes them on cancellation. Each proxy's onRelease closes its remote connection.
 */
class GameDirectContent internal constructor(
    val virtualFiles: List<VirtualFile>,
    val bytes: Long,
) : Closeable {
    constructor(virtualFile: VirtualFile, bytes: Long) : this(listOf(virtualFile), bytes)

    override fun close() {
        // GLRetroView detaches descriptors when its native VFS takes ownership.
        // Closing detached PFDs is harmless; native VFSFile objects close the original FDs.
        virtualFiles.forEach { runCatching { it.fileDescriptor.close() } }
    }
}

/** One file's immutable advertised size and identity in the shared mount cache. */
internal class GameReadWindows(
    private val media: SeekableMedia,
    private val cache: GameDirectReadCache,
) : Closeable {
    constructor(media: SeekableMedia, blockBytes: Int = 256 * 1024, maxBlocks: Int = 4) :
        this(media, GameDirectReadCache(blockBytes, maxBlocks))

    val size: Long = media.size.also { require(it >= 0L) }
    private val owner = Any()
    private var closed = false

    @Synchronized
    fun read(offset: Long, into: ByteArray, requested: Int): Int {
        if (closed) throw IOException("ROM read window closed")
        return cache.read(owner, media, size, offset, into, requested)
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        cache.release(owner)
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
        checkActive()
        require(requests.isNotEmpty() && requests.size <= 9)
        require(requests.map { it.virtualPath }.distinct().size == requests.size)
        val parts = ArrayList<GameDirectContent>(requests.size)
        val worker = if (source.kind == "local") null else HandlerThread("game-rom-reads")
        val lifetime = worker?.let { thread -> GameDirectMountLifetime { thread.quitSafely() } }
        try {
            worker?.start()
            val handler = worker?.let { Handler(it.looper) }
            val cache = GameDirectReadCache()
            var bytes = 0L
            for (request in requests) {
                checkActive()
                val part = if (handler == null) openLocal(source, request) else
                    openRemote(source, request, handler, cache, checkNotNull(lifetime))
                parts += part
                checkActive()
                if (request.expectedBytes != null && part.bytes != request.expectedBytes)
                    throw IOException("Game source size changed during direct launch")
                if (part.bytes > Long.MAX_VALUE - bytes) throw IOException("Direct ROM size overflow")
                bytes += part.bytes
            }
            checkActive()
            return GameDirectContent(parts.flatMap { it.virtualFiles }, bytes)
        } catch (error: Throwable) {
            parts.forEach { part -> runCatching { part.close() } }
            throw error
        } finally {
            lifetime?.close()
        }
    }

    private fun openLocal(source: FileSource, request: GameDirectRequest): GameDirectContent {
        val descriptor = context.contentResolver.openFileDescriptor(files.uri(source, request.path), "r")
            ?: throw IOException("Document provider did not return a descriptor")
        try {
            Os.lseek(descriptor.fileDescriptor, 0L, OsConstants.SEEK_CUR)
            val length = Os.fstat(descriptor.fileDescriptor).st_size
            if (length <= 0L) throw IOException("Document has no seekable length")
            return GameDirectContent(VirtualFile(request.virtualPath, descriptor), length)
        } catch (error: Throwable) {
            runCatching { descriptor.close() }
            if (error !is Exception) throw error
            throw IOException("Original document is not seekable", error)
        }
    }

    private fun openRemote(
        source: FileSource, request: GameDirectRequest, handler: Handler,
        cache: GameDirectReadCache, lifetime: GameDirectMountLifetime,
    ): GameDirectContent {
        val media = files.open(source, request.path)
        var lease: Closeable? = null
        var release: Closeable? = null
        var descriptor: ParcelFileDescriptor? = null
        try {
            lease = lifetime.retain()
            val reader = GameReadWindows(media, cache)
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
            val storage = context.getSystemService(StorageManager::class.java)
                ?: throw IOException("StorageManager unavailable")
            val opened = storage.openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY, callback, handler)
            descriptor = opened
            return GameDirectContent(VirtualFile(request.virtualPath, opened), reader.size)
        } catch (error: Throwable) {
            runCatching { descriptor?.close() }
            if (release != null) runCatching { release.close() }
            else {
                runCatching { media.close() }
                runCatching { lease?.close() }
            }
            if (error !is Exception) throw error
            throw IOException("Cannot open a seekable ROM proxy", error)
        }
    }
}
