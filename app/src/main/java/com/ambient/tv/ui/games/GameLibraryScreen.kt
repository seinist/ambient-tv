package com.ambient.tv.ui.games

import android.content.ActivityNotFoundException
import com.ambient.tv.ui.common.dialogFooterStart
import com.ambient.tv.ui.common.initialDialogFocus
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.LibraryBooks
import androidx.compose.material.icons.filled.*
import androidx.compose.runtime.*
import kotlinx.coroutines.flow.firstOrNull
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.background
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import com.ambient.tv.R
import com.ambient.tv.data.files.FileSource
import com.ambient.tv.ui.files.NetworkSourceDialog
import com.ambient.tv.games.GameSystems
import com.ambient.tv.games.metadata.GameNameDatabases
import com.ambient.tv.games.library.LibraryGame
import com.ambient.tv.games.library.LocalGameBrowseItem
import com.ambient.tv.domain.model.GameBrowseItem
import com.ambient.tv.games.library.backdropModel
import com.ambient.tv.games.library.GameCoverFormats
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.isSpecified
import com.ambient.tv.games.library.GameLibraryFolder
import com.ambient.tv.ui.common.AlphabetBar
import com.ambient.tv.ui.common.alphabetTrackedLetter
import com.ambient.tv.games.library.gameIndexLetter
import com.ambient.tv.ui.common.AppDialog
import com.ambient.tv.ui.common.LocalBrowseRightIndexFocus
import com.ambient.tv.ui.common.TvActionButton
import com.ambient.tv.ui.common.TvChip
import com.ambient.tv.ui.common.TvLazyColumn
import com.ambient.tv.ui.common.TvLazyVerticalGrid
import com.ambient.tv.ui.common.TvTextField
import com.ambient.tv.ui.common.browseFocusTarget
import com.ambient.tv.ui.common.cancelBrowseRefreshRecoveryOnInput
import com.ambient.tv.ui.common.activateOnTvKey
import com.ambient.tv.ui.common.bringFocusedContextIntoView
import com.ambient.tv.ui.common.PageFocusLevel
import com.ambient.tv.ui.common.pageFocusStage
import com.ambient.tv.ui.common.pageContentUp
import com.ambient.tv.ui.common.pageHeaderTop
import com.ambient.tv.ui.common.RegisterBrowseFocusGrid
import com.ambient.tv.ui.common.RegisterBrowseFocusList
import com.ambient.tv.ui.common.RegisterBrowseFocusRows
import com.ambient.tv.ui.common.mediaFocusMotion
import com.ambient.tv.ui.common.browseCardSurface
import com.ambient.tv.ui.common.ContentSectionHeader
import com.ambient.tv.ui.common.RegisterRowColumnFocus
import com.ambient.tv.ui.common.RowColumnFocus
import com.ambient.tv.ui.common.rememberRowColumnFocus
import com.ambient.tv.ui.common.rowColumnFocusNavigation
import com.ambient.tv.ui.common.rowColumnFocusTarget
import com.ambient.tv.ui.common.rowColumnFocusWrapRight
import com.ambient.tv.ui.common.noSurfaceScale
import com.ambient.tv.ui.common.noSurfaceBorder
import com.ambient.tv.ui.common.transparentSurfaceColors
import com.ambient.tv.ui.navigation.ReportSidebarContentReady
import com.ambient.tv.ui.theme.animatedFocusSurface
import com.ambient.tv.ui.theme.screenGutter
import com.ambient.tv.ui.mobile.LocalHandheldUi
import com.ambient.tv.ui.sound.LocalUiSoundPlayer
import com.ambient.tv.ui.sound.rememberUiSoundAction
import com.ambient.tv.ui.mobile.deviceDensityGridCells
import com.ambient.tv.ui.mobile.deviceGridCells
import com.ambient.tv.util.runBestEffort
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.Locale

/** Use a dedicated touch target on handheld; keep TV chip focus/navigation on television. */
@Composable
internal fun GameScanCancelButton(onCancel: () -> Unit) {
    val label = stringResource(R.string.game_library_scan_cancel)
    if (LocalHandheldUi.current) {
        androidx.compose.material3.IconButton(onClick = onCancel, modifier = Modifier.size(48.dp)) {
            androidx.compose.material3.Icon(Icons.Filled.Close, contentDescription = label,
                tint = MaterialTheme.colorScheme.onSurface)
        }
    } else {
        TvChip(text = label, icon = Icons.Filled.Close, iconOnly = true, onClick = onCancel)
    }
}

/** The folder manager keeps one destination visible at a time; neither ROMs nor OSD are altered. */
internal enum class GameLibraryManagerPage { HOME, ADD, SOURCES, FOLDER }

