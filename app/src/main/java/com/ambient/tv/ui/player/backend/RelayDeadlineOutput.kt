package com.ambient.tv.ui.player.backend

import java.io.OutputStream
import java.net.SocketTimeoutException
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Socket SO_TIMEOUT covers reads only. Arm a deadline per blocking write
 * or flush; expiry closes the socket and unblocks the stream worker. */
internal class RelayDeadlineOutput(
    private val delegate: OutputStream,
    private val timeoutMs: Long,
    private val abort: () -> Unit,
) : OutputStream() {
    private companion object {
        val timer = ScheduledThreadPoolExecutor(1) { task ->
            Thread(task,"vlc-relay-write-deadline").apply { isDaemon = true }
        }.apply { removeOnCancelPolicy = true }
    }
    private fun guarded(action: () -> Unit) {
        val settled = AtomicBoolean(false)
        val timeout = AtomicBoolean(false)
        val alarm = timer.schedule({
            if (settled.compareAndSet(false,true)) {
                timeout.set(true)
                abort()
            }
        },timeoutMs,TimeUnit.MILLISECONDS)
        try {
            action()
            if (!settled.compareAndSet(false,true)) throw SocketTimeoutException("Relay write deadline")
        } finally {
            settled.set(true)
            alarm.cancel(false)
        }
    }
    override fun write(b: Int) = guarded { delegate.write(b) }
    override fun write(b: ByteArray, off: Int, len: Int) = guarded { delegate.write(b,off,len) }
    override fun flush() = guarded { delegate.flush() }
    override fun close() = delegate.close()
}
