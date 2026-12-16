package com.ambient.tv.data.mymedia

import android.database.sqlite.SQLiteDatabase
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Watched state of entries a cleanup removed (plan section 10, "Gesehen merken"): kept by external
 * id, so a title that comes back later (same TMDB, IMDb or TheTVDB id) is watched again.
 * Episodes are remembered as `<show tmdb>:<season>:<episode>`.
 */
internal object MyMediaWatchedMemory {
    fun episodeKey(showTmdb: String, season: Int, episode: Int) = "$showTmdb:$season:$episode"

    fun remember(db: SQLiteDatabase, ownerType: String, ids: Map<String, String>, playCount: Int, lastPlayed: Long?) {
        if (playCount <= 0) return
        ids.forEach { (provider, value) ->
            db.insertWithOnConflict("watched_memory", null, values("owner_type" to ownerType, "provider" to provider,
                "value" to value, "play_count" to playCount, "last_played" to lastPlayed), SQLiteDatabase.CONFLICT_REPLACE)
        }
    }

    /**
     * After a title was recognized (TMDB, manually): a movie, or a show's episodes, get the
     * watched state remembered for their ids. Cheap when nothing is remembered.
     */
    fun restoreMatched(db: SQLiteDatabase, ownerType: String, ownerId: Long) {
        if ((db.longValue("SELECT COUNT(*) FROM watched_memory") ?: 0L) == 0L) return
        when (ownerType) {
            MyMediaDatabase.MOVIE -> restore(db, ownerType, ownerId, MyMediaWriter.externalIds(db, ownerType, ownerId))
            MyMediaDatabase.SHOW -> {
                val tmdb = MyMediaWriter.externalIds(db, ownerType, ownerId)["tmdb"] ?: return
                db.list("SELECT id, season_no, episode_no FROM episode WHERE show_id=?", args(ownerId)) { Triple(it.getLong(0), it.getInt(1), it.getInt(2)) }
                    .forEach { (episodeId, season, episode) ->
                        restore(db, MyMediaDatabase.EPISODE, episodeId, mapOf("tmdb" to episodeKey(tmdb, season, episode)))
                    }
            }
        }
    }

    /** Gives a new entry its remembered watched state; the memory is used up. */
    fun restore(db: SQLiteDatabase, ownerType: String, ownerId: Long, ids: Map<String, String>) {
        for ((provider, value) in ids) {
            val remembered = db.first("SELECT play_count, last_played FROM watched_memory WHERE owner_type=? AND provider=? AND value=?",
                args(ownerType, provider, value)) { (it.getInt(0)) to it.lng("last_played") } ?: continue
            db.insertWithOnConflict("play_state", null, values("owner_type" to ownerType, "owner_id" to ownerId,
                "play_count" to remembered.first, "last_played" to remembered.second, "position_ms" to 0L), SQLiteDatabase.CONFLICT_IGNORE)
            ids.forEach { (p, v) -> db.delete("watched_memory", "owner_type=? AND provider=? AND value=?", args(ownerType, p, v)) }
            return
        }
    }
}

internal object MyMediaDates {
    private val localDateTime = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

    /**
     * Kodi's `yyyy-MM-dd HH:mm:ss` without a zone is the device's local time; also takes a date
     * alone and ISO-8601 with a zone. Null when the text is none of these.
     */
    fun parseLocal(text: String?, zone: ZoneId = ZoneId.systemDefault()): Long? {
        val value = text?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return runCatching { LocalDateTime.parse(value, localDateTime).atZone(zone).toInstant().toEpochMilli() }.getOrNull()
            ?: runCatching { java.time.OffsetDateTime.parse(value).toInstant().toEpochMilli() }.getOrNull()
            ?: runCatching { LocalDateTime.parse(value).atZone(zone).toInstant().toEpochMilli() }.getOrNull()
            ?: runCatching { LocalDate.parse(value.take(10)).atStartOfDay(zone).toInstant().toEpochMilli() }.getOrNull()
    }

    /** Year of `yyyy-MM-dd` or `yyyy`; null otherwise. */
    fun year(text: String?): Int? = text?.trim()?.take(4)?.toIntOrNull()?.takeIf { it in 1870..2200 }
}
