package com.ambient.tv.games.library

import android.database.sqlite.SQLiteDatabase
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = android.app.Application::class, manifest = Config.NONE)
class GameLibraryQueryIndexTest {
    private lateinit var db: SQLiteDatabase

    @Before fun create() {
        db = SQLiteDatabase.create(null)
        db.execSQL("""CREATE TABLE game_entries (folder_id TEXT NOT NULL,file_id TEXT NOT NULL,
            source_id TEXT NOT NULL,path TEXT NOT NULL,filename TEXT NOT NULL,system_id TEXT NOT NULL,
            internal_title TEXT,file_size INTEGER,modified INTEGER,verified_title TEXT,
            dat_version INTEGER NOT NULL DEFAULT -1,
            PRIMARY KEY(folder_id,file_id))""")
        GameLibraryQueryIndex.create(db)
    }
    @After fun close() = db.close()

    private fun game(id: String, name: String, system: String = "snes", favorite: Boolean = false, played: Long = 0) =
        LibraryGame(fileId = id, folderId = "folder", sourceId = "nas", path = "$name.sfc",
            filename = "$name.sfc", systemId = system, title = name, internalTitle = name,
            size = 1, modified = 1, favorite = favorite, lastPlayed = played)

    private fun insert(game: LibraryGame) {
        db.execSQL("INSERT INTO game_entries VALUES(?,?,?,?,?,?,?,?,?,?,?)", arrayOf<Any?>(
            game.folderId, game.fileId, game.sourceId, game.path, game.filename, game.systemId,
            game.internalTitle, game.size, game.modified, game.verifiedTitle, game.datVersion))
        GameLibraryQueryIndex.put(db, game, game.systemId)
    }

    private fun names(query: GameLibraryQuery, style: String = "auto", mask: GameSearchMask? = null): List<String> {
        val sql = gameLibrarySql(query, style, searchMask = mask)
        return db.rawQuery(sql.sql, sql.args).use { rows -> buildList {
            while (rows.moveToNext()) add(rows.getString(6))
        } }
    }

    @Test fun cancelledSignatureReadDoesNotChangeTheCommittedRevision() {
        GameLibraryQueryIndex.signature(db, "committed")
        val signal = android.os.CancellationSignal().apply { cancel() }
        assertThrows(android.os.OperationCanceledException::class.java) {
            GameLibraryQueryIndex.signature(db, signal = signal)
        }
        assertEquals("committed", GameLibraryQueryIndex.signature(db))
    }

    @Test fun searchMaskIsOnlyACandidateAndUnknownRowsRemainSearchable() {
        val fixtures = listOf("100%_done's", "Mario World", "Mario elsewhere", "Ärger Mario",
            "Σigma", "Hidden Europe", "𐐨abc", "ab", "x y z", "Mario%_Mario")
        fixtures.forEachIndexed { index, title -> insert(game(index.toString(), title, favorite = index % 2 == 0, played = index.toLong())) }
        db.execSQL("UPDATE game_query SET search_mask_low=NULL,search_mask_high=NULL WHERE file_id='1'")
        val searches = fixtures + listOf("mario", "%_d", "Europe", "𐐨ab", "xyz", "rio", "a%_", "not present")
        for (section in listOf("all", "favorites", "recent", "snes"))
            for (style in listOf("auto", "internal", "filename"))
                for (sort in listOf("name", "system", "recent"))
                    for (descending in listOf(false, true)) for (search in searches) {
                        val query = GameLibraryQuery(section = section, sort = sort, descending = descending, search = search)
                        val mask = GameSearchMask.forSearch(gameSearchKey(search))
                        assertEquals(names(query, style), names(query, style, mask))
                    }
        assertEquals(1, GameLibraryQueryIndex.backfillSearchMasks(db))
        assertEquals(0, GameLibraryQueryIndex.backfillSearchMasks(db))
        // Direct repair invalidates any stale signature, even if the old mask had no shared bits.
        db.execSQL("UPDATE game_query SET search_auto='new needle' WHERE file_id='2'")
        val query = GameLibraryQuery(search = "new needle")
        assertEquals(names(query), names(query, mask = GameSearchMask.forSearch(gameSearchKey(query.search))))
        assertEquals(1, GameLibraryQueryIndex.backfillSearchMasks(db))
        assertEquals(names(query), names(query, mask = GameSearchMask.forSearch(gameSearchKey(query.search))))
        db.delete("game_query", "file_id=?", arrayOf("2"))
        assertTrue(names(query, mask = GameSearchMask.forSearch(gameSearchKey(query.search))).isEmpty())
    }

