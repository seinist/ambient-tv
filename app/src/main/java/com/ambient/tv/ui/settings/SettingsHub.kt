package com.ambient.tv.ui.settings

import androidx.compose.foundation.focusable
import androidx.compose.animation.togetherWith
import com.ambient.tv.ui.common.dialogFooterStart
import com.ambient.tv.connectivity.servicePhase
import com.ambient.tv.connectivity.labelRes
import com.ambient.tv.ui.theme.animatedFocusSurface
import com.ambient.tv.ui.common.withTvFocusInsets
import com.ambient.tv.ui.common.TvTextFieldFocus

import androidx.compose.ui.focus.FocusTargetModifierNode
import androidx.compose.ui.focus.Focusability
import androidx.compose.ui.focus.getFocusedRect
import androidx.compose.ui.node.DelegatingNode
import androidx.compose.ui.node.ModifierNodeElement
import com.ambient.tv.ui.theme.screenGutter
import com.ambient.tv.ui.common.OperationFeedbackScope
import com.ambient.tv.ui.common.OperationFeedbackContent
import com.ambient.tv.notifications.OperationFeedback

import com.ambient.tv.ui.mobile.LocalHandheldUi
import com.ambient.tv.ui.mobile.deviceDp
import com.ambient.tv.ui.mobile.DeviceActionRow
import com.ambient.tv.ui.mobile.isTabletUi
import com.ambient.tv.ui.mobile.settingsUsesSideIndex

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import com.ambient.tv.ui.common.viewChangeMotion
import com.ambient.tv.ui.performance.LocalPerformanceProfile
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import com.ambient.tv.ui.sound.LocalUiSoundPlayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.tv.material3.*
import com.ambient.tv.R
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.ambient.tv.data.local.HomeRowDefinition
import com.ambient.tv.data.local.homeSystemReady
import com.ambient.tv.ui.common.*
import com.ambient.tv.util.runBestEffort
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** The same right-anchored clock contract as PageHeader: the title absorbs all
 * spare space, action chips keep their intrinsic width, and the clock is NEVER weighted.
 * A weighted clock with fill=false leaves a blank slot at the right edge and shifts
 * every action to the left (the November Settings header regression).
 */
@Composable
internal fun SettingsHeaderRow(
    clockVisible: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
    ) {
        // The title and actions yield to the right-anchored status and clock.
        Row(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(HeaderActionGapTv),
            verticalAlignment = Alignment.Top,
            content = content,
        )
        com.ambient.tv.notifications.NetworkStatusIcon(
            modifier = Modifier.padding(start = HeaderActionGapTv),
            clockShown = clockVisible,
        )
        if (clockVisible) {
            Spacer(Modifier.width(HeaderActionClockGapTv))
            HeaderClock(Modifier.align(Alignment.Top).testTag("settings-header-clock"), leadingPadding = 0.dp)
            com.ambient.tv.notifications.NetworkStatusIcon(Modifier.align(Alignment.Top).padding(start = 8.dp),
                slot = com.ambient.tv.data.local.ClockSettings.NETWORK_ICON_AFTER)
        }
    }
}

