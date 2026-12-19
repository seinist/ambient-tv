@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.ambient.tv.ui.common

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import com.ambient.tv.R
import com.ambient.tv.ui.player.canPan
import com.ambient.tv.ui.player.clampPan
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.media3.common.Player
import com.ambient.tv.ui.mobile.LocalHandheldUi
import com.ambient.tv.ui.player.LocalPlayerChromeState
import com.ambient.tv.ui.player.PlayerPinchZoomGesture
import com.ambient.tv.ui.player.VideoPresentation
import com.ambient.tv.ui.player.playerZoomEdges
import com.ambient.tv.ui.player.normalized
import kotlin.math.abs

/** Local UI state and the renderer are updated together, so the video settings stay accurate. */
class PlayerPinchZoom(
    val key: Any,
    val presentation: VideoPresentation,
    val sourceAspectRatio: () -> Float?,
    val onChanged: (VideoPresentation) -> Unit,
    val enabled: Boolean = true,
)

/** Decoder geometry includes non-square pixels; source metadata is only an opening fallback. */
fun Player.pinchVideoAspectRatio(fallback: Float? = null): Float? = videoSize.let { size ->
    if (size.width > 0 && size.height > 0) {
        (size.width * size.pixelWidthHeightRatio / size.height).takeIf { it.isFinite() && it > 0f }
            ?: fallback
    } else fallback
}

/**
 * Touch layer shared by all playback backends.
 *
 * It deliberately sits between the native video surface and the Compose OSD. That means OSD
 * buttons keep receiving their own taps, while taps on otherwise empty video space still work.
 * A single tap toggles the OSD; on handhelds it first expands compact controls. Double-tapping the left/right thirds seeks when seeking is
 * available; double-tapping the centre toggles play/pause.
 * On handheld video pages, a two-finger pinch scales the picture and snaps to its width/height
 * edges. OSD buttons and panels remain above this layer and keep their own touch handling.
 */
