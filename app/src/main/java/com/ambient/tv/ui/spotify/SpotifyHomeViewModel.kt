package com.ambient.tv.ui.spotify

import com.ambient.tv.data.browse.BrowseLoadCoordinator
import com.ambient.tv.data.browse.BrowseLoadPriority
import com.ambient.tv.util.suspendResult
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ambient.tv.R
import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.spotify.SpotifyBrowseItem
import com.ambient.tv.spotify.SpotifyBrowseOwner
import com.ambient.tv.spotify.SpotifyRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.isActive
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

data class SpotifyHomeUiState(
    val loading: Boolean = true,
    /** Includes a refresh while cached/current items remain on screen. */
    val refreshing: Boolean = false,
    val connected: Boolean = false,
    val webAuthorized: Boolean = false,
    val authBusy: Boolean = false,
    val accountName: String? = null,
    val nativeAvailable: Boolean = true,
    val query: String = "",
    val sectionKey: String = "home",
    val items: List<SpotifyBrowseItem> = emptyList(),
    val error: String? = null,
    val errorRes: Int? = null,
)

@HiltViewModel
class SpotifyHomeViewModel @Inject constructor(
    private val repo: SpotifyRepository,
    private val preferences: AppPreferences,
    private val snapshots: com.ambient.tv.data.browse.DisplaySnapshots,
    private val scopes: com.ambient.tv.data.browse.BrowseScopes,
    val availability: com.ambient.tv.data.browse.SourceAvailability,
    private val companion: com.ambient.tv.companion.CompanionManager,
    private val loadCoordinator: BrowseLoadCoordinator,
) : ViewModel() {
    private val _state = MutableStateFlow(SpotifyHomeUiState(nativeAvailable = repo.nativeAvailable, webAuthorized = repo.authState.value.authorized, accountName = repo.authState.value.accountName))
    val state: StateFlow<SpotifyHomeUiState> = _state.asStateFlow()
    private var loadJob: Job? = null
    private var loadGeneration = 0L
    private var entered = false
    private var displayedAccount = repo.authState.value.accountGeneration

    private fun scopeIdentity() = scopes.forProvider("spotify")

    private fun retireAccountIfChanged(account: Long): Boolean {
        if (displayedAccount == account) return false
        displayedAccount = account
        ++loadGeneration
        loadJob?.cancel()
        _state.value = _state.value.copy(items = emptyList(), loading = false, refreshing = false, error = null, errorRes = null)
        return true
    }

    private fun publish(owner: SpotifyBrowseOwner, generation: Long, block: () -> Unit): Boolean =
        generation == loadGeneration && repo.publishBrowseOwner(owner, ::scopeIdentity, block)

    fun focusedItemId(stateKey: String): String? = preferences.sectionFocus(stateKey)
    fun onItemFocused(stateKey: String, item: SpotifyBrowseItem) {
        preferences.setSectionFocus(stateKey, "${item.type}:${item.id}")
        preferences.setSectionFocusRow(stateKey, null)
    }

    init {
        repo.start()
        viewModelScope.launch {
            repo.playback.collect { p -> _state.value = _state.value.copy(connected = p.connected, nativeAvailable = p.available) }
        }
        viewModelScope.launch {
            var wasAuthorized = repo.authState.value.authorized
            repo.authState.collect {
                val a = repo.authState.value
                val retired = retireAccountIfChanged(a.accountGeneration)
                _state.value = _state.value.copy(
                    webAuthorized = a.authorized,
                    authBusy = a.busy,
                    accountName = a.accountName,
                    loading = a.authorized && _state.value.loading,
                    refreshing = a.authorized && _state.value.refreshing,
                    items = if (a.authorized) _state.value.items else emptyList(),
                    error = a.error ?: if (a.authorized) _state.value.error else null,
                    errorRes = if (a.error != null) null else _state.value.errorRes,
                )
                if (!a.authorized) {
                    ++loadGeneration
                    loadJob?.cancel()
                    snapshots.clear("spotify")
                } else if (retired || !wasAuthorized) {
                    repo.start()
                    if (entered) refresh()
                }
                wasAuthorized = a.authorized
            }
        }
    }

    fun enter(initialSectionKey: String?) {
        if (!entered) {
            entered = true
            if (!initialSectionKey.isNullOrBlank() && initialSectionKey != "home") {
                loadSection(initialSectionKey)
                return
            }
        }
        refresh()
    }

    fun refresh() = refresh(manual = false)
    fun reload() {
        if (_state.value.refreshing || _state.value.authBusy || loadJob?.isActive == true) return
        refresh(manual = true)
    }
    private fun refresh(manual: Boolean) {
        val current = _state.value
        when (current.sectionKey) {
            "home" -> load("", "home", manual)
            "search" -> load(current.query.trim(), "search", manual)
            else -> loadSection(current.sectionKey, manual)
        }
    }
    fun loadSection(section: String) = loadSection(section, manual = false)
    private fun loadSection(section: String, manual: Boolean) = load("", section, manual)
    fun search(query: String) = load(query.trim(), "search")

    private fun load(query: String, sectionKey: String, manual: Boolean = false, retryScopeChange: Boolean = true) {
        val owner = repo.captureBrowseOwner(::scopeIdentity)
        retireAccountIfChanged(owner.accountGeneration)
        val generation = ++loadGeneration
        loadJob?.cancel()
        beginLoad(query, sectionKey)
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                val section = sectionKey != "home" && sectionKey != "search"
                val cacheKey = if (section) "section:$sectionKey" else if (query.isBlank()) "home" else "search:$query"
                if (!owner.authorized) {
                    if (generation == loadGeneration) _state.value = _state.value.copy(
                        loading = false, items = emptyList(), errorRes = if (section) R.string.spotify_error_not_authorized else R.string.spotify_error_not_authorized_settings,
                    )
                    return@launch
                }
                var namespace: String? = null
                if (!publish(owner, generation) { namespace = snapshots.namespace("spotify", owner.scope) }) return@launch
                val cache = checkNotNull(namespace)
                if (_state.value.items.isEmpty()) snapshots.read<List<SpotifyBrowseItem>>(cache, cacheKey)?.let { items ->
                    currentCoroutineContext().ensureActive()
                    publish(owner, generation) { _state.value = _state.value.copy(items = items, loading = false) }
                }
                currentCoroutineContext().ensureActive()
                if (!publish(owner, generation) {}) return@launch
                if (!section && !repo.nativeAvailable) {
                    publish(owner, generation) { _state.value = _state.value.copy(loading = false, errorRes = R.string.spotify_error_native_missing) }
                    return@launch
                }
                if (!section && query.isNotBlank() && !manual) delay(350)
                repo.requireBrowseOwner(owner, ::scopeIdentity)
                val result = suspendResult {
                    // The coordinator captures its own scope; include the original request epoch as
                    // well, so even a same-credential relogin cannot join the previous account's flight.
                    loadCoordinator.request("spotify", owner.flightKey(cacheKey), BrowseLoadPriority.VISIBLE) {
                        repo.requireBrowseOwner(owner, ::scopeIdentity)
                        when {
                            section -> repo.librarySection(sectionKey, owner)
                            query.isBlank() -> repo.home(owner)
                            else -> repo.search(query, owner)
                        }
                    }
                }
                currentCoroutineContext().ensureActive()
                result.onSuccess { items ->
                    publish(owner, generation) {
                        snapshots.write("spotify", cache, cacheKey, items)
                        _state.value = _state.value.copy(loading = false, items = items)
                    }
                }.onFailure { error ->
                    publish(owner, generation) {
                        if (manual || _state.value.items.isEmpty()) _state.value = _state.value.copy(
                            loading = false, error = error.message,
                            errorRes = if (error.message.isNullOrBlank()) R.string.spotify_error_load else null,
                        )
                    }
                }
            } finally {
                if (generation == loadGeneration) {
                    _state.value = _state.value.copy(loading = false, refreshing = false)
                    // Profile arrival or refresh-token rotation can change the persistent namespace
                    // without changing the account. Retry at most once using the new identity.
                    val current = repo.captureBrowseOwner(::scopeIdentity)
                    if (currentCoroutineContext().isActive && retryScopeChange && owner.canRetryWith(current)) {
                        load(query, sectionKey, manual, retryScopeChange = false)
                    }
                }
            }
        }
        loadJob = job
        job.start()
    }

    private fun beginLoad(query: String, sectionKey: String) {
        val current = _state.value
        val items = current.items.takeIf { current.sectionKey == sectionKey && current.query == query }.orEmpty()
        _state.value = current.copy(
            loading = items.isEmpty(), refreshing = true, items = items, query = query, sectionKey = sectionKey,
            error = null, errorRes = null,
        )
    }

    fun play(item: SpotifyBrowseItem, onLocalStarted: () -> Unit = {}) {
        val owner = repo.captureBrowseOwner(::scopeIdentity)
        if (owner.accountGeneration != displayedAccount || !owner.authorized || item !in state.value.items) return
        val parts = item.uri.split(':')
        val media = if (parts.size == 3) com.ambient.tv.companion.CompanionMedia("spotify:${parts[1]}", parts[2]) else null
        companion.requestOwnedPlayback(media, item.title, admit = { action -> repo.publishBrowseOwner(owner, ::scopeIdentity, action) }) {
            if (!repo.publishBrowseOwner(owner, ::scopeIdentity) {}) return@requestOwnedPlayback
            if (item.type.name == "TRACK") {
                val remaining = state.value.items.dropWhile { it.id != item.id }
                    .filter { it.type.name == "TRACK" }.map { it.uri }
                if (remaining.size > 1) repo.playUrisForGeneration(remaining, owner.requestGeneration)
                else repo.playUriForGeneration(item.uri, generation = owner.requestGeneration)
            } else repo.playUriForGeneration(item.uri, generation = owner.requestGeneration)
            onLocalStarted()
        }
    }

    fun login() {
        if (_state.value.webAuthorized || _state.value.authBusy) return
        repo.login().onFailure { error ->
            _state.value = _state.value.copy(error = error.message, errorRes = if (error.message.isNullOrBlank()) R.string.spotify_error_login_start else null)
        }
    }

    fun logout() {
        if (!_state.value.webAuthorized || _state.value.authBusy) return
        ++loadGeneration
        loadJob?.cancel()
        repo.logoutWebApi()
        _state.value = _state.value.copy(
            loading = false,
            refreshing = false,
            webAuthorized = false,
            accountName = null,
            items = emptyList(),
            error = null,
            errorRes = null,
        )
    }
}
