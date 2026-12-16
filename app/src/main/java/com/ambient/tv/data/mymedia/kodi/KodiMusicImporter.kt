package com.ambient.tv.data.mymedia.kodi

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import com.ambient.tv.data.mymedia.ArtRef
import com.ambient.tv.data.mymedia.LibraryType
import com.ambient.tv.data.mymedia.MyMediaDatabase
import com.ambient.tv.data.mymedia.MyMediaDates
import com.ambient.tv.data.mymedia.MyMediaRemoval
import com.ambient.tv.data.mymedia.MyMediaSettings
import com.ambient.tv.data.mymedia.MyMediaWriter
import com.ambient.tv.data.mymedia.args
import com.ambient.tv.data.mymedia.first
import com.ambient.tv.data.mymedia.artwork.ArtworkStore
import com.ambient.tv.data.mymedia.longValue
import com.ambient.tv.data.mymedia.scan.FileNameParser
import com.ambient.tv.data.mymedia.scan.MyMediaMusicScanner
import com.ambient.tv.data.mymedia.values
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import timber.log.Timber

/**
 * Kodi's music library (plan stage 6, reference part C §6): the music sources become one music
 * library; artists, albums (with compilations), tracks, MusicBrainz ids, play counts and album and
 * artist pictures are taken over. Cue-sheet tracks share one file; Ambient keeps the first of them.
 */
