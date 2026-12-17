@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.ambient.tv.ui.common

import com.ambient.tv.ui.theme.appOsdControlSurface
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.outlined.Bedtime as BedtimeOutlined
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.ambient.tv.R
import com.ambient.tv.ui.theme.LocalUiTokens
import com.ambient.tv.ui.theme.appControlSurface
import com.ambient.tv.ui.theme.menuFocusMotion
import com.ambient.tv.util.runBestEffort
import kotlinx.coroutines.delay
import kotlin.reflect.KProperty

enum class UnifiedPlayerPanel {
    NONE, SETTINGS, CONFIGURATION, RENDERER, VIDEO,
    /** One area of the video panel (Player, Scaling, Filters, ...), opened from its row. */
    VIDEO_SECTION,
    /** SVP motion smoothing below Motion, its advanced level and its experimental options. */
    VIDEO_SVP, VIDEO_SVP_ADVANCED, VIDEO_SVP_EXPERIMENTAL,
    /** Picture smoothing (blending to the display rate) below Motion, beside SVP. */
    VIDEO_SMOOTHING,
    AUDIO, AUDIO_SECTION, AUDIO_CODECS, SUBTITLES,
    /** Channel services, timeshift and recording controls of live TV. */
    LIVE_TV,
    /** Global seek steps and rewind behaviour for pause and saved progress. */
    SEEK,
    SLEEP, VISUALIZER, VISUALIZER_SETTINGS,
    /** Shadertoy.com search of the Shadertoy visualizer. */
    VISUALIZER_SEARCH,
    /** YouTube-only current stream and persistent preferred quality pages. */
    YOUTUBE_QUALITY, YOUTUBE_DESIRED_QUALITY,
    /** Control-bar appearance and playback information overlays. */
    OSD_INFO,
    PERFORMANCE,
    /** Which action-bar buttons the current player shows. */
    OSD_BUTTONS,
    /** A-B repeat, frame step and screenshot. */
    TOOLS,
    /** Game-owned destinations use the same origin/focus stack, with their own page content. */
    GAME,
    /** Information about what is playing, shown as a dialog over the picture. */
    DETAILS;

    val isAudio: Boolean get() = this == AUDIO || this == AUDIO_SECTION || this == AUDIO_CODECS
    val isVisualizer: Boolean get() = this == VISUALIZER || this == VISUALIZER_SETTINGS || this == VISUALIZER_SEARCH

    /** The video list or one of its areas: the action bar's video button stays selected. */
    val isVideo: Boolean get() = this == VIDEO || this == VIDEO_SECTION || this == VIDEO_SVP || this == VIDEO_SVP_ADVANCED ||
        this == VIDEO_SVP_EXPERIMENTAL || this == VIDEO_SMOOTHING
}

/**
 * Click path through the player's option panels. Back leaves one level at a time and hands focus
 * to the control that opened the level being left: a settings row, or at the root the action-bar
 * button. Players delegate their `panel` variable to it, so `panel = X` opens a level and
 * `panel = NONE` closes the whole path.
 */
@Stable
class PlayerPanelNavigation {
    internal val performanceSession = com.ambient.tv.ui.performance.PerformanceOsdSession()
    private class Level(val panel: UnifiedPlayerPanel, val originKey: String?, val externalPage: Any? = null) {
        /** Last focused keyed row of this level; focus returns there when the level's content is rebuilt. */
        var focusedKey: String? = null
        var hadFocus = false
    }

    internal val videoState = VideoPanelState()
    internal val audioState = VideoPanelState().apply { section = "output" }
    internal val activity = PlayerPanelActivity()

    private val path = mutableStateListOf<Level>()
    private val focusTargets = PlayerPanelFocusRegistry()
    /** Survives an engine/model remount so an already-visible drawer does not re-enter. */
    internal var drawerHasEntered: Boolean = false
    private var pendingOrigin: String? = null
    private var pendingRoot = false

    /** Control to focus once the level it opened is gone; null when nothing is pending. */
    internal var restoreKey by mutableStateOf<String?>(null)
    internal var restoreGeneration by mutableIntStateOf(0)
    internal var restoreFailed by mutableStateOf(false)

    val panel: UnifiedPlayerPanel get() = path.lastOrNull()?.panel ?: UnifiedPlayerPanel.NONE
    internal val externalPage: Any? get() = path.lastOrNull()?.externalPage
    internal fun hasExternalParent(page: Any): Boolean = path.dropLast(1).any { it.externalPage == page }
    /** Used by non-panel overlays, such as the game-state strip, to retain their opening button. */
    internal val currentOriginKey: String? get() = pendingOrigin ?: path.lastOrNull()?.focusedKey
    /** Current visual hierarchy depth: root panel = 1, each child level increments it. */
    internal val depth: Int get() = path.size

