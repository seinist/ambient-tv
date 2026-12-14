package com.ambient.tv.games

import java.io.IOException
import org.junit.Assert.*
import org.junit.Test

class GameDirectFilenameTest {
    private fun rejects(name: String) {
        assertTrue(runCatching { requireDirectGameFilename(name) }.exceptionOrNull() is IOException)
    }

    @Test fun onlySafeSingleNamesAreAccepted() {
        for (name in listOf("Disc 1.iso", "ディスク.iso", "Game 🎮.iso", "track01.bin"))
            assertEquals(name, requireDirectGameFilename(name))
        for (name in listOf("", " ", ".", "..", ".hidden.iso", "../game.iso",
            "dir/game.iso", "dir\\game.iso", "C:game.iso", "a\u0000.iso", "a?.iso"))
            rejects(name)
    }

    @Test fun malformedUtf16CannotReachNativeVfs() {
        for (unit in 0xD800..0xDFFF) {
            rejects(unit.toChar().toString())
            rejects("game" + unit.toChar() + ".iso")
        }
        for (codePoint in 0x10000..0x10ffff step 257) {
            val name = String(Character.toChars(codePoint)) + ".iso"
            assertEquals(name, requireDirectGameFilename(name))
        }
    }

    @Test fun enforcesUtf8ByteLimitWithoutRewritingNames() {
        for (name in listOf("a".repeat(4096), "ä".repeat(2048), "🎮".repeat(1024))) {
            assertEquals(name, requireDirectGameFilename(name))
            rejects(name + "a")
        }
    }
}