    @Test fun v11ProjectionMigrationKeepsUnknownRowsAndBackfillsInBoundedTransactions() {
        val legacy = SQLiteDatabase.create(null)
        try {
            legacy.execSQL("""CREATE TABLE game_query(file_id TEXT PRIMARY KEY,search_auto TEXT NOT NULL,
                search_internal TEXT NOT NULL,search_filename TEXT NOT NULL,search_filename_raw TEXT NOT NULL)""")
            repeat(260) { n -> legacy.execSQL("INSERT INTO game_query VALUES(?,?,?,?,?)",
                arrayOf(n.toString(), "mario $n", "internal $n", "filename $n", "raw $n")) }
            GameLibraryQueryIndex.addSearchMasks(legacy)
            fun pending() = legacy.rawQuery("SELECT COUNT(*) FROM game_query WHERE search_mask_low IS NULL", null)
                .use { it.moveToFirst(); it.getInt(0) }
            assertEquals(260, pending())
            val mask = GameSearchMask.forSearch("mario 42")!!
            fun includes42() = legacy.rawQuery("SELECT file_id FROM game_query WHERE rowid IN (${GameSearchMask.CANDIDATES}) AND instr(search_auto,?)>0",
                mask.arguments() + "mario 42").use { rows ->
                buildList { while (rows.moveToNext()) add(rows.getString(0)) }.contains("42")
            }
            assertTrue(includes42())
            for (remaining in listOf(132, 4, 0)) {
                assertTrue(GameLibraryQueryIndex.backfillSearchMasks(legacy) in 1..128)
                assertEquals(remaining, pending())
                assertTrue(includes42())
            }
            assertEquals(0, GameLibraryQueryIndex.backfillSearchMasks(legacy))
            Thread.currentThread().interrupt()
            try {
                GameLibraryQueryIndex.backfillSearchMasks(legacy)
                fail("expected interrupt")
            } catch (_: InterruptedException) {
                assertEquals(0, pending())
            } finally { Thread.interrupted() }
        } finally { legacy.close() }
    }

    @Test fun searchMaskAdmissionRevocationRollsBackPartialBatch() {
        repeat(12) { n -> insert(game(n.toString(), "Mario $n")) }
        db.execSQL("UPDATE game_query SET search_mask_low=NULL,search_mask_high=NULL")
        fun pending() = db.rawQuery("SELECT COUNT(*) FROM game_query WHERE search_mask_low IS NULL", null)
            .use { it.moveToFirst(); it.getInt(0) }
        // Two checks before transaction + twelve while reading + checks during updates.
        // Revoke after some updates, and again just before commit.
        for (allowedChecks in listOf(0, 1, 3, 17, 26)) {
            var checks = 0
            assertEquals(-1, GameLibraryQueryIndex.backfillSearchMasks(db) { checks++ < allowedChecks })
            assertEquals(12, pending())
            val query = GameLibraryQuery(search = "mario 3")
            assertEquals(names(query), names(query, mask = GameSearchMask.forSearch(gameSearchKey(query.search))))
        }
        assertEquals(12, GameLibraryQueryIndex.backfillSearchMasks(db))
        assertEquals(0, pending())
    }

