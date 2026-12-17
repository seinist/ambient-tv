package com.ambient.tv.data.mymedia

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Two files of one film recognized as the same TMDB title become one entry with two versions. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = android.app.Application::class, manifest = Config.NONE)
class MyMediaWriterTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private lateinit var db: MyMediaDatabase

    @Before fun setUp() {
        context.deleteDatabase(MyMediaDatabase.NAME)
        db = MyMediaDatabase(context)
    }

    @After fun tearDown() { context.deleteDatabase(MyMediaDatabase.NAME) }

    private fun android.database.sqlite.SQLiteDatabase.movie(library: Long, root: Long, file: String, tmdb: String?, source: String = "tmdb"): Long {
        val fileId = insert("media_file", null, values("root_id" to root, "source_id" to "s", "path" to file, "name" to file, "first_seen_at" to 1L))
        val id = insert("movie", null, values("library_id" to library, "title" to "Inception", "match_state" to "matched", "match_source" to source,
            "added_at" to 1L, "updated_at" to 1L))
        insert("movie_file", null, values("movie_id" to id, "file_id" to fileId))
        if (tmdb != null) MyMediaWriter.setExternalId(this, MyMediaDatabase.MOVIE, id, "tmdb", tmdb)
        return id
    }

    @Test fun secondFileOfAFilmBecomesAVersion() = runBlocking {
        val (first, second, kept) = db.write { database ->
            val library = database.insert("library", null, values("name" to "Movies", "type" to "movies", "created_at" to 1L))
            val root = database.insert("library_root", null, values("library_id" to library, "source_id" to "s", "path" to ""))
            val a = database.movie(library, root, "Inception 1080p.mkv", "27205")
            val b = database.movie(library, root, "Inception 2160p.mkv", "27205")
            database.insert("play_state", null, values("owner_type" to "movie", "owner_id" to b, "play_count" to 1, "position_ms" to 0L))
            Triple(a, b, MyMediaWriter.mergeDuplicateMovie(database, b))
        }
        assertEquals(first, kept)
        db.read { database ->
            assertNull(database.longValue("SELECT id FROM movie WHERE id=?", args(second)))
            assertEquals(listOf("default", "version"), database.list("SELECT role FROM movie_file WHERE movie_id=? ORDER BY role", args(first)) { it.getString(0) })
            assertEquals(1L, database.longValue("SELECT play_count FROM play_state WHERE owner_type='movie' AND owner_id=?", args(first)))
            assertEquals(0L, database.longValue("SELECT COUNT(*) FROM external_id WHERE owner_id=?", args(second)))
        }
    }

    @Test fun staleMatchesCannotUndoManualChoicesAndReplacementRollsBackAtomically() = runBlocking {
        val movie = db.write { database ->
            val library = database.insert("library", null, values("name" to "M", "type" to "movies", "created_at" to 1L))
            val root = database.insert("library_root", null, values("library_id" to library, "source_id" to "s", "path" to ""))
            database.movie(library, root, "file.mkv", "27205", source = "manual")
        }
        db.write { d ->
            assertEquals(false, MyMediaWriter.prepareMatch(d, "movie", movie, "42", replace = false, manual = false))
            assertEquals(false, MyMediaWriter.prepareMatch(d, "movie", movie, "42", replace = false, manual = true))
            assertEquals(true, MyMediaWriter.prepareMatch(d, "movie", movie, "27205", replace = false, manual = true))
        }
        val failed = runCatching {
            db.write<Unit> { d ->
                assertEquals(true, MyMediaWriter.prepareMatch(d, "movie", movie, "42", replace = true, manual = true))
                assertNull(MyMediaWriter.externalIds(d, "movie", movie)["tmdb"])
                error("interrupted replacement")
            }
        }
        assertEquals("interrupted replacement", failed.exceptionOrNull()?.message)
        assertEquals("27205", db.read { MyMediaWriter.externalIds(it, "movie", movie)["tmdb"] })
    }

    @Test fun extraDoesNotKeepAnEmptyMovieOrDeleteAnotherMoviesFile() = runBlocking {
        db.write { database ->
            val library = database.insert("library", null, values("name" to "M", "type" to "movies", "created_at" to 1L))
            val root = database.insert("library_root", null, values("library_id" to library, "source_id" to "s", "path" to ""))
            val movie = database.movie(library, root, "feature.mkv", "27205")
            val other = database.movie(library, root, "other.mkv", "603")
            val feature = database.longValue("SELECT file_id FROM movie_file WHERE movie_id=?", args(movie))!!
            val shared = database.longValue("SELECT file_id FROM movie_file WHERE movie_id=?", args(other))!!
            val trailer = database.insert("media_file", null, values("root_id" to root, "source_id" to "s",
                "path" to "trailer.mp4", "name" to "trailer.mp4", "first_seen_at" to 1L))
            for (file in listOf(shared, trailer)) {
                database.insertOrThrow("movie_file", null, values("movie_id" to movie, "file_id" to file, "role" to "extra"))
            }
            MyMediaRemoval.removeFiles(database, library, listOf(feature))
            assertNull(database.longValue("SELECT id FROM movie WHERE id=?", args(movie)))
            assertNull(database.longValue("SELECT id FROM media_file WHERE id=?", args(trailer)))
            assertEquals(shared, database.longValue("SELECT file_id FROM movie_file WHERE movie_id=?", args(other)))
        }
    }

    @Test fun handMatchedEntriesStayApart() = runBlocking {
        db.write { database ->
            val library = database.insert("library", null, values("name" to "Movies", "type" to "movies", "created_at" to 1L))
            val root = database.insert("library_root", null, values("library_id" to library, "source_id" to "s", "path" to ""))
            database.movie(library, root, "a.mkv", "27205")
            val b = database.movie(library, root, "b.mkv", "27205", source = "manual")
            assertEquals(b, MyMediaWriter.mergeDuplicateMovie(database, b))
        }
        assertEquals(2L, db.read { it.longValue("SELECT COUNT(*) FROM movie") })
    }
}
