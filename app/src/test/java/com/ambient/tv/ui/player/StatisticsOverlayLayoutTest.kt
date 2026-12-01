package com.ambient.tv.ui.player

import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

class StatisticsOverlayLayoutTest {
    private val area = IntRect(16, 16, 984, 584)
    private fun request(anchor: Int = -1, w: Int = 200, h: Int = 100) =
        StatisticsCardRequest(anchor, IntSize(w, h))

    @Test fun defaultsUseBothEdgesAndInactiveCardsDoNotReserveSpace() {
        val fps = StatisticsCardKind.FPS
        val drops = StatisticsCardKind.DROPS
        val hardware = StatisticsCardKind.HARDWARE
        val cards = mapOf(fps to request(), drops to request(), hardware to request())
        val plan = placeStatisticsCards(area, 6, cards)
        assertEquals(IntOffset(16, 16), plan[fps])
        assertEquals(IntOffset(16, 122), plan[drops])
        assertEquals(IntOffset(784, 16), plan[hardware])
        assertEquals(IntOffset(16, 16), placeStatisticsCards(area, 6, cards - fps)[drops])
        assertEquals(IntOffset(784, 16), placeStatisticsCards(area, 6, cards - drops)[hardware])
    }

    @Test fun sixManualAnchorsOnlyUseEdges() {
        val kind = StatisticsCardKind.FPS
        val expected = listOf(IntOffset(16,16), IntOffset(784,16), IntOffset(16,484),
            IntOffset(784,484), IntOffset(16,250), IntOffset(784,250))
        expected.forEachIndexed { anchor, position ->
            assertEquals(position, placeStatisticsCards(area, 6, mapOf(kind to request(anchor)))[kind])
        }
    }

    @Test fun explicitAnchorWinsOverAutomaticAndDrawerDisplacesRightCards() {
        val fps = StatisticsCardKind.FPS
        val hardware = StatisticsCardKind.HARDWARE
        val cards = mapOf(fps to request(), hardware to request(0))
        val plan = placeStatisticsCards(area, 6, cards)
        assertEquals(IntOffset(16,16), plan[hardware])
        assertEquals(IntOffset(16,122), plan[fps])
        assertEquals(16, placeStatisticsCards(area, 6, mapOf(hardware to request(1)), false)[hardware]?.x)
    }

    @Test fun rightDrawerMovesAllRightAnchorsToLeftAndClosingRestoresThem() {
        val window = IntSize(1000, 600)
        val closed = statisticsSafeArea(window, 16, 0, false)
        val opened = statisticsSafeArea(window, 16, 380, false)
        val cards = mapOf(
            StatisticsCardKind.FPS to request(0, h=90),
            StatisticsCardKind.HARDWARE to request(1, h=90),
            StatisticsCardKind.CORES to request(3, h=90),
            StatisticsCardKind.THREADS to request(5, h=90),
        )
        val before = placeStatisticsCards(closed, 6, cards)
        assertEquals(784, before.getValue(StatisticsCardKind.HARDWARE).x)
        val pages = placeStatisticsCardPages(opened, 6, cards, rightEdgeAllowed = false)
        assertEquals(cards.keys, pages.flatMap { it.keys }.toSet())
        for (page in pages) for ((kind, offset) in page) {
            assertEquals(16, offset.x)
            assertTrue(offset.x + cards.getValue(kind).size.width <= opened.right)
        }
        assertEquals(before, placeStatisticsCards(closed, 6, cards))
        assertEquals(1, cards.getValue(StatisticsCardKind.HARDWARE).anchor)
        assertEquals(3, cards.getValue(StatisticsCardKind.CORES).anchor)
        assertEquals(5, cards.getValue(StatisticsCardKind.THREADS).anchor)
    }

    @Test fun customOrderAndOffsetAreHonoredButDrawerAlwaysWinsOverKeepSide() {
        val first = StatisticsCardKind.HARDWARE
        val second = StatisticsCardKind.CORES
        val cards = mapOf(first to request(1).copy(priority=2, keepSide=true),
            second to request(1).copy(priority=0, offsetPx=20, keepSide=true))
        val closed = placeStatisticsCards(area, 6, cards)
        assertEquals(IntOffset(784,36), closed[second])
        assertEquals(784, closed.getValue(first).x)
        val opened = placeStatisticsCards(area, 6, cards, rightEdgeAllowed=false)
        assertEquals(16, opened.getValue(first).x)
        assertEquals(IntOffset(16,36), opened[second])
    }

    @Test fun measuredChildrenAreAllReachableAndFitAcrossPages() {
        val heights = listOf(20, 42, 100, 8, 20, 80)
        val pages = statisticsChildPages(heights, 110, 3)
        assertEquals(heights.indices.toList(), pages.flatten())
        pages.forEach { page -> assertTrue(page.sumOf { heights[it] } + 3 * (page.size - 1) <= 110) }
        assertTrue(statisticsChildPages(emptyList(), 110, 3).isEmpty())
    }

