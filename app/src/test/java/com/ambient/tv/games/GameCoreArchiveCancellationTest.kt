package com.ambient.tv.games

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.concurrent.CancellationException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Test

class GameCoreArchiveCancellationTest {
    private fun archive(name: String?, data: ByteArray): ByteArray =
        ByteArrayOutputStream().apply {
            ZipOutputStream(this).use { zip ->
                if (name != null) {
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(data)
                    zip.closeEntry()
                }
            }
        }.toByteArray()

    @Test fun cancellationBeforeValidationAndAfterClose() {
        val cancelled = CancellationException("cancelled")
        var read = false
        val untouched = object : ByteArrayInputStream(byteArrayOf()) {
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                read = true
                return super.read(b, off, len)
            }
        }
        check(runCatching {
            extractCoreArchive(untouched, ByteArrayOutputStream(), "core", -1, -1) { throw cancelled }
        }.exceptionOrNull() === cancelled)
        check(!read)
        for (size in 0..64) for (name in listOf(null, "unrelated.so", "core_libretro.so")) {
            val data = ByteArray(size) { it.toByte() }
            val bytes = archive(name, data)
            var closed = false
            val stream = object : ByteArrayInputStream(bytes) {
                override fun close() { closed = true; super.close() }
            }
            val output = ByteArrayOutputStream()
            check(runCatching {
                extractCoreArchive(stream, output, "core", bytes.size.toLong(), size.toLong()) {
                    if (closed) throw cancelled
                }
            }.exceptionOrNull() === cancelled)
            check(closed)
            check(output.toByteArray().contentEquals(if (name == "core_libretro.so") data else byteArrayOf()))
        }
    }

    @Test fun cooperativeCancellationDoesNotPermitFurtherWrites() {
        for (size in listOf(1, 31, 1024, 65536, 65537, 131073)) {
            val data = ByteArray(size) { (it % 251).toByte() }
            val bytes = archive("core_libretro_android.so", data)
            var checks = 0
            val complete = ByteArrayOutputStream()
            extractCoreArchive(bytes.inputStream(), complete, "core", bytes.size.toLong(), size.toLong()) { checks++ }
            check(complete.toByteArray().contentEquals(data))
            for (cancelAt in 1..checks) {
                val cancelled = CancellationException()
                var visited = 0
                var aborted = false
                val output = object : ByteArrayOutputStream() {
                    override fun write(b: ByteArray, off: Int, len: Int) {
                        check(!aborted)
                        super.write(b, off, len)
                    }
                }
                check(runCatching {
                    extractCoreArchive(bytes.inputStream(), output, "core", bytes.size.toLong(), size.toLong()) {
                        if (++visited == cancelAt) {
                            aborted = true
                            throw cancelled
                        }
                    }
                }.exceptionOrNull() === cancelled)
                check(visited == cancelAt)
                check(data.copyOf(output.size()).contentEquals(output.toByteArray()))
            }
        }
    }
}
