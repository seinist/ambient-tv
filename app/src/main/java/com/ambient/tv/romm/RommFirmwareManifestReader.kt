package com.ambient.tv.romm

import java.io.IOException

/**
 * The ownership file has a much narrower schema than a network JSON response.
 * Decode it without lenient coercion, duplicate-key overwrites or arbitrary nesting.
 * Keep historical string records intact: only the existing digest/ownership policy
 * decides whether they can authorize reuse or deletion.
 */
internal object RommFirmwareManifestReader {
    private const val MAX_RECORDS = 131_072
    private const val MAX_PLATFORMS = 16_384
    private const val MAX_STRING = 4096

    fun decode(text: String, checkActive: () -> Unit = {}): RommFirmwareManifest =
        Reader(text, checkActive).manifest()

    /** Apply the same structural limits to newly constructed inventories. */
    fun validate(value: RommFirmwareManifest, checkActive: () -> Unit = {}) {
        checkActive()
        if (value.platforms.size > MAX_PLATFORMS) invalid()
        var records = value.files.size
        if (records > MAX_RECORDS) invalid()
        fun checkRecords(files: Map<String, String>) {
            for ((name, record) in files) {
                checkActive()
                if (name.length > MAX_STRING || record.length > MAX_STRING) invalid()
            }
        }
        checkRecords(value.files)
        for ((key, files) in value.platforms) {
            checkActive()
            if (key.length > MAX_STRING || files.size > MAX_RECORDS - records) invalid()
            records += files.size
            checkRecords(files)
        }
        checkActive()
    }

    private fun invalid(): Nothing = throw IOException("Invalid or oversized firmware ownership manifest")

    private class Reader(private val text: String, private val checkActive: () -> Unit) {
        private var position = 0
        private var records = 0
        private var platforms = 0

        fun manifest(): RommFirmwareManifest {
            checkActive()
            if (text.isEmpty() || text.length > MAX_ROMM_CORE_RECORD_BYTES) invalid()
            var files = emptyMap<String, String>()
            var byPlatform = emptyMap<String, Map<String, String>>()
            members { field ->
                when (field) {
                    "files" -> files = fileRecords()
                    "platforms" -> {
                        val map = linkedMapOf<String, Map<String, String>>()
                        members { key ->
                            if (++platforms > MAX_PLATFORMS) invalid()
                            map[key] = fileRecords()
                        }
                        byPlatform = map
                    }
                    else -> invalid()
                }
            }
            whitespace()
            if (position != text.length) invalid()
            checkActive()
            return RommFirmwareManifest(files, byPlatform)
        }

        private fun fileRecords(): Map<String, String> {
            val result = linkedMapOf<String, String>()
            members { key ->
                if (++records > MAX_RECORDS) invalid()
                result[key] = string()
            }
            return result
        }

        private fun members(member: (String) -> Unit) {
            expect('{')
            if (take('}')) return
            val seen = HashSet<String>()
            while (true) {
                checkActive()
                val key = string()
                if (!seen.add(key)) invalid()
                expect(':')
                member(key)
                if (take('}')) return
                expect(',')
            }
        }

        private fun whitespace() {
            while (position < text.length && text[position] in " \t\r\n") {
                if (position and 8191 == 0) checkActive()
                position++
            }
        }

        private fun take(c: Char): Boolean {
            whitespace()
            if (position >= text.length || text[position] != c) return false
            position++
            return true
        }

        private fun expect(c: Char) {
            if (!take(c)) invalid()
        }

        private fun string(): String {
            expect('"')
            val value = StringBuilder()
            while (position < text.length) {
                if (value.length > MAX_STRING) invalid()
                if (position and 8191 == 0) checkActive()
                val c = text[position++]
                when {
                    c == '"' -> {
                        val result = value.toString()
                        var i = 0
                        while (i < result.length) {
                            if (i and 8191 == 0) checkActive()
                            val character = result[i++]
                            if (character.isHighSurrogate()) {
                                if (i == result.length || !result[i++].isLowSurrogate()) invalid()
                            } else if (character.isLowSurrogate()) invalid()
                        }
                        return result
                    }
                    c < ' ' -> invalid()
                    c != '\\' -> value.append(c)
                    else -> {
                        if (position >= text.length) invalid()
                        value.append(when (text[position++]) {
                            '"' -> '"'
                            '\\' -> '\\'
                            '/' -> '/'
                            'b' -> '\b'
                            'f' -> '\u000c'
                            'n' -> '\n'
                            'r' -> '\r'
                            't' -> '\t'
                            'u' -> {
                                if (text.length - position < 4) invalid()
                                var code = 0
                                repeat(4) {
                                    val digit = when (val hex = text[position++]) {
                                        in '0'..'9' -> hex - '0'
                                        in 'a'..'f' -> hex - 'a' + 10
                                        in 'A'..'F' -> hex - 'A' + 10
                                        else -> invalid()
                                    }
                                    code = code * 16 + digit
                                }
                                code.toChar()
                            }
                            else -> invalid()
                        })
                    }
                }
            }
            invalid()
        }
    }
}
