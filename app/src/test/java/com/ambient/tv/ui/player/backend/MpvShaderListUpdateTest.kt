package com.ambient.tv.ui.player.backend

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class MpvShaderListUpdateTest {
    @Test fun completeListUsesOneWriteWithExactOrderAndNoEscaping() {
        val keys = listOf("a", "b", "a")
        val files = mapOf("a" to File("/tmp/a:b, c.glsl"), "b" to File("/tmp/日本語.glsl"))
        var calls = 0
        val result = mpvReplaceShaderList(keys, files, { paths ->
            calls++
            assertEquals(keys.map { files.getValue(it).absolutePath }, paths.toList())
            true
        }, { error("legacy clear") }, { error("legacy append") }, { error("unexpected rejection") })
        assertEquals(keys, result)
        assertEquals(1, calls)
    }

    @Test fun emptyListAlsoUsesOneWrite() {
        var calls = 0
        val result = mpvReplaceShaderList(emptyList(), emptyMap(), { paths ->
            calls++; assertTrue(paths.isEmpty()); true
        }, { error("legacy clear") }, { error("legacy append") }, { error("unexpected rejection") })
        assertEquals(emptyList<String>(), result)
        assertEquals(1, calls)
    }

    @Test fun forcedReloadNeverUsesCoalescibleBatch() {
        val keys = listOf("a", "b")
        val files = keys.associateWith { File("/tmp/$it.glsl") }
        val calls = mutableListOf<String>()
        val result = mpvReplaceShaderList(keys, files, { error("forced reload must not batch") }, {
            calls += "clear"; true
        }, { path -> calls += File(path).nameWithoutExtension; true }, { error("unexpected rejection") }, forceReload = true)
        assertEquals(keys, result)
        assertEquals(listOf("clear", "a", "b"), calls)
    }

    @Test fun incompleteAndRejectedBatchPreserveLegacyPartialResultsAndWarnings() {
        val keys = listOf("a", "b", "c")
        val files = keys.associateWith { File("/tmp/$it.glsl") }
        for (missing in listOf(null, "a", "b", "c")) {
            for (clearOk in listOf(false, true)) {
                for (mask in 0..7) {
                    val available = files.filterKeys { it != missing }
                    val calls = mutableListOf<String>()
                    val warnings = mutableListOf<String>()
                    val result = mpvReplaceShaderList(keys, available, { calls += "batch"; false }, {
                        calls += "clear"; clearOk
                    }, { path ->
                        val key = File(path).nameWithoutExtension
                        calls += key
                        mask and (1 shl keys.indexOf(key)) != 0
                    }, { warnings += it })
                    val expected = if (clearOk) keys.filter { it != missing && mask and (1 shl keys.indexOf(it)) != 0 } else null
                    assertEquals(expected, result)
                    assertEquals(if (clearOk) keys - expected!!.toSet() else emptyList<String>(), warnings)
                    assertEquals(buildList {
                        if (missing == null) add("batch")
                        add("clear")
                        if (clearOk) addAll(keys.filter { it != missing })
                    }, calls)
                }
            }
        }
    }
}
