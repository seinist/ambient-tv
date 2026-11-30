package com.ambient.tv.games

import android.content.Context
import android.os.StatFs
import com.ambient.tv.data.files.FileAccess
import com.ambient.tv.data.files.FileEntry
import com.ambient.tv.data.files.FileKeys
import com.ambient.tv.data.files.FilePaths
import com.ambient.tv.data.files.FileSource
import com.ambient.tv.data.files.FileStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/** A game ready for a core: a local file, the system that plays it and a stable key for its saves. */
data class PreparedGame(
    val fileId: String,
    val title: String,
    val file: File,
    val system: GameSystem,
    val saveKey: String,
    val sourceName: String,
    /** The original file, for the browser's recently played list. */
    val entry: FileEntry,
    /** Direct seekable source; null when the core needs a staged local file. */
    val directContent: GameDirectContent? = null,
    /** A game from a RomM server: firmware, saves and states are the server's (see RommGameData). */
    val remote: com.ambient.tv.romm.RommGameRef? = null,
    /** The selected experimental build profile; game data is shared across profiles. */
    val experimentalProfile: String? = null,
    val cacheLease: GameCacheLease? = null,
) {
    val direct: Boolean get() = directContent != null
    fun close() { try { directContent?.close() } finally { cacheLease?.close() } }
}

class UnknownGameException(val name: String) : IOException("No system for $name")
class GameDirectUnavailableException(message: String, cause: Throwable? = null) : IOException(message, cause)


/**
 * Copies a game from any file source (device storage, USB, NAS) into the app cache, because cores
 * read plain files. Archives are unpacked; CUE sheets and M3U playlists bring the files they name.
 */