/** Owns navigation only. Drafts and all source actions remain in SettingsViewModel. */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun SettingsHub(
    state: SettingsUiState,
    viewModel: SettingsViewModel,
    initialCategoryKey: String?,
    onExitGuardChanged: (SettingsExitGuard?) -> Unit,
    onBack: () -> Unit,
    onFocusMenu: () -> Unit = onBack,
    onDone: () -> Unit,
    onSave: (() -> Unit) -> Boolean,
    onRequestAppExit: (() -> Unit)? = null,
    content: @Composable (SettingsCategory, LazyListState, Modifier, () -> Unit, ((() -> Unit) -> Unit)) -> Unit,
) {
    val moduleStates by com.ambient.tv.modules.SystemModuleAvailability.states.collectAsState()
    val spotifyRuntime = moduleStates.getValue(com.ambient.tv.modules.SystemModule.SPOTIFY)
    val spotifyOffered = spotifyRuntime.usable
    val monogramOffered = com.ambient.tv.modules.SystemModuleAvailability.monogramOffered
    val smartTubeOffered = moduleStates.getValue(com.ambient.tv.modules.SystemModule.SMARTTUBE).usable
    val libretroOffered = moduleStates.getValue(com.ambient.tv.modules.SystemModule.LIBRETRODROID).usable
    fun pageAvailable(category: SettingsCategory?) = when (category) {
        SettingsCategory.YOUTUBE -> smartTubeOffered
        SettingsCategory.ROMM -> libretroOffered
        // Without LibretroDroid the games page offers its install (where games are set up).
        SettingsCategory.GAMES -> libretroOffered ||
            com.ambient.tv.modules.SystemModuleRequirements.installable(com.ambient.tv.modules.SystemModule.LIBRETRODROID)
        SettingsCategory.SPOTIFY, SettingsCategory.ADVANCED -> spotifyOffered
        SettingsCategory.TELEGRAM -> monogramOffered
        // Reads the same module snapshot; moduleStates above recomposes on changes.
        SettingsCategory.MOONLIGHT -> com.ambient.tv.moonlight.MoonlightFeature.setupAvailable
        else -> true
    }
    val handheld = LocalHandheldUi.current
    val sideIndex = settingsUsesSideIndex(isTabletUi(), LocalConfiguration.current.screenWidthDp)
    val initialPage = remember(initialCategoryKey, handheld) {
        settingsShortcutCategory(initialCategoryKey)?.takeIf(::pageAvailable)?.let {
            if (!handheld && it == SettingsCategory.TRANSFER) SettingsCategory.COMPANION else settingsPageHost(it)
        }
    }
    val initialNav = remember(initialPage) { settingsEntryNav(initialPage) }
    var area by rememberSaveable(initialCategoryKey) { mutableStateOf(initialPage?.area ?: SettingsArea.OVERVIEW) }
    var page by rememberSaveable(initialCategoryKey) { mutableStateOf(initialNav.page) }
    var search by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var returningFromPage by remember { mutableStateOf(false) }
    var returnToSearch by rememberSaveable { mutableStateOf(false) }
    var lastPage by rememberSaveable { mutableStateOf(initialPage) }
    var areaMenu by rememberSaveable(initialCategoryKey) { mutableStateOf(initialNav.areaMenu) }
    var directEntry by rememberSaveable(initialCategoryKey) { mutableStateOf(initialNav.directEntry) }
    var addingSystems by rememberSaveable { mutableStateOf(false) }
    var returnToAdd by rememberSaveable { mutableStateOf(false) }
    var addOriginAreaName by rememberSaveable { mutableStateOf<String?>(null) }
    var returningFromAdd by remember { mutableStateOf(false) }
    var pendingExit by remember { mutableStateOf<(() -> Unit)?>(null) }
    // The views shown before the current one, oldest first: Back walks them in reverse before it
    // reaches the settings menu (see settingsHistoryPush).
    var historyCode by rememberSaveable(initialCategoryKey) { mutableStateOf("") }
    OperationFeedbackScope(viewModel.feedback, "settings")
    OperationFeedbackScope(viewModel.feedback, viewModel.feedbackScope(page), pendingExit == null)
    val operationFeedback = state.operationFeedback?.takeIf {
        it.scope == "settings" || (pendingExit == null && it.scope == viewModel.feedbackScope(page))
    }
    val dirty by viewModel.pendingChanges.collectAsState()
    val companionVm: com.ambient.tv.companion.CompanionViewModel = androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel()
    SideEffect { companionVm.manager.settingsDirty = dirty; companionVm.manager.saveSettingsBeforeTransfer = onSave }
    DisposableEffect(companionVm) { onDispose { companionVm.manager.settingsDirty = false; companionVm.manager.saveSettingsBeforeTransfer = null } }
    // A Companion transfer (or its recovery) applied while Settings is open: show the imported
    // values and never save this screen's older ones over them.
    val settingsRevision = companionVm.manager.state.collectAsState().value.settingsRevision
    val openedAtRevision = remember { settingsRevision }
    LaunchedEffect(settingsRevision) { if (settingsRevision != openedAtRevision) viewModel.reloadAfterExternalImport() }
    val areaFocus = remember { SettingsArea.entries.associateWith { FocusRequester() } }
    val levelContext = androidx.compose.ui.platform.LocalContext.current
    val levelPreferences = remember(levelContext) { com.ambient.tv.ui.player.videoImagePreferences(levelContext) }
    val settingsLevel = com.ambient.tv.ui.common.SettingsLevels.current(levelPreferences)
    // The open area stays listed even when the level no longer shows any of its pages.
    // A phone starts on the list of areas, which stands in for the overview.
    val shownAreas = settingsAreasFor(settingsLevel).let { areas ->
        SettingsArea.entries.filter { (it in areas && !(handheld && !sideIndex && it == SettingsArea.OVERVIEW)) || it == area }
    }
    val pageFocus = remember { SettingsCategory.entries.associateWith { FocusRequester() } }
    val addRowFocus = remember { FocusRequester() }
    // A set-up source's head action (reconnect), between the header and the page's rows.
    val sourceHeadFocus = remember { FocusRequester() }
    val searchFocus = remember { FocusRequester() }
    val searchButtonFocus = remember { FocusRequester() }
    val focusedRect = remember { FocusedRectProbe() }
    val contentFocus = remember { FocusRequester() }
    // Invisible holder that keeps focus inside Settings while a page closes. Without it, Left
    // removes the focused control with the page, focus falls back to the armed sidebar and the
    // rail opens instead of returning to the row the page was opened from.
    val parkFocus = remember { FocusRequester() }
    var parking by remember { mutableStateOf(false) }
    // Region that last held focus inside Settings. Returning from the app sidebar restores it;
    // the first normal Settings entry starts on the left area rail.
    var lastRegionFocus by remember { mutableStateOf<FocusRequester?>(null) }
    val dialogFocus = remember { FocusRequester() }
    val states = rememberSaveableStateHolder()
    val nestedBack = remember { SettingsNestedBackState() }
    val rowReturn = remember { SettingsRowReturn() }
    var restoredRow by rememberSaveable { mutableStateOf<String?>(null) }
    var restoredItem by rememberSaveable { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    val uiSounds = LocalUiSoundPlayer.current
    val indexState = rememberLazyListState()
    val areaTabsState = rememberLazyListState()
    val swipeThreshold = with(LocalDensity.current) { 56.dp.toPx() }
    val layoutDirection = LocalLayoutDirection.current
    // Phone: first the areas with a summary each, then an area's pages, then a page in full screen.
    var handheldAreaOpen by rememberSaveable(initialCategoryKey) { mutableStateOf(initialPage != null) }
    val showsAreaList = handheld && !sideIndex && !handheldAreaOpen && page == null && !search && !addingSystems
    val showAreaTabs = handheld && page == null && !sideIndex && !showsAreaList
    LaunchedEffect(area, showAreaTabs) {
        if (showAreaTabs) areaTabsState.animateScrollToItem(shownAreas.indexOf(area).coerceAtLeast(0))
    }
    val viewFade = viewChangeMotion(LocalPerformanceProfile.current.reducedEffects)
    val fade = remember { Animatable(viewFade.startAlpha) }
    val navigationKey = page?.name ?: when {
        search -> "search"
        addingSystems -> "add-${area.name}"
        else -> "area-${area.name}"
    }
    var panelHasFocus by remember { mutableStateOf(false) }
    var panelIsFocused by remember { mutableStateOf(false) }
    // Television: the area list has a second level, like the app menu. An opened area lists its
    // pages under a head row that carries the area's name and leads back to the areas.
    var railArea by rememberSaveable(initialCategoryKey) {
        mutableStateOf(initialPage?.area?.takeIf { !handheld && it.listsPagesInMenu() })
    }
    // Read live: callbacks and coroutines outlive the composition that created them.
    fun railOpen() = !handheld && railArea != null && !search && !addingSystems
    val railLevel2 = railOpen()
    val railPageFocus = remember { SettingsCategory.entries.associateWith { FocusRequester() } }
    // Pages the open area lists in the menu; filled where the list is built.
    var railPages by remember { mutableStateOf(emptyList<SettingsCategory>()) }
    // A page the menu opened by itself (the area's last or first page, as the app menu shows a
    // system's view when it is entered): the focus stays in the menu instead of entering the page.
    var focusHold by remember { mutableStateOf<String?>(null) }
    // The open area's pages as chips above the page, like a system's sections above its view.
    val chipFocus = remember { SettingsCategory.entries.associateWith { FocusRequester() } }
    // The submenu's head row (the entered area's name, leading back) and the menu's invisible
    // anchor: while the menu changes its page the focus waits there, so no ring shows on a row
    // that is on its way out or not the destination, as in the app menu.
    val railHeadFocus = remember { FocusRequester() }
    val railPark = remember { FocusRequester() }
    /** Where the focus belongs in the menu: the open (or last) page's row, otherwise the area's row. */
    fun railTarget(): FocusRequester {
        if (!railOpen()) return areaFocus.getValue(area)
        val row = (page ?: lastPage)?.takeIf { it in railPages } ?: railPages.firstOrNull()
        return row?.let { railPageFocus.getValue(it) } ?: railHeadFocus
    }
    var settlingPageFocus by remember { mutableStateOf(initialPage != null && !handheld) }

    fun requestExit(action: () -> Unit) {
        // Settings save on change; only fields still pending (addresses, sign-in data) are committed
        // here. If one is invalid, the leave dialog offers to discard it or keep editing.
        if (!viewModel.hasPendingChanges()) { action(); return }
        if (onSave(action)) return
        pendingExit = action
    }
    fun navState() = SettingsHubNav(
        page = page,
        search = search,
        returnToSearch = returnToSearch,
        areaMenu = handheld || areaMenu,
        addingSystems = addingSystems,
        returnToAdd = returnToAdd,
        directEntry = directEntry,
    )
    fun applyNav(next: SettingsHubNav) {
        if (page != null && next.page == null) {
            lastPage = page
            settlingPageFocus = false
            returningFromPage = true
        }
        if (addingSystems && !next.addingSystems && next.page == null) returningFromAdd = true
        page = next.page
        search = next.search
        returnToSearch = next.returnToSearch
        addingSystems = next.addingSystems
        returnToAdd = next.returnToAdd
        areaMenu = next.areaMenu
        directEntry = next.directEntry
        if (!next.search) query = ""
    }
    val wakeFieldFocus = remember { mutableMapOf<String, FocusRequester>() }
    fun back() {
        val next = navState().pop()
        if (next == null) requestExit(onBack) else {
            if (next.addingSystems && next.page == null) {
                addOriginAreaName?.let { name -> runCatching { SettingsArea.valueOf(name) }.getOrNull()?.let { area = it } }
            }
            if (!next.addingSystems) addOriginAreaName = null
            applyNav(next)
        }
    }
    fun currentView() = SettingsViewEntry(
        area = area,
        page = page,
        search = search && page == null,
        query = query.takeIf { search && page == null }.orEmpty(),
        addingSystems = addingSystems && page == null,
        directEntry = directEntry,
        areaOpen = !handheld || handheldAreaOpen,
    )
    /** Called before every change of view; Back returns along these steps. */
    fun recordView(next: SettingsViewEntry, anchor: SettingsRowAnchor? = null) {
        val current = currentView().copy(openerKey = anchor?.key, openerItem = anchor?.item)
        historyCode = encodeSettingsHistory(settingsHistoryPush(decodeSettingsHistory(historyCode), current, next))
    }
    fun dismissExitDialog() {
        pendingExit = null
        // Keep editing returns to the control that triggered the exit, not to the Back chip.
        // The page panel's focusRestorer brings back its own last row.
        val target = when {
            lastRegionFocus != null -> lastRegionFocus
            areaMenu -> railTarget()
            else -> searchButtonFocus
        }
        scope.launch { withFrameNanos { }; runBestEffort { target?.requestFocus() } }
    }
    var searchLandingQuery by rememberSaveable(initialCategoryKey) {
        mutableStateOf(settingsShortcutWakeTarget(initialCategoryKey) ?: settingsShortcutGamesTarget(initialCategoryKey))
    }
    var shortcutItemKey by rememberSaveable(initialCategoryKey) {
        mutableStateOf(settingsShortcutItemKey(initialCategoryKey)
            ?: settingsShortcutCategory(initialCategoryKey)?.takeIf { it.mergedInto() != null }?.let(::settingsMergedSectionKey))
    }
    // A merged page opened by link or search: its host lands on that section ("<host>|<key>").
    var mergedLanding by rememberSaveable { mutableStateOf<String?>(null) }
    fun openPage(target: SettingsCategory, fromLink: Boolean = false, fromOverview: Boolean = false) {
        val resolved = when {
            target == SettingsCategory.ADVANCED -> SettingsCategory.SPOTIFY
            !handheld && target == SettingsCategory.TRANSFER -> SettingsCategory.COMPANION
            else -> settingsPageHost(target)
        }
        if (!pageAvailable(resolved)) return
        nestedBack.clear()
        recordView(SettingsViewEntry(resolved.area, resolved), if (fromLink) rowReturn.takeActivation() else null)
        mergedLanding = target.mergedInto()?.let { host -> host.name + "|" + settingsMergedSectionKey(target) }
        searchLandingQuery = query.takeIf { !fromLink && search && it.isNotBlank() }
        returnToSearch = !fromLink && search
        returnToAdd = !fromLink && addingSystems && !search
        if (fromLink) {
            // A cross-category link is not a child of the previously opened page.
            search = false
            query = ""
        }
        if (returnToAdd && addOriginAreaName == null) addOriginAreaName = area.name
        if (!returnToAdd) {
            addingSystems = false
            addOriginAreaName = null
        }
        // A page opened from the overview returns to the overview.
        if (!(area == SettingsArea.OVERVIEW && (fromOverview || resolved.listedIn(area)))) area = resolved.area
        settlingPageFocus = true
        page = resolved
        lastPage = resolved
        areaMenu = false
        // The menu shows the page among its siblings (not for a page opened from the overview).
        railArea = area.takeIf { !handheld && it.listsPagesInMenu() }
    }
    fun openAddCatalog() {
        recordView(SettingsViewEntry(area, addingSystems = true))
        directEntry = false
        addOriginAreaName = area.name
        page = null
        search = false
        returnToSearch = false
        addingSystems = true
        returnToAdd = false
        areaMenu = false
        returningFromPage = false
        settlingPageFocus = false
    }
    fun selectArea(target: SettingsArea) {
        recordView(SettingsViewEntry(target))
        directEntry = false
        if (target != railArea) railArea = null
        area = target
        search = false
        returnToSearch = false
        addingSystems = false
        returnToAdd = false
        addOriginAreaName = null
        areaMenu = false
        // Always land on the area index, even with a single configured system: jumping straight
        // into that system's page (formerly SETTINGS_035) hid the list of other sources.
        page = null
        settlingPageFocus = false
    }
    /** Up one level in the menu: the submenu leaves, the focus arrives on the area's row. The view stays. */
    fun closeRailArea() {
        val open = railArea ?: return
        runBestEffort { railPark.requestFocus() }
        railArea = null
        areaMenu = true
        scope.launch {
            repeat(12) {
                withFrameNanos { }
                if (runCatching { areaFocus.getValue(open).requestFocus() }.getOrDefault(false)) return@launch
            }
        }
    }
    /** Enters [target]'s submenu, like a system in the app menu: nothing opens, the view stays. */
    fun openRailArea(target: SettingsArea) {
        runBestEffort { railPark.requestFocus() }
        railArea = target
        areaMenu = true
        scope.launch {
            repeat(12) {
                withFrameNanos { }
                // The destination row, once the submenu's rows exist: never the head as a stopover.
                val row = railTarget()
                if (row !== railHeadFocus && runCatching { row.requestFocus() }.getOrDefault(false)) return@launch
            }
            runBestEffort { railHeadFocus.requestFocus() }
        }
    }
    suspend fun requestPanelContentFocus(attempts: Int = 24): Boolean {
        repeat(attempts) {
            withFrameNanos { }
            runBestEffort { contentFocus.requestFocus() }
            withFrameNanos { }
            if (panelHasFocus && !panelIsFocused) return true
            if (panelIsFocused) {
                runBestEffort { focusManager.moveFocus(FocusDirection.Enter) }
                withFrameNanos { }
                if (panelHasFocus && !panelIsFocused) return true
            }
        }
        return panelHasFocus && !panelIsFocused
    }

    val exitGuardCallback by rememberUpdatedState(onExitGuardChanged)
    DisposableEffect(viewModel) {
        exitGuardCallback { action -> requestExit(action) }
        onDispose { exitGuardCallback(null) }
    }
    LaunchedEffect(page, spotifyOffered, monogramOffered, smartTubeOffered, libretroOffered) {
        if (!pageAvailable(page)) {
            page = null
            directEntry = false
            settlingPageFocus = false
        } else viewModel.onPageOpened(page)
    }
    DisposableEffect(viewModel) { onDispose { viewModel.onPageOpened(null) } }
    LaunchedEffect(navigationKey) {
        // One page only. Sparsam cuts; otherwise the incoming view eases in. A second page
        // composed underneath would double the settings list for the whole fade.
        fade.snapTo(viewFade.startAlpha)
        if (viewFade.animate) fade.animateTo(1f, tween(viewFade.durationMillis, easing = FastOutSlowInEasing))
    }
    val hdrControlFacts = rememberHdrControlFacts(state.uiHdrModeKey)
    val showSdrToHdr = com.ambient.tv.ui.display.sdrToHdrSwitchVisible(hdrControlFacts)
    // Last finding of the daily package check; reading it never starts a request.
    val gamePackageUpdates by gamesEntryPoint().packageUpdates().state.collectAsState()
    val gameUpdatesHint = if (gamePackageUpdates.any) " · " + stringResource(R.string.games_updates_available) else ""
    val entries = SettingsCategory.entries.map { category ->
        val title = settingsCategoryTitle(category)
        val hint = stringResource(if (category == SettingsCategory.COMPANION && !handheld) R.string.companion_tv_only_hint else category.hintRes).let { settingsSystem(category)?.renamed(it) ?: it } +
            if (category == SettingsCategory.GAMES) gameUpdatesHint else ""
        Triple(category, title, hint)
    }.filter { (category, title, hint) ->
        // Empty ADVANCED pointer page is hidden; deep-links go to Spotify (fromKey + openPage).
        if (!settingsPageAvailable(category, handheld)) return@filter false
        // A renamed system is still found under its provider name.
        val haystack = buildString {
          // A host page is also found by the pages merged into it (titles, hints and terms).
          for (part in listOf(category) + settingsMergedPages(category)) {
            if (part == category) { append(title); append(' '); append(hint); append(' ') }
            else { append(' '); append(stringResource(part.hintRes)); append(' ') }
            append(stringResource(part.titleRes)); append(' '); append(part.name)
            if (part == SettingsCategory.APPEARANCE) {
                append(' '); append(stringResource(R.string.settings_ui_hdr)); append(" hdr sdr")
                if (!handheld) {
                    append(' '); append(stringResource(R.string.settings_ui_render_resolution))
                    append(" ui render resolution auflösung aufloesung 1080p")
                }
            }
            if (part == SettingsCategory.CLOCK) {
                append(' '); append(stringResource(R.string.settings_network_icon))
                append(" netzwerk network wlan wifi symbol icon vpn")
            }
            if (part == SettingsCategory.IMAGE) {
                if (showSdrToHdr) {
                    append(' '); append(stringResource(R.string.settings_sdr_to_hdr))
                    append(" sdr to hdr sdr video zu hdr sdr->hdr sdr→hdr conversion konvertierung mpv vulkan")
                }
            }
            if (part == SettingsCategory.PLAYBACK) {
                append(" performance leistung prüfen test frame drop bildaussetzer prüfdauer duration version display auflösung resolution")
                append(' '); append(stringResource(R.string.settings_frame_drop_duration))
                append(' '); append(stringResource(R.string.player_back_title))
                append(' '); append(stringResource(R.string.player_back_hint))
                append(" zurück zurueck back minimieren minimize weiterspielen hintergrund background")
            }
            if (part == SettingsCategory.LIVE_TV) append(" timeshift aufnahme recording erinnerung reminder vorlauf umschalten buffer puffer")
            if (part == SettingsCategory.CLOCK) append(" uhr uhrzeit zeit datum clock time date 24h 12h am pm sekunden seconds endzeit end time")
            if (part == SettingsCategory.WEATHER) append(" wetter weather radar satellit satellite regen rain vorhersage forecast temperatur temperature menü menu kopfzeile header bildschirmschoner screensaver open meteo dwd rainviewer nasa eumetsat")
            if (part == SettingsCategory.BACKGROUND) append(" lichtstimmung lichtschein hintergrundbilder hintergrundvideo artwork backdrop hero intensity stärke ausbreitung")
            if (part == SettingsCategory.NAV_SOUNDS) {
                append(" menütöne menutoene navigationssounds navigation sounds sound-editor sound editor hall reverb echo")
                append(' '); append(stringResource(R.string.nav_editor_title))
            }
            if (part == SettingsCategory.COMPANION) {
                append(" pairing koppeln geräte devices remote fernsteuerung synchronisieren sync accounts konten übertragen transfer netzwerk network wake wol vpn wireguard hintergrund background")
                append(' '); append(stringResource(R.string.companion_connection_settings))
            }
            if (part == SettingsCategory.WAKE) append(" mac wol wake aufwecken server nas smb nfs plex jellyfin emby tvheadend dlna retry wiederholung wiederholen")
            if (part == SettingsCategory.RECEIVER) append(" upnp dlna receiver empfänger handy cast zuspielen")
            if (part == SettingsCategory.SPOTIFY) append(" advanced developer client id entwickler")
            if (part == SettingsCategory.ROMM) append(" romm retro spiele games rom roms server bios firmware spielstände savestates saves")
            if (part == SettingsCategory.ACCOUNTS) append(" konten konto accounts account anmeldung anmeldungen login logins schlüssel schluessel key keys api token passwort password opensubtitles tmdb fanart screenscraper thegamesdb retroachievements")
            if (part == SettingsCategory.MODULES) append(" module modul systembibliothek systembibliotheken bibliothek engine engines player mpv vlc svp projectm libretro libretrodroid smarttube monogram spotify moonlight shader installieren install update entfernen neustart restart")
            if (part == SettingsCategory.GAMES) append(" spiele games libretro emulator bios firmware core cores retro konsole console cache speicher shader bildfilter filterpaket metadaten metadata artwork cover rom spieleordner controller vibration zurueckspulen zurückspulen retroachievements hardcore")
            if (part == SettingsCategory.GAME_CONTROLS) append(" gaming spiele emulator retro libretro core konsolen system spiel controller tastatur keyboard fernbedienung remote input mapping")
            if (part == SettingsCategory.CONTROLLER) append(" player playback video audio osd gamepad controller remote tastatur keyboard belegung media buttons")
            if (part == SettingsCategory.KEY_BINDINGS) {
                append(" ui allgemein menü navigation controller remote tastatur keyboard key binding dpad settings suche maus zeiger mauszeiger mouse pointer cursor touchpad airmouse ausblenden hide timeout")
                append(' '); append(stringResource(R.string.settings_mouse_pointer_hide_after))
            }
          }
        }
        // Search reaches every page; the area index only those of the chosen settings level.
        if (search) settingsSearchMatches(query, haystack)
        else showsInAreaIndex(category, area, systemListed(category, state)) && settingsLevel.shows(category.level)
    }.sortedBy { (category, _, _) ->
        if (search) {
            if (category.isMediaSource() && sourceConfigured(category, state)) 0 else 1
        } else if (area == SettingsArea.OVERVIEW) settingsOverviewOrder(category) else category.ordinal
    }
    // The submenu the settings menu shows: the pages of the entered area, as the area's index lists them.
    val railEntriesOf: @Composable (SettingsArea) -> List<Pair<SettingsCategory, String>> = { open ->
        SettingsCategory.entries.filter { category ->
            settingsPageAvailable(category, handheld) &&
                showsInAreaIndex(category, open, systemListed(category, state)) && settingsLevel.shows(category.level)
        }.map { it to settingsCategoryTitle(it) }
    }
    val menuPages = railArea?.takeIf { railLevel2 }?.let { railEntriesOf(it) }.orEmpty().map { it.first }
    // The open page's siblings (its own area), whatever the menu shows at the moment.
    val chipPages = if (!handheld && !search && page != null && area.listsPagesInMenu()) entries.map { it.first } else emptyList()
    val showsPageChips = chipPages.size > 1 && page?.let { it in chipPages } == true
    // Sources: filter chips by kind (media servers, TV, streaming, games & files) when there are several kinds.
    var sourceFilter by rememberSaveable { mutableStateOf<Int?>(null) }
    val sourceGroups = if (area.groupsMediaSources() && !search && !addingSystems) {
        addSystemGroups().map { (title, systems) -> title to entries.filter { settingsSystem(it.first) in systems } }
            .filter { it.second.isNotEmpty() }
    } else emptyList()
    val showsSourceChips = sourceGroups.size > 1
    val visibleEntries = if (showsSourceChips && sourceFilter != null) {
        sourceGroups.firstOrNull { it.first == sourceFilter }?.second ?: entries
    } else entries
    // The chip row is the first item of the source list.
    val listOffset = if (showsSourceChips) 1 else 0
    val connectivity by com.ambient.tv.connectivity.NetworkOverview.state.collectAsState()
    // One logo catalog for every source area. Configured systems stay on their own area index.
    // The logo catalog in groups by kind (media servers, TV, streaming & radio, games & files).
    val addableGroups = addSystemGroups().map { (title, systems) ->
        title to systems.mapNotNull { system -> SettingsCategory.entries.firstOrNull { settingsSystem(it) == system } }
            .filter { !systemListed(it, state) }
    }.filter { it.second.isNotEmpty() }
    val addableSystems = addableGroups.flatMap { it.second }
    val showsAddRow = !search && !addingSystems && area.groupsMediaSources()

    // LazyColumn index of a category row, or of its card row on the logo catalog.
    val cardColumns = if (handheld) 1 else 3
    var focusedAddSystem by rememberSaveable { mutableStateOf<String?>(null) }
    // "Add system" on a system whose engine is missing: install that system library first.
    var moduleInstall by remember { mutableStateOf<Pair<com.ambient.tv.modules.SystemModule, com.ambient.tv.ui.common.MediaSystem>?>(null) }
    var moduleInstallReturn by remember { mutableStateOf<SettingsCategory?>(null) }
    moduleInstall?.let { (module, system) ->
        com.ambient.tv.modules.SystemModuleDialog(only = module, forSystem = system) {
            moduleInstall = null
            moduleInstallReturn = SettingsCategory.entries.firstOrNull { settingsSystem(it) == system }
        }
    }
    // Back on the card that opened the install, once the dialog has left the composition.
    LaunchedEffect(moduleInstallReturn) {
        val card = moduleInstallReturn ?: return@LaunchedEffect
        withFrameNanos { }
        runBestEffort { pageFocus.getValue(card).requestFocus() }
        moduleInstallReturn = null
    }
    // The overview (not a search) shows tiles, then recently changed pages and shortcuts.
    val overviewTiles = area == SettingsArea.OVERVIEW && !search && !addingSystems
    // An area lists its pages as cards (sources three to a row); a search and phones list rows.
    val indexColumns = when {
        handheld || search -> 1
        area.groupsMediaSources() -> 3
        // One row per page: icon, name, what it holds. Two columns side by side read as a jumble.
        else -> 1
    }
    // An area's pages as rows of cards; pages of several groups (the overview) are split into named groups.
    val indexRows: List<Any> = buildList {
        val groupsShown = !area.groupsMediaSources() &&
            visibleEntries.mapNotNull { settingsPageGroup(it.first) }.distinct().size > 1
        visibleEntries.groupBy { settingsPageGroup(it.first).takeIf { groupsShown } }
            .toSortedMap(compareBy { it?.ordinal ?: -1 })
            .forEach { (group, pages) ->
                if (group != null) add(group)
                pages.chunked(indexColumns).forEach { add(it) }
            }
    }
    val recentPages by viewModel.recentPages.collectAsState()
    // Accounts & keys for the overview tile. The keys are written on the pages that keep them (their
    // dialogs store them directly), so they are read again when the open page changes; the fanart.tv
    // key is a settings draft until saved. Not on every settings state: each read decrypts the store.
    val accountServices = remember(moduleStates, page, state.fanartApiKey) {
        val inputs = viewModel.accountKeyInputs()
        offeredAccountServices(handheld).map { accountServiceStatus(it, inputs) }
    }
    fun indexOfPage(category: SettingsCategory?): Int {
        if (addingSystems) {
            // One header item per group, then its card rows.
            var index = 0
            addableGroups.forEach { (_, group) ->
                index++
                val card = group.indexOf(category)
                if (card >= 0) return index + card / cardColumns
                index += (group.size + cardColumns - 1) / cardColumns
            }
            return -1
        }
        // The overview has two items: the state tiles, then recent pages and shortcuts.
        if (overviewTiles) return when {
            category in settingsOverviewTilePages -> 0
            category != null && category.name in recentPages -> 1
            else -> -1
        }
        if (search) return visibleEntries.indexOfFirst { it.first == category }
        val position = indexRows.indexOfFirst { row -> row is List<*> && row.any { (it as Triple<*, *, *>).first == category } }
        return if (position < 0) -1 else position + listOffset
    }
    // Back/Left from a page lands on the row or card it was opened from.
    suspend fun focusLastPage(): Boolean {
        val target = lastPage ?: return false
        val index = indexOfPage(target)
        if (index >= 0) indexState.scrollToItem(index)
        repeat(4) {
            withFrameNanos { }
            if (runCatching { pageFocus.getValue(target).requestFocus() }.getOrDefault(false)) return true
        }
        return false
    }

    /** Shows [entry] again as it was left; its own state (scroll, tabs) comes back with it. */
    fun restoreView(entry: SettingsViewEntry) {
        restoredRow = entry.openerKey
        restoredItem = entry.openerItem
        val leaving = page
        val leavingCatalog = addingSystems && leaving == null
        nestedBack.clear()
        // A view shown again does not repeat a landing (search hit, link or merged section).
        mergedLanding = null
        searchLandingQuery = null
        focusHold = null
        area = entry.area
        returnToSearch = false
        returnToAdd = false
        areaMenu = false
        directEntry = entry.directEntry
        if (handheld) handheldAreaOpen = entry.areaOpen || entry.page != null
        if (entry.page != null) {
            search = false
            query = ""
            addingSystems = false
            addOriginAreaName = null
            settlingPageFocus = true
            page = entry.page
            lastPage = entry.page
            // The menu shows the page among its siblings, as when it was opened.
            railArea = area.takeIf { !handheld && it.listsPagesInMenu() }
        } else {
            if (leaving != null) {
                // Back on the card, row or hit that opened the page.
                lastPage = leaving
                returningFromPage = true
            }
            settlingPageFocus = false
            if (leavingCatalog && !entry.addingSystems && !entry.search) returningFromAdd = true
            page = null
            search = entry.search
            query = if (entry.search) entry.query else ""
            addingSystems = entry.addingSystems
            addOriginAreaName = if (entry.addingSystems) entry.area.name else null
            if (railArea != area) railArea = null
        }
    }
    /** Back inside a view: the previous view. False when the path is walked to its start. */
    fun popHistory(): Boolean {
        val history = decodeSettingsHistory(historyCode)
        val entry = history.lastOrNull() ?: return false
        historyCode = encodeSettingsHistory(history.dropLast(1))
        if (handheld) {
            restoreView(entry)
            return true
        }
        // Keep focus inside Settings while the focused view is removed. Otherwise automatic
        // focus repair selects the settings menu and cancels the row restoration.
        parking = true
        scope.launch {
            try {
                withFrameNanos { }
                runBestEffort { parkFocus.requestFocus() }
                val fromCatalog = addingSystems && page == null && !entry.addingSystems && !entry.search
                restoreView(entry)
                withFrameNanos { }
                val restored = when {
                    // A page settles on its rows (its own effect does the same, as after a card or link).
                    page != null -> false
                    // The head's add button opened the catalog.
                    fromCatalog && runCatching { addRowFocus.requestFocus() }.getOrDefault(false) -> true
                    focusLastPage() -> true
                    search -> runCatching { searchFocus.requestFocus() }.getOrDefault(false)
                    else -> false
                }
                if (!restored) requestPanelContentFocus()
            } finally { parking = false }
        }
        return true
    }

    // Back walks the views opened in Settings in reverse; at the start of that path it moves to
    // a parent level (the settings menu), or exits a direct shortcut to its caller.
    fun goBack() {
        if (parking) return
        if (handheld || !areaMenu) nestedBack.onBack?.let { it(); return }
        // Television: Back in the menu's top level (the list of areas) leaves Settings for the
        // previous view, as Back leaves the app menu – whatever page stands beside the menu.
        if (!parking && !handheld && areaMenu && railArea == null && !search && !addingSystems) {
            requestExit(onBack)
            return
        }
        // Inside a view (not in the settings menu): the previous view first.
        if (!parking && (handheld || !areaMenu) && popHistory()) return
        if (!parking) {
            if (page == null) {
                // Phone: Back from an area's pages returns to the list of areas.
                if (handheld && !sideIndex && handheldAreaOpen && !search && !addingSystems) handheldAreaOpen = false
                // Television: Back in an opened area's menu returns to the list of areas.
                else if (railOpen() && areaMenu) closeRailArea()
                else back()
            }
            // Television, an opened area: Back from the page returns to its row in the menu (the page
            // stays, as a view stays behind the app menu); Back in the menu returns to the areas.
            // Television: Back in a page of an area leads to the settings menu, as Back in a view
            // opens the app menu; the page stays. (A page opened from the overview or the search
            // returns there instead.)
            else if (!handheld && !directEntry && !search && !returnToSearch && area.listsPagesInMenu()) {
                if (areaMenu && railOpen()) closeRailArea()
                else {
                    railArea = area
                    scope.launch {
                        repeat(6) {
                            if (runCatching { railTarget().requestFocus() }.getOrDefault(false)) return@launch
                            withFrameNanos { }
                        }
                    }
                }
            }
            else {
                // Keep focus inside Settings while the focused page is removed. Otherwise
                // automatic focus repair selects the area rail and cancels row restoration.
                parking = true
                scope.launch {
                    try {
                        withFrameNanos { }
                        runBestEffort { parkFocus.requestFocus() }
                        back()
                        if (page == null && !focusLastPage()) requestPanelContentFocus()
                    } finally { parking = false }
                }
            }
        }
    }
    BackHandler { goBack() }
    // A sub-page (or the search) shows a visible Back; the Settings start page leaves with the Back key.
    val showBack = page != null || search || addingSystems

    // "Recently changed": a preference written while a page is open counts for that page. Writes in
    // the first moment after opening (the page restoring its own state) do not.
    LaunchedEffect(page) {
        val open = page ?: return@LaunchedEffect
        val openedAt = android.os.SystemClock.elapsedRealtime()
        viewModel.settingsPreferenceWrites().collect {
            if (android.os.SystemClock.elapsedRealtime() - openedAt > RECENT_PAGE_SETTLE_MS) viewModel.noteSettingsPageChanged(open.name)
        }
    }

    // Opens the logo catalog: from the source list's add row and from the overview's shortcut.
    fun startAddSystems() {
        // Park focus while this row is removed; automatic focus repair
        // would otherwise select the area rail (areaMenu) and keep it there.
        if (!parking) {
            parking = true
            scope.launch {
                try {
                    withFrameNanos { }
                    runBestEffort { parkFocus.requestFocus() }
                    openAddCatalog()
                    indexState.scrollToItem(0)
                    val first = addableSystems.firstOrNull()
                    var focused = first == null
                    repeat(12) {
                        if (focused) return@repeat
                        withFrameNanos { }
                        focused = runCatching { pageFocus.getValue(first!!).requestFocus() }.getOrDefault(false)
                    }
                    if (!focused || first == null) requestPanelContentFocus()
                } finally { parking = false }
            }
        }
    }

    LaunchedEffect(navigationKey, areaMenu) {
        if (handheld) return@LaunchedEffect
        // A selected page settles into its first focusable row from the page panel itself.
        // Requesting Back here is what made every settings view open on the chrome button.
        if (page != null) return@LaunchedEffect
        withFrameNanos { }
        when {
            areaMenu -> {
                runBestEffort { railTarget().requestFocus() }
            }
            addingSystems -> {
                if (returningFromPage) {
                    returningFromPage = false
                    if (focusLastPage()) return@LaunchedEffect
                }
                // The index list keeps the scroll position of the "Add service" row, so the first card
                // is not composed yet one frame after the switch; scroll up and retry until it is.
                indexState.scrollToItem(0)
                val first = addableSystems.firstOrNull()
                var focused = false
                if (first != null) repeat(12) {
                    if (focused) return@repeat
                    withFrameNanos { }
                    focused = runCatching { pageFocus.getValue(first).requestFocus() }.getOrDefault(false)
                }
                if (!focused) runBestEffort { contentFocus.requestFocus() }
            }
            search -> {
                if (returningFromPage) {
                    returningFromPage = false
                    if (focusLastPage()) return@LaunchedEffect
                }
                runBestEffort { searchFocus.requestFocus() }
            }
            returningFromAdd -> {
                returningFromAdd = false
                if (showsAddRow && handheld) indexState.scrollToItem(visibleEntries.size + listOffset)
                if (!(showsAddRow && runCatching { addRowFocus.requestFocus() }.getOrDefault(false))) {
                    runBestEffort { areaFocus.getValue(area).requestFocus() }
                }
            }
            // The view's own rows already hold the focus (the overview's tiles and rows are not page
            // cards): it stays where the user put it. Falling back to the area list from here is what
            // threw the focus out of the overview the moment it arrived.
            overviewTiles && panelHasFocus -> Unit
            lastPage?.listedIn(area) == true -> {
                if (focusLastPage()) return@LaunchedEffect
                if (!panelHasFocus) runBestEffort { areaFocus.getValue(area).requestFocus() }
            }
            else -> {
                indexState.scrollToItem(0)
                val first = visibleEntries.firstOrNull()?.first
                val focused = first != null && runCatching { pageFocus.getValue(first).requestFocus() }.getOrDefault(false)
                if (!focused && !panelHasFocus && !(showsAddRow && runCatching { addRowFocus.requestFocus() }.getOrDefault(false))) {
                    runBestEffort { areaFocus.getValue(area).requestFocus() }
                }
            }
        }
    }

    fun openSearch() {
        if (search && page == null) {
            runBestEffort { searchFocus.requestFocus() }
            return
        }
        recordView(SettingsViewEntry(area, search = true))
        directEntry = false
        page = null
        search = true
        addingSystems = false
        areaMenu = false
        returnToSearch = false
        returnToAdd = false
        addOriginAreaName = null
        returningFromPage = false
    }

    Column(
        Modifier.fillMaxSize()
            // Remote Search key: same as the header chip (not while typing or in the leave dialog).
            .onPreviewKeyEvent { event ->
                if (!settingsSearchKeyOpens(event.key == Key.Search, event.type == KeyEventType.KeyDown,
                        event.nativeKeyEvent.repeatCount, handheld, TvTextFieldFocus.anyFocused, pendingExit != null)) {
                    return@onPreviewKeyEvent false
                }
                uiSounds?.playSelect()
                openSearch()
                true
            }
            // Only D-pad entry is redirected: a programmatic requestFocus() (e.g. Back focusing the row a
            // page was opened from) must land on its own target, not on the panel's first row.
            .focusProperties {
                onEnter = {
                    if (!handheld && requestedFocusDirection != FocusDirection.Enter) (lastRegionFocus ?: railTarget()).requestFocus()
                }
            }
            .focusGroup()
            .padding(start = screenGutter(), end = screenGutter(), bottom = screenGutter(), top = com.ambient.tv.ui.common.pageHeaderTop(screenGutter())),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // Television: the head of the open view, inside the main column to the right of the area rail.
        val tvHeader: @Composable () -> Unit = {
            SettingsHeaderRow(
                clockVisible = LocalClockSettings.current.inHeader ||
                    com.ambient.tv.ui.weather.LocalWeatherPresentation.current.hasHeader,
                modifier = Modifier
                    .focusProperties {
                        onEnter = {
                            if (settlingPageFocus) cancelFocusChange()
                        }
                    }
                    .focusGroup(),
            ) {
                val root = stringResource(R.string.settings_title)
                val levelName = stringResource(R.string.settings_level)
                val levelLabel = stringResource(settingsLevel.labelRes)
                // The open page's icon, otherwise the settings gear.
                Icon(page?.let { settingsCategoryIcon(it) } ?: Icons.Filled.Settings, null, Modifier.size(32.dp))
                SettingsShellTitle(
                    title = nestedBack.path.lastOrNull()?.takeIf { page != null } ?: page?.let { settingsCategoryTitle(it) } ?: stringResource(when {
                        addingSystems -> R.string.settings_add_system
                        search -> R.string.action_search
                        else -> R.string.settings_title
                    }),
                    path = when {
                        page != null -> (listOf(root, stringResource(area.titleRes), settingsCategoryTitle(page!!)) + nestedBack.path).joinToString(" › ")
                        addingSystems -> listOf(root, stringResource(area.titleRes), stringResource(R.string.settings_add_system)).joinToString(" › ")
                        search -> root
                        else -> stringResource(area.titleRes)
                    },
                    modifier = Modifier.weight(1f),
                )
                // Left from the leftmost header action returns to the open area in the rail.
                val toRail = Modifier.onPreviewKeyEvent { event ->
                    if (event.key == Key.DirectionLeft && event.type == KeyEventType.KeyDown) {
                        runBestEffort { railTarget().requestFocus() }
                        true
                    } else false
                }
                // Head actions carry icon and label, as the head of every other view on the television
                // (only the phone's narrow head keeps icons alone).
                @Composable fun headIcon(label: String, icon: ImageVector, modifier: Modifier = Modifier, onClick: () -> Unit) =
                    if (handheld) TvActionButton("", onClick, modifier.semantics { contentDescription = label }, icon = icon)
                    else TvActionButton(label, onClick, modifier, icon = icon)
                if (showBack) headIcon(stringResource(R.string.back), Icons.AutoMirrored.Filled.ArrowBack, toRail) { goBack() }
                // The overview carries the search as a field of its own; everywhere else it is a head action.
                if (!overviewTiles) headIcon(stringResource(R.string.action_search), Icons.Filled.Search,
                    Modifier.focusRequester(searchButtonFocus).onFocusChanged { if (it.isFocused) lastRegionFocus = searchButtonFocus }
                        .then(if (showBack) Modifier else toRail)) { openSearch() }
                // Simple / Advanced / Expert: OK steps to the next level. Shown on pages as well,
                // where the level decides which rows are listed (as in Kodi).
                if (!addingSystems) TvActionButton(
                    stringResource(settingsLevel.labelRes),
                    {
                        val levels = com.ambient.tv.ui.common.SettingsLevel.entries
                        com.ambient.tv.ui.common.SettingsLevels.set(levelPreferences, levels[(settingsLevel.ordinal + 1) % levels.size])
                    },
                    (if (overviewTiles) toRail else Modifier).semantics {
                        contentDescription = levelName + ": " + levelLabel
                    },
                    icon = Icons.Filled.Tune,
                )
                if (area.groupsMediaSources() && page != SettingsCategory.NOTIFICATIONS) {
                    headIcon(stringResource(R.string.notice_history), Icons.Filled.Notifications) { openPage(SettingsCategory.NOTIFICATIONS) }
                }
                // The source list's main action sits in its head, not at the end of the list.
                if (showsAddRow && page == null) TvActionButton(stringResource(R.string.settings_add_system), { startAddSystems() },
                    Modifier.focusRequester(addRowFocus), icon = Icons.Filled.Add, prominent = true)
            }
        }
        val hubShowsLocalNetwork = area.groupsMediaSources() || area == SettingsArea.NETWORK
        val statusBlock: @Composable () -> Unit = {
            state.statusMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
            if (pendingExit == null && state.statusMessage == null) operationFeedback?.let {
                OperationFeedbackContent(it, Modifier.fillMaxWidth())
            }
            if (hubShowsLocalNetwork) {
                com.ambient.tv.ui.common.LocalNetworkPermissionSetting(onGranted = viewModel::refreshPageAfterPermissionGrant, always = true)
            }
        }
        if (handheld) {
            // Keep the clock out of the narrow title/search row, including large type
            // and long dates. It follows the same visibility setting as other headers.
            if (com.ambient.tv.notifications.rememberNetworkIconVisible() ||
                com.ambient.tv.ui.common.LocalClockSettings.current.inHeader || com.ambient.tv.ui.weather.LocalWeatherPresentation.current.hasHeader) {
                Row(Modifier.align(Alignment.End), verticalAlignment = Alignment.CenterVertically) {
                    val clockShown = com.ambient.tv.ui.common.LocalClockSettings.current.inHeader ||
                        com.ambient.tv.ui.weather.LocalWeatherPresentation.current.hasHeader
                    com.ambient.tv.notifications.NetworkStatusIcon(clockShown = clockShown)
                    com.ambient.tv.ui.common.HeaderClock()
                    com.ambient.tv.notifications.NetworkStatusIcon(slot = com.ambient.tv.data.local.ClockSettings.NETWORK_ICON_AFTER, clockShown = clockShown)
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                if (showBack) androidx.compose.material3.IconButton(onClick = ::goBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
                } else Icon(Icons.Filled.Settings, null, Modifier.padding(12.dp))
                SettingsPageTitle(page?.let { settingsCategoryTitle(it) } ?: stringResource(if (addingSystems) R.string.settings_add_system else R.string.settings_title), modifier = Modifier.weight(1f))
                // The start view carries the search as a field of its own.
                if (!showsAreaList) androidx.compose.material3.IconButton(onClick = ::openSearch) { Icon(Icons.Default.Search, stringResource(R.string.settings_search)) }
            }
            // The TV overview has an Einstellungsumfang control; phones need the same
            // discoverable choice, but below the narrow header so it cannot crowd Search.
            // A tap cycles Einfach -> Erweitert -> Experte, shared with playback panels.
            // On pages too: the level decides which rows a page shows.
            if (!addingSystems && !search) TvChip(
                stringResource(R.string.settings_level) + ": " + stringResource(settingsLevel.labelRes),
                icon = Icons.Filled.Tune,
            ) {
                val levels = com.ambient.tv.ui.common.SettingsLevel.entries
                com.ambient.tv.ui.common.SettingsLevels.set(levelPreferences, levels[(settingsLevel.ordinal + 1) % levels.size])
            }
        }
        // Television: the head spans the view; the area list and the open view stand below it.
        if (!handheld) tvHeader()
        statusBlock()
        if (showAreaTabs) {
            androidx.compose.foundation.lazy.LazyRow(state = areaTabsState, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(shownAreas) { target -> TvChip(stringResource(target.titleRes), target == area, onClick = { selectArea(target) }) }
            }
        }
        // The status block above already offers the home-network permission; pages leave theirs out.
        androidx.compose.runtime.CompositionLocalProvider(com.ambient.tv.ui.common.LocalNetworkPermissionShown provides hubShowsLocalNetwork) {
        Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            if (sideIndex) {
                // Touch index only. This is not the television focus rail and does not handle D-pad.
                val areaScroll = rememberScrollState()
                Column(
                    Modifier
                        .width(220.dp)
                        .fillMaxHeight()
                        .verticalScroll(areaScroll),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    shownAreas.forEach { target ->
                        TvChip(
                            text = stringResource(target.titleRes),
                            selected = target == area,
                            modifier = Modifier.fillMaxWidth(),
                            icon = areaIcon(target),
                            onClick = { selectArea(target) },
                        )
                    }
                }
            }
            if (!handheld) Box(Modifier.fillMaxHeight().width(240.dp)
                // The panel is the frame; its pages slide and a longer list scrolls inside it.
                .clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surface.copy(alpha = 0.65f))) {
                SideEffect { if (railPages != menuPages) railPages = menuPages }
                // The anchor the focus waits on while the menu changes its page.
                Box(Modifier.size(1.dp).focusRequester(railPark).focusable())
                val railMs = if (LocalPerformanceProfile.current.allowSpringFocus) SettingsMenuPageMs else 0
                // The submenu slides in from the right over the areas (and back), with a fade: the
                // app menu's page change.
                androidx.compose.animation.AnimatedContent(
                    targetState = railArea.takeIf { railLevel2 },
                    modifier = Modifier.fillMaxSize()
                        // Left from the view always lands on the row the focus belongs to, not on one at the same height.
                        .focusProperties { onEnter = { if (requestedFocusDirection != FocusDirection.Enter) railTarget().requestFocus() } }
                        .focusGroup(),
                    transitionSpec = {
                        val forward = targetState != null
                        val ease = androidx.compose.animation.core.tween<androidx.compose.ui.unit.IntOffset>(railMs, easing = androidx.compose.animation.core.FastOutSlowInEasing)
                        val fade = androidx.compose.animation.core.tween<Float>(railMs)
                        (androidx.compose.animation.slideInHorizontally(ease) { w -> if (forward) w / 3 else -w / 3 } + androidx.compose.animation.fadeIn(fade)) togetherWith
                            (androidx.compose.animation.slideOutHorizontally(ease) { w -> if (forward) -w / 3 else w / 3 } + androidx.compose.animation.fadeOut(fade))
                    },
                    label = "settingsMenuPage",
                ) { open ->
                    val railScroll = rememberScrollState()
                    Box(Modifier.fillMaxSize()) {
                    Column(Modifier.fillMaxSize()
                        // Up on the first row wraps to the last (not to Search); a held key stops at the ends.
                        .wrapVerticalScrollFocus(railScroll, wrapOnRepeat = false)
                        .verticalScroll(railScroll).padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        val rowFocus: Modifier = Modifier.onFocusChanged {
                            // The focus only moves through the menu; the view changes with OK.
                            if (it.isFocused) {
                                areaMenu = true
                                lastRegionFocus = null
                            }
                        }
                        // Right returns to the open view without choosing anything; Left goes up a level.
                        fun rowKeys(left: () -> Unit): Modifier = Modifier.onPreviewKeyEvent { event ->
                            if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                            when (event.key) {
                                Key.DirectionRight -> {
                                    if (event.nativeKeyEvent.repeatCount == 0) scope.launch { requestPanelContentFocus() }
                                    true
                                }
                                Key.DirectionLeft -> {
                                    if (event.nativeKeyEvent.repeatCount == 0) left()
                                    true
                                }
                                else -> false
                            }
                        }
                        if (open == null) {
                            shownAreas.forEach { target -> androidx.compose.runtime.key(target) {
                                SettingsHubRow(stringResource(target.titleRes), null, target == area, areaIcon(target), singleLine = false,
                                    // An area with pages enters its submenu, as a system does in the app menu.
                                    trailing = Icons.Filled.ChevronRight.takeIf { target.listsPagesInMenu() },
                                    modifier = Modifier.focusRequester(areaFocus.getValue(target)).then(rowFocus).then(rowKeys { onFocusMenu() }),
                                    onClick = {
                                        if (target.listsPagesInMenu()) openRailArea(target) else {
                                            selectArea(target)
                                            scope.launch {
                                                if (lastPage?.listedIn(target) == true && focusLastPage()) return@launch
                                                requestPanelContentFocus()
                                            }
                                        }
                                    })
                            } }
                        } else {
                            // The head carries the area's name and leads back, as a system's page does.
                            SettingsHubRow(stringResource(open.titleRes), null, false, Icons.AutoMirrored.Filled.ArrowBack, singleLine = false,
                                modifier = Modifier.focusRequester(railHeadFocus).then(rowFocus).then(rowKeys { closeRailArea() }),
                                onClick = { closeRailArea() })
                            Box(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).height(1.dp).background(com.ambient.tv.ui.theme.AppOutline))
                            railEntriesOf(open).forEach { (category, title) -> androidx.compose.runtime.key(category) {
                                SettingsHubRow(title, null, page == category, settingsCategoryIcon(category), singleLine = false,
                                    modifier = Modifier.focusRequester(railPageFocus.getValue(category)).then(rowFocus).then(rowKeys { closeRailArea() }),
                                    // OK opens the page and enters it.
                                    onClick = { if (page == category) scope.launch { requestPanelContentFocus() } else openPage(category) })
                            } }
                        }
                    }
                    if (railScroll.maxValue > 0) {
                        OverlayScrollbar(railScroll, Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(top = 14.dp, bottom = 14.dp, end = 1.dp), contentFocus = if (open == null) areaFocus.getValue(area) else railHeadFocus)
                    }
                    }
                }
            }
            Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Column(Modifier.weight(1f).fillMaxWidth()
                .then(if (showAreaTabs && !search && !addingSystems) Modifier.pointerInput(area, swipeThreshold, layoutDirection) {
                    var dragDistance = 0f
                    detectHorizontalDragGestures(
                        onDragStart = { dragDistance = 0f },
                        onDragCancel = { dragDistance = 0f },
                        onHorizontalDrag = { change, amount ->
                            change.consume()
                            dragDistance += amount
                        },
                        onDragEnd = {
                            val distance = if (layoutDirection == LayoutDirection.Rtl) -dragDistance else dragDistance
                            val step = when {
                                distance <= -swipeThreshold -> 1
                                distance >= swipeThreshold -> -1
                                else -> 0
                            }
                            if (step != 0) {
                                shownAreas.getOrNull(shownAreas.indexOf(area) + step)?.let(::selectArea)
                            }
                            dragDistance = 0f
                        },
                    )
                } else Modifier)
                // The television view stands on the page itself; only touch layouts keep the panel.
                .then(if (handheld) Modifier.background(MaterialTheme.colorScheme.surface.copy(alpha = 0.32f), RoundedCornerShape(14.dp)).padding(8.dp) else Modifier)) {
                Box(Modifier.focusRequester(parkFocus).focusProperties { canFocus = parking }.focusTarget())
                if (page == null && search) {
                    TvTextField(query, { query = it }, stringResource(R.string.settings_search_hint),
                        modifier = Modifier.fillMaxWidth().focusRequester(searchFocus))
                    Spacer(Modifier.height(12.dp))
                } else if (overviewTiles && !handheld) {
                    // The overview opens with the search; it becomes the text field in place.
                    SettingsSearchEntry(stringResource(R.string.settings_search_hint), Modifier.focusRequester(searchButtonFocus)
                        .onFocusChanged { if (it.isFocused) lastRegionFocus = searchButtonFocus }) { openSearch() }
                    Spacer(Modifier.height(14.dp))
                }
                // The open area's pages as chips, as a system's sections stand above its view: the same
                // way from page to page everywhere in the app.
                if (showsPageChips) {
                    val chipRow = rememberLazyListState()
                    LaunchedEffect(page, chipPages) {
                        // Only when the open page's chip is cut off or out of view: the row keeps its
                        // start (the first pages) instead of jumping to the open one.
                        val index = chipPages.indexOf(page)
                        val info = chipRow.layoutInfo
                        val shown = info.visibleItemsInfo.firstOrNull { it.index == index }
                        val whole = shown != null && shown.offset >= info.viewportStartOffset &&
                            shown.offset + shown.size <= info.viewportEndOffset
                        if (index >= 0 && !whole) chipRow.animateScrollToItem((index - 1).coerceAtLeast(0))
                    }
                    androidx.compose.foundation.lazy.LazyRow(state = chipRow, modifier = Modifier.fillMaxWidth().focusGroup(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(entries, key = { it.first.name }) { (category, title, _) ->
                            // Text chips, as the sections of the other systems.
                            TvChip(title, page == category,
                                modifier = Modifier.focusRequester(chipFocus.getValue(category))
                                    .onFocusChanged {
                                        if (it.isFocused) {
                                            lastRegionFocus = chipFocus.getValue(category)
                                            areaMenu = false
                                        }
                                    }
                                    .onPreviewKeyEvent { event ->
                                        if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                        when {
                                            // The page chain: head above, page below.
                                            event.key == Key.DirectionUp -> { runBestEffort { searchButtonFocus.requestFocus() }; true }
                                            event.key == Key.DirectionDown -> { scope.launch { requestPanelContentFocus() }; true }
                                            // Left past the first chip: the settings menu.
                                            event.key == Key.DirectionLeft && category == chipPages.firstOrNull() -> {
                                                runBestEffort { railTarget().requestFocus() }; true
                                            }
                                            else -> false
                                        }
                                    },
                                onClick = { if (page != category) { focusHold = "chips"; openPage(category) } })
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                }
                // A set-up source opens with its live state and the connection action, above its tabs.
                val headSource = page?.takeIf { it.isMediaSource() && sourceConfigured(it, state) }
                val headPhase = headSource?.let(::sourceServiceKey)?.let(connectivity::servicePhase)
                val headStatus = headSource?.let { source ->
                    listOfNotNull(headPhase?.let { stringResource(it.labelRes()) }, settingsPageSummary(source, state))
                        .distinct().joinToString(" · ")
                }.orEmpty()
                // Up from the page's first row stops at the reconnect action where the head shows one.
                val sourceHeadAction = headStatus.isNotBlank() && headSource in SOURCE_HEAD_RECONNECT
                headSource?.let { source ->
                    val livePhase = headPhase
                    val status = headStatus
                    if (status.isNotBlank()) {
                        SettingsSourceHead(status, livePhase?.let(::overviewPhaseTone)) {
                            val reconnect = stringResource(R.string.settings_reconnect_server)
                            val busy = stringResource(R.string.settings_test_connection_progress)
                            when (source) {
                                SettingsCategory.PLEX -> TvActionButton(if (state.isTestingConnection) busy else reconnect,
                                    viewModel::testConnection, Modifier.focusRequester(sourceHeadFocus), loading = state.isTestingConnection)
                                SettingsCategory.JELLYFIN -> TvActionButton(if (state.jellyfinAuth.testing) busy else reconnect,
                                    viewModel::testJellyfinConnection, Modifier.focusRequester(sourceHeadFocus), loading = state.jellyfinAuth.testing)
                                SettingsCategory.EMBY -> TvActionButton(if (state.embyAuth.testing) busy else reconnect,
                                    viewModel::testEmbyConnection, Modifier.focusRequester(sourceHeadFocus), loading = state.embyAuth.testing)
                                SettingsCategory.TVHEADEND -> TvActionButton(if (state.isTestingTvheadend) busy else reconnect,
                                    viewModel::testTvheadendConnection, Modifier.focusRequester(sourceHeadFocus), loading = state.isTestingTvheadend)
                                else -> Unit
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                    }
                }
                val panelModifier = Modifier.fillMaxSize()
                    .graphicsLayer {
                        // Fade the rows themselves. An offscreen buffer of the whole panel is unnecessary.
                        compositingStrategy = CompositingStrategy.ModulateAlpha
                        alpha = fade.value
                    }
                    .focusRequester(contentFocus)
                    .onFocusChanged { state ->
                        panelHasFocus = state.hasFocus
                        // The panel's focusRestorer brings back its own last row.
                        if (state.hasFocus) {
                            lastRegionFocus = contentFocus
                            areaMenu = false
                        }
                        panelIsFocused = state.isFocused
                        if (state.hasFocus && !state.isFocused) settlingPageFocus = false
                    }
                    // No explicit fallback: focusRestorer() only has a remembered child to
                    // restore after the panel has been entered once. Passing backFocus as the
                    // fallback meant every *first* entry into a fresh panel (no history yet)
                    // went straight to the Back button instead of the panel's first row - the
                    // "DPAD right/enter only reaches Back" bug. The default fallback lets normal
                    // focus search land on the first focusable row instead.
                    .focusRestorer()
                    .focusGroup()
                    .focusProperties {
                        onExit = {
                            when {
                                requestedFocusDirection != FocusDirection.Left -> Unit
                                // Touch layouts have no area list to return to.
                                handheld && (page != null || addingSystems) -> cancelFocusChange()
                                handheld -> Unit
                                // Left out of the panel always lands on the current area in the
                                // settings menu: from an area's index, a page or the add catalog.
                                else -> railTarget().requestFocus()
                            }
                        }
                    }
                    .onKeyEvent { event ->
                        if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                        // Right past the last control of a row reaches the header: the list's main action
                        // where it has one (add a source), otherwise Search; settings save on change.
                        if (event.key == Key.DirectionRight) {
                            val moved = if (focusManager.moveFocus(FocusDirection.Right)) {
                                true
                            } else {
                                (showsAddRow && page == null && !addingSystems && !handheld &&
                                    runCatching { addRowFocus.requestFocus() }.getOrDefault(false)) ||
                                    runCatching { searchButtonFocus.requestFocus() }.getOrDefault(false)
                            }
                            if (moved) uiSounds?.playFocus()
                            return@onKeyEvent moved
                        }
                        if (event.key != Key.DirectionLeft) return@onKeyEvent false
                        if (handheld && page == null && !addingSystems) return@onKeyEvent false
                        // Left first moves within the focused row (steppers, button pairs). At the
                        // row's left edge it returns to the current area in the settings menu, on
                        // every view of the panel; Back still closes a page.
                        fun focusAreaMenu() {
                            if (!handheld) runBestEffort { railTarget().requestFocus() }
                        }
                        val before = focusedRect.rect()
                        runBestEffort { contentFocus.saveFocusedChild() }
                        if (focusManager.moveFocus(FocusDirection.Left)) {
                            // Geometric search also counts a narrower control in a lower row as "left"
                            // of a full-width row. Only a target sharing the row is a real move.
                            scope.launch {
                                withFrameNanos { }
                                val after = focusedRect.rect()
                                if (panelHasFocus && before != null && after != null && (after.top >= before.bottom || after.bottom <= before.top)) {
                                    if (handheld) runBestEffort { contentFocus.restoreFocusedChild() } else focusAreaMenu()
                                }
                            }
                        } else if (panelHasFocus) focusAreaMenu()
                        true
                    }
                    .then(focusedRect.modifier)
                    .focusGroup()
                val current = page
                if (current == null && showsAreaList) {
                    // Phone start: search, the two states that matter on the way, then the areas with a summary each.
                    LazyColumn(contentPadding = PaddingValues(0.dp).withTvFocusInsets(), modifier = panelModifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        item(key = "area-search") {
                            SettingsSearchEntry(stringResource(R.string.settings_search_hint)) { openSearch() }
                        }
                        item(key = "area-status") {
                            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                settingsOverviewStatus(state, connectivity, accountServices).take(2).forEach { tile ->
                                    SettingsStatusTile(tile.label, tile.value, tile.note, tile.tone, Modifier.weight(1f)) {
                                        if (tile.page != null) openPage(tile.page) else { selectArea(SettingsArea.SYSTEMS); handheldAreaOpen = true }
                                    }
                                }
                            }
                        }
                        items(settingsAreasFor(settingsLevel).filter { it != SettingsArea.OVERVIEW }, key = { "area-card-" + it.name }) { target ->
                            SettingsPageCard(stringResource(target.titleRes), settingsAreaSummary(target, state, connectivity), Modifier.fillMaxWidth(),
                                icon = areaIcon(target)) {
                                selectArea(target)
                                handheldAreaOpen = true
                            }
                        }
                    }
                } else if (current == null) {
                    val indexOverflow = indexState.canScrollForward || indexState.canScrollBackward
                    // The add catalog explains the focused system once, below the list.
                    val addDescription = if (addingSystems && !handheld) {
                        SettingsCategory.entries.firstOrNull { it.name == focusedAddSystem }?.takeIf { it in addableSystems }
                            ?.let(::settingsSystem)?.let { stringResource(com.ambient.tv.ui.setup.setupSystemDescriptionRes(it)) }
                    } else null
                    Column(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        // Up on the first row reaches the search field above a search, otherwise the header.
                        LazyColumn(state = indexState, contentPadding = PaddingValues(0.dp).withTvFocusInsets(), modifier = panelModifier.wrapFocusDownToTop(indexState,
                            upExitFocus = if (search) searchFocus else searchButtonFocus).padding(end = if (indexOverflow) 16.dp else 0.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (addingSystems) {
                                if (addableSystems.isEmpty()) {
                                    item(key = "add-systems-empty") { Text(stringResource(R.string.settings_add_system_empty)) }
                                }
                                addableGroups.forEach { (groupTitle, group) ->
                                item(key = "add-group-$groupTitle") { com.ambient.tv.ui.common.SettingsSectionHeader(stringResource(groupTitle)) }
                                items(group.chunked(cardColumns), key = { row -> "add-" + row.joinToString { it.name } }) { row ->
                                    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                        row.forEach { category ->
                                            val system = settingsSystem(category)!!
                                            // A missing engine is installed first; the system's page follows after a restart.
                                            val missingModule = moduleStates.let { com.ambient.tv.modules.SystemModuleRequirements.missingFor(system) }
                                            // What the system is stands once, below the list, for the focused card (phone: on the card).
                                            SettingsSourceCard(system, com.ambient.tv.ui.setup.setupSystemMarkName(system),
                                                detail = if (handheld) stringResource(com.ambient.tv.ui.setup.setupSystemDescriptionRes(system)) else null,
                                                status = missingModule?.let { stringResource(com.ambient.tv.modules.SystemModuleRequirements.catalogNote(it)) }, tone = null,
                                                modifier = Modifier.weight(1f).fillMaxHeight()
                                                    .onFocusChanged { if (it.isFocused) focusedAddSystem = category.name }
                                                    .focusRequester(pageFocus.getValue(category)),
                                                selected = category == lastPage && !panelHasFocus,
                                            ) { if (missingModule != null) moduleInstall = missingModule to system else openPage(category) }
                                        }
                                        repeat(cardColumns - row.size) { Spacer(Modifier.weight(1f)) }
                                    }
                                }
                                }
                            } else if (overviewTiles) {
                                // Four states at a glance; each opens where it is changed.
                                item(key = "overview-status") {
                                    val tiles = settingsOverviewStatus(state, connectivity, accountServices)
                                    // Up to four in one row on the TV, otherwise three per row; a short last row keeps the tile width.
                                    val tileColumns = when {
                                        handheld -> 2
                                        tiles.size > 4 -> 3
                                        else -> tiles.size
                                    }
                                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                        tiles.chunked(tileColumns).forEach { row ->
                                            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                                row.forEach { tile ->
                                                    SettingsStatusTile(tile.label, tile.value, tile.note, tile.tone,
                                                        modifier = Modifier.weight(1f).fillMaxHeight().then(tile.page?.let { Modifier.focusRequester(pageFocus.getValue(it)) } ?: Modifier),
                                                        selected = tile.page != null && tile.page == lastPage && !panelHasFocus) {
                                                        if (tile.page != null) openPage(tile.page, fromOverview = true)
                                                        else {
                                                            selectArea(SettingsArea.SYSTEMS)
                                                            if (handheld) handheldAreaOpen = true else scope.launch { requestPanelContentFocus() }
                                                        }
                                                    }
                                                }
                                                repeat(tileColumns - row.size) { Spacer(Modifier.weight(1f)) }
                                            }
                                        }
                                    }
                                }
                                item(key = "overview-lower") {
                                    val tilePages = settingsOverviewTilePages
                                    // Pages the user last changed something on.
                                    val recent = recentPages.mapNotNull { key -> SettingsCategory.entries.firstOrNull { it.name == key } }
                                        .filter { settingsLevel.shows(it.level) && (!it.isMediaSource() || systemListed(it, state)) }.take(4)
                                    // Shortcuts to the pages most people need while watching.
                                    val frequent = settingsFrequentPages.filter { settingsLevel.shows(it.level) }
                                    val recentBlock: @Composable (Modifier) -> Unit = { modifier ->
                                        Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            SettingsShellBlockTitle(stringResource(R.string.settings_overview_recent))
                                            if (recent.isEmpty()) Text(stringResource(R.string.settings_overview_recent_empty),
                                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            recent.forEach { category ->
                                                SettingsValueRow(settingsCategoryTitle(category), settingsPageSummary(category, state),
                                                    stringResource(category.area.titleRes),
                                                    modifier = if (category in tilePages) Modifier else Modifier.focusRequester(pageFocus.getValue(category)),
                                                    selected = category !in tilePages && category == lastPage && !panelHasFocus) {
                                                    openPage(category, fromOverview = true)
                                                }
                                            }
                                        }
                                    }
                                    val frequentBlock: @Composable (Modifier) -> Unit = { modifier ->
                                        Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                            SettingsShellBlockTitle(stringResource(R.string.settings_overview_frequent))
                                            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                                frequent.forEach { category ->
                                                    TvChip(stringResource(category.titleRes)) { openPage(category, fromOverview = true) }
                                                }
                                                TvChip(stringResource(R.string.settings_add_system), icon = Icons.Filled.Add) { startAddSystems() }
                                            }
                                        }
                                    }
                                    if (handheld) Column(Modifier.padding(top = 8.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                                        recentBlock(Modifier.fillMaxWidth()); frequentBlock(Modifier.fillMaxWidth())
                                    } else Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                                        recentBlock(Modifier.weight(1f)); frequentBlock(Modifier.weight(1f))
                                    }
                                }
                            } else {
                                if (showsSourceChips) item(key = "source-chips") {
                                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        TvChip(stringResource(R.string.settings_sources_filter_all, entries.size), selected = sourceFilter == null) { sourceFilter = null }
                                        sourceGroups.forEach { (title, group) ->
                                            TvChip(stringResource(R.string.settings_sources_filter_group, stringResource(title), group.size),
                                                selected = sourceFilter == title) { sourceFilter = title }
                                        }
                                    }
                                }
                                if (search) items(visibleEntries, key = { it.first.name }) { (category, title, hint) ->
                                    // A search hit above the chosen level says so; it still opens.
                                    val hitLevel = settingsSearchLevel(category, query)
                                    val levelNote = if (!settingsLevel.shows(hitLevel))
                                        stringResource(R.string.settings_level) + ": " + stringResource(hitLevel.labelRes) else null
                                    SettingsValueRow(title, listOfNotNull(hint.trim().takeIf { it.isNotEmpty() }, levelNote).joinToString(" · "),
                                        stringResource(category.area.titleRes), chevron = true,
                                        modifier = Modifier.focusRequester(pageFocus.getValue(category)),
                                        selected = category == lastPage && !panelHasFocus) { openPage(category) }
                                } else items(indexRows, key = { row -> if (row is SettingsPageGroup) "group-" + row.name else "cards-" + (row as List<*>).joinToString { (it as Triple<*, *, *>).first.toString() } }) { row ->
                                    if (row is SettingsPageGroup) {
                                        SettingsShellLabel(stringResource(row.titleRes), Modifier.padding(start = 4.dp, top = 8.dp))
                                        return@items
                                    }
                                    @Suppress("UNCHECKED_CAST")
                                    val cards = row as List<Triple<SettingsCategory, String, String>>
                                    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                        cards.forEach { (category, title, hint) ->
                                            val cardModifier = Modifier.weight(1f).fillMaxHeight().focusRequester(pageFocus.getValue(category))
                                            val chosen = category == lastPage && !panelHasFocus
                                            if (area.groupsMediaSources() && settingsSystem(category) != null) {
                                                // A source names its kind, its sign-in state and, where the connection is tracked, its live state.
                                                val livePhase = sourceServiceKey(category)?.let(connectivity::servicePhase)
                                                val kind = sourceGroups.firstOrNull { group -> group.second.any { it.first == category } }?.first
                                                    ?.let { stringResource(it) }
                                                val signIn = settingsPageSummary(category, state)
                                                SettingsSourceCard(settingsSystem(category), title,
                                                    detail = listOfNotNull(kind, signIn.takeIf { livePhase != null }).joinToString(" · ").ifBlank { null },
                                                    status = livePhase?.let { stringResource(it.labelRes()) } ?: signIn,
                                                    tone = livePhase?.let(::overviewPhaseTone),
                                                    modifier = cardModifier, selected = chosen) { openPage(category) }
                                            } else {
                                                SettingsPageCard(title, settingsPageSummary(category, state)?.takeIf { it.isNotBlank() } ?: hint,
                                                    cardModifier, selected = chosen, icon = settingsCategoryIcon(category)) { openPage(category) }
                                            }
                                        }
                                        repeat(indexColumns - cards.size) { Spacer(Modifier.weight(1f)) }
                                    }
                                }
                                if (!search && area == SettingsArea.APP && onRequestAppExit != null) {
                                    item(key = "app-exit") {
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                            SettingsPageCard(stringResource(R.string.settings_exit_app_action),
                                                stringResource(R.string.settings_exit_app_hint), Modifier.weight(1f),
                                                // Same mark as the menu entry and the dialog's button.
                                                icon = Icons.Filled.PowerSettingsNew, onClick = onRequestAppExit)
                                            repeat(indexColumns - 1) { Spacer(Modifier.weight(1f)) }
                                        }
                                    }
                                }
                                // Empty states use the app's one status panel.
                                if (visibleEntries.isEmpty() && !showsAddRow) item(key = "index-empty") {
                                    com.ambient.tv.ui.common.BrowseStatusPanel(stringResource(R.string.settings_search_empty),
                                        modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp))
                                }
                                if (visibleEntries.isEmpty() && showsAddRow) item(key = "sources-empty") {
                                    com.ambient.tv.ui.common.BrowseStatusPanel(stringResource(R.string.settings_sources_empty_title),
                                        stringResource(R.string.settings_add_system_hint),
                                        actionLabel = stringResource(R.string.settings_add_system), onAction = { startAddSystems() },
                                        modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp))
                                }
                                if (showsAddRow && handheld && visibleEntries.isNotEmpty()) {
                                    item(key = "add-systems") {
                                        SettingsHubRow(
                                            title = stringResource(R.string.settings_add_system),
                                            subtitle = stringResource(R.string.settings_add_system_hint),
                                            selected = false,
                                            icon = Icons.Filled.Add,
                                            modifier = Modifier.focusRequester(addRowFocus),
                                            onClick = { startAddSystems() },
                                        )
                                    }
                                }
                            }
                        }
                        if (indexOverflow) {
                            OverlayLazyScrollbar(indexState, Modifier.align(Alignment.CenterEnd).fillMaxHeight().graphicsLayer {
                                compositingStrategy = CompositingStrategy.ModulateAlpha
                                alpha = fade.value
                            }, contentFocus = contentFocus, actionsFocus = searchButtonFocus)
                        }
                    }
                    if (addingSystems && !handheld) Box(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 14.dp, vertical = 6.dp),
                        contentAlignment = Alignment.CenterStart) {
                        Text(addDescription.orEmpty(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    }
                } else {
                    key(current) {
                        states.SaveableStateProvider(current.name) {
                            val listState = rememberLazyListState()
                            val itemIndex = remember(current) { SettingsItemIndex() }
                            val pageSearchLanding = remember(current) { SettingsSearchLanding() }
                            val landingQuery = searchLandingQuery
                            val externalItemKey = shortcutItemKey.takeIf { current == initialPage }
                                ?: mergedLanding?.takeIf { it.substringBefore('|') == current.name }?.substringAfter('|')
                            CompositionLocalProvider(
                                LocalSettingsNestedBack provides nestedBack,
                                LocalSettingsRowReturn provides rowReturn,
                                LocalSettingsSearchLanding provides pageSearchLanding.accept(landingQuery),
                                LocalSettingsItemIndex provides itemIndex,
                                com.ambient.tv.ui.common.LocalSettingsPresentation provides com.ambient.tv.ui.common.SettingsPresentation.Page,
                                LocalSettingsWakeFieldFocus provides wakeFieldFocus,
                                // Right from the page scrollbar reaches the header, like the index list.
                                com.ambient.tv.ui.common.LocalScrollListActionFocus provides searchButtonFocus,
                                // Up on the page's first row reaches its chip, otherwise the source's
                                // reconnect action or the header (never a wrap to the page's end).
                                LocalSettingsPageChipFocus provides (chipFocus.getValue(current).takeIf { showsPageChips }
                                    ?: sourceHeadFocus.takeIf { sourceHeadAction } ?: searchButtonFocus),
                                LocalOpenSettingsPage provides { target, link ->
                                    // A link is a step of the Back path like any other view change;
                                    // it is not a child of this page in the menu.
                                    openPage(target, fromLink = true)
                                    when {
                                        target == SettingsCategory.WAKE -> searchLandingQuery = link.substringBefore('-')
                                        // Accounts & keys: land on the row that keeps the key, or open the sub-page.
                                        link.startsWith(ACCOUNT_LINK_ITEM) ->
                                            mergedLanding = settingsPageHost(target).name + "|" + link.removePrefix(ACCOUNT_LINK_ITEM)
                                        link.startsWith(ACCOUNT_LINK_QUERY) -> searchLandingQuery = link.removePrefix(ACCOUNT_LINK_QUERY)
                                    }
                                },
                            ) {
                            LaunchedEffect(current, landingQuery) {
                                if (!handheld) settlingPageFocus = true
                                if (current != SettingsCategory.NAV_SOUNDS && current != SettingsCategory.GAMES) withTimeoutOrNull(400) {
                                    snapshotFlow { listState.layoutInfo.totalItemsCount > 0 }.first { it }
                                }
                                // Consume an external stable item anchor once, without restarting page focus.
                                val returnRow = restoredRow
                                val returnItem = restoredItem
                                val targetKey = returnItem ?: externalItemKey ?: landingQuery?.let {
                                    if (current == SettingsCategory.WAKE) viewModel.wakeTargetKey(state, it)
                                    else settingsSearchTargetKey(current, it)
                                }
                                // A row on another tab of a source page: open that tab first.
                                if (itemIndex.revealTab(targetKey)) repeat(3) { withFrameNanos { } }
                                // A row in a closed section of a playback page: open that section first.
                                if (itemIndex.revealFolded(targetKey)) repeat(3) { withFrameNanos { } }
                                val scrollTo = itemIndex.landingPosition(
                                    targetKey, requested = landingQuery != null || externalItemKey != null || returnItem != null,
                                )
                                if (scrollTo != null && scrollTo < listState.layoutInfo.totalItemsCount &&
                                    (returnItem == null || listState.layoutInfo.visibleItemsInfo.none { it.key == returnItem })) {
                                    listState.scrollToItem(scrollTo)
                                }
                                restoredRow = null
                                restoredItem = null
                                if (handheld) {
                                    if (landingQuery != null) searchLandingQuery = null
                                    if (externalItemKey != null) { shortcutItemKey = null; mergedLanding = null }
                                    return@LaunchedEffect
                                }
                                // Scroll to this server's host group, then place TV focus on
                                // its MAC row. A lazy item registers the requester on composition.
                                val wakeGroup = targetKey?.takeIf {
                                    current == SettingsCategory.WAKE && it.startsWith("wake-group:")
                                }?.removePrefix("wake-group:")
                                var focusedMac = rowReturn.restore(returnRow)
                                if (wakeGroup != null) {
                                    repeat(16) {
                                        if (!focusedMac) {
                                            withFrameNanos { }
                                            focusedMac = runCatching {
                                                wakeFieldFocus[wakeGroup]?.requestFocus() == true
                                            }.getOrDefault(false)
                                        }
                                    }
                                }
                                val hold = focusHold
                                if (hold != null) {
                                    // Opened by the menu for an entered area, or switched on the chip row:
                                    // the focus stays where the page was chosen.
                                    focusHold = null
                                    var held = false
                                    repeat(8) {
                                        if (!held) {
                                            val target = if (hold == "chips") chipFocus.getValue(current) else railTarget()
                                            held = runCatching { target.requestFocus() }.getOrDefault(false)
                                            if (!held) withFrameNanos { }
                                        }
                                    }
                                } else if (!focusedMac) requestPanelContentFocus()
                                settlingPageFocus = false
                                if (landingQuery != null) searchLandingQuery = null
                                if (externalItemKey != null) { shortcutItemKey = null; mergedLanding = null }
                            }
                            // The focused setting's description below the list (TV; handheld rows keep their own text).
                            // Per page: a page without descriptions does not inherit the previous page's reserved field.
                            val pageDescription = if (handheld) null else remember(current) { com.ambient.tv.ui.common.SettingDescriptionState() }
                            CompositionLocalProvider(com.ambient.tv.ui.common.LocalSettingDescription provides pageDescription) {
                                Column(panelModifier) {
                                    Box(Modifier.weight(1f).fillMaxWidth()) {
                                        content(current, listState, Modifier.fillMaxSize(),
                                            { scope.launch { requestPanelContentFocus() } }, ::requestExit)
                                    }
                                    pageDescription?.let { com.ambient.tv.ui.common.SettingDescriptionField(it) }
                                }
                            }
                            }
                        }
                    }
                }
            }
            }
        }
        }
    }
    if (pendingExit != null) {
        if (handheld) {
            HandheldSettingsExitSheet(
                statusMessage = state.statusMessage,
                feedback = operationFeedback,
                onDismiss = ::dismissExitDialog,
                onDiscard = {
                    val action = pendingExit
                    viewModel.discardChanges()
                    pendingExit = null
                    action?.invoke()
                },
                onKeepEditing = ::dismissExitDialog,
            )
        } else {
            LaunchedEffect(Unit) { withFrameNanos { }; runBestEffort { dialogFocus.requestFocus() } }
            AppDialog(
                onDismiss = ::dismissExitDialog,
                title = stringResource(R.string.settings_leave_title),
                hint = stringResource(R.string.settings_leave_body),
                captureInitialFocus = false,
                footer = {
                    TvActionButton(stringResource(R.string.settings_discard), {
                        val action = pendingExit; viewModel.discardChanges(); pendingExit = null; action?.invoke()
                    })
                    TvActionButton(stringResource(R.string.settings_keep_editing), {
                        dismissExitDialog()
                    }, modifier = Modifier.focusRequester(dialogFocus).dialogFooterStart())
                },
            ) {
                state.statusMessage?.let { com.ambient.tv.ui.common.StatusLine(it, com.ambient.tv.ui.common.StatusTone.ERROR) }
                operationFeedback?.let { OperationFeedbackContent(it, Modifier.fillMaxWidth()) }
            }
        }
    }
}

