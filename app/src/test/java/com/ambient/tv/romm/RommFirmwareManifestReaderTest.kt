package com.ambient.tv.romm

import java.io.IOException
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class RommFirmwareManifestReaderTest {
    @Test fun historicalAndCurrentOwnershipRecordsRoundTrip() {
        assertEquals(RommFirmwareManifest(), RommFirmwareManifestReader.decode("{}"))
        val text = """{ "files": {"old.bin":"3:0:legacy"}, "platforms":{"1":{"a\/b":"3:0:a","x\u00e9":"\uD83D\uDE00","escaped\"":"\\\t\n"},"2":{}} }"""
        val expected = RommFirmwareManifest(
            files = mapOf("old.bin" to "3:0:legacy"),
            platforms = mapOf("1" to mapOf("a/b" to "3:0:a", "xé" to "😀", "escaped\"" to "\\\t\n"), "2" to emptyMap()),
        )
        assertEquals(expected, RommFirmwareManifestReader.decode(text))
        RommFirmwareManifestReader.validate(expected)
    }

    @Test fun malformedOrAmbiguousOwnershipIsNeverCoercedToAnEmptyManifest() {
        val invalid = listOf(
            "", "null", "[]", "true", "{", "{}{}", "{}x", "{files:{}}",
            """{"unknown":{}}""", """{"files":null}""", """{"platforms":[]}""",
            """{"files":{"x":1}}""", """{"files":{"x":{}}}""", """{"platforms":{"1":null}}""",
            """{"platforms":{"1":{"x":"ok","x":"other"}}}""",
            """{"platforms":{"1":{},"\u0031":{}}}""",
            """{"files":{},"\u0066iles":{}}""",
            """{"files":{"x":"ok","\u0078":"other"}}""",
            """{"files":{"x":"\uD800"}}""", """{"files":{"x":"\uDC00"}}""",
            """{"files":{"x":"\uD800\u0041"}}""", """{"files":{"x":"\q"}}""",
            """{"files":{"x":"\u12z4"}}""", """{"files":{"x":"\u１２３４"}}""",
            """{"files":{"x":"ok",}}""", """{"files":{"x":"ok"},"platforms":{},}""",
            "{\"files\":{\"x\":\"raw\nnewline\"}}",
            "{\"files\":{\"x\":\"" + "a".repeat(4097) + "\"}}",
            """{"platforms":""" + "{".repeat(10000) + "}".repeat(10000) + "}",
        )
        for (text in invalid) {
            assertThrows(IOException::class.java) { RommFirmwareManifestReader.decode(text) }
        }
        assertEquals("a".repeat(4096), RommFirmwareManifestReader.decode(
            "{\"files\":{\"x\":\"" + "a".repeat(4096) + "\"}}").files["x"])
    }

    @Test fun recordAndPlatformBudgetsApplyToReadAndWrite() {
        val records = (0 until 131_072).associate { it.toString() to "x" }
        val text = records.entries.joinToString(",", "{\"files\":{", "}}") { "\"" + it.key + "\":\"x\"" }
        assertEquals(records, RommFirmwareManifestReader.decode(text).files)
        RommFirmwareManifestReader.validate(RommFirmwareManifest(files = records))
        assertThrows(IOException::class.java) {
            RommFirmwareManifestReader.decode(text.dropLast(2) + ",\"overflow\":\"x\"}}")
        }
        assertThrows(IOException::class.java) {
            RommFirmwareManifestReader.validate(RommFirmwareManifest(files = records,
                platforms = mapOf("1" to mapOf("overflow" to "x"))))
        }
        val platforms = (0 until 16_384).associate { it.toString() to emptyMap<String, String>() }
        val platformText = platforms.keys.joinToString(",", "{\"platforms\":{", "}}") { "\"$it\":{}" }
        assertEquals(platforms, RommFirmwareManifestReader.decode(platformText).platforms)
        assertThrows(IOException::class.java) {
            RommFirmwareManifestReader.decode(platformText.dropLast(2) + ",\"overflow\":{}}}")
        }
        assertThrows(IOException::class.java) {
            RommFirmwareManifestReader.validate(RommFirmwareManifest(platforms = platforms + ("overflow" to emptyMap())))
        }
    }

    @Test fun cancellationDuringParsingAndValidationIsNotSwallowed() {
        val text = (0 until 64).joinToString(",", "{\"files\":{", "}}") { "\"$it\":\"x\"" }
        for (cancelAt in 1..64) {
            var checks = 0
            assertThrows(CancellationException::class.java) {
                RommFirmwareManifestReader.decode(text) {
                    if (++checks == cancelAt) throw CancellationException()
                }
            }
        }
        val manifest = RommFirmwareManifestReader.decode(text)
        var checks = 0
        assertThrows(CancellationException::class.java) {
            RommFirmwareManifestReader.validate(manifest) {
                if (++checks == 30) throw CancellationException()
            }
        }
    }
}
