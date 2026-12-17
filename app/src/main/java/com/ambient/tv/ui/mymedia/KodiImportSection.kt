package com.ambient.tv.ui.mymedia

import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Usb
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.ambient.tv.R
import com.ambient.tv.data.files.FileKinds
import com.ambient.tv.data.mymedia.kodi.KodiBackup
import com.ambient.tv.data.mymedia.kodi.KodiBackupAnalyzer
import com.ambient.tv.data.mymedia.kodi.KodiPathMapper
import com.ambient.tv.data.mymedia.kodi.KodiVideoImporter
import com.ambient.tv.ui.common.AppDialog
import com.ambient.tv.ui.common.PlayerDropUpSelector
import com.ambient.tv.ui.common.QrCodeDialog
import com.ambient.tv.ui.common.SettingsActionRow
import com.ambient.tv.ui.common.SettingsHint
import com.ambient.tv.ui.common.SettingsNavigationRow
import com.ambient.tv.ui.common.StatusLine
import com.ambient.tv.ui.common.StatusTone
import com.ambient.tv.ui.common.TvActionButton
import com.ambient.tv.ui.common.TvSettingRow
import com.ambient.tv.ui.common.dialogFooterStart

/** Where the Backup add-on is explained (official Kodi wiki). */
private const val KODI_BACKUP_HELP = "https://kodi.wiki/view/Add-on:Backup"

/** The Kodi takeover wizard (plan section 11.2): info, backup, analysis, folders, options, import, result. */
@Composable
fun KodiImportSection(model: KodiImportViewModel, onDone: () -> Unit, onBack: () -> Unit) {
    val state by model.state.collectAsState()
    when (state.step) {
        KodiStep.INFO -> InfoStep(model, onBack)
        KodiStep.PICK -> PickStep(state, model)
        KodiStep.ANALYZING -> Text(stringResource(R.string.kodi_analyzing), style = MaterialTheme.typography.titleMedium)
        KodiStep.SUMMARY -> SummaryStep(state, model)
        KodiStep.MAPPING -> MappingStep(state, model)
        KodiStep.OPTIONS -> OptionsStep(state, model)
        KodiStep.IMPORTING -> {
            Text(stringResource(R.string.kodi_importing), style = MaterialTheme.typography.titleMedium)
            state.progress?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            SettingsHint(stringResource(R.string.kodi_importing_hint))
        }
        KodiStep.RESULT -> ResultStep(state, model, onDone)
    }
    state.error?.let { StatusLine(it, StatusTone.ERROR) }
}

@Composable
private fun InfoStep(model: KodiImportViewModel, onBack: () -> Unit) {
    var qr by remember { mutableStateOf(false) }
    TvActionButton(stringResource(R.string.back), onBack, icon = Icons.AutoMirrored.Filled.ArrowBack)
    Text(stringResource(R.string.kodi_info_title), style = MaterialTheme.typography.titleMedium)
    SettingsHint(stringResource(R.string.kodi_info_backup))
    SettingsHint(stringResource(R.string.kodi_info_options))
    SettingsHint(stringResource(R.string.kodi_info_same_device))
    SettingsHint(stringResource(R.string.kodi_info_mysql))
    SettingsActionRow {
        TvActionButton(stringResource(R.string.kodi_info_start), model::start, icon = Icons.AutoMirrored.Filled.ArrowForward, prominent = true)
        TvActionButton(stringResource(R.string.kodi_info_qr), { qr = true }, icon = Icons.Filled.QrCode2)
    }
    if (qr) QrCodeDialog(
        title = stringResource(R.string.kodi_info_qr),
        hint = stringResource(R.string.kodi_info_qr_hint),
        payload = KODI_BACKUP_HELP,
        onDismiss = { qr = false },
        footer = { TvActionButton(stringResource(R.string.action_close), { qr = false }) },
    )
}

