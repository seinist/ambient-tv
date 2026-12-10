package com.ambient.tv.ui.settings

import android.app.Instrumentation
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Radio
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.tv.material3.MaterialTheme
import com.ambient.tv.ui.catalog.UiCatalogActivity
import com.ambient.tv.ui.theme.AmbientTvTheme

/**
 * Renders the real settings screens (TV or phone layout) and stores them as PNG files, so the
 * screens can be compared with the design mockups. Reads stored settings only; changes nothing.
 */
internal class SettingsScreenshotAudit(private val instrumentation: Instrumentation, private val log: (String) -> Unit) {
    private fun main(action: () -> Unit) {
        var error: Throwable? = null
        instrumentation.runOnMainSync { runCatching(action).onFailure { error = it } }
        error?.let { throw it }
    }

    // Never waitForIdleSync: the clock and focus animations keep the main thread busy for good.
    private fun settle(ms: Long = 2500) { Thread.sleep(ms); main { } }

    private fun shot(name: String) {
        val dir = checkNotNull(instrumentation.targetContext.getExternalFilesDir("settings-screens"))
        val image = checkNotNull(instrumentation.uiAutomation.takeScreenshot()) { "No screenshot for $name" }
        try {
            java.io.File(dir, "$name.png").outputStream().use { image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            log("saved $name.png ${image.width}x${image.height}")
        } finally { image.recycle() }
    }

    private fun key(code: Int) {
        val now = android.os.SystemClock.uptimeMillis()
        instrumentation.uiAutomation.injectInputEvent(android.view.KeyEvent(now, now, android.view.KeyEvent.ACTION_DOWN, code, 0), false)
        instrumentation.uiAutomation.injectInputEvent(android.view.KeyEvent(now, now + 20, android.view.KeyEvent.ACTION_UP, code, 0), false)
        settle(700)
    }

    fun run(activity: UiCatalogActivity, handheld: Boolean, pages: List<String>) {
        val mode = if (handheld) "phone" else "tv"
        val target = mutableStateOf<String?>(null)
        // A few sources without accounts, so the source list and a source page have something to show.
        lateinit var viewModel: SettingsViewModel
        main {
            viewModel = androidx.lifecycle.ViewModelProvider(activity)[SettingsViewModel::class.java]
            viewModel.onYoutubeEnabledChanged(true)
            viewModel.onRadioEnabledChanged(true)
            viewModel.onTvheadendEnabledChanged(true)
            viewModel.onTvheadendHostChanged("192.168.1.30")
            viewModel.onPlexEnabledChanged(true)
            viewModel.onHostChanged("192.168.1.20")
            // "Recently changed" with entries, as after a few sessions.
            viewModel.noteSettingsPageChanged("SUBTITLES")
            viewModel.noteSettingsPageChanged("AUDIO")
            viewModel.noteSettingsPageChanged("APPEARANCE")
        }
        main {
            activity.setContent {
                AmbientTvTheme {
                    CompositionLocalProvider(
                        androidx.tv.material3.LocalContentColor provides MaterialTheme.colorScheme.onSurface,
                        com.ambient.tv.ui.mobile.LocalHandheldUi provides handheld,
                    ) {
                        key(target.value) {
                            androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.fillMaxSize().then(
                                if (handheld) androidx.compose.ui.Modifier.windowInsetsPadding(com.ambient.tv.ui.mobile.handheldContentWindowInsets())
                                else androidx.compose.ui.Modifier)) {
                            SettingsScreen(onBack = {}, onDone = {}, initialCategoryKey = target.value, viewModel = viewModel)
                            }
                        }
                    }
                }
            }
        }
        settle(4000)
        shot("$mode-overview")
        // TV: the way into the overview and through it with the D-pad.
        if (!handheld) {
            val K = android.view.KeyEvent.KEYCODE_DPAD_RIGHT
            listOf(K, android.view.KeyEvent.KEYCODE_DPAD_DOWN, android.view.KeyEvent.KEYCODE_DPAD_DOWN, K,
                android.view.KeyEvent.KEYCODE_DPAD_UP, android.view.KeyEvent.KEYCODE_DPAD_UP, android.view.KeyEvent.KEYCODE_DPAD_UP,
                android.view.KeyEvent.KEYCODE_DPAD_LEFT, android.view.KeyEvent.KEYCODE_DPAD_LEFT).forEachIndexed { index, code ->
                key(code)
                shot("tv-nav-${index + 1}")
            }
            main { target.value = "nav-reset" }
            settle()
        }
        // TV: the area list with each area's pages (Down moves through the areas).
        if (!handheld) {
            // The focus starts on the first area. OK opens a direct view (Sources) or enters an
            // area's submenu; Left from the view, or Back in the submenu, returns to the areas.
            SettingsArea.entries.drop(1).forEachIndexed { index, target ->
                key(android.view.KeyEvent.KEYCODE_DPAD_DOWN)
                key(android.view.KeyEvent.KEYCODE_DPAD_CENTER)
                settle()
                shot("$mode-area-${index + 1}")
                key(if (target.listsPagesInMenu()) android.view.KeyEvent.KEYCODE_BACK else android.view.KeyEvent.KEYCODE_DPAD_LEFT)
            }
        }
        for (page in pages) {
            main { target.value = page }
            settle()
            shot("$mode-page-$page")
        }
        // The menu's second level: Playback opens its pages in the menu, a page opens from there,
        // Left returns to its row, Left again to the areas.
        if (!handheld) {
            main { target.value = "menu-levels" }
            settle()
            val down = android.view.KeyEvent.KEYCODE_DPAD_DOWN
            val right = android.view.KeyEvent.KEYCODE_DPAD_RIGHT
            val left = android.view.KeyEvent.KEYCODE_DPAD_LEFT
            // Like the app menu: the focus moves without changing the view (1), OK enters the area's
            // submenu and the view stays (2), second page row (3), OK opens the page and enters it (4),
            // Up reaches its chip (5), Up the head (6), Down the chips (7), Right the next chip (8),
            // OK switches the page with the focus on the chip (9), Down enters the page (10),
            // Back returns to the menu row (11), Back to the areas (12), Right into the view (13).
            val ok = android.view.KeyEvent.KEYCODE_DPAD_CENTER
            val up = android.view.KeyEvent.KEYCODE_DPAD_UP
            val back = android.view.KeyEvent.KEYCODE_BACK
            listOf(down, down, down, down, ok, down, ok, up, up, down, right, ok, down, back, back, right).forEachIndexed { index, code ->
                key(code)
                if (index >= 3) shot("tv-menu-${index - 2}")
            }
            main { target.value = null }
            settle()
        }
        // 15: the catalog behind "Add system": sources area, along a row to the add action in the head.
        if (!handheld) {
            main { target.value = "add-catalog" }
            settle()
            key(android.view.KeyEvent.KEYCODE_DPAD_DOWN)
            key(android.view.KeyEvent.KEYCODE_DPAD_CENTER)
            settle()
            // Right past the end of a row reaches the head's main action.
            repeat(4) { key(android.view.KeyEvent.KEYCODE_DPAD_RIGHT) }
            shot("tv-add-focus")
            key(android.view.KeyEvent.KEYCODE_DPAD_CENTER)
            settle()
            shot("tv-add-catalog")
            main { target.value = null }
            settle()
        }
        if (!handheld) networkPanel(activity)
        dialogs(activity, handheld, viewModel)
        // Last: needs player state, so a failure here cannot cost the other images.
        if (!handheld) playerPanel(activity)
    }

