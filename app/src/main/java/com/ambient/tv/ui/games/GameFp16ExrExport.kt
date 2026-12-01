package com.ambient.tv.ui.games

import java.io.ByteArrayOutputStream
import java.io.OutputStream

/**
 * Minimal OpenEXR v2, single-part uncompressed scanline image.
 * Native input is little-endian width/height + top-down interleaved RGBA HALF.
 * No Bitmap, color conversion, resampling, or float conversion on the JVM.
 */
internal object GameFp16ExrExport {
    private const val MAX_PIXELS = 4L * 1024 * 1024
    private fun ByteArray.le32(offset: Int): Int =
        (this[offset].toInt() and 255) or ((this[offset + 1].toInt() and 255) shl 8) or
            ((this[offset + 2].toInt() and 255) shl 16) or ((this[offset + 3].toInt() and 255) shl 24)

    fun validate(data: ByteArray): Pair<Int, Int> {
        require(data.size >= 8)
        val width = data.le32(0)
        val height = data.le32(4)
        val count = width.toLong() * height
        require(width > 0 && height > 0 && count <= MAX_PIXELS && data.size.toLong() == 8 + count * 8)
        return width to height
    }

    private fun OutputStream.i32(value: Int) {
        repeat(4) { write(value ushr (8 * it) and 255) }
    }
    private fun OutputStream.i64(value: Long) {
        repeat(8) { write((value ushr (8 * it) and 255).toInt()) }
    }
    private fun OutputStream.f32(value: Float) = i32(value.toRawBits())
    private fun OutputStream.cstr(value: String) {
        write(value.toByteArray(Charsets.US_ASCII))
        write(0)
    }
    private fun OutputStream.attribute(name: String, type: String, block: ByteArrayOutputStream.() -> Unit) {
        val payload = ByteArrayOutputStream().apply(block).toByteArray()
        cstr(name); cstr(type); i32(payload.size); write(payload)
    }

    fun write(data: ByteArray, output: OutputStream) {
        val (width, height) = validate(data)
        val header = ByteArrayOutputStream().apply {
            i32(20000630); i32(2) // magic, version (scanline, single part)
            attribute("channels", "chlist") {
                // EXR scanline channels are sorted by channel name.
                for (channel in listOf("A", "B", "G", "R")) {
                    cstr(channel); i32(1) // HALF
                    write(1); write(byteArrayOf(0, 0, 0)) // pLinear, reserved
                    i32(1); i32(1)
                }
                write(0)
            }
            attribute("compression", "compression") { write(0) }
            for (window in listOf("dataWindow", "displayWindow")) {
                attribute(window, "box2i") { i32(0); i32(0); i32(width - 1); i32(height - 1) }
            }
            attribute("lineOrder", "lineOrder") { write(0) }
            attribute("pixelAspectRatio", "float") { f32(1f) }
            attribute("screenWindowCenter", "v2f") { f32(0f); f32(0f) }
            attribute("screenWindowWidth", "float") { f32(1f) }
            attribute("chromaticities", "chromaticities") {
                // Rec.709/sRGB primaries, D65; scRGB uses linear transfer.
                listOf(.64f, .33f, .30f, .60f, .15f, .06f, .3127f, .3290f).forEach { f32(it) }
            }
            attribute("whiteLuminance", "float") { f32(80f) }
            attribute("comments", "string") {
                write("Linear scRGB; 1.0 = 80 cd/m2; unfiltered core source".toByteArray(Charsets.US_ASCII))
            }
            write(0)
        }.toByteArray()
        val rowBytes = width * 8
        output.write(header)
        val firstChunk = header.size.toLong() + 8L * height
        for (y in 0 until height) output.i64(firstChunk + y.toLong() * (8L + rowBytes))
        val row = ByteArray(rowBytes)
        val channels = intArrayOf(3, 2, 1, 0)
        for (y in 0 until height) {
            output.i32(y); output.i32(rowBytes)
            for ((plane, channel) in channels.withIndex()) for (x in 0 until width) {
                val source = 8 + y * rowBytes + x * 8 + channel * 2
                val dest = (plane * width + x) * 2
                row[dest] = data[source]; row[dest + 1] = data[source + 1]
            }
            output.write(row)
        }
    }
}
