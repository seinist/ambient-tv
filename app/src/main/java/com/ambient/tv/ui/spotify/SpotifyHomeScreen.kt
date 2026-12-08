package com.ambient.tv.ui.spotify

import com.ambient.tv.ui.common.collectAsCurrentState
import com.ambient.tv.ui.common.claimBrowseStartupFocusOnInput

import com.ambient.tv.spotify.SpotifyEntityType

import com.ambient.tv.ui.theme.animatedFocusSurface
import com.ambient.tv.ui.theme.appControlSurface
import com.ambient.tv.ui.theme.screenGutter
import androidx.activity.compose.BackHandler
import com.ambient.tv.ui.mobile.deviceDp

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import com.ambient.tv.ui.common.TvLazyVerticalGrid as LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Login
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.ambient.tv.ui.common.artworkSkeletonPlate
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextAlign
import com.ambient.tv.ui.common.CenteredMarqueeTitle
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import com.ambient.tv.R
import com.ambient.tv.spotify.SpotifyBrowseItem
import com.ambient.tv.ui.common.ArtworkImage
import com.ambient.tv.ui.common.ScreensaverArtworkRegistry
import com.ambient.tv.ui.common.PageHeader
import com.ambient.tv.ui.common.pageContentUp
import androidx.compose.foundation.focusGroup
import com.ambient.tv.ui.common.TvChip
import com.ambient.tv.ui.common.activateOnTvKey
import com.ambient.tv.ui.common.noSurfaceScale
import com.ambient.tv.ui.common.transparentSurfaceColors
import com.ambient.tv.ui.common.mediaFocusMotion
import com.ambient.tv.ui.common.overlayLazyGridScrollbar
import com.ambient.tv.ui.common.resolveContentFocusTarget
import com.ambient.tv.ui.common.BrowseFocusContentIdentity
import com.ambient.tv.ui.common.BrowseFocusInitialTarget
import com.ambient.tv.ui.common.RegisterBrowseFocusGrid
import com.ambient.tv.ui.common.RegisterBrowseFocusFallback
import com.ambient.tv.ui.common.browseFocusTarget
import com.ambient.tv.ui.common.LocalBrowseFocusReturnState
import com.ambient.tv.ui.navigation.ReportSidebarContentReady
import com.ambient.tv.util.runBestEffort
import kotlinx.coroutines.delay