@Composable
fun PlayerTouchLayer(
    onToggleControls: () -> Unit,
    onTogglePlayback: () -> Unit,
    onSeekBack: (() -> Unit)? = null,
    onSeekForward: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    pinchZoom: PlayerPinchZoom? = null,
) {
    val handheld = LocalHandheldUi.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val zoomPreferences = remember(context, handheld) {
        if (handheld) runCatching { com.ambient.tv.ui.player.videoImagePreferences(context) }.getOrNull() else null
    }
    val gesturesEnabled = zoomPreferences?.handheldVideoZoomGestures ?: true
    val snapEnabled = zoomPreferences?.handheldVideoZoomSnap ?: true
    val osd = LocalPlayerChromeState.current?.osd
    val panelOpen = LocalPlayerPanelNavigation.current?.panel?.let { it != UnifiedPlayerPanel.NONE } == true
    // The pointerInput(Unit) detector lives across panel and renderer transitions.
    val currentPanelOpen by rememberUpdatedState(panelOpen)
    val currentOsd by rememberUpdatedState(osd)
    val currentToggleControls by rememberUpdatedState(onToggleControls)
    val currentTogglePlayback by rememberUpdatedState(onTogglePlayback)
    val currentSeekBack by rememberUpdatedState(onSeekBack)
    val currentSeekForward by rememberUpdatedState(onSeekForward)
    val currentPinch by rememberUpdatedState(pinchZoom)
    // Phone: swipe left/right over the picture plays the next/previous item, only when one
    // exists (a restart-only "previous" does not count).
    val itemControls = com.ambient.tv.ui.player.LocalPlaybackItemControls.current
    // A drag started on the outgoing video must never skip a second title after a handoff.
    val swipeRoute = com.ambient.tv.ui.player.LocalPlaybackMetadata.current?.route
    val manualSwipe by rememberUpdatedState(com.ambient.tv.ui.player.LocalVideoSwipe.current)
    val currentSwipeNext by rememberUpdatedState(itemControls?.next)
    val currentSwipePrevious by rememberUpdatedState(itemControls?.previous?.takeIf { itemControls.hasPreviousItem })
    val pinchAvailable = LocalHandheldUi.current && pinchZoom != null
    val pinchEnabled = pinchAvailable && pinchZoom.enabled == true && gesturesEnabled
    var viewport by remember(pinchZoom?.key) { mutableStateOf(IntSize.Zero) }
    var lastPinchPresentation by remember(pinchZoom?.key) { mutableStateOf<VideoPresentation?>(null) }
    var feedback by remember(pinchZoom?.key) { mutableStateOf<Float?>(null) }
    var feedbackActive by remember(pinchZoom?.key) { mutableStateOf(false) }
    LaunchedEffect(feedbackActive, feedback) {
        if (!feedbackActive) { delay(850); feedback = null }
    }
    Box(
        modifier = modifier
            .fillMaxSize()
            .pointerHoverIcon(PointerIcon.Hand)
            .onSizeChanged { next ->
                // Refit an exact fill snap and clamp a free crop after rotation or split-screen.
                // A later manual choice still wins, even on the same player.
                if (pinchAvailable && viewport != IntSize.Zero && viewport != next) {
                    val lastPinch = lastPinchPresentation
                    val current = currentPinch
                    lastPinchPresentation = null
                    if (lastPinch != null && current != null && current.presentation.normalized() == lastPinch) {
                        val ratio = current.sourceAspectRatio()
                        val oldEdges = playerZoomEdges(viewport.width, viewport.height, ratio)
                        val newEdges = playerZoomEdges(next.width, next.height, ratio)
                        val oldFill = oldEdges?.let { maxOf(it.width, it.height) }
                        val newFill = newEdges?.let { maxOf(it.width, it.height) }
                        val resized = if (oldFill != null && newFill != null && oldFill > 1.001f &&
                            abs(lastPinch.zoom - oldFill) < .001f) lastPinch.copy(zoom = newFill)
                        else lastPinch
                        val adjusted = resized.clampPan(next.width, next.height, ratio)
                        lastPinchPresentation = adjusted
                        if (adjusted != lastPinch) current.onChanged(adjusted)
                    }
                }
                viewport = next
            }
            .pointerInput(pinchEnabled, pinchAvailable, pinchZoom?.enabled, pinchZoom?.key, viewport, snapEnabled) {
                if (!pinchAvailable || currentPinch?.enabled != true) return@pointerInput
                try {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    var multiTouch = false
                    var gesture: PlayerPinchZoomGesture? = null
                    var cumulativeZoom = 1f
                    var cumulativePan = Offset.Zero
                    var pastSlop = false
                    val downConfig = currentPinch
                    val dragging = pinchEnabled && downConfig?.let { it.presentation.canPan(size.width, size.height, it.sourceAspectRatio()) } == true
                    do {
                        // Cancel the tap detector as soon as a second finger joins, even if
                        // neither finger moves. Otherwise releasing a pinch can pause or seek.
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val two = event.changes.count { it.pressed } >= 2
                        if (two) multiTouch = true
                        if (pinchEnabled && (two || dragging)) {
                            if (gesture == null) {
                                val config = currentPinch
                                val edges = playerZoomEdges(size.width, size.height, config?.sourceAspectRatio?.invoke())
                                if (edges != null && config != null) gesture = PlayerPinchZoomGesture(edges, config.presentation, snapEnabled)
                            }
                            val factor = if (two) event.calculateZoom() else 1f
                            if (factor.isFinite() && factor > 0f) {
                                cumulativeZoom *= factor
                                cumulativePan += event.calculatePan()
                                if (!pastSlop) {
                                    val movement = abs(1f - cumulativeZoom) * event.calculateCentroidSize(useCurrent = false)
                                    pastSlop = movement > viewConfiguration.touchSlop || cumulativePan.getDistance() > viewConfiguration.touchSlop
                                }
                                if (pastSlop) {
                                    val centroid = event.calculateCentroid(useCurrent = false)
                                    val w = size.width.coerceAtLeast(1).toFloat()
                                    val h = size.height.coerceAtLeast(1).toFloat()
                                    if (centroid != Offset.Unspecified) gesture?.transform(cumulativeZoom,
                                        centroid.x / w - .5f, centroid.y / h - .5f,
                                        cumulativePan.x / w, cumulativePan.y / h)?.let { presentation ->
                                        val normalized = presentation.normalized()
                                        currentPinch?.onChanged?.invoke(normalized)
                                        lastPinchPresentation = normalized
                                        feedback = normalized.zoom
                                        feedbackActive = true
                                    }
                                    cumulativeZoom = 1f
                                    cumulativePan = Offset.Zero
                                }
                            }
                        }
                        if (multiTouch || (dragging && pastSlop)) event.changes.forEach { it.consume() }
                    } while (event.changes.any { it.pressed })
                    feedbackActive = false
                }
                } finally { feedbackActive = false }
            }
            .pointerInput(handheld, gesturesEnabled, swipeRoute) {
                if (!handheld) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val config = currentPinch
                    if (gesturesEnabled && config?.enabled == true && config.presentation.canPan(size.width, size.height, config.sourceAspectRatio())) return@awaitEachGesture
                    var dx = 0f
                    var dy = 0f
                    var multiTouch = false
                    var horizontal = false
                    do {
                        val event = awaitPointerEvent()
                        if (event.changes.count { it.pressed } >= 2) multiTouch = true
                        event.changes.firstOrNull { it.id == down.id }?.let { change ->
                            val delta = change.position - change.previousPosition
                            dx += delta.x
                            dy += delta.y
                            // Past the slop a sideways drag is a swipe, not a tap.
                            if (!multiTouch && !horizontal && abs(dx) > viewConfiguration.touchSlop && abs(dx) > abs(dy)) horizontal = true
                            if (horizontal && !multiTouch) change.consume()
                        }
                    } while (event.changes.any { it.pressed })
                    if (multiTouch || !horizontal || currentPanelOpen) return@awaitEachGesture
                    if (abs(dx) < size.width * SWIPE_ITEM_FRACTION || abs(dx) < abs(dy) * 2f) return@awaitEachGesture
                    val manual = manualSwipe
                    if (manual != null) manual(if (dx < 0f) 1 else -1)
                    else if (dx < 0f) currentSwipeNext?.invoke() else currentSwipePrevious?.invoke()
                }
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = {
                        // A compact phone OSD has no action row: a picture tap must unfold it,
                        // not hide the seekbar. An already expanded OSD keeps tap-to-dismiss.
                        if (!handheld || currentPanelOpen || currentOsd?.expandForHandheldTap() != true) currentToggleControls()
                    },
                    onDoubleTap = { position: Offset ->
                        when {
                            position.x < size.width * 0.35f && currentSeekBack != null -> currentSeekBack?.invoke()
                            position.x > size.width * 0.65f && currentSeekForward != null -> currentSeekForward?.invoke()
                            else -> currentTogglePlayback()
                        }
                    },
                )
            },
    ) {
        if (pinchEnabled) feedback?.let { zoom ->
            val config = currentPinch
            val edges = playerZoomEdges(viewport.width, viewport.height, config?.sourceAspectRatio?.invoke())
            val fill = edges?.let { maxOf(it.width, it.height) }
            val label = when {
                abs(zoom - 1f) < .001f -> "100 %"
                fill != null && abs(zoom - fill) < .001f -> stringResource(R.string.player_fill_screen)
                else -> "${kotlin.math.round(zoom * 100).toInt()} %"
            }
            Text(label, color = Color.White, modifier = Modifier.align(Alignment.TopCenter)
                .padding(top = 24.dp).background(Color.Black.copy(alpha = .8f), RoundedCornerShape(20.dp))
                .padding(horizontal = 16.dp, vertical = 8.dp))
        }
    }
}

/** Share of the player width a sideways swipe must travel to change the item. */
private const val SWIPE_ITEM_FRACTION = 0.25f
