package com.ambient.tv.ui.games

import android.content.Context
import android.content.Intent
import android.net.Uri
import dagger.hilt.android.qualifiers.ApplicationContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ambient.tv.R
import com.ambient.tv.data.files.FileAccess
import com.ambient.tv.data.files.FileEntry
import com.ambient.tv.data.files.FileSource
import com.ambient.tv.data.files.FileStore
import com.ambient.tv.games.GameSystems
import com.ambient.tv.games.library.GameLibraryFolder
import com.ambient.tv.games.library.GameLibraryQuery
import com.ambient.tv.games.library.browseConfiguration
import com.ambient.tv.games.library.GameLibraryRepository
import com.ambient.tv.games.library.collectCatalogSelections
import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.games.library.LibraryGame
import com.ambient.tv.games.library.GameLibraryBrowseCard
import com.ambient.tv.games.library.GameLibraryBrowseIndexEntry
import com.ambient.tv.games.library.GameLibraryBrowseSnapshot
import com.ambient.tv.games.library.GameLibraryBrowseWindow
import com.ambient.tv.games.library.GAME_BROWSE_QUERY_BATCH
import com.ambient.tv.domain.model.GameBrowseItem
import com.ambient.tv.games.metadata.GameMetadataRepository
import com.ambient.tv.ui.files.FilesViewModel
import com.ambient.tv.util.runBestEffort
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

enum class GameLibraryScanPhase { FILES, NAME_DATABASES, MATCHING_NAMES, ARTWORK_PACKS, METADATA }

data class GameLibraryUiState(
    val games: List<LibraryGame> = emptyList(),
    val systems: List<String> = emptyList(),
    val folders: List<GameLibraryFolder> = emptyList(),
    val sources: List<FileSource> = emptyList(),
    val section: String = "all",
    val query: String = "",
    val view: String = "grid",
    val gridColumns: Int = 8,
    val listRows: Int = 7,
    val titleStyle: String = "auto",
    val sortKey: String = "name",
    val sortDescending: Boolean = false,
    val busy: Boolean = false,
    val scanning: Boolean = false,
    val scanPhase: GameLibraryScanPhase = GameLibraryScanPhase.FILES,
    val scanProcessed: Int = 0,
    val scanDiscovered: Int = 0,
    val scanFolderName: String = "",
    val activeScanFolderId: String? = null,
    val enriching: Boolean = false,
    val queuedScans: Int = 0,
    val removingFolders: Set<String> = emptySet(),
    val ready: Boolean = false,
    val error: String? = null,
    val message: String? = null,
    val selectedSource: FileSource? = null,
    val browsedPaths: List<Pair<String, String>> = emptyList(),
    val directoryEntries: List<FileEntry> = emptyList(),
    val browsing: Boolean = false,
    val pendingWakeGame: LibraryGame? = null,
    val savingNetworkSource: Boolean = false,
    val testingNetworkSource: Boolean = false,
    val networkSaveRevision: Long = 0,
    /** Names in each system's catalog, for the name database page. */
    val nameCatalogs: Map<String, Int> = emptyMap(),
    val nameCatalogsReady: Boolean = false,
    /** Local browse projection; RoMM retains its complete LibraryGame records. */
    val localBrowseCards: List<GameLibraryBrowseCard>? = null,
    val localBrowseIndex: List<GameLibraryBrowseIndexEntry>? = null,
    val localBrowseWindow: GameLibraryBrowseWindow? = null,
    val localBrowseNavigation: GameBrowseNavigationIndex? = null,
) {
    val localPresentationGames: List<GameBrowseItem> get() = localBrowseIndex ?: localBrowseCards.orEmpty()
    val presentationGames: List<GameBrowseItem> get() = localBrowseIndex ?: localBrowseCards ?: games
}

/** Folder operations belong to the library, not to whichever settings or browse route
 * happens to be visible. Leaving the settings page must not cancel an ongoing scan. */
internal fun <T : GameBrowseItem> retainGameBrowseOrder(
    previous: List<GameBrowseItem>,
    current: List<T>,
    checkpoint: () -> Unit = {},
): List<T> {
    checkpoint()
    if (previous.isEmpty()) return current
    val remaining = LinkedHashMap<String, T>()
    current.forEachIndexed { index, item ->
        if (index and 255 == 0) checkpoint()
        remaining[item.fileId] = item
    }
    return buildList(current.size) {
        previous.forEachIndexed { index, item ->
            if (index and 255 == 0) checkpoint()
            remaining.remove(item.fileId)?.let(::add)
        }
        remaining.values.forEachIndexed { index, item ->
            if (index and 255 == 0) checkpoint()
            add(item)
        }
        checkpoint()
    }
}

