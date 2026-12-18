package com.ambient.tv.ui.common

import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.composed
import androidx.compose.runtime.Stable
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import com.ambient.tv.R
import com.ambient.tv.ui.mobile.DeviceActionRow
import com.ambient.tv.ui.mobile.LocalHandheldUi
import com.ambient.tv.ui.theme.LocalUiTokens
import com.ambient.tv.ui.theme.appControlSurface
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.snap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import com.ambient.tv.ui.player.LocalVisibleBackgroundVideo
import com.ambient.tv.ui.performance.LocalPerformanceProfile
import com.ambient.tv.ui.theme.menuFocusMotion
import com.ambient.tv.util.runBestEffort

@Composable
fun PageBackground(modifier: Modifier = Modifier) {
    val visibleBackgroundVideo = LocalVisibleBackgroundVideo.current
    if (!visibleBackgroundVideo && !LocalHomeBackgroundVisible.current) AppBackground(modifier)
}

/** App-wide ambient backdrop. It adds depth to otherwise empty TV-sized surfaces without
 * competing with artwork, cards or text. OLED deliberately remains pure black. */
@Composable
fun AppBackground(modifier: Modifier = Modifier) {
    val background = MaterialTheme.colorScheme.background
    val surface = MaterialTheme.colorScheme.surface
    val raised = MaterialTheme.colorScheme.surfaceVariant
    val accent = MaterialTheme.colorScheme.primary
    Spacer(modifier.appBackgroundDrawing(background, surface, raised, accent))
}

/** Cache the four size-dependent shaders on the draw node, not on every recorded frame. */
internal fun Modifier.appBackgroundDrawing(
    background: Color, surface: Color, raised: Color, accent: Color,
): Modifier = drawWithCache {
    if (background == Color.Black || size.width <= 0f || size.height <= 0f) {
        onDrawBehind { drawRect(background) }
    } else {
        val longestEdge = maxOf(size.width, size.height)
        val tonalLift = Brush.verticalGradient(
            colors = listOf(
                raised.copy(alpha = 0.24f), surface.copy(alpha = 0.10f),
                background.copy(alpha = 0.04f), Color.Black.copy(alpha = 0.28f),
            ),
        )
        val upperLight = Brush.radialGradient(
            colors = listOf(accent.copy(alpha = 0.13f), accent.copy(alpha = 0.045f), Color.Transparent),
            center = Offset(size.width * 0.84f, size.height * 0.04f),
            radius = longestEdge * 0.68f,
        )
        val lowerLight = Brush.radialGradient(
            colors = listOf(raised.copy(alpha = 0.20f), surface.copy(alpha = 0.06f), Color.Transparent),
            center = Offset(size.width * 0.12f, size.height * 0.92f),
            radius = longestEdge * 0.52f,
        )
        val edgeFalloff = Brush.radialGradient(
            colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.20f)),
            center = Offset(size.width * 0.52f, size.height * 0.43f),
            radius = longestEdge * 0.78f,
        )
        onDrawBehind {
            drawRect(background)
            drawRect(tonalLift)
            drawRect(upperLight)
            drawRect(lowerLight)
            drawRect(edgeFalloff)
        }
    }
}

/** Inner top padding that keeps a focused first row's ring inside the viewport of [scrollsBelowUtilityBar]. */
val UtilityBarClipInset = 8.dp

/**
 * The viewport of a detail page's scrolling content. [PageUtilityBar] lies over the page; content
 * that scrolled up used to slide under its Back and Settings buttons (a heading behind the Back
 * button). The viewport ends below the bar instead, so scrolled content leaves at its lower edge.
 * [top] is where the content starts at rest; give the content [UtilityBarClipInset] as top padding.
 */
fun Modifier.scrollsBelowUtilityBar(top: androidx.compose.ui.unit.Dp): Modifier =
    padding(top = (top - UtilityBarClipInset).coerceAtLeast(0.dp)).clipToBounds()

/** Compact utility rail for nested screens. It makes Back and Settings discoverable on a TV
 * remote without consuming the hero/content area. */
