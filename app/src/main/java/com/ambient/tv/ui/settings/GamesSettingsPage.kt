package com.ambient.tv.ui.settings

import androidx.compose.foundation.layout.Arrangement
import com.ambient.tv.ui.common.dialogFooterStart
import com.ambient.tv.ui.common.initialDialogFocus
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Storage
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.res.stringResource
import com.ambient.tv.R
import com.ambient.tv.games.GameSettings
import com.ambient.tv.games.GameSystem
import com.ambient.tv.games.GameSystems
import com.ambient.tv.games.metadata.GameMetadataProviderIds
import com.ambient.tv.ui.common.SettingsNavigationRow
import com.ambient.tv.ui.common.SettingsHint
import com.ambient.tv.ui.common.TvLazyColumn
import com.ambient.tv.ui.common.overlayLazyScrollbar
import com.ambient.tv.ui.common.TvSettingRow
import com.ambient.tv.ui.games.GameMetadataSettingsPanel
import com.ambient.tv.ui.mobile.LocalHandheldUi
import com.ambient.tv.ui.theme.LocalUiTokens

/** Settings/Games is a small destination hub, not one long list of every installed core. */
internal enum class GamesSettingsPage {
    HOME, LIBRARY, METADATA, SYSTEMS, SYSTEM, CORE, ALL_CORES, CONTROLS, PLAY, ACHIEVEMENTS,
    STORAGE, SHADERS, SYSTEM_FILES, CACHE, BIOS, CONTENT,
}

/** Search keeps niche settings discoverable without filling the overview with technical rows. */
internal fun gamesSettingsPageForSearch(query: String): GamesSettingsPage? {
    val q = query.lowercase()
    return when {
        q == "home" -> GamesSettingsPage.HOME
        q == "library" || listOf("spielebibliothek", "spieleordner", "game library", "game folder", "rom folder").any { it in q } -> GamesSettingsPage.LIBRARY
        q == "content" || listOf("spielpaket", "game pack", "content pack", "libretro content", "shareware", "spieldaten").any { it in q } -> GamesSettingsPage.CONTENT
        q == "systems" -> GamesSettingsPage.SYSTEMS
        q == "metadata" -> GamesSettingsPage.METADATA
        q == "controls" -> GamesSettingsPage.CONTROLS
        q == "play" -> GamesSettingsPage.PLAY
        q == "storage" -> GamesSettingsPage.STORAGE
        listOf("shader", "filterpaket", "filter pack").any { it in q } -> GamesSettingsPage.SHADERS
        listOf("cache", "zwischenspeicher").any { it in q } -> GamesSettingsPage.CACHE
        listOf("systemdatei", "system file").any { it in q } -> GamesSettingsPage.SYSTEM_FILES
        listOf("achievement", "erfolge", "hardcore").any { it in q } -> GamesSettingsPage.ACHIEVEMENTS
        listOf("controller", "gamepad", "belegung", "mapping", "rumble", "vibration", "tasten").any { it in q } -> GamesSettingsPage.CONTROLS
        listOf("metadaten", "metadata", "cover", "artwork", "screenscraper", "thegamesdb", "bildregion", "datenbank", "dat import").any { it in q } -> GamesSettingsPage.METADATA
        listOf("bios", "firmware", "emulator", "libretro", "core", "konsole").any { it in q } -> GamesSettingsPage.SYSTEMS
        listOf("rewind", "zurückspul", "zurueckspul", "performance profile", "leistungsprofil", "game performance", "spieleleistung").any { it in q } -> GamesSettingsPage.PLAY
        else -> null
    }
}

/** Direct shortcut/search entries return to their caller; ordinary nested routes retain ownership. */
internal fun gamesSettingsOwnsBack(page: GamesSettingsPage, hasHistory: Boolean, directLanding: Boolean): Boolean =
    hasHistory || (page != GamesSettingsPage.HOME && !directLanding)

/** A core opened from a system returns to that system; all other detail pages return to their section. */
internal fun gamesSettingsParent(page: GamesSettingsPage, fromSystem: Boolean = false): GamesSettingsPage = when (page) {
    GamesSettingsPage.SYSTEM -> GamesSettingsPage.SYSTEMS
    GamesSettingsPage.CORE -> if (fromSystem) GamesSettingsPage.SYSTEM else GamesSettingsPage.SYSTEMS
    GamesSettingsPage.ALL_CORES -> GamesSettingsPage.SYSTEMS
    GamesSettingsPage.ACHIEVEMENTS -> GamesSettingsPage.PLAY
    GamesSettingsPage.SHADERS, GamesSettingsPage.SYSTEM_FILES, GamesSettingsPage.CACHE, GamesSettingsPage.BIOS -> GamesSettingsPage.STORAGE
    else -> GamesSettingsPage.HOME
}

