package com.ambient.tv.data.local

import android.content.Context
import android.os.Environment
import android.os.storage.StorageManager
import android.util.Log
import android.util.AtomicFile
import com.ambient.tv.util.runBestEffort
import java.io.IOException
import java.io.File
import timber.log.Timber

/** What can live on an external drive, chosen per group. */
enum class StorageGroup(val key: String) {
    /** Image cache, programme guide, browse cache, artwork analysis/revisions, audio tags, IPTV lists. */
    CACHES("caches"),
    /** Game library with scraped metadata, covers and backdrops, prepared ROM copies. */
    GAMES("games");

    companion object {
        fun parse(keys: Collection<String>): Set<StorageGroup> = entries.filter { it.key in keys }.toSet()
    }
}

/**
 * Where the large, rebuildable data lives: internal storage by default, or an external drive
 * (USB stick or disk, SD card) when the device has little space.
 *
 * What may move, per group: the rebuildable SQLite caches (programme guide, browse cache,
 * artwork analysis and revisions, audio tags) and the image and IPTV caches; and the game
 * library with its scraped metadata plus the prepared-ROM cache. The scraped metadata is in
 * game_library.db, so moving it means games are not read in and scraped again.
 *
 * On the drive the data sits in a plain folder "AmbientTV" when the app has all-files access:
 * it survives reinstalling and can be taken up again later or on another device ("use the data
 * on the drive"). Without that access it goes to the app's own folder on the drive, which
 * Android deletes with the app.
 *
 * The choice applies at the next start, before anything opens a database: [init] runs first in
 * Application.attachBaseContext, moves or adopts the databases and fixes the paths for the process. A
 * missing drive means a session from internal storage that leaves the drive's data untouched.
 *
 * Always internal: game cover images (absolute paths and hard links that FAT/exFAT do not
 * support), emulator cores (Android runs no code from external drives), save games and watch
 * progress (lost with a missing drive), settings and sign-ins. Device-specific, so kept in its
 * own preferences file outside settings backups.
 */
object AppStorage {
    const val INTERNAL = "internal"
    const val PERSISTENT_FOLDER = "AmbientTV"

    private val databasesByGroup = mapOf(
        StorageGroup.CACHES to listOf(
            "programme-guides-v1.db", "browse-display-v1.db", "artwork_analysis.db",
            "media_artwork_revisions.db", "audio-tags-v1.db",
        ),
        StorageGroup.GAMES to listOf("game_library.db"),
    )
    private val cachesByGroup = mapOf(
        StorageGroup.CACHES to listOf("image_cache", "iptv"),
        StorageGroup.GAMES to listOf("games"),
    )
    private const val MARKER = "ambient-storage.json"

    private const val PREFS = "app_storage"
    private const val KEY_LOCATION = "location"
    private const val KEY_GROUPS = "groups"
    private const val KEY_ACTIVE_ROOT = "active_root"
    private const val KEY_ACTIVE_GROUPS = "active_groups"
    private const val KEY_ADOPT = "adopt_existing"

    @Volatile private var initialized = false
    @Volatile private var root: File? = null
    @Volatile private var groups: Set<StorageGroup> = emptySet()

    /** The chosen drive was not there at start: this session runs from internal storage. */
    @Volatile var externalMissing: Boolean = false
        private set

    /** The drive this session uses ([INTERNAL] when none). */
    @Volatile var activeLocation: String = INTERNAL
        private set

    val activeGroups: Set<StorageGroup> get() = groups
    val activeRoot: File? get() = root

    /** One selectable place: internal storage or a mounted external volume. */
    data class Location(
        val id: String,
        val label: String,
        /** Mount point of the drive (e.g. /storage/1A2B-3C4D); null for internal storage. */
        val mount: File?,
        /** The app's own folder on the drive. */
        val appFolder: File?,
        val freeBytes: Long,
        val totalBytes: Long,
    ) {
        val internal: Boolean get() = id == INTERNAL
    }

    /** What the user chose for the next start. */
    data class Choice(val location: String, val groups: Set<StorageGroup>, val adoptExisting: Boolean = false)

    @androidx.annotation.VisibleForTesting
    internal fun resetForTest() {
        initialized = false; root = null; groups = emptySet(); externalMissing = false; activeLocation = INTERNAL
        drainStartupNotes()
    }

    /** [init] runs before any log tree is planted; the Application logs these once it has one. */
    private val startupNotes = mutableListOf<Pair<Int, String>>()

