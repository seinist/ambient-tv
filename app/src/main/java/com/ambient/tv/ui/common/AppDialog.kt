@file:OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)

package com.ambient.tv.ui.common

import androidx.compose.ui.layout.onSizeChanged
import com.ambient.tv.ui.display.findUiRenderWindow

import com.ambient.tv.ui.sound.navigationSoundInput

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.layout.layout
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.ambient.tv.ui.display.UiResolutionDialog as Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.ambient.tv.R
import com.ambient.tv.ui.mobile.LocalHandheldUi
import com.ambient.tv.ui.mobile.deviceDp
import com.ambient.tv.ui.mobile.isHandheldLandscape
import com.ambient.tv.ui.mobile.isTabletUi
import com.ambient.tv.ui.performance.LocalPerformanceProfile
import com.ambient.tv.ui.theme.LocalAccentModeKey
import com.ambient.tv.ui.theme.LocalUiTokens

/** Tallest a dialog may be. The leftover fraction is split as top and bottom inset. */
private const val AppDialogMaxHeightFraction = 0.72f

internal fun appDialogDefaultWidthFraction(
    handheld: Boolean,
    wideHandheld: Boolean,
    tablet: Boolean = false,
): Float = when {
    // Tablet landscape uses more of the window than a phone card. Portrait matches the phone
    // fraction but is not capped like a landscape phone.
    tablet && wideHandheld -> 0.82f
    tablet -> 0.94f
    wideHandheld -> 0.68f
    handheld -> 0.94f
    else -> 0.46f
}

/** Dialog width cap in dp. Landscape phones stay at a 560dp card; tablets do not. */
internal fun appDialogMaxWidthDp(handheld: Boolean, wideHandheld: Boolean, tablet: Boolean = false): Int = when {
    tablet && wideHandheld -> 1200
    tablet -> 960
    wideHandheld -> 560
    handheld -> 720
    else -> 640
}

internal fun appDialogHeightFraction(requested: Float, handheld: Boolean, wideHandheld: Boolean): Float =
    if (handheld && wideHandheld) maxOf(requested, 0.90f).coerceAtMost(0.94f) else requested

/**
 * Shared Settings-card dialog chrome. Dialog windows can reset density, so uiScale / UiTokens
 * from the page are re-provided. List dialogs fill [AppDialogMaxHeightFraction] of the screen so
 * the footer sits at the bottom of the panel; compact dialogs wrap and still cap at that height.
 * Neither variant reaches the screen edges.
 */
