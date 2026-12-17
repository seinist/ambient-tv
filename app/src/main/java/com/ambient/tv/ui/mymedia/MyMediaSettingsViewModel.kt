package com.ambient.tv.ui.mymedia

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ambient.tv.R
import com.ambient.tv.data.files.FileAccess
import com.ambient.tv.data.files.FileEntry
import com.ambient.tv.data.files.FileSource
import com.ambient.tv.data.files.FileStore
import com.ambient.tv.data.mymedia.Library
import com.ambient.tv.data.mymedia.LibraryType
import com.ambient.tv.data.mymedia.MatchState
import com.ambient.tv.data.mymedia.MyMediaDatabase
import com.ambient.tv.data.mymedia.MyMediaEditing
import com.ambient.tv.data.mymedia.MyMediaKeys
import com.ambient.tv.data.mymedia.MyMediaLibraries
import com.ambient.tv.data.mymedia.MyMediaRepository
import com.ambient.tv.data.mymedia.MyMediaSettings
import com.ambient.tv.data.mymedia.MyMediaWork
import com.ambient.tv.data.mymedia.args
import com.ambient.tv.data.mymedia.artwork.MyMediaArtworkImporter
import com.ambient.tv.data.mymedia.list
import com.ambient.tv.data.mymedia.maintenance.LibraryCleaner
import com.ambient.tv.data.mymedia.scrape.TmdbClient
import com.ambient.tv.domain.model.MetadataMatch
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** One entry of the "Not recognized" list (plan section 6.4). */
data class UnrecognizedEntry(val key: String, val title: String, val year: Int?, val file: String?, val state: MatchState, val score: Int?)

data class MyMediaSettingsState(
    val libraries: List<Library> = emptyList(),
    val sources: List<FileSource> = emptyList(),
    val work: MyMediaWork.State = MyMediaWork.State(),
    val tmdbConfigured: Boolean = false,
    val artworkBytes: Long = 0,
    /** Libraries left out of the sidebar submenu, Home and search. */
    val hiddenSections: Set<String> = emptySet(),
    // Folder picker
    val pickerSource: FileSource? = null,
    val pickerPath: List<Pair<String, String>> = emptyList(),
    val pickerFolders: List<FileEntry> = emptyList(),
    val pickerLoading: Boolean = false,
    val pickerError: String? = null,
    // Not recognized
    val unrecognized: List<UnrecognizedEntry> = emptyList(),
    val matches: List<MetadataMatch> = emptyList(),
    val matchesLoading: Boolean = false,
    // Cleanup
    val cleanupPreview: LibraryCleaner.Preview? = null,
    val cleanupRunning: Boolean = false,
    val message: String? = null,
    val error: String? = null,
)

