package com.ambient.tv.ui.player

import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Tune
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.*
import com.ambient.tv.R
import com.ambient.tv.data.local.AppPreferences
import com.ambient.tv.ui.common.LocalPlayerPanelNavigation
import com.ambient.tv.ui.common.PlayerDropUpSelector
import com.ambient.tv.ui.common.UnifiedPlayerPanel
import com.ambient.tv.ui.common.referenceRightPanelWidthDp
import com.ambient.tv.ui.mobile.LocalHandheldUi
import com.ambient.tv.ui.performance.LocalPerformanceDrawerOpen
import com.ambient.tv.ui.performance.performanceOsdSession
import com.ambient.tv.ui.settings.SettingsSelect
import com.ambient.tv.ui.settings.SettingsSelectOption
import kotlin.math.abs

/** Existing corner values 0..3 retain their meaning. 4/5 are side centres; -1 is automatic. */
internal enum class StatisticsCardKind(val key: String, val defaultAnchor: Int, val title: Int) {
    FPS("fps", 0, R.string.player_fps_overlay),
    NERDS("nerds", 0, R.string.player_stats_for_nerds),
    DROPS("drops", 0, R.string.player_frame_drop_overlay),
    GAME("game", 0, R.string.game_frame_diagnostics),
    HARDWARE("hardware", 1, R.string.performance_osd_title),
}

internal data class StatisticsCardRequest(val anchor: Int, val size: IntSize)

/** Only actual, measured cards enter this plan. No setting or auto-mode flag reserves space. */
internal fun placeStatisticsCards(
    area: IntRect,
    gap: Int,
    requests: Map<StatisticsCardKind, StatisticsCardRequest>,
    rightEdgeAllowed: Boolean = true,
    reserved: List<IntRect> = emptyList(),
): Map<StatisticsCardKind, IntOffset> {
    if (area.width <= 0 || area.height <= 0) return emptyMap()
    val occupied = reserved.toMutableList()
    val result = linkedMapOf<StatisticsCardKind, IntOffset>()
    val ordered = requests.entries.sortedWith(compareBy({ it.value.anchor == -1 }, { it.key.ordinal }))
    for ((kind, request) in ordered) {
        val (w, h) = request.size
        if (w <= 0 || h <= 0 || w > area.width || h > area.height) continue
        val anchor = request.anchor.takeIf { it in 0..5 } ?: kind.defaultAnchor
        val preferRight = anchor % 2 == 1
        val sides = if (rightEdgeAllowed) listOf(preferRight, !preferRight) else listOf(false)
        val top = area.top
        val bottom = area.bottom - h
        val target = when (anchor / 2) {
            1 -> bottom
            2 -> top + (bottom - top) / 2
            else -> top
        }
        var placed: IntRect? = null
        for (right in sides) {
            val x = if (right) area.right - w else area.left
            val blockers = occupied.filter { x < it.right + gap && x + w + gap > it.left }
            val candidates = (listOf(target, top, bottom) + blockers.flatMap { listOf(it.bottom + gap, it.top - gap - h) })
                .filter { it in top..bottom }.distinct().sortedWith(compareBy({ abs(it - target) }, { it }))
            val y = candidates.firstOrNull { y ->
                blockers.none { y < it.bottom + gap && y + h + gap > it.top }
            }
            if (y != null) {
                placed = IntRect(x, y, x + w, y + h)
                break
            }
        }
        if (placed != null) {
            occupied += placed
            result[kind] = IntOffset(placed.left, placed.top)
        }
    }
    return result
}

/** Fullscreen lifetime, including renderer replacement. Old owners cannot erase new ones. */
internal class StatisticsOverlayLayout {
    private data class Owned(val owner: Any, val request: StatisticsCardRequest)
    private val cards = mutableStateMapOf<StatisticsCardKind, Owned>()
    fun snapshot(): Map<StatisticsCardKind, StatisticsCardRequest> = cards.mapValues { it.value.request }
    fun publish(kind: StatisticsCardKind, owner: Any, request: StatisticsCardRequest) {
        val next = Owned(owner, request)
        if (cards[kind] != next) cards[kind] = next
    }
    fun clear(kind: StatisticsCardKind, owner: Any) {
        if (cards[kind]?.owner === owner) cards.remove(kind)
    }
}

