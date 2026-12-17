package com.ambient.tv.ui.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.AvTimer
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.Style
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.HourglassBottom
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.automirrored.filled.Subject
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import com.ambient.tv.ui.common.projectm.LocalProjectMBrowser
import com.ambient.tv.ui.common.projectm.ProjectMPresetPanel
import com.ambient.tv.ui.common.projectm.rememberProjectMBrowser
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import androidx.compose.runtime.remember
import androidx.tv.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import com.ambient.tv.R
import com.ambient.tv.data.local.seekPlaybackSettings
import com.ambient.tv.ui.player.SleepTimerConfig
import com.ambient.tv.ui.player.SleepTimerKind
import com.ambient.tv.ui.player.LocalSegmentSkipControls
import com.ambient.tv.ui.player.LiveTvPlayerPanelControls
import com.ambient.tv.ui.player.LiveTvPlayerPanelEntry
import com.ambient.tv.ui.player.PlayerOsdButtonPanelControls
import com.ambient.tv.ui.player.PlayerOsdInfoPanelControls
import com.ambient.tv.ui.player.PlayerOsdInfoPanelEntry
import com.ambient.tv.ui.player.StatisticsPanelDestination
import com.ambient.tv.ui.player.StatisticsPanelControls
import com.ambient.tv.ui.player.statisticsPanelTitle
import com.ambient.tv.ui.player.PlayerTool
import com.ambient.tv.ui.player.availablePlayerTools
import com.ambient.tv.ui.player.playerZoomChoices
import com.ambient.tv.ui.player.playbackSubtitleSelection
import com.ambient.tv.ui.player.teletextSubtitleChoice
import com.ambient.tv.ui.player.teletext.ProbeTeletextSubtitlePages
import com.ambient.tv.ui.player.teletext.TeletextUi
import com.ambient.tv.ui.player.teletext.teletextSubtitleOptions
import com.ambient.tv.ui.player.videoImagePreferences


/** Only settings pages that actually display seek policy need native capability sampling. */
internal fun playerPanelNeedsSeekSettings(panel: UnifiedPlayerPanel, advanced: Boolean): Boolean =
    panel == UnifiedPlayerPanel.SEEK || (panel == UnifiedPlayerPanel.SETTINGS && advanced)

private val missingPlayerInfoValues = setOf("—", "-", "N/A", "n/a")

internal fun visiblePlayerInfoLines(infoLines: List<Pair<String, String>>): List<Pair<String, String>> =
    infoLines.filter { (_, value) ->
        val normalized = value.trim()
        normalized.isNotEmpty() && normalized !in missingPlayerInfoValues
    }

