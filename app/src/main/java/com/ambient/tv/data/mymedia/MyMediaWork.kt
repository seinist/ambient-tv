package com.ambient.tv.data.mymedia

import android.content.Context
import android.content.Intent
import com.ambient.tv.connectivity.HostConnectivity
import com.ambient.tv.connectivity.HostHealth
import com.ambient.tv.data.mymedia.artwork.MyMediaArtworkImporter
import com.ambient.tv.data.mymedia.maintenance.MetadataChecker
import com.ambient.tv.data.mymedia.scan.MyMediaScanner
import com.ambient.tv.data.mymedia.scrape.MyMediaScraper
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import timber.log.Timber

/**
 * Runs everything that updates "My Media" one after the other (plan section 9): scans, the
 * scraper, the picture phase and the metadata check. One run at a time; a request while one runs
 * is merged into the next. Manual runs may wake a NAS and keep a foreground service; automatic
 * ones (start, a source coming online, the interval) only read what answers.
 */
@Singleton
class MyMediaWork @Inject constructor(
    @ApplicationContext private val context: Context,
    private val libraries: MyMediaLibraries,
    private val scanner: MyMediaScanner,
    private val scraper: MyMediaScraper,
    private val musicBrainz: com.ambient.tv.data.mymedia.scrape.MusicBrainzLookup,
    private val artwork: MyMediaArtworkImporter,
    private val checker: MetadataChecker,
    private val settings: MyMediaSettings,
    private val repository: MyMediaRepository,
    private val hosts: HostConnectivity,
) {
    enum class Phase { IDLE, SCANNING, SCRAPING, ARTWORK, CHECKING }

    data class State(
        val phase: Phase = Phase.IDLE,
        val manual: Boolean = false,
        val library: String? = null,
        val folder: String? = null,
        val done: Int = 0,
        val total: Int = 0,
        val lastSummary: ScanSummary? = null,
        val lastScrape: MyMediaScraper.Outcome? = null,
        val lastFinishedAt: Long = 0L,
        /** Folders the last run skipped and why (offline, empty, too many missing). */
        val skipped: List<Pair<String, RootScanResult>> = emptyList(),
    ) {
        val running: Boolean get() = phase != Phase.IDLE
    }

    private data class Request(val libraryIds: Set<Long>?, val rootIds: Set<Long>?, val manual: Boolean)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutable = MutableStateFlow(State())
    val state: StateFlow<State> = mutable.asStateFlow()
    private val runLock = Mutex()
    private val queue = ArrayDeque<Request>()
    private var worker: Job? = null
    /** True while [drain] owns the queue; guarded by the queue's lock. */
    private var draining = false
    @Volatile private var started = false

    /** "Update now": all libraries, or one; may wake a NAS. */
    fun updateNow(libraryId: Long? = null) {
        enqueue(Request(libraryId?.let(::setOf), null, manual = true))
        startService()
    }

    /** First scan of a folder that was just added. */
    fun scanRoot(rootId: Long) {
        enqueue(Request(null, setOf(rootId), manual = true))
        startService()
    }

    /** Scraper and pictures only, e.g. after a TMDB key was entered or "Search again". */
    fun scrapeNow() = enqueue(Request(emptySet(), emptySet(), manual = true))

    fun cancel() {
        synchronized(queue) { queue.clear() }
        worker?.cancel()
    }

    /** Called once from the application: start trigger, connect trigger, interval. */
    fun start() {
        if (started) return
        started = true
        scope.launch {
            delay(START_DELAY_MS) // After Home's first paint.
            if (settings.updateOnStart && libraries.libraries().any { it.autoUpdate }) enqueue(Request(null, null, manual = false))
        }
        scope.launch { watchSources() }
        scope.launch { interval() }
    }

    private suspend fun watchSources() {
        val previous = HashMap<String, HostHealth>()
        hosts.states.collect { states ->
            if (!settings.updateOnConnect) return@collect
            val roots = runCatching { libraries.libraries() }.getOrDefault(emptyList()).filter { it.autoUpdate }.flatMap { it.roots }
            // Per machine once: several folders on one NAS all count when it comes back.
            val machines = roots.mapNotNull { root -> hosts.machine("files:${root.sourceId}")?.let { root to it } }
            val back = machines.map { it.second }.distinct().filter { machine ->
                val now = states[machine]?.health ?: HostHealth.UNKNOWN
                val before = previous.put(machine, now)
                now == HostHealth.ONLINE && before == HostHealth.OFFLINE
            }.toSet()
            val cameOnline = machines.filter { it.second in back }.map { it.first }
            if (cameOnline.isNotEmpty()) enqueue(Request(null, cameOnline.map { it.id }.toSet(), manual = false))
        }
    }

    private suspend fun interval() {
        while (true) {
            delay(INTERVAL_CHECK_MS)
            val hours = settings.updateIntervalHours
            if (hours <= 0) continue
            if (System.currentTimeMillis() - settings.lastAutomaticUpdateAt < hours * 3_600_000L) continue
            // Never during playback (plan section 9).
            if (com.ambient.tv.ui.player.BackgroundPlaybackSession.activeHandle() != null) continue
            enqueue(Request(null, null, manual = false))
        }
    }

    private fun enqueue(request: Request) {
        synchronized(queue) {
            // Merge with a waiting request of the same kind.
            val waiting = queue.firstOrNull { it.manual == request.manual }
            if (waiting != null) {
                queue.remove(waiting)
                queue.addLast(merge(waiting, request))
            } else queue.addLast(request)
            if (draining) return
            draining = true
            worker = scope.launch { drain() }
        }
    }

    /** Both ids null means "everything"; otherwise the libraries and folders of both requests. */
    private fun merge(a: Request, b: Request): Request {
        fun all(r: Request) = r.libraryIds == null && r.rootIds == null
        return if (all(a) || all(b)) Request(null, null, a.manual)
        else Request(a.libraryIds.orEmpty() + b.libraryIds.orEmpty(), a.rootIds.orEmpty() + b.rootIds.orEmpty(), a.manual)
    }

    private suspend fun drain() {
        try {
            runLock.withLock {
                while (true) {
                    // Manual requests first; automatic ones never run during playback (plan section 9) and wait for it to end.
                    val request = synchronized(queue) {
                        (queue.firstOrNull { it.manual }?.also { queue.remove(it) } ?: queue.removeFirstOrNull())
                            ?: run { draining = false; null }
                    } ?: break
                    if (!request.manual && com.ambient.tv.ui.player.BackgroundPlaybackSession.activeHandle() != null) {
                        synchronized(queue) {
                            val waiting = queue.firstOrNull { !it.manual }
                            if (waiting != null) { queue.remove(waiting); queue.addLast(merge(waiting, request)) } else queue.addLast(request)
                        }
                        delay(PLAYBACK_WAIT_MS)
                        continue
                    }
                    try {
                        run(request)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        Timber.tag("mymedia").w(error, "My Media update failed")
                    }
                }
            }
        } finally {
            synchronized(queue) { draining = false }
            mutable.update { it.copy(phase = Phase.IDLE, done = 0, total = 0, folder = null, library = null) }
        }
    }

    private suspend fun run(request: Request) {
        val all = libraries.libraries()
        val scanAll = request.libraryIds == null && request.rootIds == null
        val targets = all.filter { library ->
            (request.manual || library.autoUpdate) && (scanAll || request.libraryIds?.contains(library.id) == true ||
                library.roots.any { request.rootIds?.contains(it.id) == true })
        }
        var summary = ScanSummary()
        val skipped = mutableListOf<Pair<String, RootScanResult>>()
        mutable.update { it.copy(phase = Phase.SCANNING, manual = request.manual, done = 0, total = 0) }
        for (library in targets) {
            val roots = if (scanAll || request.libraryIds?.contains(library.id) == true) library.roots
                else library.roots.filter { request.rootIds?.contains(it.id) == true }
            for (root in roots) {
                val (result, rootSummary) = scanner.scanRoot(library, root, request.manual) { progress ->
                    mutable.update { it.copy(library = progress.libraryName, folder = progress.folder, done = progress.processed, total = progress.total) }
                }
                summary += rootSummary
                if (result != RootScanResult.OK) skipped += "${library.name} · ${root.path}" to result
            }
        }
        repository.invalidateCaches()
        if (!request.manual) settings.lastAutomaticUpdateAt = System.currentTimeMillis()
        mutable.update { it.copy(lastSummary = summary, skipped = skipped) }

        var outcome: MyMediaScraper.Outcome? = null
        if (settings.autoScrape && scraper.available) {
            mutable.update { it.copy(phase = Phase.SCRAPING, done = 0, total = 0, folder = null) }
            outcome = scraper.run { progress -> mutable.update { it.copy(done = progress.done, total = progress.total) } }
            repository.invalidateCaches()
        }
        if (scraper.available && (settings.checkRunningShows || settings.fetchMissing)) {
            mutable.update { it.copy(phase = Phase.CHECKING, done = 0, total = 0) }
            runCatching { checker.run(settings.checkRunningShows, settings.fetchMissing) }
                .onFailure { if (it is CancellationException) throw it; Timber.tag("mymedia").i(it, "Metadata check failed") }
        }
        if (settings.musicBrainz && libraries.libraries().any { it.type == LibraryType.MUSIC }) {
            mutable.update { it.copy(phase = Phase.SCRAPING, done = 0, total = 0, folder = null) }
            musicBrainz.run { done, total -> mutable.update { it.copy(done = done, total = total) } }
            repository.invalidateCaches()
        }
        mutable.update { it.copy(phase = Phase.ARTWORK, done = 0, total = 0) }
        artwork.run { progress -> mutable.update { it.copy(done = progress.done, total = progress.total) } }
        repository.invalidateCaches()
        mutable.update { it.copy(lastScrape = outcome ?: it.lastScrape, lastFinishedAt = System.currentTimeMillis()) }
    }

    private fun startService() {
        runCatching {
            val intent = Intent(context, com.ambient.tv.ui.mymedia.MyMediaScanService::class.java)
            if (android.os.Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent) else context.startService(intent)
        }.onFailure { Timber.tag("mymedia").i(it, "Foreground service not started") }
    }

    companion object {
        private const val START_DELAY_MS = 20_000L
        private const val INTERVAL_CHECK_MS = 15 * 60_000L
        private const val PLAYBACK_WAIT_MS = 60_000L
    }
}