/**
 * Handheld settings exit confirmation. A Material AlertDialog action slot is too cramped for the
 * three settings actions on narrow phones (and used to nest our TV-oriented action row inside it),
 * so phones use the same Material 3 bottom-sheet pattern as the rest of the handheld navigation.
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun HandheldSettingsExitSheet(
    statusMessage: String?,
    feedback: OperationFeedback?,
    onDismiss: () -> Unit,
    onDiscard: () -> Unit,
    onKeepEditing: () -> Unit,
) {
    val sheetState = androidx.compose.material3.rememberBottomSheetState(
        initialValue = androidx.compose.material3.SheetValue.Hidden,
        enabledValues = setOf(androidx.compose.material3.SheetValue.Hidden, androidx.compose.material3.SheetValue.Expanded),
    )
    androidx.compose.material3.ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = androidx.compose.material3.MaterialTheme.colorScheme.surface,
        contentColor = androidx.compose.material3.MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(start = 24.dp, end = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            androidx.compose.material3.Text(
                text = stringResource(R.string.settings_leave_title),
                style = androidx.compose.material3.MaterialTheme.typography.headlineSmall,
            )
            androidx.compose.material3.Text(
                text = stringResource(R.string.settings_leave_body),
                style = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
                color = androidx.compose.material3.MaterialTheme.colorScheme.onSurfaceVariant,
            )
            statusMessage?.let {
                androidx.compose.material3.Text(
                    text = it,
                    style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
                    color = androidx.compose.material3.MaterialTheme.colorScheme.error,
                )
            }
            Spacer(Modifier.height(4.dp))
            feedback?.let { OperationFeedbackContent(it, Modifier.fillMaxWidth()) }
            DeviceActionRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TvActionButton(
                    text = stringResource(R.string.settings_keep_editing),
                    onClick = onKeepEditing,
                    prominent = true,
                )
                TvActionButton(
                    text = stringResource(R.string.settings_discard),
                    onClick = onDiscard,
                )
            }
        }
    }
}

/** One icon per settings page: in the settings menu and in the head of the open page. */
internal fun settingsCategoryIcon(category: SettingsCategory): ImageVector = when (category) {
    SettingsCategory.LANGUAGE -> Icons.Filled.Language
    SettingsCategory.APPEARANCE -> Icons.Filled.Palette
    SettingsCategory.BACKGROUND -> Icons.Filled.Wallpaper
    SettingsCategory.CLOCK -> Icons.Filled.Schedule
    SettingsCategory.WEATHER -> Icons.Filled.WbSunny
    SettingsCategory.HOME -> Icons.Filled.Home
    SettingsCategory.LIBRARY -> Icons.Filled.VideoLibrary
    SettingsCategory.MEDIA_SELECTION -> Icons.Filled.TouchApp
    SettingsCategory.SCREENSAVER -> Icons.Filled.Bedtime
    SettingsCategory.NAV_SOUNDS -> Icons.Filled.MusicNote
    SettingsCategory.COMPANION -> Icons.Filled.Smartphone
    SettingsCategory.RECEIVER -> Icons.Filled.Cast
    SettingsCategory.WIREGUARD -> Icons.Filled.VpnKey
    SettingsCategory.WAKE -> Icons.Filled.PowerSettingsNew
    SettingsCategory.PLAYBACK -> Icons.Filled.PlayCircle
    SettingsCategory.IMAGE -> Icons.Filled.Tv
    SettingsCategory.AUDIO -> Icons.Filled.Speaker
    SettingsCategory.SUBTITLES -> Icons.Filled.Subtitles
    SettingsCategory.SEEK -> Icons.Filled.FastForward
    SettingsCategory.NEXT_UP -> Icons.Filled.SkipNext
    SettingsCategory.LIVE_TV -> Icons.Filled.LiveTv
    SettingsCategory.VISUALIZER -> Icons.Filled.GraphicEq
    SettingsCategory.PHOTOS -> Icons.Filled.Photo
    SettingsCategory.GAMES -> Icons.Filled.SportsEsports
    SettingsCategory.NOTIFICATIONS -> Icons.Filled.Notifications
    SettingsCategory.TRANSFER -> Icons.Filled.SyncAlt
    SettingsCategory.BACKUP -> Icons.Filled.Backup
    SettingsCategory.STORAGE -> Icons.Filled.Storage
    SettingsCategory.DIAGNOSTICS -> Icons.Filled.BugReport
    SettingsCategory.KEY_BINDINGS -> Icons.Filled.Keyboard
    SettingsCategory.CONTROLLER -> Icons.Filled.SettingsRemote
    SettingsCategory.GAME_CONTROLS -> Icons.Filled.Gamepad
    SettingsCategory.ADVANCED -> Icons.Filled.Build
    SettingsCategory.ABOUT -> Icons.Filled.Info
    SettingsCategory.MODULES -> Icons.Filled.Extension
    SettingsCategory.ACCOUNTS -> Icons.Filled.Key
    // Sources carry their own logo where one is shown; this is the mark of the kind.
    else -> Icons.Filled.Dns
}

