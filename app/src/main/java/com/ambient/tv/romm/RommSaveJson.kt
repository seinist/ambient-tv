package com.ambient.tv.romm

import java.io.IOException

/** Bound JSON structure before deserialization; duplicate decoded keys are never last-wins. */
internal fun validateRommSaveJson(text: String, checkActive: () -> Unit = {}) {
    if (text.isEmpty() || text.length > 16 * 1024 * 1024) throw IOException("Invalid save JSON size")
    RommSaveJsonValidator(text, checkActive).validate()
}

private class RommSaveJsonValidator(private val text: String, private val checkActive: () -> Unit) {
    private var pos = 0
    private var values = 0
    private fun invalid(): Nothing = throw IOException("Invalid or ambiguous save JSON")
    private fun peek(): Char = text.getOrElse(pos) { '\u0000' }
    private fun take(): Char {
        if (pos >= text.length) invalid()
        val c = text[pos++]
        if (pos and 4095 == 0) checkActive()
        return c
    }
    private fun expect(c: Char) { if (take() != c) invalid() }
    private fun whitespace() { while (peek() in " \t\r\n") take() }

    fun validate() {
        checkActive()
        value(0)
        whitespace()
        if (pos != text.length) invalid()
        checkActive()
    }

    private fun value(depth: Int) {
        if (depth > 64 || ++values > 262_144) invalid()
        whitespace()
        when (peek()) {
            '{' -> {
                take(); whitespace()
                val keys = HashSet<String>()
                if (peek() != '}') while (true) {
                    whitespace()
                    val key = checkNotNull(string(true))
                    if (keys.size >= 16_384 || !keys.add(key)) invalid()
                    whitespace(); expect(':'); value(depth + 1); whitespace()
                    if (peek() == '}') break
                    expect(',')
                }
                expect('}')
            }
            '[' -> {
                take(); whitespace()
                var count = 0
                if (peek() != ']') while (true) {
                    if (++count > 16_384) invalid()
                    value(depth + 1); whitespace()
                    if (peek() == ']') break
                    expect(',')
                }
                expect(']')
            }
            '"' -> string(false)
            't' -> literal("true")
            'f' -> literal("false")
            'n' -> literal("null")
            else -> number()
        }
    }

    private fun string(key: Boolean): String? {
        expect('"')
        val result = if (key) StringBuilder() else null
        var high = false
        while (true) {
            val raw = take()
            if (raw == '"') {
                if (high) invalid()
                return result?.toString()
            }
            if (raw < ' ') invalid()
            val c = if (raw == '\\') when (val escaped = take()) {
                '"', '\\', '/' -> escaped
                'b' -> '\b'
                'f' -> '\u000c'
                'n' -> '\n'
                'r' -> '\r'
                't' -> '\t'
                'u' -> {
                    var n = 0
                    repeat(4) {
                        val digit = when (val hex = take()) {
                            in '0'..'9' -> hex - '0'
                            in 'a'..'f' -> hex - 'a' + 10
                            in 'A'..'F' -> hex - 'A' + 10
                            else -> invalid()
                        }
                        n = n * 16 + digit
                    }
                    n.toChar()
                }
                else -> invalid()
            } else raw
            if (high != c.isLowSurrogate()) invalid()
            high = c.isHighSurrogate()
            if (result != null) {
                if (result.length >= 1024) invalid()
                result.append(c)
            }
        }
    }

    private fun literal(expected: String) { for (c in expected) expect(c) }
    private fun digits() {
        if (peek() !in '0'..'9') invalid()
        while (peek() in '0'..'9') take()
    }
    private fun number() {
        if (peek() == '-') take()
        if (peek() == '0') take() else {
            if (peek() !in '1'..'9') invalid()
            digits()
        }
        if (peek() == '.') { take(); digits() }
        if (peek() == 'e' || peek() == 'E') {
            take()
            if (peek() == '+' || peek() == '-') take()
            digits()
        }
    }
}
