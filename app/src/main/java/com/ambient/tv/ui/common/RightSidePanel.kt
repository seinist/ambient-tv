@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.ambient.tv.ui.common

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.tv.material3.LocalTextStyle
import com.ambient.tv.ui.mobile.deviceDp

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import com.ambient.tv.ui.common.TvLazyColumn as LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.composed
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import androidx.compose.ui.platform.testTag
import com.ambient.tv.R
import com.ambient.tv.ui.theme.LocalUiTokens
import com.ambient.tv.ui.sound.LocalUiSoundPlayer
import com.ambient.tv.ui.performance.LocalPerformanceProfile
import com.ambient.tv.ui.player.playerPanelInteractionGuard
import com.ambient.tv.ui.theme.appControlSurface
import com.ambient.tv.ui.theme.appOsdControlSurface
import com.ambient.tv.ui.player.LocalPlayerChromeState
import com.ambient.tv.ui.theme.menuFocusMotion
import com.ambient.tv.util.runBestEffort
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.Role
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Standalone browse/settings drawers share the player's slide duration and easing. The player
 * itself owns its dismissal animation and must not be animated a second time.
 *
 * Only the outer handheld overlay owns this state; the nested panel column inherits it so
 * outside-tap, Back and footer all dismiss the same session exactly once.
 */
internal class RightPanelDismissOnce {
    var closing by mutableStateOf(false)
        private set

    fun claim(): Boolean {
        if (closing) return false
        closing = true
        return true
    }
}

private class StandaloneRightPanelMotion {
    val progress = Animatable(0f)
    val entranceGate = com.ambient.tv.ui.player.PanelEntranceGate()
    val dismiss = RightPanelDismissOnce()
    // The outer overlay owns the only BackHandler. The visible inner panel supplies the
    // correct Back action (and focus hand-back), which is not always the outside-tap action.
    var panelBack: (() -> Unit)? = null
}

private val LocalStandaloneRightPanelMotion = staticCompositionLocalOf<StandaloneRightPanelMotion?> { null }
/** Wrapper-owned Back prevents screen/Modal Back handler registration order from changing dismissal. */
private val LocalRightPanelOverlayOwnsBack = staticCompositionLocalOf { false }

/**
 * Every standalone right drawer and its dimming scrim share one entrance/exit animation.
 * The panel's own BackHandler is the sole modal Back owner; the parent page must not clear
 * its visible flag until the drawer's exit animation invokes onBack.
 *
 * Player-owned panels already animate their scrim through PlayerPanelVisibility and do not
 * use this wrapper.
 */
@Composable
fun RightPanelOverlay(
    modifier: Modifier = Modifier,
    onOutsideTap: () -> Unit,
    content: @Composable BoxScope.() -> Unit,
) {
    val reducedEffects = LocalPerformanceProfile.current.reducedEffects
    val motion = remember { StandaloneRightPanelMotion() }
    val latestOutside = rememberUpdatedState(onOutsideTap)
    val latestReduced = rememberUpdatedState(reducedEffects)
    val scope = rememberCoroutineScope()
    val uiSounds = LocalUiSoundPlayer.current

    LaunchedEffect(motion, reducedEffects, motion.dismiss.closing) {
        if (motion.dismiss.closing) return@LaunchedEffect
        com.ambient.tv.ui.player.awaitPanelEntranceFrames(motion.progress.value, motion.entranceGate)
        motion.progress.animateTo(
            1f,
            tween(if (reducedEffects) com.ambient.tv.ui.player.PLAYER_PANEL_REDUCED_MS
                else com.ambient.tv.ui.player.PLAYER_PANEL_ENTER_MS, easing = FastOutSlowInEasing),
        )
    }

    fun dismissOutside() {
        val action = latestOutside.value
        if (!motion.dismiss.claim()) return
        scope.launch {
            motion.progress.animateTo(
                0f,
                tween(if (latestReduced.value) com.ambient.tv.ui.player.PLAYER_PANEL_REDUCED_MS
                    else com.ambient.tv.ui.player.PLAYER_PANEL_EXIT_MS, easing = FastOutSlowInEasing),
            )
            action()
        }
    }

    // One system Back owner per standalone overlay. It remains enabled while the drawer
    // exits so a second Back is swallowed rather than navigates the browse grid.
    androidx.activity.compose.BackHandler {
        val panelBack = motion.panelBack
        if (panelBack != null) panelBack()
        else if (uiSounds != null) uiSounds.perform(com.ambient.tv.ui.sound.UiSound.BACK) { dismissOutside() }
        else dismissOutside()
    }
    androidx.compose.runtime.CompositionLocalProvider(
        LocalStandaloneRightPanelMotion provides motion,
        LocalRightPanelOverlayOwnsBack provides true,
    ) {
        Box(modifier.fillWindowHeight().fillMaxSize()
            .onPlaced { motion.entranceGate.markPlaced() }) {
            // Alpha updates only the draw layer. Keep the dimmer visible throughout dismissal,
            // and release the underlying grid's focus only after the panel actually closes.
            Box(
                Modifier.fillMaxSize()
                    .graphicsLayer { alpha = 0.38f * motion.progress.value }
                    .background(Color.Black)
                    .pointerInput(Unit) { detectTapGestures { dismissOutside() } },
            )
            content()
        }
    }
}

internal fun rightPanelBackKey(key: Key): Boolean = key == Key.Back || key == Key.Escape

/**
 * Left unconsumed, Compose turns Back into FocusDirection.Exit and moves focus to the nearest
 * focusable ancestor (a drawer, the player's root). That uses the key up: nothing closes, and
 * focus sits on a container with no visible selection. Placed on an overlay, this hands an
 * unconsumed Back to the back dispatcher on release, like the platform. Bubbling phase: a
 * focused child that handles Back itself still gets it first; text fields keep it for the IME.
 */
fun Modifier.dispatchBackOnRelease(): Modifier = composed {
    val dispatcher = androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current
        ?.onBackPressedDispatcher ?: return@composed Modifier
    var armed by remember { mutableStateOf(false) }
    onKeyEvent { event ->
        if (!rightPanelBackKey(event.key) || TvTextFieldFocus.anyFocused) return@onKeyEvent false
        when (event.type) {
            KeyEventType.KeyDown -> if (event.nativeKeyEvent.repeatCount == 0) armed = true
            KeyEventType.KeyUp -> if (armed) {
                armed = false
                if (!event.nativeKeyEvent.isCanceled) dispatcher.onBackPressed()
            }
        }
        true
    }
}