/** The settings menu's page change; the app menu's own duration. */
private const val SettingsMenuPageMs = 260

/** Pages this build and device offer at all, before area, level and search narrow them. */
internal fun settingsPageAvailable(category: SettingsCategory, handheld: Boolean): Boolean = when {
    // Empty ADVANCED pointer page is hidden; deep-links go to Spotify (fromKey + openPage).
    category == SettingsCategory.ADVANCED || !handheld && category == SettingsCategory.TRANSFER -> false
    // A merged page is a section of its host page (settingsMergedPages); the host is listed.
    category.mergedInto() != null -> false
    // The UPnP receiver only runs on TVs; phones are senders.
    category == SettingsCategory.RECEIVER && handheld -> false
    // Optional engines (bundled or installed as modules): without a usable engine no page at all.
    category == SettingsCategory.TELEGRAM && !com.ambient.tv.modules.SystemModuleAvailability.monogramOffered -> false
    category == SettingsCategory.MOONLIGHT && !com.ambient.tv.moonlight.MoonlightFeature.setupAvailable -> false
    category == SettingsCategory.SPOTIFY && !com.ambient.tv.modules.SystemModuleAvailability.spotifyOffered -> false
    category == SettingsCategory.YOUTUBE && !com.ambient.tv.modules.SystemModuleAvailability.smartTubeOffered -> false
    // A build without any module contract has no system libraries to manage.
    category == SettingsCategory.MODULES && com.ambient.tv.modules.SystemModuleHost.supported.isEmpty() -> false
    // RomM plays through LibretroDroid; "Add system" offers its install instead.
    category == SettingsCategory.ROMM && !com.ambient.tv.modules.SystemModuleAvailability.libretroOffered -> false
    // Local games: without LibretroDroid the page only offers its install, and not at all when
    // this build cannot take it.
    category == SettingsCategory.GAMES && !com.ambient.tv.modules.SystemModuleAvailability.libretroOffered &&
        !com.ambient.tv.modules.SystemModuleRequirements.installable(com.ambient.tv.modules.SystemModule.LIBRETRODROID) -> false
    else -> true
}

