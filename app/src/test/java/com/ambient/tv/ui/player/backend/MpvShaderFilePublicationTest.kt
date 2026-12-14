package com.ambient.tv.ui.player.backend

import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MpvShaderFilePublicationTest {
    @get:Rule val temporary = TemporaryFolder()
    private val valid: (String) -> Boolean = { it.startsWith("valid-") }

    @Test fun unchangedSourceIsNotRewrittenAndInvalidUpdatePreservesPriorFile() {
        val file = temporary.newFolder("shaders").resolve("test.glsl")
        val original = "valid-old\n"
        assertEquals(original, installMpvShaderSource(file, original, valid).readText())
        val marker = 1_600_000_000_000L
        assertTrue(file.setLastModified(marker))
        assertEquals(marker, installMpvShaderSource(file, original, valid).lastModified())
        assertThrows(IllegalStateException::class.java) { installMpvShaderSource(file, "invalid", valid) }
        assertEquals(original, file.readText())
        assertEquals(marker, file.lastModified())
        assertEquals("valid-new", installMpvShaderSource(file, "valid-new", valid).readText())
        assertFalse(file.parentFile!!.listFiles()!!.any { it.name.endsWith(".pending") })
    }

    @Test fun malformedUtf8ThatDecodesToSameTextIsRepaired() {
        val file = temporary.newFolder("malformed").resolve("test.glsl")
        val invalids = listOf(
            byteArrayOf(0x80.toByte()),
            byteArrayOf(0xff.toByte()),
            byteArrayOf(0xc2.toByte()),
            byteArrayOf(0xe2.toByte(), 0x82.toByte()),
            byteArrayOf(0xc0.toByte(), 0xaf.toByte()),
            byteArrayOf(0xed.toByte(), 0xa0.toByte(), 0x80.toByte()),
        )
        for (padding in listOf(0, 4089, 4090, 4091, 8190)) for (invalid in invalids) {
            val malformed = ("valid-" + "a".repeat(padding)).toByteArray() + invalid
            val source = String(malformed, Charsets.UTF_8)
            file.writeBytes(malformed)
            assertEquals(source, file.readText())
            installValidatedMpvShaderSource(file, source)
            assertArrayEquals(source.toByteArray(), file.readBytes())
            assertFalse(file.parentFile!!.listFiles()!!.any { it.name.endsWith(".pending") })
        }
    }

    @Test fun validUnicodeIncludingReplacementCharacterKeepsUnchangedFile() {
        val file = temporary.newFolder("unicode").resolve("test.glsl")
        val marker = 1_600_000_000_000L
        for (source in listOf("valid-\uFFFD", "valid-ä雪😀", "valid-" + "x".repeat(4090) + "😀\uFFFD",
                "valid-" + "ä雪😀".repeat(6000))) {
            installMpvShaderSource(file, source, valid)
            assertTrue(file.setLastModified(marker))
            assertEquals(marker, installValidatedMpvShaderSource(file, source).lastModified())
            assertArrayEquals(source.toByteArray(), file.readBytes())
        }
    }

    @Test fun concurrentReadersSeeOnlyCompletePublishedSources() {
        val file = temporary.newFolder("concurrent").resolve("test.glsl")
        val old = "valid-old\n".repeat(20_000)
        val updated = "valid-new\n".repeat(20_000)
        installMpvShaderSource(file, old, valid)
        val pool = Executors.newFixedThreadPool(5)
        val stop = AtomicBoolean(false)
        try {
            val reader = pool.submit(Callable {
                var count = 0
                do {
                    val text = file.readText()
                    assertTrue(text == old || text == updated)
                    count++
                } while (!stop.get())
                count
            })
            val workers = (0 until 4).map { worker ->
                pool.submit {
                    repeat(40) { installMpvShaderSource(file, if ((it + worker) % 2 == 0) old else updated, valid) }
                }
            }
            workers.forEach { it.get(20, TimeUnit.SECONDS) }
            stop.set(true)
            assertTrue(reader.get(5, TimeUnit.SECONDS) > 0)
        } finally {
            stop.set(true)
            pool.shutdownNow()
        }
        assertFalse(file.parentFile!!.listFiles()!!.any { it.name.endsWith(".pending") })
    }

    @Test fun failedReplacementDoesNotDeleteExistingTargetOrLeaveStagingFile() {
        val directory = temporary.newFolder("blocked")
        val target = directory.resolve("test.glsl").apply { mkdir(); resolve("keep").writeText("keep") }
        assertThrows(java.io.IOException::class.java) { installMpvShaderSource(target, "valid-new", valid) }
        assertEquals("keep", target.resolve("keep").readText())
        assertFalse(directory.listFiles()!!.any { it.name.endsWith(".pending") })
    }
}