@Singleton
class GameRomPreparer @Inject constructor(
    @ApplicationContext private val context: Context,
    private val store: FileStore,
    private val access: FileAccess,
    private val directAccess: GameDirectAccess,
    private val remoteGames: javax.inject.Provider<com.ambient.tv.romm.RommGameData>,
) {
    private val cacheMutex = Mutex()
    private val cacheReservations = GameCacheReservations()
    private val cache: File get() = checkedGameCacheDirectory(
        checkedGameCacheDirectory(context.cacheDir.canonicalFile, "games"), "roms")
    private fun gameFolder(key: String): File = checkedGameCacheDirectory(cache, key)

    suspend fun prepare(fileId: String, onProgress: (Float?) -> Unit, forceCache: Boolean = false, systemOverride: String? = null, coreOverride: String? = null): PreparedGame {
        var acquired: GameCacheLease? = null
        var ready: PreparedGame? = null
        try {
            return withContext(Dispatchers.IO) {
                cacheMutex.withLock {
                    val lease = cacheReservations.reserve(sha1(fileId))
                    acquired = lease
                    prepareInternal(fileId, onProgress, forceCache, systemOverride, coreOverride)
                        .copy(cacheLease = lease).also { ready = it }
                }
            }
        } catch (failure: Throwable) {
            // withContext may discard a completed result during dispatch back to a cancelled caller.
            try { ready?.close() } finally { acquired?.close() }
            throw failure
        }
    }

    private suspend fun prepareInternal(fileId: String, onProgress: (Float?) -> Unit, forceCache: Boolean, systemOverride: String?, coreOverride: String?): PreparedGame {
        // A RomM game is downloaded from its server into the same cache (see materialize).
        if (com.ambient.tv.romm.RommKeys.owns(fileId)) return remoteGames.get().prepare(fileId, onProgress, this@GameRomPreparer)
        val (sourceId, path) = FileKeys.parse(fileId)
        val source = store.sources().firstOrNull { it.id == sourceId } ?: throw FileNotFoundException(path)
        access.prepare(source)
        val entry = access.stat(source, path)
        val key = sha1(fileId)
        // Find the system from the original source; even a multi-GB Wii ISO needs only its header.
        val isoHeader = if (GameSystems.requiresHeaderProbe(entry.name)) {
            val launchContext = currentCoroutineContext()
            access.open(source, path).use { media ->
                readGameLaunchHeader(media, entry.name) { launchContext.ensureActive() }
            }
        } else null
        val detectedSystem = GameSystems.forSourceFile(entry.name, entry.path, isoHeader)
        val ext = GameSystems.extension(entry.name)
        // Use the same compatibility filter as the library. An explicit assignment never
        // launches a foreign console as a fallback. Archives are checked after extraction.
        val assignedId = systemOverride?.takeUnless { it.isBlank() || it == "auto" }
        val assigned = assignedId?.let { GameSystems.byId(it) ?: throw UnknownGameException(entry.name) }
        val sourceSystem = if (ext in GameSystems.archiveExtensions) assigned else {
            GameSystems.forAssignedFile(entry.name, assignedId, detectedSystem,
                systemFromHeader = GameSystems.forDiscHeader(entry.name, isoHeader) != null)
                ?: if (assigned != null) throw UnknownGameException(entry.name) else null
        }
        val doomPlaylist = sourceSystem?.id == "doom" && ext == "m3u"
        if (sourceSystem?.directoryContent == true && ext !in GameSystems.archiveExtensions && !doomPlaylist) {
            val playable = prepareEngineDirectory(source, entry, sourceSystem, key, onProgress)
            return PreparedGame(
                fileId = fileId, title = entry.name.substringBeforeLast('.'),
                file = playable, system = sourceSystem, saveKey = key,
                sourceName = source.name, entry = entry,
            )
        }
        val candidateCores = sourceSystem?.let { system ->
            if (coreOverride != null) listOfNotNull(system.core(coreOverride))
            else GameSettings.state.automaticCoreCandidates(system, key, ext)
        }.orEmpty()
        val directCompatible = candidateCores.isNotEmpty() && candidateCores.all { it.directFile }
        // Only cores declaring need_fullpath qualify. Uncompressed single-file discs and GDI
        // descriptors (including each track through named VFS descriptors) need no cached copy.
        if (!forceCache && sourceSystem != null && directCompatible &&
            (ext in DIRECT_EXTENSIONS || ext == "gdi") && entry.size > 0L) {
            val virtualPath = "/ambient-games/$key/${safeName(entry.name)}"
            val parts = mutableListOf<GameDirectContent>()
            val mounted = try {
                val names = if (ext == "gdi") {
                    val launchContext = currentCoroutineContext()
                    access.open(source, path).use { media ->
                        readDirectGdiNames(media, entry.size, entry.name, MAX_DIRECT_GDI_TRACKS) {
                            launchContext.ensureActive()
                        }
                    }
                } else listOf(entry.name)
                val parent = path.substringBeforeLast('/', "")
                names.forEach { name ->
                    currentCoroutineContext().ensureActive()
                    // Preserve exactly the names the core will request; no path traversal or
                    // silent filename rewrites inside a game's descriptor.
                    if (name != safeName(name) || name == "." || name == ".." ||
                        '/' in name || '\\' in name) {
                        throw IOException("GDI track path is not a simple filename: $name")
                    }
                    val child = if (name == entry.name) path else FilePaths.child(parent, name)
                    val part = directAccess.open(source, child, "/ambient-games/$key/$name")
                    parts += part
                    if (name == entry.name && part.bytes != entry.size)
                        throw IOException("Game source size changed during direct launch")
                }
                currentCoroutineContext().ensureActive()
                if (parts.size == 1) parts.single() else GameDirectContent(
                    parts.flatMap { it.virtualFiles }, parts.sumOf { it.bytes },
                )
            } catch (error: Exception) {
                parts.forEach { part -> runCatching { part.close() } }
                rethrowDirectGameCancellation(error)
                currentCoroutineContext().ensureActive()
                throw GameDirectUnavailableException("Direct ROM access unavailable; choose a local cache fallback", error)
            }
            return PreparedGame(
                fileId = fileId,
                title = entry.name.substringBeforeLast('.'),
                file = File(virtualPath), system = sourceSystem, saveKey = key,
                sourceName = source.name, entry = entry, directContent = mounted,
            )
        }

        val folder = gameFolder(key)
        fun preparedPath(file: File): String = if (ext in GameSystems.archiveExtensions)
            GameArchives.preparedSourcePath(entry.path, File(folder, "content"), file) else entry.path
        val marker = File(folder, ".complete")
        val stamp = "${entry.size}:${entry.modified}"
        val mainName = safeName(entry.name)
        if (safeRelativePath(mainName) != mainName) throw IOException("Unsafe game cache filename")
        val main = File(folder, mainName)
        val descriptor = ext in setOf("cue", "gdi", "m3u")
        val companionStamp = discCacheStamp(stamp, doomPlaylist)
        val rootReferences: ((File) -> List<String>)? = if (doomPlaylist) ::doomPlaylistReferences else null
        val archiveCached = main.isFile && (entry.size <= 0L || main.length() == entry.size) &&
            if (descriptor) discCacheManifestMatches(marker, main, companionStamp, rootReferences)
            else copiedGameCacheMatches(marker, main, stamp, entry.size)
        if (ext in setOf("zip", "7z", "gz")) {
            val singleMarker = File(folder, ".single.complete")
            val singleStamp = GameArchives.singleStageCacheStamp(stamp, assignedId, entry.name)
            val singleContent = File(folder, "content")
            val saved = readSingleStageCacheRecord(singleMarker, singleContent, singleStamp)
                ?.takeIf { GameSystems.forPreparedFile(it, preparedPath(it), assignedId) != null }
            // Do not re-copy already cached compressed archives or materialized single ROMs.
            val single = if (saved != null) saved else if (archiveCached) null else {
                if (!deleteGameCacheTree(folder) || !folder.mkdirs())
                    throw IOException("Cannot recreate game cache")
                val free = StatFs(context.cacheDir.absolutePath).availableBytes - CACHE_RESERVE_BYTES
                val budget = minOf(GameArchives.MAX_BYTES, CACHE_LIMIT_BYTES, free)
                if (budget <= 0) throw IOException("Insufficient cache space for ROM extraction")
                val staged = runInterruptible {
                    access.open(source, path).use { media ->
                        GameArchives.stageSingle(entry.name, media, File(folder, "content"),
                            budget, systemId = assignedId, originalPath = entry.path, onProgress = onProgress)
                    }
                }
                if (staged != null) {
                    writeGameCacheManifest(singleMarker, singleContent, singleStamp, listOf(staged), 1)
                }
                staged
            }
            if (single != null) {
                folder.setLastModified(System.currentTimeMillis())
                trim(keep = folder)
                val chosen = GameSystems.forPreparedFile(single, preparedPath(single), assignedId)
                    ?: throw UnknownGameException(entry.name)
                return PreparedGame(fileId = fileId,
                    title = entry.name.substringBeforeLast('.'), file = single, system = chosen,
                    saveKey = key, sourceName = source.name, entry = entry)
            }
        }
        if (!archiveCached) {
            if (!deleteGameCacheTree(folder) || !folder.mkdirs())
                throw IOException("Cannot recreate game cache")
            // A manual fallback is never allowed to exhaust the device or silently evict saves.
            if (entry.size > CACHE_LIMIT_BYTES) {
                throw IOException("ROM exceeds the 4 GiB cache limit; direct access is required")
            }
            val free = StatFs(context.cacheDir.absolutePath).availableBytes
            val copyBudget = minOf(CACHE_LIMIT_BYTES, free - CACHE_RESERVE_BYTES)
            if (copyBudget <= 0 || entry.size > copyBudget) {
                throw IOException("Insufficient free space for a local game copy")
            }
            val mainBudget = if (ext in setOf("cue", "gdi", "m3u"))
                minOf(copyBudget, GameDiscCompanionTraversal.MAX_DESCRIPTOR_BYTES.toLong()) else copyBudget
            copy(source, path, entry.size, main, onProgress, mainBudget)
            copyDiscCompanions(source, path, main, folder, doomPlaylist)
            if (doomPlaylist) requireDoomPlaylist(main)
            if (descriptor) writeDiscCacheManifest(marker, main, companionStamp, rootReferences)
            else publishCopiedGameCache(marker, main, stamp)
        }
        folder.setLastModified(System.currentTimeMillis())
        trim(keep = folder)
        val playable = if (GameSystems.extension(main.name) in GameSystems.archiveExtensions) unpack(main, folder, assignedId, entry.path) else main
        trim(keep = folder)
        val system = GameSystems.forPreparedFile(playable, preparedPath(playable), assignedId)
            ?: throw UnknownGameException(entry.name)
        if (system.id == "doom" && GameSystems.extension(playable.name) == "m3u") requireDoomPlaylist(playable)
        return PreparedGame(
            fileId = fileId,
            title = entry.name.substringBeforeLast('.'),
            file = playable,
            system = system,
            saveKey = key,
            sourceName = source.name,
            entry = entry,
        )
    }

    /**
     * Full-path engines resolve PAKs, WADs, music and other data using real sibling paths.
     * Stage only the selected engine's data tree, with bounded entries/depth/bytes and a
     * manifest that invalidates the cache when any companion changes.
     */
    private suspend fun prepareEngineDirectory(
        source: FileSource, entry: FileEntry, system: GameSystem, key: String,
        onProgress: (Float?) -> Unit,
    ): File {
        val parent = entry.path.substringBeforeLast('/', "")
        val parentName = parent.substringAfterLast('/').substringAfterLast(':')
            .lowercase(java.util.Locale.ROOT)
        val base = engineContentRoot(system.id, parentName)
            ?: throw IOException("Place Quake PAKs in an id1, baseq2 or dedicated game directory; mixed ROM folders are not supported")
        val assets = linkedMapOf<String, FileEntry>()
        val folded = hashSetOf<String>()
        var visited = 0
        suspend fun collect(remote: String, relative: String, depth: Int) {
            currentCoroutineContext().ensureActive()
            if (depth > 8) throw IOException("Engine content directory is too deeply nested")
            val listing = access.list(source, remote, 4096) { true }
            if (listing.more) throw IOException("Engine content directory has too many entries")
            for (child in listing.entries) {
                currentCoroutineContext().ensureActive()
                if (++visited > 4096) throw IOException("Engine content has too many entries")
                val name = safeRelativePath(child.name)
                    ?.takeIf { it == child.name && '/' !in it }
                    ?: throw IOException("Unsafe engine content path")
                val dest = if (relative.isEmpty()) name else "$relative/$name"
                val extension = GameSystems.extension(name)
                if (child.directory) {
                    if (engineContentDirectoryAllowed(system.id, name, depth))
                        collect(child.path, dest, depth + 1)
                } else {
                    if (!engineContentFileAllowed(system.id, name) && child.path != entry.path) continue
                    if (!folded.add(dest.lowercase(java.util.Locale.ROOT)))
                        throw IOException("Colliding engine content path: $dest")
                    assets[dest] = child
                }
            }
        }
        collect(parent, base, 0)
        // Quake mission packs require the original id1 directory alongside the expansion.
        if (system.id == "quake" && base != "id1") {
            val root = parent.substringBeforeLast('/', "")
            val siblings = access.list(source, root, 4096) { true }
            if (siblings.more) throw IOException("Quake data root has too many entries")
            val original = siblings.entries.singleOrNull { it.directory && it.name.equals("id1", true) }
                ?: throw IOException("Quake expansion requires a sibling id1 directory")
            collect(original.path, "id1", 0)
        }
        val selected = assets.entries.singleOrNull { it.value.path == entry.path }?.key
            ?: throw IOException("Selected engine content is missing")
        var total = 0L
        for (asset in assets.values) {
            if (asset.size < 0 || asset.size > CACHE_LIMIT_BYTES - total)
                throw IOException("Engine content exceeds the 4 GiB cache limit")
            total += asset.size
        }
        val folder = gameFolder(key)
        val marker = File(folder, ".engine.complete")
        val snapshot = EngineCacheSnapshot(assets.map { (name, asset) ->
            EngineCacheAsset(name, asset.size, asset.modified)
        })
        val content = File(folder, "content")
        val valid = snapshot.matches(marker, content)
        if (!valid) {
            if (!deleteGameCacheTree(folder) || !content.mkdirs())
                throw IOException("Cannot recreate engine cache")
            val free = StatFs(context.cacheDir.absolutePath).availableBytes - CACHE_RESERVE_BYTES
            if (total <= 0 || total > free) throw IOException("Insufficient cache space for engine data")
            var copied = 0L
            val outputPaths = GameArchivePaths(content)
            for ((name, asset) in assets) {
                currentCoroutineContext().ensureActive()
                val target = outputPaths.file(name)
                val budget = minOf(CACHE_LIMIT_BYTES - copied,
                    StatFs(context.cacheDir.absolutePath).availableBytes - CACHE_RESERVE_BYTES)
                if (budget < 0 || asset.size > budget) throw IOException("Engine content exceeds cache budget")
                copy(source, asset.path, asset.size, target, { fraction ->
                    onProgress(fraction?.let { ((copied + it * asset.size) / total).coerceIn(0f, 1f) })
                }, minOf(budget, asset.size), exactSize = true)
                val actual = target.length()
                requireEngineContentSize(asset.size, actual)
                copied += actual
            }
            requireEngineContentSize(total, copied)
            // Backends can freeze a handle's reported size when opening it. Re-stat every
            // staged source after all copies, so a change during a later companion copy
            // cannot publish a manifest for the original listing.
            for (asset in assets.values) {
                currentCoroutineContext().ensureActive()
                requireEngineAssetUnchanged(asset, access.stat(source, asset.path))
            }
            currentCoroutineContext().ensureActive()
            snapshot.publish(marker, content)
        }
        folder.setLastModified(System.currentTimeMillis())
        trim(keep = folder)
        return File(content, selected)
    }

    private suspend fun copy(source: FileSource, path: String, size: Long, target: File,
                             onProgress: (Float?) -> Unit, maxBytes: Long = CACHE_LIMIT_BYTES,
                             exactSize: Boolean = false) {
        val copyContext = currentCoroutineContext()
        publishGameCopy(target, { copyContext.ensureActive() }) { out ->
            runInterruptible {
                access.open(source, path).use { media ->
                    copyGameMedia(media, size, maxBytes, exactSize, out,
                        { copyContext.ensureActive() }, onProgress)
                }
            }
        }
    }

    /** Stage the complete bounded descriptor graph, including nested M3U, CUE and GDI. */
    private suspend fun copyDiscCompanions(source: FileSource, path: String, main: File, folder: File,
                                           doomPlaylist: Boolean = false) {
        if (GameSystems.extension(main.name) !in setOf("cue", "gdi", "m3u")) return
        val parent = path.substringBeforeLast('/', "")
        val traversal = GameDiscCompanionTraversal()
        var used = gameCacheTreeBytes(folder)
        suspend fun walk(relative: String, depth: Int) {
            currentCoroutineContext().ensureActive()
            if (!traversal.begin(relative, depth)) return
            val target = File(folder, relative)
            if (depth > 0) {
                val childPath = FilePaths.relative(listOf(parent, relative).filter(String::isNotEmpty).joinToString("/"))
                val child = access.stat(source, childPath)
                if (child.directory || target.exists()) throw IOException("Invalid disc companion: $relative")
                if (GameSystems.extension(relative) in setOf("cue", "gdi", "m3u") &&
                    child.size > GameDiscCompanionTraversal.MAX_DESCRIPTOR_BYTES)
                    throw IOException("Disc descriptor is too large: $relative")
                target.parentFile?.mkdirs()
                val free = StatFs(context.cacheDir.absolutePath).availableBytes - CACHE_RESERVE_BYTES
                val budget = minOf(CACHE_LIMIT_BYTES - used, free).let {
                    if (GameSystems.extension(relative) in setOf("cue", "gdi", "m3u"))
                        minOf(it, GameDiscCompanionTraversal.MAX_DESCRIPTOR_BYTES.toLong()) else it
                }
                if (budget <= 0 || child.size > budget) throw IOException("Insufficient cache for disc companion $relative")
                copy(source, childPath, child.size, target, {}, budget)
                used += target.length()
            }
            val references = if (doomPlaylist && depth == 0) doomPlaylistReferences(target)
                else discCompanionNames(target)
            for (reference in references)
                walk(discCompanionPath(relative, reference), depth + 1)
            traversal.finish(relative)
        }
        walk(main.name, 0)
    }

    /**
     * Unpacks [archive] completely into "content" next to it (once per archive version; a disc needs
     * its tracks too) and returns the file to start: playlist, cue sheet, disc image or cartridge.
     */
    private suspend fun unpack(archive: File, folder: File, systemId: String?, originalPath: String): File = runInterruptible {
        val content = File(folder, "content")
        val done = File(folder, ".unpacked")
        val extractionStamp = GameArchives.fullExtractionCacheStamp(archive.length(), archive.name)
        val recorded = readGameCacheManifest(done, content, extractionStamp, GameArchives.MAX_EXTRACT_ENTRIES)
        val files = if (recorded != null) {
            recorded
        } else {
            // A failed refresh must never leave the old completion marker next to new files.
            if (done.exists() && !done.delete()) throw IOException("Cannot invalidate extracted game")
            if (!deleteGameCacheTree(content)) throw IOException("Cannot clear extracted game")
            val used = gameCacheTreeBytes(folder)
            val free = StatFs(context.cacheDir.absolutePath).availableBytes - CACHE_RESERVE_BYTES
            val budget = minOf(GameArchives.MAX_BYTES, CACHE_LIMIT_BYTES - used, free)
            if (budget <= 0) throw IOException("Insufficient cache space for extracted game")
            try {
                GameArchives.extract(archive, content, budget).also { extracted ->
                    writeGameCacheManifest(done, content, extractionStamp, extracted,
                        GameArchives.MAX_EXTRACT_ENTRIES)
                }
            } catch (failure: Exception) {
                done.delete()
                deleteGameCacheTree(content)
                throw failure
            }
        }
        val playable = GameArchives.choose(files, systemId, originalPath) { it.relativeTo(content).invariantSeparatorsPath }
            ?: throw UnknownGameException(archive.name)
        if (!cachedCompanionsComplete(playable)) throw IOException("Incomplete or unsafe archived game")
        playable
    }

    /**
     * A game fetched by [fetch] (a RomM download) into the shared 4 GiB cache: one folder per game,
     * kept while [stamp] still describes the server's file, archives unpacked like copied games.
     * Returns the file to start.
     */
    internal suspend fun materialize(
        fileId: String,
        name: String,
        stamp: String,
        systemId: String?,
        expectedBytes: Long,
        onProgress: (Float?) -> Unit,
        /** The source cannot be asked right now: a complete earlier download is used as it is. */
        acceptCached: Boolean = false,
        fetch: suspend (target: File, maxBytes: Long, onProgress: (Float?) -> Unit) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        val folder = gameFolder(sha1(fileId))
        // The actual transfer length differs from the server's aggregate size for ZIP bundles.
        val recorded = readRommGameCacheRecord(folder, stamp, acceptCached)
        val main = recorded ?: File(folder, safeName(name).also {
            if (safeRelativePath(it) != it || '/' in it) throw IOException("Unsafe RomM game filename")
        })
        if (recorded == null) {
            if (acceptCached) throw IOException("No complete cached RomM game is available offline")
            if (!deleteGameCacheTree(folder) || !folder.mkdirs())
                throw IOException("Cannot recreate RomM game cache")
            if (expectedBytes > CACHE_LIMIT_BYTES) throw IOException("Game exceeds the 4 GiB cache limit")
            val free = StatFs(context.cacheDir.absolutePath).availableBytes - CACHE_RESERVE_BYTES
            val budget = minOf(CACHE_LIMIT_BYTES, free - CACHE_RESERVE_BYTES)
            if (budget <= 0 || expectedBytes > budget) throw IOException("Insufficient free space for the game")
            val partial = java.nio.file.Files.createTempFile(folder.toPath(), ".romm-download-", ".partial").toFile()
            var published = false
            try {
                fetch(partial, budget, onProgress)
                currentCoroutineContext().ensureActive()
                if (!java.nio.file.Files.isRegularFile(partial.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS) ||
                    partial.length() !in 1L..budget)
                    throw IOException("Invalid RomM game download size")
                java.nio.file.Files.move(partial.toPath(), main.toPath(), java.nio.file.StandardCopyOption.ATOMIC_MOVE)
                if (!cachedCompanionsComplete(main)) throw IOException("Incomplete or unsafe downloaded game")
                currentCoroutineContext().ensureActive()
                publishRommGameCacheRecord(folder, stamp, main)
                published = true
            } finally {
                partial.delete()
                if (!published) main.delete()
            }
        }
        folder.setLastModified(System.currentTimeMillis())
        trim(keep = folder)
        val playable = if (GameSystems.extension(main.name) in GameSystems.archiveExtensions) unpack(main, folder, systemId, name) else main
        if (!cachedCompanionsComplete(playable)) throw IOException("Incomplete or unsafe cached RomM game")
        if (GameSystems.extension(playable.name) == "m3u" &&
            GameSystems.forPreparedFile(playable, name, systemId)?.id == "doom") requireDoomPlaylist(playable)
        trim(keep = folder)
        playable
    }

    /** Bytes the copied games take up. */
    suspend fun cacheBytes(): Long = cacheMutex.withLock { gameCacheTreeBytes(cache) }

    /** Removes all copied games; saves and states stay. */
    suspend fun clearCache() = cacheMutex.withLock { clearGameCacheTree(cache, cacheReservations.protectedKeys()) }

    /** Keeps the cache below [CACHE_LIMIT_BYTES], oldest games first. */
    private fun trim(keep: File) = trimGameCacheTree(cache, keep, CACHE_LIMIT_BYTES, cacheReservations.protectedKeys())

    companion object {
        const val CACHE_LIMIT_BYTES = 4L * 1024 * 1024 * 1024
        const val CACHE_RESERVE_BYTES = 128L * 1024 * 1024
        /** A GDI disc typically has 2-3 tracks. Avoid dozens of FDs and proxy threads. */
        const val MAX_DIRECT_GDI_TRACKS = 8
        /** Archives and multi-track CUE/GDI/M3U still require local materialization. */
        val DIRECT_EXTENSIONS = setOf("iso", "rvz", "wbfs", "ciso", "chd", "pbp",
            "cso", "zso", "wua", "wud", "wux", "cdi", "gcm", "tgc")

        fun sha1(value: String): String =
            MessageDigest.getInstance("SHA-1").digest(value.toByteArray()).joinToString("") { "%02x".format(it) }

        /** Verify all referenced local files before trusting the completed cache marker. */
        internal fun cachedCompanionsComplete(main: File): Boolean = validateDiscCompanions(main)

        /** Reject traversal and absolute paths, but preserve safe nested disc tracks. */
        internal fun safeRelativePath(name: String): String? = safeGameCacheRelativePath(name)

        internal fun safeName(name: String): String = safeGameCacheName(name)

        /** File names a CUE sheet refers to (`FILE "name.bin" BINARY`). */
        internal fun cueFiles(cue: String): List<String> = cue.lineSequence().mapNotNull { line ->
            val trimmed = line.trim()
            if (!trimmed.startsWith("FILE", ignoreCase = true)) return@mapNotNull null
            val rest = trimmed.substring(4).trim()
            if (rest.startsWith("\"")) rest.substring(1).substringBefore('"') else rest.substringBeforeLast(' ')
        }.filter { it.isNotBlank() }.toList()

        /** Dreamcast GDI: track number, LBA, type, sector size, filename, offset. */
        internal fun gdiFiles(gdi: String): List<String> = legacyGdiTrackNames(gdi)

        /** Disc files an M3U playlist names (comments and blank lines skipped). */
        internal fun m3uFiles(m3u: String): List<String> =
            m3u.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.toList()
    }
}