    @Test fun folderCountPlansPreserveOverlapMembershipAndMissingArtworkSemantics() {
        db.execSQL("CREATE TABLE game_artwork(file_id TEXT NOT NULL,kind TEXT NOT NULL,PRIMARY KEY(file_id,kind))")
        repeat(30) { n ->
            val entry = game(n.toString(), "Game $n", system = if (n % 3 == 0) "gba" else "snes")
            insert(entry.copy(coverPath = if (n % 5 == 0) null else "cover"))
            if (n % 2 == 0) db.execSQL("INSERT INTO game_entries SELECT 'parent',file_id,source_id,path,filename,system_id,internal_title,file_size,modified,verified_title,dat_version FROM game_entries WHERE folder_id='folder' AND file_id=?", arrayOf(n.toString()))
            if (n % 4 == 0) db.execSQL("INSERT INTO game_artwork VALUES(?,'backdrop')", arrayOf(n.toString()))
            if (n % 7 == 0) db.execSQL("INSERT INTO game_artwork VALUES(?,'title')", arrayOf(n.toString()))
        }
        // A source row without an eligible display projection must never be counted.
        db.execSQL("DELETE FROM game_query WHERE file_id='0'")
        for (folder in listOf("folder", "parent", "absent"))
            for (system in listOf(null, "gba", "snes", "missing"))
                for (missing in listOf(false, true)) for (backdrops in listOf(false, true))
                    for (titles in listOf(false, true)) {
                        fun count(memberFirst: Boolean): Int {
                            val sql = gameFolderCountSql(folder, system, memberFirst, missing, backdrops, titles)
                            return db.rawQuery(sql.sql, sql.args).use { it.moveToFirst(); it.getInt(0) }
                        }
                        val expected = (1 until 30).count { n ->
                            (folder == "folder" || (folder == "parent" && n % 2 == 0)) &&
                                (system == null || system == if (n % 3 == 0) "gba" else "snes") &&
                                (!missing || n % 5 == 0 || (backdrops && n % 4 != 0) || (titles && n % 7 != 0))
                        }
                        assertEquals(expected, count(false))
                        assertEquals(expected, count(true))
                    }
    }

    @Test fun sqliteFilteringOrderingAndLimitMatchTheRequest() {
        insert(game("1", "Ärger", favorite = true, played = 5))
        insert(game("2", "alpha", system = "gba", played = 10))
        insert(game("3", "Zulu", favorite = true, played = 7))
        insert(game("4", "100%_done's"))
        assertEquals(listOf("Zulu", "Ärger"), names(GameLibraryQuery(section = "favorites")))
        assertEquals(listOf("alpha", "Zulu"), names(GameLibraryQuery(section = "recent", limit = 2)))
        assertEquals(listOf("Ärger"), names(GameLibraryQuery(search = "är")))
        assertEquals(listOf("100%_done's"), names(GameLibraryQuery(search = "%_")))
        assertEquals(listOf("alpha"), names(GameLibraryQuery(section = "gba")))
        assertTrue(names(GameLibraryQuery(section = "gba", search = "Zulu")).isEmpty())
    }

    @Test fun filenameFirstPreviewShowsCleanDsNameBeforeAnyHeaderRead() {
        val original = game("1", "0123 - Mario Kart DS (Europe)", system = "nds").copy(
            filename = "0123 - Mario Kart DS (Europe).nds", internalTitle = null)
        insert(original)
        assertEquals(listOf("Mario Kart DS"), names(GameLibraryQuery()))
        assertEquals(listOf("Mario Kart DS"), names(GameLibraryQuery(search = "Europe")))
        assertEquals(listOf("Mario Kart DS"), names(GameLibraryQuery(search = "0123")))
    }

    @Test fun quakeRootsAreIndexedBeforeMetadataAndRawFilenameModeStaysLiteral() {
        val base = game("1", "pak0", system = "quake").copy(path = "Games/quake/id1/pak0.pak",
            filename = "pak0.pak", internalTitle = null)
        val mission = base.copy(fileId = "2", path = "Games/quake/hipnotic/pak0.pak")
        val sequel = base.copy(fileId = "3", path = "Games/quake2/baseq2/pak0.pak", systemId = "quake2")
        insert(base)
        insert(mission)
        insert(sequel)
        assertEquals(listOf("Quake Mission Pack 1: Scourge of Armagon"), names(GameLibraryQuery(search = "Armagon")))
        assertEquals(listOf("Quake II"), names(GameLibraryQuery(section = "quake2")))
        assertEquals(listOf("pak0"), names(GameLibraryQuery(section = "quake2"), "filename"))
        GameLibraryQueryIndex.put(db, sequel.copy(customTitle = "Own title"), "quake2")
        assertEquals(listOf("Own title"), names(GameLibraryQuery(section = "quake2")))
    }

