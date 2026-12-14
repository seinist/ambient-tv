package com.ambient.tv.x

import java.security.MessageDigest
import java.util.Base64
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

/**
 * The `x-client-transaction-id` header x.com's web client sends with every API request.
 *
 * Ported from XClientTransaction (iSarabjitDhiman, MIT) by way of Squawker's Dart port (MIT).
 * Everything is computed on the device from x.com's own page and sign module; no third-party
 * generator service is involved. Pure Kotlin so it can be tested off-device.
 */
class XTransactionId private constructor(
    private val keyBytes: IntArray,
    private val animationKey: String,
) {
    /** The header for one request; [nowMs] and [random] are injectable for tests. */
    fun generate(method: String, path: String, nowMs: Long = System.currentTimeMillis(), random: Int = (0..255).random()): String {
        val timeNow = ((nowMs - EPOCH_MS) / 1000).toInt()
        val timeBytes = IntArray(4) { (timeNow shr (it * 8)) and 0xFF }
        val hash = MessageDigest.getInstance("SHA-256")
            .digest("$method!$path!$timeNow$KEYWORD$animationKey".toByteArray(Charsets.UTF_8))
        val bytes = keyBytes.toList() + timeBytes.toList() + hash.take(16).map { it.toInt() and 0xFF } + ADDITIONAL_RANDOM_NUMBER
        val out = ByteArray(bytes.size + 1)
        out[0] = random.toByte()
        bytes.forEachIndexed { index, value -> out[index + 1] = (value xor random).toByte() }
        return Base64.getEncoder().encodeToString(out).trimEnd('=')
    }

    companion object {
        private const val EPOCH_MS = 1_682_924_400_000L
        private const val KEYWORD = "obfiowerehiring"
        private const val ADDITIONAL_RANDOM_NUMBER = 3
        private const val TOTAL_TIME = 4096.0

        private val indicesRegex = Regex("""(\(\w\[(\d{1,2})\],\s*16\))+""")
        private val verificationRegex = Regex(
            """<meta[^>]*name=["']twitter-site-verification["'][^>]*>""", RegexOption.IGNORE_CASE)
        private val contentRegex = Regex("""content=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        private val pathDataRegex = Regex("""<path[^>]*\sd=["']([^"']+)["']""", RegexOption.IGNORE_CASE)

        /** Builds the generator from x.com's page HTML and the sign module's source text. */
        fun fromSources(homePageHtml: String, signFileText: String): XTransactionId {
            val indices = indicesRegex.findAll(signFileText).map { it.groupValues[2].toInt() }.toList()
            if (indices.isEmpty()) throw XClientChanged("key byte indices not found")
            val key = verificationRegex.find(homePageHtml)?.value?.let { contentRegex.find(it)?.groupValues?.get(1) }
                ?: throw XClientChanged("site verification key not found")
            val keyBytes = Base64.getDecoder().decode(key).map { it.toInt() and 0xFF }.toIntArray()
            val rowIndex = keyBytes[indices[0]] % 16
            val frameTimeProduct = indices.drop(1).fold(1) { acc, index -> acc * (keyBytes[index] % 16) }
            val frameTime = jsRound(frameTimeProduct / 10.0) * 10
            val frames = frameRows(homePageHtml, keyBytes[5] % 4)
            val row = frames.getOrNull(rowIndex) ?: throw XClientChanged("animation frame row $rowIndex missing")
            return XTransactionId(keyBytes, animate(row, frameTime / TOTAL_TIME))
        }

        /** The second path of the `loading-x-anim-N` SVG, split into its curve segments. */
        internal fun frameRows(html: String, frame: Int): List<List<Int>> {
            val start = Regex("""id=["']loading-x-anim-$frame["']""").findAll(html)
                .firstOrNull { match -> html.lastIndexOf('<', match.range.first).let { html.startsWith("<svg", it) } }
                ?.range?.first ?: throw XClientChanged("animation frame $frame not found")
            val end = html.indexOf("</svg>", start).takeIf { it > 0 } ?: html.length
            val paths = pathDataRegex.findAll(html.substring(start, end)).map { it.groupValues[1] }.toList()
            val data = paths.getOrNull(1) ?: throw XClientChanged("animation path missing")
            return data.drop(9).split('C').map { segment ->
                segment.replace(Regex("""[^\d]+"""), " ").trim().split(Regex("""\s+""")).filter { it.isNotEmpty() }.map(String::toInt)
            }.filter { it.isNotEmpty() }
        }

        internal fun animate(frames: List<Int>, targetTime: Double): String {
            val fromColor = doubleArrayOf(frames[0].toDouble(), frames[1].toDouble(), frames[2].toDouble(), 1.0)
            val toColor = doubleArrayOf(frames[3].toDouble(), frames[4].toDouble(), frames[5].toDouble(), 1.0)
            val toRotation = solve(frames[6].toDouble(), 60.0, 360.0, rounding = true)
            val curves = frames.drop(7).mapIndexed { index, value ->
                solve(value.toDouble(), if (index % 2 != 0) -1.0 else 0.0, 1.0, rounding = false)
            }
            val value = cubic(curves, targetTime)
            val color = DoubleArray(4) { (fromColor[it] * (1 - value) + toColor[it] * value).coerceIn(0.0, 255.0) }
            val rotation = toRotation * value
            val radians = rotation * PI / 180
            val matrix = doubleArrayOf(cos(radians), -sin(radians), sin(radians), cos(radians))
            val parts = mutableListOf<String>()
            for (i in 0 until 3) parts += roundHalfAwayFromZero(color[i]).toString(16)
            for (entry in matrix) {
                val rounded = abs(roundTo2(entry))
                val hex = floatToHex(rounded)
                parts += when {
                    hex.startsWith(".") -> "0$hex".lowercase()
                    hex.isNotEmpty() -> hex
                    else -> "0"
                }
            }
            parts += listOf("0", "0")
            return parts.joinToString("").replace(Regex("""[.\-]"""), "")
        }

        private fun solve(value: Double, min: Double, max: Double, rounding: Boolean): Double {
            val result = value * (max - min) / 255.0 + min
            return if (rounding) floor(result) else roundTo2(result)
        }

        internal fun cubic(curves: List<Double>, time: Double): Double {
            if (time <= 0.0) {
                val gradient = when {
                    curves[0] > 0.0 -> curves[1] / curves[0]
                    curves[1] == 0.0 && curves[2] > 0.0 -> curves[3] / curves[2]
                    else -> 0.0
                }
                return gradient * time
            }
            if (time >= 1.0) {
                val gradient = when {
                    curves[2] < 1.0 -> (curves[3] - 1.0) / (curves[2] - 1.0)
                    curves[2] == 1.0 && curves[0] < 1.0 -> (curves[1] - 1.0) / (curves[0] - 1.0)
                    else -> 0.0
                }
                return 1.0 + gradient * (time - 1.0)
            }
            var start = 0.0
            var end = 1.0
            var mid = 0.0
            while (start < end) {
                mid = (start + end) / 2
                val estimate = bezier(curves[0], curves[2], mid)
                if (abs(time - estimate) < 0.00001) return bezier(curves[1], curves[3], mid)
                if (estimate < time) start = mid else end = mid
            }
            return bezier(curves[1], curves[3], mid)
        }

        private fun bezier(a: Double, b: Double, m: Double) =
            3.0 * a * (1 - m) * (1 - m) * m + 3.0 * b * (1 - m) * m * m + m * m * m

        /** JavaScript's Math.round: a half rounds up, towards positive infinity. */
        internal fun jsRound(value: Double): Int {
            val x = floor(value)
            return if (value - x >= 0.5) ceil(value).toInt() else x.toInt()
        }

        private fun roundHalfAwayFromZero(value: Double): Long =
            if (value < 0) -(abs(value) + 0.5).toLong() else (value + 0.5).toLong()

        private fun roundTo2(value: Double): Double = (value * 100).let {
            if (it < 0) -roundHalfAwayFromZero(-it).toDouble() else roundHalfAwayFromZero(it).toDouble()
        } / 100.0

        /** A non-negative number in hexadecimal, fraction included (2.75 → "2.C"). */
        internal fun floatToHex(input: Double): String {
            val result = StringBuilder()
            var quotient = input.toLong()
            val fraction = input - quotient
            var current = input
            while (quotient > 0) {
                quotient = (current / 16).toLong()
                val remainder = (current - quotient * 16.0).toInt()
                result.insert(0, if (remainder > 9) (remainder + 55).toChar() else ('0' + remainder))
                current = quotient.toDouble()
            }
            if (fraction == 0.0) return result.toString()
            result.append('.')
            var rest = fraction
            while (rest > 0) {
                rest *= 16
                val integer = rest.toInt()
                rest -= integer
                result.append(if (integer > 9) (integer + 55).toChar() else ('0' + integer))
            }
            return result.toString()
        }
    }
}

/** x.com changed something the client depends on (page layout, sign module, query ids). */
class XClientChanged(message: String) : IllegalStateException(message)