    operator fun getValue(thisRef: Any?, property: KProperty<*>): UnifiedPlayerPanel = panel
    operator fun setValue(thisRef: Any?, property: KProperty<*>, value: UnifiedPlayerPanel) = open(value)

    fun open(target: UnifiedPlayerPanel) = openLevel(target, null)

    internal fun openExternal(page: Any) = openLevel(UnifiedPlayerPanel.GAME, page)

    internal fun openStatistics(page: com.ambient.tv.ui.player.StatisticsPanelDestination) =
        openLevel(UnifiedPlayerPanel.PERFORMANCE, page)

    internal fun backStatistics(expected: com.ambient.tv.ui.player.StatisticsPanelDestination) {
        if (panel == UnifiedPlayerPanel.PERFORMANCE && externalPage == expected) back(UnifiedPlayerPanel.PERFORMANCE)
    }

    private fun openLevel(target: UnifiedPlayerPanel, externalPage: Any?) {
        activity.interact()
        when {
            target == UnifiedPlayerPanel.NONE -> close()
            target == panel && externalPage == this.externalPage -> Unit
            else -> {
                // Sublevels and renderer handoffs keep the existing drawer. A genuinely new
                // root session enters from the edge even if its model arrives after opening.
                if (panel == UnifiedPlayerPanel.NONE) drawerHasEntered = false
                videoState.leave()
                audioState.leave()
                // Opening a panel invalidates any delayed hand-back to the player.
                restoreKey = null
                restoreFailed = false
                restoreGeneration++
                // Every child carries its actual parent focus target. Some nested controls
                // navigate without fromOrigin(); do not discard the parent's remembered row.
                val origin = pendingOrigin ?: if (pendingRoot) null else path.lastOrNull()?.focusedKey
                if (pendingRoot) path.clear()
                path.add(Level(target, origin, externalPage))
            }
        }
    }

    /**
     * Opens one area of the video panel above its list, so Back returns to the list with
     * [entryKey] (the area's row) focused. Called from an action-bar button, the list level
     * keeps that button as its origin; the area level must not start a new path itself.
     */
    fun openVideoSection(section: String, entryKey: String?) {
        open(UnifiedPlayerPanel.VIDEO)
        videoState.section = section
        val root = pendingRoot
        val origin = pendingOrigin
        pendingRoot = false
        pendingOrigin = entryKey
        try {
            open(UnifiedPlayerPanel.VIDEO_SECTION)
        } finally {
            pendingRoot = root
            pendingOrigin = origin
        }
    }

    /**
     * "Adjust" from a dialog outside the panels (render overload): shows the video settings.
     * Already inside them it stays on the current level instead of stacking a second video
     * level whose Back would lead to a duplicate; from anywhere else it starts a fresh path.
     */
    fun openVideoSettings() {
        if (!videoAdjustOpensPanel(panel)) return
        path.clear()
        pendingOrigin = null
        pendingRoot = false
        open(UnifiedPlayerPanel.VIDEO)
    }

    fun back(expectedPanel: UnifiedPlayerPanel = panel) {
        if (panel != expectedPanel) return
        val left = path.removeLastOrNull() ?: return
        activity.interact()
        videoState.leave()
        audioState.leave()
        // If the initiating control did not register its own origin, return to the
        // parent's last focused row instead of leaving the panel with no focus target.
        restore(left.originKey ?: path.lastOrNull()?.focusedKey)
    }

    fun close() {
        val root = path.firstOrNull() ?: return
        activity.interact()
        path.clear()
        videoState.leave()
        audioState.leave()
        restore(root.originKey)
    }

    /** Timeout dismisses the whole path without restoring a hidden OSD button. */
    internal fun closeForInactivity(expectedActivity: Int): Boolean {
        if (panel == UnifiedPlayerPanel.NONE || activity.version != expectedActivity ||
            activity.blocked || dialogFocusOwner != null ||
            // The details dialog is reading matter: it stays until the viewer closes it.
            panel == UnifiedPlayerPanel.DETAILS) return false
        path.clear()
        videoState.leave()
        audioState.leave()
        restoreKey = null
        restoreFailed = false
        restoreGeneration++
        activity.interact()
        return true
    }

    /** Runs [action] with the calling control recorded as the origin of any level it opens. */
    fun fromOrigin(key: String, root: Boolean, action: () -> Unit) {
        activity.interact()
        pendingOrigin = key
        pendingRoot = root
        try {
            action()
        } finally {
            pendingOrigin = null
            pendingRoot = false
        }
    }

    /** Hiding the OSD invalidates any pending hand-back to one of its buttons. */
    fun cancelFocusReturn() {
        if (restoreKey == null && !restoreFailed) return
        restoreKey = null
        restoreFailed = false
        restoreGeneration++
    }

