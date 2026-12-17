package com.ambient.tv.ui.common.projectm

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.ui.player.VideoImagePreferencesEntryPoint
import dagger.hilt.android.EntryPointAccessors

val LocalProjectMBrowser = staticCompositionLocalOf<ProjectMBrowser?> { null }

class ProjectMBrowser(
    context: Context,
    initialFilter: String = "all",
) {
    private val repository = ProjectMPresetRepository(context)
    private val favoritesStore = ProjectMFavorites(context)
    private val preferences: AppPreferences = EntryPointAccessors.fromApplication(
        context.applicationContext,
        VideoImagePreferencesEntryPoint::class.java,
    ).preferences()
    var filter by mutableStateOf(
        if ((initialFilter.takeIf { it.isNotBlank() } ?: preferences.projectmPresetCategoryKey) == "favorites") {
            "favorites"
        } else {
            "all"
        },
    )
    private var showPresetNameState by mutableStateOf(preferences.projectmShowPresetName)
    var showPresetName: Boolean
        get() = showPresetNameState
        set(value) {
            showPresetNameState = value
            preferences.projectmShowPresetName = value
        }
    private var shuffleState by mutableStateOf(preferences.projectmPresetShuffle)
    var shuffle: Boolean
        get() = shuffleState
        set(value) {
            shuffleState = value
            preferences.projectmPresetShuffle = value
        }
    private val recent = ArrayDeque<String>()
    var intervalSeconds by mutableIntStateOf(preferences.projectmPresetIntervalSeconds)
    var transitionSeconds by mutableIntStateOf(preferences.projectmTransitionSeconds)
    var qualityKey by mutableStateOf(preferences.projectmQualityKey)
    var resolutionKey by mutableStateOf(preferences.projectmResolutionKey)
    private var hdr4kAllowedState by mutableStateOf(preferences.projectmHdr4kAllowed)
    var hdr4kAllowed: Boolean
        get() = hdr4kAllowedState
        set(value) {
            hdr4kAllowedState = value
            preferences.projectmHdr4kAllowed = value
        }
    private var hdrVividState by mutableStateOf(preferences.projectmHdrVivid)
    var hdrVivid: Boolean
        get() = hdrVividState
        set(value) {
            hdrVividState = value
            preferences.projectmHdrVivid = value
        }
    private var currentPathState by mutableStateOf<String?>(null)
    private val history = com.ambient.tv.ui.common.VisualizerPresetHistory()
    private var rewinding = false
    /** The shown preset. Every change, automatic or manual, records the previous one for [skipPrevious]. */
    var currentPath: String?
        get() = currentPathState
        set(value) {
            if (value == currentPathState) return
            if (!rewinding) history.push(currentPathState)
            currentPathState = value
        }
    var locked by mutableStateOf(false)
    var pendingPath by mutableStateOf<String?>(null)
    var pendingRevision by mutableIntStateOf(0)
        private set
    var pendingSmooth by mutableStateOf(true)
    private val revision = mutableIntStateOf(0)

    fun applyFilter(value: String) {
        filter = if (value == "favorites") "favorites" else "all"
        preferences.projectmPresetCategoryKey = filter
    }

    fun setInterval(seconds: Int) {
        intervalSeconds = seconds.coerceIn(10, 600)
        preferences.projectmPresetIntervalSeconds = intervalSeconds
    }

    fun setTransition(seconds: Int) {
        transitionSeconds = seconds.coerceIn(0, 10)
        preferences.projectmTransitionSeconds = transitionSeconds
    }

    fun setQuality(value: String) {
        qualityKey = value
        preferences.projectmQualityKey = value
    }

    fun setResolution(value: String) {
        resolutionKey = ProjectMRenderResolution.normalize(value)
        preferences.projectmResolutionKey = resolutionKey
    }

    private val filteredPresets = derivedStateOf {
        revision.intValue
        if (filter == "favorites") {
            val fav = favoritesStore.all()
            repository.presets.filter { it.assetPath in fav }
        } else repository.presets
    }
    private val byPath by lazy { repository.presets.associateBy { it.assetPath } }

    fun presets(): List<ProjectMPreset> = filteredPresets.value

    fun isFavorite(path: String): Boolean {
        revision.intValue
        return favoritesStore.contains(path)
    }

    fun toggleFavorite(path: String) {
        favoritesStore.toggle(path)
        revision.intValue++
    }

    fun select(preset: ProjectMPreset, smooth: Boolean = true) {
        currentPath = preset.assetPath
        pendingPath = preset.assetPath
        pendingSmooth = smooth
        pendingRevision++
        locked = true
    }

    /**
     * The next preset as the rotation would pick it (random or list order), shown now. Unlike
     * [select] it keeps the rotation running; the interval starts again from this preset.
     */
    fun skipNext(): ProjectMPreset? = nextPreset()?.also { switchTo(it) }

    /** Back to the previously shown preset in shuffle mode, the previous list entry otherwise. */
    fun skipPrevious(): ProjectMPreset? {
        val list = presets()
        val previous = if (shuffle) {
            history.pop(currentPath) { path -> list.any { it.assetPath == path } }
                ?.let { path -> list.first { it.assetPath == path } }
                ?: nextProjectMPreset(list, currentPath, shuffle = true, recent = recent)
        } else {
            com.ambient.tv.ui.common.previousVisualizerPresetInList(list, currentPath) { it.assetPath }
        } ?: return null
        queuedNext = null
        rewinding = true
        try { switchTo(previous) } finally { rewinding = false }
        return previous
    }

    private fun switchTo(preset: ProjectMPreset) {
        currentPath = preset.assetPath
        pendingPath = preset.assetPath
        pendingSmooth = true
        pendingRevision++
    }

    fun consumePending(): Pair<ProjectMPreset, Boolean>? {
        val path = pendingPath ?: return null
        val preset = byPath[path] ?: return null
        pendingPath = null
        return preset to pendingSmooth
    }

    fun presetData(preset: ProjectMPreset): String? = repository.readPreset(preset)

    fun textureDirectory() = repository.textureDirectory()

    /** Pick only when starting without an active preset; a filter change keeps the current one. */
    fun initialPreset(): ProjectMPreset? = initialProjectMPreset(presets(), currentPath, shuffle)

    /**
     * The visualizer runs at its limit (24 fps saver, economy quality, or the adaptive resolution
     * stepped down): the automatic rotation then skips the heaviest presets of the pack.
     */
    var constrained by mutableStateOf(false)

    private data class QueuedNext(
        val preset: ProjectMPreset, val after: String?, val filter: String, val shuffle: Boolean, val constrained: Boolean,
    )
    private var queuedNext: QueuedNext? = null

    /**
     * The preset [nextPreset] will return, decided ahead of time so its shaders can be compiled
     * in the background. Invalidated by a manual selection, filter or order change.
     */
    fun peekNextPreset(): ProjectMPreset? {
        val list = presets()
        queuedNext?.takeIf { queued ->
            queued.after == currentPath && queued.filter == filter && queued.shuffle == shuffle &&
                queued.constrained == constrained && list.any { it.assetPath == queued.preset.assetPath }
        }?.let { return it.preset }
        val next = nextProjectMPreset(list, currentPath, shuffle, recent,
            avoid = if (constrained) repository.heavy else emptySet()) ?: return null
        queuedNext = QueuedNext(next, currentPath, filter, shuffle, constrained)
        return next
    }

    /** Next preset of the automatic rotation: random without recent repeats, or list order. */
    fun nextPreset(): ProjectMPreset? {
        val list = presets()
        val next = peekNextPreset() ?: return null
        queuedNext = null
        recent.addLast(next.assetPath)
        while (recent.size > (list.size / 2).coerceIn(1, 50)) recent.removeFirst()
        return next
    }
}

@Composable
fun rememberProjectMBrowser(categoryKey: String): ProjectMBrowser {
    val context = LocalContext.current
    return remember(categoryKey) { ProjectMBrowser(context, categoryKey) }
}
