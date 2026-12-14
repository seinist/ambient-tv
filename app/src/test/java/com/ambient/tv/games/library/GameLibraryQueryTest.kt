package com.ambient.tv.games.library

import java.util.Locale
import org.junit.Assert.*
import org.junit.Test

class GameLibraryQueryTest {
    @Test fun catalogPreferenceWriteRequiresExactCapturedRevisionAndLock() {
        val lock = Any()
        val captured = GameLibraryRevision(0, "folders", "old choices", "sources", "old scope")
        var current = captured
        var writes = 0
        fun publish() = withCurrentGameCatalogRevision(lock, captured, { current }) {
            assertTrue(Thread.holdsLock(lock))
            ++writes
        }
        assertEquals(1, publish())
        for (replacement in listOf(captured.copy(folders = "new folders"),
            captured.copy(overrides = "new choices"), captured.copy(sources = "new sources"),
            captured.copy(sourceScopes = "new scope"))) {
            current = replacement
            assertNull(publish())
        }
        assertEquals(1, writes)
    }

    @Test fun preferenceRevisionKeepsOnlyTheExactCapturedConfiguration() {
        val values = mutableMapOf<String, Any>("game_library_folders" to "folders A",
            "game_library_overrides" to "overrides A", "file_sources" to "sources A",
            "file_playback_scopes" to "scopes A", "unrelated" to 4)
        val captured = gameCatalogPreferenceRevision(values)
        values["game_library_overrides"] = "overrides B"
        values["file_playback_scopes"] = "scopes B"
        assertEquals(GameLibraryRevision(0, "folders A", "overrides A", "sources A", "scopes A"), captured)
        assertNotEquals(captured, gameCatalogPreferenceRevision(values))
        assertEquals(GameLibraryRevision(0, "[]", "[]", "[]", "{}"), gameCatalogPreferenceRevision(emptyMap<String, Any>()))
    }

    @Test fun searchFoldingMatchesLiteralIgnoreCaseWithoutAsciiOrWildcardRegressions() {
        val titles = listOf("Ärger", "İSTANBUL", "dotless ı", "ΟΣ ος", "Straße", "100%_done's",
            "\uD801\uDC00\uD801\uDC28", "two words", "A\u0000B")
        val queries = listOf("är", "i", "I", "ı", "σ", "ς", "ss", "%_", "'s", "\uD801\uDC28", " ", "\u0000")
        for (title in titles) for (query in queries) {
            assertEquals("$title / $query", title.contains(query, ignoreCase = true),
                gameSearchKey(title).contains(gameSearchKey(query)))
        }
    }

    @Test fun blobSortKeysGroupSymbolsBeforeLettersAndPreserveRootLowercaseUtf16Order() {
        val values = listOf("9 Games", "~Game", "[Game]", "Zulu", "alpha", "İ", "I", "Ä", "ß", "\uE000", "\uD801\uDC00", "a", "aA")
        val byBlob = values.sortedWith { a, b ->
            val left = gameSortKey(a); val right = gameSortKey(b)
            var result = 0
            for (i in 0 until minOf(left.size, right.size)) {
                result = (left[i].toInt() and 255).compareTo(right[i].toInt() and 255)
                if (result != 0) break
            }
            if (result == 0) left.size.compareTo(right.size) else result
        }
        assertEquals(values.sortedWith(compareBy<String> { gameIndexLetter(it) != '#' }
            .thenBy { it.lowercase(Locale.ROOT) }), byBlob)
        assertEquals(listOf('#', '#', '#', '#', '#'), byBlob.take(5).map(::gameIndexLetter))
    }

    @Test fun indexIncludesNumbersSymbolsWhitespaceAndNonAsciiLetters() {
        assertEquals('#', gameIndexLetter("  1942"))
        assertEquals('#', gameIndexLetter("[Demo]"))
        assertEquals('#', gameIndexLetter("~Title"))
        assertEquals('#', gameIndexLetter(""))
        assertEquals('A', gameIndexLetter(" alpha"))
        assertEquals('Ä', gameIndexLetter("Älpler"))
        assertEquals('Р', gameIndexLetter("Русский"))
    }

    @Test fun arbitrarySearchAndSectionStayBoundParameters() {
        val sql = gameLibrarySql(GameLibraryQuery(section = "snes' OR 1=1 --", search = "%_'") , "auto")
        assertFalse(sql.sql.contains("OR 1=1"))
        assertFalse(sql.sql.contains("%_"))
        assertArrayEquals(arrayOf("snes' OR 1=1 --", "%_'", "%_'"), sql.args)
        assertTrue(sql.sql.contains("instr("))
        assertFalse(sql.sql.contains("LIKE"))
    }

    @Test fun recentSectionAlwaysKeepsNewestFirstAndFullLibraryHasNoImplicitCap() {
        val recent = gameLibrarySql(GameLibraryQuery(section = "recent", descending = true), "auto")
        assertTrue(recent.sql.contains("q.last_played DESC"))
        assertFalse(recent.sql.contains(" LIMIT "))
        assertTrue(gameLibrarySql(GameLibraryQuery(limit = 24), "auto").sql.endsWith(" LIMIT 24"))
        assertTrue(gameLibrarySql(GameLibraryQuery(limit = -1), "auto").sql.endsWith(" LIMIT 0"))
    }

