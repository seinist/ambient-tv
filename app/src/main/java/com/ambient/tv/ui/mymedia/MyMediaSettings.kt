package com.ambient.tv.ui.mymedia

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.ambient.tv.R
import com.ambient.tv.data.mymedia.Library
import com.ambient.tv.data.mymedia.LibraryType
import com.ambient.tv.data.mymedia.MatchState
import com.ambient.tv.data.mymedia.MyMediaKeys
import com.ambient.tv.data.mymedia.MyMediaSettings
import com.ambient.tv.data.mymedia.RootScanResult
import com.ambient.tv.ui.common.AppDialog
import com.ambient.tv.ui.common.PlayerDropUpSelector
import com.ambient.tv.ui.common.SettingsActionRow
import com.ambient.tv.ui.common.SettingsHint
import com.ambient.tv.ui.common.SettingsNavigationRow
import com.ambient.tv.ui.common.StatusLine
import com.ambient.tv.ui.common.StatusTone
import com.ambient.tv.ui.common.TvActionButton
import com.ambient.tv.ui.common.TvSettingRow
import com.ambient.tv.ui.common.TvTextField
import com.ambient.tv.ui.common.dialogFooterStart
import com.ambient.tv.ui.settings.LocalSettingsNestedBack
import com.ambient.tv.ui.settings.SettingsGroup
import com.ambient.tv.ui.settings.SettingsSubheader

/** Subpages open inside the page, like the other system pages (no new panel). */
private sealed interface MyMediaPage {
    data object Root : MyMediaPage
    data class LibraryPage(val id: Long) : MyMediaPage
    /** Folder picker; [libraryId] null creates a new library. */
    data class AddFolder(val libraryId: Long?) : MyMediaPage
    data class Unrecognized(val libraryId: Long) : MyMediaPage
    data object Kodi : MyMediaPage
}

private fun MyMediaPage.save(): String = when (this) {
    MyMediaPage.Root -> "root"
    is MyMediaPage.LibraryPage -> "library:$id"
    is MyMediaPage.AddFolder -> "add:${libraryId ?: ""}"
    is MyMediaPage.Unrecognized -> "unrecognized:$libraryId"
    MyMediaPage.Kodi -> "kodi"
}

private fun restorePage(text: String): MyMediaPage = when {
    text.startsWith("library:") -> text.removePrefix("library:").toLongOrNull()?.let(MyMediaPage::LibraryPage) ?: MyMediaPage.Root
    text.startsWith("add:") -> MyMediaPage.AddFolder(text.removePrefix("add:").toLongOrNull())
    text.startsWith("unrecognized:") -> text.removePrefix("unrecognized:").toLongOrNull()?.let(MyMediaPage::Unrecognized) ?: MyMediaPage.Root
    text == "kodi" -> MyMediaPage.Kodi
    else -> MyMediaPage.Root
}