    private fun note(priority: Int, message: String) {
        synchronized(startupNotes) { startupNotes += priority to message }
        Timber.tag("storage").log(priority, "%s", message)
    }

    /** Start-up storage outcomes (priority to message); each is returned once. */
    fun drainStartupNotes(): List<Pair<Int, String>> =
        synchronized(startupNotes) { startupNotes.toList().also { startupNotes.clear() } }

    // ---- start-up --------------------------------------------------------------------------

    /** Resolves the data folder and moves or adopts the data when the choice changed. Call once, first. */
    fun init(context: Context) = init(context, ::dataRoot)

    @androidx.annotation.VisibleForTesting
    @Synchronized
    internal fun init(context: Context, resolveRoot: (Context, String) -> File?) {
        if (initialized) return
        val app = context.applicationContext ?: context
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val choice = choice(prefs)
        val previousRoot = prefs.getString(KEY_ACTIVE_ROOT, null)?.let(::File)
        val previousGroups = StorageGroup.parse(prefs.getStringSet(KEY_ACTIVE_GROUPS, emptySet()).orEmpty())

        // The default internal session does not enumerate removable drives or write preferences.
        if (previousRoot == null && previousGroups.isEmpty() && !choice.adoptExisting &&
            (choice.location == INTERNAL || choice.groups.isEmpty())) {
            initialized = true
            return
        }

        val target = if (choice.location == INTERNAL || choice.groups.isEmpty()) null
            else resolveRoot(app, choice.location)
        if (choice.location != INTERNAL && choice.groups.isNotEmpty() && target == null) {
            externalMissing = true
            initialized = true
            note(Log.WARN, "Chosen drive ${choice.location} is not mounted; using internal storage")
            return
        }
        val wanted = if (target == null) emptySet() else choice.groups
        val wantedLocation = if (target == null) INTERNAL else choice.location
        if (previousRoot != target || previousGroups != wanted || choice.adoptExisting) {
            // Copying only reads the source: a drive remounted read-only can still be left.
            val previousAvailable = previousRoot == null || previousRoot.isDirectory && previousRoot.canRead()
            if (!previousAvailable) {
                // Both copies may contain data. Retry the switch when its source drive returns.
                externalMissing = true
                initialized = true
                note(Log.WARN, "Previous data drive is not available; the storage switch waits for it")
                return
            }
            val started = android.os.SystemClock.elapsedRealtime()
            val moved = runCatching {
                StorageGroup.entries.forEach { group ->
                    val from = previousRoot?.takeIf { group in previousGroups }
                    val to = target?.takeIf { group in wanted }
                    if (from != to && !(to != null && choice.adoptExisting && hasGroupData(to, group))) {
                        copyGroup(app, group, from, to)
                    }
                }
                check(prefs.edit()
                    .putString(KEY_ACTIVE_ROOT, target?.absolutePath)
                    .putStringSet(KEY_ACTIVE_GROUPS, wanted.map { it.key }.toSet())
                    .putBoolean(KEY_ADOPT, false)
                    .commit()) { "Could not commit the storage switch" }
            }.onFailure { note(Log.WARN, "Storage switch failed (${it.javaClass.simpleName}); using the previous data") }
            if (moved.isFailure) {
                if (previousRoot != null && !previousRoot.canWrite()) {
                    // A read-only source cannot host the session; it stays intact for the next attempt.
                    externalMissing = true
                    initialized = true
                    return
                }
                root = previousRoot
                groups = previousGroups
                activeLocation = if (previousRoot == null) INTERNAL else
                    locations(app).firstOrNull { location ->
                        location.mount?.let { previousRoot.toPath().startsWith(it.toPath()) } == true
                    }?.id ?: choice.location
                initialized = true
                return
            }
            // Source files remain available until every target and the preference commit succeed.
            // A process death before cleanup leaves a duplicate, which the next switch replaces.
            StorageGroup.entries.forEach { group ->
                val from = previousRoot?.takeIf { group in previousGroups }
                val to = target?.takeIf { group in wanted }
                if (from != to) deleteOldGroup(app, group, from)
            }
            note(Log.INFO, "Data moved to ${if (target == null) "internal storage" else "drive"} " +
                "(${wanted.joinToString { it.key }}) in ${android.os.SystemClock.elapsedRealtime() - started} ms")
        } else if (target != null) {
            note(Log.INFO, "Data on drive (${wanted.joinToString { it.key }})")
        }
        root = target
        groups = wanted
        activeLocation = wantedLocation
        // Settings exposes the marker mtime as the drive's last use, including unchanged starts.
        // The synced write is metadata only and stays off the first frame.
        target?.let { writeMarkerLater(it, wanted) }
        initialized = true
    }

