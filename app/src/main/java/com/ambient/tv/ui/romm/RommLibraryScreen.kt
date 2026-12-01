package com.ambient.tv.ui.romm

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.ambient.tv.R
import com.ambient.tv.games.library.LibraryGame
import com.ambient.tv.ui.common.MediaSystem
import com.ambient.tv.ui.common.PageFocusLevel
import com.ambient.tv.ui.common.TvActionButton
import com.ambient.tv.ui.common.TvTextField
import com.ambient.tv.ui.common.pageFocusStage
import com.ambient.tv.ui.common.pageHeaderTop
import com.ambient.tv.ui.common.systemName
import com.ambient.tv.ui.games.GameLibraryGames
import com.ambient.tv.ui.games.GameLibraryHeader
import com.ambient.tv.ui.games.GameLibrarySections
import com.ambient.tv.ui.games.GameLibrarySortBar
import com.ambient.tv.ui.games.GameLibraryViewOptionsPanel
import com.ambient.tv.ui.games.rememberGameLibraryBrowseControls
import com.ambient.tv.ui.navigation.ReportSidebarContentReady
import com.ambient.tv.ui.theme.screenGutter

/**
 * RomM's library with the game library's own building blocks: the same header, section chips,
 * sort bar, view options and grid/list/rows, so both feel like one system. The sections are
 * All, Favorites, Recent and RomM's platforms with the names given there.
 */