private fun areaIcon(area: SettingsArea): ImageVector = when (area) {
    SettingsArea.OVERVIEW -> Icons.Filled.Dashboard
    SettingsArea.START -> Icons.Filled.Palette
    SettingsArea.HOME -> Icons.Filled.Home
    SettingsArea.SYSTEMS -> Icons.Filled.Storage
    SettingsArea.AV -> Icons.Filled.Tv
    SettingsArea.PLAYBACK -> Icons.Filled.PlayArrow
    SettingsArea.CONTROLS -> Icons.Filled.SportsEsports
    SettingsArea.NETWORK -> Icons.Filled.Router
    SettingsArea.APP -> Icons.Filled.Settings
}

/**
 * A media source is listed on its area once it can serve data. Everything else, including
 * Live TV and WireGuard, stays on its area. The logo catalog offers the sources that are not listed.
 */
internal fun systemListed(category: SettingsCategory, state: SettingsUiState): Boolean =
    category == SettingsCategory.WIREGUARD ||
        category == SettingsCategory.NOTIFICATIONS || sourceConfigured(category, state)

internal fun settingsSystem(category: SettingsCategory): com.ambient.tv.ui.common.MediaSystem? = when (category) {
    SettingsCategory.PLEX -> com.ambient.tv.ui.common.MediaSystem.PLEX
    SettingsCategory.JELLYFIN -> com.ambient.tv.ui.common.MediaSystem.JELLYFIN
    SettingsCategory.EMBY -> com.ambient.tv.ui.common.MediaSystem.EMBY
    SettingsCategory.TVHEADEND -> com.ambient.tv.ui.common.MediaSystem.TVHEADEND
    SettingsCategory.IPTV -> com.ambient.tv.ui.common.MediaSystem.IPTV
    SettingsCategory.YOUTUBE -> com.ambient.tv.ui.common.MediaSystem.YOUTUBE
    SettingsCategory.TELEGRAM -> com.ambient.tv.ui.common.MediaSystem.TELEGRAM
    SettingsCategory.X -> com.ambient.tv.ui.common.MediaSystem.X
    SettingsCategory.TRAILERS -> com.ambient.tv.ui.common.MediaSystem.TRAILERS
    SettingsCategory.SPOTIFY -> com.ambient.tv.ui.common.MediaSystem.SPOTIFY
    SettingsCategory.RADIO -> com.ambient.tv.ui.common.MediaSystem.RADIO
    SettingsCategory.DLNA -> com.ambient.tv.ui.common.MediaSystem.DLNA
    SettingsCategory.ROMM -> com.ambient.tv.ui.common.MediaSystem.ROMM
    SettingsCategory.MOONLIGHT -> com.ambient.tv.ui.common.MediaSystem.MOONLIGHT
    SettingsCategory.FILES -> com.ambient.tv.ui.common.MediaSystem.FILES
    SettingsCategory.MY_MEDIA -> com.ambient.tv.ui.common.MediaSystem.MY_MEDIA
    else -> null
}