/** The existing app's Files source and game player remain responsible for transport and playback. */
@Composable
fun GameLibraryScreen(
    initialSection: String,
    onSelect: (LibraryGame) -> Unit,
    onOpenDetails: (LibraryGame) -> Unit,
    onOpenGameSettings: (String?) -> Unit = {},
    startManaging: Boolean = false,
    onBack: () -> Unit,
    model: GameLibraryViewModel = hiltViewModel(),
    embeddedManager: Boolean = false,
    modifier: Modifier = Modifier,
    startNameDatabases: Boolean = false,
    focusSettingsContent: () -> Unit = {},
    embeddedRootHandlesBack: Boolean = true,
) {
    val state by model.state.collectAsState()
    val managing = startManaging || embeddedManager
    var choosingSystem by rememberSaveable { mutableStateOf(false) }
    var reassignFolderId by rememberSaveable { mutableStateOf<String?>(null) }
    var networkEditor by remember { mutableStateOf<FileSource?>(null) }
    var removing by remember { mutableStateOf<GameLibraryFolder?>(null) }
    var metadataSettingsOpen by remember { mutableStateOf(false) }
    var choosingDatSystem by remember { mutableStateOf(false) }
    var choosingNameDatabase by rememberSaveable(startNameDatabases) { mutableStateOf(startNameDatabases) }
    var datSystemId by rememberSaveable { mutableStateOf("snes") }
    var managerPage by rememberSaveable { mutableStateOf(GameLibraryManagerPage.HOME) }
    var selectedFolderId by rememberSaveable { mutableStateOf<String?>(null) }
    val controls = rememberGameLibraryBrowseControls()
    val handheld = LocalHandheldUi.current
    val metadataSettingsFocus = remember { FocusRequester() }
    var restoreMetadataFocus by remember { mutableStateOf(false) }
    var showSearch by rememberSaveable { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val gridState = rememberLazyGridState()
    val rowsState = rememberLazyListState()
    val itemRequests = remember { mutableMapOf<String, FocusRequester>() }
    var searchText by rememberSaveable { mutableStateOf("") }

    // The route is an initial entry point, not the currently selected chip. Navigation
    // Compose saves this selection with the back stack entry while the player is open.
    var selectedSection by rememberSaveable(initialSection) { mutableStateOf(initialSection) }
    val sectionFocus by rememberSaveable(stateSaver = gameBrowseFocusIdsSaver) { mutableStateOf(hashMapOf<String, String>()) }
    val sectionPosition by rememberSaveable(stateSaver = gameBrowseFocusPositionsSaver) { mutableStateOf(hashMapOf<String, Int>()) }
    val focusMemory = remember(sectionFocus, sectionPosition) { GameBrowseFocusMemory(sectionFocus, sectionPosition) }
    val (focusedId, focusedPosition) = focusMemory.selection(selectedSection)
    var openGameJob by remember { mutableStateOf<Job?>(null) }
    fun selectSection(key: String) {
        if (key == selectedSection) return
        selectedSection = key
        model.section(key)
    }
    if (!managing) com.ambient.tv.ui.common.InPlaceSectionHost(
        com.ambient.tv.ui.common.GameSectionSelection, selectedSection, ::selectSection,
    )
    LaunchedEffect(initialSection, managing) {
        if (managing) { model.openManager(); model.refreshNameCatalogs() } else model.section(selectedSection)
    }
    LaunchedEffect(searchText, managing) { if (!managing) model.query(searchText) }
    if (!embeddedManager) ReportSidebarContentReady(state.ready && state.section == selectedSection)

    fun handleBack() {
        when {
            removing != null -> removing = null
            metadataSettingsOpen -> { metadataSettingsOpen = false; restoreMetadataFocus = true }
            controls.showOptions -> controls.closeOptions()
            choosingDatSystem -> choosingDatSystem = false
            choosingNameDatabase -> if (startNameDatabases) onBack() else choosingNameDatabase = false
            choosingSystem -> { choosingSystem = false; reassignFolderId = null }
            state.selectedSource != null -> if (!model.folderUp()) model.closePicker()
            managerPage != GameLibraryManagerPage.HOME -> { managerPage = GameLibraryManagerPage.HOME; selectedFolderId = null }
            else -> onBack()
        }
    }
    val settingsBack = com.ambient.tv.ui.settings.LocalSettingsNestedBack.current
    val rowReturn = com.ambient.tv.ui.settings.LocalSettingsRowReturn.current
    val managerStates = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    val managerReturnKeys by rememberSaveable(stateSaver = gameBrowseFocusIdsSaver) { mutableStateOf(hashMapOf<String, String>()) }
    val managerViewKey = listOf(managerPage.name, selectedFolderId.orEmpty(), choosingSystem.toString(),
        choosingDatSystem.toString(), choosingNameDatabase.toString(), state.selectedSource?.id.orEmpty(),
        state.browsedPaths.lastOrNull()?.first.orEmpty()).joinToString("|")
    fun recordManagerOpener() {
        rowReturn?.takeActivation()?.key?.let {
            managerReturnKeys[managerViewKey] = it
            if (managerReturnKeys.size > 32) {
                val evicted = managerReturnKeys.keys.firstOrNull { key -> key != managerViewKey }
                if (evicted != null) {
                    managerReturnKeys.remove(evicted)
                    managerStates.removeState(evicted)
                }
            }
        }
    }
    if (embeddedManager) {
        val managerPath = com.ambient.tv.ui.settings.LocalSettingsAncestorPath.current + when (managerPage) {
            GameLibraryManagerPage.HOME -> emptyList()
            GameLibraryManagerPage.ADD -> listOf(stringResource(R.string.game_library_add_folder))
            GameLibraryManagerPage.SOURCES -> listOf(stringResource(R.string.game_library_sources_manage))
            GameLibraryManagerPage.FOLDER -> listOfNotNull(state.folders.firstOrNull { it.id == selectedFolderId }?.path)
        } + listOfNotNull(state.selectedSource?.name) + state.browsedPaths.drop(1).map { it.second } +
            listOfNotNull(
                if (choosingSystem) stringResource(R.string.game_library_select_system) else null,
                if (choosingDatSystem) stringResource(R.string.game_library_dat_system) else null,
                if (choosingNameDatabase) stringResource(R.string.game_name_databases_manage) else null,
                if (metadataSettingsOpen) stringResource(R.string.games_settings_metadata_heading) else null,
            )
        val managerOwnsBack = embeddedRootHandlesBack || removing != null || metadataSettingsOpen ||
            controls.showOptions || choosingDatSystem || choosingNameDatabase || choosingSystem ||
            state.selectedSource != null || managerPage != GameLibraryManagerPage.HOME
        com.ambient.tv.ui.settings.RegisterSettingsNestedRoute(settingsBack, managerPath,
            active = managerOwnsBack, showPathWhenInactive = true, back = ::handleBack)
        LaunchedEffect(managerViewKey, state.browsing) {
            if (!handheld && !state.browsing) {
                withFrameNanos { }
                if (rowReturn?.restore(managerReturnKeys[managerViewKey]) != true) focusSettingsContent()
            }
        }
    } else BackHandler { handleBack() }
    val sourcesById = remember(state.sources) { state.sources.associateBy { it.id } }
    // The repository returns just this section/search in final order, off the UI thread.
    val sectionReady = state.section == selectedSection && state.ready
    val games = state.localPresentationGames.takeIf { sectionReady }.orEmpty()
    // Only the explicit activation hydrates a full ROM record. A changed selection or
    // disposed route must never open the result of an obsolete asynchronous lookup.
    val activationIdentity = listOf(selectedSection, searchText, state.query, state.titleStyle, state.sortKey, state.sortDescending)
    val latestActivationIdentity by rememberUpdatedState(activationIdentity)
    fun activateGame(card: GameBrowseItem, callback: (LibraryGame) -> Unit) {
        openGameJob?.cancel()
        val accepted = activationIdentity
        openGameJob = scope.launch {
            val game = model.resolveBrowseGame(card.fileId) ?: return@launch
            if (latestActivationIdentity == accepted) callback(game)
        }
    }
    DisposableEffect(activationIdentity) {
        onDispose { openGameJob?.cancel() }
    }
    val focusSection = selectedSection
    val navigationIndex = state.localBrowseNavigation.takeIf { sectionReady }
    val gamePositions = navigationIndex?.positions ?: remember(games) { gameBrowsePositionIndex(games) { it.fileId } }
    fun rememberFocus(id: String?) {
        if (focusSection != selectedSection || id == null) return
        val index = gamePositions[id] ?: return
        focusMemory.record(focusSection, id, index)
    }
    // Like the other libraries: entering from the sidebar or changing section, view or sort lands
    // on the remembered or first game, not on the header chips.
    if (!managing) com.ambient.tv.ui.common.BrowseFocusContentIdentity(
        listOf(selectedSection, state.query, state.view, state.sortKey, state.sortDescending), restoreInitialTarget = true,
    )
    val event = if (!managing) com.ambient.tv.ui.common.rememberNavigationPlaybackReturn() else null
    // An accepted return belongs to the category/search at entry, not a later user switch.
    val returnContext = remember(event?.revision) { selectedSection to searchText }
    var returnDismissed by remember(event?.revision) { mutableStateOf(false) }
    val matchesReturnContext = returnContext == (selectedSection to searchText)
    androidx.compose.runtime.SideEffect { if (!matchesReturnContext) returnDismissed = true }
    val returned = event.takeIf { matchesReturnContext && !returnDismissed }
    val fallbackGame = games.getOrNull(com.ambient.tv.ui.games.gameBrowseFocusIndex(
        games.size, focusedId?.let(gamePositions::get), focusedPosition,
    ))
    val returnReady = sectionReady && state.query == searchText
    val returnedGame = returned?.takeIf { returnReady }?.let { games.getOrNull(gamePositions[it.itemId] ?: -1) ?: fallbackGame }
    val initialGame = returnedGame ?: fallbackGame
    if (!managing && initialGame != null) com.ambient.tv.ui.common.BrowseFocusInitialTarget(
        initialGame.fileId, row = if (gameCinematicView(state.view)) "cinematic" else gameLibraryRowKey(initialGame, state.section).takeIf { gameRowsView(state.view) },
    )
    if (!managing) com.ambient.tv.ui.common.BrowseFocusHoldEntry(!sectionReady || (returned != null && !returnReady))
    val playbackReturn = com.ambient.tv.ui.common.rememberBrowsePlaybackReturn(
        event?.revision,
        returnedGame?.let { com.ambient.tv.ui.common.BrowseFocusKey(if (gameCinematicView(state.view)) "cinematic" else gameLibraryRowKey(it, state.section).takeIf { gameRowsView(state.view) }, it.fileId, true) },
    )
    val sections = remember(state.folders, state.systems) {
        listOf("all", "favorites", "recent") +
            GameSystems.sortIdsByName(state.folders.map { it.systemId }.filter { it != "auto" } + state.systems)
    }

    val datPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) model.importDat(datSystemId, uri)
    }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) model.addLocalSource(uri)
    }
    LaunchedEffect(state.networkSaveRevision) {
        if (state.networkSaveRevision > 0) networkEditor = null
    }
    LaunchedEffect(metadataSettingsOpen, restoreMetadataFocus, handheld) {
        if (!metadataSettingsOpen && restoreMetadataFocus) {
            if (!handheld) repeat(4) {
                withFrameNanos { }
                if (runCatching { metadataSettingsFocus.requestFocus() }.getOrDefault(false)) {
                    restoreMetadataFocus = false
                    return@LaunchedEffect
                }
            }
            restoreMetadataFocus = false
        }
    }
    Column(
        if (embeddedManager) modifier.fillMaxSize() else modifier.fillMaxSize().then(playbackReturn.modifier).padding(
            start = screenGutter(), end = screenGutter(), top = pageHeaderTop(screenGutter()), bottom = screenGutter()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (!embeddedManager) GameLibraryHeader(state, managing, showSearch, controls,
            onManage = { if (managing) onBack() else onOpenGameSettings("library") },
            onSearch = { showSearch = !showSearch }, onRefresh = model::refreshSection)
        if (embeddedManager && managerPage == GameLibraryManagerPage.HOME && !choosingSystem &&
            !choosingDatSystem && !choosingNameDatabase && state.selectedSource == null) {
            com.ambient.tv.ui.settings.SettingsSubheader(
                stringResource(R.string.games_settings_library_heading), firstInContent = true)
        }
        if (!managing) {
            GameLibrarySections(sections, selectedSection, controls) { selectSection(it) }
            if (state.scanning) {
                Row(Modifier.fillMaxWidth().pageFocusStage(controls.focusChain,
                    PageFocusLevel.CONTEXT, controls.scanFocus),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        gameLibraryProgressMessage(androidx.compose.ui.platform.LocalContext.current, state),
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    GameScanCancelButton {
                        model.cancelScan()
                        if (!handheld) runBestEffort { controls.refreshFocus.requestFocus() }
                    }
                }
            }
            if (showSearch) TvTextField(searchText, { searchText = it },
                stringResource(R.string.action_search), Modifier.fillMaxWidth()
                    .pageFocusStage(controls.focusChain, PageFocusLevel.SEARCH_LOWER, controls.searchFocus))
            GameLibrarySortBar(state, controls, onSort = model::sort, onSortDescending = model::sortDescending)
            state.error?.let { error ->
                com.ambient.tv.ui.common.StatusLine(error, com.ambient.tv.ui.common.StatusTone.ERROR)
            }
            if (!sectionReady) {
                Text(stringResource(R.string.player_loading), style = MaterialTheme.typography.bodyMedium)
            } else if (state.folders.isEmpty()) {
                com.ambient.tv.ui.common.BrowseStatusPanel(stringResource(R.string.game_library_empty),
                    actionLabel = stringResource(R.string.game_library_add_folder), onAction = { onOpenGameSettings("library") },
                    modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp))
            } else if (games.isEmpty()) {
                Text(if (state.busy) stringResource(R.string.player_loading)
                    else stringResource(R.string.game_library_no_results),
                    style = MaterialTheme.typography.bodyMedium)
            } else {
                CompositionLocalProvider(LocalGameLibraryBrowseWindow provides state.localBrowseWindow) {
                    val categoryTitles = gameCategoryRowTitles()
                    val categoryTitle = remember(categoryTitles) { { key: String -> categoryTitles[key] ?: key } }
                    // One console: a row per category. All/favourites/recent keep a row per console.
                    val byCategory = gameRowsByCategory(state.section)
                    GameLibraryGames(
                        rowKey = if (byCategory) ::gameCategoryRowKey else ::gameSystemRowKey,
                        rowTitle = if (byCategory) categoryTitle else ::gameSystemRowTitle,
                        rowOrder = if (byCategory) ::gameCategoryRowOrder else null,
                        games = games, view = state.view, section = state.section, sortKey = state.sortKey,
                        gridColumns = state.gridColumns, listRows = state.listRows, controls = controls,
                        focusedId = focusedId, onFocused = ::rememberFocus, itemRequests = itemRequests,
                        gamePositions = gamePositions, navigationIndex = navigationIndex,
                        listState = listState, gridState = gridState, rowsState = rowsState,
                        onSelect = { rememberFocus(it.fileId); activateGame(it, onSelect) },
                        onOpenDetails = { rememberFocus(it.fileId); activateGame(it, onOpenDetails) }, onFavorite = model::favorite,
                    )
                }
            }
        } else {
            val managerModifier = Modifier.weight(1f).fillMaxWidth()
            Column(if (embeddedManager) managerModifier else managerModifier.pageContentUp(controls.focusChain).focusGroup()) {
                if (state.scanning && !choosingNameDatabase &&
                    (managerPage != GameLibraryManagerPage.FOLDER || state.activeScanFolderId != selectedFolderId)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(gameLibraryProgressMessage(androidx.compose.ui.platform.LocalContext.current, state),
                            modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        GameScanCancelButton(onCancel = model::cancelScan)
                    }
                }
                if (choosingDatSystem) {
                    com.ambient.tv.ui.settings.SettingsSubheader(stringResource(R.string.game_library_dat_system), firstInContent = true)
                    TvLazyColumn(modifier = Modifier.fillMaxSize(), allowUpExit = true,
                        verticalArrangement = Arrangement.spacedBy(7.dp)) {
                        items(GameSystems.alphabetical, key = { it.id }) { system ->
                            com.ambient.tv.ui.common.SettingsNavigationRow(title = system.name, icon = gameSystemVector(system.id), onClick = {
                                datSystemId = system.id
                                choosingDatSystem = false
                                datPicker.launch(arrayOf("application/xml", "text/xml", "*/*"))
                            })
                        }
                    }
                } else if (choosingNameDatabase) {
                    GameNameDatabasePage(state, onLoad = model::loadNameDatabases,
                        onRemove = model::removeNameDatabases, onCancel = model::cancelScan)
                } else {
                    managerStates.SaveableStateProvider(managerViewKey) {
                    GameFolderManager(
                        state = state, choosingSystem = choosingSystem,
                        managerPage = managerPage, selectedFolderId = selectedFolderId,
                        onManagerPage = { recordManagerOpener(); managerPage = it },
                        onOpenFolder = { recordManagerOpener(); selectedFolderId = it.id; managerPage = GameLibraryManagerPage.FOLDER },
                        onChooseSystem = { recordManagerOpener(); choosingSystem = it },
                        onSelectSource = { recordManagerOpener(); model.selectSource(it) },
                        onEnter = { recordManagerOpener(); model.enterFolder(it) },
                        onAdd = { system ->
                            val reassignId = reassignFolderId
                            if (reassignId != null) {
                                state.folders.firstOrNull { it.id == reassignId }?.let {
                                    model.changeFolderSystem(it, system)
                                }
                                choosingSystem = false
                                reassignFolderId = null
                            } else if (model.assign(system)) {
                                choosingSystem = false
                                managerPage = GameLibraryManagerPage.HOME
                                selectedFolderId = null
                            }
                        },
                        onChangeSystem = { recordManagerOpener(); reassignFolderId = it.id; choosingSystem = true },
                        onRemove = { removing = it },
                        onScan = model::scanFolder,
                        onEnrich = model::enrichFolder,
                        onCancelScan = model::cancelScan,
                        onFolderFileVisibility = model::setAlsoShowInFiles,
                        onDeleteSource = model::deleteUnusedGameSource,
                        onAddNetwork = {
                            networkEditor = FileSource(name = "Retro NAS", kind = "smb", showInFiles = false)
                        },
                        onImportDat = { recordManagerOpener(); choosingDatSystem = true },
                        onLoadNameDatabases = {
                            recordManagerOpener()
                            choosingNameDatabase = true
                            model.refreshNameCatalogs()
                        },
                        onMetadataSettings = { metadataSettingsOpen = true },
                        onOpenSystemsSettings = { recordManagerOpener(); onOpenGameSettings("systems") },
                        onOpenAllSettings = { recordManagerOpener(); onOpenGameSettings("home") },
                        metadataSettingsModifier = Modifier.focusRequester(metadataSettingsFocus),
                        onEditSource = { source -> networkEditor = source },
                        onWake = model::wakeCurrentSource,
                        onAddLocal = {
                            try { folderPicker.launch(null) }
                            catch (_: ActivityNotFoundException) { }
                        },
                        onCloseSource = model::closePicker,
                    )
                    }
                }
            }
        }
    }

    removing?.let { folder ->
        AppDialog(
            onDismiss = { removing = null },
            title = stringResource(R.string.game_folder_remove_title),
            hint = stringResource(R.string.game_folder_remove_hint),
            captureInitialFocus = false,
            footer = {
                TvActionButton(stringResource(R.string.game_library_remove), onClick = {
                    model.remove(folder)
                    removing = null
                    managerPage = GameLibraryManagerPage.HOME
                    selectedFolderId = null
                })
                TvActionButton(stringResource(R.string.files_cancel), onClick = { removing = null }, modifier = Modifier.initialDialogFocus().dialogFooterStart())
            },
        ) {
            Text(folder.path.ifBlank {
                sourcesById[folder.sourceId]?.name ?: stringResource(R.string.game_folder_fallback)
            })
        }
    }
    if (metadataSettingsOpen) GameMetadataSettingsPanel(onDismiss = {
        metadataSettingsOpen = false
        restoreMetadataFocus = true
    })
    networkEditor?.let { source ->
        NetworkSourceDialog(
            source = source,
            saving = state.savingNetworkSource,
            testing = state.testingNetworkSource,
            feedback = null,
            wireGuardAvailable = model.wireGuardConfigured(),
            onDismiss = { networkEditor = null },
            onTest = model::testNewNetworkSource,
            onSave = model::saveNewNetworkSource,
        )
    }
    if (!managing) GameLibraryViewOptionsPanel(state, controls,
        onView = model::view, onGridColumns = model::gridColumns, onListRows = model::listRows,
        onSort = model::sort, onSortDescending = model::sortDescending, onTitleStyle = model::titleStyle)
}