/** Settings › Sources › My Media (plan section 13.2). */
@Composable
fun MyMediaSettingsSection(
    nameField: @Composable () -> Unit,
    customization: @Composable (libraryRows: @Composable () -> Unit) -> Unit = {},
    model: MyMediaSettingsViewModel = hiltViewModel(),
    kodi: KodiImportViewModel = hiltViewModel(),
) {
    val state by model.state.collectAsState()
    var saved by rememberSaveable { mutableStateOf("root") }
    val page = restorePage(saved)
    val rowReturn = com.ambient.tv.ui.settings.LocalSettingsRowReturn.current
    var history by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var restoredKey by rememberSaveable { mutableStateOf<String?>(null) }
    fun open(next: MyMediaPage) {
        val target = next.save()
        if (target == saved) return
        if (next == MyMediaPage.Root) history = arrayListOf()
        else history = ArrayList((history + (saved + "\u001f" + rowReturn?.takeActivation()?.key.orEmpty())).takeLast(20))
        saved = target
    }
    fun pop(fallback: MyMediaPage) {
        val previous = history.lastOrNull()?.split('\u001f', limit = 2)
        history = ArrayList(history.dropLast(1))
        restoredKey = previous?.getOrNull(1)?.ifBlank { null }
        saved = previous?.firstOrNull() ?: fallback.save()
    }
    val parentBack = LocalSettingsNestedBack.current
    fun back() {
        when (page) {
            is MyMediaPage.AddFolder -> if (!model.folderUp()) { model.closePicker(); pop(page.libraryId?.let(MyMediaPage::LibraryPage) ?: MyMediaPage.Root) }
            is MyMediaPage.Unrecognized -> pop(MyMediaPage.LibraryPage(page.libraryId))
            MyMediaPage.Kodi -> if (!kodi.back()) pop(MyMediaPage.Root)
            else -> pop(MyMediaPage.Root)
        }
    }
    @Composable fun libraryName(id: Long?): String? = state.libraries.firstOrNull { it.id == id }?.let { libraryTitle(it) }
    val path = when (page) {
        MyMediaPage.Root -> emptyList()
        is MyMediaPage.LibraryPage -> listOfNotNull(libraryName(page.id))
        is MyMediaPage.AddFolder -> listOfNotNull(libraryName(page.libraryId), stringResource(R.string.my_media_add_folder))
        is MyMediaPage.Unrecognized -> listOfNotNull(libraryName(page.libraryId), stringResource(R.string.my_media_unrecognized_title))
        MyMediaPage.Kodi -> listOf(stringResource(R.string.my_media_kodi_import))
    }
    com.ambient.tv.ui.settings.RegisterSettingsNestedRoute(parentBack, path, active = page != MyMediaPage.Root, back = ::back)
    val handheld = com.ambient.tv.ui.mobile.LocalHandheldUi.current
    LaunchedEffect(saved) {
        if (!handheld) rowReturn?.restore(restoredKey)
        restoredKey = null
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        when (page) {
            MyMediaPage.Root -> RootPage(state, model, nameField, ::open, customization)
            is MyMediaPage.LibraryPage -> state.libraries.firstOrNull { it.id == page.id }
                ?.let { LibraryPage(it, state, model, ::open, ::back) } ?: run { open(MyMediaPage.Root) }
            is MyMediaPage.AddFolder -> AddFolderPage(page.libraryId, state, model, onDone = {
                pop(page.libraryId?.let(MyMediaPage::LibraryPage) ?: MyMediaPage.Root)
            }, onBack = ::back)
            is MyMediaPage.Unrecognized -> UnrecognizedPage(page.libraryId, state, model, ::back)
            MyMediaPage.Kodi -> KodiImportSection(kodi, onDone = { kodi.reset(); open(MyMediaPage.Root) }, onBack = ::back)
        }
        state.message?.let { StatusLine(it, StatusTone.OK) }
        state.error?.let { StatusLine(it, StatusTone.ERROR) }
    }
    state.cleanupPreview?.let { preview -> CleanupPreviewDialog(preview, state.cleanupRunning, model::confirmCleanup, model::dismissCleanup) }
}