@Composable
fun PageUtilityBar(
    onBack: () -> Unit,
    onSettings: () -> Unit,
    /** True when focus moved or an explicit asynchronous content-entry request was accepted. */
    onDown: (() -> Boolean)? = null,
    requestInitialFocus: Boolean = false,
    leftNavigatesBack: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val tokens = LocalUiTokens.current
    val handheld = LocalHandheldUi.current
    val clockVisible = LocalClockSettings.current.inHeader ||
        com.ambient.tv.ui.weather.LocalWeatherPresentation.current.hasHeader
    val backFocus = remember { FocusRequester() }
    val settingsFocus = remember { FocusRequester() }
    RegisterScrollListActions(backFocus)
    var restoreSettings by rememberSaveable { mutableStateOf(false) }
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(requestInitialFocus) {
        if (!requestInitialFocus) return@LaunchedEffect
        repeat(3) {
            withFrameNanos { }
            if (runCatching { backFocus.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
        }
    }
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (restoreSettings) {
                repeat(3) {
                    withFrameNanos { }
                    if (runCatching { settingsFocus.requestFocus() }.getOrDefault(false)) {
                        restoreSettings = false
                        return@repeatOnLifecycle
                    }
                }
            }
        }
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = tokens.screenPadding, end = tokens.screenPadding, top = pageHeaderTop(tokens.screenPadding)),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = if (handheld) Alignment.CenterVertically else Alignment.Top,
    ) {
        // Same icon chips as every page header (Settings, Files, …), so Back looks alike everywhere.
        TvChip(
            stringResource(R.string.back),
            modifier = Modifier.testTag("utility-header-back").focusRequester(backFocus).downAction(onDown)
                .then(if (leftNavigatesBack) Modifier.leftKeyAction(onBack) else Modifier),
            icon = Icons.AutoMirrored.Filled.ArrowBack,
            iconOnly = true,
            onClick = onBack,
        )
        // Phone: Settings, network icon and clock share one centre line like the row around them.
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.End,
            verticalAlignment = if (handheld) Alignment.CenterVertically else Alignment.Top) {
            TvChip(
                stringResource(R.string.nav_settings),
                modifier = Modifier.testTag("utility-header-settings").focusRequester(settingsFocus).downAction(onDown),
                icon = Icons.Filled.Settings,
                iconOnly = true,
                onClick = { restoreSettings = true; onSettings() },
            )
            com.ambient.tv.notifications.NetworkStatusIcon(Modifier.downAction(onDown), clockShown = clockVisible)
            // Detail pages use this rail instead of PageHeader. They follow the same
            // clock setting, while the buttons keep their full touch/focus targets.
            if (clockVisible) {
                // A real, fixed gap keeps tall date/weather layouts from crowding the controls.
                if (!handheld) Spacer(Modifier.width(HeaderActionClockGapTv))
                HeaderClock(Modifier.testTag("utility-header-clock"), leadingPadding = if (handheld) 8.dp else 0.dp)
                com.ambient.tv.notifications.NetworkStatusIcon(Modifier.padding(start = 8.dp).downAction(onDown),
                    slot = com.ambient.tv.data.local.ClockSettings.NETWORK_ICON_AFTER)
            }
        }
    }
}

/** D-pad Left on a leftmost Back chip does what clicking it does (go back or open the menu). */
fun Modifier.leftKeyAction(action: () -> Unit): Modifier = onPreviewKeyEvent { event ->
    if (event.key != Key.DirectionLeft) false else {
        if (event.type == KeyEventType.KeyDown) action()
        true
    }
}

private fun Modifier.downAction(onDown: (() -> Boolean)?): Modifier =
    if (onDown == null) this else onPreviewKeyEvent { event ->
        if (event.key != Key.DirectionDown) false else when (event.type) {
            // A disappearing action must not trap the remote in the utility bar. Let Compose
            // search for another visible focus target if the explicit request could not move.
            KeyEventType.KeyDown -> onDown()
            KeyEventType.KeyUp -> true
            else -> false
        }
    }

/**
 * Top line of a page: the [title] block left, its [actions] right-aligned on the same line
 * (wrapping below the title on handheld). Header controls are [TvChip]s with an icon, tabs and
 * actions alike, so every page header shares one size and focus look. On a phone, pass
 * [TvChip]'s iconOnly so those actions stay icon buttons; television keeps the labels.
 */
/** Distance of a TV page header from the screen top, where the clock and Home's floating clock sit too. */
val PageHeaderTopTv = 24.dp

/** Focus target height of a TV header chip; the network icon centres itself in a slot this tall. */
val TvChipTargetHeight = 52.dp

/** Consistent visible gap between the last TV header action and the clock/weather widget. */
internal val HeaderActionGapTv = 8.dp
internal val HeaderActionClockGapTv = 20.dp

