package com.ambient.tv.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.ambient.tv.AmbientTvApplication
import com.ambient.tv.network.ArtworkNetworkState
import com.ambient.tv.network.ArtworkNetworkTarget
import com.ambient.tv.network.artworkNetworkTarget
import com.ambient.tv.network.artworkNetworkAccessChanges
import kotlinx.coroutines.flow.collect

private val UnblockedArtworkNetworkState = ArtworkNetworkState()

/** Only this image's blocked/recovered state can recompose it; other health reports are ignored. */
@Composable
internal fun rememberArtworkNetworkAccess(model: Any?, headers: Map<String, String> = emptyMap()): ArtworkNetworkState {
    if (model !is String) return UnblockedArtworkNetworkState
    val target = remember(model) { artworkNetworkTarget(model) }
    // Local file cover bridges and non-HTTP models cannot be blocked by this policy.
    if (target == ArtworkNetworkTarget.Local) return UnblockedArtworkNetworkState
    val access = (LocalContext.current.applicationContext as? AmbientTvApplication)?.mediaArtworkNetworkAccess
    val state = remember(model, headers, access) {
        mutableStateOf(ArtworkNetworkState(blocked = access?.blocked(target, headers) == true))
    }
    LaunchedEffect(model, headers, access) {
        if (access != null) {
            artworkNetworkAccessChanges(access.changes) { access.blocked(target, headers) }
                .collect { blocked ->
                    val current = state.value
                    if (current.blocked != blocked) state.value = current.update(blocked)
                }
        }
    }
    return state.value
}

/** Keep the primary subscription alive for recovery; compose a second one only for a fallback. */
@Composable
internal inline fun activeArtworkNetworkState(
    candidateIndex: Int,
    primary: ArtworkNetworkState,
    fallback: @Composable () -> ArtworkNetworkState,
): ArtworkNetworkState = if (candidateIndex == 0) primary else fallback()

/**
 * Successful backdrops freeze their request's network state. The incoming image shares
 * its already-observed state; only an unresolved outgoing layer needs a separate observer.
 */
@Composable
internal inline fun backdropArtworkNetworkState(
    successful: ArtworkNetworkState?,
    current: ArtworkNetworkState,
    matchesCurrent: Boolean,
    observeOutgoing: @Composable () -> ArtworkNetworkState,
): ArtworkNetworkState = successful ?: if (matchesCurrent) current else observeOutgoing()

/** A revision of another post does not invalidate this tile's composition. */
@Composable
internal fun rememberMonogramArtworkKey(model: String?): String? {
    val context = LocalContext.current
    val repository = remember(context, model != null) {
        if (model != null) (context.applicationContext as? AmbientTvApplication)?.telegramRepository?.get() else null
    }
    val state = remember(model, repository) {
        mutableStateOf(model?.let { repository?.artworkCacheKey(it) })
    }
    LaunchedEffect(model, repository) {
        if (model != null && repository != null) {
            repository.artworkRevision.collect {
                val key = repository.artworkCacheKey(model)
                if (state.value != key) state.value = key
            }
        }
    }
    return state.value
}
