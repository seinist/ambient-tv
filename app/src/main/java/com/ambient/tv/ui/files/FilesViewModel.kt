package com.ambient.tv.ui.files

import com.ambient.tv.notifications.*
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ambient.tv.R
import com.ambient.tv.data.files.*
import com.ambient.tv.ui.player.BackgroundPlaybackSession
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class FolderLocation(val sourceId: String, val path: String, val name: String, val focusId: String? = null, val visibleLimit: Int = 300)
data class FilesUiState(
    val sources: List<FileSource> = emptyList(), val entries: List<FileEntry> = emptyList(),
    val folders: List<FolderLocation> = emptyList(), val favorites: Set<String> = emptySet(),
    val history: Map<String, FileHistory> = emptyMap(), val loading: Boolean = false,
    val more: Boolean = false, val error: OperationFeedback? = null, val focusId: String? = null,
    val revision: Int = 0, val saving: Boolean = false, val editorFeedback: OperationFeedback? = null, val editorSaved: Int = 0,
    val testing: Boolean = false,
    val refreshing: Boolean = false,
    /** The server showed an identity the editor has to confirm (unknown) or that no longer matches (changed). */
    val keyChallenge: ServerKeyChallenge? = null,
    /** Music tags of the audio files in the open folder, by entry id; filled in the background. */
    val tags: Map<String, AudioTags> = emptyMap(),
    /** cover.jpg / folder.jpg of the open folder, served through the media bridge. */
    val folderCover: String? = null,
    /** Game data (BIOS, cores, core files) of the open folder is being copied into the app. */
    val importingGameData: Boolean = false,
)

data class ServerKeyChallenge(val sourceId: String, val fingerprint: String, val certificate: Boolean, val changed: Boolean)