/** Header top for a page: the shared TV value, or the page's own [phone] spacing on handhelds. */
@Composable
fun pageHeaderTop(phone: androidx.compose.ui.unit.Dp): androidx.compose.ui.unit.Dp = if (LocalHandheldUi.current) phone else PageHeaderTopTv

/**
 * True inside a [PageHeader]'s actions: its Refresh, View and Search chips then also answer
 * the matching key bindings (Settings → Keys & remote), the same way on every page.
 */
internal val LocalPageHeaderActions = androidx.compose.runtime.staticCompositionLocalOf { false }

@Composable
fun PageHeader(
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
    focusChain: PageFocusChain? = null,
    showClock: Boolean = true,
    title: @Composable ColumnScope.() -> Unit,
) {
    val handheld = LocalHandheldUi.current
    val ownActionFocus = remember { FocusRequester() }
    val actionFocus = focusChain?.actions ?: ownActionFocus
    // A list's own Up exit at its top follows the page chain (filter, chips, then these actions).
    val chainUp = remember(focusChain) { focusChain?.let { chain -> { chain.upTarget() } } }
    RegisterScrollListActions(actionFocus, chainUp)
    val clockVisible = showClock && (LocalClockSettings.current.inHeader || com.ambient.tv.ui.weather.LocalWeatherPresentation.current.hasHeader)
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // On a phone the full-width clock row keeps long dates and large type away from
        // page actions. It is real layout space, so it never covers the first content row.
        // The network icon sits in this row beside the clock, on the side the clock settings choose.
        if (handheld && clockVisible) Row(Modifier.align(Alignment.End), verticalAlignment = Alignment.CenterVertically) {
            com.ambient.tv.notifications.NetworkStatusIcon()
            HeaderClock()
            com.ambient.tv.notifications.NetworkStatusIcon(slot = com.ambient.tv.data.local.ClockSettings.NETWORK_ICON_AFTER)
        }
        DeviceActionRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = if (handheld) Alignment.CenterVertically else Alignment.Top) {
            // The title yields to the actions, so a long library or folder name ellipsizes instead of pushing them out.
            // The state of the page's source stands under its title, on every library alike.
            val offlineStatus = LocalPageOfflineStatus.current
            Column(if (handheld) Modifier else Modifier.weight(1f).padding(end = 18.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                title()
                offlineStatus?.let { OfflineStatusLabel(it) }
            }
            // On handheld the actions never wrap among themselves: they sit beside the title or move as one block to the next line, right-aligned.
            val actionsWithStatus: @Composable RowScope.() -> Unit = {
                actions()
                // Last header action, beside clock and weather: opens the network panel. On a phone
                // with a clock row it lives there instead.
                if (!(handheld && clockVisible)) com.ambient.tv.notifications.NetworkStatusIcon(clockShown = clockVisible)
            }
            androidx.compose.runtime.CompositionLocalProvider(LocalPageHeaderActions provides true) {
            if (handheld) Row(Modifier.weight(1f).focusRequester(actionFocus).browseFocusTarget("page-actions", content = false).focusRestorer().downTo(focusChain).focusGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), verticalAlignment = Alignment.CenterVertically, content = actionsWithStatus)
            else DeviceActionRow(modifier = Modifier.focusRequester(actionFocus).browseFocusTarget("page-actions", content = false).focusRestorer().downTo(focusChain).focusGroup(), horizontalArrangement = Arrangement.spacedBy(HeaderActionGapTv), verticalAlignment = Alignment.CenterVertically, content = actionsWithStatus)
            }
            // Top-aligned, not centred: with every header starting at [pageHeaderTop] the clock sits at the
            // same spot on every page, also where Home's floating clock is.
            if (!handheld && clockVisible) {
                Spacer(Modifier.width(HeaderActionClockGapTv))
                HeaderClock(Modifier.align(Alignment.Top).testTag("page-header-clock"), leadingPadding = 0.dp)
                com.ambient.tv.notifications.NetworkStatusIcon(Modifier.align(Alignment.Top).padding(start = 8.dp).downTo(focusChain),
                    slot = com.ambient.tv.data.local.ClockSettings.NETWORK_ICON_AFTER)
            }
        }
    }
}

/**
 * Fixed D-pad Up chain of a page top: content → chip row (its selected chip) → header actions,
 * and Down back the same way. Geometric search alone sent Up from the right side of a grid
 * straight to the right-aligned header actions, past the left-aligned chips.
 */
/**
 * Page controls are traversed by their actual vertical order, never by the D-pad beam.
 * A missing or detached level is skipped, including a hidden filter bar or page chip row.
 */
