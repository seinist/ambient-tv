package com.ambient.tv.games

import com.ambient.tv.data.files.SeekableMedia
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CancellationException

class GameLaunchHeaderTest {
    private class Source(private val bytes: ByteArray, private val chunk: Int, private val declared: Long = bytes.size.toLong()) : SeekableMedia {
        override val size = declared
        var readBytes = 0
        override fun read(position: Long, buffer: ByteArray, count: Int): Int {
            if (position >= bytes.size) return -1
            val n = minOf(count, chunk, bytes.size - position.toInt())
            bytes.copyInto(buffer, 0, position.toInt(), position.toInt() + n)
            readBytes += n
            return n
        }
        override fun close() = Unit
    }

    @Test fun authoritativeDiscAndWadHeadersSurvivePartialReadsBeforeLaunch() {
        val wii = ByteBuffer.allocate(64).order(ByteOrder.BIG_ENDIAN).putInt(0x18, 0x5D1C9EA3).array()
        val cube = ByteBuffer.allocate(64).order(ByteOrder.BIG_ENDIAN).putInt(0x1c, 0xC2339F3D.toInt()).array()
        val doom = "IWAD".toByteArray() + ByteArray(60)
        val wad = ByteBuffer.allocate(64).order(ByteOrder.BIG_ENDIAN).putInt(0, 0x20).putShort(4, 0x4973.toShort()).array()
        for ((filename, data, system) in listOf(Triple("game.iso", wii, "wii"),
                Triple("game.iso", cube, "gamecube"), Triple("game.wad", doom, "doom"), Triple("game.wad", wad, "wii"))) {
            for (chunk in 1..32) {
                val source = Source(data, chunk)
                val header = readGameLaunchHeader(source, filename)
                assertEquals(system, GameSystems.forDiscHeader(filename, header)?.id)
                assertEquals(32, source.readBytes)
            }
        }
        assertEquals("doom", GameSystems.forDiscHeader("tiny.wad",
            readGameLaunchHeader(Source("IWAD".toByteArray(), 1), "tiny.wad"))?.id)
    }

    @Test fun truncatedOrCancelledHeaderNeverBecomesAFolderGuess() {
        assertThrows(IOException::class.java) { readGameLaunchHeader(Source(ByteArray(31), 3), "game.iso") }
        assertThrows(IOException::class.java) { readGameLaunchHeader(Source(ByteArray(10), 3, 64), "game.iso") }
        assertThrows(IOException::class.java) { readGameLaunchHeader(Source(ByteArray(10), 3, 64), "game.wad") }
        var checks = 0
        assertThrows(CancellationException::class.java) {
            readGameLaunchHeader(Source(ByteArray(64), 1), "game.iso") {
                if (++checks == 3) throw CancellationException()
            }
        }
    }
}
