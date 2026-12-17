package com.ambient.tv.ui.mymedia

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ambient.tv.R
import com.ambient.tv.data.files.FileAccess
import com.ambient.tv.data.files.FileEntry
import com.ambient.tv.data.files.FileKinds
import com.ambient.tv.data.files.FileSource
import com.ambient.tv.data.files.FileStore
import com.ambient.tv.data.mymedia.MyMediaRepository
import com.ambient.tv.data.mymedia.MyMediaWork
import com.ambient.tv.data.mymedia.kodi.KodiBackup
import com.ambient.tv.data.mymedia.kodi.KodiBackupAnalyzer
import com.ambient.tv.data.mymedia.kodi.KodiConfigReader
import com.ambient.tv.data.mymedia.kodi.KodiGameImporter
import com.ambient.tv.data.mymedia.kodi.KodiMusicImporter
import com.ambient.tv.data.mymedia.kodi.KodiPathMapper
import com.ambient.tv.data.mymedia.kodi.KodiPaths
import com.ambient.tv.data.mymedia.kodi.KodiVideoImporter
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The steps of the Kodi takeover (plan section 11.2). */
enum class KodiStep { INFO, PICK, ANALYZING, SUMMARY, MAPPING, OPTIONS, IMPORTING, RESULT }

/** One library folder of the Kodi library and where Ambient finds it. */
data class KodiRootRow(
    val root: KodiVideoImporter.Root,
    val target: KodiPathMapper.Target?,
    val suggestion: KodiPathMapper.SourceSuggestion?,
    /** passwords.xml has credentials for this server; they are only used after the user agrees. */
    val hasCredentials: Boolean,
    val skipped: Boolean = false,
    /** Sample check of the mapped folder: null not checked yet, false offline (imported all the same). */
    val reachable: Boolean? = null,
)

data class KodiImportState(
    val step: KodiStep = KodiStep.INFO,
    val sources: List<FileSource> = emptyList(),
    val pickSource: FileSource? = null,
    val pickPath: List<Pair<String, String>> = emptyList(),
    val pickFolders: List<FileEntry> = emptyList(),
    val candidates: List<KodiBackupAnalyzer.Candidate> = emptyList(),
    val loading: Boolean = false,
    val analysis: KodiBackupAnalyzer.Analysis? = null,
    val roots: List<KodiRootRow> = emptyList(),
    val useCredentials: Boolean = false,
    val options: KodiVideoImporter.Options = KodiVideoImporter.Options(),
    val importMusic: Boolean = true,
    val importGames: Boolean = true,
    val libraryExists: Boolean = false,
    val progress: String? = null,
    val result: KodiVideoImporter.Summary? = null,
    val musicResult: KodiMusicImporter.Summary? = null,
    val gamesResult: KodiGameImporter.Summary? = null,
    val error: String? = null,
)