@Composable
fun RommLibraryScreen(
    initialSection: String,
    onSelect: (LibraryGame) -> Unit,
    onOpenDetails: (LibraryGame) -> Unit,
    onOpenSettings: () -> Unit,
    onBack: () -> Unit,
    model: RommLibraryViewModel = hiltViewModel(),
) {
    val state by model.state.collectAsState()
    val library = state.library
    val controls = rememberGameLibraryBrowseControls()
    var showSearch by remember { mutableStateOf(false) }
    var searchText by rememberSaveable { mutableStateOf("") }
    val listState = rememberLazyListState()
    val gridState = rememberLazyGridState()
    val rowsState = rememberLazyListState()
    val itemRequests = remember { mutableMapOf<String, FocusRequester>() }

    var selectedSection by rememberSaveable(initialSection) { mutableStateOf(initialSection) }
    // Keep the existing saveable map format. These maps are main-thread focus memory,
    // not observable presentation state; publish one revision after updating both.
    val sectionFocus by rememberSaveable { mutableStateOf(hashMapOf<String, String>()) }
    val sectionPosition by rememberSaveable { mutableStateOf(hashMapOf<String, Int>()) }
    var focusRevision by remember { mutableIntStateOf(0) }
    val focusedId = remember(selectedSection, focusRevision) { sectionFocus[selectedSection] }
    val focusedPosition = remember(selectedSection, focusRevision) { sectionPosition[selectedSection] }
    fun selectSection(key: String) {
        if (key == selectedSection) return
        selectedSection = key
        model.section(key)
    }
    com.ambient.tv.ui.common.InPlaceSectionHost(
        com.ambient.tv.ui.common.RommSectionSelection, selectedSection, ::selectSection,
    )
    LaunchedEffect(initialSection) { model.section(selectedSection) }
    LaunchedEffect(searchText) { model.query(searchText) }
    ReportSidebarContentReady(library.ready && library.section == selectedSection)
    BackHandler { if (controls.showOptions) controls.closeOptions() else onBack() }

    val sectionReady = library.section == selectedSection && library.ready
    val games = library.games.takeIf { sectionReady }.orEmpty()
    val focusSection = selectedSection
    val gamePositions = remember(games) {
        HashMap<String, Int>(games.size).apply {
            games.forEachIndexed { index, game -> put(game.fileId, index) }
        }
    }
    fun rememberFocus(id: String?) {
        if (focusSection != selectedSection || id == null) return
        val index = gamePositions[id] ?: return
        if (sectionFocus[focusSection] == id && sectionPosition[focusSection] == index) return
        sectionFocus[focusSection] = id
        sectionPosition[focusSection] = index
        focusRevision++
    }
    com.ambient.tv.ui.common.BrowseFocusContentIdentity(
        listOf(selectedSection, library.query, library.view, library.sortKey, library.sortDescending), restoreInitialTarget = true,
    )
    val event = com.ambient.tv.ui.common.rememberNavigationPlaybackReturn()
    // An accepted return belongs to the category/search at entry, not a later user switch.
    val returnContext = remember(event?.revision) { selectedSection to searchText }
    var returnDismissed by remember(event?.revision) { mutableStateOf(false) }
    val matchesReturnContext = returnContext == (selectedSection to searchText)
    androidx.compose.runtime.SideEffect { if (!matchesReturnContext) returnDismissed = true }
    val returned = event.takeIf { matchesReturnContext && !returnDismissed }
    val fallbackGame = games.getOrNull(com.ambient.tv.ui.games.gameBrowseFocusIndex(
        games.size, focusedId?.let(gamePositions::get), focusedPosition,
    ))
    val returnReady = sectionReady && library.query == searchText
    val returnedGame = returned?.takeIf { returnReady }?.let { games.getOrNull(gamePositions[it.itemId] ?: -1) ?: fallbackGame }
    val initialGame = returnedGame ?: fallbackGame
    if (initialGame != null) com.ambient.tv.ui.common.BrowseFocusInitialTarget(
        initialGame.fileId, row = if (com.ambient.tv.ui.games.gameCinematicView(library.view)) "cinematic" else rommRowKey(initialGame).takeIf { com.ambient.tv.ui.games.gameRowsView(library.view) },
    )
    com.ambient.tv.ui.common.BrowseFocusHoldEntry(!sectionReady || (returned != null && !returnReady))
    val playbackReturn = com.ambient.tv.ui.common.rememberBrowsePlaybackReturn(
        event?.revision,
        returnedGame?.let { com.ambient.tv.ui.common.BrowseFocusKey(if (com.ambient.tv.ui.games.gameCinematicView(library.view)) "cinematic" else rommRowKey(it).takeIf { com.ambient.tv.ui.games.gameRowsView(library.view) }, it.fileId, true) },
    )
    val sections = remember(state.platforms) { listOf("all", "favorites", "recent") + state.platforms.map { it.section } }
    val platformsBySection = remember(state.platforms) { state.platforms.associateBy { it.section } }
    val rommName = systemName(MediaSystem.ROMM)
    // Offline shows beside the header actions, the way every server page shows it.
    val offlineStatus = if (state.offline || state.serverOffline) com.ambient.tv.ui.home.offlineSourcesStatus(listOf("romm")) else null

    androidx.compose.runtime.CompositionLocalProvider(com.ambient.tv.ui.common.LocalPageOfflineStatus provides offlineStatus) {
    Column(
        Modifier.fillMaxSize().then(playbackReturn.modifier).padding(start = screenGutter(), end = screenGutter(),
            top = pageHeaderTop(screenGutter()), bottom = screenGutter()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        GameLibraryHeader(library, managing = false, searchShown = showSearch, controls = controls,
            onManage = null, onSearch = { showSearch = !showSearch }, onRefresh = model::refresh,
            title = platformsBySection[library.section]?.title ?: rommName, system = MediaSystem.ROMM)
        GameLibrarySections(sections, selectedSection, controls,
            platform = { key -> platformsBySection[key]?.let { it.title to it.systemId } }) {
            selectSection(it)
        }
        // Offline is in the header; a refused sign-in or another server error says what happened.
        state.error?.takeIf { !state.offline }?.let { error ->
            Text(error,
                style = MaterialTheme.typography.bodySmall,
                color = if (state.signInRejected) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth().pageFocusStage(controls.focusChain, PageFocusLevel.CONTEXT, controls.scanFocus))
        }
        if (showSearch) TvTextField(searchText, { searchText = it },
            stringResource(R.string.action_search), Modifier.fillMaxWidth()
                .pageFocusStage(controls.focusChain, PageFocusLevel.SEARCH_LOWER, controls.searchFocus))
        GameLibrarySortBar(library, controls, onSort = model::sort, onSortDescending = model::sortDescending)
        when {
            !state.signedIn -> Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.romm_library_signed_out), style = MaterialTheme.typography.bodyMedium)
                TvActionButton(stringResource(R.string.romm_open_settings), onOpenSettings, icon = Icons.Filled.Settings)
            }
            games.isEmpty() -> Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(when {
                    library.busy || !sectionReady -> R.string.player_loading
                    !state.hasCatalog -> R.string.romm_library_not_loaded
                    library.query.isNotBlank() || library.section != "all" -> R.string.game_library_no_results
                    else -> R.string.romm_library_empty
                }), style = MaterialTheme.typography.bodyMedium)
            }
            else -> GameLibraryGames(
                games = games, view = library.view, section = library.section, sortKey = library.sortKey,
                gridColumns = library.gridColumns, listRows = library.listRows, controls = controls,
                focusedId = focusedId, onFocused = ::rememberFocus, itemRequests = itemRequests,
                gamePositions = gamePositions,
                listState = listState, gridState = gridState, rowsState = rowsState,
                onSelect = { rememberFocus(it.fileId); onSelect(it) },
                onOpenDetails = { rememberFocus(it.fileId); onOpenDetails(it) }, onFavorite = model::favorite,
                rowKey = ::rommRowKey, rowTitle = { it },
                showSystem = library.section !in platformsBySection,
            )
        }
    }
    }
    GameLibraryViewOptionsPanel(library, controls,
        onView = model::view, onGridColumns = model::gridColumns, onListRows = model::listRows,
        onSort = model::sort, onSortDescending = model::sortDescending, onTitleStyle = model::titleStyle)
}

/** Rows follow RomM's platforms (their names), not the consoles they map to. */
internal fun rommRowKey(game: LibraryGame): String = game.metadataPlatform ?: game.systemId