    @Test fun allTitleModesPreserveManualAndVerifiedNamePrecedence() {
        val original = game("1", "Internal").copy(filename = "Raw_Name.sfc", verifiedTitle = "Verified")
        insert(original)
        assertEquals(listOf("Verified"), names(GameLibraryQuery()))
        assertEquals(listOf("Internal"), names(GameLibraryQuery(), "internal"))
        assertEquals(listOf("Raw Name"), names(GameLibraryQuery(), "filename"))
        GameLibraryQueryIndex.put(db, original.copy(customTitle = "Own title"), "snes")
        for (style in listOf("auto", "internal", "filename")) {
            assertEquals(listOf("Own title"), names(GameLibraryQuery(), style))
        }
    }

    @Test fun localeCleanupChangesPresentationAndSortWhileKeepingBothNamesSearchable() {
        val canonical = "Game (The Lost Levels) (USA) (En,de,fr) (Rev 1)"
        val original = game("1", "Internal (Japan)").copy(filename = "opaque.sfc", verifiedTitle = canonical)
        insert(original)
        val display = "Game (The Lost Levels) (Rev 1)"
        assertEquals(listOf(display), names(GameLibraryQuery()))
        assertEquals(listOf(display), names(GameLibraryQuery(search = display)))
        assertEquals(listOf(display), names(GameLibraryQuery(search = canonical)))
        assertEquals(listOf(display), names(GameLibraryQuery(search = "USA")))
        assertEquals(listOf(display), names(GameLibraryQuery(search = "En,de,fr")))
        assertEquals(listOf("Internal"), names(GameLibraryQuery(), "internal"))
        assertEquals(listOf("Internal"), names(GameLibraryQuery(search = "Japan"), "internal"))
        db.rawQuery("SELECT g.verified_title,q.sort_auto FROM game_entries g JOIN game_query q ON q.file_id=g.file_id", null).use {
            assertTrue(it.moveToFirst())
            assertEquals(canonical, it.getString(0))
            assertArrayEquals(gameSortKey(display), it.getBlob(1))
        }
        val metadataTitle = "Online name (Europe) (En-US,Fr-CA)"
        GameLibraryQueryIndex.put(db, original.copy(metadataTitle = metadataTitle), "snes")
        assertEquals(listOf("Online name"), names(GameLibraryQuery()))
        assertEquals(listOf("Online name"), names(GameLibraryQuery(search = "Europe")))
        assertEquals(listOf("Online name"), names(GameLibraryQuery(search = "Fr-CA")))
        db.rawQuery("SELECT metadata_title FROM game_query", null).use {
            assertTrue(it.moveToFirst()); assertEquals(metadataTitle, it.getString(0))
        }
    }

    @Test fun filenameModeCleansLocalesButExplicitManualRenamesStayLiteral() {
        val original = game("1", "Internal").copy(filename = "Raw_Name_(Europe)_(En,Fr)_(Disc 1).sfc")
        insert(original)
        assertEquals(listOf("Raw Name (Disc 1)"), names(GameLibraryQuery(), "filename"))
        assertEquals(listOf("Raw Name (Disc 1)"), names(GameLibraryQuery(search = "Europe"), "filename"))
        assertEquals(listOf("Raw Name (Disc 1)"), names(GameLibraryQuery(search = "En,Fr"), "filename"))
        GameLibraryQueryIndex.put(db, original.copy(customTitle = "My title (USA) (En,Ja)"), "snes")
        for (style in listOf("auto", "internal", "filename")) {
            assertEquals(listOf("My title (USA) (En,Ja)"), names(GameLibraryQuery(), style))
        }
    }

    @Test fun changingOnlyTheHiddenRegionStillRefreshesTheSearchProjection() {
        val original = game("1", "Game (USA)").copy(filename = "opaque.sfc")
        insert(original)
        assertEquals(listOf("Game"), names(GameLibraryQuery(search = "USA")))
        GameLibraryQueryIndex.put(db, original.copy(internalTitle = "Game (Europe)"), "snes")
        assertEquals(listOf("Game"), names(GameLibraryQuery()))
        assertTrue(names(GameLibraryQuery(search = "USA")).isEmpty())
        assertEquals(listOf("Game"), names(GameLibraryQuery(search = "Europe")))
    }