@Composable
fun UnifiedBackendPlayerPanel(
    panel: UnifiedPlayerPanel,
    onPanelChange: (UnifiedPlayerPanel) -> Unit,
    hasVideo: Boolean,
    isLive: Boolean,
    scalingKey: String,
    aspectKey: String,
    zoomFactor: Float,
    speed: Float,
    onScalingChanged: ((String) -> Unit)?,
    onAspectChanged: ((String) -> Unit)?,
    onZoomChanged: ((Float) -> Unit)?,
    onSpeedChanged: ((Float) -> Unit)?,
    audioOptions: List<Pair<String, String>>,
    selectedAudio: String,
    onAudioSelected: (String) -> Unit,
    subtitleOptions: List<Pair<String, String>>,
    selectedSubtitle: String,
    onSubtitleSelected: (String) -> Unit,
    sleepTimer: SleepTimerConfig,
    onSleepChanged: (SleepTimerConfig) -> Unit,
    infoLines: List<Pair<String, String>>,
    /** Stream qualities (key, label); empty hides the entry. The first entry is "automatic". */
    qualityOptions: List<Pair<String, String>> = emptyList(),
    selectedQuality: String = "auto",
    onQualitySelected: ((String) -> Unit)? = null,
    youtubeQualityProfile: Boolean = false,
    rendererKey: String? = null,
    onRendererSelected: ((String, Boolean) -> Unit)? = null,
    showRenderer: Boolean = true,
    showVideo: Boolean = true,
    showAudio: Boolean = true,
    showSubtitles: Boolean = true,
    showVisualizer: Boolean = false,
    /** A player with its own visualizer setting (Spotify); others switch the shared one. */
    visualizerModeChoice: AudioVisualizerModeChoice? = null,
    /** The engine draws the spectrum visualizer (mpv does not). */
    visualizerSpectrum: Boolean = true,
    settingsExtrasTitle: String? = null,
    hasVideoExtras: Boolean = false,
    videoExtrasTitle: String? = null,
    audioExtrasTitle: String? = null,
    audioSession: com.ambient.tv.ui.player.AudioSession? = null,
    onDeinterlaceChanged: ((String, String) -> Unit)? = null,
    settingsExtras: @Composable ColumnScope.() -> Unit = {},
    videoExtras: @Composable ColumnScope.() -> Unit = {},
    audioExtras: @Composable ColumnScope.() -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val displayLocale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
    val displayedAudioOptions = remember(audioOptions, displayLocale) {
        audioOptions.map { (id, label) ->
            id to com.ambient.tv.ui.player.expandAudioLanguageCodes(label, displayLocale)
        }
    }
    val needsSubtitles = panel == UnifiedPlayerPanel.SETTINGS || panel == UnifiedPlayerPanel.SUBTITLES
    val teletextOptions = if (needsSubtitles && isLive) teletextSubtitleOptions() else emptyList()
    val subtitleSelection = if (needsSubtitles) {
        val choice = TeletextUi.subtitleChoice
        val offLabel = stringResource(R.string.player_subtitles_off)
        remember(subtitleOptions, selectedSubtitle, teletextOptions, choice, offLabel) {
            playbackSubtitleSelection(
                nativeOptions = subtitleOptions,
                selectedNative = selectedSubtitle,
                teletextOptions = teletextOptions,
                teletextChoice = choice,
                offLabel = offLabel,
            )
        }
    } else null
    val subtitleSummary = subtitleSelection?.let { selection ->
        selection.options.first { it.first == selection.selectedKey }.second
    }.orEmpty()
    val teletextSelected = subtitleSelection?.let { teletextSubtitleChoice(it.selectedKey) != null } == true
    // One way to pick a subtitle, for the subtitle list and the quick-change tile alike.
    val selectSubtitle: (String) -> Unit = { key ->
        val teletextChoice = teletextSubtitleChoice(key)
        if (teletextChoice != null) {
            TeletextUi.setSubtitleChoice(context, teletextChoice)
        } else {
            com.ambient.tv.ui.player.BackgroundPlaybackSession.manualSubtitleSelection(key)
            onSubtitleSelected(key)
        }
    }
    val toolHandle = com.ambient.tv.ui.player.BackgroundPlaybackSession.activeHandle()
    val toolMetadata = if (panel == UnifiedPlayerPanel.SETTINGS || panel == UnifiedPlayerPanel.TOOLS ||
        panel == UnifiedPlayerPanel.SUBTITLES) {
        remember {
            com.ambient.tv.ui.player.BackgroundPlaybackSession.snapshot.map { it.metadata }.distinctUntilChanged()
        }.collectAsState(initial = com.ambient.tv.ui.player.BackgroundPlaybackSession.snapshot.value.metadata).value
    } else null
    val activeRendererKey = if (panel == UnifiedPlayerPanel.SETTINGS) {
        remember {
            com.ambient.tv.ui.player.BackgroundPlaybackSession.snapshot.map { it.backend }.distinctUntilChanged()
        }.collectAsState(initial = com.ambient.tv.ui.player.BackgroundPlaybackSession.snapshot.value.backend).value
    } else ""
    val rendererPreviewKey = com.ambient.tv.ui.player.playbackPanelRendererPreview(activeRendererKey, rendererKey)
    val toolBookmarkKey = remember(toolMetadata) { com.ambient.tv.ui.player.PlaybackBookmarks.keyFor(toolMetadata) }
    val tools = remember(hasVideo, isLive, toolHandle != null, toolBookmarkKey != null) {
        availablePlayerTools(hasVideo, isLive, toolHandle != null, toolBookmarkKey != null)
    }
    val preferences = remember(context) { videoImagePreferences(context) }
    val settingsLevel = com.ambient.tv.ui.common.SettingsLevels.current(preferences)
    val advancedLevel = settingsLevel.shows(com.ambient.tv.ui.common.SettingsLevel.ADVANCED)
    // Native canSeekNow is not necessarily observable. Preserve the existing raw tick
    // refresh on the two pages that display this capability, not every open panel.
    // Seeking and resuming are everyday settings: listed at every level.
    val needsSeekSettings = playerPanelNeedsSeekSettings(panel, advanced = true)
    val seekSettings = if (needsSeekSettings) {
        remember(preferences) {
            preferences.changes().map { preferences.seekPlaybackSettings() }.distinctUntilChanged()
        }.collectAsState(initial = preferences.seekPlaybackSettings()).value
    } else null
    val resumeCapabilities = if (needsSeekSettings) {
        remember {
            kotlinx.coroutines.flow.combine(
                com.ambient.tv.ui.player.BackgroundPlaybackSession.snapshot,
                com.ambient.tv.livetv.LiveTimeshift.anchor,
            ) { _, _ -> com.ambient.tv.ui.player.BackgroundPlaybackSession.resumeCapabilities() }.distinctUntilChanged()
        }.collectAsState(initial = com.ambient.tv.ui.player.BackgroundPlaybackSession.resumeCapabilities()).value
    } else com.ambient.tv.ui.player.PlaybackResumeCapabilities()
    val canConfigureSeek = resumeCapabilities.pauseRewind || resumeCapabilities.savedResumeRewind
    val navigation = LocalPlayerPanelNavigation.current
    val segmentSkip = LocalSegmentSkipControls.current
    // Back follows the click path: a level opened straight from the action bar closes the panel.
    val back: () -> Unit = {
        navigation?.back(panel) ?: onPanelChange(when (panel) {
            UnifiedPlayerPanel.SETTINGS -> UnifiedPlayerPanel.NONE
            UnifiedPlayerPanel.OSD_BUTTONS, UnifiedPlayerPanel.PERFORMANCE -> UnifiedPlayerPanel.OSD_INFO
            UnifiedPlayerPanel.YOUTUBE_DESIRED_QUALITY -> UnifiedPlayerPanel.YOUTUBE_QUALITY
            else -> UnifiedPlayerPanel.SETTINGS
        })
    }
    when (panel) {
        // The details dialog is drawn by the player panel host, not as a settings page.
        UnifiedPlayerPanel.NONE, UnifiedPlayerPanel.DETAILS, UnifiedPlayerPanel.GAME -> Unit
        UnifiedPlayerPanel.SETTINGS -> UnifiedPlayerSidePanel(
            title = stringResource(R.string.player_playback_settings),
            modifier = modifier,
            onBack = back,
            footerStart = {
                // Always reachable beside Back, even when the settings list is scrolled.
                // No visible long label in the narrow footer; the full label is available
                // to accessibility, and only this selector wraps instead of truncating.
                PlayerDropUpSelector(
                    label = stringResource(R.string.settings_level),
                    value = stringResource(settingsLevel.labelRes),
                    options = com.ambient.tv.ui.common.SettingsLevel.entries.map { it.key to stringResource(it.labelRes) },
                    selectedKey = settingsLevel.key,
                    modifier = (Modifier.fillMaxWidth()).describesSetting(stringResource(R.string.about_settings_level)),
                    compactFooter = true,
                    onSelected = { key ->
                        com.ambient.tv.ui.common.SettingsLevels.set(preferences, com.ambient.tv.ui.common.SettingsLevel.fromKey(key))
                    },
                )
            },
        ) {
            // "Quick change": the values changed most while watching; OK steps to the next value,
            // the full choice stays one level down (Picture, Audio, Subtitles).
            val scalingLabels = listOf(
                "fit" to stringResource(R.string.player_fit_screen),
                "zoom" to stringResource(R.string.player_fill_screen),
                "stretch" to stringResource(R.string.player_stretch),
            )
            val audioTileLabel = stringResource(R.string.player_quick_audio)
            val subtitleTileLabel = stringResource(R.string.player_subtitles)
            val formatTileLabel = stringResource(R.string.player_quick_format)
            val speedTileLabel = stringResource(R.string.player_speed)
            val defaultTrack = stringResource(R.string.player_default_track)
            PlayerQuickTiles(buildList {
                if (showAudio && displayedAudioOptions.size > 1) add(PlayerQuickTile(audioTileLabel,
                    displayedAudioOptions.firstOrNull { it.first == selectedAudio }?.second ?: defaultTrack) {
                    onAudioSelected(nextQuickValue(displayedAudioOptions.map { it.first }, selectedAudio))
                })
                subtitleSelection?.takeIf { showSubtitles && it.options.size > 1 }?.let { selection ->
                    add(PlayerQuickTile(subtitleTileLabel, subtitleSummary) {
                        selectSubtitle(nextQuickValue(selection.options.map { it.first }, selection.selectedKey))
                    })
                }
                if (showVideo && hasVideo && onScalingChanged != null && aspectKey == "auto") add(PlayerQuickTile(formatTileLabel,
                    scalingLabels.firstOrNull { it.first == scalingKey }?.second ?: scalingLabels.first().second) {
                    onScalingChanged(nextQuickValue(scalingLabels.map { it.first }, scalingKey))
                })
                if (!isLive && onSpeedChanged != null) add(PlayerQuickTile(speedTileLabel, quickSpeedLabel(speed)) {
                    onSpeedChanged(nextQuickSpeed(speed))
                })
            })
            if (showVideo && hasVideo) {
                PlayerPanelEntry(
                    icon = Icons.Filled.Movie,
                    title = stringResource(R.string.player_video),
                    value = videoSummary(scalingKey, aspectKey, zoomFactor, speed, isLive, rendererPreviewKey),
                    onClick = { onPanelChange(UnifiedPlayerPanel.VIDEO) },
                )
            }
            if (!hasVideo && showRenderer && rendererKey != null && onRendererSelected != null) {
                PlayerPanelEntry(
                    icon = Icons.Filled.Memory,
                    title = stringResource(R.string.player_renderer),
                    value = com.ambient.tv.ui.player.rendererLabel(rendererKey),
                    onClick = { onPanelChange(UnifiedPlayerPanel.RENDERER) },
                )
            }
            if (hasVideo && youtubeQualityProfile) {
                PlayerPanelEntry(
                    icon = Icons.Filled.HighQuality,
                    title = stringResource(R.string.player_quality),
                    value = qualityOptions.firstOrNull { it.first == selectedQuality }?.second ?: qualityOptions.firstOrNull()?.second.orEmpty(),
                    onClick = { onPanelChange(UnifiedPlayerPanel.YOUTUBE_QUALITY) },
                )
            } else if (hasVideo && qualityOptions.size > 1 && onQualitySelected != null) {
                PlayerDropUpSelector(
                    icon = Icons.Filled.HighQuality,
                    label = stringResource(R.string.player_quality),
                    value = qualityOptions.firstOrNull { it.first == selectedQuality }?.second ?: qualityOptions.first().second,
                    options = qualityOptions,
                    selectedKey = selectedQuality,
                    onSelected = onQualitySelected, modifier = androidx.compose.ui.Modifier.describesSetting(stringResource(R.string.about_player_quality)))
            }
            if (showAudio) {
                PlayerPanelEntry(
                    icon = Icons.AutoMirrored.Filled.VolumeUp,
                    title = stringResource(R.string.player_audio),
                    value = displayedAudioOptions.firstOrNull { it.first == selectedAudio }?.second ?: stringResource(R.string.player_default_track),
                    onClick = { onPanelChange(UnifiedPlayerPanel.AUDIO) },
                )
            }
            if (showSubtitles || teletextOptions.isNotEmpty()) {
                PlayerPanelEntry(
                    icon = Icons.Filled.Subtitles,
                    title = stringResource(R.string.player_subtitles),
                    value = subtitleSummary,
                    onClick = { onPanelChange(UnifiedPlayerPanel.SUBTITLES) },
                )
            }
            if (isLive) {
                LiveTvPlayerPanelEntry(onOpen = { onPanelChange(UnifiedPlayerPanel.LIVE_TV) })
            }
            // Saved settings (per video, season, series, width) are listed at every level.
            if (hasVideo) {
                val savedLayers = com.ambient.tv.ui.player.rememberSavedPlaybackLayerCount()
                PlayerPanelEntry(
                    icon = Icons.Filled.Save,
                    title = stringResource(R.string.playback_profile_actions),
                    value = when (savedLayers) {
                        0 -> stringResource(R.string.playback_profile_summary)
                        1 -> stringResource(R.string.playback_profile_layers_one)
                        else -> stringResource(R.string.playback_profile_layers_many, savedLayers)
                    },
                    onClick = { onPanelChange(UnifiedPlayerPanel.CONFIGURATION) },
                )
            }
            // Sections: picture and sound first (no heading), then how playback runs, the next
            // title, source extras, and everything else. Every heading has at least one row.
            val introSkip = segmentSkip?.onIntroModeChanged != null && segmentSkip.hasIntro
            val creditsSkip = segmentSkip?.onCreditsModeChanged != null && segmentSkip.hasCredits
            if (canConfigureSeek || introSkip || creditsSkip) RightPanelSectionTitle(stringResource(R.string.player_panel_section_flow))
            if (canConfigureSeek) {
                PlayerPanelEntry(
                    icon = Icons.Filled.Replay,
                    title = stringResource(R.string.settings_seek_page_title),
                    value = seekPlaybackSettingsSummary(checkNotNull(seekSettings), resumeCapabilities.pauseRewind, resumeCapabilities.savedResumeRewind),
                    onClick = { onPanelChange(UnifiedPlayerPanel.SEEK) },
                )
            }
            segmentSkip?.onIntroModeChanged?.takeIf { segmentSkip.hasIntro }?.let { onChanged ->
                PlayerDropUpSelector(
                    icon = Icons.Filled.FastForward,
                    label = stringResource(R.string.settings_intro_skip),
                    value = skipModeLabel(segmentSkip.introMode, intro = true),
                    options = skipModeOptions(intro = true),
                    selectedKey = segmentSkip.introMode,
                    onSelected = onChanged, modifier = androidx.compose.ui.Modifier.describesSetting(stringResource(R.string.about_settings_intro_skip)))
            }
            segmentSkip?.onCreditsModeChanged?.takeIf { segmentSkip.hasCredits }?.let { onChanged ->
                PlayerDropUpSelector(
                    icon = Icons.Filled.SkipNext,
                    label = stringResource(R.string.settings_credits_skip),
                    value = skipModeLabel(segmentSkip.creditsMode, intro = false),
                    options = skipModeOptions(intro = false),
                    selectedKey = segmentSkip.creditsMode,
                    onSelected = onChanged, modifier = androidx.compose.ui.Modifier.describesSetting(stringResource(R.string.about_settings_credits_skip)))
            }
            com.ambient.tv.ui.player.LocalNextUpControls.current?.let { nextUp -> NextUpPanelSelectors(nextUp) }
            settingsExtrasTitle?.let { RightPanelSectionTitle(it) }
            settingsExtras()
            RightPanelSectionTitle(stringResource(R.string.player_panel_section_more))
            if (tools.isNotEmpty() && advancedLevel) {
                PlayerPanelEntry(
                    icon = Icons.Filled.Build,
                    title = stringResource(R.string.player_tools),
                    value = toolsSummary(tools),
                    onClick = { onPanelChange(UnifiedPlayerPanel.TOOLS) },
                )
            }
            val visualizerChoice = if (showVisualizer) visualizerModeChoice ?: rememberSharedAudioVisualizerModeChoice(visualizerSpectrum) else null
            visualizerChoice?.let { AudioVisualizerModeSelector(it) }
            // Presets exist only for projectM and Shadertoy; the entry follows a live mode switch.
            if (visualizerChoice != null && advancedLevel &&
                visualizerChoice.mode in setOf("projectm", com.ambient.tv.ui.common.shadertoy.SHADERTOY_MODE)) {
                PlayerPanelEntry(
                    icon = Icons.Filled.GraphicEq,
                    title = stringResource(R.string.player_visualizer),
                    value = if (com.ambient.tv.ui.common.shadertoy.LocalShadertoyBrowser.current != null) "Shadertoy"
                        else stringResource(R.string.settings_projectm_title),
                    onClick = { onPanelChange(UnifiedPlayerPanel.VISUALIZER) },
                )
            }
            PlayerOsdInfoPanelEntry(
                audioSession = audioSession,
                hasVideo = hasVideo && audioSession?.audioOnly != true,
                onOpen = { onPanelChange(UnifiedPlayerPanel.OSD_INFO) },
            )
            // The final two entries stay at the bottom of the scrollable root settings,
            // never in subpage headers. Sleep is useful here even if its OSD chip is shown.
            PlayerPanelEntry(
                icon = Icons.Filled.Bedtime,
                title = stringResource(R.string.player_sleep_timer),
                value = stringResource(if (sleepTimer.kind == SleepTimerKind.OFF) R.string.player_off else R.string.player_on),
                onClick = { onPanelChange(UnifiedPlayerPanel.SLEEP) },
            )
            if (com.ambient.tv.ui.player.LocalPlayerChromeState.current?.detail?.value != null) {
                PlayerPanelEntry(
                    icon = Icons.Outlined.Info,
                    title = stringResource(R.string.player_details),
                    value = "",
                    onClick = { onPanelChange(UnifiedPlayerPanel.DETAILS) },
                )
            }
            // The scope selector lives in the fixed footer, not at the end of the list.
        }
        UnifiedPlayerPanel.PERFORMANCE -> {
            val page = navigation?.externalPage as? StatisticsPanelDestination
            if (page == null) {
                UnifiedPlayerSidePanel(
                    title = stringResource(R.string.performance_osd_title), modifier = modifier, onBack = back,
                ) {
                    com.ambient.tv.ui.performance.PerformanceOsdControls(onShowNow = { navigation?.close() ?: onPanelChange(UnifiedPlayerPanel.NONE) })
                }
            } else androidx.compose.runtime.key(page) {
                val statsNavigation = requireNotNull(navigation)
                val available = com.ambient.tv.ui.player.statisticsPanelCards(hasVideo && audioSession?.audioOnly == false, game = false)
                androidx.compose.runtime.LaunchedEffect(page, available) {
                    if (page.kind != null && page.kind !in available) {
                        // A track/renderer handoff can remove video while a video-card child is open.
                        while (statsNavigation.panel == UnifiedPlayerPanel.PERFORMANCE) {
                            val current = statsNavigation.externalPage as? StatisticsPanelDestination ?: break
                            if (current.kind == null || current.kind in available) break
                            statsNavigation.backStatistics(current)
                        }
                    }
                }
                UnifiedPlayerSidePanel(
                    title = statisticsPanelTitle(page), modifier = modifier,
                    onBack = { statsNavigation.backStatistics(page) },
                ) {
                    StatisticsPanelControls(
                        preferences, page, audioSession, hasVideo,
                        onOpen = statsNavigation::openStatistics, onShowNow = statsNavigation::close,
                        onUnavailable = { statsNavigation.backStatistics(page) },
                    )
                }
            }
        }
        UnifiedPlayerPanel.SEEK -> UnifiedPlayerSidePanel(
            title = stringResource(R.string.settings_seek_page_title),
            modifier = modifier,
            onBack = back,
        ) {
            if (canConfigureSeek) SeekPlaybackSettingsControls(
                settings = checkNotNull(seekSettings),
                onSeekJumpChanged = { preferences.bigSeekJumpSeconds = it },
                onPauseRewindChanged = { preferences.pauseRewindSeconds = it },
                onMinPauseChanged = { preferences.pauseRewindMinPauseSeconds = it },
                onResumeRewindChanged = { preferences.resumeRewindSeconds = it },
                onWatchedThresholdChanged = { preferences.watchedThresholdPercent = it },
                onResumeIgnoreEndChanged = { preferences.resumeIgnoreEndPercent = it },
                playbackPanel = true,
                showPauseRewind = resumeCapabilities.pauseRewind,
                showSavedResumeRewind = resumeCapabilities.savedResumeRewind,
            )
        }
        UnifiedPlayerPanel.OSD_INFO -> UnifiedPlayerSidePanel(
            title = stringResource(R.string.player_osd_info),
            modifier = modifier,
            onBack = back,
        ) {
            PlayerOsdInfoPanelControls(
                audioSession = audioSession,
                hasVideo = hasVideo && audioSession?.audioOnly != true,
                onOpenButtons = { onPanelChange(UnifiedPlayerPanel.OSD_BUTTONS) },
                onOpenStatistics = {
                    if (navigation != null) navigation.openStatistics(StatisticsPanelDestination())
                    else onPanelChange(UnifiedPlayerPanel.PERFORMANCE)
                },
            )
        }
        UnifiedPlayerPanel.LIVE_TV -> UnifiedPlayerSidePanel(
            title = stringResource(R.string.settings_live_tv_title),
            modifier = modifier,
            onBack = back,
        ) {
            if (isLive) LiveTvPlayerPanelControls()
        }
        UnifiedPlayerPanel.CONFIGURATION -> UnifiedPlayerSidePanel(
            title = stringResource(R.string.playback_profile_actions),
            modifier = modifier,
            onBack = back,
        ) {
            com.ambient.tv.ui.player.PlaybackProfileControls(onRendererSelected)
        }
        UnifiedPlayerPanel.YOUTUBE_QUALITY -> UnifiedPlayerSidePanel(
            title = stringResource(R.string.player_quality),
            modifier = modifier,
            onBack = back,
        ) {
            if (youtubeQualityProfile) {
                val videoLabel = stringResource(R.string.player_video)
                val current = infoLines.firstOrNull { it.first == videoLabel }?.second
                if (!current.isNullOrBlank()) {
                    RightPanelSectionTitle(stringResource(R.string.youtube_current_playback))
                    Text(current, style = MaterialTheme.typography.bodyMedium)
                }
                if (qualityOptions.size > 1 && onQualitySelected != null) {
                    PlayerDropUpSelector(
                        icon = Icons.Filled.HighQuality,
                        label = stringResource(R.string.youtube_current_quality),
                        value = qualityOptions.firstOrNull { it.first == selectedQuality }?.second ?: qualityOptions.first().second,
                        options = qualityOptions,
                        selectedKey = selectedQuality,
                        onSelected = onQualitySelected, modifier = androidx.compose.ui.Modifier.describesSetting(stringResource(R.string.about_player_quality)))
                }
                PlayerPanelEntry(
                    icon = Icons.Filled.HighQuality,
                    title = stringResource(R.string.youtube_desired_quality),
                    value = stringResource(R.string.youtube_quality_future_videos),
                    onClick = { onPanelChange(UnifiedPlayerPanel.YOUTUBE_DESIRED_QUALITY) },
                )
            }
        }
        UnifiedPlayerPanel.YOUTUBE_DESIRED_QUALITY -> UnifiedPlayerSidePanel(
            title = stringResource(R.string.youtube_desired_quality),
            modifier = modifier,
            onBack = back,
        ) {
            if (youtubeQualityProfile) com.ambient.tv.ui.youtube.YouTubeDesiredQualityControls(preferences)
        }
        UnifiedPlayerPanel.RENDERER,
        UnifiedPlayerPanel.VIDEO,
        UnifiedPlayerPanel.VIDEO_SECTION,
        UnifiedPlayerPanel.VIDEO_SVP,
        UnifiedPlayerPanel.VIDEO_SVP_ADVANCED,
        UnifiedPlayerPanel.VIDEO_SVP_EXPERIMENTAL,
        UnifiedPlayerPanel.VIDEO_SMOOTHING -> if (!hasVideo) UnifiedPlayerSidePanel(
            title = stringResource(R.string.player_renderer),
            modifier = modifier,
            onBack = back,
        ) {
            // Audio-only: picture options do not apply, only the engine choice does.
            if (showRenderer && rendererKey != null && onRendererSelected != null) {
                com.ambient.tv.ui.player.PlayerRendererSelector(rendererKey, onRendererSelected)
            }
        } else UnifiedPlayerSidePanel(
            // The list of areas, or one area titled with its name.
            title = when (panel) {
                UnifiedPlayerPanel.VIDEO_SECTION ->
                    stringResource(com.ambient.tv.ui.player.videoSectionTitle(navigation?.videoState?.section.orEmpty()))
                UnifiedPlayerPanel.VIDEO_SVP -> stringResource(R.string.svp_title)
                UnifiedPlayerPanel.VIDEO_SVP_ADVANCED -> stringResource(R.string.svp_advanced_title)
                UnifiedPlayerPanel.VIDEO_SVP_EXPERIMENTAL -> stringResource(R.string.svp_experimental_title)
                UnifiedPlayerPanel.VIDEO_SMOOTHING -> stringResource(R.string.mpv_smoothing)
                else -> stringResource(R.string.player_video_settings)
            },
            modifier = modifier,
            onBack = back,
        ) {
            if (panel == UnifiedPlayerPanel.VIDEO || panel == UnifiedPlayerPanel.RENDERER) com.ambient.tv.ui.player.HdrMedia3Hint()
            com.ambient.tv.ui.player.PlayerVideoSettingsGroups(
                sectionView = panel != UnifiedPlayerPanel.VIDEO && panel != UnifiedPlayerPanel.RENDERER,
                subPage = when (panel) {
                    UnifiedPlayerPanel.VIDEO_SVP -> "svp"
                    UnifiedPlayerPanel.VIDEO_SVP_ADVANCED -> "svp_advanced"
                    UnifiedPlayerPanel.VIDEO_SVP_EXPERIMENTAL -> "svp_experimental"
                    UnifiedPlayerPanel.VIDEO_SMOOTHING -> "smoothing"
                    else -> null
                },
                onOpenSubPage = { page ->
                    onPanelChange(when (page) {
                        "svp_advanced" -> UnifiedPlayerPanel.VIDEO_SVP_ADVANCED
                        "svp_experimental" -> UnifiedPlayerPanel.VIDEO_SVP_EXPERIMENTAL
                        "smoothing" -> UnifiedPlayerPanel.VIDEO_SMOOTHING
                        else -> UnifiedPlayerPanel.VIDEO_SVP
                    })
                },
                onOpenSection = { onPanelChange(UnifiedPlayerPanel.VIDEO_SECTION) },
                motionSummary = if (!isLive && onSpeedChanged != null && kotlin.math.abs(speed - 1f) >= .01f) "${speed}×" else null,
                isLive = isLive,
                rendererKey = rendererKey,
                onRendererSelected = onRendererSelected,
                showRenderer = showRenderer,
                onDeinterlaceChanged = onDeinterlaceChanged,
                hasPresentationControls = onScalingChanged != null || onAspectChanged != null || onZoomChanged != null,
                hasPlaybackControls = !isLive && onSpeedChanged != null,
                presentationControls = {
                    if (onScalingChanged != null && aspectKey == "auto") {
                        PlayerDropUpSelector(
                            label = stringResource(R.string.player_scaling_mode),
                            value = when (scalingKey) {
                                "zoom" -> stringResource(R.string.player_fill_screen)
                                "stretch" -> stringResource(R.string.player_stretch)
                                else -> stringResource(R.string.player_fit_screen)
                            },
                            options = listOf(
                                "fit" to stringResource(R.string.player_fit_screen),
                                "zoom" to stringResource(R.string.player_fill_screen),
                                "stretch" to stringResource(R.string.player_stretch),
                            ),
                            selectedKey = scalingKey,
                            onSelected = onScalingChanged, modifier = androidx.compose.ui.Modifier.describesSetting(stringResource(R.string.about_player_scaling_mode)))
                    }
                    if (onAspectChanged != null) {
                        PlayerDropUpSelector(
                            label = stringResource(R.string.player_aspect_ratio),
                            value = if (aspectKey == "auto") stringResource(R.string.player_aspect_auto) else aspectKey,
                            options = listOf(
                                "auto" to stringResource(R.string.player_aspect_auto),
                                "16:9" to "16:9",
                                "4:3" to "4:3",
                                "21:9" to "21:9",
                            ),
                            selectedKey = aspectKey,
                            onSelected = { key ->
                                if (key != "auto") {
                                    onScalingChanged?.invoke("fit")
                                    onZoomChanged?.invoke(1f)
                                }
                                onAspectChanged(key)
                            }, modifier = androidx.compose.ui.Modifier.describesSetting(stringResource(R.string.about_player_aspect_ratio)))
                    }
                    if (aspectKey != "auto") {
                        Text(
                            stringResource(R.string.player_forced_aspect_hint),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    if (onZoomChanged != null && aspectKey == "auto") {
                        val zoomChoices = playerZoomChoices(zoomFactor)
                        PlayerDropUpSelector(
                            label = stringResource(R.string.player_zoom_level),
                            value = zoomChoices.value,
                            options = zoomChoices.options,
                            selectedKey = zoomChoices.selectedKey,
                            onSelected = { onZoomChanged(it.toFloatOrNull() ?: 1f) }, modifier = androidx.compose.ui.Modifier.describesSetting(stringResource(R.string.about_player_zoom_level)))
                        if (com.ambient.tv.ui.mobile.LocalHandheldUi.current) {
                            PlayerDropUpSelector(
                                label = stringResource(R.string.handheld_video_reset_crop),
                                value = stringResource(R.string.handheld_video_reset_crop),
                                options = listOf("reset" to stringResource(R.string.handheld_video_reset_crop)),
                                selectedKey = "",
                                onSelected = { onScalingChanged?.invoke("fit"); onZoomChanged(1f) }, modifier = androidx.compose.ui.Modifier.describesSetting(stringResource(R.string.about_handheld_video_reset_crop)))
                        }
                    }
                },
                playbackControls = {
                    if (!isLive && onSpeedChanged != null) {
                        PlayerDropUpSelector(
                            icon = Icons.Filled.Speed,
                            label = stringResource(R.string.player_speed),
                            value = if (kotlin.math.abs(speed - 1f) < .01f) "1×" else "${speed}×",
                            options = listOf("0.5" to "0.5×", "0.75" to "0.75×", "1.0" to "1×", "1.25" to "1.25×", "1.5" to "1.5×", "2.0" to "2×"),
                            selectedKey = speed.toString(),
                            onSelected = { it.toFloatOrNull()?.let(onSpeedChanged) }, modifier = androidx.compose.ui.Modifier.describesSetting(stringResource(R.string.about_player_speed)))
                    }
                },
                hasOutputExtras = hasVideoExtras || videoExtrasTitle != null,
                outputExtras = {
                    videoExtrasTitle?.let { RightPanelSectionTitle(it) }
                    videoExtras()
                },
            )
            // Under the picture areas: keep these values for more than this video, or drop what was
            // remembered for it (the same actions as on the saved-settings page).
            if (panel == UnifiedPlayerPanel.VIDEO) PictureRememberActions(
                onApplyMore = { onPanelChange(UnifiedPlayerPanel.CONFIGURATION) },
                onRendererSelected = onRendererSelected,
            )
        }
        UnifiedPlayerPanel.AUDIO, UnifiedPlayerPanel.AUDIO_SECTION, UnifiedPlayerPanel.AUDIO_CODECS -> UnifiedPlayerSidePanel(
            title = stringResource(if (panel == UnifiedPlayerPanel.AUDIO) R.string.player_audio
                else com.ambient.tv.ui.player.audioSectionTitle(if (panel == UnifiedPlayerPanel.AUDIO_CODECS) "codecs" else navigation?.audioState?.section ?: "output")),
            modifier = modifier,
            onBack = back,
        ) {
            if (panel == UnifiedPlayerPanel.AUDIO) PlayerDropUpSelector(
                icon = Icons.Filled.Audiotrack,
                label = stringResource(R.string.player_audio_track_title),
                value = displayedAudioOptions.firstOrNull { it.first == selectedAudio }?.second ?: stringResource(R.string.player_default_track),
                options = displayedAudioOptions,
                selectedKey = selectedAudio,
                // The drop-up closes itself and restores focus to the track row.
                // Leaving AUDIO here returns to its parent settings (or closes a direct AUDIO
                // panel), forcing the viewer to reopen audio settings after each track change.
                onSelected = onAudioSelected, modifier = androidx.compose.ui.Modifier.describesSetting(stringResource(R.string.about_player_audio_track_title)))
            val state = navigation?.audioState ?: remember { VideoPanelState().apply { section = "output" } }
            androidx.compose.runtime.CompositionLocalProvider(LocalVideoPanelState provides state) {
                audioSession?.let { session ->
                    com.ambient.tv.ui.player.AudioControls(session,
                        section = when (panel) {
                            UnifiedPlayerPanel.AUDIO_CODECS -> "codecs"
                            UnifiedPlayerPanel.AUDIO_SECTION -> state.section
                            else -> null
                        },
                        onOpenSection = { section ->
                            if (section == "codecs") onPanelChange(UnifiedPlayerPanel.AUDIO_CODECS)
                            else {
                                state.section = section
                                onPanelChange(UnifiedPlayerPanel.AUDIO_SECTION)
                            }
                        },
                    )
                }
            }
            if (panel == UnifiedPlayerPanel.AUDIO) {
                audioExtrasTitle?.let { RightPanelSectionTitle(it) }
                audioExtras()
            }
        }
        UnifiedPlayerPanel.SUBTITLES -> UnifiedPlayerSidePanel(
            title = stringResource(R.string.player_subtitles),
            modifier = modifier,
            onBack = back,
        ) {
            if (isLive) ProbeTeletextSubtitlePages()
            val selection = checkNotNull(subtitleSelection)
            PlayerDropUpSelector(
                icon = Icons.Filled.Subtitles,
                label = stringResource(R.string.player_subtitles),
                value = subtitleSummary,
                options = selection.options,
                selectedKey = selection.selectedKey,
                onSelected = { key ->
                    selectSubtitle(key)
                    back()
                }, modifier = androidx.compose.ui.Modifier.describesSetting(stringResource(R.string.about_player_subtitles)))
            // OpenSubtitles.com, when a key is set and the title can be searched (movies/episodes, direct play).
            com.ambient.tv.ui.player.OnlineSubtitleSearchButton(toolMetadata?.subtitleSearch, onLoaded = back)
            // Availability depends only on the subtitle tracks, not the playback position.
            val syncAvailable = remember(toolMetadata?.subtitleTracks) {
                val syncTarget = com.ambient.tv.ui.player.SubtitleAutoSync.target(toolMetadata)
                syncTarget != null && com.ambient.tv.ui.player.SubtitleAutoSync.references(toolMetadata, syncTarget).isNotEmpty()
            }
            if (syncAvailable) {
                val syncing = com.ambient.tv.ui.player.SubtitleAutoSync.running
                PlayerPanelEntry(
                    icon = Icons.Filled.Sync,
                    title = stringResource(R.string.subtitle_sync_auto),
                    value = stringResource(if (syncing) R.string.subtitle_sync_running else R.string.subtitle_sync_auto_value),
                    onClick = { if (!syncing) com.ambient.tv.ui.player.PlayerToolsWork.scope.launch { com.ambient.tv.ui.player.SubtitleAutoSync.run() } },
                )
            }
            // MPV and VLC timing applies to native tracks, not the app's teletext overlay.
            (com.ambient.tv.ui.player.BackgroundPlaybackSession.activeHandle() as? com.ambient.tv.ui.player.SubtitleDelayTarget)
                ?.takeUnless { teletextSelected }?.let { target ->
                NativeSubtitleDelaySelector(target)
                Text(stringResource(R.string.subtitle_delay_hint), style = MaterialTheme.typography.bodySmall)
            }
        }
        UnifiedPlayerPanel.TOOLS -> UnifiedPlayerSidePanel(
            title = stringResource(R.string.player_tools),
            modifier = modifier,
            onBack = back,
        ) {
            val handle = toolHandle
            val title = toolMetadata?.title
            if (PlayerTool.AB_REPEAT in tools && handle != null) {
                val ab = com.ambient.tv.ui.player.AbRepeat
                val a = ab.pointA
                val b = ab.pointB
                RightPanelSectionTitle(stringResource(R.string.player_tools_ab))
                PlayerPanelEntry(
                    icon = Icons.Filled.Repeat,
                    title = stringResource(R.string.player_tools_set_a),
                    value = a?.let(::formatPlaybackClock) ?: stringResource(R.string.player_off),
                    onClick = { ab.setA(handle) },
                )
                PlayerPanelEntry(
                    icon = Icons.Filled.RepeatOne,
                    title = stringResource(R.string.player_tools_set_b),
                    value = b?.let(::formatPlaybackClock) ?: stringResource(if (a == null) R.string.player_tools_set_a_first else R.string.player_off),
                    onClick = { ab.setB(handle) },
                )
                if (a != null) PlayerPanelEntry(
                    icon = Icons.Filled.Clear,
                    title = stringResource(R.string.player_tools_ab_clear),
                    value = "",
                    onClick = { ab.clear() },
                )
            }
            if (PlayerTool.FRAME_STEP in tools && handle != null) {
                RightPanelSectionTitle(stringResource(R.string.player_tools_frame))
                PlayerPanelEntry(
                    icon = Icons.Filled.ChevronLeft,
                    title = stringResource(R.string.player_tools_frame_back),
                    value = "",
                    onClick = { com.ambient.tv.ui.player.stepFrame(handle, forward = false) },
                )
                PlayerPanelEntry(
                    icon = Icons.Filled.ChevronRight,
                    title = stringResource(R.string.player_tools_frame_forward),
                    value = "",
                    onClick = { com.ambient.tv.ui.player.stepFrame(handle, forward = true) },
                )
            }
            val bookmarkKey = toolBookmarkKey
            if (PlayerTool.BOOKMARKS in tools && handle != null && bookmarkKey != null) {
                val revision = com.ambient.tv.ui.player.PlaybackBookmarks.revision.intValue
                val marks = androidx.compose.runtime.remember(bookmarkKey, revision) { com.ambient.tv.ui.player.PlaybackBookmarks.list(context, bookmarkKey) }
                RightPanelSectionTitle(stringResource(R.string.player_tools_bookmarks))
                BookmarkAddEntry(context, bookmarkKey, handle)
                marks.forEach { mark ->
                    PlayerPanelEntry(
                        icon = Icons.Filled.Bookmark,
                        title = stringResource(R.string.player_tools_bookmark_jump),
                        value = formatPlaybackClock(mark),
                        onClick = { handle.seekTo(mark) },
                    )
                }
                if (marks.isNotEmpty()) {
                    val all = "all"
                    PlayerDropUpSelector(
                        icon = Icons.Filled.Clear,
                        label = stringResource(R.string.player_tools_bookmark_delete),
                        value = "",
                        options = marks.map { it.toString() to formatPlaybackClock(it) } + (all to stringResource(R.string.player_tools_bookmark_delete_all)),
                        selectedKey = "",
                        onSelected = { key ->
                            if (key == all) com.ambient.tv.ui.player.PlaybackBookmarks.clear(context, bookmarkKey)
                            else key.toLongOrNull()?.let { com.ambient.tv.ui.player.PlaybackBookmarks.remove(context, bookmarkKey, it) }
                        }, modifier = androidx.compose.ui.Modifier.describesSetting(stringResource(R.string.about_player_tools_bookmark_delete)))
                }
            }
            if (PlayerTool.LYRICS in tools) {
                val revision = com.ambient.tv.ui.player.LyricsSettings.revision
                val preferences = androidx.compose.runtime.remember { com.ambient.tv.ui.player.videoImagePreferences(context) }
                val showLyrics = androidx.compose.runtime.remember(revision.intValue) { preferences.lyricsVisible }
                val lyricsOnline = androidx.compose.runtime.remember(revision.intValue) { preferences.lyricsOnlineEnabled }
                RightPanelSectionTitle(stringResource(R.string.player_tools_lyrics))
                PlayerPanelEntry(
                    icon = Icons.AutoMirrored.Filled.Subject,
                    title = stringResource(R.string.player_tools_lyrics_show),
                    value = stringResource(if (showLyrics) R.string.player_on else R.string.player_off),
                    onClick = { preferences.lyricsVisible = !showLyrics; revision.intValue++ },
                )
                PlayerPanelEntry(
                    icon = Icons.Filled.Public,
                    title = stringResource(R.string.player_tools_lyrics_online),
                    value = stringResource(if (lyricsOnline) R.string.player_on else R.string.player_off),
                    onClick = { preferences.lyricsOnlineEnabled = !lyricsOnline; revision.intValue++ },
                )
                Text(stringResource(R.string.player_tools_lyrics_online_hint), style = MaterialTheme.typography.bodySmall)
            }
            if (PlayerTool.GAPLESS in tools) {
                val revision = com.ambient.tv.ui.player.LyricsSettings.revision
                val preferences = androidx.compose.runtime.remember { com.ambient.tv.ui.player.videoImagePreferences(context) }
                val gapless = androidx.compose.runtime.remember(revision.intValue) { preferences.gaplessMusicEnabled }
                RightPanelSectionTitle(stringResource(R.string.player_tools_music))
                PlayerPanelEntry(
                    icon = Icons.AutoMirrored.Filled.QueueMusic,
                    title = stringResource(R.string.player_tools_gapless),
                    value = stringResource(if (gapless) R.string.player_on else R.string.player_off),
                    onClick = { preferences.gaplessMusicEnabled = !gapless; revision.intValue++ },
                )
                Text(stringResource(R.string.player_tools_gapless_hint), style = MaterialTheme.typography.bodySmall)
            }
            if (PlayerTool.SCREENSHOT in tools) RightPanelSectionTitle(stringResource(R.string.player_tools_screenshot))
            if (PlayerTool.SCREENSHOT in tools) PlayerPanelEntry(
                icon = Icons.Filled.PhotoCamera,
                title = stringResource(R.string.player_tools_screenshot_save),
                value = stringResource(R.string.player_tools_screenshot_where),
                onClick = {
                    if (!com.ambient.tv.ui.player.PlayerToolsWork.savingScreenshot) {
                        com.ambient.tv.ui.player.PlayerToolsWork.savingScreenshot = true
                        com.ambient.tv.ui.player.PlayerToolsWork.scope.launch {
                            try { com.ambient.tv.ui.player.saveVideoScreenshot(context.applicationContext, title) }
                            finally { com.ambient.tv.ui.player.PlayerToolsWork.savingScreenshot = false }
                        }
                    }
                },
            )
        }
        UnifiedPlayerPanel.SLEEP -> UnifiedPlayerSidePanel(
            title = stringResource(R.string.player_sleep_timer),
            modifier = modifier,
            onBack = back,
        ) {
            Text(stringResource(R.string.player_sleep_action_hint), style = MaterialTheme.typography.bodySmall)
            SleepTimerControls(sleepTimer, isLive, onSleepChanged)
        }

        UnifiedPlayerPanel.OSD_BUTTONS -> UnifiedPlayerSidePanel(
            title = stringResource(R.string.osd_buttons),
            modifier = modifier,
            onBack = back,
        ) {
            PlayerOsdButtonPanelControls(hasVideo = hasVideo && audioSession?.audioOnly != true)
        }

        UnifiedPlayerPanel.VISUALIZER, UnifiedPlayerPanel.VISUALIZER_SETTINGS, UnifiedPlayerPanel.VISUALIZER_SEARCH -> {
            // The player that shows Shadertoy provides its browser; otherwise the panel is projectM's.
            val shadertoy = com.ambient.tv.ui.common.shadertoy.LocalShadertoyBrowser.current
            if (shadertoy != null) {
                com.ambient.tv.ui.common.shadertoy.ShadertoyPresetPanel(
                    browser = shadertoy,
                    view = when (panel) {
                        UnifiedPlayerPanel.VISUALIZER_SETTINGS -> com.ambient.tv.ui.common.shadertoy.ShadertoyPanelView.SETTINGS
                        UnifiedPlayerPanel.VISUALIZER_SEARCH -> com.ambient.tv.ui.common.shadertoy.ShadertoyPanelView.SEARCH
                        else -> com.ambient.tv.ui.common.shadertoy.ShadertoyPanelView.PRESETS
                    },
                    onOpen = { view ->
                        onPanelChange(when (view) {
                            com.ambient.tv.ui.common.shadertoy.ShadertoyPanelView.SETTINGS -> UnifiedPlayerPanel.VISUALIZER_SETTINGS
                            com.ambient.tv.ui.common.shadertoy.ShadertoyPanelView.SEARCH -> UnifiedPlayerPanel.VISUALIZER_SEARCH
                            com.ambient.tv.ui.common.shadertoy.ShadertoyPanelView.PRESETS -> UnifiedPlayerPanel.VISUALIZER
                        })
                    },
                    onBack = back,
                    modifier = modifier,
                )
            } else {
                val browser = LocalProjectMBrowser.current ?: rememberProjectMBrowser("all")
                ProjectMPresetPanel(
                    browser = browser,
                    settingsView = panel == UnifiedPlayerPanel.VISUALIZER_SETTINGS,
                    onOpenSettings = { onPanelChange(UnifiedPlayerPanel.VISUALIZER_SETTINGS) },
                    onBack = back,
                    modifier = modifier,
                )
            }
        }
    }
}

@Composable
private fun NativeSubtitleDelaySelector(target: com.ambient.tv.ui.player.SubtitleDelayTarget) {
    // Native timing values may not be observable. Retain the transport refresh here,
    // where it cannot invalidate the subtitle search or the entire settings panel.
    com.ambient.tv.ui.player.BackgroundPlaybackSession.snapshot.collectAsState().value
    PlayerDropUpSelector(
        icon = Icons.Filled.AvTimer,
        modifier = androidx.compose.ui.Modifier.describesSetting(stringResource(R.string.subtitle_delay_hint)),
        label = stringResource(R.string.subtitle_delay),
        value = "${target.subtitleDelayMs} ms",
        options = listOf(
            "-500" to "−500 ms", "-100" to "−100 ms", "0" to stringResource(R.string.subtitle_delay_reset),
            "+100" to "+100 ms", "+500" to "+500 ms",
        ),
        selectedKey = "0",
        onSelected = { target.setSubtitleDelay(if (it == "0") 0 else target.subtitleDelayMs + it.toInt()) },
    )
}

@Composable
private fun BookmarkAddEntry(
    context: android.content.Context,
    bookmarkKey: String,
    handle: com.ambient.tv.ui.player.PlaybackHandle,
) {
    val snapshots = com.ambient.tv.ui.player.BackgroundPlaybackSession.snapshot
    val seconds = remember(snapshots) { snapshots.map { com.ambient.tv.ui.player.bookmarkClockSecond(it.status.positionMs) }.distinctUntilChanged() }
        .collectAsState(initial = com.ambient.tv.ui.player.bookmarkClockSecond(snapshots.value.status.positionMs)).value
    PlayerPanelEntry(
        icon = Icons.Filled.BookmarkAdd,
        title = stringResource(R.string.player_tools_bookmark_add),
        value = formatPlaybackClock(seconds * 1000L),
        onClick = { com.ambient.tv.ui.player.PlaybackBookmarks.add(context, bookmarkKey, handle.status().positionMs) },
    )
}

@Composable
private fun toolsSummary(tools: List<PlayerTool>): String = tools.map { tool ->
    stringResource(when (tool) {
        PlayerTool.AB_REPEAT -> if (com.ambient.tv.ui.player.AbRepeat.active) R.string.player_tools_ab_on else R.string.player_tools_ab
        PlayerTool.FRAME_STEP -> R.string.player_tools_frame
        PlayerTool.BOOKMARKS -> R.string.player_tools_bookmarks
        PlayerTool.LYRICS -> R.string.player_tools_lyrics
        PlayerTool.GAPLESS -> R.string.player_tools_gapless
        PlayerTool.SCREENSHOT -> R.string.player_tools_screenshot
    })
}.joinToString(" · ")

@Composable
private fun skipModeOptions(intro: Boolean) = listOf(
    "off" to stringResource(if (intro) R.string.intro_skip_off else R.string.credits_skip_off),
    "button" to stringResource(if (intro) R.string.intro_skip_button else R.string.credits_skip_button),
    "auto" to stringResource(if (intro) R.string.intro_skip_auto else R.string.credits_skip_auto),
)

/** Next Up of the playing source: what used to crowd the card, plus its presentation. */
@Composable
private fun NextUpPanelSelectors(nextUp: com.ambient.tv.ui.player.NextUpControls) {
    val on = stringResource(R.string.next_up_panel_on)
    val off = stringResource(R.string.next_up_panel_off)
    val settings = nextUp.settings
    RightPanelSectionTitle(stringResource(R.string.next_up_panel_section))
    nextUp.onAutoplayChanged?.let { change ->
        PlayerDropUpSelector(
            icon = Icons.Filled.SkipNext,
            label = stringResource(R.string.next_up_panel_autoplay),
            value = if (nextUp.autoplay) on else off,
            options = listOf("on" to on, "off" to off),
            selectedKey = if (nextUp.autoplay) "on" else "off",
            onSelected = { change(it == "on") }, modifier = androidx.compose.ui.Modifier.describesSetting(stringResource(R.string.about_next_up_panel_autoplay)))
    }
    PlayerDropUpSelector(
        icon = Icons.Filled.PictureInPictureAlt,
        label = stringResource(R.string.next_up_panel_dialog),
        value = if (settings.overlayEnabled) on else off,
        options = listOf("on" to on, "off" to off),
        selectedKey = if (settings.overlayEnabled) "on" else "off",
        onSelected = { nextUp.onSettingsChanged(settings.copy(overlayEnabled = it == "on")) }, modifier = androidx.compose.ui.Modifier.describesSetting(stringResource(R.string.about_next_up_panel_dialog)))
    if (settings.overlayEnabled) {
        val classic = stringResource(R.string.next_up_panel_style_classic)
        val minimal = stringResource(R.string.next_up_panel_style_minimal)
        PlayerDropUpSelector(
            icon = Icons.Filled.Style,
            label = stringResource(R.string.next_up_panel_style),
            value = if (settings.minimalEnabled) minimal else classic,
            options = listOf("classic" to classic, "minimal" to minimal),
            selectedKey = if (settings.minimalEnabled) "minimal" else "classic",
            onSelected = { nextUp.onSettingsChanged(settings.copy(minimalEnabled = it == "minimal")) }, modifier = androidx.compose.ui.Modifier.describesSetting(stringResource(R.string.about_next_up_panel_style)))
        val leadOptions = listOf(10, 20, 30, 60).map { it.toString() to stringResource(R.string.settings_next_up_seconds, it) }
        PlayerDropUpSelector(
            icon = Icons.Filled.Timer,
            label = stringResource(R.string.settings_next_up_lead_time),
            value = stringResource(R.string.settings_next_up_seconds, settings.leadSeconds),
            options = leadOptions,
            selectedKey = settings.leadSeconds.toString(),
            onSelected = { key -> key.toIntOrNull()?.let { nextUp.onSettingsChanged(settings.copy(leadSeconds = it)) } }, modifier = androidx.compose.ui.Modifier.describesSetting(stringResource(R.string.about_settings_next_up_lead_time)))
    }
    settings.creditsDelaySeconds?.let { creditsDelay ->
        val creditsOff = stringResource(R.string.credits_skip_off)
        val delayOptions = listOf(0, 5, 10, 15, 30).map {
            it.toString() to if (it == 0) creditsOff else stringResource(R.string.settings_next_up_seconds, it)
        }
        PlayerDropUpSelector(
            icon = Icons.Filled.HourglassBottom,
            label = stringResource(R.string.settings_next_up_credits_delay),
            value = delayOptions.firstOrNull { it.first == creditsDelay.toString() }?.second ?: creditsOff,
            options = delayOptions,
            selectedKey = creditsDelay.toString(),
            onSelected = { key -> key.toIntOrNull()?.let { nextUp.onSettingsChanged(settings.copy(creditsDelaySeconds = it)) } }, modifier = androidx.compose.ui.Modifier.describesSetting(stringResource(R.string.about_settings_next_up_credits_delay)))
    }
}

@Composable
private fun skipModeLabel(mode: String, intro: Boolean): String = skipModeOptions(intro)
    .firstOrNull { it.first == mode }?.second
    ?: stringResource(if (intro) R.string.intro_skip_button else R.string.credits_skip_button)

@Composable
private fun videoSummary(
    scalingKey: String,
    aspectKey: String,
    zoom: Float,
    speed: Float,
    isLive: Boolean,
    rendererKey: String?,
): String {
    val scaling = when (if (aspectKey == "auto") scalingKey else "fit") {
        "zoom" -> stringResource(R.string.player_fill_screen)
        "stretch" -> stringResource(R.string.player_stretch)
        else -> stringResource(R.string.player_fit_screen)
    }
    val aspect = if (aspectKey == "auto") stringResource(R.string.player_aspect_auto) else aspectKey
    val renderer = rendererKey?.let { com.ambient.tv.ui.player.rendererLabel(it) }
    return buildString {
        renderer?.let {
            append(it)
            append(" · ")
        }
        append(scaling)
        append(" · ")
        append(aspect)
        if (aspectKey == "auto" && kotlin.math.abs(zoom - 1f) >= .01f) append(" · ${(zoom * 100).toInt()}%")
        if (!isLive && kotlin.math.abs(speed - 1f) >= .01f) append(" · ${speed}×")
    }
}

/**
 * One quick-change tile: what it sets, its current value, and the step to the next value.
 * [selector] replaces the step tile with a select of its own (SVP mode with its profiles).
 */
private class PlayerQuickTile(
    val label: String,
    val value: String,
    val selector: (@Composable (Modifier) -> Unit)? = null,
    val next: () -> Unit = {},
)

/** Two tiles per row at the top of the playback settings ("Quick change"). */
@Composable
private fun PlayerQuickTiles(tiles: List<PlayerQuickTile>) {
    if (tiles.isEmpty()) return
    RightPanelSectionTitle(stringResource(R.string.player_quick_change))
    tiles.chunked(2).forEach { row ->
        androidx.compose.foundation.layout.Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            row.forEach { tile ->
                val cell = Modifier.weight(1f).playerPanelFocusKey("quick:${tile.label}")
                tile.selector?.invoke(cell) ?: RightPanelChoice(
                    text = tile.label,
                    subtitle = tile.value,
                    selected = false,
                    onClick = tile.next,
                    modifier = cell,
                )
            }
            if (row.size == 1) androidx.compose.foundation.layout.Spacer(Modifier.weight(1f))
        }
    }
}

/** The value after [current] in [keys], wrapping round; the first one when [current] is not listed. */
internal fun nextQuickValue(keys: List<String>, current: String): String {
    if (keys.isEmpty()) return current
    val index = keys.indexOf(current)
    return keys[if (index < 0) 0 else (index + 1) % keys.size]
}

/** The playback speeds of the Picture page, slowest first. */
internal val quickSpeeds = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)