/** Scrollbar of the enclosing [RightSidePanel] while its body overflows; null otherwise. */
internal val LocalRightPanelScrollbarFocus = androidx.compose.runtime.staticCompositionLocalOf<FocusRequester?> { null }

/** Return ownership belongs to one panel body and its actual Android focus window. */
internal class RightPanelReturnFocus(val view: android.view.View, private val viewport: () -> Long) {
    private val origin = PanelReturnOrigin<FocusRequester>()
    private var groupSaved = false
    fun focused(target: FocusRequester) = origin.focused(target)
    fun blurred(target: FocusRequester) = origin.blurred(target)
    fun detached(target: FocusRequester) = origin.detached(target)

    fun capture(group: FocusRequester) {
        origin.capture(viewport())
        groupSaved = runCatching { group.saveFocusedChild() }.getOrDefault(false)
    }

    fun restore(group: FocusRequester): Boolean {
        val current = viewport()
        if (!origin.matches(current)) return false
        if (origin.target(current)?.let { runCatching { it.requestFocus() }.getOrDefault(false) } == true) return true
        return groupSaved && runCatching { group.restoreFocusedChild() }.getOrDefault(false)
    }
}

internal val LocalRightPanelReturnFocus = androidx.compose.runtime.staticCompositionLocalOf<RightPanelReturnFocus?> { null }

/** A pinned leading footer action requires its own entry route, not a shortcut to Back. */
private val LocalPanelLeadingFooter = staticCompositionLocalOf<(() -> Boolean)?> { null }

/** A scroll gesture changes the return viewport: never resurrect a pinned/offscreen lazy row. */
private fun returnFromPanelScrollbar(holder: RightPanelReturnFocus, group: FocusRequester, unchanged: Boolean): Boolean {
    if (unchanged && holder.restore(group)) return true
    return runCatching { group.requestFocus(androidx.compose.ui.focus.FocusDirection.Left) }.getOrDefault(false)
}

/**
 * Left from the scrollbar would otherwise re-enter the body by geometry and pick whatever lies
 * level with the bar. A control marked with this is restored exactly when it was the last focus.
 */
private object PanelReturnRegistration : Modifier.Element

fun Modifier.rightPanelScrollbarReturn(): Modifier {
    // Some composite rows already register an explicit rightmost leaf. Automatic registration
    // in the common controls must not install a competing requester on that same leaf.
    if (any { it === PanelReturnRegistration }) return this
    return then(PanelReturnRegistration).composed {
        val holder = LocalRightPanelReturnFocus.current ?: return@composed Modifier
        // Dialogs/popups may inherit the local but own a separate focus window.
        if (holder.view !== androidx.compose.ui.platform.LocalView.current) return@composed Modifier
        val requester = remember(holder) { FocusRequester() }
        androidx.compose.runtime.DisposableEffect(holder, requester) {
            onDispose { holder.detached(requester) }
        }
        Modifier.focusRequester(requester).onFocusChanged {
            if (it.isFocused) holder.focused(requester) else holder.blurred(requester)
        }
    }
}

/** Common panel controls register their actual leaf, not a geometric approximation. */
@Composable
internal fun Modifier.panelContentReturn(): Modifier =
    if (LocalRightPanelReturnFocus.current != null && !com.ambient.tv.ui.mobile.LocalHandheldUi.current)
        rightPanelScrollbarReturn() else this

/**
 * Window rows (top, bottom, in px) of the handheld page area: below the status bar, above the
 * bottom navigation, mini player and system navigation bar. Right panels keep clear of it.
 */
class HandheldPanelBounds {
    var top by mutableStateOf(0)
    var bottom by mutableStateOf(0)
}

val LocalHandheldPanelBounds = androidx.compose.runtime.staticCompositionLocalOf<HandheldPanelBounds?> { null }

/**
 * Stretches an overlay from the window's top to its bottom even when its parent starts lower,
 * e.g. a library page below the top tab bar, so every right panel sits at the same place.
 * With [handheldGap] a handheld panel instead spans the page area of [LocalHandheldPanelBounds]
 * minus that gap at both ends, so it never sits behind the menu or the system bars.
 */
fun Modifier.fillWindowHeight(handheldGap: Dp? = null): Modifier = composed {
    val view = androidx.compose.ui.platform.LocalView.current
    val bounds = if (handheldGap != null && com.ambient.tv.ui.mobile.LocalHandheldUi.current) LocalHandheldPanelBounds.current else null
    var parentTop by remember { mutableStateOf(0) }
    this
        .onPlaced { coordinates ->
            parentTop = coordinates.parentLayoutCoordinates?.localToWindow(androidx.compose.ui.geometry.Offset.Zero)?.y?.toInt()?.coerceAtLeast(0) ?: 0
        }
        .layout { measurable, constraints ->
            val windowHeight = view.rootView.height
            var top = 0
            var height = if (windowHeight > 0) windowHeight else constraints.maxHeight
            if (bounds != null && bounds.bottom > bounds.top) {
                val gap = handheldGap!!.roundToPx()
                top = bounds.top + gap
                height = (bounds.bottom - bounds.top - 2 * gap).coerceAtLeast(0)
            }
            val placeable = measurable.measure(constraints.copy(minHeight = height, maxHeight = height))
            layout(placeable.width, constraints.constrainHeight(height)) { placeable.place(0, top - parentTop) }
        }
}

/**
 * Shared right-side drawer geometry, matching the VIDEO Playback Settings panel.
 * TV and handheld landscape: 38% of screen width; handheld portrait: at most 420 dp.
 * Using the same reference removes 500/520 dp vs 38% jumps between sources.
 */
internal const val RIGHT_PANEL_SCREEN_FRACTION = 0.38f
internal const val RIGHT_PANEL_HANDHELD_PORTRAIT_DP = 420f

internal fun referenceRightPanelWidthDp(
    screenWidthDp: Int,
    handheld: Boolean,
    landscape: Boolean,
    portraitWidthDp: Float = RIGHT_PANEL_HANDHELD_PORTRAIT_DP,
): Float {
    val screen = screenWidthDp.coerceAtLeast(0).toFloat()
    return if (!handheld || landscape) screen * RIGHT_PANEL_SCREEN_FRACTION
        else minOf(portraitWidthDp, screen)
}

