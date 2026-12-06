package com.ambient.tv.data.files

import java.io.DataInputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class NfsScanCancellationTest {
    @Test fun cancellationClosesBlockedRpcBeforeSocketTimeout() = runBlocking {
        ServerSocket(0, 4, InetAddress.getLoopbackAddress()).use { listener ->
            listener.soTimeout = 4000
            val entered = CompletableDeferred<Unit>()
            val server = async(Dispatchers.IO) {
                listener.accept().use { socket ->
                    socket.soTimeout = 4000
                    val input = DataInputStream(socket.getInputStream())
                    val marker = input.readInt()
                    require(marker < 0 && (marker and Int.MAX_VALUE) in 24..65536)
                    input.readFully(ByteArray(marker and Int.MAX_VALUE))
                    entered.complete(Unit)
                    assertEquals(-1, input.read()) // no RPC reply; cancellation must close the client
                }
            }
            val source = FileSource(name = "test", kind = "nfs", host = listener.inetAddress.hostAddress!!,
                port = listener.localPort, share = "/")
            val scan = async(Dispatchers.IO) {
                withNfsScanCancellation(true) { owner ->
                    NfsRpc(source, source.port, owner).use { rpc -> rpc.call(100003, 3, 1, NfsXdr()) }
                }
            }
            withTimeout(4000) { entered.await() }
            val start = System.nanoTime()
            scan.cancelAndJoin()
            assertTrue(scan.isCancelled)
            assertTrue("Cancellation waited for the 8s socket timeout",
                TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 4000)
            withTimeout(4000) { server.await() }
        }
    }

    @Test fun failingSiblingRetiresOtherBlockedScanSockets() = runBlocking {
        ServerSocket(0, 4, InetAddress.getLoopbackAddress()).use { listener ->
            listener.soTimeout = 4000
            val entered = CompletableDeferred<Unit>()
            val server = async(Dispatchers.IO) {
                listener.accept().use { socket ->
                    socket.soTimeout = 4000
                    entered.complete(Unit)
                    assertEquals(-1, socket.getInputStream().read())
                }
            }
            val failure = IllegalStateException("worker failed")
            try {
                withNfsScanCancellation(true) { owner ->
                    val worker = launch(Dispatchers.IO) {
                        Socket(listener.inetAddress, listener.localPort).use { socket ->
                            socket.soTimeout = 8000
                            checkNotNull(owner).register(socket)
                            try { socket.getInputStream().read() } finally { owner.unregister(socket) }
                        }
                    }
                    launch { entered.await(); throw failure }
                    worker.join()
                }
                fail("expected sibling failure")
            } catch (error: IllegalStateException) {
                // Coroutine debug stacktrace recovery may copy this exception, but
                // the worker's original throwable must still be its cause.
                assertEquals(failure.message, error.message)
                assertTrue(error === failure || error.cause === failure)
            }
            withTimeout(4000) { server.await() }
        }
    }

    @Test fun cancellingOneScanDoesNotCloseAnotherScansSocket() = runBlocking {
        ServerSocket(0, 4, InetAddress.getLoopbackAddress()).use { listener ->
            listener.soTimeout = 4000
            val firstReady = CompletableDeferred<Unit>()
            val secondReady = CompletableDeferred<Unit>()
            val continueSecond = CompletableDeferred<Unit>()
            val firstServer = async(Dispatchers.IO) {
                listener.accept().use { socket ->
                    socket.soTimeout = 4000
                    assertEquals(65, socket.getInputStream().read())
                    firstReady.complete(Unit)
                    assertEquals(-1, socket.getInputStream().read())
                }
            }
            val first = async(Dispatchers.IO) {
                withNfsScanCancellation(true) { owner ->
                    Socket(listener.inetAddress, listener.localPort).use { socket ->
                        socket.soTimeout = 8000
                        checkNotNull(owner).register(socket)
                        try {
                            socket.getOutputStream().write(65)
                            socket.getInputStream().read()
                        } finally {
                            owner.unregister(socket)
                        }
                    }
                }
            }
            withTimeout(4000) { firstReady.await() }
            val secondServer = async(Dispatchers.IO) {
                listener.accept().use { socket ->
                    socket.soTimeout = 4000
                    assertEquals(66, socket.getInputStream().read())
                    secondReady.complete(Unit)
                    continueSecond.await()
                    socket.getOutputStream().write(90)
                    assertEquals(-1, socket.getInputStream().read())
                }
            }
            val second = async(Dispatchers.IO) {
                withNfsScanCancellation(true) { owner ->
                    Socket(listener.inetAddress, listener.localPort).use { socket ->
                        socket.soTimeout = 8000
                        checkNotNull(owner).register(socket)
                        try {
                            socket.getOutputStream().write(66)
                            socket.getInputStream().read().also { owner.checkActive() }
                        } finally {
                            owner.unregister(socket)
                        }
                    }
                }
            }
            try {
                withTimeout(4000) { secondReady.await() }
                withTimeout(4000) { first.cancelAndJoin(); firstServer.await() }
                assertTrue(first.isCancelled)
                assertTrue(second.isActive)
                continueSecond.complete(Unit)
                assertEquals(90, withTimeout(4000) { second.await() })
                withTimeout(4000) { secondServer.await() }
            } finally {
                continueSecond.complete(Unit)
                first.cancel()
                second.cancel()
            }
        }
    }

    @Test fun lateRegistrationClosesSocketAndNormalCloseDoesNotRetireOwner() {
        val owner = NfsScanSocketOwner()
        val first = Socket()
        owner.register(first)
        first.close()
        owner.unregister(first)
        owner.checkActive()
        owner.retire()
        val late = Socket()
        assertThrows(kotlinx.coroutines.CancellationException::class.java) { owner.register(late) }
        assertTrue(late.isClosed)
    }
}