    /** The network panel with two machines: one ready with two services, one offline that can be woken. */
    private fun networkPanel(activity: UiCatalogActivity) {
        val ready = com.ambient.tv.connectivity.ServerPhase.READY
        val offline = com.ambient.tv.connectivity.ServerPhase.OFFLINE
        val overview = com.ambient.tv.connectivity.ConnectivityOverview(
            network = com.ambient.tv.connectivity.NetworkStatus(com.ambient.tv.connectivity.NetworkTransport.WIFI, internet = true),
            vpn = com.ambient.tv.connectivity.VpnStatus(com.ambient.tv.connectivity.VpnPhase.UP, used = true),
            servers = listOf(
                com.ambient.tv.connectivity.ServerStatus("nas", "Wohnzimmer-NAS", "192.168.1.20", "AA:BB:CC:DD:EE:FF", ready,
                    listOf(com.ambient.tv.connectivity.ServiceStatus("plex", ready), com.ambient.tv.connectivity.ServiceStatus("jellyfin", ready)),
                    viaVpn = false),
                com.ambient.tv.connectivity.ServerStatus("emby", "Emby-Server", "192.168.1.40", "11:22:33:44:55:66", offline,
                    listOf(com.ambient.tv.connectivity.ServiceStatus("emby", offline)), viaVpn = true),
            ),
        )
        val controls = object : com.ambient.tv.notifications.NetworkPanelControls {
            override fun wake(server: com.ambient.tv.connectivity.ServerStatus) = Unit
            override fun cancel(server: com.ambient.tv.connectivity.ServerStatus) = Unit
            override fun check(server: com.ambient.tv.connectivity.ServerStatus) = Unit
            override fun checkAll() = Unit
            override fun connectVpn() = Unit
            override fun disconnectVpn() = Unit
        }
        main {
            activity.setContent {
                AmbientTvTheme {
                    CompositionLocalProvider(
                        androidx.tv.material3.LocalContentColor provides MaterialTheme.colorScheme.onSurface,
                        com.ambient.tv.ui.mobile.LocalHandheldUi provides false,
                    ) {
                        androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.fillMaxSize()) {
                            com.ambient.tv.notifications.NetworkPanelContent(overview, com.ambient.tv.notifications.ConnectivitySnapshot(),
                                reduced = false, controls = controls, onClose = {})
                        }
                    }
                }
            }
        }
        settle(3000)
        shot("tv-panel-network")
    }

    private fun show(activity: UiCatalogActivity, handheld: Boolean, content: @androidx.compose.runtime.Composable () -> Unit) {
        main {
            activity.setContent {
                AmbientTvTheme {
                    CompositionLocalProvider(
                        androidx.tv.material3.LocalContentColor provides MaterialTheme.colorScheme.onSurface,
                        com.ambient.tv.ui.mobile.LocalHandheldUi provides handheld,
                    ) {
                        // As in the app: phone pages sit inside the system bars, never under them.
                        androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.fillMaxSize().then(
                            if (handheld) androidx.compose.ui.Modifier.windowInsetsPadding(com.ambient.tv.ui.mobile.handheldContentWindowInsets())
                            else androidx.compose.ui.Modifier)) { content() }
                    }
                }
            }
        }
        settle(3000)
    }

    /** The step dialogs: a network source and a media server, each on its first step. */
    private fun dialogs(activity: UiCatalogActivity, handheld: Boolean, viewModel: SettingsViewModel) {
        val mode = if (handheld) "phone" else "tv"
        show(activity, handheld) {
            com.ambient.tv.ui.files.NetworkSourceDialog(
                source = com.ambient.tv.data.files.FileSource(name = "", kind = "smb"),
                saving = false, testing = false, feedback = null, wireGuardAvailable = true, onDismiss = {},
                onTest = { _, _, _, _ -> }, onSave = { _, _, _, _ -> },
            )
        }
        shot("$mode-dialog-network-source")
        show(activity, handheld) {
            val state = viewModel.uiState.collectAsState().value
            MediaServerConnectEntry("jellyfin", state, viewModel)
        }
        // The entry is the only control: OK opens the wizard.
        key(android.view.KeyEvent.KEYCODE_DPAD_DOWN)
        key(android.view.KeyEvent.KEYCODE_DPAD_CENTER)
        settle(2000)
        shot("$mode-dialog-media-server")
        // E: first setup with the step bar.
        show(activity, handheld) {
            com.ambient.tv.ui.setup.InitialSetupScreen(
                onUseFiles = {}, onSetupPlex = {}, onSetupJellyfin = {}, onSetupEmby = {}, onSetupDlna = {}, onSetupTvheadend = {},
                onSetupIptv = {}, onUseYouTubeWithoutLogin = {}, onYouTubeSignedIn = {}, onSetupSpotify = {}, onSetupTelegram = {},
                onUseRadio = {}, onSetupTrailers = {}, onOpenSettings = {}, onSkip = {}, onRestore = {},
            )
        }
        shot("$mode-setup")
        // H: the phone remote.
        if (handheld) {
            show(activity, true) {
                val vm = androidx.lifecycle.viewmodel.compose.viewModel<com.ambient.tv.companion.CompanionViewModel>(activity)
                com.ambient.tv.companion.CompanionRemoteScreen(vm.manager)
            }
            shot("phone-remote")
        }
        // 13: manage the menu.
        show(activity, handheld) {
            com.ambient.tv.ui.navigation.MenuOrderDialog(
                systems = listOf(
                    com.ambient.tv.ui.navigation.MenuOrderItem("plex", "Plex", androidx.compose.material.icons.Icons.Filled.Movie, com.ambient.tv.ui.common.MediaSystem.PLEX),
                    com.ambient.tv.ui.navigation.MenuOrderItem("tvheadend", "Live TV", androidx.compose.material.icons.Icons.Filled.LiveTv, com.ambient.tv.ui.common.MediaSystem.TVHEADEND),
                    com.ambient.tv.ui.navigation.MenuOrderItem("radio", "Radio", androidx.compose.material.icons.Icons.Filled.Radio, com.ambient.tv.ui.common.MediaSystem.RADIO, hidden = true),
                ),
                onApplyOrder = {}, onRename = { _, _ -> }, onDismiss = {},
            )
        }
        shot("$mode-dialog-menu")
        // 12: a game's options (wake phase needs no game record).
        show(activity, handheld) {
            com.ambient.tv.ui.navigation.GameSelectionDialog(
                com.ambient.tv.ui.navigation.GameSelectionUiState(com.ambient.tv.ui.navigation.GameSelectionPhase.WAKE, sourceName = "Wohnzimmer-NAS"),
                onDismiss = {}, onPlay = {}, onWake = {}, onDetails = {},
            )
        }
        shot("$mode-dialog-game")
        // 9: transfer data in steps.
        show(activity, handheld) {
            val vm = androidx.lifecycle.viewmodel.compose.viewModel<com.ambient.tv.companion.CompanionViewModel>(activity)
            com.ambient.tv.companion.CompanionSyncDialog(vm, onDismiss = {})
        }
        shot("$mode-dialog-sync")
        // 11: plan a recording.
        show(activity, handheld) {
            com.ambient.tv.ui.tvheadend.LiveTvTimerEditDialog(
                title = "Tatort", series = true, paddingBefore = 2, paddingAfter = 5, priority = 2, enabled = true,
                zeroIsServerDefault = true, busy = false, message = null, onSave = {}, onDismiss = {},
            )
        }
        shot("$mode-dialog-plan")
        // 16: the playback overview with the saved values.
        show(activity, handheld) { PlaybackOverviewDialog(viewModel.savedPlaybackOverview(), onDismiss = {}) }
        shot("$mode-dialog-playback-overview")
        // 11: plan a playback (a radio station every week).
        show(activity, handheld) {
            com.ambient.tv.livetv.ScheduledPlaybackDialog(
                com.ambient.tv.livetv.LiveTvReminder(
                    sourceId = "", channelUuid = "", channelName = "Radio", eventId = "plan", title = "Deutschlandfunk",
                    startEpochSeconds = System.currentTimeMillis() / 1000 + 86400,
                    plan = com.ambient.tv.livetv.ScheduledPlayback(provider = "radio", targetId = "dlf", sourceIdentity = "radio", weekly = true),
                ),
                androidx.compose.runtime.remember { com.ambient.tv.livetv.LiveTvReminderStore(activity.applicationContext) },
                onClose = {},
            )
        }
        shot("$mode-dialog-scheduled")
        // 14: the builds of one core.
        show(activity, handheld) {
            GamesCoreBuildsDialog(
                core = com.ambient.tv.games.GameCore("mgba", "mGBA", "MPL-2.0"), version = 0, activePath = null, downloading = false,
                onDismiss = {}, onLoad = {}, onRollback = {}, onRemove = {},
            )
        }
        shot("$mode-dialog-core-builds")
        show(activity, handheld) { }
    }

    /** The playback settings of the player, root level, over a dark picture. */
    private fun playerPanel(activity: UiCatalogActivity) {
        show(activity, false) {
            com.ambient.tv.ui.common.UnifiedBackendPlayerPanel(
                panel = com.ambient.tv.ui.common.UnifiedPlayerPanel.SETTINGS,
                onPanelChange = {},
                hasVideo = true, isLive = false, scalingKey = "fit", aspectKey = "auto", zoomFactor = 1f, speed = 1f,
                onScalingChanged = {}, onAspectChanged = {}, onZoomChanged = {}, onSpeedChanged = {},
                audioOptions = listOf("1" to "Deutsch · 5.1", "2" to "English · Stereo"), selectedAudio = "1", onAudioSelected = {},
                subtitleOptions = listOf("off" to "Off", "1" to "Deutsch"), selectedSubtitle = "off", onSubtitleSelected = {},
                sleepTimer = com.ambient.tv.ui.player.SleepTimerConfig(), onSleepChanged = {},
                infoLines = listOf("Video" to "3840 × 2160 · HDR10"),
            )
        }
        shot("tv-panel-player")
        playerPanelAt(activity, com.ambient.tv.ui.common.UnifiedPlayerPanel.VIDEO, "tv-panel-player-video")
        playerPanelAt(activity, com.ambient.tv.ui.common.UnifiedPlayerPanel.SUBTITLES, "tv-panel-player-subtitles")
    }

    private fun playerPanelAt(activity: UiCatalogActivity, panel: com.ambient.tv.ui.common.UnifiedPlayerPanel, name: String) {
        show(activity, false) {
            com.ambient.tv.ui.common.UnifiedBackendPlayerPanel(
                panel = panel, onPanelChange = {},
                hasVideo = true, isLive = false, scalingKey = "fit", aspectKey = "auto", zoomFactor = 1f, speed = 1f,
                onScalingChanged = {}, onAspectChanged = {}, onZoomChanged = {}, onSpeedChanged = {},
                audioOptions = listOf("1" to "Deutsch · 5.1", "2" to "English · Stereo"), selectedAudio = "1", onAudioSelected = {},
                subtitleOptions = listOf("off" to "Off", "1" to "Deutsch"), selectedSubtitle = "off", onSubtitleSelected = {},
                sleepTimer = com.ambient.tv.ui.player.SleepTimerConfig(), onSleepChanged = {},
                infoLines = listOf("Video" to "3840 × 2160 · HDR10"),
            )
        }
        shot(name)
    }
}
