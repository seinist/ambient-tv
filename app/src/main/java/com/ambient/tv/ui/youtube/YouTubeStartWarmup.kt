package com.ambient.tv.ui.youtube

import com.ambient.tv.data.browse.BrowseLoadCoordinator
import com.ambient.tv.data.browse.BrowseLoadPriority
import com.ambient.tv.data.browse.BrowseWorkBudget
import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.data.local.HomeRowDefinition
import com.ambient.tv.youtube.SmartTubeEngine
import com.ambient.tv.youtube.YouTubeContentCache
import com.ambient.tv.youtube.YouTubeFirstSections
import com.ambient.tv.youtube.YouTubeRow
import com.ambient.tv.youtube.YouTubeTopRowPrefill
import com.ambient.tv.youtube.smartTubeFeedNeedsAccount
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import timber.log.Timber

/**
 * Feed loads that run ahead of the first YouTube visit. A visit that arrives while one is
 * running takes it over (first rows and result) instead of starting the same request again;
 * a visit that arrives first keeps the load for itself.
 */
@Singleton
class YouTubeWarmFeeds @Inject constructor() {
    class Flight internal constructor(val revision: Long) {
        /** Rows received so far, cumulative like the engine's own partial callbacks. */
        val partial = MutableStateFlow<List<YouTubeRow>>(emptyList())
        /** The complete feed, or null when the load failed or brought nothing usable. */
        val done = CompletableDeferred<List<YouTubeRow>?>()
    }

    private val flights = HashMap<String, Flight>()
    private val claimed = HashSet<String>()

    /** A visit opens [cacheKey] cold: the running load, if any; otherwise none will start. */
    @Synchronized fun claim(cacheKey: String): Flight? {
        flights[cacheKey]?.let { return it }
        claimed += cacheKey
        return null
    }

    /** Null when a visit already loads [cacheKey] itself or a load is running. */
    @Synchronized internal fun begin(cacheKey: String, revision: Long): Flight? {
        if (cacheKey in claimed || cacheKey in flights) return null
        return Flight(revision).also { flights[cacheKey] = it }
    }

    @Synchronized internal fun end(cacheKey: String, flight: Flight, rows: List<YouTubeRow>?) {
        if (flights[cacheKey] === flight) { val _ = flights.remove(cacheKey) }
        val _ = flight.done.complete(rows)
    }
}

/** [flight]'s rows for a cold visit; [fetch] when there is none or it brought nothing. */
internal suspend fun youtubeColdFeed(
    flight: YouTubeWarmFeeds.Flight?,
    revision: Long,
    onRows: suspend (List<YouTubeRow>) -> Unit,
    fetch: suspend (suspend (List<YouTubeRow>) -> Unit) -> List<YouTubeRow>,
): List<YouTubeRow> {
    val warm = flight?.takeIf { it.revision == revision }?.let { running ->
        coroutineScope {
            val forward = launch { running.partial.collect { if (it.isNotEmpty()) onRows(it) } }
            try { running.done.await() } finally { forward.cancel() }
        }
    }
    return warm ?: fetch(onRows)
}

/**
 * After the first frame of each foreground start: start the SmartTube engine and load the feed YouTube opens with, so
 * the first visit shows its tiles at once. One feed request while that load is recent and the
 * screen has not loaded the feed itself, only with YouTube enabled and online. A feed that Home shows as a row is left to Home, which loads it anyway.
 */
@Singleton
class YouTubeStartWarmup @Inject constructor(
    private val engine: SmartTubeEngine,
    private val preferences: AppPreferences,
    private val contentCache: YouTubeContentCache,
    private val loadCoordinator: BrowseLoadCoordinator,
    private val warmFeeds: YouTubeWarmFeeds,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val running = java.util.concurrent.atomic.AtomicBoolean()

    /** Also called when the app returns to the foreground: an aged load is then renewed. */
    fun start() {
        if (!preferences.youtubeEnabled || !engine.available) return
        if (!running.compareAndSet(false, true)) return
        scope.launch {
            try {
                run()
            } catch (e: Exception) {
                Timber.tag("youtube-rows").d(e, "YouTube start warmup failed")
            } finally {
                running.set(false)
            }
        }
    }

    private suspend fun run() {
        engine.prewarmBrowse()
        // Offline or a failed engine start: the visit itself reports what is wrong.
        if (!engine.browseEngineStarted) return
        val key = initialYouTubeBrowseFeed(null, preferences.youtubeStartFeedKey, preferences.youtubeFeedKeys, false).key
        val cacheKey = "feed:$key"
        val homeLoadsIt = preferences.homeRows.any {
            it.enabled && it.system == HomeRowDefinition.SYSTEM_YOUTUBE && it.contentKey == key
        }
        // Home marks the feed fresh when its own load ends; step in only if that did not happen.
        if (homeLoadsIt) BrowseWorkBudget.awaitQuietWindow(quietMs = 3_000L, maxWaitMs = 20_000L)
        if (!YouTubeFreshThisRun.first(cacheKey) || com.ambient.tv.ui.gamepad.GameInputRouting.active) return
        contentCache.restore()
        val revision = contentCache.revision()
        if (smartTubeFeedNeedsAccount(key) && !engine.isSignedIn()) return
        val flight = warmFeeds.begin(cacheKey, revision) ?: return
        var result: List<YouTubeRow>? = null
        try {
            val begun = System.nanoTime()
            var rows = load(key, revision, flight, attempt = 0)
            // An empty first Home response can be an upstream warm-up artefact.
            if (key == "home" && rows.isEmpty()) {
                delay(600L)
                rows = load(key, revision, flight, attempt = 1)
            }
            if (rows.any { it.items.isNotEmpty() } && contentCache.revision() == revision) {
                contentCache.replace(cacheKey, rows, revision)
                YouTubeFreshThisRun.preloaded(cacheKey)
                result = rows
                Timber.tag("youtube-rows").i("YouTube %s loaded ahead of the first visit: %d rows in %d ms",
                    cacheKey, rows.size, (System.nanoTime() - begun) / 1_000_000)
            }
        } finally {
            warmFeeds.end(cacheKey, flight, result)
        }
    }

    // Home priority: not idle-only, so going to YouTube does not cancel the load it will join.
    // The screen's rows (Home sections) and their tiles are filled before anything is handed
    // over, so the first visit shows them complete.
    private suspend fun load(key: String, revision: Long, flight: YouTubeWarmFeeds.Flight, attempt: Int) =
        loadCoordinator.request("youtube", "warm-feed:$key:$revision:$attempt", BrowseLoadPriority.HOME) {
            val prefill = YouTubeTopRowPrefill { rowId -> engine.continueRow("feed:$key", rowId) }
            val sections = if (key == "home") YouTubeFirstSections { engine.continueSections("feed:$key") } else null
            suspend fun filled(rows: List<YouTubeRow>) = prefill.filled(sections?.filled(rows) ?: rows)
            filled(engine.feed(key) { partial -> flight.partial.value = filled(partial) })
        }
}