@Composable
fun AppDialog(
    onDismiss: () -> Unit,
    title: String,
    hint: String? = null,
    fillHeight: Boolean = false,
    scrollable: Boolean = true,
    captureInitialFocus: Boolean = true,
    widthFraction: Float? = null,
    minWidth: Dp = Dp.Unspecified,
    maxWidth: Dp = Dp.Unspecified,
    /** Compact dialogs whose content must not scroll on a normal TV may allow a taller panel. */
    maxHeightFraction: Float = AppDialogMaxHeightFraction,
    onDismissRequest: () -> Unit = onDismiss,
    header: @Composable ColumnScope.() -> Unit = {},
    footer: @Composable RowScope.() -> Unit = {
        TvActionButton(text = stringResource(R.string.back), onClick = onDismiss, modifier = Modifier.dialogFooterStart())
    },
    /** A nested settings page changes its content and scroll, not the native dialog window. */
    contentPageKey: Any? = null,
    preferredContentFocus: FocusRequester? = null,
    /** Null for confirmation-only dialogs: skips the content area and its extra hairline. */
    content: (@Composable ColumnScope.() -> Unit)? = null,
) {
    KeepPlayerPanelOpen()
    var contentEmpty by remember { mutableStateOf(false) }
    val density = LocalDensity.current
    val renderedWindow = com.ambient.tv.ui.display.LocalUiRenderEnvironment.current.embedded
    val tokens = LocalUiTokens.current
    val accentMode = LocalAccentModeKey.current
    val handheld = LocalHandheldUi.current
    val wideHandheld = isHandheldLandscape()
    val tablet = isTabletUi()
    // Decide once per dialog instance; changing a performance setting under an open dialog
    // must not replay its entrance or switch its closing animation halfway through.
    val profileReduced = LocalPerformanceProfile.current.reducedEffects
    val reducedEffects = remember { profileReduced }
    val effectiveMaxHeightFraction = appDialogHeightFraction(maxHeightFraction, handheld, wideHandheld)
    // Measured in the page's (UI-scaled) density: Configuration.screenHeightDp is in system dp
    // and would shrink every dialog by the UI scale factor, forcing content to scroll.
    val screenHeight = com.ambient.tv.ui.display.uiRenderScreenHeight()
    val maxHeight = screenHeight * effectiveMaxHeightFraction
    val verticalInset = screenHeight * ((1f - effectiveMaxHeightFraction) / 2f)
    val listScroll = androidx.compose.runtime.key(contentPageKey) { rememberScrollState() }
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        // Closing is owned by the native dialog window: even a custom footer that immediately
        // removes AppDialog (Apply, Cancel, Continue, Stop) gets the same exit transition.
        AppDialogWindowExitMotion(reducedEffects)
        // Only the card scales in; its layout bounds, focus requests and keyboard resize stay
        // stable. Do not restart on data updates (progress indicators / live countdowns).
        val appear = remember { Animatable(0f) }
        LaunchedEffect(appear) {
            appear.animateTo(1f, tween(appDialogEnterDurationMs(reducedEffects), easing = FastOutSlowInEasing))
        }
        com.ambient.tv.ui.display.MatchUiHdrDialogWindow()
        // A dialog owns its own view, so the framework's D-pad clicks have to be silenced here too.
        com.ambient.tv.ui.sound.SilenceSystemMenuSounds()
        if (handheld) DialogResizesForKeyboard()
        val dialogDensity = if (renderedWindow) LocalDensity.current else density
        CompositionLocalProvider(
            LocalDensity provides dialogDensity,
            LocalUiTokens provides tokens,
            LocalAccentModeKey provides accentMode,
        ) {
            val scaledTokens = LocalUiTokens.current
            val panelShape = RoundedCornerShape(scaledTokens.panelRadius)
            val fraction = widthFraction ?: appDialogDefaultWidthFraction(handheld, wideHandheld, tablet)
            val minW = if (minWidth == Dp.Unspecified) deviceDp(420.dp, 0.dp) else minWidth
            val maxW = if (maxWidth == Dp.Unspecified) {
                appDialogMaxWidthDp(handheld, wideHandheld, tablet).dp
            } else maxWidth
            val listOverflow = scrollable && listScroll.maxValue > 0
            val footerFocus = remember { FocusRequester() }
            val scrollbarContentFocus = remember { FocusRequester() }
            val contentButtons = remember(contentPageKey) { DialogButtonFocusScope() }
            LaunchedEffect(contentPageKey, preferredContentFocus) {
                if (contentPageKey != null && !handheld) {
                    retryFocusFor {
                        val target = preferredContentFocus ?: scrollbarContentFocus
                        runCatching { target.requestFocus() }.getOrDefault(false)
                    }
                }
            }
            val footerButtons = remember { DialogButtonFocusScope(containSingleButton = true) }
            // The focused row's or button's explanation, once below the content (TV and tablets).
            // Always provided, so rows in a dialog never report to a settings page behind it;
            // phones get null and keep each explanation with its row.
            val dialogDescription = if (handheld) null else remember(contentPageKey) { SettingDescriptionState() }
            Box(Modifier.navigationSoundInput().fillMaxSize()) {
            // The dialog window fills the screen, so Android cannot detect taps outside
            // the visible card. Keep the dismiss target behind the card and its controls.
            if (handheld) {
                Box(Modifier.fillMaxSize().pointerInput(onDismiss) {
                    detectTapGestures { onDismiss() }
                })
            }
            BoxWithConstraints(Modifier.fillMaxSize()) {
            // The phone keyboard resizes the dialog window, while the insets above come from the
            // full screen. Measure what is left so the panel shrinks and its content area scrolls.
            val keyboardShrunk = handheld && this.maxHeight < screenHeight * 0.85f
            val inset = if (keyboardShrunk) 8.dp else verticalInset
            val panelMaxHeight = if (keyboardShrunk) (this.maxHeight - inset * 2).coerceAtLeast(0.dp) else maxHeight
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(vertical = inset),
                contentAlignment = Alignment.Center,
            ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth(fraction)
                    .widthIn(min = minW, max = maxW)
                    .then(if (fillHeight) Modifier.fillMaxHeight() else Modifier.heightIn(max = panelMaxHeight))
                    .graphicsLayer {
                        val progress = appear.value
                        alpha = appDialogEnterAlpha(progress)
                        val scale = appDialogEnterScale(progress, reducedEffects)
                        scaleX = scale
                        scaleY = scale
                    }
                    .clip(panelShape)
                    .then(if (handheld) Modifier.pointerInput(Unit) {
                        // Blank card areas must also block the dismiss target underneath.
                        detectTapGestures { }
                    } else Modifier)
                    .background(overlayPanelBrush(), panelShape)
                    .border(1.dp, overlayPanelBorder(), panelShape)
                    .tvModalFocus(
                        initialFocus = captureInitialFocus,
                        scrollToTop = if (scrollable) ({ listScroll.scrollTo(0) }) else null,
                        footerFocus = footerFocus,
                    )
                    .padding(horizontal = deviceDp(28.dp, 16.dp))
                    .padding(top = deviceDp(28.dp, 16.dp), bottom = deviceDp(16.dp, 12.dp)),
            ) {
                OverlayTitle(title)
                if (!hint.isNullOrBlank()) {
                    Spacer(Modifier.height(scaledTokens.compactGap))
                    Text(
                        hint,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                CompositionLocalProvider(LocalSettingDescription provides dialogDescription) { header() }
                Spacer(Modifier.height(scaledTokens.itemGap))
                if (content != null) {
                    // A content slot that draws nothing (a state without rows) leaves head and foot with
                    // one line between them, not two lines around an empty band.
                    if (!contentEmpty) OverlayHairline()
                    // A focused row grows a little and draws its border; the list clips at this box. The
                    // clip reaches 8 dp into the card's side padding so the row's edges stay visible,
                    // and the same padding inside keeps every row's width and position. Lists inside
                    // (LazyColumn, verticalScroll) only clip along their scroll axis, so this box is
                    // the one place that cut the edges.
                    val listBleed = deviceDp(8.dp, 0.dp)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(if (fillHeight) Modifier.weight(1f) else Modifier.weight(1f, fill = false))
                            .horizontalFocusBleed(listBleed)
                            .clipToBounds(),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(if (fillHeight) Modifier.fillMaxSize() else Modifier)
                                .focusRequester(scrollbarContentFocus).focusGroup()
                                .padding(horizontal = listBleed)
                                .padding(end = if (listOverflow) 16.dp else 0.dp)
                                .padding(vertical = if (contentEmpty) 0.dp else 12.dp)
                                .then(if (scrollable) Modifier.wrapVerticalScrollFocus(listScroll, actionsFocus = footerFocus).verticalScroll(listScroll) else Modifier),
                            content = {
                                CompositionLocalProvider(
                                    LocalScrollListActionFocus provides footerFocus,
                                    LocalDialogButtonFocus provides contentButtons,
                                    LocalSettingDescription provides dialogDescription,
                                ) {
                                    Column(
                                        Modifier.fillMaxWidth().then(if (fillHeight && !scrollable) Modifier.weight(1f) else Modifier)
                                            .onSizeChanged { contentEmpty = it.height == 0 },
                                        verticalArrangement = Arrangement.spacedBy(scaledTokens.compactGap),
                                    ) { androidx.compose.runtime.key(contentPageKey) { content() } }
                                }
                            },
                        )
                        if (scrollable) OverlayEdgeFades(listScroll.canScrollBackward, listScroll.canScrollForward)
                        if (listOverflow) {
                            OverlayScrollbar(
                                state = listScroll,
                                actionsFocus = footerFocus,
                                contentFocus = scrollbarContentFocus,
                                modifier = Modifier
                                    .align(Alignment.CenterEnd)
                                    .fillMaxHeight()
                                    .padding(end = listBleed)
                                    .padding(vertical = 12.dp),
                            )
                        }
                    }
                }
                dialogDescription?.let { SettingDescriptionField(it) }
                OverlayHairline()
                DialogFooterRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = scaledTokens.itemGap)
                        .focusRequester(footerFocus)
                        .focusProperties { onExit = { if (requestedFocusDirection == FocusDirection.Right) cancelFocusChange() } }
                        .focusGroup(),
                ) {
                    CompositionLocalProvider(
                        LocalDialogButtonFocus provides footerButtons,
                        LocalSettingDescription provides dialogDescription,
                    ) { footer() }
                }
            }
            }
            }
            com.ambient.tv.notifications.AppNotificationHost(dialog = true)
            }
        }
    }
}

