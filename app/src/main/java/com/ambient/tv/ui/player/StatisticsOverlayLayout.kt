package com.ambient.tv.ui.player

import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.ParentDataModifier
import androidx.compose.ui.graphics.Color
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Tune
import androidx.compose.runtime.*
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.ui.platform.LocalContext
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/** Existing corner values 0..3 retain their meaning. 4/5 are side centres; -1 is automatic. */
internal enum class StatisticsCardKind(val key: String, val defaultAnchor: Int, val title: Int) {
    FPS("fps", 0, R.string.player_fps_overlay),
    NERDS("nerds", 0, R.string.player_stats_for_nerds),
    DROPS("drops", 0, R.string.player_frame_drop_overlay),
    GAME("game", 0, R.string.game_frame_diagnostics),
    PACING("pacing", 0, R.string.statistics_pacing_card),
    HARDWARE("hardware", 1, R.string.performance_osd_title),
    CORES("cores", 1, R.string.statistics_cores_card),
    THREADS("threads", 1, R.string.performance_osd_threads),
    TRANSPORT("transport", 1, R.string.statistics_transport),
    MOONLIGHT("moonlight", 0, R.string.statistics_moonlight),
}

internal val LocalStatisticsGraphCard = compositionLocalOf { StatisticsCardKind.HARDWARE }
internal val LocalStatisticsGraphsVisible = compositionLocalOf { true }

/** Graph roots opt into page placement without altering their measured geometry.
 * Outside the paged layout the existing card/lifecycle visibility remains authoritative. */
internal class StatisticsGraphPagePlacement : ParentDataModifier {
    val placed = mutableStateOf(true)

    override fun Density.modifyParentData(parentData: Any?): Any = this@StatisticsGraphPagePlacement
}

/** Layout owns membership/selected-page assignment; composition owns card visibility.
 * A hidden/disposed card must retire graph animation eligibility even without remeasurement. */
internal class StatisticsGraphPageAssignments(initiallyVisible: Boolean) {
    private var visible = initiallyVisible
    private var graphs = emptyList<StatisticsGraphPagePlacement?>()
    private var selected = emptyList<Int>()

    fun update(next: List<StatisticsGraphPagePlacement?>, active: List<Int>) {
        for (old in graphs) {
            if (old != null && old !in next) old.placed.value = false
        }
        graphs = next
        selected = active
        apply()
    }

    fun setVisible(value: Boolean) {
        if (visible == value) return
        visible = value
        apply()
    }

    fun clear() {
        for (graph in graphs) graph?.placed?.value = false
        graphs = emptyList()
        selected = emptyList()
        visible = false
    }

    private fun apply() {
        graphs.forEachIndexed { index, graph ->
            graph?.placed?.value = visible && index in selected
        }
    }
}

internal val LocalStatisticsGraphPagePlacement = compositionLocalOf<StatisticsGraphPagePlacement?> { null }

/** Width-constraining graph wrappers are the direct children of the paged layout.
 * The inner graph borrows their placement state rather than keeping a hidden lease. */
@Composable
internal fun StatisticsGraphPageBox(modifier: Modifier, content: @Composable () -> Unit) {
    val placement = remember { StatisticsGraphPagePlacement() }
    Box(modifier.then(placement)) {
        CompositionLocalProvider(LocalStatisticsGraphPagePlacement provides placement) { content() }
    }
}

internal data class StatisticsCardRequest(val anchor: Int, val size: IntSize, val priority: Int = 9, val offsetPx: Int = 0, val keepSide: Boolean = false, val avoidBottom: Boolean = false, val drawerOpen: Boolean = false, val externalOccupied: Boolean = false)

