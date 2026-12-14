package com.ambient.tv.games.metadata

import java.io.Closeable
import java.io.IOException
import kotlin.random.Random
import org.junit.Test

class GameProviderResponseTest {
    @Test fun lengthContract() {
        for (max in 1L..128) for (actual in -1L..max+1)
            for (declared in listOf(-2L,-1L,0L,actual,actual+1,max+1)) {
                val expected = declared >= -1 && declared <= max && actual in 0..max &&
                    (declared == -1L || declared == actual)
                check(runCatching { validateGameProviderJsonLength(declared,actual,max) }.isSuccess == expected)
            }
    }

    @Test fun strictUtf8DepthAndCancellation() {
        val random = Random(594)
        repeat(20000) {
            val depth = random.nextInt(0,200)
            val chars = listOf("a", "[", "]", "{", "}", "\\\"", "\\\\", "ä", "😀", "\\n")
            val quoted = "\"" + (0 until random.nextInt(0,40)).joinToString("") { chars.random(random) } + "\""
            val text = "[".repeat(depth)+quoted+"]".repeat(depth)
            check(decodeGameProviderJson(text.toByteArray()) {} == text.takeIf { depth <= 128 })
        }
        for (bad in listOf(byteArrayOf(0xc0.toByte(),0x80.toByte()),
            byteArrayOf(0xed.toByte(),0xa0.toByte(),0x80.toByte()),
            byteArrayOf(0xf0.toByte(),0x9f.toByte()), byteArrayOf(0xff.toByte())))
            check(decodeGameProviderJson(bad) {} == null)
        for (bad in listOf("[", "]", "\"abc", "[[{}]"))
            check(decodeGameProviderJson(bad.toByteArray()) {} == null)
        var calls = 0
        check(runCatching {
            decodeGameProviderJson(("\""+"a".repeat(20000)+"\"").toByteArray()) {
                if (++calls == 5) throw java.util.concurrent.CancellationException()
            }
        }.exceptionOrNull() is java.util.concurrent.CancellationException)
    }

    @Test fun closeBeforeResultAndPreservePrimaryError() {
        for (consumeFails in listOf(false,true)) for (closeFails in listOf(false,true)) {
            val events = mutableListOf<String>()
            val resource = Closeable { events += "close"; if (closeFails) throw IOException("close") }
            val result = runCatching {
                consumeClosedGameProviderResponse(resource,{events += "active"}) {
                    events += "consume"; if (consumeFails) throw IOException("consume"); 42
                }
            }
            check(events == if (consumeFails || closeFails) listOf("active","consume","close")
                else listOf("active","consume","close","active"))
            check(result.isSuccess == (!consumeFails && !closeFails))
            if (consumeFails && closeFails) check(result.exceptionOrNull()!!.suppressed.single().message == "close")
        }
        for (cancelAt in 1..2) {
            var calls = 0
            var closed = false
            check(runCatching {
                consumeClosedGameProviderResponse(Closeable {closed = true}, {
                    if (++calls == cancelAt) throw java.util.concurrent.CancellationException()
                }) { 1 }
            }.exceptionOrNull() is java.util.concurrent.CancellationException)
            check(closed)
        }
    }
}