/**
 * Phones: shrink the dialog window above the on-screen keyboard instead of leaving the system to
 * pick pan or nothing, so a text field low in a panel stays visible. The panel layout already
 * follows the window height (fill-height panels shrink their list, compact ones re-center).
 */
@Composable
private fun DialogResizesForKeyboard() {
    val view = androidx.compose.ui.platform.LocalView.current
    androidx.compose.runtime.DisposableEffect(view) {
        @Suppress("DEPRECATION")
        view.findUiRenderWindow()
            ?.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        onDispose { }
    }
}

/**
 * Lets a clipping container draw [bleed] beyond its layout bounds on the left and right without
 * moving or resizing anything around it: it is measured that much wider and placed that much to
 * the left. Pair it with the same horizontal padding inside, so the content keeps its width.
 */
internal fun Modifier.horizontalFocusBleed(bleed: Dp): Modifier = if (bleed <= 0.dp) this else
    this.then(Modifier.layout { measurable, constraints ->
        val extra = bleed.roundToPx()
        if (!constraints.hasBoundedWidth) {
            val placeable = measurable.measure(constraints)
            return@layout layout(placeable.width, placeable.height) { placeable.place(0, 0) }
        }
        val placeable = measurable.measure(constraints.copy(
            minWidth = constraints.minWidth + 2 * extra,
            maxWidth = constraints.maxWidth + 2 * extra,
        ))
        val width = (placeable.width - 2 * extra).coerceIn(constraints.minWidth, constraints.maxWidth)
        layout(width, placeable.height) { placeable.place(-extra, 0) }
    })

