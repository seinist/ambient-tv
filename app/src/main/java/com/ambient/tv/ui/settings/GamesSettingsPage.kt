package com.ambient.tv.ui.settings

import androidx.compose.foundation.layout.Arrangement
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
import com.ambient.tv.ui.common.TvSettingRow
import com.ambient.tv.ui.games.GameMetadataSettingsPanel
import com.ambient.tv.ui.mobile.LocalHandheldUi
import com.ambient.tv.ui.theme.LocalUiTokens

/** Settings/Games is a small destination hub, not one long list of every installed core. */
internal enum class GamesSettingsPage {
    HOME, LIBRARY, METADATA, SYSTEMS, SYSTEM, CORE, ALL_CORES, CONTROLS, PLAY, ACHIEVEMENTS,
    STORAGE, SHADERS, SYSTEM_FILES, CACHE, BIOS,
}

/** Search keeps niche settings discoverable without filling the overview with technical rows. */
internal fun gamesSettingsPageForSearch(query: String): GamesSettingsPage? {
    val q = query.lowercase()
    return when {
        q == "home" -> GamesSettingsPage.HOME
        q == "library" || listOf("spielebibliothek", "spieleordner", "game library", "game folder", "rom folder").any { it in q } -> GamesSettingsPage.LIBRARY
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
    var libraryParent by rememberSaveable { mutableStateOf(GamesSettingsPage.HOME) }
    var libraryNameDatabases by rememberSaveable { mutableStateOf(false) }
    var metadataParent by rememberSaveable { mutableStateOf(GamesSettingsPage.HOME) }
    var coresParent by rememberSaveable { mutableStateOf(GamesSettingsPage.SYSTEMS) }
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
    val coreSummary = storage?.let { stringResource(R.string.games_storage_cores_status, it.cores, formatBytes(it.coreBytes)) } ?: unknownStorage
    val shaderSummary = storage?.let { stringResource(R.string.games_storage_shaders_status, it.shaderPacks, it.shaderPresets) } ?: unknownStorage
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
            footer = {
                com.ambient.tv.ui.common.TvActionButton(stringResource(R.string.files_cancel), onClick = { storageAction = null })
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
        if (page == GamesSettingsPage.HOME && !landingQuery.isNullOrBlank()) {
            gamesSettingsPageForSearch(landingQuery)?.let { page = it }
        }
    }

    fun back() {
        page = when (page) {
            GamesSettingsPage.LIBRARY -> libraryParent
            GamesSettingsPage.METADATA -> metadataParent
            GamesSettingsPage.ALL_CORES -> coresParent
            else -> gamesSettingsParent(page, selectedSystemId != null)
        }
        if (page == GamesSettingsPage.SYSTEMS) selectedSystemId = null
        if (page != GamesSettingsPage.CORE) selectedCoreId = null
    }
    fun openRoot(target: GamesSettingsPage, nameDatabases: Boolean = false) {
        selectedSystemId = null
        selectedCoreId = null
        if (target == GamesSettingsPage.LIBRARY) { libraryParent = page; libraryNameDatabases = nameDatabases }
        if (target == GamesSettingsPage.METADATA) metadataParent = page
        if (target == GamesSettingsPage.ALL_CORES) coresParent = page
        page = target
    }
    // The normal Settings header, remote Back and phone system Back all use the same parent
    // navigation. Do not introduce a second BackHandler that could close the wrong page.
    // The embedded folder manager owns the nested Back callback while it is visible.
    SideEffect { if (page != GamesSettingsPage.LIBRARY) {
        parentBack?.onBack = if (page == GamesSettingsPage.HOME) null else { { back() } }
    } }
    DisposableEffect(parentBack) { onDispose { parentBack?.onBack = null } }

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

    androidx.compose.runtime.CompositionLocalProvider(com.ambient.tv.ui.common.LocalLinearSettingsFocus provides true) {
    val focusPage = page.name + ":" + selectedSystemId.orEmpty() + ":" + selectedCoreId.orEmpty()
    savedPages.SaveableStateProvider(focusPage) {
        if (page == GamesSettingsPage.LIBRARY) {
            com.ambient.tv.ui.games.GameLibraryScreen(
                initialSection = "all",
                onSelect = {}, onOpenDetails = {},
                onOpenGameSettings = { target ->
                    openRoot(gamesSettingsPageForSearch(target.orEmpty()) ?: GamesSettingsPage.HOME)
                },
                onBack = ::back,
                embeddedManager = true,
                modifier = modifier,
                startNameDatabases = libraryNameDatabases,
                focusSettingsContent = focusContent,
            )
            return@SaveableStateProvider
        }
        val listState = rememberLazyListState()
        LaunchedEffect(page, selectedSystemId, selectedCoreId) {
            if (!handheld) {
                withFrameNanos { }
                // Restore the exact row after Back; the saved list state mounts its viewport.
                val previous = focusMemory.last[focusPage]
                val requester = previous?.let { focusMemory.requesters[focusPage to it] }
                if (requester == null || !runCatching { requester.requestFocus() }.getOrDefault(false)) focusContent()
            }
        }
        TvLazyColumn(
            modifier = modifier.fillMaxSize(),
            state = listState,
            allowUpExit = true,
            verticalArrangement = Arrangement.spacedBy(LocalUiTokens.current.compactGap),
        ) {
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
                    GamesSettingsPage.LIBRARY -> stringResource(R.string.games_settings_library_heading)
                    GamesSettingsPage.HOME -> ""
                }
                SettingsSubheader(title, firstInContent = true)
            }

            when (page) {
                GamesSettingsPage.LIBRARY -> Unit // rendered above, without nesting two lazy lists
                GamesSettingsPage.HOME -> {
                    item(key = "games-library") {
                        SettingsNavigationRow(
                            modifier = gamingSettingsFocus(focusMemory, focusPage, "games-library"),
                            title = stringResource(R.string.games_settings_library_heading),
                            summary = stringResource(R.string.games_settings_library_summary),
                            icon = Icons.Filled.Folder,
                            onClick = { openRoot(GamesSettingsPage.LIBRARY) },
                        )
                    }
                    item(key = "games-metadata") {
                        SettingsNavigationRow(
                            modifier = gamingSettingsFocus(focusMemory, focusPage, "games-metadata"),
                            title = stringResource(R.string.games_settings_metadata_heading),
                            summary = databaseSummary,
                            icon = Icons.Filled.Image,
                            onClick = { openRoot(GamesSettingsPage.METADATA) },
                        )
                    }
                    item(key = "games-systems") {
                        SettingsNavigationRow(
                            modifier = gamingSettingsFocus(focusMemory, focusPage, "games-systems"),
                            title = stringResource(R.string.games_settings_systems_heading),
                            summary = coreSummary,
                            icon = Icons.Filled.SportsEsports,
                            onClick = { openRoot(GamesSettingsPage.SYSTEMS) },
                        )
                    }
                    item(key = "games-controls") {
                        SettingsNavigationRow(
                            modifier = gamingSettingsFocus(focusMemory, focusPage, "games-controls"),
                            title = stringResource(R.string.games_settings_controls_heading),
                            summary = stringResource(R.string.games_settings_controls_summary),
                            icon = Icons.Filled.Tune,
                            onClick = { openRoot(GamesSettingsPage.CONTROLS) },
                        )
                    }
                    item(key = "games-play") {
                        SettingsNavigationRow(
                            modifier = gamingSettingsFocus(focusMemory, focusPage, "games-play"),
                            title = stringResource(R.string.games_settings_play_heading),
                            summary = stringResource(R.string.games_settings_play_summary),
                            icon = Icons.Filled.PlayArrow,
                            onClick = { openRoot(GamesSettingsPage.PLAY) },
                        )
                    }
                    item(key = "games-storage") {
                        SettingsNavigationRow(
                            modifier = gamingSettingsFocus(focusMemory, focusPage, "games-storage"),
                            title = stringResource(R.string.games_settings_storage_heading),
                            summary = cacheSummary,
                            icon = Icons.Filled.Storage,
                            onClick = { openRoot(GamesSettingsPage.STORAGE) },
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
                            onClick = { openRoot(GamesSettingsPage.LIBRARY, nameDatabases = true) },
                        )
                    }
                    item(key = "games-metadata-recognition") {
                        SettingsNavigationRow(
                            modifier = gamingSettingsFocus(focusMemory, focusPage, "games-metadata-recognition"),
                            title = stringResource(R.string.games_settings_detect_title),
                            summary = stringResource(R.string.games_settings_detect_hint),
                            onClick = { openRoot(GamesSettingsPage.LIBRARY) },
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
                    if (storageError) item(key = "games-metadata-storage-error") { SettingsHint(stringResource(R.string.game_error_library)) }
                    libraryState.error?.let { error -> item(key = "games-metadata-work-error") { SettingsHint(error) } }
                    libraryState.message?.let { message -> item(key = "games-metadata-work-message") { SettingsHint(message) } }
                }
                GamesSettingsPage.SYSTEMS -> {
                    item(key = "games-my-systems") {
                        SettingsSubheader(stringResource(R.string.games_settings_my_systems))
                    }
                    if (mySystems.isEmpty()) item(key = "games-no-systems") {
                        SettingsHint(stringResource(R.string.games_settings_no_assigned))
                    }
                    items(mySystems, key = { "assigned:" + it.id }) { current ->
                        GamesSettingsSystemRow(current, coreManager.installedPreferredSource(GameSettings.state.systemCore(current), GameSettings.state.systemCoreSource(current)) != null,
                            modifier = gamingSettingsFocus(focusMemory, focusPage, "assigned:" + current.id)) {
                            selectedSystemId = current.id
                            page = GamesSettingsPage.SYSTEM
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
                            modifier = gamingSettingsFocus(focusMemory, focusPage, "other:" + current.id)) {
                            selectedSystemId = current.id
                            page = GamesSettingsPage.SYSTEM
                        }
                    }
                    item(key = "games-all-cores") {
                        SettingsNavigationRow(
                            modifier = gamingSettingsFocus(focusMemory, focusPage, "games-all-cores"),
                            title = stringResource(R.string.games_settings_all_cores),
                            summary = coreSummary,
                            onClick = { openRoot(GamesSettingsPage.ALL_CORES) },
                        )
                    }
                }
                GamesSettingsPage.SYSTEM -> if (system != null) {
                    item(key = "games-system-core-choice") {
                        if (system.alternatives.isNotEmpty()) {
                            val current = GameSettings.state.systemCore(system)
                            val needsBios = stringResource(R.string.game_info_core_needs_bios)
                            SettingsSelect(
                                label = stringResource(R.string.games_system_cores),
                                options = system.cores.map { candidate ->
                                    SettingsSelectOption(
                                        text = listOfNotNull(candidate.name, needsBios.takeIf { candidate.needsBios },
                                            candidate.license.takeIf { !candidate.freeLicense }).joinToString(" · "),
                                        selected = candidate.id == current.id,
                                        onClick = { GameSettings.update { it.withSystemCore(system, candidate) } },
                                    )
                                },
                            )
                        }
                    }
                    item(key = "games-system-core-source") {
                        GameCoreSourceOverrideSelect(
                            own = GameSettings.state.ownSystemCoreSource(system),
                            inherited = GameSettings.state.coreSource,
                            onSelect = { source -> GameSettings.update { it.withSystemCoreSource(system, source) } },
                        )
                    }
                    item(key = "games-system-emulators-heading") { SettingsSubheader(stringResource(R.string.games_settings_manage_core)) }
                    items(system.cores, key = { "core:" + it.id }) { candidate ->
                        SettingsNavigationRow(
                            modifier = gamingSettingsFocus(focusMemory, focusPage, "games-system-emulators-heading"),
                            title = candidate.name,
                            modifier = gamingSettingsFocus(focusMemory, focusPage, "core:" + candidate.id),
                            summary = stringResource(when {
                                coreManager.installedPreferredSource(candidate, GameSettings.state.systemCoreSource(system)) != null -> R.string.games_settings_ready
                                coreManager.info(candidate) != null -> R.string.games_core_wrong_source
                                else -> R.string.games_core_missing
                            }),
                            onClick = { selectedCoreId = candidate.id; page = GamesSettingsPage.CORE },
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
                            modifier = gamingSettingsFocus(focusMemory, focusPage, "games-playback-options"),
                            title = stringResource(R.string.games_ra),
                            summary = entry.retroAchievements().account?.user
                                ?: stringResource(R.string.games_settings_achievements_hint),
                            onClick = { page = GamesSettingsPage.ACHIEVEMENTS },
                        )
                    }
                }
                GamesSettingsPage.ACHIEVEMENTS -> item(key = "games-ra-controls") { GamesRetroAchievements() }
                GamesSettingsPage.STORAGE -> {
                    item(key = "games-storage-databases") {
                        SettingsNavigationRow(
                            modifier = gamingSettingsFocus(focusMemory, focusPage, "games-ra-controls"),
                            title = stringResource(R.string.game_name_databases_manage),
                            summary = databaseSummary,
                            onClick = { openRoot(GamesSettingsPage.LIBRARY, nameDatabases = true) },
                        )
                    }
                    item(key = "games-storage-cores") {
                        SettingsNavigationRow(modifier = gamingSettingsFocus(focusMemory, focusPage, "games-storage-cores"), title = stringResource(R.string.games_cores),
                            summary = coreSummary, onClick = { openRoot(GamesSettingsPage.ALL_CORES) })
                    }
                    item(key = "games-storage-bios") {
                        SettingsNavigationRow(modifier = gamingSettingsFocus(focusMemory, focusPage, "games-storage-bios"), title = stringResource(R.string.games_bios),
                            summary = biosSummary, onClick = { page = GamesSettingsPage.BIOS })
                    }
                    item(key = "games-storage-artwork") {
                        SettingsNavigationRow(modifier = gamingSettingsFocus(focusMemory, focusPage, "games-storage-artwork"), title = stringResource(R.string.games_settings_metadata_heading),
                            summary = artworkSummary, onClick = { openRoot(GamesSettingsPage.METADATA) })
                    }
                    item(key = "games-pack-link") {
                        SettingsNavigationRow(
                            modifier = gamingSettingsFocus(focusMemory, focusPage, "games-pack-link"),
                            title = stringResource(R.string.games_shader_packs_title),
                            summary = shaderSummary,
                            onClick = { page = GamesSettingsPage.SHADERS },
                        )
                    }
                    item(key = "games-system-files-link") {
                        SettingsNavigationRow(
                            modifier = gamingSettingsFocus(focusMemory, focusPage, "games-system-files-link"),
                            title = stringResource(R.string.games_system_files),
                            summary = filesSummary,
                            onClick = { page = GamesSettingsPage.SYSTEM_FILES },
                        )
                    }
                    item(key = "games-cache-link") {
                        SettingsNavigationRow(
                            modifier = gamingSettingsFocus(focusMemory, focusPage, "games-cache-link"),
                            title = stringResource(R.string.games_cache),
                            summary = cacheSummary,
                            onClick = { page = GamesSettingsPage.CACHE },
                        )
                    }
                }
                GamesSettingsPage.SHADERS -> item(key = "games-packs") { GamesShaderPacks() }
                GamesSettingsPage.SYSTEM_FILES -> item(key = "games-sys-files") { GamesSystemFiles() }
                GamesSettingsPage.CACHE -> item(key = "games-rom-cache") { GamesCache() }
                GamesSettingsPage.BIOS -> item(key = "games-bios-files") { GamesBios(onOpenFiles) }
            }
        }
    }
    if (metadataDialog) GameMetadataSettingsPanel(onDismiss = { metadataDialog = false })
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
    val variants = com.ambient.tv.games.GameCoreSource.entries.filter {
        it == com.ambient.tv.games.GameCoreSource.AUTO || it.experimentalProfile != null
    }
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
