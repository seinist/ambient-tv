package com.ambient.tv.games

import java.util.concurrent.CancellationException
import org.junit.Test

class CoreChannelJsonTest {
    private val envelope = """{"manifest":"YQ==","signature":"Yg=="}"""
    private val core = """{"core":"vecx","abi":"arm64-v8a","asset":"arm64-v8a--vecx_libretro_android.so.zip","sha256":"${"a".repeat(64)}","size":12}"""
    private val manifest = """{"version":1,"tag":"cores-1","created":"2026-11-30T00:00:00Z","profile":"baseline","cores":[$core]}"""
    private val history = """[{"tag_name":"cores-1","draft":false,"prerelease":false,"published_at":null,"assets":[{"name":"manifest.json"}]}]"""

    private fun accepted(text: String, kind: CoreChannelJsonKind) {
        check(decodeStrictCoreChannelJson(text.toByteArray(Charsets.UTF_8), kind) == text)
    }
    private fun rejected(text: String, kind: CoreChannelJsonKind) {
        check(runCatching { decodeStrictCoreChannelJson(text.toByteArray(Charsets.UTF_8), kind) }
            .exceptionOrNull() is GameCoreSignatureException) { "Unexpectedly accepted: ${text.take(180)}" }
    }

    @Test fun signedAndDiscoverySchemasPreserveValidInput() {
        accepted(envelope, CoreChannelJsonKind.INDEX_ENVELOPE)
        accepted(manifest, CoreChannelJsonKind.INDEX_MANIFEST)
        accepted(manifest, CoreChannelJsonKind.LEGACY_MANIFEST)
        accepted("""{"tag":"cores-1","cores":[$core]}""", CoreChannelJsonKind.LEGACY_MANIFEST)
        accepted(history, CoreChannelJsonKind.RELEASE_HISTORY)
        accepted("[]", CoreChannelJsonKind.RELEASE_HISTORY)
        for (whitespace in listOf("", " ", "\t", "\r\n")) {
            accepted(whitespace + envelope + whitespace, CoreChannelJsonKind.INDEX_ENVELOPE)
        }
        for (value in listOf("true", "false", "null", "-0", "0.25", "-9E+2", "1e-2", "[]", "{}",
            """{"nested":["é","😀","\ud83d\ude00","\u0000",{"same":1}],"same":2}""")) {
            accepted(envelope.dropLast(1) + ",\"extra\":$value}", CoreChannelJsonKind.INDEX_ENVELOPE)
        }
    }

    @Test fun duplicateKeysAndAmbiguousSchemasNeverReachDeserialization() {
        val kind = CoreChannelJsonKind.INDEX_ENVELOPE
        for (key in listOf("manifest", "signature", "unknown", "é", "😀", "a/b")) {
            val escaped = key.map { "\\u%04x".format(it.code) }.joinToString("")
            val base = if (key == "manifest" || key == "signature") envelope.dropLast(1)
                else envelope.dropLast(1) + ",\"$key\":0"
            rejected("$base,\"$escaped\":\"other\"}", kind)
        }
        rejected(envelope.dropLast(1) + ""","extra":{"a":0,"\u0061":1}}""", kind)
        for (value in listOf("null", "true", "1", "[]", "{}")) {
            rejected(envelope.replace("\"YQ==\"", value), kind)
        }
        rejected("{}", kind)
        val index = CoreChannelJsonKind.INDEX_MANIFEST
        for (value in listOf("0", "2", "true", "1.0", "1e0", "\"1\"", "null")) {
            rejected(manifest.replace("\"version\":1", "\"version\":$value"), index)
        }
        for (field in listOf("version", "tag", "created", "profile", "cores")) {
            val missing = when (field) {
                "version" -> manifest.replace("\"version\":1,", "")
                "tag" -> manifest.replace("\"tag\":\"cores-1\",", "")
                "created" -> manifest.replace("\"created\":\"2026-11-30T00:00:00Z\",", "")
                "profile" -> manifest.replace("\"profile\":\"baseline\",", "")
                else -> manifest.replace(",\"cores\":[$core]", "")
            }
            rejected(missing, index)
        }
        for (value in listOf("\"12\"", "12.0", "12e0", "true", "null")) {
            rejected(manifest.replace("\"size\":12", "\"size\":$value"), index)
        }
        rejected(manifest.replace(",\"size\":12", ""), index)
        rejected(manifest.replace("\"core\":\"vecx\"", "\"core\":\"vecx\",\"core\":\"other\""), index)
        rejected("""{"tag":"cores-1"}""", CoreChannelJsonKind.LEGACY_MANIFEST)
        rejected(history.replace("false", "\"false\""), CoreChannelJsonKind.RELEASE_HISTORY)
        rejected(history.replace(",\"assets\":[{\"name\":\"manifest.json\"}]", ""), CoreChannelJsonKind.RELEASE_HISTORY)
        rejected(history.replace("\"name\":\"manifest.json\"", "\"name\":null"), CoreChannelJsonKind.RELEASE_HISTORY)
    }