    /** Registers this mounted control; another composition of the same key gets its own owner. */
    @Composable
    fun focusRequester(key: String): FocusRequester {
        val requester = remember(this, key) { FocusRequester() }
        DisposableEffect(this, key, requester) {
            focusTargets.register(key, requester) { requester.requestFocus() }
            onDispose { focusTargets.unregister(key, requester) }
        }
        return requester
    }

    internal val registeredFocusTargetCount: Int get() = focusTargets.registeredTargetCount

    /** The open level has not held focus yet. */
    internal val levelFresh: Boolean get() = path.lastOrNull()?.hadFocus != true

    internal val focusedKey: String? get() = path.lastOrNull()?.focusedKey

    /** A keyed row ([focusRequester]) of the open level took focus. */
    internal fun noteFocused(key: String) {
        val level = path.lastOrNull() ?: return
        level.focusedKey = rememberedPanelFocusKey(level.focusedKey, key, parking)
        level.hadFocus = true
    }

    /**
     * A rescue holds focus on a stand-in row; that row must not replace the one to return to.
     * Stays set until the rescue ends or the user presses a key ([endParking]), so it also covers
     * a focus event Compose delivers after the request returned.
     */
    private var parking = false

    /** Runs [focus] (a stand-in request) without overwriting the level's remembered row. */
    internal fun <T> parked(focus: () -> T): T {
        parking = true
        return focus()
    }

    internal fun endParking() {
        parking = false
    }

    /** True while a player dialog is shown or puts focus back afterwards ([DialogFocusReturn]). */
    internal var dialogFocusOwner by mutableStateOf<Any?>(null)

    internal fun notePanelFocused() {
        path.lastOrNull()?.hadFocus = true
    }

    internal fun requestFocus(key: String): Boolean = focusTargets.requestFocus(key)

    internal fun focusRescue(): PanelFocusRescue = PanelFocusRescue(
        levelFresh = levelFresh,
        target = { panelFocusRescueTarget(restoreKey, focusedKey) },
        request = ::requestFocus,
        onFocused = ::notePanelFocused,
        park = { focus -> parked(focus) },
        parkingDone = ::endParking,
        dialogOwnsFocus = { dialogFocusOwner != null },
        pendingHandBack = { restoreKey != null },
    )

    private fun restore(key: String?) {
        restoreKey = key
        restoreFailed = false
        restoreGeneration++
    }

    internal fun restoreExternalOrigin(key: String?) {
        if (panel == UnifiedPlayerPanel.NONE) restore(key)
    }
}

/** Whether "adjust video" has to open the video panel: not while one of its levels is shown. */
internal fun videoAdjustOpensPanel(current: UnifiedPlayerPanel): Boolean =
    !current.isVideo && current != UnifiedPlayerPanel.RENDERER

val LocalPlayerPanelNavigation = compositionLocalOf<PlayerPanelNavigation?> { null }

/** Player-scoped [PlayerPanelNavigation] that also performs its focus hand-backs. */
@Composable
fun rememberPlayerPanelNavigation(vararg keys: Any?): PlayerPanelNavigation {
    val chrome = com.ambient.tv.ui.player.LocalPlayerChromeState.current
    val navigation = chrome?.panels
        ?: remember(*keys) { PlayerPanelNavigation() }
    RestorePlayerPanelFocus(navigation, chrome)
    return navigation
}

/** Shared retry lifecycle for video players and game-owned panel destinations. */
@Composable
internal fun RestorePlayerPanelFocus(
    navigation: PlayerPanelNavigation,
    chrome: com.ambient.tv.ui.player.PlayerChromeState?,
) {
    LaunchedEffect(navigation, navigation.restoreGeneration) {
        val key = navigation.restoreKey ?: return@LaunchedEffect
        val generation = navigation.restoreGeneration
        val destination = navigation.panel
        if (destination == UnifiedPlayerPanel.NONE && key.startsWith("bar:")) {
            if (chrome?.osd?.let { it.closing || !it.visible.value } == true) {
                navigation.cancelFocusReturn()
                return@LaunchedEffect
            }
            // Restore the visible action row before a pending requester can focus its button.
            chrome?.osd?.expand()
            withFrameNanos { }
        }
        // The origin re-enters composition with the parent level, or slides back in with the bar.
        var placed = false
        val finished = retryFocusFor {
            if (navigation.restoreGeneration != generation || navigation.panel != destination) return@retryFocusFor true
            if (destination == UnifiedPlayerPanel.NONE && key.startsWith("bar:") && chrome?.osd?.expanded == false) {
                navigation.cancelFocusReturn()
                return@retryFocusFor true
            }
            // The keyed control can be disposed/recreated while this hand-back is waiting.
            placed = navigation.requestFocus(key)
            placed
        }
        if (finished && !placed) return@LaunchedEffect
        navigation.restoreKey = null
        if (placed) return@LaunchedEffect
        navigation.restoreFailed = true
    }
}