    @Test fun changingOnlyHiddenLanguagesStillRefreshesTheSearchProjection() {
        val original = game("1", "Game (En,Fr)").copy(filename = "opaque.sfc")
        insert(original)
        assertEquals(listOf("Game"), names(GameLibraryQuery(search = "En,Fr")))
        GameLibraryQueryIndex.put(db, original.copy(internalTitle = "Game (De,Ja)"), "snes")
        assertEquals(listOf("Game"), names(GameLibraryQuery()))
        assertTrue(names(GameLibraryQuery(search = "En,Fr")).isEmpty())
        assertEquals(listOf("Game"), names(GameLibraryQuery(search = "De,Ja")))
    }

    @Test fun unchangedRescanDoesNotRewriteTheProjectionOrItsIndexes() {
        val original = game("1", "Unchanged")
        insert(original)
        fun changes() = db.rawQuery("SELECT total_changes()", null).use { it.moveToFirst(); it.getLong(0) }
        val before = changes()
        repeat(3) { GameLibraryQueryIndex.put(db, original, "snes") }
        assertEquals(before, changes())
        GameLibraryQueryIndex.put(db, original.copy(favorite = true), "snes")
        assertEquals(before + 1, changes())
        assertEquals(listOf("Unchanged"), names(GameLibraryQuery(section = "favorites")))
    }

    @Test fun nullableMetadataChangesRefreshProjectionInBothDirections() {
        val original = game("1", "Unchanged")
        insert(original)
        val columns = "metadata_title,cover_path,backdrop_path,metadata_region,metadata_platform"
        fun verify(expected: String?) {
            db.rawQuery("SELECT $columns FROM game_query WHERE file_id='1'", null).use { row ->
                assertTrue(row.moveToFirst())
                for (column in 0 until row.columnCount) {
                    if (expected == null) assertTrue(row.isNull(column))
                    else assertEquals(expected, row.getString(column))
                }
            }
        }
        fun changes() = db.rawQuery("SELECT total_changes()", null).use { it.moveToFirst(); it.getLong(0) }
        verify(null)
        val before = changes()
        val variants = listOf(original.copy(metadataTitle = ""), original.copy(coverPath = ""),
            original.copy(backdropPath = ""), original.copy(metadataRegion = ""), original.copy(metadataPlatform = ""))
        for ((index, variant) in variants.withIndex()) {
            val start = before + index * 2L
            GameLibraryQueryIndex.put(db, variant, "snes")
            db.rawQuery("SELECT $columns FROM game_query WHERE file_id='1'", null).use { row ->
                assertTrue(row.moveToFirst())
                for (column in 0 until row.columnCount) {
                    if (column == index) assertEquals("", row.getString(column))
                    else assertTrue(row.isNull(column))
                }
            }
            assertEquals(start + 1, changes())
            GameLibraryQueryIndex.put(db, variant, "snes")
            assertEquals(start + 1, changes())
            GameLibraryQueryIndex.put(db, original, "snes")
            verify(null)
            assertEquals(start + 2, changes())
            GameLibraryQueryIndex.put(db, original, "snes")
            assertEquals(start + 2, changes())
        }
    }

    @Test fun recentTiesKeepThePreviousDeepFolderOrderWhileTheRecentSortUsesTitles() {
        val shallow = game("a", "Alpha", played = 10)
        val deep = game("z", "Zulu", played = 10)
        insert(shallow); insert(deep)
        GameLibraryQueryIndex.put(db, deep, "snes", folderDepth = 30)
        assertEquals(listOf("Zulu", "Alpha"), names(GameLibraryQuery(section = "recent", descending = true)))
        assertEquals(listOf("Alpha", "Zulu"), names(GameLibraryQuery(sort = "recent")))
    }

