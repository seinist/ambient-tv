package com.ambient.tv.data.mymedia.kodi

import android.database.sqlite.SQLiteDatabase
import com.ambient.tv.data.files.FileSource
import com.ambient.tv.data.mymedia.MyMediaBackup
import com.ambient.tv.data.mymedia.MyMediaDatabase
import com.ambient.tv.data.mymedia.MyMediaSettings
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Kodi video library takeover against a small MyVideos database: libraries from the content
 * folders, movies and episodes with ids, ratings, stream facts and watched/resume state, a
 * repeatable merge, and the settings backup of the watched state.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = android.app.Application::class, manifest = Config.NONE)
class KodiVideoImportTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private lateinit var db: MyMediaDatabase
    private lateinit var kodiFile: File

    private val movies = FileSource(id = "src-movies", name = "Movies", kind = "smb", host = "nas", share = "Movies")
    private val tv = FileSource(id = "src-tv", name = "TV", kind = "smb", host = "nas", share = "TV")

    @Before fun setUp() {
        context.deleteDatabase(MyMediaDatabase.NAME)
        db = MyMediaDatabase(context)
        kodiFile = File(context.cacheDir, "MyVideos131.db").apply { delete() }
        SQLiteDatabase.openOrCreateDatabase(kodiFile, null).use(::createKodiLibrary)
    }

    @After fun tearDown() {
        kodiFile.delete()
        context.deleteDatabase(MyMediaDatabase.NAME)
    }

    @Test fun takesOverMoviesShowsAndWatchedStateAndMergesOnRepeat() = runBlocking {
        val importer = KodiVideoImporter(db, dagger.Lazy { error("pictures are off in this test") }, MyMediaSettings(context))
        val mapper = KodiPathMapper(listOf(movies, tv), emptyList()) { emptySet() }
        val analysis = analysis()
        val roots = importer.roots(analysis, mapper)
        assertEquals(setOf("smb://nas/Movies/", "smb://nas/TV/"), roots.map { it.kodiPath }.toSet())
        assertEquals(1, roots.first { it.content == "movies" }.items)
        val decisions = roots.associate { it.kodiPath to mapper.map(it.kodiPath) }
        val options = KodiVideoImporter.Options(images = false)

        val first = importer.import(analysis, roots, decisions, mapper, options)
        assertEquals(1, first.movies)
        assertEquals(1, first.shows)
        assertEquals(2, first.episodes)
        assertEquals(2, first.libraryIds.size)

        db.readBlocking { d ->
            d.rawQuery("SELECT m.title, m.year, m.rating, p.play_count FROM movie m LEFT JOIN play_state p ON p.owner_type='movie' AND p.owner_id=m.id", null).use { c ->
                assertTrue(c.moveToFirst())
                assertEquals("Film", c.getString(0))
                assertEquals(2010, c.getInt(1))
                assertEquals(7.5, c.getDouble(2), 0.001)
                assertEquals(2, c.getInt(3))
            }
            assertEquals("603", single(d, "SELECT value FROM external_id WHERE owner_type='movie' AND provider='tmdb'"))
            assertEquals("Film (2010)/Film.mkv", single(d, "SELECT f.path FROM media_file f JOIN movie_file mf ON mf.file_id=f.id"))
            assertNotNull(single(d, "SELECT stream_json FROM media_file WHERE path='Film (2010)/Film.mkv'"))
            assertEquals("600000", single(d, "SELECT p.position_ms FROM play_state p JOIN episode e ON e.id=p.owner_id WHERE p.owner_type='episode' AND e.episode_no=2"))
            assertEquals("Show", single(d, "SELECT title FROM show"))
            assertEquals("2", single(d, "SELECT COUNT(*) FROM episode"))
            assertEquals("Drama", single(d, "SELECT g.name FROM genre g JOIN genre_link l ON l.genre_id=g.id WHERE l.owner_type='movie'"))
        }

        // A second takeover merges by file and id instead of adding duplicates.
        importer.import(analysis, roots, decisions, mapper, options)
        db.readBlocking { d ->
            assertEquals("1", single(d, "SELECT COUNT(*) FROM movie"))
            assertEquals("1", single(d, "SELECT COUNT(*) FROM show"))
            assertEquals("2", single(d, "SELECT COUNT(*) FROM episode"))
            assertEquals("2", single(d, "SELECT COUNT(*) FROM library"))
        }

        // The settings backup carries the watched state; restoring it brings back a lost one.
        val backup = MyMediaBackup(db, MyMediaSettings(context))
        val exported = backup.export()
        assertNotNull(exported)
        assertTrue(exported!!.watched.any { it.ownerType == "movie" && it.provider == "tmdb" && it.value == "603" })
        db.write { it.execSQL("DELETE FROM play_state WHERE owner_type='movie'") }
        backup.import(exported, setOf(movies.id, tv.id))
        db.readBlocking { d -> assertEquals("2", single(d, "SELECT play_count FROM play_state WHERE owner_type='movie'")) }
    }

    @Test fun replacementKeepsOtherRootsAndMergeKeepsNewerLocalResume() = runBlocking {
        val importer = KodiVideoImporter(db, dagger.Lazy { error("no pictures") }, MyMediaSettings(context))
        val mapper = KodiPathMapper(listOf(movies, tv), emptyList()) { emptySet() }
        val analysis = analysis()
        val roots = importer.roots(analysis, mapper)
        val decisions = roots.associate { it.kodiPath to mapper.map(it.kodiPath) }
        val options = KodiVideoImporter.Options(images = false)
        importer.import(analysis, roots, decisions, mapper, options)
        db.write { d ->
            d.execSQL("UPDATE play_state SET position_ms=800000 WHERE owner_type='episode' AND position_ms>0")
            d.execSQL("INSERT INTO library_root(library_id,source_id,path) SELECT library_id,'other','' FROM movie")
            d.execSQL("INSERT INTO media_file(root_id,source_id,path,name,first_seen_at) SELECT id,'other','A.mkv','A.mkv',1 FROM library_root WHERE source_id='other'")
        }
        importer.import(analysis, roots, decisions, mapper, options)
        db.read { assertEquals("800000", single(it, "SELECT MAX(position_ms) FROM play_state WHERE owner_type='episode'")) }
        importer.import(analysis, roots, decisions, mapper, options.copy(replace = true))
        db.read { assertEquals("1", single(it, "SELECT COUNT(*) FROM media_file WHERE source_id='other'")) }
        SQLiteDatabase.openDatabase(kodiFile.path, null, SQLiteDatabase.OPEN_READWRITE).use { it.execSQL("DELETE FROM movie") }
        assertTrue(runCatching { importer.import(analysis, roots, decisions, mapper, options.copy(replace = true)) }.isFailure)
        db.read { assertEquals("Film", single(it, "SELECT title FROM movie")) }
    }

    @Test fun mappingRespectsPortsSubstitutionAndFolderBoundaries() {
        val mapper = KodiPathMapper(listOf(movies, movies.copy(id = "alt", port = 1445)),
            listOf("D:/Films" to "smb://nas:1445/Movies")) { emptySet() }
        assertEquals("alt", mapper.map("D:/Films/")?.sourceId)
        assertEquals(null, mapper.unsupported("D:/Films/"))
        assertEquals(null, mapper.map("smb://nas:444/Movies/"))
        val root = mapper.map("smb://nas/Movies/")!!
        assertEquals(null, mapper.mapBelow("smb://nas/Movies/", root, "smb://nas:1445/Movies/A.mkv"))
        assertEquals(null, mapper.mapBelow("smb://nas/Movies/", root, "smb://nas/Movies/../A.mkv"))
    }

    private fun single(d: SQLiteDatabase, sql: String): String? = d.rawQuery(sql, null).use { if (it.moveToFirst()) it.getString(0) else null }

    private fun analysis(): KodiBackupAnalyzer.Analysis {
        val zipBytes = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { it.putNextEntry(ZipEntry("202612160830/xbmcbackup.val")); it.write("[]".toByteArray()); it.closeEntry() }
        }.toByteArray()
        val zip = SeekableZip.open(object : com.ambient.tv.data.files.SeekableMedia {
            override val size: Long get() = zipBytes.size.toLong()
            override fun read(position: Long, buffer: ByteArray, count: Int): Int {
                if (position >= zipBytes.size) return -1
                val n = minOf(count, zipBytes.size - position.toInt())
                System.arraycopy(zipBytes, position.toInt(), buffer, 0, n)
                return n
            }
            override fun close() = Unit
        })
        val profile = KodiConfigReader.Profile(0, "Master user", "special://masterprofile/", hasDatabases = true, hasSources = true)
        return KodiBackupAnalyzer.Analysis(
            backup = KodiBackup.Zip(zip, "202612160830", "21.2", listOf("userdata/" to "")),
            stageDir = context.cacheDir, profiles = listOf(profile), profile = profile,
            videoDb = kodiFile, videoVersion = 131, texturesDb = null, musicDb = null, musicVersion = null,
            advanced = KodiConfigReader.AdvancedSettings(),
            sources = listOf(KodiConfigReader.Source("video", "Movies", listOf("smb://nas/Movies/")),
                KodiConfigReader.Source("video", "TV", listOf("smb://nas/TV/"))),
            passwords = emptyMap(), counts = KodiBackupAnalyzer.Counts(movies = 1, shows = 1, episodes = 2),
            problems = emptySet(), thumbnailsHome = "userdata/Thumbnails/", hasThumbnails = false,
            hasSaveFiles = false, hasSavestates = false, kodiVersion = "21.2",
        )
    }

    private fun createKodiLibrary(k: SQLiteDatabase) {
        val cnn = (0..23).joinToString { "c%02d TEXT".format(it) }
        listOf(
            "CREATE TABLE path(idPath INTEGER PRIMARY KEY, strPath TEXT, strContent TEXT, strScraper TEXT, useFolderNames INTEGER, noUpdate INTEGER, exclude INTEGER)",
            "CREATE TABLE files(idFile INTEGER PRIMARY KEY, idPath INTEGER, strFilename TEXT, playCount INTEGER, lastPlayed TEXT, dateAdded TEXT)",
            "CREATE TABLE movie(idMovie INTEGER PRIMARY KEY, idFile INTEGER, $cnn, idSet INTEGER, userrating INTEGER, premiered TEXT)",
            "CREATE TABLE sets(idSet INTEGER PRIMARY KEY, strSet TEXT, strOverview TEXT)",
            "CREATE TABLE tvshow(idShow INTEGER PRIMARY KEY, $cnn, userrating INTEGER)",
            "CREATE TABLE seasons(idSeason INTEGER PRIMARY KEY, idShow INTEGER, season INTEGER, name TEXT, plot TEXT)",
            "CREATE TABLE episode(idEpisode INTEGER PRIMARY KEY, idFile INTEGER, $cnn, idShow INTEGER, userrating INTEGER, idSeason INTEGER)",
            "CREATE TABLE tvshowlinkpath(idShow INTEGER, idPath INTEGER)",
            """CREATE TABLE streamdetails(idFile INTEGER, iStreamType INTEGER, strVideoCodec TEXT, fVideoAspect REAL, iVideoWidth INTEGER,
                iVideoHeight INTEGER, strAudioCodec TEXT, iAudioChannels INTEGER, strAudioLanguage TEXT, strSubtitleLanguage TEXT,
                iVideoDuration INTEGER, strHdrType TEXT)""",
            "CREATE TABLE uniqueid(uniqueid_id INTEGER PRIMARY KEY, media_id INTEGER, media_type TEXT, value TEXT, type TEXT)",
            "CREATE TABLE rating(rating_id INTEGER PRIMARY KEY, media_id INTEGER, media_type TEXT, rating_type TEXT, rating REAL, votes INTEGER)",
            "CREATE TABLE genre(genre_id INTEGER PRIMARY KEY, name TEXT)",
            "CREATE TABLE genre_link(genre_id INTEGER, media_id INTEGER, media_type TEXT)",
            "CREATE TABLE actor(actor_id INTEGER PRIMARY KEY, name TEXT)",
            "CREATE TABLE actor_link(actor_id INTEGER, media_id INTEGER, media_type TEXT, role TEXT, cast_order INTEGER)",
            "CREATE TABLE art(art_id INTEGER PRIMARY KEY, media_id INTEGER, media_type TEXT, type TEXT, url TEXT)",
            "CREATE TABLE bookmark(idBookmark INTEGER PRIMARY KEY, idFile INTEGER, timeInSeconds REAL, totalTimeInSeconds REAL, type INTEGER)",
            // Content roots and their sub folders.
            "INSERT INTO path VALUES(1,'smb://nas/Movies/','movies','metadata.themoviedb.org',0,0,0)",
            "INSERT INTO path VALUES(2,'smb://nas/Movies/Film (2010)/','','',0,0,0)",
            "INSERT INTO path VALUES(3,'smb://nas/TV/','tvshows','metadata.tvshows.themoviedb.org',0,0,0)",
            "INSERT INTO path VALUES(4,'smb://nas/TV/Show/','','',0,0,0)",
            "INSERT INTO path VALUES(5,'smb://nas/TV/Show/Season 1/','','',0,0,0)",
            "INSERT INTO files VALUES(1,2,'Film.mkv',2,'2024-03-01 20:00:00','2023-01-01 10:00:00')",
            "INSERT INTO files VALUES(2,5,'Show S01E01.mkv',1,'2024-02-01 20:00:00','2023-02-01 10:00:00')",
            "INSERT INTO files VALUES(3,5,'Show S01E02.mkv',NULL,NULL,'2023-02-01 10:00:00')",
            "INSERT INTO movie(idMovie, idFile, c00, c01, c05, c16, premiered) VALUES(1,1,'Film','A plot.','1','Film','2010-05-01')",
            "INSERT INTO rating VALUES(1,1,'movie','themoviedb',7.5,1200)",
            "INSERT INTO uniqueid VALUES(1,1,'movie','603','tmdb')",
            "INSERT INTO uniqueid VALUES(2,1,'movie','tt0133093','imdb')",
            "INSERT INTO genre VALUES(1,'Drama')",
            "INSERT INTO genre_link VALUES(1,1,'movie')",
            "INSERT INTO actor VALUES(1,'Somebody')",
            "INSERT INTO actor_link VALUES(1,1,'movie','Hero',0)",
            "INSERT INTO art VALUES(1,1,'movie','poster','https://image.tmdb.org/t/p/original/a.jpg')",
            "INSERT INTO streamdetails VALUES(1,0,'hevc',1.78,3840,2160,NULL,NULL,NULL,NULL,7200,'hdr10')",
            "INSERT INTO streamdetails VALUES(1,1,NULL,NULL,NULL,NULL,'eac3',6,'eng',NULL,NULL,NULL)",
            "INSERT INTO tvshow(idShow, c00, c01, c05) VALUES(1,'Show','Show plot.','2020-01-01')",
            "INSERT INTO uniqueid VALUES(3,1,'tvshow','1399','tmdb')",
            "INSERT INTO tvshowlinkpath VALUES(1,4)",
            "INSERT INTO seasons VALUES(1,1,1,'Season 1',NULL)",
            "INSERT INTO episode(idEpisode, idFile, c00, c12, c13, idShow, idSeason) VALUES(1,2,'Pilot','1','1',1,1)",
            "INSERT INTO episode(idEpisode, idFile, c00, c12, c13, idShow, idSeason) VALUES(2,3,'Second','1','2',1,1)",
            "INSERT INTO bookmark VALUES(1,3,600.0,2700.0,1)",
        ).forEach(k::execSQL)
    }
}