/** How long the player OSD stays up without input; shared by app and player settings. */
object PlayerOsdTimeout {
    val SECONDS = listOf(3, 5, 8, 15)
    const val DEFAULT_SECONDS = 5
    var seconds by androidx.compose.runtime.mutableIntStateOf(DEFAULT_SECONDS)
}

val PLAYER_CONTROLS_TIMEOUT_MS: Long get() = PlayerOsdTimeout.seconds * 1_000L

/** Fallback action when the compact seek bar opens the button row. */
val LocalPlayerPlayPauseFocus = compositionLocalOf<FocusRequester?> { null }

/** Mounted controls retain their capability registration while a collapsed bar is inert. */
private val LocalPlayerBarInteractive = compositionLocalOf { true }

/**
 * Shared player action bar: transport/source actions stay left, while playback options and
 * navigation stay right. Renderer-specific players only provide the actions they support.
 *
 * Handheld fullscreen and the game player use the same split as television. A windowed video
 * page packs to the start edge and scrolls.
 */
@Composable
fun PlayerControlBar(
    modifier: Modifier = Modifier,
    player: com.ambient.tv.ui.player.OsdPlayer? = null,
    /**
     * A strip below the action row, as chapters use it (games: save states). [onDown] opens it
     * with the same second Down that opens chapters; true means the key was used.
     */
    belowContent: (@Composable ColumnScope.() -> Unit)? = null,
    onDown: (() -> Boolean)? = null,
    leftContent: @Composable RowScope.() -> Unit,
    rightContent: @Composable RowScope.() -> Unit,
) {
    val presence = remember { com.ambient.tv.ui.player.OsdPresence() }
    if (player != null) {
        androidx.compose.runtime.SideEffect { com.ambient.tv.ui.player.activeOsdPlayer = player }
        // Publishes what the bar offers; an empty set (bar leaving) keeps the last one.
        LaunchedEffect(presence) {
            androidx.compose.runtime.snapshotFlow { presence.counts.keys.toSet() }.collect {
                if (it.isNotEmpty()) com.ambient.tv.ui.player.activeOsdButtons = it
            }
        }
    }
    androidx.compose.runtime.CompositionLocalProvider(
        com.ambient.tv.ui.player.LocalOsdPlayer provides player,
        com.ambient.tv.ui.player.LocalOsdPresence provides presence.takeIf { player != null },
    ) {
        PlayerControlBarContent(modifier, leftContent, {
            if (player != null) com.ambient.tv.ui.performance.PerformanceOsdButton()
            rightContent()
        }, belowContent, onDown)
    }
}

