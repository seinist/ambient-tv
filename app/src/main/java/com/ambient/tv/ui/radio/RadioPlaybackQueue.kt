package com.ambient.tv.ui.radio

import com.ambient.tv.data.radio.RadioStation
import com.ambient.tv.data.radio.RadioSearchPage
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Captured when a station starts from Radio Browser. The Player requests more only from this
 * original facet/search; it cannot spill into Popular, Favorites, or another category.
 */
data class RadioBrowseQueueSource(
    val focusScope: RadioFocusScope,
    val query: String? = null,
    val countryCode: String? = null,
    val language: String? = null,
    val tag: String? = null,
    val nextOffset: Int = 0,
    val hasMore: Boolean = false,
    /** Continue alphabetized result pages in the same direction as the browse view. */
    val sortDescending: Boolean = false,
)

@Singleton
class RadioPlaybackQueue @Inject constructor() {
    private val mutableQueue = MutableStateFlow(State())
    internal val queueState = mutableQueue.asStateFlow()
    private var state: State
        get() = mutableQueue.value
        set(value) { mutableQueue.value = value }
    private var nextReturnRevision = 0
    private val _pendingReturn = MutableStateFlow<State?>(null)
    val pendingReturn = _pendingReturn.asStateFlow()

    data class State(
        val stations: List<RadioStation> = emptyList(),
        val currentId: String? = null,
        val source: RadioBrowseQueueSource? = null,
        val returnPending: Boolean = false,
        val returnRevision: Int = 0,
    )

    @Synchronized
    fun replace(stations: List<RadioStation>, currentId: String, source: RadioBrowseQueueSource? = null) {
        val unique = stations
            .filter { it.id.isNotBlank() }
            .distinctBy { it.id }
        val normalized = if (unique.any { it.id == currentId }) unique else unique + stations.firstOrNull { it.id == currentId }.orEmpty()
        state = State(normalized, currentId, source, returnPending = source != null,
            returnRevision = ++nextReturnRevision)
        _pendingReturn.value = state.takeIf { it.returnPending }
    }

    @Synchronized
    fun select(currentId: String) {
        if (state.stations.any { it.id == currentId }) state = state.copy(
            currentId = currentId, returnPending = state.source != null, returnRevision = ++nextReturnRevision,
        )
        _pendingReturn.value = state.takeIf { it.returnPending }
    }

    fun snapshot(): State = state

    /** Keep the playing radio queue, but do not restore an old player-return selection on cold UI start. */
    @Synchronized fun clearReturnFocus() {
        if (state.returnPending) state = state.copy(returnPending = false)
        _pendingReturn.value = null
    }

    /** Append one API page without replacing the running queue or changing its current UUID. */
    @Synchronized
    fun appendPage(source: RadioBrowseQueueSource, page: RadioSearchPage): Boolean {
        if (state.source != source || page.offset != source.nextOffset) return false
        val merged = radioAppendPagedStations(state.stations, page.items)
        state = state.copy(
            // Keep the server's page order; browse and player navigation share one cursor.
            stations = merged,
            source = source.copy(nextOffset = page.offset + page.limit, hasMore = page.hasMore),
        )
        _pendingReturn.value = state.takeIf { it.returnPending }
        return true
    }

    /** Scoped, one-shot handoff to the browse view after station changes in the player. */
    @Synchronized
    fun consumeReturn(scope: RadioFocusScope): State? {
        val saved = state
        if (!saved.returnPending || saved.currentId == null || saved.source?.focusScope != scope) return null
        state = saved.copy(returnPending = false)
        _pendingReturn.value = null
        return saved
    }

    /** Commit the prepared browse state before withdrawing its read-only preview. */
    @Synchronized
    internal fun commitReturn(scope: RadioFocusScope, revision: Int, commit: (State) -> Unit): Boolean {
        val saved = state
        if (!saved.returnPending || saved.returnRevision != revision || saved.source?.focusScope != scope) return false
        commit(saved)
        state = saved.copy(returnPending = false)
        _pendingReturn.value = null
        return true
    }

    fun current(): RadioStation? {
        val current = state
        return current.stations.firstOrNull { it.id == current.currentId }
    }

    fun previous(): RadioStation? = adjacent(-1)
    fun next(): RadioStation? = adjacent(1)

    private fun adjacent(delta: Int): RadioStation? {
        val current = state
        val index = current.stations.indexOfFirst { it.id == current.currentId }
        if (index < 0) return null
        return current.stations.getOrNull(index + delta)
    }

    private fun RadioStation?.orEmpty(): List<RadioStation> = if (this == null) emptyList() else listOf(this)
}
