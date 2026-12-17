package com.ambient.tv.data.mymedia

import android.content.Context
import android.content.SharedPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class LibraryType(val key: String, val sectionType: String) {
    MOVIES("movie", "movie"),
    SHOWS("show", "show"),
    MUSIC("music", "artist");

    companion object {
        fun of(key: String?): LibraryType = entries.firstOrNull { it.key == key } ?: MOVIES
    }
}

/** How an entry was recognized (plan section 6.3). Only [MATCHED] and [PENDING] are shown by default. */
enum class MatchState(val key: String) {
    MATCHED("matched"), PENDING("pending"), UNCERTAIN("uncertain"), UNMATCHED("unmatched"), IGNORED("ignored");

    companion object {
        fun of(key: String?): MatchState = entries.firstOrNull { it.key == key } ?: PENDING
        val VISIBLE = setOf(MATCHED, PENDING)
        val UNRECOGNIZED = setOf(UNCERTAIN, UNMATCHED)
    }
}

/** Where an entry's data came from; [MANUAL] is never re-checked by a scan or a scraper. */
enum class MatchSource(val key: String) {
    KODI("kodi"), NFO("nfo"), TMDB("tmdb"), MANUAL("manual"), FILENAME("filename"), TAGS("tags");

    companion object {
        fun of(key: String?): MatchSource = entries.firstOrNull { it.key == key } ?: FILENAME
    }
}

data class LibraryRoot(
    val id: Long,
    val libraryId: Long,
    val sourceId: String,
    val path: String,
    /** Shows: the folder is one show (Kodi's `useFolderNames`), not a folder of shows. */
    val singleShow: Boolean = false,
    /** Relative subfolders that are left out (Kodi's `exclude`). */
    val excluded: List<String> = emptyList(),
    val lastScanAt: Long? = null,
    val lastScanResult: String? = null,
)

data class Library(
    val id: Long,
    val name: String,
    val type: LibraryType,
    val language: String?,
    val preferLocal: Boolean,
    val autoUpdate: Boolean,
    val roots: List<LibraryRoot>,
    val itemCount: Int = 0,
    val unrecognizedCount: Int = 0,
    val missingCount: Int = 0,
)

/** Result of one folder's scan, kept as a short code on the folder. */
enum class RootScanResult(val key: String) {
    OK("ok"),
    /** The source or folder could not be reached: nothing changed. */
    OFFLINE("offline"),
    /** The folder listed nothing although files are known: nothing marked missing. */
    EMPTY("empty"),
    /** Too many known files are gone at once: nothing marked missing. */
    TOO_MANY_MISSING("too_many_missing"),
    /** The source was removed from Files. */
    SOURCE_REMOVED("source_removed"),
    CANCELLED("cancelled"),
    FAILED("failed");

    companion object {
        fun of(key: String?): RootScanResult? = entries.firstOrNull { it.key == key }
    }
}

/** What a scan changed; shown after a manual update. */
data class ScanSummary(
    val added: Int = 0,
    val changed: Int = 0,
    val moved: Int = 0,
    val missing: Int = 0,
    val returned: Int = 0,
    val skippedRoots: Int = 0,
) {
    operator fun plus(other: ScanSummary) = ScanSummary(added + other.added, changed + other.changed, moved + other.moved,
        missing + other.missing, returned + other.returned, skippedRoots + other.skippedRoots)
}

/**
 * Options of "My Media" (Settings › Sources › My Media). Kept in their own preferences file:
 * they belong to the library, not to the rest of the app's settings.
 */