/** Marks a footer control that sits on the left: Back. See [DialogFooterRow]. */
private object DialogFooterStartData

/** Puts this footer control on the left side of a dialog footer (Back, Cancel); Next, Save, Close etc. sit right. */
fun Modifier.dialogFooterStart(): Modifier = this.then(object : androidx.compose.ui.layout.ParentDataModifier {
    override fun androidx.compose.ui.unit.Density.modifyParentData(parentData: Any?): Any = DialogFooterStartData
})

/**
 * The one footer layout of every dialog. Back and Cancel ([dialogFooterStart]) sit on the left;
 * Next, Save, Close and every other action sit on the right, main action first. Phones use the
 * full width: two controls share one row equally (Back/Cancel on the left), three or more stack
 * (main action on top, Back/Cancel at the bottom). The composition order, and so the focus order,
 * is unchanged: the dismissing button stays the last one, only its place moves.
 */
@Composable
internal fun DialogFooterRow(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    val handheld = com.ambient.tv.ui.mobile.LocalHandheldUi.current
    // The footer lambdas are RowScope lambdas: a plain Row hands its scope to the custom layout.
    androidx.compose.foundation.layout.Row(modifier, verticalAlignment = Alignment.CenterVertically) {
    val scope = this
    androidx.compose.ui.layout.Layout({ scope.content() }, Modifier.fillMaxWidth()) { measurables, constraints ->
        val width = constraints.maxWidth
        val start = measurables.map { it.parentData === DialogFooterStartData }
        if (!handheld) {
            val gap = 8.dp.roundToPx()
            val loose = constraints.copy(minWidth = 0, minHeight = 0)
            val placeables = measurables.map { it.measure(loose) }
            val height = placeables.maxOfOrNull { it.height } ?: 0
            val startPlaceables = placeables.filterIndexed { i, _ -> start[i] }
            val endPlaceables = placeables.filterIndexed { i, _ -> !start[i] }
            fun rowWidth(items: List<androidx.compose.ui.layout.Placeable>) =
                items.sumOf { it.width } + gap * (items.size - 1).coerceAtLeast(0)
            val startWidth = rowWidth(startPlaceables)
            val endWidth = rowWidth(endPlaceables)
            // Too wide for one line (long labels, large UI scale): the actions keep their line on
            // the right and Back/Cancel moves below them on the left, instead of overlapping.
            val twoLines = startPlaceables.isNotEmpty() && endPlaceables.isNotEmpty() && startWidth + gap * 2 + endWidth > width
            val endHeight = endPlaceables.maxOfOrNull { it.height } ?: 0
            val startHeight = startPlaceables.maxOfOrNull { it.height } ?: 0
            val totalHeight = if (twoLines) endHeight + gap + startHeight else height
            layout(width, totalHeight) {
                val startTop = if (twoLines) endHeight + gap else 0
                val startLine = if (twoLines) startHeight else height
                val endLine = if (twoLines) endHeight else height
                var left = 0
                startPlaceables.forEach { p -> p.place(left, startTop + (startLine - p.height) / 2); left += p.width + gap }
                var x = (width - endWidth).coerceAtLeast(0)
                endPlaceables.forEach { p -> p.place(x, (endLine - p.height) / 2); x += p.width + gap }
            }
        } else {
            val gap = 10.dp.roundToPx()
            val count = measurables.size
            val stacked = count > 2
            val each = if (stacked) width else ((width - gap * (count - 1).coerceAtLeast(0)) / count.coerceAtLeast(1)).coerceAtLeast(0)
            val placeables = measurables.map { it.measure(constraints.copy(minWidth = each, maxWidth = each, minHeight = 0)) }
            val height = if (stacked) placeables.sumOf { it.height } + gap * (count - 1).coerceAtLeast(0)
                else placeables.maxOfOrNull { it.height } ?: 0
            layout(width, height) {
                if (stacked) {
                    var y = 0
                    placeables.forEach { p -> p.place(0, y); y += p.height + gap }
                } else {
                    // Two in a row: Back/Cancel on the left, the action on the right.
                    val ordered = placeables.indices.sortedBy { if (start[it]) 0 else 1 }
                    var x = 0
                    ordered.forEach { i -> val p = placeables[i]; p.place(x, (height - p.height) / 2); x += p.width + gap }
                }
            }
        }
    }
    }
}

/**
 * First focus on this footer control although it sits on the right (Cancel or Back of a
 * confirmation), so a destructive or replacing action is never one OK press away. The dialog
 * passes captureInitialFocus = false so its own first-item focus does not race this one.
 */
fun Modifier.initialDialogFocus(): Modifier = composed {
    val requester = remember { FocusRequester() }
    LaunchedEffect(requester) {
        // Dialog windows attach a few frames late; retry briefly like the modal focus does.
        repeat(12) {
            androidx.compose.runtime.withFrameNanos { }
            if (runCatching { requester.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
        }
    }
    focusRequester(requester)
}