@Composable
fun SpotifyHomeScreen(
    onOpen: (SpotifyBrowseItem) -> Unit,
    onNowPlaying: () -> Unit,
    initialSectionKey: String? = null,
    onBack: (() -> Unit)? = null,
    viewModel: SpotifyHomeViewModel = hiltViewModel(),
) {
    val state = viewModel.state.collectAsCurrentState()
    val navigationReturn = com.ambient.tv.ui.common.rememberNavigationPlaybackReturn()
    com.ambient.tv.ui.common.RefreshOnEnterAndReconnect(setOf("spotify")) { viewModel.enter(initialSectionKey) }
    val expectedSectionKey = initialSectionKey ?: "home"
    val focusStateKey = remember(expectedSectionKey) { "spotify:$expectedSectionKey" }
    val startupFocus = com.ambient.tv.ui.common.rememberBrowseStartupFocusGate(
        focusStateKey, explicitReturn = navigationReturn != null,
    )
    val followFirst = startupFocus.followsFirst(navigationReturn != null)
    val focusItemId = remember(focusStateKey, state.items, navigationReturn?.revision, followFirst) {
        val played = navigationReturn?.itemId?.removePrefix("spotify:track:")
        val returnedId = state.items.firstOrNull { it.type == SpotifyEntityType.TRACK && it.id == played }?.let(::spotifyFocusId)
        resolveContentFocusTarget(
            savedItemId = returnedId ?: if (followFirst) null else viewModel.focusedItemId(focusStateKey),
            savedRowId = null,
            rows = listOf(null to state.items.map(::spotifyFocusId)),
        ).itemId
    }
    ReportSidebarContentReady(!state.awaitingInitialContent(expectedSectionKey))
    if (onBack != null) {
        BackHandler { onBack() }
    }
    val signInFocusRequester = remember { FocusRequester() }
    val nowPlayingFocusRequester = remember { FocusRequester() }
    val firstItemFocusRequester = remember { FocusRequester() }
    var initialContentFocusPending by remember(expectedSectionKey) { mutableStateOf(true) }
    val gridState = androidx.compose.runtime.key(navigationReturn?.revision) { com.ambient.tv.ui.common.rememberBrowseGridState(
        initialFirstVisibleItemIndex = state.items.indexOfFirst { spotifyFocusId(it) == focusItemId }.coerceAtLeast(0),
    ) }
    BrowseFocusContentIdentity(listOf(expectedSectionKey, state.sectionKey, state.query, navigationReturn?.revision))
    RegisterBrowseFocusGrid(gridState, remember(state.items) { state.items.map(::spotifyFocusId) })
    val failed = state.error != null || state.errorRes != null
    if (!state.loading && state.sectionKey == expectedSectionKey && !failed) BrowseFocusInitialTarget(focusItemId)
    com.ambient.tv.ui.common.BrowseStartupFollowFirst(
        gate = startupFocus,
        target = state.items.firstOrNull()?.let { com.ambient.tv.ui.common.BrowseFocusKey(null, spotifyFocusId(it), true) },
        explicitReturn = navigationReturn != null,
        enabled = !state.loading && state.sectionKey == expectedSectionKey && !failed,
    )
    val playbackReturn = com.ambient.tv.ui.common.rememberBrowsePlaybackReturn(
        token = navigationReturn?.revision,
        target = focusItemId?.let { com.ambient.tv.ui.common.BrowseFocusKey(null, it, true) },
        enabled = !state.loading && state.sectionKey == expectedSectionKey && !failed,
    )
    RegisterBrowseFocusFallback {
        if (state.awaitingInitialContent(expectedSectionKey)) null
        else if (failed || state.items.isEmpty()) {
            val target = if (state.webAuthorized) nowPlayingFocusRequester else signInFocusRequester
            runCatching { target.requestFocus() }.getOrDefault(false)
        } else false
    }
    val sharedFocusOwner = LocalBrowseFocusReturnState.current != null
    LaunchedEffect(state.loading, state.items, state.sectionKey, state.webAuthorized, initialContentFocusPending, focusItemId, sharedFocusOwner) {
        if (!initialContentFocusPending || state.sectionKey != expectedSectionKey || state.loading) return@LaunchedEffect
        if (sharedFocusOwner) {
            initialContentFocusPending = false
            return@LaunchedEffect
        }
        val failed = state.error != null || state.errorRes != null
        delay(140)
        // The grid state was created while loading (no items yet): bring the saved tile into view first.
        val savedIndex = state.items.indexOfFirst { spotifyFocusId(it) == focusItemId }
        if (!failed && savedIndex > 0) runBestEffort { gridState.scrollToItem(savedIndex) }
        val requester = when {
            // With an error the header still offers sign-in or Now playing.
            failed -> if (!state.webAuthorized) signInFocusRequester else nowPlayingFocusRequester
            state.items.isNotEmpty() -> firstItemFocusRequester
            !state.webAuthorized -> signInFocusRequester
            else -> nowPlayingFocusRequester
        }
        repeat(4) {
            if (runCatching { requester.requestFocus() }.getOrDefault(false)) {
                initialContentFocusPending = false
                return@LaunchedEffect
            }
            delay(32)
        }
    }
    val focusChain = com.ambient.tv.ui.common.rememberPageFocusChain()
    Column(Modifier.fillMaxSize().claimBrowseStartupFocusOnInput(startupFocus)
        .padding(start = screenGutter(), end = screenGutter(), bottom = screenGutter(), top = com.ambient.tv.ui.common.pageHeaderTop(screenGutter())), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        PageHeader(focusChain = focusChain, actions = {
            TvChip(
                text = when {
                    state.authBusy -> stringResource(R.string.action_signing_in)
                    state.webAuthorized -> stringResource(R.string.action_sign_out)
                    else -> stringResource(R.string.action_sign_in)
                },
                modifier = Modifier.focusRequester(signInFocusRequester),
                icon = if (state.webAuthorized) Icons.AutoMirrored.Filled.Logout else Icons.AutoMirrored.Filled.Login,
                loading = state.authBusy,
                iconOnly = true,
                onClick = if (state.webAuthorized) viewModel::logout else viewModel::login,
            )
            TvChip(stringResource(R.string.action_now_playing), modifier = Modifier.focusRequester(nowPlayingFocusRequester), icon = Icons.Default.PlayArrow, iconOnly = true, onClick = onNowPlaying)
            TvChip(stringResource(R.string.action_reload), icon = Icons.Filled.Refresh,
                iconOnly = true, loading = state.loading || state.refreshing,
                enabled = state.webAuthorized && !state.authBusy,
                onClick = { initialContentFocusPending = false; viewModel.reload() })
        }) {
            com.ambient.tv.ui.common.SystemPageTitle(com.ambient.tv.ui.common.MediaSystem.SPOTIFY)
            val webStatus = if (state.webAuthorized) stringResource(R.string.spotify_web_authorized, state.accountName ?: stringResource(R.string.spotify_title)) else stringResource(R.string.spotify_web_unauthorized)
            val connectStatus = if (state.connected) stringResource(R.string.spotify_connect_connected) else stringResource(R.string.spotify_connect_hint)
            Text("$webStatus  •  $connectStatus", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (!state.nativeAvailable) {
            com.ambient.tv.ui.common.StatusLine(stringResource(R.string.spotify_native_missing), com.ambient.tv.ui.common.StatusTone.ERROR)
        }
        val browseError = state.errorRes?.let { stringResource(it) } ?: state.error
        // Keep refresh failures as a small banner only when cached tiles remain visible.
        if (state.items.isNotEmpty()) browseError?.let {
            com.ambient.tv.ui.common.StatusLine(it, com.ambient.tv.ui.common.StatusTone.ERROR)
        }
        when {
            state.awaitingInitialContent(expectedSectionKey) -> SpotifyHomeSkeleton()
            !state.webAuthorized -> {
                com.ambient.tv.ui.common.BrowseStatusPanel(
                    title = stringResource(R.string.spotify_error_not_authorized_settings),
                    kind = com.ambient.tv.ui.common.BrowseStatusKind.INFO,
                    actionLabel = stringResource(R.string.action_sign_in),
                    onAction = viewModel::login,
                )
            }
            browseError != null && state.items.isEmpty() -> {
                com.ambient.tv.ui.common.BrowseStatusPanel(
                    title = browseError,
                    kind = com.ambient.tv.ui.common.BrowseStatusKind.ERROR,
                    actionLabel = stringResource(R.string.action_reload),
                    onAction = viewModel::reload,
                )
            }
            state.canConfirmEmptySection(expectedSectionKey) -> {
                com.ambient.tv.ui.common.BrowseStatusPanel(
                    title = com.ambient.tv.ui.common.systemString(com.ambient.tv.ui.common.MediaSystem.SPOTIFY, R.string.spotify_empty),
                )
            }
            else -> com.ambient.tv.ui.common.ArtworkAheadScope(gridState, modelAt = { state.items.getOrNull(it)?.artworkUrl }) { LazyVerticalGrid(columns = GridCells.Adaptive(deviceDp(190.dp, 144.dp)), modifier = Modifier.fillMaxSize().then(playbackReturn.modifier).overlayLazyGridScrollbar(gridState).pageContentUp(focusChain).focusGroup(), state = gridState, contentPadding = PaddingValues(bottom = 40.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                items(state.items, key = { "${it.type}:${it.id}" }) { item ->
                    SpotifyTile(
                        item,
                        { onOpen(item) },
                        { viewModel.play(item, onNowPlaying) },
                        onFocused = { viewModel.onItemFocused(focusStateKey, item) },
                        modifier = if (spotifyFocusId(item) == focusItemId) Modifier.focusRequester(firstItemFocusRequester) else Modifier,
                    )
                }
            } }
        }
    }
}

@Composable
private fun SpotifyTile(
    item: SpotifyBrowseItem,
    onOpen: () -> Unit,
    onPlay: () -> Unit,
    onFocused: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LaunchedEffect(item.artworkUrl) { item.artworkUrl?.let { ScreensaverArtworkRegistry.offer(it) } }
    var focused by remember { mutableStateOf(false) }
    val cardShape = RoundedCornerShape(10.dp)
    val activate = if (item.type.name == "TRACK") onPlay else onOpen
    // One focusable Surface only — no nested Play button.
    Surface(
        onClick = activate,
        colors = transparentSurfaceColors(),
        scale = noSurfaceScale(),
        shape = ClickableSurfaceDefaults.shape(shape = cardShape),
        modifier = modifier.browseFocusTarget(spotifyFocusId(item)).width(deviceDp(190.dp, 160.dp)).mediaFocusMotion(focused).activateOnTvKey(onClick = activate).onFocusChanged {
            focused = it.isFocused
            if (it.isFocused) onFocused()
        },
    ) {
        Column(
            Modifier
                .animatedFocusSurface(
                focused = focused, shape = cardShape,
                focusedBackground = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                unfocusedBackground = MaterialTheme.colorScheme.surface.copy(alpha = 0.72f),
                focusedBorder = MaterialTheme.colorScheme.primary,
                unfocusedBorder = Color.White.copy(alpha = 0.08f),
                borderWidth = 2.dp,
            )
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(Modifier.fillMaxWidth().aspectRatio(1f)) {
                if (item.artworkUrl != null) {
                    ArtworkImage(
                        item.artworkUrl,
                        item.title,
                        modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(8.dp)).background(Color.DarkGray),
                        contentScale = ContentScale.Crop,
                        staggerUncached = true,
                        prioritizeUncached = focused,
                    )
                } else Box(Modifier.fillMaxSize().background(Color.DarkGray, RoundedCornerShape(8.dp)), contentAlignment = Alignment.Center) { androidx.compose.material3.Icon(Icons.Default.MusicNote, null) }
                com.ambient.tv.companion.PlaybackBadge(com.ambient.tv.companion.playbackIndicator(com.ambient.tv.companion.CompanionMedia("spotify:${item.type.name.lowercase()}", item.id)), Modifier.align(Alignment.TopStart).padding(5.dp))
                if (focused) {
                    Box(
                        Modifier
                            .align(Alignment.BottomEnd)
                            .padding(6.dp)
                            .appControlSurface(focused = focused, shape = RoundedCornerShape(999.dp), prominent = true)
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            androidx.compose.material3.Icon(Icons.Default.PlayArrow, contentDescription = null, tint = MaterialTheme.colorScheme.onSurface)
                            Text(stringResource(R.string.spotify_play), color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
            CenteredMarqueeTitle(item.title, focused = focused)
            item.subtitle?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()) }
        }
    }
}

private fun spotifyFocusId(item: SpotifyBrowseItem): String = "${item.type}:${item.id}"


@Composable
private fun SpotifyHomeSkeleton() {
    val pulse = com.ambient.tv.ui.common.rememberSkeletonPulseOrNull()
    LazyVerticalGrid(columns = GridCells.Adaptive(deviceDp(190.dp, 144.dp)), modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 40.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        items(12) {
            Column(Modifier.width(deviceDp(190.dp, 160.dp)).padding(10.dp), verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(8.dp)).artworkSkeletonPlate { com.ambient.tv.ui.common.skeletonLayerAlpha(pulse?.value) })
                Box(Modifier.fillMaxWidth(.76f).height(14.dp).background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha=.55f), RoundedCornerShape(999.dp)))
                // SpotifyTile has no separate 44 dp action button: that old fake button made
                // every placeholder noticeably taller than the tile after its first load.
                Box(Modifier.fillMaxWidth(.52f).height(11.dp).background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha=.42f), RoundedCornerShape(999.dp)))
            }
        }
    }
}

/** A fresh route or in-flight first page is not proof that Spotify returned no items. */
internal fun SpotifyHomeUiState.awaitingInitialContent(expectedSectionKey: String): Boolean =
    loading || (!webAuthorized && authBusy) || (items.isEmpty() && refreshing) ||
        (webAuthorized && sectionKey != expectedSectionKey)

internal fun SpotifyHomeUiState.canConfirmEmptySection(expectedSectionKey: String): Boolean =
    webAuthorized && sectionKey == expectedSectionKey && !loading && !refreshing &&
        error == null && errorRes == null && items.isEmpty()