    @Test fun browseProjectionRetainsExactlyTheFullQueryMembershipAndOrder() {
        for (style in listOf("auto", "internal", "filename", "unknown")) {
            for (section in listOf("all", "favorites", "recent", "snes")) {
                for (sort in listOf("name", "system", "recent")) for (descending in listOf(false, true)) {
                    val request = GameLibraryQuery(section = section, search = "A%_",
                        sort = sort, descending = descending, limit = 23)
                    val full = gameLibrarySql(request, style)
                    val browse = gameLibrarySql(request, style, GameLibraryProjection.BROWSE)
                    assertArrayEquals(full.args, browse.args)
                    assertEquals(full.sql.substringAfter("FROM game_query"), browse.sql.substringAfter("FROM game_query"))
                    assertFalse(browse.sql.contains("g.path"))
                    assertFalse(browse.sql.contains("g.internal_title"))
                    assertTrue(browse.sql.contains("q.cover_path"))
                }
            }
        }
    }

    @Test fun indexProjectionPreservesEverySortAndWindowIdsStayBoundAndLimited() {
        for (style in listOf("auto", "internal", "filename"))
            for (section in listOf("all", "favorites", "recent", "snes"))
                for (sort in listOf("name", "system", "recent")) for (descending in listOf(false, true)) {
                    val request = GameLibraryQuery(section = section, search = "Mario", sort = sort, descending = descending)
                    val cards = gameLibrarySql(request, style, GameLibraryProjection.BROWSE)
                    val index = gameLibrarySql(request, style, GameLibraryProjection.INDEX)
                    assertArrayEquals(cards.args, index.args)
                    assertEquals(cards.sql.substringAfter("FROM game_query"), index.sql.substringAfter("FROM game_query"))
                    assertFalse(index.sql.contains("q.cover_path"))
                    assertFalse(index.sql.contains("q.backdrop_path"))
                }
        val ids = listOf("deep", "x' OR 1=1 --")
        val window = gameLibrarySql(GameLibraryQuery(), "auto", GameLibraryProjection.BROWSE, fileIds = ids)
        assertArrayEquals(ids.toTypedArray(), window.args)
        assertTrue(window.sql.contains("q.file_id IN (?,?)"))
        assertTrue(window.sql.endsWith("ORDER BY q.file_id ASC"))
        assertFalse(window.sql.contains("OR 1=1"))
        assertTrue(gameLibrarySql(GameLibraryQuery(), "auto", fileIds = emptyList()).sql.contains("WHERE 0"))
        try {
            gameLibrarySql(GameLibraryQuery(), "auto", fileIds = List(97) { it.toString() })
            fail("unbounded window")
        } catch (_: IllegalArgumentException) {}
    }

    @Test fun digestSeparatesFieldsAndDoesNotConfuseEmbeddedSeparators() {
        assertNotEquals(gameQueryDigest(listOf("a", "bc")), gameQueryDigest(listOf("ab", "c")))
        assertNotEquals(gameQueryDigest(listOf("a\u0000b", "c")), gameQueryDigest(listOf("a", "b\u0000c")))
        assertEquals(64, gameQueryDigest(emptyList()).length)
    }

    @Test fun fastSearchAndFilenamePathsPreserveUnicodeAndAsciiContracts() {
        val random = kotlin.random.Random(594)
        val whitespace = Regex("\\s+")
        val inputs = listOf("", "already lowercase", "ASCII_123!", " \t\r\nGame ", "İıΣσςß",
            "Game\u00a0Name", "\uD801\uDC00", "\uD800", "\uDC00", "A\u0000B") +
            List(2000) { buildString { repeat(random.nextInt(0, 80)) {
                append(random.nextInt(0, 65536).toChar())
            } } } +
            List(2000) { buildString { repeat(random.nextInt(0, 80)) {
                append(random.nextInt(0, 128).toChar())
            } } }
        for (value in inputs) {
            val expected = buildString(value.length) {
                var at = 0
                while (at < value.length) {
                    val point = value.codePointAt(at)
                    appendCodePoint(Character.toLowerCase(Character.toUpperCase(point)))
                    at += Character.charCount(point)
                }
            }
            assertEquals(expected, gameSearchKey(value))
            assertEquals(value.trimStart().firstOrNull()?.takeIf { it.isLetter() }?.uppercaseChar() ?: '#',
                gameIndexLetter(value))
            assertEquals(value.substringBeforeLast('.', value).replace('_', ' ').replace(whitespace, " ").trim(),
                gameDisplayFileName(value))
        }
    }

    @Test fun digestPreservesEveryUtf16CodeUnitAndStreamsAcrossBufferBoundaries() {
        fun reference(fields: List<String>): String {
            val bytes = java.io.ByteArrayOutputStream()
            java.io.DataOutputStream(bytes).use { output ->
                fields.forEach { field ->
                    output.writeInt(field.length)
                    output.writeChars(field)
                }
            }
            return java.security.MessageDigest.getInstance("SHA-256")
                .digest(bytes.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 255) }
        }
        val distinct = listOf("?", "\uFFFD", "\uD800", "\uD801", "\uDC00", "\u0000", "", "\uD800\uDC00")
        assertEquals(distinct.size, distinct.map { gameQueryDigest(listOf(it)) }.toSet().size)
        val random = kotlin.random.Random(594)
        val cases = listOf(emptyList(), listOf(""), listOf("", ""), distinct) +
            listOf(255, 256, 257, 511, 512, 513, 8193).map { size ->
                listOf("prefix", "\uD800".repeat(size), "", "suffix")
            } + List(500) {
                List(random.nextInt(0, 8)) {
                    buildString { repeat(random.nextInt(0, 1024)) {
                        append(random.nextInt(0, 65536).toChar())
                    } }
                }
            }
        for (fields in cases) assertEquals(reference(fields), gameQueryDigest(fields))
    }
}