    @Test fun invalidGrammarUnicodeAndBoundsFailClosed() {
        val kind = CoreChannelJsonKind.INDEX_ENVELOPE
        for (value in listOf("NaN", "Infinity", "-Infinity", "+1", "01", "1.", "1e", "1e+", "[0,]", "{\"a\":0,}",
            "\"\\x\"", "\"\\u00gg\"", "\"\\ud800\"", "\"\\udc00\"", "\"\\ud800x\"", "\"raw\ncontrol\"")) {
            rejected(envelope.dropLast(1) + ",\"extra\":$value}", kind)
        }
        rejected("\uFEFF$envelope", kind)
        rejected("$envelope$envelope", kind)
        for (end in 0 until envelope.length) rejected(envelope.substring(0, end), kind)
        val maxKey = "a".repeat(1024)
        accepted(envelope.dropLast(1) + ",\"$maxKey\":null}", kind)
        rejected(envelope.dropLast(1) + ",\"${maxKey}a\":null}", kind)
        fun nested(depth: Int) = envelope.dropLast(1) + ",\"extra\":" + "[".repeat(depth) + "0" + "]".repeat(depth) + "}"
        accepted(nested(63), kind)
        rejected(nested(64), kind)
        fun manyKeys(count: Int) = envelope.dropLast(1) + (1..count).joinToString("") { ",\"k$it\":0" } + "}"
        accepted(manyKeys(16_382), kind)
        rejected(manyKeys(16_383), kind)
        val tooLarge = ByteArray(8 * 1024 * 1024 + 1)
        check(runCatching { decodeStrictCoreChannelJson(tooLarge, kind) }.exceptionOrNull() is GameCoreSignatureException)
        check(runCatching { decodeStrictCoreChannelJson(byteArrayOf(0xc0.toByte(), 0x80.toByte()), kind) }.exceptionOrNull() is GameCoreSignatureException)
    }

    @Test fun cancellationDuringLargeInputIsPropagated() {
        val input = (envelope.dropLast(1) + ",\"extra\":\"" + "a".repeat(65_536) + "\"}").toByteArray()
        val kind = CoreChannelJsonKind.INDEX_ENVELOPE
        var checks = 0
        decodeStrictCoreChannelJson(input, kind) { checks++ }
        check(checks > 16)
        for (cancelAt in 1..checks) {
            val cancelled = CancellationException("cancelled")
            var visited = 0
            check(runCatching { decodeStrictCoreChannelJson(input, kind) {
                if (++visited == cancelAt) throw cancelled
            } }.exceptionOrNull() === cancelled)
            check(visited == cancelAt)
        }
    }

    @Test fun typedCollectionsAreBoundedBeforeDtoAllocation() {
        // These are grammar-only fixtures. Identity/uniqueness is validated later.
        val release = """{"tag_name":"cores-1","draft":false,"prerelease":false,"assets":[]}"""
        fun repeated(value: String, count: Int): String =
            List(count) { value }.joinToString(",", "[", "]")
        accepted(repeated(release, 100), CoreChannelJsonKind.RELEASE_HISTORY)
        rejected(repeated(release, 101), CoreChannelJsonKind.RELEASE_HISTORY)

        for (kind in listOf(CoreChannelJsonKind.INDEX_MANIFEST, CoreChannelJsonKind.LEGACY_MANIFEST)) {
            accepted(manifest.replace("[$core]", repeated(core, 16_384)), kind)
            rejected(manifest.replace("[$core]", repeated(core, 16_385)), kind)
        }

        // The asset limit is cumulative across distinct release objects, not reset
        // for each nested array. Both fixtures are well below the wire-byte limit.
        fun historyWithAssets(first: Int, second: Int): String =
            "[" + release.replace("[]", repeated("""{"name":"a"}""", first)) + "," +
                release.replace("cores-1", "cores-2")
                    .replace("[]", repeated("""{"name":"b"}""", second)) + "]"
        accepted(historyWithAssets(60_000, 60_000), CoreChannelJsonKind.RELEASE_HISTORY)
        rejected(historyWithAssets(60_000, 60_001), CoreChannelJsonKind.RELEASE_HISTORY)
    }
}