    @Test fun combinedCardsTouchAtBothEdgesWithoutOccupyingCenter() {
        val cards = mapOf(StatisticsCardKind.FPS to request(w=200,h=80),
            StatisticsCardKind.DROPS to request(w=200,h=120),
            StatisticsCardKind.HARDWARE to request(w=200,h=90),
            StatisticsCardKind.CORES to request(w=200,h=130))
        val plan = placeStatisticsCards(area, 0, cards)
        assertEquals(IntOffset(16, 16), plan[StatisticsCardKind.FPS])
        assertEquals(IntOffset(16, 96), plan[StatisticsCardKind.DROPS])
        assertEquals(IntOffset(784, 16), plan[StatisticsCardKind.HARDWARE])
        assertEquals(IntOffset(784, 106), plan[StatisticsCardKind.CORES])
    }

    @Test fun numericHistoriesKeepUnitsAndMissingSamplesSeparate() {
        val fps = StatisticsGraphValue("fps", title="FPS", unit="FPS", value=59.94)
        val bitrate = StatisticsGraphValue("bitrate", title="Rate", unit="Mbit/s", value=120.0)
        val first = appendStatisticsGraphSamples(emptyMap(), listOf(fps, bitrate), 1000L)
        val next = appendStatisticsGraphSamples(first, listOf(fps.copy(value=null), bitrate.copy(value=180.0)), 2000L)
        assertEquals(listOf(59.94, null), next.getValue("fps").points.map { it.percent })
        assertEquals(listOf(120.0, 180.0), next.getValue("bitrate").points.map { it.percent })
        val changed = appendStatisticsGraphSamples(next, listOf(bitrate.copy(unit="MB/s", value=12.0)), 3000L)
        assertEquals(listOf(12.0), changed.getValue("bitrate").points.map { it.percent })
        assertTrue(appendStatisticsGraphSamples(changed, emptyList(), 130000L).isEmpty())
    }

    @Test fun graphModesPreserveStableSelectionAndIssueFiltering() {
        val available = listOf("cpu", "gpu", "ram")
        val selected = setOf("gpu", "ram")
        assertEquals(emptyList<String>(), selectedStatisticsGraphs(0, available, selected, emptySet(), emptySet()))
        assertEquals(listOf("gpu"), selectedStatisticsGraphs(1, available, selected, emptySet(), emptySet()))
        assertEquals(listOf("gpu", "ram"), selectedStatisticsGraphs(2, available, selected, emptySet(), emptySet()))
        assertEquals(listOf("cpu"), selectedStatisticsGraphs(3, available, selected, setOf("cpu"), emptySet()))
        assertEquals(listOf("ram"), selectedStatisticsGraphs(4, available, selected, emptySet(), setOf("ram")))
    }

    @Test fun drawerThatConsumesWindowNeverPlacesCardsBehindIt() {
        val area = statisticsSafeArea(IntSize(320,600), 8, 320, false)
        assertTrue(placeStatisticsCardPages(area, 6, mapOf(StatisticsCardKind.HARDWARE to request()), false).isEmpty())
    }

    @Test fun overflowPagesCoverEveryFittingCardWithoutOverlap() {
        val cards = StatisticsCardKind.entries.associateWith { request(w=200, h=300) }
        val pages = placeStatisticsCardPages(area, 6, cards)
        assertTrue(pages.size > 1)
        assertEquals(cards.keys, pages.flatMap { it.keys }.toSet())
        assertEquals(cards.size, pages.sumOf { it.size })
        for (page in pages) {
            val rects = page.map { (kind, point) ->
                val size = cards.getValue(kind).size
                IntRect(point.x, point.y, point.x + size.width, point.y + size.height)
            }
            for (i in rects.indices) for (j in i+1 until rects.size) {
                val a = rects[i]; val b = rects[j]
                assertTrue(a.right + 6 <= b.left || b.right + 6 <= a.left ||
                    a.bottom + 6 <= b.top || b.bottom + 6 <= a.top)
            }
        }
        assertTrue(placeStatisticsCardPages(area, 6, mapOf(StatisticsCardKind.NERDS to request(h=900))).isEmpty())
    }

    @Test fun staleOwnerCannotRemoveReplacementCard() {
        val layout = StatisticsOverlayLayout()
        val kind = StatisticsCardKind.FPS
        val old = Any()
        val current = Any()
        layout.publish(kind, old, request())
        layout.publish(kind, current, request(1))
        layout.clear(kind, old)
        assertEquals(request(1), layout.snapshot()[kind])
        layout.clear(kind, current)
        assertTrue(layout.snapshot().isEmpty())
    }