/** A system page is titled with the name the user gave that system. */
@Composable
internal fun settingsCategoryTitle(category: SettingsCategory): String =
    if (category == SettingsCategory.COMPANION) stringResource(
        if (LocalHandheldUi.current) R.string.companion_connect_tv else R.string.companion_pair_phone,
    ) else settingsSystem(category)?.customName ?: stringResource(category.titleRes)

internal fun SettingsCategory.isMediaSource(): Boolean = settingsSystem(this) != null

/** A source area hides systems that are not set up yet. Live TV and every other page stay listed. */
internal fun showsInAreaIndex(category: SettingsCategory, area: SettingsArea, listed: Boolean): Boolean {
    if (!category.listedIn(area)) return false
    if (!category.isMediaSource()) return true
    // Sources appear only once set up, in the Sources area and in the overview.
    return listed
}

/** Media sources that are enabled and can actually serve data, whichever area lists them. */
internal fun usableConfiguredSystems(state: SettingsUiState): List<SettingsCategory> =
    SettingsCategory.entries.filter { it.isMediaSource() && sourceConfigured(it, state) }

/** The one media source that can serve data, when every other source cannot. */
internal fun singleUsableConfiguredSystem(state: SettingsUiState): SettingsCategory? =
    usableConfiguredSystems(state).singleOrNull()