internal enum class PageFocusLevel(val order: Int) {
    HEADER(0),
    SEARCH_TOP(10),      // Search page: query lives above source chips
    CHIPS(20),
    CONTEXT(23),         // Optional breadcrumb / selected facet
    SEARCH_LOWER(26),    // Provider search below its category chips
    FILTER(30),
    CONTENT(40),
}

@Stable
class PageFocusChain {
    val actions = FocusRequester()
    val chips = FocusRequester()
    val selectedChip = FocusRequester()
    internal var hasChips = false
    private data class Stage(val level: PageFocusLevel, val focus: FocusRequester)
    private val stages = linkedMapOf<Any, Stage>()

    internal fun register(owner: Any, level: PageFocusLevel, requester: FocusRequester) {
        stages[owner] = Stage(level, requester)
    }
    internal fun unregister(owner: Any) { stages.remove(owner) }

    private fun candidates(from: PageFocusLevel, down: Boolean): List<Stage> =
        stages.values.toList().asReversed().distinctBy { it.level }
            .filter { if (down) it.level.order > from.order else it.level.order < from.order }
            .sortedWith(compareBy<Stage> { if (down) it.level.order else -it.level.order })

    internal fun previousRequester(from: PageFocusLevel): FocusRequester =
        candidates(from, false).firstOrNull()?.focus ?: actions

    internal fun requestNext(from: PageFocusLevel): Boolean = candidates(from, true).any {
        runCatching { it.focus.requestFocus() }.getOrDefault(false)
    }

    internal fun requestPrevious(from: PageFocusLevel): Boolean {
        if (candidates(from, false).any {
                runCatching { it.focus.requestFocus() }.getOrDefault(false)
            }) return true
        return runCatching { actions.requestFocus() }.getOrDefault(false)
    }

    /** Kept for callers which explicitly request the chip stage, e.g. Search's query field. */
    val contentUp: FocusRequester get() = if (hasChips) chips else actions
    /** Used by the shared lazy-list edge handler. Resolved at key time, not registration time. */
    internal var upTarget: () -> FocusRequester = { previousRequester(PageFocusLevel.CONTENT) }
}

@Composable
internal fun RegisterPageFocusLevel(chain: PageFocusChain, level: PageFocusLevel, requester: FocusRequester) {
    val owner = remember(chain, level, requester) { Any() }
    DisposableEffect(chain, owner, level, requester) {
        chain.register(owner, level, requester)
        onDispose { chain.unregister(owner) }
    }
}

/** For the optional search field or contextual actions that sit between header and content. */
internal fun Modifier.pageFocusStage(
    chain: PageFocusChain,
    level: PageFocusLevel,
    requester: FocusRequester,
): Modifier = composed {
    RegisterPageFocusLevel(chain, level, requester)
    this.focusRequester(requester).focusRestorer()
        .onPreviewKeyEvent { event ->
            when (event.key) {
                Key.DirectionUp -> when (event.type) {
                    KeyEventType.KeyDown -> chain.requestPrevious(level)
                    KeyEventType.KeyUp -> true
                    else -> false
                }
                Key.DirectionDown -> when (event.type) {
                    KeyEventType.KeyDown -> chain.requestNext(level)
                    KeyEventType.KeyUp -> true
                    else -> false
                }
                else -> false
            }
        }.focusGroup()
}

@Composable
fun rememberPageFocusChain(): PageFocusChain = remember { PageFocusChain() }

private fun Modifier.downTo(chain: PageFocusChain?): Modifier =
    if (chain == null) this else onPreviewKeyEvent { event ->
        if (event.key != Key.DirectionDown) false else when (event.type) {
            KeyEventType.KeyDown -> chain.requestNext(PageFocusLevel.HEADER)
            KeyEventType.KeyUp -> true
            else -> false
        }
    }

/** Up from the content goes to its nearest visible controls, and Down restores this content. */
fun Modifier.pageContentUp(chain: PageFocusChain, target: () -> FocusRequester = { chain.contentUp }): Modifier = composed {
    val requester = remember { FocusRequester() }
    RegisterPageFocusLevel(chain, PageFocusLevel.CONTENT, requester)
    // The shared lazy-list edge handler reads this only when the first content item was reached.
    chain.upTarget = { chain.previousRequester(PageFocusLevel.CONTENT) }
    this.focusRequester(requester).focusRestorer().focusProperties {
        onExit = {
            if (requestedFocusDirection == FocusDirection.Up) {
                cancelFocusChange()
                if (!chain.requestPrevious(PageFocusLevel.CONTENT))
                    runBestEffort { target().requestFocus() }
            }
        }
    }
}