@Composable
private fun PlayerControlBarContent(
    modifier: Modifier,
    leftContent: @Composable RowScope.() -> Unit,
    rightContent: @Composable RowScope.() -> Unit,
    belowContent: (@Composable ColumnScope.() -> Unit)? = null,
    onDown: (() -> Boolean)? = null,
) {
    val handheld = com.ambient.tv.ui.mobile.LocalHandheldUi.current
    // Games own a full player surface without the video-only orientation/fullscreen switch.
    // They still need that same edge-aligned, overflow-scrollable action-bar layout.
    val handheldFullscreen = com.ambient.tv.ui.mobile.LocalHandheldFullscreen.current?.enabled == true ||
        com.ambient.tv.ui.player.LocalOsdPlayer.current == com.ambient.tv.ui.player.OsdPlayer.GAMES
    val controlFocus = com.ambient.tv.ui.player.LocalPlayerControlFocus.current
    val osd = com.ambient.tv.ui.player.LocalPlayerChromeState.current?.osd
    val osdStow = com.ambient.tv.ui.player.LocalPlayerOsdStow.current
    val stowed = if (osd != null) !osd.expanded else controlFocus?.seekFocused == true || osdStow?.closing == true
    val interactive = osd?.let { it.expanded && !it.closing } ?: (osdStow?.closing != true)
    // TV and handheld share one motion progress: the action row slides offscreen first,
    // moving the seekbar and metadata down to the compact position above it.
    val ownStow = remember { androidx.compose.animation.core.Animatable(if (stowed) 1f else 0f) }
    val stow = osdStow?.progress ?: ownStow
    LaunchedEffect(stowed, stow) {
        stow.animateTo(if (stowed) 1f else 0f,
            androidx.compose.animation.core.tween(250, easing = androidx.compose.animation.core.FastOutSlowInEasing))
    }
    if (handheld) {
        // Keep both phone layouts and their horizontal scrolling; only their shared wrapper
        // moves. The measured height is used by ReferencePlayerBottomContent to stow the info.
        androidx.compose.runtime.CompositionLocalProvider(LocalPlayerBarInteractive provides interactive) {
            Column(
                modifier.fillMaxWidth()
                    .onSizeChanged { osdStow?.barHeightPx = it.height }
                    .graphicsLayer {
                        translationY = stow.value * (osdStow?.bottomInsetPx ?: 12.dp.toPx())
                        alpha = when {
                            stow.value >= 0.999f -> 0f
                            osdStow == null -> 1f - stow.value
                            else -> 1f
                        }
                    }
                    .focusProperties { onEnter = { if (!interactive) cancelFocusChange() } }
                    .focusGroup(),
            ) {
                if (handheldFullscreen) {
                    HandheldFullscreenControlBar(Modifier, leftContent, rightContent)
                } else {
                    Row(
                        Modifier.fillMaxWidth().height(58.dp).horizontalScroll(rememberSessionBarScroll("windowed")),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        leftContent()
                        Spacer(Modifier.width(12.dp))
                        com.ambient.tv.ui.mobile.HandheldFullscreenButton()
                        com.ambient.tv.ui.player.ChapterButton()
                        rightContent()
                    }
                }
                belowContent?.invoke(this)
            }
        }
        return
    }
    val focusManager = LocalFocusManager.current
    val collapse = com.ambient.tv.ui.player.rememberCollapsePlayerControls()
    val navigation = com.ambient.tv.ui.player.LocalPlaybackNavigation.current
    androidx.compose.runtime.CompositionLocalProvider(LocalPlayerBarInteractive provides interactive) {
    Column(
        modifier.fillMaxWidth()
            .onSizeChanged { osdStow?.barHeightPx = it.height }
            .graphicsLayer {
                // The parent already moves by the row height plus its gap. The final inset
                // moves every button fully below the viewport without moving the info again.
                translationY = stow.value * (osdStow?.bottomInsetPx ?: 72.dp.toPx())
                // Measurement arrives after the first compact frame; no row may flash before it.
                alpha = when {
                    stow.value >= 0.999f -> 0f
                    osdStow == null -> 1f - stow.value
                    else -> 1f
                }
            }
            .focusProperties { onEnter = { if (!interactive) cancelFocusChange() } }
            .focusGroup()
            .then(if (interactive) Modifier else Modifier.clearAndSetSemantics { }.pointerInput(osd) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (event.changes.any { it.pressed && !it.previousPressed }) osd?.reveal()
                        event.changes.forEach { it.consume() }
                    }
                }
            }),
    ) {
    Row(
        modifier = Modifier.fillMaxWidth().height(58.dp)
            .onPreviewKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                when (event.key) {
                    Key.DirectionUp -> {
                        collapse()
                        true
                    }
                    // Second Down below the seek bar: the chapter row.
                    Key.DirectionDown -> {
                        if (navigation != null && navigation.timeline.chapters.isNotEmpty()) {
                            navigation.interact(); navigation.enterChapters(); true
                        } else onDown?.invoke() ?: false
                    }
                    Key.DirectionLeft -> wrapBarFocus(focusManager, FocusDirection.Left, FocusDirection.Right)
                    Key.DirectionRight -> wrapBarFocus(focusManager, FocusDirection.Right, FocusDirection.Left)
                    else -> false
                }
            },
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leftContent()
        Spacer(Modifier.weight(1f))
        com.ambient.tv.ui.player.ChapterButton()
        rightContent()
    }
    com.ambient.tv.ui.player.ChapterStrip()
    belowContent?.invoke(this)
    }
    }
}

/** Scroll state of a handheld action bar that comes back where it was within the playback session. */
@Composable
private fun rememberSessionBarScroll(bar: String): androidx.compose.foundation.ScrollState {
    val metadata = com.ambient.tv.ui.player.LocalPlaybackMetadata.current
    val session = metadata?.let { it.source to it.mediaId }
    val state = remember(session, bar) { androidx.compose.foundation.ScrollState(PlayerControlBarScroll.offset(session, bar)) }
    LaunchedEffect(state) {
        androidx.compose.runtime.snapshotFlow { state.value }.collect { PlayerControlBarScroll.save(session, bar, it) }
    }
    return state
}

/**
 * Moves within the action bar and wraps at its ends: past the first action lands on the last
 * and vice versa. Nothing focusable sits beside the bar, so a failed move means an edge.
 */
private fun wrapBarFocus(focusManager: FocusManager, direction: FocusDirection, back: FocusDirection): Boolean {
    if (!focusManager.moveFocus(direction)) {
        repeat(MAX_BAR_ACTIONS) { if (!focusManager.moveFocus(back)) return true }
    }
    return true
}

private const val MAX_BAR_ACTIONS = 32

/**
 * Television's two-sided action bar for handheld fullscreen. A weighted spacer cannot do this
 * here: the narrowest landscape windows are not wide enough for every action, and those must
 * stay reachable by scrolling instead of being pushed off the screen edge. The bar therefore
 * grows to the window width, pinning both groups to their edges, and past that to its own
 * content width, where it scrolls exactly like the windowed bar.
 */