    @Test fun presetsAreMonotonicAndCustomEmptyIsExplicit() {
        for (kind in StatisticsCardKind.entries) {
            val metrics = statisticsMetrics(kind)
            assertEquals(metrics.size, metrics.map { it.id }.distinct().size)
            val levels = (0..3).map { level ->
                metrics.filter { StatisticsCardSelection(level, metrics, null).shows(it.id) }.map { it.id }.toSet()
            }
            for (i in 1..3) assertTrue(levels[i].containsAll(levels[i-1]))
            assertEquals(metrics.map { it.id }.toSet(), levels.last())
            assertFalse(StatisticsCardSelection(4, metrics, emptySet()).hasMetrics)
            assertTrue(StatisticsCardSelection(4, metrics, setOf(metrics.first().id)).shows(metrics.first().id))
        }
    }

    @Test fun immutableMetricSelectionsMatchPreviousPolicy() {
        for (kind in StatisticsCardKind.entries) {
            val metrics = statisticsMetrics(kind)
            assertSame(metrics, statisticsMetrics(kind))
            assertTrue(runCatching { (metrics as MutableList<StatisticsMetric>).clear() }.isFailure)
            val customSets = listOf(null, emptySet(), metrics.filterIndexed { index, _ -> index % 2 == 0 }.map { it.id }.toSet(),
                metrics.map { it.id }.toSet() + "unknown")
            for (level in -1..6) for (custom in customSets) {
                val selection = statisticsCardSelection(kind, level, custom)
                fun previousShows(id: String): Boolean {
                    val spec = metrics.firstOrNull { it.id == id } ?: return level == 3
                    return if (level == 4) custom?.contains(id) ?: (spec.minimum <= 1) else spec.minimum <= level
                }
                for (id in metrics.map { it.id } + "unknown") assertEquals(previousShows(id), selection.shows(id))
                val selected = metrics.filter { previousShows(it.id) }
                assertEquals(selected.isNotEmpty(), selection.hasMetrics)
                assertEquals(selected.maxOfOrNull { it.minimum.coerceAtMost(2) } ?: 0, selection.collectionLevel)
            }
            for (level in 0..4) assertSame(statisticsCardSelection(kind, level), statisticsCardSelection(kind, level))
        }
    }

    @Test fun customSelectionCacheIsBoundedAndIndependentOfCallerMutation() {
        val kind = StatisticsCardKind.HARDWARE
        val ids = mutableSetOf("gpu")
        val first = statisticsCardSelection(kind, 4, ids)
        assertSame(first, statisticsCardSelection(kind, 4, setOf("gpu")))
        ids.clear()
        val second = statisticsCardSelection(kind, 4, ids)
        assertTrue(first.shows("gpu"))
        assertFalse(second.hasMetrics)
        assertTrue(statisticsCardSelection(kind, 4).hasMetrics)
        assertFalse(statisticsCardSelection(kind, 4, setOf("unknown")).shows("unknown"))
        assertTrue(statisticsCardSelection(kind, 3).shows("unknown"))
    }