internal fun sourceConfigured(category: SettingsCategory, state: SettingsUiState): Boolean = when (category) {
    SettingsCategory.PLEX -> state.plexEnabled && state.plexConfigured
    SettingsCategory.JELLYFIN -> state.jellyfinEnabled && state.jellyfinConfigured
    SettingsCategory.EMBY -> state.embyEnabled && state.embyConfigured
    SettingsCategory.TVHEADEND -> state.tvheadendEnabled && state.tvheadendHost.isNotBlank()
    SettingsCategory.YOUTUBE -> state.youtubeEnabled && state.youtubeAvailable
    SettingsCategory.TELEGRAM -> com.ambient.tv.modules.SystemModuleAvailability.monogramOffered && state.telegramEnabled
    SettingsCategory.TRAILERS -> state.trailersConfigured
    SettingsCategory.SPOTIFY -> com.ambient.tv.modules.SystemModuleAvailability.spotifyOffered && state.spotifyEnabled && state.spotifyWebAuthorized
    SettingsCategory.RADIO -> state.radioEnabled
    SettingsCategory.X -> state.xEnabled
    SettingsCategory.FILES -> state.filesEnabled && state.fileSourceCount > 0
    SettingsCategory.DLNA -> state.localSources.dlnaServers > 0
    SettingsCategory.MY_MEDIA -> state.localSources.myMediaLibraries > 0
    SettingsCategory.ROMM -> com.ambient.tv.modules.SystemModuleAvailability.libretroOffered && state.rommEnabled && state.rommConfigured
    // Saved native sources remain listed even while a PC is offline or needs pairing.
    SettingsCategory.MOONLIGHT -> state.moonlightConfigured
    SettingsCategory.IPTV -> state.localSources.iptvSources > 0
    SettingsCategory.WIREGUARD -> state.wireGuardSummary.isNotBlank()
    else -> false
}

/** Home add-row chips: the system is on and can actually return data for that row. */
internal fun homeRowSourceAddable(system: String, contentKey: String, state: SettingsUiState): Boolean {
    if (!homeSystemReady(
            system,
            trailersReady = state.trailersConfigured,
            plexReady = sourceConfigured(SettingsCategory.PLEX, state),
            jellyfinReady = sourceConfigured(SettingsCategory.JELLYFIN, state),
            tvheadendReady = sourceConfigured(SettingsCategory.TVHEADEND, state),
            embyReady = sourceConfigured(SettingsCategory.EMBY, state),
            // Not gated on being signed in: which feeds need an account is decided per feed by
            // youtubeSupportedFeedKeys below, and Shorts/Music/News/Gaming/Live/Kids work
            // without one.
            youtubeReady = sourceConfigured(SettingsCategory.YOUTUBE, state) && state.youtubeAvailable,
            spotifyReady = sourceConfigured(SettingsCategory.SPOTIFY, state),
            radioReady = sourceConfigured(SettingsCategory.RADIO, state),
            gamesReady = true,
            rommReady = sourceConfigured(SettingsCategory.ROMM, state),
            moonlightReady = sourceConfigured(SettingsCategory.MOONLIGHT, state),
            telegramReady = sourceConfigured(SettingsCategory.TELEGRAM, state),
            xReady = sourceConfigured(SettingsCategory.X, state),
            myMediaReady = sourceConfigured(SettingsCategory.MY_MEDIA, state),
            photosReady = sourceConfigured(SettingsCategory.PLEX, state) ||
                sourceConfigured(SettingsCategory.JELLYFIN, state) || sourceConfigured(SettingsCategory.EMBY, state),
        )
    ) return false
    return system != HomeRowDefinition.SYSTEM_YOUTUBE || contentKey in state.youtubeSupportedFeedKeys
}

/** True when a Home row of this type is already in the editor list (enabled or disabled). */
internal fun homeRowAlreadyPresent(system: String, contentKey: String, state: SettingsUiState): Boolean =
    state.homeRows.any { it.system == system && it.contentKey == contentKey }

/** Connectivity key of a source whose server connection is tracked live; null for the others. */
internal fun sourceServiceKey(category: SettingsCategory): String? = when (category) {
    SettingsCategory.PLEX -> "plex"
    SettingsCategory.JELLYFIN -> "jellyfin"
    SettingsCategory.EMBY -> "emby"
    SettingsCategory.TVHEADEND -> "tvheadend"
    SettingsCategory.ROMM -> "romm"
    else -> null
}

@Composable
internal fun settingsPageSummary(category: SettingsCategory, state: SettingsUiState): String? {
    if (category == SettingsCategory.NOTIFICATIONS) return null
    if (category == SettingsCategory.DLNA) return null
    if (category == SettingsCategory.MY_MEDIA) return if (state.localSources.myMediaLibraries > 0)
        pluralStringResource(R.plurals.my_media_library_count, state.localSources.myMediaLibraries, state.localSources.myMediaLibraries)
        else stringResource(R.string.settings_source_not_configured)
    if (category == SettingsCategory.TRAILERS) return stringResource(if (state.trailersConfigured) R.string.trailers_connected else R.string.trailers_setup_hint)
    if (category == SettingsCategory.WIREGUARD) {
        return state.wireGuardSummary.ifBlank { null }
    }
    if (category.isMediaSource()) {
        val enabled = when (category) {
            SettingsCategory.PLEX -> state.plexEnabled
            SettingsCategory.JELLYFIN -> state.jellyfinEnabled
            SettingsCategory.EMBY -> state.embyEnabled
            SettingsCategory.TVHEADEND -> state.tvheadendEnabled
            SettingsCategory.YOUTUBE -> state.youtubeEnabled && state.youtubeAvailable
            SettingsCategory.TELEGRAM -> state.telegramEnabled
            SettingsCategory.SPOTIFY -> state.spotifyEnabled
            SettingsCategory.RADIO -> state.radioEnabled
            SettingsCategory.X -> state.xEnabled
            SettingsCategory.ROMM -> state.rommEnabled
            SettingsCategory.DLNA -> true
            SettingsCategory.FILES -> state.filesEnabled
            else -> false
        }
        val signedIn = when (category) {
            SettingsCategory.PLEX -> state.plexSignedIn
            SettingsCategory.JELLYFIN -> state.jellyfinConfigured
            SettingsCategory.EMBY -> state.embyConfigured
            SettingsCategory.YOUTUBE -> state.youtubeSignedIn
            SettingsCategory.SPOTIFY -> state.spotifyWebAuthorized
            SettingsCategory.ROMM -> state.rommConfigured
            SettingsCategory.X -> state.xSignedIn
            else -> false
        }
        return stringResource(when {
            !enabled -> R.string.settings_source_disabled
            signedIn -> R.string.settings_source_signed_in
            category == SettingsCategory.YOUTUBE && !state.youtubeAuthKnown -> R.string.settings_source_check
            category == SettingsCategory.YOUTUBE -> R.string.settings_source_guest
            sourceConfigured(category, state) -> R.string.settings_source_configured
            else -> R.string.settings_source_not_configured
        })
    }
    return when (category) {
        SettingsCategory.PLAYBACK -> state.playbackBackendKey.uppercase()
        SettingsCategory.BACKGROUND -> null
        SettingsCategory.LIBRARY -> "${state.libraryGridColumns} × ${state.libraryListRows}"
        SettingsCategory.SEEK -> com.ambient.tv.ui.common.seekPlaybackSettingsSummary(state.seekPlayback)
        SettingsCategory.AUDIO -> when (state.audioSettings.selectedProfile) { "auto" -> stringResource(R.string.audio_profile_auto); "avr" -> stringResource(R.string.audio_profile_hdmi); "headphones" -> stringResource(R.string.audio_headphones); else -> "TV" }
        else -> null
    }
}