    // ---- paths used by the stores ----------------------------------------------------------

    /** Name or absolute path for SQLiteOpenHelper: internal databases keep their plain name. */
    fun database(context: Context, name: String): String {
        val folder = root ?: return name
        val group = databasesByGroup.entries.firstOrNull { name in it.value }?.key ?: return name
        if (group !in groups) return name
        return File(folder, "databases").apply { mkdirs() }.resolve(name).absolutePath
    }

    /** Write-ahead logging only on internal storage; external drives use a rollback journal. */
    fun writeAheadLogging(context: Context, name: String): Boolean = database(context, name) == name

    /** A cache folder ("image_cache", "iptv") that follows the chosen place. */
    fun cacheDir(context: Context, name: String): File {
        val app = context.applicationContext ?: context
        val group = cachesByGroup.entries.firstOrNull { name in it.value }?.key
        val folder = root
        return if (folder == null || group == null || group !in groups) File(app.cacheDir, name)
        else File(folder, "cache/$name")
    }

    /** Parent of the game ROM cache ("games/roms" below it). */
    fun gameCacheParent(context: Context): File {
        val app = context.applicationContext ?: context
        val folder = root
        return if (folder == null || StorageGroup.GAMES !in groups) app.cacheDir else File(folder, "cache").apply { mkdirs() }
    }

    /** The data folder lies on the drive mounted at [mountPath] (for eject handling). */
    fun onVolume(mountPath: String?): Boolean {
        val folder = root ?: return false
        return mountPath != null && folder.absolutePath.startsWith(mountPath.trimEnd('/') + "/")
    }

    // ---- choice and drives -----------------------------------------------------------------

    fun choice(context: Context): Choice =
        choice((context.applicationContext ?: context).getSharedPreferences(PREFS, Context.MODE_PRIVATE))

    private fun choice(prefs: android.content.SharedPreferences): Choice = Choice(
        prefs.getString(KEY_LOCATION, INTERNAL) ?: INTERNAL,
        StorageGroup.parse(prefs.getStringSet(KEY_GROUPS, setOf(StorageGroup.CACHES.key, StorageGroup.GAMES.key)).orEmpty()),
        prefs.getBoolean(KEY_ADOPT, false),
    )