@Composable
private fun HandheldFullscreenControlBar(
    modifier: Modifier,
    leftContent: @Composable RowScope.() -> Unit,
    rightContent: @Composable RowScope.() -> Unit,
) {
    BoxWithConstraints(modifier.fillMaxWidth().height(58.dp)) {
        // Only a bounded parent can pin the groups to the window edges; otherwise the bar keeps
        // its own content width, which is the packed layout.
        val windowWidth = if (constraints.hasBoundedWidth) constraints.maxWidth else 0
        Row(Modifier.fillMaxHeight().horizontalScroll(rememberSessionBarScroll("fullscreen"))) {
            Layout(
                modifier = Modifier.fillMaxHeight(),
                content = {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        leftContent()
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        com.ambient.tv.ui.mobile.HandheldFullscreenButton()
                        com.ambient.tv.ui.player.ChapterButton()
                        rightContent()
                    }
                },
            ) { measurables, barConstraints ->
                val groupConstraints = barConstraints.copy(minWidth = 0, maxWidth = Constraints.Infinity)
                val start = measurables[0].measure(groupConstraints)
                val end = measurables[1].measure(groupConstraints)
                val width = maxOf(windowWidth, start.width + end.width + 12.dp.roundToPx())
                val height = barConstraints.constrainHeight(maxOf(start.height, end.height))
                layout(width, height) {
                    start.placeRelative(0, (height - start.height) / 2)
                    end.placeRelative(width - end.width, (height - end.height) / 2)
                }
            }
        }
    }
}

@Composable
fun UnifiedPlayerSidePanel(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    header: (@Composable () -> Unit)? = null,
    /** Pinned beside Back only for the Playback settings root, not its subpages. */
    footerStart: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    // A level re-entered by Back focuses the row that opened the child instead of its first row.
    val navigation = LocalPlayerPanelNavigation.current
    // A level that already held focus (its content was rebuilt, e.g. by a renderer switch) puts
    // focus back on its last row instead of starting over.
    val levelFresh = remember { navigation?.levelFresh != false }
    val requestInitialFocus = remember {
        levelFresh && navigation?.restoreKey == null &&
            (navigation?.panel !in setOf(UnifiedPlayerPanel.VIDEO, UnifiedPlayerPanel.VIDEO_SECTION, UnifiedPlayerPanel.VIDEO_SVP, UnifiedPlayerPanel.VIDEO_SVP_ADVANCED, UnifiedPlayerPanel.VIDEO_SVP_EXPERIMENTAL, UnifiedPlayerPanel.VIDEO_SMOOTHING, UnifiedPlayerPanel.RENDERER) ||
                navigation?.videoState?.focusedSelector == null) &&
            (navigation?.panel?.isAudio != true || navigation.audioState.focusedSelector == null)
    }
    RightSidePanel(
        title = title,
        onBack = onBack,
        // Handheld: a tap beside the panel closes it entirely, not just one level.
        onOutsideTap = navigation?.let { nav -> { nav.close() } } ?: onBack,
        modifier = modifier,
        // All right-side drawers share the Video Playback Settings width policy.
        requestHeaderFocus = requestInitialFocus || navigation?.restoreFailed == true,
        scrollable = true,
        retainFocus = true,
        focusRescue = navigation?.focusRescue(),
        header = header,
        footerStart = footerStart,
        content = content,
    )
}

@Composable
fun PlayerPanelEntry(
    icon: ImageVector,
    title: String,
    value: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    trailingIcon: ImageVector? = null,
    /** Where the area's values are stored when not the general default (RightPanelChoice.origin). */
    origin: String? = null,
) {
    val navigation = LocalPlayerPanelNavigation.current
    val originKey = "entry:$title"
    RightPanelChoice(
        text = title,
        subtitle = value,
        origin = origin,
        icon = icon,
        trailingIcon = trailingIcon,
        selected = false,
        onClick = { navigation?.fromOrigin(originKey, root = false, onClick) ?: onClick() },
        modifier = modifier
            .playerPanelFocusKey(originKey)
            .fillMaxWidth(),
    )
}

/** Gives a panel row a stable key: it is focused again after its level is rebuilt or a child level closes. */
@Composable
fun Modifier.playerPanelFocusKey(key: String): Modifier {
    val navigation = LocalPlayerPanelNavigation.current ?: return this
    return focusRequester(navigation.focusRequester(key))
        .onFocusChanged { if (it.hasFocus) navigation.noteFocused(key) }
}

@Composable
fun PlayerPanelAction(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    TvActionButton(text = label, icon = icon, onClick = onClick, modifier = modifier.playerPanelFocusKey("action:$label"))
}

/**
 * Leaves the fullscreen player OSD while keeping background playback (minimize).
 * Distinct from remote Back with OSD hidden, which stops video.
 * On handhelds, orientation owns fullscreen, so the chip reads as ordinary Back.
 */
