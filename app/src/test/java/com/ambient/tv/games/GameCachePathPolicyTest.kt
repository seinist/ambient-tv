package com.ambient.tv.games

import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class GameCachePathPolicyTest {
    private val forbidden = Regex("[\\u0000-\\u001f:*?\"<>|]")
    private fun oldName(name: String): String =
        name.substringAfterLast('/').substringAfterLast('\\').replace(forbidden, "_").ifBlank { "game" }

    private fun oldRelative(name: String): String? {
        val normalized = name.replace('\\', '/')
        if (normalized.isBlank() || normalized.startsWith('/') || ':' in normalized) return null
        val parts = normalized.split('/')
        if (parts.any { it.isBlank() || it == "." || it == ".." ||
                it.startsWith(".") || oldName(it) != it }) return null
        return parts.joinToString("/")
    }

    private fun checkPath(path: String) {
        assertEquals(oldName(path), safeGameCacheName(path))
        val wellFormed = path.codePoints().noneMatch { it in 0xD800..0xDFFF }
        assertEquals(if (wellFormed) oldRelative(path) else null, safeGameCacheRelativePath(path))
    }

    @Test fun allUtf16CodeUnitsPreserveNameMappingAndRejectInvalidRelativePaths() {
        for (i in 0..65535) {
            val c = i.toChar()
            for (path in listOf("$c", "a" + c + "b", "dir/$c", "$c/file", "dir\\" + c + "foo", " $c "))
                checkPath(path)
        }
    }

    @Test fun supplementaryUnicodeAndMalformedPairs() {
        for (codePoint in 0x10000..0x10ffff) {
            val path = "dir/" + String(Character.toChars(codePoint)) + ".rom"
            assertEquals(path, safeGameCacheRelativePath(path))
        }
        assertNull(safeGameCacheRelativePath("dir/\uD800/\uDC00.rom"))
        assertNull(safeGameCacheRelativePath("dir/\uDC00\uD800.rom"))
        assertNull(safeGameCacheRelativePath("dir/\uD800\uD800.rom"))
    }

    @Test fun mixedSeparatorsUnicodeWhitespaceAndForbiddenCharactersPreservePolicy() {
        val random = Random(72)
        val alphabet = "abc .:/\\?*<>|\"\t\n\u00a0\u2003\u200bä🎮"
        repeat(50_000) {
            checkPath(buildString {
                repeat(random.nextInt(0, 80)) {
                    append(if (random.nextBoolean()) alphabet[random.nextInt(alphabet.length)]
                        else random.nextInt(65536).toChar())
                }
            })
        }
        val name = "game.gba"
        assertSame(name, safeGameCacheName(name))
        assertSame(name, safeGameCacheRelativePath(name))
        assertEquals("Disc/track.bin", safeGameCacheRelativePath("Disc\\track.bin"))
    }
}
