package com.ambient.tv.data.mymedia.kodi

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.ambient.tv.data.files.FileAccess
import com.ambient.tv.data.files.FileEntry
import com.ambient.tv.data.files.FileSource
import com.ambient.tv.data.mymedia.scan.MyMediaScanner
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

/**
 * Finds Kodi backups in a folder (plan section 11.2 step 1) and analyses one without changing
 * anything (step 2): profiles, the newest video database, a MySQL library, an interrupted copy,
 * what the backup contains and what is missing.
 */
@Singleton
class KodiBackupAnalyzer @Inject constructor(
    @ApplicationContext private val context: Context,
    private val access: FileAccess,
) {
    /** A backup found in a folder; [path] is the backup folder, ZIP file or Kodi folder. */
    data class Candidate(val label: String, val form: KodiBackup.Form, val path: String, val rootIsUserdata: Boolean = false)

    enum class Problem { MYSQL_VIDEO, MYSQL_MUSIC, NO_VIDEO_DATABASE, UNSUPPORTED_VERSION, NEWER_VERSION, DAMAGED, INTERRUPTED_COPY }

    data class Counts(val movies: Int = 0, val shows: Int = 0, val episodes: Int = 0, val watched: Int = 0, val albums: Int = 0,
                      val musicVideos: Int = 0, val sets: Int = 0)

    /** Result of the analysis; [videoDb] and the others are copies in the app's cache. */
    data class Analysis(
        val backup: KodiBackup,
        val stageDir: File,
        val profiles: List<KodiConfigReader.Profile>,
        val profile: KodiConfigReader.Profile,
        val videoDb: File?,
        val videoVersion: Int?,
        val texturesDb: File?,
        val musicDb: File?,
        val musicVersion: Int?,
        val advanced: KodiConfigReader.AdvancedSettings,
        val sources: List<KodiConfigReader.Source>,
        val passwords: Map<String, KodiConfigReader.Credentials>,
        val counts: Counts,
        val problems: Set<Problem>,
        /** Home-relative Thumbnails folder of the profile ("userdata/Thumbnails/"). */
        val thumbnailsHome: String,
        val hasThumbnails: Boolean,
        val hasSaveFiles: Boolean,
        val hasSavestates: Boolean,
        val kodiVersion: String?,
    ) {
        /** Only problems that make a video import impossible. */
        val blocking: Boolean get() = videoDb == null || Problem.MYSQL_VIDEO in problems || Problem.DAMAGED in problems || Problem.UNSUPPORTED_VERSION in problems
    }

    /** Backups in [folder]: add-on folders and ZIPs (newest first), or a raw Kodi copy. */
    suspend fun locate(source: FileSource, folder: String): List<Candidate> {
        val entries = access.list(source, folder, 5_000) { true }.entries
        val out = mutableListOf<Candidate>()
        fun has(name: String, directory: Boolean? = null) = entries.any { it.name.equals(name, ignoreCase = true) && (directory == null || it.directory == directory) }
        if (has("xbmcbackup.val", false)) out += Candidate(MyMediaScanner.lastSegment(folder), KodiBackup.Form.ADDON_FOLDER, folder)
        entries.filter { it.directory && KodiBackup.isStampName(it.name) }.sortedByDescending { it.name }.forEach {
            out += Candidate(it.name, KodiBackup.Form.ADDON_FOLDER, it.path)
        }
        entries.filter { !it.directory && KodiBackup.isZipName(it.name) }.sortedByDescending { it.name }.forEach {
            out += Candidate(it.name, KodiBackup.Form.ADDON_ZIP, it.path)
        }
        if (has("userdata", true)) out += Candidate(MyMediaScanner.lastSegment(folder), KodiBackup.Form.RAW, folder)
        else if (has("Database", true) && (has("sources.xml", false) || has("guisettings.xml", false) || has("Thumbnails", true)))
            out += Candidate(MyMediaScanner.lastSegment(folder), KodiBackup.Form.RAW, folder, rootIsUserdata = true)
        return out
    }

    /** Opens a candidate: reads the manifest of an add-on backup. */
    suspend fun open(source: FileSource, candidate: Candidate): KodiBackup = when (candidate.form) {
        KodiBackup.Form.ADDON_FOLDER -> {
            val manifest = runCatching { access.readText(source, MyMediaScanner.join(candidate.path, "xbmcbackup.val"), 1024 * 1024) }.getOrNull()
                ?: findManifest(source, candidate.path)
            val (mappings, build) = manifest?.let(KodiBackup::manifestMappings) ?: (KodiBackup.ADDON_DEFAULT to null)
            KodiBackup.Folder(access, source, candidate.path, KodiBackup.Form.ADDON_FOLDER, candidate.label, build, mappings)
        }
        KodiBackup.Form.ADDON_ZIP -> {
            access.prepare(source)
            val zip = runInterruptible(Dispatchers.IO) { SeekableZip.open(access.open(source, candidate.path)) }
            try {
                val manifestEntry = zip.entries.firstOrNull { it.name.substringAfter('/').equals("xbmcbackup.val", ignoreCase = true) }
                val manifest = manifestEntry?.let { entry ->
                    require(entry.size in 0..1_048_576L) { "Kodi manifest too large" }
                    runInterruptible(Dispatchers.IO) { zip.open(entry).use { String(it.readBytes(), Charsets.UTF_8) } }
                }
                val (mappings, build) = manifest?.let(KodiBackup::manifestMappings) ?: (KodiBackup.ADDON_DEFAULT to null)
                KodiBackup.Zip(zip, candidate.label, build, mappings)
            } catch (error: Throwable) {
                zip.close()
                throw error
            }
        }
        KodiBackup.Form.RAW -> KodiBackup.Folder(access, source, candidate.path, KodiBackup.Form.RAW, candidate.label, null,
            KodiBackup.rawMappings(candidate.rootIsUserdata))
    }

    private suspend fun findManifest(source: FileSource, folder: String): String? {
        val entry = access.list(source, folder, 2_000) { true }.entries.firstOrNull { it.name.equals("xbmcbackup.val", true) } ?: return null
        return access.readText(source, entry.path, 1024 * 1024)
    }

    /**
     * Copies configuration and databases into the cache and analyses them for [profileId]
     * (master when null). Never writes to the backup.
     */
    suspend fun analyse(backup: KodiBackup, profileId: Int? = null): Analysis {
        val stage = File(context.cacheDir, "kodi-import-${java.util.UUID.randomUUID()}")
        check(stage.mkdirs())
        try {
            backup.extract(stage, ::isStaged, maxBytes = MAX_DB_BYTES)
            return withContext(Dispatchers.IO) { analyseStaged(backup, stage, profileId) }
        } catch (error: Throwable) {
            stage.deleteRecursively()
            throw error
        }
    }

    internal fun analyseStaged(backup: KodiBackup, stage: File, profileId: Int?): Analysis {
        fun file(home: String) = File(stage, home).takeIf(File::isFile) ?: findIgnoringCase(stage, home)
        fun text(home: String) = file(home)?.let {
            require(it.length() <= 4L * 1024 * 1024) { "Kodi XML too large" }
            it.readText()
        }
        val masterAdvanced = text("userdata/advancedsettings.xml")?.let { KodiConfigReader.advanced(it) } ?: KodiConfigReader.AdvancedSettings()
        val profiles = text("userdata/profiles.xml")?.let { KodiConfigReader.profiles(it) }.orEmpty()
            .ifEmpty { listOf(KodiConfigReader.Profile(0, "Master user", "special://masterprofile/", hasDatabases = true, hasSources = true)) }
        val profile = profiles.firstOrNull { it.id == profileId } ?: profiles.firstOrNull { it.master } ?: profiles.first()
        require(profile.master || KodiPaths.safeRelative(profile.userdataFolder)) { "Invalid profile folder" }
        val profileHome = if (profile.master) "userdata" else "userdata/${profile.userdataFolder}"
        val advanced = (if (!profile.master) text("$profileHome/advancedsettings.xml")?.let { KodiConfigReader.advanced(it) } else null) ?: masterAdvanced
        val sources = text(if (!profile.master && profile.hasSources) "$profileHome/sources.xml" else "userdata/sources.xml")
            ?.let { KodiConfigReader.sources(it) }.orEmpty()
        val passwords = ((if (!profile.master) text("$profileHome/passwords.xml") else null) ?: text("userdata/passwords.xml"))
            ?.let { KodiConfigReader.passwords(it) }.orEmpty()
        val databaseHome = if (!profile.master && profile.hasDatabases) "$profileHome/Database" else "userdata/Database"
        val thumbnailsHome = if (!profile.master && profile.hasDatabases) "$profileHome/Thumbnails/" else "userdata/Thumbnails/"
        val dbDir = findIgnoringCase(stage, databaseHome, directory = true)
        val problems = mutableSetOf<Problem>()
        if (advanced.video?.mysql == true) problems += Problem.MYSQL_VIDEO
        if (advanced.music?.mysql == true) problems += Problem.MYSQL_MUSIC
        val videoName = advanced.video?.name?.takeIf(String::isNotBlank) ?: "MyVideos"
        val musicName = advanced.music?.name?.takeIf(String::isNotBlank) ?: "MyMusic"
        val videoDb = newest(dbDir, videoName)
        val musicDb = newest(dbDir, musicName)
        val texturesDb = newest(dbDir, "Textures")
        if (videoDb == null) problems += Problem.NO_VIDEO_DATABASE
        var videoVersion: Int? = null
        var counts = Counts()
        if (videoDb != null) {
            if (File(videoDb.path + "-journal").exists()) problems += Problem.INTERRUPTED_COPY
            runCatching {
                // Read-write copy: SQLite rolls a hot journal back; the backup itself is never opened.
                SQLiteDatabase.openDatabase(videoDb.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
                    val check = db.rawQuery("PRAGMA quick_check", null).use { if (it.moveToFirst()) it.getString(0) else null }
                    if (!check.equals("ok", ignoreCase = true)) problems += Problem.DAMAGED
                    videoVersion = db.rawQuery("SELECT idVersion FROM version", null).use { if (it.moveToFirst()) it.getInt(0) else null }
                    counts = videoCounts(db)
                }
            }.onFailure { problems += Problem.DAMAGED }
            videoVersion?.let { if (it < MIN_VIDEO_VERSION) problems += Problem.UNSUPPORTED_VERSION else if (it > KNOWN_VIDEO_VERSION) problems += Problem.NEWER_VERSION }
        }
        var musicVersion: Int? = null
        if (musicDb != null) {
            val _ = runCatching {
                SQLiteDatabase.openDatabase(musicDb.path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
                    musicVersion = db.rawQuery("SELECT idVersion FROM version", null).use { if (it.moveToFirst()) it.getInt(0) else null }
                    counts = counts.copy(albums = db.rawQuery("SELECT COUNT(*) FROM album", null).use { if (it.moveToFirst()) it.getInt(0) else 0 })
                }
            }
        }
        val hasThumbnails = backup.contains(thumbnailsHome)
        // Per profile like the game importer: Savestates/InGameSaves (SRAM, Kodi 18–22rc1), games/ (Kodi 22),
        // saves/ (Kodi 20/21 savestates, outside userdata).
        val hasSaveFiles = backup.contains("$profileHome/Savestates/") || backup.contains("$profileHome/games/")
        val hasSavestates = backup.contains("saves/") || backup.contains("$profileHome/games/")
        return Analysis(backup, stage, profiles, profile, videoDb, videoVersion, texturesDb, musicDb, musicVersion, advanced, sources, passwords,
            counts, problems, thumbnailsHome, hasThumbnails, hasSaveFiles, hasSavestates, backup.kodiBuild)
    }

    private fun videoCounts(db: SQLiteDatabase): Counts {
        fun count(sql: String) = runCatching { db.rawQuery(sql, null).use { if (it.moveToFirst()) it.getInt(0) else 0 } }.getOrDefault(0)
        return Counts(
            movies = count("SELECT COUNT(*) FROM movie"),
            shows = count("SELECT COUNT(*) FROM tvshow"),
            episodes = count("SELECT COUNT(*) FROM episode"),
            watched = count("""SELECT COUNT(*) FROM files f WHERE f.playCount>0 AND (f.idFile IN (SELECT idFile FROM movie) OR f.idFile IN (SELECT idFile FROM episode))"""),
            musicVideos = count("SELECT COUNT(*) FROM musicvideo"),
            sets = count("SELECT COUNT(*) FROM sets"),
        )
    }

    /** `<name><number>.db` with the highest number; Kodi keeps older ones after an upgrade. */
    private fun newest(dir: File?, name: String): File? = dir?.listFiles()?.mapNotNull { file ->
        Regex("^${Regex.escape(name)}([0-9]+)\\.db$", RegexOption.IGNORE_CASE).find(file.name)?.groupValues?.get(1)?.toIntOrNull()?.let { it to file }
    }?.maxByOrNull { it.first }?.second

    private fun findIgnoringCase(root: File, home: String, directory: Boolean = false): File? {
        var current = root
        for (segment in home.trim('/').split('/').filter(String::isNotEmpty)) {
            current = current.listFiles()?.firstOrNull { it.name.equals(segment, ignoreCase = true) } ?: return null
        }
        return current.takeIf { if (directory) it.isDirectory else it.isFile }
    }

    companion object {
        const val MIN_VIDEO_VERSION = 119
        /** Newest schema checked against Kodi's code (master); newer ones are tried with a warning. */
        const val KNOWN_VIDEO_VERSION = 158
        private const val MAX_DB_BYTES = 2L * 1024 * 1024 * 1024

        private val STAGED = listOf(
            Regex("^userdata/(sources|passwords|advancedsettings|profiles)\\.xml$", RegexOption.IGNORE_CASE),
            Regex("^userdata/database/(myvideos|mymusic|textures|games)[0-9]+\\.db(-journal)?$", RegexOption.IGNORE_CASE),
            Regex("^userdata/profiles/[^/]+/(sources|passwords|advancedsettings)\\.xml$", RegexOption.IGNORE_CASE),
            Regex("^userdata/profiles/[^/]+/database/(myvideos|mymusic|textures|games)[0-9]+\\.db(-journal)?$", RegexOption.IGNORE_CASE),
        )

        private val CUSTOM_DB = Regex("^userdata/(profiles/[^/]+/)?database/[A-Za-z_]+[0-9]+\\.db(-journal)?$", RegexOption.IGNORE_CASE)
        private val SKIPPED_DB = Regex("/(epg|tv|addons|viewmodes)[0-9]+\\.db", RegexOption.IGNORE_CASE)

        /** Configuration and databases; a custom database name (advancedsettings) is staged too, other Kodi databases are not. */
        fun isStaged(home: String): Boolean = STAGED.any { it.matches(home) } || (CUSTOM_DB.matches(home) && !SKIPPED_DB.containsMatchIn(home))
    }
}
