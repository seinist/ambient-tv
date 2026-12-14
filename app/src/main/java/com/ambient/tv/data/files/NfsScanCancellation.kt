package com.ambient.tv.data.files

import java.io.IOException
import java.net.Socket
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** Owns only the TCP sockets of one structured game scan, including initial MOUNT/RPCbind. */
internal class NfsScanSocketOwner {
    private val sockets = mutableSetOf<Socket>()
    @Volatile private var retired = false

    fun checkActive() {
        if (retired) throw CancellationException("NFS scan retired")
    }

    fun register(socket: Socket) {
        val accepted = synchronized(this) {
            if (retired) false else { sockets.add(socket); true }
        }
        if (!accepted) {
            closeSocket(socket)
            checkActive()
        }
    }

    @Synchronized fun unregister(socket: Socket) { sockets.remove(socket) }

    fun retire() {
        val closing = synchronized(this) {
            if (retired) return
            retired = true
            sockets.toList().also { sockets.clear() }
        }
        closing.forEach(::closeSocket)
    }

    private fun closeSocket(socket: Socket) {
        try { socket.close() } catch (_: IOException) { }
    }
}

/** Thread interruption alone cannot unblock a plain Java socket read. A structured,
 * undispatched watcher closes registered sockets on cancellation, without polling
 * or changing normal TCP deadlines or connection reuse. */
internal suspend fun <T> withNfsScanCancellation(
    enabled: Boolean, block: suspend CoroutineScope.(NfsScanSocketOwner?) -> T,
): T = coroutineScope {
    if (!enabled) return@coroutineScope block(null)
    ensureActive()
    val owner = NfsScanSocketOwner()
    // Scan workers are direct children of this scope; a sibling's failure also
    // cancels the watcher before waiting for a blocked RPC worker to unwind.
    val watcher = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
        try { awaitCancellation() } finally { owner.retire() }
    }
    try {
        block(owner).also { ensureActive() }
    } catch (error: IOException) {
        ensureActive()
        owner.checkActive()
        throw error
    } finally {
        owner.retire()
        watcher.cancel()
    }
}