@HiltViewModel
class KodiImportViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val files: FileStore,
    private val access: FileAccess,
    private val analyzer: KodiBackupAnalyzer,
    private val video: KodiVideoImporter,
    private val music: KodiMusicImporter,
    private val games: KodiGameImporter,
    private val libraries: com.ambient.tv.data.mymedia.MyMediaLibraries,
    private val work: MyMediaWork,
    private val repository: MyMediaRepository,
) : ViewModel() {
    private val mutable = MutableStateFlow(KodiImportState(sources = files.sources()))
    val state: StateFlow<KodiImportState> = mutable.asStateFlow()
    private var job: Job? = null
    private var backup: KodiBackup? = null
    private var stageDir: java.io.File? = null

    private fun releaseBackup() {
        val opened = backup
        val stage = stageDir
        backup = null
        stageDir = null
        if (opened != null || stage != null) {
            Dispatchers.IO.dispatch(kotlin.coroutines.EmptyCoroutineContext, Runnable {
                val _ = runCatching { opened?.close() }
                stage?.deleteRecursively()
            })
        }
    }

    fun start() = mutable.update { it.copy(step = KodiStep.PICK, sources = files.sources(), error = null) }

    fun back(): Boolean {
        val state = mutable.value
        when (state.step) {
            KodiStep.PICK -> if (state.pickSource != null) {
                if (state.pickPath.size > 1) { val path = state.pickPath.dropLast(1); mutable.update { it.copy(pickPath = path) }; browse(state.pickSource, path.last().first) }
                else mutable.update { it.copy(pickSource = null, pickPath = emptyList(), pickFolders = emptyList(), candidates = emptyList()) }
            } else mutable.update { it.copy(step = KodiStep.INFO) }
            KodiStep.SUMMARY -> {
                releaseBackup()
                mutable.update { it.copy(step = KodiStep.PICK, analysis = null, roots = emptyList(), useCredentials = false) }
            }
            KodiStep.MAPPING -> mutable.update { it.copy(step = KodiStep.SUMMARY) }
            KodiStep.OPTIONS -> mutable.update { it.copy(step = KodiStep.MAPPING) }
            KodiStep.ANALYZING, KodiStep.IMPORTING -> return true
            else -> return false
        }
        return true
    }

    // ---- step 1: pick the backup ----------------------------------------------------------------

    fun pickSource(source: FileSource) {
        val root = access.root(source)
        mutable.update { it.copy(pickSource = source, pickPath = listOf(root to source.name)) }
        browse(source, root)
    }

    fun addLocalSource(uri: Uri) {
        runCatching {
            context.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            val existing = files.sources().firstOrNull { it.kind == "local" && it.treeUri == uri.toString() }
            val source = existing ?: FileSource(name = (uri.lastPathSegment?.substringAfterLast(':')?.ifBlank { null } ?: "Kodi").take(160),
                kind = "local", treeUri = uri.toString(), showInFiles = false).also { files.saveSource(it, null) }
            mutable.update { it.copy(sources = files.sources()) }
            pickSource(source)
        }.onFailure { error -> mutable.update { it.copy(error = error.message) } }
    }

    fun enter(folder: FileEntry) {
        val source = mutable.value.pickSource ?: return
        mutable.update { it.copy(pickPath = it.pickPath + (folder.path to folder.name)) }
        browse(source, folder.path)
    }

    private fun browse(source: FileSource, path: String) {
        job?.cancel()
        job = viewModelScope.launch {
            mutable.update { it.copy(loading = true, error = null, candidates = emptyList()) }
            try {
                access.prepare(source)
                val folders = access.list(source, path, 2_000) { false }.entries.filter(FileEntry::directory)
                val found = analyzer.locate(source, path)
                mutable.update { it.copy(pickFolders = folders, candidates = found, loading = false) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                mutable.update { it.copy(loading = false, pickFolders = emptyList(), error = context.getString(com.ambient.tv.ui.files.FilesViewModel.errorMessage(error))) }
            }
        }
    }

    // ---- step 2: analyse ------------------------------------------------------------------------

    fun choose(candidate: KodiBackupAnalyzer.Candidate) {
        val source = mutable.value.pickSource ?: return
        job?.cancel()
        job = viewModelScope.launch {
            mutable.update { it.copy(step = KodiStep.ANALYZING, error = null) }
            releaseBackup()
            var opened: KodiBackup? = null
            var staged: java.io.File? = null
            try {
                val analysis = withContext(Dispatchers.IO) {
                    val archive = analyzer.open(source, candidate)
                    opened = archive
                    analyzer.analyse(archive).also { staged = it.stageDir }
                }
                showAnalysis(analysis)
                backup = opened
                stageDir = staged
            } catch (error: Throwable) {
                withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
                    val _ = runCatching { opened?.close() }
                    staged?.deleteRecursively()
                }
                if (error is CancellationException || error !is Exception) throw error
                mutable.update { it.copy(step = KodiStep.PICK, error = context.getString(R.string.kodi_error_unreadable)) }
            }
        }
    }

    fun chooseProfile(profileId: Int) {
        val opened = backup ?: return
        val stage = stageDir ?: return
        job?.cancel()
        job = viewModelScope.launch {
            mutable.update { it.copy(step = KodiStep.ANALYZING) }
            runCatching { withContext(Dispatchers.IO) { analyzer.analyseStaged(opened, stage, profileId) } }
                .onSuccess { showAnalysis(it) }
                .onFailure { error -> if (error is CancellationException) throw error; mutable.update { it.copy(step = KodiStep.SUMMARY, error = context.getString(R.string.kodi_error_unreadable)) } }
        }
    }

    private suspend fun showAnalysis(analysis: KodiBackupAnalyzer.Analysis) {
        val rows = withContext(Dispatchers.IO) { rootRows(analysis) }
        val libraryExists = libraries.libraries().isNotEmpty()
        mutable.update { it.copy(step = KodiStep.SUMMARY, analysis = analysis, roots = rows, libraryExists = libraryExists,
            options = KodiVideoImporter.Options(), useCredentials = false, error = null,
            importMusic = analysis.musicDb != null && !analysis.problems.contains(KodiBackupAnalyzer.Problem.MYSQL_MUSIC),
            importGames = analysis.hasSaveFiles || analysis.hasSavestates || analysis.sources.any { s -> s.section == "games" }) }
    }

    private fun mapper(analysis: KodiBackupAnalyzer.Analysis) = KodiPathMapper(files.sources(), analysis.advanced.substitutions)

    private fun rootRows(analysis: KodiBackupAnalyzer.Analysis): List<KodiRootRow> {
        val mapper = mapper(analysis)
        val videoRoots = if (analysis.blocking) emptyList() else video.roots(analysis, mapper)
        // Music and game sources are mapped in the same list, so their sources can be created too.
        fun extra(section: String, content: String) = analysis.sources.filter { it.section == section }
            .flatMap { source -> source.paths.flatMap(KodiPaths::multipathMembers).map { it to source.name } }
            .distinctBy { it.first }
            .map { (path, name) -> KodiVideoImporter.Root(path, content, name, 0, singleShow = false, noUpdate = false, unsupported = mapper.unsupported(path)) }
        val musicRoots = if (analysis.musicDb != null && KodiBackupAnalyzer.Problem.MYSQL_MUSIC !in analysis.problems) extra("music", "music") else emptyList()
        return (videoRoots + musicRoots + extra("games", "games")).map { root ->
            val url = KodiPaths.parse(KodiPaths.substitute(KodiPaths.stripOptions(root.kodiPath), analysis.advanced.substitutions))
            val credentials = url?.let { KodiConfigReader.credentialsFor(it, analysis.passwords) }
            KodiRootRow(root, if (root.unsupported == null) mapper.map(root.kodiPath) else null,
                mapper.suggest(root.kodiPath, root.name, credentials), hasCredentials = credentials != null)
        }
    }

    fun toMapping() {
        mutable.update { it.copy(step = KodiStep.MAPPING) }
        sample()
    }

    /** Sample check (plan 11.2 step 3): the mapped folders are listed; an offline one is still imported. */
    private fun sample() {
        viewModelScope.launch {
            val sources = files.sources()
            mutable.value.roots.filter { it.target != null && it.reachable == null }.forEach { row ->
                val target = row.target ?: return@forEach
                val source = sources.firstOrNull { it.id == target.sourceId }
                val reachable = source != null && runCatching {
                    withContext(Dispatchers.IO) { access.prepare(source); access.list(source, target.path, 5) { true } }
                }.onFailure { if (it is CancellationException) throw it }.isSuccess
                mutable.update { state -> state.copy(roots = state.roots.map { if (it.root.kodiPath == row.root.kodiPath && it.target == target) it.copy(reachable = reachable) else it }) }
            }
        }
    }

    /** Remaps every root after a source was created or chosen. */
    private fun remap() {
        val analysis = mutable.value.analysis ?: return
        viewModelScope.launch {
            // Host names are compared by address: name lookups stay off the main thread.
            val sources = files.sources()
            val rows = mutable.value.roots
            val targets = withContext(Dispatchers.IO) {
                val mapper = mapper(analysis)
                rows.map { row ->
                    row.target?.takeIf { target -> sources.any { it.id == target.sourceId } }
                        ?: if (row.root.unsupported == null) mapper.map(row.root.kodiPath) else null
                }
            }
            mutable.update { state -> if (state.analysis !== analysis) state else state.copy(sources = files.sources(), roots = state.roots.map { row ->
                val index = rows.indexOfFirst { it.root == row.root }
                val target = if (index >= 0 && !row.skipped && rows[index].target == row.target) targets[index] else row.target
                if (target == row.target) row else row.copy(target = target, reachable = null)
            }) }
            sample()
        }
    }

    fun setUseCredentials(value: Boolean) = mutable.update { it.copy(useCredentials = value) }

    /** "Create": a Files source from the Kodi path, with Kodi's credentials only after the user agreed. */
    fun createSource(row: KodiRootRow) {
        val analysis = mutable.value.analysis ?: return
        val suggestion = row.suggestion ?: return
        runCatching {
            val url = KodiPaths.parse(KodiPaths.substitute(KodiPaths.stripOptions(row.root.kodiPath), analysis.advanced.substitutions))
            val credentials = url?.let { KodiConfigReader.credentialsFor(it, analysis.passwords) }
            val useCredentials = mutable.value.useCredentials
            val source = FileSource(name = suggestion.name.take(160), kind = suggestion.kind, host = suggestion.host, port = suggestion.port,
                share = suggestion.share, username = if (useCredentials) suggestion.username else "", domain = if (useCredentials) suggestion.domain else "",
                guest = suggestion.kind == "smb" && (!useCredentials || suggestion.username.isBlank()), secure = suggestion.secure)
            files.saveSource(source, if (useCredentials) credentials?.password else null)
            mutable.update { state -> state.copy(roots = state.roots.map {
                if (it.root.kodiPath == row.root.kodiPath) it.copy(skipped = false) else it
            }) }
            remap()
        }.onFailure { error -> mutable.update { it.copy(error = error.message ?: context.getString(R.string.my_media_error_generic)) } }
    }

    /**
     * Manual assignment: a USB drive whose id changed after formatting, or a server reached under
     * another name. The folder keeps its place below the volume or share.
     */
    fun assign(row: KodiRootRow, source: FileSource) {
        val analysis = mutable.value.analysis ?: return
        val kodiPath = KodiPaths.substitute(KodiPaths.stripOptions(row.root.kodiPath), analysis.advanced.substitutions).replace('\\', '/')
        val url = KodiPaths.parse(kodiPath)
        val path = if (source.kind == FileKinds.LOCAL) {
            val volume = (KodiPathMapper.treeRoot(source) ?: access.root(source)).substringBefore(':')
            volume + ":" + (KodiPaths.androidVolume(kodiPath)?.second ?: url?.path).orEmpty().trim('/')
        } else when (url?.scheme) {
            "smb" -> below(url.afterShare.orEmpty().trim('/'), source.rootPath.trim('/'))
            null -> KodiPaths.androidVolume(kodiPath)?.second.orEmpty().trim('/')
            else -> below(url.path.orEmpty().trim('/'), source.share.trim('/'))
        }
        mutable.update { state -> state.copy(roots = state.roots.map { if (it.root.kodiPath == row.root.kodiPath) it.copy(target = KodiPathMapper.Target(source.id, path), reachable = null, skipped = false) else it }) }
        sample()
    }

    /** [path] relative to [prefix] by whole folder names ("Media2" is not below "Media"); unchanged when not below. */
    private fun below(path: String, prefix: String): String = when {
        prefix.isEmpty() -> path
        path.equals(prefix, ignoreCase = true) -> ""
        path.startsWith("$prefix/", ignoreCase = true) -> path.substring(prefix.length + 1)
        else -> path
    }

    fun skip(row: KodiRootRow) = mutable.update { state -> state.copy(roots = state.roots.map { if (it.root.kodiPath == row.root.kodiPath) it.copy(target = null, reachable = null, skipped = true) else it }) }

    fun toOptions() = mutable.update { it.copy(step = KodiStep.OPTIONS) }

    fun setOptions(options: KodiVideoImporter.Options) = mutable.update { it.copy(options = options) }
    fun setImportMusic(value: Boolean) = mutable.update { it.copy(importMusic = value) }
    fun setImportGames(value: Boolean) = mutable.update { it.copy(importGames = value) }

    // ---- step 5: import ---------------------------------------------------------------------------

    fun runImport() {
        val state = mutable.value
        val analysis = state.analysis ?: return
        job?.cancel()
        job = viewModelScope.launch {
            mutable.update { it.copy(step = KodiStep.IMPORTING, progress = context.getString(R.string.kodi_progress_metadata, 0, 0), error = null) }
            try {
                val mapper = mapper(analysis)
                val decisions = state.roots.associate { it.root.kodiPath to it.target }
                var result: KodiVideoImporter.Summary? = null
                if (!analysis.blocking) {
                    // Off the main thread: Kodi's databases are opened and host names looked up here.
                    result = withContext(Dispatchers.IO) {
                        video.import(analysis, state.roots.map { it.root }, decisions, mapper, state.options) { progress ->
                            mutable.update { it.copy(progress = context.getString(
                                if (progress.phase == 1) R.string.kodi_progress_metadata else R.string.kodi_progress_images, progress.done, progress.total)) }
                        }
                    }
                }
                val failures = mutableListOf<String>()
                val musicResult = if (state.importMusic && analysis.musicDb != null) {
                    mutable.update { it.copy(progress = context.getString(R.string.kodi_progress_music)) }
                    runCatching { withContext(Dispatchers.IO) { music.import(analysis, mapper, state.options.replace, decisions,
                        watched = state.options.watched, images = state.options.images) } }.onFailure {
                        if (it is CancellationException) throw it
                        failures += context.getString(R.string.my_media_type_music)
                    }.getOrNull()
                } else null
                val gamesResult = if (state.importGames) {
                    mutable.update { it.copy(progress = context.getString(R.string.kodi_progress_games)) }
                    runCatching { games.import(analysis, mapper, decisions) }.onFailure {
                        if (it is CancellationException) throw it
                        failures += context.getString(R.string.kodi_option_games)
                    }.getOrNull()
                } else null
                repository.invalidateCaches()
                if (libraries.libraries().isNotEmpty()) libraries.addDefaultHomeRows()
                val imported = result?.libraryIds.orEmpty() + listOfNotNull(musicResult?.libraryId)
                if (imported.isNotEmpty()) {
                    work.start()
                    imported.forEach { work.updateNow(it) }
                }
                val warning = failures.takeIf { it.isNotEmpty() }?.let {
                    it.joinToString(" · ") + " — " + context.getString(R.string.my_media_error_generic)
                }
                mutable.update { it.copy(step = KodiStep.RESULT, result = result, musicResult = musicResult,
                    gamesResult = gamesResult, progress = null, error = warning) }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                timber.log.Timber.tag("mymedia").w(error, "Kodi import failed")
                mutable.update { it.copy(step = KodiStep.OPTIONS, error = context.getString(R.string.kodi_error_import), progress = null) }
            }
        }
    }

    /** Turns on automatic updates for the imported libraries (result page option). */
    fun enableAutoUpdate() = viewModelScope.launch {
        val state = mutable.value
        (state.result?.libraryIds.orEmpty() + listOfNotNull(state.musicResult?.libraryId)).forEach { libraries.update(it, autoUpdate = true) }
    }

    /** Back to the info page; the opened backup and its staged copies are released. */
    fun reset() {
        job?.cancel()
        releaseBackup()
        mutable.value = KodiImportState(sources = files.sources())
    }

    override fun onCleared() {
        releaseBackup()
        super.onCleared()
    }
}
