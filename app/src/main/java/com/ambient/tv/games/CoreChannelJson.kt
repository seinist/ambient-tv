package com.ambient.tv.games

/** Schema-specific strict validation before kotlinx.serialization can coerce or overwrite fields. */
internal enum class CoreChannelJsonKind { INDEX_ENVELOPE, INDEX_MANIFEST, LEGACY_MANIFEST, RELEASE_HISTORY }

internal fun decodeStrictCoreChannelJson(
    bytes: ByteArray, kind: CoreChannelJsonKind, checkActive: () -> Unit = {},
): String {
    checkActive()
    if (bytes.size > 8 * 1024 * 1024) throw GameCoreSignatureException("Core channel JSON exceeds size limit")
    val text = decodeCoreChannelUtf8(bytes)
    CoreChannelJsonValidator(text, checkActive).validate(kind)
    checkActive()
    return text
}

private class CoreChannelJsonValidator(private val text: String, private val checkActive: () -> Unit) {
    private enum class Shape { ANY, ENVELOPE, INDEX, LEGACY, CORE, RELEASE, ASSET, CORES, RELEASES, ASSETS, STRING, NULLABLE_STRING, BOOLEAN, INTEGER, VERSION }
    private var pos = 0
    private var historyAssetCount = 0
    private fun invalid(): Nothing = throw GameCoreSignatureException("Invalid or ambiguous core channel JSON")
    private fun peek(): Char = text.getOrElse(pos) { '\u0000' }
    private fun take(): Char {
        if (pos >= text.length) invalid()
        val result = text[pos++]
        if (pos and 4095 == 0) checkActive()
        return result
    }
    private fun expect(c: Char) { if (take() != c) invalid() }
    private fun whitespace() { while (peek() in " \t\r\n") take() }

    fun validate(kind: CoreChannelJsonKind) {
        value(when (kind) {
            CoreChannelJsonKind.INDEX_ENVELOPE -> Shape.ENVELOPE
            CoreChannelJsonKind.INDEX_MANIFEST -> Shape.INDEX
            CoreChannelJsonKind.LEGACY_MANIFEST -> Shape.LEGACY
            CoreChannelJsonKind.RELEASE_HISTORY -> Shape.RELEASES
        }, 0)
        whitespace()
        if (pos != text.length) invalid()
    }

    private fun value(shape: Shape, depth: Int) {
        if (depth > 64) invalid()
        whitespace()
        when (shape) {
            Shape.ENVELOPE, Shape.INDEX, Shape.LEGACY, Shape.CORE, Shape.RELEASE, Shape.ASSET -> obj(shape, depth)
            Shape.CORES -> array(Shape.CORE, depth)
            Shape.RELEASES -> array(Shape.RELEASE, depth)
            Shape.ASSETS -> array(Shape.ASSET, depth)
            Shape.STRING -> string(false)
            Shape.NULLABLE_STRING -> if (peek() == 'n') literal("null") else { string(false); Unit }
            Shape.BOOLEAN -> if (peek() == 't') literal("true") else literal("false")
            Shape.INTEGER -> number(true)
            Shape.VERSION -> { val start = pos; number(true); if (pos != start + 1 || text[start] != '1') invalid() }
            Shape.ANY -> when (peek()) {
                '{' -> obj(Shape.ANY, depth)
                '[' -> array(Shape.ANY, depth)
                '"' -> { string(false); Unit }
                't' -> literal("true")
                'f' -> literal("false")
                'n' -> literal("null")
                else -> number(false)
            }
        }
    }

    private fun obj(shape: Shape, depth: Int) {
        expect('{')
        whitespace()
        val keys = HashSet<String>()
        if (peek() != '}') {
            while (true) {
                whitespace()
                val key = checkNotNull(string(true))
                if (keys.size >= 16_384 || !keys.add(key)) invalid()
                whitespace()
                expect(':')
                value(fieldShape(shape, key), depth + 1)
                whitespace()
                if (peek() == '}') break
                expect(',')
            }
        }
        expect('}')
        if (!keys.containsAll(required(shape))) invalid()
    }

    private fun array(item: Shape, depth: Int) {
        expect('[')
        whitespace()
        var count = 0
        if (peek() != ']') {
            while (true) {
                // Check before parsing the next record, and before the serializer
                // can allocate a DTO for every element in a compact hostile array.
                when (item) {
                    Shape.RELEASE -> if (count >= MAX_RELEASES_PER_PAGE) invalid()
                    Shape.CORE -> if (count >= MAX_MANIFEST_ENTRIES) invalid()
                    Shape.ASSET -> {
                        if (historyAssetCount >= MAX_HISTORY_ASSETS_PER_PAGE) invalid()
                        historyAssetCount++
                    }
                    else -> Unit
                }
                count++
                value(item, depth + 1)
                whitespace()
                if (peek() == ']') break
                expect(',')
            }
        }
        expect(']')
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
    private fun number(integer: Boolean) {
        if (peek() == '-') take()
        if (peek() == '0') take() else {
            if (peek() !in '1'..'9') invalid()
            digits()
        }
        if (!integer && peek() == '.') { take(); digits() }
        if (!integer && (peek() == 'e' || peek() == 'E')) {
            take()
            if (peek() == '+' || peek() == '-') take()
            digits()
        }
    }

    private fun required(shape: Shape): Set<String> = when (shape) {
        Shape.ENVELOPE -> envelopeFields.keys
        Shape.INDEX -> indexFields.keys
        // Older baseline releases may predate explicit version/profile/created fields.
        Shape.LEGACY -> legacyRequired
        Shape.CORE -> coreRequired
        Shape.RELEASE -> releaseRequired
        Shape.ASSET -> assetFields.keys
        else -> emptySet()
    }
    private fun fieldShape(shape: Shape, key: String): Shape = when (shape) {
        Shape.ENVELOPE -> envelopeFields[key]
        Shape.INDEX, Shape.LEGACY -> indexFields[key]
        Shape.CORE -> coreFields[key]
        Shape.RELEASE -> releaseFields[key]
        Shape.ASSET -> assetFields[key]
        else -> null
    } ?: Shape.ANY

    private companion object {
        // Bound typed collection allocations independently of the 8 MiB wire limit.
        const val MAX_RELEASES_PER_PAGE = 100
        const val MAX_MANIFEST_ENTRIES = 16_384
        const val MAX_HISTORY_ASSETS_PER_PAGE = 120_000

        val envelopeFields = mapOf("manifest" to Shape.STRING, "signature" to Shape.STRING)
        val indexFields = mapOf("version" to Shape.VERSION, "tag" to Shape.STRING, "created" to Shape.STRING,
            "profile" to Shape.STRING, "cores" to Shape.CORES)
        val legacyRequired = setOf("tag", "cores")
        val coreRequired = setOf("core", "abi", "asset", "sha256", "size")
        val coreFields = coreRequired.associateWith { if (it == "size") Shape.INTEGER else Shape.STRING } +
            mapOf("commit" to Shape.STRING, "repo" to Shape.STRING)
        val releaseRequired = setOf("tag_name", "draft", "prerelease", "assets")
        val releaseFields = mapOf("tag_name" to Shape.STRING, "draft" to Shape.BOOLEAN, "prerelease" to Shape.BOOLEAN,
            "published_at" to Shape.NULLABLE_STRING, "assets" to Shape.ASSETS)
        val assetFields = mapOf("name" to Shape.STRING)
    }
}