/**
 * The games of a library as grid, list or rows, with the A–Z bar: shared by the game library and
 * RomM, so both look and move the same. [rowKey] groups the rows (console, or RomM platform).
 */
@Composable
internal fun <T : GameBrowseItem> GameLibraryGames(
    games: List<T>,
    view: String,
    section: String,
    sortKey: String,
    gridColumns: Int,
    listRows: Int,
    controls: GameLibraryBrowseControls,
    focusedId: String?,
    onFocused: (String?) -> Unit,
    itemRequests: MutableMap<String, FocusRequester>,
    listState: androidx.compose.foundation.lazy.LazyListState,
    gridState: androidx.compose.foundation.lazy.grid.LazyGridState,
    rowsState: androidx.compose.foundation.lazy.LazyListState,
    onSelect: (T) -> Unit,
    onOpenDetails: (T) -> Unit,
    onFavorite: (T) -> Unit,
    rowKey: (T) -> String = { it.systemId },
    rowTitle: (String) -> String = { GameSystems.byId(it)?.name ?: it },
    /** Row order; null sorts rows by title (consoles, platforms). */
    rowOrder: ((String) -> Int)? = null,
    showSystem: Boolean = GameSystems.byId(section) == null,
    gamePositions: Map<String, Int>? = null,
    navigationIndex: GameBrowseNavigationIndex? = null,
) {
    val scope = rememberCoroutineScope()
    val handheld = LocalHandheldUi.current
    var alphabetJumpJob by remember { mutableStateOf<Job?>(null) }
    DisposableEffect(games, view, section, handheld) {
        onDispose { alphabetJumpJob?.cancel() }
    }
    val gameIds = navigationIndex?.ids ?: remember(games) { games.map { it.fileId } }
    val landscape = gameLandscapeView(view)
    val wall = gameWallView(view)
    val cinematic = gameCinematicView(view)
    val rows = gameRowsView(view)
    val list = gameListView(view)
    // Layout and refresh-focus recovery share one ordered grouping of the same snapshot.
    val grouped = remember(games, cinematic, rows, rowKey, rowTitle, rowOrder) {
        if (cinematic) listOf("cinematic" to games)
        else if (rows) games.groupBy(rowKey).toList().let { groups ->
            if (rowOrder != null) groups.sortedWith(compareBy({ rowOrder(it.first) }, { rowTitle(it.first).lowercase(Locale.ROOT) }))
            else groups.sortedBy { rowTitle(it.first).lowercase(Locale.ROOT) }
        }
        else emptyList()
    }
    val groupedKeys = remember(grouped, cinematic, gameIds) {
        if (cinematic) listOf("cinematic" to gameIds)
        else grouped.map { (key, entries) -> key to entries.map { it.fileId } }
    }
    val refreshRows: List<Pair<Any?, List<Any>>> = remember(gameIds, groupedKeys, cinematic, rows) {
        if (cinematic || rows) groupedKeys else listOf(null to gameIds)
    }
    com.ambient.tv.ui.common.BrowseFocusRefreshRecovery(refreshRows)
    val alphabetPositions = if (section == "recent" || rows || cinematic || sortKey != "name") emptyMap()
        else navigationIndex?.alphabet ?: remember(games) { gameBrowseAlphabetIndex(games) { gameIndexLetter(it.title) } }
    val alphabet = remember(alphabetPositions) { alphabetPositions.keys.toList() }
    // Screen callers already own the ID index. Preserve first-match behavior for
    // unexpected duplicate IDs and callers without an index.
    val focusedGame = gameBrowseFocusedItem(games, gamePositions, focusedId) { it.fileId }
        val firstFocus = remember(section, view) { FocusRequester() }
        // Keep geometry fixed for this result set while background artwork finishes.
        // Existing local dimensions are already present in the initial query.
        // The usual shape of this result set sets the slot; a rare tall or wide cover is fitted
        // into it instead of making every other cover shrink (median, not the narrowest).
        val gridSlotRatio = remember(section, view) {
            if (landscape) GAME_LANDSCAPE_RATIO else (navigationIndex?.previewRatio ?: gameLibraryCoverPreviewRatio(games, section)).coerceIn(.55f, 1.8f)
        }
        val rowArtworkHeight = (148f * 8f / gridColumns.coerceAtLeast(1)).coerceIn(96f, 216f).dp
        GameLibraryAlphabetLayout(
            letters = alphabet,
            selectedLetter = focusedGame?.let { gameIndexLetter(it.title) },
            visibleLetter = {
                val index = if (list) listState.firstVisibleItemIndex else gridState.firstVisibleItemIndex
                games.getOrNull(index)?.let { gameIndexLetter(it.title) }
            },
            firstContentFocus = firstFocus,
            onReturnToContent = {
                val requester = focusedId?.let { itemRequests[it] } ?: firstFocus
                runBestEffort { requester.requestFocus() }
            },
            onSelect = { letter ->
                val index = alphabetPositions[letter] ?: -1
                if (index >= 0) {
                    alphabetJumpJob?.cancel()
                    alphabetJumpJob = scope.launch {
                        if (list) listState.scrollToItem(index)
                        else gridState.scrollToItem(index)
                        // Touch scrubbing owns the viewport; a delayed item focus would pull it
                        // back to an earlier letter while the finger is already moving on.
                        if (!handheld) {
                            withFrameNanos { }
                            itemRequests[games[index].fileId]?.let { runBestEffort { it.requestFocus() } }
                        }
                    }
                }
            },
            modifier = Modifier.fillMaxSize().cancelBrowseRefreshRecoveryOnInput().pageContentUp(controls.focusChain).focusGroup(),
        ) {
            if (list) {
                RegisterBrowseFocusList(listState, gameIds)
                val listAhead = rememberGameAheadArtwork(landscape)
                com.ambient.tv.ui.common.ArtworkAheadScope(listState, modelAt = { listAhead(games.getOrNull(it)) }) {
                TvLazyColumn(modifier = Modifier.weight(1f).fillMaxHeight(),
                    state = listState, focusActionsOnRight = false, allowUpExit = true,
                    verticalArrangement = Arrangement.spacedBy((9f * 7 / listRows).coerceIn(6f, 16f).dp)) {
                    items(games, key = { it.fileId }) { game ->
                        GameListEntry(game, landscape = landscape, detailed = view.endsWith("_info"),
                            onPlay = { onSelect(game) }, onInfo = { onOpenDetails(game) },
                            onFavorite = { onFavorite(game) },
                            density = (7f / listRows.coerceIn(4, 10)).coerceIn(.72f, 1.75f),
                            onFocus = { onFocused(game.fileId) },
                            onRequester = { itemRequests[game.fileId] = it },
                            onDisposed = { itemRequests.remove(game.fileId) },
                            modifier = if (games.firstOrNull()?.fileId == game.fileId)
                                Modifier.focusRequester(firstFocus) else Modifier,
                        )
                    }
                }
                }
            } else if (rows || cinematic) {
                // As on Home, each console has a horizontal row with its own lazy
                // viewport. Entirely cached data means the NAS never wakes for layout.
                RegisterBrowseFocusRows(rowsState, groupedKeys)
                // Same row behavior as Home and the other libraries: Up/Down keep the column,
                // Right on a row's last card returns to its first, shared section headings.
                val rowFocus = rememberRowColumnFocus()
                val rowKeys = remember(grouped) { grouped.map { it.first } }
                TvLazyColumn(
                    modifier = Modifier.weight(1f).fillMaxHeight().focusGroup()
                        .rowColumnFocusWrapRight(rowFocus)
                        .rowColumnFocusNavigation(
                            rowFocus,
                            scrollToRow = { rowKey ->
                                val index = rowKeys.indexOf(rowKey)
                                if (index >= 0) rowsState.animateScrollToItem(index)
                            },
                        ) { rowKeys },
                    state = rowsState, allowUpExit = true,
                    verticalArrangement = Arrangement.spacedBy(15.dp),
                ) {
                    items(grouped, key = { it.first }) { (system, entries) ->
                        Column {
                            if (cinematic) {
                                val selected = focusedGame ?: entries.firstOrNull()
                                if (selected != null) GameCinematicPreview(selected)
                            } else ContentSectionHeader(rowTitle(system), sectionKey = system)
                            GameLibraryCoverRow(entries, rowArtworkHeight, system, rowFocus = rowFocus, landscape = landscape) { game, tileModifier, slotRatio ->
                                GameTile(game,
                                    artworkSlotAspectRatio = slotRatio,
                                    landscape = landscape,
                                    rowKey = system,
                                    showSystem = false,
                                    onPlay = { onSelect(game) },
                                    onInfo = { onOpenDetails(game) },
                                    onFocus = { onFocused(game.fileId) },
                                    onRequester = { itemRequests[game.fileId] = it },
                                    onDisposed = { itemRequests.remove(game.fileId) },
                                    modifier = (if (games.firstOrNull()?.fileId == game.fileId)
                                        Modifier.focusRequester(firstFocus) else Modifier).then(tileModifier)
                                        .rowColumnFocusTarget(rowFocus, system, game.fileId, soundsOnFocus = true),
                                )
                            }
                        }
                    }
                }
            } else {
                RegisterBrowseFocusGrid(gridState, gameIds)
                val gridAhead = rememberGameAheadArtwork(landscape)
                com.ambient.tv.ui.common.ArtworkAheadScope(gridState, modelAt = { gridAhead(games.getOrNull(it)) }) {
                TvLazyVerticalGrid(
                    columns = when {
                        wall && landscape -> deviceGridCells((gridColumns + 2).coerceIn(6, 14), 144.dp)
                        wall -> deviceGridCells((gridColumns + 4).coerceIn(8, 16), 96.dp)
                        landscape -> deviceDensityGridCells((gridColumns / 2).coerceIn(2, 6), 260.dp, 4)
                        else -> deviceDensityGridCells(gridColumns, 144.dp, 8)
                    },
                    modifier = Modifier.weight(1f).fillMaxHeight().focusGroup(),
                    state = gridState,
                    contentPadding = PaddingValues(bottom = 40.dp),
                    verticalArrangement = Arrangement.spacedBy(if (wall) 4.dp else 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(if (wall) 4.dp else 12.dp),
                ) {
                    items(games, key = { it.fileId }) { game ->
                        GameTile(game,
                            artworkSlotAspectRatio = gridSlotRatio,
                            landscape = landscape, artworkOnly = wall,
                            showSystem = showSystem,
                            onPlay = { onSelect(game) }, onInfo = { onOpenDetails(game) },
                            onFocus = { onFocused(game.fileId) },
                            onRequester = { itemRequests[game.fileId] = it },
                            onDisposed = { itemRequests.remove(game.fileId) },
                            modifier = if (games.firstOrNull()?.fileId == game.fileId)
                                Modifier.focusRequester(firstFocus) else Modifier,
                        )
                    }
                }
                }
            }
        }
}

/**
 * One page per panel, like the other sub pages: load the names of every library system at once
 * or of single systems, library systems first. Each row says how many names its catalog holds.
 */
@Composable
private fun GameNameDatabasePage(
    state: GameLibraryUiState, onLoad: (String?, Boolean) -> Unit,
    onRemove: (String?) -> Unit, onCancel: () -> Unit,
) {
    val available = remember(state.nameCatalogs) {
        GameSystems.alphabetical.filter { GameNameDatabases.files(it.id).isNotEmpty() || it.id in state.nameCatalogs }
    }
    val (inLibrary, others) = remember(available, state.systems) { available.partition { it.id in state.systems } }
    val resources = androidx.compose.ui.platform.LocalContext.current.resources
    val numbers = remember { java.text.NumberFormat.getIntegerInstance() }
    var selected by remember { mutableStateOf<String?>(null) }
    var confirmRemove by remember { mutableStateOf(false) }
    var removeAll by remember { mutableStateOf(false) }
    fun status(systemId: String): String {
        if (!state.nameCatalogsReady) return resources.getString(R.string.player_loading)
        val count = state.nameCatalogs[systemId] ?: 0
        return if (count > 0) resources.getString(R.string.game_name_databases_count, numbers.format(count))
            else resources.getString(R.string.game_name_databases_missing)
    }
    val ready = state.nameCatalogsReady && !state.scanning
    val selectedSystem = selected?.let(GameSystems::byId)
    if (selectedSystem != null && !confirmRemove) {
        AppDialog(
            onDismiss = { selected = null },
            title = selectedSystem.name,
            captureInitialFocus = false,
            footer = {
                if (GameNameDatabases.files(selectedSystem.id).isNotEmpty()) {
                    TvActionButton(stringResource(R.string.game_name_databases_update), enabled = ready,
                        onClick = { selected = null; onLoad(selectedSystem.id, false) })
                }
                TvActionButton(stringResource(R.string.game_library_remove), enabled = ready,
                    onClick = { confirmRemove = true })
                TvActionButton(stringResource(R.string.files_cancel), onClick = { selected = null }, modifier = Modifier.initialDialogFocus().dialogFooterStart())
            },
        ) { Text(status(selectedSystem.id)) }
    }
    if (confirmRemove || removeAll) {
        AppDialog(
            onDismiss = { confirmRemove = false; removeAll = false; selected = null },
            title = stringResource(R.string.game_name_databases_remove_title),
            hint = stringResource(R.string.game_name_databases_remove_hint),
            captureInitialFocus = false,
            footer = {
                TvActionButton(stringResource(R.string.game_library_remove), enabled = ready, onClick = {
                    onRemove(if (removeAll) null else selectedSystem?.id)
                    confirmRemove = false; removeAll = false; selected = null
                })
                TvActionButton(stringResource(R.string.files_cancel), onClick = {
                    confirmRemove = false; removeAll = false; selected = null
                }, modifier = Modifier.initialDialogFocus().dialogFooterStart())
            },
        ) {
            Text(if (removeAll) stringResource(R.string.game_name_databases_remove_all) else selectedSystem?.name.orEmpty())
        }
    }
    com.ambient.tv.ui.settings.SettingsSubheader(stringResource(R.string.game_name_databases_manage), firstInContent = true)
    TvLazyColumn(modifier = Modifier.fillMaxSize(), allowUpExit = true,
        verticalArrangement = Arrangement.spacedBy(7.dp)) {
        item(key = "catalog-summary") {
            com.ambient.tv.ui.common.SettingsHint(gameNameCatalogSummary(state))
        }
        state.error?.let { error -> item(key = "catalog-error") {
            com.ambient.tv.ui.common.StatusLine(error, com.ambient.tv.ui.common.StatusTone.ERROR)
        } }
        state.message?.let { message -> item(key = "catalog-message") { com.ambient.tv.ui.common.SettingsHint(message) } }
        if (state.scanning) item(key = "catalog-progress") {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(gameLibraryProgressMessage(androidx.compose.ui.platform.LocalContext.current, state),
                    modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                TvActionButton(stringResource(R.string.game_library_scan_cancel), onClick = onCancel,
                    icon = Icons.Filled.Close)
            }
        }
        if (inLibrary.any { GameNameDatabases.files(it.id).isNotEmpty() }) {
            item(key = "catalog-missing") {
                com.ambient.tv.ui.common.SettingsNavigationRow(title = stringResource(R.string.game_name_databases_load_missing),
                    onClick = { onLoad(null, true) }, enabled = ready && inLibrary.any {
                        GameNameDatabases.files(it.id).isNotEmpty() && (state.nameCatalogs[it.id] ?: 0) == 0
                    }, icon = Icons.Filled.CloudDownload)
            }
            item(key = "catalog-update") {
                com.ambient.tv.ui.common.SettingsNavigationRow(title = stringResource(R.string.game_name_databases_update_all),
                    onClick = { onLoad(null, false) }, enabled = ready, icon = Icons.Filled.Sync)
            }
        }
        if (state.nameCatalogs.isNotEmpty()) item(key = "catalog-remove-all") {
            com.ambient.tv.ui.common.SettingsNavigationRow(title = stringResource(R.string.game_name_databases_remove_all),
                onClick = { removeAll = true }, enabled = ready, icon = Icons.Filled.DeleteSweep)
        }
        items(inLibrary, key = { it.id }) { system ->
            com.ambient.tv.ui.common.SettingsNavigationRow(title = system.name, summary = status(system.id),
                onClick = { if ((state.nameCatalogs[system.id] ?: 0) > 0) selected = system.id else onLoad(system.id, false) },
                enabled = ready, icon = gameSystemVector(system.id))
        }
        if (others.isNotEmpty()) {
            item(key = "catalog-more") { com.ambient.tv.ui.settings.SettingsSubheader(stringResource(R.string.game_name_databases_more)) }
            items(others, key = { it.id }) { system ->
                com.ambient.tv.ui.common.SettingsNavigationRow(title = system.name, summary = status(system.id),
                    onClick = { if ((state.nameCatalogs[system.id] ?: 0) > 0) selected = system.id else onLoad(system.id, false) },
                    enabled = ready, icon = gameSystemVector(system.id))
            }
        }
    }
}

@Composable
private fun gameNameCatalogSummary(state: GameLibraryUiState): String =
    if (!state.nameCatalogsReady) stringResource(R.string.player_loading)
    else stringResource(R.string.game_name_databases_summary,
        state.nameCatalogs.size, java.text.NumberFormat.getIntegerInstance().format(state.nameCatalogs.values.sum()))

@Composable
private fun GameFolderManager(
    state: GameLibraryUiState,
    choosingSystem: Boolean,
    managerPage: GameLibraryManagerPage,
    selectedFolderId: String?,
    onManagerPage: (GameLibraryManagerPage) -> Unit,
    onOpenFolder: (GameLibraryFolder) -> Unit,
    onChooseSystem: (Boolean) -> Unit,
    onSelectSource: (FileSource) -> Unit,
    onEnter: (com.ambient.tv.data.files.FileEntry) -> Unit,
    onAdd: (String) -> Unit,
    onChangeSystem: (GameLibraryFolder) -> Unit,
    onRemove: (com.ambient.tv.games.library.GameLibraryFolder) -> Unit,
    onScan: (GameLibraryFolder) -> Unit,
    onEnrich: (GameLibraryFolder) -> Unit,
    onCancelScan: () -> Unit,
    onFolderFileVisibility: (com.ambient.tv.games.library.GameLibraryFolder, Boolean) -> Unit,
    onDeleteSource: (FileSource) -> Unit,
    onAddNetwork: () -> Unit,
    onImportDat: () -> Unit,
    onLoadNameDatabases: () -> Unit,
    onMetadataSettings: () -> Unit,
    onOpenSystemsSettings: () -> Unit,
    onOpenAllSettings: () -> Unit,
    metadataSettingsModifier: Modifier = Modifier,
    onEditSource: (FileSource) -> Unit,
    onWake: () -> Unit,
    onAddLocal: () -> Unit,
    onCloseSource: () -> Unit,
) {
    if (state.error != null) com.ambient.tv.ui.common.StatusLine(state.error, com.ambient.tv.ui.common.StatusTone.ERROR)
    if (choosingSystem) {
        com.ambient.tv.ui.settings.SettingsSubheader(stringResource(R.string.game_library_select_system), firstInContent = true)
        TvLazyColumn(modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item { com.ambient.tv.ui.common.SettingsNavigationRow(title = stringResource(R.string.game_library_auto),
                icon = Icons.Filled.AutoAwesome, onClick = { onAdd("auto") }) }
            items(GameSystems.alphabetical, key = { it.id }) { system ->
                com.ambient.tv.ui.common.SettingsNavigationRow(title = system.name, icon = gameSystemVector(system.id), onClick = { onAdd(system.id) })
            }
        }
        return
    }
    val source = state.selectedSource
    if (source == null) {
        val folder = state.folders.firstOrNull { it.id == selectedFolderId }
        when {
            managerPage == GameLibraryManagerPage.FOLDER && folder != null -> {
                TvLazyColumn(modifier = Modifier.fillMaxSize(), allowUpExit = true,
                    verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    item {
                        com.ambient.tv.ui.settings.SettingsSubheader(
                            stringResource(R.string.game_library_folder_details), firstInContent = true)
                    }
                    item {
                        Text((GameSystems.byId(folder.systemId)?.shortName ?: stringResource(R.string.game_library_auto)) +
                            " · " + folder.path, style = MaterialTheme.typography.titleSmall, maxLines = 2)
                        Text(if (folder.sourceId == com.ambient.tv.data.files.ManagedGameContentSource.ID)
                            stringResource(R.string.games_content_title) else state.sources.firstOrNull { it.id == folder.sourceId }?.name
                            ?: stringResource(R.string.game_folder_fallback),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (state.activeScanFolderId == folder.id) item {
                        Text(gameLibraryProgressMessage(androidx.compose.ui.platform.LocalContext.current, state),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    item {
                        com.ambient.tv.ui.common.SettingsActionRow {
                            if (state.activeScanFolderId == folder.id)
                                TvActionButton(stringResource(R.string.game_library_scan_cancel),
                                    onClick = onCancelScan, icon = Icons.Filled.Close)
                            else TvActionButton(stringResource(R.string.game_library_folder_scan_only),
                                onClick = { onScan(folder) },
                                enabled = folder.id !in state.removingFolders,
                                icon = Icons.Filled.Refresh)
                        }
                    }
                    item {
                        com.ambient.tv.ui.common.SettingsActionRow {
                            TvActionButton(stringResource(R.string.game_library_folder_enrich_only),
                                onClick = { onEnrich(folder) },
                                enabled = folder.id !in state.removingFolders,
                                icon = Icons.Filled.Image)
                        }
                    }
                    if (folder.sourceId != com.ambient.tv.data.files.ManagedGameContentSource.ID) {
                    item {
                        com.ambient.tv.ui.common.SettingsNavigationRow(
                            title = stringResource(R.string.game_library_change_system),
                            summary = stringResource(R.string.game_library_change_system_hint),
                            enabled = !state.scanning && folder.id !in state.removingFolders,
                            icon = Icons.Filled.Refresh,
                            onClick = { onChangeSystem(folder) })
                    }
                    item {
                        com.ambient.tv.ui.common.SettingsActionRow {
                            TvActionButton(stringResource(R.string.game_library_show_in_files),
                                onClick = { onFolderFileVisibility(folder, !folder.alsoShowInFiles) },
                                enabled = folder.id !in state.removingFolders, selected = folder.alsoShowInFiles,
                                icon = if (folder.alsoShowInFiles) Icons.Filled.Visibility else Icons.Filled.VisibilityOff)
                        }
                    }
                    item {
                        com.ambient.tv.ui.common.SettingsActionRow {
                            TvActionButton(stringResource(R.string.game_library_remove),
                                onClick = { onRemove(folder) }, enabled = folder.id !in state.removingFolders,
                                icon = Icons.Filled.Delete)
                        }
                    }
                    if (folder.id in state.removingFolders) item {
                        Text(stringResource(R.string.game_folder_removing), style = MaterialTheme.typography.bodySmall)
                    }
                    } else item {
                        com.ambient.tv.ui.common.SettingsHint(stringResource(R.string.games_content_hint))
                    }
                }
            }
            managerPage == GameLibraryManagerPage.ADD -> {
                TvLazyColumn(modifier = Modifier.fillMaxSize(), allowUpExit = true,
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item { com.ambient.tv.ui.settings.SettingsSubheader(
                        stringResource(R.string.game_library_add_options), firstInContent = true) }
                    item { com.ambient.tv.ui.common.SettingsNavigationRow(
                        title = stringResource(R.string.game_library_add_local),
                        onClick = onAddLocal, icon = Icons.Filled.CreateNewFolder) }
                    item { com.ambient.tv.ui.common.SettingsNavigationRow(
                        title = stringResource(R.string.game_library_add_network),
                        onClick = onAddNetwork, icon = Icons.Filled.Storage) }
                    item { com.ambient.tv.ui.settings.SettingsSubheader(
                        stringResource(R.string.game_library_choose_source)) }
                    items(state.sources, key = { "source-select:" + it.id }) { entry ->
                        com.ambient.tv.ui.common.SettingsNavigationRow(
                            title = entry.name, returnKey = "game-source:${entry.id}", summary = entry.kind.uppercase(),
                            onClick = { onSelectSource(entry) }, icon = Icons.Filled.Folder)
                    }
                    item { com.ambient.tv.ui.common.SettingsHint(stringResource(R.string.game_library_add_network_hint)) }
                }
            }
            managerPage == GameLibraryManagerPage.SOURCES -> {
                TvLazyColumn(modifier = Modifier.fillMaxSize(), allowUpExit = true,
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item { com.ambient.tv.ui.settings.SettingsSubheader(
                        stringResource(R.string.game_library_sources_manage), firstInContent = true) }
                    item { com.ambient.tv.ui.common.SettingsHint(stringResource(R.string.game_library_sources_hint)) }
                    items(state.sources, key = { "source-manage:" + it.id }) { entry ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            com.ambient.tv.ui.common.SettingsNavigationRow(
                                title = entry.name, returnKey = "game-source:${entry.id}",
                                summary = entry.kind.uppercase() + " · " + stringResource(if (entry.showInFiles)
                                    R.string.game_library_source_files_games else R.string.game_library_source_games_only),
                                onClick = { onSelectSource(entry) }, icon = Icons.Filled.Folder,
                                modifier = Modifier.weight(1f))
                            if (!entry.showInFiles && entry.network) TvActionButton(stringResource(R.string.files_edit),
                                onClick = { onEditSource(entry) }, icon = Icons.Filled.Edit)
                            if (!entry.showInFiles && state.folders.none { it.sourceId == entry.id })
                                TvActionButton(stringResource(R.string.game_library_remove),
                                    onClick = { onDeleteSource(entry) }, icon = Icons.Filled.Delete)
                        }
                    }
                }
            }
            else -> {
                TvLazyColumn(modifier = Modifier.fillMaxSize(), allowUpExit = true,
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item { com.ambient.tv.ui.common.SettingsNavigationRow(
                        title = stringResource(R.string.game_library_add_options),
                        onClick = { onManagerPage(GameLibraryManagerPage.ADD) }, icon = Icons.Filled.CreateNewFolder) }
                    item { com.ambient.tv.ui.common.SettingsNavigationRow(
                        title = stringResource(R.string.games_settings_metadata_heading),
                        summary = stringResource(R.string.games_settings_metadata_summary),
                        onClick = onMetadataSettings, modifier = metadataSettingsModifier,
                        icon = Icons.Filled.Settings) }
                    item { com.ambient.tv.ui.common.SettingsNavigationRow(
                        title = stringResource(R.string.games_settings_systems_heading),
                        summary = stringResource(R.string.games_settings_systems_summary),
                        onClick = onOpenSystemsSettings, icon = Icons.Filled.SportsEsports) }
                    item { com.ambient.tv.ui.common.SettingsNavigationRow(
                        title = stringResource(R.string.games_settings_all_title),
                        summary = stringResource(R.string.games_settings_all_hint),
                        onClick = onOpenAllSettings, icon = Icons.Filled.Tune) }
                    item { com.ambient.tv.ui.common.SettingsNavigationRow(
                        title = stringResource(R.string.game_library_sources_manage),
                        onClick = { onManagerPage(GameLibraryManagerPage.SOURCES) }, icon = Icons.Filled.Storage) }
                    item { com.ambient.tv.ui.settings.SettingsSubheader(
                        stringResource(R.string.game_library_recognition_heading)) }
                    item { com.ambient.tv.ui.common.SettingsNavigationRow(
                        title = stringResource(R.string.game_name_databases_manage),
                        summary = gameNameCatalogSummary(state),
                        onClick = onLoadNameDatabases, enabled = !state.scanning, icon = Icons.Filled.CloudDownload) }
                    item { com.ambient.tv.ui.common.SettingsNavigationRow(
                        title = stringResource(R.string.game_library_import_dat),
                        onClick = onImportDat, icon = Icons.AutoMirrored.Filled.LibraryBooks) }
                    state.message?.let { feedback ->
                        item { com.ambient.tv.ui.common.SettingsHint(feedback) }
                    }
                    item { com.ambient.tv.ui.settings.SettingsSubheader(
                        stringResource(R.string.game_library_folders_heading)) }
                    items(state.folders, key = { "folder:" + it.id }) { assigned ->
                        val origin = state.sources.firstOrNull { it.id == assigned.sourceId }
                        com.ambient.tv.ui.common.SettingsNavigationRow(
                            title = (GameSystems.byId(assigned.systemId)?.shortName
                                ?: stringResource(R.string.game_library_auto)) + " · " + assigned.path,
                            summary = if (assigned.sourceId == com.ambient.tv.data.files.ManagedGameContentSource.ID)
                                stringResource(R.string.games_content_title) else origin?.name ?: stringResource(R.string.game_folder_fallback),
                            returnKey = "game-folder:${assigned.id}", onClick = { onOpenFolder(assigned) }, icon = Icons.Filled.Folder)
                    }
                }
            }
        }
        return
    }
    Text(source.name + " / " + state.browsedPaths.joinToString("/") { it.second },
        style = MaterialTheme.typography.titleSmall, maxLines = 2)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        com.ambient.tv.ui.settings.SettingsReturnActionButton("game-use-folder", stringResource(R.string.game_library_use_folder),
            onClick = { onChooseSystem(true) }, icon = Icons.Filled.Check)
        TvActionButton(stringResource(R.string.game_library_back),
            onClick = onCloseSource, icon = Icons.AutoMirrored.Filled.ArrowBack)
        if (source.wolMac.isNotBlank()) {
            TvActionButton(stringResource(R.string.game_library_wake),
                onClick = onWake, icon = Icons.Filled.PowerSettingsNew)
        }
    }
    state.error?.let { com.ambient.tv.ui.common.StatusLine(it, com.ambient.tv.ui.common.StatusTone.ERROR) }
    if (state.browsing) Text(stringResource(R.string.player_loading),
        style = MaterialTheme.typography.bodySmall)
    TvLazyColumn(modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(state.directoryEntries, key = { it.id }) { folder ->
            com.ambient.tv.ui.common.SettingsNavigationRow(title = folder.name, returnKey = "game-path:${folder.id}", onClick = { onEnter(folder) }, icon = Icons.Filled.Folder)
        }
    }
}

/** The shared lazy shells use this target for their explicit right-edge focus exit. */
@Composable
internal fun GameLibraryAlphabetLayout(
    letters: List<Char>,
    selectedLetter: Char?,
    firstContentFocus: FocusRequester,
    onReturnToContent: () -> Unit,
    onSelect: (Char) -> Unit,
    modifier: Modifier = Modifier,
    visibleLetter: () -> Char? = { null },
    content: @Composable RowScope.() -> Unit,
) {
    val alphabetFocus = remember { FocusRequester() }
    CompositionLocalProvider(LocalBrowseRightIndexFocus provides alphabetFocus.takeIf { letters.isNotEmpty() }) {
        Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            content()
            if (letters.isNotEmpty()) GameLibraryAlphabetBar(
                letters = letters,
                focusedLetter = selectedLetter,
                visibleLetter = visibleLetter,
                gridFocus = firstContentFocus,
                onReturnToContent = onReturnToContent,
                onSelect = { it?.let(onSelect) },
                firstEntryFocusRequester = alphabetFocus,
            )
        }
    }
}

/** Observe the scrolling viewport only here, keeping game cards out of rail recompositions. */
@Composable
private fun GameLibraryAlphabetBar(
    letters: List<Char>,
    focusedLetter: Char?,
    visibleLetter: () -> Char?,
    gridFocus: FocusRequester,
    onReturnToContent: () -> Unit,
    onSelect: (Char?) -> Unit,
    firstEntryFocusRequester: FocusRequester,
) {
    AlphabetBar(
        letters = letters,
        selected = alphabetTrackedLetter(LocalHandheldUi.current, visibleLetter(), focusedLetter),
        gridFocus = gridFocus,
        modifier = Modifier.fillMaxHeight(),
        onReturnToContent = onReturnToContent,
        onSelect = onSelect,
        firstEntryFocusRequester = firstEntryFocusRequester,
    )
}

private val GameTileContentPadding = 9.dp
private val GameRowHorizontalPadding = 4.dp

/** Bound a whole card to the row viewport; its inner artwork still keeps its exact ratio. */
@Composable
internal fun <T : GameBrowseItem> GameLibraryCoverRow(
    games: List<T>,
    artworkHeight: Dp,
    rowKey: String,
    modifier: Modifier = Modifier,
    rowFocus: RowColumnFocus? = null,
    landscape: Boolean = false,
    itemContent: @Composable (T, Modifier, Float) -> Unit,
) {
    val rowState = rememberLazyListState()
    // Also registers the browse focus return, like RegisterBrowseFocusList did on its own.
    RegisterRowColumnFocus(rowFocus, rowKey, rowState, remember(games) { games.map { it.fileId } })
    BoxWithConstraints(modifier.fillMaxWidth()) {
        // A lazy row measures its children without a width bound. Reserve both its insets
        // and the tile's own padding before applying the usual artwork width limits.
        val maxArtworkWidth = (maxWidth - GameRowHorizontalPadding * 2 - GameTileContentPadding * 2)
            .coerceAtLeast(1.dp)
        val rowAhead = rememberGameAheadArtwork(landscape)
        val (aheadFocus, aheadActive) = com.ambient.tv.ui.common.rememberRowAheadActive(rowState)
        com.ambient.tv.ui.common.ArtworkAheadScope(rowState, aheadActive, modelAt = { rowAhead(games.getOrNull(it)) }) {
        LazyRow(
            modifier = Modifier.fillMaxWidth().focusGroup().then(aheadFocus),
            state = rowState,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(horizontal = GameRowHorizontalPadding, vertical = 5.dp),
        ) {
            items(games, key = { it.fileId }) { game ->
                val stageWidth = (artworkHeight * if (landscape) GAME_LANDSCAPE_RATIO else game.coverAspectRatio)
                    .coerceIn(84.dp, 360.dp).coerceAtMost(maxArtworkWidth)
                itemContent(game, Modifier.width(stageWidth + GameTileContentPadding * 2), stageWidth / artworkHeight)
            }
        }
        }
    }
}

/**
 * A library card like the SmartTube/YouTube cards: one flat card holds the cover, title and
 * system, and the whole card takes focus (scale, accent fill and outline). Covers keep their
 * own shape inside it; a game without one shows the shared missing-artwork face. Like Radio
 * Browser, the card shows a favorite only as a corner badge; the list row's heart and the detail
 * page change it.
 */
@Composable
internal fun GameTile(
    game: GameBrowseItem,
    modifier: Modifier = Modifier,
    artworkSlotAspectRatio: Float = game.coverAspectRatio,
    landscape: Boolean = false,
    artworkOnly: Boolean = false,
    rowKey: String? = null,
    showSystem: Boolean = true,
    onPlay: () -> Unit,
    onInfo: () -> Unit,
    onFocus: () -> Unit,
    onRequester: (FocusRequester) -> Unit,
    onDisposed: () -> Unit,
) {
    var focused by remember(game.fileId) { mutableStateOf(false) }
    val requester = remember(game.fileId) { FocusRequester() }
    DisposableEffect(requester) { onRequester(requester); onDispose(onDisposed) }
    val shape = com.ambient.tv.ui.common.BrowseCardShape
    val artworkShape = com.ambient.tv.ui.common.BrowseCardArtworkShape
    val activate = rememberUiSoundAction(onClick = onPlay)
    val showInfo = rememberUiSoundAction(onClick = onInfo)
    val uiSounds = LocalUiSoundPlayer.current
    val artworkGame = rememberWindowedGame(game)
    val artwork = gameArtworkPresentation(artworkGame)
    val infoLabel = stringResource(R.string.game_detail_title)
    Box(modifier.fillMaxWidth()) {
        Surface(onClick = activate,
            colors = transparentSurfaceColors(), border = noSurfaceBorder(), scale = noSurfaceScale(),
            shape = ClickableSurfaceDefaults.shape(shape),
            modifier = Modifier.fillMaxWidth().focusRequester(requester)
                .mediaFocusMotion(focused)
                .browseFocusTarget(game.fileId, rowKey = rowKey)
                .activateOnTvKey(onClick = activate, onLongClick = showInfo)
                .bringFocusedContextIntoView()
                .semantics { customActions = listOf(CustomAccessibilityAction(infoLabel) { showInfo(); true }) }
                .testTag("game-select:${game.fileId}")
                .onFocusChanged {
                    focused = it.isFocused
                    if (it.isFocused) { uiSounds?.playFocus(); onFocus() }
                },
        ) {
            Column(
                Modifier.browseCardSurface(focused, shape).padding(GameTileContentPadding),
                verticalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                // A shared invisible slot keeps a mixed grid's title baselines aligned. The
                // visible cover frame itself follows its native shape, including the fallback.
                BoxWithConstraints(Modifier.fillMaxWidth().aspectRatio(artworkSlotAspectRatio)
                    .testTag("game-cover-slot:${game.fileId}"), contentAlignment = Alignment.BottomCenter) {
                    val size = gameCoverFrameSize(maxWidth, maxHeight, if (landscape) GAME_LANDSCAPE_RATIO else artwork.aspectRatio)
                    Box(
                        Modifier.size(size.width, size.height).clip(artworkShape)
                            .testTag("game-cover:${game.fileId}"),
                    ) {
                        GameBrowseArtwork(artworkGame, landscape, Modifier.fillMaxSize(), focused, artwork)
                        // Status only, like Radio Browser's station cards: the list's heart, the
                        // detail page and Info/long press change it, never a button on the card.
                        if (game.favorite) com.ambient.tv.ui.common.ArtworkCornerIconBadge(
                            icon = Icons.Filled.Favorite,
                            contentDescription = stringResource(R.string.radio_favorites),
                            modifier = Modifier.align(Alignment.TopEnd).padding(7.dp)
                                .testTag("game-favorite-badge:${game.fileId}"),
                        )
                    }
                }
                if (!artworkOnly) GameCenteredCardTitle(game.title, Modifier.testTag("game-title:${game.fileId}"))
                if (showSystem && !artworkOnly) Text(game.systemLabel ?: GameSystems.byId(game.systemId)?.shortName ?: game.systemId,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
internal fun GameListEntry(
    game: GameBrowseItem,
    modifier: Modifier = Modifier,
    density: Float = 1f,
    landscape: Boolean = false,
    detailed: Boolean = false,
    onPlay: () -> Unit,
    onInfo: () -> Unit,
    onFavorite: () -> Unit,
    onFocus: () -> Unit,
    onRequester: (FocusRequester) -> Unit,
    onDisposed: () -> Unit,
) {
    val requester = remember(game.fileId) { FocusRequester() }
    DisposableEffect(requester) { onRequester(requester); onDispose(onDisposed) }
    var focused by remember(game.fileId) { mutableStateOf(false) }
    val shape = RoundedCornerShape(10.dp)
    val activate = rememberUiSoundAction(onClick = onPlay)
    val showInfo = rememberUiSoundAction(onClick = onInfo)
    val uiSounds = LocalUiSoundPlayer.current
    val artworkGame = rememberWindowedGame(game)
    val artwork = gameArtworkPresentation(artworkGame)
    val infoLabel = stringResource(R.string.game_detail_title)
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Surface(onClick = activate, colors = transparentSurfaceColors(),
            border = noSurfaceBorder(), scale = noSurfaceScale(), shape = ClickableSurfaceDefaults.shape(shape),
            modifier = Modifier.weight(1f).focusRequester(requester).browseFocusTarget(game.fileId)
                .activateOnTvKey(onClick = activate, onLongClick = showInfo)
                .mediaFocusMotion(focused, focusedScale = 1.012f).bringFocusedContextIntoView()
                .semantics { customActions = listOf(CustomAccessibilityAction(infoLabel) { showInfo(); true }) }
                .testTag("game-select:${game.fileId}")
                .onFocusChanged { focused = it.isFocused; if (it.isFocused) { uiSounds?.playFocus(); onFocus() } },
        ) {
            Row(Modifier.fillMaxWidth().heightIn(min = 58.dp * density)
                .animatedFocusSurface(focused = focused, shape = shape,
                    focusedBackground = MaterialTheme.colorScheme.primary.copy(alpha = .09f),
                    unfocusedBackground = MaterialTheme.colorScheme.surface.copy(alpha = .58f),
                    focusedBorder = MaterialTheme.colorScheme.primary,
                    unfocusedBorder = Color.White.copy(alpha = .06f), borderWidth = 1.5.dp)
                .padding(start = 10.dp, end = 16.dp, top = 8.dp * density, bottom = 8.dp * density),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                // Artwork on the left like the other libraries' lists; one height, the cover's own width.
                val coverHeight = (if (detailed) 76.dp else 46.dp) * density
                Box(Modifier.size(coverHeight * (if (landscape) GAME_LANDSCAPE_RATIO else 1.8f), coverHeight).testTag("game-list-cover:${game.fileId}"),
                    contentAlignment = Alignment.Center) {
                    val ratio = if (landscape) GAME_LANDSCAPE_RATIO else artwork.aspectRatio
                    val frame = gameCoverFrameSize(width = coverHeight * (if (landscape) GAME_LANDSCAPE_RATIO else 1.8f), height = coverHeight, aspectRatio = ratio)
                    GameBrowseArtwork(artworkGame, landscape,
                        Modifier.size(frame.width, frame.height).clip(RoundedCornerShape(4.dp)), focused, artwork)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    com.ambient.tv.ui.common.MarqueeTitle(game.title, focused = focused,
                        style = MaterialTheme.typography.titleMedium)
                    Text(listOfNotNull(game.systemLabel ?: GameSystems.byId(game.systemId)?.shortName ?: game.systemId,
                        game.metadataYear?.toString()).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (detailed && game is LocalGameBrowseItem) Text(listOfNotNull(com.ambient.tv.games.metadata.gameRegionLabel(game.metadataRegion), game.filename).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        GameFavoriteButton(game, onFavorite)
    }
}

@Composable
private fun GameFavoriteButton(game: GameBrowseItem, onFavorite: () -> Unit, modifier: Modifier = Modifier) {
    val label = stringResource(if (game.favorite) R.string.radio_remove_favorite else R.string.radio_add_favorite)
    TvActionButton("", onClick = onFavorite, selected = game.favorite,
        icon = if (game.favorite) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
        modifier = modifier.semantics { contentDescription = label }.testTag("game-favorite:${game.fileId}"))
}


internal const val GAME_LANDSCAPE_RATIO = 16f / 9f
internal fun gameLandscapeView(view: String) = com.ambient.tv.games.library.GameLibraryViewModes.landscape(view)
internal fun gameListView(view: String) = view in setOf("list", "landscape_list", "cover_info", "landscape_info")
internal fun gameRowsView(view: String) = view in setOf("rows", "landscape_rows")
internal fun gameWallView(view: String) = view.endsWith("_wall")
internal fun gameCinematicView(view: String) = view.endsWith("_cinematic")
internal fun gameLibraryCoverPreviewRatio(games: List<GameBrowseItem>, section: String): Float =
    gameBrowseMedianRatio(games, section)

@Composable
internal fun GameCenteredCardTitle(title: String, modifier: Modifier = Modifier) {
    val style = MaterialTheme.typography.titleSmall
    val lineHeight = if (style.lineHeight.isSpecified) style.lineHeight else style.fontSize * 1.25f
    val reserved = with(LocalDensity.current) { (lineHeight * 2f).toDp() }
    Box(modifier.fillMaxWidth().heightIn(min = reserved), contentAlignment = Alignment.Center) {
        Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = style,
            textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
    }
}

/**
 * The artwork a [GameTile]/[GameListEntry] of [game] shows, for ArtworkAheadScope: the hydrated
 * library card if its window already holds it, the live artwork if the source publishes one.
 * Covers are local files, so this only decodes ahead; an unhydrated card is skipped.
 */
private suspend fun gameBrowseAheadArtwork(
    game: GameBrowseItem?,
    landscape: Boolean,
    window: com.ambient.tv.games.library.GameLibraryBrowseWindow?,
    source: GameArtworkSource?,
): Any? {
    val base = game ?: return null
    val item = (base as? com.ambient.tv.games.library.GameLibraryBrowseIndexEntry)
        ?.let { entry -> window?.current(entry.fileId)?.takeIf(entry::matches) ?: return null } ?: base
    if (landscape) (item as? LocalGameBrowseItem)?.backdropModel?.let { return it }
    val live = source?.let { kotlinx.coroutines.withTimeoutOrNull(300) { it.artwork(item.fileId).firstOrNull() } }
    return live?.cover ?: item.coverModel
}

@Composable
private fun rememberGameAheadArtwork(landscape: Boolean): suspend (GameBrowseItem?) -> Any? {
    val window = LocalGameLibraryBrowseWindow.current
    val source = LocalGameArtworkSource.current
    return remember(landscape, window, source) { { game -> gameBrowseAheadArtwork(game, landscape, window, source) } }
}

@Composable
private fun GameBrowseArtwork(game: GameBrowseItem, landscape: Boolean, modifier: Modifier, focused: Boolean, artwork: GameArtworkPresentation = gameArtworkPresentation(game)) {
    val local = game as? LocalGameBrowseItem
    val backdrop = if (landscape) local?.backdropModel else null
    // Missing background art never stretches the cover or replaces the stored cover.
    GameCoverArtwork(backdrop ?: artwork.cover, game.title, game.systemId,
        modifier = modifier, focused = focused, fileId = game.fileId, systemIcon = game.artworkIcon,
        landscapeDemand = landscape && local != null,
        contentScale = if (backdrop != null) androidx.compose.ui.layout.ContentScale.Crop
            else androidx.compose.ui.layout.ContentScale.Fit)
}

@Composable
private fun GameCinematicPreview(game: GameBrowseItem) {
    val artworkGame = rememberWindowedGame(game)
    Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(20.dp)) {
        GameBrowseArtwork(artworkGame, true, Modifier.weight(1f).heightIn(max = 220.dp)
            .aspectRatio(GAME_LANDSCAPE_RATIO).clip(com.ambient.tv.ui.common.BrowseCardArtworkShape), false)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(game.title, style = MaterialTheme.typography.headlineSmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
            Text(listOfNotNull(game.systemLabel ?: GameSystems.byId(game.systemId)?.name ?: game.systemId,
                game.metadataYear?.toString(), com.ambient.tv.games.metadata.gameRegionLabel((game as? LocalGameBrowseItem)?.metadataRegion)).joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** Inside one console the rows split by category; the mixed sections keep one row per console. */
internal fun gameRowsByCategory(section: String): Boolean = GameSystems.byId(section) != null

internal fun gameSystemRowKey(game: GameBrowseItem): String = game.systemId
internal fun gameSystemRowTitle(id: String): String = GameSystems.byId(id)?.name ?: id

internal fun gameLibraryRowKey(game: GameBrowseItem, section: String): String =
    if (gameRowsByCategory(section)) gameCategoryRowKey(game) else game.systemId

/** Category row key of a game (Home-like rows by genre). */
internal const val GAME_CATEGORY_ROW_NONE = "uncategorised"

internal fun gameCategoryRowKey(game: GameBrowseItem): String =
    (game as? com.ambient.tv.games.library.LocalGameBrowseItem)?.metadataCategory ?: GAME_CATEGORY_ROW_NONE

/** Fixed category order; games not yet categorised come last. */
internal fun gameCategoryRowOrder(key: String): Int =
    com.ambient.tv.games.metadata.GameCategory.byKey(key)?.ordinal ?: Int.MAX_VALUE

@Composable
private fun gameCategoryRowTitles(): Map<String, String> {
    val titles = com.ambient.tv.games.metadata.GameCategory.entries.map { it.key to stringResource(it.label) }
    val none = stringResource(R.string.game_category_none)
    return remember(titles, none) { titles.toMap() + (GAME_CATEGORY_ROW_NONE to none) }
}