/** Action-bar entry to the sleep timer, left of the settings gear; filled while a timer runs. */
@Composable
fun PlayerSleepTimerButton(onClick: () -> Unit, selected: Boolean) {
    val active = com.ambient.tv.ui.player.BackgroundPlaybackSession.sleepTimer.kind != com.ambient.tv.ui.player.SleepTimerKind.OFF
    PlayerIconButton(
        if (active) Icons.Filled.Bedtime else Icons.Outlined.BedtimeOutlined,
        stringResource(R.string.player_sleep_timer),
        onClick,
        selected = selected || active,
        osd = com.ambient.tv.ui.player.OsdButton.SLEEP,
    )
}

/** Stats-for-Nerds and FPS overlay toggles; opt-in OSD buttons, only with a playback session. */
@Composable
fun PlayerDiagnosticsButtons(hasVideo: Boolean = true) {
    val session = com.ambient.tv.ui.player.activeDiagnosticsSession ?: return
    if (!hasVideo || session.audioOnly) return
    PlayerIconButton(
        Icons.Filled.Info,
        stringResource(R.string.player_stats_for_nerds),
        { session.performanceHint = !session.performanceHint },
        selected = session.performanceHint,
        osd = com.ambient.tv.ui.player.OsdButton.STATS,
    )
    PlayerIconButton(
        Icons.Filled.Speed,
        stringResource(R.string.player_fps_overlay),
        { session.showFpsOverlay = !session.showFpsOverlay },
        selected = session.showFpsOverlay,
        osd = com.ambient.tv.ui.player.OsdButton.FPS,
    )
}

/**
 * The shell can arm its one-shot Back-to-fullscreen chain before an OSD minimize callback
 * pops the player. Without the shell (previews/tests), the button remains an ordinary exit.
 */
internal val LocalPlayerFullscreenMinimize = compositionLocalOf<() -> Unit> { {} }

/** First notify navigation, then pop the player; handheld Back keeps its existing semantics. */
internal fun playerFullscreenExitAction(
    handheld: Boolean,
    onMinimize: () -> Unit,
    onBack: () -> Unit,
) {
    if (!handheld) onMinimize()
    onBack()
}

@Composable
fun PlayerExitButton(onBack: () -> Unit) {
    val handheld = com.ambient.tv.ui.mobile.LocalHandheldUi.current
    val onMinimize = LocalPlayerFullscreenMinimize.current
    PlayerIconButton(
        icon = if (handheld) Icons.AutoMirrored.Filled.ArrowBack else Icons.Filled.FullscreenExit,
        label = stringResource(if (handheld) R.string.back else R.string.player_exit_fullscreen),
        onClick = { playerFullscreenExitAction(handheld, onMinimize, onBack) },
        osd = com.ambient.tv.ui.player.OsdButton.EXIT,
    )
}