/** Prefer the playback drawer reference rather than a fixed TV dp width. */
@Composable
private fun panelWidth(width: Dp): Dp {
    val configuration = androidx.compose.ui.platform.LocalConfiguration.current
    return referenceRightPanelWidthDp(
        screenWidthDp = configuration.screenWidthDp,
        handheld = com.ambient.tv.ui.mobile.LocalHandheldUi.current,
        landscape = configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE,
        portraitWidthDp = width.value,
    ).dp
}

/**
 * Shared shell for every modal panel that slides in from the right edge.
 *
 * Chrome matches [AppDialog]: accent strip, gradient fill, primary border, hairlines around the
 * scrolling body, footer Back/Close, and a scrollbar when the list overflows.
 */
@Composable
fun RightSidePanel(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    width: Dp = RIGHT_PANEL_HANDHELD_PORTRAIT_DP.dp,
    closeInsteadOfBack: Boolean = false,
    requestHeaderFocus: Boolean = true,
    scrollable: Boolean = true,
    header: (@Composable () -> Unit)? = null,
    onOutsideTap: (() -> Unit)? = onBack,
    retainFocus: Boolean = true,
    focusRescue: PanelFocusRescue? = null,
    /** Optional pinned leading footer control; never changes the panel's width. */
    footerStart: (@Composable () -> Unit)? = null,
    /**
     * Back returns to a parent level shown in this same drawer (a standalone overlay whose
     * content follows its level). The drawer stays in place instead of sliding out and in.
     */
    backWithinPanel: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scrollState = rememberScrollState()
    val scrollbarContentFocus = remember { FocusRequester() }
    val scrollbarFocus = remember { FocusRequester() }
    val view = androidx.compose.ui.platform.LocalView.current
    val returnFocus = remember(view, scrollState) {
        RightPanelReturnFocus(view) { packScrollGeometry(scrollState.value, scrollState.maxValue) }
    }
    val overflow = scrollable && scrollState.maxValue > 0
    RightSidePanelChrome(
        title = title,
        onBack = onBack,
        modifier = modifier,
        subtitle = subtitle,
        width = width,
        closeInsteadOfBack = closeInsteadOfBack,
        requestHeaderFocus = requestHeaderFocus,
        scrollToTop = if (scrollable) ({ scrollState.scrollTo(0) }) else null,
        scrollbar = if (overflow) {
            { OverlayScrollbar(scrollState, Modifier.fillMaxHeight().focusRequester(scrollbarFocus),
                contentFocus = scrollbarContentFocus, allowRightExit = footerStart == null,
                restoreContent = { unchanged -> returnFromPanelScrollbar(returnFocus, scrollbarContentFocus, unchanged) }) }
        } else null,
        canScrollBackward = scrollable && scrollState.canScrollBackward,
        canScrollForward = scrollable && scrollState.canScrollForward,
        header = header,
        onOutsideTap = onOutsideTap,
        retainFocus = retainFocus,
        focusRescue = focusRescue,
        bodyContentFocus = scrollbarContentFocus,
        bodyReturnFocus = { returnFocus.restore(scrollbarContentFocus) },
        footerStart = footerStart,
        backWithinPanel = backWithinPanel,
    ) {
        val enterFooter = LocalPanelLeadingFooter.current
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight()
                .focusRequester(scrollbarContentFocus)
                .focusProperties { onExit = { returnFocus.capture(scrollbarContentFocus) } }
                .focusGroup()
                .padding(end = if (overflow) 16.dp else 0.dp)
                .padding(vertical = 12.dp)
                .then(when {
                    scrollable -> Modifier.wrapVerticalScrollFocus(
                        scrollState, focusActionsOnRight = enterFooter == null,
                        wrapOnRepeat = enterFooter == null,
                        wrapVerticalFocus = enterFooter == null,
                        rightBoundaryAction = enterFooter?.let { enter ->
                            { (overflow && runCatching { scrollbarFocus.requestFocus() }.getOrDefault(false)) || enter() }
                        },
                        downBoundaryAction = enterFooter,
                    )
                    // A non-scrollable panel has no attached ScrollState. Do not scroll its
                    // unmeasured maxValue when moving up from its first item.
                    enterFooter != null -> Modifier.tvModalFocus(
                        initialFocus = false, wrapOnRepeat = false, wrapVerticalFocus = false,
                        rightBoundaryAction = enterFooter, downBoundaryAction = enterFooter,
                    )
                    else -> Modifier
                })
                .then(if (scrollable) Modifier.verticalScroll(scrollState) else Modifier)
                .padding(horizontal = 6.dp),
            verticalArrangement = Arrangement.spacedBy(LocalUiTokens.current.itemGap),
        ) {
            androidx.compose.runtime.CompositionLocalProvider(
                LocalRightPanelScrollbarFocus provides if (overflow) scrollbarFocus else null,
                LocalRightPanelReturnFocus provides returnFocus,
            ) { content() }
        }
    }
}