/** Keep engine trees separate from unrelated ROM collections and executable content. */
internal fun engineContentRoot(systemId: String, parentName: String): String? {
    val name = parentName.lowercase(java.util.Locale.ROOT)
    return when (systemId) {
        "quake" -> when (name) {
            "id1", "hipnotic", "rogue", "quoth", "dopa" -> name
            "quake", "quake1", "quake 1" -> "id1"
            else -> null
        }
        "quake2" -> if (name in setOf("baseq2", "quake2", "quake 2", "quake ii")) "baseq2" else null
        "doom" -> ""
        else -> null
    }
}
private val quakeAssetDirectories = setOf("maps", "sound", "music", "progs", "models", "players", "pics",
    "textures", "gfx", "env", "video", "cinematics", "scripts", "sprites", "particles",
    "shaders", "locs", "demos")

internal fun engineContentDirectoryAllowed(systemId: String, name: String, depth: Int = 0): Boolean {
    val lower = name.lowercase(java.util.Locale.ROOT)
    return when (systemId) {
        "doom" -> lower == "music"
        // collect() reaches deeper levels only through an approved root directory.
        // Names are path-validated before this check; file types and global limits still apply.
        "quake", "quake2" -> depth > 0 || (depth == 0 && lower in quakeAssetDirectories)
        else -> false
    }
}
internal fun engineContentFileAllowed(systemId: String, name: String): Boolean {
    val extension = GameSystems.extension(name)
    return if (systemId == "doom") extension in setOf("wad", "iwad", "pwad", "pk3", "ipk3",
        "deh", "bex", "mp3", "ogg", "flac", "wav", "mid")
    else extension in setOf("pak", "pk3", "bsp", "mdl", "md2", "md3", "spr", "sp2", "lmp",
        "wad", "wal", "pcx", "tga", "png", "jpg", "jpeg", "dds", "bmp", "wav", "ogg", "mp3",
        "flac", "mid", "cfg", "rc", "dat", "ent", "vis", "lit", "loc", "dem", "dm2", "cin",
        "roq", "shader", "txt")
}
internal fun requireEngineContentSize(expected: Long, actual: Long) {
    if (expected < 0 || actual != expected) throw IOException("Engine content changed while copying; rescan the source")
}

internal fun requireEngineAssetUnchanged(expected: FileEntry, actual: FileEntry) {
    if (expected.directory || actual.directory || expected.size < 0 ||
        expected.sourceId != actual.sourceId || expected.path != actual.path ||
        expected.size != actual.size || expected.modified != actual.modified)
        throw IOException("Engine content changed while copying; rescan the source")
}