internal class StatisticsCardPlacement(
    val maxWidth: Dp,
    val position: IntOffset?,
    val recordSize: (IntSize) -> Unit,
    val positionFor: (IntSize) -> IntOffset?,
) {
    /** All regular overlays are placed from the fullscreen top-left origin. */
    fun modifier(): Modifier = Modifier.widthIn(max = maxWidth)
        .onSizeChanged(recordSize)
        .absoluteOffset { position ?: IntOffset.Zero }
        .graphicsLayer { alpha = if (position == null) 0f else 1f }
}

@Composable
internal fun rememberStatisticsCardPlacement(
    kind: StatisticsCardKind,
    anchor: Int,
    avoidBottom: Boolean = false,
    drawerOpenOverride: Boolean = false,
    externalTopLeftOccupied: Boolean = false,
): StatisticsCardPlacement {
    val chrome = LocalPlayerChromeState.current
    val fallback = remember { StatisticsOverlayLayout() }
    val session = performanceOsdSession()
    val layout = chrome?.statisticsLayout ?: session?.statisticsLayout ?: fallback
    val panel = LocalPlayerPanelNavigation.current?.panel ?: chrome?.panels?.panel
    val drawer = drawerOpenOverride || LocalPerformanceDrawerOpen.current ||
        (panel != null && panel != UnifiedPlayerPanel.NONE)
    val density = LocalDensity.current
    val window = LocalWindowInfo.current.containerSize
    val configuration = LocalConfiguration.current
    val widthDp = with(density) { window.width.toDp().value.toInt() }.coerceAtLeast(1)
    val margin = with(density) { (if (widthDp >= 680) 16.dp else 8.dp).roundToPx() }
    val gap = with(density) { 6.dp.roundToPx() }
    val drawerWidth = if (drawer) with(density) {
        referenceRightPanelWidthDp(widthDp, LocalHandheldUi.current,
            configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE).dp.roundToPx()
    } else 0
    val right = (window.width - drawerWidth - margin).coerceAtLeast(margin)
    val bottom = (window.height - margin - if (avoidBottom) window.height / 3 else 0).coerceAtLeast(margin)
    val area = IntRect(margin, margin, right, bottom)
    val maxWidthPx = if (!drawer && widthDp >= 680) (area.width - gap) / 2 else area.width
    val maxWidth = with(density) { maxWidthPx.coerceAtLeast(1).toDp() }
    val reserved = if (externalTopLeftOccupied) listOf(IntRect(0, 0, window.width / 2, window.height / 2)) else emptyList()
    var size by remember(layout, kind) { mutableStateOf(IntSize.Zero) }
    val owner = remember(layout, kind) { Any() }
    DisposableEffect(layout, kind, owner) { onDispose { layout.clear(kind, owner) } }
    SideEffect {
        if (size.width > 0 && size.height > 0) layout.publish(kind, owner, StatisticsCardRequest(anchor, size))
        else layout.clear(kind, owner)
    }
    val others = layout.snapshot()
    val positionFor: (IntSize) -> IntOffset? = { measured ->
        placeStatisticsCards(area, gap, others + (kind to StatisticsCardRequest(anchor, measured)),
            rightEdgeAllowed = !drawer, reserved = reserved)[kind]
    }
    return StatisticsCardPlacement(maxWidth, positionFor(size), { size = it }, positionFor)
}

@Composable
internal fun statisticsPositionOptions(): List<Pair<String, String>> {
    val labels = listOf(R.string.performance_osd_top_left, R.string.performance_osd_top_right,
        R.string.performance_osd_bottom_left, R.string.performance_osd_bottom_right,
        R.string.statistics_middle_left, R.string.statistics_middle_right)
    return listOf("-1" to stringResource(R.string.statistics_position_auto)) +
        labels.mapIndexed { i, label -> i.toString() to stringResource(label) }
}

@Composable
internal fun StatisticsCardPositionControl(
    prefs: AppPreferences,
    kind: StatisticsCardKind,
    inSettings: Boolean = false,
) {
    val selected = prefs.statisticsCardPosition(kind.key).toString()
    val options = statisticsPositionOptions()
    val label = stringResource(R.string.statistics_position_for, stringResource(kind.title))
    val change: (String) -> Unit = { key -> key.toIntOrNull()?.let { prefs.setStatisticsCardPosition(kind.key, it) } }
    if (inSettings) SettingsSelect(label = label, icon = Icons.Filled.Tune,
        options = options.map { (key, text) -> SettingsSelectOption(text, key == selected, { change(key) }) })
    else PlayerDropUpSelector(icon = Icons.Filled.Tune, label = label,
        value = options.first { it.first == selected }.second, options = options,
        selectedKey = selected, onSelected = change)
}