    /** Stores the choice for the next start; [Choice.adoptExisting] takes up the data already on the drive. */
    fun choose(context: Context, choice: Choice) {
        (context.applicationContext ?: context).getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_LOCATION, choice.location)
            .putStringSet(KEY_GROUPS, choice.groups.map { it.key }.toSet())
            .putBoolean(KEY_ADOPT, choice.adoptExisting)
            .commit()
    }

    /** The next start would change where data lives. */
    fun restartPending(context: Context): Boolean {
        if (externalMissing) return false
        val choice = choice(context)
        val wantedGroups = if (choice.location == INTERNAL) emptySet() else choice.groups
        val wantedLocation = if (wantedGroups.isEmpty()) INTERNAL else choice.location
        return wantedLocation != activeLocation || wantedGroups != groups
    }

    /** Internal storage first, then every mounted removable drive. */
    fun locations(context: Context): List<Location> {
        val app = context.applicationContext ?: context
        val storage = app.getSystemService(StorageManager::class.java)
        val internal = app.filesDir
        val list = mutableListOf(Location(INTERNAL, "", null, null, internal.usableSpace, internal.totalSpace))
        app.getExternalFilesDirs(null).filterNotNull().forEach { dir ->
            val removable = runCatching { Environment.isExternalStorageRemovable(dir) }.getOrDefault(false)
            val mounted = runCatching { Environment.getExternalStorageState(dir) }.getOrNull() == Environment.MEDIA_MOUNTED
            if (!removable || !mounted) return@forEach
            val volume = runCatching { storage?.getStorageVolume(dir) }.getOrNull()
            val id = volume?.uuid ?: return@forEach
            val mount = dir.absolutePath.substringBefore("/Android/data/").takeIf { it != dir.absolutePath }?.let(::File)
            list += Location(id, volume.getDescription(app).orEmpty(), mount, dir, dir.usableSpace, dir.totalSpace)
        }
        return list
    }

    /** All-files access: the data folder is a plain "AmbientTV" folder that outlives the app. */
    fun persistentFolders(): Boolean =
        android.os.Build.VERSION.SDK_INT < 30 || Environment.isExternalStorageManager()

    /** The folder the data would use on [location] (created only by [init] or the copy). */
    fun dataFolderFor(context: Context, location: Location): File? = when {
        location.internal -> null
        persistentFolders() && location.mount != null -> File(location.mount, PERSISTENT_FOLDER)
        else -> location.appFolder?.let { File(it, "ambient-data") }
    }

    /** Data from an earlier use is on [location]: time of its last start, or null. */
    fun existingDataTime(context: Context, location: Location): Long? =
        dataFolderFor(context, location)?.let { File(it, MARKER) }?.takeIf { it.isFile }?.lastModified()

    /** Bytes the movable data takes at its current place. */
    fun usedBytes(context: Context): Long {
        val app = context.applicationContext ?: context
        val dbs = databasesByGroup.values.flatten().sumOf { name ->
            val path = database(app, name)
            sidecars(if (path == name) app.getDatabasePath(name) else File(path)).sumOf { it.length() }
        }
        val caches = cachesByGroup.values.flatten().sumOf { folderSize(cacheDir(app, it)) }
        return dbs + caches
    }

    // ---- moving ----------------------------------------------------------------------------

    private fun dataRoot(context: Context, id: String): File? {
        val location = locations(context).firstOrNull { it.id == id } ?: return null
        return dataFolderFor(context, location)?.takeIf { (it.isDirectory || it.mkdirs()) && it.canWrite() }
    }

    private fun dbFile(context: Context, root: File?, name: String): File =
        if (root == null) context.getDatabasePath(name) else File(root, "databases/$name")

    private fun cacheFolder(context: Context, root: File?, name: String): File =
        if (root == null) File(context.cacheDir, name) else File(root, "cache/$name")

    private fun hasGroupData(root: File, group: StorageGroup): Boolean =
        databasesByGroup[group].orEmpty().any { File(root, "databases/$it").isFile }

    /** Stage each database and its recovery files while the original is still intact. */
    private fun copyGroup(context: Context, group: StorageGroup, from: File?, to: File?) {
        databasesByGroup[group].orEmpty().forEach { name ->
            val source = dbFile(context, from, name)
            val target = dbFile(context, to, name)
            val parent = checkNotNull(target.parentFile)
            val staging = File(parent, ".$name.migration")
            if (!staging.deleteRecursively()) throw IOException("Could not clear storage migration staging")
            if (source.isFile) {
                if (!staging.mkdirs()) throw IOException("Could not stage storage migration")
                sidecars(source).filter(File::isFile).forEach { file ->
                    file.inputStream().use { input ->
                        File(staging, file.name).outputStream().use { output ->
                            input.copyTo(output)
                            output.fd.sync()
                        }
                    }
                }
            }
            sidecars(target).forEach { file ->
                if (file.exists() && !file.delete()) throw IOException("Could not replace the old database")
                val staged = File(staging, file.name)
                if (staged.isFile && !staged.renameTo(file)) throw IOException("Could not install staged database")
            }
            staging.delete()
        }
    }

    private fun deleteOldGroup(context: Context, group: StorageGroup, from: File?) {
        databasesByGroup[group].orEmpty().forEach { name -> sidecars(dbFile(context, from, name)).forEach { it.delete() } }
        deleteLater(cachesByGroup[group].orEmpty().map { cacheFolder(context, from, it) })
    }

    /** Old copies can be large: removed after the start, off the main thread. */
    private fun deleteLater(folders: List<File>) {
        if (folders.isEmpty()) return
        Thread({ folders.forEach { runBestEffort { it.deleteRecursively() } } }, "storage-cleanup").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
            start()
        }
    }

    private fun writeMarkerLater(root: File, groups: Set<StorageGroup>) {
        Thread({ writeMarker(root, groups) }, "storage-marker").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
            start()
        }
    }

    private fun writeMarker(root: File, groups: Set<StorageGroup>) {
        val marker = AtomicFile(File(root, MARKER))
        runBestEffort {
            val stream = marker.startWrite()
            try {
                stream.write("""{"version":1,"groups":[${groups.joinToString { "\"${it.key}\"" }}],"updated":${System.currentTimeMillis()}}""".toByteArray())
                marker.finishWrite(stream)
            } catch (error: Throwable) {
                marker.failWrite(stream)
                throw error
            }
        }
    }

    private fun sidecars(db: File): List<File> =
        listOf(db, File(db.path + "-journal"), File(db.path + "-wal"), File(db.path + "-shm"))

    private fun folderSize(dir: File): Long =
        if (!dir.exists()) 0L else dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
}