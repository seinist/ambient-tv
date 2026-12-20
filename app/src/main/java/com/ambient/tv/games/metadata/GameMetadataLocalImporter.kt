package com.ambient.tv.games.metadata

import com.ambient.tv.data.files.FileAccess
import com.ambient.tv.data.files.FileEntry
import com.ambient.tv.data.files.FileStore
import com.ambient.tv.data.files.GameScanFileSession
import com.ambient.tv.data.files.withNfsScanCancellation
import com.ambient.tv.data.files.SeekableMedia
import com.ambient.tv.games.library.GameLibraryRepository
import com.ambient.tv.games.library.LibraryGame
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Network paths must match exactly. SAF may expose opaque IDs for a bare, unique ROM name. */
internal fun gameSidecarFilenameFallback(reference: String, localSaf: Boolean): String? {
    if (!localSaf) return null
    return gameSidecarRelativePath(reference)?.takeIf { '/' !in it }
}

/** A network path must be relative to the selected root; SAF can expose opaque document IDs. */
internal fun gameSidecarMediaPath(path: String, folderPath: String, filename: String, localSaf: Boolean): String? {
    val prefix = folderPath.trimEnd('/') + "/"
    val rawRelative = when {
        folderPath.isEmpty() -> path
        path.startsWith(prefix) -> path.removePrefix(prefix)
        else -> null
    }
    val relative = rawRelative?.let(::gameSidecarRelativePath)
    // Generated references come from actual filenames, unlike explicit XML references.
    // Normalizing a real name (e.g. trimming a leading space) can select a different ROM's art.
    val exact = relative?.takeIf { it == rawRelative && it.substringAfterLast('/') == filename }
    if (!localSaf || exact != null) return exact
    // SAF IDs can be opaque; the unique basename fallback must also preserve the actual name.
    return gameSidecarFilenameFallback(filename, localSaf = true)?.takeIf { it == filename }
}

internal fun gameSidecarMediaStem(relative: String): String {
    val name = relative.substringAfterLast('/')
    return relative.dropLast(name.length) + name.substringBeforeLast('.')
}

/**
 * Imports sidecars only during an explicit folder scan. One source lease and cached directory
 * listings are reused. Images are copied into app ownership; their originals are never changed.
 */