    @Test fun duplicateMetricIdsKeepFirstVisibilityAndAllCollectionMinima() {
        val metrics = listOf(StatisticsMetric("duplicate", 0, 0), StatisticsMetric("duplicate", 0, 3))
        val selected = StatisticsCardSelection(0, metrics, null)
        assertTrue(selected.shows("duplicate"))
        assertEquals(2, selected.collectionLevel)
        assertFalse(StatisticsCardSelection(4, metrics, emptySet()).hasMetrics)
    }
    /** Independent copy of the pre-optimization placement algorithm. */
    private fun originalCards(
        area: IntRect, gap: Int, requests: Map<StatisticsCardKind, StatisticsCardRequest>,
        rightEdgeAllowed: Boolean, reserved: List<IntRect>,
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
            val sides = if (!rightEdgeAllowed) listOf(false) else if (request.keepSide) listOf(preferRight) else listOf(preferRight, !preferRight)
            val top = area.top
            val bottom = area.bottom - h
            val target = (when (anchor / 2) {
                1 -> bottom
                2 -> top + (bottom - top) / 2
                else -> top
            } + request.offsetPx).coerceIn(top, bottom)
            for (right in sides) {
                val x = if (right) area.right - w else area.left
                val blockers = occupied.filter { x < it.right + gap && x + w + gap > it.left }
                val candidates = (listOf(target, top, bottom) + blockers.flatMap { listOf(it.bottom + gap, it.top - gap - h) })
                    .filter { it in top..bottom }.distinct().sortedWith(compareBy({ abs(it - target) }, { it }))
                val y = candidates.firstOrNull { y ->
                    blockers.none { y < it.bottom + gap && y + h + gap > it.top }
                } ?: continue
                occupied += IntRect(x, y, x + w, y + h)
                result[kind] = IntOffset(x, y)
                break
            }
        }
        return result
    }

    private fun originalPages(
        area: IntRect, gap: Int, requests: Map<StatisticsCardKind, StatisticsCardRequest>,
        right: Boolean, reserved: List<IntRect>,
    ): List<Map<StatisticsCardKind, IntOffset>> {
        var remaining = requests
        val pages = mutableListOf<Map<StatisticsCardKind, IntOffset>>()
        while (remaining.isNotEmpty()) {
            val page = originalCards(area, gap, remaining, right, reserved)
            if (page.isEmpty()) break
            pages += page
            remaining = remaining - page.keys
        }
        return pages
    }

    @Test fun placementAndAlternatePopupMeasurementsMatchOriginalOrdering() {
        val random = Random(642)
        repeat(4_000) {
            val left = random.nextInt(-20, 200)
            val top = random.nextInt(-20, 200)
            val area = IntRect(left, top, left + random.nextInt(0, 1500), top + random.nextInt(0, 1000))
            val gap = random.nextInt(0, 50)
            val right = random.nextBoolean()
            val cards = StatisticsCardKind.entries.shuffled(random).take(random.nextInt(11)).associateWith {
                StatisticsCardRequest(random.nextInt(-2, 8), IntSize(random.nextInt(-2, 600), random.nextInt(-2, 700)),
                    random.nextInt(-4, 12), random.nextInt(-250, 250), random.nextBoolean())
            }
            val reserved = List(random.nextInt(4)) {
                val x = random.nextInt(-20, 1000)
                val y = random.nextInt(-20, 700)
                IntRect(x, y, x + random.nextInt(0, 500), y + random.nextInt(0, 400))
            }
            val expected = originalPages(area, gap, cards, right, reserved)
            assertEquals(expected.map { it.entries.toList() },
                placeStatisticsCardPages(area, gap, cards, right, reserved).map { it.entries.toList() })
            val kind = StatisticsCardKind.entries.random(random)
            val request = cards[kind] ?: request(w = 0, h = 0)
            val others = cards - kind
            val plan = StatisticsPlacementPlan(area, gap, others, kind, request, right, reserved)
            val base = originalPages(area, gap, others + (kind to request), right, reserved)
            assertEquals(base, plan.pages)
            val alternate = IntSize(random.nextInt(1, 600), random.nextInt(1, 700))
            val alternatePages = originalPages(area, gap, others + (kind to request.copy(size = alternate)), right, reserved)
            for (page in 0..12) {
                assertEquals(base.getOrNull(page % base.size.coerceAtLeast(1))?.get(kind), plan.positionFor(request.size, page))
                assertEquals(alternatePages.getOrNull(page % alternatePages.size.coerceAtLeast(1))?.get(kind), plan.positionFor(alternate, page))
            }
            assertEquals(base, plan.pages)
        }
    }

    @Test fun alternatePopupPlanReusesOnlyLastMeasurementAndKeepsBasePlan() {
        val kind = StatisticsCardKind.DROPS
        val base = request(0, w = 200, h = 100)
        val plan = StatisticsPlacementPlan(area, 6, mapOf(StatisticsCardKind.FPS to request()),
            kind, base, true, emptyList())
        val firstSize = IntSize(220, 100)
        val secondSize = IntSize(240, 150)
        val first = plan.pagesFor(firstSize)
        assertSame(first, plan.pagesFor(firstSize))
        assertSame(plan.pages, plan.pagesFor(base.size))
        val second = plan.pagesFor(secondSize)
        assertSame(second, plan.pagesFor(secondSize))
        val recomputed = plan.pagesFor(firstSize)
        assertEquals(first, recomputed)
        assertNotSame(first, recomputed)
        assertSame(plan.pages, plan.pagesFor(base.size))
    }

    @Test fun publishedGeometrySnapshotDoesNotMutateWhenOwnersOrSizesChange() {
        val layout = StatisticsOverlayLayout()
        val kind = StatisticsCardKind.FPS
        val old = Any()
        val replacement = Any()
        layout.publish(kind, old, request())
        val first = layout.snapshot()
        assertSame(first, layout.snapshot())
        layout.publish(kind, old, request())
        assertSame(first, layout.snapshot())
        layout.publish(kind, replacement, request())
        assertEquals(first, layout.snapshot())
        layout.publish(kind, replacement, request(1, h = 200))
        val next = layout.snapshot()
        assertEquals(request(), first[kind])
        assertEquals(request(1, h = 200), next[kind])
        layout.clear(kind, old)
        assertSame(next, layout.snapshot())
        layout.clear(kind, replacement)
        assertTrue(layout.snapshot().isEmpty())
        assertEquals(request(1, h = 200), next[kind])
    }

}