@Singleton
class KodiMusicImporter @Inject constructor(
    private val db: MyMediaDatabase,
    private val store: ArtworkStore,
    private val settings: MyMediaSettings,
) {
    data class Summary(val artists: Int = 0, val albums: Int = 0, val tracks: Int = 0, val played: Int = 0, val images: Int = 0,
                       val unmapped: Int = 0, val libraryId: Long? = null)

    private data class PendingArt(val ownerType: String, val ownerId: Long, val url: String)

    suspend fun import(analysis: KodiBackupAnalyzer.Analysis, mapper: KodiPathMapper, replace: Boolean,
                       decisions: Map<String, KodiPathMapper.Target?> = emptyMap()): Summary {
        val file = analysis.musicDb ?: return Summary()
        val now = System.currentTimeMillis()
        val roots = analysis.sources.filter { it.section == "music" }.flatMap { source -> source.paths.flatMap(KodiPaths::multipathMembers).map { it to source.name } }
            .filter { (path, _) -> mapper.unsupported(path) == null }
            .mapNotNull { (path, name) -> (if (path in decisions) decisions[path] else mapper.map(path))?.let { Triple(path, name, it) } }
        if (roots.isEmpty()) return Summary()
        val pending = mutableListOf<PendingArt>()
        val summary = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE).use { k ->
            db.write { database ->
                val existing = database.longValue("SELECT id FROM library WHERE type=? ORDER BY sort, id LIMIT 1", args(LibraryType.MUSIC.key))
                val libraryId = existing ?: database.insert("library", null, values("name" to (roots.map { it.second }.distinct().singleOrNull() ?: "Music"),
                    "type" to LibraryType.MUSIC.key, "prefer_local" to true, "auto_update" to true,
                    "sort" to ((database.longValue("SELECT MAX(sort) FROM library") ?: 0L) + 1), "created_at" to now))
                if (existing != null && replace) {
                    val ids = database.listLongs("SELECT f.id FROM media_file f JOIN library_root r ON r.id=f.root_id WHERE r.library_id=?", libraryId)
                    MyMediaRemoval.removeFiles(database, libraryId, ids, rememberWatched = settings.rememberWatched)
                    MyMediaRemoval.removeEmptyContainers(database)
                }
                val rootIds = roots.associate { (kodiPath, _, target) ->
                    database.insertWithOnConflict("library_root", null, values("library_id" to libraryId, "source_id" to target.sourceId, "path" to target.path),
                        SQLiteDatabase.CONFLICT_IGNORE)
                    kodiPath to database.longValue("SELECT id FROM library_root WHERE library_id=? AND source_id=? AND path=?", args(libraryId, target.sourceId, target.path))!!
                }
                var result = Summary(libraryId = libraryId)
                val artistIds = HashMap<String, Long>()
                val albumIds = HashMap<Long, Long>()
                val songColumns = k.columns("song")
                k.rawQuery("""SELECT s.idSong, s.idAlbum, s.strTitle, s.strArtistDisp, s.iTrack, s.iDuration, s.strFileName, s.iTimesPlayed, s.lastplayed,
                    ${if ("strMusicBrainzTrackID" in songColumns) "s.strMusicBrainzTrackID" else "NULL"} mbid, s.dateAdded, p.strPath,
                    a.strAlbum, a.strArtistDisp albumArtist, a.strReleaseDate, a.bCompilation, a.strMusicBrainzAlbumID
                    FROM song s JOIN path p ON p.idPath=s.idPath JOIN album a ON a.idAlbum=s.idAlbum ORDER BY s.idAlbum, s.iTrack""", null).use { c ->
                    while (c.moveToNext()) {
                        val path = KodiPaths.construct(c.text("strPath").orEmpty(), c.text("strFileName").orEmpty())
                        val root = roots.filter { (kodiPath, _, _) -> path.replace('\\', '/').startsWith(kodiPath.replace('\\', '/').trimEnd('/') + "/") }
                            .maxByOrNull { it.first.length }
                        val target = root?.let { mapper.mapBelow(it.first, it.third, path) }
                        if (root == null || target == null) { result = result.copy(unmapped = result.unmapped + 1); continue }
                        val rootId = rootIds.getValue(root.first)
                        val fileId = database.longValue("SELECT id FROM media_file WHERE source_id=? AND path=?", args(target.sourceId, target.path))
                            ?: database.insert("media_file", null, values("root_id" to rootId, "source_id" to target.sourceId, "path" to target.path,
                                "name" to path.replace('\\', '/').substringAfterLast('/'), "size" to 0L, "mtime" to 0L, "state" to "present", "first_seen_at" to now))
                        if (database.longValue("SELECT id FROM track WHERE file_id=?", args(fileId)) != null) continue
                        val kodiAlbum = c.getLong(1)
                        val albumId = albumIds.getOrPut(kodiAlbum) {
                            val compilation = c.number("bCompilation") == 1L
                            val artistName = (if (compilation) MyMediaMusicScanner.VARIOUS_ARTISTS else c.text("albumArtist") ?: c.text("strArtistDisp"))
                                ?.take(200) ?: MyMediaMusicScanner.UNKNOWN
                            val artistId = artistIds.getOrPut(artistName.lowercase(Locale.ROOT)) {
                                val before = database.longValue("SELECT id FROM artist WHERE library_id=? AND name=?", args(libraryId, artistName))
                                MyMediaMusicScanner.artistId(database, libraryId, artistName).also { id ->
                                    if (before == null) result = result.copy(artists = result.artists + 1)
                                    artistDetails(k, database, artistName, id, pending)
                                }
                            }
                            val title = (c.text("strAlbum") ?: path.replace('\\', '/').substringBeforeLast('/').substringAfterLast('/')).take(300)
                            val folder = target.path.substringBeforeLast('/', "")
                            MyMediaMusicScanner.albumId(database, libraryId, artistId, title, MyMediaDates.year(c.text("strReleaseDate")), compilation,
                                target.sourceId, folder, now).also { id ->
                                result = result.copy(albums = result.albums + 1)
                                c.text("strMusicBrainzAlbumID")?.let { mbid -> database.update("album", values("mbid" to mbid), "id=? AND mbid IS NULL", args(id)) }
                                albumArt(k, kodiAlbum, id, root, mapper, database, pending)
                            }
                        }
                        val trackId = database.insert("track", null, values("album_id" to albumId, "file_id" to fileId,
                            "title" to (c.text("strTitle") ?: FileNameParser.removeExtension(path.substringAfterLast('/'))).take(300),
                            "artist" to c.text("strArtistDisp")?.take(300),
                            // Kodi packs the disc into the track number (disc * 65536 + track).
                            "track_no" to c.number("iTrack")?.let { (it and 0xffffL).toInt() }?.takeIf { it > 0 },
                            "disc_no" to c.number("iTrack")?.let { (it shr 16).toInt() }?.takeIf { it > 0 },
                            "duration_ms" to c.number("iDuration")?.let { it * 1000 }, "mbid" to c.text("mbid"),
                            "added_at" to (MyMediaDates.parseLocal(c.text("dateAdded")) ?: now)))
                        val plays = c.number("iTimesPlayed")?.toInt() ?: 0
                        if (plays > 0) {
                            database.insertWithOnConflict("play_state", null, values("owner_type" to MyMediaDatabase.TRACK, "owner_id" to trackId,
                                "play_count" to plays, "last_played" to (MyMediaDates.parseLocal(c.text("lastplayed")) ?: now)), SQLiteDatabase.CONFLICT_REPLACE)
                            result = result.copy(played = result.played + 1)
                        }
                        result = result.copy(tracks = result.tracks + 1)
                    }
                }
                database.insert("import_run", null, values("kind" to "kodi_music", "started_at" to now, "finished_at" to System.currentTimeMillis(),
                    "fingerprint" to "${analysis.backup.label}|${analysis.profile.id}|${analysis.musicVersion}",
                    "summary_json" to "{\"albums\":${result.albums},\"tracks\":${result.tracks}}"))
                result
            }
        }
        // Pictures: Kodi's thumbnail cache, else the original (album art embedded in files stays with the folder cover).
        var images = 0
        if (settings.storeArtwork) KodiTextureResolver(analysis.texturesDb).use { textures ->
            for (art in pending) {
                currentCoroutineContext().ensureActive()
                try {
                    val name = textures.candidates(art.url).firstNotNullOfOrNull { candidate ->
                        analysis.backup.readOne(analysis.thumbnailsHome + candidate, MAX_PICTURE_BYTES)
                    }?.let { store.importBytes("kodi:" + KodiCrc.cacheKey(art.url), it, ArtworkStore.Size.POSTER) }
                        ?: if (art.url.startsWith("http")) store.importRemote(art.url, ArtworkStore.Size.POSTER) else null
                    if (name != null) db.write { database ->
                        // Where it can be loaded again: the web address, or the cover next to the files; never a Kodi path
                        // (it may carry credentials and is no path of a Files source).
                        val origin = art.url.takeIf { it.startsWith("http") }
                            ?: database.first("SELECT ref FROM artwork WHERE owner_type=? AND owner_id=? AND kind='poster' AND ref_type='sidecar'",
                                args(art.ownerType, art.ownerId)) { it.getString(0) }
                            ?: name
                        MyMediaWriter.setArtwork(database, art.ownerType, art.ownerId, ArtRef("poster", "stored", name, origin = origin, provider = "kodi"), overwrite = true)
                        images++
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Timber.tag("mymedia").i(error, "Kodi music picture not stored")
                }
            }
        }
        return summary.copy(images = images)
    }

    private fun artistDetails(k: SQLiteDatabase, database: SQLiteDatabase, name: String, artistId: Long, pending: MutableList<PendingArt>) {
        k.rawQuery("SELECT idArtist, strMusicBrainzArtistID, strSortName, strBiography FROM artist WHERE strArtist=? COLLATE NOCASE LIMIT 1", args(name)).use { a ->
            if (!a.moveToFirst()) return
            database.update("artist", values("mbid" to a.text("strMusicBrainzArtistID"), "sort_name" to a.text("strSortName"),
                "summary" to a.text("strBiography")?.take(8_000)), "id=? AND mbid IS NULL", args(artistId))
            k.rawQuery("SELECT url FROM art WHERE media_type='artist' AND media_id=? AND type='thumb' LIMIT 1", args(a.getLong(0))).use { art ->
                if (art.moveToFirst()) art.text("url")?.takeUnless { it.startsWith("image://music@") }?.let { pending += PendingArt(MyMediaDatabase.ARTIST, artistId, it) }
            }
        }
    }

    private fun albumArt(k: SQLiteDatabase, kodiAlbum: Long, albumId: Long, root: Triple<String, String, KodiPathMapper.Target>, mapper: KodiPathMapper,
                         database: SQLiteDatabase, pending: MutableList<PendingArt>) {
        k.rawQuery("SELECT url FROM art WHERE media_type='album' AND media_id=? AND type='thumb' LIMIT 1", args(kodiAlbum)).use { art ->
            if (!art.moveToFirst()) return
            val url = art.text("url") ?: return
            when {
                url.startsWith("http") -> {
                    MyMediaWriter.setArtwork(database, MyMediaDatabase.ALBUM, albumId, ArtRef("poster", "remote", url, provider = "kodi"), overwrite = false)
                    pending += PendingArt(MyMediaDatabase.ALBUM, albumId, url)
                }
                // Embedded art: the scanner's folder cover (or a later tag read) covers it; Kodi's cache copy is still taken.
                url.startsWith("image://") -> pending += PendingArt(MyMediaDatabase.ALBUM, albumId, url)
                else -> mapper.mapBelow(root.first, root.third, url)?.let { target ->
                    MyMediaWriter.setArtwork(database, MyMediaDatabase.ALBUM, albumId, ArtRef("poster", "sidecar", target.path, provider = "kodi"), overwrite = false)
                }
            }
        }
    }

    private companion object {
        const val MAX_PICTURE_BYTES = 8 * 1024 * 1024
    }
}

private fun Cursor.text(column: String): String? = getColumnIndex(column).takeIf { it >= 0 && !isNull(it) }?.let(::getString)?.takeIf(String::isNotBlank)
private fun Cursor.number(column: String): Long? = getColumnIndex(column).takeIf { it >= 0 && !isNull(it) }?.let { getString(it).toDoubleOrNull()?.toLong() }