@Composable
internal fun SettingsHubRow(title: String, subtitle: String?, selected: Boolean, icon: ImageVector?, modifier: Modifier = Modifier,
    // A longer label is clipped while its column widens instead of briefly wrapping to two lines.
    singleLine: Boolean = false,
    /** A mark at the row's end, such as the caret of a row that enters a submenu. */
    trailing: ImageVector? = null, onClick: () -> Unit) {
    val uiSounds = LocalUiSoundPlayer.current
    val activate = com.ambient.tv.ui.sound.rememberUiSoundAction(onClick = onClick)
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(10.dp)
    Surface(onClick = activate, colors = transparentSurfaceColors(), scale = noSurfaceScale(), shape = ClickableSurfaceDefaults.shape(shape),
        modifier = modifier.fillMaxWidth().activateOnTvKey(onClick = activate).onFocusChanged { focused = it.isFocused; if (it.isFocused) uiSounds?.playFocus() }) {
        Row(Modifier.fillMaxWidth()
            .animatedFocusSurface(
                focused = focused, shape = shape,
                focusedBackground = MaterialTheme.colorScheme.primary.copy(alpha = 0.17f),
                // Chosen: a tint without a ring. The ring is the focus.
                unfocusedBackground = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f) else Color.Transparent,
                focusedBorder = MaterialTheme.colorScheme.primary,
                unfocusedBorder = Color.Transparent,
                borderWidth = 2.dp,
                focusBorderMaterial = true,
                selected = selected,
            )
            .padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) Icon(icon, null, modifier = Modifier.size(22.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall, softWrap = !singleLine, maxLines = if (singleLine) 1 else Int.MAX_VALUE, overflow = TextOverflow.Clip)
                subtitle?.takeIf { focused || LocalHandheldUi.current }?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            if (trailing != null) Icon(trailing, null, modifier = Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Queries the focused descendant's bounds on demand (replaces the deprecated onFocusedBoundsChanged). */
private class FocusedRectProbe {
    private var node: FocusTargetModifierNode? = null
    val modifier: Modifier = FocusedRectElement(this)
    fun rect(): androidx.compose.ui.geometry.Rect? = node?.takeIf { it.node.isAttached }?.getFocusedRect()

    private class FocusedRectElement(val probe: FocusedRectProbe) : ModifierNodeElement<FocusedRectNode>() {
        override fun create() = FocusedRectNode(probe)
        override fun update(node: FocusedRectNode) { node.probe = probe }
        override fun equals(other: Any?) = other is FocusedRectElement && other.probe === probe
        override fun hashCode() = System.identityHashCode(probe)
    }

    private class FocusedRectNode(var probe: FocusedRectProbe) : DelegatingNode() {
        val target = delegate(FocusTargetModifierNode(focusability = Focusability.Never))
        override fun onAttach() { probe.node = target }
        override fun onDetach() { if (probe.node === target) probe.node = null }
    }
}

/** The catalog's groups in display order; a system missing in this build is skipped. */
internal fun addSystemGroups(): List<Pair<Int, List<com.ambient.tv.ui.common.MediaSystem>>> {
    val offered = com.ambient.tv.ui.common.MediaSystem.addCatalog
    fun of(vararg keys: com.ambient.tv.ui.common.MediaSystem) = keys.filter { it in offered }
    val groups = listOf(
        R.string.settings_add_group_media_servers to of(com.ambient.tv.ui.common.MediaSystem.PLEX,
            com.ambient.tv.ui.common.MediaSystem.JELLYFIN, com.ambient.tv.ui.common.MediaSystem.EMBY, com.ambient.tv.ui.common.MediaSystem.DLNA),
        R.string.settings_add_group_tv to of(com.ambient.tv.ui.common.MediaSystem.TVHEADEND, com.ambient.tv.ui.common.MediaSystem.IPTV),
        R.string.settings_add_group_streaming to of(com.ambient.tv.ui.common.MediaSystem.YOUTUBE, com.ambient.tv.ui.common.MediaSystem.TELEGRAM,
            com.ambient.tv.ui.common.MediaSystem.X,
            com.ambient.tv.ui.common.MediaSystem.SPOTIFY, com.ambient.tv.ui.common.MediaSystem.RADIO, com.ambient.tv.ui.common.MediaSystem.TRAILERS),
        R.string.settings_add_group_games_files to of(com.ambient.tv.ui.common.MediaSystem.ROMM, com.ambient.tv.ui.common.MediaSystem.MOONLIGHT,
            com.ambient.tv.ui.common.MediaSystem.MY_MEDIA, com.ambient.tv.ui.common.MediaSystem.FILES),
    )
    // Anything offered but not grouped above still appears, at the end of the last group.
    val grouped = groups.flatMap { it.second }.toSet()
    val rest = offered.filter { it !in grouped }
    return if (rest.isEmpty()) groups else groups.dropLast(1) + (groups.last().first to groups.last().second + rest)
}

/** A page counts as changed only for writes after this long; opening a page may restore its own state. */
private const val RECENT_PAGE_SETTLE_MS = 800L

/** Overview shortcuts ("Frequently used"), followed by "Add system". */
internal val settingsFrequentPages = listOf(
    SettingsCategory.SUBTITLES, SettingsCategory.AUDIO, SettingsCategory.APPEARANCE, SettingsCategory.SCREENSAVER,
    SettingsCategory.WAKE, SettingsCategory.BACKUP,
)

/** Named groups inside a long area, in display order. */
internal enum class SettingsPageGroup(val titleRes: Int) {
    NETWORK(R.string.settings_group_network),
    DATA(R.string.settings_group_data),
    APP(R.string.settings_group_app),
}

/** The group a page of the System area belongs to; null for areas shown as one block. */
internal fun settingsPageGroup(category: SettingsCategory): SettingsPageGroup? = when (category) {
    SettingsCategory.COMPANION, SettingsCategory.RECEIVER, SettingsCategory.WIREGUARD, SettingsCategory.WAKE -> SettingsPageGroup.NETWORK
    SettingsCategory.TRANSFER, SettingsCategory.BACKUP, SettingsCategory.STORAGE -> SettingsPageGroup.DATA
    SettingsCategory.NOTIFICATIONS, SettingsCategory.DIAGNOSTICS, SettingsCategory.ADVANCED, SettingsCategory.ABOUT -> SettingsPageGroup.APP
    else -> null
}

/** Pages a state tile of the overview opens; the sources tile opens the source list instead. */
internal val settingsOverviewTilePages = listOf(SettingsCategory.COMPANION, SettingsCategory.STORAGE, SettingsCategory.ABOUT,
    SettingsCategory.ACCOUNTS)

/** One state tile of the overview. [page] is null for the sources tile, which opens the source list. */
internal data class SettingsOverviewStatus(val label: String, val value: String, val note: String?,
    val tone: com.ambient.tv.ui.common.StatusTone?, val page: SettingsCategory?)

/** Sources, network, storage and app, each with its present state in words. */
@Composable
private fun settingsOverviewStatus(state: SettingsUiState,
    connectivity: com.ambient.tv.connectivity.ConnectivityOverview,
    accountServices: List<AccountServiceStatus>): List<SettingsOverviewStatus> {
    val context = androidx.compose.ui.platform.LocalContext.current
    val sources = SettingsCategory.entries.filter { it.isMediaSource() && sourceConfigured(it, state) }
    val tracked = sources.mapNotNull { category -> sourceServiceKey(category)?.let(connectivity::servicePhase)?.let { category to it } }
    val down = tracked.filter { it.second == com.ambient.tv.connectivity.ServerPhase.OFFLINE || it.second == com.ambient.tv.connectivity.ServerPhase.PROBLEM }
    val sourcesTile = SettingsOverviewStatus(
        label = stringResource(SettingsArea.SYSTEMS.titleRes),
        value = stringResource(R.string.settings_area_summary_sources, sources.size),
        note = when {
            down.isNotEmpty() -> stringResource(R.string.settings_area_summary_offline, down.map { settingsCategoryTitle(it.first) }.joinToString(", "))
            tracked.isNotEmpty() -> stringResource(R.string.settings_overview_sources_reachable)
            sources.isEmpty() -> stringResource(R.string.settings_add_system)
            // Nothing to track (streaming services only): name what is set up.
            else -> sources.map { settingsCategoryTitle(it) }.joinToString(", ")
        },
        tone = when {
            down.isNotEmpty() -> com.ambient.tv.ui.common.StatusTone.ERROR
            tracked.isNotEmpty() -> com.ambient.tv.ui.common.StatusTone.OK
            else -> null
        },
        page = null,
    )
    val transport = stringResource(when (connectivity.network.transport) {
        com.ambient.tv.connectivity.NetworkTransport.ETHERNET -> R.string.network_transport_ethernet
        com.ambient.tv.connectivity.NetworkTransport.WIFI -> R.string.network_transport_wifi
        com.ambient.tv.connectivity.NetworkTransport.CELLULAR -> R.string.network_transport_cellular
        com.ambient.tv.connectivity.NetworkTransport.OTHER -> R.string.network_transport_other
        com.ambient.tv.connectivity.NetworkTransport.NONE -> R.string.network_transport_none
    })
    val vpn = connectivity.vpn
    val offline = connectivity.network.transport == com.ambient.tv.connectivity.NetworkTransport.NONE
    val networkTile = SettingsOverviewStatus(
        label = stringResource(R.string.settings_overview_tile_network),
        value = if (vpn.phase == com.ambient.tv.connectivity.VpnPhase.UP) stringResource(R.string.settings_overview_vpn_on, transport) else transport,
        note = when {
            offline -> null
            vpn.used || vpn.phase == com.ambient.tv.connectivity.VpnPhase.UP || vpn.phase == com.ambient.tv.connectivity.VpnPhase.CONNECTING ->
                stringResource(R.string.settings_overview_wireguard, stringResource(when (vpn.phase) {
                    com.ambient.tv.connectivity.VpnPhase.UP -> R.string.network_vpn_up
                    com.ambient.tv.connectivity.VpnPhase.CONNECTING -> R.string.network_vpn_connecting
                    com.ambient.tv.connectivity.VpnPhase.FAILED -> R.string.network_vpn_failed
                    com.ambient.tv.connectivity.VpnPhase.NOT_SET_UP -> R.string.network_vpn_not_set_up
                    com.ambient.tv.connectivity.VpnPhase.OFF -> R.string.network_vpn_off
                }))
            connectivity.network.internet -> stringResource(R.string.network_internet_ok)
            else -> stringResource(R.string.network_internet_missing)
        },
        tone = when {
            offline -> com.ambient.tv.ui.common.StatusTone.ERROR
            vpn.used && (vpn.phase == com.ambient.tv.connectivity.VpnPhase.FAILED || vpn.phase == com.ambient.tv.connectivity.VpnPhase.NOT_SET_UP) ->
                com.ambient.tv.ui.common.StatusTone.ERROR
            vpn.phase == com.ambient.tv.connectivity.VpnPhase.CONNECTING -> com.ambient.tv.ui.common.StatusTone.INFO
            vpn.phase == com.ambient.tv.connectivity.VpnPhase.UP || connectivity.network.internet -> com.ambient.tv.ui.common.StatusTone.OK
            else -> com.ambient.tv.ui.common.StatusTone.WARNING
        },
        page = SettingsCategory.COMPANION,
    )
    // Free space of the drive the rebuildable data lives on.
    val location = remember {
        runCatching {
            val all = com.ambient.tv.data.local.AppStorage.locations(context)
            all.firstOrNull { it.id == com.ambient.tv.data.local.AppStorage.activeLocation } ?: all.firstOrNull()
        }.getOrNull()
    }
    val storageTile = SettingsOverviewStatus(
        label = stringResource(R.string.settings_overview_tile_storage),
        value = location?.let { stringResource(R.string.settings_overview_storage_free, android.text.format.Formatter.formatShortFileSize(context, it.freeBytes)) }
            ?: stringResource(SettingsCategory.STORAGE.titleRes),
        note = location?.let { if (it.internal) stringResource(R.string.settings_overview_storage_internal) else it.label.ifBlank { stringResource(R.string.settings_storage_drive_generic) } },
        tone = null,
        page = SettingsCategory.STORAGE,
    )
    val update by androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel<com.ambient.tv.update.UpdateViewModel>().updater.state.collectAsState()
    val offer = update.offer
    val appTile = SettingsOverviewStatus(
        label = stringResource(R.string.settings_overview_tile_app),
        value = if (offer != null) stringResource(R.string.settings_overview_update_ready) else com.ambient.tv.BuildConfig.VERSION_NAME,
        note = when {
            offer != null -> offer.manifest.versionName
            update.checking -> stringResource(R.string.update_checking)
            update.checked -> stringResource(R.string.update_current)
            else -> stringResource(SettingsCategory.ABOUT.titleRes)
        },
        tone = when {
            offer != null -> com.ambient.tv.ui.common.StatusTone.WARNING
            update.checked -> com.ambient.tv.ui.common.StatusTone.OK
            else -> null
        },
        page = SettingsCategory.ABOUT,
    )
    // Accounts & keys: how many are in use, and which source lost its sign-in.
    val handheld = LocalHandheldUi.current
    val accounts = accountsSummary(offeredAccountSources(handheld), accountServices, state)
    val accountsTile = SettingsOverviewStatus(
        label = stringResource(SettingsCategory.ACCOUNTS.titleRes),
        value = stringResource(R.string.accounts_summary_in_use, accounts.inUse),
        note = if (accounts.needsSignIn.isNotEmpty()) stringResource(R.string.accounts_summary_sign_in,
            accounts.needsSignIn.map { settingsCategoryTitle(it) }.joinToString(", ")) else null,
        tone = if (accounts.needsSignIn.isNotEmpty()) com.ambient.tv.ui.common.StatusTone.WARNING else null,
        page = SettingsCategory.ACCOUNTS,
    )
    return listOf(sourcesTile, networkTile, storageTile, appTile, accountsTile)
}

/** Colour of a source's live state on its overview tile. */
internal fun overviewPhaseTone(phase: com.ambient.tv.connectivity.ServerPhase): com.ambient.tv.ui.common.StatusTone = when (phase) {
    com.ambient.tv.connectivity.ServerPhase.READY -> com.ambient.tv.ui.common.StatusTone.OK
    com.ambient.tv.connectivity.ServerPhase.OFFLINE, com.ambient.tv.connectivity.ServerPhase.PROBLEM -> com.ambient.tv.ui.common.StatusTone.ERROR
    com.ambient.tv.connectivity.ServerPhase.HOME_ONLY, com.ambient.tv.connectivity.ServerPhase.WAITING_VPN -> com.ambient.tv.ui.common.StatusTone.WARNING
    else -> com.ambient.tv.ui.common.StatusTone.INFO
}

/**
 * One line per area for the phone's list of areas: the first states of its pages, for sources how
 * many are set up and which are offline.
 */
@Composable
private fun settingsAreaSummary(area: SettingsArea, state: SettingsUiState,
    connectivity: com.ambient.tv.connectivity.ConnectivityOverview): String? {
    if (area.groupsMediaSources() || area == SettingsArea.OVERVIEW) {
        val sources = SettingsCategory.entries.filter { it.isMediaSource() && sourceConfigured(it, state) }
        val offline = sources.filter { category ->
            sourceServiceKey(category)?.let(connectivity::servicePhase) == com.ambient.tv.connectivity.ServerPhase.OFFLINE
        }.map { stringResource(it.titleRes) }
        return listOfNotNull(
            stringResource(R.string.settings_area_summary_sources, sources.size),
            offline.takeIf { it.isNotEmpty() }?.let { stringResource(R.string.settings_area_summary_offline, it.joinToString(", ")) },
        ).joinToString(" · ")
    }
    val pages = SettingsCategory.entries.filter { it.area == area && it.mergedInto() == null }
    // The first states of its pages; an area without any names what it holds.
    return pages.mapNotNull { settingsPageSummary(it, state)?.takeIf(String::isNotBlank) }.take(2).joinToString(" · ")
        .ifBlank { pages.filter { it != SettingsCategory.ADVANCED && it != SettingsCategory.TRANSFER }.take(3).map { stringResource(it.titleRes) }.joinToString(" · ") }
        .ifBlank { null }
}

/** Sources whose page head carries a reconnect action (see the source head in [SettingsHub]). */
private val SOURCE_HEAD_RECONNECT = setOf(
    SettingsCategory.PLEX, SettingsCategory.JELLYFIN, SettingsCategory.EMBY, SettingsCategory.TVHEADEND,
)
