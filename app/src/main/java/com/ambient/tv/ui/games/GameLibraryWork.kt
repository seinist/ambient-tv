package com.ambient.tv.ui.games

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import java.io.IOException
import com.ambient.tv.games.metadata.GameMetadataProviderException
import com.ambient.tv.games.metadata.GameMetadataFailure
import kotlinx.coroutines.delay
import com.ambient.tv.R
import com.ambient.tv.data.files.FileStore
import com.ambient.tv.games.library.GameLibraryFolder
import com.ambient.tv.games.library.GameLibraryRepository
import com.ambient.tv.games.metadata.GameMetadataBatchException
import com.ambient.tv.games.metadata.GameMetadataRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** All queue mutations happen on Main; the active request stays durable until its cleanup. */
@Singleton
class GameLibraryWork @Inject constructor(
    private val library: GameLibraryRepository,
    private val files: FileStore,
    private val metadata: GameMetadataRepository,
    @ApplicationContext private val context: Context,
) {
    internal val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    internal val progress = MutableStateFlow(GameLibraryUiState())
    internal var job: Job? = null
        set(value) {
            field = value
            value?.invokeOnCompletion {
                scope.launch { if (job === value) resumePending() }
            }
        }

    internal data class Request(val folderId: String, val scanFiles: Boolean, val systemId: String? = null,
                                val indexed: Boolean = false, val requestId: String = java.util.UUID.randomUUID().toString(),
                                val indexedToken: String? = null)
    private val storage = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val requests = decode(storage.getString(KEY, null)).toMutableList()
    private var active: Request? = null
    private var metadataFailedGames = 0
    private var firstMetadataFailureReason: String? = null

    init { entryAdmission.ownerInitialized() }

    private fun persist() {
        // This is a tiny bounded queue of local IDs, not ROM paths or credentials.
        // Commit before starting IO so a killed process can replay an unfinished request.
        if (!storage.edit().putString(KEY, encode(requests)).commit())
            timber.log.Timber.w("ROM folder queue could not be persisted")
        progress.update { it.copy(queuedScans = requests.count { request -> request != active }) }
    }

    internal fun enqueue(newRequests: List<Request>) {
        for (request in newRequests) {
            if (request.folderId in progress.value.removingFolders) continue
            if (requests.any { it.folderId == request.folderId &&
                    (it.systemId == null || it.systemId == request.systemId) &&
                    (it.scanFiles || !request.scanFiles) }) continue
            requests.removeAll { it != active && it.folderId == request.folderId &&
                (request.systemId == null || it.systemId == request.systemId) &&
                (request.scanFiles || !it.scanFiles) }
            requests.add(request)
        }
        persist()
        resumePending()
        ensureForeground()
    }

    /** User-originated work can hold the process while the Activity is backgrounded.
     * Platform/vendor restrictions must not discard the already durable request. */
    fun ensureForeground() {
        if (job?.isCompleted != false && requests.isEmpty()) return
        try { ContextCompat.startForegroundService(context, Intent(context, GameLibraryScanService::class.java)) }
        catch (error: IllegalStateException) { timber.log.Timber.w(error, "ROM scan foreground service deferred") }
        catch (error: SecurityException) { timber.log.Timber.w(error, "ROM scan foreground service unavailable") }
    }

    internal fun cancelAll() {
        requests.clear()
        persist()
        job?.cancel()
    }

    internal fun removeQueued(folderId: String) {
        requests.removeAll { it.folderId == folderId }
        persist()
    }

    /** A foreground entry is specifically for durable scans, not unrelated management jobs. */
    private fun resumeEntry(ensureForeground: Boolean) {
        if (requests.isEmpty()) return
        resumePending()
        if (ensureForeground) ensureForeground()
    }

    /** Called at application start and after every scan/management job, including cancellation. */
    fun resumePending() {
        if (job?.isCompleted == false || active != null) return
        while (requests.isNotEmpty()) {
            val request = requests.first()
            val folder = library.folders().firstOrNull { it.id == request.folderId }
            if (folder == null || folder.id in progress.value.removingFolders) {
                requests.removeAt(0)
                persist()
                continue
            }
            active = request
            persist()
            val next = scope.launch(start = CoroutineStart.LAZY) {
                resetMetadataFailures()
                progress.update { it.copy(busy = true, scanning = true, activeScanFolderId = folder.id,
                    scanPhase = if (request.scanFiles) GameLibraryScanPhase.FILES else GameLibraryScanPhase.METADATA,
                    scanProcessed = 0, scanDiscovered = 0, scanFolderName = folder.path,
                    error = null, message = null) }
                try {
                    var attempt = 0
                    while (true) {
                        try {
                            val currentFolder = library.folders().firstOrNull { it.id == request.folderId } ?: break
                            val token = withContext(Dispatchers.IO) { library.scanCheckpoint(currentFolder.id) }
                                ?: throw IOException("ROM folder source was removed")
                            val skipIndexed = active?.indexed == true && active?.indexedToken == token
                            scanAndEnrich(currentFolder, request.scanFiles, systemId = request.systemId,
                                skipIndexed = skipIndexed, onIndexed = {
                                    val latest = withContext(Dispatchers.IO) { library.scanCheckpoint(currentFolder.id) }
                                    if (latest != token) throw IOException("ROM folder changed during scan")
                                    val previous = active
                                    if (previous != null && (!previous.indexed || previous.indexedToken != token)) {
                                        val index = requests.indexOf(previous)
                                        if (index >= 0) {
                                            val checkpoint = previous.copy(indexed = true, indexedToken = token)
                                            requests[index] = checkpoint
                                            active = checkpoint
                                            persist()
                                        }
                                    }
                                })
                            break
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            val wait = retryDelay(error, attempt)
                            if (wait == null) throw error
                            attempt++
                            progress.update { it.copy(message = context.getString(R.string.game_library_scan_retry, attempt)) }
                            delay(wait)
                            progress.update { it.copy(message = null) }
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    val fallback = if (request.scanFiles) R.string.game_error_scan else R.string.game_error_search
                    progress.update { it.copy(error = gameOperationError(context, error, fallback), message = null) }
                } finally {
                    active?.let(requests::remove)
                    active = null
                    persist()
                    progress.update { it.copy(busy = false, scanning = false,
                        activeScanFolderId = null, enriching = false) }
                }
            }
            job = next
            next.start()
            return
        }
    }

    internal suspend fun scanAndEnrich(folder: GameLibraryFolder, scanFiles: Boolean,
                                      matchingNames: Boolean = false, systemId: String? = null,
                                      skipIndexed: Boolean = false, onIndexed: suspend () -> Unit = {}) {
        progress.update { it.copy(activeScanFolderId = folder.id,
            scanPhase = when {
                !scanFiles || skipIndexed -> GameLibraryScanPhase.METADATA
                matchingNames -> GameLibraryScanPhase.MATCHING_NAMES
                else -> GameLibraryScanPhase.FILES
            },
            scanFolderName = folder.path.ifBlank {
                files.gameSources().firstOrNull { it.id == folder.sourceId }?.name
                    ?: context.getString(R.string.game_folder_fallback)
            },
            scanProcessed = 0, scanDiscovered = 0, enriching = !scanFiles) }
        if (scanFiles && !skipIndexed) {
            val assigned = systemId ?: folder.systemId.takeUnless { it == "auto" }
            // A remote catalog download must never delay the first raster.
            val remote = files.gameSources().firstOrNull { it.id == folder.sourceId }?.network == true
            if (assigned != null && !remote) metadata.prepareNameCatalogs(listOf(assigned), automatic = true)
            metadata.scanWithEarlyArtwork(folder.id, systemId) { processed, known ->
                progress.update { it.copy(scanProcessed = processed, scanDiscovered = known) }
            }
            if ((assigned == null || remote) && library.folders().any { it.id == folder.id }) {
                val detected = assigned?.let(::listOf)
                    ?: library.indexedSystems().filter { folder.id in library.foldersWithSystem(it) }
                val loaded = metadata.prepareNameCatalogs(detected, automatic = true)
                // Import already resolves cached archive CRCs. Local folders may need one
                // additional pass; remote folders use DAT filename matching without relisting.
                if (!remote && loaded.any(com.ambient.tv.games.metadata.GameNameDatabases::usesChecksums) &&
                    folder.id !in progress.value.removingFolders && library.folders().any { it.id == folder.id }) {
                    progress.update { it.copy(scanPhase = GameLibraryScanPhase.MATCHING_NAMES,
                        scanProcessed = 0, scanDiscovered = 0) }
                    library.scan(folder.id, systemId = systemId) { processed, known ->
                        progress.update { it.copy(scanProcessed = processed, scanDiscovered = known) }
                    }
                }
            }
            val sizes = library.datCatalogSizes()
            progress.update { it.copy(nameCatalogs = sizes, nameCatalogsReady = true) }
        }
        if (folder.id in progress.value.removingFolders || library.folders().none { it.id == folder.id }) return
        progress.update { it.copy(enriching = true, scanPhase = GameLibraryScanPhase.METADATA,
            scanProcessed = 0, scanDiscovered = 0) }
        if (scanFiles && !skipIndexed) {
            metadata.importLocalFolder(folder.id, systemId = systemId)
            onIndexed()
        }
        try {
            metadata.enrichFolder(folder.id, automatic = scanFiles, systemId = systemId, maxParallelism = 6,
                onNamesProgress = { processed, known ->
                    progress.update { it.copy(scanPhase = GameLibraryScanPhase.MATCHING_NAMES,
                        scanProcessed = processed, scanDiscovered = known) }
                }, onPackProgress = { processed, known ->
                    progress.update { it.copy(scanPhase = GameLibraryScanPhase.ARTWORK_PACKS,
                        scanProcessed = processed, scanDiscovered = known) }
                }) { processed, known ->
                progress.update { it.copy(scanPhase = GameLibraryScanPhase.METADATA,
                    scanProcessed = processed, scanDiscovered = known) }
            }
        } catch (error: GameMetadataBatchException) {
            // The folder was fully attempted. Keep its partial result visible while other
            // folders continue, and accumulate counts for this operation instead of replacing them.
            metadataFailedGames += error.failedGames
            if (firstMetadataFailureReason == null) firstMetadataFailureReason =
                gameOperationError(context, error.firstFailure, R.string.game_error_search)
            progress.update { it.copy(error = context.getString(R.string.game_metadata_partial_failure,
                metadataFailedGames, firstMetadataFailureReason)) }
        }
    }

    internal fun resetMetadataFailures() {
        metadataFailedGames = 0
        firstMetadataFailureReason = null
    }

    companion object {
        private const val PREFS = "game_folder_work"
        private const val KEY = "requests"
        private val entryAdmission = GameLibraryEntryAdmission()

        fun hasPending(context: Context): Boolean =
            decode(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)).isNotEmpty()

        /** SharedPreferences may still be loading from disk at cold start. Keep the
         * durable queue probe off Main; the singleton and its mutations remain Main-owned.
         * A newly enqueued request resumes itself, so a false probe cannot strand new work. */
        suspend fun resumePersistedAtEntry(
            context: Context,
            work: () -> GameLibraryWork,
        ) {
            resumePersistedGameWorkIfPending(
                probe = { entryAdmission.shouldAcquire { hasPending(context.applicationContext) } },
                resume = { work().resumeEntry(ensureForeground = false) },
            )
        }

        /** onResume owns Android's foreground-service start opportunity. If the cold IO
         * preflight has not completed, use the original synchronous probe as a fallback.
         * Once the sole queue writer exists, consult its current state, not cached disk data. */
        fun resumePersistedAtForegroundEntry(context: Context, work: () -> GameLibraryWork) {
            if (!entryAdmission.shouldAcquire { hasPending(context.applicationContext) }) return
            work().resumeEntry(ensureForeground = true)
        }

        internal fun retryDelay(error: Exception, attempt: Int): Long? {
            if (attempt >= 2 || error !is IOException) return null
            return when {
                error is GameMetadataProviderException && error.kind == GameMetadataFailure.RATE_LIMIT ->
                    error.retryAfterMs.takeIf { it in 1..60_000L }
                error is GameMetadataProviderException && error.kind != GameMetadataFailure.NETWORK -> null
                error is com.ambient.tv.games.metadata.GameArtworkValidationException -> null
                else -> (2_000L shl attempt)
            }
        }

        internal fun encode(requests: List<Request>): String = JSONArray().apply {
            requests.forEach { request ->
                put(JSONObject().put("folder", request.folderId).put("scan", request.scanFiles)
                    .put("system", request.systemId ?: "").put("indexed", request.indexed)
                    .put("id", request.requestId).put("indexedToken", request.indexedToken ?: ""))
            }
        }.toString()

        internal fun decode(value: String?): List<Request> = runCatching {
            val array = JSONArray(value ?: "[]")
            buildList {
                for (i in 0 until array.length()) {
                    val item = array.getJSONObject(i)
                    val folder = item.getString("folder")
                    if (folder.isNotBlank()) add(Request(folder, item.getBoolean("scan"),
                        item.optString("system").takeIf(String::isNotBlank), item.optBoolean("indexed"),
                        item.optString("id").takeIf(String::isNotBlank) ?: java.util.UUID.randomUUID().toString(),
                        item.optString("indexedToken").takeIf(String::isNotBlank)))
                }
            }.distinct()
        }.getOrDefault(emptyList())
    }
}

/** A cancelled asynchronous preflight must not acquire the queue owner after its probe completes. */
internal suspend fun resumePersistedGameWorkIfPending(
    probe: () -> Boolean,
    resume: () -> Unit,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
) {
    if (!withContext(ioDispatcher) { probe() }) return
    withContext(mainDispatcher) { resume() }
}

/** A cold probe is only reusable until the process singleton that owns all queue mutations
 * is constructed. Never retain a Context, Activity, or dependency-injection owner here. */
internal class GameLibraryEntryAdmission {
    @Volatile private var ownerReady = false
    @Volatile private var coldPending: Boolean? = null

    fun ownerInitialized() { ownerReady = true }

    fun shouldAcquire(probe: () -> Boolean): Boolean {
        if (ownerReady) return true
        val cached = coldPending
        if (cached != null) return cached || ownerReady
        val pending = probe()
        coldPending = pending
        return pending || ownerReady
    }
}