    @Test fun largeCatalogUsesSelectionIndexesAndOnlyReturnsTheRequestedHomeWindow() {
        db.beginTransaction()
        try {
            repeat(10_000) { index -> insert(game(index.toString(), "Game ${index.toString().padStart(5, '0')}",
                system = if (index % 5 == 0) "gba" else "snes", favorite = index % 11 == 0, played = index.toLong())) }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
        for ((query, index) in listOf(
            GameLibraryQuery(section = "gba", limit = 24) to "game_query_system_auto",
            GameLibraryQuery(section = "favorites", limit = 24) to "game_query_favorite_auto",
            GameLibraryQuery(section = "recent", limit = 24) to "game_query_recent",
            GameLibraryQuery(limit = 24) to "game_query_title_auto",
        )) {
            val sql = gameLibrarySql(query, "auto")
            val plan = db.rawQuery("EXPLAIN QUERY PLAN ${sql.sql}", sql.args).use { rows -> buildString {
                while (rows.moveToNext()) append(rows.getString(3)).append('\n')
            } }
            assertTrue(plan, plan.contains(index))
            assertFalse(plan, plan.contains("SCAN g\n") || plan.contains("SCAN TABLE game_entries"))
            assertEquals(24, names(query).size)
        }
        assertEquals(2_000, names(GameLibraryQuery(section = "gba")).size)
        val rare = GameLibraryQuery(search = "00123")
        val mask = GameLibraryQueryIndex.searchMask(db, rare, null)
        assertNotNull(mask)
        assertEquals(names(rare), names(rare, mask = mask))
        val maskedSql = gameLibrarySql(rare, "auto", searchMask = mask)
        val candidatePlan = db.rawQuery("EXPLAIN QUERY PLAN ${maskedSql.sql}", maskedSql.args).use { rows -> buildString {
            while (rows.moveToNext()) append(rows.getString(3)).append('\n')
        } }
        assertTrue(candidatePlan, candidatePlan.contains(GameSearchMask.INDEX))
        assertNull(GameLibraryQueryIndex.searchMask(db, GameLibraryQuery(search = "Game"), null))
        assertNull(GameLibraryQueryIndex.searchMask(db, GameLibraryQuery(search = "sfc"), null))
        assertNull(GameLibraryQueryIndex.searchMask(db, rare.copy(section = "gba"), null))
        assertNull(GameLibraryQueryIndex.searchMask(db, rare.copy(limit = 24), null))
    }

    @Test fun sharedTitleSourcesKeepIndependentSearchAndStableProjectionStamps() {
        val tags = listOf("USA", "Japan", "Europe")
        val styles = listOf("auto", "internal", "filename")
        for (auto in tags) for (internal in tags) for (filename in tags) {
            val entry = game("1", "Game ($internal)").copy(
                verifiedTitle = "Game ($auto)", filename = "Game ($filename).sfc")
            db.execSQL("DELETE FROM game_entries")
            db.execSQL("DELETE FROM game_query")
            insert(entry)
            val chosen = listOf(auto, internal, filename)
            for ((index, style) in styles.withIndex()) {
                assertEquals(listOf("Game"), names(GameLibraryQuery(), style))
                // Raw filename remains searchable in every mode; other hidden
                // locale tags must be visible only in their actual source mode.
                for (tag in tags) {
                    val matches = tag == chosen[index] || tag == filename
                    assertEquals(if (matches) listOf("Game") else emptyList<String>(),
                        names(GameLibraryQuery(search = tag), style))
                }
            }
            fun stamp() = db.rawQuery("SELECT projection_stamp FROM game_query", null).use {
                assertTrue(it.moveToFirst()); it.getString(0)
            }
            fun changes() = db.rawQuery("SELECT total_changes()", null).use { it.moveToFirst(); it.getLong(0) }
            val before = stamp()
            val writes = changes()
            GameLibraryQueryIndex.put(db, entry, "snes")
            assertEquals(before, stamp())
            assertEquals(writes, changes())
            GameLibraryQueryIndex.put(db, entry.copy(customTitle = "Own (USA)"), "snes")
            for (style in styles) assertEquals(listOf("Own (USA)"), names(GameLibraryQuery(), style))
        }
    }
}