@Composable
fun RightSideLazyPanel(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    width: Dp = RIGHT_PANEL_HANDHELD_PORTRAIT_DP.dp,
    closeInsteadOfBack: Boolean = false,
    requestHeaderFocus: Boolean = true,
    onOutsideTap: (() -> Unit)? = onBack,
    content: LazyListScope.() -> Unit,
) {
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    val scrollbarContentFocus = remember { FocusRequester() }
    val overflow = listState.canScrollForward || listState.canScrollBackward
    val scrollbarFocus = remember { FocusRequester() }
    val view = androidx.compose.ui.platform.LocalView.current
    val returnFocus = remember(view, listState) {
        RightPanelReturnFocus(view) {
            (listState.firstVisibleItemIndex.toLong() shl 32) or
                (listState.firstVisibleItemScrollOffset.toLong() and 0xffffffffL)
        }
    }
    RightSidePanelChrome(
        title = title,
        onBack = onBack,
        modifier = modifier,
        subtitle = subtitle,
        width = width,
        closeInsteadOfBack = closeInsteadOfBack,
        requestHeaderFocus = requestHeaderFocus,
        scrollToTop = { listState.scrollToItem(0) },
        scrollToEnd = { listState.scrollToItem((listState.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)) },
        scrollbar = if (overflow) {
            { OverlayLazyScrollbar(listState, Modifier.fillMaxHeight().focusRequester(scrollbarFocus),
                contentFocus = scrollbarContentFocus,
                restoreContent = { unchanged -> returnFromPanelScrollbar(returnFocus, scrollbarContentFocus, unchanged) }) }
        } else null,
        canScrollBackward = listState.canScrollBackward,
        canScrollForward = listState.canScrollForward,
        header = null,
        onOutsideTap = onOutsideTap,
        retainFocus = true,
        bodyOwnsNavigation = !com.ambient.tv.ui.mobile.LocalHandheldUi.current,
        footerReturnFocus = scrollbarFocus.takeIf { overflow },
        bodyContentFocus = scrollbarContentFocus,
        bodyReturnFocus = { returnFocus.restore(scrollbarContentFocus) },
    ) {
        // Rows mark their rightmost control with LocalRightPanelScrollbarFocus so Right reaches the bar.
        androidx.compose.runtime.CompositionLocalProvider(
            LocalRightPanelScrollbarFocus provides if (overflow) scrollbarFocus else null,
            LocalRightPanelReturnFocus provides returnFocus,
        ) {
            LazyColumn(
                state = listState,
                // The list owns vertical wrapping/parking. Right must be allowed to leave
                // it for this panel's scrollbar and footer, not a browse-page index.
                focusActionsOnRight = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight()
                    .focusRequester(scrollbarContentFocus)
                    .focusProperties { onExit = { returnFocus.capture(scrollbarContentFocus) } }
                    .focusGroup()
                    .padding(end = if (overflow) 16.dp else 0.dp)
                    .padding(vertical = 12.dp),
                contentPadding = PaddingValues(horizontal = 6.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                content = content,
            )
        }
    }
}

@Composable
private fun RightSidePanelChrome(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier,
    subtitle: String?,
    width: Dp,
    closeInsteadOfBack: Boolean,
    requestHeaderFocus: Boolean,
    scrollToTop: (suspend () -> Unit)?,
    scrollToEnd: (suspend () -> Unit)? = null,
    scrollbar: (@Composable () -> Unit)?,
    canScrollBackward: Boolean,
    canScrollForward: Boolean,
    header: (@Composable () -> Unit)?,
    onOutsideTap: (() -> Unit)?,
    retainFocus: Boolean = false,
    focusRescue: PanelFocusRescue? = null,
    bodyOwnsNavigation: Boolean = false,
    footerReturnFocus: FocusRequester? = null,
    bodyContentFocus: FocusRequester? = null,
    bodyReturnFocus: (() -> Boolean)? = null,
    footerStart: (@Composable () -> Unit)? = null,
    backWithinPanel: Boolean = false,
    body: @Composable () -> Unit,
) {
    com.ambient.tv.ui.player.SleepWarningKeyGate.BlockWhileShown()
    val playerPanelInteractive = com.ambient.tv.ui.player.LocalPlayerPanelInteractive.current
    val playerPanelMotion = com.ambient.tv.ui.player.LocalPlayerPanelMotion.current
    val reducedEffects = LocalPerformanceProfile.current.reducedEffects
    val inheritedMotion = LocalStandaloneRightPanelMotion.current
    val ownMotion = remember { StandaloneRightPanelMotion() }
    val standaloneMotion = inheritedMotion ?: ownMotion
    val standalone = !playerPanelMotion.active
    val panelInteractive = playerPanelInteractive && (!standalone || !standaloneMotion.dismiss.closing)
    // Block controls immediately on Back, but keep the existing focus owner until the exit
    // animation completes. Otherwise Compose may move focus into the underlying grid mid-slide.
    val keepPanelFocusDuringExit = standalone && standaloneMotion.dismiss.closing && playerPanelInteractive
    val dismissScope = rememberCoroutineScope()
    val uiSounds = LocalUiSoundPlayer.current

    if (standalone && inheritedMotion == null) {
        LaunchedEffect(standaloneMotion, reducedEffects, standaloneMotion.dismiss.closing) {
            // A fast Back, or a performance-profile update during dismissal, must never
            // restart the entrance animation and cancel the pending close callback.
            if (standaloneMotion.dismiss.closing) return@LaunchedEffect
            com.ambient.tv.ui.player.awaitPanelEntranceFrames(standaloneMotion.progress.value, standaloneMotion.entranceGate)
            standaloneMotion.progress.animateTo(
                1f,
                tween(if (reducedEffects) com.ambient.tv.ui.player.PLAYER_PANEL_REDUCED_MS
                    else com.ambient.tv.ui.player.PLAYER_PANEL_ENTER_MS, easing = FastOutSlowInEasing),
            )
        }
    }

    fun dismiss(action: () -> Unit, withinPanel: Boolean = false) {
        if (!playerPanelInteractive) return
        if (!standalone || (withinPanel && !standaloneMotion.dismiss.closing)) {
            // PlayerPanelVisibility retains the outgoing level and animates its exit itself.
            // A sub-level of a standalone drawer swaps its content in place: the drawer itself
            // neither leaves nor claims its one-shot dismissal, so the parent stays usable.
            action()
            return
        }
        if (!standaloneMotion.dismiss.claim()) return
        dismissScope.launch {
            val duration = if (reducedEffects) com.ambient.tv.ui.player.PLAYER_PANEL_REDUCED_MS
                else com.ambient.tv.ui.player.PLAYER_PANEL_EXIT_MS
            // A stalled Compose animation (surface loss, frame clock disruption, driver
            // transition) must never strand the user in an unresponsive, closing panel.
            // Normal exits still animate fully; an actual cancellation of this scope
            // does not perform stale navigation into another screen.
            kotlinx.coroutines.withTimeoutOrNull(duration * 4L + 250L) {
                standaloneMotion.progress.animateTo(
                    0f, tween(duration, easing = FastOutSlowInEasing),
                )
            }
            action()
        }
    }
    fun dismissBack() {
        if (!panelInteractive) return
        if (uiSounds != null) uiSounds.perform(com.ambient.tv.ui.sound.UiSound.BACK) { dismiss(onBack, backWithinPanel) }
        else dismiss(onBack, backWithinPanel)
    }

    // The overlay remains the single Android BackHandler owner. Forward its Back to the
    // inner panel's actual onBack (which may restore a header button or return to a parent).
    // Outside taps still use their explicitly supplied action. This also holds on phones:
    // there Back of a sub-level returns to its parent instead of closing the whole drawer.
    val updatedPanelBack = rememberUpdatedState<() -> Unit>({ dismissBack() })
    if (standalone && inheritedMotion != null) {
        androidx.compose.runtime.SideEffect {
            inheritedMotion.panelBack = { updatedPanelBack.value() }
        }
        androidx.compose.runtime.DisposableEffect(inheritedMotion) {
            onDispose { inheritedMotion.panelBack = null }
        }
    }
    if (onOutsideTap != null && com.ambient.tv.ui.mobile.LocalHandheldUi.current) {
        // The outside area and inner column must share the same animation/dismiss gate.
        androidx.compose.runtime.CompositionLocalProvider(LocalStandaloneRightPanelMotion provides standaloneMotion) {
            Row(modifier.fillWindowHeight().fillMaxSize()) {
                Box(
                    Modifier.weight(1f).fillMaxHeight()
                        .then(if (panelInteractive) Modifier.pointerInput(onOutsideTap) {
                            detectTapGestures { dismiss(onOutsideTap) }
                        } else Modifier),
                )
                RightSidePanelChrome(title, onBack, Modifier, subtitle, width, closeInsteadOfBack, requestHeaderFocus,
                    scrollToTop, scrollToEnd, scrollbar, canScrollBackward, canScrollForward, header, onOutsideTap = null,
                    retainFocus = retainFocus, focusRescue = focusRescue, bodyOwnsNavigation = bodyOwnsNavigation,
                    footerReturnFocus = footerReturnFocus, bodyContentFocus = bodyContentFocus,
                    bodyReturnFocus = bodyReturnFocus, footerStart = footerStart,
                    backWithinPanel = backWithinPanel, body = body)
            }
        }
        return
    }
    // Without a wrapper (player chrome or standalone column) the panel owns Back itself.
    androidx.activity.compose.BackHandler(
        enabled = playerPanelInteractive && !LocalRightPanelOverlayOwnsBack.current,
    ) { dismissBack() }
    val footerFocus = remember { FocusRequester() }
    val footerStartFocus = remember { FocusRequester() }
    val bodyFocus = remember { FocusRequester() }
    val enterLeadingFooter = remember(footerStartFocus, footerFocus) {
        {
            runCatching { footerStartFocus.requestFocus() }.getOrDefault(false) ||
                runCatching { footerFocus.requestFocus() }.getOrDefault(false)
        }
    }
    fun returnToContent(): Boolean {
        if (bodyReturnFocus?.invoke() == true) return true
        val target = bodyContentFocus ?: bodyFocus
        return runCatching {
            // A body with viewport-aware memory has already tried its saved child.
            // Do not restore it a second time after the viewport was invalidated.
            (bodyReturnFocus == null && target.restoreFocusedChild()) ||
                target.requestFocus(androidx.compose.ui.focus.FocusDirection.Enter)
        }.getOrDefault(false)
    }
    fun focusFallbackFooter(): Boolean = if (footerStart != null) enterLeadingFooter()
        else runCatching { footerFocus.requestFocus() }.getOrDefault(false)
    var footerWrapJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var panelHasFocus by remember { mutableStateOf(false) }
    // The drawer's own focus group holding focus (no row inside it) is not a usable selection:
    // nothing is highlighted and the D-pad has nowhere to go until OK picks a row.
    var drawerSelfFocused by remember { mutableStateOf(false) }
    var bodyHasFocus by remember { mutableStateOf(false) }
    // A rebuilt level that already held focus rescues it like a panel that just lost it.
    var hadPanelFocus by remember { mutableStateOf(focusRescue?.levelFresh == false) }
    val panelFocus = remember { FocusRequester() }
    val windowInfo = androidx.compose.ui.platform.LocalWindowInfo.current
    val isHandheld = com.ambient.tv.ui.mobile.LocalHandheldUi.current
    val inputModeManager = androidx.compose.ui.platform.LocalInputModeManager.current
    val rescueScope = androidx.compose.runtime.rememberCoroutineScope()
    val rescue = remember { RescueRun() }
    val footerAllowed = panelFocusFallback(focusRescue?.levelFresh != false) == PanelFocusFallback.FOOTER
    fun focusFirstRow(): Boolean = runCatching {
        bodyFocus.requestFocus(androidx.compose.ui.focus.FocusDirection.Enter)
    }.getOrDefault(false)
    // Parking on the first row while the real row is still missing must not make that row the
    // one remembered for later (e.g. after "Warten" in a player dialog).
    fun parkOnFirstRow(): Boolean = focusRescue?.park?.invoke(::focusFirstRow) ?: focusFirstRow()
    val dialogOwnsFocus = focusRescue?.dialogOwnsFocus?.invoke() == true
    val pendingHandBack = focusRescue?.pendingHandBack?.invoke() == true
    LaunchedEffect(retainFocus, panelHasFocus, windowInfo.isWindowFocused,
        dialogOwnsFocus, panelInteractive, pendingHandBack) {
        if (!panelInteractive) return@LaunchedEffect
        // A player dialog's focus return owns the hand-back: a paused target of ours is obsolete.
        if (dialogOwnsFocus) rescue.pausedTarget = null
        if (!panelRescueShouldStart(retainFocus, isHandheld, hadPanelFocus, panelHasFocus,
                windowInfo.isWindowFocused, rescue.pausedTarget, dialogOwnsFocus,
                pendingHandBack)) return@LaunchedEffect
        if (rescue.job?.isActive == true) return@LaunchedEffect
        val target = rescue.pausedTarget ?: focusRescue?.target?.invoke()
        rescue.pausedTarget = null
        rescue.userMoved = false
        // A removed capability row can leave Compose without a focused child. The remembered
        // row may come back a few hundred milliseconds later (renderer rebuild): keep trying
        // it for a while, holding focus on the first row meanwhile so the D-pad stays here.
        rescue.job = rescueScope.launch {
            try {
                var parked = false
                val placed = retryFocusFor {
                    when (panelRescueStep(windowInfo.isWindowFocused, rescue.userMoved,
                        focusRescue?.dialogOwnsFocus?.invoke() == true)) {
                        PanelRescueStep.STOP -> return@retryFocusFor true
                        // A dialog took the window: keep the target and go on once it is closed.
                        PanelRescueStep.PAUSE -> { rescue.pausedTarget = target; return@retryFocusFor true }
                        PanelRescueStep.CONTINUE -> Unit
                    }
                    if (target != null && focusRescue?.request?.invoke(target) == true) return@retryFocusFor true
                    if (target == null) {
                        // An unkeyed child (some dynamically constructed settings entries)
                        // still needs an actual focusable row, not just the drawer's focus
                        // group. Focusing only panelFocus left the D-pad with no selection.
                        if (!bodyHasFocus && !focusFirstRow() && !panelHasFocus)
                            focusFallbackFooter()
                        return@retryFocusFor true
                    }
                    if (!panelHasFocus && !parked) parked = parkOnFirstRow()
                    false
                }
                if (!placed && !panelHasFocus && windowInfo.isWindowFocused) {
                    if (!parkOnFirstRow() && !(footerStart != null && focusFallbackFooter())) {
                        runBestEffort { panelFocus.requestFocus() }
                    }
                }
            } finally {
                // Let the stand-in's focus event (possibly delivered a frame later) pass first.
                if (isActive) runBestEffort { androidx.compose.runtime.withFrameNanos { } }
                focusRescue?.parkingDone?.invoke()
            }
        }
    }
    LaunchedEffect(drawerSelfFocused, panelInteractive) {
        if (!drawerSelfFocused || !panelInteractive) return@LaunchedEffect
        // Let a pending rescue place its remembered row first; then fall back to a real row.
        androidx.compose.runtime.withFrameNanos { }
        androidx.compose.runtime.withFrameNanos { }
        if (drawerSelfFocused && !focusFirstRow()) focusFallbackFooter()
    }
    if (requestHeaderFocus && panelInteractive) {
        LaunchedEffect(requestHeaderFocus, panelInteractive) {
            // Do not leave focus on the old grid for 400 ms while the drawer enters.
            // Give Compose one layout frame to attach the panel's controls, then claim focus.
            androidx.compose.runtime.withFrameNanos { }
            if (bodyHasFocus || !panelInteractive) return@LaunchedEffect
            // A TV drawer explicitly requesting initial remote focus must enter keyboard
            // mode before requesting its children. Individual controls still obey touch mode.
            if (!isHandheld && inputModeManager.inputMode == androidx.compose.ui.input.InputMode.Touch) {
                inputModeManager.requestInputMode(androidx.compose.ui.input.InputMode.Keyboard)
            }
            // Focus held by the footer/parent group does not mean the content row is focused.
            // A fresh level begins at the first available control, not at its footer Back.
            // The footer is only a fallback for an empty level. A returning level keeps
            // trying its remembered item through the dedicated focus rescue.
            val focused = retryFocusFor {
                !panelInteractive || bodyHasFocus || rescue.userMoved || focusFirstRow()
            }
            if (!focused && !bodyHasFocus && !rescue.userMoved &&
                (footerStart != null || footerAllowed || focusRescue?.target?.invoke() == null)) {
                focusFallbackFooter()
            }
        }
    }
    val tokens = LocalUiTokens.current
    val handheld = com.ambient.tv.ui.mobile.LocalHandheldUi.current
    // Handheld: the panel floats clear of menu and system bars, so all its corners are rounded.
    // The panel floats on TV and phones alike, so all its corners are rounded.
    val panelShape = RoundedCornerShape(tokens.panelRadius)
    // A nested drawer owns its own focus regions even when it shares the parent's View.
    // Do not let its header/footer register as controls in an enclosing panel or browse page.
    androidx.compose.runtime.CompositionLocalProvider(
        LocalRightPanelReturnFocus provides null,
        LocalRightPanelScrollbarFocus provides null,
        LocalPanelLeadingFooter provides null,
        LocalScrollListActionFocus provides null,
        LocalScrollListActions provides null,
        LocalBrowseRightIndexFocus provides null,
        LocalLazyScrollbarRightTarget provides null,
        LocalDialogButtonFocus provides null,
    ) {
    Column(
        modifier = modifier
            .fillWindowHeight(handheldGap = 12.dp)
            // TV floats the panel like the phone does: 16 dp clear of the screen edges, all corners
            // rounded. The panel's own width is unchanged.
            .then(if (handheld) Modifier.padding(end = 8.dp) else Modifier.padding(top = 16.dp, bottom = 16.dp, end = 16.dp))
            .fillMaxHeight()
            .width(panelWidth(width))
            .onPlaced { if (standalone) standaloneMotion.entranceGate.markPlaced() }
            .then(if (com.ambient.tv.ui.mobile.LocalHandheldUi.current) Modifier.pointerInput(Unit) {
                // Consume taps on empty panel space instead of reaching the page/player below.
                detectTapGestures { }
            } else Modifier)
            .graphicsLayer {
                val progress = if (playerPanelMotion.active) playerPanelMotion.panelProgress.value
                    else standaloneMotion.progress.value
                val reduced = if (playerPanelMotion.active) playerPanelMotion.reducedEffects else reducedEffects
                // Slide out past the screen edge including the panel's edge gap, so no sliver stays visible.
                val edgeGap = (if (handheld) 8.dp else 16.dp).toPx()
                translationX = (size.width + edgeGap) * com.ambient.tv.ui.player.playerPanelDrawerTranslationFraction(progress, reduced)
                alpha = com.ambient.tv.ui.player.playerPanelDrawerAlpha(progress, reduced)
            }
            .background(overlayPanelBrush(), panelShape)
            .border(1.dp, overlayPanelBorder(), panelShape)
            .focusProperties {
                canFocus = panelInteractive || keepPanelFocusDuringExit
                onEnter = { if (!panelInteractive) cancelFocusChange() }
                onExit = { cancelFocusChange() }
            }
            .focusRequester(panelFocus)
            .onFocusChanged {
                panelHasFocus = it.hasFocus
                drawerSelfFocused = it.isFocused
                if (it.hasFocus) {
                    hadPanelFocus = true
                    focusRescue?.onFocused?.invoke()
                }
            }
            // Back on a focused TV panel is a modal action, not a page/sidebar focus move.
            // The system BackHandler above handles Android predictive/system navigation as well.
            .onPreviewKeyEvent { event ->
                if (standalone && rightPanelBackKey(event.key) && !TvTextFieldFocus.anyFocused) {
                    if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) dismissBack()
                    true
                } else {
                    if (panelInteractive) {
                        rescue.userMoved = true
                        focusRescue?.parkingDone?.invoke()
                    }
                    false
                }
            }
            // Rows that use Back themselves (drop-ups, editors) still see it first.
            .dispatchBackOnRelease()
            .then(if (!panelInteractive) Modifier.playerPanelInteractionGuard(false) else Modifier)
            .then(if (retainFocus) Modifier.focusRestorer() else Modifier)
            .focusGroup()
            // A lazy body already owns its parking target and wrap coroutine. A second
            // modal handler can move/restore focus while that body recycles its old row.
            // The Chrome's focusFirstRow effect still handles initial focus for both.
            .then(if (bodyOwnsNavigation || (footerStart != null && !handheld)) Modifier else Modifier.tvModalFocus(
                initialFocus = false, scrollToTop = scrollToTop,
                footerFocus = footerFocus, scrollToEnd = scrollToEnd))
            // Handheld edge-to-edge: keep header and footer clear of the status and navigation bars.
            .then(if (com.ambient.tv.ui.mobile.LocalHandheldUi.current) Modifier.windowInsetsPadding(androidx.compose.foundation.layout.WindowInsets.systemBars.only(androidx.compose.foundation.layout.WindowInsetsSides.Vertical)) else Modifier)
            .padding(start = deviceDp(28.dp, 16.dp), end = 24.dp, top = deviceDp(26.dp, 16.dp), bottom = deviceDp(16.dp, 12.dp)),
    ) {
        val panelDescription = if (handheld) null else remember { SettingDescriptionState() }
        OverlayTitle(title, maxLines = 1)
        subtitle?.takeIf { it.isNotBlank() }?.let {
            Spacer(Modifier.height(tokens.compactGap))
            Text(
                it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(tokens.itemGap))
        // Fixed content above the scrolling body, e.g. playback artwork that must stay visible.
        header?.let {
            it()
            Spacer(Modifier.height(tokens.itemGap))
        }
        OverlayHairline()
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clipToBounds()
                .focusRequester(bodyFocus)
                .onFocusChanged { bodyHasFocus = it.hasFocus }
                .focusProperties {
                    onExit = { bodyFocus.saveFocusedChild() }
                }
                .focusGroup(),
        ) {
            // Nested lazy lists route their right-edge shortcut to this panel's own footer.
            androidx.compose.runtime.CompositionLocalProvider(
                LocalScrollListActionFocus provides if (footerStart != null && !handheld) footerStartFocus else footerFocus,
                LocalPanelLeadingFooter provides if (footerStart != null && !handheld) enterLeadingFooter else null,
                LocalSettingsPresentation provides SettingsPresentation.Panel,
                LocalSettingDescription provides panelDescription,
            ) { body() }
            OverlayEdgeFades(canScrollBackward, canScrollForward)
            if (scrollbar != null) {
                Box(
                    Modifier
                        .align(Alignment.CenterEnd)
                        .fillMaxHeight()
                        .padding(vertical = 12.dp),
                ) {
                    androidx.compose.runtime.CompositionLocalProvider(LocalScrollListActionFocus provides footerFocus) { scrollbar() }
                }
            }
        }
        // Description of the focused setting (TV and tablets; phones keep it under the row).
        panelDescription?.let { SettingDescriptionField(it) }
        OverlayHairline()
        // Keep both controls side by side even on a narrow handset. The wrapping
        // selected value absorbs width pressure; FlowRow could otherwise move Back down.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = tokens.itemGap),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (footerStart != null) {
                // Keep the leading control inside the existing fixed width. The Back button
                // measures its natural width; the selector takes only the remaining space.
                Box(
                    Modifier.weight(1f)
                        .focusRequester(footerStartFocus)
                        // The selector owns its open popup; only unhandled keys navigate the
                        // closed footer. Keep each direction local to its actual neighbor.
                        .onKeyEvent { event ->
                            if (handheld && event.key == Key.DirectionLeft) {
                                if (event.type == KeyEventType.KeyDown) returnToContent()
                                return@onKeyEvent true
                            }
                            if (handheld && (event.key == Key.DirectionUp || event.key == Key.DirectionDown)) {
                                return@onKeyEvent false
                            }
                            when (event.key) {
                                Key.DirectionRight, Key.DirectionUp -> {
                                    if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) {
                                        if (event.key == Key.DirectionRight) runBestEffort { footerFocus.requestFocus() }
                                        else returnToContent()
                                    }
                                    true
                                }
                                Key.DirectionLeft, Key.DirectionDown -> true
                                else -> false
                            }
                        }.focusGroup(),
                ) { footerStart() }
            }
            TvActionButton(
                text = stringResource(if (closeInsteadOfBack) R.string.action_close else R.string.back),
                onClick = { dismiss(onBack, backWithinPanel) },
                modifier = Modifier.focusRequester(footerFocus)
                    .onFocusChanged { if (!it.isFocused) footerWrapJob?.cancel() }
                    .onPreviewKeyEvent { event ->
                        if (event.type == KeyEventType.KeyDown && event.key != Key.DirectionDown) footerWrapJob?.cancel()
                        if (footerStart != null && !handheld) {
                            when (event.key) {
                                Key.DirectionUp, Key.DirectionLeft -> {
                                    if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) {
                                        if (event.key == Key.DirectionUp) returnToContent()
                                        else if (!runCatching { footerStartFocus.requestFocus() }.getOrDefault(false)) returnToContent()
                                    }
                                    return@onPreviewKeyEvent true
                                }
                                Key.DirectionRight, Key.DirectionDown -> return@onPreviewKeyEvent true
                            }
                        }
                        // A single-action footer still supports its established lateral
                        // scrollbar shortcut, but Up goes directly to real content too.
                        if (!handheld && (event.key == Key.DirectionUp || event.key == Key.DirectionRight)) {
                            if (event.key == Key.DirectionUp && event.type == KeyEventType.KeyDown &&
                                event.nativeKeyEvent.repeatCount == 0) returnToContent()
                            return@onPreviewKeyEvent true
                        }
                        if (bodyOwnsNavigation && event.key == Key.DirectionDown) {
                            // The lazy body owns vertical wrapping; the footer is outside
                            // that group. Keep its existing Down-to-first-row shortcut.
                            if (event.type == KeyEventType.KeyDown && footerWrapJob?.isActive != true) {
                                footerWrapJob = rescueScope.launch {
                                    scrollToTop?.invoke()
                                    retryFocusFor { focusFirstRow() }
                                }
                            }
                            return@onPreviewKeyEvent true
                        }
                        if (event.key != Key.DirectionLeft) return@onPreviewKeyEvent false
                        if (event.type == KeyEventType.KeyDown) {
                            // Keep the existing handheld leading action and single-action
                            // lazy list shortcuts reversible.
                            val leadingFocused = footerStart != null &&
                                runCatching { footerStartFocus.requestFocus() }.getOrDefault(false)
                            val returned = leadingFocused || footerReturnFocus?.let {
                                runCatching { it.requestFocus() }.getOrDefault(false)
                            } == true
                            if (!returned && !bodyFocus.restoreFocusedChild()) bodyFocus.requestFocus()
                        }
                        true
                    },
            )
        }
    }
    }
}