@Composable
private fun PickStep(state: KodiImportState, model: KodiImportViewModel) {
    val pickUsb = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> uri?.let(model::addLocalSource) }
    TvActionButton(stringResource(R.string.back), { model.back() }, icon = Icons.AutoMirrored.Filled.ArrowBack)
    val source = state.pickSource
    if (source == null) {
        Text(stringResource(R.string.kodi_pick_title), style = MaterialTheme.typography.titleMedium)
        state.sources.forEach { candidate ->
            SettingsNavigationRow(title = candidate.name, summary = FileKinds.label(candidate.kind),
                icon = if (candidate.kind == FileKinds.LOCAL) Icons.Filled.Usb else Icons.Filled.Storage, onClick = { model.pickSource(candidate) })
        }
        SettingsNavigationRow(title = stringResource(R.string.my_media_add_usb), icon = Icons.Filled.Usb, onClick = { val _ = runCatching { pickUsb.launch(null) } })
        SettingsHint(stringResource(R.string.my_media_network_sources_hint))
        return
    }
    Text(source.name + " / " + state.pickPath.drop(1).joinToString("/") { it.second }, style = MaterialTheme.typography.titleSmall, maxLines = 2)
    if (state.loading) Text(stringResource(R.string.player_loading), style = MaterialTheme.typography.bodySmall)
    if (state.candidates.isNotEmpty()) {
        Text(stringResource(R.string.kodi_pick_found), style = MaterialTheme.typography.titleSmall)
        state.candidates.forEachIndexed { index, candidate ->
            SettingsNavigationRow(
                title = candidate.label,
                summary = stringResource(when (candidate.form) {
                    KodiBackup.Form.ADDON_FOLDER -> R.string.kodi_form_folder
                    KodiBackup.Form.ADDON_ZIP -> R.string.kodi_form_zip
                    KodiBackup.Form.RAW -> R.string.kodi_form_raw
                }) + if (index == 0 && state.candidates.size > 1) " · " + stringResource(R.string.kodi_pick_newest) else "",
                icon = if (candidate.form == KodiBackup.Form.ADDON_ZIP) Icons.Filled.Archive else Icons.Filled.Folder,
                onClick = { model.choose(candidate) },
            )
        }
    } else if (!state.loading) SettingsHint(stringResource(R.string.kodi_pick_hint))
    state.pickFolders.forEach { folder ->
        SettingsNavigationRow(title = folder.name, icon = Icons.Filled.Folder, onClick = { model.enter(folder) })
    }
}

@Composable
private fun SummaryStep(state: KodiImportState, model: KodiImportViewModel) {
    val analysis = state.analysis ?: return
    TvActionButton(stringResource(R.string.back), { model.back() }, icon = Icons.AutoMirrored.Filled.ArrowBack)
    Text(stringResource(R.string.kodi_summary_title), style = MaterialTheme.typography.titleMedium)
    Text(stringResource(R.string.kodi_summary_backup, analysis.backup.label, analysis.kodiVersion ?: "?"), style = MaterialTheme.typography.bodyMedium)
    if (analysis.profiles.size > 1) {
        val options = analysis.profiles.map { it.id.toString() to it.name }
        PlayerDropUpSelector(label = stringResource(R.string.kodi_summary_profile), value = analysis.profile.name, options = options,
            selectedKey = analysis.profile.id.toString(), dropUp = false, selectorKey = "kodi-profile",
            onSelected = { key -> key.toIntOrNull()?.let(model::chooseProfile) })
    }
    val counts = analysis.counts
    Text(listOf(
        pluralStringResource(R.plurals.my_media_movie_count, counts.movies, counts.movies),
        pluralStringResource(R.plurals.my_media_show_count, counts.shows, counts.shows),
        pluralStringResource(R.plurals.my_media_episode_count, counts.episodes, counts.episodes),
        pluralStringResource(R.plurals.my_media_album_count, counts.albums, counts.albums),
    ).joinToString(" · "), style = MaterialTheme.typography.bodyMedium)
    if (counts.watched > 0) Text(pluralStringResource(R.plurals.kodi_summary_watched, counts.watched, counts.watched), style = MaterialTheme.typography.bodySmall)
    analysis.problems.forEach { problem ->
        val (text, tone) = when (problem) {
            KodiBackupAnalyzer.Problem.MYSQL_VIDEO -> R.string.kodi_problem_mysql_video to StatusTone.ERROR
            KodiBackupAnalyzer.Problem.MYSQL_MUSIC -> R.string.kodi_problem_mysql_music to StatusTone.WARNING
            KodiBackupAnalyzer.Problem.NO_VIDEO_DATABASE -> R.string.kodi_problem_no_video to StatusTone.WARNING
            KodiBackupAnalyzer.Problem.UNSUPPORTED_VERSION -> R.string.kodi_problem_old to StatusTone.ERROR
            KodiBackupAnalyzer.Problem.NEWER_VERSION -> R.string.kodi_problem_newer to StatusTone.WARNING
            KodiBackupAnalyzer.Problem.DAMAGED -> R.string.kodi_problem_damaged to StatusTone.ERROR
            KodiBackupAnalyzer.Problem.INTERRUPTED_COPY -> R.string.kodi_problem_interrupted to StatusTone.WARNING
        }
        StatusLine(stringResource(text), tone)
    }
    if (!analysis.hasThumbnails) StatusLine(stringResource(R.string.kodi_missing_thumbnails), StatusTone.INFO)
    if (!analysis.hasSavestates) StatusLine(stringResource(R.string.kodi_missing_savestates), StatusTone.INFO)
    val canContinue = !analysis.blocking || state.importMusic || state.importGames
    SettingsActionRow {
        TvActionButton(stringResource(R.string.kodi_next), model::toMapping, enabled = canContinue, icon = Icons.AutoMirrored.Filled.ArrowForward, prominent = true)
    }
}

