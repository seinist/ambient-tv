package com.ambient.tv.ui.common.shadertoy

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.edit
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The Shadertoy browser of the player that shows the Shadertoy visualizer, for its OSD panel. */
val LocalShadertoyBrowser = staticCompositionLocalOf<ShadertoyBrowser?> { null }

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface ShadertoyEntryPoint {
    fun shadertoyApi(): ShadertoyApi
    fun tokenStore(): com.ambient.tv.data.local.TokenStore
}

/** The visualizer's own settings, shared by Settings and the player panel. */
internal class ShadertoySettings(context: Context) {
    private val prefs: SharedPreferences = context.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    var showPresetName: Boolean
        get() = prefs.getBoolean("show_preset_name", true)
        set(value) = prefs.edit { putBoolean("show_preset_name", value) }
    var shuffle: Boolean
        get() = prefs.getBoolean("shuffle", true)
        set(value) = prefs.edit { putBoolean("shuffle", value) }
    var intervalSeconds: Int
        get() = prefs.getInt("interval", 60).coerceIn(10, 600)
        set(value) = prefs.edit { putInt("interval", value.coerceIn(10, 600)) }
    var resolutionKey: String
        get() = ShadertoyResolution.normalize(prefs.getString("resolution", null))
        set(value) = prefs.edit { putString("resolution", ShadertoyResolution.normalize(value)) }
    var fps: Int
        get() = if (prefs.getInt("fps", 60) == 30) 30 else 60
        set(value) = prefs.edit { putInt("fps", if (value == 30) 30 else 60) }
    var filter: String
        get() = prefs.getString("filter", FILTER_ALL)?.takeIf { it in FILTERS } ?: FILTER_ALL
        set(value) = prefs.edit { putString("filter", value.takeIf { it in FILTERS } ?: FILTER_ALL) }
    var favorites: Set<String>
        get() = prefs.getStringSet("favorites", emptySet()).orEmpty()
        set(value) = prefs.edit { putStringSet("favorites", value) }

    companion object {
        const val NAME = "shadertoy_visualizer"
        const val FILTER_ALL = "all"
        const val FILTER_FAVORITES = "favorites"
        const val FILTER_DOWNLOADED = "downloaded"
        val FILTERS = listOf(FILTER_ALL, FILTER_FAVORITES, FILTER_DOWNLOADED)
    }
}

/**
 * State of one Shadertoy visualizer: the preset list, the current preset and its rotation, the
 * display options and the Shadertoy.com search. Mirrors [com.ambient.tv.ui.common.projectm.ProjectMBrowser].
 */