@Singleton
class MyMediaSettings @Inject constructor(@ApplicationContext context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("my_media", Context.MODE_PRIVATE)
    private val _changes = MutableStateFlow(0)
    val changes: StateFlow<Int> = _changes.asStateFlow()

    /** The default Home rows were offered once; rows the user removed later are not added again. */
    var homeRowsOffered: Boolean
        get() = prefs.getBoolean("home_rows_offered", false)
        set(value) { prefs.edit().putBoolean("home_rows_offered", value).apply() }

    private fun bool(key: String, default: Boolean) = prefs.getBoolean(key, default)
    private fun set(key: String, value: Boolean) { prefs.edit().putBoolean(key, value).apply(); _changes.value++ }

    var updateOnStart: Boolean get() = bool("update_on_start", true); set(value) = set("update_on_start", value)
    var updateOnConnect: Boolean get() = bool("update_on_connect", true); set(value) = set("update_on_connect", value)
    /** 0 = off, otherwise 6, 12 or 24 hours; never during playback. */
    var updateIntervalHours: Int
        get() = prefs.getInt("update_interval_hours", 0).takeIf { it in INTERVALS } ?: 0
        set(value) { prefs.edit().putInt("update_interval_hours", value.takeIf { it in INTERVALS } ?: 0).apply(); _changes.value++ }
    var autoScrape: Boolean get() = bool("auto_scrape", true); set(value) = set("auto_scrape", value)
    var checkRunningShows: Boolean get() = bool("check_running_shows", true); set(value) = set("check_running_shows", value)
    var fetchMissing: Boolean get() = bool("fetch_missing", true); set(value) = set("fetch_missing", value)
    var showUnrecognized: Boolean get() = bool("show_unrecognized", false); set(value) = set("show_unrecognized", value)
    var storeArtwork: Boolean get() = bool("store_artwork", true); set(value) = set("store_artwork", value)
    var storeEpisodeThumbs: Boolean get() = bool("store_episode_thumbs", true); set(value) = set("store_episode_thumbs", value)
    var storeFanart: Boolean get() = bool("store_fanart", false); set(value) = set("store_fanart", value)
    var rememberWatched: Boolean get() = bool("remember_watched", true); set(value) = set("remember_watched", value)
    /** Music: look up albums on MusicBrainz and covers on the Cover Art Archive (off by default). */
    var musicBrainz: Boolean get() = bool("musicbrainz", false); set(value) = set("musicbrainz", value)
    /** Plays a title's `theme.mp3` on its detail page, like the servers' theme music (off by default, as for Plex). */
    var themeMusic: Boolean get() = bool("theme_music", false); set(value) = set("theme_music", value)
    /** The options for the settings backup (keys as stored). */
    fun export(): Map<String, String> = BOOLEAN_KEYS.associateWith { key -> prefs.getBoolean(key, DEFAULTS.getValue(key)).toString() } +
        ("update_interval_hours" to updateIntervalHours.toString())

    /** Options from a backup; unknown keys and invalid values are ignored. */
    fun import(values: Map<String, String>) {
        if (values.isEmpty()) return
        val editor = prefs.edit()
        var changed = false
        values.forEach { (key, value) ->
            when {
                key in BOOLEAN_KEYS -> value.toBooleanStrictOrNull()?.let {
                    if (prefs.getBoolean(key, DEFAULTS.getValue(key)) != it) { editor.putBoolean(key, it); changed = true }
                }
                key == "update_interval_hours" -> value.toIntOrNull()?.takeIf { it in INTERVALS }?.let {
                    if (updateIntervalHours != it) { editor.putInt(key, it); changed = true }
                }
            }
        }
        if (changed) { editor.apply(); _changes.value++ }
    }

    /** Last time any automatic update ran, for the interval trigger. */
    var lastAutomaticUpdateAt: Long
        get() = prefs.getLong("last_auto_update", 0L)
        set(value) { prefs.edit().putLong("last_auto_update", value).apply() }

    companion object {
        val INTERVALS = setOf(0, 6, 12, 24)
        private val DEFAULTS = mapOf("update_on_start" to true, "update_on_connect" to true, "auto_scrape" to true,
            "check_running_shows" to true, "fetch_missing" to true, "show_unrecognized" to false, "store_artwork" to true,
            "store_episode_thumbs" to true, "store_fanart" to false, "remember_watched" to true, "musicbrainz" to false,
            "theme_music" to false)
        private val BOOLEAN_KEYS = DEFAULTS.keys
    }
}