@HiltViewModel
class GameLibraryViewModel @Inject constructor(
    private val library: GameLibraryRepository,
    private val files: FileStore,
    private val access: FileAccess,
    private val wakeMachines: com.ambient.tv.wol.WakeMachines,
    private val preferences: AppPreferences,
    @ApplicationContext private val context: Context,
    private val metadata: GameMetadataRepository,
    private val work: GameLibraryWork = GameLibraryWork(library, files, metadata, context),
) : ViewModel() {
    private val mutable = MutableStateFlow(GameLibraryUiState())
    val state: StateFlow<GameLibraryUiState> = mutable.asStateFlow()
    // A cancelled job still owns its progress until its final cleanup has completed.
    private var scan: Job?
        get() = work.job
        set(value) { work.job = value }

    private fun updateScan(transform: (GameLibraryUiState) -> GameLibraryUiState) {
        // Only scan-related transforms use this path. The shared state never contains
        // browse results. Atomic updates prevent concurrent workers losing progress.
        val wasScanning = work.progress.value.scanning
        work.progress.update(transform)
        applyScanProgress(forceFeedback = true)
        if (wasScanning && !work.progress.value.scanning) refreshRevision.update { it + 1 }
    }
    private fun showScanError(error: Throwable, fallback: Int) {
        libraryReadError = null
        updateScan { it.copy(error = gameOperationError(context, error, fallback)) }
    }
    private val pickerRequests = GameFolderPickerRequests(viewModelScope)
    // Reloads may finish after an import/scan failed. Only the read collector owns clearing
    // its own error; successful catalog refreshes must not erase operation feedback.
    private var libraryReadError: String? = null
    private val selection = MutableStateFlow<GameLibraryQuery?>(null)
    private val refreshRevision = MutableStateFlow(0L)

    private data class ReadRequest(
        val revision: com.ambient.tv.games.library.GameLibraryRevision,
        val query: GameLibraryQuery,
        val titleStyle: String,
        val refreshRevision: Long,
    ) {
        val configuration = revision.browseConfiguration()
    }
    private data class LibraryRequest(
        val read: ReadRequest,
        val view: String,
        val gridColumns: Int,
        val listRows: Int,
    )
    private var loadedGames: Pair<ReadRequest, GameLibraryBrowseSnapshot>? = null
    private var browseWindowJob: Job? = null
    private var searchMaskBackfill: Job? = null
    private var loadedSystems: Pair<com.ambient.tv.games.library.GameLibraryRevision, List<String>>? = null

    private fun applyScanProgress(forceFeedback: Boolean = false) {
        mutable.update { state ->
            val progress = work.progress.value
            if ((forceFeedback || progress.scanning || state.scanning) && progress.error != null)
                libraryReadError = null
            state.copy(scanning = progress.scanning, busy = if (progress.scanning) true
                else if (state.scanning) false else state.busy,
                scanPhase = progress.scanPhase, scanProcessed = progress.scanProcessed,
                scanDiscovered = progress.scanDiscovered, scanFolderName = progress.scanFolderName,
                activeScanFolderId = progress.activeScanFolderId, enriching = progress.enriching,
                queuedScans = progress.queuedScans, removingFolders = progress.removingFolders,
                error = if (forceFeedback || progress.scanning || state.scanning) progress.error else state.error,
                message = if (forceFeedback || progress.scanning || state.scanning) progress.message else state.message,
                nameCatalogs = if (progress.nameCatalogsReady) progress.nameCatalogs else state.nameCatalogs,
                nameCatalogsReady = state.nameCatalogsReady || progress.nameCatalogsReady)
        }
    }

    init {
        work.resumePending()
        applyScanProgress(forceFeedback = true)
        viewModelScope.launch {
            var wasScanning = work.progress.value.scanning
            work.progress.collect {
                applyScanProgress()
                val scanning = work.progress.value.scanning
                if (wasScanning && !scanning) refreshRevision.update { revision -> revision + 1 }
                wasScanning = scanning
            }
        }
        viewModelScope.launch {
            combine(library.revisions, files.revision, preferences.changes().onStart { emit(Unit) }, selection, refreshRevision) { _, _, _, query, refresh ->
                query?.let { LibraryRequest(
                    ReadRequest(library.revisionSnapshot(),
                        it.copy(sort = library.sortKey(), descending = library.sortDescending()), library.titleStyle(), refresh),
                    library.viewStyle(it.section), library.gridColumns(it.section), library.listRows(),
                ) }
            }.collectCatalogSelections({ Triple(it.read.query, it.read.titleStyle, it.read.configuration) }) { request ->
                try { reload(request) }
                catch (error: Exception) {
                    // Only this model's own cancellation ends the collector. Any other
                    // CancellationException is a failed read: ending here would leave the page
                    // on "Loading" without chips until a new screen is created.
                    if (error is CancellationException) currentCoroutineContext().ensureActive()
                    if (!isCurrentRequest(request.read)) return@collectCatalogSelections
                    val message = gameOperationError(context, error, R.string.game_error_library)
                    val previousReadError = libraryReadError
                    var published = false
                    browseWindowJob?.cancel()
                    browseWindowJob = null
                    mutable.value.localBrowseWindow?.retire()
                    loadedGames = null
                    mutable.update {
                        published = it.error == null || (previousReadError != null && it.error == previousReadError)
                        it.copy(localBrowseCards = emptyList(), localBrowseIndex = null, localBrowseWindow = null, localBrowseNavigation = null,
                            section = request.read.query.section, query = request.read.query.search, ready = true,
                            error = if (published) message else it.error)
                    }
                    libraryReadError = message.takeIf { published }
                }
            }
        }
    }

    /** Configuration changes invalidate an in-flight read even for the same query.
     * Do not compare catalog sequence here: valid scans intentionally conflate revisions.
     */
    private fun isCurrentRequest(read: ReadRequest): Boolean =
        selection.value?.copy(sort = library.sortKey(), descending = library.sortDescending()) == read.query &&
            library.titleStyle() == read.titleStyle &&
            library.revisionSnapshot().browseConfiguration() == read.configuration

    private suspend fun reload(request: LibraryRequest) {
        if (!isCurrentRequest(request.read)) return
        val cached = loadedGames?.takeIf { it.first == request.read }?.second
        val snapshot = cached ?: library.browseSnapshot(
            request.read.query, mutable.value.localBrowseWindow?.activeIds().orEmpty(),
        )
        // The repository may have reconciled configuration while the read was suspended.
        // Never label that snapshot as a request for a different configuration.
        currentCoroutineContext().ensureActive()
        if (!isCurrentRequest(request.read) || snapshot.revision.browseConfiguration() != request.read.configuration ||
            snapshot.titleStyle != request.read.titleStyle) return
        val systemsRevision = request.read.revision.copy(overrides = "")
        val systems = loadedSystems?.takeIf { it.first == systemsRevision }?.second
            ?: library.browseSystemIds()
        // Conflate same-selection artwork revisions; obsolete section/search/sort reads are cancelled.
        // Never publish data for a category/search/sort that is no longer selected.
        currentCoroutineContext().ensureActive()
        if (!isCurrentRequest(request.read)) return
        val sameSelection = loadedGames?.first?.let {
            it.query == request.read.query && it.titleStyle == request.read.titleStyle
        } == true
        // Preserve the order of already visible IDs during enrichment. Names and
        // covers update in place; the final catalog refresh restores the selected sort.
        val retainOrder = work.progress.value.scanning && sameSelection
        val previous = mutable.value.localPresentationGames
        // A view-only request reuses the already published order/navigation data.
        // On catalog revisions, both retention of scan order and O(n) navigation work
        // run off Main, with cancellation before accepting the next snapshot.
        val prepared = if (cached != null) {
            Triple(mutable.value.localBrowseCards, mutable.value.localBrowseIndex,
                checkNotNull(mutable.value.localBrowseNavigation))
        } else withContext(Dispatchers.Default) {
            val context = currentCoroutineContext()
            val cards = snapshot.cards?.let { if (retainOrder) retainGameBrowseOrder(previous, it) { context.ensureActive() } else it }
            val index = snapshot.index?.let { if (retainOrder) retainGameBrowseOrder(previous, it) { context.ensureActive() } else it }
            Triple(cards, index, gameBrowseNavigationIndex(index ?: cards.orEmpty(), request.read.query.section) {
                context.ensureActive()
            })
        }
        currentCoroutineContext().ensureActive()
        if (!isCurrentRequest(request.read)) return
        val (displayCards, displayIndex, navigation) = prepared
        val window = if (snapshot.index == null) null else if (cached != null) {
            checkNotNull(mutable.value.localBrowseWindow)
        } else GameLibraryBrowseWindow(snapshot.initialCards)
        if (cached == null) {
            browseWindowJob?.cancel()
            mutable.value.localBrowseWindow?.retire()
            browseWindowJob = window?.let { loadBrowseWindows(it, snapshot.revision, snapshot.titleStyle) }
        }
        // Retain the published order, not a second full SQL-order list during scans.
        // The window exclusively owns the seed and subsequent hydrated cards.
        loadedGames = request.read to snapshot.copy(cards = displayCards, index = displayIndex, initialCards = emptyList())
        loadedSystems = systemsRevision to systems
        val previousReadError = libraryReadError
        mutable.update { it.copy(
            localBrowseCards = displayCards, localBrowseIndex = displayIndex, localBrowseWindow = window,
            localBrowseNavigation = navigation,
            section = request.read.query.section, query = request.read.query.search,
            systems = systems, folders = library.folders(), sources = files.sources(),
            view = request.view, gridColumns = request.gridColumns, listRows = request.listRows,
            titleStyle = request.read.titleStyle, sortKey = request.read.query.sort,
            sortDescending = request.read.query.descending, ready = true,
            error = it.error.takeUnless { error -> previousReadError != null && error == previousReadError },
        ) }
        libraryReadError = null
        if (request.read.query.limit == null && snapshot.entries.isNotEmpty() && searchMaskBackfill == null) {
            searchMaskBackfill = viewModelScope.launch {
                try { library.backfillSearchMasks() }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (error: Exception) { timber.log.Timber.w(error, "Game search index maintenance unavailable") }
            }
        }
    }

    override fun onCleared() {
        browseWindowJob?.cancel()
        mutable.value.localBrowseWindow?.retire()
        super.onCleared()
    }

    private fun loadBrowseWindows(
        window: GameLibraryBrowseWindow,
        revision: com.ambient.tv.games.library.GameLibraryRevision,
        style: String,
    ): Job = viewModelScope.launch {
        // StateFlow conflates demand changes. Finish one bounded batch; subsequent batches
        // recheck live leases. Replacing the whole snapshot cancels this owner immediately.
        window.demands.collect { requested ->
            try {
                for (batch in requested.chunked(GAME_BROWSE_QUERY_BATCH)) {
                    val missing = window.missing(batch)
                    if (missing.isEmpty()) continue
                    val cards = library.browseWindowCards(missing, revision, style) ?: break
                    currentCoroutineContext().ensureActive()
                    if (library.titleStyle() != style ||
                        library.revisionSnapshot().browseConfiguration() != revision.browseConfiguration()) break
                    window.install(cards)
                }
            } catch (cancelled: CancellationException) {
                currentCoroutineContext().ensureActive()
                timber.log.Timber.w(cancelled, "Game browse window interrupted")
            } catch (error: Exception) {
                timber.log.Timber.w(error, "Game browse window unavailable")
            }
        }
    }

    /** Management needs folder/source configuration, not every hydrated game or cover. */
    fun openManager() {
        selection.value = GameLibraryQuery(limit = 0)
    }

    fun section(value: String) {
        metadata.startCoverRecovery()
        selection.update { (it ?: GameLibraryQuery(search = mutable.value.query)).copy(section = value, limit = null) }
    }
    fun query(value: String) {
        selection.update { it?.copy(search = value) }
    }
    fun wireGuardConfigured(): Boolean = preferences.wireGuardProfile() != null
    fun view(value: String) = library.setViewStyle(value, mutable.value.section)
    fun gridColumns(value: Int) = library.setGridColumns(value, mutable.value.section)
    fun listRows(value: Int) = library.setListRows(value)
    fun titleStyle(value: String) = library.setTitleStyle(value)
    fun sort(value: String) = library.setSortKey(value)
    fun sortDescending(value: Boolean) = library.setSortDescending(value)
    private fun editCatalog(edit: () -> Unit) {
        viewModelScope.launch {
            try { withContext(Dispatchers.IO) { edit() } }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { showError(error) }
        }
    }
    fun rename(game: LibraryGame, value: String) = editCatalog { library.setCustomTitle(game.fileId, value) }
    /** Optional, offline, user-supplied DAT files. Never download a catalog implicitly. */
    fun importDat(systemId: String, uri: Uri) {
        if (scan?.isCompleted == false) return
        scan = work.scope.launch {
            resetMetadataFailures()
            updateScan { it.copy(busy = true, scanning = true, scanPhase = GameLibraryScanPhase.NAME_DATABASES,
                scanProcessed = 0, scanDiscovered = 1, error = null, message = null) }
            var catalogsCurrent = false
            try {
                val count = withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.let { library.importDat(systemId, it) }
                        ?: throw java.io.FileNotFoundException("DAT file is unavailable")
                }
                val catalogSizes = library.datCatalogSizes()
                updateScan { it.copy(nameCatalogs = catalogSizes, nameCatalogsReady = true) }
                catalogsCurrent = true
                scanFoldersWithNames(systemId)
                updateScan { it.copy(message = context.getString(R.string.game_catalog_imported, count)) }
            } catch (cancelled: CancellationException) {
                updateScan { it.copy(message = null) }
                throw cancelled
            }
            catch (error: Exception) { showScanError(error, nameDatabaseErrorFallback(R.string.game_error_import)) }
            finally { finishNameDatabaseWork(refreshCatalogs = !catalogsCurrent) }
        }
    }
    fun favorite(game: GameBrowseItem) = editCatalog { library.setFavorite(game.fileId, !game.favorite) }

    /** Resolve an explicitly activated card to the current complete offline ROM record. */
    internal suspend fun resolveBrowseGame(fileId: String): LibraryGame? {
        return try {
            library.browseGame(fileId).also { game ->
                currentCoroutineContext().ensureActive()
                if (game == null) showError(IllegalStateException("Game no longer in library"), R.string.game_error_library)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            currentCoroutineContext().ensureActive()
            showError(error, R.string.game_error_library)
            null
        }
    }

    /** Only when selecting a game: probe a manually-wakeable NAS before opening Libretro. */
    fun requestPlay(game: LibraryGame, start: () -> Unit) {
        viewModelScope.launch {
            mutable.update { it.copy(error = null, pendingWakeGame = null) }
            try {
                if (library.needsWakeForLaunch(game.sourceId)) {
                    mutable.update { it.copy(pendingWakeGame = game) }
                } else {
                    start()
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { showError(error, R.string.game_error_play) }
        }
    }
    fun dismissWakeOffer() = mutable.update { it.copy(pendingWakeGame = null) }
    fun wakeAndPlay(start: (LibraryGame) -> Unit) {
        val game = mutable.value.pendingWakeGame ?: return
        viewModelScope.launch {
            mutable.update { it.copy(busy = true, error = null) }
            try {
                if (library.wakeSource(game.sourceId)) {
                    mutable.update { it.copy(pendingWakeGame = null) }
                    start(game)
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { showError(error, R.string.files_wake_timeout) }
            finally { mutable.update { it.copy(busy = false) } }
        }
    }

    fun remove(folder: GameLibraryFolder) {
        if (folder.id in mutable.value.removingFolders) return
        updateScan { it.copy(removingFolders = it.removingFolders + folder.id, error = null) }
        work.removeQueued(folder.id)
        work.scope.launch {
            try {
                if (work.progress.value.activeScanFolderId == folder.id) scan?.cancelAndJoin()
                metadata.cancelFolder(folder.id)
                withContext(Dispatchers.IO) { library.removeFolder(folder.id) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { showError(error, R.string.game_error_remove) }
            finally { updateScan { it.copy(removingFolders = it.removingFolders - folder.id) } }
        }
    }
    fun changeFolderSystem(folder: GameLibraryFolder, systemId: String) {
        if (scan?.isCompleted == false || folder.id in mutable.value.removingFolders ||
            folder.systemId == systemId) return
        scan = work.scope.launch {
            resetMetadataFailures()
            updateScan { it.copy(busy = true, scanning = true, activeScanFolderId = folder.id,
                scanPhase = GameLibraryScanPhase.FILES, error = null, message = null) }
            try {
                metadata.cancelFolder(folder.id)
                val updated = withContext(Dispatchers.IO) { library.changeFolderSystem(folder.id, systemId) }
                work.enqueue(listOf(GameLibraryWork.Request(updated.id, true)))
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { showScanError(error, R.string.game_error_update) }
            finally { updateScan { it.copy(busy = false, scanning = false,
                activeScanFolderId = null, enriching = false) } }
        }
    }

    fun setAlsoShowInFiles(folder: GameLibraryFolder, show: Boolean) =
        library.setAlsoShowInFiles(folder.id, show)

    fun deleteUnusedGameSource(source: FileSource) {
        if (source.showInFiles || library.folders().any { it.sourceId == source.id }) return
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    files.removeSource(source.id)
                    if (source.kind == "local" && files.sources().none { it.treeUri == source.treeUri }) {
                        runBestEffort {
                            context.contentResolver.releasePersistableUriPermission(
                                Uri.parse(source.treeUri), Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                    }
                }
                closePicker()
            } catch (error: Exception) { showError(error, R.string.game_error_remove) }
        }
    }

    /**
     * A second SMB/NFS share on a known machine inherits its MAC and
     * broadcast settings, but credentials remain per share.
     */
    private fun inheritMachineWake(source: FileSource): FileSource {
        if (source.wolMac.isNotBlank() || files.sources().any { it.id == source.id }) return source
        val sibling = files.sources().firstOrNull { it.kind != "local" &&
            it.host.equals(source.host, ignoreCase = true) && it.wolMac.isNotBlank() }
        if (sibling != null) return source.copy(
            wolMac = sibling.wolMac, wolBroadcast = sibling.wolBroadcast,
            wolPort = sibling.wolPort, wolWaitSeconds = sibling.wolWaitSeconds,
            wolAuto = sibling.wolAuto, wireGuard = source.wireGuard || sibling.wireGuard,
        )
        val mac = wakeMachines.groupFor("files", source.host, null).second.firstOrNull()
        return if (mac != null) source.copy(wolMac = mac) else source
    }

    fun testNewNetworkSource(source: FileSource, password: String, keepPassword: Boolean, sshKey: String?) {
        viewModelScope.launch {
            mutable.update { it.copy(testingNetworkSource = true, error = null) }
            try {
                val valid = inheritMachineWake(source.copy(showInFiles = false).validated())
                access.prepare(valid)
                val original = files.sources().firstOrNull { it.id == valid.id }
                val secret = if (keepPassword && original != null) files.password(original) else password
                when (valid.kind) {
                    "smb" -> access.testSmb(valid, secret)
                    "nfs" -> access.testNfs(valid)
                    "webdav" -> access.testWebDav(valid, secret)
                    "sftp" -> access.testSftp(valid, secret, sshKey ?: original?.let(files::sshKey).orEmpty())
                }
            } catch (cancel: CancellationException) { throw cancel }
            catch (error: Exception) { showError(error, FilesViewModel.errorMessage(error)) }
            finally { mutable.update { it.copy(testingNetworkSource = false) } }
        }
    }

    fun saveNewNetworkSource(source: FileSource, password: String, keepPassword: Boolean, sshKey: String?) {
        viewModelScope.launch {
            mutable.update { it.copy(savingNetworkSource = true, error = null) }
            try {
                val valid = inheritMachineWake(source.copy(showInFiles = false).validated())
                val match = files.sources().firstOrNull { it.id != valid.id &&
                    it.sameLocation(valid) && it.username == valid.username && it.domain == valid.domain }
                if (match != null) {
                    mutable.update { it.copy(error = context.getString(R.string.game_source_duplicate)) }
                    return@launch
                }
                withContext(Dispatchers.IO) { files.saveSource(valid, if (keepPassword) null else password, sshKey) }
                selectSource(valid)
                mutable.update { it.copy(networkSaveRevision = it.networkSaveRevision + 1) }
            } catch (cancel: CancellationException) { throw cancel }
            catch (error: Exception) { showError(error, FilesViewModel.errorMessage(error)) }
            finally { mutable.update { it.copy(savingNetworkSource = false) } }
        }
    }
    fun cancelScan() = work.cancelAll()

    /** Aggregate favorites/recent are local catalog filters; only All explicitly scans every source. */
    fun refreshSection() {
        val section = selection.value?.section ?: mutable.value.section
        when (section) {
            "all" -> scanAll()
            "favorites", "recent" -> refreshRevision.update { it + 1 }
            else -> if (GameSystems.byId(section) != null) scanAll(section)
        }
    }

    fun scanAll(systemId: String? = null) {
        // The lookup and enqueue outlive the requesting page.
        work.scope.launch {
            val indexed = systemId?.let { library.foldersWithSystem(it) }.orEmpty()
            work.enqueue(library.folders().filter { folder ->
                systemId == null || folder.systemId == systemId ||
                    (folder.systemId == "auto" && folder.id in indexed)
            }.map { GameLibraryWork.Request(it.id, true, systemId.takeIf { _ -> it.systemId == "auto" }) })
        }
    }

    fun refreshNameCatalogs() {
        viewModelScope.launch {
            try {
                // A scan owns its catalog result; do not overwrite it with an earlier read.
                val before = work.progress.value
                val catalogSizes = library.datCatalogSizes()
                work.progress.update {
                    if (it === before) it.copy(nameCatalogs = catalogSizes, nameCatalogsReady = true) else it
                }
                applyScanProgress()
            }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { showError(error, R.string.game_error_library) }
        }
    }

    /**
     * RetroArch's "Update Databases": loads libretro's names and checksums on request, for one
     * [systemId] or for all systems in the library, then rescans the folders they change so games
     * get their exact names (and with them Libretro box art and better matches elsewhere).
     */
    fun loadNameDatabases(systemId: String? = null, onlyMissing: Boolean = false) {
        if (scan?.isCompleted == false) return
        scan = work.scope.launch {
            resetMetadataFailures()
            updateScan { it.copy(busy = true, scanning = true, error = null,
                scanPhase = GameLibraryScanPhase.NAME_DATABASES,
                scanProcessed = 0, scanDiscovered = 0, message = null) }
            var catalogsCurrent = false
            try {
                val result = metadata.loadNameDatabases(systemId?.let(::listOf), onlyMissing = onlyMissing, respectRemoved = false) { done, total ->
                    updateScan { it.copy(scanProcessed = done, scanDiscovered = total) }
                }
                val catalogSizes = library.datCatalogSizes()
                updateScan { it.copy(nameCatalogs = catalogSizes, nameCatalogsReady = true) }
                catalogsCurrent = true
                if (result.systems == 0) {
                    updateScan { it.copy(message = context.getString(R.string.game_name_databases_none)) }
                    return@launch
                }
                if (systemId == null) {
                    val affected = result.systemIds.flatMap { library.foldersWithSystem(it) }.toSet()
                    for (folder in library.folders()) {
                        if (folder.id !in affected || folder.id in mutable.value.removingFolders ||
                            library.folders().none { it.id == folder.id }) continue
                        scanAndEnrich(folder, scanFiles = true, matchingNames = true)
                    }
                    updateScan { it.copy(message = context.getString(R.string.game_name_databases_loaded,
                        result.names, result.systems)) }
                    return@launch
                }
                val affected = scanFoldersWithNames(systemId)
                val name = GameSystems.byId(systemId)?.name ?: systemId
                updateScan { it.copy(message = context.getString(if (!affected)
                    R.string.game_name_databases_later else R.string.game_name_databases_loaded_one, result.names, name)) }
            } catch (error: CancellationException) {
                updateScan { it.copy(message = null) }
                throw error
            }
            catch (error: Exception) {
                updateScan { it.copy(message = null) }
                showScanError(error, nameDatabaseErrorFallback(R.string.game_error_name_databases))
            }
            finally { finishNameDatabaseWork(refreshCatalogs = !catalogsCurrent) }
        }
    }

    /** Enrich indexed games only: no ROM header reads, NAS listings or name downloads. */
    fun refreshAllMetadata() {
        work.enqueue(library.folders().map { GameLibraryWork.Request(it.id, false) })
    }

    fun removeNameDatabases(systemId: String?) {
        if (scan?.isCompleted == false) return
        scan = work.scope.launch {
            updateScan { it.copy(busy = true, scanning = true, error = null, message = null,
                scanPhase = GameLibraryScanPhase.NAME_DATABASES, scanProcessed = 0, scanDiscovered = 0) }
            try {
                metadata.removeNameDatabases(systemId)
                updateScan { it.copy(message = context.getString(R.string.game_name_databases_removed)) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { showScanError(error, R.string.game_error_library) }
            finally { finishNameDatabaseWork(refreshCatalogs = true) }
        }
    }

    private fun nameDatabaseErrorFallback(loadingError: Int): Int = when (mutable.value.scanPhase) {
        GameLibraryScanPhase.NAME_DATABASES -> loadingError
        GameLibraryScanPhase.FILES, GameLibraryScanPhase.MATCHING_NAMES -> R.string.game_error_scan
        GameLibraryScanPhase.ARTWORK_PACKS, GameLibraryScanPhase.METADATA -> R.string.game_error_search
    }

    private suspend fun finishNameDatabaseWork(refreshCatalogs: Boolean) {
        try {
            if (refreshCatalogs) withContext(NonCancellable) {
                // Earlier systems may already be committed when a later download is cancelled
                // or fails. Publish those counts without replacing the operation's actual error.
                try {
                    val catalogSizes = library.datCatalogSizes()
                    updateScan { it.copy(nameCatalogs = catalogSizes, nameCatalogsReady = true) }
                } catch (_: Exception) { /* Keep the last counts if the database cannot be read. */ }
            }
        } finally {
            updateScan { it.copy(busy = false, scanning = false,
                activeScanFolderId = null, enriching = false) }
        }
    }

    private suspend fun scanFoldersWithNames(systemId: String): Boolean {
        val affected = library.foldersWithSystem(systemId)
        var scanned = false
        for (folder in library.folders()) {
            if (folder.id !in affected || folder.id in mutable.value.removingFolders) continue
            if (library.folders().none { it.id == folder.id }) continue
            scanAndEnrich(folder, scanFiles = true, matchingNames = true)
            scanned = true
        }
        return scanned
    }

    fun scanFolder(folder: GameLibraryFolder) {
        startFolderWork(folder, scanFiles = true)
    }

    /** Uses only the indexed files of this folder; no NAS listing or ROM hashing is repeated. */
    fun enrichFolder(folder: GameLibraryFolder) {
        startFolderWork(folder, scanFiles = false)
    }

    private fun startFolderWork(folder: GameLibraryFolder, scanFiles: Boolean) {
        work.enqueue(listOf(GameLibraryWork.Request(folder.id, scanFiles)))
    }

    private suspend fun scanAndEnrich(folder: GameLibraryFolder, scanFiles: Boolean,
        matchingNames: Boolean = false, systemId: String? = null) =
        work.scanAndEnrich(folder, scanFiles, matchingNames, systemId)

    private fun resetMetadataFailures() = work.resetMetadataFailures()

    /** Persist the exact SAF tree grant and register it with Files, just like video folders. */
    fun addLocalSource(uri: Uri) {
        try {
            files.sources().firstOrNull { it.kind == "local" && it.treeUri == uri.toString() }?.let {
                selectSource(it)
                return
            }
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            val name = uri.lastPathSegment?.substringAfterLast(':')?.takeIf { it.isNotBlank() }
                ?: context.getString(R.string.game_library_title)
            val source = FileSource(name = name.take(160), kind = "local", treeUri = uri.toString(), showInFiles = false)
            files.saveSource(source, null)
            selectSource(source)
        } catch (error: Exception) { showError(error, FilesViewModel.errorMessage(error)) }
    }

    fun selectSource(source: FileSource) {
        val root = access.root(source)
        mutable.update { it.copy(selectedSource = source,
            browsedPaths = listOf(root to source.name), directoryEntries = emptyList(), error = null) }
        browseAt(source, root)
    }
    fun enterFolder(entry: FileEntry) {
        if (!entry.directory) return
        val source = mutable.value.selectedSource ?: return
        mutable.update { it.copy(browsedPaths = it.browsedPaths + (entry.path to entry.name)) }
        browseAt(source, entry.path)
    }
    fun folderUp(): Boolean {
        val state = mutable.value
        if (state.browsedPaths.size <= 1) return false
        val source = state.selectedSource ?: return false
        val paths = state.browsedPaths.dropLast(1)
        mutable.update { it.copy(browsedPaths = paths) }
        browseAt(source, paths.last().first)
        return true
    }
    fun closePicker() {
        pickerRequests.cancel()
        mutable.update { it.copy(selectedSource = null, browsedPaths = emptyList(),
            directoryEntries = emptyList(), browsing = false, error = null) }
    }

    private fun browseAt(source: FileSource, path: String, wakeFirst: Boolean = false) {
        pickerRequests.replace(
            onFinished = { mutable.update { it.copy(browsing = false) } },
            coalesceKey = if (wakeFirst) source to path else null,
        ) { owns ->
            mutable.update { it.copy(browsing = true, error = null) }
            var waking = wakeFirst
            try {
                if (waking) {
                    val awake = library.wakeSource(source.id)
                    currentCoroutineContext().ensureActive()
                    if (!owns() || !awake) return@replace
                    waking = false
                }
                // FileAccess already performs interruptible IO. The final lambda is a
                // file filter (not cancellation); retain the directory-only listing.
                val items = access.list(source, path, 300) { false }
                currentCoroutineContext().ensureActive()
                if (!owns()) return@replace
                libraryReadError = null
                mutable.update { it.copy(directoryEntries = items.entries.filter(FileEntry::directory),
                    error = if (items.more) context.getString(R.string.game_folder_more) else null) }
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                if (!owns()) return@replace
                if (waking) showError(error, R.string.files_wake_timeout)
                else {
                    val message = gameOperationError(context, error, FilesViewModel.errorMessage(error))
                    libraryReadError = null
                    mutable.update { it.copy(error = message, directoryEntries = emptyList()) }
                }
            }
        }
    }

    fun wakeCurrentSource() {
        val state = mutable.value
        val source = state.selectedSource ?: return
        val path = state.browsedPaths.lastOrNull()?.first ?: return
        if (source.wolMac.isBlank()) return
        browseAt(source, path, wakeFirst = true)
    }

    fun assign(systemId: String): Boolean {
        val source = mutable.value.selectedSource ?: return false
        val path = mutable.value.browsedPaths.lastOrNull()?.first ?: return false
        return try {
            val folder = library.addFolder(source, path, systemId)
            closePicker()
            scanFolder(folder) // explicit user action; permitted to wake the configured NAS
            true
        } catch (error: Exception) {
            showError(error, R.string.game_error_update)
            false
        }
    }

    private fun showError(error: Throwable, fallback: Int = R.string.game_error_update) {
        val message = gameOperationError(context, error, fallback)
        libraryReadError = null
        mutable.update { it.copy(error = message) }
    }
}
