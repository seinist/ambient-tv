package com.ambient.tv.data.mymedia.kodi

import android.database.sqlite.SQLiteDatabase
import java.io.File

/**
 * Kodi's picture cache (plan section 11.3, reference §6): `art.url` → its cache key → the
 * `texture.cachedurl` from `Textures*.db` (`<h>/<8 hex>.jpg|png`) → the file below Thumbnails.
 * Without a row, the name is computed from CRC-32/MPEG-2 of the lower-cased key and both
 * extensions are tried. The cache may be incomplete; the caller then falls back to the original.
 */
class KodiTextureResolver(texturesDb: File?) : java.io.Closeable {
    private val db: SQLiteDatabase? = texturesDb?.let { file ->
        runCatching { SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE) }.getOrNull()
    }

    /** Candidate file names below Thumbnails/, best first. */
    fun candidates(artUrl: String): List<String> {
        val key = KodiCrc.cacheKey(artUrl)
        val cached = db?.let { database ->
            runCatching {
                database.rawQuery("SELECT cachedurl FROM texture WHERE url=? LIMIT 1", arrayOf(key)).use { if (it.moveToFirst()) it.getString(0) else null }
            }.getOrNull()
        }
        val computed = KodiCrc.cacheName(artUrl)
        return listOfNotNull(cached?.replace('\\', '/')?.takeIf(KodiPaths::safeRelative)) + listOf("$computed.jpg", "$computed.png")
    }

    override fun close() { db?.close() }
}