@HiltViewModel
class FilesViewModel @Inject constructor(
    @ApplicationContext private val context: Context, private val saved: SavedStateHandle,
    private val store: FileStore, private val access: FileAccess, private val repository: FilesRepository,
    private val server: MediaFileServer, private val wake: WakeOnLan,
    private val preferences: com.ambient.tv.data.local.AppPreferences,
    private val wireGuardRoute: com.ambient.tv.vpn.WireGuardRouteController,
    private val photoSource: com.ambient.tv.data.photos.FilesPhotoSource,
    private val photoSession: com.ambient.tv.data.photos.PhotoViewerSession,
    private val snapshots: com.ambient.tv.data.browse.DisplaySnapshots,
    private val textFiles: com.ambient.tv.data.files.TextFileImporter,
    private val gameBios: com.ambient.tv.games.GameBiosManager,
    private val gameData: com.ambient.tv.games.GameDataImporter,
    private val audioTagCache: AudioTagCache,
) : ViewModel() {
    val feedback = OperationFeedbackReporter()
    private fun fileError(message: Int) = OperationFeedback("files:browse", "browse", message,
        system = "files", kind = NoticeKind.LIBRARY, delivery = FeedbackDelivery.INLINE)
    /** The per-source WireGuard switch is only offered once a tunnel has been imported. */
    fun wireGuardConfigured(): Boolean = preferences.wireGuardProfile() != null
    val tab: String = saved.get<String>("tab") ?: "browse"
    private val pinnedSourceId: String? = saved.get<String>("sourceId")?.takeIf { it.isNotBlank() }
    val pinnedSource: Boolean get() = pinnedSourceId != null
    private val json = Json { ignoreUnknownKeys = true }
    private var folders = runCatching { json.decodeFromString<List<FolderLocation>>(saved.get<String>("folders") ?: "[]") }.getOrDefault(emptyList())
    private val _state = MutableStateFlow(FilesUiState())
    val state = _state.asStateFlow()
    private var job: Job? = null
    @Volatile private var refreshGeneration = 0L
    private var musicJob: Job? = null
    @Volatile private var musicGeneration = 0L
    private var editorJob: Job? = null
    private var sourceMutationBusy = false
    private var pendingReconnectRefresh = false
    private var limit = folders.lastOrNull()?.visibleLimit?.coerceAtLeast(300) ?: 300
    init {
        val initialRevision = store.revision.value
        val initialSources = store.sources()
        val initialGameFolders = preferences.gameLibraryFolders
        updateStored()
        if (folders.isEmpty()) restorePinnedSourceIfNeeded()
        if (folders.isEmpty()) showLanding()
        else _state.update { it.copy(folders = folders, loading = true, focusId = saved["focus"]) }
        viewModelScope.launch {
            var observedRevision = initialRevision
            var observedSources = initialSources
            var observedGameFolders = initialGameFolders
            store.revision.collect { revision ->
                if (revision == observedRevision) return@collect
                observedRevision = revision
                val sources = store.sources()
                val gameFolders = preferences.gameLibraryFolders
                val configurationChanged = sources != observedSources || gameFolders != observedGameFolders
                observedSources = sources
                observedGameFolders = gameFolders
                val sourceId = folders.lastOrNull()?.sourceId
                val previous = _state.value.sources.firstOrNull { it.id == sourceId }
                updateStored()
                // Games-only assignments may change while Files is open. Remove hidden
                // entries immediately, including stale entries from an existing snapshot.
                if (configurationChanged) _state.update { old -> old.copy(entries = old.entries.filter(store::visibleInFiles)) }
                val current = _state.value.sources.firstOrNull { it.id == sourceId }
                if (sourceId != null && (current == null || (previous != null && audioTagScope(previous) != audioTagScope(current)))) {
                    folders = emptyList(); saved["focus"] = null; rememberFolders(); refresh()
                } else if (folders.isEmpty()) {
                    if (pinnedSourceId != null && configurationChanged) refresh() else showLanding(resetLoading = false)
                } else if (sourceId != null && configurationChanged) {
                    // Re-enabling an assignment in Files must make it appear again.
                    refresh(silent = true)
                }
                // Progress and favorite changes update local state above. They must not list
                // the NAS again on every playback report or cancel an in-flight tag pass.
            }
        }
    }
    /** Sidebar NAS shortcuts land on that share's root instead of the source list. */
    private fun restorePinnedSourceIfNeeded(): Boolean {
        val pinned = pinnedSourceId ?: return false
        val source = store.fileBrowserSources().firstOrNull { it.id == pinned } ?: return false
        if (folders.isNotEmpty() && folders.all { it.sourceId == pinned }) return false
        val root = runCatching { access.root(source) }.getOrElse { return false }
        folders = listOf(FolderLocation(source.id, root, source.name, "source:${source.id}"))
        limit = 300
        rememberFolders()
        return true
    }
    private fun updateStored() { _state.update { it.copy(
        sources = store.fileBrowserSources(),
        favorites = store.favorites().filter(store::visibleInFiles).map { it.id }.toSet(),
        history = store.history().filter { h -> store.visibleInFiles(h.entry) }.associateBy { it.entry.id },
    ) } }
    private fun rememberFolders() { saved["folders"] = json.encodeToString(folders) }
    private fun showLanding(resetLoading: Boolean = true) {
        cancelMusicLoading()
        val entries = when (tab) {
            "favorites" -> store.favorites()
            "recent" -> store.history().map { it.entry }
            "continue" -> store.history().filter { !it.completed && it.positionMs > 0 && !it.entry.audio }.map { it.entry }
            else -> emptyList()
        }
        _state.update { it.copy(entries = entries.filter(store::visibleInFiles), folders = emptyList(), loading = if (resetLoading) false else it.loading,
            error = if (resetLoading) null else it.error, more = false, tags = emptyMap(), folderCover = null) }
    }
    fun scroll(key: String): Pair<Int, Int> = (saved.get<Int>("scroll-index:$key") ?: 0) to (saved.get<Int>("scroll-offset:$key") ?: 0)
    fun saveScroll(key: String, index: Int, offset: Int) { saved["scroll-index:$key"] = index; saved["scroll-offset:$key"] = offset }
    // SavedStateHandle keeps the current target without invalidating the whole file listing.
    // Refresh, folder navigation and viewer return already publish their own restore event.
    fun focus(id: String) { saved["focus"] = id }
    fun focusedContentId(): String? = saved["focus"]
    fun refresh() = refresh(silent = false)
    fun reload() {
        if (_state.value.loading || _state.value.refreshing || sourceMutationBusy) return
        refresh()
    }
    fun refreshOnReconnect() {
        if (sourceMutationBusy) { pendingReconnectRefresh = true; return }
        refresh(silent = true)
    }

    private fun finishSourceMutation() {
        sourceMutationBusy = false
        if (pendingReconnectRefresh) {
            pendingReconnectRefresh = false
            refresh(silent = true)
        }
    }

    private fun refresh(silent: Boolean) {
        val generation = ++refreshGeneration
        job?.cancel()
        cancelMusicLoading()
        _state.update { it.copy(refreshing = false) }
        updateStored()
        if (folders.isEmpty() && !restorePinnedSourceIfNeeded()) {
            showLanding(); _state.update { it.copy(focusId = saved["focus"], revision = it.revision + 1) }; return
        }
        val location = folders.last()
        val source = store.fileBrowserSources().firstOrNull { it.id == location.sourceId }
            ?.takeIf { store.visibleInFiles(it.id, location.path) }
        if (source == null) {
            folders = emptyList(); rememberFolders()
            if (restorePinnedSourceIfNeeded()) { refresh(); return }
            showLanding(); return
        }
        _state.update { it.copy(loading = !silent || it.folders != folders || it.loading, refreshing = true, error = null, folders = folders,
            entries = it.entries.takeIf { _ -> it.folders == folders }.orEmpty(), more = false,
            tags = it.tags.takeIf { _ -> it.folders == folders }.orEmpty(), folderCover = it.folderCover.takeIf { _ -> it.folders == folders }) }
        job = viewModelScope.launch {
            val owner = "files:${source.id}"
            val namespace = snapshots.namespace(owner, json.encodeToString(source))
            val cacheKey = "folder:${location.path}:$limit"
            if (!silent || _state.value.entries.isEmpty()) snapshots.read<com.ambient.tv.data.files.FileListing>(namespace, cacheKey)?.let { cached ->
                if (store.sources().any { it == source }) {
                    val visible = cached.entries.filter(store::visibleInFiles)
                    _state.update { it.copy(entries = visible,
                        loading = false, more = cached.more) }
                    // An offline listing can display local tags without starting any NAS reads.
                    loadMusicFolder(source, visible, readMissing = false)
                }
            }
            try {
                val result = access.list(source, location.path, limit) { it.playable || it.image || it.game || it.bios || it.core }
                currentCoroutineContext().ensureActive()
                if (store.sources().none { it == source }) return@launch
                val visible = result.copy(entries = result.entries.filter(store::visibleInFiles))
                snapshots.write(owner, namespace, cacheKey, visible)
                val old = _state.value.entries
                val focused = saved.get<String>("focus")
                val next = com.ambient.tv.data.browse.survivingFocus(old.map { it.id }, visible.entries.map { it.id }, focused)
                saved["focus"] = next
                _state.update { it.copy(entries = visible.entries, more = visible.more, loading = false, focusId = saved["focus"], revision = it.revision + 1) }
                loadMusicFolder(source, visible.entries)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                currentCoroutineContext().ensureActive()
                // Class and message only; paths/hosts are fine, credentials never reach exceptions.
                timber.log.Timber.w(error, "Files listing failed")
                _state.update { it.copy(loading = false, error = fileError(errorMessage(error)), revision = it.revision + 1) }
            }
        }.also { request ->
            request.invokeOnCompletion {
                if (generation == refreshGeneration) _state.update { it.copy(refreshing = false) }
            }
        }
    }
    private fun cancelMusicLoading() {
        musicGeneration++
        musicJob?.cancel()
        musicJob = null
    }

    /**
     * Cached tags first, followed by small batches from at most four missing-file readers.
     * Titles update in place; track ordering is applied once when the complete pass is ready.
     * Every refresh/navigation invalidates the owner, including an identical-looking listing.
     */
    private fun loadMusicFolder(source: FileSource, entries: List<FileEntry>, readMissing: Boolean = true) {
        cancelMusicLoading()
        val generation = musicGeneration
        val audio = entries.filter { it.audio && !it.directory }.take(MAX_TAGGED_FILES)
        if (audio.isEmpty()) { _state.update { it.copy(tags = emptyMap(), folderCover = null) }; return }
        val sourceScope = audioTagScope(source)
        fun current(): Boolean = generation == musicGeneration &&
            store.sources().any { it.id == source.id && (it == source || audioTagScope(it) == sourceScope) }
        musicJob = viewModelScope.launch {
            // Registration is lazy: it does not open the cover or wake the source.
            val cover = if (readMissing) MusicFolder.cover(entries) else null
            if (readMissing && cover == null && current()) _state.update { it.copy(folderCover = null) }
            cover?.let {
                val url = withContext(Dispatchers.IO) {
                    runCatching { server.register(source.id, cover.mime.ifBlank { FilePaths.mime(cover.name) }) { access.open(source, cover.path) } }.getOrNull()
                }
                if (current()) _state.update { it.copy(folderCover = url) }
            }
            loadAudioTags(audioTagCache, source, audio, readMissing, valid = ::current,
                read = { entry ->
                    if (!AudioTagReader.supports(entry.name)) null
                    else audioTagCache.withReadPermit {
                        runInterruptible(Dispatchers.IO) {
                            access.open(source, entry.path).use { AudioTagReader.readForCache(it, entry.name) }
                        }
                    }
                },
                publish = { batch ->
                    if (current()) _state.update { state -> state.copy(tags = batch.tags,
                        entries = if (batch.complete) MusicFolder.sort(state.entries, batch.tags) else state.entries) }
                })
        }
    }

    fun openSource(source: FileSource) {
        if (store.fileBrowserSources().none { it.id == source.id }) return
        val root = runCatching { access.root(source) }.getOrElse {
            _state.update { it.copy(error = fileError(R.string.files_invalid_source)) }; return
        }
        folders = listOf(FolderLocation(source.id, root, source.name, "source:${source.id}"))
        saved["focus"] = null; limit = 300; rememberFolders(); refresh()
    }
    /** Images of the current folder, in list order, for the photo viewer. */
    private fun folderPhotos() = _state.value.entries.filter { it.image }.map(photoSource::entry)

    /** Opens the viewer on [entry] or, for [entry] = null, a slideshow of the folder. */
    fun preparePhotos(entry: FileEntry?): Boolean {
        val photos = folderPhotos()
        val location = folders.lastOrNull() ?: return false
        if (photos.isEmpty() && entry != null) return false
        entry?.let { saved["focus"] = it.id }
        photoSession.request = com.ambient.tv.data.photos.PhotoViewerSession.Request(
            title = location.name,
            entries = photos,
            startIndex = photos.indexOfFirst { it.id == entry?.id }.coerceAtLeast(0),
            startSlideshow = entry == null,
            albumKey = FileKeys.key(location.sourceId, location.path),
        )
        return true
    }

    /** After the photo viewer: refocus the image that was shown last. */
    fun applyViewerReturn() {
        val id = photoSession.lastViewedId ?: return
        photoSession.lastViewedId = null
        if (_state.value.entries.none { it.id == id }) return
        saved["focus"] = id
        _state.update { it.copy(focusId = id, revision = it.revision + 1) }
    }

    fun open(entry: FileEntry, play: (String, Boolean) -> Unit, restart: Boolean = false, openPhotos: () -> Unit = {}, openGame: (String) -> Unit = {}) {
        if (!store.visibleInFiles(entry)) return
        if (entry.image) { if (preparePhotos(entry)) openPhotos(); return }
        if (entry.bios) { saved["focus"] = entry.id; importBios(entry); return }
        if (entry.core) { saved["focus"] = entry.id; importCore(entry); return }
        if (entry.game) {
            saved["focus"] = entry.id
            if (entry.name.endsWith(".zip", ignoreCase = true) &&
                (entry.name.startsWith("shader-pack", ignoreCase = true) ||
                    entry.size <= com.ambient.tv.games.GameShaderPackArchive.MAX_ADVANCED_ARCHIVE_BYTES)) {
                openZipOrShader(entry, openGame)
            } else openGame(entry.id)
            return
        }
        if (!entry.directory) { repository.setQueue(_state.value.entries); saved["focus"] = entry.id; play(entry.id, restart); return }
        if (folders.isEmpty()) {
            val source = store.sources().firstOrNull { it.id == entry.sourceId } ?: return
            // Opened from Favorites/Recent: leaving the source root returns to that entry.
            val root = runCatching { access.root(source) }.getOrElse {
                _state.update { it.copy(error = fileError(R.string.files_invalid_source)) }; return
            }
            folders = listOf(FolderLocation(source.id, root, source.name, entry.id))
        }
        if (folders.last().path != entry.path) {
            folders = folders.dropLast(1) + folders.last().copy(visibleLimit = limit) + FolderLocation(entry.sourceId, entry.path, entry.name, entry.id)
        }
        saved["focus"] = null; limit = 300; rememberFolders(); refresh()
    }
    /** Systems of game archives looked into (file id → short system name, "" when unknown). */
    val archiveSystems = androidx.compose.runtime.mutableStateMapOf<String, String>()
    val shaderArchives = androidx.compose.runtime.mutableStateMapOf<String, Boolean>()
    private val archiveLooks = kotlinx.coroutines.sync.Semaphore(2)

    /** Reads the directory of a ZIP/7z (a few small reads at its end) to name the system inside. */
    fun inspectArchive(entry: FileEntry) {
        if (entry.id in archiveSystems) return
        archiveSystems[entry.id] = ""
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            archiveLooks.acquire()
            try {
                val (sourceId, path) = FileKeys.parse(entry.id)
                val source = store.sources().firstOrNull { it.id == sourceId } ?: return@launch
                access.prepare(source)
                if (entry.name.endsWith(".zip", ignoreCase = true) &&
                    entry.size <= com.ambient.tv.games.GameShaderPackArchive.MAX_ADVANCED_ARCHIVE_BYTES) {
                    val shader = access.open(source, path).use(com.ambient.tv.games.GameArchives::looksLikeShaderPack)
                    if (shader) {
                        shaderArchives[entry.id] = true
                        return@launch
                    }
                }
                val system = access.open(source, path).use { media -> com.ambient.tv.games.GameArchives.system(entry.name, media) }
                if (system != null) archiveSystems[entry.id] = system.shortName
            } catch (_: Exception) {
            } finally {
                archiveLooks.release()
            }
        }
    }

    private var openingZip = false

    /** Shader packages share the ZIP extension with ROMs; inspect before game navigation. */
    private fun openZipOrShader(entry: FileEntry, openGame: (String) -> Unit) {
        if (openingZip) return
        openingZip = true
        viewModelScope.launch {
            try {
                val pack = gameData.importShaderPackIfPresent(entry.id, entry.name, entry.size)
                if (pack == null) openGame(entry.id)
                else gameNotice(true, R.string.games_shader_packs_installed, listOf(pack.title))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                gameNotice(false, R.string.games_shader_packs_import_failed, listOf(entry.name))
            } finally {
                openingZip = false
            }
        }
    }

    /** Installs a libretro core file (checked like a download) in app storage. */
    private fun importCore(entry: FileEntry) {
        viewModelScope.launch {
            val result = runCatching { gameData.importCore(entry.id) }
            gameNotice(
                ok = result.isSuccess,
                message = if (result.isSuccess) R.string.game_core_imported else R.string.game_bios_import_failed,
                args = listOf(result.getOrNull()?.name ?: entry.name),
            )
        }
    }

    /**
     * Copies the open folder with its subfolders into app storage: cores, BIOS files and the other
     * files cores read from their system folder (a RetroArch "system" folder, for instance).
     */
    fun importGameData() {
        val location = folders.lastOrNull() ?: return
        if (_state.value.importingGameData) return
        _state.update { it.copy(importingGameData = true) }
        viewModelScope.launch {
            val result = runCatching { gameData.importFolder(FileKeys.key(location.sourceId, location.path)) }
            _state.update { it.copy(importingGameData = false) }
            result.fold(
                onSuccess = { done ->
                    gameNotice(ok = true, message = R.string.game_data_imported, args = listOf(
                        done.bios.toString(), done.verifiedBios.toString(),
                        done.cores.joinToString(", ") { it.name }.ifEmpty { "–" }, done.extras.toString(),
                    ))
                },
                onFailure = { gameNotice(ok = false, message = R.string.game_data_import_failed, args = listOf(location.name)) },
            )
        }
    }

    private fun gameNotice(ok: Boolean, message: Int, args: List<String>) {
        com.ambient.tv.notifications.AppNotifications.post(com.ambient.tv.notifications.AppNotice(
            key = "game-data-import",
            message = message,
            phase = if (ok) com.ambient.tv.notifications.NoticePhase.SUCCESS else com.ambient.tv.notifications.NoticePhase.ERROR,
            kind = com.ambient.tv.notifications.NoticeKind.SETTINGS,
            args = args,
            interruptPlayback = false,
        ))
    }

    /** Copies a console firmware file into the games' system folder and reports whether it is the expected one. */
    private fun importBios(entry: FileEntry) {
        viewModelScope.launch {
            val notice = runCatching { gameBios.import(entry.id) }.fold(
                onSuccess = { result ->
                    com.ambient.tv.notifications.AppNotice(
                        key = "game-bios-import",
                        message = if (result.verified) R.string.game_bios_imported else R.string.game_bios_imported_other,
                        phase = if (result.verified) com.ambient.tv.notifications.NoticePhase.SUCCESS
                            else com.ambient.tv.notifications.NoticePhase.INFO,
                        kind = com.ambient.tv.notifications.NoticeKind.SETTINGS,
                        args = listOf(result.file, result.systems.joinToString(", ")),
                        interruptPlayback = false,
                    )
                },
                onFailure = {
                    com.ambient.tv.notifications.AppNotice(
                        key = "game-bios-import",
                        message = R.string.game_bios_import_failed,
                        phase = com.ambient.tv.notifications.NoticePhase.ERROR,
                        kind = com.ambient.tv.notifications.NoticeKind.SETTINGS,
                        args = listOf(entry.name),
                        interruptPlayback = false,
                    )
                },
            )
            com.ambient.tv.notifications.AppNotifications.post(notice)
        }
    }

    fun up(): Boolean {
        if (folders.isEmpty()) return false
        if (pinnedSourceId != null && folders.size == 1) return false
        saved["focus"] = folders.last().focusId
        folders = folders.dropLast(1); limit = folders.lastOrNull()?.visibleLimit?.coerceAtLeast(300) ?: 300
        rememberFolders(); refresh(); return true
    }
    fun breadcrumb(index: Int) {
        // Jumping up several levels focuses the folder of the path that was left, like repeated Back.
        val left = folders.getOrNull(if (index < 0 && pinnedSourceId != null) 1 else index + 1)
        folders = when {
            index < 0 && pinnedSourceId != null -> folders.take(1)
            index < 0 -> emptyList()
            else -> folders.take(index + 1)
        }
        saved["focus"] = left?.focusId
        limit = folders.lastOrNull()?.visibleLimit?.coerceAtLeast(300) ?: 300; rememberFolders(); refresh()
    }
    fun more() {
        if (_state.value.loading || _state.value.refreshing || !_state.value.more) return
        limit += 300
        if (folders.isNotEmpty()) { folders = folders.dropLast(1) + folders.last().copy(visibleLimit = limit); rememberFolders() }
        refresh()
    }
    fun favorite(entry: FileEntry) {
        viewModelScope.launch {
            val result = com.ambient.tv.util.suspendResult {
                withContext(Dispatchers.IO) {
                    store.awaitReady()
                    store.favorite(entry)
                    if (!store.flush()) throw java.io.IOException("Local favorite could not be committed")
                }
            }
            if (result.isFailure) _state.update { it.copy(error = fileError(R.string.notice_failed)) }
        }
    }
    fun remove(source: FileSource) {
        if (sourceMutationBusy) return
        sourceMutationBusy = true
        val ticket = feedback.begin("files:remove:${source.id}")
        if (BackgroundPlaybackSession.snapshot.value.metadata?.mediaId?.let { runCatching { FileKeys.parse(it).first }.getOrNull() } == source.id) BackgroundPlaybackSession.stop()
        viewModelScope.launch {
          try {
            val result = com.ambient.tv.util.suspendResult {
            withContext(Dispatchers.IO) {
                server.revoke(source.id); store.removeSource(source.id)
                audioTagCache.removeSource(source.id)
                if (source.kind == "local" && store.sources().none { it.treeUri == source.treeUri }) runCatching {
                    context.contentResolver.releasePersistableUriPermission(Uri.parse(source.treeUri), Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            }
            }
            val message = feedback.complete(ticket, OperationFeedback(ticket.key, "browse",
                if (result.isSuccess) R.string.feedback_source_removed_success else R.string.notice_failed,
                if (result.isSuccess) FeedbackPhase.SUCCESS else FeedbackPhase.ERROR,
                detail = result.exceptionOrNull()?.let(::errorMessage), system = "files", subject = source.name,
                delivery = FeedbackDelivery.ACTION))
            if (result.isSuccess) {
                folders = emptyList(); saved["focus"] = null; rememberFolders(); refresh()
                if (source.wireGuard) wireGuardRoute.reconcile()
            } else _state.update { it.copy(error = message) }
          } finally { finishSourceMutation() }
        }
    }
    fun addLocal(uri: Uri, replaceId: String? = null) {
        if (sourceMutationBusy) return
        sourceMutationBusy = true
        val ticket = feedback.begin("files:local:${replaceId ?: "new"}")
        job?.cancel()
        job = viewModelScope.launch {
            val previous = store.sources().firstOrNull { it.id == replaceId }
            var grantAlreadyHeld = true
            var committed = false
            try {
                withContext(Dispatchers.IO) {
                    grantAlreadyHeld = context.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }
                    context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    val source = FileSource(id = replaceId ?: java.util.UUID.randomUUID().toString(), name = context.getString(R.string.files_local_folder), kind = "local", treeUri = uri.toString())
                    val entry = access.stat(source, access.root(source))
                    require(entry.directory)
                    server.revoke(source.id)
                    if (previous != null && previous.treeUri != source.treeUri) store.removeSource(previous.id)
                    store.saveSource(source.copy(name = entry.name.ifBlank { source.name }), null)
                    committed = true
                    if (previous?.kind == "local" && previous.treeUri != source.treeUri && store.sources().none { it.treeUri == previous.treeUri }) runCatching {
                        context.contentResolver.releasePersistableUriPermission(Uri.parse(previous.treeUri), Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                }
                if (replaceId != null && BackgroundPlaybackSession.snapshot.value.metadata?.mediaId?.let { runCatching { FileKeys.parse(it).first }.getOrNull() } == replaceId) BackgroundPlaybackSession.stop()
                if (previous != null && previous.treeUri != uri.toString()) { folders = emptyList(); saved["focus"] = null; rememberFolders() }
                feedback.complete(ticket, OperationFeedback(ticket.key, "browse",
                    if (replaceId == null) R.string.feedback_folder_added else R.string.feedback_folder_updated,
                    FeedbackPhase.SUCCESS, system = "files", delivery = FeedbackDelivery.ACTION))
                refresh()
            } catch (error: Exception) {
                if (!committed && !grantAlreadyHeld) withContext(NonCancellable + Dispatchers.IO) {
                    if (store.sources().none { it.treeUri == uri.toString() }) runCatching {
                        context.contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                }
                if (error is CancellationException) throw error
                val message = feedback.complete(ticket, OperationFeedback(ticket.key, "browse", errorMessage(error),
                    system = "files", delivery = FeedbackDelivery.ACTION))
                _state.update { it.copy(error = message) }
            } finally { finishSourceMutation() }
        }
    }
    fun pickerUnavailable() { _state.update { it.copy(error = fileError(R.string.files_picker_unavailable)) } }
    fun resetEditor() { editorJob?.cancel(); feedback.cancel("editor"); _state.update { it.copy(saving = false, testing = false, editorFeedback = null, keyChallenge = null) } }
    /** The stored password only still belongs to a source whose server and account are unchanged. */
    private fun sameAccount(a: FileSource, b: FileSource) = a.host == b.host && a.port == b.port && a.username == b.username && a.domain == b.domain
    /** Checks connection and read access with the editor's current values; nothing is stored. */
    /** [sshKey]: null keeps the stored key (same account only), "" tests without one. */
    fun testNetwork(source: FileSource, password: String, keepPassword: Boolean, sshKey: String? = null) {
        editorJob?.cancel()
        val ticket = feedback.begin("editor")
        editorJob = viewModelScope.launch {
            _state.update { it.copy(saving = false, testing = true, editorFeedback = null, keyChallenge = null) }
            try {
                val valid = source.validated()
                access.prepare(valid)
                val original = store.sources().firstOrNull { it.id == valid.id }
                val sameAccount = original != null && sameAccount(original, valid)
                val testPassword = if (keepPassword && sameAccount) store.password(original) else password
                val testKey = sshKey ?: if (sameAccount) store.sshKey(original) else ""
                when (valid.kind) {
                    FileKinds.SMB -> access.testSmb(valid, testPassword)
                    FileKinds.WEBDAV -> access.testWebDav(valid, testPassword)
                    FileKinds.SFTP -> access.testSftp(valid, testPassword, testKey)
                    else -> access.testNfs(valid)
                }
                currentCoroutineContext().ensureActive()
                val result = feedback.complete(ticket, OperationFeedback("files:test:${source.id}", "editor:${source.id}",
                    R.string.files_test_ok, FeedbackPhase.SUCCESS, system = "files", subject = source.name,
                    delivery = FeedbackDelivery.NOTIFICATION)) ?: return@launch
                _state.update { it.copy(testing = false, editorFeedback = result) }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                val challenge = serverKeyChallenge(source.id, error)
                val result = feedback.complete(ticket, editorFailure(source, "test", error).copy(delivery = FeedbackDelivery.NOTIFICATION)) ?: return@launch
                _state.update { it.copy(testing = false, editorFeedback = result, keyChallenge = challenge) }
            }
        }
    }
    /** Stores the source as entered without contacting it, so an offline or sleeping NAS can be saved too. */
    fun saveNetwork(source: FileSource, password: String, keepPassword: Boolean, sshKey: String? = null) {
        editorJob?.cancel()
        val ticket = feedback.begin("editor")
        editorJob = viewModelScope.launch {
            _state.update { it.copy(saving = true, testing = false, editorFeedback = null) }
            try {
                val valid = source.validated()
                val original = store.sources().firstOrNull { it.id == valid.id }
                val keepStored = keepPassword && original != null && sameAccount(original, valid)
                if (BackgroundPlaybackSession.snapshot.value.metadata?.mediaId?.let { runCatching { FileKeys.parse(it).first }.getOrNull() } == valid.id) BackgroundPlaybackSession.stop()
                // A key from another account must not follow a changed host/user.
                val storedKey = if (sshKey == null && original != null && !sameAccount(original, valid)) "" else sshKey
                withContext(Dispatchers.IO) { server.revoke(valid.id); store.saveSource(valid, if (keepStored) null else password, storedKey) }
                currentCoroutineContext().ensureActive()
                feedback.complete(ticket, OperationFeedback("files:save:${source.id}", "editor:${source.id}",
                    R.string.notice_source_saved, FeedbackPhase.SUCCESS, system = "files", subject = source.name,
                    delivery = FeedbackDelivery.ACTION)) ?: return@launch
                _state.update { it.copy(saving = false, editorFeedback = null, editorSaved = it.editorSaved + 1) }
                refresh()
                // Drop the route of a source that no longer uses the tunnel (or stop it if unused).
                if (valid.wireGuard || original?.wireGuard == true) wireGuardRoute.reconcile()
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                val result = feedback.complete(ticket, editorFailure(source, "save", error)) ?: return@launch
                _state.update { it.copy(saving = false, editorFeedback = result) }
            }
        }
    }
    private fun serverKeyChallenge(sourceId: String, error: Throwable): ServerKeyChallenge? {
        val chain = generateSequence(error) { it.cause }.take(8).toList()
        chain.filterIsInstance<UnverifiedServerKeyException>().firstOrNull()?.let { return ServerKeyChallenge(sourceId, it.fingerprint, it.certificate, changed = false) }
        chain.filterIsInstance<ServerKeyChangedException>().firstOrNull()?.let { return ServerKeyChallenge(sourceId, it.fingerprint, it.certificate, changed = true) }
        return null
    }

    /** SSH private keys load the same ways as WireGuard configs: device/USB, Files sources, document picker. */
    internal fun sshKeyImportSource(editingId: String, onKey: (String?) -> Unit) = com.ambient.tv.ui.settings.TextFileImportSource(
        sources = textFiles.sources(excludeId = editingId),
        deviceRoots = textFiles.deviceRoots(),
        hasDeviceAccess = textFiles::hasDeviceAccess,
        root = textFiles::root,
        listDevice = { path -> textFiles.listDevice(path, ::isSshKeyFile, includeHidden = true) },
        listRemote = { source, path -> textFiles.listRemote(source, path, ::isSshKeyFile) },
        pickDevice = { path -> loadSshKey(onKey) { textFiles.readDevice(path, SSH_KEY_LIMIT) } },
        pickRemote = { source, path -> loadSshKey(onKey) { textFiles.readRemote(source, path, SSH_KEY_LIMIT) } },
    )

    fun hasSshKey(source: FileSource): Boolean = source.kind == FileKinds.SFTP && runCatching { store.sshKey(source).isNotBlank() }.getOrDefault(false)

    fun loadSshKeyUri(uri: android.net.Uri, onKey: (String?) -> Unit) = loadSshKey(onKey) { textFiles.readUri(uri, SSH_KEY_LIMIT) }

    private fun loadSshKey(onKey: (String?) -> Unit, read: suspend () -> String) {
        viewModelScope.launch {
            val key = com.ambient.tv.util.suspendResult { read().trim() }.getOrNull()?.takeIf(::looksLikePrivateKey)
            onKey(key)
        }
    }

    private fun editorFailure(source: FileSource, operation: String, error: Throwable): OperationFeedback {
        val message = errorMessage(error)
        return OperationFeedback("files:$operation:${source.id}", "editor:${source.id}", message,
            system = "files", subject = source.name, delivery = if (message == R.string.files_invalid_source)
                FeedbackDelivery.INLINE else FeedbackDelivery.CONTEXTUAL)
    }
    /**
     * Manual wake press. While the source's machine is already waking (this press or any other
     * system), a repeat press is ignored: the running wake, its loading state and the shared
     * wake card stay as they are instead of being cancelled and restarted.
     */
    fun wake(source: FileSource) {
        if (wake.isMachineWaking(source)) return
        job?.cancel()
        _state.update { it.copy(loading = true, error = null) }
        job = viewModelScope.launch {
            try {
                access.prepare(source.copy(wolAuto = false))
                if (wake.wakeAndWait(source, manual = true)) openSource(source)
                // Another caller started waking this machine in between: its card covers it.
                else _state.update { it.copy(loading = false) }
            }
            catch (error: Exception) {
                if (error is CancellationException) {
                    _state.update { it.copy(loading = false, error = null) }
                    throw error
                }
                _state.update { it.copy(loading = false, error = fileError(if (error is WireGuardUnavailableException) R.string.files_wireguard_error else R.string.files_wake_timeout)) }
            }
        }
    }
    fun cancelLoading() { job?.cancel(); cancelMusicLoading(); _state.update { it.copy(loading = false, refreshing = false, error = null, revision = it.revision + 1) } }
    companion object {
        /** Larger folders are not album folders; their files keep their names. */
        private const val MAX_TAGGED_FILES = 300
        fun errorMessage(error: Throwable): Int {
            val chain = generateSequence(error) { it.cause }.take(8).toList()
            return when {
                chain.any { it is WireGuardUnavailableException } -> R.string.files_wireguard_error
                chain.any { it is UnverifiedServerKeyException } -> R.string.files_server_key_unconfirmed
                chain.any { it is ServerKeyChangedException } -> R.string.files_server_key_changed
                chain.any { it is IllegalArgumentException } -> R.string.files_invalid_source
                chain.any { it is SecurityException || it.message.orEmpty().contains("STATUS_LOGON_FAILURE") || it.message.orEmpty().contains("STATUS_ACCESS_DENIED") } -> R.string.files_permission_error
                else -> R.string.files_connection_error
            }
        }
    }
}
