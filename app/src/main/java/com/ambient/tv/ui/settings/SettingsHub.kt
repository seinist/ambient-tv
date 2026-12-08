package com.ambient.tv.ui.settings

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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.tv.material3.*
import com.ambient.tv.R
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
        // Group settings actions separately: their 8dp internal spacing must not
        // add another gap in front of the clock compared with PageHeader.
        Row(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.Top,
            content = content,
        )
        com.ambient.tv.notifications.NetworkStatusIcon(clockShown = clockVisible)
        if (clockVisible) {
            Spacer(Modifier.width(HeaderActionClockGapTv))
            HeaderClock(Modifier.align(Alignment.Top).testTag("settings-header-clock"), leadingPadding = 0.dp)
            com.ambient.tv.notifications.NetworkStatusIcon(Modifier.align(Alignment.Top).padding(start = 8.dp),
                slot = com.ambient.tv.data.local.ClockSettings.NETWORK_ICON_AFTER)
        }
    }
}

/** One title hierarchy for every TV Settings view; only the location path changes. */
@Composable
internal fun SettingsHeaderLabel(
    settingsTitle: String,
    areaTitle: String,
    pageTitle: String? = null,
    addSystemTitle: String? = null,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(com.ambient.tv.ui.theme.LocalUiTokens.current.compactGap),
    ) {
        SettingsPageTitle(settingsTitle)
        Text(
            listOfNotNull(areaTitle, pageTitle, addSystemTitle).joinToString(" › "),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Owns navigation only. Drafts and all source actions remain in SettingsViewModel. */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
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
    val handheld = LocalHandheldUi.current
    val sideIndex = settingsUsesSideIndex(isTabletUi(), LocalConfiguration.current.screenWidthDp)
    val initialPage = remember(initialCategoryKey, handheld) {
        settingsShortcutCategory(initialCategoryKey)?.let {
            if (!handheld && it == SettingsCategory.TRANSFER) SettingsCategory.COMPANION else it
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
    val shownAreas = settingsAreasFor(settingsLevel).let { areas -> SettingsArea.entries.filter { it in areas || it == area } }
    val pageFocus = remember { SettingsCategory.entries.associateWith { FocusRequester() } }
    val addRowFocus = remember { FocusRequester() }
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
        if (showAreaTabs) areaTabsState.animateScrollToItem(area.ordinal)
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
    fun dismissExitDialog() {
        pendingExit = null
        // Keep editing returns to the control that triggered the exit, not to the Back chip.
        // The page panel's focusRestorer brings back its own last row.
        val target = when {
            lastRegionFocus != null -> lastRegionFocus
            areaMenu -> areaFocus.getValue(area)
            else -> searchButtonFocus
        }
        scope.launch { withFrameNanos { }; runBestEffort { target?.requestFocus() } }
    }
    var searchLandingQuery by rememberSaveable(initialCategoryKey) {
        mutableStateOf(settingsShortcutWakeTarget(initialCategoryKey) ?: settingsShortcutGamesTarget(initialCategoryKey))
    }
    var shortcutItemKey by rememberSaveable(initialCategoryKey) {
        mutableStateOf(settingsShortcutItemKey(initialCategoryKey))
    }
    fun openPage(target: SettingsCategory, fromLink: Boolean = false, fromOverview: Boolean = false) {
        nestedBack.onBack = null
        val resolved = when {
            target == SettingsCategory.ADVANCED -> SettingsCategory.SPOTIFY
            !handheld && target == SettingsCategory.TRANSFER -> SettingsCategory.COMPANION
            else -> target
        }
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
    }
    fun openAddCatalog() {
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
        directEntry = false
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
    LaunchedEffect(page) { viewModel.onPageOpened(page) }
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
        if (category == SettingsCategory.ADVANCED || !handheld && category == SettingsCategory.TRANSFER) return@filter false
        // The UPnP receiver only runs on TVs; phones are senders.
        if (category == SettingsCategory.RECEIVER && handheld) return@filter false
        // Monogram needs the optional native core; normal builds show no Telegram page at all.
        if (category == SettingsCategory.TELEGRAM && !com.ambient.tv.BuildConfig.MONOGRAM_NATIVE) return@filter false
        if (category == SettingsCategory.MOONLIGHT && !com.ambient.tv.BuildConfig.MOONLIGHT_EXPERIMENTAL) return@filter false
        if (category == SettingsCategory.SPOTIFY && !com.ambient.tv.BuildConfig.SPOTIFY_ENABLED) return@filter false
        // A renamed system is still found under its provider name.
        val haystack = buildString {
            append(title); append(' '); append(hint); append(' ')
            append(stringResource(category.titleRes)); append(' '); append(category.name)
            if (category == SettingsCategory.APPEARANCE) {
                append(' '); append(stringResource(R.string.settings_ui_hdr)); append(" hdr sdr")
                if (!handheld) {
                    append(' '); append(stringResource(R.string.settings_ui_render_resolution))
                    append(" ui render resolution auflösung aufloesung 1080p")
                }
            }
            if (category == SettingsCategory.CLOCK) {
                append(' '); append(stringResource(R.string.settings_network_icon))
                append(" netzwerk network wlan wifi symbol icon vpn")
            }
            if (category == SettingsCategory.IMAGE) {
                if (showSdrToHdr) {
                    append(' '); append(stringResource(R.string.settings_sdr_to_hdr))
                    append(" sdr to hdr sdr video zu hdr sdr->hdr sdr→hdr conversion konvertierung mpv vulkan")
                }
            }
            if (category == SettingsCategory.PLAYBACK) {
                append(" performance leistung prüfen test frame drop bildaussetzer prüfdauer duration version display auflösung resolution")
                append(' '); append(stringResource(R.string.settings_frame_drop_duration))
                append(' '); append(stringResource(R.string.player_back_title))
                append(' '); append(stringResource(R.string.player_back_hint))
                append(" zurück zurueck back minimieren minimize weiterspielen hintergrund background")
            }
            if (category == SettingsCategory.LIVE_TV) append(" timeshift aufnahme recording erinnerung reminder vorlauf umschalten buffer puffer")
            if (category == SettingsCategory.CLOCK) append(" uhr uhrzeit zeit datum clock time date 24h 12h am pm sekunden seconds endzeit end time")
            if (category == SettingsCategory.WEATHER) append(" wetter weather radar satellit satellite regen rain vorhersage forecast temperatur temperature menü menu kopfzeile header bildschirmschoner screensaver open meteo dwd rainviewer nasa eumetsat")
            if (category == SettingsCategory.BACKGROUND) append(" lichtstimmung lichtschein hintergrundbilder hintergrundvideo artwork backdrop hero intensity stärke ausbreitung")
            if (category == SettingsCategory.NAV_SOUNDS) {
                append(" menütöne menutoene navigationssounds navigation sounds sound-editor sound editor hall reverb echo")
                append(' '); append(stringResource(R.string.nav_editor_title))
            }
            if (category == SettingsCategory.COMPANION) {
                append(" pairing koppeln geräte devices remote fernsteuerung synchronisieren sync accounts konten übertragen transfer netzwerk network wake wol vpn wireguard hintergrund background")
                append(' '); append(stringResource(R.string.companion_connection_settings))
            }
            if (category == SettingsCategory.WAKE) append(" mac wol wake aufwecken server nas smb nfs plex jellyfin emby tvheadend dlna retry wiederholung wiederholen")
            if (category == SettingsCategory.RECEIVER) append(" upnp dlna receiver empfänger handy cast zuspielen")
            if (category == SettingsCategory.SPOTIFY) append(" advanced developer client id entwickler")
            if (category == SettingsCategory.ROMM) append(" romm retro spiele games rom roms server bios firmware spielstände savestates saves")
            if (category == SettingsCategory.GAMES) append(" spiele games libretro emulator bios firmware core cores retro konsole console cache speicher shader bildfilter filterpaket metadaten metadata artwork cover rom spieleordner controller vibration zurueckspulen zurückspulen retroachievements hardcore")
            if (category == SettingsCategory.GAME_CONTROLS) append(" gaming spiele emulator retro libretro core konsolen system spiel controller tastatur keyboard fernbedienung remote input mapping")
            if (category == SettingsCategory.CONTROLLER) append(" player playback video audio osd gamepad controller remote tastatur keyboard belegung media buttons")
            if (category == SettingsCategory.KEY_BINDINGS) {
                append(" ui allgemein menü navigation controller remote tastatur keyboard key binding dpad settings suche maus zeiger mauszeiger mouse pointer cursor touchpad airmouse ausblenden hide timeout")
                append(' '); append(stringResource(R.string.settings_mouse_pointer_hide_after))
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
    val cardColumns = if (handheld) 1 else 2
    // The overview (not a search) shows tiles, then recently changed pages and shortcuts.
    val overviewTiles = area == SettingsArea.OVERVIEW && !search && !addingSystems
    val recentPages by viewModel.recentPages.collectAsState()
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
        val position = visibleEntries.indexOfFirst { it.first == category }
        // The overview shows its pages as tiles, [cardColumns] to a row.
        return if (position < 0) -1 else if (overviewTiles) position / cardColumns else position + listOffset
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

    // Back always moves to a parent level, or exits a direct shortcut to its caller.
    fun goBack() {
        nestedBack.onBack?.let { it(); return }
        if (!parking) {
            if (page == null) {
                // Phone: Back from an area's pages returns to the list of areas.
                if (handheld && !sideIndex && handheldAreaOpen && !search && !addingSystems) handheldAreaOpen = false
                else back()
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
                runBestEffort { areaFocus.getValue(area).requestFocus() }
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
                if (showsAddRow) indexState.scrollToItem(visibleEntries.size + listOffset)
                if (!(showsAddRow && runCatching { addRowFocus.requestFocus() }.getOrDefault(false))) {
                    runBestEffort { areaFocus.getValue(area).requestFocus() }
                }
            }
            lastPage?.listedIn(area) == true -> {
                if (focusLastPage()) return@LaunchedEffect
                runBestEffort { areaFocus.getValue(area).requestFocus() }
            }
            else -> {
                indexState.scrollToItem(0)
                val first = visibleEntries.firstOrNull()?.first
                val focused = first != null && runCatching { pageFocus.getValue(first).requestFocus() }.getOrDefault(false)
                if (!focused && !(showsAddRow && runCatching { addRowFocus.requestFocus() }.getOrDefault(false))) {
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
                    if (!handheld && requestedFocusDirection != FocusDirection.Enter) (lastRegionFocus ?: areaFocus.getValue(area)).requestFocus()
                }
            }
            .focusGroup()
            .padding(start = screenGutter(), end = screenGutter(), bottom = screenGutter(), top = com.ambient.tv.ui.common.pageHeaderTop(screenGutter())),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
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
                androidx.compose.material3.IconButton(onClick = ::openSearch) { Icon(Icons.Default.Search, stringResource(R.string.settings_search)) }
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
        } else {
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
                Icon(Icons.Filled.Settings, null, Modifier.size(32.dp))
                SettingsHeaderLabel(
                    settingsTitle = stringResource(R.string.settings_title),
                    areaTitle = stringResource(area.titleRes),
                    pageTitle = page?.let { settingsCategoryTitle(it) },
                    addSystemTitle = stringResource(R.string.settings_add_system).takeIf { addingSystems },
                    modifier = Modifier.weight(1f),
                )
                if (showBack) TvChip(stringResource(R.string.back),
                    // Left from the leftmost header chip stays put.
                    modifier = Modifier.onPreviewKeyEvent { event -> event.key == Key.DirectionLeft && event.type == KeyEventType.KeyDown },
                    icon = Icons.AutoMirrored.Filled.ArrowBack, iconOnly = true) { goBack() }
                TvChip(stringResource(R.string.action_search), modifier = Modifier.focusRequester(searchButtonFocus).onFocusChanged { if (it.isFocused) lastRegionFocus = searchButtonFocus }
                    .onPreviewKeyEvent { event ->
                        // The parent view's leftmost header action can return to the app menu.
                        if (!showBack && event.key == Key.DirectionLeft && event.type == KeyEventType.KeyDown) {
                            if (event.nativeKeyEvent.repeatCount == 0) onFocusMenu()
                            true
                        } else false
                    },
                    icon = Icons.Filled.Search, iconOnly = true) { openSearch() }
                // Simple / Advanced / Expert: OK steps to the next level. Shown on pages as well,
                // where the level decides which rows are listed (as in Kodi).
                if (!addingSystems) TvChip(
                    stringResource(R.string.settings_level) + ": " + stringResource(settingsLevel.labelRes),
                    icon = Icons.Filled.Tune,
                ) {
                    val levels = com.ambient.tv.ui.common.SettingsLevel.entries
                    com.ambient.tv.ui.common.SettingsLevels.set(levelPreferences, levels[(settingsLevel.ordinal + 1) % levels.size])
                }
                if (area.groupsMediaSources() && page != SettingsCategory.NOTIFICATIONS) {
                    TvChip(stringResource(R.string.notice_history), icon = Icons.Filled.Notifications, iconOnly = true) {
                        openPage(SettingsCategory.NOTIFICATIONS)
                    }
                }

            }
        }
        state.statusMessage?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
        if (pendingExit == null && state.statusMessage == null) operationFeedback?.let {
            OperationFeedbackContent(it, Modifier.fillMaxWidth())
        }
        if (area.groupsMediaSources() || area == SettingsArea.APP) {
            com.ambient.tv.ui.common.LocalNetworkPermissionSetting(onGranted = viewModel::refreshPageAfterPermissionGrant)
        }
        if (showAreaTabs) {
            androidx.compose.foundation.lazy.LazyRow(state = areaTabsState, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(shownAreas) { target -> TvChip(stringResource(target.titleRes), target == area, onClick = { selectArea(target) }) }
            }
        }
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
            if (!handheld) Box(Modifier.fillMaxHeight().width(240.dp)) {
                val areaScroll = rememberScrollState()
                Column(Modifier.fillMaxSize()
                    // Left from the category list always lands on the selected area, not a row at the same height.
                    .focusProperties { onEnter = { if (requestedFocusDirection != FocusDirection.Enter) areaFocus.getValue(area).requestFocus() } }
                    .focusGroup()
                    // Up on the first area wraps to the last (not to Search); a held key stops at the ends.
                    .wrapVerticalScrollFocus(areaScroll, wrapOnRepeat = false)
                    .verticalScroll(areaScroll).background(MaterialTheme.colorScheme.surface.copy(alpha = 0.65f), RoundedCornerShape(14.dp)).padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    shownAreas.forEach { target ->
                        SettingsHubRow(stringResource(target.titleRes), null, target == area, areaIcon(target), singleLine = false,
                            modifier = Modifier.focusRequester(areaFocus.getValue(target))
                                .onFocusChanged {
                                    if (it.isFocused) {
                                        // Up/Down already shows the focused area's pages on the right;
                                        // focus stays in the list (areaMenu) until Right or OK enters them.
                                        if (target != area) selectArea(target)
                                        areaMenu = true
                                        lastRegionFocus = null
                                    }
                                }
                                .onPreviewKeyEvent { event ->
                                // Vertical wrapping (both ends) belongs to the list shell. Right enters
                                // the selected area; a fresh Left returns to the app menu.
                                if (event.key == Key.DirectionRight && event.type == KeyEventType.KeyDown) {
                                    if (event.nativeKeyEvent.repeatCount == 0) uiSounds?.playSelect()
                                    if (area != target) selectArea(target)
                                    scope.launch {
                                        if (lastPage?.listedIn(target) == true && focusLastPage()) return@launch
                                        requestPanelContentFocus()
                                    }
                                    true
                                } else if (event.key == Key.DirectionLeft && event.type == KeyEventType.KeyDown) {
                                    if (event.nativeKeyEvent.repeatCount == 0) onFocusMenu()
                                    true
                                } else false
                            }, onClick = {
                                selectArea(target)
                                scope.launch {
                                    if (lastPage?.listedIn(target) == true && focusLastPage()) return@launch
                                    requestPanelContentFocus()
                                }
                            })
                    }
                }
                // Sits in the column's own 8dp padding, so the rows keep their width.
                if (areaScroll.maxValue > 0) {
                    OverlayScrollbar(areaScroll, Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(top = 14.dp, bottom = 14.dp, end = 1.dp), contentFocus = areaFocus.getValue(area))
                }
            }
            Column(Modifier.weight(1f).fillMaxHeight()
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
                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.32f), RoundedCornerShape(14.dp)).padding(deviceDp(16.dp, 8.dp))) {
                Box(Modifier.focusRequester(parkFocus).focusProperties { canFocus = parking }.focusTarget())
                if (page == null && search) {
                    TvTextField(query, { query = it }, stringResource(R.string.settings_search_hint),
                        modifier = Modifier.fillMaxWidth().focusRequester(searchFocus))
                    Spacer(Modifier.height(12.dp))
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
                                else -> areaFocus.getValue(area).requestFocus()
                            }
                        }
                    }
                    .onKeyEvent { event ->
                        if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                        // Right past the last control of a row reaches the header (Search; settings save on change).
                        if (event.key == Key.DirectionRight) {
                            val moved = if (focusManager.moveFocus(FocusDirection.Right)) {
                                true
                            } else {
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
                            if (!handheld) runBestEffort { areaFocus.getValue(area).requestFocus() }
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
                    LazyColumn(contentPadding = PaddingValues(0.dp).withTvFocusInsets(), modifier = panelModifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(settingsAreasFor(settingsLevel), key = { "area-card-" + it.name }) { target ->
                            SettingsOverviewTile(stringResource(target.titleRes), settingsAreaSummary(target, state, connectivity), null,
                                selected = false, modifier = Modifier.fillMaxWidth()) {
                                selectArea(target)
                                handheldAreaOpen = true
                            }
                        }
                    }
                } else if (current == null) {
                    val indexOverflow = indexState.canScrollForward || indexState.canScrollBackward
                    Box(Modifier.fillMaxSize()) {
                        LazyColumn(state = indexState, contentPadding = PaddingValues(0.dp).withTvFocusInsets(), modifier = panelModifier.wrapFocusDownToTop(indexState).padding(end = if (indexOverflow) 16.dp else 0.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (addingSystems) {
                                if (addableSystems.isEmpty()) {
                                    item(key = "add-systems-empty") { Text(stringResource(R.string.settings_add_system_empty)) }
                                }
                                addableGroups.forEach { (groupTitle, group) ->
                                item(key = "add-group-$groupTitle") { com.ambient.tv.ui.common.SettingsSectionHeader(stringResource(groupTitle)) }
                                items(group.chunked(cardColumns), key = { row -> "add-" + row.joinToString { it.name } }) { row ->
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                        row.forEach { category ->
                                            com.ambient.tv.ui.setup.SetupSystemCard(
                                                settingsSystem(category)!!,
                                                Modifier.weight(1f).focusRequester(pageFocus.getValue(category)),
                                                onFocused = {},
                                                selected = category == lastPage && !panelHasFocus,
                                            ) { openPage(category) }
                                        }
                                        if (row.size == 1 && !handheld) Spacer(Modifier.weight(1f))
                                    }
                                }
                                }
                            } else if (overviewTiles) {
                                items(visibleEntries.chunked(cardColumns), key = { row -> "tiles-" + row.joinToString { it.first.name } }) { row ->
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                        row.forEach { (category, title, hint) ->
                                            val livePhase = sourceServiceKey(category)?.let(connectivity::servicePhase)
                                            val summary = listOfNotNull(settingsPageSummary(category, state),
                                                livePhase?.let { stringResource(it.labelRes()) }).joinToString(" · ").ifBlank { null } ?: hint
                                            SettingsOverviewTile(title, summary, livePhase?.let(::overviewPhaseTone),
                                                selected = category == lastPage && !panelHasFocus,
                                                modifier = Modifier.weight(1f).focusRequester(pageFocus.getValue(category))) { openPage(category) }
                                        }
                                        if (row.size < cardColumns) Spacer(Modifier.weight((cardColumns - row.size).toFloat()))
                                    }
                                }
                                // Pages the user last changed something on.
                                val recent = recentPages.mapNotNull { key -> SettingsCategory.entries.firstOrNull { it.name == key } }
                                    .filter { settingsLevel.shows(it.level) && (!it.isMediaSource() || systemListed(it, state)) }
                                if (recent.isNotEmpty()) {
                                    item(key = "overview-recent-title") { com.ambient.tv.ui.common.SettingsSectionHeader(stringResource(R.string.settings_overview_recent)) }
                                    items(recent, key = { "overview-recent-" + it.name }) { category ->
                                        SettingsHubRow(stringResource(category.titleRes), stringResource(category.area.titleRes), false, Icons.Filled.History,
                                            onClick = { openPage(category, fromOverview = true) })
                                    }
                                }
                                // Shortcuts to the pages most people need while watching.
                                val frequent = settingsFrequentPages.filter { settingsLevel.shows(it.level) }
                                item(key = "overview-frequent-title") { com.ambient.tv.ui.common.SettingsSectionHeader(stringResource(R.string.settings_overview_frequent)) }
                                items((frequent.map { it.name } + "add").chunked(if (handheld) 2 else 3), key = { "overview-frequent-" + it.joinToString() }) { row ->
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        row.forEach { key ->
                                            val category = SettingsCategory.entries.firstOrNull { it.name == key }
                                            com.ambient.tv.ui.common.TvActionButton(
                                                text = stringResource(category?.titleRes ?: R.string.settings_add_system),
                                                onClick = { if (category != null) openPage(category, fromOverview = true) else startAddSystems() },
                                                modifier = Modifier.weight(1f),
                                                fillWidth = true,
                                            )
                                        }
                                        repeat((if (handheld) 2 else 3) - row.size) { Spacer(Modifier.weight(1f)) }
                                    }
                                }
                            } else {
                                if (showsSourceChips) item(key = "source-chips") {
                                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        com.ambient.tv.ui.common.TvActionButton(
                                            text = stringResource(R.string.settings_sources_filter_all, entries.size),
                                            onClick = { sourceFilter = null }, selected = sourceFilter == null,
                                        )
                                        sourceGroups.forEach { (title, group) ->
                                            com.ambient.tv.ui.common.TvActionButton(
                                                text = stringResource(R.string.settings_sources_filter_group, stringResource(title), group.size),
                                                onClick = { sourceFilter = title }, selected = sourceFilter == title,
                                            )
                                        }
                                    }
                                }
                                items(visibleEntries, key = { it.first.name }) { (category, title, hint) ->
                                    // A source names its sign-in state and, where the connection is tracked, its live state.
                                    val livePhase = sourceServiceKey(category)?.let(connectivity::servicePhase)
                                    val summary = listOfNotNull(settingsPageSummary(category, state),
                                        livePhase?.let { stringResource(it.labelRes()) }).joinToString(" · ").ifBlank { null }
                                    // A search hit above the chosen level says so; it still opens.
                                    val hitLevel = if (search) settingsSearchLevel(category, query) else category.level
                                    val levelNote = if (search && !settingsLevel.shows(hitLevel))
                                        stringResource(R.string.settings_level) + ": " + stringResource(hitLevel.labelRes) else null
                                    val subtitle = listOfNotNull(summary, hint, levelNote).map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString("\n").ifBlank { null }
                                    SettingsHubRow(title, subtitle, category == lastPage && !panelHasFocus, Icons.Filled.ChevronRight,
                                        modifier = Modifier.focusRequester(pageFocus.getValue(category)), onClick = { openPage(category) })
                                }
                                if (!search && area == SettingsArea.APP && onRequestAppExit != null) {
                                    item(key = "app-exit") {
                                        SettingsHubRow(
                                            title = stringResource(R.string.settings_exit_app_action),
                                            subtitle = stringResource(R.string.settings_exit_app_hint),
                                            selected = false,
                                            icon = Icons.Filled.PowerSettingsNew,
                                            onClick = onRequestAppExit,
                                        )
                                    }
                                }
                                if (visibleEntries.isEmpty() && !showsAddRow) item { Text(stringResource(R.string.settings_search_empty)) }
                                if (showsAddRow) {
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
                } else {
                    key(current) {
                        states.SaveableStateProvider(current.name) {
                            val listState = rememberLazyListState()
                            val itemIndex = remember(current) { SettingsItemIndex() }
                            val pageSearchLanding = remember(current) { SettingsSearchLanding() }
                            val landingQuery = searchLandingQuery
                            val externalItemKey = shortcutItemKey.takeIf { current == initialPage }
                            CompositionLocalProvider(
                                LocalSettingsNestedBack provides nestedBack,
                                LocalSettingsSearchLanding provides pageSearchLanding.accept(landingQuery),
                                LocalSettingsItemIndex provides itemIndex,
                                com.ambient.tv.ui.common.LocalSettingsPresentation provides com.ambient.tv.ui.common.SettingsPresentation.Page,
                                LocalSettingsWakeFieldFocus provides wakeFieldFocus,
                                // Right from the page scrollbar reaches the header, like the index list.
                                com.ambient.tv.ui.common.LocalScrollListActionFocus provides searchButtonFocus,
                                LocalOpenSettingsPage provides { target, link ->
                                    // Link targets are peer settings pages, never Back destinations.
                                    openPage(target, fromLink = true)
                                    if (target == SettingsCategory.WAKE) searchLandingQuery = link.substringBefore('-')
                                },
                            ) {
                            LaunchedEffect(current, landingQuery) {
                                if (!handheld) settlingPageFocus = true
                                if (current != SettingsCategory.NAV_SOUNDS && current != SettingsCategory.GAMES) withTimeoutOrNull(400) {
                                    snapshotFlow { listState.layoutInfo.totalItemsCount > 0 }.first { it }
                                }
                                // Consume an external stable item anchor once, without restarting page focus.
                                val targetKey = externalItemKey ?: landingQuery?.let {
                                    if (current == SettingsCategory.WAKE) viewModel.wakeTargetKey(state, it)
                                    else settingsSearchTargetKey(current, it)
                                }
                                // A row on another tab of a source page: open that tab first.
                                if (itemIndex.revealTab(targetKey)) repeat(3) { withFrameNanos { } }
                                // A row in a closed section of a playback page: open that section first.
                                if (itemIndex.revealFolded(targetKey)) repeat(3) { withFrameNanos { } }
                                val scrollTo = itemIndex.landingPosition(
                                    targetKey, requested = landingQuery != null || externalItemKey != null,
                                )
                                if (scrollTo != null && scrollTo < listState.layoutInfo.totalItemsCount) {
                                    listState.scrollToItem(scrollTo)
                                }
                                if (handheld) {
                                    if (landingQuery != null) searchLandingQuery = null
                                    if (externalItemKey != null) shortcutItemKey = null
                                    return@LaunchedEffect
                                }
                                // Scroll to this server's host group, then place TV focus on
                                // its MAC row. A lazy item registers the requester on composition.
                                val wakeGroup = targetKey?.takeIf {
                                    current == SettingsCategory.WAKE && it.startsWith("wake-group:")
                                }?.removePrefix("wake-group:")
                                var focusedMac = false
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
                                if (!focusedMac) requestPanelContentFocus()
                                settlingPageFocus = false
                                if (landingQuery != null) searchLandingQuery = null
                                if (externalItemKey != null) shortcutItemKey = null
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
                    selected = true,
                )
                TvActionButton(
                    text = stringResource(R.string.settings_discard),
                    onClick = onDiscard,
                )
            }
        }
    }
}

private fun areaIcon(area: SettingsArea): ImageVector = when (area) {
    SettingsArea.OVERVIEW -> Icons.Filled.Dashboard
    SettingsArea.START -> Icons.Filled.Palette
    SettingsArea.HOME -> Icons.Filled.Home
    SettingsArea.SYSTEMS -> Icons.Filled.Storage
    SettingsArea.PLAYBACK -> Icons.Filled.PlayArrow
    SettingsArea.CONTROLS -> Icons.Filled.SportsEsports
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
    SettingsCategory.TRAILERS -> com.ambient.tv.ui.common.MediaSystem.TRAILERS
    SettingsCategory.SPOTIFY -> com.ambient.tv.ui.common.MediaSystem.SPOTIFY
    SettingsCategory.RADIO -> com.ambient.tv.ui.common.MediaSystem.RADIO
    SettingsCategory.DLNA -> com.ambient.tv.ui.common.MediaSystem.DLNA
    SettingsCategory.ROMM -> com.ambient.tv.ui.common.MediaSystem.ROMM
    SettingsCategory.MOONLIGHT -> com.ambient.tv.ui.common.MediaSystem.MOONLIGHT
    SettingsCategory.FILES -> com.ambient.tv.ui.common.MediaSystem.FILES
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
    SettingsCategory.YOUTUBE -> state.youtubeEnabled
    SettingsCategory.TELEGRAM -> com.ambient.tv.BuildConfig.MONOGRAM_NATIVE && state.telegramEnabled
    SettingsCategory.TRAILERS -> state.trailersConfigured
    SettingsCategory.SPOTIFY -> state.spotifyEnabled && state.spotifyWebAuthorized
    SettingsCategory.RADIO -> state.radioEnabled
    SettingsCategory.FILES -> state.filesEnabled && state.fileSourceCount > 0
    SettingsCategory.DLNA -> state.dlnaServerCount > 0
    SettingsCategory.ROMM -> state.rommEnabled && state.rommConfigured
    // Saved native sources remain listed even while a PC is offline or needs pairing.
    SettingsCategory.MOONLIGHT -> state.moonlightConfigured
    SettingsCategory.IPTV -> state.iptvSourceCount > 0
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
private fun settingsPageSummary(category: SettingsCategory, state: SettingsUiState): String? {
    if (category == SettingsCategory.NOTIFICATIONS) return null
    if (category == SettingsCategory.DLNA) return null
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
            SettingsCategory.YOUTUBE -> state.youtubeEnabled
            SettingsCategory.TELEGRAM -> state.telegramEnabled
            SettingsCategory.SPOTIFY -> state.spotifyEnabled
            SettingsCategory.RADIO -> state.radioEnabled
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
internal fun SettingsHubRow(title: String, subtitle: String?, selected: Boolean, icon: ImageVector, modifier: Modifier = Modifier,
    // A longer label is clipped while its column widens instead of briefly wrapping to two lines.
    singleLine: Boolean = false, onClick: () -> Unit) {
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
                unfocusedBackground = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.07f) else Color.Transparent,
                focusedBorder = MaterialTheme.colorScheme.primary,
                unfocusedBorder = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.56f) else Color.Transparent,
                borderWidth = 2.dp,
                focusBorderMaterial = true,
                selected = selected,
            )
            .padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, modifier = Modifier.size(22.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall, softWrap = !singleLine, maxLines = if (singleLine) 1 else Int.MAX_VALUE, overflow = TextOverflow.Clip)
                subtitle?.takeIf { focused || LocalHandheldUi.current }?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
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
    val offered = com.ambient.tv.ui.common.MediaSystem.addOrder
    fun of(vararg keys: com.ambient.tv.ui.common.MediaSystem) = keys.filter { it in offered }
    val groups = listOf(
        R.string.settings_add_group_media_servers to of(com.ambient.tv.ui.common.MediaSystem.PLEX,
            com.ambient.tv.ui.common.MediaSystem.JELLYFIN, com.ambient.tv.ui.common.MediaSystem.EMBY, com.ambient.tv.ui.common.MediaSystem.DLNA),
        R.string.settings_add_group_tv to of(com.ambient.tv.ui.common.MediaSystem.TVHEADEND, com.ambient.tv.ui.common.MediaSystem.IPTV),
        R.string.settings_add_group_streaming to of(com.ambient.tv.ui.common.MediaSystem.YOUTUBE, com.ambient.tv.ui.common.MediaSystem.TELEGRAM,
            com.ambient.tv.ui.common.MediaSystem.SPOTIFY, com.ambient.tv.ui.common.MediaSystem.RADIO, com.ambient.tv.ui.common.MediaSystem.TRAILERS),
        R.string.settings_add_group_games_files to of(com.ambient.tv.ui.common.MediaSystem.ROMM, com.ambient.tv.ui.common.MediaSystem.MOONLIGHT,
            com.ambient.tv.ui.common.MediaSystem.FILES),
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
    SettingsCategory.NAV_SOUNDS,
)

/** Colour of a source's live state on its overview tile. */
internal fun overviewPhaseTone(phase: com.ambient.tv.connectivity.ServerPhase): com.ambient.tv.ui.common.StatusTone = when (phase) {
    com.ambient.tv.connectivity.ServerPhase.READY -> com.ambient.tv.ui.common.StatusTone.OK
    com.ambient.tv.connectivity.ServerPhase.OFFLINE, com.ambient.tv.connectivity.ServerPhase.PROBLEM -> com.ambient.tv.ui.common.StatusTone.ERROR
    com.ambient.tv.connectivity.ServerPhase.HOME_ONLY, com.ambient.tv.connectivity.ServerPhase.WAITING_VPN -> com.ambient.tv.ui.common.StatusTone.WARNING
    else -> com.ambient.tv.ui.common.StatusTone.INFO
}

/** One overview tile: the page, its state in a line and, for a source, a dot in the state colour. */
@Composable
internal fun SettingsOverviewTile(title: String, summary: String?, tone: com.ambient.tv.ui.common.StatusTone?, selected: Boolean,
    modifier: Modifier = Modifier, onClick: () -> Unit) {
    val uiSounds = LocalUiSoundPlayer.current
    val activate = com.ambient.tv.ui.sound.rememberUiSoundAction(onClick = onClick)
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(12.dp)
    Surface(onClick = activate, colors = transparentSurfaceColors(), scale = noSurfaceScale(), shape = ClickableSurfaceDefaults.shape(shape),
        modifier = modifier.activateOnTvKey(onClick = activate).onFocusChanged { focused = it.isFocused; if (it.isFocused) uiSounds?.playFocus() }) {
        Column(Modifier.fillMaxWidth().heightIn(min = 76.dp)
            .animatedFocusSurface(
                focused = focused, shape = shape,
                focusedBackground = MaterialTheme.colorScheme.primary.copy(alpha = 0.17f),
                unfocusedBackground = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                focusedBorder = MaterialTheme.colorScheme.primary,
                unfocusedBorder = if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.56f) else Color.White.copy(alpha = 0.06f),
                borderWidth = 2.dp,
                focusBorderMaterial = true,
                selected = selected,
            )
            .padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (tone != null) androidx.compose.foundation.layout.Box(Modifier.size(8.dp)
                    .background(com.ambient.tv.ui.common.AppStatusColors.of(tone), androidx.compose.foundation.shape.CircleShape))
                Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            summary?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2, overflow = TextOverflow.Ellipsis) }
        }
    }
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
    return SettingsCategory.entries.filter { it.area == area }
        .mapNotNull { settingsPageSummary(it, state)?.takeIf(String::isNotBlank) }
        .take(2).joinToString(" · ").ifBlank { null }
}