/**
 * Tab/filter chips under a [PageHeader]. Entering the row lands on the chip focused last (the
 * selected one at first, marked with [PageFocusChain.selectedChip]); Up leaves for [up].
 */
/**
 * Makes a row of its own (a breadcrumb) the chip stage of [chain]: entered on the chip focused
 * last, else on the one carrying [PageFocusChain.selectedChip]; Up leaves for [up].
 */
@Composable
fun Modifier.pageChips(chain: PageFocusChain, up: FocusRequester = chain.actions): Modifier {
    RegisterPageFocusLevel(chain, PageFocusLevel.CHIPS, chain.chips)
    DisposableEffect(chain) {
        chain.hasChips = true
        onDispose { chain.hasChips = false }
    }
    return focusRequester(chain.chips)
        .browseFocusTarget("page-chips", content = false)
        .focusRestorer(chain.selectedChip)
        .onPreviewKeyEvent { event ->
            when (event.key) {
                Key.DirectionUp -> when (event.type) {
                    KeyEventType.KeyDown ->
                        (if (up !== chain.actions) runCatching { up.requestFocus() }.getOrDefault(false) else false) ||
                            chain.requestPrevious(PageFocusLevel.CHIPS)
                    KeyEventType.KeyUp -> true
                    else -> false
                }
                Key.DirectionDown -> when (event.type) {
                    KeyEventType.KeyDown -> chain.requestNext(PageFocusLevel.CHIPS)
                    KeyEventType.KeyUp -> true
                    else -> false
                }
                else -> false
            }
        }
        .focusGroup()
}

@Composable
fun PageChipRow(
    chain: PageFocusChain,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    /** Up from the chips; a page with a control between header and chips (a search field) passes that. */
    up: FocusRequester = chain.actions,
    /** Optional selected position so phone tab swipes/taps keep the active chip visible. */
    selectedIndex: Int? = null,
    content: LazyListScope.() -> Unit,
) {
    val state = rememberLazyListState()
    val handheld = LocalHandheldUi.current
    val focusHold = remember(chain) { PageChipFocusHold() }
    DisposableEffect(focusHold) { onDispose { focusHold.clear() } }
    var chipsFocused by remember { mutableStateOf(false) }
    // focusRestorer remembers the last focused child even if another category becomes active.
    // Keep that D-pad history while the selection is unchanged, but follow a newly selected
    // chip whenever focus is in (or later re-enters) the category row.
    var lastFocusedSelection by remember { mutableStateOf<Int?>(null) }
    var previousSelection by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(selectedIndex, handheld) {
        val index = selectedIndex?.takeIf { it >= 0 } ?: return@LaunchedEffect
        // A delayed provider response belongs to the chip that was explicitly clicked.
        // A later D-pad move must win instead of being pulled back by that response.
        val confirmedChange = previousSelection != null && previousSelection != index &&
            focusHold.awaitingSelection
        previousSelection = index
        if (confirmedChange) {
            lastFocusedSelection = index
            focusHold.acknowledgeSelection()
        }
        // Capture the old row focus before scrolling: an offscreen new selection may detach
        // the old focused child, momentarily making chipsFocused false.
        val shouldFollowSelection = !handheld && chipsFocused && !focusHold.active &&
            !confirmedChange && lastFocusedSelection != index
        if (handheld) {
            state.animateScrollToItem(index)
        } else {
            if (index != state.firstVisibleItemIndex &&
                state.layoutInfo.visibleItemsInfo.none { it.index == index }) {
                // Attach the selected chip without stealing focus from content/sidebar.
                state.scrollToItem(index)
            }
            if (shouldFollowSelection) {
                repeat(4) {
                    withFrameNanos { }
                    // Down/Up/Left/Right after confirming a TV chip cancels this handoff.
                    if (focusHold.active) return@LaunchedEffect
                    if (runCatching { chain.selectedChip.requestFocus() }.getOrDefault(false)) {
                        lastFocusedSelection = index
                        return@LaunchedEffect
                    }
                }
            }
        }
    }
    LaunchedEffect(chipsFocused, selectedIndex, handheld) {
        val index = selectedIndex?.takeIf { it >= 0 } ?: return@LaunchedEffect
        if (handheld || !chipsFocused || focusHold.active || focusHold.awaitingSelection ||
            lastFocusedSelection == index) return@LaunchedEffect
        repeat(3) {
            withFrameNanos { }
            if (!chipsFocused || selectedIndex != index || focusHold.active ||
                focusHold.awaitingSelection || lastFocusedSelection == index) return@LaunchedEffect
            if (runCatching { chain.selectedChip.requestFocus() }.getOrDefault(false)) {
                lastFocusedSelection = index
                return@LaunchedEffect
            }
        }
    }
    // The D-pad-confirmed chip owns focus while its category loads. Do not jump back
    // to the previously selected/default chip when the contents below are replaced.
    val armedAt = focusHold.armedAt
    LaunchedEffect(chain, handheld, armedAt) {
        if (handheld) return@LaunchedEffect
        while (focusHold.active) {
            if (!focusHold.confirmedChipHasFocus && (focusHold.hasConfirmedChip || !chipsFocused)) {
                if (!focusHold.restoreConfirmedChip() &&
                    !runCatching { chain.chips.requestFocus() }.getOrDefault(false)) {
                    runBestEffort { chain.selectedChip.requestFocus() }
                }
            }
            withFrameNanos { }
            kotlinx.coroutines.delay(50)
        }
    }
    CompositionLocalProvider(LocalPageChipFocusHold provides focusHold) {
        LazyRow(
            state = state,
            modifier = modifier
                .onFocusChanged { chipsFocused = it.hasFocus }
                .onPreviewKeyEvent { event ->
                    if (!handheld && event.type == KeyEventType.KeyDown) {
                        if (event.key in CHIP_CONFIRM_KEYS) {
                            focusHold.arm()
                        } else {
                            focusHold.disarm()
                            if (event.key == Key.DirectionLeft || event.key == Key.DirectionRight) {
                                // The user's D-pad navigation wins over a previously scheduled
                                // selected-chip handoff (which may resume on the next frame).
                                // This also lets a delayed provider response preserve the
                                // last focused chip instead of jumping back to the old tab.
                                lastFocusedSelection = selectedIndex
                            }
                        }
                    }
                    false
                }
                .pageChips(chain, up),
            contentPadding = contentPadding,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            content = content,
        )
    }
}