@HiltViewModel
class MyMediaSettingsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val libraries: MyMediaLibraries,
    private val database: MyMediaDatabase,
    val settings: MyMediaSettings,
    private val work: MyMediaWork,
    private val files: FileStore,
    private val access: FileAccess,
    private val artwork: MyMediaArtworkImporter,
    private val cleaner: LibraryCleaner,
    private val editing: MyMediaEditing,
    private val repository: MyMediaRepository,
    private val tmdb: TmdbClient,
    private val preferences: com.ambient.tv.data.local.AppPreferences,
) : ViewModel() {
    private val mutable = MutableStateFlow(MyMediaSettingsState(sources = files.sources(), tmdbConfigured = tmdb.configured,
        hiddenSections = preferences.myMediaHiddenSectionKeys))
    val state: StateFlow<MyMediaSettingsState> = mutable.asStateFlow()
    private var pickerJob: Job? = null
    private var matchJob: Job? = null

    init {
        // A scan changes the revision for every entry: reload once things settle.
        viewModelScope.launch { database.revision.collectLatest { revision -> if (revision > 0) delay(400); reload() } }
        viewModelScope.launch { work.state.collect { state -> mutable.update { it.copy(work = state) } } }
        viewModelScope.launch { files.revision.collect { mutable.update { it.copy(sources = files.sources()) } } }
    }

    private suspend fun reload() {
        val list = runCatching { libraries.libraries() }.getOrDefault(emptyList())
        val bytes = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { artwork.usedBytes() }
        mutable.update { it.copy(libraries = list, artworkBytes = bytes, tmdbConfigured = tmdb.configured) }
        if (list.isNotEmpty()) work.start()
    }

    // ---- folder picker -------------------------------------------------------------------------

    fun pickSource(source: FileSource) {
        val root = access.root(source)
        mutable.update { it.copy(pickerSource = source, pickerPath = listOf(root to source.name), pickerFolders = emptyList(), pickerError = null) }
        browse(source, root)
    }

    /** A USB drive or another device folder chosen with the system picker. */
    fun addLocalSource(uri: Uri) {
        runCatching {
            files.sources().firstOrNull { it.kind == "local" && it.treeUri == uri.toString() }?.let { pickSource(it); return }
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            val name = uri.lastPathSegment?.substringAfterLast(':')?.takeIf(String::isNotBlank) ?: context.getString(R.string.my_media_title)
            val source = FileSource(name = name.take(160), kind = "local", treeUri = uri.toString(), showInFiles = false)
            files.saveSource(source, null)
            mutable.update { it.copy(sources = files.sources()) }
            pickSource(source)
        }.onFailure { error -> mutable.update { it.copy(pickerError = error.message ?: context.getString(R.string.my_media_error_generic)) } }
    }

    fun enterFolder(entry: FileEntry) {
        val source = mutable.value.pickerSource ?: return
        mutable.update { it.copy(pickerPath = it.pickerPath + (entry.path to entry.name)) }
        browse(source, entry.path)
    }

    /** False when already at the source's top: the caller closes the picker. */
    fun folderUp(): Boolean {
        val state = mutable.value
        val source = state.pickerSource ?: return false
        if (state.pickerPath.size <= 1) return false
        val path = state.pickerPath.dropLast(1)
        mutable.update { it.copy(pickerPath = path) }
        browse(source, path.last().first)
        return true
    }

    fun closePicker() {
        pickerJob?.cancel()
        mutable.update { it.copy(pickerSource = null, pickerPath = emptyList(), pickerFolders = emptyList(), pickerLoading = false, pickerError = null) }
    }

    private fun browse(source: FileSource, path: String) {
        pickerJob?.cancel()
        pickerJob = viewModelScope.launch {
            mutable.update { it.copy(pickerLoading = true, pickerError = null) }
            try {
                val listing = access.list(source, path, 500) { false }
                mutable.update { it.copy(pickerFolders = listing.entries.filter(FileEntry::directory), pickerLoading = false) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                mutable.update { it.copy(pickerFolders = emptyList(), pickerLoading = false,
                    pickerError = com.ambient.tv.ui.files.FilesViewModel.errorMessage(error).let(context::getString)) }
            }
        }
    }

    /** The picked folder as a new library, scanned right away (plan section 5.1 step 5). */
    fun createLibrary(type: LibraryType, name: String, singleShow: Boolean, preferLocal: Boolean, language: String?) {
        val source = mutable.value.pickerSource ?: return
        val path = mutable.value.pickerPath.lastOrNull()?.first ?: return
        viewModelScope.launch {
            val libraryId = libraries.create(name, type, language, preferLocal)
            libraries.addDefaultHomeRows()
            val rootId = libraries.addRoot(libraryId, source.id, path, singleShow = singleShow)
            closePicker()
            work.start()
            work.scanRoot(rootId)
            mutable.update { it.copy(message = context.getString(R.string.my_media_library_created)) }
        }
    }

    /** The picked folder added to an existing library. */
    fun addFolder(libraryId: Long, singleShow: Boolean) {
        val source = mutable.value.pickerSource ?: return
        val path = mutable.value.pickerPath.lastOrNull()?.first ?: return
        viewModelScope.launch {
            val rootId = libraries.addRoot(libraryId, source.id, path, singleShow = singleShow)
            closePicker()
            work.scanRoot(rootId)
        }
    }

    fun setSectionVisible(libraryId: Long, visible: Boolean) {
        val key = com.ambient.tv.data.mymedia.MyMediaKeys.section(libraryId)
        val hidden = preferences.myMediaHiddenSectionKeys.let { if (visible) it - key else it + key }
        preferences.myMediaHiddenSectionKeys = hidden
        mutable.update { it.copy(hiddenSections = hidden) }
    }

    fun removeFolder(rootId: Long) = viewModelScope.launch { libraries.removeRoot(rootId); repository.invalidateCaches() }
    fun removeLibrary(libraryId: Long) = viewModelScope.launch { libraries.remove(libraryId); repository.invalidateCaches() }
    fun rename(libraryId: Long, name: String) = viewModelScope.launch { libraries.update(libraryId, name = name) }
    fun setLanguage(libraryId: Long, language: String) = viewModelScope.launch { libraries.update(libraryId, language = language) }
    fun setPreferLocal(libraryId: Long, value: Boolean) = viewModelScope.launch { libraries.update(libraryId, preferLocal = value) }
    fun setAutoUpdate(libraryId: Long, value: Boolean) = viewModelScope.launch { libraries.update(libraryId, autoUpdate = value) }

    fun updateNow(libraryId: Long? = null) = work.updateNow(libraryId)
    fun cancelUpdate() = work.cancel()

    // ---- settings ------------------------------------------------------------------------------

    fun set(update: MyMediaSettings.() -> Unit) {
        settings.update()
        repository.invalidateCaches()
    }

    fun clearArtwork() = viewModelScope.launch {
        val freed = artwork.clear()
        repository.invalidateCaches()
        val bytes = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { artwork.usedBytes() }
        mutable.update { it.copy(artworkBytes = bytes,
            message = context.getString(R.string.my_media_artwork_cleared, android.text.format.Formatter.formatShortFileSize(context, freed))) }
    }

    /** "Reload all metadata": every entry recognized via TMDB is fetched again; locks stay. */
    fun reloadAllMetadata() = viewModelScope.launch {
        database.write { db ->
            db.execSQL("UPDATE movie SET scraped_at=NULL, next_scrape_at=NULL, scrape_attempts=0 WHERE match_state='matched' AND match_source<>'manual'")
            db.execSQL("UPDATE show SET scraped_at=NULL, next_scrape_at=NULL, scrape_attempts=0 WHERE match_state='matched' AND match_source<>'manual'")
            db.execSQL("UPDATE movie SET next_scrape_at=NULL WHERE match_state='pending'")
            db.execSQL("UPDATE show SET next_scrape_at=NULL WHERE match_state='pending'")
            // Albums MusicBrainz did not know are asked again.
            db.execSQL("UPDATE album SET mbid=NULL WHERE mbid=''")
        }
        work.scrapeNow(reloadMetadata = true)
    }

    // ---- not recognized ------------------------------------------------------------------------

    fun loadUnrecognized(libraryId: Long) = viewModelScope.launch {
        val entries = database.read { db ->
            listOf("movie" to MyMediaKeys.Kind.MOVIE, "show" to MyMediaKeys.Kind.SHOW).flatMap { (table, kind) ->
                val file = if (table == "movie") "(SELECT f.path FROM movie_file mf JOIN media_file f ON f.id=mf.file_id WHERE mf.movie_id=o.id LIMIT 1)"
                    else "(SELECT path FROM show_folder sf WHERE sf.show_id=o.id LIMIT 1)"
                db.list("SELECT o.id, o.title, o.year, o.match_state, o.match_score, $file AS file FROM $table o WHERE o.library_id=? AND o.match_state IN ('uncertain','unmatched') ORDER BY o.title",
                    args(libraryId)) { c ->
                    UnrecognizedEntry(MyMediaKeys.key(kind, c.getLong(0)), c.getString(1), if (c.isNull(2)) null else c.getInt(2),
                        if (c.isNull(5)) null else c.getString(5), MatchState.of(c.getString(3)), if (c.isNull(4)) null else c.getInt(4))
                }
            }
        }
        mutable.update { it.copy(unrecognized = entries, matches = emptyList()) }
    }

    fun searchMatches(key: String, title: String?, year: Int?) {
        matchJob?.cancel()
        matchJob = viewModelScope.launch {
            mutable.update { it.copy(matchesLoading = true, matches = emptyList(), error = null) }
            editing.searchMatches(key, title, year)
                .onSuccess { found -> mutable.update { it.copy(matches = found, matchesLoading = false) } }
                .onFailure { error -> mutable.update { it.copy(matchesLoading = false, error = errorText(error)) } }
        }
    }

    fun applyMatch(key: String, match: MetadataMatch, libraryId: Long) = viewModelScope.launch {
        clearMatches()
        editing.applyMatch(key, match).onFailure { error ->
            mutable.update { it.copy(error = errorText(error)) }
            return@launch
        }
        repository.invalidateCaches()
        loadUnrecognized(libraryId)
        work.scrapeNow()
    }

    fun ignore(key: String, libraryId: Long) = viewModelScope.launch {
        clearMatches()
        editing.ignore(key).onFailure { error -> mutable.update { it.copy(error = errorText(error)) } }
        repository.invalidateCaches()
        loadUnrecognized(libraryId)
    }

    fun searchAgain(key: String, libraryId: Long) = viewModelScope.launch {
        clearMatches()
        editing.searchAgain(key)
            .onFailure { error -> mutable.update { it.copy(error = errorText(error)) } }
            .onSuccess { repository.invalidateCaches() }
        loadUnrecognized(libraryId)
    }

    fun clearMatches() {
        matchJob?.cancel()
        mutable.update { it.copy(matches = emptyList(), matchesLoading = false, error = null) }
    }

    // ---- cleanup -------------------------------------------------------------------------------

    fun previewCleanup() = viewModelScope.launch {
        mutable.update { it.copy(cleanupRunning = true, cleanupPreview = null) }
        runCatching { cleaner.preview() }
            .onSuccess { preview -> mutable.update { it.copy(cleanupPreview = preview, cleanupRunning = false) } }
            .onFailure { error -> if (error is CancellationException) throw error; mutable.update { it.copy(cleanupRunning = false, error = errorText(error)) } }
    }

    fun confirmCleanup() = viewModelScope.launch {
        val preview = mutable.value.cleanupPreview ?: return@launch
        mutable.update { it.copy(cleanupRunning = true) }
        runCatching { cleaner.clean(preview) }
            .onSuccess { removed -> repository.invalidateCaches(); mutable.update { it.copy(cleanupRunning = false, cleanupPreview = null,
                message = context.resources.getQuantityString(R.plurals.my_media_cleanup_done, removed, removed)) } }
            .onFailure { error -> if (error is CancellationException) throw error; mutable.update { it.copy(cleanupRunning = false, error = errorText(error)) } }
    }

    fun dismissCleanup() = mutable.update { it.copy(cleanupPreview = null) }
    fun dismissMessage() = mutable.update { it.copy(message = null, error = null) }

    private fun errorText(error: Throwable): String = when (error) {
        is com.ambient.tv.data.mymedia.scrape.TmdbFailure.Credentials -> context.getString(R.string.my_media_tmdb_missing)
        is java.io.IOException -> context.getString(R.string.my_media_error_network)
        else -> error.message ?: context.getString(R.string.my_media_error_generic)
    }
}
