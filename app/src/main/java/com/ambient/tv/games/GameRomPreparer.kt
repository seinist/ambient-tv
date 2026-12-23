package com.ambient.tv.games

import android.content.Context
import android.os.StatFs
import com.ambient.tv.data.files.FileAccess
import com.ambient.tv.data.files.FileEntry
import com.ambient.tv.data.files.FileKeys
import com.ambient.tv.data.files.FilePaths
import com.ambient.tv.data.files.FileSource
import com.ambient.tv.data.files.FileStore
import com.ambient.tv.data.files.ManagedGameContentSource
import com.ambient.tv.diagnostics.DiagnosticLog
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
        checkedGameCacheDirectory(com.ambient.tv.data.local.AppStorage.gameCacheParent(context).canonicalFile, "games"), "roms")
    private fun gameFolder(key: String): File = checkedGameCacheDirectory(cache, key)

    suspend fun prepare(fileId: String, onProgress: (Float?) -> Unit, forceCache: Boolean = false, systemOverride: String? = null, coreOverride: String? = null): PreparedGame {
        var acquired: GameCacheLease? = null
        var ready: PreparedGame? = null
        try {
            return withContext(Dispatchers.IO) {
                cacheMutex.withLock {
                    val lease = cacheReservations.reserve(sha1(fileId))
                    acquired = lease
                    val managed = runCatching { FileKeys.parse(fileId).first == com.ambient.tv.data.files.ManagedGameContentSource.ID }.getOrDefault(false)
                    val prepared = if (managed) com.ambient.tv.data.files.ManagedGameContentSource.storageLock.withLock {
                        // Direct access is restricted to the same proven read-only VFS
                        // core/format combinations as SAF/NAS. Full-path engines still use
                        // a private working copy so native writes never touch package originals.
                        prepareInternal(fileId, onProgress, forceCache, systemOverride, coreOverride)
                    } else prepareInternal(fileId, onProgress, forceCache, systemOverride, coreOverride)
                    prepared.copy(cacheLease = lease).also {
                        ready = it
                        if (it.system.id in VALIDATED_ENGINE_CONTENT_SYSTEMS) {
                            val launchContext = currentCoroutineContext()
                            runInterruptible { requireEngineLaunchContent(it.system.id, it.file) }
                            launchContext.ensureActive()
                        }
                    }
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
        val source = store.gameSources().firstOrNull { it.id == sourceId } ?: throw FileNotFoundException(path)
        DiagnosticLog.info("games", "Game content resolving source=${source.kind} system=${systemOverride ?: "auto"}")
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
        // An arcade set or DOSBox ZIP is the game itself: copied as it is, never unpacked.
        val archiveContent = if (ext in GameSystems.archiveExtensions)
            GameSystems.archiveContentSystem(entry.name, entry.path, assignedId) else null
        val sourceSystem = if (archiveContent != null) archiveContent
            else if (ext in GameSystems.archiveExtensions) assigned else {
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
            val mounted = try {
                requireDirectGameFilename(entry.name)
                val names = if (ext == "gdi") {
                    val launchContext = currentCoroutineContext()
                    access.open(source, path).use { media ->
                        readDirectGdiNames(media, entry.size, entry.name, MAX_DIRECT_GDI_TRACKS) {
                            launchContext.ensureActive()
                        }
                    }
                } else listOf(entry.name)
                val launchContext = currentCoroutineContext()
                val parent = path.substringBeforeLast('/', "")
                val requests = names.map { name ->
                    launchContext.ensureActive()
                    // Preserve exactly the names the core will request; no path traversal or
                    // silent filename rewrites inside a game's descriptor.
                    requireDirectGameFilename(name)
                    val child = if (name == entry.name) path else FilePaths.child(parent, name)
                    GameDirectRequest(child, "/ambient-games/$key/$name", entry.size.takeIf { name == entry.name })
                }
                directAccess.openAll(source, requests) { launchContext.ensureActive() }
            } catch (error: Exception) {
                rethrowDirectGameCancellation(error)
                currentCoroutineContext().ensureActive()
                throw GameDirectUnavailableException("Direct ROM access unavailable; choose a local cache fallback", error)
            }
            return PreparedGame(
                fileId = fileId,
                title = entry.name.substringBeforeLast('.'),
                file = File("/ambient-games/$key/${entry.name}"), system = sourceSystem, saveKey = key,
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
            if (descriptor) remoteDiscCacheMatches(marker, main, companionStamp, rootReferences) { relative ->
                if (relative == mainName) entry
                else access.stat(source, discSourceRequestPath(path, relative))
            } else copiedGameCacheMatches(marker, main, stamp, entry.size)
        if (archiveContent == null && ext in setOf("zip", "7z", "gz")) {
            val singleMarker = File(folder, ".single.complete")
            val singleStamp = GameArchives.singleStageCacheStamp(stamp, assignedId, entry.name)
            val singleContent = File(folder, "content")
            val saved = readSingleStageCacheRecord(singleMarker, singleContent, singleStamp)
                ?.takeIf { GameSystems.forPreparedFile(it, preparedPath(it), assignedId) != null }
            // Do not re-copy already cached compressed archives or materialized single ROMs.
            val single = if (saved != null) saved else if (archiveCached) null else {
                if (!deleteGameCacheTree(folder) || !folder.mkdirs())
                    throw IOException("Cannot recreate game cache")
                val budget = cacheWriteBudget(folder, minOf(GameArchives.MAX_BYTES, CACHE_LIMIT_BYTES), 1L)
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
            val maximum = if (descriptor)
                minOf(CACHE_LIMIT_BYTES, GameDiscCompanionTraversal.MAX_DESCRIPTOR_BYTES.toLong()) else CACHE_LIMIT_BYTES
            val mainBudget = cacheWriteBudget(folder, maximum, entry.size.coerceAtLeast(1L))
            copy(source, path, entry.size, main, onProgress, mainBudget)
            if (descriptor) {
                val sourceEntries = copyDiscCompanions(source, path, entry, main, folder, doomPlaylist)
                if (doomPlaylist) requireDoomPlaylist(main)
                val publishContext = currentCoroutineContext()
                writeRemoteDiscCacheManifest(marker, main, companionStamp, sourceEntries, rootReferences) {
                    publishContext.ensureActive()
                }
            } else publishCopiedGameCache(marker, main, stamp)
        }
        folder.setLastModified(System.currentTimeMillis())
        trim(keep = folder)
        val playable = if (archiveContent == null && GameSystems.extension(main.name) in GameSystems.archiveExtensions)
            unpack(main, folder, assignedId, entry.path) else main
        trim(keep = folder)
        val system = archiveContent ?: GameSystems.forPreparedFile(playable, preparedPath(playable), assignedId)
            ?: throw UnknownGameException(entry.name)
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
        val plan = collectEngineContent(entry, system.id, CACHE_LIMIT_BYTES) { remote, limit ->
            access.list(source, remote, limit) { true }
        }
        val assets = plan.assets
        val selected = plan.selected
        val total = plan.totalBytes
        val folder = gameFolder(key)
        val marker = File(folder, ".engine.complete")
        val snapshot = EngineCacheSnapshot(assets.map { (name, asset) ->
            EngineCacheAsset(name, asset.size, asset.modified)
        })
        val content = File(folder, "content")
        val valid = snapshot.matches(marker, content)
        // Engine-relative names only (baseq3/pak1.pk3), never the source's own folders: enough to
        // see a missing pak0 or a pack in the wrong data directory in an exported log.
        DiagnosticLog.info("games", "Game engine staging system=${system.id} files=${assets.size} bytes=$total cached=$valid" +
            " launch=$selected packs=${enginePackSummary(assets.keys)}")
        if (!valid) {
            if (!deleteGameCacheTree(folder) || !content.mkdirs())
                throw IOException("Cannot recreate engine cache")
            if (total <= 0) throw IOException("Invalid engine data size")
            cacheWriteBudget(folder, CACHE_LIMIT_BYTES, total)
            var copied = 0L
            val outputPaths = GameArchivePaths(content)
            for ((name, asset) in assets) {
                currentCoroutineContext().ensureActive()
                val target = outputPaths.file(name)
                val budget = cacheWriteBudget(folder, CACHE_LIMIT_BYTES - copied, asset.size)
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
        DiagnosticLog.info("games", "Game engine working copy ready system=${system.id} files=${assets.size}")
        return scummvmLaunchFile(system.id, File(content, selected))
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
    private suspend fun copyDiscCompanions(source: FileSource, path: String, entry: FileEntry, main: File,
                                           folder: File, doomPlaylist: Boolean = false): List<Pair<String, FileEntry>> {
        require(GameSystems.extension(main.name) in setOf("cue", "gdi", "m3u"))
        val traversal = GameDiscCompanionTraversal()
        val staged = mutableListOf(Triple(path, entry, main))
        val scanContext = currentCoroutineContext()
        var used = gameCacheTreeBytes(folder) { scanContext.ensureActive() }
        suspend fun walk(relative: String, depth: Int) {
            currentCoroutineContext().ensureActive()
            if (!traversal.begin(relative, depth)) return
            val target = File(folder, relative)
            if (depth > 0) {
                val childPath = discSourceRequestPath(path, relative)
                val child = access.stat(source, childPath)
                if (child.directory || target.exists()) throw IOException("Invalid disc companion: $relative")
                if (GameSystems.extension(relative) in setOf("cue", "gdi", "m3u") &&
                    child.size > GameDiscCompanionTraversal.MAX_DESCRIPTOR_BYTES)
                    throw IOException("Disc descriptor is too large: $relative")
                target.parentFile?.mkdirs()
                val maximum = (CACHE_LIMIT_BYTES - used).let {
                    if (GameSystems.extension(relative) in setOf("cue", "gdi", "m3u"))
                        minOf(it, GameDiscCompanionTraversal.MAX_DESCRIPTOR_BYTES.toLong()) else it
                }
                val budget = cacheWriteBudget(folder, maximum, child.size.coerceAtLeast(1L))
                copy(source, childPath, child.size, target, {}, budget)
                used += target.length()
                staged += Triple(childPath, child, target)
            }
            val references = if (doomPlaylist && depth == 0) doomPlaylistReferences(target)
                else discCompanionNames(target)
            for (reference in references)
                walk(discCompanionPath(relative, reference), depth + 1)
            traversal.finish(relative)
        }
        walk(main.name, 0)
        // A later track transfer may outlast a change to an earlier descriptor or track.
        // Re-stat the entire bounded graph before allowing the completion marker.
        for ((requestPath, expected, target) in staged) {
            currentCoroutineContext().ensureActive()
            val actual = access.stat(source, requestPath)
            currentCoroutineContext().ensureActive()
            requireDiscSourceSnapshot(expected, actual, target.length())
        }
        currentCoroutineContext().ensureActive()
        return staged.map { (_, expected, target) ->
            target.relativeTo(folder).invariantSeparatorsPath to expected
        }
    }

    private fun discSourceRequestPath(path: String, relative: String): String =
        FilePaths.relative(listOf(path.substringBeforeLast('/', ""), relative)
            .filter(String::isNotEmpty).joinToString("/"))

    /**
     * Unpacks [archive] completely into "content" next to it (once per archive version; a disc needs
     * its tracks too) and returns the file to start: playlist, cue sheet, disc image or cartridge.
     */
    private suspend fun unpack(archive: File, folder: File, systemId: String?, originalPath: String): File = runInterruptible {
        val content = File(folder, "content")
        val done = File(folder, ".unpacked")
        val extractionStamp = GameArchives.fullExtractionCacheStamp(archive.length(), archive.name)
        val recorded = readGameCacheManifest(done, content, extractionStamp, GameArchives.MAX_EXTRACT_ENTRIES)
        fun normalize(extracted: List<File>): List<File> {
            val candidate = GameArchives.choose(extracted, systemId, originalPath) { it.relativeTo(content).invariantSeparatorsPath }
            val chosenSystem = candidate?.takeIf { GameSystems.extension(it.name) in setOf("pak", "pk3", "pk4") }?.let {
                GameSystems.forPreparedFile(it, GameArchives.preparedSourcePath(originalPath, content, it), systemId)
            }
            return if (candidate != null && chosenSystem != null)
                normalizeQuakeArchiveLayout(content, extracted, candidate, chosenSystem.id) else extracted
        }
        val files = if (recorded != null) {
            val normalized = normalize(recorded)
            if (normalized != recorded) writeGameCacheManifest(done, content, extractionStamp, normalized, GameArchives.MAX_EXTRACT_ENTRIES)
            normalized
        } else {
            // A failed refresh must never leave the old completion marker next to new files.
            if (done.exists() && !done.delete()) throw IOException("Cannot invalidate extracted game")
            if (!deleteGameCacheTree(content)) throw IOException("Cannot clear extracted game")
            val checkActive = {
                if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException("Game extraction interrupted")
            }
            val used = gameCacheTreeBytes(folder, checkActive)
            val budget = cacheWriteBudget(folder, minOf(GameArchives.MAX_BYTES, CACHE_LIMIT_BYTES - used), 1L, checkActive)
            try {
                val extracted = GameArchives.extract(archive, content, budget)
                val normalized = normalize(extracted)
                writeGameCacheManifest(done, content, extractionStamp, normalized, GameArchives.MAX_EXTRACT_ENTRIES)
                normalized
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
            val budget = cacheWriteBudget(folder, CACHE_LIMIT_BYTES, expectedBytes.coerceAtLeast(1L))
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
        val playable = if (GameSystems.extension(main.name) in GameSystems.archiveExtensions &&
            GameSystems.archiveContentSystem(main.name, name, systemId) == null) unpack(main, folder, systemId, name) else main
        if (!cachedCompanionsComplete(playable)) throw IOException("Incomplete or unsafe cached RomM game")
        if (GameSystems.extension(playable.name) == "m3u" &&
            GameSystems.forPreparedFile(playable, name, systemId)?.id == "doom") requireDoomPlaylist(playable)
        trim(keep = folder)
        playable
    }

    /** Bytes the copied games take up; filesystem scans must not block the UI dispatcher. */
    suspend fun cacheBytes(): Long = withContext(Dispatchers.IO) {
        cacheMutex.withLock {
            val scanContext = currentCoroutineContext()
            gameCacheTreeBytes(cache) { scanContext.ensureActive() }
        }
    }

    /** Removes unreserved copies; saves, states and active content stay. */
    suspend fun clearCache() = withContext(Dispatchers.IO) {
        cacheMutex.withLock {
            val clearContext = currentCoroutineContext()
            clearGameCacheTree(cache, cacheReservations.protectedKeys()) { clearContext.ensureActive() }
        }
    }

    /** Keeps the cache below [CACHE_LIMIT_BYTES], oldest games first when possible. */
    private suspend fun trim(keep: File) {
        val trimContext = currentCoroutineContext()
        trimGameCacheTree(cache, keep, CACHE_LIMIT_BYTES, cacheReservations.protectedKeys()) { trimContext.ensureActive() }
    }

    private suspend fun cacheWriteBudget(keep: File, maximum: Long, required: Long): Long {
        val copyContext = currentCoroutineContext()
        return cacheWriteBudget(keep, maximum, required) { copyContext.ensureActive() }
    }

    /** Called under cacheMutex, including the blocking archive extraction worker. */
    private fun cacheWriteBudget(keep: File, maximum: Long, required: Long, checkActive: () -> Unit): Long {
        return gameCacheWriteBudget(cache, keep, maximum, required, cacheReservations.protectedKeys(),
            reserveBytes = CACHE_RESERVE_BYTES,
            availableBytes = { StatFs(cache.absolutePath).availableBytes },
            checkActive = checkActive)
    }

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
        "quake2" -> when (name) {
            "baseq2", "quake2", "quake 2", "quake ii" -> "baseq2"
            // Mission packs: each has its own vitaQuake II core and needs baseq2 beside it.
            "rogue", "xatrix", "zaero" -> name
            else -> null
        }
        "quake3" -> when (name) {
            "baseq3", "quake3", "quake 3", "quake iii", "quake iii arena", "quake 3 arena", "quake3 arena" -> "baseq3"
            // Team Arena needs baseq3 beside it; vitaQuake 3 recognizes it by this folder name.
            "missionpack" -> name
            else -> null
        }
        "doom3" -> when (name) {
            "base", "doom3", "doom 3" -> "base"
            "d3xp" -> name
            else -> null
        }
        // OpenLara opens its title level from DATA/ (data/) below the game folder, which is staged whole.
        "tombraider" -> if (name == "data") "" else null
        "doom", "wolf3d", "cavestory", "scummvm", "cannonball", "flashback" -> ""
        else -> null
    }
}

/** Folders of a Tomb Raider game folder that OpenLara reads besides the levels in DATA/. */
private val tombRaiderDirectories = setOf("data", "audio", "fmv", "cuts", "pix", "music")
private val quakeAssetDirectories = setOf("maps", "sound", "music", "progs", "models", "players", "pics",
    "textures", "gfx", "env", "video", "cinematics", "scripts", "sprites", "particles",
    "shaders", "locs", "demos")

/** Data directories and their pack files, e.g. "baseq3[pak1-pak8]", bounded for the log. */
internal fun enginePackSummary(paths: Collection<String>): String {
    val packs = paths.mapNotNull { path ->
        val directory = path.substringBeforeLast('/', "")
        val name = path.substringAfterLast('/')
        val extension = GameSystems.extension(name)
        if (extension !in setOf("pak", "pk3", "pk4") || '/' in directory) null
        else directory to name.substringBeforeLast('.')
    }
    if (packs.isEmpty()) return "none"
    return packs.groupBy({ it.first }, { it.second }).entries.sortedBy { it.key }.joinToString(",") { (directory, names) ->
        val sorted = names.sorted()
        val shown = if (sorted.size > 12) sorted.take(12) + "+${sorted.size - 12}" else sorted
        directory.ifEmpty { "." } + "[" + shown.joinToString(" ") + "]"
    }
}

internal fun engineContentDirectoryAllowed(systemId: String, name: String, depth: Int = 0): Boolean {
    val lower = name.lowercase(java.util.Locale.ROOT)
    return when (systemId) {
        "doom" -> lower == "music"
        // collect() reaches deeper levels only through an approved root directory.
        // Names are path-validated before this check; file types and global limits still apply.
        "quake", "quake2", "quake3" -> depth > 0 || (depth == 0 && lower in quakeAssetDirectories)
        "doom3" -> depth > 0 || lower in quakeAssetDirectories || lower in setOf(
            "materials", "guis", "def", "lights", "skins", "fonts", "strings", "efxs", "sound", "dds")
        "tombraider" -> depth > 0 || lower in tombRaiderDirectories
        // The Flashback data folder is the game: its subfolders belong to it.
        "flashback" -> !lower.startsWith(".")
        // Cave Story keeps its stages, NPC sheets and scripts below data/.
        "cavestory" -> depth > 0 || lower == "data"
        // A ScummVM game folder is the game: every subfolder belongs to it.
        "scummvm" -> !lower.startsWith(".")
        else -> false
    }
}
internal fun engineContentFileAllowed(systemId: String, name: String): Boolean {
    val extension = GameSystems.extension(name)
    return if (systemId == "doom") extension in setOf("wad", "iwad", "pwad", "pk3", "ipk3",
        "deh", "bex", "mp3", "ogg", "flac", "wav", "mid")
    // ScummVM detects games by their files, whatever their names (executables included).
    else if (systemId == "scummvm" || systemId == "flashback") !name.startsWith(".")
    // OutRun's ROM chips (Sega's epr-/mpr-/opr- dumps); Cannonball matches them by checksum.
    else if (systemId == "cannonball") name.lowercase(java.util.Locale.ROOT).let {
        it.startsWith("epr-") || it.startsWith("mpr-") || it.startsWith("opr-") }
    // Tomb Raider levels, sound banks, FMV, title pictures and soundtrack files.
    else if (systemId == "tombraider") extension in setOf("phd", "tr2", "tr4", "psx", "sat", "sfx", "dat",
        "wad", "ogg", "mp3", "wav", "flac", "rpl", "str", "xa", "pcx", "bmp", "png", "jpg", "tga", "raw", "txt")
    // The data files of the Wolfenstein 3D engine games, and ECWolf add-on archives.
    else if (systemId == "wolf3d") extension in setOf("wl1", "wl6", "sod", "sdm", "n3d", "pk3")
    // Cave Story resources; executables other than the selected Doukutsu.exe stay behind.
    else if (systemId == "cavestory") extension in setOf("pbm", "bmp", "png", "tsc", "pxm", "pxe",
        "pxa", "org", "dat", "tbl", "txt", "wav", "ogg")
    else if (systemId == "doom3") extension in setOf("pk4", "cfg", "map", "proc", "cm", "aas",
        "mtr", "gui", "script", "def", "sndshd", "skin", "prt", "fx", "pda", "email", "lang",
        "md5mesh", "md5anim", "lwo", "ase", "tga", "dds", "jpg", "png", "wav", "ogg", "roq", "dat")
    else if (systemId == "quake2" && name.equals("maps.lst", true)) true
    else extension in setOf("pak", "pk3", "bsp", "mdl", "md2", "md3", "spr", "sp2", "lmp",
        "wad", "wal", "pcx", "tga", "png", "jpg", "jpeg", "dds", "bmp", "wav", "ogg", "mp3",
        "flac", "mid", "cfg", "rc", "dat", "ent", "vis", "lit", "loc", "dem", "dm2", "cin",
        "roq", "shader", "txt")
}
internal const val SCUMMVM_AUTODETECT = ".ambient-scummvm-autodetect"

/**
 * A .scummvm file names the game to start. An empty one (or only blanks) asks ScummVM to detect
 * the game in its folder: the core does so when handed any other file of that folder, so the
 * staged folder gets an empty marker for it (not part of the cache manifest, like core files).
 */
internal fun scummvmLaunchFile(systemId: String, staged: File): File {
    if (systemId != "scummvm" || GameSystems.extension(staged.name) != "scummvm") return staged
    val length = staged.length()
    if (length > 512) return staged
    val text = staged.readBytes().toString(Charsets.UTF_8)
    if (text.isNotBlank()) return staged
    val marker = File(staged.parentFile ?: throw IOException("Missing ScummVM folder"), SCUMMVM_AUTODETECT)
    if (!marker.isFile && !marker.createNewFile() && !marker.isFile)
        throw IOException("Cannot prepare ScummVM detection")
    return marker
}

internal fun requireEngineContentSize(expected: Long, actual: Long) {
    if (expected < 0 || actual != expected) throw IOException("Engine content changed while copying; rescan the source")
}

internal fun requireEngineAssetUnchanged(expected: FileEntry, actual: FileEntry) {
    if (expected.directory || actual.directory || expected.size < 0 ||
        expected.sourceId != actual.sourceId || expected.path != actual.path ||
        expected.name != actual.name || expected.size != actual.size || expected.modified != actual.modified)
        throw IOException("Engine content changed while copying; rescan the source")
}
