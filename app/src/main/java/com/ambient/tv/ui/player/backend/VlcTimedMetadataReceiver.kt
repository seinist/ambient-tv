package com.ambient.tv.ui.player.backend

import android.net.LocalServerSocket
import android.net.LocalSocket
import android.os.Process
import com.ambient.tv.util.runBestEffort
import java.io.Closeable
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** Private abstract Unix socket; the demux worker checks our UID too.
 * No permissions, TCP port, URL or native library dependency is introduced.
 */
internal class VlcTimedMetadataReceiver private constructor(
    val socketName: String,
    private val server: LocalServerSocket,
    private val onEvent: (VlcTimedMetadataPacket.Message) -> Boolean,
) : Closeable {
    private val closed = AtomicBoolean(false)
    private val connectionLock = Any()
    private var active: LocalSocket? = null

    private fun start() {
        thread(name = "vlc-timed-metadata", isDaemon = true) {
            while (!closed.get()) {
                val client = try { server.accept() } catch (_: Exception) { break }
                val registered = synchronized(connectionLock) {
                    if (closed.get()) false else {
                        active = client
                        true
                    }
                }
                if (!registered) {
                    runBestEffort { client.close() }
                    break
                }
                try {
                    client.use {
                        if (closed.get() || it.peerCredentials.uid != Process.myUid()) return@use
                        it.soTimeout = 500
                        val event = VlcTimedMetadataPacket.read(it.inputStream)
                        if (!closed.get()) {
                            val accepted = onEvent(event)
                            if (!closed.get()) {
                                val epoch = when (event) {
                                    is VlcTimedMetadataPacket.Message.Epoch -> event.epoch
                                    is VlcTimedMetadataPacket.Message.Event -> event.event.seekEpoch
                                }
                                // One connection carries one event. ACK only after handing it
                                // to the inbox (or recognizing an accepted duplicate).
                                // A rejected epoch receives a distinct terminal response.
                                VlcTimedMetadataPacket.acknowledgeEpoch(it.outputStream, epoch, accepted)
                            }
                        }
                    }
                } catch (_: Exception) {
                    // Incomplete or invalid event: discard only this connection.
                } finally {
                    synchronized(connectionLock) { if (active === client) active = null }
                }
            }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runBestEffort { server.close() }
        val client = synchronized(connectionLock) { active.also { active = null } }
        runBestEffort { client?.close() }
    }

    companion object {
        fun open(onEvent: (VlcTimedMetadataPacket.Message) -> Boolean): VlcTimedMetadataReceiver? = runCatching {
            val name = "ambient-fel-" + UUID.randomUUID().toString().replace("-", "")
            VlcTimedMetadataReceiver(name, LocalServerSocket(name), onEvent).also { it.start() }
        }.getOrNull()
    }
}
