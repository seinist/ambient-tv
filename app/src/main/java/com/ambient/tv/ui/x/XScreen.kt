package com.ambient.tv.ui.x

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Subscriptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import com.ambient.tv.data.local.MediaSelectionPreferences
import com.ambient.tv.ui.common.RightPanelChoice
import com.ambient.tv.ui.common.RightPanelDivider
import com.ambient.tv.ui.common.RightPanelOverlay
import com.ambient.tv.ui.common.RightPanelSectionTitle
import com.ambient.tv.ui.common.ViewOptionsChip
import com.ambient.tv.ui.common.ViewOptionsPanel
import com.ambient.tv.ui.common.ViewPreview
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.ambient.tv.R
import com.ambient.tv.ui.common.BrowseStatusKind
import com.ambient.tv.ui.common.BrowseStatusPanel
import com.ambient.tv.ui.common.MediaSystem
import com.ambient.tv.ui.common.MediaTile
import com.ambient.tv.ui.common.MediaTileStyle
import com.ambient.tv.ui.common.PageChipRow
import com.ambient.tv.ui.common.PageHeader
import com.ambient.tv.ui.common.SkeletonTile
import com.ambient.tv.ui.common.SystemPageTitle
import com.ambient.tv.ui.common.skeletonReveal
import com.ambient.tv.ui.common.TvActionButton
import com.ambient.tv.ui.common.TvChip
import com.ambient.tv.ui.common.TvLazyVerticalGrid
import com.ambient.tv.ui.common.landscapeGridColumns
import com.ambient.tv.ui.common.browseFocusTarget
import com.ambient.tv.ui.common.pageContentUp
import com.ambient.tv.ui.common.pageHeaderTop
import com.ambient.tv.ui.common.rememberPageFocusChain
import com.ambient.tv.ui.mobile.deviceDensityGridCells
import com.ambient.tv.ui.navigation.ReportSidebarContentReady
import com.ambient.tv.ui.theme.screenGutter
import com.ambient.tv.x.XSection

/**
 * The X media library: one section (following, for you, bookmarks, likes, followed accounts)
 * or one account's media as a grid of video cards. Selecting a card plays it in the shared player.
 */