class ShadertoyBrowser internal constructor(
    context: Context,
    private val scope: CoroutineScope,
) {
    private val repository = ShadertoyRepository(context)
    internal val settings = ShadertoySettings(context)
    private val api: ShadertoyApi = EntryPointAccessors.fromApplication(context.applicationContext, ShadertoyEntryPoint::class.java).shadertoyApi()

    private var builtIn by mutableStateOf<List<ShadertoyPreset>>(emptyList())
    private var downloaded by mutableStateOf<List<ShadertoyPreset>>(emptyList())
    var loaded by mutableStateOf(false)
        private set

    var filter by mutableStateOf(settings.filter)
        private set
    private var favorites by mutableStateOf(settings.favorites)
    private var showPresetNameState by mutableStateOf(settings.showPresetName)
    var showPresetName: Boolean
        get() = showPresetNameState
        set(value) { settings.showPresetName = value; showPresetNameState = value }
    private var shuffleState by mutableStateOf(settings.shuffle)
    var shuffle: Boolean
        get() = shuffleState
        set(value) { settings.shuffle = value; shuffleState = value }
    var intervalSeconds by mutableIntStateOf(settings.intervalSeconds)
        private set
    var resolutionKey by mutableStateOf(settings.resolutionKey)
        private set
    private var fpsState by mutableIntStateOf(settings.fps)
    var fps: Int
        get() = fpsState
        set(value) { settings.fps = value; fpsState = settings.fps }

    var currentKey by mutableStateOf<String?>(null)
    var locked by mutableStateOf(false)
    /** Set by the renderer: the current preset did not compile on this device. */
    var failedKey by mutableStateOf<String?>(null)
    /** Lines the picture currently renders at (shown beside Auto). */
    var renderLines by mutableIntStateOf(0)
    internal var pendingKey by mutableStateOf<String?>(null)
    var pendingRevision by mutableIntStateOf(0)
        private set
    private val recent = ArrayDeque<String>()
    private val failed = mutableSetOf<String>()

    init {
        refresh()
    }

    /** Reads the shipped and downloaded presets again (after a download or deletion). */
    fun refresh() {
        scope.launch {
            val (shipped, own) = withContext(Dispatchers.IO) {
                repository.builtIns().map { it.preset } to repository.downloaded().map { it.preset }
            }
            builtIn = shipped
            downloaded = own
            loaded = true
        }
    }

    val hasBuiltIns: Boolean get() = builtIn.isNotEmpty()

    fun presets(): List<ShadertoyPreset> = when (filter) {
        ShadertoySettings.FILTER_FAVORITES -> (builtIn + downloaded).filter { it.key in favorites }
        ShadertoySettings.FILTER_DOWNLOADED -> downloaded
        else -> builtIn + downloaded
    }

    fun preset(key: String?): ShadertoyPreset? = key?.let { k -> (builtIn + downloaded).firstOrNull { it.key == k } }

    fun applyFilter(value: String) {
        settings.filter = value
        filter = settings.filter
    }

    fun isFavorite(key: String) = key in favorites

    fun toggleFavorite(key: String) {
        favorites = if (key in favorites) favorites - key else favorites + key
        settings.favorites = favorites
    }

    fun setInterval(seconds: Int) { settings.intervalSeconds = seconds; intervalSeconds = settings.intervalSeconds }
    fun setResolution(key: String) { settings.resolutionKey = key; resolutionKey = settings.resolutionKey }

    fun select(preset: ShadertoyPreset) {
        currentKey = preset.key
        pendingKey = preset.key
        pendingRevision++
        locked = true
    }

    internal fun consumePending(): String? = pendingKey.also { pendingKey = null }

    /** First preset when the visualizer starts; keeps a retained current one. */
    fun initialPreset(): ShadertoyPreset? {
        preset(currentKey)?.let { return it }
        val list = presets().filter { it.key !in failed }.ifEmpty { return null }
        return list[if (shuffle) Random.nextInt(list.size) else 0]
    }

    /** Next preset of the rotation: random without recent repeats, or list order. */
    fun nextPreset(): ShadertoyPreset? {
        val list = presets().filter { it.key !in failed }.ifEmpty { return null }
        val next = if (!shuffle || list.size == 1) {
            list[(list.indexOfFirst { it.key == currentKey } + 1) % list.size]
        } else {
            val others = list.filter { it.key != currentKey }
            others.filter { it.key !in recent }.ifEmpty { others }.ifEmpty { list }.random()
        }
        recent.addLast(next.key)
        while (recent.size > (list.size / 2).coerceIn(1, 20)) recent.removeFirst()
        return next
    }

    /** The renderer could not compile [key]; the rotation skips it for this session. */
    fun markFailed(key: String) {
        failed += key
        failedKey = key
    }

    internal suspend fun spec(key: String): ShadertoyProgramSpec? = withContext(Dispatchers.IO) { repository.spec(key) }

    internal fun image(key: String, input: ShadertoyInput.Image) = repository.image(key, input)

    // ---- Shadertoy.com ----

    val apiConfigured: Boolean get() = api.configured
    var query by mutableStateOf("")
    var sort by mutableStateOf(ShadertoyApi.Sort.POPULAR)
    var searchFilter by mutableStateOf(ShadertoyApi.Filter.AUDIO)
    val hits = mutableStateListOf<ShadertoySearchHit>()
    var total by mutableIntStateOf(0)
        private set
    var searching by mutableStateOf(false)
        private set
    var searchError by mutableStateOf<SearchError?>(null)
        private set
    var searched by mutableStateOf(false)
        private set
    val downloading = mutableStateListOf<String>()
    private var searchJob: Job? = null

    enum class SearchError { NO_KEY, KEY_REJECTED, NETWORK }

    /** Starts a new search ([more] = false) or loads the next page. */
    fun search(more: Boolean = false) {
        if (more && (searching || hits.size >= total)) return
        searchJob?.cancel()
        if (!more) {
            hits.clear()
            total = 0
        }
        searchError = if (api.configured) null else SearchError.NO_KEY
        if (!api.configured) return
        searching = true
        searchJob = scope.launch {
            try {
                val page = api.search(query, sort, searchFilter, from = hits.size)
                total = page.total
                hits.addAll(page.hits.filter { hit -> hits.none { it.id == hit.id } })
                // A short last page or an empty answer ends paging.
                if (page.hits.isEmpty()) total = hits.size
                searched = true
            } catch (error: ShadertoyKeyException) {
                searchError = if (api.configured) SearchError.KEY_REJECTED else SearchError.NO_KEY
            } catch (error: java.io.IOException) {
                searchError = SearchError.NETWORK
            } finally {
                searching = false
            }
        }
    }

    fun isDownloaded(hit: ShadertoySearchHit): Boolean =
        downloaded.any { it.shadertoyId == hit.id }

    /** Downloads [hit] and starts it, like choosing a preset. */
    fun download(hit: ShadertoySearchHit, play: Boolean = true) {
        val shader = hit.shader ?: return
        val json = hit.json ?: return
        if (hit.id in downloading) return
        downloading += hit.id
        scope.launch {
            try {
                val media = api.media(hit)
                withContext(Dispatchers.IO) { repository.save(shader, json, media) }
                downloaded = withContext(Dispatchers.IO) { repository.downloaded().map { it.preset } }
                if (play) preset(shader.preset.key)?.let(::select)
            } catch (error: java.io.IOException) {
                searchError = SearchError.NETWORK
            } catch (error: IllegalStateException) {
                timber.log.Timber.w(error, "Shadertoy download failed")
                searchError = SearchError.NETWORK
            } finally {
                downloading -= hit.id
            }
        }
    }

    fun delete(preset: ShadertoyPreset) {
        val id = preset.shadertoyId?.takeIf { preset.downloaded } ?: return
        scope.launch {
            downloaded = withContext(Dispatchers.IO) {
                repository.delete(id)
                repository.downloaded().map { it.preset }
            }
            if (preset.key in favorites) toggleFavorite(preset.key)
            if (currentKey == preset.key) {
                locked = false
                nextPreset()?.let { next ->
                    currentKey = next.key
                    pendingKey = next.key
                    pendingRevision++
                }
            }
        }
    }
}

@Composable
fun rememberShadertoyBrowser(): ShadertoyBrowser {
    val context = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    return remember { ShadertoyBrowser(context, scope) }
}

/**
 * The Shadertoy browser of a player while [visualizerMode] is "shadertoy" on a device that can run
 * it; null otherwise, so no other visualizer mode reads the presets or the shaders module.
 */
@Composable
fun rememberShadertoyBrowserFor(visualizerMode: String): ShadertoyBrowser? {
    val context = LocalContext.current
    val supported = remember { ShadertoyAvailability.isSupported(context) }
    return if (visualizerMode == SHADERTOY_MODE && supported) rememberShadertoyBrowser() else null
}

/** Value of the visualizer mode settings for Shadertoy. */
const val SHADERTOY_MODE = "shadertoy"
