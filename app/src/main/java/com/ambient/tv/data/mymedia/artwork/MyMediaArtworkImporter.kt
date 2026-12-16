package com.ambient.tv.data.mymedia.artwork

import com.ambient.tv.data.files.FileStore
import com.ambient.tv.data.mymedia.MyMediaDatabase
import com.ambient.tv.data.mymedia.MyMediaSettings
import com.ambient.tv.data.mymedia.args
import com.ambient.tv.data.mymedia.list
import com.ambient.tv.data.mymedia.values
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import timber.log.Timber

/**
 * Second phase of every scan, scrape and import (plan section 7): metadata first, pictures in the
 * background. Posters, logos and (if wanted) episode stills and backdrops are scaled and stored;
 * pictures next to the video are always stored, because lists cannot reach a source. A picture
 * that fails keeps its link and is tried again by the next run.
 */
@Singleton
class MyMediaArtworkImporter @Inject constructor(
    private val db: MyMediaDatabase,
    private val store: ArtworkStore,
    private val files: FileStore,
    private val settings: MyMediaSettings,
) {
    private data class Pending(val ownerType: String, val ownerId: Long, val kind: String, val refType: String, val ref: String, val provider: String?)

    data class Progress(val done: Int, val total: Int)

    suspend fun run(onProgress: (Progress) -> Unit = {}): Int {
        // Stored pictures whose file went (storage cleared by Android, an interrupted cleanup) load again from their origin.
        val lost = db.read { database ->
            database.list("SELECT owner_type, owner_id, kind, ref, origin FROM artwork WHERE ref_type='stored' AND origin IS NOT NULL AND origin<>ref") {
                listOf(it.getString(0), it.getString(1), it.getString(2), it.getString(3), it.getString(4))
            }
        }.filter { !store.exists(it[3]) }
        if (lost.isNotEmpty()) db.write { database ->
            lost.forEach { (owner, id, kind, ref, origin) ->
                database.update("artwork", values("ref_type" to if (origin.startsWith("http")) "remote" else "sidecar", "ref" to origin),
                    "owner_type=? AND owner_id=? AND kind=? AND ref=?", args(owner, id, kind, ref))
            }
        }
        val kinds = buildList {
            add("poster"); add("logo")
            if (settings.storeEpisodeThumbs) add("thumb")
            if (settings.storeFanart) add("backdrop")
        }
        val pending = db.read { database ->
            database.list("""SELECT owner_type, owner_id, kind, ref_type, ref, provider FROM artwork
                WHERE ref_type IN ('remote','sidecar') AND kind IN (${kinds.joinToString(",") { "'$it'" }})
                ORDER BY CASE owner_type WHEN 'movie' THEN 0 WHEN 'show' THEN 0 WHEN 'album' THEN 1 WHEN 'season' THEN 2 ELSE 3 END, owner_id DESC""") {
                Pending(it.getString(0), it.getLong(1), it.getString(2), it.getString(3), it.getString(4), it.getString(5))
            }
        }.filter { it.refType == "sidecar" || settings.storeArtwork || it.ownerType == MyMediaDatabase.ALBUM }
            // A backdrop next to the video is shown from the source on detail pages; only TMDB ones are kept when wanted.
            .filter { !(it.kind == "backdrop" && it.refType == "sidecar" && !settings.storeFanart) }
        var stored = 0
        pending.forEachIndexed { index, item ->
            currentCoroutineContext().ensureActive()
            if (index % 10 == 0) onProgress(Progress(index, pending.size))
            val size = when (item.kind) {
                "logo" -> ArtworkStore.Size.LOGO
                "thumb" -> ArtworkStore.Size.THUMB
                "backdrop" -> ArtworkStore.Size.BACKDROP
                else -> ArtworkStore.Size.POSTER
            }
            val name = try {
                if (item.refType == "remote") store.importRemote(item.ref, size)
                else {
                    val sourceId = sourceOf(item) ?: return@forEachIndexed
                    val source = files.sources().firstOrNull { it.id == sourceId } ?: return@forEachIndexed
                    kotlinx.coroutines.withContext(com.ambient.tv.data.browse.PlaybackAccessProbe) {
                        store.importSidecar(source, item.ref, size, item.provider.orEmpty())
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Timber.tag("mymedia").i(error, "Picture not stored")
                return@forEachIndexed
            }
            db.write { database ->
                database.update("artwork", values("ref_type" to "stored", "ref" to name, "origin" to item.ref),
                    "owner_type=? AND owner_id=? AND kind=? AND ref=?", args(item.ownerType, item.ownerId, item.kind, item.ref))
            }
            stored++
        }
        onProgress(Progress(pending.size, pending.size))
        return stored
    }

    private suspend fun sourceOf(item: Pending): String? = db.read { database ->
        when (item.ownerType) {
            MyMediaDatabase.MOVIE -> database.list("SELECT f.source_id FROM movie_file mf JOIN media_file f ON f.id=mf.file_id WHERE mf.movie_id=? LIMIT 1", args(item.ownerId)) { it.getString(0) }
            MyMediaDatabase.SHOW -> database.list("SELECT source_id FROM show_folder WHERE show_id=? LIMIT 1", args(item.ownerId)) { it.getString(0) }
            MyMediaDatabase.SEASON -> database.list("SELECT sf.source_id FROM season se JOIN show_folder sf ON sf.show_id=se.show_id WHERE se.id=? LIMIT 1", args(item.ownerId)) { it.getString(0) }
            MyMediaDatabase.EPISODE -> database.list("SELECT f.source_id FROM episode e JOIN media_file f ON f.id=e.file_id WHERE e.id=? LIMIT 1", args(item.ownerId)) { it.getString(0) }
            MyMediaDatabase.ALBUM -> database.list("SELECT folder_source_id FROM album WHERE id=?", args(item.ownerId)) { it.getString(0) }
            else -> emptyList()
        }.firstOrNull()
    }

    /** Settings › Storage: delete the stored pictures; their origins stay, so they come back when needed. */
    suspend fun clear(): Long {
        // Pictures without a place to load them from again (frames from Kodi's cache) are kept.
        val keep = db.write { database ->
            database.execSQL("""UPDATE artwork SET ref_type=CASE WHEN origin LIKE 'http%' THEN 'remote' ELSE 'sidecar' END, ref=origin
                WHERE ref_type='stored' AND origin IS NOT NULL AND origin<>ref""")
            database.list("SELECT ref FROM artwork WHERE ref_type='stored'") { it.getString(0) }.toSet()
        }
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { store.prune(keep) }
    }

    /** Stored files no row names any more (after a cleanup or a new picture). */
    suspend fun prune(): Long {
        val keep = db.read { database -> database.list("SELECT ref FROM artwork WHERE ref_type='stored'") { it.getString(0) }.toSet() }
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { store.prune(keep) }
    }

    fun usedBytes(): Long = store.usedBytes()
}
