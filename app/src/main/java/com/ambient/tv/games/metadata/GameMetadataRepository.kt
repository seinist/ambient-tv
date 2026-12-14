package com.ambient.tv.games.metadata

import android.content.Context
import android.content.SharedPreferences
import android.graphics.BitmapFactory
import android.net.Uri
import com.ambient.tv.games.library.GameLibraryRepository
import com.ambient.tv.games.library.LibraryGame
import com.ambient.tv.data.local.RegularPrefs
import com.ambient.tv.data.browse.BrowseWorkBudget
import com.ambient.tv.data.browse.OptionalBrowseRevoked
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * Background enrichment and explicit edits share one lifecycle. Only explicit folder work or
 * refresh can request deferred ROM identification; browsing consumes SQLite and local artwork. Tickets reject late work after removal.
 */
@Singleton
class GameMetadataRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val library: GameLibraryRepository,
    private val providers: GameMetadataProviders,
    private val settings: GameMetadataSettings,
    private val localImport: GameMetadataLocalImporter,
    @RegularPrefs private val preferences: SharedPreferences,
) {
    private val gameLocks = Array(32) { Mutex() }
    private val previewLocks = Array(16) { Mutex() }
    private val downloadSlots = Semaphore(6)
    private val nameDatabaseLock = Mutex()
    private val jobsLock = Any()
    private val folderJobs = mutableMapOf<String, MutableMap<Job, Int>>()
    private val previewCache by lazy {
        GameArtworkPreviewCache(File(context.cacheDir, "game_metadata_previews"), GameArtworkFiles.MAX_IMAGE_BYTES)
    }
    private val incoming get() = File(context.cacheDir, "game_metadata_fetch")
    private val maintenanceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val reconcileRequests = Channel<Unit>(Channel.CONFLATED)
    private val geometryRequests = Channel<Unit>(Channel.CONFLATED)
    private val coverRecoveryStarted = java.util.concurrent.atomic.AtomicBoolean()
    private val landscapeRecoveryStarted = java.util.concurrent.atomic.AtomicBoolean()
    private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key in setOf("game_library_folders", "file_sources", "file_playback_scopes")) {
            reconcileRequests.trySend(Unit)
        }
    }

    init {
        preferences.registerOnSharedPreferenceChangeListener(preferenceListener)
        maintenanceScope.launch {
            reconcileRequests.receiveAsFlow().collect {
                try {
                    library.reconcile()
                    reconcilePreviews()
                    geometryRequests.trySend(Unit)
                }
                catch (error: java.util.concurrent.CancellationException) { throw error }
                catch (error: Exception) { timber.log.Timber.w(error, "Game metadata cleanup deferred") }
            }
        }
        // Migration is a disposable presentation optimisation, not a prerequisite for
        // source reconciliation or the first game card. Keep one independent worker.
        maintenanceScope.launch {
            for (ignored in geometryRequests) {
                while (true) {
                    BrowseWorkBudget.awaitIdleOr()
                    try {
                        BrowseWorkBudget.runWhileIdle { library.backfillCoverGeometry() }
                        break
                    } catch (_: OptionalBrowseRevoked) {
                        currentCoroutineContext().ensureActive()
                        // Committed batches are retained; resume the remaining rows.
                    } catch (cancelled: java.util.concurrent.CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        timber.log.Timber.w(error, "Game cover geometry migration deferred")
                        break
                    }
                }
            }
        }
        reconcileRequests.trySend(Unit)
        maintenanceScope.launch {
            settings.changes.map { it.artworkCacheMb }.distinctUntilChanged().collect {
                try { library.applyArtworkBudget() }
                catch (error: java.util.concurrent.CancellationException) { throw error }
                catch (error: Exception) { timber.log.Timber.w(error, "Game artwork budget update deferred") }
            }
        }
    }

    fun availableProviders(): List<String> = providers.availableProviders()

    /** Start only when Library or Home actually has game cards to display. */
    fun startCoverRecovery() {
        startCoverRecovery(SharedGameArtworkPriority)
        startLandscapeRecovery()
    }

    private data class MissingCover(val game: LibraryGame, val provider: String, val reference: String)

    internal fun startCoverRecovery(priority: GameArtworkPriority) {
        if (!coverRecoveryStarted.compareAndSet(false, true)) return
        maintenanceScope.launch {
            GameArtworkRecovery(
                priority = priority,
                changes = merge(library.revisions.map { Unit }, settings.changes.map { Unit }),
                pending = { fileId ->
                    library.repairLegacyGameCover(fileId)
                    if (!settings.options().enabled) null else {
                        val game = library.game(fileId)
                        if (game == null || game.coverPath?.let { File(it).isFile } == true) null else {
                            val stored = library.metadata(fileId)
                            stored?.artwork(GameArtworkKind.COVER)?.let { reference ->
                                MissingCover(game, stored.artworkProviders[GameArtworkKind.COVER.key]
                                    ?: stored.provider, reference)
                            }
                        }
                    }
                },
                identity = { target -> gameMetadataTupleDigest("cover-recovery:v1",
                    target.game.sourceId, target.game.path, target.game.size.toString(),
                    target.game.modified.toString(), target.provider, target.reference) },
                restore = { target ->
                    settings.options().enabled && ensureArtwork(target.game, GameArtworkKind.COVER)
                },
                onFailure = { timber.log.Timber.w("Stored game cover is temporarily unavailable") },
            ).run()
        }
    }

    private data class MissingLandscape(val game: LibraryGame, val metadata: GameMetadata, val kind: GameArtworkKind)

    private fun startLandscapeRecovery() {
        if (!landscapeRecoveryStarted.compareAndSet(false, true)) return
        maintenanceScope.launch {
            GameArtworkRecovery(
                priority = SharedGameLandscapePriority,
                changes = merge(library.revisions.map { Unit }, settings.changes.map { Unit }),
                pending = { fileId ->
                    val game = library.game(fileId)
                    val stored = if (settings.options().enabled && game != null &&
                        game.backdropPath?.let { File(it).isFile } != true) library.metadata(fileId) else null
                    val kind = stored?.let { metadata ->
                        listOf(GameArtworkKind.BACKDROP, GameArtworkKind.TITLE).firstOrNull {
                            metadata.artwork(it) != null
                        }
                    }
                    if (game != null && stored != null && kind != null) MissingLandscape(game, stored, kind) else null
                },
                identity = { target -> gameMetadataTupleDigest("landscape-recovery:v1",
                    target.game.sourceId, target.game.path, target.game.size.toString(),
                    target.game.modified.toString(), target.kind.key,
                    target.metadata.artworkProviders[target.kind.key] ?: target.metadata.provider,
                    target.metadata.artwork(target.kind),
                    target.metadata.artworkProviders[GameArtworkKind.TITLE.key] ?: target.metadata.provider,
                    target.metadata.titleScreenUrl) },
                restore = { target ->
                    settings.options().enabled && (ensureArtwork(target.game, target.kind) ||
                        target.kind == GameArtworkKind.BACKDROP && target.metadata.titleScreenUrl != null &&
                        ensureArtwork(target.game, GameArtworkKind.TITLE))
                },
                onFailure = { timber.log.Timber.w("Stored game landscape artwork is temporarily unavailable") },
            ).run()
        }
    }

    internal suspend fun closeForTests() {
        preferences.unregisterOnSharedPreferenceChangeListener(preferenceListener)
        reconcileRequests.close()
        geometryRequests.close()
        maintenanceScope.coroutineContext.job.cancelAndJoin()
    }

    suspend fun detail(fileId: String): GameMetadata? = withContext(Dispatchers.IO) {
        val game = library.game(fileId) ?: return@withContext null
        val stored = (library.metadata(fileId) ?: GameMetadata(title = game.title)).withDatFacts(library.datFacts(fileId))
        game.customTitle?.takeIf(String::isNotBlank)?.let { title ->
            stored.copy(title = title, lockedFields = stored.lockedFields + "title")
        } ?: stored
    }

    /** Series and similar libretro values that have no field in [GameMetadata]. */
    suspend fun datFacts(fileId: String) = library.datFacts(fileId)

    suspend fun search(game: LibraryGame, query: String, provider: String,
                       artworkKind: GameArtworkKind? = null): List<GameMetadataCandidate> =
        withGame(game) { current ->
            val ticket = library.metadataTicket(current.fileId) ?: return@withGame emptyList()
            val options = settings.options()
            val request = gameMetadataQuery(current, library.metadata(current.fileId),
                settings.language(), options.region, ticket.crc32, query, provider)
            if (request.title.isBlank()) emptyList()
            else {
                val candidates = if (provider == GameMetadataProviderIds.LIBRETRO) {
                    val clean = gameMetadataLookupTitle(current.systemId, request.title, canonical = false)
                    val titles = library.searchDatTitles(current.systemId, request.title).ifEmpty {
                        if (clean != request.title) library.searchDatTitles(current.systemId, clean) else emptyList()
                    }
                    GameMetadataPlatforms.libretroCandidates(request, titles).let { choices ->
                        // Catalog search is local and usable even if the artwork server is offline.
                        // Only fall back to probing guessed image names when the catalog has no hit.
                        choices.filter { it.catalogMatch }.ifEmpty { choices }.let { found ->
                            if (artworkKind == null) found.distinctBy { it.metadata.canonicalTitle } else found
                        }
                    }
                } else providers.search(request, provider)
                withLibretroImage(candidates.take(30), current.fileId,
                    artworkKind?.let(::listOf) ?: listOf(GameArtworkKind.COVER, GameArtworkKind.BACKDROP, GameArtworkKind.TITLE),
                    keepCatalogNames = artworkKind == null)
            }
        }

    /**
     * A downloaded catalog confirms names independently of artwork. Guessed Libretro image
     * paths still require a real response, and artwork-only choices always require an image.
     */
    private suspend fun withLibretroImage(
        candidates: List<GameMetadataCandidate>, fileId: String, kinds: List<GameArtworkKind>,
        keepCatalogNames: Boolean = false,
    ): List<GameMetadataCandidate> = coroutineScope {
        candidates.map { candidate -> async {
            if (candidate.metadata.provider != GameMetadataProviderIds.LIBRETRO) return@async candidate
            if (keepCatalogNames && candidate.catalogMatch) return@async candidate
            val found = kinds.firstOrNull { kind ->
                try { previewArtwork(candidate, kind, fileId) != null }
                catch (failure: GameMetadataProviderException) { throw failure }
                catch (_: IOException) { false }
            } ?: return@async null
            // A valid screenshot can confirm a match without becoming a box cover.
            candidate
        } }.awaitAll().filterNotNull()
    }

    suspend fun applyMatch(game: LibraryGame, candidate: GameMetadataCandidate): Boolean = withGame(game) { current ->
        applyCandidate(current, candidate, manual = true, force = true)
    }

    suspend fun artworkChoices(game: LibraryGame, kind: GameArtworkKind): List<GameMetadataCandidate> =
        withGame(game) { current ->
            val stored = library.metadata(current.fileId) ?: return@withGame emptyList()
            val ticket = library.metadataTicket(current.fileId) ?: return@withGame emptyList()
            if (stored.provider !in providers.availableProviders()) return@withGame emptyList()
            val query = gameMetadataQuery(current, stored, settings.language(), settings.options().region,
                ticket.crc32, provider = stored.provider)
            withLibretroImage(providers.artworkChoices(query, stored.provider, kind).take(30), current.fileId, listOf(kind))
        }

    suspend fun save(game: LibraryGame, metadata: GameMetadata, lockedFields: Set<String>): Boolean =
        withGame(game) { current ->
            val ticket = library.metadataTicket(current.fileId) ?: return@withGame false
            val record = metadata.copy(lockedFields = lockedFields, updatedAt = System.currentTimeMillis()).bounded()
            val accepted = library.saveMetadata(ticket, record, record.lockedFields, manual = true)
            if (accepted) library.setCustomTitle(current.fileId,
                if ("title" in record.lockedFields) record.title else "")
            accepted
        }

    suspend fun setLocalArtwork(game: LibraryGame, kind: GameArtworkKind, uri: Uri): Boolean =
        withGame(game) { current ->
            require(uri.scheme == "content") { "Select an image with the document picker" }
            val ticket = library.metadataTicket(current.fileId) ?: return@withGame false
            val staged = context.contentResolver.openInputStream(uri)?.use(library.artworkFiles::stage)
                ?: throw IOException("The selected image cannot be read")
            try {
                currentCoroutineContext().ensureActive()
                if (!library.setArtwork(ticket, kind, staged, pinned = true)) return@withGame false
                val previous = library.metadata(current.fileId) ?: GameMetadata(title = current.title)
                val updated = previous.withArtwork(kind, null, null, null).copy(
                    lockedFields = previous.lockedFields + gameArtworkLock(kind),
                    updatedAt = System.currentTimeMillis())
                library.saveMetadata(ticket, updated, updated.lockedFields, manual = true)
            } finally { library.artworkFiles.discard(staged) }
        }

    /** Choosing an image does not replace the text match or the other image. */
    suspend fun setArtwork(game: LibraryGame, kind: GameArtworkKind, candidate: GameMetadataCandidate): Boolean =
        withGame(game) { current ->
            val reference = candidate.metadata.artwork(kind) ?: return@withGame false
            val ticket = library.metadataTicket(current.fileId) ?: return@withGame false
            val provider = candidate.metadata.artworkProviders[kind.key] ?: candidate.metadata.provider
            val staged = downloadStage(provider, reference) ?: return@withGame false
            try {
                currentCoroutineContext().ensureActive()
                if (!library.setArtwork(ticket, kind, staged, pinned = true)) return@withGame false
                val previous = library.metadata(current.fileId) ?: GameMetadata(title = current.title)
                val record = previous.withArtwork(kind, reference, provider,
                    candidate.metadata.artworkSources[kind.key] ?: candidate.metadata.sourceUrl).copy(
                    lockedFields = previous.lockedFields + gameArtworkLock(kind), updatedAt = System.currentTimeMillis())
                library.saveMetadata(ticket, record, record.lockedFields, manual = true)
            } finally { library.artworkFiles.discard(staged) }
        }

    /** Used only by visible artwork choices. URLs with provider authentication never reach Coil. */
    suspend fun previewArtwork(candidate: GameMetadataCandidate, kind: GameArtworkKind, fileId: String? = null): String? =
        withContext(Dispatchers.IO) {
            val reference = candidate.metadata.artwork(kind) ?: return@withContext null
            val provider = candidate.metadata.artworkProviders[kind.key] ?: candidate.metadata.provider
            val ticket = fileId?.let { library.metadataTicket(it) }
            if (fileId != null && ticket == null) return@withContext null
            val owner = ticket?.folderId ?: "unassigned"
            val job = currentCoroutineContext().job
            register(owner, job)
            val key = gameMetadataTupleDigest("artwork-preview:v1", provider, reference)
            try { previewLocks[(key.hashCode() and Int.MAX_VALUE) % previewLocks.size].withLock {
                val ownerKey = gameMetadataDigest(owner)
                val requestContext = currentCoroutineContext()
                fun current(): Boolean {
                    requestContext.ensureActive()
                    return ticket == null || library.metadataTicket(ticket.fileId) == ticket
                }
                if (!current()) return@withLock null
                previewCache.get(ownerKey, key)?.let { return@withLock if (current()) it.absolutePath else null }
                val stage = previewCache.begin(ownerKey)
                try {
                    val found = downloadSlots.withPermit { providers.downloadArtwork(provider, reference, stage.file) }
                    requestContext.ensureActive()
                    if (!found) return@withLock null
                    previewCache.publish(stage, key, ::validateImage, ::current)?.absolutePath
                } finally {
                    try { previewCache.discard(stage) }
                    catch (error: IOException) { timber.log.Timber.w(error, "Preview cleanup deferred") }
                }
            } } finally { unregister(owner, job) }
        }

    /** A detail page can request its background without another metadata lookup or ROM read. */
    suspend fun ensureArtwork(game: LibraryGame, kind: GameArtworkKind): Boolean = withGame(game) { current ->
        val metadata = library.metadata(current.fileId) ?: return@withGame false
        ensureStoredArtwork(current, metadata, kind, force = false)
    }

    suspend fun refresh(game: LibraryGame, force: Boolean = false, allowRomFallback: Boolean = force): Boolean = withContext(Dispatchers.IO) {
        if (refreshOnce(game, force)) return@withContext true
        if (!allowRomFallback || !settings.options().enabled) return@withContext false
        val current = library.game(game.fileId) ?: return@withContext false
        if (current.systemId != game.systemId || current.sourceId != game.sourceId || current.path != game.path ||
            current.size != game.size || current.modified != game.modified) return@withContext false
        if (library.metadata(current.fileId)?.matchLocked == true || current.verifiedTitle != null) return@withContext false
        // A unique local catalog name already resolves the title, even without artwork.
        if (localCatalogMatches(current, library.metadata(current.fileId)).distinct().size == 1)
            return@withContext false
        val probed = library.probeDeferredMetadata(current)
        val resolved = library.game(game.fileId) ?: return@withContext false
        if (resolved.systemId != current.systemId || resolved.sourceId != current.sourceId ||
            resolved.path != current.path || resolved.size != current.size || resolved.modified != current.modified) return@withContext false
        val alternateTitle = resolved.internalTitle?.takeIf {
            gameMetadataLookupTitle(resolved.systemId, it, false) != gameFilenameLookupTitle(resolved.systemId, resolved.filename, resolved.path)
        }
        if (!probed && alternateTitle == null) return@withContext false
        refreshOnce(resolved, force, preferInternal = true)
    }

    private suspend fun refreshOnce(game: LibraryGame, force: Boolean, preferInternal: Boolean = false,
        libretroOnly: Boolean = false): Boolean = withGame(game) { current ->
        val options = settings.options()
        if (!options.enabled) return@withGame false
        val ticket = library.metadataTicket(current.fileId) ?: return@withGame false
        library.repairLegacyGameCover(current.fileId)
        var old = library.metadata(current.fileId)
        var lookupGame = current
        val language = settings.language()
        val available = providers.availableProviders().filter { !libretroOnly || it == GameMetadataProviderIds.LIBRETRO }
        val platformQuery = GameMetadataQuery(current.systemId, current.title, current.filename)
        val lockedProvider = old?.takeIf { it.matchLocked }?.provider
        // Explicit matches never silently change provider. The automatic path tries the
        // preferred compatible service, then only other configured compatible services.
        if (lockedProvider != null && lockedProvider !in available) {
            if (libretroOnly) return@withGame false
            throw GameMetadataProviderException(GameMetadataFailure.CREDENTIALS)
        }
        val order = lockedProvider?.let(::listOf)
            ?: GameMetadataPlatforms.automaticProviders(platformQuery, options.provider, available)
        var catalog: List<String>? = null
        suspend fun prepareCatalog(): List<String> {
            catalog?.let { return it }
            val names = localCatalogMatches(current, old)
            catalog = names
            catalogDisplayMetadata(current, old, names)?.let { named ->
                currentCoroutineContext().ensureActive()
                if (library.saveMetadata(ticket, named)) {
                    old = library.metadata(current.fileId)
                    lookupGame = current.copy(metadataTitle = old?.title)
                }
            }
            return names
        }
        // Local DAT titles are valuable even when no configured provider supports this system.
        if (order.isEmpty()) {
            prepareCatalog()
            return@withGame false
        }
        // An automatic lookup tries the next configured service when one is unavailable
        // (network, quota, key, malformed reply). Its error is reported only if no other
        // service resolves the game, so a temporary outage stays retryable.
        var deferredFailure: IOException? = null
        for (provider in order) {
            currentCoroutineContext().ensureActive()
            if (library.metadataTicket(current.fileId) != ticket) return@withGame false
            val initialKnown = old?.takeIf { it.provider == provider }
            val initialQuery = gameMetadataQuery(lookupGame, initialKnown, language, options.region,
                ticket.crc32, provider = provider, preferInternal = preferInternal)
            val initialFingerprint = gameMetadataLookupFingerprint(provider, gameMetadataFingerprint(lookupGame, initialQuery))
            if (!force && lockedProvider == null) {
                when (library.lookupStatus(current.fileId, provider, initialFingerprint)) {
                    "not_found", "ambiguous" -> continue
                    "found" -> if (initialKnown != null &&
                        gameMetadataMatchesQueryIdentity(initialKnown, initialQuery)) {
                        ensureStoredArtwork(current, initialKnown, GameArtworkKind.COVER, force = false)
                        ensureConfiguredExtras(current, initialKnown, force = false)
                        return@withGame true
                    }
                }
            }
            val names = prepareCatalog()
            if (library.metadataTicket(current.fileId) != ticket) return@withGame false
            val known = old?.takeIf { it.provider == provider }
            val query = gameMetadataQuery(lookupGame, known, language, options.region,
                ticket.crc32, provider = provider, preferInternal = preferInternal)
            val fingerprint = gameMetadataLookupFingerprint(provider, gameMetadataFingerprint(lookupGame, query))
            val unresolvedLibretro = known?.provider == GameMetadataProviderIds.LIBRETRO &&
                (known.providerGameId.isBlank() || "cover" !in known.lockedFields &&
                    current.coverPath?.let { File(it).isFile } != true)
            if (!force && known?.matchLocked != true &&
                library.lookupStatus(current.fileId, provider, fingerprint) in setOf("not_found", "ambiguous"))
                continue
            if (!force && !unresolvedLibretro) {
                when (library.lookupStatus(current.fileId, provider, fingerprint)) {
                    "found" -> if (known != null && gameMetadataMatchesQueryIdentity(known, query)) {
                        ensureStoredArtwork(current, known, GameArtworkKind.COVER, force = false)
                        ensureConfiguredExtras(current, known, force = false)
                        return@withGame true
                    }
                    "not_found", "ambiguous" -> continue
                }
                if (known != null && known.updatedAt > System.currentTimeMillis() - FOUND_TTL &&
                    gameMetadataMatchesQueryIdentity(known, query)) {
                    ensureStoredArtwork(current, known, GameArtworkKind.COVER, force = false)
                    ensureConfiguredExtras(current, known, force = false)
                    return@withGame true
                }
            }
            val candidates = try {
                if (provider == GameMetadataProviderIds.LIBRETRO) {
                    val lookup = if (names.isNotEmpty() && known?.matchLocked != true)
                        query.copy(providerGameId = null) else query
                    GameMetadataPlatforms.libretroCandidates(lookup, names)
                } else providers.search(query, provider)
            } catch (error: GameMetadataProviderException) {
                if (error.kind != GameMetadataFailure.UNSUPPORTED) {
                    if (!gameMetadataFailureAllowsFallback(lockedProvider != null, error.kind)) throw error
                    if (deferredFailure == null) deferredFailure = error
                    continue
                }
                library.saveLookupStatus(ticket, provider, fingerprint, "not_found", System.currentTimeMillis() + MISSING_TTL)
                continue
            }
            currentCoroutineContext().ensureActive()
            if (library.metadataTicket(current.fileId) != ticket) return@withGame false
            val confirmed = candidates.filter { it.exactMatch }
            // Never replace a game with an ambiguous search result or a guessed thumbnail
            // when the ROM has a checksum-verified name.
            val selected = if (provider == GameMetadataProviderIds.LIBRETRO) {
                val eligible = automaticLibretroCandidates(candidates, current.verifiedTitle, known?.matchLocked == true)
                // Never use the first available cover to decide between distinct catalog releases.
                if (known?.matchLocked != true && current.verifiedTitle.isNullOrBlank() && names.distinct().size > 1)
                    emptyList()
                else eligible
            }
                else (confirmed.singleOrNull() ?: if (confirmed.isEmpty() && known?.matchLocked != true)
                    uniqueGameNameCandidate(query, candidates) else null)?.let(::listOf).orEmpty()
            var rejectedArtwork: IOException? = null
            for (candidate in selected) {
                val applied = try { applyCandidate(current, candidate, manual = false, force = force) }
                catch (error: IOException) {
                    if (!isRejectedArtworkResponse(error)) throw error
                    if (rejectedArtwork == null) rejectedArtwork = error
                    false
                }
                if (applied) {
                    library.saveLookupStatus(ticket, provider, fingerprint, "found", System.currentTimeMillis() + FOUND_TTL)
                    return@withGame true
                }
            }
            // A malformed response is not a true miss; preserve retryability and error reporting.
            val rejected = rejectedArtwork
            if (rejected != null) {
                if (lockedProvider != null) throw rejected
                if (deferredFailure == null) deferredFailure = rejected
                continue
            }
            val status = if (candidates.isNotEmpty() &&
                (provider != GameMetadataProviderIds.LIBRETRO || names.distinct().size > 1))
                "ambiguous" else "not_found"
            library.saveLookupStatus(ticket, provider, fingerprint, status, System.currentTimeMillis() +
                if (provider == GameMetadataProviderIds.LIBRETRO) LIBRETRO_MISSING_TTL else MISSING_TTL)
        }
        deferredFailure?.let { throw it }
        false
    }

    /** Exact system-scoped name matches; this never opens a ROM or contacts the network. */
    private fun localCatalogMatches(game: LibraryGame, previous: GameMetadata?): List<String> =
        localGameCatalogMatches(game, previous) { system, query -> library.searchDatTitlePrefixes(system, query) }

    data class NameDatabaseResult(val systemIds: Set<String>, val names: Int) {
        val systems: Int get() = systemIds.size
    }

    /**
     * Like RetroArch's "Update Databases", on request only: loads libretro-database's names for
     * [only] these systems, or for all systems in the library. A rescan then names games by
     * checksum ([GameLibraryRepository.scan]).
     */
    suspend fun loadNameDatabases(
        only: Collection<String>? = null, onlyMissing: Boolean = false,
        respectRemoved: Boolean = onlyMissing,
        onProgress: (Int, Int) -> Unit = { _, _ -> },
    ): NameDatabaseResult =
        nameDatabaseLock.withLock { withContext(Dispatchers.IO) {
            val existing = if (onlyMissing) library.datCatalogSizes() else emptyMap()
            val blocked = if (respectRemoved) library.blockedNameCatalogs() else emptySet()
            val systems = (only ?: library.indexedSystems())
                .filter { GameNameDatabases.files(it).isNotEmpty() && it !in blocked && (!onlyMissing || (existing[it] ?: 0) == 0) }
                .distinct().sorted()
            val staging = File(context.cacheDir, "game-name-databases-${java.util.UUID.randomUUID()}")
            if (!staging.mkdirs()) throw IOException("The game name database cannot be staged")
            try {
                val loaded = linkedSetOf<String>()
                var names = 0
                systems.forEachIndexed { index, system ->
                    onProgress(index, systems.size)
                    val files = GameNameDatabases.files(system).mapIndexedNotNull { part, path ->
                        File(staging, "$system-$part.dat").takeIf { providers.downloadNameDatabase(path, it) }
                    }
                    currentCoroutineContext().ensureActive()
                    if (files.isNotEmpty()) {
                        names += library.importDats(system, files)
                        loaded += system
                        loadDatFacts(system, staging)
                    }
                    files.forEach(File::delete)
                }
                onProgress(systems.size, systems.size)
                NameDatabaseResult(loaded, names)
            } finally { staging.deleteRecursively() }
        } }

    /**
     * Genre, developer, publisher, series, players and year from libretro's metadata DATs.
     * Optional: a missing or broken file never fails the name catalog it belongs to.
     */
    private suspend fun loadDatFacts(system: String, staging: File) {
        val staged = mutableListOf<File>()
        try {
            val byField = linkedMapOf<String, List<File>>()
            for ((folder, paths) in GameNameDatabases.factFiles(system)) {
                val key = GameNameDatabases.factFields.first { it.first == folder }.second
                val files = paths.mapIndexedNotNull { part, path ->
                    File(staging, "$system-$folder-$part.dat").also(staged::add).takeIf {
                        try { providers.downloadNameDatabase(path, it) }
                        catch (error: IOException) { timber.log.Timber.w(error, "Game %s facts unavailable for %s", folder, system); false }
                    }
                }
                currentCoroutineContext().ensureActive()
                if (files.isNotEmpty()) byField[key] = files
            }
            // Also with nothing upstream: the import marks the system as checked.
            library.importDatFacts(system, byField)
        } catch (error: IOException) {
            timber.log.Timber.w(error, "Game metadata facts not imported for %s", system)
        } catch (error: IllegalArgumentException) {
            timber.log.Timber.w(error, "Invalid game metadata facts for %s", system)
        } finally { staged.forEach(File::delete) }
    }

    suspend fun removeNameDatabases(systemId: String?) = nameDatabaseLock.withLock {
        val systems = systemId?.let { listOf(it) } ?: library.datCatalogSizes().keys.sorted()
        for (system in systems) {
            currentCoroutineContext().ensureActive()
            library.removeDat(system)
        }
    }

    /** Prepare catalogs before the first checksum scan; isolate unavailable upstream systems.
     * Automatic metadata being disabled remains a user choice, including during folder scans. */
    suspend fun prepareNameCatalogs(systems: Collection<String>, automatic: Boolean): Set<String> =
        withContext(Dispatchers.IO) {
            val options = settings.options()
            if (!options.enabled || automatic && !options.automatic) return@withContext emptySet()
            val loaded = linkedSetOf<String>()
            val withFacts = library.datFactSystems()
            for (system in systems.distinct().filter { GameNameDatabases.files(it).isNotEmpty() }) {
                currentCoroutineContext().ensureActive()
                try {
                    loaded += loadNameDatabases(listOf(system), onlyMissing = true).systemIds
                    // Catalogs loaded before metadata DATs existed get their facts once.
                    if (system !in loaded && system !in withFacts && system in library.datCatalogSizes().keys)
                        nameDatabaseLock.withLock {
                            val staging = File(context.cacheDir, "game-facts-${java.util.UUID.randomUUID()}")
                            if (staging.mkdirs()) try { loadDatFacts(system, staging) } finally { staging.deleteRecursively() }
                        }
                }
                catch (error: IOException) {
                    timber.log.Timber.w(error, "Game name catalog unavailable for %s", system)
                } catch (error: IllegalArgumentException) {
                    timber.log.Timber.w(error, "Invalid game name catalog for %s", system)
                }
            }
            loaded
        }

    /**
     * Resolve the entire indexed folder from the local DAT before any artwork request.
     * This is independent of provider availability, never opens a ROM, and preserves
     * user/provider/sidecar locks via the same policy as individual refresh.
     */
    internal suspend fun resolveFolderCatalogNames(folderId: String, systemId: String? = null,
        onProgress: (Int, Int) -> Unit = { _, _ -> }): Unit = withContext(Dispatchers.IO) {
        library.beginMetadataBatch()
        try {
            val total = library.folderGameCount(folderId, systemId)
            var after: String? = null
            var done = 0
            onProgress(0, total)
            while (true) {
                currentCoroutineContext().ensureActive()
                val page = library.folderGames(folderId, after, 128, systemId)
                if (page.isEmpty()) break
                for (game in page) {
                    currentCoroutineContext().ensureActive()
                    withGame<Unit>(game) { current ->
                        if (!current.verifiedTitle.isNullOrBlank()) return@withGame
                        val previous = library.metadata(current.fileId)
                        catalogDisplayMetadata(current, previous, localCatalogMatches(current, previous))?.let {
                            val ticket = library.metadataTicket(current.fileId) ?: return@withGame
                            currentCoroutineContext().ensureActive()
                            library.saveMetadata(ticket, it)
                        }
                    }
                    done++
                }
                after = page.last().fileId
                library.flushMetadataBatch()
                onProgress(done, total)
            }
        } finally { library.endMetadataBatch() }
    }

    /**
     * Opportunistic online lane for confirmed new rows with locally resolved names.
     * Never opens ROMs or delays scanning; unqueued/cancelled items are picked up by
     * the complete final metadata pass. Local-media folders do not publish early IDs.
     */
    internal suspend fun scanWithEarlyArtwork(folderId: String, systemId: String?,
        onProgress: (Int, Int) -> Unit): Int = coroutineScope {
        val options = settings.options()
        if (!options.enabled || !options.automatic || options.provider != GameMetadataProviderIds.LIBRETRO)
            return@coroutineScope library.scan(folderId, systemId, onProgress)
        val pending = Channel<String>(256)
        val worker = launch(Dispatchers.IO) {
            library.beginMetadataBatch()
            var lastPulse = System.nanoTime()
            try {
                for (id in pending) {
                    currentCoroutineContext().ensureActive()
                    if (!settings.options().automatic || settings.options().provider != GameMetadataProviderIds.LIBRETRO) break
                    val game = library.folderGame(folderId, id, systemId = systemId) ?: continue
                    val stored = library.metadata(id)
                    if (game.verifiedTitle.isNullOrBlank() &&
                        (stored == null || stored.provider != GameMetadataProviderIds.LIBRETRO || stored.canonicalTitle.isBlank())) continue
                    if (game.coverPath?.let { File(it).isFile } == true) continue
                    try { refreshOnce(game, force = false, libretroOnly = true) }
                    catch (error: IOException) {
                        // Do not repeatedly hit a failing service. The final pass owns
                        // retries, visible error reporting and durable checkpoints.
                        timber.log.Timber.w("Early ROM artwork paused")
                        break
                    }
                    if (System.nanoTime() - lastPulse >= 500_000_000L) {
                        library.flushMetadataBatch()
                        lastPulse = System.nanoTime()
                    }
                }
            } finally { library.endMetadataBatch() }
        }
        try {
            library.scanWithIndexed(folderId, systemId, { ids ->
                ids.forEach { pending.trySend(it) }
            }, onProgress)
        } finally {
            pending.cancel()
            worker.cancelAndJoin()
        }
    }

    /** Explicit folder work feeds this bounded queue; visible cards only reorder an active batch. */
    suspend fun enrichFolder(folderId: String, automatic: Boolean = false,
                             prioritizedFileIds: () -> List<String> = SharedGameArtworkPriority::prioritizedFileIds,
                             systemId: String? = null,
                             maxParallelism: Int = 1,
                             onNamesProgress: (Int, Int) -> Unit = { _, _ -> },
                             onPackProgress: (Int, Int) -> Unit = { _, _ -> },
                             onProgress: (Int, Int) -> Unit = { _, _ -> }): Unit =
        withContext(Dispatchers.IO) {
            coroutineScope {
                val job = currentCoroutineContext().job
                register(folderId, job)
                library.beginMetadataBatch()
                try {
                    if (library.folders().none { it.id == folderId }) return@coroutineScope
                    val options = settings.options()
                    val systems = (systemId?.let(::listOf) ?: library.indexedSystems())
                        .filter { folderId in library.foldersWithSystem(it) }
                    prepareNameCatalogs(systems, automatic)
                    resolveFolderCatalogNames(folderId, systemId, onNamesProgress)
                    if (!options.enabled) {
                        if (!automatic) throw IOException(context.getString(
                            com.ambient.tv.R.string.game_metadata_settings_off_hint))
                        return@coroutineScope
                    }
                    if (automatic && !options.automatic) return@coroutineScope
                    val total = library.folderGameCount(folderId, systemId)
                    // The index is an optimization, not a prerequisite for the first cover.
                    val indexJob = if (options.provider == GameMetadataProviderIds.LIBRETRO && total >= 256)
                        launch { providers.prepareLibretroArtworkIndexes(systems) } else null
                    var completed = 0
                    var failed = 0
                    var firstFailure: IOException? = null
                    val queue = GameMetadataBatchQueue(
                        fileId = LibraryGame::fileId,
                        prioritizedFileIds = prioritizedFileIds,
                        page = { after, limit -> library.folderGames(folderId, after, limit, systemId) },
                        find = { id, after -> library.folderGame(folderId, id, after, systemId) },
                    )
                    var lastPulse = System.nanoTime()
                    // Publish committed covers even while the next network request stalls.
                    val publisher = launch {
                        while (true) {
                            kotlinx.coroutines.delay(750)
                            library.flushMetadataBatch()
                        }
                    }
                    suspend fun processQueue() = coroutineScope {
                        onProgress(0, total)
                        // Only the public Libretro image endpoint gets additional workers.
                        // Authenticated API requests retain their separate serial limits.
                        val batchLock = Mutex()
                        val exhausted = MutableStateFlow(false)
                        val lowRam = context.getSystemService(android.app.ActivityManager::class.java)?.isLowRamDevice == true
                        val workerCap = if (lowRam) 2 else if (Runtime.getRuntime().availableProcessors() <= 4) 4 else 6
                        val parallelism = if (options.provider == GameMetadataProviderIds.LIBRETRO)
                            maxParallelism.coerceIn(1, workerCap) else 1
                        suspend fun worker(lane: Int) {
                            while (true) {
                                // Durable explicit work always retains lane 0. Additional
                                // workers wait on session/pressure or exhaustion events.
                                if (lane > 0) BrowseWorkBudget.awaitAdditionalScanLane(exhausted)
                                val workerContext = currentCoroutineContext()
                                workerContext.ensureActive()
                                if (automatic && !settings.options().automatic || !settings.options().enabled) {
                                    exhausted.value = true
                                    break
                                }
                                var retryAdmission = false
                                val game = batchLock.withLock {
                                    if (exhausted.value) null
                                    else if (lane > 0 && !BrowseWorkBudget.additionalScanLanesAllowed()) {
                                        retryAdmission = true
                                        null
                                    } else {
                                        (if (library.folders().none { it.id == folderId }) null
                                            else queue.next { workerContext.ensureActive() })
                                            .also { if (it == null) exhausted.value = true }
                                    }
                                }
                                if (retryAdmission) continue
                                if (game == null) break
                                currentCoroutineContext().ensureActive()
                                val failure = try {
                                    refresh(game, allowRomFallback = true)
                                    null
                                } catch (error: IOException) {
                                    // Transport, credentials, rate limits and storage
                                    // failures still cancel the entire structured batch.
                                    if (error !is GameArtworkValidationException &&
                                        (error !is GameMetadataProviderException || error.kind != GameMetadataFailure.INVALID_RESPONSE))
                                        throw error
                                    error
                                }
                                batchLock.withLock {
                                    if (failure != null) {
                                        failed++
                                        if (firstFailure == null) firstFailure = failure
                                    }
                                    completed++
                                    if (System.nanoTime() - lastPulse >= BATCH_PULSE_NS) {
                                        library.flushMetadataBatch()
                                        onProgress(completed, total)
                                        lastPulse = System.nanoTime()
                                    }
                                }
                            }
                        }
                        if (parallelism == 1) worker(0)
                        else (0 until parallelism).map { lane -> async { worker(lane) } }.awaitAll()
                        onProgress(completed, total)
                        firstFailure?.let { throw GameMetadataBatchException(failed, completed, it) }
                    }
                    try {
                        if (options.provider == GameMetadataProviderIds.LIBRETRO &&
                            options.downloadThumbnailPacks && total >= 512) {
                            val largeSystems = systems.map { system ->
                                system to library.folderMissingArtworkCount(folderId, system,
                                    options.downloadBackdrops, options.downloadTitleScreens)
                            }.filter { it.second >= 512 }.sortedByDescending { it.second }.map { it.first }
                            if (largeSystems.isNotEmpty())
                                providers.withLibretroArtworkPacks(largeSystems, onPackProgress) { processQueue() }
                            else processQueue()
                        } else processQueue()
                    } finally { publisher.cancel(); indexJob?.cancel() }
                } finally { library.endMetadataBatch(); unregister(folderId, job) }
            }
        }

    /** Called only after an explicit ROM-folder scan; local sidecars have precedence over downloads. */
    suspend fun importLocalFolder(folderId: String, systemId: String? = null) = withContext(Dispatchers.IO) {
        val job = currentCoroutineContext().job
        register(folderId, job)
        library.beginMetadataBatch()
        var lastPulse = System.nanoTime()
        try { localImport.importFolder(folderId, systemId = systemId) {
            if (System.nanoTime() - lastPulse >= BATCH_PULSE_NS) {
                library.flushMetadataBatch()
                lastPulse = System.nanoTime()
            }
        } }
        finally { library.endMetadataBatch(); unregister(folderId, job) }
    }

    suspend fun cancelFolder(folderId: String) {
        val current = currentCoroutineContext().job
        val running = synchronized(jobsLock) { folderJobs[folderId]?.keys?.filter { it !== current }.orEmpty() }
        running.forEach { it.cancel() }
        running.forEach { it.join() }
        withContext(Dispatchers.IO) {
            previewCache.removeOwner(gameMetadataDigest(folderId))
        }
    }

    private suspend fun applyCandidate(
        game: LibraryGame, candidate: GameMetadataCandidate, manual: Boolean, force: Boolean,
    ): Boolean {
        val ticket = library.metadataTicket(game.fileId) ?: return false
        val previous = library.metadata(game.fileId)
        if (!manual && previous?.matchLocked == true && !sameGameMetadataMatch(previous, candidate.metadata))
            return false
        var incomingMetadata = candidate.metadata.copy(
            matchLocked = manual || previous?.matchLocked == true,
            updatedAt = System.currentTimeMillis())
        var confirmedImage: GameArtworkFile? = null
        var confirmedKind = GameArtworkKind.COVER
        val coverLocked = previous?.lockedFields?.contains("cover") == true
        val catalogName = incomingMetadata.provider == GameMetadataProviderIds.LIBRETRO && candidate.catalogMatch
        if (incomingMetadata.provider == GameMetadataProviderIds.LIBRETRO) {
            var rejectedArtwork: IOException? = null
            // A combined system's DAT does not identify its thumbnail subfolder. Manual
            // catalog results show each title once and try the compatible namespaces here.
            val alternatives = if (catalogName && manual) GameMetadataPlatforms.libretroCandidates(
                GameMetadataQuery(game.systemId, incomingMetadata.canonicalTitle, game.filename,
                    canonicalTitle = incomingMetadata.canonicalTitle,
                    language = incomingMetadata.language, region = incomingMetadata.region),
                listOf(incomingMetadata.canonicalTitle),
            ).map { it.metadata }.filter { it.canonicalTitle == incomingMetadata.canonicalTitle }
                else listOf(incomingMetadata)
            probe@ for (alternative in alternatives) {
                for (kind in listOf(GameArtworkKind.COVER, GameArtworkKind.BACKDROP, GameArtworkKind.TITLE)) {
                    val reference = alternative.artwork(kind) ?: continue
                    try { confirmedImage = downloadStage(alternative.provider, reference, useIndex = !manual && !force) }
                    catch (error: IOException) {
                        // A corrupt/oversize cover must not block a valid screenshot or
                        // title screen. Transport, account and quota errors still stop IO.
                        if (isRejectedArtworkResponse(error)) {
                            if (rejectedArtwork == null) rejectedArtwork = error
                            continue
                        }
                        if (!catalogName || !manual) throw error
                        timber.log.Timber.w("Libretro artwork is unavailable for a catalog match")
                        break@probe
                    }
                    if (confirmedImage != null) {
                        incomingMetadata = alternative.copy(matchLocked = incomingMetadata.matchLocked,
                            updatedAt = incomingMetadata.updatedAt)
                        confirmedKind = kind
                        break@probe
                    }
                }
            }
            // Automatic enrichment keeps trying the other platform namespaces. Verified
            // DAT titles already display in the library independently of metadata/artwork.
            if (confirmedImage == null) {
                if (!catalogName || !manual) {
                    rejectedArtwork?.let { throw it }
                    return false
                }
                if (alternatives.map { it.providerGameId.substringBefore('|') }.distinct().size > 1)
                    incomingMetadata = incomingMetadata.copy(providerGameId = "", coverUrl = null,
                        backdropUrl = null, titleScreenUrl = null)
            }
        }
        try {
            currentCoroutineContext().ensureActive()
            val metadata = preserveGameMetadataLocks(previous, incomingMetadata)
            if (!library.saveMetadata(ticket, metadata, metadata.lockedFields, manual)) return false
            if (confirmedImage != null && gameArtworkLock(confirmedKind) !in metadata.lockedFields) {
                if (!library.setArtwork(ticket, confirmedKind, confirmedImage, pinned = false)) return false
            }
            if ((confirmedImage == null || confirmedKind != GameArtworkKind.COVER) && !catalogName && !coverLocked)
                ensureOptionalArtwork(game, metadata, GameArtworkKind.COVER, force)
            if (manual && (!catalogName || confirmedImage != null) && confirmedKind != GameArtworkKind.BACKDROP)
                ensureOptionalArtwork(game, metadata, GameArtworkKind.BACKDROP, force)
            if (!manual) ensureConfiguredExtras(game, metadata, force, confirmedKind.takeIf { confirmedImage != null })
            return true
        } finally { confirmedImage?.let(library.artworkFiles::discard) }
    }

    private fun isRejectedArtworkResponse(error: IOException): Boolean =
        error is GameArtworkValidationException ||
            error is GameMetadataProviderException && error.kind == GameMetadataFailure.INVALID_RESPONSE

    private suspend fun ensureConfiguredExtras(game: LibraryGame, metadata: GameMetadata, force: Boolean,
        alreadyStored: GameArtworkKind? = null) {
        val options = settings.options()
        if (options.downloadBackdrops && alreadyStored != GameArtworkKind.BACKDROP)
            ensureOptionalArtwork(game, metadata, GameArtworkKind.BACKDROP, force)
        if (options.downloadTitleScreens && alreadyStored != GameArtworkKind.TITLE)
            ensureOptionalArtwork(game, metadata, GameArtworkKind.TITLE, force)
    }

    /** Applying a text match has succeeded even if an optional image cannot be fetched. */
    private suspend fun ensureOptionalArtwork(
        game: LibraryGame, metadata: GameMetadata, kind: GameArtworkKind, force: Boolean,
    ) {
        try { ensureStoredArtwork(game, metadata, kind, force) }
        catch (_: IOException) { timber.log.Timber.w("Optional game artwork is unavailable") }
    }

    private suspend fun ensureStoredArtwork(
        game: LibraryGame, metadata: GameMetadata, kind: GameArtworkKind, force: Boolean,
    ): Boolean {
        val present = library.artworkPath(game.fileId, kind)?.let(::File)?.isFile == true
        if (present && (!force || gameArtworkLock(kind) in metadata.lockedFields)) return true
        val reference = metadata.artwork(kind) ?: return present
        val provider = metadata.artworkProviders[kind.key] ?: metadata.provider
        val ticket = library.metadataTicket(game.fileId) ?: return false
        val fingerprint = gameMetadataLookupFingerprint(provider,
            gameMetadataTupleDigest("artwork-miss:v1", kind.key, provider, reference))
        if (!force && library.lookupStatus(game.fileId, provider, fingerprint) == "not_found") return false
        val staged = downloadStage(provider, reference) ?: run {
            currentCoroutineContext().ensureActive()
            library.saveLookupStatus(ticket, provider, fingerprint, "not_found", System.currentTimeMillis() + MISSING_TTL)
            return false
        }
        return try {
            currentCoroutineContext().ensureActive()
            library.setArtwork(ticket, kind, staged, pinned = gameArtworkLock(kind) in metadata.lockedFields)
        } finally { library.artworkFiles.discard(staged) }
    }

    private suspend fun downloadStage(provider: String, reference: String, useIndex: Boolean = false): GameArtworkFile? {
        incoming.mkdirs()
        val temporary = File.createTempFile("art-", ".tmp", incoming)
        return try {
            val packs = currentCoroutineContext()[LibretroArtworkPacks]?.packs.orEmpty()
            if (provider == GameMetadataProviderIds.LIBRETRO && packs.isNotEmpty()) {
                val url = sanitizedGameArtworkUrl(provider, reference)?.toHttpUrlOrNull()
                if (url != null) for (pack in packs) {
                    if (!pack.copyArtwork(url, temporary)) continue
                    try { return temporary.inputStream().use(library.artworkFiles::stage) }
                    catch (_: GameArtworkValidationException) { temporary.delete() }
                }
            }
            if (!downloadSlots.withPermit { providers.downloadArtwork(provider, reference, temporary, useIndex) }) return null
            currentCoroutineContext().ensureActive()
            temporary.inputStream().use(library.artworkFiles::stage)
        } finally { temporary.delete() }
    }

    private suspend fun <T> withGame(game: LibraryGame, action: suspend (LibraryGame) -> T): T =
        withContext(Dispatchers.IO) {
            val job = currentCoroutineContext().job
            register(game.folderId, job)
            try {
                gameLocks[(game.fileId.hashCode() and Int.MAX_VALUE) % gameLocks.size].withLock {
                    currentCoroutineContext().ensureActive()
                    val current = library.game(game.fileId)
                    if (current != null && (current.systemId != game.systemId || current.sourceId != game.sourceId ||
                            current.path != game.path || current.size != game.size || current.modified != game.modified)) {
                        throw IOException("The game changed; open its details again")
                    }
                    // The captured game is used only to return a stale-ticket result, never to recreate it.
                    action(current ?: game)
                }
            } finally { unregister(game.folderId, job) }
        }

    private fun register(folderId: String, job: Job) = synchronized(jobsLock) {
        val jobs = folderJobs.getOrPut(folderId) { mutableMapOf() }
        jobs[job] = (jobs[job] ?: 0) + 1
    }

    private fun unregister(folderId: String, job: Job) = synchronized(jobsLock) {
        val jobs = folderJobs[folderId] ?: return@synchronized
        val count = (jobs[job] ?: 1) - 1
        if (count <= 0) jobs.remove(job) else jobs[job] = count
        if (jobs.isEmpty()) folderJobs.remove(folderId)
    }

    private fun validateImage(file: File) {
        if (file.length() !in 1..GameArtworkFiles.MAX_IMAGE_BYTES) throw IOException("Invalid image size")
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth !in 1..8192 || bounds.outHeight !in 1..8192 ||
            bounds.outWidth.toLong() * bounds.outHeight > GameArtworkFiles.MAX_IMAGE_PIXELS)
            throw IOException("Invalid image dimensions")
    }

    /** Folder/source/backup reconciliation also removes short-lived image chooser previews. */
    private fun reconcilePreviews() {
        val folders = library.folders().associateBy { gameMetadataDigest(it.id) }
        val unassigned = gameMetadataDigest("unassigned")
        previewCache.reconcile { owner ->
            owner == unassigned || folders[owner]?.let { library.folderGameCount(it.id) > 0 } == true
        }
    }

    companion object {
        private const val FOUND_TTL = 30L * 24 * 60 * 60 * 1000
        private const val LIBRETRO_MISSING_TTL = 24L * 60 * 60 * 1000
        private const val MISSING_TTL = 7L * 24 * 60 * 60 * 1000
        private const val BATCH_PULSE_NS = 250_000_000L
    }
}

/** Manual matches keep their provider; automatic lookups skip a source that is unavailable. */
internal fun gameMetadataFailureAllowsFallback(locked: Boolean, kind: GameMetadataFailure): Boolean =
    !locked && kind != GameMetadataFailure.UNSUPPORTED