/** The next faster speed, after the fastest the slowest. */
internal fun nextQuickSpeed(current: Float): Float =
    quickSpeeds.firstOrNull { it > current + 0.01f } ?: quickSpeeds.first()

internal fun quickSpeedLabel(speed: Float): String =
    if (kotlin.math.abs(speed - 1f) < .01f) "1×" else "${speed}×"

/** "Also apply to …" and "Reset" at the end of the picture areas. */
@Composable
private fun PictureRememberActions(onApplyMore: () -> Unit, onRendererSelected: ((String, Boolean) -> Unit)?) {
    val context = LocalContext.current
    val metadata = com.ambient.tv.ui.player.LocalPlaybackMetadata.current
    if (com.ambient.tv.ui.player.TitleVideoSettingsStore.key(metadata) == null) return
    val stored = com.ambient.tv.ui.player.rememberTitleSettingsStored()
    // Reset drops saved values: a second press on the same button confirms it.
    var confirmReset by androidx.compose.runtime.remember(metadata) { androidx.compose.runtime.mutableStateOf(false) }
    RightPanelSectionTitle(stringResource(R.string.playback_profile_remember_section))
    // One above the other: side by side the TV panel cut "Auch übernehmen für …" down to "Auch…".
    androidx.compose.foundation.layout.Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TvActionButton(
            text = stringResource(R.string.playback_profile_apply_more),
            onClick = onApplyMore,
            modifier = Modifier.fillMaxWidth().playerPanelFocusKey("picture:apply-more")
                .describesSetting(stringResource(R.string.playback_profile_apply_more_hint)),
            fillWidth = true,
        )
        TvActionButton(
            text = stringResource(if (confirmReset) R.string.saved_profiles_delete_confirm else R.string.playback_profile_reset),
            onClick = {
                if (!confirmReset) confirmReset = true
                else {
                    confirmReset = false
                    com.ambient.tv.ui.player.resetTitlePlaybackSettings(context, metadata, onRendererSelected)
                }
            },
            enabled = stored,
            modifier = Modifier.fillMaxWidth().playerPanelFocusKey("picture:reset")
                .describesSetting(stringResource(R.string.playback_profile_reset_title_hint)),
            fillWidth = true,
        )
    }
}
