package com.ambient.tv.ui.x

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ambient.tv.domain.model.MediaItem
import com.ambient.tv.x.XAccountStore
import com.ambient.tv.x.XClientChanged
import com.ambient.tv.x.XPage
import com.ambient.tv.x.XRateLimited
import com.ambient.tv.x.XRepository
import com.ambient.tv.x.XSection
import com.ambient.tv.x.XSignedOut
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Why a page could not be shown; the screen words it. */
enum class XProblem { SIGNED_OUT, RATE_LIMITED, UNAVAILABLE, FAILED }

data class XBrowseState(
    val sectionKey: String = "",
    val sections: List<XSection> = listOf(XSection.FOLLOWING),
    val items: List<MediaItem> = emptyList(),
    val cursor: String? = null,
    val loading: Boolean = true,
    val loadingMore: Boolean = false,
    val problem: XProblem? = null,
    /** A failed next page keeps the loaded cards; only a retry row shows. */
    val pageFailed: Boolean = false,
    /** The account of a `user:` page (follow state), once loaded. */
    val accountUser: com.ambient.tv.x.XUser? = null,
) {
    val signedOut: Boolean get() = problem == XProblem.SIGNED_OUT
    /** `user:<handle>` pages show one account's media. */
    val account: String? get() = sectionKey.removePrefix("user:").takeIf { sectionKey.startsWith("user:") }
    val section: XSection? get() = XSection.fromKey(sectionKey)
    val hasMore: Boolean get() = cursor != null
}

@HiltViewModel
class XViewModel @Inject constructor(
    private val repository: XRepository,
    private val accounts: XAccountStore,
    private val preferences: com.ambient.tv.data.local.AppPreferences,
    private val subscriptions: com.ambient.tv.x.XSubscriptionStore,
) : ViewModel() {
    /** What selecting a clip does (post page, play, ask); X's own setting like Monogram's. */
    var mediaSelectionBehavior: String
        get() = preferences.xMediaSelectionBehaviorKey
        set(value) { preferences.xMediaSelectionBehaviorKey = value }

    /** Card density per section, in the same store as the other systems' pages. */
    fun gridColumns(sectionKey: String): Int = preferences.layoutGridColumns(layoutKey(sectionKey), "GRID")
    fun setGridColumns(sectionKey: String, columns: Int) = preferences.setLayoutGridColumns(layoutKey(sectionKey), "GRID", columns)
    private fun layoutKey(sectionKey: String) = "x." + if (sectionKey.startsWith("user:")) "user" else sectionKey

    private val mutableState = MutableStateFlow(XBrowseState())
    val state: StateFlow<XBrowseState> = mutableState.asStateFlow()
    private var job: Job? = null

    init {
        // Signed in again, signed out or another account: the page follows by itself and never
        // keeps showing the previous account's cards.
        viewModelScope.launch {
            var previous = accounts.current()?.authToken
            accounts.session.collect { session ->
                val token = session?.authToken
                val current = mutableState.value
                if (token != previous && current.sectionKey.isNotEmpty()) {
                    if (token == null) {
                        job?.cancel()
                        mutableState.value = XBrowseState(sectionKey = current.sectionKey, sections = current.sections,
                            loading = false, problem = XProblem.SIGNED_OUT)
                    } else {
                        mutableState.value = current.copy(items = emptyList(), cursor = null)
                        open(current.sectionKey, refresh = true)
                    }
                }
                previous = token
            }
        }
        // The Subscriptions page follows subscribing and unsubscribing anywhere in the app.
        viewModelScope.launch {
            subscriptions.subscriptions.map { list -> list.map { it.id } }.distinctUntilChanged().drop(1).collect {
                val current = mutableState.value
                if (current.section == XSection.SUBSCRIPTIONS && accounts.current() != null) open(current.sectionKey, refresh = true)
            }
        }
    }

    fun open(sectionKey: String, refresh: Boolean = false) {
        val current = mutableState.value
        if (!refresh && current.sectionKey == sectionKey && (current.items.isNotEmpty() || current.loading)) return
        job?.cancel()
        mutableState.value = XBrowseState(sectionKey = sectionKey, sections = current.sections,
            items = if (refresh && current.sectionKey == sectionKey) current.items else emptyList())
        if (accounts.current() == null) {
            mutableState.update { it.copy(loading = false, problem = XProblem.SIGNED_OUT) }
            return
        }
        mutableState.value.account?.let { handle ->
            // The account itself (Subscribe in the header, like a SmartTube channel page).
            val keep = current.accountUser?.takeIf { it.screenName.equals(handle, ignoreCase = true) }
            if (keep != null) mutableState.update { it.copy(accountUser = keep) }
            else viewModelScope.launch {
                repository.user(handle).onSuccess { user ->
                    mutableState.update { if (it.sectionKey == sectionKey) it.copy(accountUser = user) else it }
                }
            }
        }
        job = viewModelScope.launch {
            runCatching { repository.sections() }.getOrNull()?.let { sections -> mutableState.update { it.copy(sections = sections) } }
            val section = XSection.fromKey(sectionKey)
            if (section != null && section !in mutableState.value.sections) {
                mutableState.update { it.copy(loading = false, problem = XProblem.UNAVAILABLE, items = emptyList()) }
                return@launch
            }
            load(null, replace = true)
        }
    }

    fun loadMore() {
        val current = mutableState.value
        if (current.loading || current.loadingMore || current.cursor == null || current.problem != null) return
        job = viewModelScope.launch { load(current.cursor, replace = false) }
    }

    private suspend fun load(cursor: String?, replace: Boolean) {
        val state = mutableState.value
        mutableState.update { it.copy(loading = replace && it.items.isEmpty(), loadingMore = !replace, pageFailed = false) }
        val result: Result<XPage<MediaItem>> = repository.mediaPage(state.sectionKey, cursor)
        if (mutableState.value.sectionKey != state.sectionKey) return
        result.onSuccess { page ->
            mutableState.update {
                val items = if (replace) page.items else (it.items + page.items).distinctBy { item -> item.ratingKey }
                it.copy(items = items, cursor = page.cursor, loading = false, loadingMore = false, problem = null)
            }
        }.onFailure { failure ->
            if (failure is kotlinx.coroutines.CancellationException) throw failure
            val problem = when (failure) {
                is XSignedOut -> XProblem.SIGNED_OUT
                is XRateLimited -> XProblem.RATE_LIMITED
                is XClientChanged -> XProblem.UNAVAILABLE
                else -> XProblem.FAILED
            }
            mutableState.update {
                if (!replace && it.items.isNotEmpty() && problem != XProblem.SIGNED_OUT) it.copy(loadingMore = false, pageFailed = true)
                else it.copy(loading = false, loadingMore = false, problem = problem)
            }
        }
    }
}
