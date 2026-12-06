package com.ambient.tv.data.files

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class NfsScanSessionTest {
    private fun listener() = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1")).apply { soTimeout = 4000 }

    // One accepted TCP connection must serve every supplied RPC; a reconnect cannot pass.
    private fun serve(server: ServerSocket, count: Int, reply: (Int, Int, Int, Int) -> NfsXdr) {
        server.accept().use { socket ->
            socket.soTimeout = 4000
            val input = DataInputStream(socket.getInputStream())
            val output = DataOutputStream(socket.getOutputStream())
            repeat(count) { index ->
                val marker = input.readInt()
                require(marker < 0 && (marker and Int.MAX_VALUE) in 24..65536)
                val request = NfsXdr(ByteArray(marker and Int.MAX_VALUE).also(input::readFully))
                val xid = request.int()
                assertEquals(0, request.int())
                assertEquals(2, request.int())
                val program = request.int()
                val version = request.int()
                val procedure = request.int()
                val body = reply(index, program, version, procedure)
                val packet = NfsXdr().apply {
                    int(xid); int(1); int(0); int(0); opaque(byteArrayOf()); int(0)
                    raw(body.output.toByteArray())
                }.output.toByteArray()
                output.writeInt(packet.size or Int.MIN_VALUE)
                output.write(packet)
                output.flush()
            }
            assertEquals(-1, input.read()) // the scan lease owns retirement
        }
    }

    @Test fun v3ListsMultipleDirectoriesOnOneMountAndDataConnection() {
        listener().use { mount ->
            listener().use { data ->
                val pool = Executors.newFixedThreadPool(2)
                try {
                    val mounted = pool.submit {
                        serve(mount, 1) { _, program, version, procedure ->
                            assertEquals(100005, program); assertEquals(3, version); assertEquals(1, procedure)
                            NfsXdr().apply { int(0); opaque(byteArrayOf(1)); int(1); int(1) }
                        }
                    }
                    val listed = pool.submit {
                        serve(data, 3) { _, program, version, procedure ->
                            assertEquals(100003, program); assertEquals(3, version); assertEquals(17, procedure)
                            NfsXdr().apply { int(0); int(0); raw(ByteArray(8)); int(0); int(1) }
                        }
                    }
                    val source = FileSource(name = "test", kind = "nfs", host = "127.0.0.1",
                        port = data.localPort, share = "/", nfsMountPort = mount.localPort)
                    val scan = NfsAccess().ScanSession(source)
                    scan.use { session ->
                        repeat(3) { assertEquals(FileListing(emptyList(), false), session.list("", 10) { true }) }
                    }
                    assertThrows(IOException::class.java) { scan.list("", 10) { true } }
                    mounted.get(6, TimeUnit.SECONDS)
                    listed.get(6, TimeUnit.SECONDS)
                } finally { pool.shutdownNow() }
            }
        }
    }

    @Test fun v4ListsRepeatedlyOnOneCompoundConnection() {
        listener().use { data ->
            val pool = Executors.newSingleThreadExecutor()
            try {
                val listed = pool.submit {
                    serve(data, 6) { index, program, version, procedure ->
                        assertEquals(100003, program); assertEquals(4, version); assertEquals(1, procedure)
                        NfsXdr().apply {
                            int(0); opaque(byteArrayOf())
                            if (index % 2 == 0) {
                                int(3)
                                int(24); int(0)
                                int(10); int(0); opaque(byteArrayOf(1))
                                int(9); int(0); int(1); int(1 shl 1)
                                opaque(NfsXdr().apply { int(2) }.output.toByteArray())
                            } else {
                                int(2)
                                int(22); int(0)
                                int(26); int(0); raw(ByteArray(8)); int(0); int(1)
                            }
                        }
                    }
                }
                val source = FileSource(name = "test", kind = "nfs", host = "127.0.0.1",
                    port = data.localPort, share = "/", nfsVersion = 4)
                val scan = NfsAccess().v4ScanSession(source)
                scan.use { session ->
                    repeat(3) { assertEquals(FileListing(emptyList(), false), session.list("", 10) { true }) }
                }
                assertThrows(IOException::class.java) { scan.list("", 10) { true } }
                listed.get(6, TimeUnit.SECONDS)
            } finally { pool.shutdownNow() }
        }
    }
}
