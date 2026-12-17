package com.ambient.tv.data.mymedia.scan

import android.database.sqlite.SQLiteDatabase
import com.ambient.tv.data.files.AudioTagReader
import com.ambient.tv.data.files.AudioTags
import com.ambient.tv.data.files.FileAccess
import com.ambient.tv.data.files.FileEntry
import com.ambient.tv.data.files.FileSource
import com.ambient.tv.data.files.MusicFolder
import com.ambient.tv.data.mymedia.ArtRef
import com.ambient.tv.data.mymedia.Library
import com.ambient.tv.data.mymedia.LibraryRoot
import com.ambient.tv.data.mymedia.MyMediaDatabase
import com.ambient.tv.data.mymedia.MyMediaWriter
import com.ambient.tv.data.mymedia.args
import com.ambient.tv.data.mymedia.first
import com.ambient.tv.data.mymedia.longValue
import com.ambient.tv.data.mymedia.values
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/**
 * Music libraries (plan section 5.3, stage 6): audio tags give album artist, album, title, track,
 * disc and year; the folder cover becomes the album's picture. Albums group by album artist and
 * album; a compilation ("Various Artists" or no album artist over several artists) gets the
 * Various Artists artist.
 */
internal object MyMediaMusicScanner {
    const val VARIOUS_ARTISTS = "Various Artists"

    suspend fun addTracks(
        db: MyMediaDatabase, access: FileAccess, library: Library, root: LibraryRoot, source: FileSource,
        entries: List<FileEntry>, folders: Map<String, List<FileEntry>>, now: Long, onProcessed: (Int) -> Unit,
    ): Int {
        val reads = Semaphore(4)
        var added = 0
        var processed = 0
        val byFolder = entries.groupBy { MyMediaScanner.parentOf(it.path, root.path) }
        for ((folder, files) in byFolder.toSortedMap()) {
            val tags: List<Pair<FileEntry, AudioTags?>> = coroutineScope {
                files.map { file ->
                    async {
                        reads.withPermit {
                            file to try {
                                if (!AudioTagReader.supports(file.name)) null
                                else runInterruptible(Dispatchers.IO) { access.open(source, file.path).use { AudioTagReader.read(it, file.name) } }
                            } catch (error: CancellationException) {
                                throw error
                            } catch (_: Exception) {
                                null
                            }
                        }
                    }
                }.awaitAll()
            }
            val folderName = MyMediaScanner.lastSegment(folder)
            // Artist/Album folders: the folder above the album names the artist; never the library's own folder.
            val folderArtist = MyMediaScanner.parentOf(folder, root.path).takeIf { folder != root.path && it != root.path }
                ?.let(MyMediaScanner::lastSegment)
            val cover = MusicFolder.cover(folders[folder].orEmpty())
            val albumArtists = tags.mapNotNull { it.second?.albumArtist?.trim()?.takeIf(String::isNotEmpty) }.distinct()
            val trackArtists = tags.mapNotNull { it.second?.artist?.trim()?.takeIf(String::isNotEmpty) }.distinct()
            val compilation = albumArtists.any { it.equals(VARIOUS_ARTISTS, ignoreCase = true) } ||
                (albumArtists.isEmpty() && trackArtists.size > 2)
            added += db.write { database ->
                var count = 0
                for ((file, tag) in tags) {
                    val existing = database.first("SELECT id, root_id FROM media_file WHERE source_id=? AND path=?", args(root.sourceId, file.path)) {
                        it.getLong(0) to it.getLong(1)
                    }
                    if (existing != null && existing.second != root.id) continue
                    val fileId = existing?.first ?: database.insert("media_file", null, values("root_id" to root.id,
                        "source_id" to root.sourceId, "path" to file.path, "name" to file.name, "size" to file.size,
                        "mtime" to file.modified, "state" to "present", "first_seen_at" to now))
                    val artistName = when {
                        compilation -> VARIOUS_ARTISTS
                        else -> tag?.albumArtist?.trim()?.takeIf(String::isNotEmpty) ?: tag?.artist?.trim()?.takeIf(String::isNotEmpty)
                            ?: folderArtist ?: UNKNOWN
                    }.take(200)
                    val albumTitle = (tag?.album?.trim()?.takeIf(String::isNotEmpty) ?: folderName).take(300)
                    val artistId = artistId(database, library.id, artistName)
                    val albumId = albumId(database, library.id, artistId, albumTitle, tag?.year, compilation, root.sourceId, folder, now)
                    if (cover != null) MyMediaWriter.setArtwork(database, MyMediaDatabase.ALBUM, albumId,
                        ArtRef("poster", "sidecar", cover.path, provider = "local:${cover.size}:${cover.modified}"), overwrite = false)
                    if (database.longValue("SELECT id FROM track WHERE file_id=?", args(fileId)) != null) continue
                    database.insert("track", null, values("album_id" to albumId, "file_id" to fileId,
                        "title" to (tag?.title?.trim()?.takeIf(String::isNotEmpty) ?: FileNameParser.removeExtension(file.name)).take(300),
                        "artist" to tag?.artist?.take(300), "track_no" to tag?.track, "disc_no" to tag?.disc,
                        "added_at" to (file.modified.takeIf { it in 1..now } ?: now)))
                    count++
                }
                count
            }
            processed += files.size
            onProcessed(processed)
        }
        return added
    }

    fun artistId(database: SQLiteDatabase, libraryId: Long, name: String): Long {
        database.insertWithOnConflict("artist", null, values("library_id" to libraryId, "name" to name,
            "search_text" to " ${FileNameParser.normalize(name)} "), SQLiteDatabase.CONFLICT_IGNORE)
        return database.longValue("SELECT id FROM artist WHERE library_id=? AND name=?", args(libraryId, name))!!
    }

    fun albumId(database: SQLiteDatabase, libraryId: Long, artistId: Long, title: String, year: Int?, compilation: Boolean,
                sourceId: String?, folder: String?, now: Long): Long {
        val existing = database.longValue("SELECT id FROM album WHERE library_id=? AND artist_id=? AND title=?", args(libraryId, artistId, title))
        if (existing != null) {
            if (year != null) database.execSQL("UPDATE album SET year=COALESCE(year, ?) WHERE id=?", arrayOf<Any?>(year, existing))
            return existing
        }
        val artist = database.first("SELECT name FROM artist WHERE id=?", args(artistId)) { it.getString(0) }.orEmpty()
        return database.insert("album", null, values("library_id" to libraryId, "artist_id" to artistId, "title" to title,
            "year" to year, "compilation" to compilation, "folder_source_id" to sourceId, "folder_path" to folder,
            "search_text" to " ${FileNameParser.normalize(title)} | ${FileNameParser.normalize(artist)} ".lowercase(Locale.ROOT),
            "added_at" to now))
    }

    const val UNKNOWN = "Unknown Artist"
}