@Composable
fun RightPanelSectionTitle(title: String, description: String? = null) {
    SettingsSectionHeader(title = title, description = description)
}

@Composable
fun RightPanelChoice(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    subtitle: String? = null,
    /** Decorative status icon; its meaning belongs in the row text. */
    trailingIcon: ImageVector? = null,
    enabled: Boolean = true,
    /** Replaces [icon] with a live status (a spinner while busy, a coloured mark). */
    leading: (@Composable () -> Unit)? = null,
    /** Extra lines under the subtitle, such as a reason in the problem colour. */
    details: (@Composable ColumnScope.() -> Unit)? = null,
    /** What the choice does, for the panel's description field (the subtitle stays the row's state). */
    description: String? = null,
    /** Settings level from which this row is shown. */
    level: SettingsLevel = SettingsLevel.SIMPLE,
    /** Where the shown value is stored when it is not the general default ("Video", "Series", "Width"). */
    origin: String? = null,
    /** The row's present value, at its right edge ("Automatic"); the subtitle stays for a second line of state. */
    value: String? = null,
) {
    if (level != SettingsLevel.SIMPLE && !rememberSettingsLevel().shows(level)) return
    val uiSounds = LocalUiSoundPlayer.current
    val activate = com.ambient.tv.ui.sound.rememberUiSoundAction(enabled = enabled, onClick = onClick)
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(LocalUiTokens.current.controlRadius)
    val descriptionHosted = settingDescriptionHosted()
    Row(
        modifier = modifier.panelContentReturn()
            .describesSetting(description)
            .onFocusChanged { focused = it.isFocused; if (it.isFocused) uiSounds?.playFocus() }
            .menuFocusMotion(focused, focusedScale = 1.006f)
            .then(if (LocalPlayerChromeState.current != null) Modifier.appOsdControlSurface(
                focused = focused, selected = selected, enabled = enabled, shape = shape,
            ) else Modifier.appControlSurface(focused, selected, enabled = enabled, shape = shape))
            .semantics { this.selected = selected }
            .activateOnTvKey(enabled = enabled, onClick = activate)
            .clickable(enabled = enabled, role = Role.Button, onClick = activate)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (leading != null) leading()
        else icon?.let {
            Icon(it, contentDescription = null, tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(20.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            MarqueeTitle(text, focused, color = MaterialTheme.colorScheme.onSurface, style = LocalTextStyle.current.copy(fontSize = 15.sp, fontWeight = FontWeight.Medium))
            subtitle?.takeIf { it.isNotBlank() }?.let {
                MarqueeTitle(it, focused, color = MaterialTheme.colorScheme.onSurfaceVariant, style = LocalTextStyle.current.copy(fontSize = 13.sp))
            }
            details?.invoke(this)
            // Without a description field (handheld) the explanation stays with its row, in full.
            if (!descriptionHosted) description?.takeIf { it.isNotBlank() }?.let {
                Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant, style = LocalTextStyle.current.copy(fontSize = 13.sp))
            }
        }
        value?.takeIf { it.isNotBlank() }?.let {
            Text(it, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = LocalTextStyle.current.copy(fontSize = 13.sp),
                // No weight: the title column takes the room, the value stays at the right edge.
                modifier = Modifier.widthIn(max = 300.dp).testTag("setting-value"))
        }
        origin?.takeIf { it.isNotBlank() }?.let {
            Text(it, maxLines = 1, color = MaterialTheme.colorScheme.primary,
                style = LocalTextStyle.current.copy(fontSize = 12.sp, fontWeight = FontWeight.Medium),
                modifier = Modifier.testTag("setting-origin"))
        }
        val endIcon = trailingIcon ?: Icons.Filled.Check.takeIf { selected }
        if (endIcon != null) {
            Icon(endIcon, contentDescription = null,
                tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(19.dp))
        }
    }
}

/** Shared numeric control for settings and view options. */
@Composable
fun RightPanelValueSlider(
    title: String,
    value: Int,
    valueRange: IntRange,
    onValueChange: (Int) -> Unit,
    modifier: Modifier = Modifier,
    step: Int = 1,
    valueLabel: String = value.toString(),
    subtitle: String? = null,
) {
    val uiSounds = LocalUiSoundPlayer.current
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        PlayerValueSlider(
            label = title,
            value = value,
            valueRange = valueRange,
            step = step,
            valueLabel = valueLabel,
            modifier = Modifier.onFocusChanged { if (it.isFocused) uiSounds?.playFocus() },
            onValueChange = { next ->
                if (next != value) {
                    if (uiSounds != null) uiSounds.perform(com.ambient.tv.ui.sound.UiSound.VALUE) { onValueChange(next) }
                    else onValueChange(next)
                }
            },
        )
        subtitle?.takeIf { it.isNotBlank() }?.let {
            Text(
                it,
                modifier = Modifier.padding(horizontal = 14.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
fun RightPanelDivider() {
    OverlayHairline()
}

/**
 * Read-only line in an informational panel. It takes focus anyway: a panel of plain text gives the
 * D-pad nothing to land on, so focus would skip to the footer and the list could never scroll.
 */
@Composable
fun RightPanelInfoRow(text: String, modifier: Modifier = Modifier) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(LocalUiTokens.current.controlRadius)
    Text(
        text,
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (focused) 1f else 0.78f),
        modifier = modifier.panelContentReturn()
            .fillMaxWidth()
            .onFocusChanged { focused = it.isFocused }
            .then(if (LocalPlayerChromeState.current != null) Modifier.appOsdControlSurface(
                focused = focused, shape = shape,
            ) else Modifier.appControlSurface(focused, false, shape = shape))
            .focusable()
            .padding(horizontal = 10.dp, vertical = 4.dp),
    )
}

private class RescueRun {
    var job: kotlinx.coroutines.Job? = null
    var userMoved = false
    /** Row a rescue still has to reach after a dialog window gave the focus back. */
    var pausedTarget: String? = null
}
