package com.ambient.tv.ui.settings

import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import com.ambient.tv.ui.common.dialogFooterStart
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.ambient.tv.R
import com.ambient.tv.data.local.*
import com.ambient.tv.ui.common.AppDialog
import com.ambient.tv.ui.common.SettingsActionRow
import com.ambient.tv.ui.common.SettingsSectionHeader
import com.ambient.tv.ui.common.TvActionButton
import com.ambient.tv.ui.player.*
import com.ambient.tv.ui.player.backend.*
import kotlinx.coroutines.launch

/** Edits saved Live TV defaults without changing library defaults or the running player. */
@Composable
internal fun LiveTvProfileDialog(
    initial: PlaybackOverviewSnapshot,
    save: (String, ResolutionVideoProfile?) -> Unit,
    onDismiss: () -> Unit,
) = WidthProfileDialog(initial, live = true, startResolution = "width:1280", save = save, onDismiss = onDismiss)

/**
 * Edits the saved defaults of one source width: Live TV ([live]) or library and web videos. Player,
 * output, decoder, deinterlacing and audio are set here; the saved picture filters are shown and
 * are set in the player, like the general defaults.
 */
@Composable
internal fun WidthProfileDialog(
    initial: PlaybackOverviewSnapshot,
    live: Boolean,
    startResolution: String,
    save: (String, ResolutionVideoProfile?) -> Unit,
    onDismiss: () -> Unit,
) {
    var profiles by remember { mutableStateOf(initial.profiles) }
    var resolution by remember { mutableStateOf(startResolution) }
    var section by remember { mutableStateOf("video") }
    val profileKey = if (live) "live:$resolution" else resolution
    val saved = profiles[profileKey]
    val global = profiles["all"]
    val drafts = remember { mutableMapOf<String, MutableState<ResolutionVideoProfile>>() }
    // The value each resolution opened with: only real edits create or change a profile.
    val opened = remember { mutableMapOf<String, ResolutionVideoProfile>() }
    var draft by remember(resolution) { drafts.getOrPut(resolution) { mutableStateOf(saved ?: if (!live) {
        // A new width profile inherits everything it does not set: player and output stay the
        // defaults until changed here; picture filters are saved from the player.
        ResolutionVideoProfile(rendererKey = initial.playbackBackend)
    } else profiles[resolution]?.let(::liveProfileTemplate) ?: ResolutionVideoProfile(
        // A template from the general width profile keeps its options but not its player: "auto" inherits the Tvheadend default.
        // "auto" inherits the Tvheadend default; only an explicit choice overrides it.
        rendererKey = "auto",
        // No picture filters here (set in the player): a new live profile keeps inheriting them.
        audio = initial.audio,
        mpvOutput = initial.mpvOutput, mpvDecoder = initial.mpvDecoder, vlcOutput = initial.vlcOutput,
        mpvDeinterlaceMode = global?.mpvDeinterlaceMode ?: initial.liveDeinterlaceMode,
        mpvDeinterlaceFilter = global?.mpvDeinterlaceFilter ?: initial.liveMpvDeinterlaceFilter,
        vlcDeinterlaceMode = global?.vlcDeinterlaceMode ?: initial.liveDeinterlaceMode,
        vlcDeinterlaceFilter = global?.vlcDeinterlaceFilter ?: initial.liveVlcDeinterlaceFilter,
    )) } }
    val _ = opened.getOrPut(resolution) { draft }
    // Saved on change (debounced), like every other setting; no Save button or "saved" hint.
    LaunchedEffect(resolution, draft) {
        if (draft == opened[resolution] || draft == profiles[profileKey]) return@LaunchedEffect
        kotlinx.coroutines.delay(AUTOSAVE_DEBOUNCE_MS)
        save(resolution, draft)
        profiles = profiles + (profileKey to draft)
    }
    val defaultDeinterlace = if (live) initial.liveDeinterlaceMode else "auto"
    var editorBackend by remember(resolution) { mutableStateOf(draft.rendererKey.takeIf { it != "auto" } ?: "media3") }
    val context = LocalContext.current
    val caps by VideoAccelerationRuntime.capabilities.collectAsState()
    val checking by VideoAccelerationRuntime.checking.collectAsState()
    val scope = rememberCoroutineScope()
    val route = rememberAudioRoute()
    // Same capability probe as the global audio editor: VLC offers night mode
    // wherever Android DynamicsProcessing exists. Queried off the main thread.
    val vlcNightAvailable by produceState(initialValue = false) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { VlcNightProcessing.deviceSupported }
    }
    LaunchedEffect(Unit) { VideoAccelerationRuntime.refresh(context) }
    // Missing optional engines are not offered (a stored choice still falls back to Media3).
    val renderers = listOf("media3" to "Media3", "vlc" to "VLC", "mpv" to "MPV").filter { (key, _) ->
        (key != "vlc" || com.ambient.tv.ui.player.backend.VlcBackendAvailability.isAvailable) &&
            (key != "mpv" || com.ambient.tv.ui.player.backend.MpvBackendAvailability.isAvailable)
    }
    AppDialog(onDismiss = onDismiss, title = stringResource(if (live) R.string.live_profiles_title else R.string.width_profiles_title),
        hint = stringResource(if (live) R.string.live_profiles_hint else R.string.width_profiles_hint), fillHeight = true, maxWidth = 920.dp,
        footer = {
            TvActionButton(text = stringResource(R.string.back), onClick = onDismiss, modifier = Modifier.dialogFooterStart())
        },
    ) {
        SettingsSectionHeader(
            stringResource(R.string.settings_playback_section_profile_scope),
            description = stringResource(if (live) R.string.settings_playback_scope_live_width else R.string.width_profiles_scope),
        )
        ImageChoice(R.string.live_profiles_resolution, resolution,
            (VideoResolutionClass.keys + profiles.keys.filter { it != "all" }
                .map { it.removePrefix("live:") }).distinct().map { it to VideoResolutionClass.label(it) }, description = stringResource(if (saved == null) R.string.live_profiles_inherited else R.string.live_profiles_active),) { resolution = it }
        ImageChoice(R.string.live_profiles_section, section, listOf(
            "video" to stringResource(R.string.width_profiles_section_player), "picture" to stringResource(R.string.width_profiles_picture),
            "audio" to stringResource(R.string.player_audio),
        )) { section = it }
        SettingsSectionHeader(stringResource(R.string.settings_playback_section_renderer))
        ImageChoice(R.string.live_profiles_player, draft.rendererKey,
            listOf("auto" to stringResource(if (live) R.string.live_profiles_player_inherit else R.string.player_automatic)) + renderers) {
            draft = draft.copy(rendererKey = it)
            if (it != "auto") editorBackend = it
        }
        ImageChoice(R.string.live_profiles_edit_renderer, editorBackend, renderers) { editorBackend = it }
        key(resolution, editorBackend, section) {
            if (section == "picture") {
                // Saved with the player's "Save for this width"; shown so nothing a profile sets is hidden.
                WidthProfilePicture(draft, editorBackend)
            } else if (section == "audio") {
                val audio = draft.audio ?: initial.audio
                AudioProfileEditor(audio, editorBackend, initial.audioPassthrough,
                    supportsNight = audioEditorSupportsNight(editorBackend, vlcNightAvailable),
                    selectProfile = { draft = draft.copy(audio = audio.copy(selectedProfile = it)) },
                    change = { draft = draft.copy(audio = audio.copy(profiles = audio.profiles +
                        (audio.effectiveProfile(route.profile) to it))) },
                    trackPreference = { draft = draft.copy(audio = audio.copy(tracks = it)) },
                    route = route, flatLive = true)
                ImageHint(stringResource(if (live) R.string.live_profiles_audio_inherits else R.string.width_profiles_audio_inherits))
            } else {
                RendererVideoSettings(editorBackend,
                    if (editorBackend == "mpv") draft.mpvOutput ?: initial.mpvOutput else draft.vlcOutput ?: initial.vlcOutput,
                    draft.mpvDecoder ?: initial.mpvDecoder, caps, checking, VulkanPlaybackEvidence(),
                    changeOutput = { draft = if (editorBackend == "mpv") draft.copy(mpvOutput = it) else draft.copy(vlcOutput = it) },
                    changeDecoder = { draft = draft.copy(mpvDecoder = it) },
                    checkAgain = { scope.launch { VideoAccelerationRuntime.refresh(context, force = true) } })
                // Picture filters are set in the player; saved live:* filter values stay untouched.
                if (editorBackend != "media3") {
                    SettingsSectionHeader(stringResource(R.string.image_motion))
                    val mpv = editorBackend == "mpv"
                    val mode = (if (mpv) draft.mpvDeinterlaceMode else draft.vlcDeinterlaceMode) ?: defaultDeinterlace
                    val filter = (if (mpv) draft.mpvDeinterlaceFilter else draft.vlcDeinterlaceFilter) ?: "auto"
                    ImageChoice(R.string.settings_playback_overview_live_deinterlace, mode, listOf(
                        "off" to stringResource(R.string.player_off), "auto" to stringResource(R.string.player_automatic),
                        "on" to stringResource(R.string.settings_playback_overview_yes),
                    )) { draft = if (mpv) draft.copy(mpvDeinterlaceMode = it) else draft.copy(vlcDeinterlaceMode = it) }
                    ImageChoice(R.string.settings_playback_overview_deinterlace_filter, filter,
                        DeinterlaceCatalog.methods(editorBackend).map { it.key to it.label },
                        description = if (live) stringResource(R.string.live_profiles_deinterlace_overrides) else null,) {
                        draft = if (mpv) draft.copy(mpvDeinterlaceFilter = it) else draft.copy(vlcDeinterlaceFilter = it)
                    }
                }
            }
        }
        if (saved != null) {
            SettingsSectionHeader(stringResource(R.string.settings_playback_section_profile_actions))
            SettingsActionRow {
                TvActionButton(text = stringResource(if (live) R.string.live_profiles_reset else R.string.width_profiles_reset), onClick = {
                    save(resolution, null)
                    drafts.remove(resolution)
                    opened.remove(resolution)
                    profiles = profiles - profileKey
                })
            }
        }
    }
}

/** The picture filters a width profile saved for [backend]; set in the player and shown read-only here. */
@Composable
private fun WidthProfilePicture(profile: ResolutionVideoProfile, backend: String) {
    when (backend) {
        "mpv" -> profile.mpv
        "vlc" -> profile.vlc
        else -> profile.media3
    }?.let { saved ->
        when (saved) {
            is MpvImageOptions -> MpvOverview(saved)
            is VlcImageOptions -> VlcOverview(saved)
            is Media3ImageOptions -> Media3Overview(saved)
            else -> Unit
        }
    } ?: ImageHint(stringResource(R.string.width_profiles_picture_inherited))
    ImageHint(stringResource(R.string.width_profiles_picture_hint))
}