@Composable
private fun RootPage(
    state: MyMediaSettingsState,
    model: MyMediaSettingsViewModel,
    nameField: @Composable () -> Unit,
    open: (MyMediaPage) -> Unit,
    customization: @Composable (libraryRows: @Composable () -> Unit) -> Unit,
) {
    val settings = model.settings
    settings.changes.collectAsState().value // Observe here so Compose cannot skip the controls.
    if (state.libraries.isEmpty()) {
        Text(stringResource(R.string.my_media_intro), style = MaterialTheme.typography.bodyMedium)
        SettingsActionRow {
            com.ambient.tv.ui.settings.SettingsReturnActionButton("mymedia:kodi", stringResource(R.string.my_media_kodi_import), { open(MyMediaPage.Kodi) }, prominent = true)
            com.ambient.tv.ui.settings.SettingsReturnActionButton("mymedia:add", stringResource(R.string.my_media_add_folder), { open(MyMediaPage.AddFolder(null)) }, icon = Icons.Filled.CreateNewFolder)
        }
        SettingsHint(stringResource(R.string.my_media_naming_hint))
        return
    }
    nameField()
    SettingsSubheader(stringResource(R.string.my_media_libraries))
    state.libraries.forEach { library ->
        SettingsNavigationRow(
            title = libraryTitle(library),
            returnKey = "mymedia:library:${library.id}",
            summary = librarySummary(library),
            icon = libraryIcon(library.type),
            onClick = { open(MyMediaPage.LibraryPage(library.id)) },
        )
    }
    SettingsNavigationRow(title = stringResource(R.string.my_media_add_library), icon = Icons.Filled.Add, onClick = { open(MyMediaPage.AddFolder(null)) })
    SettingsNavigationRow(title = stringResource(R.string.my_media_kodi_import), summary = stringResource(R.string.my_media_kodi_import_hint),
        onClick = { open(MyMediaPage.Kodi) })

    customization {
        state.libraries.forEach { library ->
            TvSettingRow(
                title = libraryTitle(library),
                checked = MyMediaKeys.section(library.id) !in state.hiddenSections,
                onCheckedChange = { visible -> model.setSectionVisible(library.id, visible) },
                leadingContent = { com.ambient.tv.ui.common.SettingsItemIcon(libraryIcon(library.type)) },
            )
        }
    }

    SettingsSubheader(stringResource(R.string.my_media_update))
    UpdateStatus(state, model)
    TvSettingRow(stringResource(R.string.my_media_update_on_start), stringResource(R.string.my_media_update_on_start_hint),
        settings.updateOnStart, { value -> model.set { updateOnStart = value } })
    TvSettingRow(stringResource(R.string.my_media_update_on_connect), stringResource(R.string.my_media_update_on_connect_hint),
        settings.updateOnConnect, { value -> model.set { updateOnConnect = value } })
    val intervals = MyMediaSettings.INTERVALS.sorted().map { hours ->
        hours.toString() to if (hours == 0) stringResource(R.string.my_media_interval_off) else pluralStringResource(R.plurals.my_media_interval_hours, hours, hours)
    }
    PlayerDropUpSelector(label = stringResource(R.string.my_media_update_interval), value = intervals.first { it.first == settings.updateIntervalHours.toString() }.second,
        options = intervals, selectedKey = settings.updateIntervalHours.toString(), dropUp = false, selectorKey = "my-media-interval",
        onSelected = { key -> model.set { updateIntervalHours = key.toInt() } })

    SettingsSubheader(stringResource(R.string.my_media_metadata))
    if (!state.tmdbConfigured) StatusLine(stringResource(R.string.my_media_tmdb_missing), StatusTone.WARNING)
    TvSettingRow(stringResource(R.string.my_media_auto_scrape), stringResource(R.string.my_media_auto_scrape_hint),
        settings.autoScrape, { value -> model.set { autoScrape = value } })
    TvSettingRow(stringResource(R.string.my_media_check_running), stringResource(R.string.my_media_check_running_hint),
        settings.checkRunningShows, { value -> model.set { checkRunningShows = value } })
    TvSettingRow(stringResource(R.string.my_media_fetch_missing), stringResource(R.string.my_media_fetch_missing_hint),
        settings.fetchMissing, { value -> model.set { fetchMissing = value } })
    TvSettingRow(stringResource(R.string.my_media_show_unrecognized), stringResource(R.string.my_media_show_unrecognized_hint),
        settings.showUnrecognized, { value -> model.set { showUnrecognized = value } })
    TvSettingRow(stringResource(R.string.my_media_musicbrainz), stringResource(R.string.my_media_musicbrainz_hint),
        settings.musicBrainz, { value -> model.set { musicBrainz = value } })
    // Same switch as the media servers' pages: plays theme.mp3 from the title's folder.
    TvSettingRow(stringResource(R.string.settings_theme_music), stringResource(R.string.settings_theme_music_hint),
        settings.themeMusic, { value -> model.set { themeMusic = value } })
    Text(stringResource(R.string.my_media_tmdb_notice), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

    SettingsSubheader(stringResource(R.string.my_media_artwork))
    TvSettingRow(stringResource(R.string.my_media_store_artwork), stringResource(R.string.my_media_store_artwork_hint),
        settings.storeArtwork, { value -> model.set { storeArtwork = value } })
    TvSettingRow(stringResource(R.string.my_media_store_episode_thumbs), null, settings.storeEpisodeThumbs, { value -> model.set { storeEpisodeThumbs = value } })
    TvSettingRow(stringResource(R.string.my_media_store_fanart), stringResource(R.string.my_media_store_fanart_hint),
        settings.storeFanart, { value -> model.set { storeFanart = value } })
    val context = LocalContext.current
    SettingsNavigationRow(title = stringResource(R.string.my_media_artwork_clear), icon = Icons.Filled.Storage,
        value = android.text.format.Formatter.formatShortFileSize(context, state.artworkBytes), onClick = { model.clearArtwork() })

    SettingsSubheader(stringResource(R.string.my_media_maintenance))
    SettingsNavigationRow(title = stringResource(R.string.my_media_cleanup), summary = stringResource(R.string.my_media_cleanup_hint),
        icon = Icons.Filled.CleaningServices, enabled = !state.cleanupRunning && !state.work.running, onClick = { model.previewCleanup() })
    if (state.cleanupRunning) Text(stringResource(R.string.my_media_cleanup_checking), style = MaterialTheme.typography.bodySmall)
    TvSettingRow(stringResource(R.string.my_media_remember_watched), stringResource(R.string.my_media_remember_watched_hint),
        settings.rememberWatched, { value -> model.set { rememberWatched = value } })
    SettingsNavigationRow(title = stringResource(R.string.my_media_reload_metadata), summary = stringResource(R.string.my_media_reload_metadata_hint),
        icon = Icons.Filled.Refresh, enabled = state.tmdbConfigured && !state.work.running, onClick = { model.reloadAllMetadata() })
}

@Composable
private fun UpdateStatus(state: MyMediaSettingsState, model: MyMediaSettingsViewModel) {
    val context = LocalContext.current
    if (state.work.running) {
        Text(myMediaProgressText(context, state.work), style = MaterialTheme.typography.bodyMedium)
        SettingsActionRow { TvActionButton(stringResource(R.string.my_media_cancel), { model.cancelUpdate() }, icon = Icons.Filled.Close) }
    } else {
        state.work.lastSummary?.takeIf { state.work.lastFinishedAt > 0 }?.let { summary ->
            Text(stringResource(R.string.my_media_last_update, summary.added, summary.missing, summary.moved), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        state.work.skipped.forEach { (folder, result) -> StatusLine("$folder: ${stringResource(rootResultText(result))}", StatusTone.WARNING) }
        SettingsActionRow { TvActionButton(stringResource(R.string.my_media_update_now), { model.updateNow() }, icon = Icons.Filled.Refresh, prominent = true) }
    }
}

@Composable
private fun LibraryPage(library: Library, state: MyMediaSettingsState, model: MyMediaSettingsViewModel, open: (MyMediaPage) -> Unit, back: () -> Unit) {
    var confirmRemove by remember { mutableStateOf(false) }
    var name by rememberSaveable(library.id) { mutableStateOf(library.name) }
    TvActionButton(stringResource(R.string.back), back, icon = Icons.AutoMirrored.Filled.ArrowBack)
    Text(libraryTitle(library), style = MaterialTheme.typography.titleLarge)
    Text(librarySummary(library), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    TvTextField(value = name, onValueChange = { name = it; if (it.isNotBlank()) model.rename(library.id, it) },
        label = stringResource(R.string.my_media_library_name), modifier = Modifier.fillMaxWidth())
    if (library.type != LibraryType.MUSIC) {
        LanguageSelector(library.language.orEmpty()) { model.setLanguage(library.id, it) }
        TvSettingRow(stringResource(R.string.my_media_prefer_local), stringResource(R.string.my_media_prefer_local_hint),
            library.preferLocal, { model.setPreferLocal(library.id, it) })
    }
    TvSettingRow(stringResource(R.string.my_media_auto_update), stringResource(R.string.my_media_auto_update_hint),
        library.autoUpdate, { model.setAutoUpdate(library.id, it) })
    if (library.unrecognizedCount > 0) SettingsNavigationRow(
        title = pluralStringResource(R.plurals.my_media_unrecognized_count, library.unrecognizedCount, library.unrecognizedCount),
        summary = stringResource(R.string.my_media_unrecognized_hint), icon = Icons.Filled.Search,
        onClick = { open(MyMediaPage.Unrecognized(library.id)) })
    SettingsSubheader(stringResource(R.string.my_media_folders))
    library.roots.forEach { root ->
        val source = state.sources.firstOrNull { it.id == root.sourceId }
        SettingsGroup(card = true) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text((source?.name ?: stringResource(R.string.my_media_source_missing)) + " / " + displayPath(root.path),
                    style = MaterialTheme.typography.titleSmall)
                root.lastScanResult?.let { RootScanResult.of(it) }?.takeIf { it != RootScanResult.OK }?.let {
                    StatusLine(stringResource(rootResultText(it)), StatusTone.WARNING)
                }
                if (root.singleShow) Text(stringResource(R.string.my_media_single_show), style = MaterialTheme.typography.bodySmall)
                SettingsActionRow {
                    TvActionButton(stringResource(R.string.my_media_folder_remove), { model.removeFolder(root.id) }, icon = Icons.Filled.Delete)
                }
            }
        }
    }
    SettingsActionRow {
        com.ambient.tv.ui.settings.SettingsReturnActionButton("mymedia:add:${library.id}", stringResource(R.string.my_media_add_folder), { open(MyMediaPage.AddFolder(library.id)) }, icon = Icons.Filled.CreateNewFolder)
        TvActionButton(stringResource(R.string.my_media_update_now), { model.updateNow(library.id) }, icon = Icons.Filled.Refresh, enabled = !state.work.running)
        TvActionButton(stringResource(R.string.my_media_library_remove), { confirmRemove = true }, icon = Icons.Filled.Delete)
    }
    if (confirmRemove) AppDialog(
        onDismiss = { confirmRemove = false },
        title = stringResource(R.string.my_media_library_remove),
        hint = stringResource(R.string.my_media_library_remove_confirm, library.name),
        footer = {
            TvActionButton(stringResource(R.string.my_media_library_remove), { confirmRemove = false; model.removeLibrary(library.id); back() }, prominent = true)
            TvActionButton(stringResource(R.string.files_cancel), { confirmRemove = false }, modifier = Modifier.dialogFooterStart())
        },
    )
}

@Composable
private fun LanguageSelector(current: String, onSelected: (String) -> Unit) {
    val options = listOf("" to stringResource(R.string.my_media_language_app)) +
        listOf("de-DE", "en-US", "en-GB", "fr-FR", "es-ES", "it-IT", "nl-NL", "pl-PL", "pt-BR", "pt-PT", "ru-RU", "tr-TR", "ja-JP", "ko-KR", "zh-CN", "zh-TW")
            .map { tag -> tag to java.util.Locale.forLanguageTag(tag).let { it.getDisplayName(it) } }
    PlayerDropUpSelector(label = stringResource(R.string.my_media_language), value = options.firstOrNull { it.first == current }?.second ?: current,
        options = options, selectedKey = current, dropUp = false, selectorKey = "my-media-language", onSelected = onSelected)
}

@Composable
private fun AddFolderPage(libraryId: Long?, state: MyMediaSettingsState, model: MyMediaSettingsViewModel, onDone: () -> Unit, onBack: () -> Unit) {
    val pickUsb = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> uri?.let(model::addLocalSource) }
    var type by rememberSaveable { mutableStateOf(LibraryType.MOVIES.key) }
    var name by rememberSaveable { mutableStateOf("") }
    var singleShow by rememberSaveable { mutableStateOf(false) }
    var preferLocal by rememberSaveable { mutableStateOf(true) }
    var language by rememberSaveable { mutableStateOf("") }
    val existing = state.libraries.firstOrNull { it.id == libraryId }
    TvActionButton(stringResource(R.string.back), onBack, icon = Icons.AutoMirrored.Filled.ArrowBack)
    val source = state.pickerSource
    if (source == null) {
        Text(stringResource(if (existing == null) R.string.my_media_choose_source else R.string.my_media_choose_source_for, existing?.name.orEmpty()),
            style = MaterialTheme.typography.titleMedium)
        state.sources.forEach { candidate ->
            SettingsNavigationRow(title = candidate.name, summary = com.ambient.tv.data.files.FileKinds.label(candidate.kind),
                icon = if (candidate.kind == "local") Icons.Filled.Usb else Icons.Filled.Storage, onClick = { model.pickSource(candidate) })
        }
        SettingsNavigationRow(title = stringResource(R.string.my_media_add_usb), icon = Icons.Filled.Usb, onClick = { val _ = runCatching { pickUsb.launch(null) } })
        SettingsHint(stringResource(R.string.my_media_network_sources_hint))
        state.pickerError?.let { StatusLine(it, StatusTone.ERROR) }
        return
    }
    Text(source.name + " / " + state.pickerPath.drop(1).joinToString("/") { it.second }, style = MaterialTheme.typography.titleSmall, maxLines = 2)
    if (existing == null) {
        val types = listOf(LibraryType.MOVIES.key to stringResource(R.string.my_media_type_movies),
            LibraryType.SHOWS.key to stringResource(R.string.my_media_type_shows), LibraryType.MUSIC.key to stringResource(R.string.my_media_type_music))
        PlayerDropUpSelector(label = stringResource(R.string.my_media_library_type), value = types.first { it.first == type }.second,
            options = types, selectedKey = type, dropUp = false, selectorKey = "my-media-type", onSelected = { type = it })
        TvTextField(value = name, onValueChange = { name = it }, label = stringResource(R.string.my_media_library_name), modifier = Modifier.fillMaxWidth())
        if (type != LibraryType.MUSIC.key) {
            LanguageSelector(language) { language = it }
            TvSettingRow(stringResource(R.string.my_media_prefer_local), stringResource(R.string.my_media_prefer_local_hint), preferLocal, { preferLocal = it })
        }
        SettingsHint(stringResource(when (type) {
            LibraryType.SHOWS.key -> R.string.my_media_naming_shows
            LibraryType.MUSIC.key -> R.string.my_media_naming_music
            else -> R.string.my_media_naming_movies
        }))
    }
    if ((existing?.type ?: LibraryType.of(type)) == LibraryType.SHOWS) TvSettingRow(stringResource(R.string.my_media_single_show),
        stringResource(R.string.my_media_single_show_hint), singleShow, { singleShow = it })
    val pickedType = LibraryType.of(type)
    val defaultName = stringResource(when (pickedType) {
        LibraryType.MOVIES -> R.string.my_media_type_movies
        LibraryType.SHOWS -> R.string.my_media_type_shows
        LibraryType.MUSIC -> R.string.my_media_type_music
    })
    SettingsActionRow {
        TvActionButton(stringResource(R.string.my_media_use_folder), {
            if (existing == null) model.createLibrary(pickedType, name.ifBlank { defaultName }, singleShow, preferLocal, language.ifBlank { null })
            else model.addFolder(existing.id, singleShow)
            onDone()
        }, icon = Icons.Filled.Check, prominent = true)
    }
    state.pickerError?.let { StatusLine(it, StatusTone.ERROR) }
    if (state.pickerLoading) Text(stringResource(R.string.player_loading), style = MaterialTheme.typography.bodySmall)
    state.pickerFolders.forEach { folder ->
        SettingsNavigationRow(title = folder.name, icon = Icons.Filled.Folder, onClick = { model.enterFolder(folder) })
    }
}

@Composable
private fun UnrecognizedPage(libraryId: Long, state: MyMediaSettingsState, model: MyMediaSettingsViewModel, back: () -> Unit) {
    LaunchedEffect(libraryId) { model.loadUnrecognized(libraryId) }
    var selected by remember(libraryId) { mutableStateOf<UnrecognizedEntry?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    TvActionButton(stringResource(R.string.back), back, icon = Icons.AutoMirrored.Filled.ArrowBack)
    Text(stringResource(R.string.my_media_unrecognized_title), style = MaterialTheme.typography.titleLarge)
    if (state.unrecognized.isEmpty()) Text(stringResource(R.string.my_media_unrecognized_empty), style = MaterialTheme.typography.bodyMedium)
    state.unrecognized.forEach { entry ->
        SettingsNavigationRow(
            title = entry.title + (entry.year?.let { " ($it)" } ?: ""),
            summary = listOfNotNull(entry.file?.let(::displayPath),
                stringResource(if (entry.state == MatchState.UNCERTAIN) R.string.my_media_state_uncertain else R.string.my_media_state_unmatched) +
                    (entry.score?.let { " · $it %" } ?: "")).joinToString(" · "),
            icon = if (entry.key.contains(":show:")) Icons.Filled.Tv else Icons.Filled.Movie,
            onClick = { selected = entry; query = entry.title; model.searchMatches(entry.key, entry.title, entry.year) },
        )
    }
    selected?.let { entry ->
        AppDialog(
            onDismiss = { selected = null; model.clearMatches() },
            title = entry.title,
            hint = entry.file?.let(::displayPath),
            footer = {
                TvActionButton(stringResource(R.string.my_media_ignore), { model.ignore(entry.key, libraryId); selected = null }, icon = Icons.Filled.VisibilityOff)
                TvActionButton(stringResource(R.string.my_media_search_again), { model.searchAgain(entry.key, libraryId); selected = null }, icon = Icons.Filled.Refresh)
                TvActionButton(stringResource(R.string.files_cancel), { selected = null; model.clearMatches() }, modifier = Modifier.dialogFooterStart())
            },
        ) {
            TvTextField(value = query, onValueChange = { query = it }, label = stringResource(R.string.my_media_search_title), modifier = Modifier.fillMaxWidth())
            TvActionButton(stringResource(R.string.my_media_search), { model.searchMatches(entry.key, query, null) }, icon = Icons.Filled.Search)
            if (state.matchesLoading) Text(stringResource(R.string.player_loading), style = MaterialTheme.typography.bodySmall)
            state.matches.forEach { match ->
                SettingsNavigationRow(
                    title = match.title + (match.year?.let { " ($it)" } ?: ""),
                    summary = listOfNotNull(match.score?.let { "$it %" }, match.overview?.take(140)).joinToString(" · "),
                    onClick = { model.applyMatch(entry.key, match, libraryId); selected = null },
                )
            }
            if (!state.matchesLoading && state.matches.isEmpty()) Text(stringResource(R.string.my_media_no_matches), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun CleanupPreviewDialog(preview: com.ambient.tv.data.mymedia.maintenance.LibraryCleaner.Preview, running: Boolean,
                                 onConfirm: () -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    AppDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.my_media_cleanup),
        hint = if (preview.empty) stringResource(R.string.my_media_cleanup_nothing) else stringResource(R.string.my_media_cleanup_preview_hint),
        footer = {
            if (!preview.empty) TvActionButton(stringResource(R.string.my_media_cleanup_confirm), onConfirm, prominent = true, loading = running,
                icon = Icons.Filled.Delete)
            TvActionButton(stringResource(R.string.files_cancel), onDismiss, modifier = Modifier.dialogFooterStart())
        },
    ) {
        if (preview.movies.isNotEmpty()) SettingsGroup(title = pluralStringResource(R.plurals.my_media_cleanup_movies, preview.movies.size, preview.movies.size), collapsible = true) {
            Column { preview.movies.take(500).forEach { Text(it, style = MaterialTheme.typography.bodySmall) } }
        }
        if (preview.episodes.isNotEmpty()) SettingsGroup(title = pluralStringResource(R.plurals.my_media_cleanup_episodes, preview.episodes.size, preview.episodes.size), collapsible = true) {
            Column { preview.episodes.take(500).forEach { Text(it, style = MaterialTheme.typography.bodySmall) } }
        }
        if (preview.tracks.isNotEmpty()) SettingsGroup(title = pluralStringResource(R.plurals.my_media_cleanup_tracks, preview.tracks.size, preview.tracks.size), collapsible = true) {
            Column { preview.tracks.take(500).forEach { Text(it, style = MaterialTheme.typography.bodySmall) } }
        }
        if (preview.freedArtworkBytes > 0) Text(stringResource(R.string.my_media_cleanup_freed,
            android.text.format.Formatter.formatShortFileSize(context, preview.freedArtworkBytes)), style = MaterialTheme.typography.bodySmall)
        if (preview.returned > 0) Text(pluralStringResource(R.plurals.my_media_cleanup_returned, preview.returned, preview.returned), style = MaterialTheme.typography.bodySmall)
        preview.skippedRoots.forEach { StatusLine(stringResource(R.string.my_media_cleanup_skipped, it), StatusTone.WARNING) }
    }
}

@Composable
internal fun libraryTitle(library: Library): String = library.name

@Composable
private fun librarySummary(library: Library): String {
    val parts = mutableListOf<String>()
    parts += when (library.type) {
        LibraryType.MOVIES -> pluralStringResource(R.plurals.my_media_movie_count, library.itemCount, library.itemCount)
        LibraryType.SHOWS -> pluralStringResource(R.plurals.my_media_show_count, library.itemCount, library.itemCount)
        LibraryType.MUSIC -> pluralStringResource(R.plurals.my_media_album_count, library.itemCount, library.itemCount)
    }
    if (library.unrecognizedCount > 0) parts += pluralStringResource(R.plurals.my_media_unrecognized_count, library.unrecognizedCount, library.unrecognizedCount)
    if (library.missingCount > 0) parts += pluralStringResource(R.plurals.my_media_missing_count, library.missingCount, library.missingCount)
    library.roots.firstNotNullOfOrNull { root -> root.lastScanResult?.let { RootScanResult.of(it) }?.takeIf { it == RootScanResult.OFFLINE } }
        ?.let { parts += stringResource(R.string.my_media_source_offline) }
    library.roots.mapNotNull { it.lastScanAt }.maxOrNull()?.let { parts += android.text.format.DateUtils.getRelativeTimeSpanString(it).toString() }
    return parts.joinToString(" · ")
}

private fun libraryIcon(type: LibraryType) = when (type) {
    LibraryType.MOVIES -> Icons.Filled.Movie
    LibraryType.SHOWS -> Icons.Filled.Tv
    LibraryType.MUSIC -> Icons.Filled.MusicNote
}

internal fun rootResultText(result: RootScanResult): Int = when (result) {
    RootScanResult.OK -> R.string.my_media_scan_ok
    RootScanResult.OFFLINE -> R.string.my_media_source_offline
    RootScanResult.EMPTY -> R.string.my_media_scan_empty
    RootScanResult.TOO_MANY_MISSING -> R.string.my_media_scan_too_many_missing
    RootScanResult.SOURCE_REMOVED -> R.string.my_media_source_missing
    RootScanResult.CANCELLED -> R.string.my_media_scan_cancelled
    RootScanResult.FAILED -> R.string.my_media_error_generic
}

/** A folder path as people read it: SAF ids without the volume prefix. */
internal fun displayPath(path: String): String = path.substringAfter(':', path).ifEmpty { "/" }