@Singleton
class GameMetadataLocalImporter @Inject constructor(
    private val library: GameLibraryRepository,
    private val files: FileStore,
    private val access: FileAccess,
) {
    suspend fun importFolder(folderId: String, systemId: String? = null, onProgress: () -> Unit = {}) {
        val folder = library.folders().firstOrNull { it.id == folderId } ?: return
        val source = files.gameSources().firstOrNull { it.id == folder.sourceId } ?: return
        val originToken = library.folderToken(folderId) ?: return
        // Do not pair an old folder snapshot with a token from a concurrent edit.
        if (library.folders().none { it == folder }) return
        val sourceCurrent = { files.gameSources().any { it.id == source.id && it.sameAccessIdentity(source) } }
        if (!sourceCurrent()) return
        withNfsScanCancellation(source.kind == "nfs") { nfsOwner ->
            access.gameScanSession(source, nfsOwner).use { session ->
                val resolver = MediaResolver(session, folder.path, folderId, originToken, source.id,
                    source.kind == "local") { sourceCurrent() && library.folderToken(folderId) == originToken }
                val roots = resolver.directory(folder.path)
                val xml = roots.values.singleOrNull { !it.directory && it.name.equals("gamelist.xml", true) }
                val mediaDirectories = roots.values.filter { it.directory && it.name.lowercase(Locale.ROOT) in
                    setOf("images", "covers", "screenshots", "media", "downloaded_media") }
                if (xml == null && mediaDirectories.isEmpty()) return@withNfsScanCancellation
                if (xml != null) {
                    session.open(xml.path).use { media ->
                        if (media.size > GameGamelistReader.MAX_BYTES || (xml.size > 0 && media.size != xml.size))
                            throw IOException("Game metadata XML exceeds budget or changed size")
                        GameGamelistReader.parse(sidecarInput(media)) { entry ->
                            currentCoroutineContext().ensureActive()
                            if (!resolver.sourceCurrent()) throw IOException("Metadata source or folder changed")
                            val relative = gameSidecarRelativePath(entry.path) ?: return@parse
                            val path = if (folder.path.isEmpty()) relative else folder.path.trimEnd('/') + "/" + relative
                            val game = library.folderGameByPath(folderId, path)
                                ?: gameSidecarFilenameFallback(relative, source.kind == "local")
                                    ?.let { library.folderGameByUniqueFilename(folderId, it) }
                                ?: return@parse
                            if (systemId != null && game.systemId != systemId) return@parse
                            if (!resolver.sourceCurrent()) return@parse
                            val ticket = library.metadataTicket(game.fileId, folderId, originToken) ?: return@parse
                            if (!resolver.sourceCurrent()) return@parse
                            if (!library.saveLocalMetadata(ticket, entry.metadata)) return@parse
                            importImage(game, GameArtworkKind.COVER, entry.cover, resolver)
                            importImage(game, GameArtworkKind.BACKDROP, entry.backdrop, resolver)
                            onProgress()
                        }
                    }
                }
                // ES-DE keeps media outside gamelist.xml. Support the conventional directories when
                // they are inside this explicitly configured folder; never walk a parent NAS folder.
                if (mediaDirectories.isNotEmpty()) {
                    var after: String? = null
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        if (!resolver.sourceCurrent()) break
                        val page = library.folderGames(folderId, after, 256, systemId)
                        if (page.isEmpty()) break
                        for (game in page) {
                            currentCoroutineContext().ensureActive()
                            if (!resolver.sourceCurrent()) return@withNfsScanCancellation
                            val relative = gameSidecarMediaPath(game.path, folder.path, game.filename,
                                source.kind == "local") ?: continue
                            // Opaque SAF IDs cannot identify the media subfolder. A duplicate
                            // basename must not attach one region's image to a different ROM.
                            if ('/' !in relative && source.kind == "local" &&
                                library.folderGameByUniqueFilename(folderId, game.filename)?.fileId != game.fileId) continue
                            val base = gameSidecarMediaStem(relative)
                            if (base.isBlank() || base.endsWith('/')) continue
                            for (kind in listOf(GameArtworkKind.COVER, GameArtworkKind.BACKDROP)) {
                                if (library.artworkPath(game.fileId, kind) != null) continue
                                val directory = if (kind == GameArtworkKind.COVER) "covers" else "screenshots"
                                val alternatives = buildList {
                                    for (ext in listOf("png", "jpg", "jpeg", "webp")) {
                                        add("$directory/$base.$ext")
                                        add("media/$directory/$base.$ext")
                                        add("downloaded_media/${game.systemId}/$directory/$base.$ext")
                                        if (kind == GameArtworkKind.COVER) add("images/$base-image.$ext")
                                    }
                                }
                                importImages(game, kind, alternatives, resolver)
                            }
                            onProgress()
                        }
                        after = page.last().fileId
                    }
                }
            }
        }
    }

    private suspend fun importImage(
        game: LibraryGame, kind: GameArtworkKind, reference: String?, resolver: MediaResolver,
    ): Boolean {
        return importImages(game, kind, listOfNotNull(reference), resolver)
    }

    private suspend fun importImages(
        game: LibraryGame, kind: GameArtworkKind, references: List<String>, resolver: MediaResolver,
    ): Boolean {
        if (references.isEmpty()) return false
        currentCoroutineContext().ensureActive()
        if (library.artworkPinned(game.fileId, kind)) return true
        for (reference in references) {
            currentCoroutineContext().ensureActive()
            val relative = gameSidecarRelativePath(reference) ?: continue
            val image = resolver.resolve(relative) ?: continue
            if (image.directory || image.size > GameArtworkFiles.MAX_IMAGE_BYTES) continue
            if (!resolver.sourceCurrent()) return false
            val ticket = library.metadataTicket(game.fileId, resolver.folderId, resolver.originToken) ?: return false
            if (stageImage(game, kind, image, resolver, ticket)) return true
        }
        return false
    }

    private suspend fun stageImage(
        game: LibraryGame, kind: GameArtworkKind, image: FileEntry, resolver: MediaResolver,
        ticket: GameMetadataTicket,
    ): Boolean {
        var staged: GameArtworkFile? = null
        return try {
            resolver.session.open(image.path).use { media ->
                if (media.size > GameArtworkFiles.MAX_IMAGE_BYTES || (image.size > 0 && media.size != image.size))
                    return false
                staged = library.artworkFiles.stage(sidecarInput(media))
            }
            // The source must close successfully before validated bytes become a visible image.
            currentCoroutineContext().ensureActive()
            if (!resolver.sourceCurrent()) return false
            library.setLocalArtwork(ticket, kind, requireNotNull(staged), game.title)
        } catch (error: CancellationException) { throw error }
        catch (error: IOException) {
            currentCoroutineContext().ensureActive()
            if (Thread.currentThread().isInterrupted) throw error
            false // One invalid picture does not discard the imported games.
        } finally { staged?.let(library.artworkFiles::discard) }
    }

    private class MediaResolver(val session: GameScanFileSession, private val root: String,
                                val folderId: String, val originToken: String,
                                private val sourceId: String, private val localSaf: Boolean,
                                val sourceCurrent: () -> Boolean) {
        private val directories = GameSidecarListingCache<FileEntry>()
        suspend fun directory(path: String): Map<String, FileEntry> {
            val context = currentCoroutineContext()
            context.ensureActive()
            if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
            directories[path]?.let { return it }
            if (!sourceCurrent()) throw IOException("Metadata source or folder changed")
            val listing = session.list(path, 20_000) { entry ->
                entry.directory || entry.name.equals("gamelist.xml", true) ||
                    entry.name.substringAfterLast('.').lowercase(Locale.ROOT) in setOf("png", "jpg", "jpeg", "webp")
            }
            context.ensureActive()
            if (!sourceCurrent()) throw IOException("Metadata source or folder changed")
            if (listing.more || listing.entries.size > 20_000)
                throw IOException("The metadata media directory contains too many entries")
            return validatedGameSidecarEntries(listing.entries, sourceId, path, localSaf) {
                context.ensureActive()
                if (Thread.currentThread().isInterrupted) throw java.io.InterruptedIOException()
            }.also {
                context.ensureActive()
                if (!sourceCurrent()) throw IOException("Metadata source or folder changed")
                directories.put(path, it)
            }
        }
        suspend fun resolve(relative: String): FileEntry? {
            val parts = gameSidecarRelativePath(relative)?.split('/') ?: return null
            return resolveGameSidecarEntry(root, parts, ::directory)
        }
    }
}