@Composable
private fun MappingStep(state: KodiImportState, model: KodiImportViewModel) {
    var assigning by remember { mutableStateOf<KodiRootRow?>(null) }
    TvActionButton(stringResource(R.string.back), { model.back() }, icon = Icons.AutoMirrored.Filled.ArrowBack)
    Text(stringResource(R.string.kodi_mapping_title), style = MaterialTheme.typography.titleMedium)
    SettingsHint(stringResource(R.string.kodi_mapping_hint))
    if (state.roots.any { it.target == null && it.hasCredentials }) {
        TvSettingRow(stringResource(R.string.kodi_use_credentials), stringResource(R.string.kodi_use_credentials_hint),
            state.useCredentials, model::setUseCredentials)
    }
    if (state.roots.isEmpty()) SettingsHint(stringResource(R.string.kodi_mapping_none))
    state.roots.forEach { row ->
        val type = stringResource(when (row.root.content) {
            "movies" -> R.string.my_media_type_movies
            "tvshows" -> R.string.my_media_type_shows
            "music" -> R.string.my_media_type_music
            "games" -> R.string.kodi_option_games
            else -> R.string.kodi_type_music_videos
        })
        val status = when {
            row.root.content == "musicvideos" -> stringResource(R.string.kodi_root_music_videos)
            row.root.unsupported != null -> stringResource(unsupportedText(row.root.unsupported))
            row.target != null -> state.sources.firstOrNull { it.id == row.target.sourceId }?.name.orEmpty() + " / " + displayPath(row.target.path) +
                when (row.reachable) { false -> " · " + stringResource(R.string.kodi_root_offline); else -> "" }
            else -> stringResource(R.string.kodi_root_unmapped)
        }
        SettingsNavigationRow(
            title = "${row.root.name} · $type",
            summary = if (row.root.content in setOf("music", "games")) status
                else pluralStringResource(R.plurals.kodi_root_items, row.root.items, row.root.items) + " · " + status,
            icon = Icons.Filled.Folder,
            enabled = row.root.unsupported == null && row.root.content != "musicvideos",
            onClick = { assigning = row },
        )
    }
    SettingsActionRow {
        TvActionButton(stringResource(R.string.kodi_next), model::toOptions, icon = Icons.AutoMirrored.Filled.ArrowForward, prominent = true)
    }
    assigning?.let { row ->
        AppDialog(onDismiss = { assigning = null }, title = row.root.name, footer = {
            TvActionButton(stringResource(R.string.kodi_root_skip), { model.skip(row); assigning = null }, icon = Icons.Filled.Close)
            TvActionButton(stringResource(R.string.files_cancel), { assigning = null }, modifier = androidx.compose.ui.Modifier.dialogFooterStart())
        }) {
            Text(row.root.kodiPath.replace(Regex("//[^/@]*@"), "//"), style = MaterialTheme.typography.bodySmall)
            row.suggestion?.let { suggestion ->
                SettingsNavigationRow(title = stringResource(R.string.kodi_root_create, suggestion.name),
                    summary = FileKinds.label(suggestion.kind) + " · " + suggestion.host, icon = Icons.Filled.Add,
                    onClick = { model.createSource(row); assigning = null })
            }
            state.sources.forEach { source ->
                SettingsNavigationRow(title = source.name, summary = FileKinds.label(source.kind),
                    icon = if (source.kind == FileKinds.LOCAL) Icons.Filled.Usb else Icons.Filled.Storage,
                    onClick = { model.assign(row, source); assigning = null })
            }
        }
    }
}