@Composable
fun SettingsSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    description: String? = null,
    firstInContent: Boolean = false,
) {
    SettingsHeading(title, SettingsHeadingLevel.SECTION, modifier, description, firstInContent)
}

private val CHIP_CONFIRM_KEYS = setOf(Key.DirectionCenter, Key.Enter, Key.NumPadEnter)

/** Set when a category chip is confirmed with the remote; cleared by any other key or a timeout. */
/** One chip row's pending remote confirmation, never shared with other pages or systems. */
internal class PageChipFocusHold {
    var armedAt by androidx.compose.runtime.mutableLongStateOf(0L)
        private set
    private var focusedChip: FocusRequester? = null
    private var confirmedChip: FocusRequester? = null
    private var pendingSelectionAt: Long = 0L

    val active: Boolean get() = armedAt != 0L &&
        android.os.SystemClock.uptimeMillis() - armedAt < HOLD_MS
    val awaitingSelection: Boolean get() = pendingSelectionAt != 0L &&
        android.os.SystemClock.uptimeMillis() - pendingSelectionAt < HOLD_MS
    val hasConfirmedChip: Boolean get() = confirmedChip != null
    val confirmedChipHasFocus: Boolean get() = confirmedChip != null && confirmedChip === focusedChip

    fun focused(requester: FocusRequester) { focusedChip = requester }
    fun blurred(requester: FocusRequester) {
        if (focusedChip === requester) focusedChip = null
    }
    fun restoreConfirmedChip(): Boolean =
        confirmedChip?.let { runCatching { it.requestFocus() }.getOrDefault(false) } ?: false

    fun arm() {
        confirmedChip = focusedChip
        armedAt = android.os.SystemClock.uptimeMillis()
        pendingSelectionAt = armedAt
    }
    // A directional key stops active refocusing, but delayed selection confirmation may
    // arrive afterward; do not mistake it for an external category change.
    fun disarm() {
        armedAt = 0L
        confirmedChip = null
    }
    fun acknowledgeSelection() { pendingSelectionAt = 0L }
    fun clear() {
        disarm()
        pendingSelectionAt = 0L
        focusedChip = null
    }
    private companion object { const val HOLD_MS = 15_000L }
}

/** TvChip tracks its actual focus target only while it is a child of PageChipRow. */
internal val LocalPageChipFocusHold = staticCompositionLocalOf<PageChipFocusHold?> { null }