internal fun statisticsSafeArea(window: IntSize, margin: Int, drawerWidth: Int, avoidBottom: Boolean): IntRect {
    val right = (window.width - drawerWidth.coerceAtLeast(0) - margin).coerceAtLeast(margin)
    val bottom = (window.height - margin - if (avoidBottom) window.height / 3 else 0).coerceAtLeast(margin)
    return IntRect(margin, margin, right, bottom)
}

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
    val ordered = requests.entries.sortedWith(compareBy({ it.value.anchor == -1 }, { it.value.priority }, { it.key.ordinal }))
    for ((kind, request) in ordered) {
        val (w, h) = request.size
        if (w <= 0 || h <= 0 || w > area.width || h > area.height) continue
        val anchor = request.anchor.takeIf { it in 0..5 } ?: kind.defaultAnchor
        val preferRight = anchor % 2 == 1
        val sideCount = if (!rightEdgeAllowed || request.keepSide) 1 else 2
        val top = area.top
        val bottom = area.bottom - h
        val target = (when (anchor / 2) {
            1 -> bottom
            2 -> top + (bottom - top) / 2
            else -> top
        } + request.offsetPx).coerceIn(top, bottom)
        var placed: IntRect? = null
        for (side in 0 until sideCount) {
            val right = rightEdgeAllowed && (if (side == 0) preferRight else !preferRight)
            val x = if (right) area.right - w else area.left
            val y = nearestStatisticsY(x, w, h, top, bottom, target, gap, occupied)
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

/** Select the same nearest valid candidate as sorting distinct boundary coordinates,
 * without constructing per-card blocker/candidate lists or boxing their coordinates.
 */
internal fun nearestStatisticsY(
    x: Int, w: Int, h: Int, top: Int, bottom: Int, target: Int, gap: Int,
    occupied: List<IntRect>,
): Int? {
    var found = false
    var bestY = 0
    var bestDistance = 0
    for (index in 0 until 3 + occupied.size * 2) {
        val y = when (index) {
            0 -> target
            1 -> top
            2 -> bottom
            else -> {
                val blocker = occupied[(index - 3) / 2]
                if (!(x < blocker.right + gap && x + w + gap > blocker.left)) continue
                if ((index - 3) % 2 == 0) blocker.bottom + gap else blocker.top - gap - h
            }
        }
        if (y < top || y > bottom) continue
        val distance = abs(y - target)
        if (found && (distance > bestDistance || distance == bestDistance && y >= bestY)) continue
        var blocked = false
        for (blockerIndex in occupied.indices) {
            val blocker = occupied[blockerIndex]
            if (x < blocker.right + gap && x + w + gap > blocker.left &&
                y < blocker.bottom + gap && y + h + gap > blocker.top) {
                blocked = true
                break
            }
        }
        if (!blocked) {
            found = true
            bestY = y
            bestDistance = distance
        }
    }
    return if (found) bestY else null
}

/** Overflow cards are shown on subsequent pages rather than silently discarded. */
internal fun placeStatisticsCardPages(
    area: IntRect, gap: Int, requests: Map<StatisticsCardKind, StatisticsCardRequest>,
    rightEdgeAllowed: Boolean = true, reserved: List<IntRect> = emptyList(),
): List<Map<StatisticsCardKind, IntOffset>> {
    var remaining = requests
    val pages = mutableListOf<Map<StatisticsCardKind, IntOffset>>()
    while (remaining.isNotEmpty()) {
        val page = placeStatisticsCards(area, gap, remaining, rightEdgeAllowed, reserved)
        if (page.isEmpty()) break
        pages += page
        remaining = remaining - page.keys
    }
    return pages
}

/** Fullscreen lifetime, including renderer replacement. Old owners cannot erase new ones. */
internal class StatisticsOverlayLayout {
    private data class Owned(val owner: Any, val request: StatisticsCardRequest)
    private val cards = mutableStateMapOf<StatisticsCardKind, Owned>()
    var page by mutableIntStateOf(0)
        private set
    fun nextPage(count: Int) { page = (page + 1) % count.coerceAtLeast(1) }
    private val requests = derivedStateOf(structuralEqualityPolicy()) {
        java.util.Collections.unmodifiableMap(cards.mapValues { it.value.request })
    }
    fun snapshot(): Map<StatisticsCardKind, StatisticsCardRequest> = requests.value
    fun publish(kind: StatisticsCardKind, owner: Any, request: StatisticsCardRequest) {
        val next = Owned(owner, request)
        if (cards[kind] != next) cards[kind] = next
    }
    fun clear(kind: StatisticsCardKind, owner: Any) {
        if (cards[kind]?.owner === owner) cards.remove(kind)
    }
}

/** A measured plan is shared by the card and its PopupPositionProvider. A new measurement
 * is computed from the same immutable inputs, never from an already-mutated registry.
 */
internal class StatisticsPlacementPlan(
    private val area: IntRect,
    private val gap: Int,
    private val others: Map<StatisticsCardKind, StatisticsCardRequest>,
    private val kind: StatisticsCardKind,
    private val request: StatisticsCardRequest,
    private val rightEdgeAllowed: Boolean,
    private val reserved: List<IntRect>,
) {
    private fun calculate(size: IntSize) = placeStatisticsCardPages(area, gap,
        others + (kind to request.copy(size = size)), rightEdgeAllowed, reserved)
    val pages = calculate(request.size)

    // Popup coordinates can use a different density/measurement from the fullscreen
    // registry. Keep one exact alternate plan, not an unbounded size cache.
    private data class Alternate(val size: IntSize, val pages: List<Map<StatisticsCardKind, IntOffset>>)
    @Volatile private var lastAlternate: Alternate? = null

    internal fun pagesFor(size: IntSize): List<Map<StatisticsCardKind, IntOffset>> {
        if (size == request.size) return pages
        lastAlternate?.let { if (it.size == size) return it.pages }
        return calculate(size).also { lastAlternate = Alternate(size, it) }
    }

    fun positionFor(size: IntSize, page: Int): IntOffset? {
        val all = pagesFor(size)
        return all.getOrNull(page % all.size.coerceAtLeast(1))?.get(kind)
    }
}

internal class StatisticsCardPlacement(
    val maxWidth: Dp,
    val maxHeight: Dp,
    val position: IntOffset?,
    val recordSize: (IntSize) -> Unit,
    val positionFor: (IntSize) -> IntOffset?,
    private val opacity: State<Float>,
    val combined: Boolean = false,
) {
    // Both regular cards and the separate frame-drop popup read this in graphicsLayer.
    val cardAlpha: Float get() = opacity.value

    /** All regular overlays are placed from the fullscreen top-left origin. */
    fun modifier(): Modifier = Modifier.then(if (combined) Modifier.width(maxWidth) else Modifier.widthIn(max = maxWidth))
        .onSizeChanged(recordSize)
        .absoluteOffset { position ?: IntOffset.Zero }
        .graphicsLayer { alpha = if (position == null) 0f else cardAlpha }
}

@Composable
internal fun rememberStatisticsCardPlacement(
    kind: StatisticsCardKind,
    anchor: Int,
    avoidBottom: Boolean = false,
    drawerOpenOverride: Boolean = false,
    externalTopLeftOccupied: Boolean = false,
): StatisticsCardPlacement {
    val context = LocalContext.current
    val prefs = remember(context) { videoImagePreferences(context) }
    val chrome = LocalPlayerChromeState.current
    val fallback = remember { StatisticsOverlayLayout() }
    val session = performanceOsdSession()
    val layout = chrome?.statisticsLayout ?: session?.statisticsLayout ?: fallback
    val navigation = LocalPlayerPanelNavigation.current ?: chrome?.panels
    val ownDrawer = drawerOpenOverride || LocalPerformanceDrawerOpen.current ||
        navigation?.externalPage != null ||
        (navigation?.panel?.let { it != UnifiedPlayerPanel.NONE } == true)
    val snapshot = layout.snapshot()
    val others = remember(snapshot, kind) { snapshot - kind }
    val drawer = ownDrawer || others.values.any { it.drawerOpen }
    val reserveBottom = avoidBottom || others.values.any { it.avoidBottom }
    val reserveExternal = externalTopLeftOccupied || others.values.any { it.externalOccupied }
    val density = LocalDensity.current
    val window = LocalWindowInfo.current.containerSize
    val configuration = LocalConfiguration.current
    val widthDp = with(density) { window.width.toDp().value.toInt() }.coerceAtLeast(1)
    val margin = with(density) { (if (widthDp >= 680) 16.dp else 8.dp).roundToPx() }
    val combined = prefs.statisticsCardsCombined
    val gap = with(density) { if (combined) 0 else 6.dp.roundToPx() }
    val drawerWidth = if (drawer) with(density) {
        referenceRightPanelWidthDp(widthDp, LocalHandheldUi.current,
            configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE).dp.roundToPx()
    } else 0
    val area = statisticsSafeArea(window, margin, drawerWidth, reserveBottom)
    val priority = prefs.statisticsCardOption(kind.key, "priority", kind.ordinal)
    val offsetPx = with(density) { prefs.statisticsCardOption(kind.key, "offset", 0).dp.roundToPx() }
    val keepSide = prefs.statisticsCardOption(kind.key, "avoid", 0) != 0
    fun request(size: IntSize) = StatisticsCardRequest(anchor, size, priority, offsetPx, keepSide, avoidBottom, ownDrawer, externalTopLeftOccupied)
    // A right-hand drawer never becomes the new right anchor. All cards use the left
    // edge while it is open, but their saved anchor is not modified.
    val maxWidthPx = if (!drawer) (area.width - gap) / 2 else area.width
    val maxWidth = with(density) { maxWidthPx.coerceAtLeast(1).toDp() }.let { if (combined) minOf(it, 280.dp) else it }
    val reserved = if (reserveExternal) listOf(IntRect(0, 0, window.width / 2, window.height / 2)) else emptyList()
    var size by remember(layout, kind) { mutableStateOf(IntSize.Zero) }
    val owner = remember(layout, kind) { Any() }
    DisposableEffect(layout, kind, owner) { onDispose { layout.clear(kind, owner) } }
    SideEffect {
        if (size.width > 0 && size.height > 0) layout.publish(kind, owner, request(size))
        else layout.clear(kind, owner)
    }
    val ownRequest = request(size)
    val plan = remember(area, gap, others, kind, ownRequest, drawer, reserved) {
        StatisticsPlacementPlan(area, gap, others, kind, ownRequest, !drawer, reserved)
    }
    val plans = plan.pages
    val leader = remember(others, kind) {
        others.keys.minByOrNull { it.ordinal }?.takeIf { it.ordinal < kind.ordinal } ?: kind
    }
    LaunchedEffect(layout, plans.size, leader, kind) {
        if (leader == kind && plans.size > 1) while (isActive) {
            delay(6000)
            layout.nextPage(plans.size)
        }
    }
    val page = layout.page
    val positionFor: (IntSize) -> IntOffset? = remember(plan, page) {
        { measured -> plan.positionFor(measured, page) }
    }
    val position = plan.positionFor(size, page)
    val animate = prefs.statisticsCardOption(kind.key, "animate", 1) != 0 && !com.ambient.tv.ui.performance.LocalPerformanceProfile.current.reducedEffects
    val opacity = remember { Animatable(1f) }
    // Changing numbers can slightly change measured width. Fade only on side/page changes,
    // never on each measurement tick.
    val side = position?.let { if (it.x == area.left) 0 else 1 }
    LaunchedEffect(side, animate) {
        if (side != null && animate) { opacity.snapTo(0f); opacity.animateTo(1f, tween(180)) }
        else opacity.snapTo(1f)
    }
    val maxHeight = with(density) { area.height.coerceAtLeast(0).toDp() }
    val recordSize: (IntSize) -> Unit = remember(layout, kind) { { size = it } }
    return remember(maxWidth, maxHeight, position, recordSize, positionFor, opacity, combined) {
        StatisticsCardPlacement(maxWidth, maxHeight, position, recordSize, positionFor, opacity.asState(), combined)
    }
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
    StatisticsLayoutOptions(prefs, kind, inSettings)
}

internal data class StatisticsPage<T>(val items: List<T>, val index: Int, val count: Int)

@Composable
internal fun <T> rememberStatisticsPage(items: List<T>, rowsPerPage: Int, visible: Boolean = true): StatisticsPage<T> {
    val count = ((items.size + rowsPerPage.coerceAtLeast(1) - 1) / rowsPerPage.coerceAtLeast(1)).coerceAtLeast(1)
    var page by remember(count) { mutableIntStateOf(0) }
    LaunchedEffect(count, visible) {
        if (count > 1 && visible) while (isActive) { delay(3000); page = (page + 1) % count }
    }
    val size = rowsPerPage.coerceAtLeast(1)
    return StatisticsPage(items.drop(page * size).take(size), page, count)
}

@Composable
internal fun StatisticsCardTitle(kind: StatisticsCardKind, page: Int = 0, count: Int = 1) {
    val title = stringResource(kind.title)
    androidx.tv.material3.Text(if (count > 1) "$title · ${page + 1}/$count" else title,
        color = androidx.compose.ui.graphics.Color(0xFF7EC8FF), fontSize = 10.sp, lineHeight = 14.sp,
        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
        fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
}

/** Pack measured children, not guessed text heights. A page keeps its maximum measured width
 * and height so the neighbouring cards do not jump when it advances. */
internal fun statisticsChildPages(heights: List<Int>, budget: Int, gap: Int): List<List<Int>> {
    if (heights.isEmpty()) return emptyList()
    val pages = mutableListOf<MutableList<Int>>()
    var used = 0
    for ((index, height) in heights.withIndex()) {
        val page = pages.lastOrNull()
        if (page == null || (page.isNotEmpty() && used + gap + height > budget)) {
            pages.add(mutableListOf(index))
            used = height
        } else {
            page.add(index)
            used += gap + height
        }
    }
    return pages
}

/** Full-width graph containers are single children; their own height is adapted to the page.
 * Only the active page is placed; the footer is reserved consistently across pages. */
@Composable
internal fun StatisticsPagedColumn(
    modifier: Modifier,
    maxHeight: Dp,
    visible: Boolean,
    content: @Composable () -> Unit,
) {
    var count by remember { mutableIntStateOf(1) }
    var page by remember { mutableIntStateOf(0) }
    val graphAssignments = remember { StatisticsGraphPageAssignments(visible) }
    SideEffect { graphAssignments.setVisible(visible) }
    DisposableEffect(graphAssignments) {
        onDispose { graphAssignments.clear() }
    }
    LaunchedEffect(count, visible) {
        if (count > 1 && visible) while (isActive) {
            delay(3000)
            page = (page + 1) % count
        }
    }
    Layout(modifier = modifier, content = {
        CompositionLocalProvider(LocalStatisticsGraphsVisible provides visible) { content() }
        androidx.tv.material3.Text("${page % count.coerceAtLeast(1) + 1}/$count",
            fontSize = 10.sp, lineHeight = 12.sp, color = Color.White.copy(alpha = 0.65f))
    }) { measurables, constraints ->
        val gap = 3.dp.roundToPx()
        val limit = minOf(constraints.maxHeight, (maxHeight - 16.dp).roundToPx()).coerceAtLeast(1)
        val footer = measurables.last().measure(constraints.copy(minWidth = 0, minHeight = 0, maxHeight = limit))
        val header = measurables.firstOrNull()?.takeIf { measurables.size > 1 }
            ?.measure(constraints.copy(minWidth = 0, minHeight = 0, maxHeight = limit))
        val headerHeight = header?.height ?: 0
        val budget = (limit - headerHeight - footer.height - 2 * gap).coerceAtLeast(1)
        val graphPlacements = ArrayList<StatisticsGraphPagePlacement?>()
        val children = measurables.drop(1).dropLast(1).mapNotNull { measurable ->
            val child = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0, maxHeight = budget))
            val graph = measurable.parentData as? StatisticsGraphPagePlacement
            if (child.height == 0 || child.width == 0) {
                graph?.placed?.value = false
                null
            } else {
                graphPlacements.add(graph)
                child
            }
        }
        val pages = statisticsChildPages(children.map { it.height }, budget, gap)
        val newCount = pages.size.coerceAtLeast(1)
        if (count != newCount) count = newCount
        val selected = pages.getOrNull(page % newCount).orEmpty()
        // All pages must still be measured to retain the stable card geometry; only
        // graph roots on the selected page may hold a smooth-animation clock lease.
        graphAssignments.update(graphPlacements, selected)
        val width = constraints.constrainWidth(maxOf(header?.width ?: 0, children.maxOfOrNull { it.width } ?: 0,
            if (newCount > 1) footer.width else 0))
        val height = constraints.constrainHeight(headerHeight + (if (children.isNotEmpty()) gap else 0) +
            (pages.maxOfOrNull { indices ->
                indices.sumOf { children[it].height } + gap * (indices.size - 1).coerceAtLeast(0)
            } ?: 0) + if (newCount > 1) footer.height + gap else 0)
        layout(width, height) {
            header?.placeRelative(0, 0)
            var y = headerHeight + gap
            selected.forEach { index ->
                children[index].placeRelative(0, y)
                y += children[index].height + gap
            }
            if (newCount > 1) footer.placeRelative(0, (height - footer.height).coerceAtLeast(0))
        }
    }
}