private fun unsupportedText(reason: KodiPathMapper.Unsupported): Int = when (reason) {
    KodiPathMapper.Unsupported.PLUGIN -> R.string.kodi_unsupported_plugin
    KodiPathMapper.Unsupported.UPNP -> R.string.kodi_unsupported_upnp
    KodiPathMapper.Unsupported.ARCHIVE -> R.string.kodi_unsupported_archive
    KodiPathMapper.Unsupported.DISC -> R.string.kodi_unsupported_disc
    else -> R.string.kodi_unsupported_other
}

@Composable
private fun OptionsStep(state: KodiImportState, model: KodiImportViewModel) {
    val analysis = state.analysis ?: return
    val context = LocalContext.current
    val options = state.options
    TvActionButton(stringResource(R.string.back), { model.back() }, icon = Icons.AutoMirrored.Filled.ArrowBack)
    Text(stringResource(R.string.kodi_options_title), style = MaterialTheme.typography.titleMedium)
    if (!analysis.blocking) {
        TvSettingRow(stringResource(R.string.my_media_type_movies), null, options.movies, { model.setOptions(options.copy(movies = it)) })
        TvSettingRow(stringResource(R.string.my_media_type_shows), null, options.shows, { model.setOptions(options.copy(shows = it)) })
        TvSettingRow(stringResource(R.string.kodi_option_watched), null, options.watched, { model.setOptions(options.copy(watched = it)) })
        TvSettingRow(stringResource(R.string.kodi_option_sets), null, options.setsAndTags, { model.setOptions(options.copy(setsAndTags = it)) })
        val pictures = (analysis.counts.movies + analysis.counts.shows) * 2L + analysis.counts.episodes
        TvSettingRow(stringResource(R.string.kodi_option_images),
            stringResource(R.string.kodi_option_images_size, Formatter.formatShortFileSize(context, pictures * ESTIMATED_PICTURE_BYTES)),
            options.images, { model.setOptions(options.copy(images = it)) })
    }
    if (analysis.musicDb != null) TvSettingRow(stringResource(R.string.my_media_type_music), null, state.importMusic, model::setImportMusic,
        enabled = KodiBackupAnalyzer.Problem.MYSQL_MUSIC !in analysis.problems)
    TvSettingRow(stringResource(R.string.kodi_option_games), stringResource(R.string.kodi_option_games_hint), state.importGames, model::setImportGames)
    if (state.libraryExists) {
        val merge = listOf("merge" to stringResource(R.string.kodi_option_merge), "replace" to stringResource(R.string.kodi_option_replace))
        val key = if (options.replace) "replace" else "merge"
        PlayerDropUpSelector(label = stringResource(R.string.kodi_option_existing), value = merge.first { it.first == key }.second, options = merge,
            selectedKey = key, dropUp = false, selectorKey = "kodi-merge", onSelected = { model.setOptions(options.copy(replace = it == "replace")) })
    }
    SettingsActionRow {
        TvActionButton(stringResource(R.string.kodi_start_import), model::runImport, icon = Icons.Filled.Check, prominent = true)
    }
}