/** Compact, icon-led action used in video overlays and the background mini player. */
@Composable
fun PlayerIconButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    selected: Boolean = false,
    loading: Boolean = false,
    /** False: stays visible, dimmed and without action. */
    enabled: Boolean = true,
    /** Action-bar button the viewer can hide for the current player. */
    osd: com.ambient.tv.ui.player.OsdButton? = null,
    /** Round image (e.g. a channel avatar) shown instead of [icon] once loaded. */
    imageUrl: String? = null,
    /** Momentary game/tool action; releasing, cancellation or leaving the screen ends it. */
    onHold: ((Boolean) -> Unit)? = null,
    /** Strictly disabled actions are skipped by focus and have no click target. */
    focusWhenDisabled: Boolean = false,
    /** Optional alternate action for a long press; normal buttons retain immediate OK handling. */
    onLongClick: (() -> Unit)? = null,
) {
    if (osd != null) {
        // Registered before the visibility check: a hidden button stays switchable in the settings.
        val presence = com.ambient.tv.ui.player.LocalOsdPresence.current
        if (presence != null) androidx.compose.runtime.DisposableEffect(presence, osd) {
            presence.add(osd)
            onDispose { presence.remove(osd) }
        }
        if (!com.ambient.tv.ui.player.osdButtonVisible(osd)) return
    }
    val handheld = com.ambient.tv.ui.mobile.LocalHandheldUi.current
    val barInteractive = LocalPlayerBarInteractive.current
    var focused by remember { mutableStateOf(false) }
    val interactions = remember { MutableInteractionSource() }
    val pressed by interactions.collectIsPressedAsState()
    val visuallyFocused = focused && barInteractive
    val playPauseFocus = LocalPlayerPlayPauseFocus.current
    val shape = RoundedCornerShape(LocalUiTokens.current.controlRadius)
    // Action-bar buttons root the panel click path; closing it focuses the button again.
    val navigation = LocalPlayerPanelNavigation.current
    val originKey = "bar:$label"
    val controlFocus = com.ambient.tv.ui.player.LocalPlayerControlFocus.current
    val controlKey = if (primary) "play-pause" else label
    val controlRequester = remember { FocusRequester() }
    val controlOwner = remember { Any() }
    // Next/previous (and channel zap) are disabled for a moment while the next item loads.
    // The remote stays on the pressed button meanwhile, also when the OSD rebuilds for the
    // new item, so it can be pressed again. Once focus has moved on, it is skipped as before.
    val skipAction = osd == com.ambient.tv.ui.player.OsdButton.NEXT || osd == com.ambient.tv.ui.player.OsdButton.ZAP ||
        icon == Icons.Filled.SkipNext || icon == Icons.Filled.SkipPrevious
    val holdSkipFocus = skipAction && !enabled && barInteractive &&
        (focused || controlFocus?.isLastButton(controlKey) == true)
    val acceptsFocus = barInteractive && (enabled || focusWhenDisabled || holdSkipFocus)
    val focusableAction = enabled || focusWhenDisabled || holdSkipFocus
    androidx.compose.runtime.DisposableEffect(controlFocus, controlKey, focusableAction) {
        if (focusableAction) controlFocus?.register(controlKey, controlRequester, controlOwner)
        onDispose { if (focusableAction) controlFocus?.unregister(controlKey, controlOwner) }
    }
    LaunchedEffect(focusableAction, barInteractive) {
        if (!focusableAction && barInteractive && controlFocus != null && controlFocus.lastKey == controlKey) {
            // Focus loss at a timeline boundary must not leave the remote on an unusable action.
            withFrameNanos { }
            if (!controlFocus.hasFocus) {
                val fallback = controlFocus.playbackFallback() ?: playPauseFocus
                if (fallback != null) runBestEffort { fallback.requestFocus() }
            }
        }
    }
    val click: () -> Unit = { if (enabled && barInteractive) { navigation?.fromOrigin(originKey, root = true, onClick) ?: onClick() } }
    val longClick = onLongClick?.let { action -> { if (enabled && barInteractive) { navigation?.fromOrigin(originKey, root = true, action) ?: action() } } }
    Row(
        modifier = modifier.panelContentReturn()
            .then(if (controlFocus != null) Modifier.focusRequester(controlRequester).onFocusChanged {
                controlFocus.focused(controlKey, controlOwner, it.isFocused)
            } else Modifier)
            .then(if (primary && playPauseFocus != null) Modifier.focusRequester(playPauseFocus) else Modifier)
            .then(if (navigation != null) Modifier.focusRequester(navigation.focusRequester(originKey)) else Modifier)
            .focusProperties { canFocus = acceptsFocus }
            // Keep the compact television chrome unchanged. Touch controls need a full
            // 48 dp target even when the visible glyph remains deliberately small.
            .size(if (primary) 58.dp else 48.dp, if (handheld) 48.dp else 40.dp)
            .onFocusChanged { focused = it.isFocused }
            .menuFocusMotion(visuallyFocused)
            // A retained row must never render ghost focus while compact or closing.
            // Pressed/touch and D-pad feedback use the same OSD material on every engine.
            .appOsdControlSurface(
                focused = visuallyFocused, selected = selected, enabled = enabled || loading,
                shape = shape, pressed = pressed && enabled && barInteractive,
            )
            .then(if (onHold != null) Modifier.holdAction(enabled && barInteractive, onHold, interactions)
                else if (longClick != null) Modifier.playerAlternateActivation(enabled && barInteractive, click, longClick)
                    .combinedClickable(interactionSource = interactions, indication = null,
                        enabled = acceptsFocus, role = Role.Button, onClick = click, onLongClick = longClick)
                else Modifier.then(if (enabled || focusWhenDisabled) Modifier.activateOnTvKey(onClick = click) else Modifier)
                    .clickable(interactionSource = interactions, indication = null,
                        enabled = acceptsFocus, role = Role.Button, onClick = click))
            // A disabled action that only stays focusable (focusWhenDisabled, held skip) is still disabled
            // for accessibility and tests; its click does nothing.
            .then(if (!enabled && (focusWhenDisabled || holdSkipFocus)) Modifier.semantics { disabled() } else Modifier),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val foreground = MaterialTheme.colorScheme.onSurface.let { if (enabled) it else it.copy(alpha = 0.38f) }
        if (loading) {
            CircularProgressIndicator(
                color = foreground,
                modifier = Modifier.size(if (primary) 23.dp else 20.dp),
            )
        } else if (imageUrl != null) {
            coil3.compose.SubcomposeAsyncImage(
                model = imageUrl,
                contentDescription = label,
                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                alpha = if (enabled) 1f else 0.38f,
                modifier = Modifier.size(28.dp).clip(androidx.compose.foundation.shape.CircleShape),
                error = { Icon(icon, contentDescription = label, tint = foreground, modifier = Modifier.size(20.dp)) },
            )
        } else {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = foreground,
                modifier = Modifier.size(if (primary) 23.dp else 20.dp),
            )
        }
    }
}
