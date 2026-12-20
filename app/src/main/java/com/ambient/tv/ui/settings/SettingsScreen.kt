package com.ambient.tv.ui.settings

import com.ambient.tv.ui.common.describesSection
import com.ambient.tv.ui.theme.animatedFocusBorder
import com.ambient.tv.ui.common.dialogFooterStart
import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.data.local.LanguagePreferences
import com.ambient.tv.data.radio.radioLanguageDisplayName
import com.ambient.tv.ui.common.withTvFocusInsets

import androidx.compose.foundation.focusGroup

import com.ambient.tv.ui.mobile.DeviceActionRow

import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.ambient.tv.ui.player.ImageChoice
import com.ambient.tv.ui.player.ImageHint
import com.ambient.tv.ui.common.displayTitle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.RestartAlt
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import com.ambient.tv.BuildConfig
import com.ambient.tv.branding.BrandMark
import com.ambient.tv.branding.BrandWordmark
import com.ambient.tv.R
import com.ambient.tv.ui.theme.gesture
import com.ambient.tv.data.local.HomeRowDefinition
import com.ambient.tv.data.local.HomeHeroStyle
import com.ambient.tv.data.local.IntroAnimation
import com.ambient.tv.data.local.systemHomeRowTypes
import com.ambient.tv.ui.common.systemHomeRowTypeTitle
import com.ambient.tv.data.local.MediaSelectionPreferences
import com.ambient.tv.domain.model.DiscoveredPlexServer
import com.ambient.tv.domain.model.ServerProfile
import com.ambient.tv.domain.model.JellyfinServerProfile
import com.ambient.tv.domain.model.EmbyServerProfile
import com.ambient.tv.ui.common.MediaSystem
import com.ambient.tv.ui.common.TvSettingRow
import com.ambient.tv.ui.common.systemString
import com.ambient.tv.ui.common.systemName
import com.ambient.tv.ui.common.activateOnTvKey
import com.ambient.tv.ui.common.AppDialog
import com.ambient.tv.ui.common.QrCodeDialog
import com.ambient.tv.ui.common.OverlayLazyScrollbar
import com.ambient.tv.ui.common.TvActionButton
import com.ambient.tv.ui.common.SettingsSingleAction
import com.ambient.tv.ui.common.TvChip
import com.ambient.tv.ui.common.rememberPendingAction
import com.ambient.tv.ui.common.noSurfaceScale
import com.ambient.tv.ui.common.transparentSurfaceColors
import com.ambient.tv.ui.common.TvTextField
import com.ambient.tv.ui.common.wrapFocusDownToTop
import com.ambient.tv.ui.common.SettingsSectionHeader
import com.ambient.tv.ui.common.SettingsGroupHeader
import com.ambient.tv.ui.common.SettingsPageTitle
import com.ambient.tv.ui.common.SettingsNavigationRow
import com.ambient.tv.ui.common.SettingsActionRow
import com.ambient.tv.ui.theme.AccentOptions
import com.ambient.tv.ui.theme.appControlSurface
import com.ambient.tv.ui.theme.LocalUiTokens
import com.ambient.tv.vpn.WireGuardRouteState
import com.ambient.tv.util.runBestEffort
import com.ambient.tv.ui.common.describesSetting
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    onFocusMenu: () -> Unit = onBack,
    onDone: () -> Unit,
    initialCategoryKey: String? = null,
    onExitGuardChanged: (SettingsExitGuard?) -> Unit = {},
    onUiPreferencesPreview: (Float, String, String, String, Boolean, String, String, Boolean, Int, Int, String, String, String) -> Unit = { _, _, _, _, _, _, _, _, _, _, _, _, _ -> },
    onPerformanceModePreview: (String, String) -> Unit = { _, _ -> },
    onVisibleBackgroundVideoPlaybackPreview: (Boolean, Int) -> Unit = { _, _ -> },
    onUiLanguageSaved: () -> Unit = {},
    onOpenFiles: () -> Unit = {},
    onOpenDlna: () -> Unit = {},
    onTestScreensaver: (SettingsUiState) -> Unit = {},
    onExitApp: () -> Unit = {},
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsState()
    val handheldUi = com.ambient.tv.ui.mobile.LocalHandheldUi.current
    val displayContext = LocalContext.current
    val supportedDisplayModes = com.ambient.tv.ui.player.rememberAvailableDisplayModes(displayContext)
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.refreshStoredSettings() }
    LaunchedEffect(uiState.uiScale, uiState.accentColorKey, uiState.accentStyleKey, uiState.accentMotionKey, uiState.accentGestureKey, uiState.customAccentHex, uiState.customPlaybackAccentHex, uiState.dualAccentEnabled, uiState.displayThemeModeKey, uiState.uiHdrModeKey, uiState.sdrToHdrEnabled, uiState.sdrToHdrPeakNits, uiState.sdrToHdrReferenceWhiteNits) {
        onUiPreferencesPreview(uiState.uiScale, uiState.accentColorKey, uiState.customAccentHex, uiState.customPlaybackAccentHex, uiState.dualAccentEnabled, uiState.displayThemeModeKey, uiState.uiHdrModeKey, uiState.sdrToHdrEnabled, uiState.sdrToHdrPeakNits, uiState.sdrToHdrReferenceWhiteNits, uiState.accentStyleKey, uiState.accentMotionKey, uiState.accentGestureKey)
    }
    LaunchedEffect(uiState.uiPerformanceModeKey, uiState.playbackPerformanceModeKey) {
        onPerformanceModePreview(uiState.uiPerformanceModeKey, uiState.playbackPerformanceModeKey)
    }
    androidx.compose.runtime.DisposableEffect(viewModel) {
        onDispose {
            val saved = viewModel.savedAppearance
            onUiPreferencesPreview(saved.uiScale, saved.accentColorKey, saved.customAccentHex, saved.customPlaybackAccentHex, saved.dualAccentEnabled, saved.displayThemeModeKey, saved.uiHdrModeKey, saved.sdrToHdrEnabled, saved.sdrToHdrPeakNits, saved.sdrToHdrReferenceWhiteNits, saved.accentStyleKey, saved.accentMotionKey, saved.accentGestureKey)
            onPerformanceModePreview(saved.uiPerformanceModeKey, saved.playbackPerformanceModeKey)
            onVisibleBackgroundVideoPlaybackPreview(saved.visibleBackgroundVideoPlayback, saved.backgroundVideoDimPercent)
        }
    }
    LaunchedEffect(uiState.visibleBackgroundVideoPlayback, uiState.backgroundVideoDimPercent) {
        onVisibleBackgroundVideoPlaybackPreview(uiState.visibleBackgroundVideoPlayback, uiState.backgroundVideoDimPercent)
    }
    LaunchedEffect(uiState.uiLanguageReloadRequired) {
        if (uiState.uiLanguageReloadRequired) {
            viewModel.acknowledgeUiLanguageReload()
            onUiLanguageSaved()
        }
    }

    var exportWithCredentials by remember { mutableStateOf(false) }
    // Sign-in sessions (tokens) without passwords and keys: its own export choice.
    var exportWithSessions by remember { mutableStateOf(false) }
    var askSessionsExportPassphrase by remember { mutableStateOf(false) }
    var askExportPassphrase by remember { mutableStateOf(false) }
    var askSafeExportPassphrase by remember { mutableStateOf(false) }
    var exportPassphrase by remember { mutableStateOf<CharArray?>(null) }
    var showExitConfirmation by remember { mutableStateOf(false) }
    var accentPickerRole by remember { mutableStateOf<AccentColorRole?>(null) }

    var playbackOverview by remember { mutableStateOf<PlaybackOverviewSnapshot?>(null) }
    var showDiagnosticViewer by remember { mutableStateOf(false) }
    val openSettingsPage = LocalOpenSettingsPage.current
    var savedProfiles by remember { mutableStateOf<List<SavedProfileEntry>?>(null) }
    var widthProfiles by remember { mutableStateOf<Pair<PlaybackOverviewSnapshot, String?>?>(null) }
    var liveProfiles by remember { mutableStateOf<PlaybackOverviewSnapshot?>(null) }
    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        val passphrase = exportPassphrase
        exportPassphrase = null
        if (uri != null) viewModel.exportSettings(uri, includeCredentials = exportWithCredentials, passphrase = passphrase,
            includeSessions = exportWithSessions)
        else passphrase?.fill('\u0000')
    }
    // Android TV often has no document picker: tell the user instead of crashing.
    val launchBackupPicker: (() -> Unit) -> Unit = { launch ->
        if (runCatching(launch).isFailure) {
            exportWithCredentials = false
            exportWithSessions = false
            com.ambient.tv.notifications.AppNotifications.post(com.ambient.tv.notifications.AppNotice(
                key = "backup-picker-unavailable", message = R.string.settings_backup_picker_unavailable,
                phase = com.ambient.tv.notifications.NoticePhase.ERROR, kind = com.ambient.tv.notifications.NoticeKind.SETTINGS,
            ))
        }
    }
    if (askExportPassphrase) {
        BackupPassphraseDialog(
            confirm = true,
            wrongPassphrase = false,
            onDismiss = { askExportPassphrase = false },
            onPassphrase = { passphrase ->
                askExportPassphrase = false
                exportPassphrase = passphrase
                exportWithCredentials = true
                exportWithSessions = true
                launchBackupPicker { exportLauncher.launch("ambient-tv-settings-with-credentials.json") }
            },
        )
    }
    if (askSessionsExportPassphrase) {
        BackupPassphraseDialog(
            confirm = true,
            wrongPassphrase = false,
            onDismiss = { askSessionsExportPassphrase = false },
            onPassphrase = { passphrase ->
                askSessionsExportPassphrase = false
                exportPassphrase = passphrase
                exportWithCredentials = false
                exportWithSessions = true
                launchBackupPicker { exportLauncher.launch("ambient-tv-settings-with-sign-ins.json") }
            },
        )
    }
    if (askSafeExportPassphrase) {
        BackupPassphraseDialog(
            confirm = true,
            optional = true,
            wrongPassphrase = false,
            onDismiss = { askSafeExportPassphrase = false },
            onPassphrase = { passphrase ->
                askSafeExportPassphrase = false
                // Empty = plain JSON as before.
                exportPassphrase = passphrase.takeIf { it.isNotEmpty() }
                exportWithCredentials = false
                exportWithSessions = false
                launchBackupPicker { exportLauncher.launch("ambient-tv-settings.json") }
            },
        )
    }
    uiState.pendingEncryptedImport?.let { pending ->
        BackupPassphraseDialog(
            confirm = false,
            wrongPassphrase = uiState.backupPassphraseWrong,
            onDismiss = viewModel::cancelEncryptedImport,
            onPassphrase = { passphrase -> viewModel.importSettings(pending, passphrase) },
        )
    }
    val diagnosticShareUrl by viewModel.diagnosticShareUrl.collectAsState()
    diagnosticShareUrl?.let { share ->
        com.ambient.tv.ui.common.QrCodeDialog(
            title = stringResource(if (share.crash) R.string.diagnostics_crash_share_title else R.string.diagnostics_share_title),
            hint = stringResource(if (share.crash) R.string.diagnostics_crash_share_hint else R.string.diagnostics_share_hint),
            payload = share.url,
            onDismiss = viewModel::stopDiagnosticShare,
        ) {
            TvActionButton(stringResource(R.string.diagnostics_share_stop), viewModel::stopDiagnosticShare)
        }
    }
    val diagnosticExportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri -> if (uri != null) viewModel.exportDiagnosticLog(uri) }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri -> if (uri != null) viewModel.importSettings(uri) }

    val plexQr = uiState.linkQrUrl
    if (uiState.isLinkingAccount && !plexQr.isNullOrBlank()) {
        QrCodeDialog(
            title = stringResource(R.string.settings_link_account),
            hint = stringResource(R.string.settings_link_instructions),
            payload = plexQr,
            code = uiState.linkCode,
            onDismiss = viewModel::cancelAccountLinking,
            footer = {
                TvActionButton(
                    text = stringResource(R.string.settings_link_cancel),
                    onClick = viewModel::cancelAccountLinking,
                    modifier = Modifier.dialogFooterStart(),
                )
            },
        )
    }

    // The probe dialog takes focus; hand it back to the check button that started the probe.
    val checkUiFocus = remember { FocusRequester() }
    val checkPlaybackFocus = remember { FocusRequester() }
    var lastProbe by remember { mutableStateOf<com.ambient.tv.ui.performance.PerformanceProbeTarget?>(null) }
    LaunchedEffect(uiState.performanceProbe) {
        val finished = lastProbe
        lastProbe = uiState.performanceProbe
        if (uiState.performanceProbe != null || finished == null) return@LaunchedEffect
        androidx.compose.runtime.withFrameNanos { }
        runBestEffort {
            if (finished == com.ambient.tv.ui.performance.PerformanceProbeTarget.UI) checkUiFocus.requestFocus()
            else checkPlaybackFocus.requestFocus()
        }
    }

    uiState.performanceProbe?.let { probe ->
        val checkingUi = probe == com.ambient.tv.ui.performance.PerformanceProbeTarget.UI
        AppDialog(
            onDismiss = viewModel::cancelPerformanceProbe,
            onDismissRequest = viewModel::cancelPerformanceProbe,
            title = stringResource(
                if (checkingUi) R.string.settings_performance_probe_ui_title
                else R.string.settings_performance_probe_playback_title,
            ),
            hint = stringResource(
                if (checkingUi) R.string.settings_performance_probe_ui_body
                else R.string.settings_performance_probe_playback_body,
            ),
            scrollable = false,
            captureInitialFocus = true,
            footer = { TvActionButton(stringResource(R.string.player_cancel), viewModel::cancelPerformanceProbe, modifier = Modifier.dialogFooterStart()) },
        ) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(36.dp), strokeWidth = 3.dp)
            }
        }
    }

    LaunchedEffect(viewModel) { viewModel.uiLanguageChanged.collect { onUiLanguageSaved() } }
    SettingsHub(
        state = uiState,
        viewModel = viewModel,
        initialCategoryKey = initialCategoryKey,
        onExitGuardChanged = onExitGuardChanged,
        onBack = onBack,
        onFocusMenu = onFocusMenu,
        onDone = onDone,
        onSave = { after ->
            // Commits the deferred address/sign-in fields; the UI language change arrives via uiLanguageChanged.
            val changed = viewModel.commitPending()
            if (changed != null) after()
            changed != null
        },
        onRequestAppExit = { showExitConfirmation = true },
    ) { selectedCategory, listState, panelModifier, focusContent, requestExit ->
        val moduleStates by com.ambient.tv.modules.SystemModuleAvailability.states.collectAsState()
        val projectmAvailable = moduleStates.getValue(com.ambient.tv.modules.SystemModule.PROJECTM).usable
        val mpvAvailable = moduleStates.getValue(com.ambient.tv.modules.SystemModule.MPV).usable
        val vlcAvailable = moduleStates.getValue(com.ambient.tv.modules.SystemModule.VLC).usable
        // Engines are chosen here; a missing one is offered for installation (reads moduleStates).
        fun installable(module: com.ambient.tv.modules.SystemModule) =
            moduleStates.isNotEmpty() && com.ambient.tv.modules.SystemModuleRequirements.installable(module)
        val installModule = com.ambient.tv.modules.rememberSystemModuleInstaller()
        var moduleFileInstall by remember { mutableStateOf(false) }
        if (moduleFileInstall) com.ambient.tv.modules.SystemModuleDialog(fileOnly = true) { moduleFileInstall = false }
        LaunchedEffect(selectedCategory) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                when (selectedCategory) {
                    SettingsCategory.VISUALIZER, SettingsCategory.SPOTIFY ->
                        com.ambient.tv.ui.common.projectm.ProjectMAvailability.probe()
                    SettingsCategory.PLAYBACK, SettingsCategory.TVHEADEND, SettingsCategory.IMAGE ->
                        com.ambient.tv.ui.player.backend.MpvBackendAvailability.probe()
                    else -> Unit
                }
            }
        }
        Column(modifier = panelModifier, verticalArrangement = Arrangement.spacedBy(LocalUiTokens.current.itemGap)) {
            // The shell names the open page in its head (TV) or toolbar (phone).
            // Playback pages as tabs of one page: video, audio, subtitles, skipping, live TV, photos …
            // Television lists the area's pages in the settings menu; the tab row is the phone's way to its siblings.
            if ((selectedCategory.area == SettingsArea.AV || selectedCategory.area == SettingsArea.PLAYBACK) &&
                com.ambient.tv.ui.mobile.LocalHandheldUi.current) PlaybackPageTabs(selectedCategory)
            if (selectedCategory == SettingsCategory.RECEIVER) {
                Text(stringResource(R.string.settings_network_receiver_save_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (selectedCategory == SettingsCategory.NAV_SOUNDS) {
                NavSoundEditor(
                    value = uiState.navSoundBank, volume = uiState.navSoundsVolume,
                    onValueChange = viewModel::onNavSoundBankChanged,
                    soundsEnabled = uiState.navSoundsEnabled,
                    onEnabledChange = viewModel::onNavSoundsEnabledChanged,
                    onVolumeChange = viewModel::onNavSoundsVolumeChanged,
                    modifier = Modifier.weight(1f),
                )
                return@Column
            }
            if (selectedCategory == SettingsCategory.WEATHER) {
                com.ambient.tv.ui.weather.WeatherSettingsScreen(embedded = true, modifier = Modifier.weight(1f))
                return@Column
            }
            if (selectedCategory == SettingsCategory.GAMES && !moduleStates.getValue(com.ambient.tv.modules.SystemModule.LIBRETRODROID).usable) {
                // Games play through LibretroDroid: without it this page only offers its install.
                com.ambient.tv.modules.SystemModuleInstallRow(com.ambient.tv.modules.SystemModule.LIBRETRODROID,
                    stringResource(R.string.module_games_required), installModule)
                return@Column
            }
            if (selectedCategory == SettingsCategory.GAMES) {
                val openPage = LocalOpenSettingsPage.current
                GamesSettingsScreen(
                    onOpenFiles = onOpenFiles,
                    onOpenControls = { openPage(SettingsCategory.GAME_CONTROLS, "") },
                    focusContent = focusContent,
                    modifier = Modifier.weight(1f),
                )
                return@Column
            }
            val handheldAccounts = com.ambient.tv.ui.mobile.LocalHandheldUi.current
            // Accounts & keys: the stored keys are read when the page opens (they are changed on other pages).
            val accountModules by com.ambient.tv.modules.SystemModuleAvailability.states.collectAsState()
            val accountServices = remember(selectedCategory, accountModules, uiState.fanartApiKey) {
                if (selectedCategory != SettingsCategory.ACCOUNTS) emptyList() else {
                    val inputs = viewModel.accountKeyInputs()
                    offeredAccountServices(handheldAccounts).map { accountServiceStatus(it, inputs) }
                }
            }
            val wakeRevision by viewModel.wakeSourcesRevision.collectAsState(initial = 0L to 0L)
            val wakeGroups = remember(uiState, wakeRevision, selectedCategory) {
                if (selectedCategory == SettingsCategory.WAKE) viewModel.wakeGroups(uiState) else emptyList()
            }
            val scrollbarContentFocus = remember { FocusRequester() }
            val itemIndex = LocalSettingsItemIndex.current
            val rowLevel = com.ambient.tv.ui.common.rememberSettingsLevel()
            var sourceTab by androidx.compose.runtime.saveable.rememberSaveable(selectedCategory) { mutableStateOf<SourceTab?>(null) }
            var openSections by androidx.compose.runtime.saveable.rememberSaveable(selectedCategory) { mutableStateOf(emptyList<String>()) }
            val listOverflow = listState.canScrollForward || listState.canScrollBackward
            Box(Modifier.weight(1f).fillMaxWidth()) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.focusRequester(scrollbarContentFocus).focusGroup().fillMaxSize().wrapFocusDownToTop(listState, LocalSettingsPageChipFocus.current).padding(end = if (listOverflow) 16.dp else 0.dp),
                    contentPadding = PaddingValues(bottom = 24.dp).withTvFocusInsets(),
                    verticalArrangement = Arrangement.spacedBy(LocalUiTokens.current.compactGap),
                ) {
                  indexedSettingsItems(itemIndex) {
                   // Playback pages: the first section open, later ones closed until opened.
                   foldedSettingsSections(openSections.toSet(), { key ->
                       openSections = if (key in openSections) openSections - key else openSections + key
                   }, itemIndex, summary = { title -> playbackSectionSummary(title, uiState) }) {
                   // A host page shows its merged pages below its own rows, each as a section of its own.
                   for (shownPage in listOf(selectedCategory) + settingsMergedPages(selectedCategory).filter { rowLevel.shows(it.level) }) {
                    if (shownPage != selectedCategory && settingsMergedOwnHeading(shownPage) == null) {
                        item(key = settingsMergedSectionKey(shownPage)) { SettingsSubheader(stringResource(shownPage.titleRes)) }
                    }
                    when (shownPage) {
                        SettingsCategory.NAV_SOUNDS -> Unit // Full-page editor above.
                        SettingsCategory.WEATHER -> Unit // Full-page weather settings above.
                        SettingsCategory.KEY_BINDINGS -> {
                            item(key = "input:pointer-hide") {
                                SettingsSelect(
                                    label = stringResource(R.string.settings_mouse_pointer_hide_after),
                                    options = com.ambient.tv.data.local.MousePointerSettings.OPTIONS.map { seconds ->
                                        SettingsSelectOption(
                                            text = if (seconds == 0) stringResource(R.string.player_off)
                                                else stringResource(R.string.unit_seconds, seconds),
                                            selected = uiState.mousePointerHideSeconds == seconds,
                                            onClick = { viewModel.onMousePointerHideSecondsChanged(seconds) },
                                        )
                                    },
                                )
                            }
                            inputControlsItems(com.ambient.tv.ui.keyboard.KeyBindingScope.GLOBAL)
                        }
                        SettingsCategory.CONTROLLER -> inputControlsItems(com.ambient.tv.ui.keyboard.KeyBindingScope.PLAYER)
                        SettingsCategory.GAME_CONTROLS -> gameControlsItems()
                        SettingsCategory.GAMES -> Unit // Dedicated navigator above the generic LazyColumn
                        SettingsCategory.COMPANION -> companionSettingsItems()
                        SettingsCategory.TRANSFER -> {
                            item { CompanionTransferSection() }
                            item { SettingsPageLink(SettingsCategory.COMPANION, "transfer-devices") }
                            item { SettingsPageLink(SettingsCategory.BACKUP, "transfer-backup") }
                        }
                        SettingsCategory.WAKE -> networkWakeItems(uiState, viewModel, wakeGroups, requestExit)
                        SettingsCategory.RECEIVER -> networkReceiverItems(viewModel)
                        SettingsCategory.NOTIFICATIONS -> {
                            notificationHistoryItems(uiState, viewModel)
                        }
                        SettingsCategory.APPEARANCE -> {
                            item { AppearancePreview(uiScale = uiState.uiScale, themeModeKey = uiState.displayThemeModeKey) }
                            item { SettingsSubheader(stringResource(R.string.settings_section_general_design)) }
                            item(key = "appearance:hdr") {
                                UiHdrSettings(
                                    mode = uiState.uiHdrModeKey,
                                    onModeChanged = viewModel::onUiHdrModeChanged,
                                    showConversion = false,
                                )
                            }
                            item(key = "appearance:theme") {
                                SettingsSelect(label = stringResource(R.string.settings_theme_mode), options = buildList {
                                    listOf("dark", "oled", "dim").forEach { mode ->
                                        add(SettingsSelectOption(
                                            text = themeModeLabel(mode),
                                            selected = uiState.displayThemeModeKey == mode,
                                            onClick = { viewModel.onThemeModeChanged(mode) },
                                        ))
                                    }
                                })
                            }
                            item(key = "appearance:accent-style") {
                                SettingsGroup {
                                    val collator = rememberLabelCollator()
                                    val currentStyle = com.ambient.tv.ui.theme.AccentStyle.fromKey(uiState.accentStyleKey)
                                    val styleOptions = sortedByLabel(
                                        com.ambient.tv.ui.theme.AccentStyle.entries.map { it to accentStyleLabel(it) }, collator,
                                    )
                                    SettingsSelect(
                                        label = stringResource(R.string.settings_accent_style),
                                        description = stringResource(accentStyleHintRes(currentStyle)),
                                        options = styleOptions.map { (style, label) ->
                                            SettingsSelectOption(
                                                text = label,
                                                selected = uiState.accentStyleKey == style.key,
                                                onClick = { viewModel.onAccentStyleChanged(style.key) },
                                            )
                                        },
                                    )
                                    val motion = com.ambient.tv.ui.theme.AccentMotionMode.fromKey(uiState.accentMotionKey)
                                    val maximum = com.ambient.tv.ui.performance.PerformanceMode.fromKey(uiState.uiPerformanceModeKey) ==
                                        com.ambient.tv.ui.performance.PerformanceMode.MAXIMUM
                                    SettingsSelect(
                                        label = stringResource(R.string.settings_accent_motion),
                                        description = stringResource(if (motion != com.ambient.tv.ui.theme.AccentMotionMode.OFF && !maximum)
                                            R.string.settings_accent_motion_unavailable else accentMotionHintRes(motion)),
                                        options = com.ambient.tv.ui.theme.AccentMotionMode.entries.map { mode ->
                                            SettingsSelectOption(
                                                text = accentMotionLabel(mode),
                                                selected = motion == mode,
                                                onClick = { viewModel.onAccentMotionChanged(mode.key) },
                                            )
                                        },
                                    )
                                    // The gesture is a choice of its own; "match material" stays first, the rest alphabetical.
                                    if (motion != com.ambient.tv.ui.theme.AccentMotionMode.OFF) {
                                        val gestureChoice = com.ambient.tv.ui.theme.AccentGesture.choiceFromKey(uiState.accentGestureKey)
                                        val matchedGesture = accentGestureLabel(currentStyle.gesture)
                                        val gestureOptions = sortedByLabel(
                                            com.ambient.tv.ui.theme.AccentGesture.entries.map { it to accentGestureLabel(it) }, collator,
                                        )
                                        SettingsSelect(
                                            label = stringResource(R.string.settings_accent_gesture),
                                            description = if (gestureChoice == null)
                                                stringResource(R.string.settings_accent_gesture_material_hint, matchedGesture)
                                            else stringResource(accentGestureHintRes(gestureChoice)),
                                            options = listOf(SettingsSelectOption(
                                                text = stringResource(R.string.settings_accent_gesture_material),
                                                selected = gestureChoice == null,
                                                onClick = { viewModel.onAccentGestureChanged(com.ambient.tv.ui.theme.AccentGesture.MATCH_MATERIAL) },
                                            )) + gestureOptions.map { (gesture, label) ->
                                                SettingsSelectOption(
                                                    text = label,
                                                    selected = gestureChoice == gesture,
                                                    onClick = { viewModel.onAccentGestureChanged(gesture.key) },
                                                )
                                            },
                                        )
                                    }
                                    AccentStylePreview(uiState.accentStyleKey, uiState.accentMotionKey, uiState.accentGestureKey)
                                }
                            }
                            item(key = "appearance:accent") {
                                SettingsGroup {
                                    SettingsSelect(
                                        label = stringResource(R.string.settings_accent_color),
                                        description = stringResource(if (uiState.dualAccentEnabled) R.string.settings_accent_pair_hint else R.string.settings_accent_single_hint),
                                        options = (AccentOptions.entries.map { it.key } + listOf("artwork", "custom")).map { key ->
                                        SettingsSelectOption(
                                            text = accentLabel(key),
                                            selected = uiState.accentColorKey == key,
                                            onClick = {
                                                viewModel.onAccentColorChanged(key)
                                                if (key == "custom") accentPickerRole = AccentColorRole.PRIMARY
                                            },
                                            swatchColors = accentSwatchColors(key, uiState.customAccentHex, uiState.customPlaybackAccentHex, uiState.dualAccentEnabled),
                                        )
                                    })
                                    AccentPairPreview(uiState.accentColorKey, uiState.customAccentHex, uiState.customPlaybackAccentHex, uiState.dualAccentEnabled)
                                }
                            }
                            item {
                                TvSettingRow(
                                    title = stringResource(R.string.settings_dual_accent),
                                    body = stringResource(R.string.settings_dual_accent_hint),
                                    checked = uiState.dualAccentEnabled,
                                    onCheckedChange = viewModel::onDualAccentChanged,
                                )
                            }
                            if (uiState.dualAccentEnabled) item {
                                SettingsSingleAction(
                                    text = stringResource(R.string.settings_swap_accent_colors),
                                    onClick = viewModel::onSwapAccentColors,
                                )
                            }
                            if (uiState.accentColorKey == "custom") {
                                item {
                                    CustomAccentSetting(
                                        role = AccentColorRole.PRIMARY,
                                        value = uiState.customAccentHex,
                                        onChoose = { accentPickerRole = AccentColorRole.PRIMARY },
                                    )
                                }
                                if (uiState.dualAccentEnabled) item {
                                    CustomAccentSetting(
                                        role = AccentColorRole.PLAYBACK,
                                        value = com.ambient.tv.ui.theme.normalizedCustomPlaybackAccentHex(uiState.customPlaybackAccentHex, uiState.customAccentHex),
                                        onChoose = { accentPickerRole = AccentColorRole.PLAYBACK },
                                    )
                                }
                            }
                            item { SettingsSubheader(stringResource(R.string.settings_section_general_display_size)) }
                            if (com.ambient.tv.ui.mobile.isTelevision(displayContext)) {
                                item(key = "appearance:render-resolution") {
                                    UiRenderResolutionSettings(uiState.uiRenderResolutionKey, viewModel::onUiRenderResolutionChanged)
                                }
                            }
                            item(key = "appearance:scale") {
                                com.ambient.tv.ui.common.RightPanelValueSlider(
                                    title = stringResource(R.string.settings_ui_scale),
                                    subtitle = stringResource(R.string.settings_ui_scale_hint),
                                    value = (uiState.uiScale * 100).roundToInt(),
                                    valueRange = com.ambient.tv.data.local.UiScalePolicy.percentRange,
                                    step = 5,
                                    valueLabel = "${(uiState.uiScale * 100).roundToInt()}%",
                                    onValueChange = { viewModel.onUiScaleChanged(it / 100f) },
                                )
                            }
                            item {
                                if (com.ambient.tv.ui.mobile.LocalHandheldUi.current) return@item
                                var overscan by remember { mutableIntStateOf(viewModel.overscanPercent) }
                                com.ambient.tv.ui.common.RightPanelValueSlider(
                                    title = stringResource(R.string.settings_overscan),
                                    subtitle = stringResource(R.string.settings_overscan_hint),
                                    value = overscan,
                                    valueRange = com.ambient.tv.data.local.OverscanPolicy.percentRange,
                                    step = 1,
                                    valueLabel = "$overscan%",
                                    onValueChange = { overscan = it; viewModel.overscanPercent = it },
                                )
                            }
                            item { SettingsSubheader(stringResource(R.string.settings_section_general_app_start)) }
                            item {
                                SettingsGroup {
                                    SettingsSelect(
                                        label = stringResource(R.string.settings_intro_animation),
                                        description = stringResource(R.string.settings_intro_animation_hint),
                                        options = IntroAnimation.keys.map { key ->
                                        SettingsSelectOption(
                                            text = introAnimationLabel(key),
                                            selected = uiState.introAnimationKey == key,
                                            onClick = { viewModel.onIntroAnimationChanged(key) },
                                        )
                                    })
                                    if (uiState.introAnimationKey != IntroAnimation.OFF) {
                                        SettingsSingleAction(
                                            text = stringResource(R.string.settings_intro_preview),
                                            onClick = { com.ambient.tv.ui.intro.IntroPreviewRequests.requests.tryEmit(uiState.introAnimationKey) },
                                        )
                                    }
                                }
                            }
                            item { SettingsSubheader(stringResource(R.string.settings_section_general_performance)) }
                            item {
                                SettingsGroup(
                                    title = stringResource(R.string.settings_ui_performance),
                                ) {
                                    PerformanceModeSelect(
                                        selected = uiState.uiPerformanceModeKey,
                                        description = stringResource(uiPerformanceHintRes(uiState.uiPerformanceModeKey)),
                                        onSelected = viewModel::onUiPerformanceModeChanged,
                                    )
                                }
                            }
                            item(key = "appearance:view-transitions") {
                                SettingsGroup {
                                    SettingsSelect(
                                        label = stringResource(R.string.settings_view_transition_title),
                                        description = stringResource(R.string.settings_view_transition_hint),
                                        options = com.ambient.tv.ui.common.ViewTransitionStyle.entries.map { style ->
                                            SettingsSelectOption(
                                                text = stringResource(when (style) {
                                                    com.ambient.tv.ui.common.ViewTransitionStyle.OFF -> R.string.settings_view_transition_off
                                                    com.ambient.tv.ui.common.ViewTransitionStyle.SOFT_FADE -> R.string.settings_view_transition_fade
                                                    com.ambient.tv.ui.common.ViewTransitionStyle.MICRO_SLIDE -> R.string.settings_view_transition_slide
                                                    com.ambient.tv.ui.common.ViewTransitionStyle.CINEMATIC -> R.string.settings_view_transition_cinematic
                                                }),
                                                selected = uiState.viewTransitionStyleKey == style.key,
                                                onClick = { viewModel.onViewTransitionStyleChanged(style.key) },
                                            )
                                        },
                                    )
                                }
                            }
                            item(key = "appearance:image-cache") { ImageCacheSettings() }
                            item {
                                SettingsSingleAction(
                                    text = stringResource(R.string.settings_check_ui),
                                    onClick = viewModel::checkUiPerformance,
                                    loading = uiState.performanceProbe != null,
                                    modifier = Modifier.focusRequester(checkUiFocus),
                                )
                            }
                        }

                        SettingsCategory.LANGUAGE -> {
                            item {
                                val context = androidx.compose.ui.platform.LocalContext.current
                                val packRevision by com.ambient.tv.data.l10n.LanguagePackStore.revision.collectAsState()
                                val installedPacks = remember(packRevision) {
                                    com.ambient.tv.data.l10n.LanguagePackStore.installed(context)
                                }
                                val activeTag = com.ambient.tv.ui.UiLocaleContext.effectiveTag(
                                    uiState.uiLanguageKey, LanguagePreferences.systemLocale())
                                val outdated = installedPacks.any { it.tag == activeTag && !it.current }
                                LanguageChoiceRow(
                                    label = stringResource(R.string.settings_ui_language),
                                    description = stringResource(R.string.settings_ui_language_hint) +
                                        if (outdated) "\n" + stringResource(R.string.settings_language_pack_outdated) else "",
                                    selected = uiState.uiLanguageKey,
                                    onSelected = viewModel::onUiLanguageChanged,
                                    supportedTags = LanguagePreferences.UI_LANGUAGE_TAGS,
                                    installedPacks = installedPacks.mapTo(HashSet()) { it.tag },
                                    downloading = uiState.languagePackDownload,
                                )
                            }
                            item(key = "language:pack-file") { LanguagePackFileAction(viewModel) }
                            item {
                                LanguageChoiceRow(
                                    label = stringResource(R.string.settings_metadata_language),
                                    description = MediaSystem.renamedAll(stringResource(R.string.settings_metadata_language_hint)),
                                    selected = uiState.metadataLanguageKey,
                                    onSelected = viewModel::onMetadataLanguageChanged,
                                    supportedTags = LanguagePreferences.METADATA_LANGUAGE_TAGS,
                                )
                            }
                        }

                        SettingsCategory.MEDIA_SELECTION -> {
                            item {
                                SettingsSelect(label = stringResource(R.string.settings_media_selection_title), description = MediaSystem.renamedAll(stringResource(R.string.settings_media_selection_hint)), options = buildList {
                                    listOf(
                                        MediaSelectionPreferences.DETAILS,
                                        MediaSelectionPreferences.PLAY,
                                        MediaSelectionPreferences.ASK,
                                    ).forEach { behavior ->
                                        add(SettingsSelectOption(
                                            text = stringResource(when (behavior) {
                                                MediaSelectionPreferences.PLAY -> R.string.settings_media_selection_play
                                                MediaSelectionPreferences.ASK -> R.string.settings_media_selection_ask
                                                else -> R.string.settings_media_selection_details
                                            }),
                                            selected = uiState.mediaSelectionBehaviorKey == behavior,
                                            onClick = { viewModel.onMediaSelectionBehaviorChanged(behavior) },
                                        ))
                                    }
                                })
                            }
                        }

                        SettingsCategory.SCREENSAVER -> {
                            item { SettingsSubheader(stringResource(R.string.settings_section_general_activation)) }
                            item {
                                TvSettingRow(
                                    title = stringResource(R.string.settings_screensaver_enabled),
                                    body = stringResource(R.string.settings_screensaver_enabled_hint),
                                    checked = uiState.screensaverEnabled,
                                    onCheckedChange = viewModel::onScreensaverEnabledChanged,
                                )
                            }
                            if (uiState.screensaverEnabled) {
                                item {
                                    SettingsSelect(label = stringResource(R.string.settings_screensaver_timeout), description = stringResource(R.string.settings_screensaver_timeout_hint), options = buildList {
                                        listOf(5, 10, 15, 30, 60).forEach { minutes ->
                                            add(SettingsSelectOption(
                                                text = stringResource(R.string.settings_screensaver_minutes, minutes),
                                                selected = uiState.screensaverTimeoutMinutes == minutes,
                                                onClick = { viewModel.onScreensaverTimeoutChanged(minutes) },
                                            ))
                                        }
                                    })
                                }
                            }
                            item { SettingsSubheader(stringResource(R.string.settings_section_general_motif_quality)) }
                            item {
                                SettingsSelect(label = stringResource(R.string.settings_screensaver_mode), description = stringResource(R.string.settings_screensaver_mode_hint), options = buildList {
                                    run {
                                        add(SettingsSelectOption(
                                            text = stringResource(R.string.settings_screensaver_mode_ambient),
                                            selected = uiState.screensaverModeKey == "ambient",
                                            onClick = { viewModel.onScreensaverModeChanged("ambient") },
                                        ))
                                    }
                                    listOf(
                                        "aurora" to R.string.settings_screensaver_mode_aurora,
                                        "fluid" to R.string.settings_screensaver_mode_fluid,
                                        "starfield" to R.string.settings_screensaver_mode_starfield,
                                        "silk" to R.string.settings_screensaver_mode_silk,
                                    ).forEach { (key, label) ->
                                        add(SettingsSelectOption(
                                            text = stringResource(label),
                                            selected = uiState.screensaverModeKey == key,
                                            onClick = { viewModel.onScreensaverModeChanged(key) },
                                        ))
                                    }
                                    run {
                                        add(SettingsSelectOption(
                                            text = stringResource(R.string.settings_screensaver_mode_media),
                                            selected = uiState.screensaverModeKey == "media",
                                            onClick = { viewModel.onScreensaverModeChanged("media") },
                                        ))
                                    }
                                    run {
                                        add(SettingsSelectOption(
                                            text = stringResource(R.string.settings_screensaver_mode_oled),
                                            selected = uiState.screensaverModeKey == "oled",
                                            onClick = { viewModel.onScreensaverModeChanged("oled") },
                                        ))
                                    }
                                    run {
                                        add(SettingsSelectOption(
                                            text = stringResource(R.string.settings_screensaver_mode_photos),
                                            selected = uiState.screensaverModeKey == "photos",
                                            onClick = { viewModel.onScreensaverModeChanged("photos") },
                                        ))
                                    }
                                })
                            }
                            if (uiState.screensaverModeKey == "photos") {
                                item { ScreensaverPhotoSourcePicker(uiState, viewModel) }
                            }
                            if (com.ambient.tv.ui.common.ShaderScene.forKey(uiState.screensaverModeKey) != null) {
                                item {
                                    SettingsSelect(label = stringResource(R.string.settings_screensaver_quality), description = stringResource(R.string.settings_screensaver_quality_hint), options = buildList {
                                        listOf("economy", "balanced", "high").forEach { quality ->
                                            add(SettingsSelectOption(
                                                text = when (quality) {
                                                    "economy" -> stringResource(R.string.settings_projectm_quality_economy)
                                                    "high" -> stringResource(R.string.settings_projectm_quality_high)
                                                    else -> stringResource(R.string.settings_projectm_quality_balanced)
                                                },
                                                selected = uiState.screensaverQualityKey == quality,
                                                onClick = { viewModel.onScreensaverQualityChanged(quality) },
                                            ))
                                        }
                                    })
                                }
                            }
                            if (uiState.screensaverModeKey == "media") {
                                item {
                                    TvSettingRow(
                                        title = stringResource(R.string.settings_screensaver_artwork),
                                        body = stringResource(R.string.settings_screensaver_artwork_hint),
                                        checked = uiState.screensaverUseArtwork,
                                        onCheckedChange = viewModel::onScreensaverUseArtworkChanged,
                                    )
                                }
                                if (uiState.screensaverUseArtwork) {
                                    item {
                                        SettingsSelect(label = stringResource(R.string.settings_screensaver_artwork_interval), description = stringResource(R.string.settings_screensaver_artwork_interval_hint), options = buildList {
                                            listOf(15, 30, 60, 120).forEach { seconds ->
                                                add(SettingsSelectOption(
                                                    text = stringResource(R.string.settings_screensaver_seconds, seconds),
                                                    selected = uiState.screensaverArtworkIntervalSeconds == seconds,
                                                    onClick = { viewModel.onScreensaverArtworkIntervalChanged(seconds) },
                                                ))
                                            }
                                        })
                                    }
                                }
                            }
                            item {
                                SettingsSingleAction(
                                    text = stringResource(R.string.settings_screensaver_test),
                                    onClick = { onTestScreensaver(uiState) },
                                    // The overlay consumes KeyUp; avoid retaining the button's
                                    // private pressed state while keeping its DPAD focus.
                                    modifier = Modifier.activateOnTvKey { onTestScreensaver(uiState) },
                                )
                            }
                            item {
                                Text(stringResource(R.string.settings_screensaver_test_hint),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            item { SettingsSubheader(stringResource(R.string.settings_section_general_clock_date)) }
                            item {
                                TvSettingRow(
                                    title = stringResource(R.string.settings_screensaver_clock),
                                    body = if (uiState.screensaverModeKey == "oled") {
                                        stringResource(R.string.settings_screensaver_clock_oled_hint)
                                    } else {
                                        stringResource(R.string.settings_screensaver_clock_hint)
                                    },
                                    checked = uiState.screensaverShowClock,
                                    onCheckedChange = viewModel::onScreensaverShowClockChanged,
                                )
                            }
                            if (uiState.screensaverShowClock) {
                                item {
                                    TvSettingRow(
                                        title = stringResource(R.string.settings_screensaver_date),
                                        body = stringResource(R.string.settings_screensaver_date_hint),
                                        checked = uiState.screensaverShowDate,
                                        onCheckedChange = viewModel::onScreensaverShowDateChanged,
                                    )
                                }
                            }
                            item { SettingsSubheader(stringResource(R.string.settings_section_general_brightness)) }
                            item {
                                SettingsSelect(label = stringResource(R.string.settings_screensaver_dim), description = stringResource(R.string.settings_screensaver_dim_hint), options = buildList {
                                    listOf(40, 55, 70, 85, 100).forEach { percent ->
                                        add(SettingsSelectOption(
                                            text = "$percent%",
                                            selected = uiState.screensaverDimPercent == percent,
                                            onClick = { viewModel.onScreensaverDimPercentChanged(percent) },
                                        ))
                                    }
                                })
                            }
                            if (uiState.screensaverModeKey == "oled") {
                                item {
                                    Text(
                                        stringResource(R.string.settings_screensaver_oled_explanation),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }

                        SettingsCategory.IPTV -> { item { IptvSettingsSection() }; item { SettingsPageLink(SettingsCategory.LIVE_TV, "iptv-live-tv") } }

                        SettingsCategory.TRAILERS -> {
                            item { com.ambient.tv.trailers.TrailerSettings(onConnected = { viewModel.refreshTrailerConfiguration() }) }
                        }
                        SettingsCategory.DLNA,
                        SettingsCategory.ROMM,
                        SettingsCategory.MOONLIGHT,
                        SettingsCategory.FILES,
                        SettingsCategory.MY_MEDIA,
                        SettingsCategory.WIREGUARD,
                        SettingsCategory.PLEX,
                        SettingsCategory.JELLYFIN,
                        SettingsCategory.EMBY,
                        SettingsCategory.TVHEADEND,
                        SettingsCategory.SPOTIFY,
                        SettingsCategory.RADIO,
                        SettingsCategory.YOUTUBE,
                        SettingsCategory.X,
                        SettingsCategory.TELEGRAM -> {
                            // A source page shows its sections as tabs (connection, content, playback).
                            sourcePageTabs(sourceTab, { sourceTab = it }, itemIndex) {
                                settingsSystemCategoryItems(
                                    category = selectedCategory,
                                    handheldUi = handheldUi,
                                    uiState = uiState,
                                    viewModel = viewModel,
                                    focusContent = focusContent,
                                    requestExit = requestExit,
                                    onOpenFiles = onOpenFiles,
                                    onOpenDlna = onOpenDlna,
                                    projectmAvailable = projectmAvailable,
                                    mpvAvailable = mpvAvailable,
                                    vlcAvailable = vlcAvailable,
                                )
                            }
                        }

                        SettingsCategory.PLAYBACK -> {
                            // Rows by level, as in Kodi: a hidden row keeps its value.
                            val rows = { row: String -> rowLevel.shows(com.ambient.tv.ui.common.playbackRowLevel(row)) }
                            item(key = "fold:" + R.string.settings_section_general_playback) { SettingsSubheader(stringResource(R.string.settings_section_general_playback), firstInContent = true) }
                            item(key = "playback:back") { PlayerBackSettingsGroup() }
                            item(key = "fold:" + R.string.settings_section_general_performance) { SettingsSubheader(stringResource(R.string.settings_section_general_performance)) }
                            item {
                                SettingsGroup {
                                    PerformanceModeSelect(
                                        selected = uiState.playbackPerformanceModeKey,
                                        description = stringResource(playbackPerformanceHintRes(uiState.playbackPerformanceModeKey)),
                                        onSelected = viewModel::onPlaybackPerformanceModeChanged,
                                        // Auto on a low-end device runs playback in Sparsam; say so.
                                        autoLowEnd = com.ambient.tv.ui.performance.LocalPerformanceProfile.current.lowEndDevice,
                                    )
                                }
                            }
                            item(key = "playback:filter-watchdog") {
                                SettingsSelect(label = stringResource(R.string.settings_filter_watchdog),
                                    description = stringResource(R.string.settings_filter_watchdog_hint),
                                    options = listOf("auto" to R.string.player_automatic, "warn" to R.string.filter_watchdog_warn, "off" to R.string.player_off).map { (mode, label) ->
                                        SettingsSelectOption(text = stringResource(label), selected = uiState.filterWatchdogMode == mode,
                                            onClick = { viewModel.onFilterWatchdogModeChanged(mode) })
                                    })
                            }
                            if (rows("test-duration") && uiState.filterWatchdogMode != "off") item(key = "playback:test-duration") {
                                SettingsSelect(label = stringResource(R.string.settings_frame_drop_duration), description = stringResource(R.string.settings_frame_drop_duration_hint), options = listOf(0, 2, 5, 6, 10, 15, 30, 60).map { seconds ->
                                    SettingsSelectOption(
                                        text = if (seconds == 0) stringResource(R.string.player_automatic) else stringResource(R.string.unit_seconds, seconds),
                                        selected = uiState.frameDropTestSeconds == seconds,
                                        onClick = { viewModel.onFrameDropTestSecondsChanged(seconds) },
                                    )
                                })
                            }
                            if (rows("check")) item {
                                SettingsSingleAction(
                                    text = stringResource(R.string.settings_check_playback),
                                    onClick = viewModel::checkPlaybackPerformance,
                                    loading = uiState.performanceProbe != null,
                                    modifier = Modifier.focusRequester(checkPlaybackFocus),
                                )
                            }

                            if (rows("player")) item(key = "fold:" + R.string.settings_section_general_renderer) { SettingsSubheader(stringResource(R.string.settings_section_general_renderer)) }
                            if (rows("player")) item(key = "playback:renderer") {
                                SettingsGroup {
                                    SettingsSelect(
                                        label = stringResource(R.string.settings_playback_backend),
                                        description = MediaSystem.renamedAll(stringResource(R.string.settings_playback_backend_hint)),
                                        options = buildList {
                                        listOf("media3", "vlc", "mpv").forEach { backend ->
                                            val engine = when (backend) {
                                                "vlc" -> com.ambient.tv.modules.SystemModule.VLC.takeIf { !vlcAvailable }
                                                "mpv" -> com.ambient.tv.modules.SystemModule.MPV.takeIf { !mpvAvailable }
                                                else -> null
                                            }
                                            // Missing and not installable in this build: not offered at all.
                                            if (engine != null && !installable(engine)) return@forEach
                                            val name = when (backend) {
                                                "media3" -> stringResource(R.string.player_backend_media3)
                                                "vlc" -> stringResource(R.string.player_backend_vlc)
                                                "mpv" -> stringResource(R.string.player_backend_mpv)
                                                else -> stringResource(R.string.player_backend_auto)
                                            }
                                            add(SettingsSelectOption(
                                                text = engine?.let { com.ambient.tv.modules.systemModuleOfferLabel(it, name) } ?: name,
                                                selected = engine == null && uiState.playbackBackendKey == backend,
                                                onClick = { if (engine != null) installModule(engine) else viewModel.onPlaybackBackendChanged(backend) },
                                            ))
                                        }
                                    })
                                    // Video output and GPU live only under Bildprofile.
                                    SettingsPageLink(SettingsCategory.IMAGE, "player-gpu-output", R.string.settings_gpu_output_link)
                                }
                            }
                            if (rows("overview")) item {
                                SettingsNavigationRow(
                                    title = stringResource(R.string.settings_playback_overview),
                                    onClick = { playbackOverview = viewModel.savedPlaybackOverview() },
                                )
                            }
                            item {
                                SettingsNavigationRow(
                                    title = stringResource(R.string.settings_saved_profiles),
                                    onClick = { savedProfiles = viewModel.savedProfileEntries() },
                                )
                            }
                            if (uiState.playbackBackendKey == "vlc" && !vlcAvailable) {
                                item { Text(stringResource(R.string.player_vlc_unavailable), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                            }
                            if (uiState.playbackBackendKey == "mpv" && !mpvAvailable) {
                                item { Text(stringResource(R.string.player_backend_mpv_unavailable), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                            }
                            if (handheldUi) {
                                item(key = "fold:" + R.string.settings_auto_pip_title) { SettingsSubheader(stringResource(R.string.settings_auto_pip_title)) }
                                item(key = "playback:picture-in-picture") {
                                    SettingsGroup {
                                        TvSettingRow(
                                            title = stringResource(R.string.settings_auto_pip_enable),
                                            body = stringResource(R.string.settings_auto_pip_hint),
                                            checked = uiState.autoPictureInPicture,
                                            onCheckedChange = viewModel::onAutoPictureInPictureChanged,
                                        )
                                    }
                                }
                            }
                            item(key = "fold:" + R.string.settings_section_general_display) { SettingsSubheader(stringResource(R.string.settings_section_general_display)) }
                            if (supportedDisplayModes.size > 1) {
                                item {
                                    SettingsGroup {
                                        SettingsSelect(
                                            label = stringResource(R.string.settings_display_adjustment_title),
                                            description = stringResource(displayAdjustmentHintRes(uiState.displayRefreshAdjustmentKey)),
                                            options = buildList {
                                            listOf("off", "always", "start_stop", "start").forEach { key ->
                                                add(SettingsSelectOption(
                                                    text = stringResource(when (key) {
                                                        "always" -> R.string.settings_display_adjustment_always
                                                        "start_stop" -> R.string.settings_display_adjustment_start_stop
                                                        "start" -> R.string.settings_display_adjustment_start
                                                        else -> R.string.settings_display_adjustment_off
                                                    }),
                                                    selected = uiState.displayRefreshAdjustmentKey == key,
                                                    onClick = { viewModel.onDisplayRefreshAdjustmentChanged(key) },
                                                ))
                                            }
                                        })
                                        TvSettingRow(
                                            level = com.ambient.tv.ui.common.playbackRowLevel("display-notifications"),
                                            title = stringResource(R.string.settings_display_change_notifications),
                                            body = stringResource(R.string.settings_display_change_notifications_hint),
                                            checked = uiState.displayChangeNotificationsEnabled,
                                            onCheckedChange = viewModel::onDisplayChangeNotificationsChanged,
                                        )
                                        TvSettingRow(
                                            level = com.ambient.tv.ui.common.playbackRowLevel("display-double"),
                                            title = stringResource(R.string.settings_display_allow_double),
                                            checked = uiState.allowDoubleRefreshRate,
                                            onCheckedChange = viewModel::onAllowDoubleRefreshRateChanged,
                                        )
                                        if (uiState.allowDoubleRefreshRate && rows("display-double")) HighRefreshDoublingRow(uiState, viewModel)
                                        TvSettingRow(
                                            level = com.ambient.tv.ui.common.playbackRowLevel("display-3-2"),
                                            title = stringResource(R.string.settings_display_allow_3_2),
                                            checked = uiState.allowThreeTwoPulldown,
                                            onCheckedChange = viewModel::onAllowThreeTwoPulldownChanged,
                                        )
                                        TvSettingRow(
                                            level = com.ambient.tv.ui.common.playbackRowLevel("display-sync"),
                                            title = stringResource(R.string.settings_display_sync_playback),
                                            body = stringResource(R.string.settings_display_sync_playback_hint),
                                            checked = uiState.syncPlaybackToDisplay,
                                            onCheckedChange = viewModel::onSyncPlaybackToDisplayChanged,
                                        )
                                        if (rows("display-pause") && com.ambient.tv.ui.player.displaySwitchPauseVisible(supportedDisplayModes.size,
                                                uiState.displayRefreshAdjustmentKey, uiState.preferredDisplayModeKey)) {
                                            com.ambient.tv.ui.player.DisplaySwitchPauseSlider(
                                                valueMs = uiState.displaySwitchPauseMs,
                                                onValueChange = viewModel::onDisplaySwitchPauseChanged,
                                            )
                                        }
                                    }
                                }
                                if (rows("display-mode")) item {
                                    SettingsGroup {
                                        SettingsSelect(
                                            label = stringResource(R.string.settings_display_mode_title),
                                            description = stringResource(displayModeHintRes(uiState.preferredDisplayModeKey, uiState.displayRefreshAdjustmentKey)),
                                            options = buildList {
                                            add(SettingsSelectOption(
                                                text = stringResource(R.string.settings_display_mode_auto_content),
                                                selected = uiState.preferredDisplayModeKey == com.ambient.tv.data.local.AppPreferences.DISPLAY_MODE_AUTO_CONTENT,
                                                onClick = { viewModel.onPreferredDisplayModeChanged(com.ambient.tv.data.local.AppPreferences.DISPLAY_MODE_AUTO_CONTENT) },
                                            ))
                                            add(SettingsSelectOption(
                                                text = stringResource(R.string.settings_display_mode_auto_display),
                                                selected = uiState.preferredDisplayModeKey == com.ambient.tv.data.local.AppPreferences.DISPLAY_MODE_AUTO_DISPLAY,
                                                onClick = { viewModel.onPreferredDisplayModeChanged(com.ambient.tv.data.local.AppPreferences.DISPLAY_MODE_AUTO_DISPLAY) },
                                            ))
                                            run {
                                                add(SettingsSelectOption(
                                                    text = stringResource(R.string.settings_display_mode_system),
                                                    selected = uiState.preferredDisplayModeKey == "system",
                                                    onClick = { viewModel.onPreferredDisplayModeChanged("system") },
                                                ))
                                            }
                                            supportedDisplayModes.forEach { mode ->
                                                add(SettingsSelectOption(
                                                    text = mode.label,
                                                    selected = uiState.preferredDisplayModeKey == mode.key,
                                                    onClick = { viewModel.onPreferredDisplayModeChanged(mode.key) },
                                                ))
                                            }
                                        })
                                        if (supportedDisplayModes.isEmpty()) {
                                            Text(stringResource(R.string.settings_display_modes_unavailable), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        } else {
                                            SettingsSelect(level = com.ambient.tv.ui.common.playbackRowLevel("display-modes-allowed"), label = stringResource(R.string.settings_display_modes_allowed), description = stringResource(R.string.settings_display_modes_allowed_hint), multiple = true, options = buildList {
                                                run {
                                                    add(SettingsSelectOption(
                                                        text = stringResource(R.string.settings_display_modes_all),
                                                        selected = uiState.displayModeWhitelist.isEmpty(),
                                                        onClick = { viewModel.onDisplayModeWhitelistChanged(emptySet()) },
                                                    ))
                                                }
                                                supportedDisplayModes.forEach { mode ->
                                                    add(SettingsSelectOption(
                                                        text = mode.label,
                                                        selected = mode.key in uiState.displayModeWhitelist,
                                                        onClick = {
                                                            val updated = uiState.displayModeWhitelist.toMutableSet().apply {
                                                                if (!add(mode.key)) remove(mode.key)
                                                            }
                                                            viewModel.onDisplayModeWhitelistChanged(updated)
                                                        },
                                                    ))
                                                }
                                            })
                                        }
                                    }
                                }
                            }
                            item { TvSettingRow(stringResource(R.string.settings_auto_display_version), stringResource(R.string.settings_auto_display_version_hint), uiState.autoSelectDisplayVersion, viewModel::onAutoSelectDisplayVersionToggled) }
                            item { PlayerOsdSettingsGroup() }
                            if (rows("network-buffer")) item { NetworkBufferSettingsGroup() }
                        }

                        SettingsCategory.LIVE_TV -> {
                            item {
                                SettingsNavigationRow(
                                    title = stringResource(R.string.settings_saved_profiles),
                                    onClick = { savedProfiles = viewModel.savedProfileEntries() },
                                )
                            }

                            item { LiveTvExtrasSettingsGroup(showRecording = uiState.tvheadendEnabled && uiState.tvheadendHost.isNotBlank()) }
                        }

                        SettingsCategory.BACKGROUND -> {
                            item { SettingsSubheader(stringResource(R.string.settings_section_general_artwork)) }
                            item {
                                SettingsGroup {
                                    TvSettingRow(
                                        title = stringResource(R.string.settings_home_background_everywhere),
                                        body = stringResource(R.string.settings_home_background_everywhere_hint),
                                        checked = uiState.homeBackgroundEverywhere,
                                        onCheckedChange = viewModel::onHomeBackgroundEverywhereChanged,
                                    )
                                    TvSettingRow(
                                        title = stringResource(R.string.settings_focus_artwork_backdrop),
                                        body = stringResource(R.string.settings_focus_artwork_backdrop_hint),
                                        checked = uiState.focusArtworkBackdrop,
                                        onCheckedChange = viewModel::onFocusArtworkBackdropChanged,
                                    )
                                    SettingsSelect(label = stringResource(R.string.settings_home_hero_style), description = stringResource(R.string.settings_home_hero_style_hint), options = HomeHeroStyle.keys.map { style ->
                                        SettingsSelectOption(
                                            text = homeHeroStyleLabel(style),
                                            selected = uiState.homeHeroStyleKey == style,
                                            onClick = { viewModel.onHomeHeroStyleChanged(style) },
                                        )
                                    })
                                    com.ambient.tv.ui.common.RightPanelValueSlider(
                                        title = stringResource(R.string.settings_home_hero_intensity),
                                        value = uiState.homeHeroIntensityPercent,
                                        valueRange = 0..100,
                                        step = 10,
                                        valueLabel = "${uiState.homeHeroIntensityPercent} %",
                                        onValueChange = viewModel::onHomeHeroIntensityChanged,
                                    )
                                    com.ambient.tv.ui.common.PlayerDropUpSelector(
                                        label = stringResource(R.string.settings_home_hero_spread),
                                        value = homeHeroSpreadLabel(uiState.homeHeroSpreadKey),
                                        options = HomeHeroStyle.spreads.map { it to homeHeroSpreadLabel(it) },
                                        selectedKey = uiState.homeHeroSpreadKey,
                                        onSelected = viewModel::onHomeHeroSpreadChanged,
                                    )
                                }
                            }

                            item { SettingsSubheader(stringResource(R.string.settings_section_general_background_video)) }
                            item(key = "background:video") {
                                SettingsGroup {
                                    TvSettingRow(
                                        title = stringResource(R.string.settings_visible_background_video),
                                        body = stringResource(R.string.settings_visible_background_video_hint),
                                        checked = uiState.visibleBackgroundVideoPlayback,
                                        onCheckedChange = viewModel::onVisibleBackgroundVideoPlaybackChanged,
                                    )
                                    if (uiState.visibleBackgroundVideoPlayback) {
                                        SettingsSelect(label = stringResource(R.string.settings_background_video_dim), description = stringResource(R.string.settings_background_video_dim_hint), options = buildList {
                                            listOf(90, 75, 60).forEach { dim ->
                                                add(SettingsSelectOption(
                                                    text = stringResource(R.string.settings_background_video_visibility, 100 - dim),
                                                    selected = uiState.backgroundVideoDimPercent == dim,
                                                    onClick = { viewModel.onBackgroundVideoDimChanged(dim) },
                                                ))
                                            }
                                        })
                                    }
                                }
                            }
                        }

                        SettingsCategory.CLOCK -> clockSettingsItems(uiState.clock, viewModel::onClockChanged, viewModel::setNetworkIconMode)

                        SettingsCategory.SUBTITLES -> {
                            item(key = "fold:" + R.string.settings_section_general_subtitle_selection) { SettingsSubheader(stringResource(R.string.settings_section_general_subtitle_selection)) }
                            item {
                                SettingsGroup {
                                    SettingsSelect(label = stringResource(R.string.subtitle_mode), description = stringResource(R.string.subtitle_policy_hint), options = buildList {
                                        listOf("off" to R.string.player_subtitles_off, "forced" to R.string.subtitle_forced_only, "full" to R.string.subtitle_full).forEach { (key, label) ->
                                            add(SettingsSelectOption(text = stringResource(label), selected = uiState.subtitleModeKey == key, onClick = { viewModel.onSubtitleModeChanged(key) }))
                                        }
                                    })
                                    TvSettingRow(
                                        title = stringResource(R.string.subtitle_full_on_foreign_audio),
                                        body = stringResource(R.string.subtitle_full_on_foreign_audio_hint),
                                        checked = uiState.fullSubtitlesOnForeignAudio,
                                        onCheckedChange = viewModel::onFullSubtitlesOnForeignAudioChanged,
                                    )
                                    TvSettingRow(
                                        title = stringResource(R.string.subtitle_forced_in_ui_language),
                                        body = stringResource(R.string.subtitle_forced_in_ui_language_hint),
                                        checked = uiState.forcedSubtitlesInUiLanguage,
                                        onCheckedChange = viewModel::onForcedSubtitlesInUiLanguageChanged,
                                    )
                                }
                            }
                            item(key = "fold:" + R.string.settings_section_general_subtitle_languages) { SettingsSubheader(stringResource(R.string.settings_section_general_subtitle_languages)) }
                            item {
                                SettingsGroup {
                                    SubtitleLanguageChoice(uiState.subtitleLanguageKey, false, viewModel::onSubtitleLanguageChanged)
                                    Text(stringResource(R.string.subtitle_auto_hint), style = MaterialTheme.typography.bodySmall)
                                    SubtitleLanguageChoice(uiState.subtitleFallbackLanguageKey, true, viewModel::onSubtitleFallbackChanged)
                                }
                            }
                            subtitleAppearanceItems(uiState.subtitleAppearance, viewModel::onSubtitleAppearanceChanged)
                            item(key = "fold:" + R.string.settings_section_general_subtitle_online) { SettingsSubheader(stringResource(R.string.settings_section_general_subtitle_online)) }
                            item(key = OPEN_SUBTITLES_ITEM_KEY) {
                                com.ambient.tv.ui.player.OpenSubtitlesSettingsGroup { title, subtitle, body ->
                                    SettingsGroup(title = title, subtitle = subtitle, card = true) { body() }
                                }
                            }
                        }

                        SettingsCategory.NEXT_UP -> {
                            item(key = "fold:" + R.string.settings_section_general_skipping) { SettingsSubheader(stringResource(R.string.settings_section_general_skipping)) }
                            item {
                                SettingsSelect(label = stringResource(R.string.settings_intro_skip), description = stringResource(R.string.settings_intro_skip_hint), options = listOf(
                                    SettingsSelectOption(text = stringResource(R.string.intro_skip_off), selected = uiState.introSkipMode == "off", onClick = { viewModel.onIntroSkipModeChanged("off") }),
                                    SettingsSelectOption(text = stringResource(R.string.intro_skip_button), selected = uiState.introSkipMode == "button", onClick = { viewModel.onIntroSkipModeChanged("button") }),
                                    SettingsSelectOption(text = stringResource(R.string.intro_skip_auto), selected = uiState.introSkipMode == "auto", onClick = { viewModel.onIntroSkipModeChanged("auto") }),
                                ))
                            }
                            item {
                                SettingsSelect(label = stringResource(R.string.settings_credits_skip), description = stringResource(R.string.settings_credits_skip_hint), options = listOf(
                                    SettingsSelectOption(text = stringResource(R.string.credits_skip_off), selected = uiState.creditsSkipMode == "off", onClick = { viewModel.onCreditsSkipModeChanged("off") }),
                                    SettingsSelectOption(text = stringResource(R.string.credits_skip_button), selected = uiState.creditsSkipMode == "button", onClick = { viewModel.onCreditsSkipModeChanged("button") }),
                                    SettingsSelectOption(text = stringResource(R.string.credits_skip_auto), selected = uiState.creditsSkipMode == "auto", onClick = { viewModel.onCreditsSkipModeChanged("auto") }),
                                ))
                            }
                            item(key = "fold:" + R.string.settings_section_general_next_title) { SettingsSubheader(stringResource(R.string.settings_section_general_next_title)) }
                            item {
                                SettingsGroup(
                                    title = MediaSystem.renamedAll(stringResource(R.string.settings_next_up_library_group)),
                                    subtitle = stringResource(R.string.settings_next_up_subtitle), explains = true,
                                ) {
                                    TvSettingRow(
                                        title = stringResource(R.string.settings_next_up_enabled),
                                        body = MediaSystem.renamedAll(stringResource(R.string.settings_next_up_enabled_hint)),
                                        checked = uiState.nextUpEnabled,
                                        onCheckedChange = viewModel::onNextUpEnabledChanged,
                                    )
                                    if (uiState.nextUpEnabled) {
                                        TvSettingRow(
                                            title = stringResource(R.string.settings_next_up_overlay),
                                            body = stringResource(R.string.settings_next_up_overlay_hint),
                                            checked = uiState.nextUpOverlayEnabled,
                                            onCheckedChange = viewModel::onNextUpOverlayEnabledChanged,
                                        )
                                        TvSettingRow(
                                            level = com.ambient.tv.ui.common.settingRowLevel("next-up:minimal"),
                                            title = stringResource(R.string.settings_next_up_minimal),
                                            body = stringResource(R.string.settings_next_up_minimal_hint),
                                            checked = uiState.nextUpMinimalEnabled,
                                            onCheckedChange = viewModel::onNextUpMinimalEnabledChanged,
                                        )
                                        SettingsSelect(level = com.ambient.tv.ui.common.settingRowLevel("next-up:credits-delay"), label = stringResource(R.string.settings_next_up_credits_delay), description = stringResource(R.string.settings_next_up_credits_delay_hint), options = listOf(0, 5, 10, 15, 30).map { seconds ->
                                            SettingsSelectOption(
                                                text = if (seconds == 0) stringResource(R.string.credits_skip_off) else stringResource(R.string.settings_next_up_seconds, seconds),
                                                selected = uiState.nextUpCreditsDelaySeconds == seconds,
                                                onClick = { viewModel.onNextUpCreditsDelaySecondsChanged(seconds) },
                                            )
                                        })
                                        SettingsSelect(level = com.ambient.tv.ui.common.settingRowLevel("next-up:lead-time"), label = stringResource(R.string.settings_next_up_lead_time), options = buildList {
                                            listOf(10, 20, 30, 60).forEach { seconds ->
                                                add(SettingsSelectOption(
                                                    text = stringResource(R.string.settings_next_up_seconds, seconds),
                                                    selected = uiState.nextUpLeadSeconds == seconds,
                                                    onClick = { viewModel.onNextUpLeadSecondsChanged(seconds) },
                                                ))
                                            }
                                        })
                                        SettingsSubheader(stringResource(R.string.settings_section_general_autoplay))
                                        TvSettingRow(
                                            title = stringResource(R.string.settings_next_up_autoplay),
                                            body = MediaSystem.renamedAll(stringResource(R.string.settings_next_up_autoplay_hint)),
                                            checked = uiState.nextUpAutoplayEpisodes,
                                            onCheckedChange = viewModel::onNextUpAutoplayEpisodesChanged,
                                        )
                                        TvSettingRow(
                                            title = stringResource(R.string.settings_next_up_autoplay_collections),
                                            body = stringResource(R.string.settings_next_up_autoplay_collections_hint),
                                            checked = uiState.nextUpAutoplayCollections,
                                            onCheckedChange = viewModel::onNextUpAutoplayCollectionsChanged,
                                        )
                                        if (uiState.nextUpAutoplayEpisodes || uiState.nextUpAutoplayCollections) {
                                            SettingsSelect(level = com.ambient.tv.ui.common.settingRowLevel("next-up:still-watching"), label = stringResource(R.string.settings_next_up_still_watching), options = buildList {
                                                listOf(0, 2, 3, 5).forEach { advances ->
                                                    add(SettingsSelectOption(
                                                        text = if (advances == 0) stringResource(R.string.settings_next_up_off)
                                                        else stringResource(R.string.settings_next_up_advances, advances),
                                                        selected = uiState.nextUpStillWatchingEpisodes == advances,
                                                        onClick = { viewModel.onNextUpStillWatchingEpisodesChanged(advances) },
                                                    ))
                                                }
                                            })
                                        }
                                        if ((uiState.nextUpAutoplayEpisodes || uiState.nextUpAutoplayCollections) && uiState.nextUpStillWatchingEpisodes > 0) {
                                            SettingsSelect(
                                                level = com.ambient.tv.ui.common.settingRowLevel("next-up:confirmation-timeout"),
                                                label = stringResource(R.string.settings_next_up_confirmation_timeout),
                                                options = listOf(10, 30, 60, 120, 0).map { seconds ->
                                                    SettingsSelectOption(
                                                        text = if (seconds == 0) stringResource(R.string.settings_next_up_confirmation_unlimited)
                                                            else stringResource(R.string.settings_next_up_confirmation_seconds, seconds),
                                                        selected = uiState.nextUp.confirmationTimeoutSeconds == seconds,
                                                        onClick = { viewModel.onNextUpConfirmationTimeoutChanged(seconds) },
                                                    )
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                            item(key = "fold:" + R.string.settings_section_general_sleep) { SettingsSubheader(stringResource(R.string.settings_section_general_sleep)) }
                            item {
                                SettingsGroup(
                                    subtitle = stringResource(R.string.settings_sleep_timer_hint), explains = true,
                                ) {
                                    SettingsSelect(label = stringResource(R.string.settings_sleep_auto_start), options = AppPreferences.SLEEP_AUTO_START_KEYS.map { key ->
                                        SettingsSelectOption(
                                            text = when (key) {
                                                AppPreferences.SLEEP_AUTO_START_OFF -> stringResource(R.string.settings_next_up_off)
                                                AppPreferences.SLEEP_AUTO_START_END -> stringResource(R.string.settings_sleep_end_item)
                                                AppPreferences.SLEEP_AUTO_START_INACTIVITY -> stringResource(R.string.settings_sleep_inactivity, 60)
                                                else -> stringResource(R.string.settings_sleep_minutes, key.toInt())
                                            },
                                            selected = uiState.sleepAutoStartKey == key,
                                            onClick = { viewModel.onSleepAutoStartChanged(key) },
                                        )
                                    })
                                    Text(stringResource(R.string.settings_sleep_daily_stop), style = MaterialTheme.typography.titleSmall)
                                    DailyStopTimePicker(uiState.sleepDailyStopMinute, viewModel::onSleepDailyStopChanged)
                                    if (uiState.sleepDailyStopMinute >= 0) Text(
                                        stringResource(R.string.settings_sleep_daily_stop_hint),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    if (!handheldUi) TvSleepStandbySettings()
                                    SettingsSelect(level = com.ambient.tv.ui.common.settingRowLevel("next-up:sleep-warning"), label = stringResource(R.string.settings_sleep_warning), options = AppPreferences.SLEEP_WARNING_VALUES.map { minutes ->
                                        SettingsSelectOption(
                                            text = if (minutes == 0) stringResource(R.string.settings_next_up_off)
                                            else stringResource(R.string.settings_sleep_minutes, minutes),
                                            selected = uiState.sleepWarningMinutes == minutes,
                                            onClick = { viewModel.onSleepWarningMinutesChanged(minutes) },
                                        )
                                    })
                                }
                            }
                        }

                        SettingsCategory.SEEK -> {
                            item(key = "seek:controls") {
                                com.ambient.tv.ui.common.SeekPlaybackSettingsControls(
                                    settings = uiState.seekPlayback,
                                    onSeekJumpChanged = viewModel::onBigSeekJumpChanged,
                                    onPauseRewindChanged = viewModel::onPauseRewindChanged,
                                    onMinPauseChanged = viewModel::onPauseRewindMinPauseChanged,
                                    onResumeRewindChanged = viewModel::onResumeRewindChanged,
                                    onWatchedThresholdChanged = viewModel::onWatchedThresholdChanged,
                                    onResumeIgnoreEndChanged = viewModel::onResumeIgnoreEndChanged,
                                )
                            }
                        }

                        SettingsCategory.PHOTOS -> {
                            item { PhotoSettingsSection(uiState, viewModel) }
                        }

                        SettingsCategory.VISUALIZER -> {
                            item {
                                SettingsGroup {
                                    SettingsSelect(label = stringResource(R.string.settings_audio_visualizer), description = stringResource(audioVisualizerHintRes(uiState.audioVisualizerModeKey)), options = buildList {
                                        val shadertoyContext = androidx.compose.ui.platform.LocalContext.current
                                        val shadertoySupported = remember { com.ambient.tv.ui.common.shadertoy.ShadertoyAvailability.isSupported(shadertoyContext) }
                                        listOf("projectm", com.ambient.tv.ui.common.shadertoy.SHADERTOY_MODE, "spectrum", "off").forEach { mode ->
                                            if (mode == com.ambient.tv.ui.common.shadertoy.SHADERTOY_MODE && !shadertoySupported) return@forEach
                                            val engine = com.ambient.tv.modules.SystemModule.PROJECTM.takeIf { mode == "projectm" && !projectmAvailable }
                                            if (engine != null && !installable(engine)) return@forEach
                                            val name = when (mode) {
                                                "projectm" -> stringResource(R.string.settings_audio_visualizer_projectm)
                                                com.ambient.tv.ui.common.shadertoy.SHADERTOY_MODE -> stringResource(R.string.settings_audio_visualizer_shadertoy)
                                                "spectrum" -> stringResource(R.string.settings_audio_visualizer_spectrum)
                                                else -> stringResource(R.string.settings_audio_visualizer_off)
                                            }
                                            add(SettingsSelectOption(
                                                text = engine?.let { com.ambient.tv.modules.systemModuleOfferLabel(it, name) } ?: name,
                                                selected = engine == null && uiState.audioVisualizerModeKey == mode,
                                                onClick = { if (engine != null) installModule(engine) else viewModel.onAudioVisualizerModeChanged(mode) },
                                            ))
                                        }
                                    })
                                    if (!projectmAvailable && !installable(com.ambient.tv.modules.SystemModule.PROJECTM)) {
                                        Text(stringResource(R.string.settings_projectm_unavailable), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                            if (uiState.audioVisualizerModeKey == com.ambient.tv.ui.common.shadertoy.SHADERTOY_MODE) {
                                item(key = "fold:shadertoy") { SettingsSubheader(stringResource(R.string.settings_section_general_presets)) }
                                item(key = "shadertoy") { ShadertoySettingsSection(::installable, installModule) }
                            }
                            if (uiState.audioVisualizerModeKey == "projectm" && projectmAvailable) {
                                item(key = "fold:" + R.string.settings_section_general_presets) { SettingsSubheader(stringResource(R.string.settings_section_general_presets)) }
                                item {
                                    SettingsGroup(subtitle = stringResource(R.string.settings_projectm_hint), explains = true) {
                                        TvSettingRow(
                                            title = stringResource(R.string.settings_projectm_show_preset_name),
                                            body = stringResource(R.string.settings_projectm_show_preset_name_hint),
                                            checked = uiState.projectmShowPresetName,
                                            onCheckedChange = viewModel::onProjectmShowPresetNameChanged,
                                        )
                                        SettingsSelect(label = stringResource(R.string.settings_projectm_interval), options = buildList {
                                            listOf(15, 30, 60, 120, 300).forEach { seconds ->
                                                add(SettingsSelectOption(
                                                    text = stringResource(R.string.settings_projectm_seconds, seconds),
                                                    selected = uiState.projectmPresetIntervalSeconds == seconds,
                                                    onClick = { viewModel.onProjectmPresetIntervalChanged(seconds) },
                                                ))
                                            }
                                        })
                                        SettingsSelect(label = stringResource(R.string.settings_projectm_transition), options = buildList {
                                            listOf(0, 1, 2, 5).forEach { seconds ->
                                                add(SettingsSelectOption(
                                                    text = stringResource(R.string.settings_projectm_seconds, seconds),
                                                    selected = uiState.projectmTransitionSeconds == seconds,
                                                    onClick = { viewModel.onProjectmTransitionChanged(seconds) },
                                                ))
                                            }
                                        })
                                        SettingsSelect(label = stringResource(R.string.settings_section_general_preset_filter), options = buildList {
                                            listOf("all", "favorites").forEach { category ->
                                                add(SettingsSelectOption(
                                                    text = if (category == "favorites") stringResource(R.string.settings_projectm_favorites_only) else stringResource(R.string.settings_projectm_all_presets),
                                                    selected = uiState.projectmPresetCategoryKey == category,
                                                    onClick = { viewModel.onProjectmCategoryChanged(category) },
                                                ))
                                            }
                                        })
                                        SettingsSubheader(stringResource(R.string.settings_section_general_quality_output))
                                        SettingsSelect(label = stringResource(R.string.settings_projectm_quality), options = buildList {
                                            listOf("economy", "balanced", "high").forEach { quality ->
                                                add(SettingsSelectOption(
                                                    text = when (quality) {
                                                        "economy" -> stringResource(R.string.settings_projectm_quality_economy)
                                                        "high" -> stringResource(R.string.settings_projectm_quality_high)
                                                        else -> stringResource(R.string.settings_projectm_quality_balanced)
                                                    },
                                                    selected = uiState.projectmQualityKey == quality,
                                                    onClick = { viewModel.onProjectmQualityChanged(quality) },
                                                ))
                                            }
                                        })
                                        val projectmDisplayLines = androidx.compose.ui.platform.LocalView.current.display?.mode
                                            ?.let { minOf(it.physicalWidth, it.physicalHeight) } ?: 0
                                        SettingsSelect(label = stringResource(R.string.settings_projectm_resolution), options = buildList {
                                            com.ambient.tv.ui.common.projectm.ProjectMRenderResolution.options(projectmDisplayLines).forEach { key ->
                                                add(SettingsSelectOption(
                                                    text = com.ambient.tv.ui.common.projectm.projectMResolutionLabel(key),
                                                    selected = com.ambient.tv.ui.common.projectm.ProjectMRenderResolution
                                                        .displayedKey(uiState.projectmResolutionKey, projectmDisplayLines) == key,
                                                    onClick = { viewModel.onProjectmResolutionChanged(key) },
                                                ))
                                            }
                                        })
                                        val projectmHdrSupported = com.ambient.tv.ui.common.projectm.rememberProjectMHdrSupported(uiState.uiHdrModeKey)
                                        Text(
                                            stringResource(if (projectmHdrSupported) R.string.settings_projectm_resolution_hint
                                                else R.string.settings_projectm_resolution_sdr_hint),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        if (projectmHdrSupported && com.ambient.tv.ui.common.projectm.ProjectMRenderResolution.hdr4kChoiceVisible(android.os.Build.VERSION.SDK_INT, projectmDisplayLines)) {
                                            TvSettingRow(
                                                title = stringResource(R.string.settings_projectm_hdr_4k),
                                                body = stringResource(R.string.settings_projectm_hdr_4k_hint),
                                                checked = uiState.projectmHdr4kAllowed,
                                                onCheckedChange = viewModel::onProjectmHdr4kChanged,
                                            )
                                        }
                                        if (projectmHdrSupported) {
                                            TvSettingRow(
                                                title = stringResource(R.string.settings_projectm_hdr_vivid),
                                                body = stringResource(R.string.settings_projectm_hdr_vivid_hint),
                                                checked = uiState.projectmHdrVivid,
                                                onCheckedChange = viewModel::onProjectmHdrVividChanged,
                                            )
                                        }

                                    }
                                }
                            }
                        }

                        SettingsCategory.IMAGE -> {
                            item {
                                UiHdrSettings(
                                    mode = uiState.uiHdrModeKey,
                                    onModeChanged = viewModel::onUiHdrModeChanged,
                                    showInterface = false,
                                    sdrToHdrEnabled = uiState.sdrToHdrEnabled,
                                    onSdrToHdrChanged = viewModel::onSdrToHdrChanged,
                                    sdrToHdrPeakNits = uiState.sdrToHdrPeakNits,
                                    onSdrToHdrPeakNitsChanged = viewModel::onSdrToHdrPeakNitsChanged,
                                    sdrToHdrReferenceWhiteNits = uiState.sdrToHdrReferenceWhiteNits,
                                    onSdrToHdrReferenceWhiteNitsChanged = viewModel::onSdrToHdrReferenceWhiteNitsChanged,
                                )
                            }
                            item { SettingsImageDefaults(uiState, viewModel) }
                        }
                        SettingsCategory.AUDIO -> {
                            // One global volume for Plex, Jellyfin and Emby theme music.
                            if (uiState.plexThemeMusicEnabled || uiState.jellyfinThemeMusicEnabled || uiState.embyThemeMusicEnabled) themeMusicVolumeItems(uiState, viewModel)
                            item { SettingsAudioDefaults(uiState, viewModel) }
                            nightScheduleItems(uiState.nightSchedule, viewModel::onNightScheduleChanged)
                            item(key = "fold:" + R.string.settings_section_general_audio_language) { SettingsSubheader(stringResource(R.string.settings_section_general_audio_language)) }
                            item { AudioLanguageChoice(uiState.audioLanguageKey, viewModel::onAudioLanguageChanged) }
                        }

                        SettingsCategory.HOME -> {
                            if (uiState.homeRows.any { it.system == HomeRowDefinition.SYSTEM_ALL } || viewModel.launcherIntegrationSupported) {
                                item { SettingsSubheader(stringResource(R.string.settings_section_general_home_sources)) }
                            }
                            // Shown once the cross-system row is in the editor list.
                            if (uiState.homeRows.any { it.system == HomeRowDefinition.SYSTEM_ALL }) item {
                                var included by remember { mutableStateOf(viewModel.allContinueSystems()) }
                                SettingsGroup(
                                    title = stringResource(R.string.settings_home_all_continue_systems),
                                    subtitle = stringResource(R.string.settings_home_all_continue_systems_hint), explains = true,
                                ) {
                                    listOf(SettingsCategory.PLEX to HomeRowDefinition.SYSTEM_PLEX,
                                        SettingsCategory.JELLYFIN to HomeRowDefinition.SYSTEM_JELLYFIN,
                                        SettingsCategory.EMBY to HomeRowDefinition.SYSTEM_EMBY,
                                        SettingsCategory.MY_MEDIA to HomeRowDefinition.SYSTEM_MY_MEDIA,
                                    ).filter { (category, _) -> sourceConfigured(category, uiState) }.forEach { (category, system) ->
                                        TvSettingRow(
                                            title = settingsCategoryTitle(category),
                                            checked = system in included,
                                            onCheckedChange = { on ->
                                                included = if (on) included + system else included - system
                                                viewModel.setAllContinueSystem(system, on)
                                            },
                                            leadingContent = MediaSystem.fromKey(system)?.let { source -> {
                                                com.ambient.tv.ui.common.SystemLogo(source, size = 20.dp)
                                            } },
                                        )
                                    }
                                }
                            }
                            if (viewModel.launcherIntegrationSupported) item {
                                var enabled by remember { mutableStateOf(viewModel.launcherIntegrationEnabled()) }
                                TvSettingRow(
                                    title = stringResource(R.string.settings_launcher_rows),
                                    body = stringResource(R.string.settings_launcher_rows_hint),
                                    checked = enabled,
                                    onCheckedChange = { enabled = it; viewModel.setLauncherIntegrationEnabled(it) },
                                )
                            }
                            item { SettingsSubheader(stringResource(R.string.settings_home_editor_title)) }
                            item {
                                SettingsGroup(
                                    subtitle = stringResource(R.string.settings_home_editor_hint), explains = true,
                                ) {
                                    uiState.homeRows.forEachIndexed { index, row ->
                                        HomeRowEditorItem(
                                            row = row,
                                            canMoveUp = index > 0,
                                            canMoveDown = index < uiState.homeRows.lastIndex,
                                            onUpdate = viewModel::updateHomeRow,
                                            onMove = viewModel::moveHomeRow,
                                            onRemove = {
                                                focusContent()
                                                viewModel.removeHomeRow(row.id)
                                            },
                                        )
                                    }
                                    if (uiState.homeRows.isEmpty()) Text(stringResource(R.string.settings_home_editor_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            item { SettingsSubheader(stringResource(R.string.settings_home_add_row)) }
                            item {
                                SettingsGroup(subtitle = stringResource(R.string.settings_home_add_row_hint), explains = true) {
                                    HomeRowAddButtons(
                                        uiState,
                                        viewModel::addHomeRow,
                                        viewModel::pickHomeGenre,
                                        viewModel::pickRadioHomeFacet,
                                        viewModel::closeHomeGenrePicker,
                                    )
                                }
                            }
                            item { SettingsSubheader(stringResource(R.string.settings_section_general_history)) }
                            item {
                                // LazyColumn items stack children in a Box; without a Column the button covers the hint.
                                androidx.compose.foundation.layout.Column(verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
                                    Text(stringResource(R.string.settings_recent_tv_hint), style = MaterialTheme.typography.bodySmall)
                                    SettingsSingleAction(stringResource(R.string.settings_recent_tv_clear), viewModel::clearRecentTvChannels)
                                }
                            }
                        }

                        SettingsCategory.LIBRARY -> {
                            item { SettingsSubheader(stringResource(R.string.settings_assets_title)) }
                            item {
                                TvSettingRow(
                                    title = stringResource(R.string.settings_high_quality_assets),
                                    body = stringResource(R.string.settings_high_quality_assets_hint),
                                    checked = uiState.highQualityAssetsEnabled,
                                    onCheckedChange = viewModel::onHighQualityAssetsChanged,
                                )
                            }
                            item { SettingsSubheader(stringResource(R.string.settings_layout_title)) }
                            item { com.ambient.tv.ui.common.RightPanelValueSlider(title = stringResource(R.string.settings_grid_columns), value = uiState.libraryGridColumns, valueRange = 4..12, onValueChange = viewModel::onLibraryGridColumnsChanged) }
                            item { com.ambient.tv.ui.common.RightPanelValueSlider(title = stringResource(R.string.settings_list_rows), value = uiState.libraryListRows, valueRange = 4..10, onValueChange = viewModel::onLibraryListRowsChanged) }
                        }

                        SettingsCategory.ADVANCED -> {
                            // Hub hides this page; fromKey("advanced") and search open Spotify instead.
                            item {
                                SettingsGroup(
                                    title = stringResource(R.string.settings_advanced_title),
                                    subtitle = stringResource(R.string.settings_advanced_developer_pointer),
                                ) {
                                    Text(
                                        stringResource(R.string.settings_advanced_developer_pointer_body),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        stringResource(R.string.settings_advanced_open_spotify_developer),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                        }
                        SettingsCategory.BACKUP -> {
                            item { SettingsSubheader(stringResource(R.string.settings_section_general_export)) }
                            item {
                                SettingsActionRow() {
                                    TvActionButton(
                                        text = if (uiState.isExportingSettings && !exportWithCredentials && !exportWithSessions) stringResource(R.string.settings_exporting) else stringResource(R.string.settings_export_safe),
                                        onClick = { askSafeExportPassphrase = true },
                                        enabled = !uiState.isExportingSettings && !uiState.isImportingSettings,
                                        loading = uiState.isExportingSettings && !exportWithCredentials && !exportWithSessions,
                                    )
                                    TvActionButton(
                                        text = stringResource(R.string.settings_export_with_sessions),
                                        onClick = { askSessionsExportPassphrase = true },
                                        enabled = !uiState.isExportingSettings && !uiState.isImportingSettings,
                                        loading = uiState.isExportingSettings && exportWithSessions && !exportWithCredentials,
                                    )
                                    TvActionButton(
                                        text = stringResource(R.string.settings_export_with_credentials),
                                        onClick = { askExportPassphrase = true },
                                        enabled = !uiState.isExportingSettings && !uiState.isImportingSettings,
                                        loading = uiState.isExportingSettings && exportWithCredentials,
                                    )
                                }
                            }
                            item { Text(stringResource(R.string.settings_export_saved_hint), style = MaterialTheme.typography.bodySmall) }
                            item { Text(stringResource(R.string.settings_backup_warning), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                            item { SettingsSubheader(stringResource(R.string.settings_section_general_restore)) }
                            item {
                                SettingsSingleAction(
                                    text = if (uiState.isImportingSettings) stringResource(R.string.settings_importing) else stringResource(R.string.settings_import),
                                    onClick = { requestExit { launchBackupPicker { importLauncher.launch(arrayOf("application/json", "text/json", "text/plain")) } } },
                                    enabled = !uiState.isExportingSettings && !uiState.isImportingSettings,
                                    loading = uiState.isImportingSettings,
                                )
                            }
                            item { Text(stringResource(R.string.settings_import_draft_hint), style = MaterialTheme.typography.bodySmall) }
                        }

                        SettingsCategory.STORAGE -> storageSettingsItems()
                        SettingsCategory.DIAGNOSTICS -> {
                            item { SettingsSubheader(stringResource(R.string.diagnostics_log_title)) }
                            item {
                                var enabled by remember { mutableStateOf(viewModel.diagnosticLogEnabled()) }
                                var sizeBytes by remember { mutableStateOf(viewModel.diagnosticLogSizeBytes()) }
                                SettingsGroup(
                                    subtitle = stringResource(R.string.diagnostics_log_hint),
                                ) {
                                    TvSettingRow(
                                        title = stringResource(R.string.diagnostics_log_enabled),
                                        body = stringResource(R.string.diagnostics_log_enabled_hint),
                                        checked = enabled,
                                        onCheckedChange = {
                                            enabled = it
                                            viewModel.setDiagnosticLogEnabled(it)
                                            sizeBytes = viewModel.diagnosticLogSizeBytes()
                                        },
                                    )
                                    var verboseLeftMs by remember { mutableStateOf(com.ambient.tv.diagnostics.DiagnosticLog.verboseRemainingMs()) }
                                    LaunchedEffect(enabled, verboseLeftMs > 0L) {
                                        // Refresh the remaining time while the detailed log runs.
                                        verboseLeftMs = com.ambient.tv.diagnostics.DiagnosticLog.verboseRemainingMs()
                                        while (verboseLeftMs > 0L) {
                                            kotlinx.coroutines.delay(30_000L)
                                            verboseLeftMs = com.ambient.tv.diagnostics.DiagnosticLog.verboseRemainingMs()
                                        }
                                    }
                                    TvSettingRow(
                                        title = stringResource(R.string.diagnostics_log_verbose),
                                        body = if (verboseLeftMs > 0L) stringResource(R.string.diagnostics_log_verbose_remaining,
                                            ((verboseLeftMs + 59_999L) / 60_000L).toInt()) else stringResource(R.string.diagnostics_log_verbose_hint),
                                        checked = enabled && verboseLeftMs > 0L,
                                        enabled = enabled,
                                        onCheckedChange = {
                                            com.ambient.tv.diagnostics.DiagnosticLog.setVerbose(it)
                                            verboseLeftMs = com.ambient.tv.diagnostics.DiagnosticLog.verboseRemainingMs()
                                        },
                                    )
                                    Text(
                                        stringResource(R.string.diagnostics_log_size, android.text.format.Formatter.formatShortFileSize(LocalContext.current, sizeBytes)),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    SettingsActionRow() {
                                        TvActionButton(
                                            text = stringResource(R.string.diagnostics_viewer_open),
                                            onClick = { showDiagnosticViewer = true },
                                        )
                                        TvActionButton(
                                            text = stringResource(R.string.diagnostics_export),
                                            onClick = {
                                                // Android TV often has no document picker: save to the app folder instead.
                                                val launched = runCatching { diagnosticExportLauncher.launch(viewModel.diagnosticZipName()) }.isSuccess
                                                if (!launched) viewModel.exportDiagnosticLog(null)
                                            },
                                        )
                                        // TV: the saved file is out of reach; offer it on the home network instead.
                                        TvActionButton(
                                            text = stringResource(R.string.diagnostics_share_network),
                                            onClick = viewModel::shareDiagnosticLogOnNetwork,
                                        )
                                        TvActionButton(
                                            text = stringResource(R.string.diagnostics_clear),
                                            onClick = { viewModel.clearDiagnosticLog(); sizeBytes = 0L },
                                        )
                                    }
                                }
                            }
                            item { SettingsSubheader(stringResource(R.string.device_caps_title)) }
                            item { DeviceCapabilitiesGroup() }
                            item { SettingsSubheader(stringResource(R.string.diagnostics_crash_title)) }
                            item {
                                val crash = remember { viewModel.lastCrash() }
                                val context = LocalContext.current
                                val chooserTitle = stringResource(R.string.diagnostics_crash_share)
                                SettingsGroup(
                                    subtitle = stringResource(R.string.diagnostics_crash_hint),
                                ) {
                                    Text(
                                        crash?.let {
                                            stringResource(R.string.diagnostics_crash_summary,
                                                android.text.format.DateFormat.getMediumDateFormat(context).format(java.util.Date(it.timeMs)) + " " +
                                                    android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(it.timeMs)),
                                                stringResource(when (it.kind) {
                                                    "crash_native" -> R.string.diagnostics_crash_kind_native
                                                    "anr" -> R.string.diagnostics_crash_kind_anr
                                                    "player_hang" -> R.string.diagnostics_crash_kind_player_hang
                                                    else -> R.string.diagnostics_crash_kind_crash
                                                }),
                                                it.headline.ifBlank { "–" })
                                        } ?: stringResource(R.string.diagnostics_crash_none),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    if (crash != null) SettingsActionRow() {
                                        TvActionButton(
                                            text = chooserTitle,
                                            onClick = {
                                                viewModel.shareCrashReport(chooserTitle) { intent ->
                                                    runCatching { context.startActivity(intent) }.isSuccess
                                                }
                                            },
                                        )
                                        // TV: no share target or reachable folder; offer it on the home network instead.
                                        TvActionButton(
                                            text = stringResource(R.string.diagnostics_share_network),
                                            onClick = viewModel::shareCrashReportOnNetwork,
                                        )
                                    }
                                }
                            }
                            item {
                                Text(
                                    stringResource(R.string.diagnostics_privacy),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }

                        SettingsCategory.ACCOUNTS -> accountsItems(uiState, accountServices, offeredAccountSources(handheldAccounts))
                        SettingsCategory.MODULES -> {
                            item(key = "modules:intro") { com.ambient.tv.ui.common.SettingsHint(stringResource(R.string.module_settings_description)) }
                            // Closing the app is no restart while background playback keeps the process alive.
                            if (moduleStates.values.any { it.restartRequired }) item(key = "modules:restart") {
                                val context = LocalContext.current
                                SettingsNavigationRow(
                                    title = stringResource(R.string.module_settings_restart_now),
                                    summary = stringResource(R.string.module_settings_restart),
                                    icon = Icons.Filled.RestartAlt,
                                    onClick = { com.ambient.tv.data.local.RestartApp.now(context, "apply system library changes") },
                                )
                            }
                            // One bundle from ./build.sh modular-local installs every module it holds.
                            item(key = "modules:file") {
                                SettingsNavigationRow(
                                    title = stringResource(R.string.module_settings_install_file),
                                    summary = stringResource(R.string.module_settings_file_hint),
                                    icon = Icons.Filled.FolderOpen,
                                    onClick = { moduleFileInstall = true },
                                )
                            }
                            item(key = "modules:list-header") { SettingsSubheader(stringResource(R.string.module_settings_page_list)) }
                            items(com.ambient.tv.modules.SystemModuleHost.supported.sortedBy { it.id }, key = { "module:" + it.id }) { module ->
                                val updates by com.ambient.tv.updates.PackageUpdateStatus.state.collectAsState()
                                val pending = updates.items.firstOrNull { it.kind == com.ambient.tv.updates.PackageUpdateKind.MODULE && it.id == module.id }
                                val stateText = stringResource(com.ambient.tv.modules.systemModuleStateLabel(module, moduleStates.getValue(module)))
                                SettingsNavigationRow(
                                    title = com.ambient.tv.modules.systemModuleName(module),
                                    summary = pending?.to?.let { stateText + " · " + stringResource(R.string.updates_version_new, it) } ?: stateText,
                                    icon = Icons.Filled.Extension,
                                    onClick = { installModule(module) },
                                )
                            }
                        }

                        SettingsCategory.ABOUT -> {
                            item { SettingsSubheader(stringResource(R.string.settings_section_general_app_updates)) }
                            item { AboutAppCard() }
                            if (BuildConfig.MODULE_PACKAGING == "full") item { com.ambient.tv.update.UpdateSettingsCard() }
                            // One switch for every downloadable part; the list lives in the network panel.
                            item(key = "updates:automatic") {
                                val updates by com.ambient.tv.updates.PackageUpdateStatus.state.collectAsState()
                                val context = LocalContext.current
                                TvSettingRow(
                                    title = stringResource(R.string.updates_automatic),
                                    body = stringResource(R.string.updates_automatic_hint),
                                    checked = updates.automatic,
                                    onCheckedChange = { com.ambient.tv.updates.PackageUpdateCenter.setAutomatic(context, it) },
                                )
                            }
                            item(key = "updates:open") {
                                val updates by com.ambient.tv.updates.PackageUpdateStatus.state.collectAsState()
                                val statusUi = com.ambient.tv.notifications.LocalConnectionStatusUi.current
                                if (statusUi != null) SettingsNavigationRow(
                                    title = stringResource(R.string.updates_open),
                                    summary = com.ambient.tv.updates.packageUpdatesSummary(updates),
                                    icon = Icons.Filled.SystemUpdate,
                                    onClick = { statusUi.openDetails(page = "updates") },
                                )
                            }
                            item { SettingsSubheader(stringResource(R.string.settings_about_playback)) }
                            items(aboutPlaybackComponents(), key = { "about-playback-${it.name}" }) { component ->
                                AboutComponentCard(component)
                            }
                            item { SettingsSubheader(stringResource(R.string.settings_about_services)) }
                            items(aboutServiceComponents(), key = { "about-service-${it.name}" }) { component ->
                                AboutComponentCard(component)
                            }
                            val gameComponents = aboutGameComponents()
                            if (gameComponents.isNotEmpty()) {
                                item { SettingsSubheader(stringResource(R.string.settings_about_games)) }
                                items(gameComponents, key = { "about-games-${it.name}" }) { component ->
                                    AboutComponentCard(component)
                                }
                            }
                            item { SettingsSubheader(stringResource(R.string.settings_about_artwork)) }
                            item { AboutGameIconsCard() }
                            item { AboutInputControllerArtworkCard() }
                            item { AboutRommLogoCard() }
                            item { AboutMoonlightLogoCard() }
                        }
                    }
                   }
                    // Rows above the chosen level: say so at the end of the page, so nothing seems missing.
                    selectedCategory.hiddenRowsLevel(rowLevel)?.let { more ->
                        item(key = "level:more-rows") {
                            com.ambient.tv.ui.common.SettingsHint(stringResource(R.string.settings_level_more_rows, stringResource(more.labelRes)))
                        }
                    }
                }
                   }
                  }
                if (listOverflow) {
                    OverlayLazyScrollbar(listState, Modifier.align(Alignment.CenterEnd).fillMaxHeight(), contentFocus = scrollbarContentFocus)
                }
            }
        }
    }

    if (showDiagnosticViewer) {
        DiagnosticLogViewer(
            loggingEnabled = viewModel.diagnosticLogEnabled(),
            onExport = {
                val launched = runCatching { diagnosticExportLauncher.launch(viewModel.diagnosticZipName()) }.isSuccess
                if (!launched) viewModel.exportDiagnosticLog(null)
            },
            onShareNetwork = viewModel::shareDiagnosticLogOnNetwork,
            onDismiss = { showDiagnosticViewer = false },
        )
    }
    playbackOverview?.let { snapshot ->
        PlaybackOverviewDialog(snapshot, onDismiss = { playbackOverview = null })
    }
    savedProfiles?.let { entries ->
        SavedProfilesDialog(entries, onDelete = { entry ->
            viewModel.deleteSavedProfile(entry)
            savedProfiles = viewModel.savedProfileEntries()
        }, onEditLive = { liveProfiles = viewModel.savedPlaybackOverview() }, onEditWidth = { key ->
            widthProfiles = viewModel.savedPlaybackOverview() to key
        }, onEditDefaults = {
            savedProfiles = null
            openSettingsPage(SettingsCategory.PLAYBACK, "player-playback-defaults")
        }, onForgetRememberTarget = { entry ->
            viewModel.forgetRememberTarget(entry)
            savedProfiles = viewModel.savedProfileEntries()
        }, onDismiss = { savedProfiles = null })
    }
    widthProfiles?.let { (snapshot, key) ->
        val live = key?.startsWith("live:") == true
        WidthProfileDialog(snapshot, live = live,
            startResolution = key?.removePrefix("live:") ?: snapshot.profiles.keys.firstOrNull { it.startsWith("width:") } ?: "width:1920",
            save = if (live) viewModel::saveLiveResolutionProfile else viewModel::saveResolutionProfile,
            onDismiss = {
                widthProfiles = null
                if (savedProfiles != null) savedProfiles = viewModel.savedProfileEntries()
            })
    }
    liveProfiles?.let { snapshot ->
        LiveTvProfileDialog(snapshot, save = viewModel::saveLiveResolutionProfile, onDismiss = {
            liveProfiles = null
            if (savedProfiles != null) savedProfiles = viewModel.savedProfileEntries()
        })
    }

    accentPickerRole?.let { role ->
        val playback = role == AccentColorRole.PLAYBACK
        AccentColorPickerDialog(
            value = if (playback) com.ambient.tv.ui.theme.normalizedCustomPlaybackAccentHex(
                uiState.customPlaybackAccentHex, uiState.customAccentHex,
            ) else uiState.customAccentHex,
            onValueChange = if (playback) viewModel::onCustomPlaybackAccentHexChanged else viewModel::onCustomAccentHexChanged,
            onDismiss = { accentPickerRole = null },
            title = stringResource(if (playback) R.string.settings_playback_accent else R.string.settings_primary_accent),
        )
    }

    if (showExitConfirmation) {
        AppDialog(
            onDismiss = { showExitConfirmation = false },
            title = stringResource(R.string.settings_exit_app_confirm_title),
            hint = stringResource(R.string.settings_exit_app_confirm_hint),
            scrollable = false,
            footer = {
                TvActionButton(
                    text = stringResource(R.string.settings_link_cancel),
                    onClick = { showExitConfirmation = false },
                    modifier = Modifier.dialogFooterStart(),
                )
                TvActionButton(
                    text = stringResource(R.string.settings_exit_app_action),
                    icon = Icons.Filled.PowerSettingsNew,
                    onClick = onExitApp,
                )
            },
        )
    }
}



private data class AboutComponent(
    val badge: String,
    val name: String,
    val version: String,
    val roleRes: Int,
    val source: String,
    val ref: String? = null,
)

private fun String.shortRef(): String = takeIf { it.isNotBlank() }?.take(9).orEmpty()

/**
 * Whether this APK really ships lib<name>.so for the running ABI, extracted or not: About lists
 * a bundled native component only when this build actually contains it.
 */
private fun shipsNativeLibrary(name: String): Boolean = shippedNativeLibraries.getOrPut(name) {
    runCatching {
        (AboutComponent::class.java.classLoader as? dalvik.system.BaseDexClassLoader)?.findLibrary(name) != null
    }.getOrDefault(false)
}

private val shippedNativeLibraries = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

private fun aboutPlaybackComponents() = listOfNotNull(
    AboutComponent("VLC", "libVLC", BuildConfig.LIBVLC_VERSION, R.string.settings_about_role_video_engine, "VideoLAN / Maven Central"),
    AboutComponent("mpv", "mpv-android", BuildConfig.MPV_ANDROID_VERSION, R.string.settings_about_role_video_engine, "mpv-android / GitHub", BuildConfig.MPV_ANDROID_REF.shortRef()),
    AboutComponent("M3", "AndroidX Media3", BuildConfig.MEDIA3_VERSION, R.string.settings_about_role_android_player, "AndroidX / Google"),
    AboutComponent("pM", "projectM", BuildConfig.PROJECTM_VERSION, R.string.settings_about_role_visualizer, "projectM-visualizer / GitHub"),
    AboutComponent("SVP", "Open-SVPFlow", BuildConfig.SVPFLOW_VERSION, R.string.settings_about_role_motion, "Z1xus/open-svpflow / GitHub", BuildConfig.SVPFLOW_REF.shortRef()),
    // Built with mpv-android; the decoders every mpv playback goes through.
    AboutComponent("FF", "FFmpeg", BuildConfig.FFMPEG_VERSION, R.string.settings_about_role_ffmpeg,
        "FFmpeg / mpv-android build", BuildConfig.FFMPEG_REF.shortRef()).takeIf { shipsNativeLibrary("avcodec") },
)

private fun aboutGameComponents(): List<AboutComponent> {
    // rcheevos is compiled into the LibretroDroid library.
    val libretro = shipsNativeLibrary("libretrodroid")
    return listOfNotNull(
        AboutComponent("LR", "LibretroDroid", BuildConfig.LIBRETRODROID_REF.shortRef(), R.string.settings_about_role_libretro,
            "rommapp/argosy-launcher / GitHub", BuildConfig.LIBRETRODROID_REF.shortRef()).takeIf { libretro },
        AboutComponent("RA", "rcheevos", BuildConfig.RCHEEVOS_VERSION, R.string.settings_about_role_achievements,
            "RetroAchievements / GitHub", BuildConfig.RCHEEVOS_REF.shortRef()).takeIf { libretro },
        AboutComponent("SL", "librashader", BuildConfig.LIBRASHADER_VERSION, R.string.settings_about_role_librashader,
            "SnowflakePowered/librashader / GitHub", BuildConfig.LIBRASHADER_REF.shortRef())
            .takeIf { BuildConfig.LIBRASHADER_NATIVE && shipsNativeLibrary("librashader_capi") },
    )
}

private fun aboutServiceComponents() = listOf(
    AboutComponent("ST", "SmartTube", BuildConfig.SMARTTUBE_VERSION, R.string.settings_about_role_youtube, "yuliskov / GitHub", BuildConfig.SMARTTUBE_REF.shortRef()),
    AboutComponent("MSC", "MediaServiceCore", BuildConfig.MEDIA_SERVICE_CORE_REF.shortRef(), R.string.settings_about_role_youtube_core, "yuliskov / GitHub", BuildConfig.MEDIA_SERVICE_CORE_REF.shortRef()),
    AboutComponent("SM", "SharedModules", BuildConfig.SHARED_MODULES_REF.shortRef(), R.string.settings_about_role_shared, "yuliskov / GitHub", BuildConfig.SHARED_MODULES_REF.shortRef()),
) + listOfNotNull(
    // Optional native integrations belong in About only when this APK actually ships them.
    AboutComponent("SP", "Spotify Rusty", BuildConfig.SPOTIFY_RUSTY_VERSION, R.string.settings_about_role_spotify,
        "SerafiniJose/rusty / GitHub").takeIf { BuildConfig.SPOTIFY_ENABLED },
    AboutComponent("MG", "Monogram", BuildConfig.MONOGRAM_VERSION, R.string.settings_about_role_telegram,
        "monogram-android / GitHub", BuildConfig.MONOGRAM_REF.shortRef()).takeIf { BuildConfig.MONOGRAM_NATIVE },
    AboutComponent("ML", "Moonlight", BuildConfig.MOONLIGHT_UPSTREAM_REF.shortRef(), R.string.moonlight_about_role,
        "moonlight-stream / GitHub · GPL-3.0", BuildConfig.MOONLIGHT_UPSTREAM_REF.shortRef()).takeIf { BuildConfig.MOONLIGHT_NATIVE },
)

@Composable
private fun AboutAppCard() {
    var focused by remember { mutableStateOf(false) }
    SettingsGroup(card = true) {
        DeviceActionRow(
            modifier = Modifier
                .fillMaxWidth()
                .onFocusChanged { focused = it.isFocused }
                .focusable()
                .animatedFocusBorder(focused, RoundedCornerShape(10.dp), MaterialTheme.colorScheme.primary),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(72.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f))
                    .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f), RoundedCornerShape(18.dp)),
                contentAlignment = Alignment.Center,
            ) {
                BrandMark(size = 46.dp, contentDescription = null)
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                BrandWordmark(height = 26.dp)
                Text(
                    stringResource(R.string.settings_about_app_version, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                Text(
                    stringResource(R.string.settings_about_app_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun AboutGameIconsCard() {
    var showNotice by remember { mutableStateOf(false) }
    SettingsGroup(
        title = stringResource(R.string.settings_about_game_icons_title),
        subtitle = "RetroArch Assets · XMB Monochrome",
        card = true,
    ) {
        Text(
            stringResource(R.string.settings_about_game_icons_credit),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            "Creative Commons Attribution 4.0 International (CC BY 4.0)",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        SettingsActionRow {
            TvActionButton(
                text = stringResource(R.string.settings_about_game_icons_details),
                onClick = { showNotice = true },
            )
        }
    }
    if (showNotice) {
        val resources = LocalContext.current.resources
        val notice = remember(resources) {
            resources.openRawResource(R.raw.game_system_icons_notice).bufferedReader().use { it.readText() }
        }
        val license = remember(resources) {
            resources.openRawResource(R.raw.game_system_icons_cc_by_4_0).bufferedReader().use { it.readText() }
        }
        AppDialog(
            onDismiss = { showNotice = false },
            title = stringResource(R.string.settings_about_game_icons_title),
            hint = stringResource(R.string.settings_about_game_icons_modifications),
            fillHeight = true,
        ) {
            Text(notice, style = MaterialTheme.typography.bodySmall)
            Text(license, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun AboutComponentCard(component: AboutComponent) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(12.dp)
    DeviceActionRow(
        modifier = Modifier
            .fillMaxWidth()
            .onFocusChanged { focused = it.isFocused }
            .focusable()
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.30f), shape)
            .animatedFocusBorder(focused, shape, MaterialTheme.colorScheme.primary.copy(alpha = 0.96f), unfocusedColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.07f))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(54.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.12f))
                .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.30f), RoundedCornerShape(14.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Text(component.badge, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            DeviceActionRow(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(component.name, style = MaterialTheme.typography.titleMedium)
                Text(component.version, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            }
            Text(stringResource(component.roleRes), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            DeviceActionRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.settings_about_source, component.source), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                component.ref?.takeIf { it.isNotBlank() && it != component.version }?.let { ref ->
                    Text(stringResource(R.string.settings_about_commit, ref), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun LanguageChoiceRow(
    label: String,
    description: String?,
    selected: String,
    onSelected: (String) -> Unit,
    supportedTags: List<String>,
    /** UI languages: installed packs; other pack languages are marked for download. */
    installedPacks: Set<String>? = null,
    downloading: String? = null,
) {
    SettingsSelect(label = label, description = description, options = buildList {
        add(SettingsSelectOption(
            text = stringResource(R.string.settings_language_auto),
            selected = selected == LanguagePreferences.AUTO,
            onClick = { onSelected(LanguagePreferences.AUTO) },
        ))
        supportedTags.forEach { tag ->
            val name = when (tag) {
                "de" -> stringResource(R.string.settings_language_german)
                "en" -> stringResource(R.string.settings_language_english)
                else -> LanguagePreferences.uiLanguageLabel(tag)
            }
            val packMissing = installedPacks != null && com.ambient.tv.data.l10n.LanguagePackStore.isPackLanguage(tag) &&
                tag !in installedPacks
            add(SettingsSelectOption(
                text = when {
                    downloading == tag -> stringResource(R.string.settings_language_downloading, name)
                    packMissing -> stringResource(R.string.settings_language_download, name)
                    else -> name
                },
                selected = selected == tag,
                onClick = { onSelected(tag) },
            ))
        }
        // Preserve imported/older choices without silently replacing their stored value.
        if (selected != LanguagePreferences.AUTO && selected !in supportedTags) {
            add(SettingsSelectOption(
                text = selected.uppercase(java.util.Locale.ROOT),
                selected = true,
                onClick = { onSelected(selected) },
            ))
        }
    })
}

/**
 * Installs a language pack file (ambient-tv-lang-<tag>.zip from GitHub or `./build.sh lang-packs`)
 * from device/USB storage, a Files source or the system document picker, without any download.
 */
@Composable
private fun LanguagePackFileAction(viewModel: SettingsViewModel) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var picking by remember { mutableStateOf(false) }
    val documentPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.installLanguagePackUri(uri)
    }
    val hasDocumentPicker = remember {
        val intent = android.content.Intent(android.content.Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(android.content.Intent.CATEGORY_OPENABLE).setType("application/zip")
        // Android TV registers a stub that only shows "no app can do this"; it is not a picker.
        context.packageManager.queryIntentActivities(intent, 0)
            .any { it.activityInfo.packageName != "com.android.tv.frameworkpackagestubs" }
    }
    SettingsSingleAction(
        text = stringResource(R.string.settings_language_pack_file),
        onClick = { picking = true },
        modifier = Modifier.describesSetting(stringResource(R.string.settings_language_pack_file_hint)),
    )
    if (picking) {
        val source = remember {
            TextFileImportSource(
                sources = viewModel.languagePackFileSources(),
                deviceRoots = viewModel.languagePackDeviceRoots(),
                hasDeviceAccess = viewModel::hasLanguagePackDeviceAccess,
                root = viewModel::languagePackFileRoot,
                listDevice = viewModel::listLanguagePackDeviceFiles,
                listRemote = viewModel::listLanguagePackFiles,
                pickDevice = { picking = false; viewModel.installLanguagePackDeviceFile(it) },
                pickRemote = { fileSource, path -> picking = false; viewModel.installLanguagePackFile(fileSource, path) },
            )
        }
        TextFileImportDialog(
            source,
            stringResource(R.string.settings_language_pack_file_title),
            stringResource(R.string.settings_language_pack_file_empty),
            onSystemPicker = if (hasDocumentPicker) {
                {
                    picking = false
                    runBestEffort { documentPicker.launch(arrayOf("application/zip", "application/octet-stream")) }
                }
            } else null,
            onDismiss = { picking = false },
        )
    }
}

/** Automatic wake can only be switched while a usable MAC address is entered for that system. */
internal fun isUsableWakeMac(macAddress: String): Boolean =
    runCatching { com.ambient.tv.data.files.WakeOnLan.packet(macAddress.trim()) }.isSuccess

@Composable
internal fun SettingsSubheader(title: String, firstInContent: Boolean = false) {
    SettingsSectionHeader(title, firstInContent = firstInContent)
}

@Composable
internal fun SettingsGroup(
    title: String? = null,
    subtitle: String? = null,
    card: Boolean = false,
    /** Starts folded behind a header chip (lists of shown sections); the open state lasts the session. */
    collapsible: Boolean = false,
    /**
     * The subtitle says what the group's settings are for: where a description field exists it shows
     * there while the focus is in the group. Only for groups with controls; facts stay a line.
     */
    explains: Boolean = false,
    content: @Composable () -> Unit,
) {
    val sectionText = subtitle.takeIf { explains }
    if (collapsible && title != null) {
        var expanded by androidx.compose.runtime.saveable.rememberSaveable(title) { mutableStateOf(false) }
        Column(Modifier.fillMaxWidth().describesSection(sectionText), verticalArrangement = Arrangement.spacedBy(LocalUiTokens.current.compactGap)) {
            com.ambient.tv.ui.common.TvChip(
                text = title,
                selected = expanded,
                icon = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                onClick = { expanded = !expanded },
            )
            if (expanded) {
                if (explains) com.ambient.tv.ui.common.SettingsSectionIntro(subtitle) else if (subtitle != null) com.ambient.tv.ui.common.SettingsHint(subtitle)
                content()
            }
        }
        return
    }
    val surface = if (card) Modifier
        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.30f), RoundedCornerShape(10.dp))
        .border(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.07f), RoundedCornerShape(10.dp))
        .padding(14.dp) else Modifier
    Column(
        modifier = Modifier.fillMaxWidth().describesSection(sectionText).then(surface),
        verticalArrangement = Arrangement.spacedBy(LocalUiTokens.current.compactGap),
    ) {
        if (title != null) SettingsGroupHeader(title)
        if (explains) com.ambient.tv.ui.common.SettingsSectionIntro(subtitle) else if (subtitle != null) com.ambient.tv.ui.common.SettingsHint(subtitle)
        content()
    }
}

/** Add-row chips for the rows a media server ranks itself; the genre chip opens the genre picker. */
private fun rankedHomeSources(context: android.content.Context, system: String): List<Pair<String, Pair<String, String>>> {
    val mediaSystem = MediaSystem.fromKey(system)
    val name = mediaSystem?.customName ?: mediaSystem?.let { context.getString(it.label) } ?: system
    return listOfNotNull(
        HomeRowDefinition.CONTENT_TOP_UNWATCHED,
        HomeRowDefinition.CONTENT_BECAUSE_WATCHED,
        HomeRowDefinition.CONTENT_WATCHED,
        HomeRowDefinition.CONTENT_HUBS.takeIf { system == HomeRowDefinition.SYSTEM_PLEX },
    ).map { key -> HomeRowDefinition(system = system, contentKey = key).displayTitle(context) to (system to key) } +
        (context.getString(R.string.settings_home_source_top_genre, name) to (system to HomeRowDefinition.CONTENT_TOP_GENRE))
}

@Composable
private fun homeRowSystemGroupTitle(system: String): String {
    MediaSystem.fromKey(system)?.let { return systemName(it) }
    return when (system) {
        HomeRowDefinition.SYSTEM_GAMES -> stringResource(R.string.game_library_title)
        HomeRowDefinition.SYSTEM_PHOTOS -> stringResource(R.string.settings_photos_title)
        HomeRowDefinition.SYSTEM_ALL -> stringResource(R.string.settings_home_group_all)
        else -> system
    }
}

/** Whether this add-chip should be offered: system ready, and not already in the editor list.
 *  The "Top by genre …" opener stays visible so further genres can still be picked. */
private fun homeRowAddChipVisible(system: String, contentKey: String, state: SettingsUiState): Boolean {
    if (!homeRowSourceAddable(system, contentKey, state)) return false
    if (contentKey == HomeRowDefinition.CONTENT_TOP_GENRE) return true
    return !homeRowAlreadyPresent(system, contentKey, state)
}

@Composable
private fun HomeRowAddButtons(
    state: SettingsUiState,
    onAdd: (String, String) -> Unit,
    onPickGenre: (String) -> Unit,
    onPickRadioFacet: (String) -> Unit,
    onCloseGenrePicker: () -> Unit,
) {
    val context = LocalContext.current
    // My Media offers the same rows as the servers (ranked rows included), grouped with them.
    val mediaServers = listOf(HomeRowDefinition.SYSTEM_PLEX, HomeRowDefinition.SYSTEM_JELLYFIN, HomeRowDefinition.SYSTEM_EMBY, HomeRowDefinition.SYSTEM_MY_MEDIA)
    val base = listOf(
        stringResource(R.string.settings_home_source_all_continue) to (HomeRowDefinition.SYSTEM_ALL to "continue"),
        stringResource(R.string.settings_home_source_plex_continue) to (HomeRowDefinition.SYSTEM_PLEX to "continue"),
        stringResource(R.string.settings_home_source_plex_recent) to (HomeRowDefinition.SYSTEM_PLEX to "recent"),
        stringResource(R.string.settings_home_source_plex_collections) to (HomeRowDefinition.SYSTEM_PLEX to "collections"),
        stringResource(R.string.settings_home_source_plex_libraries) to (HomeRowDefinition.SYSTEM_PLEX to "libraries"),
        stringResource(R.string.settings_home_source_jellyfin_continue) to (HomeRowDefinition.SYSTEM_JELLYFIN to "continue"),
        stringResource(R.string.settings_home_source_jellyfin_recent) to (HomeRowDefinition.SYSTEM_JELLYFIN to "recent"),
        stringResource(R.string.settings_home_source_jellyfin_collections) to (HomeRowDefinition.SYSTEM_JELLYFIN to "collections"),
        stringResource(R.string.settings_home_source_jellyfin_libraries) to (HomeRowDefinition.SYSTEM_JELLYFIN to "libraries"),
        stringResource(R.string.settings_home_source_emby_continue) to (HomeRowDefinition.SYSTEM_EMBY to "continue"),
        stringResource(R.string.settings_home_source_emby_recent) to (HomeRowDefinition.SYSTEM_EMBY to "recent"),
        stringResource(R.string.settings_home_source_emby_collections) to (HomeRowDefinition.SYSTEM_EMBY to "collections"),
        stringResource(R.string.settings_home_source_emby_libraries) to (HomeRowDefinition.SYSTEM_EMBY to "libraries"),
        *listOf("continue", "recent", "collections", "libraries").map { key ->
            HomeRowDefinition(system = HomeRowDefinition.SYSTEM_MY_MEDIA, contentKey = key).displayTitle(context) to (HomeRowDefinition.SYSTEM_MY_MEDIA to key)
        }.toTypedArray(),
        *listOf("plex", "jellyfin", "emby").flatMap { system -> listOf("live", "recent_channels").map { key ->
            HomeRowDefinition(system = system, contentKey = key).displayTitle(context) to (system to key)
        } }.toTypedArray(),
        stringResource(R.string.settings_home_source_tvh_recent) to (HomeRowDefinition.SYSTEM_TVHEADEND to "recent_channels"),
        stringResource(R.string.settings_home_source_tvh_live) to (HomeRowDefinition.SYSTEM_TVHEADEND to "live"),
        stringResource(R.string.settings_home_source_tvh_guide) to (HomeRowDefinition.SYSTEM_TVHEADEND to "guide"),
        stringResource(R.string.settings_home_source_tvh_recordings) to (HomeRowDefinition.SYSTEM_TVHEADEND to "recordings"),
        stringResource(R.string.settings_home_source_tvh_timers) to (HomeRowDefinition.SYSTEM_TVHEADEND to "timers"),
        stringResource(R.string.settings_home_source_youtube_home) to (HomeRowDefinition.SYSTEM_YOUTUBE to "home"),
        stringResource(R.string.settings_home_source_youtube_subscriptions) to (HomeRowDefinition.SYSTEM_YOUTUBE to "subscriptions"),
        stringResource(R.string.settings_home_source_youtube_history) to (HomeRowDefinition.SYSTEM_YOUTUBE to "history"),
        stringResource(R.string.settings_home_source_youtube_playlists) to (HomeRowDefinition.SYSTEM_YOUTUBE to "playlists"),
        stringResource(R.string.nav_youtube_shorts) to (HomeRowDefinition.SYSTEM_YOUTUBE to "shorts"),
        stringResource(R.string.nav_youtube_music) to (HomeRowDefinition.SYSTEM_YOUTUBE to "music"),
        stringResource(R.string.nav_youtube_news) to (HomeRowDefinition.SYSTEM_YOUTUBE to "news"),
        stringResource(R.string.nav_youtube_gaming) to (HomeRowDefinition.SYSTEM_YOUTUBE to "gaming"),
        stringResource(R.string.nav_youtube_live) to (HomeRowDefinition.SYSTEM_YOUTUBE to "live"),
        stringResource(R.string.nav_youtube_kids) to (HomeRowDefinition.SYSTEM_YOUTUBE to "kids"),
        stringResource(R.string.settings_home_source_spotify_home) to (HomeRowDefinition.SYSTEM_SPOTIFY to "home"),
        stringResource(R.string.settings_home_source_spotify_liked) to (HomeRowDefinition.SYSTEM_SPOTIFY to "liked"),
        stringResource(R.string.settings_home_source_spotify_playlists) to (HomeRowDefinition.SYSTEM_SPOTIFY to "playlists"),
        stringResource(R.string.settings_home_source_spotify_albums) to (HomeRowDefinition.SYSTEM_SPOTIFY to "albums"),
        stringResource(R.string.settings_home_source_spotify_artists) to (HomeRowDefinition.SYSTEM_SPOTIFY to "artists"),
        stringResource(R.string.settings_home_source_spotify_now_playing) to (HomeRowDefinition.SYSTEM_SPOTIFY to "now_playing"),
        stringResource(R.string.telegram_recent) to (HomeRowDefinition.SYSTEM_TELEGRAM to "recent"),
        stringResource(R.string.telegram_channels) to (HomeRowDefinition.SYSTEM_TELEGRAM to "channels"),
        stringResource(R.string.telegram_videos) to (HomeRowDefinition.SYSTEM_TELEGRAM to "videos"),
        stringResource(R.string.telegram_youtube) to (HomeRowDefinition.SYSTEM_TELEGRAM to "youtube"),
        stringResource(R.string.telegram_audio) to (HomeRowDefinition.SYSTEM_TELEGRAM to "audio"),
        stringResource(R.string.x_section_for_you) to (HomeRowDefinition.SYSTEM_X to "for_you"),
        stringResource(R.string.x_section_following) to (HomeRowDefinition.SYSTEM_X to "following"),
        stringResource(R.string.x_section_videos) to (HomeRowDefinition.SYSTEM_X to "videos"),
        stringResource(R.string.nav_youtube_subscriptions) to (HomeRowDefinition.SYSTEM_X to "subscriptions"),
        stringResource(R.string.settings_home_source_radio_popular) to (HomeRowDefinition.SYSTEM_RADIO to HomeRowDefinition.RADIO_POPULAR),
        stringResource(R.string.settings_home_source_radio_favorites) to (HomeRowDefinition.SYSTEM_RADIO to HomeRowDefinition.RADIO_FAVORITES),
        stringResource(R.string.settings_home_source_radio_recent) to (HomeRowDefinition.SYSTEM_RADIO to HomeRowDefinition.RADIO_RECENT),
        stringResource(R.string.game_library_all) to (HomeRowDefinition.SYSTEM_GAMES to HomeRowDefinition.GAMES_ALL),
        stringResource(R.string.game_library_home_favorites) to (HomeRowDefinition.SYSTEM_GAMES to HomeRowDefinition.GAMES_FAVORITES),
        stringResource(R.string.game_library_home_recent) to (HomeRowDefinition.SYSTEM_GAMES to HomeRowDefinition.GAMES_RECENT),
        stringResource(R.string.game_library_home_recent) to (HomeRowDefinition.SYSTEM_ROMM to HomeRowDefinition.GAMES_RECENT),
        stringResource(R.string.game_library_home_favorites) to (HomeRowDefinition.SYSTEM_ROMM to HomeRowDefinition.GAMES_FAVORITES),
        stringResource(R.string.game_library_all) to (HomeRowDefinition.SYSTEM_ROMM to HomeRowDefinition.GAMES_ALL),
        stringResource(R.string.game_library_all) to (HomeRowDefinition.SYSTEM_MOONLIGHT to HomeRowDefinition.GAMES_ALL),
        stringResource(R.string.game_library_home_favorites) to (HomeRowDefinition.SYSTEM_MOONLIGHT to HomeRowDefinition.GAMES_FAVORITES),
        stringResource(R.string.game_library_home_recent) to (HomeRowDefinition.SYSTEM_MOONLIGHT to HomeRowDefinition.GAMES_RECENT),
        stringResource(R.string.settings_home_source_photos_recent) to (HomeRowDefinition.SYSTEM_PHOTOS to "recent"),
        stringResource(R.string.trailers_cinema) to (HomeRowDefinition.SYSTEM_TRAILERS to "CINEMA"),
        stringResource(R.string.trailers_upcoming) to (HomeRowDefinition.SYSTEM_TRAILERS to "UPCOMING"),
        stringResource(R.string.trailers_movies) to (HomeRowDefinition.SYSTEM_TRAILERS to "MOVIES"),
        stringResource(R.string.trailers_series) to (HomeRowDefinition.SYSTEM_TRAILERS to "SERIES"),
    ).filter { (_, source) -> homeRowAddChipVisible(source.first, source.second, state) }
        .map { (label, source) -> (MediaSystem.fromKey(source.first)?.renamed(label) ?: label) to source }
    val options = buildList {
        mediaServers.forEach { system ->
            addAll(base.filter { it.second.first == system })
            if (homeRowSourceAddable(system, HomeRowDefinition.CONTENT_WATCHED, state)) {
                addAll(
                    rankedHomeSources(context, system).filter { (_, source) ->
                        homeRowAddChipVisible(source.first, source.second, state)
                    },
                )
            }
        }
        addAll(base.filter { it.second.first !in mediaServers })
    }
    val radioFacetAvailable = state.radioEnabled
    if (options.isEmpty() && !radioFacetAvailable) {
        Text(
            stringResource(R.string.settings_home_add_row_none),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    } else {
        // Short per-system groups instead of one mega horizontal row.
        val systemOrder = listOf(HomeRowDefinition.SYSTEM_ALL) + mediaServers + listOf(
            HomeRowDefinition.SYSTEM_TVHEADEND,
            HomeRowDefinition.SYSTEM_YOUTUBE,
            HomeRowDefinition.SYSTEM_TELEGRAM,
            HomeRowDefinition.SYSTEM_X,
            HomeRowDefinition.SYSTEM_SPOTIFY,
            HomeRowDefinition.SYSTEM_RADIO,
            HomeRowDefinition.SYSTEM_GAMES,
            HomeRowDefinition.SYSTEM_ROMM,
            HomeRowDefinition.SYSTEM_MOONLIGHT,
            HomeRowDefinition.SYSTEM_PHOTOS,
            HomeRowDefinition.SYSTEM_TRAILERS,
        )
        val grouped = options.groupBy { it.second.first }
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            systemOrder.filter { it in grouped || (it == HomeRowDefinition.SYSTEM_RADIO && radioFacetAvailable) }.forEach { system ->
                val chips = grouped[system].orEmpty()
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = homeRowSystemGroupTitle(system),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (chips.isNotEmpty()) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(chips) { (label, source) ->
                                val genreChip = source.second == HomeRowDefinition.CONTENT_TOP_GENRE
                                val picker = state.homeGenrePicker
                                com.ambient.tv.ui.common.TvChip(
                                    text = label,
                                    selected = genreChip && picker != null &&
                                        picker.system == source.first && picker.radioKind == null,
                                    onClick = {
                                        if (genreChip) onPickGenre(source.first) else onAdd(source.first, source.second)
                                    },
                                )
                            }
                        }
                    }
                    if (system == HomeRowDefinition.SYSTEM_RADIO && radioFacetAvailable) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            item {
                                com.ambient.tv.ui.common.TvChip(
                                    text = stringResource(R.string.radio_genres),
                                    selected = state.homeGenrePicker?.radioKind == HomeRowDefinition.RADIO_GENRE,
                                    onClick = { onPickRadioFacet(HomeRowDefinition.RADIO_GENRE) },
                                )
                            }
                            item {
                                com.ambient.tv.ui.common.TvChip(
                                    text = stringResource(R.string.radio_countries),
                                    selected = state.homeGenrePicker?.radioKind == HomeRowDefinition.RADIO_COUNTRY,
                                    onClick = { onPickRadioFacet(HomeRowDefinition.RADIO_COUNTRY) },
                                )
                            }
                            item {
                                com.ambient.tv.ui.common.TvChip(
                                    text = stringResource(R.string.radio_languages),
                                    selected = state.homeGenrePicker?.radioKind == HomeRowDefinition.RADIO_LANGUAGE,
                                    onClick = { onPickRadioFacet(HomeRowDefinition.RADIO_LANGUAGE) },
                                )
                            }
                        }
                    }
                }
            }
            // The engine is asked for the available feeds in the background. Without this the
            // SmartTube group is simply missing for a moment, which reads like a missing feature.
            if (state.youtubeEnabled && state.youtubeAvailable && !state.youtubeAuthKnown) {
                Text(
                    stringResource(R.string.settings_home_source_youtube_loading),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
    state.homeGenrePicker?.let { picker ->
        if (picker.system == HomeRowDefinition.SYSTEM_RADIO && picker.radioKind != null) {
            val kind = picker.radioKind
            val kindLabel = stringResource(when (kind) {
                HomeRowDefinition.RADIO_COUNTRY -> R.string.radio_countries
                HomeRowDefinition.RADIO_LANGUAGE -> R.string.radio_languages
                else -> R.string.radio_genres
            })
            Text(
                stringResource(R.string.settings_home_radio_facet_pick, kindLabel),
                style = MaterialTheme.typography.titleSmall,
            )
            fun contentKey(facet: com.ambient.tv.data.radio.RadioFacet): String = when (kind) {
                HomeRowDefinition.RADIO_COUNTRY -> HomeRowDefinition.radioCountry(facet.id)
                HomeRowDefinition.RADIO_LANGUAGE -> HomeRowDefinition.radioLanguage(facet.id)
                else -> HomeRowDefinition.radioGenre(facet.id)
            }
            val available = picker.radioFacets.filter { facet ->
                !homeRowAlreadyPresent(HomeRowDefinition.SYSTEM_RADIO, contentKey(facet), state)
            }
            when {
                picker.loading -> Text(
                    stringResource(R.string.settings_home_radio_facet_loading),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                picker.radioFacets.isEmpty() -> Text(
                    stringResource(R.string.settings_home_radio_facet_none),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                available.isEmpty() -> Text(
                    stringResource(R.string.settings_home_radio_facet_all_added),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                else -> {
                    val displayLocale = LocalContext.current.resources.configuration.locales[0]
                    SettingsSelect(options = available.map { facet ->
                        val label = when (kind) {
                            HomeRowDefinition.RADIO_COUNTRY -> runCatching {
                                java.util.Locale.Builder().setRegion(facet.id).build()
                                    .getDisplayCountry(displayLocale)
                                    .takeIf(String::isNotBlank)
                            }.getOrNull() ?: facet.name
                            HomeRowDefinition.RADIO_LANGUAGE ->
                                radioLanguageDisplayName(facet.languageCode, facet.name, displayLocale) ?: facet.name
                            else -> facet.name
                        }
                        SettingsSelectOption(
                        text = "$label · " + stringResource(R.string.radio_station_count, facet.stationCount),
                        selected = false,
                        onClick = { onAdd(HomeRowDefinition.SYSTEM_RADIO, contentKey(facet)) },
                        )
                    })
                }
            }
        } else {
            val mediaSystem = MediaSystem.fromKey(picker.system)
            Text(
                stringResource(R.string.settings_home_genre_pick, mediaSystem?.let { systemName(it) } ?: picker.system),
                style = MaterialTheme.typography.titleSmall,
            )
            val availableGenres = picker.genres.filter { genre ->
                !homeRowAlreadyPresent(picker.system, HomeRowDefinition.topGenre(genre), state)
            }
            when {
                picker.loading -> Text(stringResource(R.string.settings_home_genre_loading), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                picker.genres.isEmpty() -> Text(stringResource(R.string.settings_home_genre_none), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                availableGenres.isEmpty() -> Text(
                    stringResource(R.string.settings_home_genre_all_added),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                else -> SettingsSelect(options = availableGenres.map { genre ->
                    SettingsSelectOption(
                        text = genre,
                        selected = false,
                        onClick = { onAdd(picker.system, HomeRowDefinition.topGenre(genre)) },
                    )
                })
            }
        }
        SettingsSingleAction(text = stringResource(R.string.settings_home_genre_done), onClick = onCloseGenrePicker)
    }
}

@Composable
private fun HomeRowEditorItem(
    row: HomeRowDefinition,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onUpdate: (HomeRowDefinition) -> Unit,
    onMove: (String, Int) -> Unit,
    onRemove: () -> Unit,
) {
    val context = LocalContext.current
    val system = MediaSystem.fromKey(row.system)
    val sourceName = system?.customName ?: system?.brand ?: homeRowSystemGroupTitle(row.system)
    val sourceTitle = row.copy(title = "").displayTitle(context).removePrefix("$sourceName: ")
    SettingsGroup(title = row.displayTitle(context), subtitle = "$sourceName · $sourceTitle") {
        TvSettingRow(title = stringResource(R.string.settings_home_visible), checked = row.enabled,
            onCheckedChange = { onUpdate(row.copy(enabled = it)) },
            leadingContent = system?.let { source -> { com.ambient.tv.ui.common.SystemLogo(source, size = 20.dp) } })
        TvTextField(
            value = row.title,
            onValueChange = { onUpdate(row.copy(title = it.take(80))) },
            label = stringResource(R.string.settings_home_custom_title),
            modifier = Modifier.fillMaxWidth(),
        )
        // Live channel cards and SmartTube's 16:9 video thumbnails have fixed geometry.
        // Home's "list" mode currently shares landscape cards; don't offer ignored controls.
        if (row.system != HomeRowDefinition.SYSTEM_YOUTUBE &&
            row.contentKey !in setOf("live", "recent_channels")) {
            Text(stringResource(R.string.settings_home_display))
            SettingsSelect(options = HomeRowDefinition.DISPLAY_MODES.map { mode ->
                SettingsSelectOption(
                    text = when (mode) {
                        HomeRowDefinition.DISPLAY_POSTER -> stringResource(R.string.settings_home_display_poster)
                        HomeRowDefinition.DISPLAY_LIST -> stringResource(R.string.settings_home_display_list)
                        else -> stringResource(R.string.settings_home_display_landscape)
                    },
                    selected = row.displayMode == mode,
                    onClick = { onUpdate(row.copy(displayMode = mode)) },
                )
            })
        }
        DeviceActionRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TvActionButton(text = stringResource(R.string.settings_home_move_up), onClick = { onMove(row.id, -1) }, enabled = canMoveUp)
            TvActionButton(text = stringResource(R.string.settings_home_move_down), onClick = { onMove(row.id, 1) }, enabled = canMoveDown)
            TvActionButton(text = stringResource(R.string.settings_home_remove), onClick = onRemove)
        }
    }
}

@Composable
private fun accentLabel(key: String): String = when (key) {
    "gold" -> stringResource(R.string.accent_gold)
    "orange" -> stringResource(R.string.accent_orange)
    "blue" -> stringResource(R.string.accent_blue)
    "teal" -> stringResource(R.string.accent_teal)
    "green" -> stringResource(R.string.accent_green)
    "purple" -> stringResource(R.string.accent_purple)
    "pink" -> stringResource(R.string.accent_pink)
    "red" -> stringResource(R.string.accent_red)
    "artwork" -> stringResource(R.string.accent_artwork)
    "custom" -> stringResource(R.string.accent_custom)
    else -> key
}


@Composable
private fun introAnimationLabel(key: String): String = when (key) {
    IntroAnimation.OFF -> stringResource(R.string.settings_intro_off)
    IntroAnimation.HORIZON -> stringResource(R.string.settings_intro_horizon)
    IntroAnimation.SIGNATURE -> stringResource(R.string.settings_intro_signature)
    IntroAnimation.PRISM -> stringResource(R.string.settings_intro_prism)
    else -> stringResource(R.string.settings_intro_bloom)
}

@Composable
private fun themeModeLabel(key: String): String = when (key) {
    "oled" -> stringResource(R.string.theme_oled)
    "dim" -> stringResource(R.string.theme_dim)
    else -> stringResource(R.string.theme_dark)
}

@Composable
private fun PerformanceModeSelect(
    selected: String,
    description: String,
    onSelected: (String) -> Unit,
    autoLowEnd: Boolean = false,
) {
    SettingsSelect(options = listOf("auto", "balanced", "maximum", "low").map { mode ->
        SettingsSelectOption(
            text = if (mode == "auto" && autoLowEnd) stringResource(R.string.settings_performance_auto_low_end)
                else performanceModeLabel(mode),
            selected = selected == mode,
            onClick = { onSelected(mode) },
        )
    }, description = description)
}

@Composable
private fun performanceModeLabel(key: String): String = when (key) {
    "maximum" -> stringResource(R.string.settings_performance_maximum)
    "balanced" -> stringResource(R.string.settings_performance_balanced)
    "low" -> stringResource(R.string.settings_performance_low)
    else -> stringResource(R.string.settings_performance_auto)
}

@Composable
private fun homeHeroStyleLabel(key: String): String = when (key) {
    HomeHeroStyle.SWEEP -> stringResource(R.string.settings_home_hero_sweep)
    HomeHeroStyle.ARTWORK_COLOR -> stringResource(R.string.settings_home_hero_artwork_color)
    HomeHeroStyle.DEPTH -> stringResource(R.string.settings_home_hero_depth)
    HomeHeroStyle.AURORA -> stringResource(R.string.settings_home_hero_aurora)
    HomeHeroStyle.CINEMA -> stringResource(R.string.settings_home_hero_cinema)
    HomeHeroStyle.PRISM -> stringResource(R.string.settings_home_hero_prism)
    HomeHeroStyle.DUSK -> stringResource(R.string.settings_home_hero_dusk)
    HomeHeroStyle.EMBER -> stringResource(R.string.settings_home_hero_ember)
    HomeHeroStyle.TIDE -> stringResource(R.string.settings_home_hero_tide)
    HomeHeroStyle.FOCUS -> stringResource(R.string.settings_home_hero_focus)
    HomeHeroStyle.MOON -> stringResource(R.string.settings_home_hero_moon)
    HomeHeroStyle.MIST -> stringResource(R.string.settings_home_hero_mist)
    HomeHeroStyle.CANDLE -> stringResource(R.string.settings_home_hero_candle)
    HomeHeroStyle.STARDUST -> stringResource(R.string.settings_home_hero_stardust)
    HomeHeroStyle.PROJECTOR -> stringResource(R.string.settings_home_hero_projector)
    HomeHeroStyle.BREATH -> stringResource(R.string.settings_home_hero_breath)
    else -> stringResource(R.string.settings_home_hero_static)
}

@Composable
private fun homeHeroSpreadLabel(key: String): String = when (key) {
    HomeHeroStyle.FOCUSED -> stringResource(R.string.settings_home_hero_spread_focused)
    HomeHeroStyle.WIDE -> stringResource(R.string.settings_home_hero_spread_wide)
    else -> stringResource(R.string.settings_home_hero_spread_soft)
}

@Composable
private fun AppearancePreview(uiScale: Float, themeModeKey: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.84f), RoundedCornerShape(10.dp))
            .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.22f), RoundedCornerShape(10.dp))
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        DeviceActionRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(stringResource(R.string.settings_live_preview), style = MaterialTheme.typography.titleMedium)
                Text(
                    stringResource(R.string.settings_preview_summary, (uiScale * 100).roundToInt(), themeModeLabel(themeModeKey)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            com.ambient.tv.ui.common.CardTechTag("4K")
        }
        DeviceActionRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(54.dp, 34.dp).border(1.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(8.dp)))
            Column {
                Text(stringResource(R.string.settings_preview_title), style = MaterialTheme.typography.labelLarge)
                Text(stringResource(R.string.settings_preview_body), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun playbackLanguageNames(): List<Pair<String, String>> {
    val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
    return remember(locale) { com.ambient.tv.data.local.LanguagePreferences.playbackLanguageChoices(locale) }
}

/** Every ISO 639-1 language in the UI locale, plus Automatic and Original language. */
@Composable
private fun AudioLanguageChoice(selected: String, onSelected: (String) -> Unit) {
    val names = playbackLanguageNames()
    val options = listOf(
        "auto" to stringResource(R.string.settings_language_auto),
        com.ambient.tv.data.local.LanguagePreferences.ORIGINAL to stringResource(R.string.settings_language_original),
    ) + names + listOfNotNull(selected.takeIf { key -> key != "auto" && key != "original" && names.none { it.first == key } }?.let { it to it.uppercase() })
    com.ambient.tv.ui.common.PlayerDropUpSelector(
        label = stringResource(R.string.settings_audio_tracks_language),
        value = options.first { it.first == selected }.second,
        options = options, selectedKey = selected, onSelected = onSelected, dropUp = false,
    )
}

@Composable
private fun SubtitleLanguageChoice(selected: String, fallback: Boolean, onSelected: (String) -> Unit) {
    val names = playbackLanguageNames()
    val first = if (fallback) "none" to stringResource(R.string.subtitle_no_fallback) else "auto" to stringResource(R.string.settings_language_auto)
    val options = listOf(first) + names + listOfNotNull(selected.takeIf { key -> key != first.first && names.none { it.first == key } }?.let { it to it.uppercase() })
    com.ambient.tv.ui.common.PlayerDropUpSelector(
        label = stringResource(if (fallback) R.string.subtitle_fallback else R.string.subtitle_language),
        value = options.first { it.first == selected }.second,
        options = options, selectedKey = selected, onSelected = onSelected,
    )
}

/**
 * Card image memory, its live fill level and the 1080p card limit. Stored and applied directly:
 * SettingsUiState is at the JVM's limit of constructor parameters and takes no further fields.
 */
@Composable
private fun ImageCacheSettings() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val preferences = remember(context) { com.ambient.tv.ui.player.videoImagePreferences(context) }
    var imageCacheMb by remember { mutableIntStateOf(preferences.imageCacheMb) }
    var cardImages1080 by remember { mutableStateOf(preferences.cardImages1080) }
    val app = context.applicationContext as? com.ambient.tv.AmbientTvApplication
    val automaticMb = remember(app) { app?.automaticImageCacheMb() ?: 0 }
    // Only sizes above the automatic budget are offered: a choice never shrinks the cache.
    val choices = listOf(0) + com.ambient.tv.data.local.AppPreferences.IMAGE_CACHE_CHOICES_MB.sorted().filter { it > automaticMb }
    val cache = coil3.SingletonImageLoader.get(context).memoryCache
    var usage by remember { mutableStateOf((cache?.size ?: 0L) to (cache?.maxSize ?: 0L)) }
    LaunchedEffect(cache) {
        while (true) {
            usage = (cache?.size ?: 0L) to (cache?.maxSize ?: 0L)
            kotlinx.coroutines.delay(1_000)
        }
    }
    val mib = 1024L * 1024L
    SettingsGroup {
        SettingsSelect(
            label = stringResource(R.string.settings_image_cache),
            description = listOfNotNull(
                stringResource(R.string.settings_image_cache_hint),
                stringResource(R.string.settings_image_cache_usage, (usage.first / mib).toInt(), (usage.second / mib).toInt()),
                stringResource(R.string.settings_image_cache_large_warning).takeIf { imageCacheMb >= 256 },
            ).joinToString("\n"),
            options = choices.map { mb ->
                SettingsSelectOption(
                    text = if (mb == 0) stringResource(R.string.settings_image_cache_auto, automaticMb)
                        else stringResource(R.string.settings_image_cache_mb, mb),
                    selected = imageCacheMb == mb,
                    onClick = {
                        imageCacheMb = mb
                        preferences.imageCacheMb = mb
                        // Effective at once: the running loaders are resized, no restart needed.
                        app?.applyImageCacheMb(mb)
                    },
                )
            },
        )
        // Only a denser (4K) interface has larger card images to limit.
        if (androidx.compose.ui.platform.LocalDensity.current.density > com.ambient.tv.ui.common.CARD_IMAGE_1080_DENSITY) TvSettingRow(
            title = stringResource(R.string.settings_card_images_1080),
            body = stringResource(R.string.settings_card_images_1080_hint),
            checked = cardImages1080,
            onCheckedChange = { cardImages1080 = it; preferences.cardImages1080 = it },
        )
    }
}

/** The pages of the playback area as tabs above each of them; the chosen level decides which exist. */
@Composable
private fun PlaybackPageTabs(selected: SettingsCategory) {
    val level = com.ambient.tv.ui.common.rememberSettingsLevel()
    val openPage = LocalOpenSettingsPage.current
    val pages = SettingsCategory.entries.filter { it.area == selected.area && it.mergedInto() == null && level.shows(it.level) }
    if (pages.size < 2) return
    SettingsSegmentedTabs(pages.map { stringResource(it.titleRes) }, pages.indexOf(selected)) { index ->
        if (pages[index] != selected) openPage(pages[index], "")
    }
}

/** One line for a closed playback section: its main values, as the settings inside it show them. */
@Composable
private fun playbackSectionSummary(titleRes: Int, ui: SettingsUiState): String? {
    val on = stringResource(R.string.player_on)
    val off = stringResource(R.string.player_off)
    val autoLanguage = stringResource(R.string.settings_language_auto)
    // As the language choice names them: "auto" is Automatic, "none" (no fallback) adds nothing.
    fun language(key: String): String = when (key) {
        "", "none" -> ""
        "auto" -> autoLanguage
        else -> java.util.Locale.forLanguageTag(key).getDisplayLanguage(java.util.Locale.getDefault()).ifBlank { key.uppercase() }
    }
    return when (titleRes) {
        R.string.settings_section_general_performance -> performanceModeLabel(ui.playbackPerformanceModeKey)
        R.string.settings_section_general_renderer -> com.ambient.tv.ui.player.rendererLabel(ui.playbackBackendKey)
        R.string.settings_auto_pip_title -> if (ui.autoPictureInPicture) on else off
        R.string.settings_section_general_display -> stringResource(R.string.settings_display_adjustment_title) + ": " +
            stringResource(when (ui.displayRefreshAdjustmentKey) {
                "always" -> R.string.settings_display_adjustment_always
                "start_stop" -> R.string.settings_display_adjustment_start_stop
                "start" -> R.string.settings_display_adjustment_start
                else -> R.string.settings_display_adjustment_off
            })
        R.string.settings_section_general_subtitle_languages ->
            listOf(language(ui.subtitleLanguageKey), language(ui.subtitleFallbackLanguageKey)).filter { it.isNotBlank() }
                .joinToString(" · ").ifBlank { autoLanguage }
        R.string.settings_section_general_next_title -> if (ui.nextUpEnabled) on else off
        R.string.settings_section_general_sleep -> stringResource(R.string.settings_sleep_auto_start) + ": " + when (ui.sleepAutoStartKey) {
            AppPreferences.SLEEP_AUTO_START_OFF -> off
            AppPreferences.SLEEP_AUTO_START_END -> stringResource(R.string.settings_sleep_end_item)
            AppPreferences.SLEEP_AUTO_START_INACTIVITY -> stringResource(R.string.settings_sleep_inactivity, 60)
            else -> ui.sleepAutoStartKey.toIntOrNull()?.let { stringResource(R.string.settings_sleep_minutes, it) } ?: off
        }
        else -> null
    }
}