@Composable
internal fun GamesSettingsScreen(
    onOpenFiles: () -> Unit,
    onOpenControls: () -> Unit,
    focusContent: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val entry = gamesEntryPoint()
    val handheld = LocalHandheldUi.current
    val parentBack = LocalSettingsNestedBack.current
    val landingQuery = LocalSettingsSearchLanding.current
    val savedPages = rememberSaveableStateHolder()
    val focusMemory = remember { GamingSettingsFocusMemory() }
    var page by rememberSaveable { mutableStateOf(GamesSettingsPage.HOME) }
    var libraryNameDatabases by rememberSaveable { mutableStateOf(false) }
    var history by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var directLanding by rememberSaveable { mutableStateOf(false) }
    var returnKey by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedSystemId by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedCoreId by rememberSaveable { mutableStateOf<String?>(null) }
    var showOtherSystems by rememberSaveable { mutableStateOf(false) }
    var metadataDialog by remember { mutableStateOf(false) }
    var indexedSystemIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val libraryModel: com.ambient.tv.ui.games.GameLibraryViewModel = androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel()
    val libraryState by libraryModel.state.collectAsState()
    var storage by remember { mutableStateOf<GameStorageOverview?>(null) }
    var storageReadFailed by remember { mutableStateOf(false) }
    var storageRevision by remember { mutableStateOf(0) }
    var storageBusy by remember { mutableStateOf(false) }
    var storageAction by remember { mutableStateOf<String?>(null) }
    var storageError by remember { mutableStateOf(false) }
    LaunchedEffect(page, libraryState.scanning, storageRevision) {
        if (page in setOf(GamesSettingsPage.HOME, GamesSettingsPage.METADATA, GamesSettingsPage.SYSTEMS, GamesSettingsPage.STORAGE)) {
            storageReadFailed = false
            try {
                storage = withContext(Dispatchers.IO) { readGameStorageOverview(entry) }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { storageReadFailed = true; storage = null }
        }
    }
    val unknownStorage = stringResource(if (storageReadFailed) R.string.game_error_library else R.string.player_loading)
    fun formatBytes(bytes: Long): String = android.text.format.Formatter.formatShortFileSize(context, bytes)
    val databaseSummary = storage?.let { stringResource(R.string.game_name_databases_summary,
        it.databases.size, java.text.NumberFormat.getIntegerInstance().format(it.databases.values.sum())) } ?: unknownStorage
    val pendingUpdates by entry.packageUpdates().state.collectAsState()
    // At most one channel check a day; otherwise this only restores the last finding.
    LaunchedEffect(Unit) {
        try {
            entry.packageUpdates().check()
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { }
    }
    val coreUpdates = if (pendingUpdates.cores > 0) " · " + stringResource(R.string.games_updates_cores, pendingUpdates.cores) else ""
    val shaderUpdates = if (pendingUpdates.shaders) " · " + stringResource(R.string.games_updates_shaders) else ""
    val coreSummary = (storage?.let { stringResource(R.string.games_storage_cores_status, it.cores, formatBytes(it.coreBytes)) } ?: unknownStorage) + coreUpdates
    val shaderSummary = (storage?.let { stringResource(R.string.games_storage_shaders_status, it.shaderPacks, it.shaderPresets) } ?: unknownStorage) + shaderUpdates
    val biosSummary = storage?.let { stringResource(R.string.games_storage_bios_status, it.biosFiles) } ?: unknownStorage
    val filesSummary = storage?.let { stringResource(R.string.games_storage_files_status, it.systemFiles, formatBytes(it.systemBytes)) } ?: unknownStorage
    val artworkSummary = storage?.let { stringResource(R.string.games_storage_artwork_status,
        it.media.artwork, formatBytes(it.media.artworkBytes), formatBytes(it.media.removableArtworkBytes)) } ?: unknownStorage
    val metadataSummary = storage?.let { stringResource(R.string.games_storage_metadata_status, it.media.metadata) } ?: unknownStorage
    val cacheSummary = storage?.let { stringResource(R.string.games_storage_cache_status, formatBytes(it.romCacheBytes)) } ?: unknownStorage
    storageAction?.let { action ->
        com.ambient.tv.ui.common.AppDialog(
            onDismiss = { storageAction = null },
            title = stringResource(if (action == "artwork") R.string.games_storage_artwork_clear else R.string.games_storage_metadata_reset),
            hint = stringResource(if (action == "artwork") R.string.games_storage_artwork_clear_hint else R.string.games_storage_metadata_reset_hint),
            captureInitialFocus = false,
            footer = {
                com.ambient.tv.ui.common.TvActionButton(stringResource(R.string.game_library_remove), enabled = !storageBusy && !libraryState.scanning, onClick = {
                    storageAction = null
                    storageBusy = true
                    storageError = false
                    scope.launch {
                        try {
                            if (action == "artwork") entry.library().clearDownloadedArtwork()
                            else entry.library().resetAutomaticMetadata()
                        } catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { storageError = true }
                        finally { storageBusy = false; storageRevision++ }
                    }
                })
                com.ambient.tv.ui.common.TvActionButton(stringResource(R.string.files_cancel), onClick = { storageAction = null }, modifier = Modifier.initialDialogFocus().dialogFooterStart())
            },
        )
    }
    // Auto-detected folders have systemId="auto"; look at the indexed ROM systems on IO,
    // never run the SQLite query as part of the Settings composition.
    LaunchedEffect(page) {
        if (page == GamesSettingsPage.SYSTEMS) {
            indexedSystemIds = runCatching { entry.library().indexedSystems() }.getOrDefault(emptySet())
        }
    }
    LaunchedEffect(landingQuery) {
        if (!landingQuery.isNullOrBlank()) {
            gamesSettingsPageForSearch(landingQuery)?.let { target ->
                // The caller/search already owns the parent history: do not insert Games/Home.
                history = arrayListOf()
                selectedSystemId = null
                selectedCoreId = null
                libraryNameDatabases = false
                returnKey = null
                directLanding = target != GamesSettingsPage.HOME
                page = target
            }
        }
    }

    fun push(target: GamesSettingsPage, opener: String? = null, systemId: String? = null, coreId: String? = null, nameDatabases: Boolean = false) {
        if (target == page && systemId == selectedSystemId && coreId == selectedCoreId) return
        history = ArrayList((history + listOf(listOf(page.name, selectedSystemId.orEmpty(), selectedCoreId.orEmpty(),
            if (libraryNameDatabases) "1" else "0", opener.orEmpty()).joinToString("\u001f"))).takeLast(20))
        returnKey = null
        selectedSystemId = systemId
        selectedCoreId = coreId
        libraryNameDatabases = nameDatabases
        page = target
    }
    fun back() {
        val previous = history.lastOrNull()?.split('\u001f')
        if (previous != null && previous.size == 5) {
            history = ArrayList(history.dropLast(1))
            page = GamesSettingsPage.entries.firstOrNull { it.name == previous[0] } ?: GamesSettingsPage.HOME
            selectedSystemId = previous[1].ifBlank { null }
            selectedCoreId = previous[2].ifBlank { null }
            libraryNameDatabases = previous[3] == "1"
            returnKey = previous[4].ifBlank { null }
            return
        }
        // Old saved instances or direct search/shortcut entries have a declared fallback.
        page = gamesSettingsParent(page, selectedSystemId != null)
        if (page == GamesSettingsPage.SYSTEMS) selectedSystemId = null
        if (page != GamesSettingsPage.CORE) selectedCoreId = null
    }
    fun openRoot(target: GamesSettingsPage, nameDatabases: Boolean = false, opener: String? = null) =
        push(target, opener = opener, nameDatabases = nameDatabases)

    val assignedIds = remember(page, indexedSystemIds) {
        (entry.library().folders().map { it.systemId } + indexedSystemIds)
            .filter { GameSystems.byId(it) != null }.toSet()
    }
    val (mySystems, otherSystems) = remember(assignedIds) {
        GameSystems.alphabetical.partition { it.id in assignedIds }
    }
    val system = selectedSystemId?.let(GameSystems::byId)
    val coreManager = entry.cores()
    val selectedCore = selectedCoreId?.let { id -> GameSystems.cores.firstOrNull { it.id == id } }

    @Composable fun label(destination: GamesSettingsPage, systemId: String?, coreId: String?): String = when (destination) {
        GamesSettingsPage.HOME -> ""
        GamesSettingsPage.SYSTEM -> systemId?.let(GameSystems::byId)?.name.orEmpty()
        GamesSettingsPage.CORE -> GameSystems.cores.firstOrNull { it.id == coreId }?.name.orEmpty()
        else -> stringResource(when (destination) {
            GamesSettingsPage.CONTENT -> R.string.games_content_title
            GamesSettingsPage.LIBRARY -> R.string.games_settings_library_heading
            GamesSettingsPage.METADATA -> R.string.games_settings_metadata_heading
            GamesSettingsPage.SYSTEMS -> R.string.games_settings_systems_heading
            GamesSettingsPage.ALL_CORES -> R.string.games_cores
            GamesSettingsPage.CONTROLS -> R.string.games_settings_controls_heading
            GamesSettingsPage.PLAY -> R.string.games_settings_play_heading
            GamesSettingsPage.ACHIEVEMENTS -> R.string.games_ra
            GamesSettingsPage.STORAGE -> R.string.games_settings_storage_heading
            GamesSettingsPage.SHADERS -> R.string.games_shader_packs_title
            GamesSettingsPage.SYSTEM_FILES -> R.string.games_system_files
            GamesSettingsPage.CACHE -> R.string.games_cache
            GamesSettingsPage.BIOS -> R.string.games_bios
            else -> R.string.games_settings_systems_heading
        })
    }
    val breadcrumb = if (page == GamesSettingsPage.HOME) emptyList() else buildList {
        for (record in history) {
            val fields = record.split('\u001f')
            val destination = GamesSettingsPage.entries.firstOrNull { it.name == fields.firstOrNull() }
            if (destination != null && destination != GamesSettingsPage.HOME)
                add(label(destination, fields.getOrNull(1), fields.getOrNull(2)))
        }
        add(label(page, selectedSystemId, selectedCoreId))
    }.filter { it.isNotBlank() }
    val ownsBack = gamesSettingsOwnsBack(page, history.isNotEmpty(), directLanding)
    RegisterSettingsNestedRoute(parentBack, breadcrumb,
        active = ownsBack && page != GamesSettingsPage.LIBRARY,
        showPathWhenInactive = page != GamesSettingsPage.LIBRARY, back = ::back)

    androidx.compose.runtime.CompositionLocalProvider(com.ambient.tv.ui.common.LocalLinearSettingsFocus provides true) {
    val focusPage = page.name + ":" + selectedSystemId.orEmpty() + ":" + selectedCoreId.orEmpty()
    savedPages.SaveableStateProvider(focusPage) {
        if (page == GamesSettingsPage.LIBRARY) {
            androidx.compose.runtime.CompositionLocalProvider(LocalSettingsAncestorPath provides breadcrumb) {
            com.ambient.tv.ui.games.GameLibraryScreen(
                initialSection = "all",
                onSelect = {}, onOpenDetails = {},
                onOpenGameSettings = { target ->
                    openRoot(gamesSettingsPageForSearch(target.orEmpty()) ?: GamesSettingsPage.HOME)
                },
                onBack = ::back,
                embeddedManager = true,
                embeddedRootHandlesBack = ownsBack,
                modifier = modifier,
                startNameDatabases = libraryNameDatabases,
                focusSettingsContent = focusContent,
            )
            }
            return@SaveableStateProvider
        }
        if (page == GamesSettingsPage.CONTENT) {
            GameContentSettings(modifier, breadcrumb, focusContent)
            return@SaveableStateProvider
        }
        val listState = rememberLazyListState()
        val itemIndex = remember(focusPage) { SettingsItemIndex() }
        var focusedSystemLetter by remember(focusPage) { mutableStateOf<Char?>(null) }
        LaunchedEffect(focusPage) {
            val previous = returnKey ?: focusMemory.last[focusPage]
            val resolved = if (page == GamesSettingsPage.SYSTEMS && previous?.startsWith("system:") == true) {
                val id = previous.removePrefix("system:")
                if (id in assignedIds) "assigned:$id" else {
                    showOtherSystems = true
                    "other:$id"
                }
            } else previous
            if (resolved != null) {
                repeat(6) { if (itemIndex.indexOf(resolved) == null) withFrameNanos { } }
                val index = itemIndex.indexOf(resolved)
                if (index != null && listState.layoutInfo.visibleItemsInfo.none { it.key == resolved }) listState.scrollToItem(index)
            }
            if (!handheld) {
                var restored = false
                repeat(12) {
                    if (!restored) {
                        withFrameNanos { }
                        val requester = previous?.let { focusMemory.requesters[focusPage to it] }
                        restored = requester != null && runCatching { requester.requestFocus() }.getOrDefault(false)
                    }
                }
                if (!restored) focusContent()
            }
            returnKey = null
        }
        // The system list runs to about a hundred rows: an A-Z rail beside it, as in the library.
        val listedSystems = if (page == GamesSettingsPage.SYSTEMS)
            mySystems + (if (showOtherSystems) otherSystems else emptyList()) else emptyList()
        val systemLetters = remember(listedSystems) {
            if (listedSystems.size < ALPHABET_MIN_SYSTEMS) emptyList()
            else listedSystems.map { com.ambient.tv.games.library.gameIndexLetter(it.name) }.distinct().sorted()
        }
        val alphabetScope = androidx.compose.runtime.rememberCoroutineScope()
        val listFocus = remember { FocusRequester() }
        GamesSettingsAlphabet(
            letters = systemLetters,
            selected = focusedSystemLetter,
            contentFocus = listFocus,
            onSelect = { letter ->
                val target = listedSystems.firstOrNull { com.ambient.tv.games.library.gameIndexLetter(it.name) == letter }
                val index = target?.let { itemIndex.indexOf((if (it in mySystems) "assigned:" else "other:") + it.id) }
                if (target != null && index != null) alphabetScope.launch {
                    listState.scrollToItem(index)
                    // Touch scrubbing owns the viewport; only the remote moves focus with the letter.
                    if (!handheld) {
                        withFrameNanos { }
                        focusMemory.requesters[focusPage to "system:" + target.id]?.let { runCatching { it.requestFocus() } }
                    }
                }
            },
            modifier = modifier,
        ) { listModifier ->
        TvLazyColumn(
            modifier = listModifier.fillMaxSize().overlayLazyScrollbar(listState),
            state = listState,
            allowUpExit = true,
            verticalArrangement = Arrangement.spacedBy(LocalUiTokens.current.compactGap),
        ) {
            indexedSettingsItems(itemIndex) {
            if (page != GamesSettingsPage.HOME) item(key = "games-subpage-heading") {
                val title = when (page) {
                    GamesSettingsPage.METADATA -> stringResource(R.string.games_settings_metadata_heading)
                    GamesSettingsPage.SYSTEMS -> stringResource(R.string.games_settings_systems_heading)
                    GamesSettingsPage.SYSTEM -> system?.name.orEmpty()
                    GamesSettingsPage.CORE -> selectedCore?.name.orEmpty()
                    GamesSettingsPage.ALL_CORES -> stringResource(R.string.games_cores)
                    GamesSettingsPage.CONTROLS -> stringResource(R.string.games_settings_controls_heading)
                    GamesSettingsPage.PLAY -> stringResource(R.string.games_settings_play_heading)
                    GamesSettingsPage.ACHIEVEMENTS -> stringResource(R.string.games_ra)
                    GamesSettingsPage.STORAGE -> stringResource(R.string.games_settings_storage_heading)
                    GamesSettingsPage.SHADERS -> stringResource(R.string.games_shader_packs_title)
                    GamesSettingsPage.SYSTEM_FILES -> stringResource(R.string.games_system_files)
                    GamesSettingsPage.CACHE -> stringResource(R.string.games_cache)
                    GamesSettingsPage.BIOS -> stringResource(R.string.games_bios)
                    GamesSettingsPage.CONTENT -> stringResource(R.string.games_content_title)
                    GamesSettingsPage.LIBRARY -> stringResource(R.string.games_settings_library_heading)
                    GamesSettingsPage.HOME -> ""
                }
                SettingsSubheader(title, firstInContent = true)
            }

            when (page) {
                GamesSettingsPage.LIBRARY, GamesSettingsPage.CONTENT -> Unit // rendered above, without nesting two lazy lists
                GamesSettingsPage.HOME -> {
                    item(key = "games-library") {
                        SettingsNavigationRow(
                            modifier = gamingSettingsFocus(focusMemory, focusPage, "games-library"),
                            title = stringResource(R.string.games_settings_library_heading),
                            summary = stringResource(R.string.games_settings_library_summary),
                            icon = Icons.Filled.Folder,
                            onClick = { openRoot(GamesSettingsPage.LIBRARY, opener = "games-library") },
                        )
                    }
                    item(key = "games-content") {
                        SettingsNavigationRow(
                            modifier = gamingSettingsFocus(focusMemory, focusPage, "games-content"),
                            title = stringResource(R.string.games_content_title),
                            summary = stringResource(R.string.games_content_hint),
                            icon = Icons.Filled.SportsEsports,
                            onClick = { openRoot(GamesSettingsPage.CONTENT, opener = "games-content") },
                        )
                    }
                    item(key = "games-metadata") {
                        SettingsNavigationRow(
                            modifier = gamingSettingsFocus(focusMemory, focusPage, "games-metadata"),
                            title = stringResource(R.string.games_settings_metadata_heading),
                            summary = databaseSummary,
                            icon = Icons.Filled.Image,
                            onClick = { openRoot(GamesSettingsPage.METADATA, opener = "games-metadata") },
                        )
                    }
                    item(key = "games-systems") {
                        SettingsNavigationRow(
                            modifier = gamingSettingsFocus(focusMemory, focusPage, "games-systems"),
                            title = stringResource(R.string.games_settings_systems_heading),
                            summary = coreSummary,
                            icon = Icons.Filled.SportsEsports,
                            onClick = { openRoot(GamesSettingsPage.SYSTEMS, opener = "games-systems") },
                        )
                    }
                    item(key = "games-controls") {
                        SettingsNavigationRow(
                            modifier = gamingSettingsFocus(focusMemory, focusPage, "games-controls"),
                            title = stringResource(R.string.games_settings_controls_heading),
                            summary = stringResource(R.string.games_settings_controls_summary),
                            icon = Icons.Filled.Tune,
                            onClick = { openRoot(GamesSettingsPage.CONTROLS, opener = "games-controls") },
                        )
                    }
                    item(key = "games-play") {
                        SettingsNavigationRow(
                            modifier = gamingSettingsFocus(focusMemory, focusPage, "games-play"),
                            title = stringResource(R.string.games_settings_play_heading),
                            summary = stringResource(R.string.games_settings_play_summary),
                            icon = Icons.Filled.PlayArrow,
                            onClick = { openRoot(GamesSettingsPage.PLAY, opener = "games-play") },
                        )
                    }
                    item(key = "games-storage") {
                        SettingsNavigationRow(
                            modifier = gamingSettingsFocus(focusMemory, focusPage, "games-storage"),
                            title = stringResource(R.string.games_settings_storage_heading),
                            summary = cacheSummary + shaderUpdates,
                            icon = Icons.Filled.Storage,
                            onClick = { openRoot(GamesSettingsPage.STORAGE, opener = "games-storage") },
                        )
                    }
                }
                GamesSettingsPage.METADATA -> {
                    item(key = "games-metadata-provider") {
                        val options = entry.metadata().options()
                        val providerTitle = when (options.provider) {
                            "none" -> R.string.game_metadata_settings_off
                            GameMetadataProviderIds.LIBRETRO -> R.string.game_metadata_settings_libretro
                            GameMetadataProviderIds.SCREENSCRAPER -> R.string.game_metadata_settings_screenscraper
                            GameMetadataProviderIds.THEGAMESDB -> R.string.game_metadata_settings_thegamesdb
                            else -> R.string.game_metadata_settings_off
                        }
                        SettingsNavigationRow(
                            title = stringResource(R.string.games_settings_metadata_open),
                            summary = stringResource(providerTitle),
                            onClick = { metadataDialog = true },
                        )
                    }
                    item(key = "games-metadata-databases") {
                        SettingsNavigationRow(
                            modifier = gamingSettingsFocus(focusMemory, focusPage, "games-metadata-databases"),
                            title = stringResource(R.string.game_name_databases_manage),
                            summary = databaseSummary,
                            onClick = { openRoot(GamesSettingsPage.LIBRARY, nameDatabases = true, opener = "games-metadata-databases") },
                        )
                    }
                    item(key = "games-metadata-recognition") {
                        SettingsNavigationRow(
                            modifier = gamingSettingsFocus(focusMemory, focusPage, "games-metadata-recognition"),
                            title = stringResource(R.string.games_settings_detect_title),
                            summary = stringResource(R.string.games_settings_detect_hint),
                            onClick = { openRoot(GamesSettingsPage.LIBRARY, opener = "games-metadata-recognition") },
                        )
                    }
                    item(key = "games-metadata-refresh") {
                        SettingsNavigationRow(
                            modifier = gamingSettingsFocus(focusMemory, focusPage, "games-metadata-refresh"),
                            title = stringResource(R.string.games_storage_metadata_refresh),
                            summary = metadataSummary,
                            enabled = !storageBusy && !libraryState.scanning,
                            onClick = libraryModel::refreshAllMetadata,
                        )
                    }
                    item(key = "games-metadata-reset") {
                        SettingsNavigationRow(
                            modifier = gamingSettingsFocus(focusMemory, focusPage, "games-metadata-reset"),
                            title = stringResource(R.string.games_storage_metadata_reset),
                            summary = metadataSummary,
                            enabled = !storageBusy && !libraryState.scanning && (storage?.media?.metadata ?: 0) > 0,
                            onClick = { storageAction = "metadata" },
                        )
                    }
                    item(key = "games-artwork-clear") {
                        SettingsNavigationRow(
                            modifier = gamingSettingsFocus(focusMemory, focusPage, "games-artwork-clear"),
                            title = stringResource(R.string.games_storage_artwork_clear),
                            summary = artworkSummary,
                            enabled = !storageBusy && !libraryState.scanning && (storage?.media?.removableArtworkBytes ?: 0L) > 0L,
                            onClick = { storageAction = "artwork" },
                        )
                    }
                    if (storageBusy || libraryState.scanning) item(key = "games-metadata-progress") {
                        SettingsHint(stringResource(R.string.player_loading))
                        if (libraryState.scanning) com.ambient.tv.ui.common.TvActionButton(
                            stringResource(R.string.game_library_scan_cancel), onClick = libraryModel::cancelScan)
                    }
                    if (storageError) item(key = "games-metadata-storage-error") { com.ambient.tv.ui.common.StatusLine(stringResource(R.string.game_error_library), com.ambient.tv.ui.common.StatusTone.ERROR) }
                    libraryState.error?.let { error -> item(key = "games-metadata-work-error") { com.ambient.tv.ui.common.StatusLine(error, com.ambient.tv.ui.common.StatusTone.ERROR) } }
                    libraryState.message?.let { message -> item(key = "games-metadata-work-message") { com.ambient.tv.ui.common.StatusLine(message, com.ambient.tv.ui.common.StatusTone.INFO) } }
                }
                GamesSettingsPage.SYSTEMS -> {
                    item(key = "games-my-systems") {
                        SettingsSubheader(stringResource(R.string.games_settings_my_systems))
                    }
                    if (mySystems.isEmpty()) item(key = "games-no-systems") {
                        com.ambient.tv.ui.common.StatusLine(stringResource(R.string.games_settings_no_assigned), com.ambient.tv.ui.common.StatusTone.INFO)
                    }
                    items(mySystems, key = { "assigned:" + it.id }) { current ->
                        GamesSettingsSystemRow(current, coreManager.installedPreferredSource(GameSettings.state.systemCore(current), GameSettings.state.systemCoreSource(current)) != null,
                            modifier = gamingSettingsFocus(focusMemory, focusPage, "system:" + current.id).onFocusChanged {
                                if (it.hasFocus) focusedSystemLetter = com.ambient.tv.games.library.gameIndexLetter(current.name)
                            }) {
                            push(GamesSettingsPage.SYSTEM, opener = "system:" + current.id, systemId = current.id)
                        }
                    }
                    item(key = "games-other-systems") {
                        SettingsNavigationRow(
                            modifier = gamingSettingsFocus(focusMemory, focusPage, "games-other-systems"),
                            title = stringResource(R.string.games_settings_more_systems),
                            summary = if (showOtherSystems) null else otherSystems.size.toString(),
                            onClick = { showOtherSystems = !showOtherSystems },
                        )
                    }
                    if (showOtherSystems) items(otherSystems, key = { "other:" + it.id }) { current ->
                        GamesSettingsSystemRow(current, coreManager.installedPreferredSource(GameSettings.state.systemCore(current), GameSettings.state.systemCoreSource(current)) != null,
                            modifier = gamingSettingsFocus(focusMemory, focusPage, "system:" + current.id).onFocusChanged {
                                if (it.hasFocus) focusedSystemLetter = com.ambient.tv.games.library.gameIndexLetter(current.name)
                            }) {
                            push(GamesSettingsPage.SYSTEM, opener = "system:" + current.id, systemId = current.id)
                        }
                    }
                    item(key = "games-all-cores") {
                        SettingsNavigationRow(
                            modifier = gamingSettingsFocus(focusMemory, focusPage, "games-all-cores"),
                            title = stringResource(R.string.games_settings_all_cores),
                            summary = coreSummary,
                            onClick = { openRoot(GamesSettingsPage.ALL_CORES, opener = "games-all-cores") },
                        )
                    }
                }
                GamesSettingsPage.SYSTEM -> if (system != null) {
                    item(key = "games-system-core-choice") {
                        com.ambient.tv.ui.games.SystemCoreSelectionOptions(system)
                    }
                    item(key = "games-system-emulators-heading") { SettingsSubheader(stringResource(R.string.games_settings_manage_core)) }
                    items(system.cores, key = { "core:" + it.id }) { candidate ->
                        val context = androidx.compose.ui.platform.LocalContext.current
                        val deviceVulkan = remember(context) { com.ambient.tv.diagnostics.DeviceCapabilities.gameVulkan(context) }
                        val runs = !candidate.requiresVulkan || deviceVulkan
                        SettingsNavigationRow(
                            title = candidate.name,
                            modifier = gamingSettingsFocus(focusMemory, focusPage, "core:" + candidate.id),
                            summary = if (!runs) stringResource(R.string.games_core_needs_vulkan) else stringResource(when {
                                coreManager.installedPreferredSource(candidate, GameSettings.state.systemCoreSource(system)) != null ->
                                    if (candidate.id in pendingUpdates.coreIds) R.string.games_core_build_update else R.string.games_settings_ready
                                coreManager.info(candidate) != null -> R.string.games_core_wrong_source
                                else -> R.string.games_core_missing
                            }),
                            onClick = { push(GamesSettingsPage.CORE, opener = "core:" + candidate.id, systemId = system.id, coreId = candidate.id) },
                        )
                    }
                    if (system.bios.isNotEmpty()) item(key = "games-system-bios") {
                        GamesBios(onOpenFiles, system.id)
                    }
                }
                GamesSettingsPage.CORE -> if (selectedCore != null) item(key = "games-single-core") {
                    GamesCores(onlyCoreId = selectedCore.id, system = system)
                }
                GamesSettingsPage.ALL_CORES -> item(key = "games-all-core-controls") { GamesCores() }
                GamesSettingsPage.CONTROLS -> {
                    item(key = "games-rumble") {
                        TvSettingRow(
                            title = stringResource(R.string.game_settings_rumble),
                            body = stringResource(R.string.game_settings_rumble_hint),
                            checked = GameSettings.state.rumble,
                            onCheckedChange = { on -> GameSettings.update { it.withRumble(on) } },
                        )
                    }
                    item(key = "games-control-mapping") {
                        SettingsNavigationRow(
                            modifier = gamingSettingsFocus(focusMemory, focusPage, "games-control-mapping"),
                            title = stringResource(R.string.games_settings_control_mapping),
                            summary = stringResource(R.string.games_settings_control_mapping_hint),
                            onClick = onOpenControls,
                        )
                    }
                }
                GamesSettingsPage.PLAY -> {
                    item(key = "games-playback-options") { GamesPlay(includeRumble = false) }
                    item(key = "games-achievements-link") {
                        SettingsNavigationRow(
                            modifier = gamingSettingsFocus(focusMemory, focusPage, "games-achievements-link"),
                            title = stringResource(R.string.games_ra),
                            summary = entry.retroAchievements().account?.user
                                ?: stringResource(R.string.games_settings_achievements_hint),
                            onClick = { push(GamesSettingsPage.ACHIEVEMENTS, opener = "games-achievements-link") },
                        )
                    }
                }
                GamesSettingsPage.ACHIEVEMENTS -> item(key = "games-ra-controls") { GamesRetroAchievements() }
                GamesSettingsPage.STORAGE -> {
                    item(key = "games-storage-databases") {
                        SettingsNavigationRow(
                            modifier = gamingSettingsFocus(focusMemory, focusPage, "games-storage-databases"),
                            title = stringResource(R.string.game_name_databases_manage),
                            summary = databaseSummary,
                            onClick = { openRoot(GamesSettingsPage.LIBRARY, nameDatabases = true, opener = "games-storage-databases") },
                        )
                    }
                    item(key = "games-storage-cores") {
                        SettingsNavigationRow(modifier = gamingSettingsFocus(focusMemory, focusPage, "games-storage-cores"), title = stringResource(R.string.games_cores),
                            summary = coreSummary, onClick = { openRoot(GamesSettingsPage.ALL_CORES, opener = "games-storage-cores") })
                    }
                    item(key = "games-storage-bios") {
                        SettingsNavigationRow(modifier = gamingSettingsFocus(focusMemory, focusPage, "games-storage-bios"), title = stringResource(R.string.games_bios),
                            summary = biosSummary, onClick = { push(GamesSettingsPage.BIOS, opener = "games-storage-bios") })
                    }
                    item(key = "games-storage-artwork") {
                        SettingsNavigationRow(modifier = gamingSettingsFocus(focusMemory, focusPage, "games-storage-artwork"), title = stringResource(R.string.games_settings_metadata_heading),
                            summary = artworkSummary, onClick = { openRoot(GamesSettingsPage.METADATA, opener = "games-storage-artwork") })
                    }
                    item(key = "games-pack-link") {
                        SettingsNavigationRow(
                            modifier = gamingSettingsFocus(focusMemory, focusPage, "games-pack-link"),
                            title = stringResource(R.string.games_shader_packs_title),
                            summary = shaderSummary,
                            onClick = { push(GamesSettingsPage.SHADERS, opener = "games-pack-link") },
                        )
                    }
                    item(key = "games-system-files-link") {
                        SettingsNavigationRow(
                            modifier = gamingSettingsFocus(focusMemory, focusPage, "games-system-files-link"),
                            title = stringResource(R.string.games_system_files),
                            summary = filesSummary,
                            onClick = { push(GamesSettingsPage.SYSTEM_FILES, opener = "games-system-files-link") },
                        )
                    }
                    item(key = "games-cache-link") {
                        SettingsNavigationRow(
                            modifier = gamingSettingsFocus(focusMemory, focusPage, "games-cache-link"),
                            title = stringResource(R.string.games_cache),
                            summary = cacheSummary,
                            onClick = { push(GamesSettingsPage.CACHE, opener = "games-cache-link") },
                        )
                    }
                }
                GamesSettingsPage.SHADERS -> item(key = "games-packs") { GamesShaderPacks(onOpenFiles) }
                GamesSettingsPage.SYSTEM_FILES -> item(key = "games-sys-files") { GamesSystemFiles() }
                GamesSettingsPage.CACHE -> item(key = "games-rom-cache") { GamesCache() }
                GamesSettingsPage.BIOS -> item(key = "games-bios-files") { GamesBios(onOpenFiles) }
            }
            }
        }
        }
    }
    if (metadataDialog) GameMetadataSettingsPanel(onDismiss = { metadataDialog = false })
    }
}

/** Fewer systems fit on a page or two and need no rail. */
private const val ALPHABET_MIN_SYSTEMS = 16

/** A-Z rail beside a long settings list; it takes the scrollbar's place, like in the library. */
@Composable
private fun GamesSettingsAlphabet(
    letters: List<Char>,
    selected: Char?,
    contentFocus: FocusRequester,
    onSelect: (Char) -> Unit,
    modifier: Modifier,
    content: @Composable (Modifier) -> Unit,
) {
    if (letters.size < 2) {
        content(modifier)
        return
    }
    com.ambient.tv.ui.games.GameLibraryAlphabetLayout(
        letters = letters,
        selectedLetter = selected,
        firstContentFocus = contentFocus,
        onReturnToContent = { runCatching { contentFocus.requestFocus() } },
        onSelect = onSelect,
        modifier = modifier,
    ) {
        content(Modifier.weight(1f).focusRequester(contentFocus))
    }
}

@Composable
private fun GamesSettingsSystemRow(system: GameSystem, coreInstalled: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val core = GameSettings.state.systemCore(system)
    SettingsNavigationRow(
        title = system.name,
        modifier = modifier,
        summary = core.name + " · " +
            stringResource(if (coreInstalled) R.string.games_settings_ready else R.string.games_core_missing),
        onClick = onClick,
    )
}

private data class GameStorageOverview(
    val databases: Map<String, Int>, val cores: Int, val coreBytes: Long,
    val shaderPacks: Int, val shaderPresets: Int, val biosFiles: Int,
    val systemFiles: Int, val systemBytes: Long, val romCacheBytes: Long,
    val media: com.ambient.tv.games.library.GameLibraryRepository.MediaStorage,
)

/** Only local storage, never a provider request or NAS listing. Called from IO on page entry. */
private suspend fun readGameStorageOverview(entry: GamesSettingsEntryPoint): GameStorageOverview {
    val coreManager = entry.cores()
    val variants = com.ambient.tv.games.GameCoreSource.storageSources
    val cores = GameSystems.cores.flatMap { core -> variants.map { coreManager.file(core, it) } }
        .distinctBy { it.path }.filter { it.isFile && it.length() > 0 }
    val presets = entry.shaderPacks().installed()
    val firmware = GameSystems.alphabetical.flatMap { it.bios }.map { entry.bios().file(it) }
        .distinctBy { it.path }.count { it.isFile }
    val files = entry.data().systemFiles()
    return GameStorageOverview(entry.library().datCatalogSizes(), cores.size, cores.sumOf { it.length() },
        presets.map { it.selection.substringBefore('/') }.distinct().size, presets.size, firmware,
        files.size, files.sumOf { it.size }, entry.roms().cacheBytes(), entry.library().mediaStorage())
}

private class GamingSettingsFocusMemory {
    val last = mutableMapOf<String, String>()
    val requesters = mutableMapOf<Pair<String, String>, FocusRequester>()
}

@Composable
private fun gamingSettingsFocus(memory: GamingSettingsFocusMemory, page: String, key: String): Modifier {
    if (LocalHandheldUi.current) return Modifier
    val requester = remember(page, key) { FocusRequester() }
    DisposableEffect(memory, page, key, requester) {
        memory.requesters[page to key] = requester
        onDispose { if (memory.requesters[page to key] === requester) memory.requesters.remove(page to key) }
    }
    return Modifier.focusRequester(requester).onFocusChanged {
        if (it.hasFocus) memory.last[page] = key
    }
}