/** Curated local values replace automatic fields while preserving explicit user locks. */
internal fun mergeLocalFields(previous: GameMetadata?, imported: GameMetadata): GameMetadata {
    val current = previous ?: GameMetadata(provider = "local")
    val incoming = imported.bounded()
    val fields = buildSet {
        if (incoming.title.isNotBlank()) add("title")
        if (incoming.summary.isNotBlank()) add("summary")
        if (incoming.year != null) add("year")
        if (incoming.genres.isNotEmpty()) add("genres")
        if (incoming.developer.isNotBlank()) add("developer")
        if (incoming.publisher.isNotBlank()) add("publisher")
        if (incoming.players.isNotBlank()) add("players")
        if (incoming.region.isNotBlank()) add("region")
    }
    fun takes(field: String): Boolean = field in fields && field !in current.lockedFields
    // Copy the current row, not the incoming sidecar. Unrelated identity/artwork/language
    // fields (including any future additions) must not be reset by a partial local import.
    return current.copy(
        title = if (takes("title")) incoming.title else current.title,
        summary = if (takes("summary")) incoming.summary else current.summary,
        year = if (takes("year")) incoming.year else current.year,
        genres = if (takes("genres")) incoming.genres else current.genres,
        developer = if (takes("developer")) incoming.developer else current.developer,
        publisher = if (takes("publisher")) incoming.publisher else current.publisher,
        players = if (takes("players")) incoming.players else current.players,
        region = if (takes("region")) incoming.region else current.region,
        provider = if (current.matchLocked) current.provider else current.provider.ifBlank { "local" },
        canonicalTitle = if (current.matchLocked || current.providerGameId.isNotBlank()) current.canonicalTitle
            else current.canonicalTitle.ifBlank { incoming.canonicalTitle },
        lockedFields = current.lockedFields + fields, updatedAt = System.currentTimeMillis(),
    ).bounded()
}

private suspend fun sidecarInput(media: SeekableMedia): InputStream {
    val context = currentCoroutineContext()
    return GameSidecarInput(media.size, { context.ensureActive() }) { position, buffer, count ->
        media.read(position, buffer, count)
    }
}
