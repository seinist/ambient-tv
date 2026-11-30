package com.ambient.tv.games

import android.content.Context
import android.os.StatFs
import com.ambient.tv.data.files.FileAccess
import com.ambient.tv.data.files.FileEntry
import com.ambient.tv.data.files.FileKeys
import com.ambient.tv.data.files.FilePaths
import com.ambient.tv.data.files.FileSource
import com.ambient.tv.data.files.FileStore
import com.ambient.tv.data.files.SeekableMedia
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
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
) {
    val direct: Boolean get() = directContent != null
    fun close() { directContent?.close() }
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
    private val cache: File get() = File(context.cacheDir, "games/roms")

    suspend fun prepare(fileId: String, onProgress: (Float?) -> Unit, forceCache: Boolean = false, systemOverride: String? = null, coreOverride: String? = null): PreparedGame = withContext(Dispatchers.IO) {
        // A RomM game is downloaded from its server into the same cache (see materialize).
        if (com.ambient.tv.romm.RommKeys.owns(fileId)) return@withContext remoteGames.get().prepare(fileId, onProgress, this@GameRomPreparer)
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
        if (sourceSystem?.directoryContent == true && ext !in GameSystems.archiveExtensions) {
            val playable = prepareEngineDirectory(source, entry, sourceSystem, key, onProgress)
            return@withContext PreparedGame(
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
                    val tracks = gdiFiles(access.readText(source, path, 256 * 1024))
                    if (tracks.isEmpty() || tracks.size > MAX_DIRECT_GDI_TRACKS ||
                        tracks.size != tracks.distinct().size) {
                        throw IOException("Unsupported or oversized multi-track GDI descriptor")
                    }
                    listOf(entry.name) + tracks
                } else listOf(entry.name)
                val parent = path.substringBeforeLast('/', "")
                names.forEach { name ->
                    // Preserve exactly the names the core will request; no path traversal or
                    // silent filename rewrites inside a game's descriptor.
                    if (name != safeName(name) || name == "." || name == ".." ||
                        '/' in name || '\\' in name) {
                        throw IOException("GDI track path is not a simple filename: $name")
                    }
                    val child = if (name == entry.name) path else FilePaths.child(parent, name)
                    parts += directAccess.open(source, child, "/ambient-games/$key/$name")
                }
                if (parts.size == 1) parts.single() else GameDirectContent(
                    parts.flatMap { it.virtualFiles }, parts.sumOf { it.bytes },
                )
            } catch (error: Exception) {
                parts.forEach(GameDirectContent::close)
                throw GameDirectUnavailableException("Direct ROM access unavailable; choose a local cache fallback", error)
            }
            return@withContext PreparedGame(
                fileId = fileId,
                title = entry.name.substringBeforeLast('.'),
                file = File(virtualPath), system = sourceSystem, saveKey = key,
                sourceName = source.name, entry = entry, directContent = mounted,
            )
        }

        val folder = File(cache, key)
        fun preparedPath(file: File): String = if (ext in GameSystems.archiveExtensions)
            GameArchives.preparedSourcePath(entry.path, File(folder, "content"), file) else entry.path
        val marker = File(folder, ".complete")
        val stamp = "${entry.size}:${entry.modified}"
        val main = File(folder, safeName(entry.name))
        val archiveCached = marker.isFile && marker.readText() == stamp &&
            main.isFile && cachedCompanionsComplete(main)
        if (ext in setOf("zip", "7z", "gz")) {
            val singleMarker = File(folder, ".single.complete")
            val singleStamp = GameArchives.singleStageCacheStamp(stamp, assignedId)
            val saved = runCatching {
                singleMarker.readLines().takeIf { it.size == 3 && it[0] == singleStamp }
                    ?.let { lines ->
                        val relative = safeRelativePath(lines[1]) ?: return@let null
                        File(folder, relative).takeIf { it.isFile && it.length().toString() == lines[2] &&
                            GameSystems.forPreparedFile(it, preparedPath(it), assignedId) != null }
                    }
            }.getOrNull()
            // Do not re-copy already cached compressed archives or materialized single ROMs.
            val single = if (saved != null) saved else if (archiveCached) null else {
                folder.deleteRecursively()
                folder.mkdirs()
                val free = StatFs(context.cacheDir.absolutePath).availableBytes - CACHE_RESERVE_BYTES
                val budget = minOf(GameArchives.MAX_BYTES, CACHE_LIMIT_BYTES, free)
                if (budget <= 0) throw IOException("Insufficient cache space for ROM extraction")
                val staged = access.open(source, path).use { media ->
                    GameArchives.stageSingle(entry.name, media, File(folder, "content"),
                        budget, systemId = assignedId, originalPath = entry.path, onProgress = onProgress)
                }
                if (staged != null) {
                    singleMarker.writeText(
                        "$singleStamp\n${staged.relativeTo(folder).invariantSeparatorsPath}\n${staged.length()}"
                    )
                }
                staged
            }
            if (single != null) {
                folder.setLastModified(System.currentTimeMillis())
                trim(keep = folder)
                val chosen = GameSystems.forPreparedFile(single, preparedPath(single), assignedId)
                    ?: throw UnknownGameException(entry.name)
                return@withContext PreparedGame(fileId = fileId,
                    title = entry.name.substringBeforeLast('.'), file = single, system = chosen,
                    saveKey = key, sourceName = source.name, entry = entry)
            }
        }
        if (!archiveCached) {
            folder.deleteRecursively()
            folder.mkdirs()
            // A manual fallback is never allowed to exhaust the device or silently evict saves.
            if (entry.size > CACHE_LIMIT_BYTES) {
                throw IOException("ROM exceeds the 4 GiB cache limit; direct access is required")
            }
            val free = StatFs(context.cacheDir.absolutePath).availableBytes
            val copyBudget = minOf(CACHE_LIMIT_BYTES, free - CACHE_RESERVE_BYTES)
            if (copyBudget <= 0 || entry.size > copyBudget) {
                throw IOException("Insufficient free space for a local game copy")
            }
            copy(source, path, entry.size, main, onProgress, copyBudget)
            when (GameSystems.extension(entry.name)) {
                "cue" -> copyReferenced(source, path, cueFiles(main.readText()), folder)
                "gdi" -> copyReferenced(source, path, gdiFiles(main.readText()), folder)
                "m3u" -> {
                    val discs = m3uFiles(main.readText())
                    copyReferenced(source, path, discs, folder)
                    discs.filter { GameSystems.extension(it) == "cue" }.forEach { disc ->
                        val relative = safeRelativePath(disc)
                            ?: throw IOException("Unsafe disc playlist entry: $disc")
                        val localCue = File(folder, relative)
                        if (!localCue.isFile) throw IOException("Missing playlist entry: $disc")
                        val descriptorPath = FilePaths.relative(listOf(path.substringBeforeLast('/', ""), relative).filter(String::isNotEmpty).joinToString("/"))
                        copyReferenced(
                            source, descriptorPath, cueFiles(localCue.readText()), folder,
                            relative.substringBeforeLast('/', ""),
                        )
                    }
                }
            }
            marker.writeText(stamp)
        }
        folder.setLastModified(System.currentTimeMillis())
        trim(keep = folder)
        val playable = if (GameSystems.extension(main.name) in GameSystems.archiveExtensions) unpack(main, folder, assignedId, entry.path) else main
        trim(keep = folder)
        val system = GameSystems.forPreparedFile(playable, preparedPath(playable), assignedId)
            ?: throw UnknownGameException(entry.name)
        PreparedGame(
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
            if (depth > 8) throw IOException("Engine content directory is too deeply nested")
            val listing = access.list(source, remote, 4096) { true }
            if (listing.more) throw IOException("Engine content directory has too many entries")
            for (child in listing.entries) {
                if (++visited > 4096) throw IOException("Engine content has too many entries")
                val name = safeRelativePath(child.name)
                    ?.takeIf { it == child.name && '/' !in it }
                    ?: throw IOException("Unsafe engine content path")
                val dest = if (relative.isEmpty()) name else "$relative/$name"
                val extension = GameSystems.extension(name)
                if (child.directory) {
                    if (engineContentDirectoryAllowed(system.id, name))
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
        val folder = File(cache, key)
        val marker = File(folder, ".engine.complete")
        val stamp = assets.toSortedMap().entries.joinToString("\n") { (name, asset) ->
            "$name\t${asset.size}\t${asset.modified}"
        }
        val content = File(folder, "content")
        val valid = marker.isFile && marker.readText() == stamp && assets.all { (name, asset) ->
            File(content, name).let { it.isFile && it.length() == asset.size }
        }
        if (!valid) {
            folder.deleteRecursively()
            content.mkdirs()
            val free = StatFs(context.cacheDir.absolutePath).availableBytes - CACHE_RESERVE_BYTES
            if (total <= 0 || total > free) throw IOException("Insufficient cache space for engine data")
            var copied = 0L
            for ((name, asset) in assets) {
                val target = File(content, name)
                target.parentFile?.mkdirs()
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
            marker.writeText(stamp)
        }
        folder.setLastModified(System.currentTimeMillis())
        trim(keep = folder)
        return File(content, selected)
    }

    private suspend fun copy(source: FileSource, path: String, size: Long, target: File,
                             onProgress: (Float?) -> Unit, maxBytes: Long = CACHE_LIMIT_BYTES,
                             exactSize: Boolean = false) {
        try {
            access.open(source, path).use { media ->
                if (exactSize && media.size >= 0) requireEngineContentSize(size, media.size)
                val total = media.size.takeIf { it > 0 } ?: size
                target.outputStream().buffered(256 * 1024).use { out ->
                    val buffer = ByteArray(1024 * 1024)
                    var position = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val count = media.read(position, buffer, buffer.size)
                        if (count <= 0) break
                        if (count.toLong() > maxBytes - position) {
                            throw IOException("ROM copy exceeds available storage or cache budget")
                        }
                        out.write(buffer, 0, count)
                        position += count
                        onProgress(if (total > 0) (position.toFloat() / total).coerceIn(0f, 1f) else null)
                    }
                    if (exactSize) requireEngineContentSize(size, position)
                    else if (total > 0 && position < total) throw IOException("Incomplete ROM copy: $path")
                }
            }
        } catch (error: Exception) {
            target.delete()
            throw error
        }
    }

    /**
     * Copy every named disc sidecar and keep relative subdirectories. Missing, unsafe or
     * colliding files are errors, not silent partially playable CUE/GDI/M3U games.
     */
    private suspend fun copyReferenced(
        source: FileSource, path: String, names: List<String>, folder: File,
        relativeBase: String = "",
    ) {
        val parent = path.substringBeforeLast('/', "")
        val seen = HashMap<String, String>()
        names.forEach { name ->
            val relative = safeRelativePath(name)
                ?: throw IOException("Unsafe disc companion path: $name")
            val targetRelative = if (relativeBase.isEmpty()) relative else "$relativeBase/$relative"
            val key = targetRelative.lowercase(java.util.Locale.ROOT)
            val previous = seen.putIfAbsent(key, targetRelative)
            if (previous != null) {
                if (previous != targetRelative) throw IOException("Colliding disc companion: $name")
                return@forEach // CUE files may repeat the same FILE for several tracks.
            }
            val target = File(folder, targetRelative)
            val childPath = FilePaths.relative(listOf(parent, relative).filter(String::isNotEmpty).joinToString("/"))
            val child: FileEntry = access.stat(source, childPath)
            if (target.isFile && target.length() == child.size && child.size > 0) return@forEach
            target.parentFile?.mkdirs()
            val used = folder.walkTopDown().filter { it.isFile }.sumOf { it.length() }
            val free = StatFs(context.cacheDir.absolutePath).availableBytes - CACHE_RESERVE_BYTES
            val budget = minOf(CACHE_LIMIT_BYTES - used, free)
            if (budget <= 0 || child.size > budget) throw IOException("Insufficient cache for disc track $name")
            copy(source, childPath, child.size, target, {}, budget)
        }
    }

    /**
     * Unpacks [archive] completely into "content" next to it (once per archive version; a disc needs
     * its tracks too) and returns the file to start: playlist, cue sheet, disc image or cartridge.
     */
    private fun unpack(archive: File, folder: File, systemId: String?, originalPath: String): File {
        val content = File(folder, "content")
        val done = File(folder, ".unpacked")
        val extractionStamp = GameArchives.fullExtractionCacheStamp(archive.length())
        val recorded = runCatching { done.readLines() }.getOrNull()
        val files = if (content.isDirectory && recorded != null && recorded.firstOrNull() == extractionStamp &&
            recorded.size > 1 && recorded.drop(1).all { line ->
                val parts = line.split('\t', limit = 2)
                parts.size == 2 && safeRelativePath(parts[0]) == parts[0] &&
                    File(content, parts[0]).let { it.isFile && it.length().toString() == parts[1] }
            }
        ) {
            recorded.drop(1).map { line -> File(content, line.substringBefore('\t')) }
        } else {
            // A failed refresh must never leave the old completion marker next to new files.
            if (done.exists() && !done.delete()) throw IOException("Cannot invalidate extracted game")
            if (!content.deleteRecursively()) throw IOException("Cannot clear extracted game")
            val used = folder.walkTopDown().filter { it.isFile }.sumOf { it.length() }
            val free = StatFs(context.cacheDir.absolutePath).availableBytes - CACHE_RESERVE_BYTES
            val budget = minOf(GameArchives.MAX_BYTES, CACHE_LIMIT_BYTES - used, free)
            if (budget <= 0) throw IOException("Insufficient cache space for extracted game")
            try {
                GameArchives.extract(archive, content, budget).also { extracted ->
                    done.writeText(
                        (listOf(extractionStamp) +
                            extracted.map { file -> "${file.relativeTo(content).invariantSeparatorsPath}\t${file.length()}" }
                        ).joinToString("\n")
                    )
                }
            } catch (failure: Exception) {
                done.delete()
                content.deleteRecursively()
                throw failure
            }
        }
        return GameArchives.choose(files, systemId, originalPath) { it.relativeTo(content).invariantSeparatorsPath }
            ?: throw UnknownGameException(archive.name)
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
        val folder = File(cache, sha1(fileId))
        val marker = File(folder, ".complete")
        // The marker records the file's name too: offline, the server's details may name it differently.
        val recorded = runCatching { marker.readLines() }.getOrNull()
            ?.takeIf { it.size == 2 && (it[0] == stamp || acceptCached) }
            ?.let { lines -> safeRelativePath(lines[1])?.takeIf { '/' !in it }?.let { File(folder, it) } }
            ?.takeIf { it.isFile && it.length() > 0 }
        val main = recorded ?: File(folder, safeName(name))
        if (recorded == null) {
            folder.deleteRecursively()
            folder.mkdirs()
            if (expectedBytes > CACHE_LIMIT_BYTES) throw IOException("Game exceeds the 4 GiB cache limit")
            val free = StatFs(context.cacheDir.absolutePath).availableBytes - CACHE_RESERVE_BYTES
            val budget = minOf(CACHE_LIMIT_BYTES, free)
            if (budget <= 0 || expectedBytes > budget) throw IOException("Insufficient free space for the game")
            val partial = File(folder, main.name + ".partial")
            try {
                fetch(partial, budget, onProgress)
                if (!partial.renameTo(main)) throw IOException("Cannot store ${main.name}")
            } finally { partial.delete() }
            marker.writeText("$stamp\n${main.name}")
        }
        folder.setLastModified(System.currentTimeMillis())
        trim(keep = folder)
        val playable = if (GameSystems.extension(main.name) in GameSystems.archiveExtensions) unpack(main, folder, systemId, name) else main
        trim(keep = folder)
        playable
    }

    /** Bytes the copied games take up. */
    fun cacheBytes(): Long = cache.walkBottomUp().filter { it.isFile }.sumOf { it.length() }

    /** Removes all copied games; saves and states stay. */
    fun clearCache() { cache.deleteRecursively() }

        /** Keeps the cache below [CACHE_LIMIT_BYTES], oldest games first. */
    private fun trim(keep: File) {
        val folders = cache.listFiles()?.filter { it.isDirectory } ?: return
        var total = folders.sumOf { folder -> folder.walkBottomUp().filter { it.isFile }.sumOf { it.length() } }
        folders.filter { it != keep }.sortedBy { it.lastModified() }.forEach { folder ->
            if (total <= CACHE_LIMIT_BYTES) return
            val size = folder.walkBottomUp().filter { it.isFile }.sumOf { it.length() }
            folder.deleteRecursively()
            total -= size
        }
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
        internal fun cachedCompanionsComplete(main: File): Boolean {
            val visited = HashSet<String>()
            val active = HashSet<String>()
            fun check(descriptor: File): Boolean {
                if (!descriptor.isFile) return false
                val path = descriptor.canonicalPath
                if (path in active || visited.size > 128) return false
                if (path in visited) return true
                active.add(path)
                val names = when (GameSystems.extension(descriptor.name)) {
                    "cue" -> cueFiles(descriptor.readText())
                    "gdi" -> gdiFiles(descriptor.readText())
                    "m3u" -> m3uFiles(descriptor.readText())
                    else -> return descriptor.length() > 0
                }
                if (names.isEmpty()) return false
                val complete = names.all { name ->
                    val relative = safeRelativePath(name) ?: return@all false
                    val child = File(descriptor.parentFile, relative)
                    if (!child.isFile || child.length() <= 0) return@all false
                    when (GameSystems.extension(child.name)) {
                        "cue", "gdi", "m3u" -> check(child)
                        else -> true
                    }
                }
                active.remove(path)
                if (complete) visited.add(path)
                return complete
            }
            return runCatching { check(main) }.getOrDefault(false)
        }

        /** Reject traversal and absolute paths, but preserve safe nested disc tracks. */
        internal fun safeRelativePath(name: String): String? {
            val normalized = name.replace('\\', '/')
            if (normalized.isBlank() || normalized.startsWith('/') || ':' in normalized) return null
            val parts = normalized.split('/')
            if (parts.any { it.isBlank() || it == "." || it == ".." ||
                    it.startsWith(".") || safeName(it) != it }) return null
            return parts.joinToString("/")
        }

        internal fun safeName(name: String): String =
            name.substringAfterLast('/').substringAfterLast('\\').replace(Regex("[\\u0000-\\u001f:*?\"<>|]"), "_")
                .ifBlank { "game" }

        /** File names a CUE sheet refers to (`FILE "name.bin" BINARY`). */
        internal fun cueFiles(cue: String): List<String> = cue.lineSequence().mapNotNull { line ->
            val trimmed = line.trim()
            if (!trimmed.startsWith("FILE", ignoreCase = true)) return@mapNotNull null
            val rest = trimmed.substring(4).trim()
            if (rest.startsWith("\"")) rest.substring(1).substringBefore('"') else rest.substringBeforeLast(' ')
        }.filter { it.isNotBlank() }.toList()

        /** Dreamcast GDI: track number, LBA, type, sector size, filename, offset. */
        internal fun gdiFiles(gdi: String): List<String> =
            gdi.lineSequence().drop(1).mapNotNull { line ->
                Regex("""^\s*\d+\s+\d+\s+\d+\s+\d+\s+("[^"]+"|\S+)\s+\d+\s*$""")
                    .matchEntire(line.trim())?.groupValues?.get(1)?.trim('"')
            }.filter(String::isNotBlank).toList()

        /** Disc files an M3U playlist names (comments and blank lines skipped). */
        internal fun m3uFiles(m3u: String): List<String> =
            m3u.lineSequence().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.toList()
    }
}


/**
 * Do not bypass an authoritative disc/WAD signature due to a short or failed network read.
 * A genuine unrecognized signature may still use the existing explicit/folder assignment.
 */
internal fun readGameLaunchHeader(media: SeekableMedia, name: String, checkActive: () -> Unit = {}): ByteArray {
    val expected = minOf(media.size, 32L).toInt()
    val minimum = if (GameSystems.extension(name) == "iso") 32 else 4
    if (expected < minimum) throw IOException("Game classification header is truncated")
    val header = GameSystems.readClassificationHeader { offset, buffer, count ->
        checkActive()
        if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
        val remaining = expected.toLong() - offset
        if (remaining <= 0L) -1 else media.read(offset, buffer, minOf(count.toLong(), remaining).toInt())
    }
    checkActive()
    if (header == null || header.size != expected)
        throw IOException("Cannot read complete game classification header")
    return header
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
internal fun engineContentDirectoryAllowed(systemId: String, name: String): Boolean {
    val lower = name.lowercase(java.util.Locale.ROOT)
    return if (systemId == "doom") lower == "music"
    else lower in setOf("maps", "sound", "music", "progs", "models", "players", "pics",
        "textures", "gfx", "env", "video", "cinematics", "scripts", "sprites", "particles",
        "shaders", "locs", "demos")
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