@Composable
fun XScreen(
    sectionKey: String,
    onSelectSection: (String) -> Unit,
    onOpenAccount: (String) -> Unit,
    onOpenSettings: () -> Unit,
    /**
     * A clip card with the page's cards in order and where the page continues (page key, cursor):
     * post page, playback or the choice, per [XViewModel.mediaSelectionBehavior].
     */
    onOpenClip: (String, List<com.ambient.tv.domain.model.MediaItem>, String, String?) -> Unit,
    onBack: () -> Unit,
    viewModel: XViewModel = hiltViewModel(key = "x:$sectionKey"),
) {
    val state by viewModel.state.collectAsState()
    var showViewOptions by remember { mutableStateOf(false) }
    var mediaSelection by remember { mutableStateOf(viewModel.mediaSelectionBehavior) }
    var gridColumns by remember(sectionKey) { mutableIntStateOf(viewModel.gridColumns(sectionKey)) }
    LaunchedEffect(sectionKey) { viewModel.open(sectionKey) }
    ReportSidebarContentReady(!state.loading)
    BackHandler(enabled = showViewOptions) { showViewOptions = false }
    BackHandler(enabled = !showViewOptions) { onBack() }
    val chain = rememberPageFocusChain()
    val gridState = com.ambient.tv.ui.common.rememberBrowseGridState()
    // Like Monogram: Back from the player or a post returns to the card it came from.
    com.ambient.tv.ui.common.BrowseFocusContentIdentity(listOf(sectionKey), restoreInitialTarget = true)
    // Touch and wheel scrolling page on as well, not only remote focus near the end.
    LaunchedEffect(gridState, sectionKey) {
        androidx.compose.runtime.snapshotFlow { gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
            .collect { last -> if (last >= 0 && last >= viewModel.state.value.items.size - 10) viewModel.loadMore() }
    }
    val accountsSection = state.section == XSection.ACCOUNTS
    // Initial load, and the first frame of another section before open() switched the state:
    // placeholder tiles in the grid's own shape (like Monogram and DLNA), never the last section's posts.
    val stale = state.sectionKey != sectionKey
    val pending = xGridPending(state, sectionKey)
    val shownItems = if (stale) emptyList() else state.items
    com.ambient.tv.ui.common.BrowseFocusHoldEntry(pending)
    com.ambient.tv.ui.common.BrowseFocusInitialTarget(shownItems.firstOrNull()?.ratingKey)
    // Back from a post, the player or an account page: the opened card again (scrolled into view), not the chips.
    val focusKeys = remember(shownItems) { shownItems.map { it.ratingKey } }
    com.ambient.tv.ui.common.RegisterBrowseFocusGrid(gridState, if (pending) emptyList() else focusKeys)
    Box(Modifier.fillMaxSize()) {
    Column(
        Modifier.fillMaxSize().padding(start = screenGutter(), end = screenGutter(), bottom = screenGutter(),
            top = pageHeaderTop(screenGutter())),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        PageHeader(
            focusChain = chain,
            actions = {
                if (state.account != null) TvChip(
                    text = stringResource(R.string.x_section_accounts),
                    icon = Icons.AutoMirrored.Filled.ArrowBack,
                    iconOnly = true,
                    onClick = { onSelectSection(XSection.ACCOUNTS.key) },
                )
                // An account page: Subscribe (local), like SmartTube's channel page.
                state.accountUser?.let { user ->
                    val (subscribed, toggle) = rememberXSubscription(user)
                    TvChip(
                        text = stringResource(if (subscribed) R.string.youtube_subscribed else R.string.youtube_subscribe),
                        selected = subscribed,
                        icon = Icons.Filled.Subscriptions,
                        iconOnly = true,
                        onClick = toggle,
                    )
                }
                TvChip(
                    text = stringResource(R.string.action_reload),
                    icon = Icons.Filled.Refresh,
                    iconOnly = true,
                    loading = state.loading || state.loadingMore,
                    onClick = { viewModel.open(sectionKey, refresh = true) },
                )
                // Like SmartTube and Monogram: the view options are the rightmost action.
                ViewOptionsChip(0, onClick = { showViewOptions = true })
            },
        ) {
            SystemPageTitle(MediaSystem.X)
            // Like SmartTube: the selected chip already names the section; only an account page says whose it is.
            state.account?.let { account ->
                Text(
                    "@$account",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (!state.signedOut) {
            PageChipRow(chain, selectedIndex = state.section?.let { state.sections.indexOf(it) }?.takeIf { it >= 0 }) {
                items(state.sections, key = { it.key }) { section ->
                    // An account page has no selected chip; the first one then anchors the chip row's focus.
                    val anchor = state.section == section || (state.section == null && section == state.sections.firstOrNull())
                    TvChip(
                        text = stringResource(xSectionTitle(section)),
                        selected = state.section == section,
                        icon = xSectionIcon(section),
                        modifier = if (anchor) Modifier.focusRequester(chain.selectedChip) else Modifier,
                        onClick = { onSelectSection(section.key) },
                    )
                }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                !pending && state.problem != null && shownItems.isEmpty() -> BrowseStatusPanel(
                    title = stringResource(when (state.problem) {
                        XProblem.SIGNED_OUT -> R.string.x_signed_out
                        XProblem.UNAVAILABLE -> R.string.x_section_unavailable
                        else -> R.string.x_error
                    }),
                    body = when (state.problem) {
                        XProblem.SIGNED_OUT -> stringResource(R.string.x_session_expired)
                        XProblem.RATE_LIMITED -> stringResource(R.string.x_rate_limited)
                        else -> null
                    },
                    kind = if (state.problem == XProblem.FAILED || state.problem == XProblem.RATE_LIMITED) BrowseStatusKind.ERROR
                        else BrowseStatusKind.INFO,
                    actionLabel = stringResource(if (state.signedOut) R.string.nav_settings else R.string.action_reload),
                    onAction = if (state.signedOut) onOpenSettings else ({ viewModel.open(sectionKey, refresh = true) }),
                    modifier = Modifier.fillMaxSize(),
                )
                !pending && !state.loading && shownItems.isEmpty() -> BrowseStatusPanel(
                    title = stringResource(R.string.x_empty),
                    // Subscriptions start empty: say where to subscribe.
                    body = if (state.section == XSection.SUBSCRIPTIONS) stringResource(R.string.x_subscriptions_empty) else null,
                    kind = BrowseStatusKind.EMPTY,
                    actionLabel = stringResource(R.string.action_reload),
                    onAction = { viewModel.open(sectionKey, refresh = true) },
                    modifier = Modifier.fillMaxSize(),
                )
                else -> TvLazyVerticalGrid(
                    columns = if (accountsSection) deviceDensityGridCells(gridColumns, 150.dp, 8)
                        else deviceDensityGridCells(landscapeGridColumns(gridColumns), 260.dp, 4),
                    modifier = Modifier.fillMaxSize().skeletonReveal(loading = pending).pageContentUp(chain).focusGroup(),
                    state = gridState,
                    contentPadding = PaddingValues(top = 6.dp, bottom = 36.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    userScrollEnabled = !pending,
                ) {
                    if (pending) items(if (accountsSection) X_ACCOUNT_SKELETONS else X_POST_SKELETONS, contentType = { "skeleton" }) {
                        SkeletonTile(style = if (accountsSection) MediaTileStyle.POSTER else MediaTileStyle.LANDSCAPE,
                            showDescription = false, fillCell = true)
                    }
                    itemsIndexed(shownItems, key = { _, item -> item.ratingKey }) { index, item ->
                        MediaTile(
                            item = item,
                            style = if (accountsSection) MediaTileStyle.POSTER else MediaTileStyle.LANDSCAPE,
                            // Like SmartTube's cards: the post text is the title, author and age the line under it.
                            showDescription = false,
                            fillCell = true,
                            modifier = Modifier.browseFocusTarget(item.ratingKey),
                            onFocused = { if (index >= shownItems.size - 10) viewModel.loadMore() },
                            onClick = {
                                if (accountsSection) onOpenAccount(item.ratingKey.substringAfter("user:"))
                                else onOpenClip(item.ratingKey, state.items, state.sectionKey, state.cursor)
                            },
                        )
                    }
                    if (state.pageFailed && !stale) item(key = "x-page-retry", span = { GridItemSpan(maxLineSpan) }) {
                        Box(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                            TvActionButton(text = stringResource(R.string.x_load_more), onClick = viewModel::loadMore)
                        }
                    }
                }
            }
        }
    }
    if (showViewOptions) {
        RightPanelOverlay(onOutsideTap = { showViewOptions = false }) {
            Box(Modifier.align(Alignment.TopEnd)) {
                ViewOptionsPanel(
                    views = emptyList(), selectedView = "", onView = {},
                    gridColumns = gridColumns, listRows = 1,
                    onGridColumns = { gridColumns = it; viewModel.setGridColumns(sectionKey, it) },
                    onListRows = {},
                    densityPreview = if (accountsSection) ViewPreview.POSTER else ViewPreview.LANDSCAPE,
                    onClose = { showViewOptions = false },
                    extraContent = {
                        RightPanelDivider()
                        RightPanelSectionTitle(
                            stringResource(R.string.telegram_media_selection_title),
                            stringResource(R.string.x_media_selection_hint),
                        )
                        listOf(MediaSelectionPreferences.DETAILS, MediaSelectionPreferences.PLAY, MediaSelectionPreferences.ASK).forEach { behavior ->
                            RightPanelChoice(
                                text = stringResource(when (behavior) {
                                    MediaSelectionPreferences.DETAILS -> R.string.settings_media_selection_details
                                    MediaSelectionPreferences.ASK -> R.string.settings_media_selection_ask
                                    else -> R.string.settings_media_selection_play
                                }),
                                selected = mediaSelection == behavior,
                                onClick = {
                                    viewModel.mediaSelectionBehavior = behavior
                                    mediaSelection = viewModel.mediaSelectionBehavior
                                },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    },
                )
            }
        }
    }
    }
}

/** Enough placeholder tiles to fill the screen at the densest grid; more are never laid out. */
private const val X_POST_SKELETONS = 24
private const val X_ACCOUNT_SKELETONS = 40

/** Placeholder tiles instead of content: the first page is still loading, or the state is still another section's. */
internal fun xGridPending(state: XBrowseState, sectionKey: String): Boolean =
    state.sectionKey != sectionKey || (state.items.isEmpty() && state.loading && state.problem == null)
