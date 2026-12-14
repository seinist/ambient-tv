package com.ambient.tv.ui.player.backend

import java.io.File
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class MpvPreparedShaderCacheTest {
    private fun withDirectory(test: (File) -> Unit) {
        val directory = java.nio.file.Files.createTempDirectory("mpv-prepared-test").toFile()
        try { test(directory) } finally { directory.deleteRecursively() }
    }

    @Test fun cachedSourceIsPreparedOnceButDiskIsAlwaysChecked() = withDirectory { dir ->
        val cache = MpvPreparedShaderCache<String>()
        val file = File(dir, "shader.glsl")
        var prepares = 0
        var validations = 0
        fun load() = cache.materialize("variant", file, { prepares++; "valid shader" }, { validations++; it == "valid shader" })
        assertEquals(file, load())
        val marker = 1_600_000_000_000L
        assertTrue(file.setLastModified(marker))
        repeat(50) { assertEquals(file, load()); assertEquals(marker, file.lastModified()) }
        file.writeText("wrong shader") // same length and timestamp: still detect corruption.
        assertTrue(file.setLastModified(marker))
        assertEquals(file, load())
        assertEquals("valid shader", file.readText())
        assertTrue(file.delete())
        assertEquals(file, load())
        assertEquals("valid shader", file.readText())
        assertEquals(1, prepares)
        assertEquals(1, validations)
        assertFalse(dir.listFiles()!!.any { it.name.endsWith(".pending") })
    }

    @Test fun diskComparisonHandlesChunkBoundariesUnicodeAndDifferentLengths() = withDirectory { dir ->
        val cache = MpvPreparedShaderCache<String>()
        val file = File(dir, "shader.glsl")
        val source = "a".repeat(4095) + "😀漢字" + "b".repeat(8193)
        var prepares = 0
        fun load() = cache.materialize("variant", file, { prepares++; source }, { true })
        load()
        for (broken in listOf(source.dropLast(1), source + "x", source.replace("漢", "字"), "")) {
            file.writeText(broken)
            load()
            assertEquals(source, file.readText())
        }
        val marker = 1_600_000_000_000L
        assertTrue(file.setLastModified(marker))
        load()
        assertEquals(marker, file.lastModified())
        assertEquals(1, prepares)
    }

    @Test fun countAndCharacterBudgetsEvictLeastRecentlyUsed() = withDirectory { dir ->
        val cache = MpvPreparedShaderCache<String>(maxChars = 8, maxEntries = 2)
        val prepares = mutableMapOf<String, Int>()
        fun load(key: String, content: String) = cache.materialize(key, File(dir, "$key.glsl"), {
            prepares[key] = (prepares[key] ?: 0) + 1; content
        }, { true })
        load("a", "aaa"); load("b", "bbb"); load("a", "aaa"); load("c", "ccc")
        load("a", "aaa"); load("b", "bbb")
        assertEquals(mapOf("a" to 1, "b" to 2, "c" to 1), prepares)
        load("d", "dddddd"); load("d", "dddddd"); load("a", "aaa")
        assertEquals(1, prepares["d"]); assertEquals(2, prepares["a"])
        repeat(2) { load("big", "123456789") }
        assertEquals(2, prepares["big"])
        val disabled = MpvPreparedShaderCache<String>(maxChars = 0, maxEntries = 0)
        var disabledReads = 0
        repeat(2) { disabled.materialize("empty", File(dir, "empty.glsl"), { disabledReads++; "" }, { true }) }
        assertEquals(2, disabledReads)
    }

    @Test fun failedValidationAndPublicationAreNotMemoized() = withDirectory { dir ->
        val cache = MpvPreparedShaderCache<String>()
        val file = File(dir, "shader.glsl").apply { writeText("old") }
        var prepares = 0
        fun load() = cache.materialize("variant", file, { prepares++; if (prepares == 1) "bad" else "good" }, { it == "good" })
        assertTrue(runCatching { load() }.isFailure)
        assertEquals("old", file.readText())
        load(); load()
        assertEquals(2, prepares)
        assertEquals("good", file.readText())
        val blocked = File(dir, "blocked").apply { writeText("not a directory") }
        val destination = File(blocked, "shader.glsl")
        var retry = 0
        fun publish() = cache.materialize("retry", destination, { retry++; "good" }, { true })
        assertTrue(runCatching { publish() }.isFailure)
        assertTrue(blocked.delete()); assertTrue(blocked.mkdir())
        publish(); publish()
        assertEquals(2, retry)
        assertEquals("good", destination.readText())
    }

    @Test fun concurrentRequestsShareOnePreparationAndPublishCompleteFiles() = withDirectory { dir ->
        val cache = MpvPreparedShaderCache<String>()
        val executor = Executors.newFixedThreadPool(8)
        var prepares = 0
        var validations = 0
        val source = "shader\n".repeat(2048)
        val file = File(dir, "shader.glsl")
        try {
            val futures = (0 until 96).map {
                executor.submit(Callable {
                    cache.materialize("same", file, { prepares++; source }, { validations++; it == source }).readText()
                })
            }
            for (future in futures) assertEquals(source, future.get(10, TimeUnit.SECONDS))
            assertEquals(1, prepares); assertEquals(1, validations)
            assertFalse(dir.listFiles()!!.any { it.name.endsWith(".pending") })
        } finally { executor.shutdownNow() }
    }
    @org.junit.Test fun criticalTrimDoesNotInvalidatePublishedFilesOrKeepRetiredSource() = withDirectory { dir ->
        val memory = com.ambient.tv.ui.performance.MemoryReclaimRegistry { 0L }
        val cache = MpvPreparedShaderCache<String>(memory = memory)
        val file = File(dir, "pressure.glsl")
        var prepared = 0
        fun materialize() = cache.materialize("one", file, { prepared++; "shader source" }, { true })
        materialize()
        memory.onTrim(10)
        materialize()
        org.junit.Assert.assertEquals(1, prepared)
        memory.onTrim(80)
        org.junit.Assert.assertEquals("shader source", file.readText())
        materialize()
        org.junit.Assert.assertEquals(2, prepared)
        memory.onTrim(80)
        materialize()
        org.junit.Assert.assertEquals(2, prepared)
    }

}