@Composable
private fun ResultStep(state: KodiImportState, model: KodiImportViewModel, onDone: () -> Unit) {
    Text(stringResource(R.string.kodi_result_title), style = MaterialTheme.typography.titleMedium)
    state.result?.let { result ->
        Text(listOf(
            pluralStringResource(R.plurals.my_media_movie_count, result.movies, result.movies),
            pluralStringResource(R.plurals.my_media_show_count, result.shows, result.shows),
            pluralStringResource(R.plurals.my_media_episode_count, result.episodes, result.episodes),
        ).joinToString(" · "), style = MaterialTheme.typography.bodyMedium)
        if (result.watched > 0) Text(pluralStringResource(R.plurals.kodi_summary_watched, result.watched, result.watched), style = MaterialTheme.typography.bodySmall)
        if (result.images > 0) Text(pluralStringResource(R.plurals.kodi_result_images, result.images, result.images), style = MaterialTheme.typography.bodySmall)
        result.skipped.forEach { (reason, count) ->
            StatusLine(pluralStringResource(when (reason) {
                KodiVideoImporter.Skip.OUTSIDE_LIBRARY -> R.plurals.kodi_skip_outside
                KodiVideoImporter.Skip.UNMAPPED -> R.plurals.kodi_skip_unmapped
                KodiVideoImporter.Skip.UNSUPPORTED -> R.plurals.kodi_skip_unsupported
                KodiVideoImporter.Skip.MUSIC_VIDEO -> R.plurals.kodi_skip_music_videos
                KodiVideoImporter.Skip.DISC -> R.plurals.kodi_skip_disc
            }, count, count), StatusTone.INFO)
        }
    }
    state.musicResult?.let { music ->
        Text(pluralStringResource(R.plurals.my_media_album_count, music.albums, music.albums) + " · " +
            pluralStringResource(R.plurals.kodi_result_tracks, music.tracks, music.tracks), style = MaterialTheme.typography.bodyMedium)
        if (music.unmapped > 0) StatusLine(pluralStringResource(R.plurals.kodi_skip_unmapped, music.unmapped, music.unmapped), StatusTone.INFO)
    }
    state.gamesResult?.let { games ->
        Text(listOf(
            pluralStringResource(R.plurals.kodi_result_game_folders, games.folders, games.folders),
            pluralStringResource(R.plurals.kodi_result_game_saves, games.saves, games.saves),
            pluralStringResource(R.plurals.kodi_result_game_states, games.states, games.states),
        ).joinToString(" · "), style = MaterialTheme.typography.bodyMedium)
        if (games.savesKept > 0) StatusLine(pluralStringResource(R.plurals.kodi_result_saves_kept, games.savesKept, games.savesKept), StatusTone.INFO)
        if (games.unmatched > 0) StatusLine(pluralStringResource(R.plurals.kodi_result_games_unmatched, games.unmatched, games.unmatched), StatusTone.INFO)
        if (games.unsupportedCore > 0) StatusLine(pluralStringResource(R.plurals.kodi_result_games_core, games.unsupportedCore, games.unsupportedCore), StatusTone.INFO)
    }
    val complete = state.error == null && state.result?.skipped.isNullOrEmpty() &&
        (state.musicResult?.unmapped ?: 0) == 0 && state.gamesResult?.let {
            it.unmatched == 0 && it.unsupportedCore == 0 && it.unmappedFolders == 0
        } != false && state.roots.none { it.target == null } &&
        (state.result?.libraryIds?.isNotEmpty() == true || state.musicResult?.libraryId != null)
    if (complete && state.options.movies && state.options.shows && state.options.images &&
        state.options.watched && state.options.setsAndTags &&
        (state.analysis?.musicDb == null || state.importMusic) && state.importGames)
        StatusLine(stringResource(R.string.kodi_result_backup_done), StatusTone.OK)
    SettingsActionRow {
        if (state.result?.libraryIds?.isNotEmpty() == true || state.musicResult?.libraryId != null)
            TvActionButton(stringResource(R.string.kodi_result_auto_update), { model.enableAutoUpdate() }, icon = Icons.Filled.Check)
        TvActionButton(stringResource(R.string.kodi_done), onDone, prominent = true)
    }
}

private const val ESTIMATED_PICTURE_BYTES = 40L * 1024
