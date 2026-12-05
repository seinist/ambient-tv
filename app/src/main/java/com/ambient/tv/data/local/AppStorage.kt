package com.ambient.tv.data.local

import android.content.Context
import android.os.Environment
import android.os.storage.StorageManager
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
 * Application.onCreate, moves or adopts the databases and fixes the paths for the process. A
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
    }

    // ---- start-up --------------------------------------------------------------------------

    /** Resolves the data folder and moves or adopts the data when the choice changed. Call once, first. */
    @Synchronized
    fun init(context: Context) {
        if (initialized) return
        initialized = true
        val app = context.applicationContext ?: context
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val choice = choice(app)
        val target = if (choice.location == INTERNAL || choice.groups.isEmpty()) null
            else dataRoot(app, choice.location)
        if (choice.location != INTERNAL && choice.groups.isNotEmpty() && target == null) {
            // Drive missing: internal storage for this session; the drive's data stays as it is.
            externalMissing = true
            Timber.tag("storage").w("Chosen drive %s is not mounted; using internal storage", choice.location)
            return
        }
        val wanted = if (target == null) emptySet() else choice.groups
        val previousRoot = prefs.getString(KEY_ACTIVE_ROOT, null)?.let(::File)
        val previousGroups = StorageGroup.parse(prefs.getStringSet(KEY_ACTIVE_GROUPS, emptySet()).orEmpty())
        val started = System.currentTimeMillis()
        StorageGroup.entries.forEach { group ->
            val from = previousRoot?.takeIf { group in previousGroups }
            val to = target?.takeIf { group in wanted }
            if (from?.absolutePath == to?.absolutePath) return@forEach
            runCatching {
                if (to != null && choice.adoptExisting && hasGroupData(to, group)) adoptGroup(app, group, from)
                else moveGroup(app, group, from, to)
            }.onFailure { Timber.tag("storage").w(it, "Storage switch of %s failed; its caches start empty", group) }
        }
        root = target
        groups = wanted
        activeLocation = if (target == null) INTERNAL else choice.location
        target?.let { writeMarker(it, wanted) }
        prefs.edit()
            .putString(KEY_ACTIVE_ROOT, target?.absolutePath)
            .putStringSet(KEY_ACTIVE_GROUPS, wanted.map { it.key }.toSet())
            .putBoolean(KEY_ADOPT, false)
            .commit()
        Timber.tag("storage").i("Data: %s %s (%d ms)", if (target == null) "internal" else "drive",
            wanted.joinToString { it.key }, System.currentTimeMillis() - started)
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

    fun choice(context: Context): Choice {
        val prefs = (context.applicationContext ?: context).getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return Choice(
            prefs.getString(KEY_LOCATION, INTERNAL) ?: INTERNAL,
            StorageGroup.parse(prefs.getStringSet(KEY_GROUPS, setOf(StorageGroup.CACHES.key, StorageGroup.GAMES.key)).orEmpty()),
            prefs.getBoolean(KEY_ADOPT, false),
        )
    }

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

    /** The drive's data wins: the old copies are only removed. */
    private fun adoptGroup(context: Context, group: StorageGroup, from: File?) {
        databasesByGroup[group].orEmpty().forEach { name -> sidecars(dbFile(context, from, name)).forEach { it.delete() } }
        deleteLater(cachesByGroup[group].orEmpty().map { cacheFolder(context, from, it) })
        Timber.tag("storage").i("Adopted %s from the drive", group.key)
    }

    /** Databases move (nothing has opened them yet); caches start empty and rebuild. */
    private fun moveGroup(context: Context, group: StorageGroup, from: File?, to: File?) {
        databasesByGroup[group].orEmpty().forEach { name ->
            val source = dbFile(context, from, name)
            val target = dbFile(context, to, name)
            sidecars(target).forEach { it.delete() }
            if (!source.isFile) return@forEach
            target.parentFile?.mkdirs()
            val moved = sidecars(source).filter { it.isFile }.all { file ->
                val dest = File(target.parentFile, file.name)
                file.renameTo(dest) || runCatching { file.copyTo(dest, overwrite = true); true }.getOrDefault(false)
            }
            // Never half a database: a failed copy starts empty and rebuilds.
            if (!moved) sidecars(target).forEach { it.delete() }
            sidecars(source).forEach { it.delete() }
        }
        deleteLater(cachesByGroup[group].orEmpty().map { cacheFolder(context, from, it) })
    }

    /** Old copies can be large: removed after the start, off the main thread. */
    private fun deleteLater(folders: List<File>) {
        if (folders.isEmpty()) return
        Thread({ folders.forEach { runCatching { it.deleteRecursively() } } }, "storage-cleanup").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
            start()
        }
    }

    private fun writeMarker(root: File, groups: Set<StorageGroup>) {
        runCatching {
            File(root, MARKER).writeText("""{"version":1,"groups":[${groups.joinToString { "\"${it.key}\"" }}],"updated":${System.currentTimeMillis()}}""")
        }
    }

    private fun sidecars(db: File): List<File> =
        listOf(db, File(db.path + "-journal"), File(db.path + "-wal"), File(db.path + "-shm"))

    private fun folderSize(dir: File): Long =
        if (!dir.exists()) 0L else dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
}