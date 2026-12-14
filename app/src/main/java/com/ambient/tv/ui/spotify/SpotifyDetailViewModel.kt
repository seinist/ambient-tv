package com.ambient.tv.ui.spotify

import com.ambient.tv.util.suspendResult
import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ambient.tv.spotify.*
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@kotlinx.serialization.Serializable
data class SpotifyDetailUiState(
    val loading: Boolean = true,
    val title: String = "",
    val subtitle: String? = null,
    val artworkUrl: String? = null,
    val tracks: List<SpotifyTrack> = emptyList(),
    val albums: List<SpotifyAlbum> = emptyList(),
    /** Playlist description (the subtitle is the artist / owner). */
    val description: String? = null,
    val releaseDate: String? = null,
    /** A wide image for the backdrop (artists only, from a media server or fanart.tv). */
    val backdropUrl: String? = null,
    val error: String? = null,
    val offline: Boolean = false,
)

@HiltViewModel
class SpotifyDetailViewModel @Inject constructor(saved: SavedStateHandle, private val repo: SpotifyRepository, @ApplicationContext private val context: Context,
    private val companion: com.ambient.tv.companion.CompanionManager,
    private val snapshots: com.ambient.tv.data.browse.DisplaySnapshots,
    private val scopes: com.ambient.tv.data.browse.BrowseScopes,
    private val availability: com.ambient.tv.data.browse.SourceAvailability,
    private val artistBackdrops: com.ambient.tv.spotify.ArtistBackdrops,
) : ViewModel() {
    internal val type = saved.get<String>("type").orEmpty()
    internal val id = saved.get<String>("id").orEmpty()
    private val _state = MutableStateFlow(SpotifyDetailUiState())
    val state: StateFlow<SpotifyDetailUiState> = _state.asStateFlow()
    private var loadJob: kotlinx.coroutines.Job? = null
    private var loadGeneration = 0L
    private var displayedAccount = repo.authState.value.accountGeneration
    private var requested = false

    private fun scopeIdentity() = scopes.forProvider("spotify")
    private fun retireAccountIfChanged(account: Long): Boolean {
        if (displayedAccount == account) return false
        displayedAccount = account
        ++loadGeneration
        loadJob?.cancel()
        _state.value = SpotifyDetailUiState(loading = false)
        return true
    }

    private fun publish(owner: SpotifyBrowseOwner, generation: Long, block: () -> Unit): Boolean =
        generation == loadGeneration && repo.publishBrowseOwner(owner, ::scopeIdentity, block)

    init {
        viewModelScope.launch {
            repo.authState.collect {
                val auth = repo.authState.value
                val retired = retireAccountIfChanged(auth.accountGeneration)
                if (!auth.authorized) {
                    ++loadGeneration
                    loadJob?.cancel()
                    _state.value = SpotifyDetailUiState(loading = false,
                        error = context.getString(com.ambient.tv.R.string.spotify_error_not_authorized))
                } else if (retired && requested) load()
            }
        }
    }

    fun retryOffline() { if (_state.value.offline && availability.hasNetwork() && loadJob?.isActive != true) load() }
    fun load() = load(retryScopeChange = true)

    private fun load(retryScopeChange: Boolean) {
        requested = true
        val owner = repo.captureBrowseOwner(::scopeIdentity)
        retireAccountIfChanged(owner.accountGeneration)
        val generation = ++loadGeneration
        loadJob?.cancel()
        _state.value = _state.value.copy(loading = _state.value.title.isBlank(), error = null)
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                if (!owner.authorized) {
                    if (generation == loadGeneration) _state.value = SpotifyDetailUiState(loading = false,
                        error = context.getString(com.ambient.tv.R.string.spotify_error_not_authorized))
                    return@launch
                }
                var namespace: String? = null
                if (!publish(owner, generation) { namespace = snapshots.namespace("spotify", owner.scope) }) return@launch
                val cache = checkNotNull(namespace)
                val key = "detail:$type:$id"
                if (_state.value.title.isBlank()) snapshots.read<SpotifyDetailUiState>(cache, key)?.let { cached ->
                    currentCoroutineContext().ensureActive()
                    publish(owner, generation) { _state.value = cached.copy(offline = !availability.hasNetwork()) }
                }
                currentCoroutineContext().ensureActive()
                if (!publish(owner, generation) {}) return@launch
                val result = suspendResult {
                    repo.requireBrowseOwner(owner, ::scopeIdentity)
                    when (type) {
                        "album" -> repo.album(id, owner).let { SpotifyDetailUiState(false, it.name, it.artists.joinToString(", ") { a -> a.name }, it.images.firstOrNull()?.url, it.tracks, releaseDate = it.releaseDate) }
                        "playlist" -> repo.playlist(id, owner).let { SpotifyDetailUiState(false, it.name, it.ownerName, it.images.firstOrNull()?.url, it.tracks, description = it.description?.let(::plainPlaylistDescription)) }
                        "artist" -> repo.artist(id, owner).let { detail -> SpotifyDetailUiState(false, detail.artist.name, null, detail.artist.images.firstOrNull()?.url, tracks = detail.topTracks, albums = detail.albums) }
                        else -> SpotifyDetailUiState(false, com.ambient.tv.ui.common.MediaSystem.SPOTIFY.customName ?: context.getString(com.ambient.tv.R.string.spotify_title), error = context.getString(com.ambient.tv.R.string.spotify_detail_type_unsupported))
                    }
                }
                currentCoroutineContext().ensureActive()
                result.onSuccess { detail ->
                    var published: SpotifyDetailUiState? = null
                    if (!publish(owner, generation) {
                        val loaded = detail.copy(backdropUrl = detail.backdropUrl ?: _state.value.backdropUrl)
                        snapshots.write("spotify", cache, key, loaded)
                        _state.value = loaded
                        published = loaded
                    }) return@launch
                    val loaded = checkNotNull(published)
                    if (type == "artist" && loaded.backdropUrl == null) {
                        artistBackdrops.find(loaded.title)?.let { wide ->
                            currentCoroutineContext().ensureActive()
                            publish(owner, generation) {
                                val withBackdrop = loaded.copy(backdropUrl = wide)
                                _state.value = withBackdrop
                                snapshots.write("spotify", cache, key, withBackdrop)
                            }
                        }
                    }
                }.onFailure { error ->
                    publish(owner, generation) {
                        _state.value = _state.value.copy(loading = false, offline = true,
                            error = error.message.takeIf { _state.value.title.isBlank() })
                    }
                }
            } finally {
                if (generation == loadGeneration) {
                    _state.value = _state.value.copy(loading = false)
                    val current = repo.captureBrowseOwner(::scopeIdentity)
                    if (currentCoroutineContext().isActive && retryScopeChange && owner.canRetryWith(current)) {
                        load(retryScopeChange = false)
                    }
                }
            }
        }
        loadJob = job
        job.start()
    }
    fun playContext(onLocalStarted: () -> Unit = {}) {
        val owner = repo.captureBrowseOwner(::scopeIdentity)
        if (!owner.authorized || owner.accountGeneration != displayedAccount || state.value.title.isBlank()) return
        companion.requestOwnedPlayback(com.ambient.tv.companion.CompanionMedia("spotify:$type", id), state.value.title,
            admit = { action -> repo.publishBrowseOwner(owner, ::scopeIdentity, action) }) {
            if (!repo.publishBrowseOwner(owner, ::scopeIdentity) {}) return@requestOwnedPlayback
            repo.playUriForGeneration("spotify:$type:$id", generation = owner.requestGeneration)
            onLocalStarted()
        }
    }
    fun playTrack(track: SpotifyTrack, onLocalStarted: () -> Unit = {}) {
        val owner = repo.captureBrowseOwner(::scopeIdentity)
        if (!owner.authorized || owner.accountGeneration != displayedAccount || track !in state.value.tracks) return
        val media = if (type == "artist" || companion.state.value.enqueueSelection)
            com.ambient.tv.companion.CompanionMedia("spotify:track", track.id)
        else com.ambient.tv.companion.CompanionMedia("spotify:$type", id, offsetId = track.id)
        companion.requestOwnedPlayback(media, track.name, admit = { action -> repo.publishBrowseOwner(owner, ::scopeIdentity, action) }) {
            if (!repo.publishBrowseOwner(owner, ::scopeIdentity) {}) return@requestOwnedPlayback
            if (type == "artist") repo.playUriForGeneration(track.uri, generation = owner.requestGeneration)
            else repo.playUriForGeneration("spotify:$type:$id", offsetUri = track.uri, generation = owner.requestGeneration)
            onLocalStarted()
        }
    }
}

/** Spotify playlist descriptions may contain HTML links and entities. */
internal fun plainPlaylistDescription(raw: String): String? =
    androidx.core.text.HtmlCompat.fromHtml(raw, androidx.core.text.HtmlCompat.FROM_HTML_MODE_LEGACY)
        .toString().trim().takeIf(String::isNotBlank)
